package com.ayu.video

import android.util.Log
import app.cash.quickjs.QuickJs
import com.github.catvod.net.AgeGateCookies
import com.github.catvod.net.ChallengeDetector
import com.github.catvod.net.ChallengeException
import com.github.catvod.net.Net
import com.github.catvod.net.NetSocket
import com.github.catvod.net.VerifiedCookieStore
import com.github.catvod.net.WebViewCookieStore
import com.github.catvod.utils.Crypto
import com.github.catvod.utils.Dialog
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * v1.0.15 阶段 4：drpy JS 引擎（Cash App QuickJS 0.9.2）。
 *
 * 线程模型：QuickJS 运行时只能单线程用——JsEngine 独占一条守护线程
 * （ExecutorService 单线程），所有求值与网络都走这条线程；每次 Spider
 * 方法调用用 Future.get(callTimeoutMs) 等，超时就把实例标记为 poisoned
 * 并丢弃（0.9.2 没有中断 API，死循环脚本会漏一个守护线程，不会卡住 App；
 * 正常规则的耗时都在网络超时内，不会走到这一步）。
 *
 * 安全边界（任务 §22）：
 * - JS 扩展默认关闭（AppSettings.jsEnabled，默认 false）；spiderFor 在
 *   开启前不建 JsEngine（见 Store.kt）。
 * - 脚本不能访问本地文件：只暴露受控的宿主函数（见 BOOTSTRAP），没有
 *   文件/系统 API；req 只允许 http/https。
 * - 响应体上限 8MB、脚本上限 512KB、单次调用超时 30 秒。
 * - getItem/setItem 只读写本站名下的内存 + 一个 JSON 文件，不碰别处。
 *
 * 支持的 drpy 子集见 NOTES.md §8（drpy2 的 var rule 写法；v1.0.23 起
 * drpy3 的 export default、async 函数字段（改写成同步调用）、模板继承、
 * 筛选 filter/extend 也支持；import/require 跨文件引用经 importResolver 支持）。
 */

/** getItem/setItem 的存储（JsSpider 用文件版，测试用内存版）。 */
interface JsStore {
    fun get(key: String): String?
    fun set(key: String, value: String)

    /** v1.0.72 JS-5：删除一个键（默认空实现；local.delete 用）。 */
    fun delete(key: String) {}
}

class MemoryJsStore : JsStore {
    private val map = HashMap<String, String>()
    override fun get(key: String): String? = synchronized(map) { map[key] }
    override fun set(key: String, value: String) {
        // v1.0.47 P2-9：单条 value 超 64KB 拒写——脚本无上限 setItem
        // 会把内存表无限撑大。（静默拒写：JVM 单测里 android.util.Log
        // 是 stub，调 Log.w 会抛；真机排障可看调用方的脚本行为。）
        // v1.0.72 审查：JS-7 曾改成抛 IllegalStateException，但抛错不是
        // JS-5/JS-7 机制必需的，且 drpy 主路 EvalHost.setItem 调 store.set
        // 时无 try/catch，超限会直接炸掉整次蜘蛛调用；改回静默拒写保既有行为。
        if (value.toByteArray(Charsets.UTF_8).size > MAX_JS_STORE_VALUE_BYTES) {
            return
        }
        synchronized(map) { map[key] = value }
    }

    override fun delete(key: String) {
        synchronized(map) { map.remove(key) }
    }
}

/** v1.0.47 P2-9：JsStore 单条 value 上限（FileJsStore / MemoryJsStore 共用）。 */
const val MAX_JS_STORE_VALUE_BYTES = 64 * 1024

/** 文件版存储：dir/store.json 一个 JSON 对象（只写本站目录）。 */
class FileJsStore(private val dir: File) : JsStore {
    private val lock = Any()
    private fun file() = File(dir.apply { mkdirs() }, "store.json")

    // v1.0.47 P2-9：get 缓存一份内存 JSONObject，不再每次 get 都读全文件。
    private var memCache: JSONObject? = null

    private fun readAll(): JSONObject = synchronized(lock) {
        memCache?.let { return it }
        try {
            val f = file()
            val obj = if (!f.exists()) JSONObject() else JSONObject(f.readText())
            memCache = obj
            obj
        } catch (_: Exception) {
            // v1052 part2 P2-26：读到损坏文件时先改名备份（store.json.corrupt-<时间戳>），
            // 再建空对象——不直接丢，损坏的旧数据还能找回。
            try {
                val f = file()
                if (f.exists()) f.renameTo(File(dir.apply { mkdirs() }, "store.json.corrupt-${System.currentTimeMillis()}"))
            } catch (_: Exception) {
            }
            JSONObject()
        }
    }

