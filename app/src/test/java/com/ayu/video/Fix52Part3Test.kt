package com.ayu.video

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.52 直播·EPG·数据片区（part3 + part7 相关项）修复回归测试。
 * 纯 JVM，不发网络。覆盖任务书点名的三项必测：
 * ① part7 P1-01 历史上限 500 条与异步落盘（上限走 pruneHistoryToLimit
 *    纯函数 + saveHistory 写入即修剪；flushHistory 不再含 runBlocking，
 *    见 Store.kt 注释——JVM 单测里 prefs 未初始化时它直接返回）；
 * ② part3 P1-03 EPG 单列表多频道 JSON 按条目级 channel 分流；
 * ③ part3 P2-12 EPG 文本带 BOM 时 parseAuto 走 JSON 分支。
 * 另补：P1-04 任务带头、P2-10 去重键、P2-05 过期条目清理、P2-15
 * 变体補探进缓存、P2-11 顶层损坏回调。
 */
class Fix52Part3Test {

    // ---------- part7 P1-01：历史上限 ----------

    @Test
    fun pruneHistoryToLimit_keepsNewest500() {
        val entries = LinkedHashMap<String, HistoryEntry>()
        for (i in 0 until 505) {
            entries["v$i"] = HistoryEntry("v$i", 1000L, 2000L, 1, "片$i", "", i.toLong())
        }
        val pruned = pruneHistoryToLimit(entries)
        assertEquals(Repo.HISTORY_MAX_SIZE, pruned.size)
        assertFalse(pruned.containsKey("v0"))
        assertFalse(pruned.containsKey("v4"))
        assertTrue(pruned.containsKey("v5"))
        assertTrue(pruned.containsKey("v504"))
    }

    @Test
    fun pruneHistoryToLimit_underLimitReturnsSame() {
        val entries = mapOf("a" to HistoryEntry("a", 1L, 2L, 1, "A", "", 10L))
        assertEquals(entries, pruneHistoryToLimit(entries))
    }

    @Test
    fun saveHistory_trimsTo500OnWrite() {
        try {
            for (i in 0 until 505) {
                Repo.saveHistory("fix52-v$i", 1000L, 2000L, 1, "片$i", "")
            }
            assertEquals(Repo.HISTORY_MAX_SIZE, Repo.history.size)
            assertFalse(Repo.history.containsKey("fix52-v0"))
            assertTrue(Repo.history.containsKey("fix52-v504"))
        } finally {
            Repo.history.clear()
        }
    }

    // ---------- part3 P1-03：EPG 单列表多频道 ----------

    @Test
    fun parseJson_singleListMultiChannel_keepsPerItemChannel() {
        val json = """{"epg": [
            {"channel": "cctv1", "start": "01:00", "end": "02:00", "title": "午间新闻"},
            {"channel": "cctv2", "start": "01:00", "end": "02:00", "title": "晚间新闻"}
        ]}"""
        val (channels, programmes) = Epg.parseJson(json, "", null, LocalDate.of(2026, 12, 8))
        assertEquals(2, programmes.size)
        assertEquals("cctv1", programmes[0].channelId)
        assertEquals("午间新闻", programmes[0].title)
        assertEquals("cctv2", programmes[1].channelId)
        assertEquals("晚间新闻", programmes[1].title)
        assertEquals(setOf("cctv1", "cctv2"), channels.map { it.id }.toSet())
    }

    @Test
    fun parseJson_singleListNoItemChannel_fallsBackToUrlChannel() {
        // 51zmt 单频道形态：条目无 channel 字段，ch 取自 URL 的 ch=。
        val json = """{"channel_name": "CCTV-1综合", "date": "2026-12-08",
            "epg_data": [{"start": "01:16", "end": "02:00", "title": "新闻联播"}]}"""
        val (_, programmes) = Epg.parseJson(json, "CCTV1", null, LocalDate.of(2026, 12, 8))
        assertEquals(1, programmes.size)
        assertEquals("CCTV1", programmes[0].channelId)
        assertEquals("新闻联播", programmes[0].title)
    }

    // ---------- part3 P2-12：BOM ----------

    @Test
    fun parseAuto_bomJson_goesToJsonBranch() {
        val json = "\uFEFF{\"epg\": [" +
            "{\"channel\": \"cctv1\", \"start\": \"01:00\", \"end\": " +
            "\"02:00\", \"title\": \"午间新闻\"}]}"
        val (_, programmes) = Epg.parseAuto(json, "https://example.com/epg.json?ch=cctv1")
        assertEquals(1, programmes.size)
        assertEquals("cctv1", programmes[0].channelId)
        assertEquals("午间新闻", programmes[0].title)
    }

    @Test
    fun parseJson_bomJson_directCall() {
        val json = "\uFEFF{\"epg\": [" +
            "{\"channel\": \"cctv1\", \"start\": \"01:00\", \"end\": " +
            "\"02:00\", \"title\": \"午间新闻\"}]}"
        val (_, programmes) = Epg.parseJson(json, "", null, LocalDate.of(2026, 12, 8))
        assertEquals(1, programmes.size)
    }

    // ---------- part3 P1-04：播放列表任务带请求头 ----------

    @Test
    fun collectLiveJobs_playlistJobCarriesHeaders() {
        val headers = mapOf("Referer" to "https://example.com/", "User-Agent" to "TestUA")
        val groups = listOf(
            BoxLiveGroup(
                "组", "",
                listOf(
                    BoxLiveChannel(
                        "台", "cctv1", "", "",
                        listOf("https://example.com/list.m3u"), listOf("源1"), headers,
                    ),
                ),
            ),
        )
        val jobs = Repo.collectLiveJobs(groups)
        assertEquals(1, jobs.playlists.size)
        assertEquals(headers, jobs.playlists[0].headers)
    }

