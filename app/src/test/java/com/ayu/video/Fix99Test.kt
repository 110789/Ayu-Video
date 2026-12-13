package com.ayu.video

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.99：起播/网速向 QiyingBox 极简壳学习（少层直达）+
 * 超时判断校准（硬错误才兜底、慢但能播不切走）。
 * - 视频格式直链零串行验活直喂播放器（首帧前请求数 1→0）。
 * - 竞速验活封顶 3+2 秒→1.5+1 秒、不确定宽限 2.5 秒→1 秒。
 * - 有解析接口时通用嗅探延后 1.2 秒，JSON 先胜零流量。
 * - 点播即取消海报预取；反复缓冲不再自动换线。
 */
class Fix99Test {

    private fun readFile(name: String): String {
        val candidates = listOf(
            File("app/src/main/java/com/ayu/video/$name"),
            File("src/main/java/com/ayu/video/$name"),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun directVideoFormat_noSerialVerify_returnsImmediately() = runBlocking {
        // 不可达域名：若仍串行验活，必然等满封顶或报网络异常；
        // 零请求直喂则立即返回原地址。
        val start = System.nanoTime()
        val outcome = MacCms.resolvePlayUrlDetailed(
            "https://cdn.invalid.example/a/index.m3u8",
            "https://site.example/api.php/provide/vod/",
        )
        val elapsedMs = (System.nanoTime() - start) / 1_000_000
        assertNotNull(outcome.play)
        assertEquals("https://cdn.invalid.example/a/index.m3u8", outcome.play!!.url)
        assertTrue("直链解析应零请求立即返回，实际 ${elapsedMs}ms", elapsedMs < 1_000)
    }

    @Test
    fun directMp4_noSerialVerify() = runBlocking {
        val outcome = MacCms.resolvePlayUrlDetailed(
            "https://cdn.invalid.example/movie.mp4",
            "https://site.example/api.php/provide/vod/",
        )
        assertNotNull(outcome.play)
        assertEquals("https://cdn.invalid.example/movie.mp4", outcome.play!!.url)
    }

    @Test
    fun speedCaps_graceAndSniffDelay() {
        assertEquals(600L, MacCms.UNCERTAIN_GRACE_MS) // v1.0.120
        assertEquals(800L, MacCms.GENERIC_SNIFF_DELAY_MS) // v1.0.120
        val mac = readFile("MacCms.kt")
        assertTrue(mac.contains("attempt(headers, false, 1_500)"))
        assertTrue(mac.contains("delay(GENERIC_SNIFF_DELAY_MS)"))
    }

    @Test
    fun posterPrefetch_cancelledAtPlayTap() {
        val screens = readFile("Screens.kt")
        val resolveIdx = screens.indexOf("fun resolveAndPlay(")
        val cancelIdx = screens.indexOf("Repo.cancelPosterPrefetch()", resolveIdx)
        val resolvingIdx = screens.indexOf("resolving = true", resolveIdx)
        assertTrue(resolveIdx >= 0 && cancelIdx > resolveIdx)
        assertTrue("取消预取应在解析开始前", cancelIdx < resolvingIdx)
    }

    @Test
    fun rebuffer_noLongerAutoSwitches() {
        val player = readFile("PlayerScreen.kt")
        assertTrue(player.contains("rebufferTracker.consumeSwitchRequest()"))
        assertTrue(
            "反复缓冲不得再触发 attemptSwitch",
            !player.contains("attemptSwitch(\"播放中反复缓冲"),
        )
        // 真卡死覆盖仍在：位置冻结与 45 秒无进展。
        assertTrue(player.contains("SwitchCause.STALLED"))
        assertTrue(player.contains("shouldFireNoProgressWatchdog"))
    }
}
