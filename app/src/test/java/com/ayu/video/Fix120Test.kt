package com.ayu.video

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.120：快起播且稳——快路与解析竞速并行先出先播、嗅探延后
 * 缩短、不确定宽限缩短；验活/广告过滤/直链零验活口径不变。
 */
class Fix120Test {

    private fun play(url: String) =
        MacCms.ResolveOutcome(MacCms.ResolvedPlay(url), "")

    private fun fail(reason: String) = MacCms.ResolveOutcome(null, reason)

    @Test
    fun firstPlay_fastWins_slowCancelled() = runBlocking {
        val reasons = mutableListOf<String>()
        var slowFinished = false
        val slow = async {
            delay(5_000)
            slowFinished = true
            play("https://slow.example/a.m3u8")
        }
        val fast = async {
            delay(50)
            play("https://fast.example/a.m3u8")
        }
        val winner = MacCms.firstPlayOutcome(listOf(slow, fast), reasons)
        assertEquals("https://fast.example/a.m3u8", winner?.play?.url)
        delay(100)
        assertTrue("败者应被取消", slow.isCancelled)
        assertTrue(!slowFinished)
    }

    @Test
    fun firstPlay_firstFails_waitsOther() = runBlocking {
        val reasons = mutableListOf<String>()
        val a = async {
            delay(30)
            fail("快路失败")
        }
        val b = async {
            delay(120)
            play("https://parse.example/a.m3u8")
        }
        val winner = MacCms.firstPlayOutcome(listOf(a, b), reasons)
        assertEquals("https://parse.example/a.m3u8", winner?.play?.url)
        assertEquals(listOf("快路失败"), reasons)
    }

    @Test
    fun firstPlay_allFail_nullWithReasons() = runBlocking {
        val reasons = mutableListOf<String>()
        val a = async { fail("短链 HTTP 404（已失效）") }
        val b = async {
            delay(30)
            fail("并行解析总超时（20 秒）")
        }
        assertNull(MacCms.firstPlayOutcome(listOf(a, b), reasons))
        assertEquals(2, reasons.size)
    }

    @Test
    fun speedCaps_sniffDelayAndGrace() {
        assertEquals(800L, MacCms.GENERIC_SNIFF_DELAY_MS)
        assertEquals(600L, MacCms.uncertainGraceMs("直链 HTTP 403（未证实已死）"))
        assertEquals(1_500L, MacCms.uncertainGraceMs("网络异常：直链请求失败：timeout"))
        assertEquals(1_000L, MacCms.uncertainGraceMs("直链 HTTP 500（未证实已死）"))
    }

    @Test
    fun directLink_stillZeroSerialVerify() = runBlocking {
        val start = System.nanoTime()
        val outcome = MacCms.resolvePlayUrlDetailed(
            "https://cdn.invalid.example/movie.m3u8",
            "https://site.example/api.php/provide/vod/",
        )
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertEquals("https://cdn.invalid.example/movie.m3u8", outcome.play?.url)
        assertTrue("直链应零请求立即返回，实际 ${elapsedMs}ms", elapsedMs < 1_000)
    }

    @Test
    fun fastPath_parallelWithParses_verifyKept() {
        val mac = File(
            "app/src/main/java/com/ayu/video/MacCms.kt",
        ).takeIf { it.exists() }?.readText()
            ?: File("src/main/java/com/ayu/video/MacCms.kt").readText()
        // 快路与解析并行：两个 async 进 firstPlayOutcome。
        assertTrue(mac.contains("async { fastPathResolve(url, cleanHeaders, cacheContext) }"))
        assertTrue(mac.contains("async { parseTask() }"))
        // 竞速候选验活保留（防快而坏/广告地址抢先胜出）。
        assertTrue(mac.contains("attempt(headers, false, 1_500)"))
        assertTrue(mac.contains("delay(GENERIC_SNIFF_DELAY_MS)"))
    }
}
