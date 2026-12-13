package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.77：播放逻辑对齐 TVBoxOS + 重试阶梯纯函数（单测）。
 * 只测纯函数：AppSettings 的 StateFlow setter、PlayerScreen 的状态机
 * 不在这里测。
 */
class Fix77PlaybackLogicTest {

    private val parses = listOf(
        MacCms.ParseEndpoint(name = "解析A", url = "https://parse-a.example/api?url=", type = 1),
        MacCms.ParseEndpoint(name = "解析B", url = "https://parse-b.example/api?url=", type = 1),
    )

    // ---------- selectParsesForPlayUrl（v1.0.88 恢复 v1.0.83） ----------

    @Test
    fun select_emptyPlayUrl_allParses() {
        assertEquals(null, MacCms.selectParsesForPlayUrl("", parses))
    }

    @Test
    fun select_jsonPrefix_inlineType1() {
        val got = MacCms.selectParsesForPlayUrl("json:https://inline.example/api?url=", parses)!!
        assertEquals(1, got.size)
        assertEquals(1, got[0].type)
        assertEquals("https://inline.example/api?url=", got[0].url)
    }

    @Test
    fun select_parseKnown_namedEndpoint() {
        val got = MacCms.selectParsesForPlayUrl("parse:解析B", parses)!!
        assertEquals(listOf("解析B"), got.map { it.name })
    }

    @Test
    fun select_parseUnknown_emptyForAllFallback() {
        val got = MacCms.selectParsesForPlayUrl("parse:不存在的接口", parses)
        assertEquals(emptyList<MacCms.ParseEndpoint>(), got)
    }

    @Test
    fun select_otherNonEmpty_type0Encoded() {
        val got = MacCms.selectParsesForPlayUrl("https://sniff.example/play?url=", parses)!!
        assertEquals(0, got[0].type)
        assertTrue(got[0].appendRaw) // v1.0.101：站级 playUrl 原样拼接
    }

    // ---------- readJsonParseResult ----------

    @Test
    fun jsonParse_dataUrlWinsOverRootUrl() {
        val body = """{"url":"https://root.example/v.mp4","data":{"url":"https://data.example/v.mp4"}}"""
        val (url, _) = MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/")!!
        assertEquals("https://data.example/v.mp4", url)
    }

    @Test
    fun jsonParse_rootUrlWhenNoData() {
        val body = """{"url":"https://root.example/v.mp4"}"""
        val (url, _) = MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/")!!
        assertEquals("https://root.example/v.mp4", url)
    }

    @Test
    fun jsonParse_headersPluralKeyRead() {
        // headers（复数）以前只读 header，里面的头全丢了。
        val body = """{"url":"https://x.example/v.mp4","headers":{"Referer":"https://ref.example/"}}"""
        val (_, headers) = MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/")!!
        assertEquals("https://ref.example/", headers["Referer"])
    }

    @Test
    fun jsonParse_dataHeadersWinOverRoot() {
        val body = """{"url":"https://x.example/v.mp4","header":{"User-Agent":"root-ua"},"data":{"header":{"User-Agent":"data-ua"}}}"""
        val (_, headers) = MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/")!!
        assertEquals("data-ua", headers["User-Agent"])
    }

    @Test
    fun jsonParse_topLevelUaAndRefererMerged() {
        val body = """{"url":"https://x.example/v.mp4","user-agent":"top-ua","referer":"https://top.example/"}"""
        val (_, headers) = MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/")!!
        assertEquals("top-ua", headers["User-Agent"])
        assertEquals("https://top.example/", headers["Referer"])
    }

    @Test
    fun jsonParse_videoPrefixStripped() {
        val body = """{"url":"video://https://x.example/v.mp4"}"""
        val (url, _) = MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/")!!
        assertEquals("https://x.example/v.mp4", url)
    }

    @Test
    fun jsonParse_doubleSlashKeepsHttps() {
        // // 补协议：接口是 https 就补 https:（TVBoxOS 固定 http:，这里更优）。
        val body = """{"url":"//cdn.example/v.mp4"}"""
        val (urlHttps, _) = MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/")!!
        assertEquals("https://cdn.example/v.mp4", urlHttps)
        val (urlHttp, _) = MacCms.readJsonParseResult(body, emptyMap(), "http://p.example/")!!
        assertEquals("http://cdn.example/v.mp4", urlHttp)
    }

