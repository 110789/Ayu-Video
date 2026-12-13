package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.74 (1)：直播全屏频道列表拉手自动隐藏——提示态判定纯函数。
 *
 * 根因：拉手条件是 `!channelListOpen && !controlsVisible && !locked`，
 * 拉手恰好在控制栏隐藏时出现，于是整个全屏播放期间一直贴在画面上，
 * 别的图标（控制栏、锁）3 秒就藏起来（用户 2026-12-10 20:06 真机报
 * “全屏模式下它不会自动隐藏的呀，别的图标都可以自动隐藏”）。
 *
 * 修法：拉手跟控制栏走同一套 3 秒自动隐藏——控制栏显示时拉手不显示
 * （底栏已有宽胶囊按钮，且竖屏 CenterStart 会与居中左侧的锁按钮重叠）；
 * 控制栏隐藏后拉手作为入口提示再留 LIVE_CONTROLS_AUTO_HIDE_MS
 * （3 秒），然后藏起来（LaunchedEffect，key 为 controlsVisible /
 * channelListOpen / locked）。位置/大小/样子/文案/打开逻辑不动
 * （横屏 BottomStart、竖屏 CenterStart）；几何纯函数
 * channelListHandleClearsCutout 及其单测不动；锁按钮、底栏胶囊按钮、
 * “更多”菜单、左缘右滑不动。
 *
 * 本文件只测纯函数层（提示应不应该开始、拉手应不应该显示）；
 * 3 秒延时本身是 LaunchedEffect 的 delay，真机验（横屏播一会儿
 * 看拉手 3 秒后藏起来、点屏幕再出来、左滑仍能拉出列表）。
 */
class Fix74ChannelHandleHintTest {

    @Test
    fun hintShouldShow_controlsHidden_listClosed_unlocked() {
        assertTrue(channelListHandleHintShouldShow(false, false, false))
    }

    @Test
    fun hintShouldShow_controlsVisible_noHint() {
        // 控制栏显示时底栏已有宽胶囊按钮，拉手不提示。
        assertFalse(channelListHandleHintShouldShow(true, false, false))
    }

    @Test
    fun hintShouldShow_listOpen_noHint() {
        assertFalse(channelListHandleHintShouldShow(false, true, false))
    }

    @Test
    fun hintShouldShow_locked_noHint() {
        assertFalse(channelListHandleHintShouldShow(false, false, true))
    }

    @Test
    fun visible_hintOn_listClosed_unlocked() {
        assertTrue(channelListHandleVisible(false, false, true))
    }

    @Test
    fun visible_hintOff_hidden() {
        // 3 秒提示期过了，拉手藏起来——这正是本版修的问题。
        assertFalse(channelListHandleVisible(false, false, false))
    }

    @Test
    fun visible_listOpen_hidden() {
        assertFalse(channelListHandleVisible(true, false, true))
    }

    @Test
    fun visible_locked_hidden() {
        assertFalse(channelListHandleVisible(false, true, true))
    }
}
