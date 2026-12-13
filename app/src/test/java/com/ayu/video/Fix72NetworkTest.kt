package com.ayu.video

import androidx.media3.common.C
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.72 S7～S10：Response Cache、Exo 缓冲分流、引擎对照小结、
 * Brotli + Range 续传。全部本地 HttpServer / 纯函数模拟，不用真实站点；
 * 
 * 这里只测它的小结/中位数纯函数。
 */
class Fix72NetworkTest {
    private lateinit var server: HttpServer
    private var port: Int = 0
    private var cacheDir: java.io.File? = null

    // ---- 固件：2544 字节 JSON（20 条片单）经 Brotli 压到 232 字节 ----
    // 生成：python3 brotli.compress(json.dumps(...).encode(), quality=6)。
    private val brJsonB64 =
        "G+8JAASe+rWlurP5kPftZDoh0cSlNFLRSIsMltwA4HY79IK2WhK2qC3QQFr03Y4zbQEGCBG0c3HDIu8TYZPpovVPmgmR6Gwz0Ex0MdFI9GuEp0wqF90vuo1RN9oXS9M0z1uzxDct9zZbKY2mM1mWQXq1z2c6u//98/s+kuflqBNYh9vt8iRuo9kgv6/aZWymsvTWxa8lbrdIxueQA+GM3EDDWbmFlnNyBx3n5R56LsgDDFwsj2HMJfIEJlwqT2FqcrnlcQFn/cAxE3nUMJFHDRN51DCRRw0TedQwkUcNE3nUMJHHiKl2Aw=="

