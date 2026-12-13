package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.65 单测。
 * - 任务一：回顶部按钮显隐判定纯函数 shouldShowBackToTop（BackToTopButton.kt）：
 *   顶部不显示 / 滚过约一屏显示 / 回顶后隐藏；另有阈值边界与 index>0 用例。
 *   组件本身（AnimatedVisibility、Canvas 火箭、接线）是 Compose 层，JVM
 *   单测覆盖不到，待真机验。
 * - 任务二：“我的”页改名只有 MyScreen.kt 一行文案（"JS 扩展"→"加扩展"），
 *   无涉及行文案的测试（JsGateTest 钉的是 Store 诊断 reason 里的“JS 扩展”，
 *   不动它），故无随之更新的测试。
 */
class Fix65Test {

    // ---------- 任务一：显隐判定 ----------

    @Test
    fun backToTop_top_hidden() {
        assertFalse(shouldShowBackToTop(0, 0, 1000))
    }

    @Test
    fun backToTop_belowThreshold_hidden() {
        // 滚出 899px，不到 0.9 倍视口高（900px），不显示。
        assertFalse(shouldShowBackToTop(0, 899, 1000))
    }

    @Test
    fun backToTop_atThreshold_hidden() {
        // 恰好 0.9 倍：判定是严格大于，不显示。
        assertFalse(shouldShowBackToTop(0, 900, 1000))
    }

    @Test
    fun backToTop_overThreshold_shown() {
        // 滚出 901px，超过 0.9 倍视口高，显示。
        assertTrue(shouldShowBackToTop(0, 901, 1000))
    }

    @Test
    fun backToTop_secondItem_shown() {
        // 首个可见项已不是第 0 项：哪怕偏移为 0 也显示。
        assertTrue(shouldShowBackToTop(1, 0, 1000))
        assertTrue(shouldShowBackToTop(3, 200, 800))
    }

    @Test
    fun backToTop_afterScrollToTop_hidden() {
        // 回顶后（index 0、偏移 0）隐藏——与“顶部不显示”同一判定。
        assertFalse(shouldShowBackToTop(0, 0, 1000))
        assertFalse(shouldShowBackToTop(0, 0, 500))
    }

    @Test
    fun backToTop_smallViewport_threshold() {
        // 视口 500px 时阈值 450px：451 显示、450 不显示。
        assertTrue(shouldShowBackToTop(0, 451, 500))
        assertFalse(shouldShowBackToTop(0, 450, 500))
    }

    @Test
    fun backToTop_zeroViewport_noCrash() {
        // 视口高未量出（0）时不显示、不抛错；index>0 仍显示。
        assertFalse(shouldShowBackToTop(0, 0, 0))
        assertFalse(shouldShowBackToTop(0, 100, 0))
        assertTrue(shouldShowBackToTop(1, 0, 0))
    }

    // 注：本文件 v1.0.65 时曾钉版本号（version_1_0_65），v1.0.66 起版
    // 本钉子只留最新版 Fix66Test 一处，旧钉已删——否则每次升版旧钉必炸。
}
