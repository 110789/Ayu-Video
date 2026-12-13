package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1052 part4/part5/part7：界面·导航片区修复的纯函数回归测试。
 * 只覆盖能脱离组合测的纯函数；组合/布局行为（横屏直播、详情新版式、
 * 内嵌收起、换线误杀兜底）待真机验，不在这里硬测。
 */
class Fix52Part4Test {

    // ---- P1-01：“全部”不再用 "" 当 key（"" 是 SlidingPillBox 藏 pill 的哨兵） ----

    @Test
    fun allCategoryId_isNonEmptySentinel() {
        assertTrue(ALL_CATEGORY_ID.isNotEmpty())
        assertNotEquals("", ALL_CATEGORY_ID)
        // 与子分类行“无选中藏 pill”用的 "" 哨兵不冲突：两个 key 语义不同。
        assertNotEquals(ALL_CATEGORY_ID, "")
    }

    // ---- P1-02：详情加载中点播放先等，不报空原因 ----

    @Test
    fun waitForDetailLoading_macLoadingEmpty_waits() {
        assertTrue(shouldWaitForDetailLoading(isMac = true, isSpider = false, remoteLinesEmpty = true, detailLoading = true))
    }

    @Test
    fun waitForDetailLoading_failedNotLoading_doesNotWait() {
        // 加载完仍空是 shouldBlock 的窗口，不是等待的窗口。
        assertFalse(shouldWaitForDetailLoading(isMac = true, isSpider = false, remoteLinesEmpty = true, detailLoading = false))
    }

    @Test
    fun waitForDetailLoading_linesLoaded_doesNotWait() {
        assertFalse(shouldWaitForDetailLoading(isMac = true, isSpider = false, remoteLinesEmpty = false, detailLoading = true))
    }

    @Test
    fun waitForDetailLoading_nonOnline_doesNotWait() {
        assertFalse(shouldWaitForDetailLoading(isMac = false, isSpider = false, remoteLinesEmpty = true, detailLoading = true))
    }

    @Test
    fun blockPlay_stillLoading_stillDoesNotBlock() {
        // 两档判定各管各的窗口：shouldBlock 只管“加载完仍空”，加载中仍不拦截
        //（Audit47HomeTest 的同名断言仍成立，这里是防回归的第二份锚）。
        assertFalse(shouldBlockPlayForMissingDetail(isMac = true, isSpider = false, remoteLinesEmpty = true, detailLoading = true))
        assertTrue(shouldBlockPlayForMissingDetail(isMac = true, isSpider = false, remoteLinesEmpty = true, detailLoading = false))
    }

    // ---- P2-04：选集分组初始下标直接按断点集算，不先 0 再纠 ----

    @Test
    fun initialGroup_longDramaResumeInSecondGroup() {
        // 120 集正序：1-50 组 0、51-100 组 1、101-120 组 2；断点 75 集直接组 1。
        assertEquals(1, initialEpisodeGroupIndex(epSel = 75, total = 120, desc = false))
        assertEquals(0, initialEpisodeGroupIndex(epSel = 5, total = 120, desc = false))
        assertEquals(2, initialEpisodeGroupIndex(epSel = 115, total = 120, desc = false))
    }

    @Test
    fun initialGroup_descReversesGroups() {
        // 倒序后分组顺序反转：断点 5 集在反转后的最后一档（下标 2）。
        assertEquals(2, initialEpisodeGroupIndex(epSel = 5, total = 120, desc = true))
        assertEquals(1, initialEpisodeGroupIndex(epSel = 75, total = 120, desc = true))
    }

    @Test
    fun initialGroup_shortOrEmpty_isZero() {
        assertEquals(0, initialEpisodeGroupIndex(epSel = 1, total = 30, desc = false))
        assertEquals(0, initialEpisodeGroupIndex(epSel = 1, total = 0, desc = false))
        // 集号超出范围时不越界（找不到回 0，调用方 effect 再纠）。
        assertEquals(0, initialEpisodeGroupIndex(epSel = 200, total = 120, desc = false))
    }

    // ---- part7 P2-03：海报缓存键只剥尺寸参数，内存/磁盘同一规则 ----

    @Test
    fun posterCacheKey_noQueryUnchanged() {
        assertEquals("https://cdn.example.com/a.jpg", normalizedPosterCacheKey("https://cdn.example.com/a.jpg"))
    }

    @Test
    fun posterCacheKey_stripsSizeParamsOnly() {
        assertEquals(
            "https://cdn.example.com/a.jpg",
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?w=360&h=540"),
        )
        assertEquals(
            "https://cdn.example.com/a.jpg?token=abc",
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?w=360&token=abc"),
        )
        assertEquals(
            "https://cdn.example.com/a.jpg?token=abc",
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?token=abc&h=540"),
        )
    }

    @Test
    fun posterCacheKey_sizeParamKeyCaseInsensitive() {
        assertEquals(
            "https://cdn.example.com/a.jpg",
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?W=360&H=540"),
        )
    }

    @Test
    fun posterCacheKey_sameImageDifferentSize_sameKey() {
        assertEquals(
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?w=360"),
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?w=720&resize=1"),
        )
    }

    @Test
    fun posterCacheKey_differentAuthParams_differentKeys() {
        // 只差鉴权参数的两张图不再撞同一个键（旧 substringBefore("?") 会串图）。
        assertNotEquals(
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?token=a"),
            normalizedPosterCacheKey("https://cdn.example.com/a.jpg?token=b"),
        )
    }

    // ---- D-4：继续观看计数只留 resumeWatchCount 这一处 ----

    @Test
    fun resumeWatchCount_singleCountingSite() {
        val list = listOf(
            HistoryEntry("a", posMs = 60_000, durMs = 600_000, ep = 3),
            HistoryEntry("b", posMs = 0, durMs = 600_000, ep = 1),
            HistoryEntry("c", posMs = 599_000, durMs = 600_000, ep = 1),
            HistoryEntry("d", posMs = 30_000, durMs = 0, ep = 1),
        )
        // a 未看完、b 没进度、c 剩不到 10 秒算看完、d 总时长未知但有进度算未看完。
        assertEquals(2, resumeWatchCount(list))
        assertEquals(list.count { isUnfinishedHistory(it) }, resumeWatchCount(list))
    }

    // ---- 新版式：详情头图海报 120dp 宽、2:3 ----

    @Test
    fun detailHeaderPoster_newLayoutSize() {
        val (w, h) = detailHeaderPosterSize(120f)
        assertEquals(120f, w, 0.001f)
        assertEquals(180f, h, 0.001f)
    }
}
