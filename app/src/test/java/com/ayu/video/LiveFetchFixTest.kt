package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import javax.net.ssl.SSLPeerUnverifiedException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * v1.0.24 直播拉取报错：301 手动跟随 + 报错文案人话（本地 HttpServer 模拟，
 * 不用真实站点）。v1.0.32：证书校验改信任全部（对齐 FongMi），http 回退
 * 已删（域名不符再也不会抛）；新覆盖见 ③⑥。
 * 覆盖：① 301 跟过去拿到播放列表（以前直接抛“HTTP 301”当失败）、
 * ② 重定向循环 5 跳后报“重定向超过 5 次”、③ 信任全部证书的两个部件
 * （HostnameVerifier 恒 true、X509TrustManager 空实现不抛错）、
 * ④ isHostnameMismatch 认 Android/JVM 两种证书域名不符文案、其他异常不认
 * （friendlyFetchError 的证书分支仍用它，旧报错文案继续有人话）、
 * ⑤ friendlyFetchError 证书类不再 dump sha1/DN、重定向类有人话、
 * ⑥ https 指到明文端口（握手失败、不是域名不符）仍抛错（信任全部证书
 * 修不了明文端口，不是万能）。
 */
class LiveFetchFixTest {
    private lateinit var server: HttpServer
    private var serverExecutor: ExecutorService? = null
    private var port: Int = 0
    private val hits = mutableMapOf<String, Int>()

    private fun count(ex: HttpExchange) {
        val p = ex.requestURI.path
        hits[p] = (hits[p] ?: 0) + 1
    }

