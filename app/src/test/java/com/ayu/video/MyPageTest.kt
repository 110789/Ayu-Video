package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.33：我的页 B 方案纯函数（不用 Compose 运行时）。
 * 覆盖：观看历史进度百分比/进度文案、外观行右侧数值。
 * v1.0.34：playSettingsTrail 已删（播放设置行不再显示右侧值），
 * 它的 3 个测试一并删除。
 * v1.0.44 P2-0：historyRemainMinutes 已删（生产代码零调用），
 * 它的 3 个测试一并删除。
 */
class MyPageTest {

    @Test
    fun historyProgressPercent_half() {
        assertEquals(50, historyProgressPercent(1_350_000L, 2_700_000L))
    }

    @Test
    fun historyProgressPercent_clampsAt100() {
        assertEquals(100, historyProgressPercent(3_000_000L, 2_700_000L))
    }

    @Test
    fun historyProgressPercent_unknownDurationIsZero() {
        assertEquals(0, historyProgressPercent(193_000L, 0L))
    }

    @Test
    fun historyProgressPercent_zeroPosition() {
        assertEquals(0, historyProgressPercent(0L, 2_700_000L))
    }

    @Test
    fun historyProgressText_full() {
        assertEquals("已看 65% · 剩 15 分钟", historyProgressText(1_755_000L, 2_700_000L))
    }

    @Test
    fun historyProgressText_fullyWatched() {
        assertEquals("已看 100% · 剩 0 分钟", historyProgressText(2_700_000L, 2_700_000L))
    }

    @Test
    fun historyProgressText_lessThanOneMinuteLeft() {
        // 剩 30 秒 → “剩不到 1 分钟”，不写“剩 0 分钟”误导（百分比 98%，整数除法向下取整）。
        assertEquals("已看 98% · 剩不到 1 分钟", historyProgressText(2_670_000L, 2_700_000L))
    }

    @Test
    fun historyProgressText_unknownDurationShowsElapsedOnly() {
        assertEquals("已看 03:13", historyProgressText(193_000L, 0L))
    }

    @Test
    fun themeModeLabel_allModes() {
        assertEquals("跟随系统", themeModeLabel(ThemeMode.SYSTEM))
        assertEquals("浅色", themeModeLabel(ThemeMode.LIGHT))
        assertEquals("深色", themeModeLabel(ThemeMode.DARK))
    }

    @Test
    fun resumeWatchCount_countsUnfinished() {
        // a 看到一半算；b 没看过不算；c 剩 5 秒算看完不算；d 时长未知、有进度算。
        val h = listOf(
            HistoryEntry("a", posMs = 1_350_000L, durMs = 2_700_000L),
            HistoryEntry("b", posMs = 0L, durMs = 2_700_000L),
            HistoryEntry("c", posMs = 2_695_000L, durMs = 2_700_000L),
            HistoryEntry("d", posMs = 5_000L, durMs = 0L),
        )
        assertEquals(2, resumeWatchCount(h))
    }

    @Test
    fun resumeWatchCount_empty() {
        assertEquals(0, resumeWatchCount(emptyList()))
    }
}
