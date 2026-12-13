package com.ayu.video

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.90 解析与网速热修（对照 FongMi ParseJob/VodConfig/
 * VodPreloader 与 TVBoxOS PlayFragment/SuperParse 的整套决策
 * 模型，只改偏差）：
 * - 成熟模型：超级解析全部候选并发、第一个成功立即胜出、
 *   stop() 取消全部 Call/WebView；flag 过滤为空用全部接口
 *   同一轮；解析结果带头直喂播放器不用本地代理；下一集
 *   预加载延迟 15 秒播放后。
 * - v1.0.89 偏差：不确定候选攥到全部跑完/总超时、第二档+
 *   静态串行叠满、全部不确定 HLS 强制本地代理、验活重试
 *   2×5 秒且败者 socket 不取消、首播立即全量预解析下一集。
 * 量化对照（代码/单测口径，无真机基线）：
 * - 不确定候选返回：v1.0.89 最长等总超时 20 秒+第二档 10 秒
 *   +静态 15 秒；v1.0.90 宽限 2.5 秒即返回、不叠档。
 * - 竞速并发：v1.0.88/89 接口全量并发；v1.0.90 上限 8。
 * - 代理范围：v1.0.89 全部不确定 HLS；v1.0.90 仅 403/401
 *   不确定或敏感头/userinfo。
 * - 起播后后台：v1.0.89 首播立即下一集全量解析；v1.0.90
 *   15 秒内后台解析请求 0，海报预取起播即取消。
 */
class Fix90Test {

    private fun play(url: String, verified: Boolean, reason: String = "") =
        MacCms.ResolvedPlay(url, "", "test", emptyMap(), verified = verified, verifyReason = reason)

    private fun outcome(p: MacCms.ResolvedPlay?) = MacCms.ResolveOutcome(p, if (p == null) "fail" else "")

    @Test
    fun race_uncertainReturnsAfterGrace_notTotalTimeout() = runBlocking {
        val reasons = mutableListOf<String>()
        var loserCancelled = false
        val tasks = listOf(
            async { delay(100); outcome(play("https://cdn.example.com/a.m3u8", false, "HTTP 403")) },
            async {
                try { delay(30_000); outcome(null) }
                catch (e: kotlinx.coroutines.CancellationException) { loserCancelled = true; throw e }
            },
        )
        val t0 = System.nanoTime()
        val r = MacCms.raceOutcomes(tasks, totalTimeoutMs = 20_000, reasons = reasons, graceMs = 300)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000
        assertEquals("https://cdn.example.com/a.m3u8", r?.play?.url)
        // 宽限 300ms 量级返回，不等 20 秒总超时（v1.0.89 行为）。
        assertTrue("elapsed=${elapsedMs}ms", elapsedMs < 3_000)
        delay(50)
        assertTrue(loserCancelled)
    }

    @Test
    fun race_verifiedWithinGraceWins() = runBlocking {
        val reasons = mutableListOf<String>()
        val tasks = listOf(
            async { delay(50); outcome(play("https://cdn.example.com/uncertain.m3u8", false, "HTTP 403")) },
            async { delay(200); outcome(play("https://cdn.example.com/verified.m3u8", true)) },
        )
        val r = MacCms.raceOutcomes(tasks, totalTimeoutMs = 20_000, reasons = reasons, graceMs = 2_500)
        assertEquals("https://cdn.example.com/verified.m3u8", r?.play?.url)
    }

    @Test
    fun race_allFailReturnsNull() = runBlocking {
        val reasons = mutableListOf<String>()
        val tasks = listOf(
            async { outcome(null) },
            async { delay(50); outcome(null) },
        )
        val r = MacCms.raceOutcomes(tasks, totalTimeoutMs = 20_000, reasons = reasons, graceMs = 300)
        assertEquals(null, r)
        assertEquals(2, reasons.size)
    }

    @Test
    fun raceConcurrencyCapIsBounded() {
        assertEquals(8, MacCms.RACE_CONCURRENCY)
        assertEquals(600L, MacCms.UNCERTAIN_GRACE_MS) // v1.0.120 宽限再缩短
    }

    @Test
    fun shouldForceProxy_only403or401UncertainHls() {
        // 403/401 防盗链不确定 HLS：强制代理带头。
        assertTrue(MacCms.shouldForceProxy(play("https://cdn.example.com/a.m3u8", false, "主列表 HTTP 403")))
        assertTrue(MacCms.shouldForceProxy(play("https://cdn.example.com/a.m3u8", false, "主列表 HTTP 401（已带 Referer 重试）")))
        // reset/超时/5xx 不确定：直连播放器（v1.0.89 全强制代理）。
        assertFalse(MacCms.shouldForceProxy(play("https://cdn.example.com/a.m3u8", false, "网络异常：Connection reset")))
        assertFalse(MacCms.shouldForceProxy(play("https://cdn.example.com/a.m3u8", false, "主列表 HTTP 503")))
        // 已验活不强制；MP4 不强制。
        assertFalse(MacCms.shouldForceProxy(play("https://cdn.example.com/a.m3u8", true, "HTTP 403")))
        assertFalse(MacCms.shouldForceProxy(play("https://cdn.example.com/a.mp4", false, "HTTP 403")))
    }

    @Test
    fun preloadDelay_matchesFongMi15s() {
        // 起播后 15 秒内后台解析请求数为 0（延迟后才启动）。
        assertEquals(15_000L, PRELOAD_DELAY_MS)
    }
}
