package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.21 画面尺寸（纯 Kotlin，不依赖 Android 运行时）：
 * computeVideoTransform 把视频原始尺寸映射到视图里的目标矩形，
 * normalizeAspect 迁移旧存量选项名。
 *
 * 关键语义（1.0.20 的公式是错的）：TextureView 的纹理默认已拉伸到
 * 视图大小，setTransform 作用在视图大小的四边形上，所以矩阵的缩放
 * 因子是目标矩形相对视图的比例 (dw/vw, dh/vh)，不是相对视频原始尺寸
 * (dw/iw, dh/ih)。旧公式把 1080p 片子在横屏视图里放大 ~1.17 倍，
 * 正脸被裁掉。
 * 测试里用“显示框”断言：显示宽 = scaleX×视图宽、显示高 = scaleY×
 * 视图高；原始尺寸/铺满模式下显示框宽高比必须等于视频原始宽高比。
 * 视图 1000×500（2:1）、视频 1920×1080（16:9）作基准。
 */
class AspectTransformTest {

    private fun eq(a: Float, b: Float) = assertTrue("$a != $b", kotlin.math.abs(a - b) < 0.01f)

    /** 显示框宽高比（scaleX×视图宽 / scaleY×视图高），应等于视频原始宽高比。 */
    private fun shownAspect(t: VideoTransform, viewW: Int, viewH: Int) =
        (t.scaleX * viewW) / (t.scaleY * viewH)

    @Test
    fun fitKeepsRatioCentered() {
        // 原始尺寸：按原始比例完整显示——显示框 888.9×500（= 视频 1920×1080
        // 按 500/1080 缩），居中，上下贴边、左右留黑边；显示框宽高比 = 16:9。
        val t = computeVideoTransform("原始尺寸", 1000, 500, 1920, 1080)
        eq(t.scaleX, (1920f * 500f / 1080f) / 1000f)
        eq(t.scaleY, 1f)
        eq(t.dx, (1000f - 1920f * 500f / 1080f) / 2f)
        eq(t.dy, 0f)
        eq(shownAspect(t, 1000, 500), 1920f / 1080f)
        assertTrue(t.scaleX * 1000f <= 1000f && t.scaleY * 500f <= 500f)
    }

    @Test
    fun fitNeverCropsWiderView() {
        // 简报必备：16:9 片子在更宽的画面（2560×1080）里，原始尺寸模式下
        // 显示框 = 视频原尺寸 1920×1080，完整显示不裁（左右留黑边）。
        val t = computeVideoTransform("原始尺寸", 2560, 1080, 1920, 1080)
        eq(t.scaleX * 2560f, 1920f)
        eq(t.scaleY * 1080f, 1080f)
        eq(t.dx, 320f)
        eq(t.dy, 0f)
        eq(shownAspect(t, 2560, 1080), 1920f / 1080f)
    }

    @Test
    fun fitNeverCropsTallerView() {
        // 简报必备：16:9 片子在更高的画面（1920×1440）里，原始尺寸模式下
        // 显示框 = 视频原尺寸 1920×1080，完整显示不裁（上下留黑边）。
        val t = computeVideoTransform("原始尺寸", 1920, 1440, 1920, 1080)
        eq(t.scaleX * 1920f, 1920f)
        eq(t.scaleY * 1440f, 1080f)
        eq(t.dx, 0f)
        eq(t.dy, 180f)
        eq(shownAspect(t, 1920, 1440), 1920f / 1080f)
    }

    @Test
    fun coverFillsWithoutDistortion() {
        // 铺满屏幕：等比放大填满——显示框 1000×562.5，宽贴边、高超出裁掉
        // （dy 为负），显示框宽高比仍 = 16:9（不变形）。
        val t = computeVideoTransform("铺满屏幕", 1000, 500, 1920, 1080)
        eq(t.scaleX, 1f)
        eq(t.scaleY, (1080f * 1000f / 1920f) / 500f)
        eq(t.dx, 0f)
        eq(t.dy, (500f - 1080f * 1000f / 1920f) / 2f)
        assertTrue(t.dy < 0f)
        eq(shownAspect(t, 1000, 500), 1920f / 1080f)
    }

    @Test
    fun coverCropsInWiderView() {
        // 简报必备：铺满模式在更宽画面里才裁——显示框 2560×1440，宽贴边、
        // 高超出 360（上下各裁 180），这是铺满本应有的行为，原始尺寸不许。
        val t = computeVideoTransform("铺满屏幕", 2560, 1080, 1920, 1080)
        eq(t.scaleX * 2560f, 2560f)
        eq(t.scaleY * 1080f, 1440f)
        eq(t.dx, 0f)
        eq(t.dy, -180f)
        eq(shownAspect(t, 2560, 1080), 1920f / 1080f)
    }

