package com.ayu.video

import com.github.catvod.Runtime
import com.github.catvod.crawler.Spider
import com.github.catvod.net.Net
import com.github.catvod.net.NetOptions
import com.github.catvod.net.OkHttp
import com.github.catvod.utils.Dialog
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiFunction
import java.util.function.Supplier
import kotlin.concurrent.thread

/**
 * v1.0.72 JAR-1/JAR-2/JAR-4/JAR-5/JAR-6：jar 蜘蛛宿主补齐的单测。
 * - Net.webSocket/socketAsync：对本地最小 WebSocket 服务端（ServerSocket
 *   手写握手 + 一帧文本）验首条消息即完成、code 101；另验连接失败、
 *   无消息超时、取消 Future 即取消交换三条失败/取消路径。
 * - Net.invalidateCache：条件失效（值相等才清、值不等不动、不存在的
 *   key 按 FongMi 语义分 expected 为空/非空）。
 * - Spider.proxy(boolean)/proxy()/proxyLocal(Map)/client()：标志位存取、
 *   proxyLocal 默认 null、client() 即共享 OkHttp.client()。
 * - Spider.danmaku：与 FongMi 一致抛 UnsupportedOperationException
 *   （JAR-6 对齐的含义就是方法存在且行为与 FongMi 一致；播放器弹幕
 *   显示按用户要求不做，本项不测显示）。
 * JAR-3 Dialog.show（G 的共享 dialog 通道已通后的核验，实现员 E2）：
 *   结果 JSON 原样回、取消回 null、非法 options 抛错、主线程守卫、
 *   超时、close() 取消、callback 事件/patch 往返、回调抛错见真实原因、
 *   Spider.dialog 委托、端到端（Spider → Dialog.show → Runtime.dialog
 *   → DialogHost.show → 按钮/patch → 结果）。
 * 注意：Runtime.dialog 与 Dialog.TIMEOUT_MS 是全局可变状态，本类
 * 每个用到 Dialog 的测试都在 finally/@After 里恢复（setDialog(null)、
 * TIMEOUT_MS 回 300 秒、清掉残留 prompt），不污染别的测试类。
 */
class Fix72JarTest {

    @After
    fun restoreDialogGlobals() {
        Runtime.setDialog(null)
        DialogHost.prompt.value?.let { DialogHost.onDismiss(it.id) }
    }

    // ---------- 本地最小 WebSocket 服务端 ----------

    /**
     * 只服务一次连接：读 Upgrade 握手、回 101；sendMessage 非空时发一帧
     * 文本后等 300ms 再关连接，为空时握手后只等客户端关闭（读到 EOF 或
     * 15 秒读超时）。handshookAtMs/closedAtMs 供测试同步与断言。
     */
    private class WsServer(private val sendMessage: String?) {
        private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = server.localPort
        val handshookAtMs = AtomicLong(-1)
        val closedAtMs = AtomicLong(-1)

        init {
            thread(isDaemon = true, name = "fix72-ws-server") { run() }
        }

        fun stop() {
            try {
                server.close()
            } catch (_: Exception) {
            }
        }