    private fun brJsonText(): String {
        val sb = StringBuilder()
        sb.append("{\"code\": 1, \"msg\": \"ok\", \"list\": [")
        for (i in 0 until 20) {
            if (i > 0) sb.append(", ")
            sb.append("{\"vod_id\": \"$i\", \"vod_name\": \"Test Film Number $i\", \"type_name\": \"电影\", \"vod_pic\": \"https://img.example.com/poster$i.jpg\"}")
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun brJsonBytes(): ByteArray = Base64.getDecoder().decode(brJsonB64)

    private fun gzipBytes(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private val fullFile = ByteArray(4096) { (it % 251).toByte() }

    private val jsonHits = AtomicInteger(0)
    private val nocacheHits = AtomicInteger(0)
    private val flakyHits = AtomicInteger(0)
    private val noRangeHits = AtomicInteger(0)
    private val brAcceptEncoding = AtomicInteger(0)
    private val plainAcceptEncoding = AtomicInteger(0)
    @Volatile private var lastBrAcceptEncoding: String? = null
    @Volatile private var lastPlainAcceptEncoding: String? = null
    @Volatile private var lastFlakyRange: String? = null

    private fun respond(ex: HttpExchange, code: Int, body: ByteArray, contentType: String = "text/plain") {
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.createContext("/json") { ex ->
            jsonHits.incrementAndGet()
            ex.responseHeaders.set("Content-Type", "application/json")
            ex.responseHeaders.set("Cache-Control", "public, max-age=60")
            respond(ex, 200, "{\"code\":1}".toByteArray(Charsets.UTF_8), "application/json")
        }
        server.createContext("/nocache") { ex ->
            nocacheHits.incrementAndGet()
            respond(ex, 200, "{\"code\":1}".toByteArray(Charsets.UTF_8), "application/json")
        }
        // /flaky：第一次（无 Range）写一半就断连接；第二次带 Range 回 206 续传。
        server.createContext("/flaky") { ex ->
            val n = flakyHits.incrementAndGet()
            val range = ex.requestHeaders.getFirst("Range") ?: ""
            if (n == 1) {
                ex.responseHeaders.set("Content-Type", "application/octet-stream")
                ex.sendResponseHeaders(200, fullFile.size.toLong())
                ex.responseBody.write(fullFile, 0, fullFile.size / 2)
                ex.responseBody.flush()
                ex.close()
            } else {
                lastFlakyRange = range
                ex.responseHeaders.set("Content-Type", "application/octet-stream")
                ex.responseHeaders.set("Content-Range", "bytes 2048-4095/4096")
                ex.sendResponseHeaders(206, (fullFile.size - 2048).toLong())
                ex.responseBody.use { it.write(fullFile, 2048, fullFile.size - 2048) }
            }
        }
        // /no-range：第一次写一半断开；第二次无视 Range 回 200 全量。
        server.createContext("/no-range") { ex ->
            val n = noRangeHits.incrementAndGet()
            if (n == 1) {
                ex.responseHeaders.set("Content-Type", "application/octet-stream")
                ex.sendResponseHeaders(200, fullFile.size.toLong())
                ex.responseBody.write(fullFile, 0, fullFile.size / 2)
                ex.responseBody.flush()
                ex.close()
            } else {
                ex.responseHeaders.set("Content-Type", "application/octet-stream")
                respond(ex, 200, fullFile, "application/octet-stream")
            }
        }
        server.createContext("/br") { ex ->
            lastBrAcceptEncoding = ex.requestHeaders.getFirst("Accept-Encoding")
            if (lastBrAcceptEncoding?.contains("br") == true) brAcceptEncoding.incrementAndGet()
            ex.responseHeaders.set("Content-Type", "application/json")
            ex.responseHeaders.set("Content-Encoding", "br")
            ex.sendResponseHeaders(200, brJsonBytes().size.toLong())
            ex.responseBody.use { it.write(brJsonBytes()) }
        }
        server.createContext("/gz") { ex ->
            val gz = gzipBytes(brJsonText().toByteArray(Charsets.UTF_8))
            ex.responseHeaders.set("Content-Type", "application/json")
            ex.responseHeaders.set("Content-Encoding", "gzip")
            ex.sendResponseHeaders(200, gz.size.toLong())
            ex.responseBody.use { it.write(gz) }
        }
        server.createContext("/plain") { ex ->
            lastPlainAcceptEncoding = ex.requestHeaders.getFirst("Accept-Encoding")
            if (lastPlainAcceptEncoding?.contains("br") == true) plainAcceptEncoding.incrementAndGet()
            respond(ex, 200, "hello".toByteArray(Charsets.UTF_8))
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        cacheDir?.let { dir ->
            try {
                dir.walkBottomUp().forEach { it.delete() }
            } catch (_: Exception) {
            }
        }
        cacheDir = null
    }

    private fun url(p: String) = "http://127.0.0.1:$port$p"

    // ===================== S7 Response Cache =====================

    @Test
    fun cache_buildClient_null_noCache() {
        assertNull(AppHttp.buildClient(null).cache)
    }

    @Test
    fun cache_buildClient_withDir_hasCache() {
        val dir = Files.createTempDirectory("http_cache_test").toFile()
        cacheDir = dir
        val client = AppHttp.buildClient(dir)
        assertNotNull(client.cache)
        assertEquals(AppHttp.HTTP_CACHE_MAX_BYTES, client.cache!!.maxSize())
        client.cache!!.close()
    }

    @Test
    fun cache_secondRequestHitsCache() {
        val dir = Files.createTempDirectory("http_cache_test").toFile()
        cacheDir = dir
        val client = AppHttp.buildClient(dir)
        try {
            val req = Request.Builder().url(url("/json")).build()
            client.newCall(req).execute().use { assertEquals(200, it.code); it.body!!.bytes() }
            client.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                assertNotNull("第二次应命中磁盘缓存", resp.cacheResponse)
                assertNull("命中缓存时不应再发网络请求", resp.networkResponse)
                resp.body!!.bytes()
            }
        } finally {
            client.cache?.close()
        }
        assertEquals("服务端只应被命中一次", 1, jsonHits.get())
    }

    @Test
    fun cache_noCacheHeader_notCached() {
        val dir = Files.createTempDirectory("http_cache_test").toFile()
        cacheDir = dir
        val client = AppHttp.buildClient(dir)
        try {
            val req = Request.Builder().url(url("/nocache")).build()
            client.newCall(req).execute().use { assertEquals(200, it.code); it.body!!.bytes() }
            client.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                // 根因（测试断言量错了信号，实现无错）：OkHttp 的 Cache.put
                // 会把 200（无 no-store）响应写进缓存，哪怕没有缓存头——
                // 没有缓存头只意味着 freshness=0（立即过期），第二次请求
                // 仍须条件重验证、仍走网络；重验证时响应会同时带上旧条目
                // （cacheResponse）与网络响应（networkResponse）。所以
                // “不应命中缓存”的正确量度是 networkResponse 非空 +
                // 服务端命中两次，而不是 cacheResponse 为空。
                assertNotNull("无缓存头时第二次请求仍须走网络", resp.networkResponse)
                resp.body!!.bytes()
            }
        } finally {
            client.cache?.close()
        }
        assertEquals("无缓存头时两次都应走到服务端", 2, nocacheHits.get())
    }

    // ===================== S8 Exo 缓冲分流 =====================

    @Test
    fun bufferProfile_live_isSmall() {
        assertEquals(ExoBufferProfile(2_000, 8_000, 1_000, 2_000), exoBufferProfile(true))
    }

    @Test
    fun bufferProfile_vod_min15s() {
        assertEquals(ExoBufferProfile(15_000, 50_000, 1_000, 5_000), exoBufferProfile(false))
    }

    @Test
    fun isLiveTargetOffset_unsetIsVod() {
        assertFalse(isLiveTargetOffset(C.TIME_UNSET))
        assertTrue(isLiveTargetOffset(5_000_000L))
        assertTrue(isLiveTargetOffset(0L))
    }

    private fun loadParams(bufferedUs: Long, targetLiveOffsetUs: Long): LoadControl.Parameters =
        LoadControl.Parameters(
            PlayerId.UNSET,
            Timeline.EMPTY,
            MediaPeriodId("p"),
            0L,
            bufferedUs,
            1.0f,
            true,
            false,
            targetLiveOffsetUs,
            0L,
        )

    @Test
    fun splitLoadControl_routesByTargetOffset() {
        val control = ExoPlayerHolder.newSplitLoadControl()
        // 根因（测试种子顺序错了，实现无错）：DefaultLoadControl
        // 1.7.1 的 onTracksSelected 首行就是
        // checkNotNull(loadingStates.get(parameters.playerId))，
        // 该条目只由 onPrepared(playerId) 建出来——真实生命周期
        // 本来就是 onPrepared → onTracksSelected → shouldContinueLoading。
        // 之前只调 onTracksSelected，没建条目，所以 NPE。
        control.onPrepared(PlayerId.UNSET)
        val seed = loadParams(0L, C.TIME_UNSET)
        control.onTracksSelected(seed, TrackGroupArray.EMPTY, emptyArray<ExoTrackSelection>())
        // 已缓冲 10 秒：直播档 max 8 秒 → 停载；点播档 min 15 秒 → 继续载。
        assertFalse(control.shouldContinueLoading(loadParams(10_000_000L, 5_000_000L)))
        assertTrue(control.shouldContinueLoading(loadParams(10_000_000L, C.TIME_UNSET)))
        // 已缓冲 1 秒：两档都未到 min → 都继续载。
        assertTrue(control.shouldContinueLoading(loadParams(1_000_000L, 5_000_000L)))
        assertTrue(control.shouldContinueLoading(loadParams(1_000_000L, C.TIME_UNSET)))
        // 起播门槛都是 1 秒：缓冲 1.5 秒两档都起播。
        assertTrue(control.shouldStartPlayback(loadParams(1_500_000L, 5_000_000L)))
        assertTrue(control.shouldStartPlayback(loadParams(1_500_000L, C.TIME_UNSET)))
        // 共用一个分配器（两档各算各的账会被拆散，见 SplitLoadControl 注释）。
        val a1 = control.allocator
        assertNotNull(a1)
    }

    // ===================== S10 Range 续传 =====================

    @Test
    fun parseContentRangeStart_cases() {
        assertEquals(123L, AppHttp.parseContentRangeStart("bytes 123-456/789"))
        assertEquals(0L, AppHttp.parseContentRangeStart("bytes 0-99/100"))
        assertNull(AppHttp.parseContentRangeStart(null))
        assertNull(AppHttp.parseContentRangeStart("bytes */100"))
        assertNull(AppHttp.parseContentRangeStart("garbage"))
        assertNull(AppHttp.parseContentRangeStart("bytes abc-9/10"))
    }

    @Test
    fun downloadResumable_flakyServer_rangeResume() {
        val bytes = AppHttp.downloadResumable(url("/flaky"), timeoutMs = 10_000, limitBytes = 16 * 1024 * 1024, allowLocal = true)
        assertTrue(bytes.contentEquals(fullFile))
        assertEquals("第一次断半 + 续传一次 = 两次请求", 2, flakyHits.get())
        assertEquals("续传请求须带 Range: bytes=2048-", "bytes=2048-", lastFlakyRange)
    }

    @Test
    fun downloadResumable_serverIgnoresRange_fallsBackToFull() {
        val bytes = AppHttp.downloadResumable(url("/no-range"), timeoutMs = 10_000, limitBytes = 16 * 1024 * 1024, allowLocal = true)
        assertTrue(bytes.contentEquals(fullFile))
        assertEquals(2, noRangeHits.get())
    }

    @Test
    fun downloadResumable_cleanServer_singleRequest() {
        val bytes = AppHttp.downloadResumable(url("/json"), timeoutMs = 10_000, limitBytes = 16 * 1024 * 1024, allowLocal = true)
        assertEquals("{\"code\":1}", String(bytes, Charsets.UTF_8))
        assertEquals(1, jsonHits.get())
    }

    // ===================== S10 Brotli =====================

    @Test
    fun brotli_jsonRequest_decompressesBr() {
        val client = AppHttp.buildClient(null)
        val req = Request.Builder().url(url("/br")).header("Accept", "application/json").build()
        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals(brJsonText(), resp.body!!.string())
        }
        assertTrue("JSON 请求应广告 br", lastBrAcceptEncoding?.contains("br") == true)
        assertEquals(1, brAcceptEncoding.get())
    }

    @Test
    fun brotli_jsonRequest_gzipStillWorks() {
        val client = AppHttp.buildClient(null)
        val req = Request.Builder().url(url("/gz")).header("Accept", "application/json").build()
        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals(brJsonText(), resp.body!!.string())
        }
    }

    @Test
    fun brotli_nonJsonRequest_noBrAdvertised() {
        val client = AppHttp.buildClient(null)
        val req = Request.Builder().url(url("/plain")).header("Accept", "*/*").build()
        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("hello", resp.body!!.string())
        }
        assertFalse("非 JSON 请求不应广告 br", lastPlainAcceptEncoding?.contains("br") == true)
        assertEquals(0, plainAcceptEncoding.get())
    }
}
