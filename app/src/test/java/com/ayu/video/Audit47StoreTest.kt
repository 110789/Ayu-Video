package com.ayu.video

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.47 存储层审计修复（H1：Store 数据层）：
 * - P0-1：loadSources/loadParses 逐条容错（parseSourcesJson/parseParsesJson）；
 * - P0-2：loadHistoryMap 逐条容错（parseHistoryJson，坏条目跳过 + 回调上报）；
 * - P1-7：备份 fav_meta 往返 + 校验（Backup.build/parse）；
 * - P1-9：浏览自动换源不切已停用源（browseFallbackCandidates）；
 * - P1-14：验活剔除数累加进导入报告（accumulateLiveSkipped）；
 * - P2-7：配置重导入冲突分档（classifySourceImportConflicts）；
 * - P2-8：saveHistory 夹紧 posMs + v01 守卫只拦 stub 路径；
 * - P2-12：启动浏览缓存逐条容错（parseBrowseCacheJson）；
 * - P1-5：drpy 脚本名规范化（normalizeDrpyScriptName，与
 *   JsSpider.scriptFileNameFor 的 drpy:// 分支同款公式）。
 *
 * 纯函数直接测；Repo.saveHistory / flushHistory / accumulateLiveSkipped
 * 只走不碰 prefs 的路径（JVM 单测不走 init，prefs 未初始化时写盘跳过；
 * flushHistory 的 prefs 同步 commit 断言需真机/插桩验证，见
 * flushHistory_doesNotCrashWithoutPrefs）。
 */
class Audit47StoreTest {

    private val srcA = VideoSource("影子资源", "https://example.com/api-a.json", "maccms", emptyList())
    private val srcB = VideoSource("暴风资源", "https://example.com/api-b.json", "maccms", emptyList())

    @Before
    fun setUp() {
        Repo.history.clear()
        Repo.lastImportReport.value = null
    }

    @After
    fun tearDown() {
        Repo.history.clear()
        Repo.lastImportReport.value = null
        Repo.lastWatchedId.value = ""
    }

    // ---------- P0-1：parseSourcesJson 逐条容错 ----------

    @Test
    fun parseSourcesJson_badElementSkippedOthersKept() {
        val raw = """
            ["oops",
             {"name":"影子","api":"https://a.example.com/api","type":"maccms","cats":["电影"]},
             {"name":"暴风","api":"https://b.example.com/api","type":"json","cats":[]},
             42]
        """.trimIndent()
        val list = parseSourcesJson(raw)
        assertEquals(listOf("影子", "暴风"), list.map { it.name })
        assertEquals(listOf("https://a.example.com/api", "https://b.example.com/api"), list.map { it.api })
    }

    @Test
    fun parseSourcesJson_nullCatSkippedBadCatsDoNotPoisonTable() {
        val raw = """
            [{"name":"影子","api":"https://a.example.com/api","type":"maccms","cats":["电影",null]},
             {"name":"暴风","api":"https://b.example.com/api","type":"maccms","cats":[]}]
        """.trimIndent()
        val list = parseSourcesJson(raw)
        assertEquals(2, list.size)
        assertEquals(listOf("电影"), list[0].cats)
    }

    @Test
    fun parseSourcesJson_topLevelInvalidReturnsEmpty() {
        assertEquals(emptyList<VideoSource>(), parseSourcesJson("{not json"))
        assertEquals(emptyList<VideoSource>(), parseSourcesJson(""))
    }

    @Test
    fun parseSourcesJson_demoPlaceholderStillFiltered() {
        val raw = """[{"name":"占位","api":"https://demo.example.com/api","type":"maccms","cats":[]}]"""
        assertEquals(emptyList<VideoSource>(), parseSourcesJson(raw))
    }

    // ---------- P0-1：parseParsesJson 逐条容错 ----------

    @Test
    fun parseParsesJson_badElementAndEmptyUrlSkipped() {
        val raw = """
            ["oops",
             {"name":"解析1","url":"https://p1.example.com/?url="},
             {"name":"空地址","url":""},
             {"name":"解析2","url":"https://p2.example.com/?url=","type":2}]
        """.trimIndent()
        val list = parseParsesJson(raw)
        assertEquals(listOf("解析1", "解析2"), list.map { it.name })
        assertEquals(2, list[1].type)
    }

    @Test
    fun parseParsesJson_topLevelInvalidReturnsEmpty() {
        assertEquals(emptyList<MacCms.ParseEndpoint>(), parseParsesJson("[{"))
    }

    // ---------- P0-2：parseHistoryJson 逐条容错 ----------

