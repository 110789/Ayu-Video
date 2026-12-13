package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.86 字段解析 + v1.0.88 回滚判定：蜘蛛分支恢复 v1.0.83
 * (target, playUrl) 口径，字段解析（header/数组/msg/click）保留。
 */
class Fix86Test {

    private fun target(json: String, raw: String = "https://site.test/play/1") =
        spiderResolveTarget(SpiderJson.parsePlayer(json), raw)

    @Test
    fun spiderTarget_v1083Branch() {
        // parse=0 无后缀地址：target 原样，MacCms 非直链时全部接口竞速。
        assertEquals(
            "https://cdn.test/get?id=9" to "",
            target("""{"parse":0,"jx":0,"url":"https://cdn.test/get?id=9"}"""),
        )
        // parse=1：target=url，playUrl 空 → 全部接口竞速（不是单嗅探）。
        assertEquals(
            "https://site.test/play/9.html" to "",
            target("""{"parse":1,"url":"https://site.test/play/9.html"}"""),
        )
        // jx=1 不再改道超级解析聚合，仍走 v1.0.83 分支。
        assertEquals(
            "https://v.test/watch/1" to "",
            target("""{"parse":0,"jx":1,"url":"https://v.test/watch/1"}"""),
        )
        // parse 缺省为 0（v1.0.83），不推断。
        assertEquals(0, SpiderJson.parsePlayer("""{"url":"https://site.test/play/9.html"}""").parse)
        assertEquals(
            "https://site.test/play/9.html" to "",
            target("""{"url":"https://site.test/play/9.html"}"""),
        )
    }

    @Test
    fun playUrl_directivesAndPrefix() {
        assertEquals(
            "https://v.test/watch/1" to "json:https://jx.test/api?url=",
            target("""{"parse":0,"url":"https://v.test/watch/1","playUrl":"json:https://jx.test/api?url="}"""),
        )
        assertEquals(
            "https://v.test/watch/1" to "parse:我的接口",
            target("""{"parse":0,"url":"https://v.test/watch/1","playUrl":"parse:我的接口"}"""),
        )
        // parse=1 + 普通 playUrl：playUrl 作 type 0 前缀交给 MacCms。
        assertEquals(
            "https://v.test/watch/1" to "https://jx.test/play?url=",
            target("""{"parse":1,"url":"https://v.test/watch/1","playUrl":"https://jx.test/play?url="}"""),
        )
        // parse=0 + 普通 playUrl：拼 target，全部接口竞速兜底。
        assertEquals(
            "https://cdn.test/get?id=9" to "",
            target("""{"parse":0,"url":"id=9","playUrl":"https://cdn.test/get?"}"""),
        )
    }

    @Test
    fun combinePlayUrl_noDuplication() {
        assertEquals(
            "https://cdn.test/a.m3u8",
            combinePlayUrl("https://cdn.test/a.m3u8", "https://cdn.test/a.m3u8"),
        )
        assertEquals(
            "https://jx.test/?url=https://v.test/1",
            combinePlayUrl("https://jx.test/?url=https://v.test/1", "https://v.test/1"),
        )
        assertEquals(
            "https://cdn.test/a.m3u8",
            combinePlayUrl("https://cdn.test/a.m3u8", "https://other.test/b.m3u8"),
        )
        assertEquals(
            "https://jx.test/https://v.test/1",
            combinePlayUrl("https://jx.test/", "https://v.test/1"),
        )
        assertEquals("https://v.test/1", combinePlayUrl("", "https://v.test/1"))
        assertEquals("https://jx.test/", combinePlayUrl("https://jx.test/", ""))
    }

    @Test
    fun emptyUrl_fallbacks() {
        assertEquals(
            "https://cdn.test/a.m3u8" to "",
            target("""{"parse":0,"url":"","playUrl":"https://cdn.test/a.m3u8"}"""),
        )
        assertEquals(
            "https://site.test/play/9.html" to "",
            target("""{"parse":1,"url":"","playUrl":"https://site.test/play/9.html"}"""),
        )
        assertEquals(
            "https://site.test/play/1" to "",
            target("""{"parse":0,"url":"","playUrl":""}"""),
        )
        assertEquals(
            "https://site.test/play/1" to "json:https://jx.test/api?url=",
            target("""{"url":"","playUrl":"json:https://jx.test/api?url="}"""),
        )
    }

