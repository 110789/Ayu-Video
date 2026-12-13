package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.37：详情页布局重做的新纯函数（不用 Compose 运行时）。
 * 覆盖：副标题拼法、选集分组、选集正倒序。
 */
class DetailLayoutTest {

    private fun video(type: String = "剧集", genre: String = "悬疑") = Video(
        id = "mac:src:1", title = "长夜航线", category = "剧集", type = type,
        year = 2025, region = "内地", genre = genre, rating = 0f,
        status = "", badge = "", episodes = 12, desc = "", hot = 0, c1 = 0L, c2 = 0L,
    )

    @Test
    fun detailSubtitle_full() {
        assertEquals("剧集 · 悬疑 · 全 12 集", detailSubtitle(video(), 12))
    }

    @Test
    fun detailSubtitle_noGenre() {
        assertEquals("剧集 · 全 12 集", detailSubtitle(video(genre = ""), 12))
    }

    @Test
    fun detailSubtitle_noTypeNoGenre() {
        assertEquals("全 12 集", detailSubtitle(video(type = "", genre = ""), 12))
    }

    @Test
    fun detailSubtitle_noEpisodes() {
        assertEquals("剧集 · 悬疑", detailSubtitle(video(), 0))
    }

    @Test
    fun episodeGroupRanges_under50() {
        assertEquals(listOf(1..12), episodeGroupRanges(12))
    }

    @Test
    fun episodeGroupRanges_exactly50() {
        assertEquals(listOf(1..50), episodeGroupRanges(50))
    }

    @Test
    fun episodeGroupRanges_over50() {
        assertEquals(listOf(1..50, 51..100, 101..120), episodeGroupRanges(120))
    }

    @Test
    fun episodeGroupRanges_zero() {
        assertEquals(emptyList<IntRange>(), episodeGroupRanges(0))
    }

    @Test
    fun orderedEpisodeNumbers_asc() {
        assertEquals(listOf(1, 2, 3), orderedEpisodeNumbers(3, false))
    }

    @Test
    fun orderedEpisodeNumbers_desc() {
        assertEquals(listOf(3, 2, 1), orderedEpisodeNumbers(3, true))
    }

    @Test
    fun orderedEpisodeNumbers_zero() {
        assertEquals(emptyList<Int>(), orderedEpisodeNumbers(0, true))
    }
}
