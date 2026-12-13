package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.18：底部 tab 切换节流（TabSwitchThrottle，150ms）。 */
class TabSwitchThrottleTest {

    @Test
    fun firstSwitchAllowed() {
        var now = 1000L
        val t = TabSwitchThrottle(nowMs = { now })
        assertTrue(t.trySwitch())
    }

    @Test
    fun rapidRetapBlockedWithinWindow() {
        var now = 1000L
        val t = TabSwitchThrottle(nowMs = { now })
        assertTrue(t.trySwitch())
        now += 50
        assertFalse(t.trySwitch())
        now += 49 // 99ms < 150ms，仍拦
        assertFalse(t.trySwitch())
    }

    @Test
    fun allowedAtWindowBoundary() {
        var now = 1000L
        val t = TabSwitchThrottle(nowMs = { now })
        assertTrue(t.trySwitch())
        now += 150
        assertTrue(t.trySwitch())
    }

    @Test
    fun twentyRapidTapsCollapseToOne() {
        // 验收情形：手指快速来回点底部 tab 20 次——150ms 内只放行第 1 下，
        // 其余 19 下合并掉，不会把 20 次全量重建堆起来；停下 150ms 后
        // 再点正常放行（连点中的最后一次）。
        var now = 0L
        val t = TabSwitchThrottle(nowMs = { now })
        var allowed = 0
        repeat(20) {
            if (t.trySwitch()) allowed++
            now += 5 // 每 5ms 点一下，20 次共 95ms，全在节流窗内
        }
        assertTrue(allowed == 1)
        now += 150
        assertTrue(t.trySwitch())
    }
}
