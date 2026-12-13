package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.70 (4) 单测：直播/点播播放器图标统一的纯函数部分（PlayerGlass.kt）。
 * Compose 界面（玻璃钮/中央钮/“更多”小卡/播放中片名信息行）与真机链路
 * 只静态改、待真机验。
 *
 * 注意：预览里“更多”小卡的清单含“定时关闭”，但全仓没有定时关闭功能
 * （无 sleep 定时实现，grep 定时/sleep 只有无关命中），本版不凭空造
 * 一个入口，见汇报已知限制。
 */
class Fix70PlayerTest {

    private fun vid(
        id: String = "v1",
        title: String = "测试片",
        type: String = "电影",
        year: Int = 2024,
        genre: String = "",
        status: String = "",
        episodes: Int = 1,
    ) = Video(id, title, "", type, year, "", genre, 0f, status, "", episodes, "", 0, 0L, 0L)

    // ---------- embeddedTopTitle ----------

    @Test
    fun topTitle_movie_titleOnly() {
        assertEquals("测试片", embeddedTopTitle("测试片", 1, false, "", true))
    }

    @Test
    fun topTitle_series_titleAndEpisode() {
        assertEquals("测试片 第3集", embeddedTopTitle("测试片", 3, false, "", false))
    }

    @Test
    fun topTitle_live_usesChannelName() {
        assertEquals("央视一套", embeddedTopTitle("测试片", 1, true, "央视一套", false))
    }

    @Test
    fun topTitle_live_emptyName_fallsBackToTitle() {
        assertEquals("测试片", embeddedTopTitle("测试片", 1, true, "", false))
    }

    // ---------- isMovieEpisodeCount / 底行显隐 ----------

    @Test
    fun movie_singleEpisodeOrLess() {
        assertTrue(isMovieEpisodeCount(1))
        assertTrue(isMovieEpisodeCount(0))
        assertFalse(isMovieEpisodeCount(2))
    }

    @Test
    fun nextEpisodeButton_onlyForSeries() {
        assertFalse(shouldShowNextEpisodeButton(1))
        assertFalse(shouldShowNextEpisodeButton(0))
        assertTrue(shouldShowNextEpisodeButton(2))
        assertTrue(shouldShowNextEpisodeButton(100))
    }

    @Test
    fun episodesButton_onlyForSeries() {
        assertFalse(shouldShowEpisodesButton(1))
        assertTrue(shouldShowEpisodesButton(2))
    }

    // ---------- playingTitleInfoLine ----------

    @Test
    fun titleInfo_movie_full() {
        // 6300000ms = 1 小时 45 分 → fmt 为 "1:45:00"。
        assertEquals("2024 · 电影 · 1:45:00", playingTitleInfoLine(vid(), 1, 1, 6_300_000L))
    }

    @Test
    fun titleInfo_movie_durationUnknownYet() {
        // 总时长未读出（durMs = 0）时不写片长，读出后由 onDurationKnown 回填再显示。
        assertEquals("2024 · 电影", playingTitleInfoLine(vid(), 1, 1, 0L))
    }

    @Test
    fun titleInfo_movie_allMissing_empty() {
        assertEquals("", playingTitleInfoLine(vid(year = 0, type = ""), 1, 1, 0L))
    }

    @Test
    fun titleInfo_series_withStatus() {
        val v = vid(type = "剧集", status = "更新至20集", episodes = 20)
        assertEquals("正在播第3集 · 更新至20集", playingTitleInfoLine(v, 20, 3, 0L))
    }

    @Test
    fun titleInfo_series_noStatus() {
        val v = vid(type = "剧集", status = "", episodes = 20)
        assertEquals("正在播第3集", playingTitleInfoLine(v, 20, 3, 0L))
    }
}
