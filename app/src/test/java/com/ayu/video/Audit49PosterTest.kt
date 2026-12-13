package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.49 详情页横排头图单测。
 *
 * 用户原话（2026-12-09 13:57）：“还有这个视频详情页的海报，让它不要这样
 * 显示啊，这竖着看着有点丑，让它横屏显示，而且可以显示完整的海报”；
 * 旋转方案用户看预览后否了——“你不要旋转了，没有正方向的吗”；横排预览
 * 用户 14:05 拍板“行吧，就这样做吧”。
 *
 * 横排：左边一张竖版海报小图（正方向、Fit 完整显示不裁剪，115dp 宽、2:3），
 * 右边依次是标题、副标题、简介、主演/导演、线路 pill；下面通栏是播放按钮行；
 * v1.0.48 的竖海报 + 模糊背景彻底去掉。布局本身是 Compose 代码（JVM 测不到
 * 排版），这里断言它依赖的纯函数：海报尺寸与宽高比。
 */
class Audit49PosterTest {

    @Test
    fun detailHeaderPosterSize_defaultIs115x172_5() {
        val (w, h) = detailHeaderPosterSize()
        assertEquals(115f, w, 0.001f)
        assertEquals(172.5f, h, 0.001f)
    }

    @Test
    fun detailHeaderPosterSize_ratioIs2to3Portrait() {
        // 竖版 2:3——宽 / 高 = 2/3，正方向不旋转。
        val (w, h) = detailHeaderPosterSize()
        assertEquals(2f / 3f, w / h, 0.001f)
        assertEquals(1.5f, h / w, 0.001f)
    }

    @Test
    fun detailHeaderPosterSize_scalesWithWidth() {
        val (w, h) = detailHeaderPosterSize(100f)
        assertEquals(100f, w, 0.001f)
        assertEquals(150f, h, 0.001f)
    }

    @Test
    fun headerPosterState_posterWhenHasPicAndNotFailed() {
        // 横排仍用同一状态机：有图未失败 → 海报小图；失败 → 失败占位（点按重试）；
        // 无图 → 占位。失败优先于有图。
        assertEquals(HeaderPosterState.POSTER, headerPosterState(hasPic = true, failed = false))
        assertEquals(HeaderPosterState.FAILED, headerPosterState(hasPic = true, failed = true))
        assertEquals(HeaderPosterState.PLACEHOLDER, headerPosterState(hasPic = false, failed = false))
    }
}
