package com.ayu.video

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.github.catvod.utils.Dialog as SpiderDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.function.Function

/**
 * v1.0.72：共享 dialog（弹窗）通道的 App 侧实现——py（PY-2）、JS（JS-3）、
 * jar（JAR-3）三路共用的唯一通道。
 *
 * 线路：蜘蛛调 Spider.dialog(options[, callback])
 *   → com.github.catvod.utils.Dialog.show()
 *   → Runtime.dialog(optionsJson, callbackFn)
 *   → DialogHost.show(optionsJson, callbackFn)（本文件）
 *   → 原生对话框（Compose Dialog）→ 用户选择
 *   → 结果 JSON 回传给蜘蛛线程。
 *
 * 形态约定（与 FongMi SpiderDialog 的 options 线路一致，不编造新形态）：
 * options 见 parseDialogOptions；结果见 buildDialogResultEvent；
 * 回调 patch 见 applyDialogPatch。完整 API 摘要在总协调员的汇报里，
 * C/D/E 三位实现员按那份摘要接线，不直接改本文件。
 *
 * openWeb 不走这里：JS 撞验证页要人工过时，走现有
 * ChallengeVerifier.verify(url, siteKey)（v1.0.67 的 WebView 验证流程）
 * 复用，不另起一套 WebView。
 */

// ---------------------------------------------------------------------------
// 纯逻辑：options 解析 / 校验 / patch 应用（不碰 Android UI，JVM 可单测）
// ---------------------------------------------------------------------------

/** 输入框下拉选项。 */
data class DialogChoice(val value: String, val label: String)

/** 单个输入框定义。type：text | textarea | phone | number | password | select | multiselect。 */
data class DialogInputDef(
    val name: String,
    val label: String,
    val type: String,
    val value: Any, // String，或 multiselect 的 List<String>
    val options: List<DialogChoice>,
    val required: Boolean,
    val minLength: Int,
    val maxLength: Int,
    val minItems: Int,
    val maxItems: Int,
    val helperText: String,
    val enabled: Boolean,
)

/** 单个按钮定义。close=false 的按钮按下去不关框，先跑蜘蛛回调拿 patch。 */
data class DialogButtonDef(
    val id: String,
    val label: String,
    val close: Boolean,
    val validate: Set<String>, // 要校验的输入框名；空表示全部
    val enabled: Boolean,
)

/** 解析后的 options 全貌。 */
data class ParsedDialog(
    val title: String,
    val message: String,
    val copyable: Boolean,
    val cancelable: Boolean,
    val qrcode: String?,
    val qrcodeSize: Int?,
    val image: String?,
    val inputs: List<DialogInputDef>,
    val buttons: List<DialogButtonDef>,
)

private val INPUT_TYPES = setOf("text", "textarea", "phone", "number", "password", "select", "multiselect")

private fun JSONObject.requireString(name: String): String {
    val v = get(name)
    require(v is String) { "弹窗 options 的 $name 必须是字符串" }
    return v
}

private fun JSONObject.optStrictString(name: String, default: String = ""): String {
    if (!has(name) || isNull(name)) return default
    return requireString(name)
}

private fun JSONObject.optStrictBoolean(name: String, default: Boolean): Boolean {
    if (!has(name) || isNull(name)) return default
    val v = get(name)
    require(v is Boolean) { "弹窗 options 的 $name 必须是布尔值" }
    return v
}

private fun JSONObject.optWholeNumber(name: String): Int? {
    if (!has(name) || isNull(name)) return null
    val v = get(name)
    require(v is Number && v.toDouble() == v.toInt().toDouble()) { "弹窗 options 的 $name 必须是整数" }
    return v.toInt()
}

/** 解析蜘蛛传来的 options JSON；字段形态不对直接抛 IllegalArgumentException（蜘蛛侧会看到真实原因）。 */
fun parseDialogOptions(json: String, hasCallback: Boolean): ParsedDialog {
    val root = try {
        JSONObject(json)
    } catch (e: JSONException) {
        throw IllegalArgumentException("弹窗 options 不是合法 JSON：${e.message}", e)
    }
    val title = root.optStrictString("title")
    val message = root.optStrictString("message")
    val copyable = root.optStrictBoolean("copyable", false)
    val cancelable = root.optStrictBoolean("cancelable", true)
    val qrcode = if (root.has("qrcode") && !root.isNull("qrcode")) {
        val v = root.requireString("qrcode")
        require(v.isNotBlank()) { "弹窗 qrcode 必须是非空字符串" }
        v
    } else {
        null
    }
    val qrcodeSize = root.optWholeNumber("qrcodeSize")?.also {
        require(it >= 1) { "弹窗 qrcodeSize 必须是 >= 1 的整数" }
    }
    val image = if (root.has("image") && !root.isNull("image")) {
        val v = root.requireString("image")
        if (v.isEmpty()) {
            null
        } else {
            require(v.startsWith("data:image/") && v.contains(";base64,")) { "弹窗 image 必须是 base64 图片 data URI" }
            v
        }
    } else {
        null
    }
    val inputs = parseDialogInputs(root)
    val buttons = parseDialogButtons(root, inputs.map { it.name }.toSet(), hasCallback)
    return ParsedDialog(title, message, copyable, cancelable, qrcode, qrcodeSize, image, inputs, buttons)
}

