package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * v1.0.23：SlidingPillBox 动效曲线测试——overshootEasing 必须是 Android
 * OvershootInterpolator(tension) 的精确等价（Ayu-go 1.0.171
 * placeTabIndicator：350ms + OvershootInterpolator(1.6f)）。
 * 公式 f(t) = (t-1)²·((tension+1)(t-1)+tension)+1。
 */
class PillAnimationTest {

    @Test
    fun `overshoot 1_6 endpoints are 0 and 1`() {
        val e = overshootEasing(1.6f)
        assertEquals(0f, e.transform(0f), 0.0001f)
        assertEquals(1f, e.transform(1f), 0.0001f)
    }

    @Test
    fun `overshoot 1_6 hits 1_075 at half`() {
        // t=0.5: f = (-0.5)²·(2.6·(-0.5)+1.6)+1 = 0.25·0.3+1 = 1.075
        assertEquals(1.075f, overshootEasing(1.6f).transform(0.5f), 0.001f)
    }

    @Test
    fun `overshoot 1_6 stays under 1 before crossing then peaks once near 1_09`() {
        val e = overshootEasing(1.6f)
        // t=0.25: f = (-0.75)²·(2.6·(-0.75)+1.6)+1 = 0.5625·(-0.35)+1 = 0.803125
        assertEquals(0.803f, e.transform(0.25f), 0.001f)
        assertTrue(e.transform(0.3f) < 1f)
        assertTrue(e.transform(0.4f) > 1f)
        var peak = 0f
        var peakT = 0f
        for (i in 1 until 100) {
            val t = i / 100f
            val v = e.transform(t)
            if (v > peak) {
                peak = v
                peakT = t
            }
        }
        // 单次过冲：峰值约 1.09（t≈0.59），全程不回落到 1 以下、不过 1.10。
        assertTrue("peak=$peak", abs(peak - 1.09f) < 0.01f)
        assertTrue("peakT=$peakT", peakT in 0.5f..0.7f)
        assertTrue(e.transform(0.9f) > 1f)
        assertTrue(e.transform(0.99f) > 1f)
    }

    @Test
    fun `overshoot tension 0 is plain quadratic ease out`() {
        // tension=0: f(t) = (t-1)²·(t-1)+1 = (t-1)³+1，无过冲。
        val e = overshootEasing(0f)
        for (i in 0..100) {
            val t = i / 100f
            assertTrue(e.transform(t) <= 1.0001f)
        }
        assertEquals(0.875f, e.transform(0.5f), 0.001f)
    }
}