    @Test
    fun parseHistoryJson_badValueSkippedGoodEntriesKept() {
        val raw = """
            {"mac:aaa:1":{"pos":100,"dur":200,"ep":1},
             "bad":"oops",
             "mac:bbb:2":{"pos":300,"dur":400,"ep":2}}
        """.trimIndent()
        val skipped = mutableListOf<String>()
        val map = parseHistoryJson(raw) { skipped.add(it) }
        assertEquals(listOf("bad"), skipped)
        assertEquals(setOf("mac:aaa:1", "mac:bbb:2"), map.keys)
        assertEquals(100L, map.getValue("mac:aaa:1").posMs)
        assertEquals(300L, map.getValue("mac:bbb:2").posMs)
    }

    @Test
    fun parseHistoryJson_topLevelInvalidReturnsEmpty() {
        assertEquals(emptyMap<String, HistoryEntry>(), parseHistoryJson("{bad"))
    }

    // ---------- P2-12：parseBrowseCacheJson 逐条容错 ----------

    @Test
    fun parseBrowseCacheJson_badElementSkippedOthersKept() {
        val raw = """
            [{"id":"v1","title":"片1"},
             "oops",
             {"id":"v2","title":"片2","episodes":24}]
        """.trimIndent()
        val list = parseBrowseCacheJson(raw)
        assertEquals(listOf("v1", "v2"), list.map { it.id })
        assertEquals(24, list[1].episodes)
    }

    // ---------- P1-9：browseFallbackCandidates 不含已停用源 ----------

    @Test
    fun browseFallbackCandidates_excludesDisabledSources() {
        val disabled = srcB.copy(enabled = false)
        val jsonOk = VideoSource("JSON站", "https://c.example.com/api", "json", emptyList())
        val spider = VideoSource("蜘蛛站", "drpy://player", "爬虫", emptyList())
        val candidates = browseFallbackCandidates(srcA, listOf(srcA, disabled, jsonOk, spider))
        assertEquals(listOf(srcA, jsonOk), candidates)
    }

    // ---------- P2-4：probeChannelKey 按地址 + 请求头摘要分组 ----------

    @Test
    fun probeChannelKey_groupsByUrlAndHeaders() {
        val url = "https://live.example.com/ch1.m3u8"
        val h1 = mapOf("Referer" to "https://a.example.com/", "User-Agent" to "Ayu")
        val h1Reordered = mapOf("User-Agent" to "Ayu", "Referer" to "https://a.example.com/")
        val h2 = mapOf("Referer" to "https://b.example.com/")
        // 同地址同头（顺序不同）是同一验活对象；头不同就是另一个对象。
        assertEquals(Repo.probeChannelKey(url, h1), Repo.probeChannelKey(url, h1Reordered))
        assertTrue(Repo.probeChannelKey(url, h1) != Repo.probeChannelKey(url, h2))
        assertTrue(Repo.probeChannelKey(url, h1) != Repo.probeChannelKey(url, emptyMap()))
        assertTrue(Repo.probeChannelKey(url, h1) != Repo.probeChannelKey("https://live.example.com/ch2.m3u8", h1))
    }

    // ---------- P1-5：normalizeDrpyScriptName ----------

    @Test
    fun normalizeDrpyScriptName_takesLastSegmentThenFilters() {
        assertEquals("player.js", normalizeDrpyScriptName("folder/player.js"))
        assertEquals("c-name_1.js", normalizeDrpyScriptName("a/b/c-name_1.js"))
        assertEquals("weirdname.js", normalizeDrpyScriptName("weird name!.js"))
        assertEquals("player.js", normalizeDrpyScriptName("player.js"))
        assertEquals("", normalizeDrpyScriptName(""))
    }

    @Test
    fun normalizeDrpyScriptName_matchesJsSpiderReadSide() {
        // 写侧 saveDrpyScript("folder/player.js") 落盘 player.js；
        // 读侧 JsSpider.scriptFileNameFor("drpy://player") 必须算出同一文件名。
        val written = normalizeDrpyScriptName("folder/player.js")
        assertEquals(written, JsSpider.scriptFileNameFor("drpy://player"))
        assertEquals("player.js", JsSpider.scriptFileNameFor("drpy://folder/player"))
    }

    // ---------- P2-7：classifySourceImportConflicts ----------

    @Test
    fun classifySourceImportConflicts_twoTiers() {
        val sameApi = VideoSource("影子资源", "https://example.com/api-a.json", "maccms", emptyList())
        val sameName = VideoSource("影子资源", "https://other.example.com/api", "maccms", emptyList())
        val fresh = VideoSource("新站", "https://new.example.com/api", "maccms", emptyList())
        // v1.0.89：同址跳过；重名不同址已加入（addedApis 含它）并提示保留。
        val (alreadyExists, nameKept) = classifySourceImportConflicts(
            listOf(sameApi, sameName, fresh), setOf(sameName.api, fresh.api), listOf(srcA, sameName, fresh),
        )
        assertEquals(listOf("视频源「影子资源」已存在，未重复导入"), alreadyExists)
        assertEquals(listOf("视频源「影子资源」与已有源重名但地址不同，已保留"), nameKept)
    }