private fun parseDialogInputs(root: JSONObject): List<DialogInputDef> {
    if (!root.has("inputs") || root.isNull("inputs")) return emptyList()
    val arr = root.get("inputs")
    require(arr is JSONArray) { "弹窗 inputs 必须是数组" }
    val seen = mutableSetOf<String>()
    val out = ArrayList<DialogInputDef>()
    for (i in 0 until arr.length()) {
        val field = arr.get(i)
        require(field is JSONObject) { "弹窗 inputs[$i] 必须是对象" }
        val name = field.requireString("name")
        require(name.isNotBlank() && seen.add(name)) { "弹窗输入框 name 必须非空且唯一：$name" }
        val type = field.optStrictString("type", "text")
        require(type in INPUT_TYPES) { "不支持的弹窗输入框类型：$type" }
        val label = field.optStrictString("label", name)
        val helperText = field.optStrictString("helperText")
        val required = field.optStrictBoolean("required", false)
        val enabled = field.optStrictBoolean("enabled", true)
        val isMulti = type == "multiselect"
        val minLength = if (isMulti) 0 else field.optWholeNumber("minLength") ?: 0
        val maxLength = if (isMulti) Int.MAX_VALUE else field.optWholeNumber("maxLength") ?: Int.MAX_VALUE
        val minItems = if (isMulti) field.optWholeNumber("minItems") ?: 0 else 0
        val maxItems = if (isMulti) field.optWholeNumber("maxItems") ?: Int.MAX_VALUE else Int.MAX_VALUE
        require(minLength >= 0 && maxLength >= minLength) { "弹窗输入框 $name 的长度上下限非法" }
        require(minItems >= 0 && maxItems >= minItems) { "弹窗输入框 $name 的数量上下限非法" }
        val choices = if (type == "select" || isMulti) {
            require(field.has("options") && !field.isNull("options")) { "弹窗 select/multiselect 输入框 $name 缺少 options" }
            val opts = field.get("options")
            require(opts is JSONArray && opts.length() > 0) { "弹窗输入框 $name 的 options 必须是非空数组" }
            val values = mutableSetOf<String>()
            (0 until opts.length()).map { j ->
                val o = opts.get(j)
                require(o is JSONObject) { "弹窗输入框 $name 的 options[$j] 必须是对象" }
                val value = o.requireString("value")
                val optLabel = if (o.has("label") && !o.isNull("label")) o.requireString("label") else value
                require(value.isNotBlank() && values.add(value)) { "弹窗输入框 $name 的选项 value 必须非空且唯一：$value" }
                require(optLabel.isNotBlank()) { "弹窗输入框 $name 的选项 label 必须非空" }
                DialogChoice(value, optLabel)
            }
        } else {
            emptyList()
        }
        val value: Any = if (!field.has("value") || field.isNull("value")) {
            if (isMulti) emptyList<String>() else ""
        } else if (isMulti) {
            val v = field.get("value")
            require(v is JSONArray) { "弹窗 multiselect 输入框 $name 的 value 必须是字符串数组" }
            val picked = mutableSetOf<String>()
            (0 until v.length()).map { j ->
                val item = v.get(j)
                require(item is String && item.isNotEmpty() && picked.add(item)) { "弹窗 multiselect 输入框 $name 的 value 必须是非空不重复字符串" }
                require(choices.any { it.value == item }) { "弹窗 multiselect 输入框 $name 的 value 不在 options 里：$item" }
                item
            }
        } else {
            val v = field.requireString("value")
            if (choices.isNotEmpty()) {
                require(v.isEmpty() || choices.any { it.value == v }) { "弹窗 select 输入框 $name 的 value 不在 options 里：$v" }
            }
            v
        }
        out.add(DialogInputDef(name, label, type, value, choices, required, minLength, maxLength, minItems, maxItems, helperText, enabled))
    }
    return out
}

