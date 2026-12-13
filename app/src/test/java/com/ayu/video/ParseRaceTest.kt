package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 超级解析竞速 + flag 点名过滤 + jsonExtend/jsonMix +
 * WebView click 选择器（全部本地 HttpServer + 假 WebView 后端模拟，
 * 不用真实站点）。v1.0.88 恢复 v1.0.83：全部适用接口 +
 * 通用嗅探竞速，全败静态兜底。
 * 覆盖：① 慢接口 vs 快接口——快的胜、慢的被取消且不拖住返回、
 * ② flag 点名过滤（FongMi getParses 口径）、
 * ③ jsonExtend 串联一级、④ jsonMix 嗅探第一级返回的地址、
 * ⑤ type 0 接口走 WebView 嗅探、⑥ click 选择器透传与 buildClickJs、
 * ⑦ 总超时、⑧ 单接口超时、⑨ ParseEndpoint 纯函数。
 */
class ParseRaceTest {
    private lateinit var server: HttpServer
    private var serverExecutor: ExecutorService? = null
    private var port: Int = 0
    // 并行 race 下多线程同时记数：ConcurrentHashMap + merge 原子累加。
    private val hits = ConcurrentHashMap<String, Int>()
    private var lastSniffUrl: String? = null
    // race 里通用嗅探与接口嗅探并行跑，只记“最后一次”是谁先谁后不一定：
    // 全记下来，断言用“包含”，不用“等于最后一次”。
    private val sniffedUrls = Collections.synchronizedList(mutableListOf<String>())
    private var lastClickSelectors: List<String>? = null
    private var fakeSniffUrl: String? = null
    // 假嗅探按被嗅地址决定返回什么（默认任何地址都返回 fakeSniffUrl）：
    // jsonMix 测试里通用嗅探必须返回“找不到”，否则它瞬间胜出、把还没
    // 走到嗅探那一步的混合任务取消掉，测不到 mixpage 被嗅探。
    private var sniffAnswer: (String) -> String? = { fakeSniffUrl }

