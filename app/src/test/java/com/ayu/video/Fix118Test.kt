package com.ayu.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.118：进度仍串深查——旧版串位污染的历史断点、startMs 佐证、
 * 空 vod_id 撞 key、预加载/交接身份。顺序场景：拖进度→退→播新片；
 * 拖→直接换片；同名不同源；换集切回。
 */
class Fix118Test {

    @After
    fun cleanup() {
        InlineHandover.clear()
    }

    private fun startFor(
        id: String,
        ep: Int,
        hist: HistoryEntry?,
        entryStartMs: Long,
        enginePosMs: Long? = null,
        lastId: String = "",
        lastEp: Int = -1,
    ): Long = decideIsolatedLoadStartMs(
        currentVideoId = id, currentEp = ep,
        lastLoadVideoId = lastId, lastLoadEp = lastEp,
        entryVideoId = id, entryEp = ep, entryStartMs = entryStartMs,
        ownHistoryStartMs = resumeStartMs(
            hist?.posMs ?: 0L, hist?.durMs ?: 0L, hist?.ep ?: -1, ep, true,
            hist?.identityVerified == true,
        ),
        enginePosMs = enginePosMs,
        handoverPosMs = InlineHandover.positionFor(id, ep),
    )

    @Test
    fun dragExitPlayNewMovie_pollutedLegacyHistoryDoesNotResume() {
        // 顺序：A 拖到 40 分钟退出（已核验存 A）；旧版曾把 A 的位置+
        // 时长写进 B 的历史（标题是 B，未核验）。播 B：起播必须 0，
        // 真实时长出来后核对不通过，不 seek（调用方清污染断点）。
        val histA = HistoryEntry("mac:s1:a", 2_400_000L, 3_600_000L, 1, "甲片", identityVerified = true)
        val histB = HistoryEntry("mac:s1:b", 2_400_000L, 3_600_000L, 1, "乙片", identityVerified = false)
        assertEquals(2_400_000L, startFor("mac:s1:a", 1, histA, 2_400_000L))
        // 入口按旧规则算出的 startMs=2400000 也必须被佐证规则丢弃。
        assertEquals(0L, startFor("mac:s1:b", 1, histB, 2_400_000L, enginePosMs = 2_400_000L))
        assertEquals(
            0L,
            legacyResumeSeekMs(histB.posMs, histB.durMs, 1, 1, true, 5_400_000L, true),
        )
    }

    @Test
    fun legitimateLegacyHistory_resumesAfterDurationCheck() {
        // 合法旧断点：时长与真实相符（差 2 秒），核对后照常续播。
        assertEquals(
            900_000L,
            legacyResumeSeekMs(900_000L, 3_602_000L, 2, 2, true, 3_600_000L, true),
        )
        // 标题对不上 / 换集 / 关记住进度都不续。
        assertEquals(0L, legacyResumeSeekMs(900_000L, 3_600_000L, 2, 2, true, 3_600_000L, false))
        assertEquals(0L, legacyResumeSeekMs(900_000L, 3_600_000L, 2, 3, true, 3_600_000L, true))
        assertEquals(0L, legacyResumeSeekMs(900_000L, 3_600_000L, 2, 2, false, 3_600_000L, true))
    }

    @Test
    fun dragThenDirectlySwitchMovie_staleStartAndEngineIgnored() {
        // A 拖到 40 分钟不退出直接换 B：B 无历史，残留 startMs 与
        // 引擎位置都不能成为 B 的起播点。
        InlineHandover.note("mac:s1:a", 1, 2_400_000L, 3_600_000L)
        assertEquals(
            0L,
            startFor("mac:s1:b", 1, null, 2_400_000L, enginePosMs = 2_400_000L, lastId = "mac:s1:a", lastEp = 1),
        )
        // 交接时长也认身份。
        assertEquals(0L, InlineHandover.durationFor("mac:s1:b", 1))
        assertEquals(3_600_000L, InlineHandover.durationFor("mac:s1:a", 1))
    }

    @Test
    fun sameTitleDifferentSource_historyIsolated() {
        // 同名片两个源：id 不同，断点互不影响。
        val histS1 = HistoryEntry("mac:s1:9", 1_200_000L, 3_600_000L, 1, "同名片", identityVerified = true)
        assertEquals(1_200_000L, startFor("mac:s1:9", 1, histS1, 1_200_000L))
        assertEquals(0L, startFor("mac:s2:9", 1, null, 1_200_000L, enginePosMs = 1_200_000L))
        assertEquals(0L, startFor("spider:site:9", 1, null, 1_200_000L))
    }

    @Test
    fun switchEpisodeAndBack_onlyOwnEpisodeResumes() {
        val hist = HistoryEntry("mac:s1:show", 1_800_000L, 3_600_000L, 5, "剧", identityVerified = true)
        // 第 5 集拖到 30 分钟换第 6 集：从 0。
        assertEquals(0L, startFor("mac:s1:show", 6, hist, 0L, enginePosMs = 1_800_000L, lastId = "mac:s1:show", lastEp = 5))
        // 切回第 5 集：续自己的 30 分钟。
        assertEquals(1_800_000L, startFor("mac:s1:show", 5, hist, 0L, enginePosMs = 60_000L, lastId = "mac:s1:show", lastEp = 6))
    }

    @Test
    fun historyJson_verifiedRoundTrip_legacyDefaultsFalse() {
        val e = HistoryEntry("mac:s1:a", 100L, 200L, 1, "甲", identityVerified = true)
        assertTrue(historyEntryFromJson("mac:s1:a", historyEntryToJson(e)).identityVerified)
        val legacy = org.json.JSONObject().put("pos", 100L).put("dur", 200L).put("ep", 1)
        assertFalse(historyEntryFromJson("mac:s1:a", legacy).identityVerified)
    }

    @Test
    fun macEmptyVodId_droppedNoSharedIdentity() {
        val out = MacCms.dedupeVodList(
            listOf(
                MacCms.VodItem("", "甲片", "", "", "", "", "", "", "", "", "", "", "", ""),
                MacCms.VodItem("", "乙片", "", "", "", "", "", "", "", "", "", "", "", ""),
                MacCms.VodItem("7", "丙片", "", "", "", "", "", "", "", "", "", "", "", ""),
            ),
        )
        assertEquals(listOf("7"), out.map { it.id })
    }

    @Test
    fun preloadKey_includesMovieIdentity() {
        assertFalse(preloadCacheKey("movie-a", "src", 2, 0) == preloadCacheKey("movie-b", "src", 2, 0))
        assertEquals(preloadCacheKey("movie-a", "src", 2, 0), preloadCacheKey("movie-a", "src", 2, 0))
    }

    @Test
    fun sourceGuards_wiring() {
        fun read(name: String) = listOf(
            File("app/src/main/java/com/ayu/video/$name"),
            File("src/main/java/com/ayu/video/$name"),
        ).first { it.exists() }.readText()
        val player = read("PlayerScreen.kt")
        assertTrue(player.contains("legacyResumeSeekMs("))
        assertTrue(player.contains("entryCorroborated"))
        assertTrue(player.contains("wasLoadedAs(engine, archiveVideoId, curEp)"))
        assertTrue(read("MainActivity.kt").contains("key(if (s.id.startsWith(\"live:\"))"))
        assertTrue(read("Store.kt").contains("invalidateHistoryResume"))
    }
}