private fun parseDialogButtons(root: JSONObject, inputNames: Set<String>, hasCallback: Boolean): List<DialogButtonDef> {
    if (!root.has("buttons") || root.isNull("buttons")) {
        // 默认：一个确定按钮（id "ok"，关闭并校验全部输入框）；
        // 取消走返回/点框外的 dismiss 路径，结果为 null，不占按钮位。
        return listOf(DialogButtonDef("ok", "确定", close = true, validate = inputNames, enabled = true))
    }
    val arr = root.get("buttons")
    require(arr is JSONArray) { "弹窗 buttons 必须是数组" }
    require(arr.length() in 1..3) { "弹窗 buttons 只能有 1 到 3 个" }
    val ids = mutableSetOf<String>()
    return (0 until arr.length()).map { i ->
        val b = arr.get(i)
        require(b is JSONObject) { "弹窗 buttons[$i] 必须是对象" }
        val id = b.requireString("id")
        val label = b.requireString("label")
        require(id.isNotBlank() && ids.add(id)) { "弹窗按钮 id 必须非空且唯一：$id" }
        require(label.isNotBlank()) { "弹窗按钮 label 必须非空" }
        val close = b.optStrictBoolean("close", true)
        val enabled = b.optStrictBoolean("enabled", true)
        require(close || hasCallback) { "不关闭的弹窗按钮 $id 需要蜘蛛传 callback" }
        val validate = if (!b.has("validate") || b.isNull("validate")) {
            inputNames
        } else {
            val v = b.get("validate")
            require(v is JSONArray) { "弹窗按钮 $id 的 validate 必须是数组" }
            (0 until v.length()).map { j ->
                val name = v.get(j)
                require(name is String) { "弹窗按钮 $id 的 validate 必须是字符串数组" }
                require(name in inputNames) { "弹窗按钮 $id 的 validate 引用了不存在的输入框：$name" }
                name
            }.toSet()
        }
        DialogButtonDef(id, label, close, validate, enabled)
    }
}

/** 单个输入框的当前值（select：text 是选中的 value；multiselect：checked 是选中的 value 列表）。 */
data class DialogInputState(val def: DialogInputDef, val text: String, val checked: List<String>, val error: String?)

data class DialogButtonState(val def: DialogButtonDef, val busy: Boolean)

/** 弹窗在界面上的当前状态（不可变快照，patch 与用户输入都产出新快照进 StateFlow）。 */
data class DialogUiState(
    val title: String,
    val message: String,
    val copyable: Boolean,
    val cancelable: Boolean,
    val qrcode: String?,
    val image: String?,
    val inputs: List<DialogInputState>,
    val buttons: List<DialogButtonState>,
    val busy: Boolean,
)

fun initialDialogState(parsed: ParsedDialog): DialogUiState {
    val inputs = parsed.inputs.map { def ->
        when (def.value) {
            is List<*> -> DialogInputState(def, "", (def.value as List<*>).filterIsInstance<String>(), null)
            is String -> DialogInputState(def, def.value, emptyList(), null)
            else -> DialogInputState(def, "", emptyList(), null)
        }
    }
    return DialogUiState(
        title = parsed.title,
        message = parsed.message,
        copyable = parsed.copyable,
        cancelable = parsed.cancelable,
        qrcode = parsed.qrcode,
        image = parsed.image,
        inputs = inputs,
        buttons = parsed.buttons.map { DialogButtonState(it, busy = false) },
        busy = false,
    )
}

/** 校验一次按钮按下时要校验的输入框；返回 name → 错误文案（空表示全通过）。 */
fun validateDialogInputs(state: DialogUiState, button: DialogButtonDef): Map<String, String> {
    val errors = mutableMapOf<String, String>()
    for (input in state.inputs) {
        if (input.def.name !in button.validate) continue
        val def = input.def
        val length = if (def.type == "multiselect") input.checked.size else input.text.codePointCount(0, input.text.length)
        when {
            def.required && (if (def.type == "multiselect") input.checked.isEmpty() else input.text.isBlank()) ->
                errors[def.name] = "必填"
            length > 0 && length < if (def.type == "multiselect") def.minItems else def.minLength ->
                errors[def.name] = if (def.type == "multiselect") "至少选 ${def.minItems} 项" else "至少 ${def.minLength} 个字符"
            length > if (def.type == "multiselect") def.maxItems else def.maxLength ->
                errors[def.name] = if (def.type == "multiselect") "最多选 ${def.maxItems} 项" else "最多 ${def.maxLength} 个字符"
        }
    }
    return errors
}

