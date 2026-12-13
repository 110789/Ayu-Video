package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.43 播放器审计修复单测（W2：PlayerScreen / Engines / ExoEngine）。
 * 只测抽出来的纯函数/状态机，不碰 Compose 与播放器原生层。
 */
class Audit43PlayerTest {

    // ---- P0-8：直播断流重试梯子（LiveStallRetryState）----

    @Test
    fun liveStall_firstThreeStalls_retryWithBackoff() {
        val s = LiveStallRetryState()
        assertEquals(LiveStallDecision.Retry(1_000L), s.onStall(10_000L))
        assertEquals(1, s.retries)
        assertEquals(11_000L, s.notBeforeMs)
        assertEquals(LiveStallDecision.Retry(2_000L), s.onStall(11_000L))
        assertEquals(2, s.retries)
        assertEquals(13_000L, s.notBeforeMs)
        assertEquals(LiveStallDecision.Retry(4_000L), s.onStall(13_000L))
        assertEquals(3, s.retries)
        assertEquals(17_000L, s.notBeforeMs)
    }

    @Test
    fun liveStall_fourthStall_exhaustedAndResets() {
        val s = LiveStallRetryState()
        s.onStall(0L)
        s.onStall(1_000L)
        s.onStall(3_000L)
        // 第 4 次冻住：不再同地址重试，走到同名切换/报错。
        assertEquals(LiveStallDecision.Exhausted, s.onStall(7_000L))
        assertEquals("耗尽后计数清零，下一轮重新计", 0, s.retries)
        assertEquals(0L, s.notBeforeMs)
        // 下一轮重新从第 1 次退避开始。
        assertEquals(LiveStallDecision.Retry(1_000L), s.onStall(7_000L))
    }

    @Test
    fun liveStall_reset_clearsCounters() {
        val s = LiveStallRetryState()
        s.onStall(0L)
        s.onStall(1_000L)
        s.reset()
        assertEquals(0, s.retries)
        assertEquals(0L, s.notBeforeMs)
        assertEquals(LiveStallDecision.Retry(1_000L), s.onStall(5_000L))
    }

    // ---- P1-24：换集后失败状态清零 ----

    @Test
    fun resetEpisodeAttempts_clearsAllThree() {
        val triedUrls = mutableSetOf("http://a.example/1.m3u8", "http://b.example/2.m3u8")
        val triedSources = mutableSetOf("源A", "源B")
        val failures = mutableListOf("源A：超时", "源B：404")
        resetEpisodeAttempts(triedUrls, triedSources, failures)
        assertTrue(triedUrls.isEmpty())
        assertTrue(triedSources.isEmpty())
        assertTrue(failures.isEmpty())
    }

    @Test
    fun resetEpisodeAttempts_emptyIsNoop() {
        val triedUrls = mutableSetOf<String>()
        val triedSources = mutableSetOf<String>()
        val failures = mutableListOf<String>()
        resetEpisodeAttempts(triedUrls, triedSources, failures)
        assertTrue(triedUrls.isEmpty())
        assertTrue(triedSources.isEmpty())
        assertTrue(failures.isEmpty())
    }

    // ---- P1-26：seekBy 连续两次累加 ----

    @Test
    fun accumulateSeekTarget_twoPresses_accumulate() {
        // 第一次 +10 秒：10000 → 20000。
        val first = accumulateSeekTarget(-1L, 10_000L, 10_000L, 60_000L)
        assertEquals(20_000L, first)
        // 第二次 +10 秒：引擎位置还没跟上（仍报 10000），以上次目标为基数。
        val second = accumulateSeekTarget(first, 10_000L, 10_000L, 60_000L)
        assertEquals("连续点按第二次应到 30000，不是原地 20000", 30_000L, second)
    }

    @Test
    fun accumulateSeekTarget_clampsAtBounds() {
        assertEquals(60_000L, accumulateSeekTarget(-1L, 55_000L, 10_000L, 60_000L))
        assertEquals(0L, accumulateSeekTarget(-1L, 5_000L, -10_000L, 60_000L))
        assertEquals(0L, accumulateSeekTarget(3_000L, 50_000L, -10_000L, 60_000L))
    }

    // ---- P1-23：StallDetector 不被缓冲翻转清零 ----

    @Test
    fun stallResetGate_newLoad_resetsOnceOnly() {
        val g = StallResetGate()
        // 新地址首播：第一次 onPlayingChanged(true) 重置。
        assertTrue(g.shouldResetOnPlaying())
        // 紧接着的缓冲恢复翻转：不再重置。
        assertFalse("缓冲恢复导致的 isPlaying 翻转不应重置检测", g.shouldResetOnPlaying())
        assertFalse(g.shouldResetOnPlaying())
    }

    @Test
    fun stallResetGate_userResume_resetsOnceOnly() {
        val g = StallResetGate()
        g.shouldResetOnPlaying() // 消费掉首播那次
        assertFalse(g.shouldResetOnPlaying())
        g.onUserResume() // 用户主动从暂停恢复
        assertTrue(g.shouldResetOnPlaying())
        assertFalse("恢复后下一次缓冲翻转不应再重置", g.shouldResetOnPlaying())
    }

    @Test
    fun stallResetGate_newLoadAfterBuffering_resetsAgain() {
        val g = StallResetGate()
        g.shouldResetOnPlaying()
        assertFalse(g.shouldResetOnPlaying())
        g.onNewLoad() // 换了新地址
        assertTrue(g.shouldResetOnPlaying())
        assertFalse(g.shouldResetOnPlaying())
    }

    // v1052 D-5：readCappedText 已删（字符单位的限长读，生产已无调用；
    // 字幕限长只剩字节层的 readSubtitleBytes + SIZE 快拒），3 个用例一并删。

    // ---- P0-2：存历史兜底断言 ----

    @Test
    fun shouldSaveHistory_matchingId_ok() {
        assertTrue(shouldSaveHistory("mac:源站:123", "mac:源站:123"))
    }

    @Test
    fun shouldSaveHistory_fallbackDemoId_refused() {
        // 播放页手里是回退来的演示片（v01），原始 id 是另一部：拒绝写入。
        assertFalse(shouldSaveHistory("mac:源站:123", "v01"))
        assertFalse(shouldSaveHistory("", "v01"))
    }

    // ---- P1-20：首帧看门狗只看解析中状态 ----

    @Test
    fun firstFrameWatchdog_firesWhenStuck() {
        assertTrue(shouldFireFirstFrameWatchdog(false, null, false, false))
    }

    @Test
    fun firstFrameWatchdog_blockedByParsingOrErrorOrDone() {
        assertFalse("解析中不触发", shouldFireFirstFrameWatchdog(false, null, false, true))
        assertFalse("换源中不触发", shouldFireFirstFrameWatchdog(false, null, true, false))
        assertFalse("已有报错不触发", shouldFireFirstFrameWatchdog(false, "播不了", false, false))
        assertFalse("已出首帧不触发", shouldFireFirstFrameWatchdog(true, null, false, false))
    }

    // ---- P1-22：attemptSwitch 整体超时常量 ----

    @Test
    fun attemptSwitchTimeout_is60s() {
        assertEquals(600_000L, ATTEMPT_SWITCH_TIMEOUT_MS)
    }
}
