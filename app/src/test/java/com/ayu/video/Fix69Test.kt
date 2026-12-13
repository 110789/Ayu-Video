package com.ayu.video

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.0.69 单测（纯函数 + 纯数据结构；Compose 界面与真机链路只静态改、待真机验）。
 *
 * - (1) 详情页：shouldAutoResume 纯函数本身不动（见 Fix56Test）；本文件只测
 *   ⑥ 的 shouldShowGridTitle 与 ④ 的 posterRefererAttempt / PosterErrorRing。
 * - (3) 空 tid 浏览兜底：shouldRetryEmptyTidBrowse 判定。
 * - (4) 海报 Referer 三档降级：posterRefererAttempt；失败环形缓冲
 *   PosterErrorRing + posterErrorRecord 字段解析。
 * - (5) 玉蚌含珠 TLS 报错不修：诊断链路已覆盖（pybridge 会话层异常全记
 *   _FETCH_INFO → spiderBrowse 空结果时进 spiderFetchInfo →“测试”文案附
 *   “--- 网络 ---”段），本版无代码改动、无单测。
 */
class Fix69Test {

    // 版号钉按惯例移到 Fix70Test（只留最新版一处）。

    // ---------- (4) B：posterRefererAttempt ----------

    @Test
    fun posterRefererAttempt_threeTiers_inOrder() {
        val pic = "https://img.example.com/a.jpg"
        val site = "https://api.example.com"
        assertEquals(site, posterRefererAttempt(pic, site, 0))
        assertEquals("https://img.example.com", posterRefererAttempt(pic, site, 1))
        assertEquals("", posterRefererAttempt(pic, site, 2))
        assertNull(posterRefererAttempt(pic, site, 3))
        assertNull(posterRefererAttempt(pic, site, -1))
    }

    @Test
    fun posterRefererAttempt_noSiteReferer_skipsDuplicateTier() {
        // 没有源站信息时第 0 档已是图自身 origin，不重复试同一档。
        val pic = "https://img.example.com/a.jpg"
        assertEquals("https://img.example.com", posterRefererAttempt(pic, "", 0))
        assertEquals("", posterRefererAttempt(pic, "", 1))
        assertNull(posterRefererAttempt(pic, "", 2))
    }

    @Test
    fun posterRefererAttempt_siteEqualsPicOrigin_deduped() {
        val pic = "https://api.example.com/a.jpg"
        assertEquals("https://api.example.com", posterRefererAttempt(pic, "https://api.example.com", 0))
        assertEquals("", posterRefererAttempt(pic, "https://api.example.com", 1))
        assertNull(posterRefererAttempt(pic, "https://api.example.com", 2))
    }

    @Test
    fun posterRefererAttempt_emptyPic_onlyNoRefererTier() {
        // pic 为空、但给了源站 Referer 时，第 0 档仍是源站 Referer。
        assertEquals("https://api.example.com", posterRefererAttempt("", "https://api.example.com", 0))
        assertEquals("", posterRefererAttempt("", "https://api.example.com", 1))
        assertNull(posterRefererAttempt("", "https://api.example.com", 2))
        assertEquals("", posterRefererAttempt("", "", 0))
        assertNull(posterRefererAttempt("", "", 1))
    }

    @Test
    fun posterRefererAttempt_attempt0_matchesLegacyPosterReferer() {
        // 第 0 档与旧 posterReferer 同口径，不改现状行为。
        val cases = listOf(
            "https://picmeta2025.sbs/pic.jpg" to "https://api.example.com",
            "https://avre06.com/pic.jpg" to "",
        )
        for ((pic, site) in cases) {
            assertEquals(posterReferer(pic, site), posterRefererAttempt(pic, site, 0))
        }
    }

    // ---------- (3)：shouldRetryEmptyTidBrowse ----------

    @Test
    fun shouldRetryEmptyTidBrowse_blankTidFirstPageEmptyWithRealCat_retries() {
        assertTrue(shouldRetryEmptyTidBrowse("", 1, true, "123"))
    }

    @Test
    fun shouldRetryEmptyTidBrowse_nonBlankTid_noRetry() {
        assertFalse(shouldRetryEmptyTidBrowse("123", 1, true, "123"))
    }

    @Test
    fun shouldRetryEmptyTidBrowse_laterPage_noRetry() {
        assertFalse(shouldRetryEmptyTidBrowse("", 2, true, "123"))
    }

