package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.15 阶段 6：本机代理转发测试（全部本地模拟接口，不用真实站点）。
 * 覆盖：m3u8 改写（相对/绝对地址 → 同 session 代理地址，注释行不动）、
 * 请求头转发（Referer/Cookie 到源站）、Range 透传（206）、未知 session 404、
 * 源站拒绝时不挂起（502）、?u= 跨 host 限制、sessionFor 解包。
 *
 * v1.0.44 P1-47：全局测试开关已删，目标地址改走 public.test
 * + AppDns 缓存（Audit43NetTest 同款做法）：serve 的 validRemoteUrl 门
 * 只认主机名、放行 public.test；W4 的 P2-22b 又把 serve 取流改走
 * OkHttp + AppDns，public.test 按缓存连到本机服务，端到端仍能跑。
 * 跨 host 测试的另一 host 用 other.test（同样进 AppDns 缓存），不用
 * localhost——localhost 会被 SSRF 守卫直接拒（400），测不到跨 host 门。
 * （注：LocalProxy.stop() 是 W4 在 v1.0.44 删掉的，tearDown 不再调它。）
 */
class LocalProxyTest {
    private lateinit var server: HttpServer
    private var port: Int = 0
    private val seenHeaders = mutableMapOf<String, Map<String, String>>()

