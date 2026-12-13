package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.72 实现员 I：全 App 自动切换判定审查（用户 2026-12-10 16:17 补充，
 * P0）——慢但能播/能拉到内容 ≠ 失败，只在真失败/真卡死到播不下去时才切；
 * 切走时的提示必须写真实原因，不许把慢写成超时。
 *
 * 覆盖：换源提示按原因写（switchNoticeFor/switchToSourceNoticeFor）、
 * 缓冲看门狗按位置前进判（shouldFireBufferWatchdog）、入口守卫只拦反复
 * 缓冲（shouldSuppressStallSwitch）、StallDetector 慢但在前进不触发且
 * 真卡死仍触发、RebufferTracker 3 次仍触发且窗口外不攒、首帧看门狗已出
 * 首帧不触发。
 */
class Fix72SwitchAdjudicationTest {

    // ---- 换源提示：按真实原因写，卡住/缓冲绝不写成“超时” ----

    @Test
    fun notice_manual_isNotFailure() {
        assertEquals("正在切换线路…", switchNoticeFor(SwitchCause.FAILURE, manual = true))
    }

    @Test
    fun notice_timeout() {
        assertEquals("连接超时，正在切换线路…", switchNoticeFor(SwitchCause.TIMEOUT))
    }

    @Test
    fun notice_stalled_doesNotSayTimeout() {
        val n = switchNoticeFor(SwitchCause.STALLED)
        assertEquals("播放卡住，正在切换线路…", n)
        assertFalse("卡住触发的提示不许写成超时：$n", n.contains("超时"))
    }

    @Test
    fun notice_rebuffering_doesNotSayTimeout() {
        val n = switchNoticeFor(SwitchCause.REBUFFERING)
        assertEquals("播放中反复缓冲，正在切换线路…", n)
        assertFalse("反复缓冲触发的提示不许写成超时：$n", n.contains("超时"))
    }

    @Test
    fun notice_failure() {
        assertEquals("播放失败，正在切换线路…", switchNoticeFor(SwitchCause.FAILURE))
    }

    @Test
    fun notice_toSource_stalled() {
        val n = switchToSourceNoticeFor(SwitchCause.STALLED, "源A")
        assertTrue(n.contains("源A") && n.contains("播放卡住"))
        assertFalse("跨源提示也不许把卡住写成超时：$n", n.contains("超时"))
    }

    @Test
    fun notice_toSource_timeout() {
        assertEquals("连接超时，正在切换到源A…", switchToSourceNoticeFor(SwitchCause.TIMEOUT, "源A"))
    }

    @Test
    fun notice_toSource_rebuffering() {
        val n = switchToSourceNoticeFor(SwitchCause.REBUFFERING, "源A")
        assertTrue(n.contains("源A") && n.contains("反复缓冲"))
        assertFalse(n.contains("超时"))
    }

    @Test
    fun notice_toSource_failure() {
        assertEquals("播放失败，正在切换到源A…", switchToSourceNoticeFor(SwitchCause.FAILURE, "源A"))
    }

    // ---- 缓冲看门狗：慢但在前进不切，真卡死（45 秒位置不动）才切 ----

    @Test
    fun bufferWatchdog_frozen45s_fires() {
        assertTrue(
            shouldFireBufferWatchdog(
                buffering = true, playerError = null, switching = false,
                userPaused = false, positionAdvanced = false,
            ),
        )
    }

    @Test
    fun bufferWatchdog_positionAdvanced_doesNotFire() {
        // 慢但在前进：缓冲期内位置动过，不切。playing 根本不是本函数的参数——
        // 系统内核中途缓冲时 playing 仍为真，旧 !playing 门因此漏掉单次缓冲
        // 超 45 秒的真卡死（已知缺口），新判定只看位置。
        assertFalse(
            shouldFireBufferWatchdog(
                buffering = true, playerError = null, switching = false,
                userPaused = false, positionAdvanced = true,
            ),
        )
    }

    @Test
    fun bufferWatchdog_userPaused_doesNotFire() {
        assertFalse(
            shouldFireBufferWatchdog(
                buffering = true, playerError = null, switching = false,
                userPaused = true, positionAdvanced = false,
            ),
        )
    }

    @Test
    fun bufferWatchdog_errorOrSwitchingOrNotBuffering_doesNotFire() {
        assertFalse(shouldFireBufferWatchdog(true, "播不了", false, false, false))
        assertFalse(shouldFireBufferWatchdog(true, null, true, false, false))
        assertFalse(shouldFireBufferWatchdog(false, null, false, false, false))
    }

