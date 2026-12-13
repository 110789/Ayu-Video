package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.16 P0-1a：StallDetector（按播放位置判卡顿）测试。
 * 用显式 nowMs 模拟 500ms 轮询，不依赖真时钟、不碰播放器。
 */
class StallDetectorTest {

    /** 每 500ms 调一次 onTick，pos 序列由调用方给。 */
    private fun runTicks(d: StallDetector, steps: List<Pair<Long, Long>>): List<String?> {
        // steps: (positionMs, nowMs)
        return steps.map { (pos, now) -> d.onTick(pos, now, paused = false, isLive = false) }
    }

    private fun advancing(fromMs: Long, toMs: Long, stepMs: Long = 500L): List<Pair<Long, Long>> {
        // 位置每 500ms 前进 500ms（正常播放），now 与 pos 同步走。
        val out = mutableListOf<Pair<Long, Long>>()
        var pos = fromMs
        var now = 0L
        while (pos <= toMs) {
            out.add(pos to now)
            pos += stepMs
            now += stepMs
        }
        return out
    }

    private fun frozen(posMs: Long, fromNow: Long, ticks: Int): List<Pair<Long, Long>> =
        (0 until ticks).map { i -> posMs to (fromNow + i * 500L) }

    @Test
    fun advancingPosition_neverTriggers() {
        val d = StallDetector()
        val triggers = runTicks(d, advancing(0L, 20_000L)).filterNotNull()
        assertTrue("位置一直在前进时绝不触发，实际触发：$triggers", triggers.isEmpty())
    }

    @Test
    fun frozenEightSeconds_triggersOnceOnly() {
        val d = StallDetector()
        // 先播起来（位置 0 → 5000），再冻住。
        runTicks(d, advancing(0L, 5_000L))
        val frozenTicks = frozen(5_000L, 5_500L, 22) // 冻住 0..10.5 秒
        val results = runTicks(d, frozenTicks)
        val triggers = results.filterNotNull()
        assertEquals("冻住 8 秒应恰好触发一次", 1, triggers.size)
        assertTrue(triggers[0].contains("8 秒"))
        // 触发后继续冻住也不再触发。
        val more = runTicks(d, frozen(5_000L, 17_000L, 6)).filterNotNull()
        assertTrue("同一冻住只触发一次，实际又触发：$more", more.isEmpty())
    }

    @Test
    fun twoShortFreezesWithin60s_triggerOnSecond() {
        // v1.0.101：计次阈值 4 秒、60 秒内 3 次才触发（慢但能播不切走）。
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        val first = runTicks(d, frozen(5_000L, 5_500L, 11)).filterNotNull()
        assertTrue("第一次冻 5 秒恢复只计一次、不触发：$first", first.isEmpty())
        runTicks(d, advancing(5_000L, 8_000L))
        val second = runTicks(d, frozen(8_000L, 20_000L, 11)).filterNotNull()
        assertTrue("第二次冻 5 秒仍不触发：$second", second.isEmpty())
        runTicks(d, advancing(8_000L, 11_000L))
        val third = runTicks(d, frozen(11_000L, 35_000L, 11)).filterNotNull()
        assertEquals("60 秒内第三次卡顿应触发", 1, third.size)
        assertTrue(third[0].contains("60 秒内"))
    }

