package com.ayu.video

import androidx.media3.common.PlaybackException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.31：Exo 直播内核的纯函数（ExoEngine.kt，纯 JVM，不碰网络、
 * 不碰播放器）——路由、请求头、协议拦截、报错文案。
 */
class ExoEngineTest {

    // v1.0.47：兜底名单改读 SharedEngineHolder 的 App 级集合——本文件
    // 记进去的地址，@After 里清掉，不污染其它测试（写法同 Audit47EngineTest）。
    private val vodFallbackUrl = "http://example.com/v.mp4"
    private val liveFallbackUrl = "http://example.com/cctv1.m3u8"

    @After
    fun cleanupExoFallback() {
        try { SharedEngineHolder.clearExoFallback(vodFallbackUrl, isLive = false) } catch (_: Exception) {}
        try { SharedEngineHolder.clearExoFallback(liveFallbackUrl, isLive = true) } catch (_: Exception) {}
    }

    // ---------- liveNeedsExoEngine ----------

    @Test
    fun flvVerdict_usesExo() {
        assertTrue(
            liveNeedsExoEngine(
                "http://live.metshop.top/huya/11342424?cdn=alicdn",
                ProbeResult(ProbeVerdict.FLV, "FLV 格式，走 Exo 直播内核"),
            ),
        )
    }

    @Test
    fun flvSuffixWithQuery_usesExo() {
        assertTrue(liveNeedsExoEngine("http://example.com/live/a.flv?token=x", null))
        assertTrue(liveNeedsExoEngine("http://example.com/live/a.FLV", null))
    }

    @Test
    fun m3u8AndMp4_useSystemPlayer() {
        assertFalse(
            liveNeedsExoEngine(
                "http://example.com/cctv1.m3u8",
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
            ),
        )
        assertFalse(
            liveNeedsExoEngine(
                "http://example.com/v.mp4",
                ProbeResult(ProbeVerdict.PLAYABLE, "mp4"),
            ),
        )
    }

    @Test
    fun noSuffix_noVerdict_usesExo() {
        assertTrue(liveNeedsExoEngine("https://live.metshop.top/huya/11342424", null))
    }

    @Test
    fun rtmpAndRtsp_routeToExo() {
        // 路由进 Exo，load() 里再诚实报不支持（不静默走系统播放器）。
        assertTrue(liveNeedsExoEngine("rtmp://live.example.com/app/stream", null))
        assertTrue(liveNeedsExoEngine("rtsp://192.168.1.10:554/live", null))
    }

    // ---------- shouldStopSharedPlayerOnRelease (v1.0.34 P0) ----------

    @Test
    fun stopOnRelease_currentEngineStops() {
        // 真正退出播放页：本引擎仍是 holder 的当前引擎，没有新引擎接手，
        // release() 必须停掉共享单例播放器，否则音频在后台继续播。
        assertTrue(shouldStopSharedPlayerOnRelease(true))
    }

    @Test
    fun stopOnRelease_supersededEngineDoesNotStop() {
        // 换台/换源：旧引擎 release 跑在新引擎登记之后，旧引擎已不是
        // current，不停——停了会把新引擎刚准备好的源也停掉。
        assertFalse(shouldStopSharedPlayerOnRelease(false))
    }

    // ---------- exoRequestHeaders ----------

    @Test
    fun headers_defaultUaAndReferer() {
        val h = exoRequestHeaders("https://example.com/")
        assertEquals(MacCms.UA, h["User-Agent"])
        assertEquals("https://example.com/", h["Referer"])
    }

    @Test
    fun headers_extraOverridesUa_emptyValuesSkipped() {
        val h = exoRequestHeaders(
            "",
            mapOf("User-Agent" to "CustomUA/1.0", "X-Empty" to "", "Accept" to "*/*"),
        )
        assertEquals("CustomUA/1.0", h["User-Agent"])
        assertEquals("*/*", h["Accept"])
        assertFalse(h.containsKey("X-Empty"))
        assertFalse(h.containsKey("Referer"))
    }

    // ---------- isUnsupportedLiveScheme ----------

    @Test
    fun unsupportedScheme_rtmpRtsp() {
        assertTrue(isUnsupportedLiveScheme("rtmp://live.example.com/app/stream"))
        assertTrue(isUnsupportedLiveScheme("RTSP://192.168.1.10:554/live"))
    }

    @Test
    fun supportedScheme_httpHttps() {
        assertFalse(isUnsupportedLiveScheme("https://live.metshop.top/huya/11342424"))
        assertFalse(isUnsupportedLiveScheme("http://101.35.240.114:88/live.php?id=CCTV3"))
        assertFalse(isUnsupportedLiveScheme(""))
    }

    // ---------- exoErrorText ----------

