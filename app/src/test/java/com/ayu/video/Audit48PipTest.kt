package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.48 画中画单测（MainActivity.kt 的纯函数）。
 * 竖屏直播 tab 进小窗时底部导航不再盖在视频上。
 */
class Audit48PipTest {

    // ---- v1.0.48：底部导航的画中画门 ----

    @Test
    fun shouldShowNav_liveTab_notPip_true() {
        // 平时直播 tab 显示导航。
        assertTrue(shouldShowNav(Screen.Live, false))
        assertTrue(shouldShowNav(Screen.Home, false))
        assertTrue(shouldShowNav(Screen.My, false))
    }

    @Test
    fun shouldShowNav_liveTab_inPip_false() {
        // 竖屏直播 tab 进小窗：导航不画，只留视频。
        assertFalse(shouldShowNav(Screen.Live, true))
        assertFalse(shouldShowNav(Screen.Home, true))
        assertFalse(shouldShowNav(Screen.My, true))
    }

    @Test
    fun shouldShowNav_nonTab_never() {
        // 非 tab 页（播放页/详情/搜索）本来就不显示导航，PiP 与否都一样。
        assertFalse(shouldShowNav(Screen.Player("v1", 1), false))
        assertFalse(shouldShowNav(Screen.Player("v1", 1), true))
        assertFalse(shouldShowNav(Screen.Detail("v1"), false))
        assertFalse(shouldShowNav(Screen.Search, false))
    }
}