    @Test
    fun pausedTicks_doNotCount() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        // 冻住 3 秒（计一次），然后暂停 10 秒：暂停期间绝不触发。
        runTicks(d, frozen(5_000L, 5_500L, 7))
        val pausedResults = (0 until 20).map { i ->
            d.onTick(5_000L, 9_000L + i * 500L, paused = true, isLive = false)
        }
        assertTrue("暂停时不计数、不触发，实际：${pausedResults.filterNotNull()}", pausedResults.all { it == null })
        // 恢复播放、位置前进：仍不触发（暂停没把冻住的时间算进去）。
        val after = runTicks(d, advancing(5_000L, 7_000L)).filterNotNull()
        assertTrue("暂停后恢复播放不应补触发，实际：$after", after.isEmpty())
    }

    @Test
    fun startingAtZero_neverTriggers() {
        val d = StallDetector()
        // 位置一次都没前进过（一直在 0）：启动前不启用，只靠 45 秒看门狗。
        val results = runTicks(d, frozen(0L, 0L, 25)).filterNotNull()
        assertTrue("起始位置 0、一次都没前进过时不触发，实际：$results", results.isEmpty())
    }

    @Test
    fun seekJump_doesNotMistake() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        // 冻住 1.5 秒（不到 2 秒计次门槛），然后 seek 跳到 60000。
        val before = runTicks(d, frozen(5_000L, 5_500L, 4)).filterNotNull()
        assertTrue(before.isEmpty())
        // seek 本身不触发，跳变后冻住 1.5 秒也不触发（冻结计时已清零）。
        val jump = d.onTick(60_000L, 7_500L, paused = false, isLive = false)
        assertNull("seek 跳变本身不应触发", jump)
        val after = runTicks(d, frozen(60_000L, 8_000L, 4)).filterNotNull()
        assertTrue("seek 后短暂冻住不应误判，实际：$after", after.isEmpty())
    }

    // v1.0.17 A：小步前进记 lastAdvanceAt（seek 跳变不记）+ 8 秒单冻
    // 触发加“距上次前进 ≥ 7 秒”二次确认。注：通过公开 API 只能测到回归
    // 行为——冻结计时从位置停止变化时起算，冻满 8 秒时上次前进至少也是
    // 8 秒前，7 秒条件一般恒成立；它是防冻结计时与前进记录将来不一致时
    // 的误触发（防御性条件），不是靠一次调用就能单独触发的分支。
    @Test
    fun seekJumpThenFreezeEightSeconds_stillTriggers() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        // seek 跳变（60 秒）本身不触发，也不把“上次前进”改成跳变时刻。
        val jump = d.onTick(60_000L, 7_500L, paused = false, isLive = false)
        assertNull("seek 跳变本身不应触发", jump)
        // 跳变后冻住 8 秒：仍触发（上次真实前进是 5000ms 处，已超 7 秒）。
        val triggers = runTicks(d, frozen(60_000L, 8_000L, 18)).filterNotNull()
        assertEquals("seek 后冻住 8 秒应触发一次", 1, triggers.size)
        assertTrue(triggers[0].contains("8 秒"))
    }

    @Test
    fun advanceAfterShortFreeze_resetsAndNoTrigger() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        runTicks(d, frozen(5_000L, 5_500L, 11))
        val after = runTicks(d, advancing(5_000L, 9_000L)).filterNotNull()
        assertTrue("短冻后恢复前进不应触发，实际：$after", after.isEmpty())
        // v1.0.101：第二次短冻仍不触发（3 次才触发）。
        val second = runTicks(d, frozen(9_000L, 20_000L, 11)).filterNotNull()
        assertTrue("第二次短冻不应触发，实际：$second", second.isEmpty())
    }

    @Test
    fun live_neverTriggers() {
        val d = StallDetector()
        val results = (0 until 25).map { i ->
            d.onTick(0L, i * 500L, paused = false, isLive = true)
        }
        assertTrue("直播不触发，实际：${results.filterNotNull()}", results.all { it == null })
    }

    @Test
    fun reset_clearsState() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        val triggers = runTicks(d, frozen(5_000L, 5_500L, 18)).filterNotNull()
        assertEquals(1, triggers.size)
        d.reset()
        // 重置后位置又在 0 起步、一次没前进过：不再触发。
        val after = runTicks(d, frozen(0L, 0L, 25)).filterNotNull()
        assertTrue(after.isEmpty())
    }

    // v1.0.21：seek/缓冲期间暂停看门狗——用户原话“只是快进拖动了视频进度，
    // 它就提示无法播放，加载一会是很正常的嘛”。

    /** 带 buffering/seeking 标志的轮询。 */
    private fun runTicksFlags(
        d: StallDetector, steps: List<Pair<Long, Long>>,
        buffering: Boolean = false, seeking: Boolean = false,
    ): List<String?> = steps.map { (pos, now) ->
        d.onTick(pos, now, paused = false, isLive = false, buffering = buffering, seeking = seeking)
    }

    @Test
    fun seekingPausesWatchdog_noTriggerThenResumes() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        // seek 后位置冻住 20 秒（seeking=true）：正常加载，一次也不触发。
        val duringSeek = runTicksFlags(d, frozen(5_000L, 5_500L, 40), seeking = true)
        assertTrue("seek 期间位置冻住也不应触发，实际：${duringSeek.filterNotNull()}", duringSeek.all { it == null })
        // seek 结束（seeking=false），位置仍冻住：恢复正常判卡顿，8 秒触发一次。
        val after = runTicks(d, frozen(5_000L, 25_500L, 18)).filterNotNull()
        assertEquals("seek 结束后仍冻住 8 秒应触发一次", 1, after.size)
        assertTrue(after[0].contains("8 秒"))
    }

    @Test
    fun bufferingPausesWatchdog_noTriggerThenResumes() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        // 播放器报 buffering、位置冻住 20 秒：正常加载，一次也不触发。
        val duringBuffer = runTicksFlags(d, frozen(5_000L, 5_500L, 40), buffering = true)
        assertTrue("缓冲期间位置冻住也不应触发，实际：${duringBuffer.filterNotNull()}", duringBuffer.all { it == null })
        // 缓冲结束，位置仍冻住：恢复正常判卡顿，8 秒触发一次。
        val after = runTicks(d, frozen(5_000L, 25_500L, 18)).filterNotNull()
        assertEquals("缓冲结束后仍冻住 8 秒应触发一次", 1, after.size)
        assertTrue(after[0].contains("8 秒"))
    }

    @Test
    fun pauseCapExpires_deadSeekStillTriggers() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        // seek 后位置冻住 55 秒：暂停上限 45 秒用完，恢复正常判卡顿，
        // 再冻 8 秒（总计约 53 秒）触发一次——防真正死流无限转圈。
        val results = runTicksFlags(d, frozen(5_000L, 5_500L, 112), seeking = true)
        val triggers = results.filterNotNull()
        assertEquals("死流 seek 超过暂停上限应恰好触发一次", 1, triggers.size)
        assertTrue(triggers[0].contains("8 秒"))
    }

    @Test
    fun seekCompletes_positionAdvances_noTrigger() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        // seek 跳变（位置跳到 60000）本身不触发，随后正常前进也不触发。
        val jump = d.onTick(60_000L, 5_500L, paused = false, isLive = false, seeking = true)
        assertNull("seek 跳变本身不应触发", jump)
        val after = runTicks(d, advancing(60_000L, 65_000L)).filterNotNull()
        assertTrue("seek 完成、位置正常前进不应触发，实际：$after", after.isEmpty())
    }

    @Test
    fun stallCountSurvivesSeekPause() {
        val d = StallDetector()
        runTicks(d, advancing(0L, 5_000L))
        runTicks(d, frozen(5_000L, 5_500L, 11))
        val duringSeek = runTicksFlags(d, frozen(5_000L, 11_000L, 4), seeking = true)
        assertTrue(duringSeek.all { it == null })
        // v1.0.101：seek 后第二次冻仍不触发，第三次才触发，计数保留。
        val second = runTicks(d, frozen(5_000L, 13_000L, 11)).filterNotNull()
        assertTrue("第二次冻不应触发：$second", second.isEmpty())
        runTicks(d, advancing(5_000L, 8_000L))
        val third = runTicks(d, frozen(8_000L, 25_000L, 11)).filterNotNull()
        assertEquals("seek 前后计数保留，第三次应触发", 1, third.size)
    }
}
