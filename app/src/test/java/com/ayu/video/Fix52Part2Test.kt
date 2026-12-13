package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * v1.0.52 解析链与蜘蛛片区（part2 + part5 P1-01/P2-01/P2-02/P2-24/P2-25/P2-26
 * + part7 P2-10）新增测试。只覆盖可纯函数 / 本地验证的项；需真机或需 Store /
 * Context 接线的项（P1-04/P1-05 缓存验鲜、P2-10 详情 js: input、P2-13/P2-19
 * jar 加载、P2-24 video: 前缀的完整解析链、P2-21 wrapForPlayer）不在此列，
 * 见总报告。
 *
 * 本地服务一律走 public.test / other.test + AppDns 缓存（Audit43NetTest
 * 同款），不用裸 127.0.0.1 作起始地址——P1-01/P2-15 修完后裸本机地址会被
 * SSRF 守卫直接拒。
 */
class Fix52Part2Test {

    private lateinit var server: HttpServer
    private var port: Int = 0
    private val endHeaders = mutableMapOf<String, String>()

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
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
        AppDns.putCache("other.test", listOf(InetAddress.getByName("127.0.0.1")))
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.createContext("/ok") { ex -> respondText(ex, 200, "OK") }
        server.createContext("/start") { ex ->
            ex.responseHeaders.set("Location", "http://other.test:$port/end")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/end") { ex ->
            endHeaders["Authorization"] = ex.requestHeaders.getFirst("Authorization") ?: ""
            endHeaders["User-Agent"] = ex.requestHeaders.getFirst("User-Agent") ?: ""
            endHeaders["X-Custom"] = ex.requestHeaders.getFirst("X-Custom") ?: ""
            respondText(ex, 200, "END-OK")
        }
        server.createContext("/file.mp4") { ex ->
            respond(ex, 200, "MP4DATA0123456789".toByteArray(), "video/mp4")
        }
        val dirtyVariant = "#EXTM3U\n#EXTINF:10.0,\n/cdn1/seg1.ts\n#EXTINF:10.0,\n/cdn1/seg2.ts\n" +
            "#EXTINF:10.0,\n/cdn2/seg3.ts\n"
        server.createContext("/v1.m3u8") { ex ->
            respondText(ex, 200, dirtyVariant, "application/vnd.apple.mpegurl")
        }
        server.createContext("/v2.m3u8") { ex ->
            respondText(
                ex, 200,
                "#EXTM3U\n#EXTINF:10.0,\n/cdn1/seg1.ts\n#EXTINF:10.0,\n/cdn1/seg2.ts\n",
                "application/vnd.apple.mpegurl",
            )
        }
        server.createContext("/master-multi.m3u8") { ex ->
            respondText(
                ex, 200,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nv1.m3u8\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=3000000\nv2.m3u8\n",
                "application/vnd.apple.mpegurl",
            )
        }
        server.createContext("/master-single.m3u8") { ex ->
            respondText(
                ex, 200,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000\nv1.m3u8\n",
                "application/vnd.apple.mpegurl",
            )
        }
        server.createContext("/exact.m3u8") { ex ->
            val body = "#EXTM3U\n" + "x".repeat(1024 * 1024 - 8)
            respondText(ex, 200, body, "application/vnd.apple.mpegurl")
        }
        server.createContext("/over.m3u8") { ex ->
            val body = "#EXTM3U\n" + "x".repeat(1024 * 1024 - 8 + 1)
            respondText(ex, 200, body, "application/vnd.apple.mpegurl")
        }
        server.executor = null
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        AppDns.clearCache()
        M3u8Purify.purifyCacheClear()
    }

    private fun get(url: String): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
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

    private fun zipBytes(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, content) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    // ---------- P1-02：尾点主机名不再绕过 validRemoteUrl ----------

    @Test
    fun validRemoteUrl_trailingDotLocalhost_rejected() {
        assertFalse(PageParser.validRemoteUrl("http://localhost.:8080/"))
    }

    @Test
    fun validRemoteUrl_trailingDotLoopback_rejected() {
        assertFalse(PageParser.validRemoteUrl("http://127.0.0.1./"))
    }

    @Test
    fun validRemoteUrl_trailingDotPrivate_rejected() {
        assertFalse(PageParser.validRemoteUrl("http://10.0.0.1./x"))
    }

    @Test
    fun validRemoteUrl_trailingDotPublic_allowed() {
        assertTrue(PageParser.validRemoteUrl("http://example.com./x"))
    }

    // ---------- P2-25：超 BMP 字符引用不再变孤代理 ----------

    @Test
    fun htmlUnescape_supplementaryPlane_decimal() {
        assertEquals("\uD83D\uDE00", PageParser.htmlUnescape("&#128512;"))
    }

    @Test
    fun htmlUnescape_supplementaryPlane_hex() {
        assertEquals("\uD83D\uDE00", PageParser.htmlUnescape("&#x1F600;"))
    }

    @Test
    fun htmlUnescape_surrogateRef_keptVerbatim() {
        assertEquals("&#55296;", PageParser.htmlUnescape("&#55296;"))
    }

    @Test
    fun htmlUnescape_zeroRef_keptVerbatim() {
        assertEquals("&#0;", PageParser.htmlUnescape("&#0;"))
    }

    // ---------- P2-08：extractVideoLinks 满 60 条即停 ----------

    @Test
    fun extractVideoLinks_stopsAtSixty() {
        // 链接须过 looksVideo 筛选（/video/ 路径）——裸 /v1.mp4 不含
        // /video/、/vod/、/\d+ 等影片路径特征，会被当成非影片链接
        // 全部跳过，测不到“满 60 即停”。
        val html = (1..400).joinToString("") { "<a href=\"https://cdn.test/video/v$it.mp4\">V$it</a>" }
        val links = PageParser.extractVideoLinks(html, "https://cdn.test/")
        assertEquals(60, links.size)
        // Pair 是（标题，地址）：地址在 second。
        assertEquals("https://cdn.test/video/v1.mp4", links.first().second)
        assertEquals("https://cdn.test/video/v60.mp4", links.last().second)
    }

    // ---------- P2-14：sameSite 判定（OpenSearch 跨站不拉取的守卫） ----------

    @Test
    fun sameSite_crossHost_false() {
        assertFalse(PageParser.sameSite("a.test", "b.test"))
    }

    @Test
    fun sameSite_sameHost_true() {
        assertTrue(PageParser.sameSite("a.test", "a.test"))
    }

    @Test
    fun sameSite_subdomain_true() {
        assertTrue(PageParser.sameSite("sub.a.test", "a.test"))
    }

    // ---------- P1-03：正则字面量里的 // 不再被当注释 ----------

    @Test
    fun preprocessDrpyScript_regexWithSlashes_kept() {
        val script = "var re = /https?:\\/\\//;\nvar a = 1;\n"
        val out = preprocessDrpyScript(script)
        assertTrue(out.contains("/https?:\\/\\//"))
        assertTrue(out.contains("var a = 1;"))
    }

    @Test
    fun preprocessDrpyScript_regexCharClassSlash_kept() {
        val script = "var re = /[/]/;\n"
        val out = preprocessDrpyScript(script)
        assertTrue(out.contains("/[/]/"))
    }

    @Test
    fun preprocessDrpyScript_division_notRegex() {
        val script = "var a = 10 / 2;\nvar b = a / 2;\n"
        val out = preprocessDrpyScript(script)
        assertTrue(out.contains("10 / 2"))
        assertTrue(out.contains("a / 2"))
    }

    // ---------- P2-31：export let/var rule 同样改写 ----------

    @Test
    fun preprocessDrpyScript_exportLetRule_rewritten() {
        val out = preprocessDrpyScript("export let rule = {};\n")
        assertTrue(out.contains("var rule ="))
        assertFalse(out.contains("export"))
    }

    @Test
    fun preprocessDrpyScript_exportVarRule_rewritten() {
        val out = preprocessDrpyScript("export var rule = {};\n")
        assertTrue(out.contains("var rule ="))
        assertFalse(out.contains("export"))
    }

    // ---------- P2-16：$..key 含当前节点自身的 key ----------

    @Test
    fun evalJsonPath_recursiveDescendant_includesSelf() {
        val root = JSONObject("{\"vod_name\":\"ROOT\",\"list\":[{\"vod_name\":\"CHILD\"}]}")
        val result = evalJsonPath(root, "\$..vod_name")
        val values = result as? List<*> ?: listOf(result)
        assertTrue(values.contains("ROOT"))
        assertTrue(values.contains("CHILD"))
    }

    // ---------- P2-17：searchable / play_parse / double 跨类型 + 缺省推断 ----------

    @Test
    fun parseDrpyRule_searchableBoolTrue_readAsOne() {
        val rule = parseDrpyRule("{\"searchable\": true}")
        assertEquals(1, rule.searchable)
    }

    @Test
    fun parseDrpyRule_searchableBoolFalse_readAsZero() {
        val rule = parseDrpyRule("{\"searchable\": false}")
        assertEquals(0, rule.searchable)
    }

    @Test
    fun parseDrpyRule_playParseNumOne_readAsTrue() {
        val rule = parseDrpyRule("{\"play_parse\": 1}")
        assertTrue(rule.playParse)
    }

    @Test
    fun parseDrpyRule_doubleNumOne_readAsTrue() {
        val rule = parseDrpyRule("{\"double\": 1}")
        assertTrue(rule.double)
    }

    @Test
    fun parseDrpyRule_searchableDefaultFromSearchUrl() {
        val withSearch = parseDrpyRule("{\"searchUrl\": \"https://x.test/s?q=**\"}")
        assertEquals(1, withSearch.searchable)
        val withoutSearch = parseDrpyRule("{}")
        assertEquals(0, withoutSearch.searchable)
    }

    // ---------- P2-03：JSON 文本含 var rule 仍判 JSON ----------

    @Test
    fun detectText_jsonWithVarRule_isJson() {
        val text = "{\"name\": \"x\", \"desc\": \"var rule = 1\"}"
        assertEquals(ImportKind.JSON, ImportFormat.detectText(text))
    }

    @Test
    fun detectText_drpyVarRule_isDrpy() {
        val text = "var rule = {\"title\": \"x\"};"
        assertEquals(ImportKind.DRPY, ImportFormat.detectText(text))
    }

    // ---------- P2-26：isSingleUrl 认 localhost ----------

    @Test
    fun isSingleUrl_localhost_true() {
        assertTrue(ImportFormat.isSingleUrl("http://localhost:8080/tv.json"))
    }

    @Test
    fun isSingleUrl_public_true() {
        assertTrue(ImportFormat.isSingleUrl("https://example.com/tv.json"))
    }

    @Test
    fun isSingleUrl_bareHost_false() {
        assertFalse(ImportFormat.isSingleUrl("http://foo/tv.json"))
    }

    // ---------- P2-09：同一 ZIP 里同名 drpy 脚本冲突 ----------

    @Test
    fun plan_zipSameNameDrpyInTwoFolders_conflicts() {
        val bytes = zipBytes(
            "a/player.js" to "var rule = {\"title\": \"a\"};",
            "b/player.js" to "var rule = {\"title\": \"b\"};",
        )
        val actions = ImportFormat.plan(bytes, "pack.zip")
        val scripts = actions.filterIsInstance<ImportAction.DrpyScript>()
        val unsupported = actions.filterIsInstance<ImportAction.Unsupported>()
        assertEquals(1, scripts.size)
        assertEquals(1, unsupported.size)
        assertEquals("b/player.js", unsupported[0].fileName)
        assertTrue(unsupported[0].reason.contains("同名"))
        assertTrue(unsupported[0].reason.contains("a/player.js"))
    }

    // ---------- P2-23：lines() 兜底按 $$$ 切段 ----------

    @Test
    fun lines_emptyPlayFrom_splitsDollarSegments() {
        val item = MacCms.VodItem(
            id = "1", name = "t", typeName = "", pic = "", remarks = "",
            playFrom = "",
            playUrl = "第1集\$https://a.test/1.m3u8#第2集\$https://a.test/2.m3u8" +
                "\$\$\$第3集\$https://a.test/3.m3u8",
            year = "", area = "", actor = "", director = "", content = "",
            vodClass = "", score = "",
        )
        val lines = MacCms.lines(item)
        assertEquals(2, lines.size)
        assertEquals(2, lines[0].eps.size)
        assertEquals(1, lines[1].eps.size)
    }

    // ---------- P2-04：linkFailureReason 分流 ----------

    @Test
    fun linkFailureReason_networkError_passthrough() {
        val aliveErr = "网络异常：直链请求失败：timeout（未证实地址已死，重试可能成功）"
        assertEquals(aliveErr, MacCms.linkFailureReason("直链已失效", aliveErr))
    }

    @Test
    fun linkFailureReason_deadLink_combined() {
        assertEquals("直链已失效：HTTP 404", MacCms.linkFailureReason("直链已失效", "HTTP 404"))
    }

    // ---------- P2-11：headerOf 大小写不敏感 ----------

    @Test
    fun headerOf_caseInsensitive() {
        val headers = mapOf("referer" to "https://x/", "COOKIE" to "a=b", "User-Agent" to "UA")
        assertEquals("https://x/", MacCms.headerOf(headers, "Referer"))
        assertEquals("a=b", MacCms.headerOf(headers, "cookie"))
        assertEquals("UA", MacCms.headerOf(headers, "user-agent"))
        assertNull(MacCms.headerOf(headers, "Authorization"))
    }

    // ---------- part7 P2-10：列表/搜索 TTL 15 分钟 ----------

    @Test
    fun macCms_listAndSearchTtl_fifteenMinutes() {
        assertEquals(15 * 60 * 1000L, MacCms.LIST_TTL_MS)
        assertEquals(15 * 60 * 1000L, MacCms.SEARCH_TTL_MS)
    }

    // ---------- P2-05：removeMinorityUrl 全部 KEY / MAP 绝对化 ----------

    @Test
    fun removeMinorityUrl_absolutizesAllKeysAndMaps() {
        val content = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"/k1.key\"\n" +
            "#EXT-X-KEY:METHOD=AES-128,URI=\"k2.key\"\n" +
            "#EXT-X-MAP:URI=\"init.mp4\"\n" +
            "#EXTINF:10.0,\n/cdn1/seg1.ts\n#EXTINF:10.0,\n/cdn1/seg2.ts\n" +
            "#EXTINF:10.0,\n/cdn2/seg3.ts\n"
        val out = M3u8Purify.removeMinorityUrl("http://cdn.example.com/v/", content)
        assertNotNull(out)
        assertTrue(out!!.contains("URI=\"http://cdn.example.com/k1.key\""))
        assertTrue(out.contains("URI=\"http://cdn.example.com/v/k2.key\""))
        assertTrue(out.contains("URI=\"http://cdn.example.com/v/init.mp4\""))
        assertTrue(out.contains("/cdn1/seg1.ts"))
        assertFalse(out.contains("/cdn2/seg3.ts"))
    }

    // ---------- P2-30：rewritePlaylist 处理 #EXT-X-SESSION-KEY ----------

    @Test
    fun rewritePlaylist_sessionKey_rewritten() {
        val base = "http://127.0.0.1:${LocalProxy.ensureRunning()}/s/s1"
        val text = "#EXTM3U\n#EXT-X-SESSION-KEY:METHOD=AES-128,URI=\"key.php\"\n" +
            "#EXTINF:10.0,\nseg1.ts\n#EXT-X-ENDLIST\n"
        val out = LocalProxy.rewritePlaylist(text, "http://127.0.0.1:$port/list.m3u8", base)
        assertFalse(out.contains("URI=\"key.php\""))
        assertTrue(out.contains("key.php"))
        assertTrue(out.contains("?u="))
    }

    // ---------- P2-02：?u= 跨站检查含 Authorization ----------

    @Test
    fun crossHostSegmentWithAuthorization_strippedAndServed() {
        val target = "http://public.test:$port/file.mp4"
        val proxyUrl = LocalProxy.urlFor(target, mapOf("Authorization" to "Bearer secret"))
        val cross = proxyUrl + "?u=" + URLEncoder.encode("http://other.test:$port/file.mp4", "UTF-8")
        val (code, _) = get(cross)
        assertEquals(200, code) // v1.0.101：跨 host 剥敏感头后正常服务，不再 400
    }

    // ---------- P2-20 / part5 P2-25：恰好 1MB 与超 1MB 的列表不再回 502 ----------

    @Test
    fun fetchAndServe_exactlyOneMbList_ok() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/exact.m3u8", emptyMap())
        val (code, body) = get(proxyUrl)
        assertEquals(200, code)
        assertTrue(body.startsWith("#EXTM3U"))
    }

    @Test
    fun fetchAndServe_overOneMbList_ok() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/over.m3u8", emptyMap())
        val (code, body) = get(proxyUrl)
        assertEquals(200, code)
        assertTrue(body.startsWith("#EXTM3U"))
    }

    // ---------- P2-29 / part5 P2-24：请求行超长即断开 ----------

    @Test
    fun handle_overlongRequestLine_closed() {
        LocalProxy.urlFor("http://public.test:$port/file.mp4", emptyMap())
        val socket = Socket("127.0.0.1", LocalProxy.ensureRunning())
        socket.soTimeout = 3000
        try {
            val out = socket.getOutputStream()
            out.write(("GET /" + "A".repeat(9000) + " HTTP/1.1\r\nHost: x\r\n\r\n").toByteArray(Charsets.US_ASCII))
            out.flush()
            val first = socket.getInputStream().read()
            assertEquals(-1, first)
        } finally {
            socket.close()
        }
    }

    // ---------- P1-01：performJsReq 拒内网起始地址 ----------

    @Test
    fun performJsReq_rejectsLoopbackStart() {
        try {
            performJsReq(
                "http://127.0.0.1:$port/ok", "{}", emptyMap(), 5000,
                OkHttpClient(), 1_000_000,
            )
            fail("应拒内网起始地址")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("内网"))
        }
    }

    @Test
    fun performJsReq_publicTest_ok() {
        val result = performJsReq(
            "http://public.test:$port/ok", "{}", emptyMap(), 5000,
            AppHttp.noFollowClient, 1_000_000,
        )
        assertEquals("OK", JSONObject(result).getString("content"))
    }

    // ---------- P2-01：performJsReq 跨站跟随剥离敏感头 ----------

    @Test
    fun performJsReq_crossSiteRedirect_stripsSensitiveHeaders() {
        endHeaders.clear()
        val result = performJsReq(
            "http://public.test:$port/start", "{}",
            mapOf(
                "Authorization" to "Bearer secret-token",
                "User-Agent" to "TestAgent/1.0",
                "X-Custom" to "keep-me-out",
            ),
            5000, AppHttp.noFollowClient, 1_000_000,
        )
        assertEquals("END-OK", JSONObject(result).getString("content"))
        assertEquals("", endHeaders["Authorization"])
        assertEquals("TestAgent/1.0", endHeaders["User-Agent"])
        assertEquals("", endHeaders["X-Custom"])
    }

    // ---------- P2-15：AppHttp.get 校验起始地址 ----------

    @Test
    fun appHttpGet_rejectsLoopbackStart() {
        try {
            AppHttp.get("http://127.0.0.1:$port/ok")
            fail("应拒内网起始地址")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("内网"))
        }
    }

    @Test
    fun appHttpGet_publicTest_ok() {
        val r = AppHttp.get("http://public.test:$port/ok")
        assertEquals(200, r.code)
    }

    @Test
    fun getBytesOrThrow_allowLocal_true_reachesLocalServer() {
        val bytes = AppHttp.getBytesOrThrow("http://127.0.0.1:$port/ok", allowLocal = true)
        assertEquals("OK", bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun getBytesOrThrow_allowLocal_default_rejectsLocalServer() {
        try {
            AppHttp.getBytesOrThrow("http://127.0.0.1:$port/ok")
            fail("默认应拒内网起始地址")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("内网"))
        }
    }

    // ---------- P2-22：多变体回原主列表，单变体才 serve 净化列表 ----------

    @Test
    fun purifyForPlay_multiVariant_returnsMaster() = runBlocking {
        val master = "http://public.test:$port/master-multi.m3u8"
        assertEquals(master, M3u8Purify.purifyForPlay(master, emptyMap()))
    }

    @Test
    fun purifyForPlay_singleVariant_servesCleaned() = runBlocking {
        val master = "http://public.test:$port/master-single.m3u8"
        val result = M3u8Purify.purifyForPlay(master, emptyMap())
        assertTrue(result.startsWith("http://127.0.0.1:"))
        assertTrue(result.contains("/m3u8/"))
    }

    // ---------- P2-28：catvod Proxy / Runtime 守卫 ----------

    @Test
    fun proxyGetUrl_withoutPort_throws() {
        com.github.catvod.Proxy.set(-1)
        try {
            com.github.catvod.Proxy.getUrl(true)
            fail("port 未设时应抛异常，不返回坏地址")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("未启动"))
        }
    }

    @Test
    fun proxyGetUrl_withPort_ok() {
        com.github.catvod.Proxy.set(8080)
        assertEquals("http://127.0.0.1:8080/proxy", com.github.catvod.Proxy.getUrl(true))
        com.github.catvod.Proxy.set(-1)
    }

    @Test
    fun runtimeToast_withoutCallback_noThrow() {
        // toast 回调从未设置时静默丢弃，不空指针。
        com.github.catvod.Runtime.toast("hello")
    }
}