    @Test
    fun msg_usableUrlNotVetoed_codeSuppresses() {
        val p = SpiderJson.parsePlayer(
            """{"parse":0,"url":"https://cdn.test/a.m3u8","msg":"线路维护中"}""",
        )
        assertEquals("https://cdn.test/a.m3u8" to "", spiderResolveTarget(p, ""))
        assertEquals("线路维护中", p.msg)
        val suppressed = SpiderJson.parsePlayer(
            """{"parse":0,"url":"https://cdn.test/a.m3u8","msg":"提示","code":200}""",
        )
        assertEquals("", suppressed.msg)
        assertEquals(200, suppressed.code)
    }

    @Test
    fun flagFieldsParsedButDoNotReroute() {
        val p = SpiderJson.parsePlayer(
            """{"parse":1,"url":"https://v.test/1","flag":"mgtv","jxFrom":"qq","click":".play"}""",
        )
        assertEquals("mgtv", p.flag)
        assertEquals("qq", p.jxFrom)
        assertEquals(".play", p.click)
        assertEquals("https://v.test/1" to "", spiderResolveTarget(p, ""))
    }

    @Test
    fun parsePlayer_headerFormsAndArrayUrl() {
        val p = SpiderJson.parsePlayer(
            """{"parse":0,"url":["1080","https://cdn.test/a.m3u8"],"header":{"Referer":"https://a.test/"},"headers":"{\"referer\":\"https://b.test/\",\"Cookie\":\"x=1\"}"}""",
        )
        assertEquals("https://cdn.test/a.m3u8", p.url)
        // headers 后吸收、大小写不敏感去重，只留一份且后者胜。
        assertEquals(2, p.header.size)
        assertEquals("https://b.test/", MacCms.headerOf(p.header, "Referer"))
        assertEquals("x=1", p.header["Cookie"])

        val q = SpiderJson.parsePlayer(
            """{"parse":false,"jx":false,"url":"https://cdn.test/a.m3u8","header":{"Referer":""}}""",
        )
        assertEquals(0, q.parse)
        assertEquals(0, q.jx)
        assertTrue(q.parseExplicit)
        // 空值保留，合并时清掉站级同名头。
        val merged = MacCms.mergeHeaders(mapOf("Referer" to "https://site.test/"), q.header)
        assertTrue(merged.isEmpty())
    }

    @Test
    fun mergeHeaders_caseInsensitiveOverride() {
        val merged = MacCms.mergeHeaders(
            mapOf("referer" to "https://old.test/", "User-Agent" to "UA1"),
            mapOf("Referer" to "https://new.test/"),
        )
        assertEquals(2, merged.size)
        assertEquals("https://new.test/", merged["Referer"])
        assertEquals("UA1", merged["User-Agent"])
    }

    @Test
    fun proxyAndVideoSchemes() {
        assertEquals(
            "proxy://https://cdn.test/a.m3u8" to "",
            target("""{"parse":1,"url":"proxy://https://cdn.test/a.m3u8"}"""),
        )
        val video = SpiderJson.parsePlayer("""{"url":"video://https://site.test/play/1"}""")
        assertEquals(0, video.parse)
    }

    @Test
    fun parseEndpoint_extHeaderClickType4() {
        val ep = MacCms.ParseEndpoint.of(
            "接口", "https://jx.test/api?url=", 4,
            """{"flag":["mgtv"],"header":{"User-Agent":"UA2"},"click":".play"}""",
        )
        assertEquals(4, ep.type)
        assertEquals(listOf("mgtv"), ep.flags)
        assertEquals("UA2", ep.header["User-Agent"])
        assertEquals(".play", ep.click)
        // 顶层 header/click 优先于 ext。
        val ep2 = MacCms.ParseEndpoint.of(
            "接口", "https://jx.test/api?url=", 1,
            """{"header":{"User-Agent":"UA2"},"click":".a"}""",
            header = mapOf("user-agent" to "UA3"), click = ".b",
        )
        assertEquals("UA3", MacCms.headerOf(ep2.header, "User-Agent"))
        assertEquals(1, ep2.header.size)
        assertEquals(".b", ep2.click)
    }