    private fun respond(ex: HttpExchange, code: Int, body: String, contentType: String = "text/plain") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun base(): String = "http://127.0.0.1:$port"

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val base = base()
        server.createContext("/list.txt") { ex ->
            count(ex)
            respond(ex, 200, "CCTV1,#genre#\nhttp://127.0.0.1:$port/cctv1.flv\n")
        }
        server.createContext("/redir301") { ex ->
            count(ex)
            ex.responseHeaders.set("Location", "$base/list.txt")
            ex.sendResponseHeaders(301, -1)
            ex.responseBody.close()
        }
        server.createContext("/loop") { ex ->
            count(ex)
            ex.responseHeaders.set("Location", "$base/loop")
            ex.sendResponseHeaders(301, -1)
            ex.responseBody.close()
        }
        serverExecutor = Executors.newCachedThreadPool()
        server.executor = serverExecutor
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        serverExecutor?.shutdownNow()
        serverExecutor = null
    }

    @Test
    fun fetchConfigText_follows301() = runBlocking {
        val text = MacCms.fetchConfigText("${base()}/redir301")
        assertTrue(text.contains("CCTV1"))
        assertEquals(1, hits["/redir301"])
        assertEquals(1, hits["/list.txt"])
    }

    @Test
    fun fetchConfigText_redirectLoopFailsAfter5() = runBlocking {
        try {
            MacCms.fetchConfigText("${base()}/loop")
            fail("重定向循环应抛异常")
        } catch (e: RuntimeException) {
            assertTrue("实际：${e.message}", e.message?.contains("重定向超过 5 次") == true)
        }
        assertEquals(6, hits["/loop"])
    }

    @Test
    fun trustAllParts_acceptAnything() {
        // v1.0.32：信任全部证书的两个部件——HostnameVerifier 对任意域名
        // 都返回 true；X509TrustManager 的 checkServerTrusted 空实现，
        // 任意证书链都不抛错；acceptedIssuers 为空。
        assertTrue(MacCms.trustAllHostnameVerifier.verify("any.domain.example", null))
        MacCms.trustAllManager.checkServerTrusted(emptyArray(), "RSA")
        MacCms.trustAllManager.checkClientTrusted(emptyArray(), "RSA")
        assertEquals(0, MacCms.trustAllManager.acceptedIssuers.size)
        // socketFactory 的 lazy 初始化由 https 指明文端口那条测试触发
        // （applyTrustAll 在 HttpsURLConnection 上取它），这里不重复断言。
    }

    @Test
    fun isHostnameMismatch_recognizesBothForms() {
        // Android 侧：Hostname … not verified
        assertTrue(
            MacCms.isHostnameMismatch(
                SSLPeerUnverifiedException("Hostname amchls.wns.live not verified"),
            ),
        )
        // JVM 侧：CertificateException（No subject alternative … matching）
        assertTrue(
            MacCms.isHostnameMismatch(
                RuntimeException(
                    "handshake",
                    java.security.cert.CertificateException(
                        "No subject alternative DNS name matching amchls.wns.live found.",
                    ),
                ),
            ),
        )
        // 其他异常不认：过期证书、自签、域名解析失败、普通超时
        assertFalse(MacCms.isHostnameMismatch(RuntimeException("certificate expired")))
        assertFalse(MacCms.isHostnameMismatch(java.net.UnknownHostException("example.com")))
        assertFalse(MacCms.isHostnameMismatch(RuntimeException("timeout")))
        assertFalse(MacCms.isHostnameMismatch(null))
    }

    @Test
    fun friendlyFetchError_certErrorIsHumanReadable() {
        // 直播那路：https 与 http 都失败，报错里写了“已试过 http”
        val tried = friendlyFetchError(RuntimeException("证书与域名不符，已试过 http 仍失败"))
        assertTrue("实际：$tried", tried.contains("证书与域名不符"))
        assertTrue("实际：$tried", tried.contains("已试过 http"))
        assertFalse("不能 dump 证书细节", tried.contains("sha1") || tried.contains("subjectAltNames"))
        // 原始证书异常（Android 文案）也不 dump、不谎称试过 http
        val raw = friendlyFetchError(
            SSLPeerUnverifiedException(
                "Hostname amchls.wns.live not verified (certificate is for setmixhls.persiana.live)",
            ),
        )
        assertTrue("实际：$raw", raw.contains("证书与域名不符"))
        assertFalse("实际：$raw", raw.contains("已试过 http"))
        assertFalse("实际：$raw", raw.contains("setmixhls"))
        // 重定向类
        assertTrue(friendlyFetchError(RuntimeException("重定向超过 5 次")).contains("重定向次数过多"))
        assertTrue(friendlyFetchError(RuntimeException("HTTP 301（重定向无地址）")).contains("重定向失败"))
    }

    @Test
    fun friendlyFetchError_timeoutUsesRealSeconds() {
        // v1.0.31：超时文案的秒数按真实超时写——直播拉取 30 秒，不再写死 10 秒。
        assertEquals(
            "网络超时（30秒），请检查网络",
            friendlyFetchError(java.net.SocketTimeoutException("Read timed out"), timeoutSeconds = 30),
        )
        // 不传时沿用旧的 10 秒（配置导入单次超时本来就是 10 秒）。
        assertEquals(
            "网络超时（10秒），请检查网络",
            friendlyFetchError(java.net.SocketTimeoutException("Read timed out")),
        )
        // 总时限抛的 RuntimeException 本身已写清 30 秒，原样过，不再转译。
        assertEquals(
            "拉取超时（30 秒未完成）",
            friendlyFetchError(RuntimeException("拉取超时（30 秒未完成）")),
        )
    }

    @Test
    fun fetchConfigText_httpsToPlainPortStillFails() = runBlocking {
        // https 指到明文端口：握手失败，不是域名不符，信任全部证书也修
        // 不了明文端口，仍抛错。
        try {
            MacCms.fetchConfigText("https://127.0.0.1:$port/list.txt")
            fail("握手失败应抛异常")
        } catch (_: Exception) {
        }
        // 明文端口上没有收到任何 http 请求（没降级去请求它）
        assertEquals(null, hits["/list.txt"])
    }
}