    private fun count(ex: HttpExchange) {
        val p = ex.requestURI.path.substringBefore("http")
        hits.merge(p, 1, Int::plus)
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
        sniffAnswer = { fakeSniffUrl }
        sniffedUrls.clear()
        lastSniffUrl = null
        lastClickSelectors = null
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val base = "http://public.test:$port"
        server.createContext("/real.m3u8") { ex ->
            count(ex)
            respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
        }
        server.createContext("/page") { ex ->
            count(ex)
            respond(
                ex, 200,
                """<html><body><video><source src="$base/real.m3u8"></video></body></html>""",
                "text/html",
            )
        }
        server.createContext("/empty-page") { ex ->
            count(ex)
            respond(ex, 200, "<html><body>no video here</body></html>", "text/html")
        }
        server.createContext("/parse-fast") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parse-slow") { ex ->
            count(ex)
            Thread.sleep(3000)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parse-slow5") { ex ->
            count(ex)
            Thread.sleep(5000)
            respond(ex, 500, "boom")
        }
        server.createContext("/parse-flagged") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parse-extend") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/extend2"}""", "application/json")
        }
        server.createContext("/extend2") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parse-mix") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/mixpage"}""", "application/json")
        }
        server.createContext("/mixpage") { ex ->
            count(ex)
            respond(ex, 200, "<html><body>click play</body></html>", "text/html")
        }
        // HttpServer executor=null 时是单线程串行：慢接口的 3 秒会堵住快接口
        // 与兜底请求，race 计时测的是服务器串行不是并行取消——必须给线程池。
        serverExecutor = Executors.newCachedThreadPool()
        server.executor = serverExecutor
        server.start()
        WebViewSniffer.backend = object : WebViewSniffBackend {
            override suspend fun sniff(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Long,
                clickSelectors: List<String>,
            ): WebViewSniffResult {
                lastSniffUrl = url
                sniffedUrls.add(url)
                lastClickSelectors = clickSelectors
                val found = sniffAnswer(url)
                return WebViewSniffResult(found, null, if (found == null) "假后端嗅探不到" else "")
            }
        }
    }

    @After
    fun tearDown() {
        WebViewSniffer.backend = null
        WebViewSniffer.clearCookies()
        server.stop(0)
        serverExecutor?.shutdownNow()
        serverExecutor = null
        AppDns.clearCache()
    }

    private fun base(): String = "http://public.test:$port"

    @Test
    fun race_fastEndpointBeatsSlowOne() = runBlocking {
        fakeSniffUrl = null
        val parses = listOf(
            MacCms.ParseEndpoint("慢接口", "${base()}/parse-slow"),
            MacCms.ParseEndpoint("快接口", "${base()}/parse-fast"),
        )
        val start = System.currentTimeMillis()
        val r = MacCms.resolveViaParses("${base()}/page", parses, emptyMap())
        val elapsed = System.currentTimeMillis() - start
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals(1, hits["/parse-slow"])
        assertEquals(1, hits["/parse-fast"])
        // 快的胜了就立刻返回，不等慢接口的 3 秒
        assertTrue("elapsed=$elapsed", elapsed < 2500)
    }

    @Test
    fun flagMatching_referenceGetParsesSemantics() = runBlocking {
        fakeSniffUrl = null
        val flagged = MacCms.ParseEndpoint("只解优酷", "${base()}/parse-flagged", 1, listOf("youku"))
        val open = MacCms.ParseEndpoint("开放接口", "${base()}/parse-fast", 1)
        // v1.0.88 恢复 v1.0.83 matchesFlag：点名接口与无 flag
        // 通用接口都参加竞速，点名不排除通用接口。
        val r = MacCms.resolveViaParses(
            "${base()}/page", listOf(flagged, open), emptyMap(), flag = "YOUKU",
        )
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals(1, hits["/parse-flagged"])
        assertEquals(1, hits["/parse-fast"])
        // 线路名不在任何接口 flag 里：flagged 不参加，通用接口参加。
        hits.clear()
        val r2 = MacCms.resolveViaParses(
            "${base()}/page", listOf(flagged, open), emptyMap(), flag = "mgtv",
        )
        assertEquals("${base()}/real.m3u8", r2.play?.url)
        assertEquals(0, hits["/parse-flagged"] ?: 0)
        assertEquals(1, hits["/parse-fast"])
    }

    @Test
    fun jsonExtend_chainsSecondLevel() = runBlocking {
        fakeSniffUrl = null
        val ep = MacCms.ParseEndpoint("串联接口", "${base()}/parse-extend", 2)
        val r = MacCms.resolveViaParses("${base()}/page", listOf(ep), emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals(1, hits["/parse-extend"])
        // v1.0.95 用户 diff：第一级返回无后缀中间地址时先探媒体类型，
        // 再 GET 串联取址，故 /extend2 命中 2 次（结果仍为 real.m3u8）。
        assertEquals(2, hits["/extend2"])
        assertTrue("note=${r.play?.note}", r.play?.note?.contains("jsonExtend 串联") == true)
    }

    @Test
    fun jsonMix_sniffsFirstLevelUrl() = runBlocking {
        fakeSniffUrl = "${base()}/real.m3u8"
        // 只有第一级返回的 mixpage 能被嗅到：原始播放页的通用嗅探返回
        // “找不到”，不然它瞬间胜出、混合任务还没走到嗅探就被取消。
        sniffAnswer = { u -> if (u == "${base()}/mixpage") fakeSniffUrl else null }
        val ep = MacCms.ParseEndpoint("混合接口", "${base()}/parse-mix", 3)
        val r = MacCms.resolveViaParses("${base()}/page", listOf(ep), emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertEquals(1, hits["/parse-mix"])
        // 通用嗅探原始页与 jsonMix 第二层嗅探并行（v1.0.83 竞速）。
        assertTrue("sniffed=$sniffedUrls", sniffedUrls.contains("${base()}/mixpage"))
        assertTrue("note=${r.play?.note}", r.play?.note?.contains("jsonMix 嗅探") == true)
    }

    @Test
    fun type0_webEndpointSniffed() = runBlocking {
        fakeSniffUrl = "${base()}/real.m3u8"
        val ep = MacCms.ParseEndpoint("网页接口", "${base()}/webparse?u=", 0)
        val r = MacCms.resolveViaParses("${base()}/page", listOf(ep), emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
        // v1.0.99：通用嗅探延后 1.2 秒，type 0 接口先嗅到则通用
        // 嗅探不启动、零流量（以前两页并行加载抢带宽）。
        assertTrue("sniffed=$sniffedUrls", sniffedUrls.any { it.startsWith("${base()}/webparse?u=") })
        assertTrue("sniffed=$sniffedUrls", !sniffedUrls.contains("${base()}/page"))
    }

    @Test
    fun clickSelectors_passedToSniffer() = runBlocking {
        // 假后端只在收到 click 选择器时才“点出”地址：证明 click 接线真的走到嗅探
        fakeSniffUrl = "${base()}/real.m3u8"
        // 无配置接口时通用嗅探参加竞速。
        val r = MacCms.resolvePlayUrlDetailed("${base()}/page", "", emptyList())
        // 嗅探带回 Referer 等防盗链头，HLS 经本地代理喂系统内核。
        assertTrue("url=${r.play?.url}", r.play?.url?.startsWith("http://127.0.0.1:") == true)
        val selectors = lastClickSelectors
        assertTrue(selectors?.contains("video") == true)
        assertTrue(selectors?.contains(".vjs-big-play-button") == true)
    }

    @Test
    fun buildClickJs_containsSelectorsAndClick() {
        val js = WebViewSniffer.buildClickJs(listOf(".play-btn", "video"))
        assertTrue(js.contains(".play-btn"))
        assertTrue(js.contains("video"))
        assertTrue(js.contains("click()"))
        assertTrue(js.contains("play()"))
        assertEquals("", WebViewSniffer.buildClickJs(emptyList()))
    }

    @Test
    fun totalTimeout_allSlowFail() = runBlocking {
        fakeSniffUrl = null
        val parses = listOf(MacCms.ParseEndpoint("慢接口", "${base()}/parse-slow5"))
        val start = System.currentTimeMillis()
        val r = MacCms.resolveViaParses(
            "${base()}/empty-page", parses, emptyMap(),
            totalTimeoutMs = 1200L, perEndpointTimeoutMs = 5000L,
            // v1.0.77：playTimeoutSec=0 表示源未配置超时、不扩展总超时——
            // 否则按 TVBoxOS 公式 max(总超时, 源超时+1 秒)，默认 15 秒会把
            // 这里的 1200ms 小预算抬到 16 秒，总超时路径验不到（见
            // resolveTotalTimeoutMs 的单测钉死公式本身）。
            playTimeoutSec = 0,
        )
        val elapsed = System.currentTimeMillis() - start
        assertNull(r.play)
        assertTrue("reason=${r.reason}", r.reason.contains("超时"))
        // 竞速总超时后还有静态兜底一步（v1.0.83），总耗时仍有界。
        assertTrue("elapsed=$elapsed", elapsed < 20000)
    }

    @Test
    fun perEndpointTimeout_slowEndpointFailsFast() = runBlocking {
        fakeSniffUrl = null
        val parses = listOf(MacCms.ParseEndpoint("慢接口", "${base()}/parse-slow5"))
        val start = System.currentTimeMillis()
        val r = MacCms.resolveViaParses(
            "${base()}/empty-page", parses, emptyMap(),
            totalTimeoutMs = 20_000L, perEndpointTimeoutMs = 1000L,
        )
        val elapsed = System.currentTimeMillis() - start
        assertNull(r.play)
        assertTrue("reason=${r.reason}", r.reason.contains("超时"))
        // 阻塞读被 disconnect 顶出来：不等服务器的 5 秒就收尾
        assertTrue("elapsed=$elapsed", elapsed < 4000)
    }

    @Test
    fun parseEndpoint_flagHelpers() {
        // v1.0.86：type 4 是超级解析（type1+type0 聚合），不再归一成 1。
        assertEquals(4, MacCms.ParseEndpoint.normalizeType(4))
        assertEquals(1, MacCms.ParseEndpoint.normalizeType(9))
        assertEquals(0, MacCms.ParseEndpoint.normalizeType(0))
        assertEquals(1, MacCms.ParseEndpoint.normalizeType(-1))
        assertEquals(listOf("youku", "IQIYI"), MacCms.ParseEndpoint.flagsFromExt("""{"flag": ["youku", "IQIYI"]}"""))
        assertEquals(listOf("mgtv"), MacCms.ParseEndpoint.flagsFromExt("""{"flags": "mgtv"}"""))
        assertEquals(listOf("a", "b"), MacCms.ParseEndpoint.flagsFromExt("""["a", "b"]"""))
        assertEquals(listOf("youku"), MacCms.ParseEndpoint.flagsFromExt("youku"))
        assertEquals(emptyList<String>(), MacCms.ParseEndpoint.flagsFromExt("not json {"))
        assertEquals(emptyList<String>(), MacCms.ParseEndpoint.flagsFromExt(""))
        val open = MacCms.ParseEndpoint("开放", "http://x/")
        assertTrue(open.matchesFlag("youku"))
        assertTrue(open.matchesFlag(""))
        val restricted = MacCms.ParseEndpoint("受限", "http://x/", 1, listOf("youku"))
        assertTrue(restricted.matchesFlag("YOUKU"))
        assertTrue(!restricted.matchesFlag("mgtv"))
        assertTrue(!restricted.matchesFlag(""))
        val fromConfig = MacCms.ParseEndpoint.of("配置", "http://x/", 9, """{"flag": ["mgtv"]}""")
        assertEquals(1, fromConfig.type)
        assertEquals(listOf("mgtv"), fromConfig.flags)
    }
}