    @Test
    fun resolveFetchedPlaylist_streamBranchKeepsHeaders() {
        val headers = mapOf("Referer" to "https://example.com/")
        val job = Repo.LivePlaylistJob(
            "https://example.com/live.m3u8", "组", "台", "cctv1", headers,
        )
        val out = Repo.resolveFetchedPlaylist(job, "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:8.0,\nseg.ts\n")
        assertEquals(1, out.size)
        assertEquals(headers, out[0].headers)
        assertEquals("cctv1", out[0].tvgId)
    }

    // ---------- part3 P2-10：去重键含 tvgId / 请求头变体 ----------

    @Test
    fun collectLiveJobs_directKeepsTvgIdAndHeaderVariants() {
        val groups = listOf(
            BoxLiveGroup(
                "组", "",
                listOf(
                    BoxLiveChannel(
                        "台", "cctv1", "", "",
                        // 直链去重测直链任务：.m3u8 是列表地址（isPlaylistUrl），
                        // 会进 playlists 而不是 direct，须用 .flv 这类直链。
                        listOf("https://example.com/a.flv"), listOf("源1"),
                        mapOf("Referer" to "https://a.example/"),
                    ),
                    BoxLiveChannel(
                        "台", "cctv2", "", "",
                        listOf("https://example.com/a.flv"), listOf("源1"),
                        mapOf("Referer" to "https://b.example/"),
                    ),
                    BoxLiveChannel(
                        "台", "cctv1", "", "",
                        listOf("https://example.com/a.flv"), listOf("源1"),
                        mapOf("Referer" to "https://a.example/"),
                    ),
                ),
            ),
        )
        val jobs = Repo.collectLiveJobs(groups)
        // 前两条是不同变体（tvgId/头不同），都保留；第三条与第一条完全相同，去重。
        assertEquals(2, jobs.direct.size)
        assertEquals(setOf("cctv1", "cctv2"), jobs.direct.map { it.tvgId }.toSet())
    }

    // ---------- part3 P2-05：探针过期条目清理 ----------

    @Test
    fun liveProbeCache_expiredEntriesDroppedOnLoadAndSave() {
        val dir = Files.createTempDirectory("fix52-probe-cache").toFile()
        try {
            val now = System.currentTimeMillis()
            val expiredUrl = "http://fix52.test/expired-" + UUID.randomUUID()
            val freshUrl = "http://fix52.test/fresh-" + UUID.randomUUID()
            File(dir, "probe_cache_v2.json").writeText(
                "{\"" + expiredUrl + "\": {\"v\": \"UNKNOWN\", \"r\": \"探针超时\", \"t\": " + (now - 11 * 60 * 1000L) + "}," +
                    "\"" + freshUrl + "\": {\"v\": \"PLAYABLE\", \"r\": \"m3u8 流\", \"t\": " + now + "}}",
            )
            LiveProbeCache.init(dir)
            assertNull(LiveProbeCache.get(expiredUrl))
            assertNotNull(LiveProbeCache.get(freshUrl))
            LiveProbeCache.save()
            val saved = File(dir, "probe_cache_v2.json").readText()
            assertFalse(saved.contains(expiredUrl))
            assertTrue(saved.contains(freshUrl))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- part3 P2-15：变体補探结果进缓存 ----------

    @Test
    fun probeFilterChannels_variantResultEntersCache() = runBlocking {
        val dir = Files.createTempDirectory("fix52-probe-variant").toFile()
        try {
            LiveProbeCache.init(dir)
            val url = "https://fix52.test/variant-" + UUID.randomUUID() + ".m3u8"
            val altHeaders = mapOf("Referer" to "https://good.example/")
            val channels = listOf(
                LivePlaylist.LiveChannel("台", url, "组", "", emptyMap()),
                LivePlaylist.LiveChannel("台", url, "组", "", altHeaders),
            )
            val result = Repo.probeFilterChannels(channels, probe = { ch ->
                if (ch.headers == altHeaders) ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流")
                else ProbeResult(ProbeVerdict.UNPLAYABLE, "HTTP 403")
            })
            // 变体头能播，该头的频道保留；无头变体本身探出 UNPLAYABLE，
            // 按 v1.0.47 P2-4“该头的频道保留”只留能播的那一条——
            // 空头那条被剔除（kept 1 / removed 1），不是两条都留。
            assertEquals(1, result.kept.size)
            assertEquals(altHeaders, result.kept[0].headers)
            assertEquals(1, result.removed.size)
            assertTrue(result.removed[0].headers.isEmpty())
            // 变体结论进了缓存（键为 probeChannelKey），下次刷新不再重探。
            assertEquals(
                ProbeVerdict.PLAYABLE,
                LiveProbeCache.get(Repo.probeChannelKey(url, altHeaders))?.verdict,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- part3 P2-11：顶层损坏回调 ----------

    @Test
    fun liveGroupsFromJson_topLevelError_invokesCallback() {
        var called = false
        val out = liveGroupsFromJson("{bad json", onTopLevelError = { called = true })
        assertTrue(out.isEmpty())
        assertTrue(called)
    }

    @Test
    fun liveGroupsFromJson_validJson_noCallback() {
        var called = false
        val json = liveGroupsToJson(
            listOf(
                BoxLiveGroup(
                    "组", "",
                    listOf(
                        BoxLiveChannel("台", "cctv1", "", "", listOf("https://example.com/a.m3u8"), listOf("源1")),
                    ),
                ),
            ),
        )
        val out = liveGroupsFromJson(json, onTopLevelError = { called = true })
        assertEquals(1, out.size)
        assertFalse(called)
    }
}
