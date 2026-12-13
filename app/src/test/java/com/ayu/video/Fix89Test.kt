package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.89：带账号密码的 URL（https://账号:密码@host/…）适配。
 * OkHttp 只解析 userinfo、不自动发 Authorization 头，服务器回 401，
 * 这类配置/源/脚本地址以前一律拉不到。本文件覆盖：userinfo →
 * Basic 头生成（百分号解码、+ 字面量）、种子/剥离纯函数、重定向
 * 同站保留/跨站剥离、校验不拒绝 userinfo、日志脱敏、index.js.md5
 * 猫爪 Node 配置判定，以及本地 HttpServer 实测 AppHttp 与 catvod
 * 两条根 client 都带上 Basic 头。凭据一律合成（user:pass）。
 */
class Fix89Test {
    private lateinit var server: HttpServer
    private lateinit var server2: HttpServer
    private var port: Int = 0
    private var port2: Int = 0
    @Volatile private var lastAuth: String? = null
    @Volatile private var lastAuth2: String? = null

    private fun respond(ex: HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", "text/plain")
        ex.sendResponseHeaders(code, bytes.size.toLong())
        ex.responseBody.use { it.write(bytes) }
    }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.createContext("/auth") { ex ->
            lastAuth = ex.requestHeaders.getFirst("Authorization")
            if (lastAuth == "Basic dXNlcjpwYXNz") respond(ex, 200, "ok")
            else respond(ex, 401, "unauthorized")
        }
        // 同站绝对重定向：Location 不带 userinfo，Basic 必须靠种子保留。
        server.createContext("/redir-same") { ex ->
            ex.responseHeaders.set("Location", "http://127.0.0.1:$port/auth")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.start()
        server2 = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port2 = server2.address.port
        server2.createContext("/auth") { ex ->
            lastAuth2 = ex.requestHeaders.getFirst("Authorization")
            respond(ex, 200, "cross")
        }
        server2.start()
        // 跨站重定向：换端口即跨站，Authorization 必须剥离。
        server.createContext("/redir-cross") { ex ->
            ex.responseHeaders.set("Location", "http://127.0.0.1:$port2/auth")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
    }

    @After
    fun tearDown() {
        server.stop(0)
        server2.stop(0)
    }

    // ---------- 纯函数：userinfo → Basic ----------

    @Test
    fun basicAuth_userPass() {
        assertEquals(
            "Basic dXNlcjpwYXNz",
            AppHttp.basicAuthHeaderValue("https://user:pass@example.com/index.js.md5"),
        )
    }

    @Test
    fun basicAuth_percentEncodedDecoded() {
        // us@er : p:ss/word —— 百分号编码先解码再 Base64。
        val expected = "Basic " + java.util.Base64.getEncoder()
            .encodeToString("us@er:p:ss/word".toByteArray(Charsets.UTF_8))
        assertEquals(
            expected,
            AppHttp.basicAuthHeaderValue("https://us%40er:p%3Ass%2Fword@example.com/"),
        )
    }

    @Test
    fun basicAuth_plusIsLiteralNotSpace() {
        val expected = "Basic " + java.util.Base64.getEncoder()
            .encodeToString("user:p+ss".toByteArray(Charsets.UTF_8))
        assertEquals(expected, AppHttp.basicAuthHeaderValue("https://user:p+ss@example.com/"))
    }

    @Test
    fun basicAuth_userOnly() {
        val expected = "Basic " + java.util.Base64.getEncoder()
            .encodeToString("user:".toByteArray(Charsets.UTF_8))
        assertEquals(expected, AppHttp.basicAuthHeaderValue("https://user@example.com/"))
    }

    @Test
    fun basicAuth_noUserInfoOrBadUrl_null() {
        assertNull(AppHttp.basicAuthHeaderValue("https://example.com/index.js.md5"))
        assertEquals("Basic OnBhc3M=", AppHttp.basicAuthHeaderValue("https://:pass@example.com/")) // v1.0.101 空用户名生成 Basic
        assertNull(AppHttp.basicAuthHeaderValue("not a url"))
        assertNull(AppHttp.basicAuthHeaderValue(""))
    }

    @Test
    fun userInfoCredentials_decoded() {
        assertEquals(
            "us@er" to "p:ss",
            AppHttp.userInfoCredentials("https://us%40er:p%3Ass@example.com/"),
        )
        assertNull(AppHttp.userInfoCredentials("https://example.com/"))
    }

    @Test
    fun withUserInfoAuth_seedsAndDoesNotOverride() {
        val seeded = AppHttp.withUserInfoAuth(
            mapOf("User-Agent" to "x"), "https://user:pass@example.com/",
        )
        assertEquals("Basic dXNlcjpwYXNz", seeded["Authorization"])
        val explicit = mapOf("authorization" to "Bearer t")
        assertEquals(
            explicit,
            AppHttp.withUserInfoAuth(explicit, "https://user:pass@example.com/"),
        )
        val plain = mapOf("User-Agent" to "x")
        assertEquals(plain, AppHttp.withUserInfoAuth(plain, "https://example.com/"))
    }

    @Test
    fun stripUserInfo_removesCredentialsKeepsRest() {
        assertEquals(
            "https://example.com:8443/a/b.js?x=1#frag",
            AppHttp.stripUserInfo("https://user:pass@example.com:8443/a/b.js?x=1#frag"),
        )
        assertEquals(
            "https://example.com/a.js",
            AppHttp.stripUserInfo("https://example.com/a.js"),
        )
    }

    // ---------- 重定向保留/剥离 ----------

    @Test
    fun redirectHeaders_sameSiteKeepsAndSeedsAuth() {
        val kept = AppHttp.buildRedirectHeaders(
            "https://user:pass@example.com/a",
            "https://example.com/b",
            mapOf("User-Agent" to "x"),
        )
        assertEquals("Basic dXNlcjpwYXNz", kept["Authorization"])
        val explicit = AppHttp.buildRedirectHeaders(
            "https://example.com/a",
            "https://example.com/b",
            mapOf("Authorization" to "Bearer t", "Cookie" to "c=1"),
        )
        assertEquals("Bearer t", explicit["Authorization"])
        assertEquals("c=1", explicit["Cookie"])
    }

    @Test
    fun redirectHeaders_crossSiteStripsAuth() {
        val stripped = AppHttp.buildRedirectHeaders(
            "https://user:pass@example.com/a",
            "https://other.example.net/b",
            mapOf(
                "Authorization" to "Basic dXNlcjpwYXNz",
                "Cookie" to "c=1",
                "User-Agent" to "x",
                "Accept" to "*/*",
            ),
        )
        assertFalse(stripped.keys.any { it.equals("Authorization", ignoreCase = true) })
        assertFalse(stripped.keys.any { it.equals("Cookie", ignoreCase = true) })
        assertEquals("x", stripped["User-Agent"])
    }

    // ---------- 校验不拒绝、日志脱敏 ----------

    @Test
    fun validation_acceptsUserInfoUrl() {
        assertTrue(PageParser.validRemoteUrl("https://user:pass@example.com/index.js.md5"))
        assertTrue(
            PageParser.normalizePlayUrl("https://user:pass@example.com/v.m3u8", null)
                .contains("user:pass@"),
        )
    }

    @Test
    fun isSingleUrl_acceptsUserInfoUrl() {
        assertTrue(ImportFormat.isSingleUrl("https://user:pass@example.com/index.js.md5"))
        assertTrue(ImportFormat.isSingleUrl("https://example.com/config.json"))
        assertFalse(ImportFormat.isSingleUrl("https://user:pass@example.com/a b"))
    }

    @Test
    fun sanitizeUrlForLog_dropsPassword() {
        val out = CrashLog.sanitizeUrlForLog("https://user:pass@example.com/index.js.md5?token=abc")
        assertFalse(out.contains("pass"))
        assertFalse(out.contains("user"))
        assertFalse(out.contains("abc"))
        assertTrue(out.contains("example.com/index.js.md5"))
    }

    // ---------- index.js.md5 猫爪 Node 配置 ----------

    @Test
    fun nodeConfigUrl_detected() {
        assertTrue(BoxConfigParser.isNodeConfigUrl("https://user:pass@example.com/index.js.md5"))
        assertTrue(BoxConfigParser.isNodeConfigUrl("http://example.com/cat/index.js.md5?x=1"))
        assertFalse(BoxConfigParser.isNodeConfigUrl("https://example.com/index.js"))
        assertFalse(BoxConfigParser.isNodeConfigUrl("https://example.com/config.json"))
        // 不是 drpy .js，不能误判成 JS 蜘蛛去执行 md5 文本。
        assertFalse(BoxConfigParser.isJsApi("https://user:pass@example.com/index.js.md5"))
        assertEquals(
            "node",
            BoxConfigParser.siteKindFor(3, "https://user:pass@example.com/index.js.md5"),
        )
        // v1.0.103：Node 已支持，开关默认开时可用（原因为空）。
        assertEquals("", BoxConfigParser.unusableReasonFor("node", ""))
    }

    @Test
    fun relativeCompletion_keepsUserInfo() {
        assertEquals(
            "https://user:pass@example.com:8443",
            originWithUserInfo("https://user:pass@example.com:8443/api.php"),
        )
        assertEquals(
            "https://user:pass@example.com/pic/a.jpg",
            normalizePicUrl("/pic/a.jpg", "https://user:pass@example.com/api.php"),
        )
        assertEquals(
            "https://user:pass@example.com/dir/pic/a.jpg",
            normalizePicUrl("pic/a.jpg", "https://user:pass@example.com/dir/api.php"),
        )
        assertEquals(
            "https://user:pass@example.com/v.m3u8",
            PageParser.normalizePlayUrl("/v.m3u8", "https://user:pass@example.com/api.php"),
        )
        val cands = SiteDetect.macCmsCandidates("https://user:pass@example.com:8443/api.php/provide/vod/")
        assertTrue(cands.contains("https://user:pass@example.com:8443"))
    }

    @Test
    fun sanitize_fallbackAndEmbeddedUrls() {
        // 解析失败的畸形带账密地址也不能整串漏出。
        val bad = CrashLog.sanitizeUrlForLog("https://user:pa ss@example.com/x?y=1")
        assertFalse(bad.contains("pa ss"))
        assertFalse(bad.contains("user"))
        val embedded = CrashLog.sanitizeUrlsInText(
            "失败：https://user:pass@example.com/a.js 返回 401",
        )
        assertFalse(embedded.contains("pass"))
        assertTrue(embedded.contains("example.com/a.js"))
    }

    // ---------- v1.0.89 源去重 ----------

    private fun vs(name: String, api: String, enabled: Boolean = true) =
        VideoSource(name, api, "maccms", emptyList(), enabled = enabled)

    @Test
    fun normalizeSourceAddress_rules() {
        // 首尾空格、域名大小写、默认端口、末尾斜杠差异抹平。
        assertEquals(
            normalizeSourceAddress("https://example.com/api"),
            normalizeSourceAddress("  https://EXAMPLE.com:443/api/  "),
        )
        assertEquals(
            normalizeSourceAddress("http://example.com/api"),
            normalizeSourceAddress("http://example.com:80/api//"),
        )
        // 非默认端口、路径大小写、账密不同 = 不同源。
        assertFalse(
            normalizeSourceAddress("https://example.com:8443/api") ==
                normalizeSourceAddress("https://example.com/api"),
        )
        assertFalse(
            normalizeSourceAddress("https://example.com/API") ==
                normalizeSourceAddress("https://example.com/api"),
        )
        assertFalse(
            normalizeSourceAddress("https://user:pass@example.com/api") ==
                normalizeSourceAddress("https://user:other@example.com/api"),
        )
        assertEquals("drpy://player", normalizeSourceAddress(" drpy://player/ "))
    }

    @Test
    fun planSourceDedupe_sameAddressSkipped_sameNameKept() {
        val existing = listOf(vs("影子", "https://example.com/api"))
        val plan = planSourceDedupe(
            existing,
            listOf(
                vs("别名", "https://EXAMPLE.com:443/api/"), // 同址不同名 → 跳过
                vs("影子", "https://example.com/api"), // 同名同址 → 跳过
                vs("影子", "https://other.example.com/api"), // 同名不同址 → 保留
                vs("新站", "https://new.example.com/api"),
                vs("新站2", "https://new.example.com/api/"), // 同批同址 → 跳过
            ),
        )
        assertEquals(3, plan.skippedDuplicates)
        assertEquals(1, plan.sameNameKept)
        assertEquals(listOf("影子", "新站"), plan.added.map { it.name })
    }

    @Test
    fun planSourceCleanup_keepsEnabledThenEarliest() {
        val plan = planSourceCleanup(
            listOf(
                vs("甲", "https://example.com/api", enabled = false),
                vs("乙", "https://EXAMPLE.com/api/", enabled = true),
                vs("丙", "https://example.com/api", enabled = true),
                vs("甲", "https://other.example.com/api"), // 重名不同址保留
            ),
        )
        // 同址三条留启用的靠前者（乙）；甲（停用）与丙被清。
        assertEquals(listOf("乙", "甲"), plan.kept.map { it.name })
        assertEquals(2, plan.removed.size)
        assertEquals(0, plan.sameNameKept)
        // 收藏/历史 id 迁移：被删 api 的哈希 → 保留 api 的哈希。
        val oldId = "mac:" + stableHash16("https://example.com/api") + ":123"
        assertEquals(
            "mac:" + stableHash16("https://EXAMPLE.com/api/") + ":123",
            remapMacIdForCleanup(oldId, plan.remap),
        )
        assertEquals("other:1", remapMacIdForCleanup("other:1", plan.remap))
    }

    @Test
    fun liveDedupe_sameAddressSetSkipped_sameNameUpdated() {
        fun lg(name: String, vararg urls: String) = BoxLiveGroup(
            name, "",
            urls.map { BoxLiveChannel(it, "", "", "", listOf(it), listOf("源1")) },
        )
        val existing = listOf(lg("央视", "https://example.com/cctv.m3u8"))
        val plan = planLiveGroupDedupe(
            existing,
            listOf(
                lg("央视备份", "https://EXAMPLE.com:443/cctv.m3u8/"), // 同地址集合 → 跳过
                lg("央视", "https://example.com/cctv2.m3u8"), // 同名不同址 → 更新
                lg("卫视", "https://example.com/ws.m3u8"),
            ),
        )
        // v1.0.101：去重键含频道元数据，同址不同频道名不再折叠。
        assertEquals(0, plan.skippedDuplicates)
        assertEquals(1, plan.sameNameUpdated)
        assertEquals(listOf("央视", "央视备份", "卫视"), plan.merged.map { it.name })
        assertEquals(
            "https://example.com/cctv2.m3u8",
            plan.merged[0].channels[0].urls[0],
        )
        // 存量清理：同地址集合只留靠前一组。
        val (kept, removed) = planLiveCleanup(
            listOf(
                lg("央视", "https://example.com/cctv.m3u8"),
                lg("央视2", "https://example.com/cctv.m3u8/"),
                lg("央视", "https://example.com/other.m3u8"),
            ),
        )
        // v1.0.101：频道名不同不算重复组，不再误删。
        assertEquals(0, removed)
        assertEquals(3, kept.size)
    }

    // ---------- v1.0.89 失败处理：验活三态 / flag 兜底 / 摘要 ----------

    @Test
    fun verify_classify_only404410Dead() {
        assertEquals(
            MacCms.VerifyVerdict.DEAD,
            MacCms.classifyVerifyResponse(404, true, null, "").verdict,
        )
        assertEquals(
            MacCms.VerifyVerdict.DEAD,
            MacCms.classifyVerifyResponse(410, true, null, "").verdict,
        )
        // 403 防盗链、5xx、非 m3u8 正文都不判死。
        assertEquals(
            MacCms.VerifyVerdict.UNCERTAIN,
            MacCms.classifyVerifyResponse(403, true, null, "").verdict,
        )
        assertEquals(
            MacCms.VerifyVerdict.UNCERTAIN,
            MacCms.classifyVerifyResponse(503, true, null, "").verdict,
        )
        assertEquals(
            MacCms.VerifyVerdict.UNCERTAIN,
            MacCms.classifyVerifyResponse(200, true, "text/html", "<html>").verdict,
        )
        assertEquals(
            MacCms.VerifyVerdict.ALIVE,
            MacCms.classifyVerifyResponse(200, true, "application/vnd.apple.mpegurl", "#EXTM3U").verdict,
        )
    }

    @Test
    fun verify_403_retriesWithReferer() {
        val seen = mutableListOf<Map<String, String>>()
        val timeouts = mutableListOf<Int>()
        val r = MacCms.verifyDirectLinkWith(
            "https://cdn.example.com/v.m3u8",
            mapOf("User-Agent" to "UA"),
            refererHint = "https://site.example.com/play/1",
        ) { _, h, _, timeoutMs ->
            timeouts.add(timeoutMs)
            seen.add(h)
            if (seen.size == 1) {
                MacCms.VerifyFetchResp(403, null, ByteArray(0))
            } else {
                MacCms.VerifyFetchResp(200, "application/vnd.apple.mpegurl", "#EXTM3U".toByteArray())
            }
        }
        assertEquals(MacCms.VerifyVerdict.ALIVE, r.verdict)
        assertEquals(2, seen.size)
        // v1.0.93：首试 3 秒、重试 2 秒（验活只抓快速 404/410）。
        assertEquals(listOf(1_500, 1_000), timeouts) // v1.0.99 验活封顶缩短
        assertEquals("https://site.example.com/", seen[1]["Referer"])
        // 补的 Referer 随结果带回，播放器/代理继续带头。
        assertEquals("https://site.example.com/", r.headers["Referer"])
    }

    @Test
    fun verify_reset_retriesHttp1_thenFailOpen() {
        val http1Flags = mutableListOf<Boolean>()
        val r = MacCms.verifyDirectLinkWith(
            "https://cdn.example.com/v.m3u8", emptyMap(), "",
        ) { _, _, http1, _ ->
            http1Flags.add(http1)
            if (!http1) throw java.io.IOException("stream was reset: PROTOCOL_ERROR")
            MacCms.VerifyFetchResp(200, "application/vnd.apple.mpegurl", "#EXTM3U".toByteArray())
        }
        assertEquals(listOf(false, true), http1Flags)
        assertEquals(MacCms.VerifyVerdict.ALIVE, r.verdict)
        // 两次都 reset：不确定、fail-open，不判死。
        val r2 = MacCms.verifyDirectLinkWith(
            "https://cdn.example.com/v.m3u8", emptyMap(), "",
        ) { _, _, _, _ -> throw java.io.IOException("Connection reset") }
        assertEquals(MacCms.VerifyVerdict.UNCERTAIN, r2.verdict)
        assertFalse(r2.dead)
    }

    @Test
    fun planParseStages_flagMismatchFallsBack() {
        fun ep(name: String, flags: List<String>) =
            MacCms.ParseEndpoint(name, "https://example.com/$name", 1, flags)
        val all = listOf(
            ep("Pro", listOf("youku", "qq")),
            ep("bilibili", listOf("bilibili")),
            ep("通用", emptyList()),
        )
        // hyyun 线路：平台 flag 全不匹配，通用接口优先、其余兜底。
        val (primary, fallback) = MacCms.planParseStages(all, "hyyun")
        assertEquals(listOf("通用"), primary.map { it.name })
        assertEquals(listOf("Pro", "bilibili"), fallback.map { it.name })
        // 全部不匹配时兜底档 = 全部接口，不再只剩嗅探。
        val (p2, f2) = MacCms.planParseStages(all.dropLast(1), "hyyun")
        assertTrue(p2.isEmpty())
        assertEquals(2, f2.size)
    }

    @Test
    fun summarizeResolveFailure_oneShortSentence() {
        val many = (1..15).map { "解析接口「接口$it」跳过（只适用 youku 线路，当前是 hyyun 线路）" } +
            "内置浏览器嗅探：stream was reset: PROTOCOL_ERROR"
        val summary = DiagLog.summarizeResolveFailure(many)
        assertTrue(summary.length <= 60)
        assertFalse(summary.contains("接口1"))
        assertTrue(
            DiagLog.summarizeResolveFailure(listOf("hym3u8：直链 HTTP 403")).contains("403"),
        )
        assertTrue(
            DiagLog.summarizeResolveFailure(listOf("直链 HTTP 404")).contains("已失效"),
        )
    }

    @Test
    fun tabScreen_topActionsOnlyOnTabs() {
        // v1.0.89：设置及子页面顶部不得有主页动作——只有三个 tab 页
        // 的工具栏可以活着，覆盖层页面 tab 层整体阻断触摸。
        assertTrue(isTabScreen(Screen.Home))
        assertTrue(isTabScreen(Screen.Live))
        assertTrue(isTabScreen(Screen.Settings))
        assertFalse(isTabScreen(Screen.PlayerSettings))
        assertFalse(isTabScreen(Screen.Extensions))
        assertFalse(isTabScreen(Screen.Appearance))
        assertFalse(isTabScreen(Screen.About))
        assertFalse(isTabScreen(Screen.Sources()))
        assertFalse(isTabScreen(Screen.Search))
        assertFalse(isTabScreen(Screen.History))
        assertFalse(isTabScreen(Screen.Keep))
        assertFalse(isTabScreen(Screen.Detail("x")))
    }

    // ---------- 本地服务器实测 ----------

    @Test
    fun http_userInfoUrl_sendsBasicAndStripsFromFinalUrl() {
        val r = AppHttp.get(
            "http://user:pass@127.0.0.1:$port/auth",
            allowLocal = true,
        )
        assertEquals(200, r.code)
        assertEquals("ok", r.text())
        assertEquals("Basic dXNlcjpwYXNz", lastAuth)
        assertFalse(r.finalUrl.contains("pass"))
        assertFalse(r.finalUrl.contains("user"))
    }

    @Test
    fun http_noUserInfo_still401() {
        val r = AppHttp.get("http://127.0.0.1:$port/auth", allowLocal = true)
        assertEquals(401, r.code)
        assertNull(lastAuth)
    }

    @Test
    fun http_sameSiteRedirect_keepsBasic() {
        val text = AppHttp.getText(
            "http://user:pass@127.0.0.1:$port/redir-same",
            allowLocal = true,
        )
        assertEquals("ok", text)
        assertEquals("Basic dXNlcjpwYXNz", lastAuth)
    }

    @Test
    fun http_crossSiteRedirect_stripsBasic() {
        val text = AppHttp.getText(
            "http://user:pass@127.0.0.1:$port/redir-cross",
            allowLocal = true,
        )
        assertEquals("cross", text)
        assertNull(lastAuth2)
    }

    @Test
    fun catvodClient_userInfoUrl_sendsBasic() {
        val req = okhttp3.Request.Builder()
            .url("http://user:pass@127.0.0.1:$port/auth")
            .build()
        com.github.catvod.net.OkHttp.client().newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("ok", resp.body?.string())
        }
        assertEquals("Basic dXNlcjpwYXNz", lastAuth)
    }
}
