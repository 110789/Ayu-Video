package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.48 播放器层单测（PlayerScreen.kt 的纯函数）。
 * 修 3：看门狗剩余时间下限——剩余耗尽时不再返回 0（delay(0) 立即开火），
 * 按最小值 5000ms 计。
 */
class Audit48PlayerTest {

    // ---- 修 3：watchdogRemainingMs 下限保护 ----

    @Test
    fun watchdogRemaining_exhausted_floorNotZero() {
        // 剩余已耗尽：返回最小值 5000ms，不再返回 0——交接后看门狗
        // 绝不在 delay(0) 里立即判定（真因 3）。
        assertEquals(5_000L, watchdogRemainingMs(100_000L, 200_000L))
    }

    @Test
    fun watchdogRemaining_belowFloor_clampedToFloor() {
        // 剩余 4900ms（< 下限）：按 5000ms 计。
        assertEquals(5_000L, watchdogRemainingMs(100_000L, 140_100L))
    }

    @Test
    fun watchdogRemaining_aboveFloor_unchanged() {
        // 剩余 25000ms（> 下限）：原值不动。
        assertEquals(25_000L, watchdogRemainingMs(100_000L, 120_000L))
    }

    @Test
    fun watchdogRemaining_neverLoaded_full() {
        // 未记过（0）：按全额 45 秒计。
        assertEquals(45_000L, watchdogRemainingMs(0L, 1_000_000L))
    }

    @Test
    fun watchdogRemaining_exactFloor_unchanged() {
        // 剩余恰好 5000ms：原值不动。
        assertEquals(5_000L, watchdogRemainingMs(100_000L, 140_000L))
    }
}
