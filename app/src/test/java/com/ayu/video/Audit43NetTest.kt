package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * v1.0.43 网络/解析层审计修复单测（W4）。
 * 全部本地 HttpServer 模拟，不用真实站点。
 * 覆盖：P0-10 取消透传、P0-11 重定向复检、P1-32 超限 body 抛错、
 * P1-33 jsonParseUrl 超 512KB、P1-47 validRemoteUrl 编码 IP、
 * P0-14 M3u8Purify 多槽位、P1-31 DoH 的 AAAA 解析、跨组契约 toVideo id。
 *
 * “公网”起始地址的做法：AppDns 缓存把 public.test 指到本机
 * （putCache 是既有测试钩子，AppHttpTest 也在用），OkHttp 按缓存
 * 连到本机测试服务，但 validRemoteUrl 仍认为 public.test 是公网——
 * 这样能端到端测 SSRF 重定向复检（公网起始跳本机必须被拒），
 * 而不用真的联网。
 */
class Audit43NetTest {
    private lateinit var server: HttpServer
    private var port: Int = 0
    private val hits = Collections.synchronizedMap(mutableMapOf<String, Int>())

    private fun localBase() = "http://127.0.0.1:$port"
    private fun publicBase() = "http://public.test:$port"

    private fun count(ex: HttpExchange) {
        val p = ex.requestURI.path
        hits[p] = (hits[p] ?: 0) + 1
    }

