package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.72 实现员 R：超时换源五条规则之两个待定决定（用户 2026-12-10
 * 17:32 拍板，按最优解改）。
 *
 * 覆盖：
 * - 决定① 阈值：RebufferTracker 保持 60 秒/3 次（不收紧到 2 次）、
 *   首帧看门狗 45 秒、单次位置冻住 ≥8 秒、播放器硬报错不走 45 秒
 *   看门狗（立即切的路，见 switchFailureFor 的 FAILURE 分支）；
 * - 决定② 无进展看门狗（shouldFireNoProgressWatchdog）：45 秒位置
 *   不动开火、位置动过不开火、暂停/结束/切换中/后台/直播不开火、
 *   不依赖 playing/buffering 标志（本函数根本没有这两个参数）；
 * - 规则 B：失败记录带 typed kind（switchFailureFor）——超时/卡住/
 *   反复缓冲直构造 DEAD_ADDRESS，不再经 fromText 拿“超时”文案猜成
 *   NO_ADDRESS；FAILURE 仍走 fromText 回退；
 * - 规则 D：手动切台只试所选台（stepLiveChannelIndex /
 *   liveChannelStepsToTarget 精确落点）、无进展看门狗不碰直播。
 *
 * 不重复写已有覆盖：RebufferTracker 3 次触发与窗口外不攒、StallDetector
 * 8 秒单冻与 60 秒内 2 次、首帧看门狗已出首帧不触发、Store.kt 的
 * browseFallbackReasonOf/fallbackNoticeText/pickBrowseWinner 两段式、
 * 直播重试梯子 3 次退避（见 Fix72SwitchAdjudicationTest、
 * Fix72RaceManualTest、StallDetectorTest、Audit43PlayerTest）。
 */
class Fix72TimeoutRulesTest {

    // ---- 决定①：阈值按规则，不收紧 ----

    @Test
    fun rebufferTracker_twoIn60s_doesNotPend() {
        // 决定①：RebufferTracker 保持 60 秒/3 次，不收紧到 2 次——
        // 2 次进缓冲不触发换线（3 次才触发，见
        // Fix72SwitchAdjudicationTest.rebufferTracker_threeIn60s_stillPendsSwitch）。
        val t = RebufferTracker()
        t.onRebuffer(0L)
        t.onRebuffer(20_000L)
        assertFalse("60 秒内只进缓冲 2 次不许换线", t.consumeSwitchRequest())
    }

    @Test
    fun rebufferTracker_defaultWindowIs60s() {
        // 默认窗口 60 秒：第 1 次在 0，第 3 次在 60_000 边界内仍攒；
        // 第 3 次落在 60_001 则窗口已过、不攒（与 StallDetector 的
        // STALL_WINDOW_MS = 60_000L 同 horizon）。
        val inWindow = RebufferTracker()
        inWindow.onRebuffer(0L)
        inWindow.onRebuffer(30_000L)
        inWindow.onRebuffer(60_000L)
        assertTrue(inWindow.consumeSwitchRequest())
        val outWindow = RebufferTracker()
        outWindow.onRebuffer(0L)
        outWindow.onRebuffer(30_000L)
        outWindow.onRebuffer(60_001L)
        assertFalse(outWindow.consumeSwitchRequest())
    }

    @Test
    fun thresholdConstants_matchRules() {
        assertEquals("首帧/缓冲/无进展三路看门狗同 horizon：45 秒", 45_000L, NO_PROGRESS_WATCHDOG_MS)
        assertEquals("首帧看门狗默认预算 45 秒", 45_000L, watchdogRemainingMs(0L, 1_000L))
        assertEquals("单次位置冻住 ≥8 秒触发", 8_000L, StallDetector.SINGLE_FREEZE_TRIGGER_MS)
        assertEquals("卡顿计数窗口 60 秒", 60_000L, StallDetector.STALL_WINDOW_MS)
    }