/** 用户按下某按钮后回传给蜘蛛的结果事件 JSON：{"button": id, "values": {name: value}}。 */
fun buildDialogResultEvent(state: DialogUiState, buttonId: String): String {
    val values = JSONObject()
    for (input in state.inputs) {
        if (input.def.type == "multiselect") values.put(input.def.name, JSONArray(input.checked)) else values.put(input.def.name, input.text)
    }
    return JSONObject().put("button", buttonId).put("values", values).toString()
}

/**
 * 蜘蛛回调返回的 patch 应用到当前状态，返回（新状态，是否关框）。
 * patch 字段（全可选）：message / qrcode / image / values{name: string|[strings]} /
 * inputs[{name, enabled}] / buttons[{id, enabled}] / errors{name: 文案|null} / close。
 * close 默认 true（不是按钮的 close：patch 没写 close 时一律关框，
 * 见 Fix72DialogTest.patch_messageValuesErrors_closeGate）；errors 里
 * 还有未清掉的错时不关框（与 FongMi 一致）。注意：close=false 的按钮
 * 想多步不关框，patch 必须显写 "close": false，漏写就关框。
 */
fun applyDialogPatch(state: DialogUiState, patch: JSONObject): Pair<DialogUiState, Boolean> {
    var next = state.copy(busy = false, buttons = state.buttons.map { it.copy(busy = false) })
    if (patch.has("message") && !patch.isNull("message")) {
        next = next.copy(message = patch.requireString("message"))
    }
    if (patch.has("qrcode") && !patch.isNull("qrcode")) {
        val v = patch.requireString("qrcode")
        require(v.isNotBlank()) { "弹窗 patch 的 qrcode 必须是非空字符串" }
        next = next.copy(qrcode = v)
    }
    if (patch.has("image") && !patch.isNull("image")) {
        val v = patch.requireString("image")
        if (v.isEmpty()) {
            next = next.copy(image = null)
        } else {
            require(v.startsWith("data:image/") && v.contains(";base64,")) { "弹窗 patch 的 image 必须是 base64 图片 data URI" }
            next = next.copy(image = v)
        }
    }
    if (patch.has("values") && !patch.isNull("values")) {
        val values = patch.get("values")
        require(values is JSONObject) { "弹窗 patch 的 values 必须是对象" }
        val updates = mutableMapOf<String, Any>()
        val names = values.keys()
        while (names.hasNext()) {
            val name = names.next()
            val input = next.inputs.firstOrNull { it.def.name == name }
                ?: throw IllegalArgumentException("弹窗 patch 引用了不存在的输入框：$name")
            val v = values.get(name)
            if (input.def.type == "multiselect") {
                require(v is JSONArray) { "弹窗 patch 里 multiselect 输入框 $name 的值必须是字符串数组" }
                val picked = (0 until v.length()).map { j ->
                    val item = v.get(j)
                    require(item is String && input.def.options.any { it.value == item }) { "弹窗 patch 里 multiselect 输入框 $name 的值不在 options 里：$item" }
                    item
                }
                updates[name] = picked
            } else {
                require(v is String) { "弹窗 patch 里输入框 $name 的值必须是字符串" }
                if (input.def.options.isNotEmpty()) {
                    require(v.isEmpty() || input.def.options.any { it.value == v }) { "弹窗 patch 里 select 输入框 $name 的值不在 options 里：$v" }
                }
                updates[name] = v
            }
        }
        next = next.copy(
            inputs = next.inputs.map { input ->
                val u = updates[input.def.name] ?: return@map input
                if (u is List<*>) input.copy(checked = u.filterIsInstance<String>(), error = null) else input.copy(text = u as String, error = null)
            },
        )
    }
    if (patch.has("inputs") && !patch.isNull("inputs")) {
        val arr = patch.get("inputs")
        require(arr is JSONArray) { "弹窗 patch 的 inputs 必须是数组" }
        val enabledByName = mutableMapOf<String, Boolean>()
        for (i in 0 until arr.length()) {
            val entry = arr.get(i)
            require(entry is JSONObject) { "弹窗 patch 的 inputs[$i] 必须是对象" }
            val name = entry.requireString("name")
            require(next.inputs.any { it.def.name == name }) { "弹窗 patch 引用了不存在的输入框：$name" }
            enabledByName[name] = entry.optStrictBoolean("enabled", true)
        }
        next = next.copy(
            inputs = next.inputs.map { input ->
                val e = enabledByName[input.def.name] ?: return@map input
                input.copy(def = input.def.copy(enabled = e))
            },
        )
    }
    if (patch.has("buttons") && !patch.isNull("buttons")) {
        val arr = patch.get("buttons")
        require(arr is JSONArray) { "弹窗 patch 的 buttons 必须是数组" }
        val enabledById = mutableMapOf<String, Boolean>()
        for (i in 0 until arr.length()) {
            val entry = arr.get(i)
            require(entry is JSONObject) { "弹窗 patch 的 buttons[$i] 必须是对象" }
            val id = entry.requireString("id")
            require(next.buttons.any { it.def.id == id }) { "弹窗 patch 引用了不存在的按钮：$id" }
            enabledById[id] = entry.optStrictBoolean("enabled", true)
        }
        next = next.copy(
            buttons = next.buttons.map { button ->
                val e = enabledById[button.def.id] ?: return@map button
                button.copy(def = button.def.copy(enabled = e))
            },
        )
    }
    var hasError = false
    if (patch.has("errors") && !patch.isNull("errors")) {
        val errors = patch.get("errors")
        require(errors is JSONObject) { "弹窗 patch 的 errors 必须是对象" }
        val names = errors.keys()
        val errorByName = mutableMapOf<String, String?>()
        while (names.hasNext()) {
            val name = names.next()
            require(next.inputs.any { it.def.name == name }) { "弹窗 patch 引用了不存在的输入框：$name" }
            val text = if (errors.isNull(name)) null else errors.requireString(name)
            if (!text.isNullOrEmpty()) hasError = true
            errorByName[name] = text
        }
        next = next.copy(
            inputs = next.inputs.map { input ->
                if (!errorByName.containsKey(input.def.name)) return@map input
                input.copy(error = errorByName[input.def.name])
            },
        )
    }
    val close = patch.optStrictBoolean("close", true)
    return next to (close && !hasError)
}