    @Test
    fun expandMetaParses_types234() {
        val all = listOf(
            MacCms.ParseEndpoint("j1", "https://jx.test/1?url=", 1),
            MacCms.ParseEndpoint("j2", "https://jx.test/2?url=", 1, flags = listOf("mgtv")),
            MacCms.ParseEndpoint("w1", "https://jx.test/w?url=", 0),
        )
        val parallel = MacCms.expandMetaParses(
            listOf(MacCms.ParseEndpoint("并发", "Parallel", 2)), all, "qq",
        )
        assertEquals(listOf("j1"), parallel.map { it.name })
        val demo = MacCms.expandMetaParses(
            listOf(MacCms.ParseEndpoint("聚合", "Demo", 3)), all, "mgtv",
        )
        assertEquals(listOf("j1", "j2"), demo.map { it.name })
        val web = MacCms.expandMetaParses(
            listOf(MacCms.ParseEndpoint("网页", "Web", 3)), all, "qq",
        )
        assertEquals(listOf("w1"), web.map { it.name })
        val superParse = MacCms.expandMetaParses(
            listOf(MacCms.ParseEndpoint("超级", "", 4)), all, "qq",
        )
        assertEquals(listOf("j1", "w1"), superParse.map { it.name })
        // v1.0.88 matchesFlag：点名不排除无 flag 通用接口。
        val superMgtv = MacCms.expandMetaParses(
            listOf(MacCms.ParseEndpoint("超级", "", 4)), all, "mgtv",
        )
        assertEquals(listOf("j1", "j2", "w1"), superMgtv.map { it.name })
        // 真地址 type 2 不展开，保留串联语义。
        val chained = MacCms.expandMetaParses(
            listOf(MacCms.ParseEndpoint("串联", "https://jx.test/x?url=", 2)), all, "qq",
        )
        assertEquals(listOf("串联"), chained.map { it.name })
    }

    @Test
    fun selectParses_playUrlEncodedAppend() {
        val selected = MacCms.selectParsesForPlayUrl("https://jx.test/play?url=", emptyList())!![0]
        assertEquals(0, selected.type)
        // v1.0.101：站级 playUrl 前缀原样拼接（appendRaw 接通）。
        assertTrue(selected.appendRaw)
        assertTrue(
            MacCms.parseRequestUrl(selected.url, "https://v.test/watch/1", selected.appendRaw)
                .contains("https://v.test/watch/1"),
        )
        // 配置接口仍编码拼接，不改旧行为。
        assertTrue(
            MacCms.parseRequestUrl("https://jx.test/api?url=", "https://v.test/watch/1")
                .contains("https%3A%2F%2F"),
        )
    }

    @Test
    fun parseParsesJson_headerClickPersistShape() {
        val list = parseParsesJson(
            """[{"name":"a","url":"https://jx.test/api?url=","type":0,"flags":["mgtv"],"header":{"Referer":"https://r.test/"},"click":".play"}]""",
        )
        assertEquals(1, list.size)
        assertEquals("https://r.test/", list[0].header["Referer"])
        assertEquals(".play", list[0].click)
        assertEquals(listOf("mgtv"), list[0].flags)
        // TVBox ext 形态也能读。
        val extList = parseParsesJson(
            """[{"name":"b","url":"https://jx.test/api?url=","type":1,"ext":{"flag":["qq"],"header":{"User-Agent":"UA"},"click":".x"}}]""",
        )
        assertEquals(listOf("qq"), extList[0].flags)
        assertEquals("UA", extList[0].header["User-Agent"])
        assertEquals(".x", extList[0].click)
    }

    @Test
    fun boxConfig_topFlagsAndParseHeaderClick() {
        val cfg = BoxConfigParser.parse(
            """{"flags":["mgtv","qq"],"parses":[{"name":"a","url":"https://jx.test/api?url=","type":1,"header":{"User-Agent":"UA"},"click":".play","ext":{"flag":["mgtv"]}}],"sites":[]}""",
        )
        assertEquals(listOf("mgtv", "qq"), cfg.flags)
        assertEquals(1, cfg.parses.size)
        assertEquals("UA", cfg.parses[0].header["User-Agent"])
        assertEquals(".play", cfg.parses[0].click)
    }