    // ---- 入口守卫：只拦反复缓冲，不拦 StallDetector 的真卡死 verdict ----

    @Test
    fun guard_stallVerdict_neverSuppressed() {
        // 单冻 8 秒 / 60 秒内 2 次卡顿：触发时距上次前进约 2 秒，旧守卫
        // （不分种类一律拦 3 秒）会把真卡死吞掉；新守卫对 STALLED 恒不拦。
        assertFalse(shouldSuppressStallSwitch(SwitchCause.STALLED, true, 2000L))
        assertFalse(shouldSuppressStallSwitch(SwitchCause.STALLED, true, 500L))
        assertFalse(shouldSuppressStallSwitch(SwitchCause.STALLED, false, 0L))
    }

    @Test
    fun guard_rebuffer_recentAdvance_suppressed() {
        // 反复缓冲触发、3 秒内位置刚前进过 = 在播，换线是误报，不切。
        assertTrue(shouldSuppressStallSwitch(SwitchCause.REBUFFERING, true, 2000L))
        assertTrue(shouldSuppressStallSwitch(SwitchCause.REBUFFERING, true, 0L))
    }

    @Test
    fun guard_rebuffer_noRecentAdvance_notSuppressed() {
        assertFalse(shouldSuppressStallSwitch(SwitchCause.REBUFFERING, true, 5000L))
        assertFalse(shouldSuppressStallSwitch(SwitchCause.REBUFFERING, false, 0L))
    }

    @Test
    fun guard_timeoutOrFailure_neverSuppressed() {
        assertFalse(shouldSuppressStallSwitch(SwitchCause.TIMEOUT, true, 0L))
        assertFalse(shouldSuppressStallSwitch(SwitchCause.FAILURE, true, 0L))
    }

    // ---- StallDetector：慢但在前进永不触发（位置一前进就清零）----

    @Test
    fun stallDetector_slowButAdvancingWithBuffers_neverTriggers() {
        val d = StallDetector()
        var now = 0L
        fun tick(p: Long, buffering: Boolean = false) {
            val r = d.onTick(p, now, paused = false, isLive = false, buffering = buffering)
            assertTrue("慢但在前进时不应触发，pos=$p now=$now 触发：$r", r == null)
            now += 500L
        }
        // 先播起来。
        var pos = 0L
        repeat(11) { tick(pos); pos += 500L }
        // 反复“缓冲 1.5 秒 → 前进 1 秒”：慢但一直在前进，6 轮也不触发。
        repeat(6) {
            repeat(3) { tick(pos, buffering = true) }
            tick(pos + 500L); pos += 500L
            tick(pos); pos += 500L
        }
    }

    @Test
    fun stallDetector_twoShortFreezesWithin60s_stillTriggers() {
        // v1.0.101：4 秒计次、60 秒内 3 次触发；两次短冻不切走。
        val d = StallDetector()
        var now = 0L
        fun tick(p: Long): String? {
            val r = d.onTick(p, now, paused = false, isLive = false)
            now += 500L
            return r
        }
        var pos = 0L
        repeat(11) { tick(pos); pos += 500L }
        repeat(11) { tick(pos) }
        repeat(7) { tick(pos + 500L); pos += 500L }
        val second = (0 until 11).map { tick(pos) }.filterNotNull()
        assertTrue("第二次冻不触发：$second", second.isEmpty())
        repeat(7) { tick(pos + 500L); pos += 500L }
        val third = (0 until 11).map { tick(pos) }.filterNotNull()
        assertEquals(1, third.size)
        assertTrue(third[0].contains("60 秒内"))
    }

    // ---- RebufferTracker：真反复缓冲保护不削弱，窗口外不攒 ----

    @Test
    fun rebufferTracker_threeIn60s_stillPendsSwitch() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(20_000L)
        t.onRebuffer(40_000L)
        assertTrue(t.consumeSwitchRequest())
        assertFalse("一次换线请求只消费一次", t.consumeSwitchRequest())
    }

    @Test
    fun rebufferTracker_spacedOut_doesNotPend() {
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(61_000L)
        t.onRebuffer(122_000L)
        assertFalse(t.consumeSwitchRequest())
    }

    // ---- 首帧看门狗：已出首帧恒不触发（位置前进会置 firstFrameDone，
    // 轮询里已实现；这里只钉纯函数侧）----

    @Test
    fun firstFrameWatchdog_firstFrameDone_neverFires() {
        assertFalse(
            shouldFireFirstFrameWatchdog(
                firstFrameDone = true, playerError = null, switching = false,
                epLoading = false, isPlaying = true, isBuffering = false,
            ),
        )
    }
}
