package com.ayu.video

import android.util.Log
import app.cash.quickjs.QuickJs
import com.github.catvod.net.OkHttp as CatvodOkHttp
import com.github.catvod.utils.Crypto
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * v1.0.15 阶段 5：通用 JS 求值（给蜘蛛 jar 的 com.github.catvod.utils.Js 用）。
 *
 * 与 JsEngine 的区别：没有 drpy rule，只求值一段脚本并把结果当字符串返回。
 * 宿主函数与 JsEngine 同一套 BOOTSTRAP（req/pdfh/pdfa/pd/CryptoJS/…），
 * 但没有规则 host：pd/pdfl 的 base 缺省为空，req 不带规则 headers。
 * CryptoJS 只有 Runtime.context() 能读到 assets 时才加载（真机上
 * SpiderJarLoader.ensureRuntime 已设好；JVM 测试里没有 assets，跳过，
 * 用不到 CryptoJS 的脚本不受影响）。
 * 单次调用超时 30 秒（options JSON 里可传 timeout 毫秒）；QuickJS 0.9.2
 * 没有中断 API，超时丢弃实例（同 JsEngine）。
 */
object JsEval {

    const val DEFAULT_TIMEOUT_MS = 30_000L
    const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024L
    /** 单次求值源码上限与超时上限（options.timeout 夹范围）。 */
    const val MAX_SOURCE_BYTES = 1024 * 1024
    const val MAX_TIMEOUT_MS = 120_000L

    // v1052 part2 P2-12：每路求值用独立单线程执行器，不再共用一个共享池。
    // QuickJS 0.9.2 没有中断 API：超时时 future.cancel(true) 中断不了
    // native 里的死循环，旧线程会一直卡住——旧做法是超时后对共享池
    // shutdownNow（换一个新池继续服务），会把同一池里正在跑的另一路求值
    // 也中断掉。独立执行器只取消超时那一路，别路不受影响；超时泄漏的
    // 仍是那一路自己的一个线程，与旧设计泄漏量相同。
    private fun newExecutor() = Executors.newSingleThreadExecutor { r ->
        Thread(r, "JsEval").apply { isDaemon = true }
    }

