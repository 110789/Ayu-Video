package com.ayu.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.24 搜索页：不显示无结果的源、搜索历史 + 一键清空。
 * 纯逻辑测试（不碰 Compose、不碰 prefs——Repo 未 init 时只改内存列表）。
 */
class SearchHistoryTest {

    @Before
    fun setUp() {
        Repo.searchHistory.clear()
    }

    @After
    fun tearDown() {
        Repo.searchHistory.clear()
    }

    private fun group(name: String, count: Int, error: String = ""): Repo.SearchGroup {
        val videos = (1..count).map {
            Video(
                id = "$name-$it", title = "$name$it", category = "电影", type = "电影",
                year = 2024, region = "", genre = "", rating = 0f, status = "",
                badge = "", episodes = 1, desc = "", hot = 0, c1 = 0, c2 = 0,
            )
        }
        return Repo.SearchGroup(name, videos, error)
    }

    @Test
    fun shownSearchGroups_hidesZeroResultSources() {
        val groups = listOf(
            group("豪华", 0, "无结果"),
            group("极速", 3),
            group("超时源", 0, "搜索超时，已跳过"),
            group("稀饭", 1),
        )
        val shown = Repo.shownSearchGroups(groups)
        assertEquals(listOf("极速", "稀饭"), shown.map { it.sourceName })
    }

    @Test
    fun errorSearchGroups_onlyRealErrors() {
        val groups = listOf(
            group("豪华", 0, "无结果"),
            group("极速", 0, ""),
            group("超时源", 0, "搜索超时，已跳过"),
            group("失败源", 0, "搜索失败：连接失败"),
        )
        val errors = Repo.errorSearchGroups(groups)
        assertEquals(listOf("超时源", "失败源"), errors.map { it.sourceName })
    }

    @Test
    fun recordSearchHistory_newestFirstDeduped() {
        Repo.recordSearchHistory("流浪地球")
        Repo.recordSearchHistory("狂飙")
        Repo.recordSearchHistory("流浪地球")
        assertEquals(listOf("流浪地球", "狂飙"), Repo.searchHistory.toList())
    }

    @Test
    fun recordSearchHistory_capsAtTen() {
        repeat(12) { Repo.recordSearchHistory("片$it") }
        assertEquals(10, Repo.searchHistory.size)
        assertEquals("片11", Repo.searchHistory.first())
        assertTrue(!Repo.searchHistory.contains("片0"))
        assertTrue(!Repo.searchHistory.contains("片1"))
    }

    @Test
    fun recordSearchHistory_ignoresBlank() {
        Repo.recordSearchHistory("  ")
        Repo.recordSearchHistory("")
        assertTrue(Repo.searchHistory.isEmpty())
    }

    @Test
    fun clearSearchHistory_empties() {
        Repo.recordSearchHistory("狂飙")
        Repo.recordSearchHistory("流浪地球")
        Repo.clearSearchHistory()
        assertTrue(Repo.searchHistory.isEmpty())
    }
}
