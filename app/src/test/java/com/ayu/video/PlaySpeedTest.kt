package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.24 网速：点播到首帧的串行耗时点（本地 HttpServer + 手写计数服务模拟，不用真实站点）。
 * 覆盖（v1.0.88 恢复 v1.0.83 口径）：① 全部接口竞速不串行等
 * 播放页跳转跟随 GET、② /share/ 跳转捷径、③ 直链验活、
 * ④ 净化结果缓存命中不再重复拉列表、⑤ 净化慢服务
 * 3 秒即放行原地址、⑥ 解析缓存命中后 resolve 近乎 0 耗时、
 * ⑦ StallDetector.stallCount() 计数。
 */
class PlaySpeedTest {
    private lateinit var server: HttpServer
    private var serverExecutor: ExecutorService? = null
    private var port: Int = 0
    private val hits = ConcurrentHashMap<String, Int>()
    private var fakeSniffUrl: String? = null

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

    private fun base(): String = "http://public.test:$port"

    @Before
    fun setUp() {
        // v1.0.44 P1-47：全局测试开关已删。MacCms 解析链
        // 与 M3u8Purify 内部调的是无参版 validRemoteUrl、没有 allowLocal
        // 参数可传，改走 public.test + AppDns 缓存（Audit43NetTest
        // 同款做法）：主机名看似公网、validRemoteUrl 放行，OkHttp 按
        // 缓存连本机服务（含 verifyReadsFullBody 的 keep-alive 复用断言，
        // 同一 host 仍走同一连接池）。
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
        M3u8Purify.purifyCacheClear()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val base = base()
        server.createContext("/real.m3u8") { ex ->
            count(ex)
            respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
        }
        server.createContext("/slow-play") { ex ->
            count(ex)
            Thread.sleep(800)
            respond(ex, 200, "<html><body>play page, no video</body></html>", "text/html")
        }
        server.createContext("/share/abc") { ex ->
            count(ex)
            ex.responseHeaders.set("Location", "$base/real.m3u8")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/parse-fast") { ex ->
            count(ex)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/parse-slow500") { ex ->
            count(ex)
            Thread.sleep(500)
            respond(ex, 200, """{"url": "$base/real.m3u8"}""", "application/json")
        }
        server.createContext("/master.m3u8") { ex ->
            count(ex)
            respond(
                ex, 200,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nvariant.m3u8\n",
                "application/vnd.apple.mpegurl",
            )
        }
        server.createContext("/variant.m3u8") { ex ->
            count(ex)
            respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
        }
        server.createContext("/slow.m3u8") { ex ->
            count(ex)
            Thread.sleep(4000)
            respond(ex, 200, m3u8(), "application/vnd.apple.mpegurl")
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
                return WebViewSniffResult(fakeSniffUrl, null, if (fakeSniffUrl == null) "假后端嗅探不到" else "")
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

    @Test
    fun redirectFollowSkippedForPlainPlayPage() = runBlocking {
        fakeSniffUrl = null
        val parses = listOf(MacCms.ParseEndpoint("快接口", "${base()}/parse-fast"))
        val start = System.currentTimeMillis()
        val r = MacCms.resolvePlayUrlDetailed(
            "${base()}/slow-play", "", parses,
        )
        val elapsed = System.currentTimeMillis() - start
        assertEquals("${base()}/real.m3u8", r.play?.url)
        // 普通播放页不再串行等跳转跟随 GET：原地址一次都没被直接请求过，
        // 800ms 的慢响应也没拖住返回（解析接口立即赢）。
        assertNull("跳转跟随不应再请求普通播放页", hits["/slow-play"])
        assertTrue("elapsed=$elapsed", elapsed < 700)
    }

    @Test
    fun shareLinkRedirectShortcut() = runBlocking {
        fakeSniffUrl = null
        val r = MacCms.resolvePlayUrlDetailed("${base()}/share/abc", "", emptyList())
        assertEquals("${base()}/real.m3u8", r.play?.url)
    }

    @Test
    fun cachedResolve_isInstantAfterFirstResolve() = runBlocking {
        fakeSniffUrl = null
        val parses = listOf(MacCms.ParseEndpoint("慢接口", "${base()}/parse-slow500"))
        val first = MacCms.resolvePlayUrlDetailed(
            "${base()}/page-x", "", parses,
        )
        assertEquals("${base()}/real.m3u8", first.play?.url)
        val start = System.currentTimeMillis()
        val second = MacCms.resolvePlayUrlDetailed(
            "${base()}/page-x", "", parses,
        )
        val elapsed = System.currentTimeMillis() - start
        assertEquals("${base()}/real.m3u8", second.play?.url)
        // 同地址第二次解析缓存命中近乎 0 耗时。
        assertTrue("elapsed=$elapsed", elapsed < 100)
        assertEquals(1, hits["/parse-slow500"])
    }

    @Test
    fun purifyCacheHit_skipsRefetch() = runBlocking {
        val url = "${base()}/master.m3u8"
        // v1.0.47 P1-7：变体里没清理出东西时不再 forward 到第一档变体，
        // 直接返回原主列表、让播放器自己做多码率自适应；缓存语义不变。
        val first = M3u8Purify.purifyForPlay(url, emptyMap())
        assertEquals(url, first)
        val second = M3u8Purify.purifyForPlay(url, emptyMap())
        assertEquals(url, second)
        assertEquals(1, hits["/master.m3u8"])
        assertEquals(1, hits["/variant.m3u8"])
    }

    @Test
    fun purifySlowServer_timesOutFast() = runBlocking {
        val url = "${base()}/slow.m3u8"
        val start = System.currentTimeMillis()
        val result = M3u8Purify.purifyForPlay(url, emptyMap())
        val elapsed = System.currentTimeMillis() - start
        // 净化只是优化：慢服务 3 秒即放行原地址，不拖首帧；播放器自己会跟变体。
        assertEquals(url, result)
        assertTrue("elapsed=$elapsed", elapsed < 3500)
    }

    @Test
    fun stallCountGetter_countsFreezes() {
        val d = StallDetector()
        // 先播起来，再冻住 3.5 秒：2 秒阈值到时计一次。
        var now = 0L
        var pos = 0L
        repeat(11) {
            d.onTick(pos, now, paused = false, isLive = false)
            pos += 500L
            now += 500L
        }
        repeat(11) { d.onTick(5_000L, now, paused = false, isLive = false); now += 500L } // v1.0.101 计次阈值 4 秒
        assertEquals(1, d.stallCount())
        d.reset()
        assertEquals(0, d.stallCount())
    }

    /**
     * 手写最小 HTTP/1.1 服务：只统计 accept 次数（HttpServer 不暴露），
     * 响应带 Content-Length + keep-alive，body 读完后连接留在池里等复用。
     */
    private class CountingHttpServer(private val body: ByteArray) {
        private val serverSocket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port: Int = serverSocket.localPort
        val accepts = AtomicInteger(0)
        @Volatile
        private var running = true

        init {
            Thread({
                while (running) {
                    try {
                        val sock = serverSocket.accept()
                        accepts.incrementAndGet()
                        Thread({ handle(sock) }, "counting-http").apply { isDaemon = true }.start()
                    } catch (_: Exception) {
                    }
                }
            }, "counting-accept").apply { isDaemon = true }.start()
        }

        private fun handle(sock: Socket) {
            try {
                sock.soTimeout = 10_000
                val input = sock.getInputStream().bufferedReader(Charsets.US_ASCII)
                val out = sock.getOutputStream()
                while (running && !sock.isClosed) {
                    var requestLine: String? = null
                    while (true) {
                        val line = try { input.readLine() } catch (_: Exception) { null } ?: break
                        if (requestLine == null) requestLine = line
                        if (line.isEmpty()) break
                    }
                    if (requestLine == null) break
                    val head = "HTTP/1.1 206 Partial Content\r\n" +
                        "Content-Type: application/vnd.apple.mpegurl\r\n" +
                        "Content-Range: bytes 0-${body.size - 1}/${body.size}\r\n" +
                        "Content-Length: ${body.size}\r\n" +
                        "Connection: keep-alive\r\n\r\n"
                    out.write(head.toByteArray(Charsets.US_ASCII))
                    out.write(body)
                    out.flush()
                }
            } catch (_: Exception) {
            } finally {
                try { sock.close() } catch (_: Exception) {}
            }
        }

        fun stop() {
            running = false
            try { serverSocket.close() } catch (_: Exception) {}
        }
    }

    @Test
    fun directLink_verifyReusesConnection() = runBlocking {
        val body = m3u8().toByteArray(Charsets.UTF_8)
        val counting = CountingHttpServer(body)
        try {
            // v1.0.99：直链零串行验活直喂播放器，解析阶段不发
            // 任何请求（以前验活 Range 请求先等一个 RTT）。
            val a = MacCms.resolvePlayUrlDetailed("http://public.test:${counting.port}/a.m3u8", "", emptyList())
            assertEquals("http://public.test:${counting.port}/a.m3u8", a.play?.url)
            val b = MacCms.resolvePlayUrlDetailed("http://public.test:${counting.port}/b.m3u8", "", emptyList())
            assertEquals("http://public.test:${counting.port}/b.m3u8", b.play?.url)
            assertEquals(0, counting.accepts.get())
        } finally {
            counting.stop()
        }
    }
}
