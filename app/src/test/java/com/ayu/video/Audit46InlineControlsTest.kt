package com.ayu.video

import androidx.compose.ui.graphics.vector.ImageVector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.46 内嵌控制层单测（EmbeddedPlayer.kt 纯函数 + AppIcons 新图标）。
 * 只测抽出来的纯函数与图标 path 解析，不碰 Compose、手势与播放器：
 * - 跳过片头/片尾出现判定（skipAction）；
 * - 选集面板打开时当前集所在分组（episodeGroupIndexFor）；
 * - 内嵌底栏高度与浮动偏移（跳过按钮/字幕 cue 贴底栏上方，不顶顶栏）；
 * - 内嵌选项面板列表区最大高度（不溢出小窗）与卡片最大宽度；
 * - 7 个新内嵌小图标的 pathData 能被 PathParser 解析（javap 还原，
 *   错一个字符真机上就是空白按钮，编译器拦不住，只能靠这个测）。
 * 手势接线（点画面呼出/隐藏、双击暂停、拖进度条）与面板在小窗里的
 * 实际排布 JVM 测不了，只在真机上验（见汇报的验收点）。
 */
class Audit46InlineControlsTest {

    // ---- 跳过片头/片尾判定（skipAction）----

    @Test
    fun skipAction_introWindow() {
        assertEquals(SkipAction.SKIP_INTRO, skipAction(30_000L, 2_700_000L, 90_000L))
    }

    @Test
    fun skipAction_outroWindow() {
        assertEquals(SkipAction.SKIP_OUTRO, skipAction(2_650_000L, 2_700_000L, 90_000L))
    }

    @Test
    fun skipAction_middle_none() {
        assertNull(skipAction(1_000_000L, 2_700_000L, 90_000L))
    }

    @Test
    fun skipAction_boundary_notShown() {
        // 边界上（正好在片头秒数 / 正好剩片尾秒数）不出现。
        assertNull(skipAction(90_000L, 2_700_000L, 90_000L))
        assertNull(skipAction(2_610_000L, 2_700_000L, 90_000L))
    }

    @Test
    fun skipAction_disabledOrUnknown() {
        assertNull(skipAction(0L, 2_700_000L, 0L))
        assertNull(skipAction(0L, 0L, 90_000L))
    }

    @Test
    fun skipAction_shortVideo_noOutroOverlap() {
        // 片长比片头还短：片头窗口优先（pos < skipMs 先判）。
        assertEquals(SkipAction.SKIP_INTRO, skipAction(1_000L, 30_000L, 90_000L))
    }

    // ---- 选集分组定位（episodeGroupIndexFor）----

    @Test
    fun episodeGroup_firstGroup() {
        assertEquals(0, episodeGroupIndexFor(1, 120, false))
        assertEquals(0, episodeGroupIndexFor(50, 120, false))
    }

    @Test
    fun episodeGroup_middleGroup() {
        assertEquals(1, episodeGroupIndexFor(51, 120, false))
        assertEquals(2, episodeGroupIndexFor(120, 120, false))
    }

    @Test
    fun episodeGroup_descMirrored() {
        // 倒序时分组列表反过来：第 120 集在第 0 组，第 1 集在最后一组。
        assertEquals(0, episodeGroupIndexFor(120, 120, true))
        assertEquals(2, episodeGroupIndexFor(1, 120, true))
        assertEquals(1, episodeGroupIndexFor(75, 120, true))
    }

    @Test
    fun episodeGroup_singleGroup() {
        assertEquals(0, episodeGroupIndexFor(30, 30, false))
        assertEquals(0, episodeGroupIndexFor(30, 30, true))
    }

    @Test
    fun episodeGroup_outOfRangeClamped() {
        assertEquals(0, episodeGroupIndexFor(0, 120, false))
        assertEquals(2, episodeGroupIndexFor(999, 120, false))
        assertEquals(0, episodeGroupIndexFor(999, 120, true))
    }

    @Test
    fun episodeGroup_invalidTotal() {
        assertEquals(0, episodeGroupIndexFor(1, 0, false))
    }

    // ---- 内嵌底栏高度与浮动偏移 ----

    @Test
    fun embeddedBottomBar_height() {
        // 8（上留白）+ 28（进度条触控）+ 4（间距）+ 40（控制行）+ 4（下留白）。
        assertEquals(84, EMBEDDED_BOTTOM_BAR_HEIGHT_DP)
    }

    @Test
    fun embeddedFloatOffset_aboveBottomBar() {
        // 跳过按钮/字幕 cue 贴在底栏上方 8dp：92dp；旧的 118dp 是整页
        // 底栏的高度，内嵌照搬会顶到顶栏、被 pill 盖住只剩“跳过”半截字。
        assertEquals(92, embeddedFloatBottomOffsetDp())
    }

    // ---- 内嵌面板列表区最大高度（不溢出小窗）----

    @Test
    fun embeddedPanelListHeight_typicalPlayer() {
        // 360dp 宽屏的 16:9 小窗高约 202dp：卡片不超 88%，列表区约 105dp。
        assertEquals(105, embeddedPanelListMaxHeightDp(202))
    }

    @Test
    fun embeddedPanelListHeight_neverOverflows() {
        // 列表区 + 标题行与内边距（72dp）不超小窗高的 88%。
        listOf(169, 202, 240, 360).forEach { h ->
            val list = embeddedPanelListMaxHeightDp(h)
            assertTrue(list + 72 <= (h * 0.88f).toInt() + 1)
        }
    }

    @Test
    fun embeddedPanelListHeight_tinyPlayerFloor() {
        // 再矮的小窗也得放得下两行选项（保底 72dp）。
        assertEquals(72, embeddedPanelListMaxHeightDp(120))
    }

    // ---- 面板卡片最大宽度 ----

    @Test
    fun inlinePanelMaxWidth() {
        assertEquals(280, inlinePanelMaxWidthDp("episodes"))
        assertEquals(260, inlinePanelMaxWidthDp("speed"))
        assertEquals(260, inlinePanelMaxWidthDp("line"))
        assertEquals(260, inlinePanelMaxWidthDp("aspect"))
    }

    // ---- 新图标 pathData 解析 ----

    private fun assertIconParses(icon: ImageVector, name: String) {
        // 访问 lazy val 即触发 PathParser 解析 pathData；写错一个字符
        // 这里就抛异常（真机上是空白按钮，编译器拦不住，只能靠这个测）。
        assertEquals(name, icon.name)
    }

    @Test
    fun icons_fullscreenParses() {
        assertIconParses(AppIcons.Fullscreen, "Fullscreen")
        assertIconParses(AppIcons.FullscreenExit, "FullscreenExit")
    }

    @Test
    fun icons_pipCropCaptionParses() {
        assertIconParses(AppIcons.PictureInPictureAlt, "PictureInPictureAlt")
        assertIconParses(AppIcons.Crop, "Crop")
        assertIconParses(AppIcons.ClosedCaption, "ClosedCaption")
    }

    @Test
    fun icons_gridSwapParses() {
        assertIconParses(AppIcons.GridView, "GridView")
        assertIconParses(AppIcons.SwapHoriz, "SwapHoriz")
    }
}
