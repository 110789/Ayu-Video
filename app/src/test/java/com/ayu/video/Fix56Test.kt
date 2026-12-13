package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.56：两个 bug 的回归（纯函数，不用 Compose 运行时）。
 * A：详情页两个“收起”——上方改名“收起播放器”+ 边缘手势排除是 UI 层，
 * JVM 测不到，见 NOTES §49 待验；这里只测自动续播判定 shouldAutoResume
 *（用户主动收起后不再自动顶起播放器）。
 * B：播放中反复缓冲自动换线——RebufferTracker：只计首帧后的进缓冲，
 * 60 秒内 3 次才触发一次换线；StallDetector / 45 秒看门狗够不着反复缓冲
 * 的原因见 StallDetector.kt 里的说明。
 */
class Fix56Test {

    // ---- shouldAutoResume ----

    @Test
    fun shouldAutoResume_allGood_returnsTrue() {
        assertTrue(shouldAutoResume(autoPlay = true, detailDone = true, inlinePlaying = false, resolving = false, userCollapsedInline = false))
    }

    @Test
    fun shouldAutoResume_userCollapsed_blocksResume() {
        // 用户主动点“收起播放器”后，自动续播不再把它顶起来。
        assertFalse(shouldAutoResume(autoPlay = true, detailDone = true, inlinePlaying = false, resolving = false, userCollapsedInline = true))
    }

    @Test
    fun shouldAutoResume_notAutoPlay_returnsFalse() {
        assertFalse(shouldAutoResume(autoPlay = false, detailDone = true, inlinePlaying = false, resolving = false, userCollapsedInline = false))
    }

    @Test
    fun shouldAutoResume_detailNotDone_returnsFalse() {
        assertFalse(shouldAutoResume(autoPlay = true, detailDone = false, inlinePlaying = false, resolving = false, userCollapsedInline = false))
    }

    @Test
    fun shouldAutoResume_alreadyPlaying_returnsFalse() {
        assertFalse(shouldAutoResume(autoPlay = true, detailDone = true, inlinePlaying = true, resolving = false, userCollapsedInline = false))
    }

    @Test
    fun shouldAutoResume_resolving_returnsFalse() {
        assertFalse(shouldAutoResume(autoPlay = true, detailDone = true, inlinePlaying = false, resolving = true, userCollapsedInline = false))
    }

    // ---- RebufferTracker ----

    @Test
    fun rebufferTracker_oneEvent_noSwitch() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        assertFalse(t.consumeSwitchRequest())
    }

    @Test
    fun rebufferTracker_twoEventsInWindow_noSwitch() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(30_000L)
        assertFalse(t.consumeSwitchRequest())
    }

    @Test
    fun rebufferTracker_threeEventsInWindow_switchOnce() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(20_000L)
        t.onRebuffer(40_000L)
        assertTrue(t.consumeSwitchRequest())
        // 只返回一次，第二次消费为空。
        assertFalse(t.consumeSwitchRequest())
    }

    @Test
    fun rebufferTracker_eventsAcrossWindow_doNotAccumulate() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(30_000L)
        // 第 3 次落在新窗口（距窗口起点 61 秒），计数重起为 1，不触发。
        t.onRebuffer(61_000L)
        assertFalse(t.consumeSwitchRequest())
        // 新窗口内再攒 2 次，凑够 3 次才触发。
        t.onRebuffer(70_000L)
        t.onRebuffer(80_000L)
        assertTrue(t.consumeSwitchRequest())
    }

    @Test
    fun rebufferTracker_reset_clearsPendingAndCount() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(10_000L)
        t.onRebuffer(20_000L)
        assertTrue(t.consumeSwitchRequest())
        t.reset()
        // reset 后重新计：一次进缓冲不够触发。
        t.onRebuffer(30_000L)
        assertFalse(t.consumeSwitchRequest())
        assertEquals(false, t.consumeSwitchRequest())
    }

    @Test
    fun rebufferTracker_resetBeforeTrigger_clearsCount() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(10_000L)
        t.reset()
        t.onRebuffer(20_000L)
        t.onRebuffer(30_000L)
        // reset 后只攒了 2 次，不触发。
        assertFalse(t.consumeSwitchRequest())
    }
}