    @Test
    fun stretchFillsExactly() {
        // 拉伸铺满：变形填满——显示框 = 视图本身 1000×500，矩阵是单位变换
        // （scaleX=scaleY=1、dx=dy=0），显示框宽高比 2:1 ≠ 视频 16:9（故意变形）。
        val t = computeVideoTransform("拉伸铺满", 1000, 500, 1920, 1080)
        eq(t.scaleX, 1f)
        eq(t.scaleY, 1f)
        eq(t.dx, 0f)
        eq(t.dy, 0f)
        eq(t.scaleX * 1000f, 1000f)
        eq(t.scaleY * 500f, 500f)
        assertTrue(kotlin.math.abs(shownAspect(t, 1000, 500) - 1920f / 1080f) > 0.1f)
    }

    @Test
    fun forcedRatioMatchesVideoIsSameAsFit() {
        // 16:9 的片子强制 16:9 = 原始尺寸（同一张画面，这正是旧版“重复”的根因；
        // 两者是不同功能：一个跟原片走、一个强制，但对 16:9 的片子画面相同）。
        // 注意：两路算 dw 的浮点路径不同（1920×(500/1080) vs 500×(16/9)），
        // 末位 ulp 可能差 1，按 0.01 容差逐项比，不用 data class 的精确 equals。
        val fit = computeVideoTransform("原始尺寸", 1000, 500, 1920, 1080)
        val forced = computeVideoTransform("16:9", 1000, 500, 1920, 1080)
        eq(fit.scaleX, forced.scaleX)
        eq(fit.scaleY, forced.scaleY)
        eq(fit.dx, forced.dx)
        eq(fit.dy, forced.dy)
    }

    @Test
    fun forced43StretchesNarrower() {
        // 16:9 的片子强制 4:3：横向压窄（显示框 666.7×500），居中，左右留边。
        val t = computeVideoTransform("4:3", 1000, 500, 1920, 1080)
        eq(t.scaleX, (500f * 4f / 3f) / 1000f)
        eq(t.scaleY, 1f)
        eq(t.dx, (1000f - 500f * 4f / 3f) / 2f)
        eq(t.dy, 0f)
        assertTrue(t.scaleX < t.scaleY)
    }

    @Test
    fun forced219Letterboxes() {
        // 16:9 的片子强制 21:9：取视图内最大的 21:9 矩形（1000×428.6），上下留黑边。
        val t = computeVideoTransform("21:9", 1000, 500, 1920, 1080)
        eq(t.scaleX, 1f)
        eq(t.scaleY, (1000f * 9f / 21f) / 500f)
        eq(t.dx, 0f)
        eq(t.dy, (500f - 1000f * 9f / 21f) / 2f)
        assertTrue(t.dy > 0f)
    }

    @Test
    fun unknownModeFallsBackToFit() {
        // 未知选项名按原始尺寸算，不崩。
        val t = computeVideoTransform("xxx", 1000, 500, 1920, 1080)
        assertEquals(computeVideoTransform("原始尺寸", 1000, 500, 1920, 1080), t)
    }

    @Test
    fun invalidSizesReturnIdentity() {
        // 尺寸非法（0 或负数）返回单位变换，调用方不应用。
        val id = VideoTransform(1f, 1f, 0f, 0f)
        assertEquals(id, computeVideoTransform("原始尺寸", 0, 500, 1920, 1080))
        assertEquals(id, computeVideoTransform("原始尺寸", 1000, 0, 1920, 1080))
        assertEquals(id, computeVideoTransform("原始尺寸", 1000, 500, 0, 1080))
        assertEquals(id, computeVideoTransform("原始尺寸", 1000, 500, 1920, 0))
        assertEquals(id, computeVideoTransform("原始尺寸", -100, 500, 1920, 1080))
    }

    @Test
    fun aspectGroupsAreSixOptions() {
        // 两组共 6 个选项，无 9:16、无“裁剪铺满”、无“自适应”；设置页与面板共用同一套。
        assertEquals(2, ASPECT_GROUPS.size)
        assertEquals(6, ASPECTS.size)
        assertTrue("9:16" !in ASPECTS)
        assertTrue("裁剪铺满" !in ASPECTS)
        assertTrue("自适应" !in ASPECTS)
        assertEquals(listOf("原始尺寸", "铺满屏幕", "拉伸铺满"), ASPECT_GROUPS[0].second)
        assertEquals(listOf("16:9", "4:3", "21:9"), ASPECT_GROUPS[1].second)
    }

    @Test
    fun normalizeAspectMigratesOldValues() {
        assertEquals("铺满屏幕", normalizeAspect("裁剪铺满"))
        assertEquals("原始尺寸", normalizeAspect("9:16"))
        assertEquals("原始尺寸", normalizeAspect("自适应"))
        assertEquals("原始尺寸", normalizeAspect("原始尺寸"))
        assertEquals("拉伸铺满", normalizeAspect("拉伸铺满"))
        assertEquals("16:9", normalizeAspect("16:9"))
        assertEquals("原始尺寸", normalizeAspect("xxx"))
        assertEquals("原始尺寸", normalizeAspect(""))
    }