    private fun respond(ex: HttpExchange, code: Int, body: ByteArray, contentType: String = "text/plain") {
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    @Before
    fun setUp() {
        // v1.0.44 P1-47：全局测试开关已删，见文件头说明。
        // public.test 与 other.test 都指到本机（后者供跨 host 测试用）。
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
        AppDns.putCache("other.test", listOf(InetAddress.getByName("127.0.0.1")))
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val base = "http://public.test:$port"
        server.createContext("/list.m3u8") { ex ->
            seenHeaders["/list.m3u8"] = mapOf(
                "Referer" to (ex.requestHeaders.getFirst("Referer") ?: ""),
                "Cookie" to (ex.requestHeaders.getFirst("Cookie") ?: ""),
            )
            if (ex.requestHeaders.getFirst("Referer") != "https://site.test/") {
                respond(ex, 403, "forbidden".toByteArray())
            } else {
                respond(
                    ex, 200,
                    "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:10.0,\nseg1.ts\n#EXTINF:10.0,\nsub/seg2.ts\n#EXT-X-ENDLIST\n"
                        .toByteArray(Charsets.UTF_8),
                    "application/vnd.apple.mpegurl",
                )
            }
        }
        server.createContext("/seg1.ts") { ex ->
            seenHeaders["/seg1.ts"] = mapOf("Referer" to (ex.requestHeaders.getFirst("Referer") ?: ""))
            if (ex.requestHeaders.getFirst("Referer") != "https://site.test/") {
                respond(ex, 403, "forbidden".toByteArray())
            } else {
                respond(ex, 200, "SEG1".toByteArray())
            }
        }
        server.createContext("/sub/seg2.ts") { ex ->
            if (ex.requestHeaders.getFirst("Referer") != "https://site.test/") {
                respond(ex, 403, "forbidden".toByteArray())
            } else {
                respond(ex, 200, "SEG2".toByteArray())
            }
        }
        server.createContext("/file.mp4") { ex ->
            val data = "MP4DATA0123456789".toByteArray()
            val range = ex.requestHeaders.getFirst("Range")
            if (range != null && range.startsWith("bytes=0-3")) {
                ex.responseHeaders.set("Content-Range", "bytes 0-3/${data.size}")
                ex.responseHeaders.set("Content-Type", "video/mp4")
                ex.sendResponseHeaders(206, 4)
                ex.responseBody.use { it.write(data, 0, 4) }
            } else {
                respond(ex, 200, data, "video/mp4")
            }
        }
        // v1.0.44 P2-22b：重定向单测用——相对跳同站、绝对跳回环地址。
        server.createContext("/redir-mp4") { ex ->
            ex.responseHeaders.set("Location", "/file.mp4")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/redir-local") { ex ->
            ex.responseHeaders.set("Location", "http://127.0.0.1:$port/file.mp4")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.executor = null
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        AppDns.clearCache()
    }

    private fun get(url: String, headers: Map<String, String> = emptyMap()): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
        conn.connect()
        val code = conn.responseCode
        val body = try {
            (if (code in 200..299 || code == 206) conn.inputStream else conn.errorStream)
                ?.readBytes()?.toString(Charsets.UTF_8) ?: ""
        } catch (_: Exception) {
            ""
        } finally {
            conn.disconnect()
        }
        return code to body
    }

    @Test
    fun rewritePlaylist_rewritesSegmentsKeepsComments() {
        val base = "http://127.0.0.1:${LocalProxy.ensureRunning()}/s/s1"
        val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:10.0,\nseg1.ts\n#EXTINF:10.0,\nhttps://cdn.example.com/sub/seg2.ts\n#EXT-X-ENDLIST\n"
        val out = LocalProxy.rewritePlaylist(text, "http://127.0.0.1:$port/list.m3u8", base)
        assertTrue(out.contains("#EXTM3U"))
        assertTrue(out.contains("#EXT-X-ENDLIST"))
        assertTrue(out.contains("$base?u=http%3A%2F%2F127.0.0.1%3A$port%2Fseg1.ts"))
        assertTrue(out.contains("cdn.example.com%2Fsub%2Fseg2.ts"))
        assertTrue(out.lines().none { it.trim() == "seg1.ts" })
    }

    @Test
    fun proxyFetchesPlaylistWithHeadersAndRewrites() {
        val target = "http://public.test:$port/list.m3u8"
        val proxyUrl = LocalProxy.urlFor(target, mapOf("Referer" to "https://site.test/"))
        val (code, body) = get(proxyUrl)
        assertEquals(200, code)
        assertTrue(body.contains("#EXTM3U"))
        assertTrue(body.contains("http://127.0.0.1:${LocalProxy.ensureRunning()}/s/"))
        assertTrue(body.lines().none { it.trim() == "seg1.ts" || it.trim() == "sub/seg2.ts" })
        assertEquals("https://site.test/", seenHeaders["/list.m3u8"]?.get("Referer"))
        // 改写后的分片地址走代理同样带头、同样能取到
        val segLine = body.lines().first { it.startsWith("http://127.0.0.1") }
        val (segCode, segBody) = get(segLine)
        assertEquals(200, segCode)
        assertEquals("SEG1", segBody)
        assertEquals("https://site.test/", seenHeaders["/seg1.ts"]?.get("Referer"))
    }

    @Test
    fun proxyForwardsRange() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/file.mp4", emptyMap())
        val conn = URL(proxyUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.setRequestProperty("Range", "bytes=0-3")
        conn.connect()
        assertEquals(206, conn.responseCode)
        assertEquals("bytes 0-3/17", conn.getHeaderField("Content-Range"))
        val body = conn.inputStream.readBytes().toString(Charsets.UTF_8)
        conn.disconnect()
        assertEquals("MP4D", body)
    }

    @Test
    fun unknownSessionReturns404() {
        // v1.0.29：会话号是随机 token，不再是 s1——先起一个真会话确保
        // 代理在跑，再拼一个不存在的会话号。
        LocalProxy.urlFor("http://127.0.0.1:$port/file.mp4", emptyMap())
        val bad = "http://127.0.0.1:${LocalProxy.ensureRunning()}/s/doesnotexist0123"
        val (code, _) = get(bad)
        assertEquals(404, code)
    }

    @Test
    fun originRefusalSurfacesAs502NotHang() {
        // 不带 Referer：源站 403，代理应返回 502 而不是挂起
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/list.m3u8", emptyMap())
        val (code, _) = get(proxyUrl)
        assertEquals(502, code)
    }

    // ---------- v1.0.29 P2：随机会话 token + ?u= 跨 host 限制 ----------

    @Test
    fun sessionIds_areRandomAndUnique() {
        val a = LocalProxy.urlFor("http://127.0.0.1:$port/file.mp4", emptyMap())
        val b = LocalProxy.urlFor("http://127.0.0.1:$port/file.mp4", emptyMap())
        assertTrue(a != b)
        assertFalse(a.contains("/s/s1"))
        assertTrue(a.matches(Regex("http://127\\.0\\.0\\.1:\\d+/s/[0-9a-f]{16}")))
    }

    @Test
    fun hostOf_parsesHost() {
        assertEquals("cdn.example.com", LocalProxy.hostOf("https://cdn.example.com/sub/seg.ts"))
        assertEquals("127.0.0.1", LocalProxy.hostOf("http://127.0.0.1:8080/x"))
        assertNull(LocalProxy.hostOf("not a url"))
    }

    @Test
    fun crossHostSegmentWithCookie_rejected400() {
        val target = "http://127.0.0.1:$port/file.mp4"
        val proxyUrl = LocalProxy.urlFor(target, mapOf("Cookie" to "k=v"))
        val cross = proxyUrl + "?u=" + java.net.URLEncoder.encode("http://localhost:$port/file.mp4", "UTF-8")
        val (code, _) = get(cross)
        assertEquals(400, code)
    }

    @Test
    fun sameHostSegmentWithCookie_allowed() {
        val target = "http://public.test:$port/file.mp4"
        val proxyUrl = LocalProxy.urlFor(target, mapOf("Cookie" to "k=v"))
        val same = proxyUrl + "?u=" + java.net.URLEncoder.encode("http://public.test:$port/file.mp4", "UTF-8")
        val (code, body) = get(same)
        assertEquals(200, code)
        assertTrue(body.isNotEmpty())
    }

    @Test
    fun crossHostSegmentWithoutSensitiveHeaders_notBlockedByGate() {
        val target = "http://public.test:$port/file.mp4"
        val proxyUrl = LocalProxy.urlFor(target, emptyMap())
        // v1.0.44 P1-47：?u= 的另一 host 用 other.test（AppDns 指本机），
        // 不用 localhost——localhost 会被 SSRF 守卫直接拒（400），测不到
        // 跨 host 门；other.test 能过守卫、取流也通，断言的仍是“门不挡”。
        val cross = proxyUrl + "?u=" + java.net.URLEncoder.encode("http://other.test:$port/file.mp4", "UTF-8")
        val (code, _) = get(cross)
        // 无敏感头不挡（合法跨 host 分片不挡）：只断言不是 400，
        // 取流本身成败不由这条门控决定。
        assertTrue(code != 400)
    }

    @Test
    fun redirectToSameHostMp4_isFollowed() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/redir-mp4", emptyMap())
        val (code, body) = get(proxyUrl)
        assertEquals(200, code)
        assertEquals("MP4DATA0123456789", body)
    }