    @JvmStatic
    fun eval(source: String, optionsJson: String = "{}"): String {
        if (source.toByteArray(Charsets.UTF_8).size > MAX_SOURCE_BYTES) {
            throw IllegalArgumentException("JS 源码超过 ${MAX_SOURCE_BYTES / 1024}KB 上限，拒绝求值")
        }
        val timeoutMs = (try {
            JSONObject(optionsJson).optInt("timeout", 0).takeIf { it > 0 }?.toLong()
                ?: DEFAULT_TIMEOUT_MS
        } catch (_: Exception) {
            DEFAULT_TIMEOUT_MS
        }).coerceIn(100L, MAX_TIMEOUT_MS)
        val executor = newExecutor()
        val future = executor.submit(Callable { evalOnThread(source) })
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw Exception("JS 执行超时（${timeoutMs}ms）：脚本可能死循环或网络太慢")
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause ?: e)
        } finally {
            // 正常/异常都关掉本路执行器（跑完的线程空闲即走；超时卡住的线程
            // 随 shutdownNow 后的泄漏一起走，不阻塞别的求值）。
            executor.shutdownNow()
        }
    }

    private fun evalOnThread(source: String): String {
        val js = QuickJs.create()
        // v1.0.72：桥的有状态部分（与 EvalHost 共用一个 MemoryJsStore，
        // localOp 与 getItem/setItem 读写同一份键值）；JS-7 evalJs 的嵌套
        // 求值用局部 js（原型 T5 已证实宿主方法里重入 evaluate 可行）。
        val store = MemoryJsStore()
        var bridge: JsBridgeState? = null
        try {
            bridge = JsBridgeState(
                siteKey = "",
                store = store,
                cookieJar = MemoryJsCookieJar(),
                cookieScopeHost = { "" },
                jsEval = { nested -> evalJsNested(js, bridge?.evalDepth() ?: 0, nested) },
            )
            // v1.0.68 sg0：走 JsEngine.bindHost（动态解析接口类），不再直接传
            // JsHostApi::class.java（R8 会把它特化成硬编码的合并类 sg0/zb0）。
            JsEngine.bindHost(js, EvalHost(store, bridge))
            js.evaluate(JsEngine.CRYPTO_PRELUDE, "crypto-prelude.js")
            loadCryptoJs(js)
            js.evaluate(JsEngine.BOOTSTRAP, "bootstrap.js")
            // 取脚本的完成值：把源码当字符串传进运行时再 eval——直接把源码
            // 包进 IIFE 会丢掉裸表达式的值（(function(){ 1+1 })() 返回
            // undefined）。eval 返回最后一条语句的完成值：裸表达式得值、
            // var 声明得 undefined、对象得对象；throw 照常抛出。
            // 源码用 JSONObject.quote() 转义后拼进 JS 文本（Cash 的
            // QuickJs.set 不接受 String 类型的值，传不进去）；JSON 字符串
            // 转义与 JS 字符串字面量兼容。
            val quoted = JSONObject.quote(source)
            js.evaluate("var __jsEvalResult = eval($quoted);", "eval.js")
            return when (val type = js.evaluate("typeof __jsEvalResult") as? String) {
                "string" -> js.evaluate("__jsEvalResult") as? String ?: ""
                "undefined" -> ""
                "object" -> (js.evaluate("JSON.stringify(__jsEvalResult)") as? String)?.takeIf { it != "null" } ?: ""
                else -> js.evaluate("String(__jsEvalResult)") as? String ?: ""
            }
        } finally {
            // v1.0.72：先关桥（Net/会话/流/socket），再关运行时。
            try {
                bridge?.close()
            } catch (_: Exception) {
            }
            try {
                js.close()
            } catch (_: Exception) {
            }
        }
    }

    /** v1.0.72 JS-7：evalJs 的嵌套求值（与 JsEngine.evalJsNested 同款；depth 防内外层互相覆盖）。 */
    private fun evalJsNested(q: QuickJs, depth: Int, source: String): String {
        val globalName = "__jsEvalResult_$depth"
        q.evaluate("var $globalName = eval(" + JSONObject.quote(source) + ");", "evaljs.js")
        return when (val type = q.evaluate("typeof $globalName") as? String) {
            "string" -> q.evaluate(globalName) as? String ?: ""
            "undefined" -> ""
            "object" -> (q.evaluate("JSON.stringify($globalName)") as? String)?.takeIf { it != "null" } ?: ""
            else -> q.evaluate("String($globalName)") as? String ?: ""
        }
    }

    /** 有应用 Context 时从 assets 读 CryptoJS；没有时跳过（不拦着求值）。
     * 注意：Runtime.context() 在 set() 没调过时抛 NullPointerException
     * （上游原样：context 是 WeakReference 字段，get() 前没判空），
     * 这里先 try 取、取不到就静默跳过；只有真机上 context 已设好但读
     * assets 失败时才 Log.w（JVM 单元测试里 Log 是存根，走到那会抛）。 */
    private fun loadCryptoJs(js: QuickJs) {
        val ctx = try {
            com.github.catvod.Runtime.context()
        } catch (_: Exception) {
            null
        } ?: return
        try {
            val text = ctx.assets.open("js-host/crypto-js.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
            js.evaluate(text, "crypto-js.js")
        } catch (e: Exception) {
            Log.w("JsEval", "CryptoJS 未加载（${e.message}），用到 CryptoJS 的脚本会报 CryptoJS 未定义")
        }
    }

    /** 通用求值的宿主桥（没有规则 host，base 缺省为空）。 */
    private class EvalHost(
        private val store: MemoryJsStore,
        private val bridge: JsBridgeState,
    ) : JsHostApi {
        private val httpClient: OkHttpClient = CatvodOkHttp.client()

        override fun req(url: String, optionsJson: String): String =
            performJsReq(
                url, optionsJson, emptyMap(), JsEngine.DEFAULT_TIMEOUT_MS, httpClient, MAX_RESPONSE_BYTES,
                // v1.0.72 JS-6：会话 Cookie（options.netId）与流式请求体（options.bodyStream）。
                sessionNetFor = { id -> bridge.sessionNetFor(id) },
                streamBodyFor = { token -> bridge.streamBodyFor(token) },
            )

        override fun pdfh(html: String, rule: String): String = JsoupHost.pdfh(html, rule)
        override fun pdfa(html: String, rule: String): String = JsoupHost.pdfa(html, rule)
        override fun pd(html: String, rule: String, base: String): String = JsoupHost.pd(html, rule, base)
        override fun pdfl(html: String, rule: String, base: String): String = JsoupHost.pdfl(html, rule, base)
        override fun pj(json: String, path: String): String = JsoupHost.pj(json, path)
        override fun pjfa(json: String, path: String): String = JsoupHost.pjfa(json, path)
        override fun joinUrl(base: String, rel: String): String = JsoupHost.joinUrl(base, rel)
        override fun md5(text: String): String = Crypto.md5(text)
        override fun base64Encode(text: String): String =
            java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

        override fun base64Decode(text: String): String = try {
            String(java.util.Base64.getDecoder().decode(text.trim()), Charsets.UTF_8)
        } catch (_: Exception) {
            throw IllegalArgumentException("base64 解码失败（不是合法的 base64 字符串）")
        }

        override fun jsonpath(json: String, expr: String): String = JsoupHost.jsonpath(json, expr)
        override fun log(msg: String) {
            // v1.0.72：Log.d 在 JVM 单测里是 stub、一调就抛；包住。
            try {
                Log.d("JsEval", msg)
            } catch (_: Exception) {
            }
        }

        override fun getItem(key: String): String = store.get(key) ?: ""
        override fun setItem(key: String, value: String) {
            store.set(key, value)
        }

        // v1.0.72 JS-2/JS-4/JS-5/JS-6/JS-7：新桥一律转调 JsBridgeState
        // （与 JsEngine.hostImpl 同款；Cookie 用内存 jar，作用域不限）。
        override fun getCookie(url: String, sessionId: String): String = bridge.getCookie(url, sessionId)
        override fun setCookie(url: String, cookie: String, sessionId: String): String = bridge.setCookie(url, cookie, sessionId)
        override fun getUserAgent(): String = bridge.getUserAgent()
        override fun proxyUrl(paramsJson: String, local: String): String = bridge.proxyUrl(paramsJson, local)
        override fun danmakuUrl(id: String): String = bridge.danmakuUrl(id)
        override fun emitDanmaku(id: String, itemJson: String): String = bridge.emitDanmaku(id, itemJson)
        override fun cacheProbe(key: String, optionsJson: String): String = bridge.cacheProbe(key, optionsJson)
        override fun cachePut(key: String, value: String, optionsJson: String): String = bridge.cachePut(key, value, optionsJson)
        override fun cachePeek(key: String): String = bridge.cachePeek(key)
        override fun cacheClear(key: String): String = bridge.cacheClear(key)
        override fun localOp(operation: String, key: String, value: String): String = bridge.localOp(operation, key, value)
        override fun session(): String = bridge.session()
        override fun closeSession(sessionId: String): String = bridge.closeSession(sessionId)
        override fun sleep(ms: String, sessionId: String): String = bridge.sleep(ms, sessionId)
        override fun openStream(url: String, optionsJson: String): String = bridge.openStream(url, optionsJson)
        override fun streamRead(token: String, size: String): String = bridge.streamRead(token, size)
        override fun streamClose(token: String): String = bridge.streamClose(token)
        override fun streamBodyCreate(contentBase64: String): String = bridge.streamBodyCreate(contentBase64)
        override fun socketConnect(url: String, optionsJson: String): String = bridge.socketConnect(url, optionsJson)
        override fun socketSend(socketId: String, text: String, base64: String): String = bridge.socketSend(socketId, text, base64)
        override fun socketPoll(socketId: String): String = bridge.socketPoll(socketId)
        override fun socketClose(socketId: String, cancel: String): String = bridge.socketClose(socketId, cancel)
        override fun sha256(text: String): String = Crypto.sha256(text)
        override fun randomX(size: String): String = JsCrypto.randomUrlSafe(size.toIntOrNull() ?: 0)
        override fun aesX(mode: String, encrypt: String, input: String, inBase64: String, key: String, iv: String, outBase64: String): String =
            JsCrypto.aes(mode, encrypt == "true", input, inBase64 == "true", key, iv, outBase64 == "true")

        override fun desX(mode: String, encrypt: String, input: String, inBase64: String, key: String, iv: String, outBase64: String): String =
            JsCrypto.des(mode, encrypt == "true", input, inBase64 == "true", key, iv, outBase64 == "true")

        override fun rsaX(mode: String, pub: String, encrypt: String, input: String, inBase64: String, key: String, outBase64: String): String =
            JsCrypto.rsa(mode, pub == "true", encrypt == "true", input, inBase64 == "true", key, outBase64 == "true")

        override fun evalJs(source: String, optionsJson: String): String = bridge.evalJs(source)

        // v1.0.72 JS-3：dialog 走 G 的 DialogHost 通道；openWeb 走 ChallengeVerifier。
        override fun dialog(optionsJson: String, callbackId: String): String = bridge.dialog(optionsJson, callbackId)
        override fun openWeb(url: String): String = bridge.openWeb(url)
    }
}
