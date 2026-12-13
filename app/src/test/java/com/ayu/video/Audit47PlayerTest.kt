package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.47 播放器单测（PlayerScreen.kt + PlayerSessionState.kt）。
 * 只测抽出来的纯函数 / 会话持有者的纯数据部分，不碰 Compose、手势、
 * MediaPlayer/ExoPlayer 与 TextureView：
 * - 同集换源起播位置（P0-2）：引擎实时位置优先，快照次之，换集/首播用进页值；
 * - 复用提前返回改走 load（P1-1）：位置/时长双 0 且无报错才重试；
 * - 全屏返回恢复快照 startMs（P1-11）：快照优先，引擎现算次之，绝不写死 0；
 * - 看门狗剩余时间（P2-11）：随引擎走，未记过按全额计，耗尽返回 0；
 * - 首帧看门狗暂停条件（R9/L7）：playing=false 时不触发；
 * - 返回路由（P2-7）：死参数已删，只剩 panelOpen；
 * - 会话持有者（P2-4/P2-13）：字幕与投屏目标的内存级存取。
 * 交接时序、转屏动画、画中画划掉、真机画面这些 JVM 测不了（无
 * TextureView/无 Activity），只测纯函数，写清真机验收点（见汇报）。
 */
class Audit47PlayerTest {

    // ---- P0-2：同集换源起播位置（decideLoadStartMs）----

    @Test
    fun loadStart_sameEpisode_enginePositionWins() {
        // 同集换源、引擎还在播当前集：用引擎实时位置，不用进页 startMs。
        assertEquals(2_400_000L, decideLoadStartMs(true, 1_200_000L, 2_400_000L, 2_300_000L))
    }

    @Test
    fun loadStart_sameEpisode_newEngineFallsBackToHandover() {
        // 换源即新引擎（remember key 含 playTarget），位置还是 0：不要把
        // 0 当成“在开头”，用 InlineHandover 快照。
        assertEquals(2_300_000L, decideLoadStartMs(true, 1_200_000L, 0L, 2_300_000L))
    }

    @Test
    fun loadStart_sameEpisode_engineUnreadableFallsBackToHandover() {
        // engine.position() 抛异常时读不到（null），同样走快照。
        assertEquals(2_300_000L, decideLoadStartMs(true, 1_200_000L, null, 2_300_000L))
    }

    @Test
    fun loadStart_sameEpisode_noPositionKeepsEntry() {
        // 引擎位置 0、快照也没有：只剩进页 startMs。
        assertEquals(1_200_000L, decideLoadStartMs(true, 1_200_000L, 0L, null))
    }

    @Test
    fun loadStart_newEpisode_usesEntry() {
        // 换集：当前位置再有效也不用，用进页 startMs（换集进页传 0L）。
        assertEquals(0L, decideLoadStartMs(false, 0L, 2_400_000L, 2_300_000L))
    }

    // ---- P1-11：恢复快照 startMs（computeInlineRestoreStartMs）----

    @Test
    fun restoreStart_handoverFirst() {
        assertEquals(2_400_000L, computeInlineRestoreStartMs(2_400_000L, 3_600_000L, 2_300_000L, 3_600_000L))
    }

    @Test
    fun restoreStart_handoverNearEnd_countsAsWatched() {
        // 快照位置在结尾 10 秒内：算看完，从头播（computeHandoverStartMs 口径）。
        assertEquals(0L, computeInlineRestoreStartMs(3_595_000L, 3_600_000L, 2_300_000L, 3_600_000L))
    }

    @Test
    fun restoreStart_noHandover_usesEngineLive() {
        assertEquals(120_000L, computeInlineRestoreStartMs(null, 0L, 120_000L, 3_600_000L))
    }

    @Test
    fun restoreStart_nothingAvailable_zero() {
        // 两者都拿不到才写 0L。
        assertEquals(0L, computeInlineRestoreStartMs(null, 0L, null, null))
    }

    // ---- P2-11：看门狗剩余时间（watchdogRemainingMs）----

    @Test
    fun watchdogRemaining_neverLoaded_full() {
        assertEquals(45_000L, watchdogRemainingMs(0L, 1_000_000L))
    }

    @Test
    fun watchdogRemaining_partial() {
        assertEquals(25_000L, watchdogRemainingMs(100_000L, 120_000L))
    }

    @Test
    fun watchdogRemaining_exhausted_zeroNotNegative() {
        // v1.0.48 修 3：剩余已耗尽时返回下限 5000ms，不再返回 0
        //（delay(0) 会让看门狗在交接后立即开火；见 Audit48PlayerTest）。
        assertEquals(5_000L, watchdogRemainingMs(100_000L, 200_000L))
    }

    // ---- R9/L7：首帧看门狗暂停条件（shouldFireFirstFrameWatchdog）----

    @Test
    fun firstFrameWatchdog_paused_doesNotFire() {
        assertFalse(shouldFireFirstFrameWatchdog(false, null, false, false, isPlaying = false))
    }

    @Test
    fun firstFrameWatchdog_playingNoFrame_fires() {
        assertTrue(shouldFireFirstFrameWatchdog(false, null, false, false, isPlaying = true))
    }

    @Test
    fun firstFrameWatchdog_defaultKeepsOldBehavior() {
        // 默认参数 true：旧调用点（Audit43 的 4 参调用）行为不变。
        assertTrue(shouldFireFirstFrameWatchdog(false, null, false, false))
    }

    // ---- P2-7：返回路由死参数已删（decideBackAction）----

    @Test
    fun backAction_panelOpen_closesPanel() {
        assertEquals(PlayerBackAction.CLOSE_PANEL, decideBackAction(panelOpen = true))
    }

    @Test
    fun backAction_panelClosed_exitsPlayer() {
        assertEquals(PlayerBackAction.EXIT_PLAYER, decideBackAction(panelOpen = false))
    }

    // ---- P2-4/P2-13：会话持有者（PlayerSessionState）----

    @Test
    fun sessionState_subtitles_roundTrip() {
        val cues = listOf(SubtitleCue(0L, 1_000L, "你好"), SubtitleCue(2_000L, 3_000L, "再见"))
        try {
            PlayerSessionState.subtitles = cues
            PlayerSessionState.subtitleName = "test.srt"
            assertEquals(cues, PlayerSessionState.subtitles)
            assertEquals("test.srt", PlayerSessionState.subtitleName)
        } finally {
            PlayerSessionState.subtitles = emptyList()
            PlayerSessionState.subtitleName = null
        }
        assertTrue(PlayerSessionState.subtitles.isEmpty())
        assertNull(PlayerSessionState.subtitleName)
    }

    @Test
    fun sessionState_castTarget_roundTrip() {
        val device = DlnaDevice("客厅电视", "http://192.168.1.2:8080/desc.xml", "http://192.168.1.2:8080/avt/control")
        try {
            PlayerSessionState.castTarget = device
            assertEquals(device, PlayerSessionState.castTarget)
        } finally {
            PlayerSessionState.castTarget = null
        }
        assertNull(PlayerSessionState.castTarget)
    }
}
