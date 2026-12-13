package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.27：画中画窗口比例（pipAspectRatio）纯函数测试。
 * 用视频原始尺寸，夹在系统允许的 0.42（≈1/2.39）~ 2.39 之间；
 * 尺寸未知时默认 16:9。返回 (分子, 分母)，调用方再包 Rational。
 */
class PipTest {

    @Test
    fun aspectRatio_usesVideoSize() {
        assertEquals(1777 to 1000, pipAspectRatio(1920, 1080))
    }

    @Test
    fun aspectRatio_clampsToSystemRange() {
        // 超宽 21:9 正常（2.33 < 2.39）
        assertEquals(2333 to 1000, pipAspectRatio(2520, 1080))
        // 过宽夹到 2.39
        assertEquals(2390 to 1000, pipAspectRatio(4000, 1000))
        // 过窄夹到 1/2.39 ≈ 0.418
        assertEquals(418 to 1000, pipAspectRatio(1000, 4000))
    }

    @Test
    fun aspectRatio_unknownSizeDefaultsTo16x9() {
        assertEquals(1777 to 1000, pipAspectRatio(0, 0))
    }
}
