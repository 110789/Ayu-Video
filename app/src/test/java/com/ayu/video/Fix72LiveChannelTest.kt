package com.ayu.video

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.72：直播全屏频道列表（LiveChannelList.kt + PlayerGlass.kt 的
 * 画面切换）纯函数单测——分组/频道过滤、搜索过滤、自动隐藏
 * 计时、线路循环、切台目标计算、键盘/手势判定常量。
 * 只测纯函数（不走真实直播源、不碰 Store 实例、不启动 Compose）。
 */
class Fix72LiveChannelTest {

    private fun ch(name: String, group: String, url: String = "http://x/$name.m3u8") =
        LivePlaylist.LiveChannel(name, url, group)

    private fun prog(title: String, startMs: Long = 1_000L, stopMs: Long = 61_000L) =
        EpgProgramme("c1", startMs, stopMs, title)

    // ---------- 计时/手势常量（预览口径） ----------

    @Test
    fun constants_matchPreview() {
        assertEquals(5_000L, LIVE_CHANNEL_LIST_AUTO_HIDE_MS)
        assertEquals(160L, LIVE_CHANNEL_SWITCH_CLOSE_DELAY_MS)
        assertEquals(2_300L, LIVE_CHANNEL_OSD_MS)
        assertEquals(3_000L, LIVE_CONTROLS_AUTO_HIDE_MS)
        assertEquals(60f, LIVE_EDGE_SWIPE_START_X_PX)
        assertEquals(70f, LIVE_EDGE_SWIPE_DX_PX)
        assertEquals(400L, LIVE_VERTICAL_FLING_MAX_DURATION_MS)
        assertEquals(80f, LIVE_VERTICAL_FLING_MIN_DY_PX)
    }

    // ---------- 分组/编号 ----------

    @Test
    fun liveGroupCounts_keepsFirstAppearanceOrder() {
        val channels = listOf(
            ch("CCTV-1", "央视"), ch("CCTV-2", "央视"),
            ch("湖南卫视", "卫视"), ch("浙江卫视", "卫视"), ch("东方卫视", "卫视"),
            ch("本地台", ""),
        )
        assertEquals(
            listOf(
                LiveGroupCount("央视", 2),
                LiveGroupCount("卫视", 3),
                LiveGroupCount("", 1),
            ),
            liveGroupCounts(channels),
        )
        assertEquals(emptyList<LiveGroupCount>(), liveGroupCounts(emptyList()))
    }

    @Test
    fun liveGroupDisplayName_emptyIsUngrouped() {
        assertEquals("未分组", liveGroupDisplayName(""))
        assertEquals("央视", liveGroupDisplayName("央视"))
    }

    @Test
    fun resolveInitialLiveGroup_currentFirstElseFirstElseNull() {
        val groups = listOf("央视", "卫视")
        assertEquals("卫视", resolveInitialLiveGroup(groups, "卫视"))
        // 当前分组不在列表里（如源刚换过）回退到第一个分组。
        assertEquals("央视", resolveInitialLiveGroup(groups, "地方"))
        assertEquals("央视", resolveInitialLiveGroup(groups, ""))
        // v1.0.72 审查 LCL-1：没有分组时返回 null（"" 是“未分组”组的真名，
        // 不能同时表示“没有分组”）；当前台就在未分组组里时初始就是 ""。
        assertNull(resolveInitialLiveGroup(emptyList(), "央视"))
        assertEquals("", resolveInitialLiveGroup(listOf("", "央视"), ""))
    }

    @Test
    fun formatLiveChannelNumber_zeroPaddedToFour() {
        assertEquals("0001", formatLiveChannelNumber(0))
        assertEquals("0002", formatLiveChannelNumber(1))
        assertEquals("0124", formatLiveChannelNumber(123))
        assertEquals("10000", formatLiveChannelNumber(9999))
    }

    // ---------- 频道过滤（分组 + 搜索） ----------

    @Test
    fun filterLiveChannels_groupOnly() {
        val channels = listOf(ch("CCTV-1", "央视"), ch("湖南卫视", "卫视"), ch("CCTV-2", "央视"))
        // null = 不过滤，编号按全局下标算。
        assertEquals(listOf(0 to channels[0], 1 to channels[1], 2 to channels[2]),
            filterLiveChannels(channels, null, "") { null })
        assertEquals(listOf(0 to channels[0], 2 to channels[2]),
            filterLiveChannels(channels, "央视", "") { null })
        assertEquals(emptyList<Pair<Int, LivePlaylist.LiveChannel>>(),
            filterLiveChannels(channels, "地方", "") { null })
    }