    override fun get(key: String): String? = readAll().optString(key, "").ifEmpty { null }
    override fun set(key: String, value: String) {
        // v1.0.47 P2-9：单条 value 超 64KB 拒写——脚本无上限 setItem
        // 会把 store.json 无限撑大，且每次 set 都是全量重写文件。
        // （静默拒写，理由同 MemoryJsStore：JVM 单测里 Log 是 stub。）
        // v1.0.72 审查：JS-7 的抛错改动同上改回静默拒写。
        if (value.toByteArray(Charsets.UTF_8).size > MAX_JS_STORE_VALUE_BYTES) {
            return
        }
        synchronized(lock) {
            try {
                val all = readAll()
                // 值没变就跳过写入（沿用现有同步写，但不做无用全量重写）。
                if (all.optString(key, "") == value) return
                all.put(key, value)
                memCache = all
                // v1052 part2 P2-26：原子写盘——先写临时文件再 renameTo 覆盖，
                // 写一半被杀也不会留下半截 store.json；rename 失败时回退直写。
                val tmp = File(dir.apply { mkdirs() }, "store.json.tmp")
                tmp.writeText(all.toString())
                if (!tmp.renameTo(file())) {
                    file().writeText(all.toString())
                    try {
                        tmp.delete()
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                Log.w("JsEngine", "store write failed: ${e.message}")
            }
        }
    }

    override fun delete(key: String) {
        synchronized(lock) {
            try {
                val all = readAll()
                if (!all.has(key)) return
                all.remove(key)
                memCache = all
                val tmp = File(dir.apply { mkdirs() }, "store.json.tmp")
                tmp.writeText(all.toString())
                if (!tmp.renameTo(file())) {
                    file().writeText(all.toString())
                    try {
                        tmp.delete()
                    } catch (_: Exception) {
                    }
                }
            } catch (e: Exception) {
                Log.w("JsEngine", "store delete failed: ${e.message}")
            }
        }
    }
}

/**
 * v1.0.72 JS-2：JS 侧 Cookie 存取（getCookie/setCookie 的底）。
 * WebViewJsCookieJar 是生产实现（WebView CookieManager + 已验证 Cookie
 * 副本）；MemoryJsCookieJar 只给单测用（JVM 上没有 CookieManager）。
 */
interface JsCookieJar {
    fun getCookie(url: String): String?
    fun setCookie(url: String, cookie: String): Boolean
}

class WebViewJsCookieJar : JsCookieJar {
    private val webViewStore = WebViewCookieStore()

    override fun getCookie(url: String): String? {
        // WebView 里的活值优先；没有时读验证后存的持久化副本。
        return webViewStore.getCookie(url) ?: VerifiedCookieStore.cookieFor(url)
    }

    override fun setCookie(url: String, cookie: String): Boolean {
        return webViewStore.setCookie(url, cookie)
    }
}

class MemoryJsCookieJar : JsCookieJar {
    private val map = HashMap<String, String>()

    override fun getCookie(url: String): String? = synchronized(map) {
        // 只按 host 精确匹配（以前还有 url.contains(host) 的子串兜底，
        // evil-example.com.evil.com 这类地址会误命中 example.com 的值）。
        map[hostOf(url)]
    }

    override fun setCookie(url: String, cookie: String): Boolean {
        if (cookie.contains('\r') || cookie.contains('\n')) return false
        val host = hostOf(url) ?: return false
        // 只存第一段 name=value（属性段 expires/path/domain 不进值里；
        // 与 WebViewCookieStore 的逐条存法对齐的简化版，只给单测用）。
        val first = cookie.split(";").firstOrNull()?.trim().orEmpty()
        if (!first.contains("=")) return false
        synchronized(map) {
            val old = map[host]
            val name = first.substringBefore("=")
            val kept = old?.split(";")?.map { it.trim() }?.filter { it.isNotEmpty() && !it.startsWith("$name=") }.orEmpty()
            map[host] = (kept + first).joinToString("; ")
        }
        return true
    }

    private fun hostOf(url: String): String? = try {
        URL(url).host.lowercase()
    } catch (_: Exception) {
        null
    }
}

/**
 * v1.0.72 JS-7：JVM-safe 的加解密（与 com.github.catvod.utils.Crypto 的
 * aes/des/rsa/randomUrlSafe 同一套参数语义——同样的 mode 字符串、同样的
 * key/iv 补齐规则、同样的 GCM 十六进制路径、同样的 RSA 分块；区别只有
 * Base64 走 java.util（Crypto 用 android.util.Base64，JVM 单测里是 stub、
 * 一调就抛，桥函数在单测里测不了）。设备上行为与 Crypto 一致。
 */
internal object JsCrypto {
    private const val AES_BLOCK_SIZE = 16
    private const val DES_BLOCK_SIZE = 8
    private const val DES_EDE_TWO_KEY_SIZE = 16
    private const val DES_EDE_THREE_KEY_SIZE = 24
    private const val GCM_TAG_SIZE = 16

    fun randomUrlSafe(size: Int): String {
        if (size <= 0 || size > 1024) return ""
        val bytes = ByteArray(size)
        java.security.SecureRandom().nextBytes(bytes)
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun decode(input: String, base64: Boolean): ByteArray =
        if (base64) {
            java.util.Base64.getDecoder().decode(input.replace('_', '/').replace('-', '+'))
        } else {
            input.toByteArray(Charsets.UTF_8)
        }

    private fun encode(output: ByteArray, base64: Boolean): String =
        if (base64) java.util.Base64.getEncoder().withoutPadding().encodeToString(output)
        else String(output, Charsets.UTF_8)

    private fun toHex(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            out.append(hex[(b.toInt() ushr 4) and 0x0f])
            out.append(hex[b.toInt() and 0x0f])
        }
        return out.toString()
    }

    private fun fromHex(value: String): ByteArray {
        require(value.length % 2 == 0) { "Invalid hex" }
        val out = ByteArray(value.length / 2)
        for (i in out.indices) {
            val high = Character.digit(value[i * 2], 16)
            val low = Character.digit(value[i * 2 + 1], 16)
            require(high >= 0 && low >= 0) { "Invalid hex" }
            out[i] = ((high shl 4) or low).toByte()
        }
        return out
    }

    private fun padParameter(value: ByteArray, minLength: Int): ByteArray =
        if (value.size < minLength) value.copyOf(minLength) else value

    private fun getIv(iv: String, blockSize: Int): ByteArray? =
        if (iv.isEmpty()) null else padParameter(iv.toByteArray(Charsets.UTF_8), blockSize)

    private fun newCipher(transformation: String, algorithm: String, encrypt: Boolean, key: ByteArray, iv: ByteArray?): javax.crypto.Cipher {
        if (iv == null && transformation.contains("/CBC/")) throw java.security.GeneralSecurityException("IV is required for CBC mode")
        val cipher = javax.crypto.Cipher.getInstance(transformation)
        val keySpec = javax.crypto.spec.SecretKeySpec(key, algorithm)
        val op = if (encrypt) javax.crypto.Cipher.ENCRYPT_MODE else javax.crypto.Cipher.DECRYPT_MODE
        if (iv == null) cipher.init(op, keySpec) else cipher.init(op, keySpec, javax.crypto.spec.IvParameterSpec(iv))
        return cipher
    }

    fun aes(mode: String, encrypt: Boolean, input: String, inputBase64: Boolean, key: String, iv: String, outputBase64: Boolean): String {
        return try {
            if (mode.contains("GCM")) return aesGcm(encrypt, input, inputBase64, key, iv, outputBase64)
            val keyBytes = padParameter(key.toByteArray(Charsets.UTF_8), AES_BLOCK_SIZE)
            val ivBytes = getIv(iv, AES_BLOCK_SIZE)
            val transformation = when {
                mode.startsWith("AES/CBC") -> "AES/CBC/PKCS5Padding"
                mode.startsWith("AES/ECB") -> "AES/ECB/PKCS5Padding"
                else -> mode + "Padding"
            }
            val cipher = newCipher(transformation, "AES", encrypt, keyBytes, ivBytes)
            encode(cipher.doFinal(decode(input, inputBase64)), outputBase64)
        } catch (_: Exception) {
            ""
        }
    }

    private fun aesGcm(encrypt: Boolean, input: String, inputBase64: Boolean, keyHex: String, ivHex: String, outputBase64: Boolean): String {
        return try {
            val data = if (!encrypt && !inputBase64) fromHex(input) else decode(input, inputBase64)
            if (!encrypt && data.size < GCM_TAG_SIZE) return ""
            val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            val key = javax.crypto.spec.SecretKeySpec(fromHex(keyHex), "AES")
            val params = javax.crypto.spec.GCMParameterSpec(GCM_TAG_SIZE * 8, fromHex(ivHex))
            cipher.init(if (encrypt) javax.crypto.Cipher.ENCRYPT_MODE else javax.crypto.Cipher.DECRYPT_MODE, key, params)
            val output = cipher.doFinal(data)
            if (encrypt && !outputBase64) toHex(output) else encode(output, outputBase64)
        } catch (_: Exception) {
            ""
        }
    }

    fun des(mode: String, encrypt: Boolean, input: String, inputBase64: Boolean, key: String, iv: String, outputBase64: Boolean): String {
        return try {
            val keyBytes = padParameter(key.toByteArray(Charsets.UTF_8), DES_EDE_TWO_KEY_SIZE).let { bytes ->
                if (bytes.size != DES_EDE_TWO_KEY_SIZE) bytes
                else bytes.copyOf(DES_EDE_THREE_KEY_SIZE).also { expanded ->
                    bytes.copyInto(expanded, DES_EDE_TWO_KEY_SIZE, 0, DES_BLOCK_SIZE)
                }
            }
            val ivBytes = getIv(iv, DES_BLOCK_SIZE)
            val transformation = if (mode.startsWith("DESede/CBC")) "DESede/CBC/PKCS5Padding" else mode + "Padding"
            val cipher = newCipher(transformation, "DESede", encrypt, keyBytes, ivBytes)
            encode(cipher.doFinal(decode(input, inputBase64)), outputBase64)
        } catch (_: Exception) {
            ""
        }
    }

    fun rsa(mode: String, publicKey: Boolean, encrypt: Boolean, input: String, inputBase64: Boolean, key: String, outputBase64: Boolean): String {
        return try {
            val (transformation, paddingOverhead) = when (mode) {
                "RSA/PKCS1" -> "RSA/ECB/PKCS1Padding" to 11
                "RSA/None/NoPadding" -> "RSA/ECB/NoPadding" to 0
                "RSA/None/OAEPPadding" -> "RSA/ECB/OAEPWithSHA-1AndMGF1Padding" to 42
                else -> throw java.security.GeneralSecurityException("Unsupported RSA mode: $mode")
            }
            val begin = if (publicKey) "-----BEGIN PUBLIC KEY-----" else "-----BEGIN PRIVATE KEY-----"
            val end = if (publicKey) "-----END PUBLIC KEY-----" else "-----END PRIVATE KEY-----"
            val keyText = key.replace("\r", "").replace("\n", "").replace(begin, "").replace(end, "")
            val factory = java.security.KeyFactory.getInstance("RSA")
            val keyBytes = java.util.Base64.getDecoder().decode(keyText)
            val rsaKey: java.security.Key = if (publicKey) {
                factory.generatePublic(java.security.spec.X509EncodedKeySpec(keyBytes))
            } else {
                factory.generatePrivate(java.security.spec.PKCS8EncodedKeySpec(keyBytes))
            }
            val cipher = javax.crypto.Cipher.getInstance(transformation)
            val op = if (encrypt) javax.crypto.Cipher.ENCRYPT_MODE else javax.crypto.Cipher.DECRYPT_MODE
            if (mode == "RSA/None/OAEPPadding") {
                val oaep = javax.crypto.spec.OAEPParameterSpec(
                    "SHA-1",
                    "MGF1",
                    java.security.spec.MGF1ParameterSpec.SHA1,
                    javax.crypto.spec.PSource.PSpecified.DEFAULT,
                )
                cipher.init(op, rsaKey, oaep)
            } else {
                cipher.init(op, rsaKey)
            }
            val data = decode(input, inputBase64)
            if (data.isEmpty()) return ""
            val rsaKeyObj = rsaKey as? java.security.interfaces.RSAKey
                ?: throw java.security.GeneralSecurityException("Invalid RSA key")
            val rsaBlockSize = (rsaKeyObj.modulus.bitLength() + 7) / 8
            val inputBlockSize = if (encrypt) rsaBlockSize - paddingOverhead else rsaBlockSize
            val out = java.io.ByteArrayOutputStream()
            var offset = 0
            while (offset < data.size) {
                val length = minOf(inputBlockSize, data.size - offset)
                val block = if (mode != "RSA/None/NoPadding" || length == rsaBlockSize) {
                    cipher.doFinal(data, offset, length)
                } else {
                    val padded = ByteArray(rsaBlockSize)
                    data.copyInto(padded, rsaBlockSize - length, offset, offset + length)
                    cipher.doFinal(padded)
                }
                out.write(block)
                offset += length
            }
            encode(out.toByteArray(), outputBase64)
        } catch (_: Exception) {
            ""
        }
    }
}

/**
 * v1.0.72：JS 桥的有状态部分（JsEngine.hostImpl 与 JsEval.EvalHost 共用，
 * 避免两处各写一份）。所有方法都在 JS 引擎独占线程上被调（close 除外，
 * 可能在别的线程调，用 ConcurrentHashMap + AtomicInteger）。
 *
 * 同步映射总原则（Cash QuickJS 0.9.2 没有 Promise 桥，见 JS-1 原型）：
 * FongMi 侧 async 的桥在这里都是同步版本——req 本来就是同步的；sleep 是
 * 本线程 Thread.sleep；stream/socket 是“打开后按需拉取”（socketPoll 轮询
 * 收到的事件，是我们的同步映射里多出来的一个接收口，FongMi 侧走回调，
 * Cash 绑不上 JS 回调，见原型 T4）。
 */
/**
 * v1.0.72 JS-3：dialog 的提供方（默认走 Dialog.show → Runtime.dialog →
 * DialogHost.show；单测注入假实现，不碰真 DialogHost/Compose）。
 * show 是阻塞调用（在蜘蛛线程上等用户选择）；callback 为空表示无回调。
 */
fun interface JsDialogProvider {
    @Throws(Exception::class)
    fun show(optionsJson: String, callback: Dialog.Callback?): JSONObject?
}

internal class JsBridgeState(
    private val siteKey: String,
    private val store: JsStore,
    private val cookieJar: JsCookieJar,
    /** 本站 Cookie 作用域 host（JsEngine 在 rule 解析后更新；空表示不限）。 */
    private val cookieScopeHost: () -> String,
    /** 嵌套 eval（JS-7 evalJs）用的 QuickJS 实例供应（T5 原型证实重入求值可行）。 */
    private val jsEval: (String) -> String,
    /** v1.0.72 JS-3：dialog 提供方（null = 默认走 Dialog.show）。 */
    dialogProvider: JsDialogProvider? = null,
) : AutoCloseable {

    /** Net.cached/peek/clearCache/openStream/connect 的底（JS-5/JS-6）。 */
    private val net = Net()

    /** v1.0.72 JS-3：dialog 的 Dialog 实例（每引擎一个；close() 时取消未完成的弹窗）。 */
    private val dialog = Dialog()
    private val dialogProvider: JsDialogProvider = dialogProvider ?: JsDialogProvider { optionsJson, callback ->
        dialog.show(JSONObject(optionsJson), callback)
    }

    /** 网络会话（JS-6 session）：id → 独立 Cookie 的 Net。 */
    private val sessions = ConcurrentHashMap<String, Net>()
    private val nextSessionId = java.util.concurrent.atomic.AtomicInteger(0)

    /** 流式响应（JS-6 openStream）：token → StreamResult。 */
    private val streams = ConcurrentHashMap<String, Net.StreamResult>()
    private val nextStreamId = java.util.concurrent.atomic.AtomicInteger(0)

    /** 流式请求体（JS-6 streamBody）：token → 字节。 */
    private val streamBodies = ConcurrentHashMap<String, ByteArray>()
    private val nextBodyId = java.util.concurrent.atomic.AtomicInteger(0)

    /** WebSocket（JS-6 connect）：id → socket；事件先排队，socketPoll 取。 */
    private val sockets = ConcurrentHashMap<String, NetSocket>()
    private val socketQueues = ConcurrentHashMap<String, ArrayDeque<String>>()
    private val nextSocketId = java.util.concurrent.atomic.AtomicInteger(0)

    /** 嵌套 eval 的重入深度（__jsEvalResult_<depth> 防内外层互相覆盖）。 */
    private val evalDepth = java.util.concurrent.atomic.AtomicInteger(0)

    // 交互等待（dialog/openWeb）与网络等待（req）计数：这类等待超时
    // 不是脚本死循环，JsEngine 超时计数据此不计（见 runOnThread）。
    private val interactiveWaits = java.util.concurrent.atomic.AtomicInteger(0)
    private val networkWaits = java.util.concurrent.atomic.AtomicInteger(0)

    fun isInteractiveOrNetworkWaiting(): Boolean =
        interactiveWaits.get() > 0 || networkWaits.get() > 0

    fun <T> withNetworkWait(block: () -> T): T {
        networkWaits.incrementAndGet()
        try {
            return block()
        } finally {
            networkWaits.decrementAndGet()
        }
    }

    private fun <T> withInteractiveWait(block: () -> T): T {
        interactiveWaits.incrementAndGet()
        try {
            return block()
        } finally {
            interactiveWaits.decrementAndGet()
        }
    }

    // 桥状态上限与 TTL：脚本无上限建 session/stream/socket 会把宿主
    // 状态撑爆；超限先清过期（10 分钟未用），仍满则明确报错。
    private val createdAt = ConcurrentHashMap<String, Long>()

    private fun pruneExpired() {
        val cutoff = System.currentTimeMillis() - BRIDGE_STATE_TTL_MS
        val expired = createdAt.entries.filter { it.value < cutoff }.map { it.key }
        for (key in expired) {
            createdAt.remove(key)
            sessions.remove(key)?.let { runCatching { it.close() } }
            streams.remove(key)?.let { runCatching { it.close() } }
            streamBodies.remove(key)
            sockets.remove(key)?.let { runCatching { it.close() } }
            socketQueues.remove(key)
        }
    }

    private fun checkCap(kind: String, currentSize: () -> Int, cap: Int) {
        if (currentSize() >= cap) pruneExpired()
        if (currentSize() >= cap) {
            throw IllegalStateException("JS 桥 $kind 数量超过上限（$cap），请先关闭不用的")
        }
    }

    companion object {
        const val BRIDGE_STATE_TTL_MS = 10L * 60 * 1000
        const val MAX_SESSIONS = 16
        const val MAX_STREAMS = 16
        const val MAX_STREAM_BODIES = 16
        const val MAX_SOCKETS = 8
        const val MAX_STREAM_BODY_BYTES = 8 * 1024 * 1024
    }

    // ===================== JS-2 Cookie / UA =====================

    fun getCookie(url: String, sessionId: String): String {
        // 与 setCookie 共用作用域守卫：以前 get 不查作用域，脚本能读
        // 别站的 Cookie。
        if (!cookieScopeAllows(url)) return ""
        if (sessionId.isNotEmpty()) {
            val session = sessions[sessionId]
                ?: throw IllegalStateException("网络会话不存在（可能已 closeSession）：$sessionId")
            return session.getCookie(url) ?: ""
        }
        return cookieJar.getCookie(url) ?: ""
    }

    fun setCookie(url: String, cookie: String, sessionId: String): String {
        if (!cookieScopeAllows(url)) return "false"
        if (sessionId.isNotEmpty()) {
            val session = sessions[sessionId]
                ?: throw IllegalStateException("网络会话不存在（可能已 closeSession）：$sessionId")
            return session.setCookie(url, cookie).toString()
        }
        return cookieJar.setCookie(url, cookie).toString()
    }

    // scope 为空时绑定的首个 host（见 cookieScopeAllows）。
    @Volatile
    private var boundScopeHost: String = ""

    /**
     * Cookie 作用域守卫（JS-2，get/set 共用）：只允许本站域名的 Cookie，
     * url 的 host 必须等于 scope 或是它的子域（a.example.com 归
     * example.com）。scope 为空（rule 还没解析、或 JsEval 无站概念）时
     * 不再默认放行跨 host：绑定首次访问的 host，之后只认该 host
     * 及其子域——单站脚本不受影响，跨站读写被拒。
     */
    fun cookieScopeAllows(url: String): Boolean {
        val host = try {
            URL(url).host.lowercase()
        } catch (_: Exception) {
            return false
        }
        if (host.isEmpty()) return false
        var scope = cookieScopeHost().trim().lowercase()
        if (scope.isEmpty()) {
            scope = boundScopeHost
            if (scope.isEmpty()) {
                boundScopeHost = host
                scope = host
            }
        }
        return host == scope || host.endsWith(".$scope")
    }

    fun getUserAgent(): String = MacCms.UA

    /** performJsReq 用的会话解析器（options.netId → 会话 Net；JS-6）。 */
    fun sessionNetFor(id: Int): Net? = if (id <= 0) null else sessions[id.toString()]

    // ===================== JS-4 proxyUrl / danmaku =====================

    fun proxyUrl(paramsJson: String, local: String): String {
        val params = try {
            JSONObject(paramsJson)
        } catch (_: Exception) {
            throw IllegalArgumentException("proxyUrl 参数不是 JSON 对象：$paramsJson")
        }
        // Proxy.getUrl(local) 在代理未启动时抛明确异常（port 未设），直接透传。
        val base = com.github.catvod.Proxy.getUrl(local == "true")
        val sb = StringBuilder(base)
        sb.append("?do=js&siteKey=").append(URLEncoder.encode(siteKey, "UTF-8"))
        val keys = params.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            if (k == "do" || k == "siteKey") throw IllegalArgumentException("proxyUrl 参数不能覆盖路由字段 do/siteKey")
            val v = params.opt(k)
            if (v !is String) throw IllegalArgumentException("proxyUrl 参数值要是字符串：$k")
            sb.append("&").append(URLEncoder.encode(k, "UTF-8")).append("=").append(URLEncoder.encode(v, "UTF-8"))
        }
        return sb.toString()
    }

    fun danmakuUrl(id: String): String {
        if (siteKey.isEmpty() || id.isEmpty()) throw IllegalArgumentException("danmakuUrl 要站 key 与弹幕 id")
        // 与 com.github.catvod.crawler.Spider.danmakuUrl 同款 spider:// 站/id
        //（它内部用 android.net.Uri，JVM 单测里是 stub，这里手动拼）。
        return "spider://$siteKey/" + URLEncoder.encode(id, "UTF-8").replace("+", "%20")
    }

    fun emitDanmaku(id: String, itemJson: String): String {
        // 只做宿主方法面：播放器侧弹幕显示已删掉，这里只接住、不渲染、不抛错。
        if (id.isEmpty()) throw IllegalArgumentException("emitDanmaku 要弹幕 id")
        return "true"
    }

    // ===================== JS-5 缓存与 local =====================

    /**
     * TTL 感知的缓存读（走 Net.cached，loader 恒返回 null 所以只读不写：
     * 命中返回旧值，未命中返回 ""；stale=true 时照旧触发后台刷新）。
     */
    fun cacheProbe(key: String, optionsJson: String): String {
        if (key.isEmpty()) throw IllegalArgumentException("cached/peek 的 key 不能为空")
        val value = net.cached(key, optionsJson, java.util.concurrent.Callable<String> { null })
        return value ?: ""
    }

    /** 只在未命中时写（cached 语义：BOOTSTRAP 只在 cacheProbe 未命中时调它）。 */
    fun cachePut(key: String, value: String, optionsJson: String): String {
        if (key.isEmpty()) throw IllegalArgumentException("cached 的 key 不能为空")
        val written = net.cached(key, optionsJson, java.util.concurrent.Callable<String> { value })
        return (written ?: "").isNotEmpty().toString()
    }

    fun cachePeek(key: String): String {
        if (key.isEmpty()) throw IllegalArgumentException("peek 的 key 不能为空")
        val value = net.peek(key)
        return if (value == null) {
            """{"found":false}"""
        } else {
            JSONObject().put("found", true).put("value", value).toString()
        }
    }

    fun cacheClear(key: String): String {
        if (key.isEmpty()) net.clearCache() else net.clearCache(key)
        return "true"
    }

    /** FongMi Cache.local 同款：local('get'|'set'|'delete', key[, value])。 */
    fun localOp(operation: String, key: String, value: String): String {
        return try {
            when (operation) {
                "get" -> {
                    val v = store.get(key)
                    if (v == null) JSONObject().put("value", JSONObject.NULL).toString()
                    else JSONObject().put("value", v).toString()
                }
                "set" -> {
                    // 超限明确报错（回 {"error":...}），不再静默拒写让
                    // 脚本以为存上了。setItem 路径仍静默（见 MemoryJsStore）。
                    if (key.isEmpty()) throw IllegalArgumentException("local key 不能为空")
                    if (value.toByteArray(Charsets.UTF_8).size > MAX_JS_STORE_VALUE_BYTES) {
                        throw IllegalArgumentException(
                            "local value 超过 ${MAX_JS_STORE_VALUE_BYTES / 1024}KB 上限，拒绝写入",
                        )
                    }
                    store.set(key, value)
                    JSONObject().put("value", value).toString()
                }
                "delete" -> {
                    store.delete(key)
                    JSONObject().put("value", JSONObject.NULL).toString()
                }
                else -> throw IllegalArgumentException("local 操作只认 get/set/delete：$operation")
            }
        } catch (e: Exception) {
            JSONObject().put("error", e.message ?: e.javaClass.simpleName).toString()
        }
    }

    // ===================== JS-6 会话 / sleep / 流式 / WebSocket =====================

    /**
     * v1.0.72 JS-6：会话 Cookie 按 host 存取（域名级作用域，分名合并）。
     * Net.session() 自带的 SessionCookies 按完整 URL 存取（/setcookie 存的
     * Cookie 到 /whoami 取不到），且存整条 Set-Cookie（含 `; Path=/` 等属性）；
     * 会话 Net 只在 performJsReq 里作 Cookie 存取用（请求本身走共享 OkHttp），
     * 这里给会话配一个按 host 分名存取的 Cookies。Net.java 不在本路修改范围，
     * 故不改 SessionCookies 本身。
     */
    private class SessionCookieStore : Net.Cookies {
        private val store = ConcurrentHashMap<String, ConcurrentHashMap<String, String>>()

        override fun getCookie(url: String): String? {
            val host = hostOf(url) ?: return null
            val cookies = store[host] ?: return null
            return cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }.takeIf { it.isNotEmpty() }
        }

        override fun setCookie(url: String, cookie: String): Boolean {
            val host = hostOf(url) ?: return false
            val pair = cookie.substringBefore(';').trim()
            val eq = pair.indexOf('=')
            if (eq <= 0) return false
            val name = pair.substring(0, eq).trim()
            val value = pair.substring(eq + 1).trim()
            if (name.isEmpty()) return false
            store.computeIfAbsent(host) { ConcurrentHashMap() }[name] = value
            return true
        }

        private fun hostOf(url: String): String? =
            try {
                URL(url).host.lowercase()
            } catch (_: Exception) {
                null
            }
    }

    fun session(): String {
        checkCap("session", { sessions.size }, MAX_SESSIONS)
        val id = (nextSessionId.incrementAndGet()).toString()
        sessions[id] = Net(SessionCookieStore(), net.siteKey)
        createdAt[id] = System.currentTimeMillis()
        return id
    }

    fun closeSession(sessionId: String): String {
        createdAt.remove(sessionId)
        val session = sessions.remove(sessionId) ?: return "false"
        try {
            session.close()
        } catch (_: Exception) {
        }
        return "true"
    }

    fun sleep(ms: String, @Suppress("UNUSED_PARAMETER") sessionId: String): String {
        // 同步 sleep：直接睡在 JS 引擎独占线程上；超过 callTimeoutMs 时
        // 外层 Future.get 超时、实例按 poisoned 丢弃（与死循环同款处理）。
        val millis = ms.toLongOrNull() ?: throw IllegalArgumentException("sleep 参数不是毫秒数：$ms")
        if (millis < 0) throw IllegalArgumentException("sleep 毫秒数不能为负：$ms")
        if (millis == 0L) return ""
        try {
            Thread.sleep(millis)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedException("sleep 被中断")
        }
        return ""
    }

    fun openStream(url: String, optionsJson: String): String {
        checkCap("stream", { streams.size }, MAX_STREAMS)
        val result = net.openStream(url, optionsJson)
        val token = "s" + nextStreamId.incrementAndGet()
        streams[token] = result
        createdAt[token] = System.currentTimeMillis()
        val meta = JSONObject(result.metadata())
        meta.put("stream", token)
        return meta.toString()
    }

    fun streamRead(token: String, size: String): String {
        val stream = streams[token] ?: throw IllegalStateException("流不存在（可能已 streamClose）：$token")
        val n = size.toIntOrNull()?.takeIf { it > 0 } ?: 8192
        val chunk = stream.readChunk(n)
        if (chunk.isEmpty()) return ""
        return java.util.Base64.getEncoder().encodeToString(chunk)
    }

    fun streamClose(token: String): String {
        createdAt.remove(token)
        val stream = streams.remove(token) ?: return "false"
        try {
            stream.close()
        } catch (_: Exception) {
        }
        return "true"
    }

