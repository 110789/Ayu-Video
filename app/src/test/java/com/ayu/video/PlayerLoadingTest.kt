package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v1.0.27：播放页 loading 状态机（loadingTextFor）纯函数测试。
 * 同一时刻只返回一个 loading 文案——调用方只画一个圈 + 这行字，
 * 修“拖进度条后两个转圈重叠”（buffering 与 switchNotice 各画一个圈）。
 */
class PlayerLoadingTest {

    @Test
    fun errorMeansNoSpinner() {
        assertNull(loadingTextFor("播不了", "正在加载第1集…", true, false))
        assertNull(loadingTextFor("播不了", null, false, true))
    }

    @Test
    fun switchNoticeWinsOverBuffering() {
        // 拖进度条后位置冻住触发换源：buffering 与 switchNotice 同时为真，
        // 只显示换源提示（一个圈 + 原文），不能两个圈。
        assertEquals("正在切换线路…", loadingTextFor(null, "正在切换线路…", true, false))
        assertEquals("正在加载第2集…", loadingTextFor(null, "正在加载第2集…", false, false))
    }

    @Test
    fun bufferingShowsLoadingText() {
        assertEquals("正在加载…", loadingTextFor(null, null, true, false))
        assertEquals("正在加载…", loadingTextFor(null, null, true, true))
    }

    @Test
    fun noFirstFrameShowsLoadingText() {
        // buffering 标志翻回 false、首帧还没渲染的窗口也不留纯黑屏。
        assertEquals("正在加载…", loadingTextFor(null, null, false, false))
    }

    @Test
    fun playingAfterFirstFrameShowsNothing() {
        assertNull(loadingTextFor(null, null, false, true))
    }

    // ---------- v1.0.28：直播失败文案人话化 ----------

    @Test
    fun liveFailure_exoError_passThrough() {
        // v1.0.31：Ijk 的 what=-10000 已随 Ijk 移除；Exo 报错已是人话
        // （见 ExoEngine.exoErrorText），liveFailureText 不再转译，直接过。
        assertEquals(
            "Exo 播放失败：ERROR_CODE_IO_BAD_HTTP_STATUS（Response code: 403）",
            liveFailureText("Exo 播放失败：ERROR_CODE_IO_BAD_HTTP_STATUS（Response code: 403）"),
        )
    }

    @Test
    fun liveFailure_networkExtras_isHumanText() {
        assertEquals(
            "网络不通，拉不到直播流",
            liveFailureText("系统播放器失败 what=1 extra=-1004"),
        )
        assertEquals(
            "网络不通，拉不到直播流",
            liveFailureText("系统播放器失败 what=1 extra=-110"),
        )
    }

    @Test
    fun liveFailure_otherMessages_passThrough() {
        assertEquals(
            "系统播放器失败 what=1 extra=0",
            liveFailureText("系统播放器失败 what=1 extra=0"),
        )
    }
}
