package com.ayu.video

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.43 存储层审计修复（W1）：
 * - P0-4：HistoryEntry.watchedAtMs 编解码；
 * - P0-5：id 稳定化（stableHash16）+ 存量迁移（旧 mac 迁新 key，
 *   旧 web/live/parse key 原样保留、标记不可播）+ 源名冲突导入被拒；
 * - P0-6：lastWatchedId 从 history 派生；
 * - P1-4：tempVideos LRU 上限 200；
 * - P1-5：收藏快照 FavMeta 编解码；
 * - P2-6：normalizePicUrl 相对路径拼接；
 * - P2-7：lastLiveChannel 结构化 JSON（兼容旧 ‖ 格式）。
 *
 * 纯函数直接测；Repo.addSource / setTempVideo 只走不碰 prefs 的路径
 *（冲突拒绝、tempVideos 内存操作），setUp/tearDown 清掉共享状态。
 */
class Audit43StoreTest {

    private val srcA = VideoSource("影子资源", "https://example.com/api-a.json", "maccms", emptyList())
    private val srcB = VideoSource("暴风资源", "https://example.com/api-b.json", "maccms", emptyList())

    private fun entry(id: String, watchedAtMs: Long = 0L, title: String = "", pic: String = "") =
        HistoryEntry(id, posMs = 1000L, durMs = 2000L, ep = 1, title = title, pic = pic, watchedAtMs = watchedAtMs)

    private fun video(id: String) = Video(
        id, "片名$id", "电影", "电影", 2026, "大陆", "", 0f, "", "", 1, "", 0, 0L, 0L,
    )

    @Before
    fun setUp() {
        Repo.sources.clear()
        Repo.tempVideos.clear()
    }

    @After
    fun tearDown() {
        Repo.sources.clear()
        Repo.tempVideos.clear()
    }

    // ---------- P0-5：stableHash16 ----------

    @Test
    fun stableHash16_knownVector() {
        // SHA-256("test") = 9f86d081884c7d659a2feaa0c55ad015…，取前 16 字符
        assertEquals("9f86d081884c7d65", stableHash16("test"))
    }

    @Test
    fun stableHash16_deterministic16Hex() {
        val h1 = stableHash16("https://example.com/api.json")
        val h2 = stableHash16("https://example.com/api.json")
        assertEquals(h1, h2)
        assertEquals(16, h1.length)
        assertTrue(h1.all { it in '0'..'9' || it in 'a'..'f' })
        assertNotEquals(h1, stableHash16("https://example.com/other.json"))
    }

