package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.48 详情页单测（Screens.kt 的纯函数）。
 * 头图显示状态（headerPosterState）：模糊背景 + Fit 前景，整张显示不裁剪。
 */
class Audit48ScreensTest {

    // ---- v1.0.48：详情头图显示状态 ----

    @Test
    fun headerPosterState_hasPic_showsPoster() {
        // 有图未失败 → 海报（模糊背景 + Fit 前景）。
        assertEquals(HeaderPosterState.POSTER, headerPosterState(true, false))
    }

    @Test
    fun headerPosterState_noPic_placeholder() {
        // 无图 → 渐变占位。
        assertEquals(HeaderPosterState.PLACEHOLDER, headerPosterState(false, false))
    }

    @Test
    fun headerPosterState_failed_showsFailed() {
        // 失败 → 失败占位（点按重试），失败优先于有图。
        assertEquals(HeaderPosterState.FAILED, headerPosterState(true, true))
        assertEquals(HeaderPosterState.FAILED, headerPosterState(false, true))
    }
}
