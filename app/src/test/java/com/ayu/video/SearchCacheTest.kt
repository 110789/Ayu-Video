package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.33：搜索会话缓存 + 跨源同名聚合去重（纯 JVM，不碰网络）。
 */
class SearchCacheTest {

    private fun v(id: String, title: String) = Video(
        id, title, "电影", "电影", 2026, "", "", 0f, "", "", 1, "", 0, 0L, 0L,
    )

    // ---------- SearchSessionCache ----------

    @Test
    fun sessionCache_hitWithinTtl() {
        var now = 1_000L
        val cache = SearchSessionCache<List<String>>(ttlMs = 180_000L, nowMs = { now })
        cache.put("kw", listOf("a"))
        assertEquals(listOf("a"), cache.get("kw"))
        now += 179_000L
        assertEquals(listOf("a"), cache.get("kw"))
    }

    @Test
    fun sessionCache_expiredAfterTtl() {
        var now = 1_000L
        val cache = SearchSessionCache<List<String>>(ttlMs = 180_000L, nowMs = { now })
        cache.put("kw", listOf("a"))
        now += 180_001L
        assertNull(cache.get("kw"))
    }

    @Test
    fun sessionCache_missAndClear() {
        val cache = SearchSessionCache<List<String>>(ttlMs = 180_000L)
        assertNull(cache.get("nope"))
        cache.put("a", listOf("x"))
        cache.put("b", listOf("y"))
        assertEquals(2, cache.size())
        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.get("a"))
    }

    @Test
    fun sessionCache_overMaxSizeClearsTable() {
        var now = 1_000L
        val cache = SearchSessionCache<String>(ttlMs = 180_000L, maxSize = 2, nowMs = { now })
        cache.put("a", "1")
        cache.put("b", "2")
        assertEquals(2, cache.size())
        cache.put("c", "3")
        // 超 64 条（这里 maxSize=2）整表清空再放新条，只剩新条。
        assertEquals(1, cache.size())
        assertEquals("3", cache.get("c"))
    }

    // ---------- dedupeSearchGroup ----------

    @Test
    fun dedupe_firstWinsAndCountsMerged() {
        val seen = mutableSetOf<String>()
        val merged = mutableMapOf<String, Int>()
        val first = Repo.dedupeSearchGroup(listOf(v("a1", "庆余年"), v("a2", "狂飙")), seen, merged)
        assertEquals(2, first.size)
        assertTrue(merged.isEmpty())
        // 第二源同名只计数、不再列出。
        val second = Repo.dedupeSearchGroup(listOf(v("b1", "庆余年"), v("b2", "新片")), seen, merged)
        assertEquals(listOf("新片"), second.map { it.title })
        assertEquals(1, merged[MacCms.normalizeTitle("庆余年")])
    }

    @Test
    fun dedupe_sameGroupDupCountsOnce() {
        val seen = mutableSetOf<String>()
        val merged = mutableMapOf<String, Int>()
        Repo.dedupeSearchGroup(listOf(v("a1", "庆余年")), seen, merged)
        // 同一组里同一片名出现两次：只去重、不算“另一个源”。
        val kept = Repo.dedupeSearchGroup(listOf(v("b1", "庆余年"), v("b2", "庆余年"), v("b3", "庆余年")), seen, merged)
        assertTrue(kept.isEmpty())
        assertEquals(1, merged[MacCms.normalizeTitle("庆余年")])
    }

    @Test
    fun dedupe_normalizationIgnoresPunctuationAndSeason() {
        val seen = mutableSetOf<String>()
        val merged = mutableMapOf<String, Int>()
        Repo.dedupeSearchGroup(listOf(v("a1", "庆余年 第2季")), seen, merged)
        // “庆余年”与“庆余年 第2季”归一化后相同（季后缀去掉），只列一次。
        val kept = Repo.dedupeSearchGroup(listOf(v("b1", "庆余年")), seen, merged)
        assertTrue(kept.isEmpty())
        assertEquals(1, merged[MacCms.normalizeTitle("庆余年")])
    }

    @Test
    fun dedupe_emptyNormalizedTitleKept() {
        val seen = mutableSetOf<String>()
        val merged = mutableMapOf<String, Int>()
        // 归一化后为空的标题不参与去重、直接保留（没法比对）。
        val kept = Repo.dedupeSearchGroup(listOf(v("a1", "!!!"), v("a2", "???")), seen, merged)
        assertEquals(2, kept.size)
        assertTrue(merged.isEmpty())
    }

    @Test
    fun dedupe_preservesOrder() {
        val seen = mutableSetOf<String>()
        val merged = mutableMapOf<String, Int>()
        val kept = Repo.dedupeSearchGroup(
            listOf(v("a1", "甲"), v("a2", "乙"), v("a3", "甲"), v("a4", "丙")),
            seen, merged,
        )
        assertEquals(listOf("甲", "乙", "丙"), kept.map { it.title })
    }
}