    @Test
    fun stableIdForms_doNotContainSourceNameOrIndex() {
        val mac = stableMacVideoId(srcA.api, "123")
        assertEquals("mac:${stableHash16(srcA.api)}:123", mac)
        assertFalse(mac.contains("影子资源"))
        assertEquals("web:${stableHash16("https://example.com/v/1.html")}", stableWebVideoId("https://example.com/v/1.html"))
        assertEquals("live:${stableHash16("https://example.com/cctv1.m3u8")}", stableLiveVideoId("https://example.com/cctv1.m3u8"))
        assertEquals("parse-${stableHash16("https://example.com/play?id=1")}", stableParseVideoId("https://example.com/play?id=1"))
    }

    // ---------- P0-4：历史 JSON 编解码含 watchedAtMs ----------

    @Test
    fun historyJson_roundTripKeepsWatchedAtMs() {
        val e = HistoryEntry("mac:abc:1", 567_000L, 3_027_000L, 3, "存档标题", "https://cdn/pic.jpg", 1_766_000_000_000L)
        val back = historyEntryFromJson("mac:abc:1", historyEntryToJson(e))
        assertEquals(e, back)
    }

    @Test
    fun historyJson_oldEntryWithoutWatchedAtMs_defaultsZero() {
        val back = historyEntryFromJson(
            "mac:x:1",
            JSONObject().put("pos", 1000L).put("dur", 2000L).put("ep", 2),
        )
        assertEquals(HistoryEntry("mac:x:1", 1000L, 2000L, 2, "", "", 0L), back)
    }

    // ---------- P0-5：存量迁移 ----------

    @Test
    fun migrateMacKey_toNewKey() {
        val sources = listOf(srcA, srcB)
        assertEquals(stableMacVideoId(srcA.api, "123"), migrateVideoId("mac:影子资源:123", sources))
        // vodId 里含冒号，只切第一段
        assertEquals(stableMacVideoId(srcA.api, "a:b:c"), migrateVideoId("mac:影子资源:a:b:c", sources))
    }

    @Test
    fun migrateMacKey_sourceMissing_keptAsIs() {
        assertEquals("mac:已删的源:123", migrateVideoId("mac:已删的源:123", listOf(srcA)))
    }

    @Test
    fun migrateMacKey_newForm_unchanged() {
        val nid = stableMacVideoId(srcA.api, "123")
        assertEquals(nid, migrateVideoId(nid, listOf(srcA)))
    }

    @Test
    fun migrateHistoryIds_macMigrated_webKeptAsIs() {
        val oldMac = "mac:影子资源:123"
        val oldWeb = "web:某站:3:12345678"
        val history = mapOf(
            oldMac to entry(oldMac, watchedAtMs = 1000L, title = "老片"),
            oldWeb to entry(oldWeb, watchedAtMs = 2000L, title = "网页片"),
        )
        val migrated = migrateHistoryIds(history, listOf(srcA))
        assertEquals(2, migrated.size)
        assertTrue(migrated.containsKey(stableMacVideoId(srcA.api, "123")))
        assertEquals("老片", migrated[stableMacVideoId(srcA.api, "123")]?.title)
        // 旧 web key 无法从 key 还原链接，原样保留（标题/海报存档照常显示）
        assertTrue(migrated.containsKey(oldWeb))
        assertEquals("网页片", migrated[oldWeb]?.title)
        assertFalse(migrated.containsKey(oldMac))
    }

    @Test
    fun migrateHistoryIds_collisionKeepsNewerWatchedAt() {
        // 两条旧 key 撞到同一个新 key 时，留 watchedAtMs 更大的那条
        val newKey = stableMacVideoId(srcA.api, "123")
        val history = mapOf(
            "mac:影子资源:123" to entry("mac:影子资源:123", watchedAtMs = 1000L, title = "旧位置"),
            newKey to entry(newKey, watchedAtMs = 3000L, title = "新位置"),
        )
        val migrated = migrateHistoryIds(history, listOf(srcA))
        assertEquals(1, migrated.size)
        assertEquals("新位置", migrated[newKey]?.title)
        assertEquals(3000L, migrated[newKey]?.watchedAtMs)
    }

    @Test
    fun migrateFavIds_macMigrated_webKept() {
        val favs = listOf("mac:影子资源:123", "web:某站:0:-98765", "v01")
        assertEquals(
            listOf(stableMacVideoId(srcA.api, "123"), "web:某站:0:-98765", "v01"),
            migrateFavIds(favs, listOf(srcA)),
        )
    }

    @Test
    fun isLegacyUnplayableId_oldWebLiveParse_unplayable_newPlayable() {
        assertTrue(isLegacyUnplayableId("web:某站:3:12345678"))
        assertTrue(isLegacyUnplayableId("live:12345678"))
        assertTrue(isLegacyUnplayableId("live:-987654321"))
        assertTrue(isLegacyUnplayableId("parse-12345678"))
        assertFalse(isLegacyUnplayableId(stableWebVideoId("https://example.com/v/1.html")))
        assertFalse(isLegacyUnplayableId(stableLiveVideoId("https://example.com/cctv1.m3u8")))
        assertFalse(isLegacyUnplayableId(stableParseVideoId("https://example.com/play?id=1")))
        // 演示片与新 mac id 不受影响
        assertFalse(isLegacyUnplayableId("v01"))
        assertFalse(isLegacyUnplayableId(stableMacVideoId(srcA.api, "123")))
    }

    @Test
    fun findMacSourceForId_oldNameAndNewHash() {
        val sources = listOf(srcA, srcB)
        assertEquals(srcA to "123", findMacSourceForId("mac:影子资源:123", sources))
        assertEquals(srcB to "a:b", findMacSourceForId(stableMacVideoId(srcB.api, "a:b"), sources))
        assertNull(findMacSourceForId("mac:不存在:123", sources))
        assertNull(findMacSourceForId("web:abc", sources))
    }

    // ---------- v1.0.89 去重：重名不同址保留，同址跳过 ----------

    @Test
    fun addSource_nameConflict_kept() {
        Repo.sources.add(srcA)
        val err = Repo.addSource(VideoSource("影子资源", "https://example.com/api-other.json", "maccms", emptyList()))
        assertNull("重名但地址不同应保留加入", err)
        assertEquals(2, Repo.sources.size)
    }

    @Test
    fun addSource_sameApi_rejected() {
        Repo.sources.add(srcA)
        val err = Repo.addSource(VideoSource("另一个名字", srcA.api, "maccms", emptyList()))
        assertNotNull("同 api 的源必须被拒", err)
        assertEquals(1, Repo.sources.size)
    }

    // ---------- P0-6：lastWatchedId 派生 ----------

    @Test
    fun deriveLastWatchedId_rewatchOldFilm_updatesDerivedValue() {
        // 先看 A（旧），再看 B（新）→ 派生 B；重看 A → 派生值变回 A
        val first = mapOf(
            "mac:a:1" to entry("mac:a:1", watchedAtMs = 1000L),
            "mac:a:2" to entry("mac:a:2", watchedAtMs = 2000L),
        )
        assertEquals("mac:a:2", deriveLastWatchedId(first))
        val rewatched = first + ("mac:a:1" to entry("mac:a:1", watchedAtMs = 3000L))
        assertEquals("mac:a:1", deriveLastWatchedId(rewatched))
    }

    @Test
    fun deriveLastWatchedId_emptyOrAllZero_returnsEmpty() {
        assertEquals("", deriveLastWatchedId(emptyMap()))
        assertEquals(
            "",
            deriveLastWatchedId(mapOf("mac:a:1" to entry("mac:a:1", watchedAtMs = 0L))),
        )
    }

    // ---------- P1-4：tempVideos LRU ----------

    @Test
    fun setTempVideo_lru200_evictsOldest() {
        for (i in 0 until Repo.TEMP_VIDEOS_MAX_SIZE + 1) {
            Repo.setTempVideo(video("t$i"))
        }
        assertEquals(Repo.TEMP_VIDEOS_MAX_SIZE, Repo.tempVideos.size)
        assertNull("最旧的 t0 应被淘汰", Repo.tempVideos["t0"])
        assertNotNull(Repo.tempVideos["t1"])
        assertNotNull(Repo.tempVideos["t200"])
        // 更新已存在的 key 不增长
        Repo.setTempVideo(video("t1"))
        assertEquals(Repo.TEMP_VIDEOS_MAX_SIZE, Repo.tempVideos.size)
        assertNotNull(Repo.tempVideos["t1"])
    }

    // ---------- P1-5：收藏快照编解码 ----------

    @Test
    fun favMetaJson_roundTrip() {
        val meta = mapOf(
            "mac:a:1" to FavMeta("片名一", "https://cdn/1.jpg"),
            "web:abc" to FavMeta("网页片", ""),
        )
        val back = favMetaFromJson(favMetaToJson(meta))
        assertEquals(meta, back)
    }

    @Test
    fun favMetaJson_badInput_returnsEmpty() {
        assertTrue(favMetaFromJson("不是 json").isEmpty())
        assertTrue(favMetaFromJson("").isEmpty())
    }

    // ---------- P2-6：相对海报地址拼接 ----------

    @Test
    fun normalizePicUrl_relativeWithoutSlash_joinsBaseDir() {
        assertEquals(
            "https://example.com/a/images/x.jpg",
            normalizePicUrl("images/x.jpg", "https://example.com/a/b.html"),
        )
        assertEquals(
            "https://example.com/x.jpg",
            normalizePicUrl("x.jpg", "https://example.com/"),
        )
        // 拼不出（base 为空）才返回 ""
        assertEquals("", normalizePicUrl("images/x.jpg", ""))
        assertEquals("", normalizePicUrl("images/x.jpg", "not a url"))
    }

    // ---------- P2-7：lastLiveChannel 新旧格式 ----------

    @Test
    fun lastLiveChannel_newJson_roundTrip() {
        val ch = LivePlaylist.LiveChannel("CCTV1", "https://example.com/cctv1.m3u8", "央视")
        val parsed = parseLastLiveChannel(lastLiveChannelToJson(ch))
        assertEquals(ch.name, parsed?.name)
        assertEquals(ch.url, parsed?.url)
        assertEquals(ch.group, parsed?.group)
    }

    @Test
    fun lastLiveChannel_newJson_nameWithSeparator_survives() {
        // 名中含 ‖ 时旧格式会错位，JSON 不错位
        val ch = LivePlaylist.LiveChannel("台‖名", "https://example.com/x.m3u8", "组‖名")
        val parsed = parseLastLiveChannel(lastLiveChannelToJson(ch))
        assertEquals("台‖名", parsed?.name)
        assertEquals("组‖名", parsed?.group)
        assertEquals("https://example.com/x.m3u8", parsed?.url)
    }

    @Test
    fun lastLiveChannel_oldFormat_read() {
        val parsed = parseLastLiveChannel("央视‖CCTV1‖https://example.com/cctv1.m3u8")
        assertEquals("CCTV1", parsed?.name)
        assertEquals("https://example.com/cctv1.m3u8", parsed?.url)
        assertEquals("央视", parsed?.group)
        assertNull(parseLastLiveChannel("只有一段"))
        assertNull(parseLastLiveChannel(""))
    }

    @Test
    fun lastLiveChannelSurvives_checksGroupMembership() {
        val groups = listOf(
            BoxLiveGroup(
                "央视", "",
                listOf(BoxLiveChannel("CCTV1", "", "", "", listOf("https://example.com/cctv1.m3u8"), listOf("源1"))),
            ),
        )
        val alive = LivePlaylist.LiveChannel("CCTV1", "https://example.com/cctv1.m3u8", "央视")
        val dead = LivePlaylist.LiveChannel("已删台", "https://example.com/gone.m3u8", "央视")
        assertTrue(lastLiveChannelSurvives(alive, groups))
        assertFalse(lastLiveChannelSurvives(dead, groups))
        assertFalse(lastLiveChannelSurvives(alive, emptyList()))
        assertTrue(lastLiveChannelSurvives(null, emptyList()))
    }

    // ---------- P2-22（总负责人收尾）：JS 满页翻页接线 ----------

    @Test
    fun hasMoreBrowsePages_spiderFullPageCountsAsMore() {
        Repo.remoteVideos.clear()
        Repo.remoteVideos.add(video("mac:api:1"))
        Repo.remotePage.intValue = 1
        Repo.remotePageCount.intValue = 1
        try {
            Repo.lastSpiderPageFull.value = true
            assertTrue(Repo.hasMoreBrowsePages())
            Repo.lastSpiderPageFull.value = false
            assertFalse(Repo.hasMoreBrowsePages())
            Repo.remotePageCount.intValue = 2
            assertTrue(Repo.hasMoreBrowsePages())
        } finally {
            Repo.remoteVideos.clear()
            Repo.remotePage.intValue = 1
            Repo.remotePageCount.intValue = 1
            Repo.lastSpiderPageFull.value = false
        }
    }

    @Test
    fun parseList_pageFullRoundTrip() {
        val full = SpiderJson.parseList(
            """{"list":[],"page":1,"pagecount":1,"pagefull":true}""", "k",
        )
        assertTrue(full.pageFull)
        val notFull = SpiderJson.parseList(
            """{"list":[],"page":1,"pagecount":1,"pagefull":false}""", "k",
        )
        assertFalse(notFull.pageFull)
        val absent = SpiderJson.parseList("""{"list":[],"page":1,"pagecount":1}""", "k")
        assertFalse(absent.pageFull)
    }
}
