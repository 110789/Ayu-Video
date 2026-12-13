package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.71 S2+S3：海报预取窗口/节流判定 + OkHttp 连接池与 Dispatcher 配置。
 * 只测可单测的纯逻辑与可观测的客户端配置；Coil 预取本身（enqueue 进
 * 磁盘缓存）与 DNS 预热的真机效果不在 JVM 单测里硬写假测试，见验证方法。
 */
class Fix71NetworkTest {
    private fun video(id: Int) = Video(
        id = "v$id", title = "片$id", category = "电影", type = "电影",
        year = 2026, region = "", genre = "", rating = 0f, status = "",
        badge = "", episodes = 1, desc = "", hot = 0, c1 = 0, c2 = 0,
        pic = "https://img.example.com/$id.jpg",
    )

    private fun videos(n: Int) = (0 until n).map { video(it) }

    private fun ids(vs: List<Video>) = vs.map { it.id.removePrefix("v").toInt() }

    @Test
    fun prefetchTargets_page1_skipsFirstScreenTakesNextScreen() {
        assertEquals((12 until 24).toList(), ids(posterPrefetchTargets(videos(30), page = 1)))
    }

    @Test
    fun prefetchTargets_page1_shortList_empty() {
        assertTrue(posterPrefetchTargets(videos(12), page = 1).isEmpty())
        assertTrue(posterPrefetchTargets(videos(5), page = 1).isEmpty())
        assertTrue(posterPrefetchTargets(emptyList(), page = 1).isEmpty())
    }

    @Test
    fun prefetchTargets_page2_silent_takesNewPageHead() {
        // 旧页 20 条 + 新页 20 条；静默预取时新页全在可视区之下，取新页前 12 条。
        val targets = posterPrefetchTargets(videos(40), page = 2, beforeCount = 20, skipVisibleCount = 0)
        assertEquals((20 until 32).toList(), ids(targets))
    }

    @Test
    fun prefetchTargets_page2_manualFlip_skipsNewPageFirstScreen() {
        // 非静默翻页时用户正看着新页首屏，跳过新页前 12 条、取剩下 8 条。
        val targets = posterPrefetchTargets(videos(40), page = 2, beforeCount = 20)
        assertEquals((32 until 40).toList(), ids(targets))
    }

    @Test
    fun prefetchTargets_beforeCountOverflow_empty() {
        assertTrue(posterPrefetchTargets(videos(10), page = 2, beforeCount = 99).isEmpty())
    }

    @Test
    fun prefetchTargets_page1_ignoresBeforeCount() {
        // 第 1 页列表刚清过，beforeCount 传旧值也不影响窗口。
        assertEquals((12 until 24).toList(), ids(posterPrefetchTargets(videos(30), page = 1, beforeCount = 99)))
    }

    @Test
    fun prefetchAllowed_onlyUnmeteredWithTargets() {
        assertTrue(posterPrefetchAllowed(isUnmetered = true, targetCount = 12))
        assertFalse(posterPrefetchAllowed(isUnmetered = false, targetCount = 12))
        assertFalse(posterPrefetchAllowed(isUnmetered = true, targetCount = 0))
    }

    @Test
    fun appHttp_dispatcher_perHost10_total64() {
        assertEquals(64, AppHttp.client.dispatcher.maxRequests)
        assertEquals(10, AppHttp.client.dispatcher.maxRequestsPerHost)
    }

    @Test
    fun appHttp_derivedClients_sharePoolAndDispatcher() {
        // OkHttp newBuilder() 复制引用：noFollow/guarded 与 base 共池共 Dispatcher。
        assertSame(AppHttp.client.connectionPool, AppHttp.noFollowClient.connectionPool)
        assertSame(AppHttp.client.dispatcher, AppHttp.noFollowClient.dispatcher)
        assertSame(AppHttp.client.connectionPool, AppHttp.guardedClient.connectionPool)
        assertSame(AppHttp.client.dispatcher, AppHttp.guardedClient.dispatcher)
    }
}
