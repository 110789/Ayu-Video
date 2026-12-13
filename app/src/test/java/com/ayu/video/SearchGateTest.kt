package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.25 搜索提交触发（纯逻辑测试）：
 * - 敲键永远不触发搜索（1.0.24 输个“至”就“正在搜全部源…”是毛病）；
 * - 只有提交（键盘搜索键 / 搜索按钮 / 点历史词条）才搜，空词不搜；
 * - 代号守卫：新搜索开始后，旧搜索的结果一律丢弃。
 */
class SearchGateTest {

    @Test
    fun canSubmit_blankNeverSearches() {
        assertFalse(SearchSubmitGate.canSubmit(""))
        assertFalse(SearchSubmitGate.canSubmit("   "))
        assertFalse(SearchSubmitGate.canSubmit("\n"))
    }

    @Test
    fun canSubmit_nonBlankSearches() {
        assertTrue(SearchSubmitGate.canSubmit("至"))
        assertTrue(SearchSubmitGate.canSubmit("  星河  "))
    }

    @Test
    fun generation_oldGenDiscardedAfterNext() {
        val g = SearchGeneration()
        val first = g.next()
        assertTrue(g.isCurrent(first))
        val second = g.next()
        assertFalse(g.isCurrent(first))
        assertTrue(g.isCurrent(second))
        assertEquals(first + 1, second)
    }

    // ---------- v1.0.31：慢源不拖住完成状态 ----------

    @Test
    fun searchFinish_macLaneDone_spidersPending() {
        // 38 个源里 MacCMS 全回、蜘蛛还挂着——loading 照收，蜘蛛迟到追加。
        assertTrue(
            Repo.searchShouldFinish(macDone = 30, macTotal = 30, totalDone = 30, total = 38, elapsedMs = 1200),
        )
    }

    @Test
    fun searchFinish_slowMacSourceStillWaitsUntilGrace() {
        // 快车道还没全回、宽限没到——继续等（另一个 MacCMS 可能下一秒就回）。
        assertFalse(
            Repo.searchShouldFinish(macDone = 29, macTotal = 30, totalDone = 29, total = 38, elapsedMs = 1200),
        )
        // 宽限 5 秒一到就收，不等那个慢源。
        assertTrue(
            Repo.searchShouldFinish(macDone = 29, macTotal = 30, totalDone = 29, total = 38, elapsedMs = 5000),
        )
    }

    @Test
    fun searchFinish_allDoneAndSpiderOnly() {
        assertTrue(
            Repo.searchShouldFinish(macDone = 2, macTotal = 2, totalDone = 3, total = 3, elapsedMs = 500),
        )
        // 没有 MacCMS 源：第一组回来就收，不等其余蜘蛛。
        assertTrue(
            Repo.searchShouldFinish(macDone = 0, macTotal = 0, totalDone = 1, total = 8, elapsedMs = 800),
        )
    }

    @Test
    fun searchFinish_nothingYetNoGrace() {
        // 一组没回、宽限没到——继续等。
        assertFalse(
            Repo.searchShouldFinish(macDone = 0, macTotal = 0, totalDone = 0, total = 8, elapsedMs = 800),
        )
        assertFalse(
            Repo.searchShouldFinish(macDone = 0, macTotal = 30, totalDone = 0, total = 38, elapsedMs = 0),
        )
    }

    @Test
    fun searchTimeouts_areFiveSeconds() {
        // 汇报承诺的数值：单源截断 5 秒、loading 宽限 5 秒。
        assertEquals(5000L, Repo.SEARCH_SOURCE_TIMEOUT_MS)
        assertEquals(5000L, Repo.SEARCH_EARLY_FINISH_MS)
    }
}