    /** streamBody：字符串内容先行拼成请求体，返回 {token}（供 req 的 bodyStream 用）。 */
    fun streamBodyCreate(contentBase64: String): String {
        val bytes = try {
            if (contentBase64.isEmpty()) ByteArray(0)
            else java.util.Base64.getDecoder().decode(contentBase64)
        } catch (_: Exception) {
            throw IllegalArgumentException("streamBody 内容不是合法的 base64")
        }
        if (bytes.size > MAX_STREAM_BODY_BYTES) {
            throw IllegalArgumentException("streamBody 超过 ${MAX_STREAM_BODY_BYTES / 1024 / 1024}MB 上限")
        }
        checkCap("streamBody", { streamBodies.size }, MAX_STREAM_BODIES)
        val token = "b" + nextBodyId.incrementAndGet()
        streamBodies[token] = bytes
        createdAt[token] = System.currentTimeMillis()
        return JSONObject().put("token", token).toString()
    }

    /** performJsReq 用的请求体解析器（options.bodyStream → 字节）。
     * 一次性消费：取走即删，同一 token 不能重复发（防重放/状态残留）。 */
    fun streamBodyFor(token: String): ByteArray? {
        createdAt.remove(token)
        return streamBodies.remove(token)
    }

    fun socketConnect(url: String, optionsJson: String): String {
        checkCap("socket", { sockets.size }, MAX_SOCKETS)
        val id = "w" + nextSocketId.incrementAndGet()
        createdAt[id] = System.currentTimeMillis()
        val queue = ArrayDeque<String>()
        socketQueues[id] = queue
        val socket = net.connect(
            url,
            optionsJson,
            NetSocket.Listener { _, event ->
                val json = JSONObject()
                    .put("type", event.type)
                    .put("content", event.content?.toString() ?: JSONObject.NULL)
                    .put("binary", event.binary)
                    .put("code", event.code)
                    .put("reason", event.reason ?: JSONObject.NULL)
                    .put("error", event.error ?: JSONObject.NULL)
                    .toString()
                synchronized(queue) {
                    while (queue.size >= 64) queue.removeFirst()
                    queue.addLast(json)
                }
            },
        )
        sockets[id] = socket
        return id
    }

    fun socketSend(socketId: String, text: String, base64: String): String {
        val socket = sockets[socketId] ?: return "false"
        return try {
            if (base64.isNotEmpty()) {
                val bytes = java.util.Base64.getDecoder().decode(base64)
                socket.send(bytes).toString()
            } else {
                socket.send(text).toString()
            }
        } catch (_: Exception) {
            "false"
        }
    }

    /** 同步映射里多出来的接收口（FongMi 侧走 JS 回调，Cash 绑不上回调）：取下一条事件 JSON，没有返回 ""。 */
    fun socketPoll(socketId: String): String {
        val queue = socketQueues[socketId] ?: return ""
        synchronized(queue) {
            return queue.removeFirstOrNull() ?: ""
        }
    }

    fun socketClose(socketId: String, cancel: String): String {
        createdAt.remove(socketId)
        val socket = sockets.remove(socketId) ?: return "false"
        socketQueues.remove(socketId)
        try {
            if (cancel == "true") socket.cancel() else socket.close()
        } catch (_: Exception) {
        }
        return "true"
    }

    // ===================== JS-7 eval / 加解密 =====================

    /** 嵌套求值（T5 原型证实宿主方法里重入 js.evaluate 可行；depth 防内外层互相覆盖）。 */
    fun evalJs(source: String): String {
        evalDepth.incrementAndGet()
        try {
            return jsEval(source)
        } finally {
            evalDepth.decrementAndGet()
        }
    }

    fun evalDepth(): Int = evalDepth.get()

    // ===================== JS-3 dialog / openWeb =====================

    /**
     * dialog(optionsJson[, callbackId])：阻塞等用户选择，返回结果 JSON
     * 字符串（{"button": id, "values": {...}}；取消/关闭返回 ""）。
     * 接线（实现员 G 的通道，不自己发明）：Dialog.show → Runtime.dialog
     * → DialogHost.show → 原生 Compose Dialog → 用户选择 → 结果回蜘蛛线程。
     * - callbackId 非空时，Dialog.Callback.onAction 在蜘蛛线程（Dialog.show
     *   的泵循环）上跑蜘蛛的 JS 回调：经 evalJs 走 depth 计数重入求值
     *   （T5 已证实宿主方法里重入 evaluate 可行），嵌套 dialog 的回调
     *   不互相覆盖；回调返回的 patch 对象 JSON 回给 DialogHost 更新界面，
     *   回调抛错时 Dialog.show 以真实 cause 异常完成（不包一层）。
     * - 主线程保护由 Dialog.show 自己做（主线程调直接抛
     *   IllegalStateException）；JS 引擎线程永远不是主线程。
     * - 等待上限：Dialog.show 自带 300 秒看门狗（Dialog.TIMEOUT_MS），
     *   但经 JsEngine 调时先到的是引擎调用超时（默认 30 秒）——用户
     *   30 秒内未操作，该次蜘蛛调用超时、引擎按 poisoned 丢弃、
     *   对话框随 Dialog.show 的 finally 取消；与 sleep 的超时语义同款。
     */
    fun dialog(optionsJson: String, callbackId: String): String {
        if (optionsJson.isBlank()) throw IllegalArgumentException("dialog 的 options 不能为空")
        val callback: Dialog.Callback? = if (callbackId.isEmpty()) {
            null
        } else {
            Dialog.Callback { event ->
                val patchJson = evalJs("__dialogCallbacks['$callbackId'](${event.toString()})")
                if (patchJson.isEmpty()) null else JSONObject(patchJson)
            }
        }
        val result = withInteractiveWait { dialogProvider.show(optionsJson, callback) }
        return result?.toString() ?: ""
    }

    /**
     * openWeb(url)：不走 dialog 通道——JS 撞验证页用既有
     * ChallengeVerifier.verify（v1.0.67 WebView 流程：后台悄悄过 +
     * 弹给用户点验证，Cookie 同步后可重试当次请求）。
     * 返回 "true"（验证通过）/"false"（用户取消）；验证失败抛错带原因。
     * suspend 的 verify 在这里用 runBlocking 接（只跑在 JS 引擎工作
     * 线程上，主线程空闲等提示，不死锁；Store.kt 那次去掉 runBlocking
     * 是主线程路径的问题，与这里无关）。交互验证本身最长 180 秒，
     * 但经 JsEngine 调时先到的是引擎调用超时（默认 30 秒），同 dialog。
     */
    fun openWeb(url: String): String {
        val u = url.trim()
        if (u.isEmpty()) throw IllegalArgumentException("openWeb 要一个 URL")
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            throw IllegalArgumentException("openWeb 只支持 http/https 地址：${CrashLog.sanitizeUrlForLog(u)}")
        }
        val outcome = withInteractiveWait {
            kotlinx.coroutines.runBlocking { ChallengeVerifier.verify(u, siteKey) }
        }
        return when (outcome) {
            is ChallengeVerifier.VerifyOutcome.Success -> "true"
            is ChallengeVerifier.VerifyOutcome.Cancelled -> "false"
            is ChallengeVerifier.VerifyOutcome.Failed -> throw IllegalStateException("验证失败：${outcome.reason}")
        }
    }

    override fun close() {
        try {
            net.close()
        } catch (_: Exception) {
        }
        // v1.0.72 JS-3：取消未完成的弹窗（DialogHost 队列随之推进）。
        try {
            dialog.close()
        } catch (_: Exception) {
        }
        sessions.values.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        sessions.clear()
        streams.values.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        streams.clear()
        streamBodies.clear()
        sockets.values.forEach {
            try {
                it.close()
            } catch (_: Exception) {
            }
        }
        sockets.clear()
        socketQueues.clear()
        createdAt.clear()
    }
}

class JsTimeoutException(message: String) : Exception(message)

/** 宿主函数桥（Cash QuickJS 只认接口 + String/double/boolean/Unit 类型）。 */
interface JsHostApi {
    fun req(url: String, optionsJson: String): String
    fun pdfh(html: String, rule: String): String
    fun pdfa(html: String, rule: String): String
    fun pd(html: String, rule: String, base: String): String
    fun pdfl(html: String, rule: String, base: String): String
    fun pj(json: String, path: String): String
    fun pjfa(json: String, path: String): String
    fun joinUrl(base: String, rel: String): String
    fun md5(text: String): String
    fun base64Encode(text: String): String
    fun base64Decode(text: String): String
    fun jsonpath(json: String, expr: String): String
    fun log(msg: String)
    fun getItem(key: String): String
    fun setItem(key: String, value: String)

    // ---- v1.0.72 JS-2：Cookie / UA ----
    /** getCookie(url[, sessionId])：sessionId 为 "" 时走本站 Cookie。 */
    fun getCookie(url: String, sessionId: String): String

    /** setCookie(url, cookie[, sessionId])：返回 "true"/"false"（作用域外拒绝）。 */
    fun setCookie(url: String, cookie: String, sessionId: String): String
    fun getUserAgent(): String

    // ---- v1.0.72 JS-4：proxyUrl / danmaku（仅函数式形态调；danmaku 只做宿主方法面） ----
    fun proxyUrl(paramsJson: String, local: String): String
    fun danmakuUrl(id: String): String

    /** emitDanmaku(id, itemJson)：接住即返回 "true"，播放器侧不渲染弹幕。 */
    fun emitDanmaku(id: String, itemJson: String): String

    // ---- v1.0.72 JS-5：缓存与 local（cached 走 Net.cached，见 JsBridgeState） ----
    fun cacheProbe(key: String, optionsJson: String): String
    fun cachePut(key: String, value: String, optionsJson: String): String
    fun cachePeek(key: String): String
    fun cacheClear(key: String): String

    /** local('get'|'set'|'delete', key[, value])：返回 {"value":...} 或 {"error":...}。 */
    fun localOp(operation: String, key: String, value: String): String

    // ---- v1.0.72 JS-6：会话 / sleep / 流式 / WebSocket（同步映射） ----
    fun session(): String
    fun closeSession(sessionId: String): String
    fun sleep(ms: String, sessionId: String): String
    fun openStream(url: String, optionsJson: String): String
    fun streamRead(token: String, size: String): String
    fun streamClose(token: String): String
    fun streamBodyCreate(contentBase64: String): String
    fun socketConnect(url: String, optionsJson: String): String
    fun socketSend(socketId: String, text: String, base64: String): String

    /** socketPoll(id)：取下一条排队事件 JSON，没有返回 ""（同步映射多出的接收口）。 */
    fun socketPoll(socketId: String): String
    fun socketClose(socketId: String, cancel: String): String

    // ---- v1.0.72 JS-7：裸函数（转调现有能力；aes/des/rsa 走 JVM-safe 的 JsCrypto） ----
    fun sha256(text: String): String
    fun randomX(size: String): String
    fun aesX(mode: String, encrypt: String, input: String, inBase64: String, key: String, iv: String, outBase64: String): String
    fun desX(mode: String, encrypt: String, input: String, inBase64: String, key: String, iv: String, outBase64: String): String
    fun rsaX(mode: String, pub: String, encrypt: String, input: String, inBase64: String, key: String, outBase64: String): String

    /** evalJs(source)：JS 内再求值子脚本（宿主方法里重入 js.evaluate，原型 T5 已证实可行）。 */
    fun evalJs(source: String, optionsJson: String): String

    // ---- v1.0.72 JS-3：dialog / openWeb（G 的 DialogHost 通道；openWeb 走 ChallengeVerifier） ----
    /** dialog(optionsJson[, callbackId])：阻塞等用户选择，返回结果 JSON 字符串（取消返回 ""）。 */
    fun dialog(optionsJson: String, callbackId: String): String

    /** openWeb(url)：走 ChallengeVerifier 验证流程，返回 "true"/"false"（失败抛错）。 */
    fun openWeb(url: String): String
}