    // v1.0.72 审查 LCL-1："" 是“未分组”组的真名，点它只留未分组频道，
    // 不能像以前那样当成不过滤（以前会把全部频道都列出来）。
    @Test
    fun filterLiveChannels_emptyGroupIsUngroupedOnly() {
        val channels = listOf(ch("CCTV-1", "央视"), ch("本地台", ""), ch("CCTV-2", "央视"))
        assertEquals(listOf(1 to channels[1]),
            filterLiveChannels(channels, "", "") { null })
        assertEquals(listOf(1 to channels[1]),
            filterLiveChannels(channels, "", "本地") { null })
    }

    @Test
    fun filterLiveChannels_queryMatchesNameIgnoreCase() {
        val channels = listOf(ch("CCTV-1", "央视"), ch("湖南卫视", "卫视"), ch("cctv-2", "央视"))
        assertEquals(listOf(0 to channels[0], 2 to channels[2]),
            filterLiveChannels(channels, null, "cctv") { null })
        assertEquals(listOf(1 to channels[1]),
            filterLiveChannels(channels, null, "湖南") { null })
        // 搜索词两侧空白忽略。
        assertEquals(listOf(1 to channels[1]),
            filterLiveChannels(channels, null, "  湖南  ") { null })
        assertEquals(emptyList<Pair<Int, LivePlaylist.LiveChannel>>(),
            filterLiveChannels(channels, null, "不存在") { null })
    }

    @Test
    fun filterLiveChannels_queryMatchesCurrentProgramTitle() {
        val channels = listOf(ch("CCTV-1", "央视"), ch("湖南卫视", "卫视"))
        val titles = mapOf(channels[0].url to "新闻联播", channels[1].url to "快乐大本营")
        val found = filterLiveChannels(channels, null, "新闻") { titles[it.url] }
        assertEquals(listOf(0 to channels[0]), found)
        // 节目名匹配也不区分大小写。
        assertEquals(listOf(1 to channels[1]),
            filterLiveChannels(channels, null, "快乐大本营") { titles[it.url] })
        // 台名与节目名都不含搜索词时不过滤进。
        assertEquals(emptyList<Pair<Int, LivePlaylist.LiveChannel>>(),
            filterLiveChannels(channels, null, "新闻") { null })
    }

    // ---------- 频道行模型 / 节目行 / 回看缺口 ----------

    @Test
    fun buildLiveChannelRowModel_fields() {
        val channel = ch("CCTV-1", "央视")
        val row = buildLiveChannelRowModel(1, channel, true, prog("新闻联播", 0L, 60_000L))
        assertEquals("0002", row.number)
        assertEquals(channel, row.channel)
        assertTrue(row.isCurrent)
        assertEquals("正在播放 · ${fmtClock(0L)} 新闻联播", row.programLine)
        // “可回看”无数据源：模型里没有回看字段，恒为 false（见文件头诚实缺口）。
        assertFalse(row.hasCatchup)
        assertFalse(liveChannelHasCatchup(channel))
    }

    @Test
    fun liveProgramLine_noEpgIsNull() {
        assertNull(liveProgramLine(null))
    }

    @Test
    fun liveChannelOsdFor_withAndWithoutProgram() {
        val channel = ch("CCTV-2", "央视")
        val withProg = liveChannelOsdFor(channel, 1, prog("财经纪录", 0L, 60_000L))
        assertEquals(LiveChannelOsd("0002", "CCTV-2", "财经纪录"), withProg)
        val withoutProg = liveChannelOsdFor(channel, 0, null)
        assertEquals(LiveChannelOsd("0001", "CCTV-2", ""), withoutProg)
        // 全局下标为负时夹到 0，不出 0000。
        assertEquals("0001", liveChannelOsdFor(channel, -5, null).number)
    }

    // ---------- 上下切台 / 最短步数 ----------

    @Test
    fun stepLiveChannelIndex_wrapsBothWays() {
        assertEquals(0, stepLiveChannelIndex(4, 1, 5))
        assertEquals(4, stepLiveChannelIndex(0, -1, 5))
        assertEquals(2, stepLiveChannelIndex(1, 1, 5))
        assertEquals(0, stepLiveChannelIndex(0, 1, 0))
        assertEquals(0, stepLiveChannelIndex(3, -2, 1))
    }

    @Test
    fun liveChannelStepsToTarget_shortestDirection() {
        assertEquals(2, liveChannelStepsToTarget(0, 2, 5))
        assertEquals(-2, liveChannelStepsToTarget(0, 3, 5))
        assertEquals(2, liveChannelStepsToTarget(4, 1, 5))
        assertEquals(-1, liveChannelStepsToTarget(1, 0, 5))
        // 前后一样远时向前（取正）。
        assertEquals(3, liveChannelStepsToTarget(0, 3, 6))
        assertEquals(0, liveChannelStepsToTarget(2, 2, 5))
        assertEquals(0, liveChannelStepsToTarget(0, 1, 0))
    }

    // ---------- 手势判定 ----------