// ---------------------------------------------------------------------------
// 宿主：队列 + 超时 + 回调编排（StateFlow 驱动 Compose 弹窗）
// ---------------------------------------------------------------------------

object DialogHost {

    /** 正在向用户展示的弹窗（MainActivity.App() 里收集渲染）；null 表示当前无弹窗。 */
    data class DialogPrompt(val id: Long, val state: StateFlow<DialogUiState>)

    private val _prompt = MutableStateFlow<DialogPrompt?>(null)
    val prompt: StateFlow<DialogPrompt?> = _prompt.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private class DialogRequest(
        val id: Long,
        val parsed: ParsedDialog,
        val callback: Function<String, CompletableFuture<String>>?,
        val result: CompletableFuture<String>,
        val state: MutableStateFlow<DialogUiState>,
        var watchdog: kotlinx.coroutines.Job? = null,
    )

    private val lock = Any()
    private val queue = ArrayDeque<DialogRequest>()
    private var active: DialogRequest? = null
    private var nextId = 1L

    /**
     * Runtime.setDialog 的安装目标（签名与
     * BiFunction<String, Function<String, CompletableFuture<String>>, CompletableFuture<String>>
     * 一致）。蜘蛛线程上调进来，不阻塞：只解析 + 入队，立即返回 future；
     * 解析失败直接让 future 以 IllegalArgumentException 完成，蜘蛛侧
     * Dialog.show 会把原因原样抛给蜘蛛。
     */
    fun show(options: String, callback: Function<String, CompletableFuture<String>>?): CompletableFuture<String> {
        val parsed = try {
            parseDialogOptions(options, callback != null)
        } catch (e: Exception) {
            return CompletableFuture<String>().also { it.completeExceptionally(e) }
        }
        val result = CompletableFuture<String>()
        val request: DialogRequest
        synchronized(lock) {
            request = DialogRequest(nextId++, parsed, callback, result, MutableStateFlow(initialDialogState(parsed)))
            queue.addLast(request)
            pumpLocked()
        }
        // 无论哪条路完成（用户选择 / 取消 / 超时 / 蜘蛛侧 close 取消），
        // 都推进队列，不让后面的弹窗饿死、也不让 future 悬空。
        result.whenComplete { _, _ -> onRequestDone(request) }
        return result
    }

    /** 用户点了取消 / 返回 / 框外：结果为 null（蜘蛛侧 Dialog.show 返回 null）。
     * v1.0.101：busy（回调在跑）期间禁 dismiss——以前能关框，
     * 回调 patch 回来又往已完成的请求写状态、结果与关框竞跑。 */
    fun onDismiss(id: Long) {
        val request = activeRequest(id) ?: return
        if (request.state.value.busy) return
        completeRequest(request, null)
    }

    /** 用户在输入框里改了值（busy 期间不接受，避免与回调 patch 打架）。 */
    fun updateValue(id: Long, name: String, value: String) {
        val request = activeRequest(id) ?: return
        val state = request.state.value
        if (state.busy) return
        request.state.value = state.copy(
            inputs = state.inputs.map { if (it.def.name == name) it.copy(text = value, error = null) else it },
        )
    }

