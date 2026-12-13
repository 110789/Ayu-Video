package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.15 阶段 6：播放地址解析链测试（全部本地 HttpServer 模拟，不用真实站点）。
 * 覆盖（v1.0.88 恢复 v1.0.83 口径）：① 全部接口 + 通用嗅探竞速、
 * ② 直链验活、带 header 经本机代理、③ 死直链判失败换线、
 * ④ 解析返回的 Referer 优先于站点 header、⑤ proxy:// 结果经
 * 本机代理转发、⑥ 通用嗅探、⑦ 失败原因如实返回、
 * ⑧ WebView 取到的 cookie 被解析接口请求复用。
 */
class ResolveChainTest {
    private lateinit var server: HttpServer
    private var port: Int = 0
    private val hits = mutableMapOf<String, Int>()
    private val seenReferer = mutableMapOf<String, String>()
    private val seenCookie = mutableMapOf<String, String>()
    private val steps = mutableListOf<String>()

    private fun count(ex: HttpExchange) {
        // TVBox 解析接口是把编码后的目标地址直接拼在端点后面（无 ? 分隔），
        // 请求路径会是 /parse1http%3A…，按端点名（http 之前的部分）取键。
        val p = ex.requestURI.path.substringBefore("http")
        hits[p] = (hits[p] ?: 0) + 1
        seenReferer[p] = ex.requestHeaders.getFirst("Referer") ?: ""
        seenCookie[p] = ex.requestHeaders.getFirst("Cookie") ?: ""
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
        server.createContext("/auth.m3u8") { ex ->
            count(ex)
            if (ex.requestHeaders.getFirst("Referer") != "https://site.test/") {
                respond(ex, 403, "forbidden")
            } else {
                respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
            }
        }
        server.createContext("/cookie.m3u8") { ex ->
            count(ex)
            if ((ex.requestHeaders.getFirst("Cookie") ?: "").contains("auth=1")) {
                respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
            } else {
                respond(ex, 403, "forbidden")
            }
        }
        server.createContext("/seg.ts") { ex ->
            count(ex)
            respond(ex, 200, "SEG")
        }
        server.createContext("/parse1") { ex ->
            count(ex)
            respond(ex, 500, "boom")
        }
        server.createContext("/parse2") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parseReferer") { ex ->
            count(ex)
            respond(
                ex, 200,
                """{"url": "$base/real.m3u8", "header": {"Referer": "https://parse.test/"}}""",
                "application/json",
            )
        }
        server.createContext("/parseProxy") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "proxy://$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/page") { ex ->
            count(ex)
            respond(
                ex, 200,
                """<html><head><title>Test</title></head><body><video><source src="$base/real.m3u8"></video></body></html>""",
                "text/html",
            )
        }
        server.createContext("/empty-page") { ex ->
            count(ex)
            respond(ex, 200, "<html><head><title>Empty</title></head><body>no video here</body></html>", "text/html")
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

    private fun get(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.connect()
        val code = conn.responseCode
        val body = try {
            conn.inputStream.readBytes().toString(Charsets.UTF_8)
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
        return code to body
    }

    @Test
    fun raceFailover_firstParseFailsSecondSucceeds() = runBlocking {
        // v1.0.23：顺序改并行 race——两个接口同时跑，失败的记原因、成功的胜；
        // WebView 嗅探一步也同时在跑（测试里没注入后端，未初始化、立刻失败）。
        val raw = "${base()}/page"
        val parses = listOf(
            MacCms.ParseEndpoint("解析1", "${base()}/parse1"),
            MacCms.ParseEndpoint("解析2", "${base()}/parse2"),
        )
        val r = MacCms.resolveViaParses(raw, parses, emptyMap(), onStep = { steps.add(it) })
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals(1, hits["/parse1"])
        assertEquals(1, hits["/parse2"])
        assertTrue(steps.isNotEmpty())
    }

    @Test
    fun directWithHeadersVerifiedThenProxy() = runBlocking {
        val siteHeaders = mapOf("Referer" to "https://site.test/")
        val r = MacCms.resolvePlayUrlDetailed(
            "${base()}/auth.m3u8?x=1", "", emptyList(), siteHeaders,
        )
        // 需 Referer 的 m3u8 走本机代理：播放地址是代理地址，Referer 保留
        assertTrue(r.play?.url?.startsWith("http://127.0.0.1:") == true)
        assertTrue(r.play?.url?.contains("/s/") == true)
        assertEquals("https://site.test/", r.play?.referer)
        // 代理地址真能播：取回来是改写后的播放列表（v1.0.44 P1-47：
        // 目标是 public.test——serve 的 validRemoteUrl 门放行主机名，
        // W4 的 P2-22b 又把 serve 取流改走 OkHttp + AppDns，public.test
        // 按缓存连到本机服务，所以端到端仍能跑）。
        val (code, body) = get(r.play!!.url)
        assertEquals(200, code)
        assertTrue(body.contains("#EXTM3U"))
        assertEquals("https://site.test/", seenReferer["/auth.m3u8"])
        // v1.0.89：不带 Referer 验活 403 不再判死——fail-open 交给
        // 播放器试（经本地代理带头转发），未验活标记 verified=false。
        val r2 = MacCms.resolvePlayUrlDetailed(
            "${base()}/auth.m3u8?x=2", "", emptyList(), emptyMap(),
        )
        assertTrue(r2.play != null)
        assertFalse(r2.play!!.verified)
    }

    @Test
    fun deadDirectFailsVerifyAndSwitchesLine() = runBlocking {
        // v1.0.99：直链零串行验活直喂播放器，解析层不请求死链、
        // 也不走解析接口；死链由播放器硬错误触发换线阶梯
        // （极简壳“错误才兜底”口径）。
        val parses = listOf(MacCms.ParseEndpoint("解析2", "${base()}/parse2"))
        val r = MacCms.resolvePlayUrlDetailed("${base()}/dead.m3u8", "", parses, emptyMap())
        assertEquals("${base()}/dead.m3u8", r.play?.url)
        assertEquals(0, hits["/dead.m3u8"] ?: 0)
        assertEquals(0, hits["/parse2"] ?: 0)
    }

    @Test
    fun parseReturnedRefererWinsOverSiteHeader() = runBlocking {
        val siteHeaders = mapOf("Referer" to "https://site.test/")
        val parses = listOf(MacCms.ParseEndpoint("解析R", "${base()}/parseReferer"))
        val r = MacCms.resolveViaParses("${base()}/page", parses, siteHeaders)
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals("https://parse.test/", r.play?.referer)
        // 解析返回的 header 也进了 play.headers
        assertEquals("https://parse.test/", r.play?.headers?.get("Referer"))
    }

    @Test
    fun proxySchemeResultGoesThroughLocalProxy() = runBlocking {
        val parses = listOf(MacCms.ParseEndpoint("解析P", "${base()}/parseProxy"))
        val r = MacCms.resolveViaParses("${base()}/page", parses, emptyMap())
        assertTrue(r.play?.url?.startsWith("http://127.0.0.1:") == true)
        assertTrue(r.play?.url?.contains("/s/") == true)
        val (code, body) = get(r.play!!.url)
        assertEquals(200, code)
        assertTrue(body.contains("#EXTM3U"))
    }

    @Test
    fun webViewSniffFakeBackendSuccess() = runBlocking {
        WebViewSniffer.backend = object : WebViewSniffBackend {
            override suspend fun sniff(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Long,
                clickSelectors: List<String>,
            ): WebViewSniffResult = WebViewSniffResult("${base()}/real.m3u8", null, "")
        }
        // 无配置接口时通用嗅探仍参加竞速。
        val r = MacCms.resolvePlayUrlDetailed("${base()}/page", "", emptyList())
        assertTrue("url=${r.play?.url}", r.play?.url?.startsWith("http://127.0.0.1:") == true)
        assertEquals("${base()}/page", r.play?.referer)
    }

    @Test
    fun parseFailureReturnsReasonImmediately() = runBlocking {
        val parses = listOf(MacCms.ParseEndpoint("解析1", "${base()}/parse1"))
        val r = MacCms.resolveViaParses("${base()}/empty-page", parses, emptyMap())
        assertNull(r.play)
        assertTrue(r.reason.isNotEmpty())
    }

    @Test
    fun sniffedCookieIsReusedByParseRequests() = runBlocking {
        // 模拟真实 WebView 后端在嗅探后记住的验证 cookie：
        // 解析接口请求带上同站 cookie。
        WebViewSniffer.rememberCookie("${base()}/parse2", "auth=1")
        assertEquals("auth=1", WebViewSniffer.cookieFor("${base()}/parse2"))
        val parses = listOf(MacCms.ParseEndpoint("解析2", "${base()}/parse2"))
        val r = MacCms.resolveViaParses("${base()}/page", parses, emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals("auth=1", seenCookie["/parse2"])
    }
}