class JsEngine(
    private val siteKey: String,
    private val scriptText: String,
    private val cryptoJsText: String,
    private val httpClient: OkHttpClient,
    private val store: JsStore,
    private val callTimeoutMs: Long = 30_000L,
    private val maxResponseBytes: Long = 8 * 1024 * 1024,
    // v1052 part2 P1-01/P2-15：SSRF 校验默认拦本机/内网；单测的本地
    // HttpServer 规则站用 allowLocal = true（生产构造一律默认 false）。
    private val allowLocal: Boolean = false,
    // v1.0.72 JS-8：跨文件 import/require 的解析器（null = 不支持跨文件，旧行为）。
    private val importResolver: ((String) -> String?)? = null,
    // v1.0.72 JS-2：Cookie 存取（默认 WebView；单测可传 MemoryJsCookieJar）。
    private val cookieJar: JsCookieJar = WebViewJsCookieJar(),
    // v1.0.72 JS-2：setCookie 作用域 host（空 = 不限；init 后按 rule.host 更新）。
    cookieScopeHost: String = "",
    // v1.0.72 JS-3：dialog 提供方（null = 默认走 Dialog.show；单测可注入假实现）。
    private val dialogProvider: JsDialogProvider? = null,
) : AutoCloseable {

    companion object {
        const val MAX_SCRIPT_BYTES = 512 * 1024
        const val DEFAULT_TIMEOUT_MS = 5000

        /**
         * v1.0.68 sg0：宿主接口类的动态解析（与 proguard 的 JsHostApi keep 配对）。
         * 根因：Cash QuickJS 0.9.2 的 QuickJs.set(String, Class<T>, T) 要求
         * type.isInterface()；R8 会把调用点的 JsHostApi::class.java 特化成
         * 新方法里硬编码的合并类（v1.0.66 dex 里是 sg0、v1.0.67 里是 zb0，
         * 都是 concrete final 类、不是接口），于是绑定步恒失败，release 构建
         * 里所有 drpy JS 蜘蛛 init 与所有 jar 蜘蛛 Js.eval 都起不来。
         * Class.forName 在运行时解析接口类，R8 无法常量传播一个错误的类；
         * 两处 set() 调用都走这里（bindHost），不再直接传 ::class.java。
         * 注意：JVM 上没有 R8，单测只覆盖“解析出的是接口 + 真实 set() 绑定
         * 能通”这一层机制；R8 方面由编包人构建后查 dex 验证（QuickJs.d
         * 不再硬编码合并类）。
         */
        fun hostInterfaceClass(): Class<JsHostApi> {
            @Suppress("UNCHECKED_CAST")
            return Class.forName("com.ayu.video.JsHostApi") as Class<JsHostApi>
        }

        /** 两处 __host 绑定共用：用动态解析的接口类调 QuickJs.set()。 */
        fun bindHost(js: QuickJs, host: JsHostApi) {
            js.set("__host", hostInterfaceClass(), host)
        }

        // v1.0.43 P1-38：超时计数与上限（按站 key 计，跨 JsEngine 实例
        // 累计——每次 init 都新建实例，计数放实例里会被重置）。每次超时
        // 泄漏一条守护线程 + 一个 QuickJS 实例（0.9.2 无中断 API）；
        // 同一站累计超时达到上限即判疑似死循环，调用方按
        // isSuspectedLoopDisabled(siteKey) 在界面提示“该站脚本疑似死循环，
        // 已停用”，不再反复建实例去撞。计数只增不减（站的脚本不变，
        // 超时只会重演；换脚本请换站 key 或重启 App）。
        const val MAX_TIMEOUTS_BEFORE_DISABLE = 3
        // 计数键含脚本指纹：换了脚本（重导入/换源）不背旧脚本的
        // 超时账。siteKey → 当前脚本指纹由引擎创建时登记，
        // timeoutCountFor(siteKey) 查当前指纹那份。
        private val timeoutCounts = ConcurrentHashMap<String, Int>()
        private val scriptFingerprints = ConcurrentHashMap<String, String>()

        internal fun scriptFingerprint(scriptText: String): String =
            Crypto.sha256(scriptText)

        internal fun registerScript(siteKey: String, scriptText: String): String {
            val fingerprint = scriptFingerprint(scriptText)
            scriptFingerprints[siteKey] = fingerprint
            return fingerprint
        }

        private fun countKey(siteKey: String, fingerprint: String): String =
            siteKey + "\u0001" + fingerprint

        /** 某站当前脚本累计的 JS 执行超时次数。 */
        fun timeoutCountFor(siteKey: String): Int {
            val fingerprint = scriptFingerprints[siteKey] ?: return 0
            return timeoutCounts[countKey(siteKey, fingerprint)] ?: 0
        }

        /** 某站是否已因多次超时被判疑似死循环（调用方据此显示停用提示）。 */
        fun isSuspectedLoopDisabled(siteKey: String): Boolean =
            timeoutCountFor(siteKey) >= MAX_TIMEOUTS_BEFORE_DISABLE

        private fun recordTimeout(siteKey: String, fingerprint: String): Int =
            timeoutCounts.compute(countKey(siteKey, fingerprint)) { _, v -> (v ?: 0) + 1 } ?: 1

        /** 成功一次衰减一格：偶发慢网络超时后恢复正常，不永久累计。 */
        private fun decayTimeout(siteKey: String, fingerprint: String) {
            timeoutCounts.compute(countKey(siteKey, fingerprint)) { _, v ->
                val next = (v ?: 0) - 1
                if (next <= 0) null else next
            }
        }

        /** 测试用：清掉全部超时计数。 */
        internal fun clearTimeoutCountsForTest() {
            timeoutCounts.clear()
            scriptFingerprints.clear()
        }

        /**
         * lazy 回写结果 → playerContent JSON（纯函数，可测）：对象形态
         * 完整透传全部字段（header/playUrl/jx/click/format 等不再丢弃）；
         * 显式 parse（含 0/布尔/字符串）优先于 play_parse 缺省与 jx 推断。
         */
        internal fun lazyResultToJson(parsed: Any?, playParseDefault: Boolean): String {
            var parse = if (playParseDefault) 1 else 0
            var playUrl = ""
            val out = JSONObject()
            when (parsed) {
                is JSONObject -> {
                    val keys = parsed.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        out.put(k, parsed.opt(k))
                    }
                    playUrl = parsed.optString("url", "")
                    val explicit = when (val raw = parsed.opt("parse")) {
                        is Number -> raw.toInt()
                        is Boolean -> if (raw) 1 else 0
                        is String -> raw.trim().let {
                            when {
                                it.equals("true", true) -> 1
                                it.equals("false", true) -> 0
                                else -> it.toIntOrNull()
                            }
                        }
                        else -> null
                    }
                    parse = explicit ?: if (parsed.optInt("jx", 0) == 1) 1 else parse
                }
                is JSONArray -> playUrl = parsed.toString()
                is String -> playUrl = parsed
                else -> throw IllegalStateException("lazy 回写的 input 不是地址也不是 {parse,jx,url} 对象：$parsed")
            }
            if (playUrl.isEmpty()) throw IllegalStateException("lazy 回写的播放地址为空")
            out.put("parse", parse)
            out.put("url", playUrl)
            if (!out.has("header") && !out.has("headers")) out.put("header", JSONObject())
            if (!out.has("playUrl")) out.put("playUrl", "")
            return out.toString()
        }

        /**
         * Web Crypto 垫片：QuickJS 没有 crypto，CryptoJS 4.2.0 加载时一次性
         * 抓 globalThis.crypto（晚了就抓不到），所以必须在 crypto-js 之前
         * 求值。Math.random 版 getRandomValues——只给站点加解密凑随机数
         * （AES IV 之类）用，不做安全用途；真机上同样如此。
         */
        const val CRYPTO_PRELUDE = "var crypto = { getRandomValues: function(arr) { for (var i = 0; i < arr.length; i++) arr[i] = Math.floor(Math.random() * 256); return arr; } };"

        /** 宿主函数引导脚本（注册 jsp/req/request/fetch/pdfh/pdfa/pd/log 等）。 */
        const val BOOTSTRAP = """
var jsp = {
  pdfh: function(h, r) { return __host.pdfh(h, r); },
  pdfa: function(h, r) { return __host.pdfa(h, r); },
  pd: function(h, r, b) { return __host.pd(h, r, b || ''); },
  pdfl: function(h, r, b) { return __host.pdfl(h, r, b || ''); },
  pj: function(j, p) { return __host.pj(j, p); },
  pjfa: function(j, p) { return __host.pjfa(j, p); }
};
var pdfh = jsp.pdfh, pdfa = jsp.pdfa, pd = jsp.pd, pdfl = jsp.pdfl;
function req(url, obj) { var r = JSON.parse(__host.req(url, JSON.stringify(obj || {}))); return r.content; }
function request(url, obj) { return req(url, obj); }
function fetch(url, obj) { return req(url, obj); }
function reqMeta(url, obj) { return __host.req(url, JSON.stringify(obj || {})); }
function joinUrl(b, r) { return __host.joinUrl(b, r); }
function md5(s) { return __host.md5(s); }
var base64 = { encode: function(s) { return __host.base64Encode(s); }, decode: function(s) { return __host.base64Decode(s); } };
function JSONPath(j, e) { return __host.jsonpath(j, e); }
function jsonpath(j, e) { return __host.jsonpath(j, e); }
function log() { var a = []; for (var i = 0; i < arguments.length; i++) { var v = arguments[i]; a.push(typeof v === 'string' ? v : JSON.stringify(v)); } __host.log(a.join(' ')); }
function getItem(k) { return __host.getItem(k); }
function setItem(k, v) { __host.setItem(k, v); }
// ---- v1.0.72 JS-2：Cookie / UA ----
function getCookie(url, id) { return __host.getCookie(String(url), id == null ? '' : String(id)); }
function setCookie(url, cookie, id) { return __host.setCookie(String(url), String(cookie), id == null ? '' : String(id)) === 'true'; }
function getUserAgent() { return __host.getUserAgent(); }
// ---- v1.0.72 JS-4：proxyUrl / danmaku（danmaku 只做宿主方法面） ----
function proxyUrl(params, local) { return __host.proxyUrl(JSON.stringify(params || {}), local ? 'true' : 'false'); }
function danmakuUrl(id) { return __host.danmakuUrl(String(id)); }
function emitDanmaku(id, item) { return __host.emitDanmaku(String(id), JSON.stringify(item || {})) === 'true'; }
// ---- v1.0.72 JS-5：缓存与 local（cached 走 Net.cached；loader 是 JS 函数，Cash 绑不上 Java 回调，见原型 T4，所以在 JS 侧拼：先探、未命中再调 loader、再写回） ----
function cached(key, options, loader) {
  var opt = JSON.stringify(options || {});
  var hit = __host.cacheProbe(String(key), opt);
  if (hit !== '') return hit;
  var v = loader();
  var s = (typeof v === 'string') ? v : JSON.stringify(v);
  __host.cachePut(String(key), s, opt);
  return v;
}
function peek(key) { return __host.cachePeek(String(key)); }
function clearCache(key) { return __host.cacheClear(key == null ? '' : String(key)) === 'true'; }
var local = {
  get: function(k, fb) { var r = JSON.parse(__host.localOp('get', String(k), '')); return (r.value !== null && typeof r.value !== 'undefined') ? r.value : (fb == null ? null : fb); },
  set: function(k, v) { __host.localOp('set', String(k), (typeof v === 'string') ? v : JSON.stringify(v)); },
  delete: function(k) { __host.localOp('delete', String(k), ''); },
  getItem: getItem, setItem: setItem,
  deleteItem: function(k) { __host.localOp('delete', String(k), ''); }
};
function localOp(op, key, value) { return __host.localOp(String(op), String(key), value == null ? '' : String(value)); }
// ---- v1.0.72 JS-6：会话 / sleep / 流式 / WebSocket（同步映射） ----
function session() { return __host.session(); }
function closeSession(id) { return __host.closeSession(String(id)) === 'true'; }
function sleep(ms, id) { __host.sleep(String(ms), id == null ? '' : String(id)); }
function stream(url, options) { return JSON.parse(__host.openStream(String(url), JSON.stringify(options || {}))); }
function openStream(url, options) { return JSON.parse(__host.openStream(String(url), JSON.stringify(options || {}))); }
function streamRead(token, size) { return __host.streamRead(String(token), String(size == null ? 8192 : size)); }
function streamClose(token) { return __host.streamClose(String(token)) === 'true'; }
function streamBody(content) {
  if (typeof content !== 'string') throw new Error('streamBody 只支持字符串内容（同步映射；FongMi 的 pull 回调形态 Cash 绑不上，见原型 T4）');
  return JSON.parse(__host.streamBodyCreate(__host.base64Encode(content)));
}
function connect(url, options) { return __host.socketConnect(String(url), JSON.stringify(options || {})); }
function socketSend(id, text, base64) { return __host.socketSend(String(id), text == null ? '' : String(text), base64 == null ? '' : String(base64)) === 'true'; }
function socketClose(id, cancel) { return __host.socketClose(String(id), cancel ? 'true' : 'false') === 'true'; }
function socketPoll(id) { return __host.socketPoll(String(id)); }
// ---- v1.0.72 JS-7：console 与裸函数 ----
var console = {
  log: function() { var a = []; for (var i = 0; i < arguments.length; i++) { var v = arguments[i]; a.push(typeof v === 'string' ? v : JSON.stringify(v)); } __host.log(a.join(' ')); },
  info: function() { console.log.apply(console, arguments); },
  warn: function() { console.log.apply(console, arguments); },
  error: function() { console.log.apply(console, arguments); },
  debug: function() { console.log.apply(console, arguments); }
};
function sha256(s) { return __host.sha256(String(s)); }
function md5X(s) { return __host.md5(String(s)); }
function sha256X(s) { return __host.sha256(String(s)); }
function randomX(size) { return __host.randomX(String(size == null ? 0 : size)); }
function aesX(mode, encrypt, input, inBase64, key, iv, outBase64) { return __host.aesX(String(mode), encrypt ? 'true' : 'false', String(input), inBase64 ? 'true' : 'false', String(key), String(iv || ''), outBase64 ? 'true' : 'false'); }
function desX(mode, encrypt, input, inBase64, key, iv, outBase64) { return __host.desX(String(mode), encrypt ? 'true' : 'false', String(input), inBase64 ? 'true' : 'false', String(key), String(iv || ''), outBase64 ? 'true' : 'false'); }
function rsaX(mode, pub, encrypt, input, inBase64, key, outBase64) { return __host.rsaX(String(mode), pub ? 'true' : 'false', encrypt ? 'true' : 'false', String(input), inBase64 ? 'true' : 'false', String(key), outBase64 ? 'true' : 'false'); }
function evalJs(source, options) { return __host.evalJs(String(source), JSON.stringify(options || {})); }
// ---- v1.0.72 JS-3：dialog / openWeb（G 的 DialogHost 通道；同步映射） ----
// dialog(options[, callback])：阻塞等用户选择，返回结果对象 {button, values}
// （取消返回 null）。FongMi Global 的 dialog 是 async（Promise）形态；
// 这里经同步改写加载器后 await 被剥离，直接拿解析值，与 req 等宿主调用同款。
// callback 是 JS 函数、传不进 Java（原型 T4），所以在 JS 侧登记 id 再由
// Java 回调经 __dialogCallbacks[id](event) 重入求值（T5）；close=false 的
// 按钮走这条回调拿 patch。dialog 结束（任何路径）后登记即删，不留野回调。
var __dialogCallbacks = {};
var __dialogCallbackSeq = 0;
function dialog(options, callback) {
  var cbId = '';
  if (typeof callback === 'function') {
    cbId = 'd' + (++__dialogCallbackSeq);
    __dialogCallbacks[cbId] = callback;
  }
  try {
    var r = __host.dialog(JSON.stringify(options || {}), cbId);
    return r === '' ? null : JSON.parse(r);
  } finally {
    if (cbId !== '') delete __dialogCallbacks[cbId];
  }
}
// openWeb(options)：options 是 URL 字符串或 {url} 对象；撞验证页时走
// ChallengeVerifier.verify（v1.0.67 WebView 流程），返回 true（通过）/
// false（用户取消），验证失败抛错带原因。
function openWeb(options) {
  var url = (typeof options === 'string') ? options : (options && options.url ? String(options.url) : '');
  return __host.openWeb(url) === 'true';
}
"""

        /**
         * v1.0.72 JS-1：函数式蜘蛛的补充引导（只在函数式路求值；drpy 路不加载，
         * 不影响现有规则）。提供 FongMi catvod.js 形态的 net/local/js/Spider/host：
         * net.req 返回 {code, headers, content} 对象（与全局 req 只回 content
         * 字符串不同）；Spider 基类的方法缺省与 FongMi 一致；dialog/openWeb
         * 由 BOOTSTRAP 提供（G 的 DialogHost 通道 / ChallengeVerifier），
         * 这里不再占位。host 也挂 dialog/openWeb（FongMi net.js 从 host
         * 重导出 openWeb）。s2t/t2s 不提供：树里没有简繁转换表，
         * 静默恒等比缺失更害人。
         */
        const val FUNCTIONAL_BOOTSTRAP = """
// v1.0.72 JS-1：真异步形态的抛错桩（preprocessFunctionalScript 把代码位置的
// Promise.all/race/allSettled/any 与 new Promise 改写成调它；QuickJS 不泵
// 微任务，真 Promise 永远等不到，调用时报明确错、不静默返回空）。
function __jsPromiseUnsupported() { throw new Error('[Promise] Promise.all/race 等真异步形态不支持：本版同步改写加载器只支持 await 同步宿主调用（req/net.* 等），请改成顺序调用同步方法'); }
var host = { siteKey: __functionalSiteKey, getUserAgent: getUserAgent, getCookie: getCookie, setCookie: setCookie, dialog: dialog, openWeb: openWeb };
var net = {
  req: function(url, options) { return JSON.parse(__host.req(String(url), JSON.stringify(options || {}))); },
  json: function(url, options) { return JSON.parse(net.req(url, options).content); },
  getCookie: getCookie, setCookie: setCookie, getUserAgent: getUserAgent,
  session: session, closeSession: closeSession,
  cached: cached, peek: peek, clearCache: clearCache,
  sleep: sleep, stream: stream, openStream: openStream,
  streamRead: streamRead, streamClose: streamClose,
  connect: connect, socketSend: socketSend, socketClose: socketClose, socketPoll: socketPoll
};
var js = { eval: evalJs };
function stringify(v) {
  var j = JSON.stringify(v, function(k, item) {
    if (item && typeof item.then === 'function') throw new TypeError('Await asynchronous values before returning JSON');
    return item;
  });
  if (j === undefined) throw new TypeError('Value must be JSON');
  return j;
}
class Spider {
  constructor() {
    this.siteKey = __functionalSiteKey;
    this.net = net; this.local = local; this.js = js;
    this.dialog = dialog;
  }
  init(extend) {}
  homeContent(filter) { return {class: []}; }
  homeVideoContent() { return {list: []}; }
  categoryContent(tid, pg, filter, extend) { return {list: []}; }
  detailContent(ids) { return {list: []}; }
  searchContent(key, quick, pg) { return {list: []}; }
  playerContent(flag, id, vipFlags) { return {}; }
  liveContent(url) { return ''; }
  manualVideoCheck() { return false; }
  isVideoFormat(url) { return false; }
  proxy(params) { return [404, 'text/plain', '']; }
  action(action) { return {}; }
  danmaku(id, emit) { throw new Error('Spider does not support live danmaku'); }
}
"""
    }

    @Volatile
    private var executor: ExecutorService = newExecutor()

    private fun newExecutor(): ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "JsEngine-$siteKey").apply { isDaemon = true }
        }

    // 本引擎脚本指纹（超时计数键的一部分，见 companion）。
    private val fingerprint: String = registerScript(siteKey, scriptText)

    @Volatile
    private var closed = false
    @Volatile
    private var js: QuickJs? = null
    private var poisoned = false

    /** v1052 part2 P1-05：实例是否已因超时作废——JsSpiderCache 据此丢弃重建，超时计数才能累计到 3 次停用。 */
    val isPoisoned: Boolean get() = poisoned
    private var ruleHeaders: Map<String, String> = emptyMap()

    /** v1.0.72 JS-2：setCookie 作用域 host（init 后按 rule.host 更新）。 */
    private var cookieScope: String = cookieScopeHost

    /** v1.0.72：桥的有状态部分（init 里建；hostImpl 与 doReq 经它走）。 */
    private lateinit var bridge: JsBridgeState

    /** v1.0.72 JS-1：函数式模式（脚本自带 Spider 方法，无 var rule）。 */
    var functionalMode: Boolean = false
        private set
    private var functionalClassForm: Boolean = false

    /** 解析后的规则（init() 之后可用）。 */
    lateinit var rule: DrpyRule
        private set

    // ===================== 生命周期 =====================

    /**
     * 建运行时、注宿主函数、加载 CryptoJS、求值脚本、解析 rule、跑 预处理。
     *
     * v1.0.72 JS-1：按脚本形态分流——有 var rule 走 drpy 路（旧行为），
     * 自带 Spider 方法走函数式路（与 drpy 路并行的另一路加载器）；
     * 形态不明时先试 drpy，读不到 rule 再试函数式，函数式也失败时仍报
     * drpy 的错（调用方最熟悉它）。extend 是蜘蛛 init(extend) 的参数。
     */
    fun init(extend: String = "") {
        if (scriptText.toByteArray(Charsets.UTF_8).size > MAX_SCRIPT_BYTES) {
            throw IllegalArgumentException("drpy 脚本太大（超过 512KB），拒绝加载")
        }
        // 重复 init：先关旧引擎（桥 + QuickJS + 执行器），不泄漏旧实例，
        // 也不让旧 rule/全局状态串到新一轮。
        if (js != null || closed || poisoned) {
            closeInternal()
        }
        closed = false
        poisoned = false
        functionalMode = false
        functionalClassForm = false
        if (executor.isShutdown) executor = newExecutor()
        // init 本身也要在独占线程上跑（运行时在这里创建，runJs 的
        // js-null 检查在 init 之前跑不通，所以不走 runJs）。
        // init 失败清理 QuickJS/桥/执行器后原样抛，不留半成品状态。
        try {
            runOnThread(callTimeoutMs) {
            val q = QuickJs.create()
            js = q
            bridge = JsBridgeState(
                siteKey = siteKey,
                store = store,
                cookieJar = cookieJar,
                cookieScopeHost = { cookieScope },
                jsEval = { source -> evalJsNested(source) },
                dialogProvider = dialogProvider,
            )
            // v1.0.68 sg0：走 bindHost（动态解析接口类），不再直接传
            // JsHostApi::class.java（R8 会把它特化成硬编码的合并类 sg0/zb0）。
            bindHost(q, hostImpl())
            q.evaluate(CRYPTO_PRELUDE, "crypto-prelude.js")
            q.evaluate(cryptoJsText, "crypto-js.js")
            val cryptoType = q.evaluate("typeof CryptoJS") as? String
            if (cryptoType != "object") throw IllegalStateException("CryptoJS 加载失败（typeof CryptoJS = $cryptoType）")
            q.evaluate(BOOTSTRAP, "bootstrap.js")
            q.evaluate("var RULE_KEY = " + JSONObject.quote(siteKey) + ";", "rule-key.js")
            when (detectJsSpiderForm(scriptText)) {
                JsSpiderForm.FUNCTIONAL -> initFunctional(q, extend)
                JsSpiderForm.DRPY -> initDrpy(q)
                JsSpiderForm.UNKNOWN -> {
                    try {
                        initDrpy(q)
                    } catch (e: IllegalStateException) {
                        // 只有“没有找到 var rule”才回退到函数式路；其他错
                        // （模板失败、预处理失败等）原样抛，不拿函数式路掩盖。
                        if (e.message?.contains("没有找到 var rule") == true) {
                            initFunctional(q, extend)
                        } else {
                            throw e
                        }
                    }
                }
            }
            }
        } catch (t: Throwable) {
            closeInternal()
            throw t
        }
    }

    /** drpy 路（旧行为；v1.0.72 起先拼跨文件 import/require 再预处理）。 */
    private fun initDrpy(q: QuickJs) {
        // v1.0.23 drpy3：先预处理（export default → var rule、async →
        // 同步、import/require 跨文件拼入），再求值。
        val processed = preprocessDrpyScriptWithImports(scriptText, importResolver)
        evalSnippet(q, processed, "rule.js")
        // v1.0.23 drpy3：模板继承（rule['模板'] 是对象直接作基底，是
        // 字符串时找本文件内 var 模板 = {名: {...}} 或同名全局变量；
        // rule 自身字段优先，headers 按键合并，合并后删 模板 字段）。
        mergeRuleTemplate(q)
        val ruleJson = q.evaluate("JSON.stringify(typeof rule === 'undefined' ? null : rule)") as? String
            ?: throw IllegalStateException("读取 rule 失败")
        if (ruleJson == "null" || ruleJson == "undefined") {
            throw IllegalStateException(
                "脚本里没有找到 var rule（只支持 drpy2 的 var rule = {...} " +
                    "与 drpy3 的 export default {...} / export const rule = {...} 写法）",
            )
        }
        // v1.0.23 drpy3：函数字段探测（JSON.stringify 会丢函数，
        // 必须在求值后、stringify 前从 JS 里读出来）。
        val functionFields = detectFunctionFields(q)
        rule = parseDrpyRule(ruleJson, functionFields)
        ruleHeaders = resolveRuleHeaders(rule.headers)
        // v1.0.72 JS-2：rule 解析出来后，setCookie 作用域按规则 host 更新。
        if (rule.host.isNotEmpty()) {
            try {
                cookieScope = URL(rule.host).host.lowercase()
            } catch (_: Exception) {
            }
        }
        runPreProcess(q)
    }

    /**
     * v1.0.72 JS-1：函数式蜘蛛初始化。
     *
     * 原型结论（/tmp/js1-proto，2026-12-10 实测）：Cash QuickJS 0.9.2 的
     * evaluate 不泵微任务队列（Promise.then 回调永远不跑，async 函数调完
     * 挂起），也没有 Promise 桥、JS 函数也传不进 Java 接口（绑定即抛
     * Unsupported Java type）。所以这里不是真 async 运行时，是同步改写
     * 加载器：脚本经 async/await 剥离后，await 的全是同步宿主调用
     * （req/pdfh/net.* 等返回普通值），方法同步返回结果。适用范围：
     * 只 await 同步宿主调用的脚本；Promise.all/定时器/WebSocket 回调等
     * 真异步形态在调用时报明确错误，不静默返回空。超时/取消沿用现有
     * Future.get + poisoned 模型（原型 T7 已证实）。
     * 目标对象四选一：(1) rule 是函数（export default class）；
     * (2) 顶层 class X extends Spider；(3) rule 是带 Spider 方法的对象；
     * (4) 顶层函数 homeContent 等。
     */
    private fun initFunctional(q: QuickJs, extend: String) {
        q.evaluate("var __functionalSiteKey = " + JSONObject.quote(siteKey) + ";", "functional-sitekey.js")
        q.evaluate(FUNCTIONAL_BOOTSTRAP, "functional-bootstrap.js")
        val processed = preprocessFunctionalScript(scriptText, importResolver)
        evalSnippet(q, processed, "functional.js")
        val ruleKind = q.evaluate("typeof rule") as? String
        val hasClassCapture = (q.evaluate("typeof __FunctionalSpiderClass !== 'undefined'") as? Boolean) == true
        val spiderMethods = "['homeContent','homeVideoContent','categoryContent','detailContent','searchContent','playerContent']"
        when {
            ruleKind == "function" -> {
                q.evaluate("var __spider = new rule();", "functional-new.js")
                functionalClassForm = true
            }
            hasClassCapture -> {
                q.evaluate("var __spider = new __FunctionalSpiderClass();", "functional-new.js")
                functionalClassForm = true
            }
            ruleKind == "object" -> {
                val probe = q.evaluate(
                    "JSON.stringify($spiderMethods.filter(function(m){ return typeof rule[m] === 'function'; }))",
                    "functional-probe.js",
                ) as? String ?: "[]"
                if (JSONArray(probe).length() == 0) {
                    throw IllegalStateException("函数式脚本的 rule 对象没有实现任何 Spider 方法（homeContent/categoryContent/detailContent/searchContent/playerContent）")
                }
                q.evaluate("var __spider = rule;", "functional-obj.js")
                functionalClassForm = true
            }
            else -> {
                val probe = q.evaluate(
                    "JSON.stringify($spiderMethods.filter(function(m){ return typeof globalThis[m] === 'function'; }))",
                    "functional-probe.js",
                ) as? String ?: "[]"
                if (JSONArray(probe).length() == 0) {
                    throw IllegalStateException(
                        "脚本里没有找到 var rule，也没有函数式 Spider 方法（homeContent/categoryContent/detailContent/searchContent/playerContent，函数或 class X extends Spider 形态）",
                    )
                }
                functionalClassForm = false
            }
        }
        functionalMode = true
        // init(extend)：有就调，没有跳过；抛错即初始化失败。
        val hasInit = if (functionalClassForm) {
            (q.evaluate("typeof __spider.init === 'function'") as? Boolean) == true
        } else {
            (q.evaluate("typeof globalThis.init === 'function'") as? Boolean) == true
        }
        if (hasInit) {
            callFunctionalOn(q, "init", JSONObject.quote(extend), expectString = false, ignoreResult = true)
        }
    }

    /**
     * v1.0.72 JS-1：同步调用函数式蜘蛛的一个方法（在 JS 引擎独占线程上）。
     * 返回 Promise 时报明确原因（真异步形态本版不支持）；返回值是对象/数组
     * 时 JSON.stringify 回传；字符串原样回传（liveContent 用）；undefined/null
     * 时抛错（init 这类无返回值的方法用 ignoreResult = true 跳过检查）。
     */
    private fun callFunctional(method: String, argsJs: String, expectString: Boolean, ignoreResult: Boolean = false): String =
        runJs { q -> callFunctionalOn(q, method, argsJs, expectString, ignoreResult) }

    private fun callFunctionalOn(q: QuickJs, method: String, argsJs: String, expectString: Boolean, ignoreResult: Boolean): String {
        val targetObj = if (functionalClassForm) "__spider" else "globalThis"
        val code = "(function(){ var fn = $targetObj['$method']; " +
            "if (typeof fn !== 'function') throw new Error('函数式蜘蛛没有实现 $method'); " +
            "var r = $targetObj['$method']($argsJs); " +
            "if (r != null && typeof r.then === 'function') throw new Error('函数式蜘蛛方法 $method 返回了 Promise（await 了真正的异步操作；本版同步改写加载器只支持 await 同步宿主调用，Promise.all/定时器/WebSocket 回调等真异步形态不支持）'); " +
            "if (typeof r === 'string') return r; " +
            "if (typeof r === 'undefined' || r === null) return JSON.stringify({__jsFunctionalNoResult:true}); " +
            "return JSON.stringify(r); })()"
        val out = q.evaluate(code, "functional-$method.js") as? String
            ?: throw IllegalStateException("函数式蜘蛛方法 $method 调用失败：没有返回值")
        if (out == """{"__jsFunctionalNoResult":true}""") {
            if (ignoreResult) return ""
            throw IllegalStateException("函数式蜘蛛方法 $method 没有返回值（应返回对象或 JSON 字符串）")
        }
        if (!expectString && !ignoreResult) {
            val t = out.trim()
            if (!t.startsWith("{") && !t.startsWith("[")) {
                throw IllegalStateException("函数式蜘蛛方法 $method 返回了字符串但不是 JSON 对象/数组：${t.take(80)}")
            }
        }
        return out
    }

    /** v1.0.72 JS-7 evalJs 的嵌套求值（宿主方法里重入 js.evaluate，原型 T5 已证实可行）。 */
    private fun evalJsNested(source: String): String {
        val q = js ?: throw IllegalStateException("JS 引擎未初始化")
        val depth = bridge.evalDepth()
        val globalName = "__jsEvalResult_$depth"
        q.evaluate("var $globalName = eval(" + JSONObject.quote(source) + ");", "evaljs.js")
        return when (val type = q.evaluate("typeof $globalName") as? String) {
            "string" -> q.evaluate(globalName) as? String ?: ""
            "undefined" -> ""
            "object" -> (q.evaluate("JSON.stringify($globalName)") as? String)?.takeIf { it != "null" } ?: ""
            else -> q.evaluate("String($globalName)") as? String ?: ""
        }
    }

    /**
     * v1.0.23 drpy3：模板继承合并（在 JS 里做，合并后 rule 里不再有 模板 字段）。
     * 找不到模板时报明确错误，不静默用空规则。
     */
    private fun mergeRuleTemplate(q: QuickJs) {
        val hasTemplate = try {
            (q.evaluate("typeof rule !== 'undefined' && rule != null && typeof rule['模板'] !== 'undefined' && rule['模板'] != null") as? Boolean) == true
        } catch (_: Exception) {
            false
        }
        if (!hasTemplate) return
        val code = """
            (function(){
              var t = rule['模板'];
              var base = null;
              if (typeof t === 'object') { base = t; }
              else if (typeof t === 'string' && t !== '') {
                if (typeof 模板 !== 'undefined' && 模板 != null && typeof 模板 === 'object' && 模板[t]) { base = 模板[t]; }
                else {
                  try { var v = eval(t); if (v && typeof v === 'object') base = v; } catch (e) {}
                  if (!base) throw new Error('模板继承失败：找不到模板 "' + t + '"（本文件里没有 var 模板 = {...}，也没有同名全局变量）');
                }
              } else { throw new Error('模板继承失败：模板字段要是对象或模板名'); }
              var merged = {};
              for (var k in base) merged[k] = base[k];
              for (var k in rule) { if (k === '模板') continue; merged[k] = rule[k]; }
              if (base.headers && rule.headers) {
                var h = {};
                for (var k in base.headers) h[k] = base.headers[k];
                for (var k in rule.headers) h[k] = rule.headers[k];
                merged.headers = h;
              }
              delete merged['模板'];
              rule = merged;
            })();
        """.trimIndent()
        try {
            q.evaluate(code, "rule-template.js")
        } catch (e: Exception) {
            throw IllegalStateException(e.message ?: "模板继承失败")
        }
    }

    /** v1.0.23 drpy3：探测 rule 里是函数的字段名（Object.keys + typeof）。 */
    private fun detectFunctionFields(q: QuickJs): List<String> {
        return try {
            val json = q.evaluate(
                "JSON.stringify(typeof rule === 'undefined' ? [] : Object.keys(rule).filter(function(k){ return typeof rule[k] === 'function'; }))",
            ) as? String ?: "[]"
            val arr = JSONArray(json)
            (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * 预处理（规则里的 预处理 字段）：给它 rule_fetch_params（{headers}），
     * 它常用来先 fetch 一个 Cookie 地址换真 Cookie；跑完把 headers 读回来。
     * 没有 预处理 字段时什么都不做。
     * v1.0.23 drpy3：预处理 是函数时直接调用（同步调用，见 invokeRuleFunction），
     * 是字符串时沿用旧的求值做法。
     */
    private fun runPreProcess(q: QuickJs) {
        if ("预处理" in rule.functionFields) {
            try {
                val headersJson = JSONObject(ruleHeaders as Map<*, *>).toString()
                q.evaluate("var rule_fetch_params = {headers: $headersJson};", "preprocess-setup.js")
                invokeRuleFunction(q, "预处理", "rule_fetch_params")
                val back = q.evaluate("JSON.stringify(rule_fetch_params.headers)") as? String
                if (!back.isNullOrBlank() && back != "null") {
                    val h = JSONObject(back)
                    val merged = HashMap<String, String>()
                    val keys = h.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        merged[k] = h.optString(k, "")
                    }
                    ruleHeaders = resolveRuleHeaders(merged)
                }
            } catch (e: Exception) {
                throw IllegalStateException("预处理执行失败：${e.message}")
            }
            return
        }
        val codeText = try {
            (q.evaluate("typeof rule === 'undefined' || typeof rule['预处理'] === 'undefined' ? '' : rule['预处理']") as? String) ?: ""
        } catch (_: Exception) {
            ""
        }
        if (codeText.isBlank()) return
        runPreProcessCode(q, codeText)
    }

    private fun runPreProcessCode(q: QuickJs, code: String) {
        try {
            val headersJson = JSONObject(ruleHeaders as Map<*, *>).toString()
            q.evaluate("var rule_fetch_params = {headers: $headersJson};", "preprocess-setup.js")
            evalSnippet(q, code, "preprocess.js")
            val back = q.evaluate("JSON.stringify(rule_fetch_params.headers)") as? String
            if (!back.isNullOrBlank() && back != "null") {
                val h = JSONObject(back)
                val merged = HashMap<String, String>()
                val keys = h.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    merged[k] = h.optString(k, "")
                }
                ruleHeaders = resolveRuleHeaders(merged)
            }
        } catch (e: Exception) {
            throw IllegalStateException("预处理执行失败：${e.message}")
        }
    }

    /** 所有 QuickJS 操作走独占线程 + 超时；超时后实例作废（不再复用）。 */
    private fun <T> runJs(block: (QuickJs) -> T): T {
        if (poisoned) throw JsTimeoutException("JS 引擎已因上次超时作废，请重新加载该站")
        return runOnThread(callTimeoutMs) {
            val q = js ?: throw IllegalStateException("JS 引擎未初始化")
            block(q)
        }
    }

    /** 在独占线程上跑一段工作 + 超时（init 用；runJs 的 js-null 检查不适用）。 */
    private fun <T> runOnThread(timeoutMs: Long, block: () -> T): T {
        val future: Future<T> = executor.submit(Callable(block))
        return try {
            val result = future.get(timeoutMs, TimeUnit.MILLISECONDS)
            decayTimeout(siteKey, fingerprint)
            result
        } catch (e: TimeoutException) {
            poisoned = true
            // 超时计数 +1（键含脚本指纹，见 companion）；但卡在交互
            // 等待（dialog/openWeb）或网络请求上的超时不是死循环，
            // 不计数——用户没点弹窗/网络慢不该把站停用。
            val interactive = this::bridge.isInitialized && bridge.isInteractiveOrNetworkWaiting()
            val count = if (interactive) {
                timeoutCountFor(siteKey)
            } else {
                recordTimeout(siteKey, fingerprint)
            }
            future.cancel(true)
            val hint = when {
                interactive -> "等待交互/网络超时，本次不计死循环"
                count >= MAX_TIMEOUTS_BEFORE_DISABLE ->
                    "该站脚本疑似死循环，已停用（累计超时 $count 次）"
                else -> "该站本次已停用"
            }
            throw JsTimeoutException("JS 执行超时（${timeoutMs}ms）：脚本可能死循环或网络太慢，$hint")
        } catch (e: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: java.util.concurrent.ExecutionException) {
            throw (e.cause ?: e)
        }
    }

    override fun close() {
        closed = true
        closeInternal()
    }

    private fun closeInternal() {
        // v1.0.72：桥的有状态部分（Net/会话/流/socket）先关——不走 JS 线程，
        // init 半路失败时 bridge 可能还没建好，要判 isInitialized。
        if (this::bridge.isInitialized) {
            try {
                bridge.close()
            } catch (_: Exception) {
            }
        }
        if (poisoned) {
            // v1.0.43 P1-38：poisoned 时以前直接 shutdownNow，不关 js——
            // 独占线程卡在 native 里，不能往它上面提交关任务；另起一条
            // 守护线程尝试 js?.close()，2 秒等不到就放弃（不阻塞调用方），
            // 再 shutdownNow。关不掉就认了（实例随线程一起泄漏，计数见上）。
            try {
                val t = Thread(
                    {
                        try {
                            js?.close()
                        } catch (_: Throwable) {
                        }
                    },
                    "JsEngine-close-$siteKey",
                ).apply { isDaemon = true }
                t.start()
                t.join(2000)
            } catch (_: Exception) {
            }
            executor.shutdownNow()
            js = null
            return
        }
        try {
            executor.submit {
                try {
                    js?.close()
                } catch (_: Exception) {
                }
            }.get(5, TimeUnit.SECONDS)
        } catch (_: Exception) {
        }
        executor.shutdownNow()
        js = null
    }

    // ===================== 宿主函数实现 =====================

    private fun hostImpl(): JsHostApi = object : JsHostApi {
        override fun req(url: String, optionsJson: String): String = doReq(url, optionsJson)
        override fun pdfh(html: String, rule: String): String = JsoupHost.pdfh(html, rule)
        override fun pdfa(html: String, rule: String): String = JsoupHost.pdfa(html, rule)
        override fun pd(html: String, rule: String, base: String): String =
            // drpy 的 pd 不传 base 时按规则 host 补全（不是空 base 原样返回）。
            // v1.0.43 P2-22：rule 是 lateinit，init() 后半段才赋值；规则顶层
            // 代码或预处理之前调 pd/pdfl 会抛未初始化异常——未赋值时按空 host。
            JsoupHost.pd(html, rule, base.ifEmpty { if (this@JsEngine::rule.isInitialized) this@JsEngine.rule.host else "" })

        override fun pdfl(html: String, rule: String, base: String): String =
            JsoupHost.pdfl(html, rule, base.ifEmpty { if (this@JsEngine::rule.isInitialized) this@JsEngine.rule.host else "" })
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
            // v1.0.72：Log.d 在 JVM 单测里是 stub、一调就抛；包住，console.log
            // 在单测里也不应炸掉引擎（真机上照常打日志）。
            try {
                Log.d("JsEngine", "[$siteKey] $msg")
            } catch (_: Exception) {
            }
        }

        override fun getItem(key: String): String = store.get(key) ?: ""
        override fun setItem(key: String, value: String) {
            store.set(key, value)
        }

        // v1.0.72 JS-2/JS-4/JS-5/JS-6/JS-7：新桥一律转调 JsBridgeState。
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

    /**
     * req：受控网络请求（委托给顶层 performJsReq；JsEval 的通用求值也用它，
     * 只是不带规则 headers）。options 是 JSON：
     * {headers:{}, method:"GET"/"POST", body:"...", timeout:毫秒,
     *  redirect:bool, cookie:"..."}。返回 {code, headers, content} JSON。
     */
    private fun doReq(url: String, optionsJson: String): String =
        bridge.withNetworkWait {
            performJsReq(
            url, optionsJson, ruleHeaders, ruleTimeoutMs(), httpClient, maxResponseBytes, allowLocal,
            // v1.0.72 JS-6：会话 Cookie（options.netId）与流式请求体（options.bodyStream）。
                sessionNetFor = { id -> bridge.sessionNetFor(id) },
                streamBodyFor = { token -> bridge.streamBodyFor(token) },
            )
        }

    private fun ruleTimeoutMs(): Int = try {
        rule.timeout
    } catch (_: Exception) {
        DEFAULT_TIMEOUT_MS
    }

    // ===================== Spider 五环节 =====================

    /** homeContent：静态分类 / class_parse 动态分类；都没有返回空分类。 */
    fun homeContent(filter: Boolean): String {
        if (functionalMode) return callFunctional("homeContent", if (filter) "true" else "false", expectString = false)
        return runJs { q ->
        resetDrpyGlobals(q)
        val static = rule.staticCategories()
        val cats = if (static.isNotEmpty()) {
            static
        } else {
            val cp = rule.classParse.trim()
            if (cp.isEmpty()) emptyList() else parseClassParse(fetchText(rule.homeBase(), q), cp)
        }
        val obj = JSONObject().put("class", JSONArray().apply {
            cats.forEach { put(JSONObject().put("type_id", it.id).put("type_name", it.name)) }
        })
        // v1.0.23 drpy3：filter=true 且规则带筛选字段时，把 filters 也返回
        // （TVBox 形态原样回传，调用方按分类取用；没有筛选字段时不加）。
        if (filter && rule.filtersJson.isNotBlank()) {
            try {
                obj.put("filters", JSONObject(rule.filtersJson))
            } catch (_: Exception) {
                // 筛选字段形态不对：不带 filters，不让首页打不开
            }
        }
        obj.toString()
        }
    }

    /**
     * class_parse：'列表选择器;名称规则;链接规则[;正则]'。
     * 名称 = pdfh(条目, 名称规则)；链接 = pd(条目, 链接规则, host)；
     * 有正则时 id = 正则第 1 组，否则 id = 链接。
     */
    private fun parseClassParse(html: String, cp: String): List<SpiderJson.SpiderCategory> {
        val parts = cp.split(";")
        if (parts.size < 3) throw IllegalArgumentException("class_parse 写法不对（要 '列表;名称;链接[;正则]'）：$cp")
        val items = JSONArray(JsoupHost.pdfa(html, parts[0]))
        val out = ArrayList<SpiderJson.SpiderCategory>()
        val regex = parts.getOrNull(3)?.takeIf { it.isNotEmpty() }?.let { Regex(it) }
        for (i in 0 until items.length()) {
            val itemHtml = items.optString(i, "")
            val name = JsoupHost.pdfh(itemHtml, parts[1])
            val link = JsoupHost.pd(itemHtml, parts[2], rule.host)
            if (name.isEmpty()) continue
            val id = if (regex != null) {
                regex.find(link)?.groupValues?.getOrNull(1)?.ifEmpty { link } ?: link
            } else {
                link
            }
            out.add(SpiderJson.SpiderCategory(id, name))
        }
        return out
    }

    /** homeVideoContent：推荐（没有 推荐 规则时返回空列表）。 */
    fun homeVideoContent(): String {
        if (functionalMode) return callFunctional("homeVideoContent", "", expectString = false)
        return runJs { q ->
        resetDrpyGlobals(q)
        val rec = rule.recommend.trim()
        if (rec.isEmpty() && "推荐" !in rule.functionFields) return@runJs """{"list":[]}"""
        val html = fetchText(rule.homeBase(), q)
        val vods = evalListRule(rec, html, rule.homeBase(), tid = "", pg = 1, q, fieldName = "推荐")
        listJson(vods, 1, 1)
        }
    }

    /** categoryContent：按 rule.url 取列表页，规则解析成影片列表。 */
    fun categoryContent(tid: String, pg: Int, filter: Boolean, extend: Map<String, String>): String {
        // v1.0.72 JS-1：函数式路的参数形态对标 FongMi（tid/pg 都是字符串，extend 是对象）。
        if (functionalMode) return callFunctional(
            "categoryContent",
            "${JSONObject.quote(tid)}, ${JSONObject.quote(pg.toString())}, $filter, ${JSONObject(extend as Map<*, *>).toString()}",
            expectString = false,
        )
        return runJs { q ->
        resetDrpyGlobals(q)
        // v1.0.23 drpy3：extend 值替换地址模板里的 fy<key> 占位符。
        val req = buildListUrl(rule, tid, pg, extend)
            ?: throw IllegalStateException("规则没有配置 url（一级列表地址模板）")
        val html = fetchText(req.url, q, req)
        val vods = evalListRule(rule.level1, html, req.url, tid, pg, q, fieldName = "一级")
        // v1.0.43 P2-22：无总数的源不得伪造 pageCount——以前“满页就假定
        // 还有下一页”（pg+1），最后一页恰好满页时会多出一个点进去是空
        // 的下一页。诚实返回 pageCount = pg，下一页是否显示由调用方按
        // “本页是否满”（vods.size >= limit）决定（Store.hasMoreBrowsePages
        // “本页是否满”（vods.size >= limit；limit 未配时有结果即算满）
        // 由 listJson 带给调用方（Store.hasMoreBrowsePages 末页满页也
        // 算有下一页，否则 JS 源的翻页按钮会被修没）。
        val pageCount = pg
        val pageFull = if (rule.limit > 0) vods.size >= rule.limit else vods.isNotEmpty()
        listJson(vods, pg, pageCount, pageFull)
        }
    }

    /** detailContent：详情页 + 二级解析（对象形态 / js: / '*' 直连）。 */
    fun detailContent(ids: List<String>): String {
        if (functionalMode) return callFunctional("detailContent", JSONArray(ids).toString(), expectString = false)
        return runJs { q ->
        resetDrpyGlobals(q)
        val rawId = ids.firstOrNull()?.trim().orEmpty()
        if (rawId.isEmpty()) throw IllegalArgumentException("详情 id 为空")
        val vodId = rawId.substringBefore('|')
        val level2 = rule.level2.trim()
        // JSON.stringify 会丢函数：二级是函数时 level2 为空，不能当成缺省 '*'
        // 走直连分支；对象形态（level2Obj）同样不能走直连分支。
        if ((level2.isEmpty() || level2 == "*") && "二级" !in rule.functionFields && rule.level2Obj == null) {
            // '*' / 缺省：详情直连嗅探——单集，播放地址就是详情 id 本身。
            val title = rawId.split('|').getOrNull(1).orEmpty()
            val pic = rawId.split('|').getOrNull(2).orEmpty()
            val item = JSONObject()
                .put("vod_id", vodId).put("vod_name", title).put("vod_pic", pic)
                .put("vod_remarks", "").put("vod_play_from", "默认")
                .put("vod_play_url", "第1集\$$vodId")
                .put("vod_year", "").put("vod_area", "").put("vod_actor", "")
                .put("vod_director", "").put("vod_content", "").put("type_name", "")
                .put("vod_class", "").put("vod_score", "")
            return@runJs JSONObject().put("list", JSONArray().put(item)).toString()
        }
        val detailReq = buildDetailUrl(rule, vodId)
        val detailUrl = detailReq?.url ?: JsoupHost.joinUrl(rule.host, vodId)
        val html = fetchText(detailUrl, q, detailReq)
        val item = evalDetail(html, detailUrl, vodId, q)
        JSONObject().put("list", JSONArray().put(item)).toString()
        }
    }

    /** searchContent：按 searchUrl 取搜索页，搜索规则解析（'*' 复用一级）。 */
    fun searchContent(key: String, quick: Boolean, pg: Int): String {
        if (functionalMode) return callFunctional(
            "searchContent",
            "${JSONObject.quote(key)}, $quick, ${JSONObject.quote(pg.toString())}",
            expectString = false,
        )
        return runJs { q ->
        resetDrpyGlobals(q)
        if (rule.searchable == 0) throw IllegalStateException("该站不支持搜索（searchable=0）")
        val req = buildSearchUrl(rule, key, pg)
            ?: throw IllegalStateException("规则没有配置 searchUrl（搜索地址模板）")
        val html = fetchText(req.url, q, req)
        // v1.0.23 drpy3：搜索 本身是函数时调搜索函数（JSON.stringify 会丢
        // 函数，rule.search 为空不能当成“没配搜索规则”复用一级）。
        val searchIsFn = "搜索" in rule.functionFields
        val searchRule = if (searchIsFn) "" else rule.search.trim().let { if (it.isEmpty() || it == "*") rule.level1 else it }
        val searchField = if (searchIsFn) "搜索" else if (rule.search.trim().isEmpty() || rule.search.trim() == "*") "一级" else "搜索"
        val vods = evalListRule(searchRule, html, req.url, tid = "", pg = pg, q, fieldName = searchField)
        // v1.0.43 P2-22：与分类同款，不伪造 pageCount（见 categoryContent）。
        val pageCount = pg
        val pageFull = if (rule.limit > 0) vods.size >= rule.limit else vods.isNotEmpty()
        listJson(vods, pg, pageCount, pageFull)
        }
    }

    /** playerContent：lazy 求值，input 回写播放地址（字符串或 {parse,jx,url}）。 */
    fun playerContent(flag: String, id: String, vipFlags: List<String>): String {
        if (functionalMode) return callFunctional(
            "playerContent",
            "${JSONObject.quote(flag)}, ${JSONObject.quote(id)}, ${JSONArray(vipFlags).toString()}",
            expectString = false,
        )
        return runJs { q ->
        resetDrpyGlobals(q)
        val lazy = rule.lazy.trim()
        if (lazy.isEmpty() && "lazy" !in rule.functionFields) {
            return@runJs JSONObject()
                .put("parse", if (rule.playParse) 1 else 0)
                .put("url", id).put("header", JSONObject()).put("playUrl", "").toString()
        }
        // v1.0.23 drpy3：lazy 是函数时同步调用（返回值是地址/对象，或回写 input）。
        if ("lazy" in rule.functionFields) {
            setGlobal(q, "input", id)
            val out = invokeRuleFunction(q, "lazy", "input")
            if (out.optString("kind") == "promise") {
                throw IllegalStateException(
                    "规则函数 lazy 返回了 Promise（await 了真正的异步操作，" +
                        "QuickJS 引擎不支持异步；能改写成同步宿主函数 req/pdfh 的调用才行）",
                )
            }
            val data = out.opt("data")
            val parsed: Any? = when (data) {
                is JSONObject -> data
                is String -> if (data.isNotEmpty()) data else out.optString("input", "")
                else -> out.opt("input")?.let { if (it is String) it else it.toString() }
            }
            return@runJs lazyResultToJson(parsed)
        }
        val code = lazy.removePrefix("js:")
        setGlobal(q, "input", id)
        evalSnippet(q, code, "lazy.js")
        val back = q.evaluate("JSON.stringify(typeof input === 'undefined' ? null : input)") as? String
            ?: throw IllegalStateException("lazy 没有回写 input（播放地址）")
        if (back == "null") throw IllegalStateException("lazy 没有回写 input（播放地址）")
        val parsed: Any? = try {
            JSONObject(back)
        } catch (_: Exception) {
            try {
                JSONArray(back)
            } catch (_: Exception) {
                back.removeSurrounding("\"")
            }
        }
        lazyResultToJson(parsed)
        }
    }

    /** v1.0.72 JS-1：函数式蜘蛛的 liveContent（drpy 模式不支持）。 */
    fun liveContent(url: String): String {
        if (!functionalMode) throw IllegalStateException("liveContent 只支持函数式 JS 蜘蛛")
        return callFunctional("liveContent", JSONObject.quote(url), expectString = true)
    }

    /** v1.0.72 JS-1：函数式蜘蛛的 action（drpy 模式不支持）。 */
    fun action(action: String): String {
        if (!functionalMode) throw IllegalStateException("action 只支持函数式 JS 蜘蛛")
        return callFunctional("action", JSONObject.quote(action), expectString = false)
    }

    /** manualVideoCheck 转发：函数式调脚本方法，drpy 调 rule 同名
     * 函数字段；都没有返回 false（基类默认）。 */
    fun manualVideoCheck(): Boolean = callBoolMethod("manualVideoCheck", "")

    /** isVideoFormat 转发（同 manualVideoCheck）。 */
    fun isVideoFormat(url: String): Boolean =
        callBoolMethod("isVideoFormat", JSONObject.quote(url))

    private fun callBoolMethod(method: String, argsJs: String): Boolean {
        if (functionalMode) {
            return try {
                callFunctional(method, argsJs, expectString = false, ignoreResult = true) == "true"
            } catch (e: IllegalStateException) {
                if (e.message?.contains("没有实现") == true) false else throw e
            }
        }
        if (method !in rule.functionFields) return false
        return runJs { q ->
            resetDrpyGlobals(q)
            val out = invokeRuleFunction(q, method, argsJs)
            out.opt("data") == true
        }
    }

    /**
     * v1.0.72 JS-1/JS-4：函数式蜘蛛的 proxy(params) → LocalProxy 要的
     * Object[] [状态码, MIME, body, headers]。函数式模式才有意义，drpy
     * 模式返回 null（调用方走父类默认实现）。
     */
    fun functionalProxy(params: Map<String, String>): Array<Any>? {
        if (!functionalMode) return null
        val out = callFunctional("proxy", JSONObject(params as Map<*, *>).toString(), expectString = false)
        val arr = try {
            JSONArray(out)
        } catch (_: Exception) {
            throw IllegalStateException("函数式蜘蛛 proxy() 返回的不是数组：${out.take(80)}")
        }
        if (arr.length() < 3) throw IllegalStateException("proxy() 返回的数组至少要有 [状态码, MIME, body]")
        val code = arr.optInt(0, 200)
        val mime = arr.optString(1, "application/octet-stream")
        val body: Any = when (val b = arr.opt(2)) {
            is String -> b
            is JSONArray -> ByteArray(b.length()) { i -> (b.optInt(i, 0) and 0xff).toByte() }
            else -> b.toString()
        }
        val headers = arr.optJSONObject(3)?.let { h ->
            val map = HashMap<String, String>()
            val keys = h.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                map[k] = h.optString(k, "")
            }
            map
        } ?: emptyMap<String, String>()
        return arrayOf(code, mime, body, headers)
    }

    /** lazy 回写结果 → playerContent 返回 JSON（见 companion 纯函数）。 */
    private fun lazyResultToJson(parsed: Any?): String =
        lazyResultToJson(parsed, rule.playParse)

    // ===================== 内部：取页与规则求值 =====================

    /** 在 JS 线程里调宿主 req 取页面文本（走 rule.headers + 模板 method/body）。 */
    private fun fetchText(url: String, q: QuickJs, req: UrlRequest? = null): String {
        val opts = JSONObject()
        val headersJson = JSONObject(ruleHeaders as Map<*, *>)
        opts.put("headers", headersJson)
        opts.put("timeout", rule.timeout)
        if (req != null && req.method == "POST") {
            opts.put("method", "POST")
            opts.put("body", req.body)
        }
        val meta = JSONObject(doReq(url, opts.toString()))
        val code = meta.optInt("code", 0)
        if (code !in 200..299) throw RuntimeException("请求 ${CrashLog.sanitizeUrlForLog(url)} 返回 HTTP $code")
        return meta.optString("content", "")
    }

    /** drpy 全局结果变量每次调用前重置：上次调用的 VODS/VOD/TABS/
     * LISTS 不再被下一次（没产出时）误读成新结果。脚本把它们声明成
     * const 时赋值会抛，吞掉——那类脚本每次都必须自己产出。 */
    private fun resetDrpyGlobals(q: QuickJs) {
        try {
            q.evaluate("VODS = []; VOD = null; TABS = []; LISTS = [];", "reset-globals.js")
        } catch (_: Exception) {
        }
    }

    private fun setGlobal(q: QuickJs, name: String, value: String) {
        q.evaluate("$name = " + JSONObject.quote(value) + ";", "set-global.js")
    }

    private fun setGlobalNum(q: QuickJs, name: String, value: Long) {
        q.evaluate("$name = $value;", "set-global.js")
    }

    /**
     * 求值一段规则片段。Cash QuickJS 的 evaluate 会把脚本的完成值
     * （最后一个表达式的值）封回 Java，对象/数组封不回来会抛
     * "Cannot marshal value [object Object] to Java"——规则片段常以
     * `VODS = [...]` 这类赋值收尾，完成值正好是对象。所以统一在末尾
     * 补 `;undefined;`，让完成值变成 undefined（片段只靠写全局变量
     * 回传结果，不靠完成值）。
     */
    private fun evalSnippet(q: QuickJs, code: String, name: String) {
        q.evaluate(code + "\n;undefined;", name)
    }

    private fun listJson(vods: List<JSONObject>, page: Int, pageCount: Int, pageFull: Boolean = false): String {
        val arr = JSONArray()
        vods.forEach { arr.put(it) }
        // v1.0.43 P2-22：pagefull 告诉调用方本页是否满（见 categoryContent）。
        return JSONObject().put("list", arr).put("page", page).put("pagecount", pageCount).put("pagefull", pageFull).toString()
    }

    /** 列表规则求值（js: / json: / 五段式），返回 vod JSON 对象列表。 */
    private fun evalListRule(
        ruleText: String,
        html: String,
        pageUrl: String,
        tid: String,
        pg: Int,
        q: QuickJs,
        fieldName: String = "",
    ): List<JSONObject> {
        // v1.0.23 drpy3：该字段是函数时走同步调用（不走字符串规则分支）。
        if (fieldName.isNotEmpty() && fieldName in rule.functionFields) {
            val out = evalListFunction(fieldName, html, pageUrl, tid, pg, q)
            val limit = rule.limit
            return if (limit > 0) out.take(limit) else out
        }
        val text = ruleText.trim()
        if (text.isEmpty()) throw IllegalStateException("规则没有配置 一级（列表解析规则）")
        val out: List<JSONObject> = when {
            isJsSnippet(text) -> evalListJs(text.removePrefix("js:"), html, pageUrl, tid, pg, q)
            text.startsWith("json:") -> evalListJson(text, html)
            else -> evalListSegments(text, html)
        }
        val limit = rule.limit
        return if (limit > 0) out.take(limit) else out
    }

    /**
     * v1.0.23 drpy3：同步调用 rule 里的一个函数字段。
     * 先按惯例设好全局变量（input/html/HOST/MY_CATE/MY_PAGE），再调函数；
     * 函数返回 Promise 时报明确根因（await 了真正的异步操作，引擎不支持
     * 异步——预处理已把 await 同步宿主调用改写掉，剩下的 Promise 只可能
     * 来自真正的异步操作）；返回值或 VODS/VOD/TABS/LISTS/input 全局变量
     * 里都没有结果时也报根因，不静默返回空列表。
     * 返回 JSON 对象 {kind, data, vods, vod, tabs, lists, input} 的解析结果
     * （kind: value=函数有返回值 / vods=读 VODS 全局变量 / promise / none）。
     */
    private fun invokeRuleFunction(q: QuickJs, field: String, argsJs: String): JSONObject {
        val code = "(function(){" +
            "var r = rule['$field']($argsJs);" +
            "if (r != null && typeof r.then === 'function') return JSON.stringify({kind:'promise'});" +
            "var out = {kind:'value', data: (typeof r === 'undefined' ? null : r)};" +
            "if (typeof VODS !== 'undefined') out.vods = VODS;" +
            "if (typeof VOD !== 'undefined') out.vod = VOD;" +
            "if (typeof TABS !== 'undefined') out.tabs = TABS;" +
            "if (typeof LISTS !== 'undefined') out.lists = LISTS;" +
            "if (typeof input !== 'undefined') out.input = input;" +
            "return JSON.stringify(out);})()"
        val json = try {
            q.evaluate(code, "rule-fn-$field.js") as? String
        } catch (e: Exception) {
            throw IllegalStateException("规则函数 $field 调用失败：${e.message}")
        } ?: throw IllegalStateException("规则函数 $field 调用失败：没有返回值")
        return try {
            JSONObject(json)
        } catch (_: Exception) {
            throw IllegalStateException("规则函数 $field 返回值解析失败：$json")
        }
    }

    /** v1.0.23 drpy3：函数形态的一级/推荐/搜索：返回值是影片数组，或读 VODS 全局变量。 */
    private fun evalListFunction(
        field: String,
        html: String,
        pageUrl: String,
        tid: String,
        pg: Int,
        q: QuickJs,
    ): List<JSONObject> {
        setGlobal(q, "input", pageUrl)
        setGlobal(q, "html", html)
        setGlobal(q, "HOST", rule.host)
        setGlobal(q, "MY_CATE", tid)
        setGlobalNum(q, "MY_PAGE", pg.toLong())
        val out = invokeRuleFunction(q, field, "MY_CATE, MY_PAGE")
        if (out.optString("kind") == "promise") {
            throw IllegalStateException(
                "规则函数 $field 返回了 Promise（await 了真正的异步操作，" +
                    "QuickJS 引擎不支持异步；能改写成同步宿主函数 req/pdfh 的调用才行）",
            )
        }
        val data = out.opt("data")
        if (data is JSONArray) return vodsJsonToList(data)
        if (data is String && data.isNotEmpty()) {
            throw IllegalStateException("规则函数 $field 返回了字符串，期望影片数组或 VODS 全局变量")
        }
        val vods = out.opt("vods")
        if (vods is JSONArray) return vodsJsonToList(vods)
        throw IllegalStateException("规则函数 $field 既没有返回值、也没有产出 VODS（应返回影片数组或 push 到 VODS）")
    }

    /** VODS 数组（{vod_id, vod_name, vod_pic, vod_remarks, ...}）→ 内部 vod JSON 列表。 */
    private fun vodsJsonToList(arr: JSONArray): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val urlField = item.optString("url", "")
            val vodId = item.optString("vod_id", "").ifEmpty { urlField.substringBefore('|') }
            val name = item.optString("vod_name", "").ifEmpty { item.optString("title", "") }
            val pic = item.optString("vod_pic", "").ifEmpty {
                item.optString("pic_url", "").ifEmpty { item.optString("pic", "") }
            }
            val remark = item.optString("vod_remarks", "").ifEmpty {
                item.optString("remark", "").ifEmpty { item.optString("desc", "") }
            }
            if (name.isEmpty() && vodId.isEmpty()) continue
            out.add(
                JSONObject()
                    .put("vod_id", vodId).put("vod_name", name)
                    .put("vod_pic", JsoupHost.joinUrl(rule.host, pic))
                    .put("vod_remarks", remark)
                    .put("vod_year", item.optString("vod_year", ""))
                    .put("vod_area", item.optString("vod_area", ""))
                    .put("vod_score", item.optString("vod_score", ""))
                    .put("type_name", item.optString("type_name", "")),
            )
        }
        return out
    }

    /** js: 列表片段：input=列表页地址、html=页面源码，读全局 VODS。 */
    private fun evalListJs(code: String, html: String, pageUrl: String, tid: String, pg: Int, q: QuickJs): List<JSONObject> {
        setGlobal(q, "input", pageUrl)
        setGlobal(q, "html", html)
        setGlobal(q, "HOST", rule.host)
        setGlobal(q, "MY_CATE", tid)
        setGlobalNum(q, "MY_PAGE", pg.toLong())
        evalSnippet(q, code, "list-js.js")
        val vodsJson = q.evaluate("JSON.stringify(typeof VODS === 'undefined' ? [] : VODS)") as? String
            ?: throw IllegalStateException("列表 js: 片段没有产出 VODS（应 push {vod_id, vod_name, vod_pic, vod_remarks}）")
        val arr = try {
            JSONArray(vodsJson)
        } catch (_: Exception) {
            throw IllegalStateException("VODS 不是数组：$vodsJson")
        }
        return vodsJsonToList(arr)
    }

    /** json: 列表规则：json:路径;标题键;图片键;备注键;id键[;简介键]。 */
    private fun evalListJson(ruleText: String, html: String): List<JSONObject> {
        val five = parseListRule(ruleText, rule.double)
            ?: throw IllegalStateException("json: 列表规则写法不对（要 'json:路径;标题;图片;备注;id'）：$ruleText")
        val raw = JsoupHost.jsonPathEvalRaw(html, five.jsonPath) ?: return emptyList()
        val arr: JSONArray = when (raw) {
            is JSONArray -> raw
            is List<*> -> JSONArray(raw)
            else -> return emptyList()
        }
        val out = ArrayList<JSONObject>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString(five.linkRule, "")
            val name = item.optString(five.titleRule, "")
            if (name.isEmpty() && id.isEmpty()) continue
            out.add(
                JSONObject()
                    .put("vod_id", id).put("vod_name", name)
                    .put("vod_pic", JsoupHost.joinUrl(rule.host, item.optString(five.imgRule, "")))
                    .put("vod_remarks", item.optString(five.remarkRule, ""))
                    .put("vod_year", item.optString("vod_year", ""))
                    .put("vod_area", item.optString("vod_area", ""))
                    .put("vod_score", item.optString("vod_score", ""))
                    .put("type_name", item.optString("type_name", ""))
                    .put("vod_content", item.optString(five.contentRule, "")),
            )
        }
        return out
    }

    /** 五段式列表规则（double=true 时 6 段：容器+条目）。 */
    private fun evalListSegments(ruleText: String, html: String): List<JSONObject> {
        val five = parseListRule(ruleText, rule.double)
            ?: throw IllegalStateException("一级规则写法不对（要五段式 '条目;标题;图片;备注;链接'、'json:...' 或 'js:...'）：$ruleText")
        val itemsHtml: List<String> = if (five.isJson) {
            return evalListJson(ruleText, html)
        } else if (five.containerSel.isNotEmpty()) {
            val containers = JSONArray(JsoupHost.pdfa(html, five.containerSel))
            val all = ArrayList<String>()
            for (i in 0 until containers.length()) {
                val sub = JSONArray(JsoupHost.pdfa(containers.optString(i, ""), five.itemSel))
                for (j in 0 until sub.length()) all.add(sub.optString(j, ""))
            }
            all
        } else {
            val arr = JSONArray(JsoupHost.pdfa(html, five.itemSel))
            (0 until arr.length()).map { arr.optString(it, "") }
        }
        val out = ArrayList<JSONObject>()
        for (itemHtml in itemsHtml) {
            val title = JsoupHost.pdfh(itemHtml, five.titleRule)
            val img = JsoupHost.pd(itemHtml, five.imgRule, rule.host)
            val remark = JsoupHost.pdfh(itemHtml, five.remarkRule)
            val link = JsoupHost.pd(itemHtml, five.linkRule, rule.host)
            val content = if (five.contentRule.isNotEmpty()) JsoupHost.pdfh(itemHtml, five.contentRule) else ""
            if (title.isEmpty() && link.isEmpty()) continue
            out.add(
                JSONObject()
                    .put("vod_id", link).put("vod_name", title).put("vod_pic", img)
                    .put("vod_remarks", remark).put("vod_content", content)
                    .put("vod_year", "").put("vod_area", "").put("vod_score", "")
                    .put("type_name", ""),
            )
        }
        return out
    }

    /** 二级求值（对象形态 / js: / 函数 / '*' 直连）。 */
    private fun evalDetail(html: String, detailUrl: String, vodId: String, q: QuickJs): JSONObject {
        val level2Obj = rule.level2Obj
        // v1052 part2 P2-10：把 detailUrl 传进对象形态分支，tabs/lists 的 js: 片段才能读到 input。
        if (level2Obj != null) return evalDetailObject(level2Obj, html, detailUrl, vodId, q)
        // v1.0.23 drpy3：二级是函数时走同步调用（返回值是 VOD 对象，或读
        // VOD/TABS/LISTS 全局变量）。
        if ("二级" in rule.functionFields) {
            setGlobal(q, "input", detailUrl)
            setGlobal(q, "html", html)
            setGlobal(q, "HOST", rule.host)
            val out = invokeRuleFunction(q, "二级", "input")
            if (out.optString("kind") == "promise") {
                throw IllegalStateException(
                    "规则函数 二级 返回了 Promise（await 了真正的异步操作，" +
                        "QuickJS 引擎不支持异步；能改写成同步宿主函数 req/pdfh 的调用才行）",
                )
            }
            val data = out.opt("data")
            val vod = when (data) {
                is JSONObject -> data
                else -> out.opt("vod") as? JSONObject ?: JSONObject()
            }
            val tabs = (out.opt("tabs") as? JSONArray)?.let { jsonStringList(it.toString()) } ?: emptyList()
            val lists = (out.opt("lists") as? JSONArray)?.let { jsonLists(it.toString()) } ?: emptyList()
            if (vod.length() == 0 && tabs.isEmpty() && lists.isEmpty()) {
                throw IllegalStateException("规则函数 二级 既没有返回值、也没有产出 VOD/TABS/LISTS")
            }
            return assembleDetailJson(vod, tabs, lists, vodId)
        }
        val text = rule.level2.trim()
        if (isJsSnippet(text)) {
            setGlobal(q, "input", detailUrl)
            setGlobal(q, "html", html)
            setGlobal(q, "HOST", rule.host)
            evalSnippet(q, text.removePrefix("js:"), "detail-js.js")
            val vodJson = q.evaluate("JSON.stringify(typeof VOD === 'undefined' ? null : VOD)") as? String
            val tabsJson = q.evaluate("JSON.stringify(typeof TABS === 'undefined' ? [] : TABS)") as? String ?: "[]"
            val listsJson = q.evaluate("JSON.stringify(typeof LISTS === 'undefined' ? [] : LISTS)") as? String ?: "[]"
            val vod = try {
                if (vodJson == "null") JSONObject() else JSONObject(vodJson)
            } catch (_: Exception) {
                throw IllegalStateException("二级 js: 片段没有产出 VOD 对象")
            }
            val tabs = jsonStringList(tabsJson)
            val lists = jsonLists(listsJson)
            return assembleDetailJson(vod, tabs, lists, vodId)
        }
        throw IllegalStateException("二级规则写法不对（要对象形态、'js:...'、函数或 '*'）：$text")
    }

    /** 二级 VOD + TABS + LISTS → 详情 JSON（js: 分支与函数分支共用）。 */
    private fun assembleDetailJson(vod: JSONObject, tabs: List<String>, lists: List<List<String>>, vodId: String): JSONObject {
        val playFrom = vod.optString("vod_play_from", "").ifEmpty { tabs.joinToString("\$\$\$") }
        val playUrl = vod.optString("vod_play_url", "").ifEmpty {
            lists.joinToString("\$\$\$") { tab -> tab.joinToString("#") }
        }
        return JSONObject()
            .put("vod_id", vod.optString("vod_id", "").ifEmpty { vodId })
            .put("vod_name", vod.optString("vod_name", "").ifEmpty { vod.optString("title", "") })
            .put("vod_pic", JsoupHost.joinUrl(rule.host, vod.optString("vod_pic", "")))
            .put("vod_remarks", vod.optString("vod_remarks", ""))
            .put("vod_play_from", playFrom).put("vod_play_url", playUrl)
            .put("vod_year", vod.optString("vod_year", ""))
            .put("vod_area", vod.optString("vod_area", ""))
            .put("vod_actor", vod.optString("vod_actor", ""))
            .put("vod_director", vod.optString("vod_director", ""))
            .put("vod_content", vod.optString("vod_content", ""))
            .put("type_name", vod.optString("type_name", ""))
            .put("vod_class", vod.optString("vod_class", ""))
            .put("vod_score", vod.optString("vod_score", ""))
    }

    /** 二级对象形态：{title,img,desc,content,tabs,lists[,tab_text,list_text,list_url]}。 */
    private fun evalDetailObject(obj: JSONObject, html: String, detailUrl: String, vodId: String, q: QuickJs): JSONObject {
        val title = JsoupHost.pdfh(html, obj.optString("title", ""))
        val img = JsoupHost.pd(html, obj.optString("img", ""), rule.host)
        val desc = obj.optString("desc", "").split(";").joinToString(" ") { JsoupHost.pdfh(html, it) }.trim()
        val content = JsoupHost.pdfh(html, obj.optString("content", ""))
        val tabsRule = obj.optString("tabs", "")
        val tabs: List<String> = when {
            tabsRule.isEmpty() -> listOf("默认")
            isJsSnippet(tabsRule) -> {
                // v1052 part2 P2-10：与函数分支对齐，js: 片段也能读 input（详情地址）。
                setGlobal(q, "input", detailUrl)
                setGlobal(q, "html", html)
                setGlobal(q, "HOST", rule.host)
                evalSnippet(q, tabsRule.removePrefix("js:"), "detail-tabs-js.js")
                val t = q.evaluate("JSON.stringify(typeof TABS === 'undefined' ? [] : TABS)") as? String ?: "[]"
                jsonStringList(t)
            }
            else -> {
                val arr = JSONArray(JsoupHost.pdfa(html, tabsRule))
                (0 until arr.length()).map { JsoupHost.pdfh(arr.optString(it, ""), "Text").ifEmpty { arr.optString(it, "") } }
                    .map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        val listsRule = obj.optString("lists", "")
        val listText = obj.optString("list_text", "")
        val listUrl = obj.optString("list_url", "")
        val lists: List<List<String>> = when {
            listsRule.isEmpty() -> List(tabs.size) { emptyList() }
            isJsSnippet(listsRule) -> {
                // v1052 part2 P2-10：与 tabs 分支同款，lists 的 js: 片段也能读 input。
                setGlobal(q, "input", detailUrl)
                setGlobal(q, "html", html)
                setGlobal(q, "HOST", rule.host)
                evalSnippet(q, listsRule.removePrefix("js:"), "detail-lists-js.js")
                val l = q.evaluate("JSON.stringify(typeof LISTS === 'undefined' ? [] : LISTS)") as? String ?: "[]"
                jsonLists(l)
            }
            else -> tabs.indices.map { tabIdx ->
                val perTabRule = listsRule.replace("#id", tabIdx.toString())
                val arr = JSONArray(JsoupHost.pdfa(html, perTabRule))
                (0 until arr.length()).mapNotNull { i ->
                    val elHtml = arr.optString(i, "")
                    val name = if (listText.isNotEmpty()) JsoupHost.pdfh(elHtml, listText) else JsoupHost.pdfh(elHtml, "Text")
                    val url = if (listUrl.isNotEmpty()) JsoupHost.pd(elHtml, listUrl, rule.host) else JsoupHost.pd(elHtml, "a&&href", rule.host)
                    if (url.isEmpty()) null else "$name\$$url"
                }
            }
        }
        val playFrom = tabs.joinToString("\$\$\$")
        val playUrl = lists.joinToString("\$\$\$") { tab -> tab.joinToString("#") }
        return JSONObject()
            .put("vod_id", vodId).put("vod_name", title).put("vod_pic", img)
            .put("vod_remarks", desc).put("vod_play_from", playFrom).put("vod_play_url", playUrl)
            .put("vod_year", "").put("vod_area", "").put("vod_actor", "")
            .put("vod_director", "").put("vod_content", content).put("type_name", "")
            .put("vod_class", desc).put("vod_score", "")
    }

    private fun jsonStringList(json: String): List<String> {
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { arr.optString(it, "") }.filter { it.isNotEmpty() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** LISTS：数组的数组，每项是 "名$地址" 字符串或 {name,url} 对象。 */
    private fun jsonLists(json: String): List<List<String>> {
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val tab = arr.optJSONArray(i) ?: return@map emptyList<String>()
                (0 until tab.length()).mapNotNull { j ->
                    when (val ep = tab.opt(j)) {
                        is String -> ep.ifEmpty { null }
                        is JSONObject -> {
                            val u = ep.optString("url", "")
                            if (u.isEmpty()) null else "${ep.optString("name", "")}\$$u"
                        }
                        else -> null
                    }
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

/**
 * 受控网络请求（JsEngine.doReq 与 JsEval 共用）。只允许 http/https；
 * options 是 JSON：{headers:{}, method:"GET"/"POST", body:"...",
 * timeout:毫秒, redirect:bool, cookie:"..."}。
 * 返回 {code, headers, content} JSON。baseHeaders 是调用方自带的默认
 * 请求头（drpy 规则的 headers；通用求值传空 map）。
 *
 * v1.0.43 P1-46：复用同一个 client，不再每次 newBuilder().build() 一个
 * 新 client（drpy 一页多 req() 即多建多弃）。per-call 超时用
 * Call.timeout()（AppHttp.get 已示范）；只有 redirect 开关不同才需要
 * 两个预建好的 client（跟随/不跟随各一），按 base client 缓存。
 */
private val noFollowJsClients = ConcurrentHashMap<OkHttpClient, OkHttpClient>()

internal fun performJsReq(
    url: String,
    optionsJson: String,
    baseHeaders: Map<String, String>,
    defaultTimeoutMs: Int,
    httpClient: OkHttpClient,
    maxResponseBytes: Long,
    allowLocal: Boolean = false,
    // v1.0.72 JS-6：会话 Net 解析器（options.netId）与流式请求体解析器（options.bodyStream）。
    sessionNetFor: ((Int) -> Net?)? = null,
    streamBodyFor: ((String) -> ByteArray?)? = null,
): String {
    val u = url.trim()
    if (!u.startsWith("http://") && !u.startsWith("https://")) {
        throw IllegalArgumentException("req 只支持 http/https 地址，拒绝：${CrashLog.sanitizeUrlForLog(u)}")
    }
    // v1052 part2 P1-01：初始 URL 也要过 SSRF 校验——以前只校验重定向目标，
    // drpy 脚本可直接 req("http://127.0.0.1:8080/...") 读内网再外泄。
    //（JsEval 的通用求值共用本函数，jar 蜘蛛的 JS 求值同款受保护。）
    if (!PageParser.validRemoteUrl(u, allowLocal)) {
        throw IllegalArgumentException("req 拒绝内网/本机地址：${CrashLog.sanitizeUrlForLog(u)}")
    }
    val opts = try {
        JSONObject(optionsJson)
    } catch (_: Exception) {
        JSONObject()
    }
    // v1.0.72 JS-6：netId>0 走独立会话（Net.session()，独立 Cookie；
    // FongMi 的 session() 就是 Net.session()）。会话不存在时明确报，
    // 不静默回落到共享客户端（否则 Cookie 隔离被悄悄打破）。
    val netId = opts.optInt("netId", 0)
    val sessionNet: Net? = if (netId > 0) sessionNetFor?.invoke(netId) else null
    if (netId > 0 && sessionNet == null) {
        throw IllegalArgumentException("网络会话不存在（可能已 closeSession）：$netId")
    }
    // v1.0.72 JS-6：bodyStream 是 streamBodyCreate 拿到的 token；
    // 有值时作请求体（优先于 options.body），不存在时明确报。
    val bodyStreamBytes = opts.optString("bodyStream", "").takeIf { it.isNotEmpty() }?.let { token ->
        streamBodyFor?.invoke(token) ?: throw IllegalArgumentException("流式请求体不存在（可能已失效）：$token")
    }
    // 超时夹范围：脚本传 0/负数走缺省，传天文数字夹到 120 秒。
    val timeoutMs = opts.optInt("timeout", 0).let { if (it > 0) it else defaultTimeoutMs }
        .coerceIn(100, 120_000)
    // v1.0.47 P1-2：redirect 开关不再决定用跟随版还是不跟随版 client——
    // OkHttp 自动跟随全程无 redirectTargetAllowed 复检，脚本调 req() 会
    // 被外站 302 带到内网。两种情况都用派生的 no-follow client，
    // followRedirects=true 时手动跟随循环（每跳复检，与
    // MacCms.fetchImportBytes 同款，上限 5 跳）；=false 时 3xx 原样返回。
    // CatvodOkHttp.client() 是共享单例，不得全局关跟随。
    val followRedirects = opts.optBoolean("redirect", true)
    val client = noFollowJsClients.computeIfAbsent(httpClient) {
        it.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }
    val headers = HashMap<String, String>(baseHeaders)
    opts.optJSONObject("headers")?.let { h ->
        val keys = h.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            headers[k] = resolveUa(h.optString(k, ""))
        }
    }
    val cookie = opts.optString("cookie", "")
    if (cookie.isNotEmpty()) headers["Cookie"] = cookie
    if (headers.keys.none { it.equals("User-Agent", ignoreCase = true) }) {
        headers["User-Agent"] = MacCms.UA
    }
    // v1.0.67：验证后同步来的 Cookie 与 UA（VerifiedCookieStore）——
    // 命中 host 就补 Cookie（同名不覆盖脚本自带的），UA 强制成过验证时
    // 的 WebView UA（cf_clearance 绑定 UA，脚本自带的 UA 这时必须让路）。
    // MemoryCookieJar 里也有一份（验证时写进去的），这里显式再补一次。
    val verifiedCookie = VerifiedCookieStore.cookieFor(u)
    if (verifiedCookie != null) {
        headers["Cookie"] = AgeGateCookies.mergeCookie(headers["Cookie"], verifiedCookie)
    }
    val verifiedUa = VerifiedCookieStore.userAgentFor(u)
    if (verifiedUa != null) {
        headers["User-Agent"] = verifiedUa
    }
    var method = opts.optString("method", "GET").uppercase()
    var bodyText = opts.optString("body", "")
    var currentBodyBytes = bodyStreamBytes
    // v1.0.47 P1-2：请求按跳重建（跟随后续跳的 URL 会变）；每跳的超时
    // 仍用 Call.timeout()（AppHttp.get 已示范），不另建 client。
    var currentUrl = u
    // v1052 part2 P2-01：请求头按跳重建——跨站跳转时 Cookie/Authorization/
    // Referer 不带到别的站（与 AppHttp.get 同款 buildRedirectHeaders）。
    var currentHeaders = headers
    var redirects = 0
    try {
        while (true) {
            // v1.0.72 JS-6：每跳按当前 URL 合并会话 Cookie（只对当前跳的 URL）。
            val hopHeaders = if (sessionNet != null) {
                val sc = sessionNet.getCookie(currentUrl)
                if (sc.isNullOrEmpty()) currentHeaders else HashMap(currentHeaders).also {
                    it["Cookie"] = AgeGateCookies.mergeCookie(it["Cookie"], sc)
                }
            } else {
                currentHeaders
            }
            val reqBuilder = Request.Builder().url(currentUrl)
            hopHeaders.forEach { (k, v) -> reqBuilder.header(k, v) }
            if (currentBodyBytes != null) {
                reqBuilder.method(method, currentBodyBytes.toRequestBody(null))
            } else when (method) {
                "POST" -> {
                    val contentType = currentHeaders.entries.firstOrNull { it.key.equals("Content-Type", ignoreCase = true) }?.value
                        ?: "application/x-www-form-urlencoded"
                    reqBuilder.post(bodyText.toRequestBody(null))
                    reqBuilder.header("Content-Type", contentType)
                }
                "GET" -> reqBuilder.get()
                else -> reqBuilder.method(method, if (bodyText.isEmpty()) null else bodyText.toRequestBody(null))
            }
            // v1.0.43 P1-46：per-call 总超时用 Call.timeout()（连接+读取+
            // 写入全覆盖），不再为改超时另建 client。
            val call = client.newCall(reqBuilder.build())
            call.timeout().timeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            call.execute().use { resp ->
                val code = resp.code
                // 每跳 Set-Cookie 都写回会话（以前只写最后一跳，中间跳
                // 种的 Cookie 丢了，登录跳转链会断）。
                if (sessionNet != null) {
                    resp.headers("Set-Cookie").forEach { sc ->
                        try {
                            sessionNet.setCookie(currentUrl, sc)
                        } catch (_: Exception) {
                        }
                    }
                }
                // 手动跟随（只在 redirect=true 时，且只跟 301/302/303/
                // 307/308）：每跳先复检目标地址，公网起点跳到内网/本机
                // 即停，不替脚本读内网。
                val loc = if (followRedirects && code in intArrayOf(301, 302, 303, 307, 308)) {
                    resp.header("Location")
                } else {
                    null
                }
                if (loc != null) {
                    if (++redirects > 5) throw RuntimeException("重定向超过 5 次")
                    val next = URL(URL(currentUrl), loc).toString()
                    if (!PageParser.redirectTargetAllowed(u, next)) {
                        throw RuntimeException("重定向地址无效或指向内网/本机：${CrashLog.sanitizeUrlForLog(next)}")
                    }
                    // 重定向语义：303 一律改 GET（HEAD 除外）；301/302
                    // 的 POST 改 GET 并丢 body（浏览器/OkHttp 同款）；
                    // 307/308 保持方法与 body。以前每跳原样重发 POST。
                    if (code == 303 && method != "HEAD" ||
                        (code == 301 || code == 302) && method == "POST"
                    ) {
                        method = "GET"
                        bodyText = ""
                        currentBodyBytes = null
                        currentHeaders = HashMap(currentHeaders).also { h ->
                            h.keys.removeAll {
                                it.equals("Content-Type", true) || it.equals("Content-Length", true)
                            }
                        }
                    }
                    // v1052 part2 P2-01：跟随前按跳重建请求头（见上）。
                    currentHeaders = HashMap(AppHttp.buildRedirectHeaders(currentUrl, next, currentHeaders))
                    currentUrl = next
                } else {
                    // 响应头键统一小写（脚本按小写查 headers['content-type']
                    // 是惯例）；同名多值合并，不互相覆盖。
                    val headersJson = JSONObject()
                    resp.headers.toMultimap().forEach { (k, values) ->
                        headersJson.put(k.lowercase(), values.joinToString(", "))
                    }
                    val bytes = readCapped(resp.body?.byteStream(), maxResponseBytes)
                    val charset = resp.body?.contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
                    val content = String(bytes, charset)
                    // v1.0.67：撞上验证页时抛 ChallengeException（Store 认它
                    // 走 WebView 验证 + 自动重试），不要把验证页 HTML 当正常
                    // content 交给脚本解析（脚本会把它当成空列表静默返回）。
                    val markers = ChallengeDetector.findMarkers(code, resp.headers.toMultimap(), content.take(200_000))
                    if (markers.isNotEmpty()) throw ChallengeException(currentUrl, code, markers)
                    return JSONObject().put("code", code).put("headers", headersJson).put("content", content).toString()
                }
            }
        }
        // 循环内所有路径都 return 或继续下一跳，到不了这里；写给编译器看。
        throw IllegalStateException("performJsReq 循环异常退出")
    } catch (e: ChallengeException) {
        throw e
    } catch (e: Exception) {
        // 错误脱敏：URL 与异常文本里的账号/查询串不进脚本可见的报错。
        throw RuntimeException(
            "请求失败 ${CrashLog.sanitizeUrlForLog(u)}：" +
                CrashLog.sanitizeUrlsInText(e.message ?: e.javaClass.simpleName),
        )
    }
}

/** 流式读响应体，超过上限抛错（防恶意大文件撑爆内存）。 */
internal fun readCapped(stream: java.io.InputStream?, cap: Long): ByteArray {
    if (stream == null) return ByteArray(0)
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0L
    stream.use { s ->
        while (true) {
            val n = s.read(buf)
            if (n < 0) break
            total += n
            if (total > cap) throw RuntimeException("响应太大（超过 ${cap / 1024 / 1024}MB），拒绝读取")
            out.write(buf, 0, n)
        }
    }
    return out.toByteArray()
}