    /** 用户在多选框里改了勾选。 */
    fun updateChecked(id: Long, name: String, checked: List<String>) {
        val request = activeRequest(id) ?: return
        val state = request.state.value
        if (state.busy) return
        request.state.value = state.copy(
            inputs = state.inputs.map { if (it.def.name == name) it.copy(checked = checked, error = null) else it },
        )
    }

    /** 用户点了某个按钮：校验 → 直回结果，或跑蜘蛛回调拿 patch。 */
    fun onButton(id: Long, buttonId: String) {
        val request = activeRequest(id) ?: return
        val state = request.state.value
        if (state.busy) return
        val button = state.buttons.firstOrNull { it.def.id == buttonId } ?: return
        if (!button.def.enabled) return
        val errors = validateDialogInputs(state, button.def)
        if (errors.isNotEmpty()) {
            request.state.value = state.copy(
                inputs = state.inputs.map { it.copy(error = errors[it.def.name]) },
            )
            return
        }
        val event = buildDialogResultEvent(state, buttonId)
        val callback = request.callback
        if (callback == null || button.def.close) {
            completeRequest(request, event)
            return
        }
        // 不关闭型按钮：按钮置忙，蜘蛛回调在 IO 线程上跑（回调里可以做网络
        // 请求，绝不能碰主线程 UI）；patch 回来再更新界面或关框。
        request.state.value = state.copy(
            busy = true,
            buttons = state.buttons.map { if (it.def.id == buttonId) it.copy(busy = true) else it },
        )
        scope.launch(Dispatchers.IO) {
            try {
                val patchText = callback.apply(event).get(SpiderDialog.TIMEOUT_MS, TimeUnit.MILLISECONDS)
                val (nextState, close) = applyDialogPatch(
                    request.state.value,
                    if (patchText == null) JSONObject() else JSONObject(patchText),
                )
                request.state.value = nextState
                if (close) completeRequest(request, buildDialogResultEvent(request.state.value, buttonId))
            } catch (e: Exception) {
                // 回调抛错 / 超时：弹窗以异常收尾，蜘蛛侧看到真实原因。
                completeRequestExceptionally(request, e)
            }
        }
    }

    private fun activeRequest(id: Long): DialogRequest? = synchronized(lock) {
        active?.takeIf { it.id == id }
    }

    private fun onRequestDone(request: DialogRequest) {
        synchronized(lock) {
            queue.remove(request)
            if (active === request) {
                active = null
                request.watchdog?.cancel()
                request.watchdog = null
                pumpLocked()
            }
        }
    }

    /**
     * v1.0.72 审查 DIALOG-1：完成请求前先同步清掉本请求的展示位，再
     * complete future——CompletableFuture 的 whenComplete 依赖按注册
     * 逆序（LIFO）跑：Dialog.show 那边后注册的 whenComplete（往蜘蛛线
     * 程的队列里加空动作、唤醒它退出循环）会先于 DialogHost 的
     * onRequestDone 跑，蜘蛛线程一醒就返回、调用方随即看到 prompt 还
     * 没清（dialog3_hostBacked_endToEnd 稳定失败）。先清后完成，调用
     * 方看到 isDone 时 prompt 已是 null。show() 里挂的 whenComplete
     * 留作外部取消（Dialog.close() 直接 cancel future）时的兜底；
     * onRequestDone 是幂等的（第二次 active 已不是本请求，直接跳过）。
     */
    private fun completeRequest(request: DialogRequest, event: String?) {
        onRequestDone(request)
        request.result.complete(event)
    }

    private fun completeRequestExceptionally(request: DialogRequest, error: Throwable) {
        onRequestDone(request)
        request.result.completeExceptionally(error)
    }

    /** 一次只展示一个弹窗：队首上屏，其余排队等前一个完成。 */
    private fun pumpLocked() {
        if (active != null) return
        val next = queue.removeFirstOrNull() ?: run {
            _prompt.value = null
            return
        }
        active = next
        _prompt.value = DialogPrompt(next.id, next.state)
        // 看门狗从上屏开始计时：300 秒内用户无操作，关框并让 future 以
        // TimeoutException 完成；排队中的请求不由这里计时（蜘蛛侧
        // Dialog.show 的同值 deadline 是兜底）。
        next.watchdog = scope.launch {
            delay(SpiderDialog.TIMEOUT_MS)
            timeoutRequest(next)
        }
    }

    private fun timeoutRequest(request: DialogRequest) {
        synchronized(lock) {
            if (active !== request) return
        }
        // v1.0.72 审查 DIALOG-1：同 completeRequest，先清展示位再完成。
        completeRequestExceptionally(
            request,
            TimeoutException("弹窗等待超时（${SpiderDialog.TIMEOUT_MS / 1000} 秒内未操作）"),
        )
    }
}

