package com.ayu.video

import androidx.compose.ui.Alignment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.73 (2)：直播横屏频道列表拉手挡挖孔——位置与几何校核。
 *
 * 根因：PlayerScreen.kt 左侧边缘竖排拉手（30dp 宽、最小 118dp 高）
 * 用 Alignment.CenterStart 垂直居中贴左边缘；PJZ110 挖孔竖屏在
 * 顶部中间，横屏后正好落在侧边中间，拉手正压在挖孔上（用户
 * 2026-12-10 19:01 真机报）。先例是 v1.0.11 锁按钮同样的问题，
 * 修法是按统一边距 side + 12dp、两个横屏方向都避让。
 *
 * 修法：横屏时拉手挪到左下角（BottomStart），底部留出导航栏
 * 安全区（navBarBottom + 12dp）；竖屏保持 CenterStart 不动。
 * 拉手样子/大小/文案/打开逻辑不动；锁按钮、底栏胶囊按钮、
 * “更多”菜单、左缘右滑不动。
 *
 * 几何数字说明：PJZ110（OnePlus 12，3168×1440 px）按 density 3.0
 * 估算——横屏屏高 1440/3 = 480dp；挖孔直径约 10dp、竖直居中
 * （中心 240dp，底边 245dp）；拉手实高取最小 118dp（内容约
 * 111dp，未超最小值）；底部留白取手势导航栏约 16dp + 12dp 边距
 * = 28dp。小屏按横屏高 360dp、系统栏隐藏（导航栏下边距 0，只
 * 剩 12dp 边距）估算。均为估算值，真机仍须目视确认两个横屏
 * 旋转方向都不压挖孔。
 */
class Fix73ChannelHandleTest {

    @Test
    fun handleAlignment_portrait_isCenterStart() {
        assertEquals(Alignment.CenterStart, channelListHandleAlignment(false))
    }

    @Test
    fun handleAlignment_landscape_isBottomStart() {
        assertEquals(Alignment.BottomStart, channelListHandleAlignment(true))
    }

    @Test
    fun clearsCutout_pjz110_landscape_holeOnLeft() {
        // 横屏、挖孔在左缘（旋转方向 A）：拉手顶边 480-28-118=334dp，
        // 挖孔底边 245dp，顶边在挖孔底边之下 89dp，不压。
        assertTrue(channelListHandleClearsCutout(480f, 118f, 28f, 245f))
    }

    @Test
    fun clearsCutout_smallPhone_landscape_holeOnLeft() {
        // 小屏横屏高 360dp、系统栏隐藏只剩 12dp 底部留白：
        // 拉手顶边 360-12-118=230dp，挖孔中心 180dp、底边 185dp，
        // 仍有 45dp 余量，不压。
        assertTrue(channelListHandleClearsCutout(360f, 118f, 12f, 185f))
    }

    @Test
    fun clearsCutout_oldCenteredHandle_wouldOverlap() {
        // 回归钉：旧位置（垂直居中）在 PJZ110 横屏上，拉手到底部
        // 的距离 = (480-118)/2 = 181dp，顶边 181dp 低于挖孔底边
        // 245dp，竖直交叠、会压住挖孔——这正是用户报的问题；
        // 本测试保证“居中”不再回来。
        val centeredBottomOffset = (480f - 118f) / 2f
        assertEquals(181f, centeredBottomOffset, 0.001f)
        assertFalse(channelListHandleClearsCutout(480f, 118f, centeredBottomOffset, 245f))
    }

    @Test
    fun clearsCutout_touchingEdge_countsAsClear() {
        // 边界：拉手顶边恰好贴着挖孔底边（相等）算不压。
        assertTrue(channelListHandleClearsCutout(480f, 118f, 480f - 118f - 245f, 245f))
    }
}