    @Test
    fun aspectDescriptionsAreAccurate() {
        // 说明按预览的准确写法：每行都要讲清“变不变形、裁不裁、黑边还在不在”；
        // 不许再写“宽屏比例/传统比例/竖屏比例”这类含糊词。
        assertEquals("按视频原始比例完整显示，不裁剪、不变形，有黑边也不动", aspectDesc("原始尺寸"))
        assertEquals("按原始比例放大填满，超出部分裁掉，不变形", aspectDesc("铺满屏幕"))
        assertEquals("变形拉伸填满整个屏幕，没有黑边，画面会变胖或变瘦", aspectDesc("拉伸铺满"))
        assertEquals("强制按 16:9 显示，原片不是 16:9 时画面会被拉伸", aspectDesc("16:9"))
        assertEquals("强制按 4:3 显示，原片不是 4:3 时画面会被拉伸", aspectDesc("4:3"))
        assertEquals("强制按 21:9 显示，原片不是 21:9 时画面会被拉伸", aspectDesc("21:9"))
        assertEquals("", aspectDesc("xxx"))
    }

    // ---------- v1.0.25：直播画面尺寸复用 ----------
    // 直播播放器只加了一个“画面”入口按钮，面板、6 个选项、transform
    // 矩阵全是点播那套共用的（computeVideoTransform + ASPECT_GROUPS）。
    // 下面用直播典型尺寸验同一套函数：16:9 直播源（1920×1080）在横屏
    // 手机视图（2400×1080）里，6 个选项的显示框都算对；再补一个 4:3
    // 老台（1440×1080）的原始尺寸。

    @Test
    fun liveSize_fitInLandscapeView() {
        // 原始尺寸：1920×1080 原样放，左右各留 240 黑边，不裁。
        val t = computeVideoTransform("原始尺寸", 2400, 1080, 1920, 1080)
        eq(t.scaleX * 2400f, 1920f)
        eq(t.scaleY * 1080f, 1080f)
        eq(t.dx, 240f)
        eq(t.dy, 0f)
        eq(shownAspect(t, 2400, 1080), 1920f / 1080f)
    }

    @Test
    fun liveSize_coverInLandscapeView() {
        // 铺满屏幕：按 1.25 放大填满，上下各裁 135，不变形。
        val t = computeVideoTransform("铺满屏幕", 2400, 1080, 1920, 1080)
        eq(t.scaleX * 2400f, 2400f)
        eq(t.scaleY * 1080f, 1350f)
        eq(t.dx, 0f)
        eq(t.dy, -135f)
        eq(shownAspect(t, 2400, 1080), 1920f / 1080f)
    }

    @Test
    fun liveSize_stretchInLandscapeView() {
        // 拉伸铺满：16:9 源进 2400×1080（已是 16:9）就是单位变换。
        val t = computeVideoTransform("拉伸铺满", 2400, 1080, 1920, 1080)
        eq(t.scaleX, 1f)
        eq(t.scaleY, 1f)
        eq(t.dx, 0f)
        eq(t.dy, 0f)
    }

    @Test
    fun liveSize_forcedRatiosInLandscapeView() {
        // 16:9：与原始尺寸同框（源本身就是 16:9）。
        val t169 = computeVideoTransform("16:9", 2400, 1080, 1920, 1080)
        eq(t169.scaleX * 2400f, 1920f)
        eq(t169.scaleY * 1080f, 1080f)
        // 4:3：1440×1080 居中，左右各留 480。
        val t43 = computeVideoTransform("4:3", 2400, 1080, 1920, 1080)
        eq(t43.scaleX * 2400f, 1440f)
        eq(t43.scaleY * 1080f, 1080f)
        eq(t43.dx, 480f)
        eq(t43.dy, 0f)
        // 21:9：2400×1028.6 居中，上下各留约 25.7。
        val t219 = computeVideoTransform("21:9", 2400, 1080, 1920, 1080)
        eq(t219.scaleX * 2400f, 2400f)
        eq(t219.scaleY * 1080f, 2400f / (21f / 9f))
        eq(t219.dx, 0f)
        eq(t219.dy, (1080f - 2400f / (21f / 9f)) / 2f)
    }

    @Test
    fun liveSize_4x3SourceFitInLandscapeView() {
        // 4:3 老台（1440×1080）原始尺寸：1440×1080 原样放，左右各留 480。
        val t = computeVideoTransform("原始尺寸", 2400, 1080, 1440, 1080)
        eq(t.scaleX * 2400f, 1440f)
        eq(t.scaleY * 1080f, 1080f)
        eq(t.dx, 480f)
        eq(t.dy, 0f)
        eq(shownAspect(t, 2400, 1080), 1440f / 1080f)
    }

    @Test
    fun liveSize_allSixModesShareSameOptions() {
        // 直播与点播同一套选项表（ASPECT_GROUPS），没有另起一套。
        assertEquals(6, ASPECTS.size)
        ASPECTS.forEach { mode ->
            val t = computeVideoTransform(mode, 2400, 1080, 1920, 1080)
            assertTrue(t.scaleX > 0f && t.scaleY > 0f)
        }
    }
}