    @Test
    fun jsonParse_nonHttpSchemeRejected() {
        val body = """{"url":"ftp://x.example/v.mp4"}"""
        assertNull(MacCms.readJsonParseResult(body, emptyMap(), "https://p.example/"))
    }

    // ---------- playTimeoutSeconds ----------

    @Test
    fun timeout_defaultsAndClamps() {
        assertEquals(15, MacCms.playTimeoutSeconds(0))
        assertEquals(15, MacCms.playTimeoutSeconds(-3))
        assertEquals(5, MacCms.playTimeoutSeconds(3))
        assertEquals(60, MacCms.playTimeoutSeconds(100))
        assertEquals(30, MacCms.playTimeoutSeconds(30))
        assertEquals(5, MacCms.playTimeoutSeconds(5))
        assertEquals(60, MacCms.playTimeoutSeconds(60))
    }

    // ---------- resolveTotalTimeoutMs ----------

    @Test
    fun totalTimeout_unconfigured_noExtension() {
        assertEquals(1200L, MacCms.resolveTotalTimeoutMs(1200L, 0))
        assertEquals(1200L, MacCms.resolveTotalTimeoutMs(1200L, -5))
    }

    @Test
    fun totalTimeout_defaultSourceTimeout_keeps20s() {
        // 默认源超时 15 秒 → 16 秒 < 20 秒默认总超时，不动。
        assertEquals(20_000L, MacCms.resolveTotalTimeoutMs(20_000L, 15))
    }

    @Test
    fun totalTimeout_largeSourceTimeout_extends() {
        // 源超时 30 秒 → 总超时延长到 31 秒（TVBoxOS 公式）。
        assertEquals(31_000L, MacCms.resolveTotalTimeoutMs(20_000L, 30))
        assertEquals(61_000L, MacCms.resolveTotalTimeoutMs(20_000L, 60))
    }

    // ---------- shouldResetRetryWindow ----------

    @Test
    fun retryWindow_neverOpened_resets() {
        assertTrue(shouldResetRetryWindow(0L, 1000L))
    }

    @Test
    fun retryWindow_within60s_keeps() {
        assertFalse(shouldResetRetryWindow(1000L, 60_000L))
        assertFalse(shouldResetRetryWindow(1000L, 61_000L))
    }

    @Test
    fun retryWindow_over60s_resets() {
        assertTrue(shouldResetRetryWindow(1000L, 61_001L))
    }

    // ---------- shouldAutoSwitchPlayer ----------

    @Test
    fun autoSwitchPlayer_autoSystemFailure_true() {
        assertTrue(
            shouldAutoSwitchPlayer(EngineMode.AUTO, false, false, SwitchCause.FAILURE),
        )
        assertTrue(
            shouldAutoSwitchPlayer(EngineMode.AUTO, false, false, SwitchCause.TIMEOUT),
        )
    }

    @Test
    fun autoSwitchPlayer_manualModeOrExo_false() {
        assertFalse(shouldAutoSwitchPlayer(EngineMode.SYSTEM, false, false, SwitchCause.FAILURE))
        assertFalse(shouldAutoSwitchPlayer(EngineMode.EXO, false, false, SwitchCause.FAILURE))
        assertFalse(shouldAutoSwitchPlayer(EngineMode.AUTO, true, false, SwitchCause.FAILURE))
    }

    @Test
    fun autoSwitchPlayer_alreadySwitchedOrStall_false() {
        assertFalse(shouldAutoSwitchPlayer(EngineMode.AUTO, false, true, SwitchCause.FAILURE))
        assertFalse(shouldAutoSwitchPlayer(EngineMode.AUTO, false, false, SwitchCause.STALLED))
        assertFalse(shouldAutoSwitchPlayer(EngineMode.AUTO, false, false, SwitchCause.REBUFFERING))
    }

    // ---------- engineTimeoutReason ----------

    @Test
    fun timeoutReason_withAndWithoutDetail() {
        assertEquals("连接超时（45 秒无画面）", engineTimeoutReason("连接超时（45 秒无画面）", null))
        assertEquals("连接超时（45 秒无画面）", engineTimeoutReason("连接超时（45 秒无画面）", "  "))
        assertEquals(
            "连接超时（45 秒无画面）（Exo 解码器初始化失败）",
            engineTimeoutReason("连接超时（45 秒无画面）", "Exo 解码器初始化失败"),
        )
    }
}
