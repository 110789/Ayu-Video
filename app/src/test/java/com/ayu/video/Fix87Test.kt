package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * v1.0.88 回归：承认 v1.0.87 单 ParseJob 真机造成大多数源不能
 * 解析，恢复 v1.0.83 成功路径（全部适用接口 + 通用嗅探竞速、
 * 静态兜底、验活、/play/ 与 /share/ 快路），只保留手动打断、
 * 嗅探排队超时与单线硬超时防卡死。
 */
class Fix87Test {

    private lateinit var server: HttpServer
    private var serverExecutor: ExecutorService? = null
    private var port: Int = 0
    private val hits = ConcurrentHashMap<String, Int>()
    private val sniffedUrls = Collections.synchronizedList(mutableListOf<String>())
    private var sniffAnswer: (String) -> String? = { null }

    private fun count(ex: HttpExchange) {
        hits.merge(ex.requestURI.path, 1, Int::plus)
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
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
        sniffedUrls.clear()
        sniffAnswer = { null }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val base = "http://public.test:$port"
        server.createContext("/real.m3u8") { ex ->
            count(ex); respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
        }
        server.createContext("/dead.m3u8") { ex -> count(ex); respond(ex, 404, "gone") }
        server.createContext("/page") { ex ->
            count(ex)
            respond(ex, 200, "<html><body>no static video</body></html>", "text/html")
        }
        server.createContext("/static-page") { ex ->
            count(ex)
            respond(
                ex, 200,
                """<html><body><video><source src="$base/real.m3u8"></video></body></html>""",
                "text/html",
            )
        }
        server.createContext("/parse-good") { ex ->
            count(ex); Thread.sleep(400)
            respond(ex, 200, """{"url":"$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parse-dead-fast") { ex ->
            count(ex)
            respond(ex, 200, """{"url":"$base/dead.m3u8"}""", "application/json")
        }
        server.createContext("/parse-garbage-fast") { ex ->
            count(ex)
            respond(ex, 200, """{"url":"$base/page"}""", "application/json")
        }
        server.createContext("/play/abc") { ex ->
            count(ex); respond(ex, 200, "<html></html>", "text/html")
        }
        server.createContext("/play/abc/index.m3u8") { ex ->
            count(ex); respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
        }
        server.createContext("/share/abc") { ex ->
            count(ex)
            ex.responseHeaders.set("Location", "$base/real.m3u8")
            ex.sendResponseHeaders(302, -1)
            ex.close()
        }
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
                sniffedUrls.add(url)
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
    fun gsyunTypeMacLine_allInterfacesRaceNotSingleSniff() = runBlocking {
        val parses = listOf(
            MacCms.ParseEndpoint("解析A", "${base()}/parse-good", 1),
            MacCms.ParseEndpoint("解析B", "${base()}/parse-dead-fast", 1),
        )
        val r = MacCms.resolvePlayUrlDetailed(
            "${base()}/page", "", parses, flag = "gsyun",
        )
        assertEquals("${base()}/real.m3u8", r.play?.url)
        assertTrue("hits=$hits", hits.keys.any { it.startsWith("/parse-good") })
        // v1.0.99：通用嗅探延后 1.2 秒，JSON 接口先胜则嗅探零流量
        // （以前立即并行加载整页抢带宽）。
        assertTrue("sniffed=$sniffedUrls", sniffedUrls.isEmpty())
    }

    @Test
    fun fastDeadOrGarbageParse_doesNotBeatSlowVerified() = runBlocking {
        val parses = listOf(
            MacCms.ParseEndpoint("快死链", "${base()}/parse-dead-fast", 1),
            MacCms.ParseEndpoint("快垃圾", "${base()}/parse-garbage-fast", 1),
            MacCms.ParseEndpoint("慢好接口", "${base()}/parse-good", 1),
        )
        val r = MacCms.resolveViaParses("${base()}/page", parses, emptyMap(), flag = "gsyun")
        assertEquals("${base()}/real.m3u8", r.play?.url)
    }

    @Test
    fun staticFallback_restored() = runBlocking {
        val r = MacCms.resolveViaParses("${base()}/static-page", emptyList(), emptyMap())
        assertEquals("${base()}/real.m3u8", r.play?.url)
    }

    @Test
    fun playGuessAndShareRedirect_restored() = runBlocking {
        val play = MacCms.resolvePlayUrlDetailed("${base()}/play/abc", "", emptyList())
        assertEquals("${base()}/play/abc/index.m3u8", play.play?.url)
        val share = MacCms.resolvePlayUrlDetailed("${base()}/share/abc", "", emptyList())
        assertEquals("${base()}/real.m3u8", share.play?.url)
    }

    @Test
    fun budgets_notShorterThanV1083() {
        assertEquals(20_000L, MacCms.resolveTotalTimeoutMs(20_000, 15))
        assertEquals(61_000L, MacCms.resolveTotalTimeoutMs(20_000, 60))
        assertEquals(45_000L, MacCms.resolveHardTimeoutMs(15))
        assertEquals(86_000L, MacCms.resolveHardTimeoutMs(60))
    }

    @Test
    fun sniffQueueTimeout_countsFromQueueing() : Unit = runBlocking {
        WebViewSniffer.backend = object : WebViewSniffBackend {
            override suspend fun sniff(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Long,
                clickSelectors: List<String>,
            ): WebViewSniffResult {
                delay(5000)
                return WebViewSniffResult("https://cdn.test/a.m3u8", null, "")
            }
        }
        val first = async { WebViewSniffer.sniff("https://site.test/1", timeoutMs = 10_000) }
        delay(200)
        val start = System.currentTimeMillis()
        val second = WebViewSniffer.sniff("https://site.test/2", timeoutMs = 1000)
        val elapsed = System.currentTimeMillis() - start
        assertEquals(null, second.url)
        assertTrue(second.reason.contains("超时"))
        assertTrue("elapsed=$elapsed", elapsed < 3000)
        first.cancel()
        try {
            first.await()
        } catch (_: CancellationException) {
        }
    }

    @Test
    fun hardTimeout_manualCancelStopsChild() : Unit = runBlocking {
        var childCancelled = false
        var result = ""
        val job = launch {
            try {
                SpiderJarLoader.withHardTimeout(60_000) {
                    try {
                        delay(60_000)
                        "done"
                    } catch (e: CancellationException) {
                        childCancelled = true
                        throw e
                    }
                }
            } catch (e: CancellationException) {
                result = "cancelled"
            }
        }
        delay(200)
        val start = System.currentTimeMillis()
        job.cancel()
        job.join()
        assertEquals("cancelled", result)
        val elapsed = System.currentTimeMillis() - start
        assertTrue("elapsed=$elapsed", elapsed < 3000)
        delay(200)
        assertTrue(childCancelled)
    }

    @Test
    fun hardTimeout_timeoutThrows() : Unit = runBlocking {
        try {
            SpiderJarLoader.withHardTimeout(300) {
                delay(60_000)
                "done"
            }
            fail("应抛 TimeoutException")
        } catch (_: TimeoutException) {
            // expected
        }
    }
}