        private fun run() {
            try {
                val socket = server.accept()
                socket.soTimeout = 15_000
                socket.use { s ->
                    val input = s.getInputStream()
                    val reader = BufferedReader(InputStreamReader(input, Charsets.UTF_8))
                    var key: String? = null
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        if (line.startsWith("Sec-WebSocket-Key:", ignoreCase = true)) {
                            key = line.substringAfter(":").trim()
                        }
                    }
                    val accept = Base64.getEncoder().encodeToString(
                        MessageDigest.getInstance("SHA-1")
                            .digest("${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray(Charsets.UTF_8))
                    )
                    val out = s.getOutputStream()
                    out.write(
                        ("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n")
                            .toByteArray(Charsets.UTF_8)
                    )
                    out.flush()
                    handshookAtMs.set(System.currentTimeMillis())
                    if (sendMessage != null) {
                        val payload = sendMessage.toByteArray(Charsets.UTF_8)
                        val frame = ByteArray(2 + payload.size)
                        frame[0] = 0x81.toByte()
                        frame[1] = payload.size.toByte()
                        payload.copyInto(frame, 2)
                        out.write(frame)
                        out.flush()
                        Thread.sleep(300)
                    } else {
                        try {
                            val buf = ByteArray(1024)
                            while (true) {
                                if (input.read(buf) < 0) break
                            }
                        } catch (_: SocketTimeoutException) {
                        }
                    }
                    closedAtMs.set(System.currentTimeMillis())
                }
            } catch (_: Exception) {
            } finally {
                try {
                    server.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun closedPort(): Int {
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { return it.localPort }
    }

    // ---------- JAR-2 invalidateCache ----------

    @Test
    fun invalidateCache_conditional() {
        val net = Net()
        try {
            assertEquals("v1", net.cached("k72", Supplier { "v1" }))
            assertFalse("值不等时不得清缓存", net.invalidateCache("k72", "other"))
            assertEquals("v1", net.peek("k72"))
            assertTrue("值相等时应清掉并返回 true", net.invalidateCache("k72", "v1"))
            assertNull(net.peek("k72"))
            assertFalse("不存在的 key + 非空 expected 应返回 false", net.invalidateCache("k72-missing", "v1"))
            assertTrue("不存在的 key + null expected 按 FongMi 语义返回 true", net.invalidateCache("k72-missing", null))
        } finally {
            net.close()
        }
    }

    // ---------- JAR-1 webSocket / socketAsync ----------

    @Test
    fun webSocket_firstMessageWins_code101() {
        val server = WsServer("hello-ws")
        val net = Net()
        try {
            val resultRef = AtomicReference<Net.Result>()
            val latch = CountDownLatch(1)
            net.webSocket(
                "ws://127.0.0.1:${server.port}/x",
                NetOptions.from("{\"timeout\":5000}")
            ) { result ->
                resultRef.set(result)
                latch.countDown()
            }
            assertTrue("webSocket 回调应在 10 秒内触发", latch.await(10, TimeUnit.SECONDS))
            val result = resultRef.get()
            assertNotNull(result)
            assertNull("首条消息应成功、无 error，实际 error=${result.error}", result.error)
            assertEquals(101, result.code)
            assertEquals("hello-ws", result.text())
        } finally {
            net.close()
            server.stop()
        }
    }

    @Test
    fun socketAsync_firstMessageWins_code101() {
        val server = WsServer("hello-ws")
        val net = Net()
        try {
            val future = net.socketAsync(
                "ws://127.0.0.1:${server.port}/x",
                NetOptions.from("{\"timeout\":5000}")
            )
            val result = future.get(10, TimeUnit.SECONDS)
            assertNotNull(result)
            assertNull("首条消息应成功、无 error，实际 error=${result.error}", result.error)
            assertEquals(101, result.code)
            assertEquals("hello-ws", result.text())
        } finally {
            net.close()
            server.stop()
        }
    }

    @Test
    fun webSocket_connectFailure_reportsFailureResult() {
        val net = Net()
        try {
            val resultRef = AtomicReference<Net.Result>()
            val latch = CountDownLatch(1)
            net.webSocket(
                "ws://127.0.0.1:${closedPort()}/x",
                NetOptions.from("{\"timeout\":2000}")
            ) { result ->
                resultRef.set(result)
                latch.countDown()
            }
            assertTrue("连接失败也应调一次 complete", latch.await(10, TimeUnit.SECONDS))
            val result = resultRef.get()
            assertNotNull(result)
            assertNotNull("连接失败时 error 不得为空", result.error)
        } finally {
            net.close()
        }
    }

    @Test
    fun socketAsync_noMessage_deadlineReportsFailure() {
        val server = WsServer(null)
        val net = Net()
        try {
            val future = net.socketAsync(
                "ws://127.0.0.1:${server.port}/x",
                NetOptions.from("{\"timeout\":1500}")
            )
            val result = future.get(10, TimeUnit.SECONDS)
            assertNotNull(result)
            assertNotNull("握手后 1500ms 无消息应按超时失败", result.error)
        } finally {
            net.close()
            server.stop()
        }
    }

    @Test
    fun socketAsync_cancel_cancelsExchange() {
        val server = WsServer(null)
        val net = Net()
        try {
            val future = net.socketAsync(
                "ws://127.0.0.1:${server.port}/x",
                NetOptions.from("{\"timeout\":30000}")
            )
            val deadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < deadline && server.handshookAtMs.get() < 0) {
                Thread.sleep(50)
            }
            assertTrue("握手应在 5 秒内完成", server.handshookAtMs.get() > 0)
            assertTrue(future.cancel(true))
            assertTrue(future.isCancelled)
            val closedDeadline = System.currentTimeMillis() + 5000
            while (System.currentTimeMillis() < closedDeadline && server.closedAtMs.get() < 0) {
                Thread.sleep(50)
            }
            assertTrue("取消 Future 后服务端应在 5 秒内看到连接关闭", server.closedAtMs.get() > 0)
        } finally {
            net.close()
            server.stop()
        }
    }

    // ---------- JAR-4 / JAR-5 / JAR-6 Spider ----------

    private class TestSpider72 : Spider()

    @Test
    fun spider_proxy_flag_roundTrip() {
        val spider = TestSpider72()
        assertFalse("proxy 标志位默认应为 false", spider.proxy())
        assertSame("proxy(boolean) 应返回 this 供链式调用", spider, spider.proxy(true))
        assertTrue(spider.proxy())
        spider.proxy(false)
        assertFalse(spider.proxy())
    }

    @Test
    fun spider_proxyLocal_defaultNull() {
        val spider = TestSpider72()
        assertNull("proxyLocal 默认应返回 null（与官方一致）", spider.proxyLocal(emptyMap()))
        assertNull(spider.proxyLocal(null))
    }

    @Test
    fun spider_client_returnsSharedClient() {
        val spider = TestSpider72()
        assertNotNull(spider.client())
        assertSame("client() 应返回共享 OkHttp.client()", OkHttp.client(), spider.client())
    }

    @Test
    fun spider_danmaku_throwsLikeFongMi() {
        val spider = TestSpider72()
        try {
            spider.danmaku("id") {}
            fail("danmaku 应抛 UnsupportedOperationException（与 FongMi 一致），不得假装成功")
        } catch (e: UnsupportedOperationException) {
            assertTrue(e.message!!.contains("danmaku", ignoreCase = true))
        }
    }

    // ---------- JAR-3 Dialog.show（实现员 E2：核验 G 的共享 dialog 通道） ----------

    @Test
    fun dialog3_show_returnsResultJsonVerbatim() {
        val seenOptions = AtomicReference<String>()
        Runtime.setDialog(
            BiFunction { options, _ ->
                seenOptions.set(options)
                CompletableFuture.completedFuture("""{"button": "ok", "values": {"code": "1234"}}""")
            },
        )
        val options = JSONObject("""{"title": "t", "inputs": [{"name": "code", "label": "验证码"}]}""")
        val result = Dialog().show(options)
        assertNotNull(result)
        assertEquals("ok", result!!.getString("button"))
        assertEquals("1234", result.getJSONObject("values").getString("code"))
        val passed = JSONObject(seenOptions.get())
        assertEquals("t", passed.getString("title"))
        assertEquals("code", passed.getJSONArray("inputs").getJSONObject(0).getString("name"))
    }

    @Test
    fun dialog3_show_cancelReturnsNull() {
        Runtime.setDialog(
            BiFunction { _, _ -> CompletableFuture<String>().also { it.complete(null) } },
        )
        val result = Dialog().show(JSONObject("""{"title": "t"}"""))
        assertNull("用户取消时 show 应返回 null", result)
    }

    @Test
    fun dialog3_show_nullOptionsThrows() {
        // 注意：Kotlin 里 `null as JSONObject` 会在 cast 处先抛 NPE，
        // 根本到不了 show()；必须用可空变量把 null 传给 Java 平台类型参数。
        val options: JSONObject? = null
        try {
            Dialog().show(options)
            fail("options 为 null 应抛 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("required"))
        }
    }

    @Test
    fun dialog3_show_illegalOptionsThrows() {
        // 真实后端 DialogHost.show：解析失败让 future 以
        // IllegalArgumentException 完成；Dialog.show 拆开
        // ExecutionException 原样抛给蜘蛛。
        Runtime.setDialog(BiFunction { options, callback -> DialogHost.show(options, callback) })
        try {
            Dialog().show(JSONObject("""{"inputs": [{"name": "a"}, {"name": "a"}]}"""))
            fail("非法 options（重复输入框名）应抛 IllegalArgumentException")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("唯一"))
        }
        assertNull("非法 options 不应弹框", DialogHost.prompt.value)
    }

    @Test
    fun dialog3_show_noHandlerThrowsUnsupported() {
        Runtime.setDialog(null)
        try {
            Dialog().show(JSONObject("""{"title": "t"}"""))
            fail("未安装 setDialog 时应抛 UnsupportedOperationException")
        } catch (e: UnsupportedOperationException) {
            assertTrue(e.message!!.contains("compatible App"))
        }
    }

    @Test
    fun dialog3_mainThreadGuard_workerThreadNotBlocked() {
        // JVM 单测没有 Looper：isMainThread() 恒 false，守卫不误拦工作线程；
        // 真机主线程调 show() 抛 IllegalStateException 的正向分支只能真机验
        // （见 Dialog.isMainThread 注释）。
        assertFalse(Dialog.isMainThread())
        Runtime.setDialog(
            BiFunction { _, _ -> CompletableFuture.completedFuture("""{"button": "ok", "values": {}}""") },
        )
        val result = Dialog().show(JSONObject("""{"title": "t"}"""))
        assertEquals("ok", result!!.getString("button"))
    }

    @Test
    fun dialog3_show_timeoutThrows() {
        Dialog.TIMEOUT_MS = 200L
        try {
            Runtime.setDialog(BiFunction { _, _ -> CompletableFuture<String>() })
            try {
                Dialog().show(JSONObject("""{"title": "t"}"""))
                fail("无操作应超时抛 TimeoutException")
            } catch (e: TimeoutException) {
                assertTrue(e.message!!.contains("弹窗等待超时"))
            }
        } finally {
            Dialog.TIMEOUT_MS = 300_000L
        }
    }

    @Test
    fun dialog3_close_cancelsPendingShow() {
        Runtime.setDialog(BiFunction { _, _ -> CompletableFuture<String>() })
        val dialog = Dialog()
        val thrown = AtomicReference<Throwable>()
        val worker = thread(name = "fix72-dialog3-close") {
            try {
                dialog.show(JSONObject("""{"title": "t"}"""))
                thrown.set(AssertionError("close() 后 show 应抛错，不得假装返回"))
            } catch (e: Throwable) {
                thrown.set(e)
            }
        }
        Thread.sleep(300)
        assertTrue("show 应仍在等（future 永不完成）", worker.isAlive)
        dialog.close()
        worker.join(5_000)
        assertFalse("close() 后 show 线程必须退出，不能卡死", worker.isAlive)
        val error = thrown.get()
        assertTrue("close() 取消应抛 CancellationException，实际=${error?.javaClass?.name}", error is CancellationException)
    }

    @Test
    fun dialog3_callback_eventAndPatchRoundTrip() {
        val callbackThread = AtomicReference<Thread>()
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
            JSONObject("""{"title": "t", "inputs": [{"name": "code"}], "buttons": [{"id": "send", "label": "发送", "close": false}]}"""),
            Dialog.Callback { event ->
                callbackThread.set(Thread.currentThread())
                assertEquals("send", event.getString("button"))
                assertEquals("1", event.getJSONObject("values").getString("code"))
                JSONObject("""{"message": "ok", "close": true}""")
            },
        )
        assertEquals("send", result!!.getString("button"))
        assertSame("蜘蛛回调应在调用 show 的蜘蛛线程上跑（BlockingQueue 泵）", Thread.currentThread(), callbackThread.get())
    }

    @Test
    fun dialog3_callbackError_propagatesRealCause() {
        // 真实链路：回调抛错 → DialogHost 的 .get() 再包一层
        // ExecutionException → Dialog.show 必须拆到底，蜘蛛看到真实原因
        // （见 Dialog.java 头注释的承诺），不是包了一层的 ExecutionException。
        Runtime.setDialog(BiFunction { options, callback -> DialogHost.show(options, callback) })
        val spider = TestSpider72()
        val thrown = AtomicReference<Throwable>()
        val worker = thread(name = "fix72-dialog3-cberr") {
            try {
                spider.dialog(
                    JSONObject(
                        """{"title": "t", "inputs": [{"name": "code", "required": true}],
                           "buttons": [{"id": "send", "label": "发送", "close": false, "validate": ["code"]}]}""",
                    ),
                    Dialog.Callback { throw IllegalStateException("spider boom") },
                )
                thrown.set(AssertionError("回调抛错后 dialog 应抛错"))
            } catch (e: Throwable) {
                thrown.set(e)
            }
        }
        try {
            val prompt = waitForPrompt(5_000)
            assertNotNull("弹窗应在 5 秒内上屏", prompt)
            DialogHost.updateValue(prompt!!.id, "code", "1234")
            DialogHost.onButton(prompt.id, "send")
            worker.join(10_000)
            assertFalse("回调抛错后 show 线程必须退出", worker.isAlive)
            val error = thrown.get()
            assertTrue("回调抛错应让蜘蛛看到真实原因 IllegalStateException，实际=${error?.javaClass?.name}: ${error?.message}", error is IllegalStateException)
            assertTrue(error!!.message!!.contains("spider boom"))
        } finally {
            DialogHost.prompt.value?.let { DialogHost.onDismiss(it.id) }
            spider.closeDialog()
            worker.join(5_000)
        }
    }

    @Test
    fun dialog3_spiderDialog_delegatesToShow() {
        val seenOptions = AtomicReference<String>()
        Runtime.setDialog(
            BiFunction { options, _ ->
                seenOptions.set(options)
                CompletableFuture.completedFuture("""{"button": "ok", "values": {"code": "7777"}}""")
            },
        )
        val spider = TestSpider72()
        val result = spider.dialog(JSONObject("""{"title": "t", "inputs": [{"name": "code"}]}"""))
        assertNotNull(result)
        assertEquals("ok", result!!.getString("button"))
        assertEquals("7777", result.getJSONObject("values").getString("code"))
        assertEquals("t", JSONObject(seenOptions.get()).getString("title"))
    }

    @Test
    fun dialog3_spiderDialog_withCallback_roundTrip() {
        Runtime.setDialog(
            BiFunction { _, callbackFn ->
                val result = CompletableFuture<String>()
                Thread {
                    try {
                        val patch = callbackFn
                            ?.apply("""{"button": "send", "values": {"code": "2"}}""")
                            ?.get(5, TimeUnit.SECONDS)
                        assertEquals("ok", JSONObject(patch!!).getString("message"))
                        result.complete("""{"button": "send", "values": {"code": "2"}}""")
                    } catch (e: Exception) {
                        result.completeExceptionally(e)
                    }
                }.start()
                result
            },
        )
        val spider = TestSpider72()
        val result = spider.dialog(
            JSONObject("""{"title": "t", "inputs": [{"name": "code"}], "buttons": [{"id": "send", "label": "发送", "close": false}]}"""),
            Dialog.Callback { event ->
                assertEquals("send", event.getString("button"))
                JSONObject("""{"message": "ok", "close": true}""")
            },
        )
        assertEquals("send", result!!.getString("button"))
    }

    @Test
    fun dialog3_spiderCloseDialog_cancelsPending() {
        Runtime.setDialog(BiFunction { _, _ -> CompletableFuture<String>() })
        val spider = TestSpider72()
        val thrown = AtomicReference<Throwable>()
        val worker = thread(name = "fix72-dialog3-spider-close") {
            try {
                spider.dialog(JSONObject("""{"title": "t"}"""))
                thrown.set(AssertionError("closeDialog() 后 dialog 应抛错"))
            } catch (e: Throwable) {
                thrown.set(e)
            }
        }
        Thread.sleep(300)
        assertTrue("dialog 应仍在等（future 永不完成）", worker.isAlive)
        spider.closeDialog()
        worker.join(5_000)
        assertFalse("closeDialog() 后蜘蛛线程必须退出", worker.isAlive)
        val error = thrown.get()
        assertTrue("应抛 CancellationException，实际=${error?.javaClass?.name}", error is CancellationException)
    }

    @Test
    fun dialog3_hostBacked_endToEnd() {
        // 全链路：Spider.dialog → Dialog.show → Runtime.dialog →
        // DialogHost.show → 填值 → 不关闭按钮 → 蜘蛛回调回 patch 关框 → 结果。
        Runtime.setDialog(BiFunction { options, callback -> DialogHost.show(options, callback) })
        val spider = TestSpider72()
        val resultRef = AtomicReference<JSONObject>()
        val thrown = AtomicReference<Throwable>()
        val worker = thread(name = "fix72-dialog3-e2e") {
            try {
                val result = spider.dialog(
                    JSONObject(
                        """{"title": "请输入验证码",
                           "inputs": [{"name": "code", "label": "验证码", "required": true, "minLength": 4}],
                           "buttons": [{"id": "send", "label": "发送", "close": false, "validate": ["code"]},
                                       {"id": "ok", "label": "确定", "close": true}]}""",
                    ),
                    Dialog.Callback { event ->
                        assertEquals("send", event.getString("button"))
                        assertEquals("1234", event.getJSONObject("values").getString("code"))
                        JSONObject("""{"message": "已发送，请查收", "close": true}""")
                    },
                )
                resultRef.set(result)
            } catch (e: Throwable) {
                thrown.set(e)
            }
        }
        try {
            val prompt = waitForPrompt(5_000)
            assertNotNull("弹窗应在 5 秒内上屏", prompt)
            DialogHost.updateValue(prompt!!.id, "code", "1234")
            DialogHost.onButton(prompt.id, "send")
            worker.join(10_000)
            assertFalse("show 应在按发送后返回", worker.isAlive)
            assertNull("show 不应抛错，实际=${thrown.get()}", thrown.get())
            val result = resultRef.get()
            assertNotNull(result)
            assertEquals("send", result!!.getString("button"))
            assertEquals("1234", result.getJSONObject("values").getString("code"))
            assertNull("完成后 prompt 应清空", DialogHost.prompt.value)
        } finally {
            DialogHost.prompt.value?.let { DialogHost.onDismiss(it.id) }
            spider.closeDialog()
            worker.join(5_000)
        }
    }

    /** 轮询 DialogHost.prompt，等上屏或超时返回 null（不抛，交给调用方断言）。 */
    private fun waitForPrompt(timeoutMs: Long): DialogHost.DialogPrompt? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val prompt = DialogHost.prompt.value
            if (prompt != null) return prompt
            Thread.sleep(50)
        }
        return DialogHost.prompt.value
    }
}