    @Test
    fun backup_vipFlagsRoundTripAndOldBackup() {
        val data = Backup.BackupData(
            sourcesJson = "[]", parsesJson = "[]", favorites = emptyList(),
            historyJson = "{}", displaySourceApi = "", vipFlags = listOf("mgtv", "qq"),
        )
        val text = Backup.build(data)!!
        assertEquals(listOf("mgtv", "qq"), Backup.parse(text)!!.vipFlags)
        val old = """{"version":1,"app":"com.ayu.video","sources":[],"parses":[],"favs":[],"history":{},"display":""}"""
        assertEquals(emptyList<String>(), Backup.parse(old)!!.vipFlags)
        val bad = """{"version":1,"app":"com.ayu.video","sources":[],"parses":[],"favs":[],"history":{},"display":"","vip_flags":[1]}"""
        assertEquals(null, Backup.parse(bad))
    }

    @Test
    fun shouldWrapHls_uaOnlyNoWrap() {
        assertFalse(
            MacCms.shouldWrapHls(
                MacCms.ResolvedPlay(
                    "https://cdn.test/a.m3u8", "",
                    headers = mapOf("User-Agent" to "Mozilla/5.0"),
                ),
            ),
        )
        assertTrue(
            MacCms.shouldWrapHls(
                MacCms.ResolvedPlay(
                    "https://cdn.test/a.m3u8", "",
                    headers = mapOf("Referer" to "https://site.test/"),
                ),
            ),
        )
        assertTrue(
            MacCms.shouldWrapHls(
                MacCms.ResolvedPlay(
                    "https://cdn.test/a.m3u8", "",
                    headers = mapOf("cookie" to "x=1"),
                ),
            ),
        )
        assertFalse(
            MacCms.shouldWrapHls(
                MacCms.ResolvedPlay(
                    "https://cdn.test/a.mp4", "",
                    headers = mapOf("Referer" to "https://site.test/"),
                ),
            ),
        )
    }

    @Test
    fun episodeForLine_yearQualityNotEpisode_clamp() {
        assertEquals(2, MacCms.extractEpisodeNumber("2024 第2集 1080p"))
        assertEquals(null, MacCms.extractEpisodeNumber("2024 1080p"))
        val line = MacCms.MacLine(
            "4k",
            listOf(
                MacCms.Ep("2024 第1集 1080p", "https://cdn.test/e1.m3u8"),
                MacCms.Ep("2024 第2集 1080p", "https://cdn.test/e2.m3u8"),
            ),
        )
        assertEquals(
            "https://cdn.test/e2.m3u8",
            MacCms.episodeForLine(line, 1, "第2集")?.url,
        )
        // 无匹配且下标越界：夹回最后一集，不返回 null 判死整线。
        assertEquals(
            "https://cdn.test/e2.m3u8",
            MacCms.episodeForLine(line, 99, "不存在的集名")?.url,
        )
        assertEquals(
            "https://cdn.test/e1.m3u8",
            MacCms.episodeForLine(line, 0, "")?.url,
        )
    }

    @Test
    fun clickPlan_selectorVsScript() {
        val (selectors, script) = WebViewSniffer.clickPlan(".my-play-btn")
        assertEquals(".my-play-btn", selectors.first())
        assertEquals("", script)
        val (selectors2, script2) = WebViewSniffer.clickPlan(
            "document.querySelector('.play').click();",
        )
        assertEquals(WebViewSniffer.DEFAULT_CLICK_SELECTORS, selectors2)
        assertTrue(script2.contains("document"))
        // :nth-child(2) 带括号仍是选择器，不是脚本。
        val (selectorsNth, scriptNth) = WebViewSniffer.clickPlan(".play:nth-child(2)")
        assertEquals(".play:nth-child(2)", selectorsNth.first())
        assertEquals("", scriptNth)
        val (selectors3, script3) = WebViewSniffer.clickPlan("")
        assertEquals(WebViewSniffer.DEFAULT_CLICK_SELECTORS, selectors3)
        assertEquals("", script3)
    }

    @Test
    fun resolveCacheKey_contextSeparatesModes() {
        val direct = MacCms.resolveCacheKey("https://v.test/1", emptyMap(), "DIRECT||line|")
        val sniff = MacCms.resolveCacheKey("https://v.test/1", emptyMap(), "SNIFF||line|")
        assertTrue(direct != sniff)
        assertEquals(
            "https://v.test/1",
            MacCms.resolveCacheKey("https://v.test/1", emptyMap(), ""),
        )
    }
}