    @Test
    fun shouldOpenChannelListOnEdgeSwipe_boundaries() {
        assertTrue(shouldOpenChannelListOnEdgeSwipe(59f, 71f))
        assertTrue(shouldOpenChannelListOnEdgeSwipe(0f, 100f))
        // 起手 x = 60px 不算左缘。
        assertFalse(shouldOpenChannelListOnEdgeSwipe(60f, 100f))
        // 横移 = 70px 不够（要 > 70px）。
        assertFalse(shouldOpenChannelListOnEdgeSwipe(59f, 70f))
        // 往左滑不开。
        assertFalse(shouldOpenChannelListOnEdgeSwipe(10f, -100f))
    }

    @Test
    fun shouldSwitchChannelOnVerticalFling_boundaries() {
        assertTrue(shouldSwitchChannelOnVerticalFling(400L, 80f))
        assertTrue(shouldSwitchChannelOnVerticalFling(100L, -80f))
        assertTrue(shouldSwitchChannelOnVerticalFling(0L, 200f))
        // 超过 400ms 不是快滑（慢速拖动仍是亮度/音量）。
        assertFalse(shouldSwitchChannelOnVerticalFling(401L, 200f))
        // 位移 < 80px 不算。
        assertFalse(shouldSwitchChannelOnVerticalFling(100L, 79f))
        assertFalse(shouldSwitchChannelOnVerticalFling(100L, -79f))
        // 负时长不算。
        assertFalse(shouldSwitchChannelOnVerticalFling(-1L, 100f))
    }

    // ---------- EPG 进度 / 控制栏自动隐藏 ----------

    @Test
    fun epgProgressFraction_clamped() {
        assertEquals(0.5f, epgProgressFraction(0L, 100L, 50L))
        assertEquals(0f, epgProgressFraction(0L, 100L, -10L))
        assertEquals(1f, epgProgressFraction(0L, 100L, 200L))
        // 零时长/倒挂不崩，返回 0。
        assertEquals(0f, epgProgressFraction(100L, 100L, 100L))
        assertEquals(0f, epgProgressFraction(100L, 50L, 75L))
    }

    @Test
    fun decideLiveControlsAutoHide_matrix() {
        // 正在播、面板/列表/信息卡均未打开、没锁定时才隐藏。
        assertTrue(decideLiveControlsAutoHide(true, false, false, false, false))
        assertFalse(decideLiveControlsAutoHide(false, false, false, false, false))
        assertFalse(decideLiveControlsAutoHide(true, true, false, false, false))
        assertFalse(decideLiveControlsAutoHide(true, false, true, false, false))
        assertFalse(decideLiveControlsAutoHide(true, false, false, true, false))
        assertFalse(decideLiveControlsAutoHide(true, false, false, false, true))
    }

    // ---------- 线路循环 ----------

    @Test
    fun sameNameLinesAndIndex() {
        val channels = listOf(
            ch("CCTV-1", "央视", "http://a/1.m3u8"),
            ch("CCTV-2", "央视", "http://a/2.m3u8"),
            ch("CCTV-1", "央视", "http://b/1.m3u8"),
        )
        val lines = sameNameLiveLines(channels, "CCTV-1")
        assertEquals(2, lines.size)
        assertEquals(1, liveLineIndexForUrl(lines, "http://b/1.m3u8"))
        // 找不到回 0；地址两侧空白忽略。
        assertEquals(0, liveLineIndexForUrl(lines, "http://nope/1.m3u8"))
        assertEquals(0, liveLineIndexForUrl(lines, "  http://a/1.m3u8  "))
        assertEquals(emptyList<LivePlaylist.LiveChannel>(), sameNameLiveLines(channels, "不存在"))
    }

    @Test
    fun liveLineLabels() {
        assertEquals("线路1", liveLineValue(0, 3))
        assertEquals("线路3", liveLineValue(2, 3))
        // 越界下标夹取，不出“线路4/共3条”。
        assertEquals("线路3", liveLineValue(5, 3))
        assertEquals("线路1", liveLineValue(-1, 3))
        assertEquals("线路1/共3条", liveLineFullLabel(0, 3))
        assertEquals("线路2/共2条", liveLineFullLabel(1, 2))
        assertEquals("线路1/共1条", liveLineFullLabel(0, 0))
    }

    // ---------- 明暗配色（跟随系统） ----------

    @Test
    fun livePanelColors_lightAndDark() {
        // v1.0.82 玻璃：信息卡浮在视频上，两套主题都返回同一套深色玻璃值
        // （VideoGlassFill 底 + 白字 + 深色强调色 #8AB4F8 + 白 22% 描边），
        // 不再跟随系统明暗。
        val light = livePanelColors(false)
        assertEquals(VideoGlassFill, light.backgroundTop)
        assertEquals(VideoGlassFill, light.backgroundBottom)
        assertEquals(Color.White, light.text)
        assertEquals(DarkPrimary, light.accent)
        assertEquals(VideoGlassBorder, light.border)
        val dark = livePanelColors(true)
        assertEquals(light, dark)
    }

}
