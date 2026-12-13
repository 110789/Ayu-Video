package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.47 Screens/MainActivity 单测（EmbeddedPlayer.kt 的纯函数）。
 * 只测抽出来的判定函数，不碰 Compose、Activity 与 SharedEngineHolder：
 * - P0-3 断点纠正 effect 的守卫：已在播 / 已选集时不纠正；
 * - R4 切 tab 时丢弃直播恢复标志：只有离开直播 tab 才清；
 * - R3 onStop 孤儿清理：画中画期间绝不跑；
 * - P2-3 内嵌顶栏返回键：直播小窗不画、详情页内嵌保留。
 * 测不了的部分（JVM 无 Compose/Activity）：remember(id) 的接线、
 * LaunchedEffect(id) 的清理、onStop 的注册、noteLiveRestore 的调用点、
 * PlayerScreen.kt 内嵌顶栏的接线——见各函数注释，靠代码核对 + 真机验收。
 */
class Audit47ScreensTest {

    // ---- P0-3：断点纠正 effect 是否应用 ----

    @Test
    fun resumeCorrection_idleAndUnpicked_applies() {
        assertTrue(shouldApplyResumeCorrection(inlinePlaying = false, userPickedEp = false))
    }

    @Test
    fun resumeCorrection_playing_neverApplies() {
        // 迟到的历史回填不能掐掉正在播的内嵌（P0-3 主场景）。
        assertFalse(shouldApplyResumeCorrection(inlinePlaying = true, userPickedEp = false))
    }

    @Test
    fun resumeCorrection_userPicked_neverApplies() {
        assertFalse(shouldApplyResumeCorrection(inlinePlaying = false, userPickedEp = true))
    }

    @Test
    fun resumeCorrection_playingAndPicked_neverApplies() {
        assertFalse(shouldApplyResumeCorrection(inlinePlaying = true, userPickedEp = true))
    }

    // ---- R4：切 tab 时是否丢弃直播恢复标志 ----

    @Test
    fun clearLiveRestore_leavingLiveTab_clears() {
        assertTrue(shouldClearLiveRestoreOnTabLeave(fromIsLiveTab = true, toIsLiveTab = false))
    }

    @Test
    fun clearLiveRestore_enteringLiveTab_keeps() {
        assertFalse(shouldClearLiveRestoreOnTabLeave(fromIsLiveTab = false, toIsLiveTab = true))
    }

    @Test
    fun clearLiveRestore_liveTabToItself_keeps() {
        assertFalse(shouldClearLiveRestoreOnTabLeave(fromIsLiveTab = true, toIsLiveTab = true))
    }

    @Test
    fun clearLiveRestore_otherTabs_keeps() {
        assertFalse(shouldClearLiveRestoreOnTabLeave(fromIsLiveTab = false, toIsLiveTab = false))
    }

    // ---- R3：onStop 孤儿清理的画中画守卫 ----

    @Test
    fun orphanCleanup_notInPip_runs() {
        assertTrue(shouldRunOrphanCleanupOnStop(isInPictureInPictureMode = false))
    }

    @Test
    fun orphanCleanup_inPip_neverRuns() {
        assertFalse(shouldRunOrphanCleanupOnStop(isInPictureInPictureMode = true))
    }

    // ---- P2-3：内嵌顶栏返回键 ----

    @Test
    fun embeddedBackButton_liveHidden() {
        // 直播小窗无处可退，不画返回键。
        assertFalse(shouldShowEmbeddedBackButton(isLive = true))
    }

    @Test
    fun embeddedBackButton_vodShown() {
        // 详情页内嵌的返回键不动，照常画。
        assertTrue(shouldShowEmbeddedBackButton(isLive = false))
    }
}