    @Test
    fun errorText_networkIsHumanText() {
        assertEquals(
            "网络不通，拉不到直播流",
            exoErrorText(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED", null),
        )
        assertEquals(
            "网络不通，拉不到直播流",
            exoErrorText(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT", null),
        )
    }

    @Test
    fun errorText_badHttpStatus_isRejected() {
        assertEquals(
            "直播源拒绝访问（Response code: 403）",
            exoErrorText(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, "ERROR_CODE_IO_BAD_HTTP_STATUS", "Response code: 403"),
        )
    }

    @Test
    fun errorText_decoderFailed() {
        assertEquals(
            "解码失败",
            exoErrorText(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, "ERROR_CODE_DECODER_INIT_FAILED", null),
        )
        assertEquals(
            "解码失败",
            exoErrorText(PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED, "ERROR_CODE_DECODER_QUERY_FAILED", ""),
        )
    }

    @Test
    fun errorText_otherShowsCodeName() {
        assertEquals(
            "Exo 播放失败：ERROR_CODE_TIMEOUT",
            exoErrorText(PlaybackException.ERROR_CODE_TIMEOUT, "ERROR_CODE_TIMEOUT", null),
        )
    }

    // ---------- v1.0.31：点播自动切 Exo（系统失败才切，只一次） ----------

    @Test
    fun needsExoEngine_vodDefaultsToSystem() {
        // 点播默认系统内核：FLV 探针结论也不改默认（点播 FLV 先走系统，
        // 失败才切 Exo）；兜底名单里没有就是系统。
        assertFalse(
            needsExoEngine(
                false,
                "http://example.com/v.flv",
                ProbeResult(ProbeVerdict.FLV, "FLV 格式，走 Exo 直播内核"),
            ),
        )
        assertFalse(needsExoEngine(false, "http://example.com/v.mp4", null))
    }

    @Test
    fun needsExoEngine_vodFallbackListUsesExo() {
        // 该地址系统内核已失败过一次（在点播兜底名单里）→ Exo。
        SharedEngineHolder.noteExoFallback(vodFallbackUrl, isLive = false)
        assertTrue(
            needsExoEngine(
                false,
                vodFallbackUrl,
                ProbeResult(ProbeVerdict.PLAYABLE, "mp4"),
            ),
        )
        // 别的地址不在名单里——还是系统。
        assertFalse(
            needsExoEngine(false, "http://example.com/other.mp4", null),
        )
    }

    @Test
    fun needsExoEngine_liveUnchanged() {
        // 直播路由不变：FLV 结论走 Exo；直播兜底名单也走 Exo；点播兜底
        // 名单纯属点播，不影响直播。
        SharedEngineHolder.noteExoFallback(liveFallbackUrl, isLive = true)
        assertTrue(
            needsExoEngine(
                true,
                liveFallbackUrl,
                ProbeResult(ProbeVerdict.FLV, "FLV"),
            ),
        )
        // 注意：兜底集合是 App 级共享状态（旧签名是每调用一份名单），
        // 不先清掉上面记的地址，下一个断言会被兜底名单带成 true。
        SharedEngineHolder.clearExoFallback(liveFallbackUrl, isLive = true)
        assertFalse(
            needsExoEngine(
                true,
                liveFallbackUrl,
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
            ),
        )
    }

    @Test
    fun vodFallback_systemErrorFirstTime_fallsBack() {
        assertTrue(vodShouldFallbackToExo(isLive = false, useExoEngine = false, triedExo = false))
    }

    @Test
    fun vodFallback_noSecondFallback() {
        // 已经是 Exo 了（Exo 再失败）→ 不再切，走换源。
        assertFalse(vodShouldFallbackToExo(isLive = false, useExoEngine = true, triedExo = true))
        // 该地址已试过 Exo → 不再切，走换源。
        assertFalse(vodShouldFallbackToExo(isLive = false, useExoEngine = false, triedExo = true))
    }

    @Test
    fun vodFallback_liveNever() {
        // 直播不走点播兜底（直播有自己的路由与同名重试）。
        assertFalse(vodShouldFallbackToExo(isLive = true, useExoEngine = false, triedExo = false))
    }

    // ---------- v1.0.33：headersFromExtrasJson ----------

    @Test
    fun headersFromExtrasJson_roundTrip() {
        assertEquals(
            mapOf("Referer" to "https://site.test/", "Cookie" to "a=b"),
            headersFromExtrasJson("""{"Referer": "https://site.test/", "Cookie": "a=b"}"""),
        )
        assertEquals(emptyMap<String, String>(), headersFromExtrasJson(""))
        assertEquals(emptyMap<String, String>(), headersFromExtrasJson("   "))
        // 坏 JSON 返回空 map（不抛）；空值跳过。
        assertEquals(emptyMap<String, String>(), headersFromExtrasJson("{broken"))
        assertEquals(
            mapOf("Cookie" to "a=b"),
            headersFromExtrasJson("""{"Referer": "", "Cookie": "a=b"}"""),
        )
    }
}