    @Test
    fun shouldRetryEmptyTidBrowse_firstNonEmpty_noRetry() {
        // 空 tid 本来就通的源（如 MacCMS 空 tid = 全部）行为不动。
        assertFalse(shouldRetryEmptyTidBrowse("", 1, false, "123"))
    }

    @Test
    fun shouldRetryEmptyTidBrowse_noRealCategory_noRetry() {
        assertFalse(shouldRetryEmptyTidBrowse("", 1, true, ""))
        assertFalse(shouldRetryEmptyTidBrowse("", 1, true, "   "))
    }

    // ---------- (6)：shouldShowGridTitle ----------

    @Test
    fun shouldShowGridTitle_defaultLoadingEmpty_shows() {
        // 骨架屏加载态标题正常显示，不闪烁。
        assertTrue(shouldShowGridTitle(isDefaultTitle = true, loading = true, listEmpty = true))
    }

    @Test
    fun shouldShowGridTitle_defaultLoadedEmpty_hides() {
        // 加载结束且空（包括出错态）时整个标题不渲染。
        assertFalse(shouldShowGridTitle(isDefaultTitle = true, loading = false, listEmpty = true))
    }

    @Test
    fun shouldShowGridTitle_defaultLoadedNonEmpty_shows() {
        assertTrue(shouldShowGridTitle(isDefaultTitle = true, loading = false, listEmpty = false))
    }

    @Test
    fun shouldShowGridTitle_specificCategoryLoadedEmpty_shows() {
        // 选了具体分类时标题是分类名，不受默认视图这条影响。
        assertTrue(shouldShowGridTitle(isDefaultTitle = false, loading = false, listEmpty = true))
    }

    // ---------- (4) C：PosterErrorRing + posterErrorRecord ----------

    private fun record(atMs: Long = 1L, url: String = "https://img.example.com/a.jpg") =
        PosterErrorRecord(atMs, url, "img.example.com", "/a.jpg", "HTTP 403", 0, true)

    @Test
    fun posterErrorRing_keepsLast100_dropsOldest() {
        val ring = PosterErrorRing(maxSize = 100)
        for (i in 1..105) ring.add(record(atMs = i.toLong()))
        val snap = ring.snapshot()
        assertEquals(100, snap.size)
        assertEquals(6L, snap.first().atMs)
        assertEquals(105L, snap.last().atMs)
    }

    @Test
    fun posterErrorRing_snapshot_isCopyInOrder() {
        val ring = PosterErrorRing()
        ring.add(record(atMs = 1L))
        ring.add(record(atMs = 2L))
        assertEquals(listOf(1L, 2L), ring.snapshot().map { it.atMs })
        ring.clear()
        assertTrue(ring.snapshot().isEmpty())
    }

    @Test
    fun posterErrorRecord_parsesHostPathAndError() {
        val t = java.net.UnknownHostException("img.example.com")
        val r = posterErrorRecord("https://img.example.com/up/a.jpg?x=1", t, refererAttempt = 1, isFinal = false, atMs = 42L)
        assertEquals(42L, r.atMs)
        assertEquals("img.example.com", r.host)
        assertEquals("/up/a.jpg", r.path)
        assertEquals("UnknownHostException: img.example.com", r.error)
        assertEquals(1, r.refererAttempt)
        assertFalse(r.isFinal)
    }

    @Test
    fun posterErrorRecord_badUrl_leavesHostPathEmpty() {
        val r = posterErrorRecord("not a url", RuntimeException("boom"), refererAttempt = 0, isFinal = true, atMs = 7L)
        assertEquals("", r.host)
        assertEquals("", r.path)
        assertEquals("RuntimeException: boom", r.error)
        assertTrue(r.isFinal)
    }

    // ---------- v1.0.69 审计：runCatchingExceptCancellation ----------

    @Test
    fun runCatchingExceptCancellation_propagatesCancellation() {
        try {
            runCatchingExceptCancellation { throw CancellationException("cancelled") }
            fail("取消应原样上抛，不应被吞成 null")
        } catch (e: CancellationException) {
            assertEquals("cancelled", e.message)
        }
    }

    @Test
    fun runCatchingExceptCancellation_ordinaryException_returnsNull() {
        assertNull(runCatchingExceptCancellation { throw RuntimeException("boom") })
        assertEquals(42, runCatchingExceptCancellation { 42 })
    }
}