    @Test
    fun hardError_doesNotWaitForWatchdog() {
        // 硬报错立即切的路：playerError 非空时无进展看门狗不开火——
        // 硬报错不走 45 秒等待，走原有 onError 立即切；且失败分类是
        // PLAYER_ERROR（typed，不拿文案猜）。
        assertFalse(
            shouldFireNoProgressWatchdog(
                noProgressSinceMs = 1_000L, nowMs = 1_000L + 45_000L,
                userPaused = false, backgroundPaused = false, switching = false,
                epLoading = false, playerError = "系统播放器失败 what=1 extra=-1004",
                playbackEnded = false, isLive = false,
            ),
        )
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            switchFailureFor(
                SwitchCause.FAILURE,
                "当前源：系统播放器失败 what=1 extra=-1004",
            ).kind,
        )
    }

    // ---- 决定②：无进展看门狗 ----

    private fun zombie(
        sinceMs: Long = 1_000L,
        nowMs: Long = 1_000L + 45_000L,
        userPaused: Boolean = false,
        backgroundPaused: Boolean = false,
        switching: Boolean = false,
        epLoading: Boolean = false,
        playerError: String? = null,
        playbackEnded: Boolean = false,
        isLive: Boolean = false,
    ): Boolean = shouldFireNoProgressWatchdog(
        noProgressSinceMs = sinceMs, nowMs = nowMs,
        userPaused = userPaused, backgroundPaused = backgroundPaused,
        switching = switching, epLoading = epLoading,
        playerError = playerError, playbackEnded = playbackEnded, isLive = isLive,
    )

    @Test
    fun noProgressWatchdog_zombie45s_fires() {
        // 决定②的核心场景：系统内核僵住——既不播也不缓冲、也无报错、
        // 位置 45 秒不动。本函数没有 playing/buffering 参数，僵住态必开火；
        // 首帧看门狗（要求 isPlaying）与缓冲看门狗（要求 buffering）
        // 都够不着它，StallDetector 在 !playing 时也直接返回 null。
        assertTrue(zombie())
    }

    @Test
    fun noProgressWatchdog_justUnder45s_doesNotFire() {
        assertFalse(zombie(nowMs = 1_000L + 45_000L - 1L))
        assertFalse(zombie(nowMs = 1_000L + 44_000L))
    }

    @Test
    fun noProgressWatchdog_exactly45s_fires() {
        assertTrue(zombie(nowMs = 1_000L + 45_000L))
    }

    @Test
    fun noProgressWatchdog_positionAdvanced_doesNotFire() {
        // 慢但在前进：上次前进距现在不到 45 秒，不切。
        assertFalse(zombie(sinceMs = 40_000L, nowMs = 46_000L))
        assertFalse(zombie(sinceMs = 45_999L, nowMs = 46_000L))
    }

    @Test
    fun noProgressWatchdog_noBaseline_doesNotFire() {
        // 起点还没记过（首拍）不开火，防误判。
        assertFalse(zombie(sinceMs = 0L, nowMs = 100_000L))
    }

    @Test
    fun noProgressWatchdog_userPaused_doesNotFire() {
        assertFalse(zombie(userPaused = true))
    }

    @Test
    fun noProgressWatchdog_backgroundPaused_doesNotFire() {
        // 切后台暂停是系统行为，不是卡死；且后台开火会在用户没看着时
        // 换线、load 后自动出声。
        assertFalse(zombie(backgroundPaused = true))
    }

    @Test
    fun noProgressWatchdog_switchingOrLoading_doesNotFire() {
        assertFalse(zombie(switching = true))
        assertFalse(zombie(epLoading = true))
    }

    @Test
    fun noProgressWatchdog_ended_doesNotFire() {
        // 播完最后一集停在最后一帧，位置不动是正常的，不许换线。
        assertFalse(zombie(playbackEnded = true))
    }

    @Test
    fun noProgressWatchdog_live_doesNotFire() {
        // 直播沿用现有重试梯子语义，无进展看门狗不碰直播。
        assertFalse(zombie(isLive = true))
    }

    // ---- 规则 B：失败记录带 typed kind ----

    @Test
    fun switchFailure_timeout_isDeadAddressNotNoAddress() {
        // 旧路：fromText("…连接超时（45 秒无画面）") 按“超时”关键字猜成
        // NO_ADDRESS，失败屏标题写“解析没有拿到可播地址”——地址明明
        // 拿到了，是流死了。新路直构造 DEAD_ADDRESS。
        val f = switchFailureFor(
            SwitchCause.TIMEOUT,
            "当前源：连接超时（45 秒无画面）",
        )
        assertEquals(DiagLog.PlayFailureKind.DEAD_ADDRESS, f.kind)
        assertEquals("当前源：连接超时（45 秒无画面）", f.reason)
        assertEquals(
            "旧文案回退仍会猜错，typed 必须优先于它",
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.PlayFailure.fromText("当前源：连接超时（45 秒无画面）").kind,
        )
    }

    @Test
    fun switchFailure_stalledAndRebuffering_areDeadAddress() {
        assertEquals(
            DiagLog.PlayFailureKind.DEAD_ADDRESS,
            switchFailureFor(SwitchCause.STALLED, "当前源：播放位置 8 秒没有前进（线路太慢）").kind,
        )
        assertEquals(
            DiagLog.PlayFailureKind.DEAD_ADDRESS,
            switchFailureFor(SwitchCause.REBUFFERING, "当前源：播放中反复缓冲（60 秒内 3 次），线路太慢").kind,
        )
    }

    @Test
    fun switchFailure_failure_keepsFromTextFallback() {
        // FAILURE 的 reason 是异构纯文本，kind 在此拿不到，显式走
        // fromText 回退（旧子串规则不动）：引擎报错 → PLAYER_ERROR，
        // 解析失败 → NO_ADDRESS。
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            switchFailureFor(SwitchCause.FAILURE, "当前源：系统播放器失败 what=1 extra=-1004").kind,
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            switchFailureFor(SwitchCause.FAILURE, "当前源：详情加载失败").kind,
        )
    }

    // ---- 规则 D：直播不自动换源、手动切台只试所选台 ----

    @Test
    fun manualChannelStep_landsExactlyOnSelected() {
        // 手动切台只试用户所选台：步进精确落点，不自动滑到下一台。
        assertEquals(3, stepLiveChannelIndex(2, 1, 10))
        assertEquals(0, stepLiveChannelIndex(9, 1, 10))
        assertEquals(9, stepLiveChannelIndex(0, -1, 10))
        assertEquals(0, stepLiveChannelIndex(0, 0, 10))
    }

    @Test
    fun manualChannelPick_stepsToExactlyThatTarget() {
        // 内嵌点选频道换算成的步进只走到目标台，不多走、不绕路。
        assertEquals(2, liveChannelStepsToTarget(0, 2, 10))
        assertEquals(-1, liveChannelStepsToTarget(0, 9, 10))
        assertEquals(0, liveChannelStepsToTarget(5, 5, 10))
    }
}