// ---------------------------------------------------------------------------
// Compose UI：原生对话框（跟 ChallengeVerifyDialog 同款 Dialog + Surface 画法）
// ---------------------------------------------------------------------------

private fun copyDialogText(ctx: Context, text: String) {
    try {
        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("dialog", text))
        // v1.0.108：不显示浮层提示
    } catch (_: Exception) {
    }
}

/** image 字段是 base64 data URI；解不出来返回 null（不崩，只是不显示图）。 */
private fun decodeDialogImage(dataUri: String): Bitmap? {
    return try {
        val base64 = dataUri.substringAfter(";base64,", "")
        if (base64.isEmpty()) return null
        val bytes = android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }
}

/** 蜘蛛弹窗的原生对话框：标题 / 消息 / 图片 / 输入框 / 选项 / 确认按钮。 */
@Composable
fun SpiderDialogPrompt(prompt: DialogHost.DialogPrompt) {
    val state by prompt.state.collectAsState()
    val ctx = LocalContext.current
    var multiSelectTarget by remember { mutableStateOf<DialogInputState?>(null) }
    Dialog(
        onDismissRequest = {
            if (state.cancelable && !state.busy) DialogHost.onDismiss(prompt.id)
        },
        properties = DialogProperties(
            // v1.0.101：busy 期间返回/点框外都不关（见 DialogHost.onDismiss）。
            dismissOnBackPress = state.cancelable && !state.busy,
            dismissOnClickOutside = state.cancelable && !state.busy,
            usePlatformDefaultWidth = false,
        ),
    ) {
        // v1.0.82 玻璃：窗口真模糊 + 玻璃底 + 1px 玻璃描边（与 GlassAlertDialog
        // 同款；surface 在玻璃主题下是半透明色，直接用会透、深色下近乎透明）。
        // v1.0.85：底改轻透（dialogContainerColor，90% 不透明，与
        // GlassAlertDialog 默认底同款）——透一点但字不叠；只改底的
        // 透明度，描边与窗口真模糊不动。播放器弹窗不走这里。
        // v1.0.123 KSU：弹窗实底，不再窗口模糊/透出海报。
        Surface(
            // v1.0.82 玻璃：弹窗圆角改 GlassSheetRadius（24dp，预览弹窗值），不再是 28dp。
            shape = androidx.compose.foundation.shape.RoundedCornerShape(GlassSheetRadius),
            color = dialogContainerColor(resolveIsDark()),
            modifier = Modifier.fillMaxWidth().padding(16.dp)
                .border(1.dp, LocalGlass.current.border, androidx.compose.foundation.shape.RoundedCornerShape(GlassSheetRadius)),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(20.dp).verticalScroll(rememberScrollState()),
            ) {
                if (state.title.isNotBlank()) {
                    Text(state.title, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(8.dp))
                }
                if (state.message.isNotBlank()) {
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    )
                    if (state.copyable) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { copyDialogText(ctx, state.message) }) { Text("复制") }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                // qrcode：本 App 没有二维码编码库，不画码；把原文以可选
                // 文本 + 复制按钮展示，用户仍能拿到内容（已知限制，见汇报）。
                // v1.0.72 修：state 是委托属性（by collectAsState），
                // state.qrcode 每次访问都重新取值、判空后不能 smart cast，
                // 先取到局部变量再判空（三处编译错 717/722/727 同根因）。
                val qrcode = state.qrcode
                if (qrcode != null) {
                    Text(
                        qrcode,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { copyDialogText(ctx, qrcode) }) { Text("复制") }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                val image = state.image
                if (image != null) {
                    val bitmap = remember(image) { decodeDialogImage(image) }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
                for (input in state.inputs) {
                    DialogInputField(
                        promptId = prompt.id,
                        input = input,
                        enabled = input.def.enabled && !state.busy,
                        onMultiSelect = { multiSelectTarget = it },
                    )
                    Spacer(Modifier.height(8.dp))
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.cancelable) {
                        TextButton(
                            onClick = { DialogHost.onDismiss(prompt.id) },
                            enabled = !state.busy,
                        ) { Text("取消") }
                    }
                    for (button in state.buttons) {
                        TextButton(
                            onClick = { DialogHost.onButton(prompt.id, button.def.id) },
                            enabled = button.def.enabled && !state.busy,
                        ) {
                            Text(if (button.busy) "处理中…" else button.def.label)
                        }
                    }
                }
            }
        }
    }
    // 多选框的勾选弹窗（与 FongMi 的 picker 同款做法：另起一个小框选完再回填）。
    val target = multiSelectTarget
    if (target != null) {
        var checked by remember(target.def.name) { mutableStateOf(target.checked.toSet()) }
        // v1.0.85：多选框原是裸 AlertDialog（M3 默认实底+28dp 圆角，
        // 漏在统一弹窗外）；改走 GlassAlertDialog，轻透底/模糊/24dp
        // 圆角与其它非播放器弹窗一致。播放器弹窗不走这里。
        GlassAlertDialog(
            onDismissRequest = { multiSelectTarget = null },
            title = { Text(target.def.label) },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
                    for (choice in target.def.options) {
                        val selected = choice.value in checked
                        Row(
                            Modifier.fillMaxWidth().toggleable(
                                value = selected,
                                role = Role.Checkbox,
                                onValueChange = {
                                    checked = if (selected) checked - choice.value else checked + choice.value
                                },
                            ).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = selected, onCheckedChange = null)
                            Text(choice.label, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    DialogHost.updateChecked(prompt.id, target.def.name, target.def.options.filter { it.value in checked }.map { it.value })
                    multiSelectTarget = null
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { multiSelectTarget = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DialogInputField(
    promptId: Long,
    input: DialogInputState,
    enabled: Boolean,
    onMultiSelect: (DialogInputState) -> Unit,
) {
    val def = input.def
    when (def.type) {
        "select" -> {
            var expanded by remember { mutableStateOf(false) }
            val display = def.options.firstOrNull { it.value == input.text }?.label ?: input.text
            Box {
                OutlinedTextField(
                    value = display,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text(def.label) },
                    supportingText = {
                        when {
                            input.error != null -> Text(input.error, color = MaterialTheme.colorScheme.error)
                            def.helperText.isNotEmpty() -> Text(def.helperText)
                        }
                    },
                    isError = input.error != null,
                    enabled = enabled,
                    trailingIcon = { Text("▾", textAlign = TextAlign.Center) },
                    colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant, focusedBorderColor = MaterialTheme.colorScheme.primary, unfocusedBorderColor = Color.Transparent, disabledBorderColor = Color.Transparent),
                    modifier = Modifier.fillMaxWidth().clickable(enabled = enabled) { expanded = true },
                )
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    // v1.0.85：非播放器弹出菜单统一轻透底（90%）。
                    containerColor = dialogContainerColor(resolveIsDark()),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp,
                ) {
                    for (choice in def.options) {
                        DropdownMenuItem(
                            text = { Text(choice.label) },
                            onClick = {
                                DialogHost.updateValue(promptId, def.name, choice.value)
                                expanded = false
                            },
                        )
                    }
                }
            }
        }
        "multiselect" -> {
            val display = def.options.filter { it.value in input.checked }.joinToString("、") { it.label }
            OutlinedTextField(
                value = display,
                onValueChange = {},
                readOnly = true,
                label = { Text(def.label) },
                supportingText = {
                    when {
                        input.error != null -> Text(input.error, color = MaterialTheme.colorScheme.error)
                        def.helperText.isNotEmpty() -> Text(def.helperText)
                    }
                },
                isError = input.error != null,
                enabled = enabled,
                trailingIcon = { Text("▾", textAlign = TextAlign.Center) },
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant, focusedBorderColor = MaterialTheme.colorScheme.primary, unfocusedBorderColor = Color.Transparent, disabledBorderColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth().clickable(enabled = enabled) { onMultiSelect(input) },
            )
        }
        else -> {
            val keyboardType = when (def.type) {
                "number" -> KeyboardType.Number
                "phone" -> KeyboardType.Phone
                "password" -> KeyboardType.Password
                else -> KeyboardType.Text
            }
            OutlinedTextField(
                value = input.text,
                onValueChange = { DialogHost.updateValue(promptId, def.name, it) },
                label = { Text(def.label) },
                supportingText = {
                    when {
                        input.error != null -> Text(input.error, color = MaterialTheme.colorScheme.error)
                        def.helperText.isNotEmpty() -> Text(def.helperText)
                    }
                },
                isError = input.error != null,
                enabled = enabled,
                singleLine = def.type != "textarea",
                minLines = if (def.type == "textarea") 3 else 1,
                keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
                visualTransformation = if (def.type == "password") PasswordVisualTransformation() else VisualTransformation.None,
                colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant, disabledContainerColor = MaterialTheme.colorScheme.surfaceVariant, focusedBorderColor = MaterialTheme.colorScheme.primary, unfocusedBorderColor = Color.Transparent, disabledBorderColor = Color.Transparent),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
