package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.44 播放器修复单测（PlayerScreen）。
 * 只测抽出来的纯函数/纯计算，不碰 Compose、手势与 Android 框架层：
 * - P2-22a 的点按/双击窗口判定是纯函数（classifyTap），手势本身 JVM
 *   测不了（无指针事件源）；点按立即响应 + 双击反转单击的接线只在
 *   真机上验。
 * - 返回路由是纯函数（decideBackAction），“返回绝不进画中画”由它锁定。
 *   v1.0.46：横屏返回直接退出播放页回内嵌（EXIT_FULLSCREEN 已删），
 *   见 back_landscape_exitsPlayerToInline。
 * - 竖屏进页的画面尺寸是纯计算（computeVideoTransform）。
 * P1-22 的快照逻辑在 resolveEpisodeUrl 内部（Compose 状态 + IO 线程），
 * JVM 测不了，靠代码审查（函数内只剩 Main 线程快照/回写）保证。
 */
class Audit44PlayerTest {

    // ---- P2-22a：点按/双击判定（classifyTap）----

    @Test
    fun tap_firstTap_isSingle() {
        assertEquals(TapKind.SINGLE, classifyTap(0L, 1000L, 300L))
    }

    @Test
    fun tap_secondTapWithinWindow_isDouble() {
        assertEquals(TapKind.DOUBLE, classifyTap(1000L, 1250L, 300L))
    }

    @Test
    fun tap_secondTapExactlyAtWindowEdge_isDouble() {
        assertEquals(TapKind.DOUBLE, classifyTap(1000L, 1300L, 300L))
    }

    @Test
    fun tap_secondTapAfterWindow_isSingle() {
        assertEquals(TapKind.SINGLE, classifyTap(1000L, 1301L, 300L))
    }

    @Test
    fun tap_afterDoubleResets_isSingle() {
        // 调用方双击后把 lastTapUpMs 清零，下一击重新算单击。
        assertEquals(TapKind.SINGLE, classifyTap(0L, 2000L, 300L))
    }

    // ---- 返回键不进画中画（decideBackAction）----

    @Test
    fun back_panelOpen_closesPanelFirst() {
        // v1.0.47：decideBackAction 只剩 panelOpen 一个参数。
        assertEquals(PlayerBackAction.CLOSE_PANEL, decideBackAction(panelOpen = true))
    }

    @Test
    fun back_landscape_exitsPlayerToInline() {
        // v1.0.46 统一操作模型：竖屏整页播放页退役，横屏返回不再先退回
        // 竖屏（EXIT_FULLSCREEN 已删），直接退出播放页回内嵌继续播。
        assertEquals(PlayerBackAction.EXIT_PLAYER, decideBackAction(panelOpen = false))
    }

    @Test
    fun back_portrait_exitsPlayer() {
        assertEquals(PlayerBackAction.EXIT_PLAYER, decideBackAction(panelOpen = false))
    }

    @Test
    fun back_inPip_exitsPlayer() {
        // 小窗里按返回退出播放页，不论当时方向。
        assertEquals(PlayerBackAction.EXIT_PLAYER, decideBackAction(panelOpen = false))
    }

    // ---- 竖屏进页：原始尺寸画面（computeVideoTransform）----

    private fun eq(a: Float, b: Float) = assertTrue("$a != $b", kotlin.math.abs(a - b) < 0.01f)

    @Test
    fun portrait_fit169_letterboxedNotCropped() {
        // 16:9 片子竖屏 360×800：按宽贴合 360×202.5，上下留黑边，居中，不裁剪。
        val t = computeVideoTransform("原始尺寸", 360, 800, 1920, 1080)
        eq(360f, t.scaleX * 360)
        eq(202.5f, t.scaleY * 800)
        eq(0f, t.dx)
        eq(298.75f, t.dy)
        assertTrue(t.scaleX <= 1f && t.scaleY <= 1f)
    }

    @Test
    fun portrait_fitVerticalVideo_fitsHeight() {
        // 9:16 竖视频在竖屏里：按高贴合 360×640，居中，不裁剪。
        val t = computeVideoTransform("原始尺寸", 360, 800, 1080, 1920)
        eq(360f, t.scaleX * 360)
        eq(640f, t.scaleY * 800)
        eq(0f, t.dx)
        eq(80f, t.dy)
    }

    @Test
    fun landscape_fit169_fillsHeight() {
        // 同一片子横屏 800×360：按高贴合 640×360，左右留边，居中。
        val t = computeVideoTransform("原始尺寸", 800, 360, 1920, 1080)
        eq(640f, t.scaleX * 800)
        eq(360f, t.scaleY * 360)
        eq(80f, t.dx)
        eq(0f, t.dy)
    }
}
