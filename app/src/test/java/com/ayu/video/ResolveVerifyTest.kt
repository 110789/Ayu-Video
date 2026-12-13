package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress

/**
 * v1.0.88：恢复 v1.0.83 结果验活（本地 HttpServer 模拟）。
 * 快的死链/垃圾结果不能抢赢慢的好接口；静态兜底恢复。
 */
class ResolveVerifyTest {
    private lateinit var server: HttpServer
    private var port: Int = 0
    private val hits = mutableMapOf<String, Int>()

    private fun count(ex: HttpExchange) {
        val p = ex.requestURI.path.substringBefore("http")
        hits[p] = (hits[p] ?: 0) + 1
    }

    private fun respond(ex: HttpExchange, code: Int, body: String, contentType: String = "text/plain") {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    private fun m3u8(): String = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:10.0,\nseg.ts\n#EXT-X-ENDLIST\n"

    @Before
    fun setUp() {
        // v1.0.44 P1-47：全局测试开关已删。MacCms 解析链
        // 内部调的是无参版 validRemoteUrl、没有 allowLocal 参数可传，
        // 改走 public.test + AppDns 缓存（Audit43NetTest 同款做法）：
        // 主机名看似公网、validRemoteUrl 放行，OkHttp 按缓存连本机服务。
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val base = "http://public.test:$port"
        server.createContext("/dead.m3u8") { ex ->
            count(ex)
            respond(ex, 404, "not found")
        }
        server.createContext("/real.m3u8") { ex ->
            count(ex)
            respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
        }
        server.createContext("/page.html") { ex ->
            count(ex)
            respond(ex, 200, "<html><body>not a video</body></html>", "text/html")
        }
        server.createContext("/page") { ex ->
            count(ex)
            respond(
                ex, 200,
                """<html><head><title>Test</title></head><body><video><source src="$base/real.m3u8"></video></body></html>""",
                "text/html",
            )
        }
        server.createContext("/page-dead") { ex ->
            count(ex)
            respond(
                ex, 200,
                """<html><head><title>Dead</title></head><body><video><source src="$base/dead.m3u8"></video></body></html>""",
                "text/html",
            )
        }
        server.createContext("/empty-page") { ex ->
            count(ex)
            respond(ex, 200, "<html><head><title>Empty</title></head><body>no video here</body></html>", "text/html")
        }
        server.createContext("/parse404") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/dead.m3u8"}""", "application/json")
        }
        server.createContext("/parsePage") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/page.html"}""", "application/json")
        }
        server.createContext("/parsePageFlag") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/page.html", "parse": 1}""", "application/json")
        }
        server.createContext("/parseLive") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parseRegexDead") { ex ->
            count(ex)
            respond(ex, 200, "play here: $base/dead.m3u8 enjoy", "text/plain")
        }
        server.executor = null
        server.start()
    }

    @After
    fun tearDown() {
        WebViewSniffer.backend = null
        WebViewSniffer.clearCookies()
        server.stop(0)
        AppDns.clearCache()
    }

    private fun base(): String = "http://public.test:$port"

    /** WebView 嗅探假后端：固定返回给定地址（传 null 表示嗅探不到）。 */
    private fun fakeSniff(foundUrl: String?) {
        WebViewSniffer.backend = object : WebViewSniffBackend {
            override suspend fun sniff(
                u: String,
                headers: Map<String, String>,
                timeoutMs: Long,
                clickSelectors: List<String>,
            ): WebViewSniffResult = WebViewSniffResult(
                foundUrl, null,
                if (foundUrl == null) "内置浏览器嗅探没找到播放地址" else "",
            )
        }
    }

    @Test
    fun parseReturnsDeadM3u8_rejectedStaticFallbackWins() = runBlocking {
        fakeSniff(null)
        val parses = listOf(MacCms.ParseEndpoint("解析404", "${base()}/parse404"))
        val r = MacCms.resolveViaParses("${base()}/page", parses, emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertTrue((hits["/dead.m3u8"] ?: 0) >= 1)
    }

    @Test
    fun parseReturnsPageUrlWithoutFlag_notAcceptedAsPlay() = runBlocking {
        fakeSniff(null)
        val parses = listOf(MacCms.ParseEndpoint("解析页", "${base()}/parsePage"))
        val r = MacCms.resolveViaParses("${base()}/empty-page", parses, emptyMap())
        assertNull(r.play)
    }

    @Test
    fun parseReturnsPageUrlWithParseFlag_sniffsNextLayer() = runBlocking {
        fakeSniff("${base()}/real.m3u8")
        val parses = listOf(MacCms.ParseEndpoint("解析页", "${base()}/parsePageFlag"))
        val r = MacCms.resolveViaParses("${base()}/empty-page", parses, emptyMap())
        // TVBoxOS 口径：parse=1 再 WebView 嗅探返回地址一层。
        assertEquals("${base()}/real.m3u8", r.play?.url)
    }

    @Test
    fun parseReturnsLiveM3u8_accepted() = runBlocking {
        val parses = listOf(MacCms.ParseEndpoint("解析活", "${base()}/parseLive"))
        val r = MacCms.resolveViaParses("${base()}/page", parses, emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals(1, hits["/parseLive"])
    }

    @Test
    fun regexDeadM3u8_rejected() = runBlocking {
        fakeSniff(null)
        val parses = listOf(MacCms.ParseEndpoint("解析正则", "${base()}/parseRegexDead"))
        val r = MacCms.resolveViaParses("${base()}/empty-page", parses, emptyMap())
        assertNull(r.play)
        assertTrue((hits["/dead.m3u8"] ?: 0) >= 1)
    }

    @Test
    fun webViewSniffDeadResult_rejectedStaticFallbackWins() = runBlocking {
        fakeSniff("${base()}/dead.m3u8")
        val r = MacCms.resolvePlayUrlDetailed("${base()}/page", "", emptyList())
        assertTrue("url=${r.play?.url}", r.play?.url?.contains("real.m3u8") == true ||
            r.play?.url?.startsWith("http://127.0.0.1:") == true)
        assertTrue((hits["/dead.m3u8"] ?: 0) >= 1)
    }

    @Test
    fun noParses_staticFallbackTried() = runBlocking {
        fakeSniff(null)
        val r = MacCms.resolveViaParses("${base()}/page", emptyList(), emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
    }
}
