package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.121：横屏返回停播 + 全屏上滑切不了后台两处操作逻辑修复。
 * 退全屏与后台播放档位解耦（三档都回竖屏内嵌续播）；画面纵向手势
 * 上下边缘留系统手势区（底部上滑回桌面、顶部下拉通知栏）。
 */
class Fix121Test {

    private fun playerScreenSource(): String =
        File("app/src/main/java/com/ayu/video/PlayerScreen.kt").takeIf { it.exists() }?.readText()
            ?: File("src/main/java/com/ayu/video/PlayerScreen.kt").readText()

    @Test
    fun fullscreenBack_allBackgroundModes_exitToInline() {
        // 三种后台档位都只退全屏回内嵌续播，不进画中画、不停播。
        for (mode in BackgroundMode.entries) {
            assertEquals(
                "档位 $mode 退全屏应回内嵌",
                FullscreenBackAction.EXIT_TO_INLINE,
                decideFullscreenBack(panelOpen = false, backgroundMode = mode),
            )
        }
    }

    @Test
    fun fullscreenBack_panelOpen_closesPanelFirst_allModes() {
        for (mode in BackgroundMode.entries) {
            assertEquals(
                FullscreenBackAction.CLOSE_PANEL,
                decideFullscreenBack(panelOpen = true, backgroundMode = mode),
            )
        }
    }

    @Test
    fun fullscreenBack_wiring_noPauseNoClearNoPip() {
        val src = playerScreenSource()
        // 全屏返回分支走新决策 + 统一出口。
        assertTrue(src.contains("decideFullscreenBack(panel.isNotEmpty(), AppSettings.backgroundMode.value)"))
        assertTrue(src.contains("FullscreenBackAction.EXIT_TO_INLINE -> exitFullscreenToInline()"))
        // 统一出口退前刷新恢复快照（点播 InlineRestore / 直播 LiveRestore），
        // 保证退出处置 restorePending 对得上、引擎 RETAIN 交内嵌续播；
        // 地址为空时不覆盖好快照。
        val exitFn = src.substringAfter("fun exitFullscreenToInline()").substringBefore("LaunchedEffect(isLandscape)")
        assertTrue(exitFn.contains("playTarget.url.isNotBlank()"))
        assertTrue(exitFn.contains("SharedEngineHolder.noteLiveRestore(playTarget.url)"))
        assertTrue(exitFn.contains("SharedEngineHolder.noteInlineRestore("))
        assertFalse("退全屏不许 pause", exitFn.contains(".pause()"))
        assertFalse("退全屏不许清恢复快照", exitFn.contains("clearInlineRestore"))
        assertFalse("退全屏不许进画中画", exitFn.contains("enterPip"))
        // 真正切后台仍按档位走：onLeaveHint 的三档分发保留。
        assertTrue(src.contains("BackgroundLeaveAction.ENTER_PIP -> enterPip()"))
        assertTrue(src.contains("BackgroundLeaveAction.KEEP_AUDIO -> Unit"))
    }

    @Test
    fun systemGestureEdge_bottomAndTopExcluded_middleKept() {
        val height = 1000
        val edge = 100f
        // 底部区（上滑回桌面）与顶部区（下拉通知栏）起手都算系统手势区。
        assertTrue(isInSystemGestureEdge(950f, height, edge))
        assertTrue(isInSystemGestureEdge(901f, height, edge))
        assertTrue(isInSystemGestureEdge(50f, height, edge))
        assertTrue(isInSystemGestureEdge(99f, height, edge))
        // 画面中部照常调亮度/音量；恰在边界上不算边缘区。
        assertFalse(isInSystemGestureEdge(500f, height, edge))
        assertFalse(isInSystemGestureEdge(900f, height, edge))
        assertFalse(isInSystemGestureEdge(100f, height, edge))
        // 尺寸未知时不误判。
        assertFalse(isInSystemGestureEdge(950f, 0, edge))
        assertEquals(40, SYSTEM_GESTURE_EDGE_DP)
    }

    @Test
    fun gestureWiring_edgeStartIgnored_onlyFullscreen() {
        val src = playerScreenSource()
        // 纵向拖动起手在上下系统手势区判忽略（dir=3），直播快滑换台
        // 只认 dir==2，边缘起手不会误触发换台。
        assertTrue(src.contains("!embedded && isInSystemGestureEdge(startY, size.height, systemEdgePx)"))
        assertTrue(src.contains("val systemEdgePx = with(density) { SYSTEM_GESTURE_EDGE_DP.dp.toPx() }"))
        assertTrue(src.contains("startY = offset.y"))
    }
}