    @Test
    fun redirectToLoopback_isStoppedWith502() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/redir-local", emptyMap())
        val (code, _) = get(proxyUrl)
        assertEquals(502, code)
    }

    // ---------- v1.0.33：sessionFor（Exo HLS 直注解包） ----------

    @Test
    fun sessionFor_strictShapeReturnsTargetAndHeaders() {
        val target = "https://site.test/play/index.m3u8"
        val headers = mapOf("Referer" to "https://site.test/", "Cookie" to "a=b")
        val proxyUrl = LocalProxy.urlFor(target, headers)
        val unpacked = LocalProxy.sessionFor(proxyUrl)
        assertTrue(unpacked != null)
        assertEquals(target, unpacked!!.first)
        assertEquals(headers, unpacked.second)
    }

    @Test
    fun sessionFor_rejectsNonStrictShapes() {
        val target = "https://site.test/play/index.m3u8"
        val proxyUrl = LocalProxy.urlFor(target, mapOf("Referer" to "https://site.test/"))
        // ?u= 形不解（跨 host 代理，serve 那路的 400 守卫仍在）。
        assertNull(LocalProxy.sessionFor("$proxyUrl?u=${java.net.URLEncoder.encode(target, "UTF-8")}"))
        // 未注册的 session id 不解。
        assertNull(LocalProxy.sessionFor("http://127.0.0.1:${LocalProxy.ensureRunning()}/s/0123456789abcdef"))
        // host 不是 127.0.0.1 不解。
        assertNull(LocalProxy.sessionFor(proxyUrl.replace("127.0.0.1", "localhost")))
        // 端口不对不解。
        assertNull(LocalProxy.sessionFor(proxyUrl.replace(":${LocalProxy.ensureRunning()}/", ":1/")))
        // 任意外网地址不解。
        assertNull(LocalProxy.sessionFor(target))
        assertNull(LocalProxy.sessionFor("not a url"))
    }
}
