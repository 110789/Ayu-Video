package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.52 part7（第二波整合）修复测试：只覆盖本片区改的项。
 * D-1 三函数已有 Audit47ScreensTest 覆盖，不重复写；LiveStallRetryState
 * 已有 Audit43PlayerTest 覆盖退避序列，不重复写；normalizedPosterCacheKey
 * 已有 Fix52Part4Test 覆盖；Coil 拦截器与磁盘记账的 Context 部分进不了
 * JVM 单测（无 Robolectric），只测其中的纯函数与无 Context 入口。
 */
class Fix52Part7Test {

    // ---------- P1-02：EPG 预索引 ----------

    private fun sampleProgrammes() = listOf(
        EpgProgramme("cctv1", 1_000L, 2_000L, "A"),
        EpgProgramme("cctv1", 2_000L, 3_000L, "B"),
        EpgProgramme("cctv1", 3_000L, 4_000L, "C"),
        EpgProgramme("hunan", 2_000L, 3_300L, "D"),
    )

    @Test
    fun programmeIndex_groupsByChannelAndSortsByStart() {
        val shuffled = listOf(
            EpgProgramme("cctv1", 3_000L, 4_000L, "C"),
            EpgProgramme("hunan", 2_000L, 3_300L, "D"),
            EpgProgramme("cctv1", 1_000L, 2_000L, "A"),
            EpgProgramme("cctv1", 2_000L, 3_000L, "B"),
        )
        val index = Epg.buildProgrammeIndex(shuffled)
        assertEquals(listOf("A", "B", "C"), index["cctv1"]!!.map { it.title })
        assertEquals(listOf("D"), index["hunan"]!!.map { it.title })
        assertTrue(Epg.buildProgrammeIndex(emptyList()).isEmpty())
    }

    @Test
    fun nowAndNextIndexed_matchesLinearOnSample() {
        val programmes = sampleProgrammes()
        val index = Epg.buildProgrammeIndex(programmes)
        for (now in listOf(0L, 999L, 1_000L, 1_500L, 2_000L, 2_500L, 3_000L, 3_999L, 4_000L, 9_999L)) {
            assertEquals(
                "cctv1 @ $now",
                Epg.nowAndNext(programmes, "cctv1", now),
                Epg.nowAndNext(index, "cctv1", now),
            )
            assertEquals(
                "hunan @ $now",
                Epg.nowAndNext(programmes, "hunan", now),
                Epg.nowAndNext(index, "hunan", now),
            )
        }
    }

    @Test
    fun nowAndNextIndexed_overlapPicksLatestCovering() {
        val programmes = listOf(
            EpgProgramme("ch", 0L, 10_000L, "Long"),
            EpgProgramme("ch", 1_000L, 2_000L, "S1"),
            EpgProgramme("ch", 3_000L, 4_000L, "S2"),
        )
        val index = Epg.buildProgrammeIndex(programmes)
        // 15:00（1500）：长节目与 S1 都覆盖，取开始最晚的 S1；下个是 S2。
        assertEquals("S1" to "S2", Epg.nowAndNext(index, "ch", 1_500L).let { it.first?.title to it.second?.title })
        // 5000：只有长节目覆盖，下个为空。
        assertEquals("Long" to null, Epg.nowAndNext(index, "ch", 5_000L).let { it.first?.title to it.second?.title })
        // 线性版同语义。
        assertEquals(Epg.nowAndNext(programmes, "ch", 1_500L), Epg.nowAndNext(index, "ch", 1_500L))
        assertEquals(Epg.nowAndNext(programmes, "ch", 5_000L), Epg.nowAndNext(index, "ch", 5_000L))
    }

    @Test
    fun nowAndNextIndexed_unknownChannel_returnsNulls() {
        val index = Epg.buildProgrammeIndex(sampleProgrammes())
        assertEquals(null to null, Epg.nowAndNext(index, "nope", 1_500L))
        assertEquals(null to null, Epg.nowAndNext(emptyMap(), "cctv1", 1_500L))
    }

    private fun sampleChannels() = listOf(
        EpgChannel("cctv1", listOf("CCTV-1 综合", "CCTV1")),
        EpgChannel("hunan", listOf("湖南卫视")),
    )

    @Test
    fun channelIndex_idFor_matchesChannelIdFor() {
        val index = EpgChannelIndex(sampleChannels())
        for ((name, tvgId) in listOf(
            "CCTV-1 综合" to "",
            "cctv1" to "",
            "  cctv1  " to "",
            "CCTV1" to "",
            "湖南卫视" to "",
            "CCTV1" to "hunan",
            "不存在" to "",
            "" to "",
        )) {
            assertEquals(
                "$name / $tvgId",
                Epg.channelIdFor(sampleChannels(), name, tvgId),
                index.idFor(name, tvgId),
            )
        }
    }

    @Test
    fun channelIndex_tvgIdOnlyMatchesIdsNotDisplayNames() {
        val index = EpgChannelIndex(sampleChannels())
        // tvgId 是某频道的 display-name 时不命中（原 channelIdFor 只在 id 里找 tvgId），
        // 频道名本身不存在时整体返回 null，不回退到 tvgId 的名字匹配。
        assertNull(index.idFor("不存在", "湖南卫视"))
        assertEquals("hunan", index.idFor("不存在", "HUNAN"))
    }

    @Test
    fun indexEpgPart_roundTrip() {
        val part = Epg.indexEpgPart(sampleChannels(), sampleProgrammes())
        assertEquals("cctv1", part.channels.idFor("CCTV-1 综合"))
        assertEquals(
            Epg.nowAndNext(sampleProgrammes(), "cctv1", 1_500L),
            Epg.nowAndNext(part.programmesByChannel, "cctv1", 1_500L),
        )
    }

    // ---------- T-01：签名 URL 进 logcat 的脱敏 ----------

    @Test
    fun sanitizeUrlsInLogText_stripsSigningParamsKeepsRest() {
        val text = "✅ Successful (NETWORK) - https://cdn.example.com/a.jpg?w=360&token=secret123&sign=abc"
        assertEquals(
            "✅ Successful (NETWORK) - https://cdn.example.com/a.jpg?w=360",
            sanitizeUrlsInLogText(text),
        )
        val err = "❌ Failed - https://play.example.com/x.m3u8?sign=zzz - HTTP 403"
        assertEquals(
            "❌ Failed - https://play.example.com/x.m3u8 - HTTP 403",
            sanitizeUrlsInLogText(err),
        )
    }

    @Test
    fun sanitizeUrlsInLogText_noUrl_unchanged() {
        val text = "onError 网络不通，拉不到直播流"
        assertEquals(text, sanitizeUrlsInLogText(text))
        assertEquals("", sanitizeUrlsInLogText(""))
    }

    @Test
    fun sanitizeUrlsInLogText_trailingPunctuationNotPartOfUrl() {
        assertEquals(
            "see https://cdn.example.com/a.jpg.",
            sanitizeUrlsInLogText("see https://cdn.example.com/a.jpg?token=secret."),
        )
        assertEquals(
            "url=https://cdn.example.com/a.jpg?w=360, done",
            sanitizeUrlsInLogText("url=https://cdn.example.com/a.jpg?w=360&token=secret, done"),
        )
    }

    // ---------- P2-11：缓存记账接口 ----------

    @Test
    fun exoCacheSizeBytes_zeroBeforeCacheBuilt() {
        // 未调过 ensure() 时 SimpleCache 未建，记账为 0，不抛异常、不走目录 walk。
        assertEquals(0L, ExoPlayerHolder.cacheSizeBytes())
    }
}
