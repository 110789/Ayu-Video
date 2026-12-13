package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.100：按栖影 v0.8 说明整合——直链失败先嗅探一次该地址、
 * 源超时源页面可改、嗅探静音播放 2 秒重试。
 */
class Fix100Test {

    // ---------- 直链失败先嗅探一次 ----------

    @Test
    fun sniffFailedDirect_errorTimeoutStalled_sniff() {
        for (cause in listOf(SwitchCause.FAILURE, SwitchCause.TIMEOUT, SwitchCause.STALLED)) {
            assertTrue(
                shouldSniffFailedDirect(false, false, cause, "https://cdn.example.com/a.m3u8", false),
            )
        }
    }

    @Test
    fun sniffFailedDirect_manualLiveRebuffering_noSniff() {
        val url = "https://cdn.example.com/a.m3u8"
        assertFalse(shouldSniffFailedDirect(true, false, SwitchCause.FAILURE, url, false))
        assertFalse(shouldSniffFailedDirect(false, true, SwitchCause.FAILURE, url, false))
        // 反复缓冲 = 慢但能播（v1.0.99），不嗅不换。
        assertFalse(shouldSniffFailedDirect(false, false, SwitchCause.REBUFFERING, url, false))
    }

    @Test
    fun sniffFailedDirect_oncePerUrl_noLoop() {
        assertFalse(
            shouldSniffFailedDirect(
                false, false, SwitchCause.FAILURE,
                "https://cdn.example.com/a.m3u8", alreadySniffed = true,
            ),
        )
    }

    @Test
    fun sniffFailedDirect_localProxyAndNonHttp_noSniff() {
        assertFalse(
            shouldSniffFailedDirect(
                false, false, SwitchCause.FAILURE,
                "http://127.0.0.1:9978/proxy?do=jar", false,
            ),
        )
        assertFalse(
            shouldSniffFailedDirect(
                false, false, SwitchCause.FAILURE,
                "http://localhost:9978/s/0123456789abcdef", false,
            ),
        )
        assertFalse(
            shouldSniffFailedDirect(false, false, SwitchCause.FAILURE, "rtmp://x/live", false),
        )
        assertFalse(shouldSniffFailedDirect(false, false, SwitchCause.FAILURE, "", false))
    }

    @Test
    fun sniffFailedDirect_timeoutCapped8s() {
        assertEquals(8_000L, FAILED_DIRECT_SNIFF_TIMEOUT_MS)
    }

    @Test
    fun resetEpisodeAttempts_clearsSniffedFailed() {
        val tried = mutableSetOf("a")
        val sources = mutableSetOf("s")
        val failures = mutableListOf("f")
        val sniffed = mutableSetOf("https://cdn.example.com/a.m3u8")
        resetEpisodeAttempts(tried, sources, failures, sniffed)
        assertTrue(tried.isEmpty() && sources.isEmpty() && failures.isEmpty() && sniffed.isEmpty())
    }

    // ---------- 源超时可改 ----------

    @Test
    fun sourceTimeout_default15_clamp5to60() {
        // Repo.setSourceTimeout 的存储口径与 playTimeoutSeconds 一致：
        // <=0 默认 15，正数夹 5–60。
        assertEquals(15, MacCms.playTimeoutSeconds(0))
        assertEquals(5, MacCms.playTimeoutSeconds(1))
        assertEquals(60, MacCms.playTimeoutSeconds(600))
        assertEquals(30, MacCms.playTimeoutSeconds(30))
    }

    // ---------- 嗅探静音播放 2 秒重试 ----------

    @Test
    fun buildClickJs_mutedPlay() {
        val js = WebViewSniffer.buildClickJs(listOf("video"))
        assertTrue(js.contains("el.muted=true"))
        assertTrue(js.contains("el.play()"))
    }

    // ---------- 源健康分（栖影 switch.js rate） ----------

    @Test
    fun sourceHealth_clampPlusMinus10() {
        assertEquals(10, clampSourceHealth(11))
        assertEquals(-10, clampSourceHealth(-99))
        assertEquals(3, clampSourceHealth(3))
        assertEquals(0, clampSourceHealth(0))
    }

    @Test
    fun candidateScore_ruleIncludeBonus_badWordPenalty() {
        val plain = WebViewSniffer.candidateFor("https://cdn.example.com/a.m3u8")
        val included = WebViewSniffer.candidateFor(
            "https://cdn.example.com/a.m3u8", ruleInclude = true,
        )
        val ad = WebViewSniffer.candidateFor("https://cdn.example.com/preview.m3u8")
        PageParser.scoreSource(plain)
        PageParser.scoreSource(included)
        PageParser.scoreSource(ad)
        assertEquals(plain.score + 5, included.score)
        assertTrue(ad.score < plain.score)
        // hls 高于 mp4（栖影 m3u8>mp4 同口径）。
        val mp4 = WebViewSniffer.candidateFor("https://cdn.example.com/a.mp4")
        PageParser.scoreSource(mp4)
        assertTrue(plain.score > mp4.score)
    }

    @Test
    fun episodeMatch_exactAndNumber_beatsYearDigits() {
        val line = MacCms.MacLine(
            "l",
            listOf(
                MacCms.Ep("2024 第1集", "u1"),
                MacCms.Ep("2024 第2集 1080p", "u2"),
            ),
        )
        assertEquals("u2", MacCms.episodeForLine(line, 1, "第2集")?.url)
        assertEquals("u1", MacCms.episodeForLine(line, 2, "2024 第1集")?.url)
    }

    @Test
    fun clickRetry_every2s_candidateWaitKept() {
        assertEquals(2_000L, WebViewSniffer.CLICK_RETRY_MS)
        // 首候选等待保留 1.5 秒（栖影 2.5 秒会拖慢起播），
        // 广告等待封顶 2 秒不变。
        assertEquals(1_500L, WebViewSniffer.CANDIDATE_WAIT_MS)
        assertEquals(2_000L, WebViewSniffer.BAD_MEDIA_WAIT_MS)
    }
}
