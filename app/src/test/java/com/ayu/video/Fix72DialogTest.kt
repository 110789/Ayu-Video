package com.ayu.video

import com.github.catvod.Runtime
import com.github.catvod.utils.Dialog
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.function.BiFunction
import java.util.function.Function

/**
 * v1.0.72（G）：共享 dialog 通道——options 解析、主线程守卫、超时、
 * 回调回传。只测不依赖真 UI 的部分：解析/校验/patch 是纯函数；
 * Dialog.show 用假 Runtime.setDialog 回调测；DialogHost.show 用
 * StateFlow 测（不渲染 Compose）。
 *
 * 注意：Runtime.dialog 与 Dialog.TIMEOUT_MS 是全局可变状态，本类
 * 每个用到的测试都在 finally 里恢复（setDialog(null)、TIMEOUT_MS 回 300 秒），
 * 不污染别的测试类。
 */
class Fix72DialogTest {

    private val defaultTimeout = Dialog.TIMEOUT_MS

    @After
    fun restoreGlobals() {
        Runtime.setDialog(null)
        Dialog.TIMEOUT_MS = defaultTimeout
    }

    // ---- options 解析 ----

    private val fullOptions = """
        {
          "title": "请输入验证码", "message": "站方要求验证", "copyable": true, "cancelable": false,
          "inputs": [
            {"name": "code", "label": "验证码", "type": "text", "value": "", "required": true, "minLength": 4, "maxLength": 6},
            {"name": "kind", "label": "类型", "type": "select", "value": "sms",
             "options": [{"value": "sms", "label": "短信"}, {"value": "mail", "label": "邮件"}]},
            {"name": "tags", "label": "标签", "type": "multiselect", "value": ["a"],
             "options": [{"value": "a", "label": "A"}, {"value": "b", "label": "B"}]}
          ],
          "buttons": [
            {"id": "send", "label": "发送", "close": false, "validate": ["code"]},
            {"id": "ok", "label": "确定", "close": true}
          ]
        }
    """.trimIndent()

    @Test
    fun parse_fullOptions_allFields() {
        val parsed = parseDialogOptions(fullOptions, hasCallback = true)
        assertEquals("请输入验证码", parsed.title)
        assertEquals("站方要求验证", parsed.message)
        assertTrue(parsed.copyable)
        assertFalse(parsed.cancelable)
        assertEquals(3, parsed.inputs.size)
        assertEquals("text", parsed.inputs[0].type)
        assertTrue(parsed.inputs[0].required)
        assertEquals(4, parsed.inputs[0].minLength)
        assertEquals("sms", parsed.inputs[1].value)
        assertEquals(listOf("a"), parsed.inputs[2].value)
        assertEquals(2, parsed.buttons.size)
        assertFalse(parsed.buttons[0].close)
        assertEquals(setOf("code"), parsed.buttons[0].validate)
        assertTrue(parsed.buttons[1].close)
    }

    @Test
    fun parse_emptyOptions_defaults() {
        val parsed = parseDialogOptions("{}", hasCallback = false)
        assertEquals("", parsed.title)
        assertEquals("", parsed.message)
        assertFalse(parsed.copyable)
        assertTrue(parsed.cancelable)
        assertTrue(parsed.inputs.isEmpty())
        assertEquals(1, parsed.buttons.size)
        assertEquals("ok", parsed.buttons[0].id)
        assertEquals("确定", parsed.buttons[0].label)
        assertTrue(parsed.buttons[0].close)
    }