    private fun respond(ex: HttpExchange, code: Int, body: ByteArray, contentType: String = "text/plain") {
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    private fun respondText(ex: HttpExchange, code: Int, text: String, contentType: String = "text/plain") =
        respond(ex, code, text.toByteArray(Charsets.UTF_8), contentType)

    @Before
    fun setUp() {
        AppDns.clearCache()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val local = localBase()
        val public = publicBase()
        server.createContext("/ok") { ex -> count(ex); respondText(ex, 200, "hello") }
        server.createContext("/secret") { ex -> count(ex); respondText(ex, 200, "SECRET") }
        server.createContext("/redir-ok") { ex ->
            count(ex)
            ex.responseHeaders.set("Location", "$public/ok")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/redir-local") { ex ->
            count(ex)
            ex.responseHeaders.set("Location", "$local/secret")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/redir-meta") { ex ->
            count(ex)
            ex.responseHeaders.set("Location", "http://169.254.169.254/latest/meta-data/")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/big") { ex ->
            count(ex)
            respond(ex, 200, ByteArray(2048) { 'x'.code.toByte() })
        }
        server.createContext("/json512") { ex ->
            count(ex)
            val pad = "x".repeat(600_000)
            respondText(ex, 200, """{"url": "http://example.com/x.m3u8", "pad": "$pad"}""", "application/json")
        }
        server.createContext("/json-small") { ex ->
            count(ex)
            respondText(ex, 200, """{"url": "http://example.com/page.html"}""", "application/json")
        }
        server.createContext("/api.php/provide/vod/") { ex ->
            count(ex)
            Thread.sleep(2000)
            respondText(
                ex, 200,
                """{"code":1,"msg":"ok","page":1,"pagecount":1,"total":0,"list":[],"class":[{"type_id":"1","type_name":"电影","type_pid":"0"}]}""",
                "application/json",
            )
        }
        server.createContext("/slow-bytes") { ex ->
            count(ex)
            Thread.sleep(2000)
            respond(ex, 200, ByteArray(100) { 'x'.code.toByte() })
        }
        server.createContext("/huge-config") { ex ->
            count(ex)
            val bytes = ByteArray(17 * 1024 * 1024) { 'x'.code.toByte() }
            respond(ex, 200, bytes, "application/json")
        }
        // “公网”主机名指到本机：OkHttp 按缓存连本机服务，validRemoteUrl
        // 仍认为它是公网（主机名不做 DNS 解析）。
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
        server.executor = null
        server.start()
    }

    @After
    fun tearDown() {
        try { M3u8Purify.stop() } catch (_: Exception) {}
        server.stop(0)
        AppDns.clearCache()
    }

    // ---------- P1-47：validRemoteUrl 编码 IP ----------

    @Test
    fun validRemoteUrl_encodedIp_rejected() {
        // 审计点名的编码绕过：十六进制段、十进制整体、八进制、IPv4 映射 IPv6。
        assertFalse(PageParser.validRemoteUrl("http://0x7f.0.0.1/"))
        assertFalse(PageParser.validRemoteUrl("http://2130706433/"))
        assertFalse(PageParser.validRemoteUrl("http://0177.0.0.1/"))
        assertFalse(PageParser.validRemoteUrl("http://[::ffff:127.0.0.1]/"))
        assertFalse(PageParser.validRemoteUrl("http://[0:0:0:0:0:0:0:1]/"))
        assertFalse(PageParser.validRemoteUrl("http://0x7f000001/"))
        assertFalse(PageParser.validRemoteUrl("http://3232235521/")) // 192.168.0.1
        // 原有明文内网段仍挡。
        assertFalse(PageParser.validRemoteUrl("http://127.0.0.1/"))
        assertFalse(PageParser.validRemoteUrl("http://10.0.0.5/"))
        assertFalse(PageParser.validRemoteUrl("http://192.168.1.1/"))
        assertFalse(PageParser.validRemoteUrl("http://172.16.0.1/"))
        assertFalse(PageParser.validRemoteUrl("http://172.31.255.255/"))
        assertFalse(PageParser.validRemoteUrl("http://169.254.169.254/"))
        assertFalse(PageParser.validRemoteUrl("http://0.0.0.0/"))
        assertFalse(PageParser.validRemoteUrl("http://localhost:8080/"))
        assertFalse(PageParser.validRemoteUrl("ftp://example.com/x"))
        // 公网放行。
        assertTrue(PageParser.validRemoteUrl("http://8.8.8.8/"))
        assertTrue(PageParser.validRemoteUrl("https://example.com/vod"))
        assertTrue(PageParser.validRemoteUrl("http://172.32.0.1/")) // 172.32 不在 16/12 内
        // allowLocal 参数放行本机（测试只用参数，不用全局开关）。
        assertTrue(PageParser.validRemoteUrl("http://127.0.0.1/", allowLocal = true))
        assertTrue(PageParser.validRemoteUrl("http://192.168.1.1/", allowLocal = true))
    }

    @Test
    fun parseIpv4Literal_inetAtonSemantics() {
        assertEquals(2130706433L, PageParser.parseIpv4Literal("0x7f.0.0.1"))
        assertEquals(2130706433L, PageParser.parseIpv4Literal("2130706433"))
        assertEquals(2130706433L, PageParser.parseIpv4Literal("0177.0.0.1"))
        assertEquals(2130706433L, PageParser.parseIpv4Literal("0x7f000001"))
        assertEquals(16909060L, PageParser.parseIpv4Literal("1.2.3.4"))
        assertEquals(3232235521L, PageParser.parseIpv4Literal("3232235521"))
        assertEquals(null, PageParser.parseIpv4Literal("256.0.0.1"))
        assertEquals(null, PageParser.parseIpv4Literal("1.2.3.4.5"))
        assertEquals(null, PageParser.parseIpv4Literal("example.com"))
        assertEquals(null, PageParser.parseIpv4Literal(""))
    }

    // ---------- P0-11：重定向复检 ----------

    @Test
    fun redirectTargetAllowed_pure() {
        // 公网起始跳内网/本机一律拒。
        assertFalse(PageParser.redirectTargetAllowed("http://example.com/a", "http://127.0.0.1/b"))
        assertFalse(PageParser.redirectTargetAllowed("http://example.com/a", "http://169.254.169.254/"))
        assertFalse(PageParser.redirectTargetAllowed("http://example.com/a", "http://0x7f.0.0.1/b"))
        assertFalse(PageParser.redirectTargetAllowed("http://example.com/a", "http://2130706433/b"))
        assertFalse(PageParser.redirectTargetAllowed("http://example.com/a", "http://[::ffff:127.0.0.1]/b"))
        // 公网跳公网放行；本机起始跳本机放行（无提权）。
        assertTrue(PageParser.redirectTargetAllowed("http://example.com/a", "https://cdn.example.com/x"))
        assertTrue(PageParser.redirectTargetAllowed("http://127.0.0.1:9/a", "http://127.0.0.1:9/b"))
    }

    @Test
    fun redirect_get_rejectsLocalTarget_live() {
        val r = AppHttp.get("${publicBase()}/redir-local", emptyMap(), 5_000, 1024)
        assertEquals(302, r.code)
        // v1.0.43 总负责人收尾：hits 只记命中过的 path，未命中是 null
        // 不是 0——目标没被跟随就该是 null，用 ?: 0 断言。
        assertEquals("302 到 127.0.0.1 不应被跟随", 0, hits["/secret"] ?: 0)
    }

    @Test
    fun redirect_get_rejectsMetadataIp_live() {
        val r = AppHttp.get("${publicBase()}/redir-meta", emptyMap(), 3_000, 1024)
        assertEquals(302, r.code)
    }

    @Test
    fun redirect_get_followsPublicToPublic_live() {
        // 对照：合法的公网→公网跳转仍跟过去（毒化 DNS 的对照组）。
        assertEquals("hello", AppHttp.getText("${publicBase()}/redir-ok"))
    }

    @Test
    fun redirect_fetchImportBytes_rejectsLocalTarget() {
        try {
            MacCms.fetchImportBytes("${publicBase()}/redir-local", MacCms.UA)
            fail("302 到 127.0.0.1 应抛错")
        } catch (e: RuntimeException) {
            assertTrue("实际：${e.message}", e.message?.contains("内网") == true)
        }
        assertEquals(0, hits["/secret"] ?: 0)
    }

    @Test
    fun redirect_fetchConfigText_rejectsLocalTarget() = runBlocking {
        try {
            MacCms.fetchConfigText("${publicBase()}/redir-local")
            fail("302 到 127.0.0.1 应抛错")
        } catch (e: RuntimeException) {
            assertTrue("实际：${e.message}", e.message?.contains("内网") == true)
        }
        assertEquals(0, hits["/secret"] ?: 0)
    }

    // ---------- P1-32：超限 body 抛错而非截断 ----------

    @Test
    fun bodyLimit_get_truncatedFlag() {
        val r = AppHttp.get("${localBase()}/big", emptyMap(), 5_000, 1024, allowLocal = true)
        assertTrue(r.truncated)
        assertEquals(1024, r.bytes.size)
        val ok = AppHttp.get("${localBase()}/big", emptyMap(), 5_000, 4096, allowLocal = true)
        assertFalse(ok.truncated)
        assertEquals(2048, ok.bytes.size)
    }

    @Test
    fun bodyLimit_getBytesOrThrow_throws() {
        try {
            AppHttp.getBytesOrThrow("${localBase()}/big", emptyMap(), 5_000, 1024, allowLocal = true)
            fail("超限应抛错")
        } catch (e: RuntimeException) {
            assertTrue("实际：${e.message}", e.message?.contains("超过") == true)
        }
    }

    @Test
    fun bodyLimit_fetchConfigText_over16MB_throws() = runBlocking {
        try {
            MacCms.fetchConfigText("${localBase()}/huge-config")
            fail("超 16MB 应抛错，不再静默截断")
        } catch (e: RuntimeException) {
            assertTrue("实际：${e.message}", e.message?.contains("文件超过 16 MB 上限") == true)
        }
    }

    // ---------- P1-33：jsonParseUrl 超 512KB ----------

    @Test
    fun jsonParseUrl_over512KB_failed() = runBlocking {
        val ep = MacCms.ParseEndpoint("t", "${publicBase()}/api")
        val result = MacCms.jsonParseUrl(ep, "${publicBase()}/json512", emptyMap(), 8_000L, null)
        assertTrue("实际：$result", result is MacCms.JsonAttempt.Failed)
        val reason = (result as MacCms.JsonAttempt.Failed).reason
        assertTrue("实际：$reason", reason.contains("响应超过 512KB"))
    }

    @Test
    fun jsonParseUrl_smallNonVideo_notVideo() = runBlocking {
        // v1.0.88 恢复 v1.0.83：非视频地址进 NotVideo 二层嗅探，
        // 不直接喂播放器。
        val ep = MacCms.ParseEndpoint("t", "${publicBase()}/api")
        val result = MacCms.jsonParseUrl(ep, "${publicBase()}/json-small", emptyMap(), 8_000L, null)
        assertTrue("实际：$result", result is MacCms.JsonAttempt.NotVideo)
    }

    // ---------- P0-10：取消透传 ----------

    @Test
    fun cancellation_categoriesDetailed_propagates() = runBlocking {
        // 总负责人收尾：launch + join() 测不出取消——外部 cancel 后
        // join() 不会把 CancellationException 再抛出来（实测）；
        // 改 async + await()，await 会原样抛回取消异常。
        // v1052：localBase() 起始地址会被 AppHttp.get 的 SSRF 校验
        // （part2 P2-15）当场拒掉，categoriesDetailed 立刻返回 Err，
        // cancel 时请求早已不在途中；改走 public.test + 慢端点
        // （/api.php/provide/vod/ 睡 2 秒），取消发生在请求中才测得到。
        val deferred = async { MacCms.categoriesDetailed("${publicBase()}/api.php/provide/vod/") }
        delay(300)
        deferred.cancel()
        try {
            deferred.await()
            fail("取消应透传，不应正常返回")
        } catch (_: CancellationException) {
            // pass：categoriesDetailed 的 catch 不再吞取消。
        }
    }

    @Test
    fun cancellation_probeOnce_propagates() = runBlocking {
        // v1052：localBase() 起始地址会被 AppHttp.get 的 SSRF 校验当场
        // 拒掉，probeOnce 立刻返回 ProbeResult，cancel 时请求早已不在
        // 途中；改走 public.test + 慢端点，取消发生在请求中才测得到。
        val deferred = async { PageParser.probeOnce("${publicBase()}/slow-bytes", "", "mp4") }
        delay(300)
        deferred.cancel()
        try {
            deferred.await()
            fail("取消应透传，不应返回 ProbeResult")
        } catch (_: CancellationException) {
            // pass：probeOnce 的 catch 不再吞取消。
        }
    }

    // ---------- P0-14：M3u8Purify 多槽位 ----------

    @Test
    fun purify_multiSlot_noCrossTalk() {
        val contentA = "#EXTM3U\n#EXTINF:10.0,\nhttp://cdn.example.com/a1.ts\n"
        val contentB = "#EXTM3U\n#EXTINF:10.0,\nhttp://cdn.example.com/b1.ts\n"
        // v1.0.43 总负责人收尾：JUnit 的 fail() 返回 void（Unit），
        // 放在 ?: 右侧会让 urlA/urlB 推成 Any；改 error()（Nothing）。
        val urlA = M3u8Purify.serve(contentA) ?: error("serve A 应返回地址")
        val urlB = M3u8Purify.serve(contentB) ?: error("serve B 应返回地址")
        assertNotEquals(urlA, urlB)
        assertEquals(contentA, URL(urlA).readText(Charsets.UTF_8))
        assertEquals(contentB, URL(urlB).readText(Charsets.UTF_8))
        // 只停 A 的槽：A 404，B 照常。
        M3u8Purify.stop(urlA.substringAfterLast("/"))
        try {
            URL(urlA).readText(Charsets.UTF_8)
            fail("停掉的槽应 404")
        } catch (_: java.io.FileNotFoundException) {
            // HttpURLConnection 对 404 抛 FileNotFoundException。
        }
        assertEquals(contentB, URL(urlB).readText(Charsets.UTF_8))
    }

    @Test
    fun purify_multiSlot_concurrent_noCrossTalk() {
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures = (0 until 8).map { i ->
                pool.submit<String> {
                    val content = "#EXTM3U\n#EXTINF:10.0,\nhttp://cdn.example.com/seg-$i.ts\n"
                    val url = M3u8Purify.serve(content) ?: error("serve 失败")
                    URL(url).readText(Charsets.UTF_8)
                }
            }
            for (i in 0 until 8) {
                val expected = "#EXTM3U\n#EXTINF:10.0,\nhttp://cdn.example.com/seg-$i.ts\n"
                assertEquals(expected, futures[i].get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    // ---------- P1-31：DoH 问 AAAA ----------

    @Test
    fun dnsJson_aaaaParsedWhenRequested() {
        val body = """{"Answer":[
            {"name":"a.example","type":1,"TTL":60,"data":"1.2.3.4"},
            {"name":"a.example","type":28,"TTL":60,"data":"2001:db8::1"},
            {"name":"a.example","type":5,"TTL":60,"data":"b.example"}]}"""
        // 默认只取 A（与 AppHttpTest.dnsJson_onlyType1 的约定一致）。
        assertEquals(1, AppDns.parseDnsJson(body).size)
        // DoH 回退传 setOf(1, 28)：A 与 AAAA 都取，CNAME 不取。
        val both = AppDns.parseDnsJson(body, setOf(1, 28))
        assertEquals(2, both.size)
        assertTrue(both.any { it.hostAddress == "1.2.3.4" })
        assertTrue(both.any { it.hostAddress == "2001:db8:0:0:0:0:0:1" })
    }

    // ---------- P2-22：extractEpisodes 满 40 条即停 ----------

    @Test
    fun extractEpisodes_stopsAt40() {
        val sb = StringBuilder()
        for (i in 1..100) sb.append("""<a href="/ep$i">第${i}集</a>""")
        val eps = PageParser.extractEpisodes(sb.toString(), "https://example.com/list")
        assertEquals(40, eps.size)
        assertEquals("第1集", eps.first().name)
        assertEquals("第40集", eps.last().name)
    }

    // ---------- 跨组契约：toVideo 的 mac id ----------

    @Test
    fun toVideo_stableMacId() {
        val api = "https://api.example.com/provide/vod/"
        val item = MacCms.VodItem(
            id = "123", name = "片名", typeName = "电影", pic = "", remarks = "",
            playFrom = "", playUrl = "", year = "2024", area = "", actor = "",
            director = "", content = "", vodClass = "", score = "",
        )
        val video = MacCms.toVideo("源名", item, api)
        assertEquals("mac:${stableHash16(api)}:123", video.id)
    }
}