    @Test
    fun classifySourceImportConflicts_addedApisExcludedFromBothTiers() {
        val (alreadyExists, nameConflicts) = classifySourceImportConflicts(
            listOf(srcA), setOf(srcA.api), listOf(srcA),
        )
        assertTrue(alreadyExists.isEmpty())
        assertTrue(nameConflicts.isEmpty())
    }

    // ---------- P1-7：备份 fav_meta 往返 + 校验 ----------

    @Test
    fun backupFavMeta_roundTrips() {
        val data = Backup.BackupData(
            sourcesJson = "[]",
            parsesJson = "[]",
            favorites = listOf("mac:影子:1"),
            historyJson = "{}",
            displaySourceApi = "",
            favMetaJson = """{"mac:影子:1":{"title":"片名","pic":"https://pic.example.com/1.jpg"}}""",
        )
        val parsed = Backup.parse(Backup.build(data) ?: error("build 不应失败"))
        assertNotNull(parsed)
        val meta = JSONObject(parsed!!.favMetaJson).getJSONObject("mac:影子:1")
        assertEquals("片名", meta.getString("title"))
        assertEquals("https://pic.example.com/1.jpg", meta.getString("pic"))
    }

    @Test
    fun backupFavMeta_missingDefaultsToEmpty() {
        val data = Backup.BackupData("[]", "[]", emptyList(), "{}", "")
        val parsed = Backup.parse(Backup.build(data) ?: error("build 不应失败"))
        assertNotNull(parsed)
        assertEquals("{}", parsed!!.favMetaJson)
    }

    @Test
    fun backupFavMeta_nonObjectValueRejected() {
        val text = """{"app":"com.ayu.video","sources":[],"parses":[],"favs":[],
            "history":{},"display":"","lives":{"lives":[]},
            "fav_meta":{"mac:影子:1":"not-an-object"}}"""
        assertNull(Backup.parse(text))
    }

    @Test
    fun backupFavMeta_nonObjectRejected() {
        val text = """{"app":"com.ayu.video","sources":[],"parses":[],"favs":[],
            "history":{},"display":"","lives":{"lives":[]},
            "fav_meta":"oops"}"""
        assertNull(Backup.parse(text))
    }

    // ---------- P1-14：accumulateLiveSkipped ----------

    @Test
    fun accumulateLiveSkipped_addsUpAndRefreshesReport() {
        Repo.lastImportReport.value = ImportReport(emptyList(), 0, 1, false)
        Repo.accumulateLiveSkipped(3)
        assertEquals(3, Repo.lastImportReport.value?.liveSkipped)
        Repo.accumulateLiveSkipped(2)
        assertEquals(5, Repo.lastImportReport.value?.liveSkipped)
        Repo.accumulateLiveSkipped(0)
        assertEquals(5, Repo.lastImportReport.value?.liveSkipped)
    }

    @Test
    fun accumulateLiveSkipped_noReportIsNoOp() {
        Repo.lastImportReport.value = null
        Repo.accumulateLiveSkipped(3) // 不抛异常、不建报告
        assertNull(Repo.lastImportReport.value)
    }

    // ---------- P2-8：saveHistory 夹紧 + v01 守卫只拦 stub 路径 ----------

    @Test
    fun saveHistory_clampsPosToDuration() {
        Repo.saveHistory("mac:test:1", 9000L, 4000L, 1, "片名", "")
        val e = Repo.history["mac:test:1"]
        assertNotNull(e)
        assertEquals(4000L, e!!.posMs)
        assertEquals(4000L, e.durMs)
    }

    @Test
    fun saveHistory_genuineDemoPlayIsKept() {
        // 演示片 v01 本身在 videos 列表里（videoByIdOrNull 能查到），
        // 用户主动看演示片是合法行为，v01 守卫不再丢弃。
        Repo.saveHistory("v01", 1000L, 5000L, 1, "星河长明", "")
        val e = Repo.history["v01"]
        assertNotNull(e)
        assertEquals(1000L, e!!.posMs)
        assertEquals("星河长明", e.title)
    }

    @Test
    fun flushHistory_doesNotCrashWithoutPrefs() {
        // JVM 单测不走 init、prefs 未初始化：flushHistory 只取消待写
        // 任务后直接返回（prefs 同步 commit 断言需真机/插桩验证）；
        // 内存里的最新断点不受影响。
        Repo.saveHistory("mac:test:1", 1000L, 5000L, 1, "片名", "")
        Repo.saveHistory("mac:test:1", 2000L, 5000L, 1, "片名", "")
        Repo.flushHistory()
        assertEquals(2000L, Repo.history.getValue("mac:test:1").posMs)
    }
}