    @Test
    fun parse_duplicateInputName_throws() {
        try {
            parseDialogOptions(
                """{"inputs": [{"name": "a"}, {"name": "a"}]}""",
                hasCallback = false,
            )
            fail("重复输入框名应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("唯一"))
        }
    }

    @Test
    fun parse_unknownInputType_throws() {
        try {
            parseDialogOptions("""{"inputs": [{"name": "a", "type": "date"}]}""", hasCallback = false)
            fail("未知输入框类型应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("不支持"))
        }
    }

    @Test
    fun parse_fourButtons_throws() {
        try {
            parseDialogOptions(
                """{"buttons": [
                  {"id": "1", "label": "一"}, {"id": "2", "label": "二"},
                  {"id": "3", "label": "三"}, {"id": "4", "label": "四"}]}""",
                hasCallback = false,
            )
            fail("4 个按钮应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("1 到 3"))
        }
    }

    @Test
    fun parse_nonClosingButtonWithoutCallback_throws() {
        try {
            parseDialogOptions(
                """{"buttons": [{"id": "send", "label": "发送", "close": false}]}""",
                hasCallback = false,
            )
            fail("不关闭按钮无 callback 应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("callback"))
        }
    }

    @Test
    fun parse_selectValueNotInOptions_throws() {
        try {
            parseDialogOptions(
                """{"inputs": [{"name": "k", "type": "select", "value": "x",
                   "options": [{"value": "a", "label": "A"}]}]}""",
                hasCallback = false,
            )
            fail("select 值不在 options 里应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("不在 options"))
        }
    }

    @Test
    fun parse_nonBooleanCancelable_throws() {
        try {
            parseDialogOptions("""{"cancelable": "yes"}""", hasCallback = false)
            fail("cancelable 非布尔应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("布尔值"))
        }
    }

    @Test
    fun parse_badImage_throws() {
        try {
            parseDialogOptions("""{"image": "https://example.com/a.png"}""", hasCallback = false)
            fail("image 非 data URI 应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("data URI"))
        }
    }

    // ---- 结果事件与校验 ----

    @Test
    fun resultEvent_textSelectMulti() {
        val state = initialDialogState(parseDialogOptions(fullOptions, hasCallback = true))
        val updated = state.copy(
            inputs = state.inputs.map {
                when (it.def.name) {
                    "code" -> it.copy(text = "1234")
                    "kind" -> it.copy(text = "mail")
                    "tags" -> it.copy(checked = listOf("a", "b"))
                    else -> it
                }
            },
        )
        val event = JSONObject(buildDialogResultEvent(updated, "ok"))
        assertEquals("ok", event.getString("button"))
        val values = event.getJSONObject("values")
        assertEquals("1234", values.getString("code"))
        assertEquals("mail", values.getString("kind"))
        assertEquals(2, values.getJSONArray("tags").length())
        assertEquals("b", values.getJSONArray("tags").getString(1))
    }

    @Test
    fun validate_requiredEmpty_minLength_multiMin() {
        val state = initialDialogState(parseDialogOptions(fullOptions, hasCallback = true))
        val button = state.buttons.first { it.def.id == "send" }.def
        val errors = validateDialogInputs(state, button)
        assertEquals("必填", errors["code"])
        assertFalse(errors.containsKey("kind"))
        assertFalse(errors.containsKey("tags"))
        val filled = state.copy(
            inputs = state.inputs.map { if (it.def.name == "code") it.copy(text = "12") else it },
        )
        assertEquals("至少 4 个字符", validateDialogInputs(filled, button)["code"])
    }

    // ---- patch 应用 ----

    @Test
    fun patch_messageValuesErrors_closeGate() {
        val state = initialDialogState(parseDialogOptions(fullOptions, hasCallback = true))
        val (patched, close) = applyDialogPatch(
            state,
            JSONObject("""{"message": "已发送，请查收", "values": {"code": "9999"}, "errors": {"code": "验证码不对"}}"""),
        )
        assertEquals("已发送，请查收", patched.message)
        assertEquals("9999", patched.inputs.first { it.def.name == "code" }.text)
        assertEquals("验证码不对", patched.inputs.first { it.def.name == "code" }.error)
        assertFalse("有未清掉的错时不能关框", close)
        val (cleared, close2) = applyDialogPatch(patched, JSONObject("""{"errors": {"code": null}}"""))
        assertNull(cleared.inputs.first { it.def.name == "code" }.error)
        assertTrue("错清掉后 patch 默认 close=true，可以关框", close2)
    }

    @Test
    fun patch_unknownInput_throws() {
        val state = initialDialogState(parseDialogOptions(fullOptions, hasCallback = true))
        try {
            applyDialogPatch(state, JSONObject("""{"values": {"nope": "x"}}"""))
            fail("patch 引用不存在的输入框应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("不存在"))
        }
    }

    // ---- Dialog.show：主线程守卫 / 无回调 / 超时 / 回调回传 ----

    @Test
    fun isMainThread_jvmTestThread_false() {
        // JVM 单测没有 Looper：守卫不误拦工作线程；真机主线程调 show()
        // 仍抛 IllegalStateException（见 Dialog.isMainThread 注释）。
        assertFalse(Dialog.isMainThread())
    }

    @Test
    fun show_noHandler_throwsUnsupported() {
        Runtime.setDialog(null)
        try {
            Dialog().show(JSONObject("""{"title": "t"}"""))
            fail("未安装 setDialog 时应抛错")
        } catch (e: UnsupportedOperationException) {
            assertTrue(e.message!!.contains("Dialog requires a compatible App"))
        }
    }

    @Test
    fun show_fakeHandler_returnsResult() {
        Runtime.setDialog(
            BiFunction { _, _ ->
                CompletableFuture.completedFuture("""{"button": "ok", "values": {"code": "1234"}}""")
            },
        )
        val result = Dialog().show(JSONObject("""{"title": "t", "inputs": [{"name": "code"}]}"""))
        assertEquals("ok", result!!.getString("button"))
        assertEquals("1234", result.getJSONObject("values").getString("code"))
    }

    @Test
    fun show_neverCompletingHandler_timesOut() {
        Dialog.TIMEOUT_MS = 200L
        Runtime.setDialog(BiFunction { _, _ -> CompletableFuture<String>() })
        try {
            Dialog().show(JSONObject("""{"title": "t"}"""))
            fail("300 秒（测试里 200 毫秒）无操作应超时")
        } catch (e: TimeoutException) {
            assertTrue(e.message!!.contains("弹窗等待超时"))
        }
    }

    @Test
    fun show_callbackRoundTrip_patchReturned() {
        // 假 App 侧：收到 callback 后在另一线程上调它（蜘蛛回调在蜘蛛
        // 线程上经 BlockingQueue 泵跑），patch 回来后关框回传结果。
        Runtime.setDialog(
            BiFunction { _, callbackFn ->
                val result = CompletableFuture<String>()
                Thread {
                    try {
                        val patch = callbackFn
                            ?.apply("""{"button": "send", "values": {"code": "1"}}""")
                            ?.get(5, TimeUnit.SECONDS)
                        assertEquals("ok", JSONObject(patch!!).getString("message"))
                        result.complete("""{"button": "send", "values": {"code": "1"}}""")
                    } catch (e: Exception) {
                        result.completeExceptionally(e)
                    }
                }.start()
                result
            },
        )
        val result = Dialog().show(
            JSONObject(fullOptions),
            Dialog.Callback { event ->
                assertEquals("send", event.getString("button"))
                JSONObject("""{"message": "ok", "close": true}""")
            },
        )
        assertEquals("send", result!!.getString("button"))
    }

    @Test
    fun show_cancelledByClose_throws() {
        val gate = CompletableFuture<String>()
        Runtime.setDialog(BiFunction { _, _ -> gate })
        val dialog = Dialog()
        val worker = Thread {
            try {
                dialog.show(JSONObject("""{"title": "t"}"""))
                fail("close() 取消后 show 应抛错")
            } catch (_: Exception) {
                // 取消后抛 CancellationException 或 InterruptedException 都算收尾，不悬空。
            }
        }
        worker.start()
        Thread.sleep(300)
        dialog.close()
        worker.join(5_000)
        assertFalse("show 线程必须在 close 后退出，不能卡死", worker.isAlive)
    }

    // ---- DialogHost：无 UI 的宿主编排 ----

    @Test
    fun host_showThenButton_completesWithResult() {
        val future = DialogHost.show(
            """{"title": "t", "inputs": [{"name": "code", "label": "验证码"}], "buttons": [{"id": "ok", "label": "确定"}]}""",
            null,
        )
        val prompt = DialogHost.prompt.value
        assertTrue("show 后应有 prompt 上屏", prompt != null)
        DialogHost.onButton(prompt!!.id, "ok")
        val result = JSONObject(future.get(5, TimeUnit.SECONDS))
        assertEquals("ok", result.getString("button"))
        assertEquals("", result.getJSONObject("values").getString("code"))
        assertNull("完成后 prompt 应清空", DialogHost.prompt.value)
    }

    @Test
    fun host_dismiss_completesNull() {
        val future = DialogHost.show("""{"title": "t"}""", null)
        val prompt = DialogHost.prompt.value!!
        DialogHost.onDismiss(prompt.id)
        assertNull(future.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun host_buttonValidationBlocksEmptyRequired() {
        val future = DialogHost.show(
            """{"title": "t", "inputs": [{"name": "code", "required": true}],
               "buttons": [{"id": "ok", "label": "确定", "validate": ["code"]}]}""",
            null,
        )
        val prompt = DialogHost.prompt.value!!
        DialogHost.onButton(prompt.id, "ok")
        Thread.sleep(200)
        assertFalse("必填未填时按钮不能关框", future.isDone)
        assertEquals(
            "必填",
            DialogHost.prompt.value!!.state.value.inputs.first { it.def.name == "code" }.error,
        )
        DialogHost.updateValue(prompt.id, "code", "1234")
        DialogHost.onButton(prompt.id, "ok")
        assertEquals("ok", JSONObject(future.get(5, TimeUnit.SECONDS)).getString("button"))
    }

    @Test
    fun host_nonClosingButton_runsCallbackAndAppliesPatch() {
        val future = DialogHost.show(
            fullOptions,
            Function { event ->
                assertEquals("send", JSONObject(event).getString("button"))
                CompletableFuture.completedFuture("""{"message": "已发送", "close": true}""")
            },
        )
        val prompt = DialogHost.prompt.value!!
        DialogHost.updateValue(prompt.id, "code", "1234")
        DialogHost.onButton(prompt.id, "send")
        val result = JSONObject(future.get(5, TimeUnit.SECONDS))
        assertEquals("send", result.getString("button"))
        assertEquals("1234", result.getJSONObject("values").getString("code"))
    }

    @Test
    fun host_timeout_completesExceptionally() {
        Dialog.TIMEOUT_MS = 200L
        val future = DialogHost.show("""{"title": "t"}""", null)
        try {
            future.get(5, TimeUnit.SECONDS)
            fail("300 秒（测试里 200 毫秒）无操作应超时")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is TimeoutException)
            assertTrue(e.cause!!.message!!.contains("弹窗等待超时"))
        }
    }

    @Test
    fun host_badOptions_futureFailsFast() {
        val future = DialogHost.show("""{"inputs": [{"name": "a"}, {"name": "a"}]}""", null)
        try {
            future.get(5, TimeUnit.SECONDS)
            fail("非法 options 应让 future 直接失败，不弹框")
        } catch (e: ExecutionException) {
            assertTrue(e.cause is IllegalArgumentException)
        }
        assertNull(DialogHost.prompt.value)
    }

    @Test
    fun host_queue_secondWaitsForFirst() {
        val first = DialogHost.show("""{"title": "first"}""", null)
        val second = DialogHost.show("""{"title": "second"}""", null)
        val firstPrompt = DialogHost.prompt.value!!
        assertEquals("first", firstPrompt.state.value.title)
        DialogHost.onDismiss(firstPrompt.id)
        assertNull(first.get(5, TimeUnit.SECONDS))
        val secondPrompt = DialogHost.prompt.value
        assertTrue("第一个完成后第二个才上屏", secondPrompt != null)
        assertEquals("second", secondPrompt!!.state.value.title)
        DialogHost.onDismiss(secondPrompt.id)
        assertNull(second.get(5, TimeUnit.SECONDS))
    }
}
