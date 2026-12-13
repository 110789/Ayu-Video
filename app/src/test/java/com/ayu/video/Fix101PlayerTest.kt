package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.101：解析组 + 播放器组审计修复的纯函数单测。
 * 用户规则：自动化、慢但能播不切走、手动优先、直链直喂不回退。
 */
class Fix101PlayerTest {

    // ---- 解析 P0-2 / P1-12：LocalProxy 跨 CDN 与播放列表改写 ----

    @Test
    fun proxyCrossHost_stripsCookieAuth_keepsRefererOriginUa() {
        val headers = mapOf(
            "Cookie" to "c=1", "Authorization" to "Basic x",
            "Referer" to "https://a.test/", "Origin" to "https://a.test",
            "User-Agent" to "UA",
        )
        val out = LocalProxy.headersForProxyTarget(
            headers, "https://a.test/list.m3u8", "https://cdn.b.test/seg.ts",
        )
        assertNull(out["Cookie"])
        assertNull(out["Authorization"])
        assertEquals("https://a.test/", out["Referer"])
        assertEquals("https://a.test", out["Origin"])
        assertEquals("UA", out["User-Agent"])
        // 同 host 原样保留凭据。
        val same = LocalProxy.headersForProxyTarget(
            headers, "https://a.test/list.m3u8", "https://a.test/seg.ts",
        )
        assertEquals("c=1", same["Cookie"])
    }

    @Test
    fun proxyPlaylistHead_extensionlessByContent() {
        assertTrue(LocalProxy.looksLikePlaylistHead("#EXTM3U\n#EXT-X-VERSION:3".toByteArray()))
        assertTrue(LocalProxy.looksLikePlaylistHead("\uFEFF #EXTM3U".toByteArray()))
        assertFalse(LocalProxy.looksLikePlaylistHead("<html>no</html>".toByteArray()))
    }

    @Test
    fun rewritePlaylist_allUriTags() {
        val text = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=SUBTITLES,URI="subs/zh.vtt"
            #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=1,URI="iframes.m3u8"
            #EXT-X-KEY:METHOD=AES-128,URI='key.bin'
            #EXT-X-MAP:URI=init.mp4
            seg1.ts
        """.trimIndent()
        val out = LocalProxy.rewritePlaylist(
            text, "https://a.test/v/list.m3u8", "http://127.0.0.1:9/s/abc",
        )
        assertTrue(out.contains("URI=\"http://127.0.0.1:9/s/abc?u="))
        assertFalse(out.contains("URI=\"subs/"))
        assertFalse(out.contains("URI=\"iframes"))
        assertFalse(out.contains("URI='key.bin'"))
        assertFalse(out.contains("URI=init.mp4"))
        assertTrue(out.contains("seg1.ts") || out.contains("u=https"))
    }

    // ---- 解析 P1-1/P1-2：预算与宽限 ----

    @Test
    fun stageBudget_firstStageAndRemaining() {
        assertEquals(3_200L, MacCms.firstStageBudgetMs(8_000L))
        assertEquals(4_800L, MacCms.remainingStageBudgetMs(8_000L, 3_200L))
        assertEquals(1L, MacCms.remainingStageBudgetMs(8_000L, 99_000L))
        assertEquals(11_000L, MacCms.staticParseDeadlineMs(0L))
    }

    @Test
    fun uncertainGrace_byReason() {
        assertEquals(600L, MacCms.uncertainGraceMs("直链 HTTP 403（未证实已死）")) // v1.0.120
        assertEquals(600L, MacCms.uncertainGraceMs("直链 HTTP 401（未证实已死）"))
        assertEquals(1_500L, MacCms.uncertainGraceMs("网络异常：直链请求失败：timeout"))
        assertEquals(1_000L, MacCms.uncertainGraceMs("直链 HTTP 500（未证实已死）"))
    }

    // ---- 解析 P1-3：appendRaw 与非 http scheme ----

    @Test
    fun appendRaw_playUrlPrefixRawAppend() {
        val selected = MacCms.selectParsesForPlayUrl(
            "https://jx.test/play?url=", emptyList(),
        )!![0]
        assertTrue(selected.appendRaw)
        assertEquals(
            "https://jx.test/play?url=https://v.test/watch/1",
            MacCms.parseRequestUrl(selected.url, "https://v.test/watch/1", selected.appendRaw),
        )
        // 配置接口仍编码拼接。
        assertTrue(
            MacCms.parseRequestUrl("https://jx.test/api?url=", "https://v.test/watch/1")
                .contains("https%3A%2F%2F"),
        )
    }

    @Test
    fun resolveCache_nonHttpOrUnverifiedNotCached() {
        val raw = "https://example.com/fix101-nonhttp"
        MacCms.resolveCachePut(
            raw,
            MacCms.ResolvedPlay("rtmp://cdn.example.com/live", verified = true),
        )
        assertNull(MacCms.resolveCacheGet(raw))
        MacCms.resolveCachePut(
            raw,
            MacCms.ResolvedPlay("https://cdn.example.com/a.m3u8", verified = false),
        )
        assertNull(MacCms.resolveCacheGet(raw))
    }

    // ---- 解析 P1-4：缓存指纹 ----

    @Test
    fun parsesFingerprint_changesWithEndpoints() {
        val a = listOf(MacCms.ParseEndpoint("j1", "https://jx.test/?url=", 1))
        val b = listOf(MacCms.ParseEndpoint("j1", "https://other.test/?url=", 1))
        assertEquals(MacCms.parsesFingerprint(a), MacCms.parsesFingerprint(a))
        assertFalse(MacCms.parsesFingerprint(a) == MacCms.parsesFingerprint(b))
        val ctx1 = MacCms.resolveCacheContext("api", "", "flag", "", false, a)
        val ctx2 = MacCms.resolveCacheContext("api", "", "flag", "", true, a)
        assertFalse(ctx1 == ctx2)
    }

    // ---- 解析 P1-6：嗅探 cookie 域与后端预算 ----

    @Test
    fun cookieDomain_sameOrSubdomainOnly() {
        assertTrue(
            WebViewSniffer.cookieDomainApplies(
                "https://example.com/x", "https://cdn.example.com/a.m3u8",
            ),
        )
        assertFalse(
            WebViewSniffer.cookieDomainApplies(
                "https://example.com/x", "https://other.com/a.m3u8",
            ),
        )
        assertFalse(
            WebViewSniffer.cookieDomainApplies(
                "https://a.example.com/x", "https://example.com/a.m3u8",
            ),
        )
        assertEquals(7_700L, WebViewSniffer.backendTimeoutMs(8_000L))
        assertEquals(500L, WebViewSniffer.backendTimeoutMs(500L))
    }

    // ---- 解析 P1-9/P1-14：tried 键与预加载门 ----

    @Test
    fun triedKeys_contextScoped() {
        val raw = "https://a.test/play/1"
        assertFalse(
            triedRawKey("api1", "line1", 1, raw) ==
                triedRawKey("api2", "line1", 1, raw),
        )
        assertFalse(
            triedRawKey("api1", "line1", 1, raw) ==
                triedRawKey("api1", "line1", 2, raw),
        )
        assertFalse(triedResolvedKey(1, raw) == triedRawKey("api1", "line1", 1, raw))
        assertTrue(shouldPreloadResolve(isDirectFormat = true, cacheHit = false))
        assertTrue(shouldPreloadResolve(isDirectFormat = false, cacheHit = true))
        assertFalse(shouldPreloadResolve(isDirectFormat = false, cacheHit = false))
        assertFalse(
            preloadCacheKey("movie-a", "src1", 2, 0) == preloadCacheKey("movie-a", "src2", 2, 0),
        )
    }

    // ---- 解析 P1-10：StallDetector 门槛与 seek 不单独启用 ----

    @Test
    fun stall_seekJumpAloneDoesNotEnable() {
        val d = StallDetector()
        d.onTick(0L, 0L, paused = false, isLive = false)
        // seek 跳变后冻住 10 秒：从未小步前进过，不触发。
        d.onTick(60_000L, 500L, paused = false, isLive = false)
        var trigger: String? = null
        for (i in 1..20) {
            trigger = d.onTick(60_000L, 500L + i * 500L, paused = false, isLive = false)
                ?: trigger
        }
        assertNull(trigger)
    }

    @Test
    fun stall_twoShortFreezes_noLongerTrigger() {
        assertEquals(4_000L, StallDetector.STALL_COUNT_THRESHOLD_MS)
        assertEquals(3, StallDetector.STALL_COUNT_TRIGGER)
        val d = StallDetector()
        var now = 0L
        // 播起来 0→5000。
        for (pos in 0L..5_000L step 500L) {
            d.onTick(pos, now, paused = false, isLive = false); now += 500L
        }
        // 冻 3 秒恢复，再冻 3 秒：慢但能播，不切。
        var trigger: String? = null
        repeat(7) {
            trigger = d.onTick(5_000L, now, paused = false, isLive = false) ?: trigger
            now += 500L
        }
        for (pos in 5_500L..8_000L step 500L) {
            d.onTick(pos, now, paused = false, isLive = false); now += 500L
        }
        repeat(7) {
            trigger = d.onTick(8_000L, now, paused = false, isLive = false) ?: trigger
            now += 500L
        }
        assertNull(trigger)
    }

    // ---- 解析 P1-11：PageParser 头 ----

    @Test
    fun pageParserHeaders_caseInsensitiveAndCrossSiteStrip() {
        val headers = mapOf(
            "cookie" to "c=1", "authorization" to "Basic x",
            "referer" to "https://a.test/", "user-agent" to "UA",
        )
        assertEquals("https://a.test/", PageParser.headerOf(headers, "Referer"))
        val cross = PageParser.headersForTarget(
            headers, "https://a.test/page", "https://cdn.b.test/v.m3u8",
        )
        assertNull(PageParser.headerOf(cross, "Cookie"))
        assertNull(PageParser.headerOf(cross, "Authorization"))
        assertEquals("https://a.test/", PageParser.headerOf(cross, "Referer"))
        val same = PageParser.headersForTarget(
            headers, "https://a.test/page", "https://cdn.a.test/v.m3u8",
        )
        assertEquals("c=1", PageParser.headerOf(same, "Cookie"))
    }

    // ---- 播放器 P1-1/2/6：看门狗守卫 ----

    @Test
    fun watchdogs_backgroundAndEpLoadingGuards() {
        assertFalse(
            shouldFireBufferWatchdog(
                buffering = true, playerError = null, switching = false,
                userPaused = false, positionAdvanced = false,
                backgroundPaused = true,
            ),
        )
        assertFalse(
            shouldFireBufferWatchdog(
                buffering = true, playerError = null, switching = false,
                userPaused = false, positionAdvanced = false, epLoading = true,
            ),
        )
        assertTrue(
            shouldFireBufferWatchdog(
                buffering = true, playerError = null, switching = false,
                userPaused = false, positionAdvanced = false,
            ),
        )
        assertFalse(
            shouldFireFirstFrameWatchdog(
                firstFrameDone = false, playerError = null, switching = false,
                epLoading = false, isPlaying = true, isBuffering = false,
                backgroundPaused = true,
            ),
        )
        assertFalse(
            shouldFireFirstFrameWatchdog(
                firstFrameDone = false, playerError = null, switching = false,
                epLoading = false, isPlaying = true, isBuffering = false,
                userPaused = true,
            ),
        )
    }

    // ---- 播放器 P1-3/P1-4/P1-5/P1-7 ----

    @Test
    fun abandonSwitch_whenRecovered_manualNever() {
        assertTrue(
            shouldAbandonSwitchWriteback(
                manual = false, playing = true, firstFrameDone = true,
                lastAdvanceAtMs = 9_000L, advanceAtStartMs = 1_000L, nowMs = 10_000L,
            ),
        )
        assertFalse(
            shouldAbandonSwitchWriteback(
                manual = true, playing = true, firstFrameDone = true,
                lastAdvanceAtMs = 9_000L, advanceAtStartMs = 1_000L, nowMs = 10_000L,
            ),
        )
        assertFalse(
            shouldAbandonSwitchWriteback(
                manual = false, playing = true, firstFrameDone = true,
                lastAdvanceAtMs = 1_000L, advanceAtStartMs = 1_000L, nowMs = 10_000L,
            ),
        )
    }

    @Test
    fun modeChange_rebuildOnlyAfterFirst() {
        assertFalse(
            shouldRebuildOnModeChange(
                null, null, DecodeMode.SOFTWARE, EngineMode.EXO,
            ),
        )
        assertTrue(
            shouldRebuildOnModeChange(
                DecodeMode.AUTO, EngineMode.AUTO, DecodeMode.SOFTWARE, EngineMode.AUTO,
            ),
        )
        assertTrue(
            shouldRebuildOnModeChange(
                DecodeMode.AUTO, EngineMode.AUTO, DecodeMode.AUTO, EngineMode.EXO,
            ),
        )
        assertFalse(
            shouldRebuildOnModeChange(
                DecodeMode.AUTO, EngineMode.AUTO, DecodeMode.AUTO, EngineMode.AUTO,
            ),
        )
    }

    @Test
    fun clampLoadStart_liveZero_vodClamped() {
        assertEquals(0L, clampLoadStartMs(isLive = true, startMs = 60_000L, durationMs = 0L))
        assertEquals(90_000L, clampLoadStartMs(false, 120_000L, 90_000L))
        assertEquals(0L, clampLoadStartMs(false, -5L, 90_000L))
        assertEquals(120_000L, clampLoadStartMs(false, 120_000L, 0L))
        assertTrue(toggleShouldPause(playIntent = true))
        assertFalse(toggleShouldPause(playIntent = false))
    }

    @Test
    fun manualLineTargetEp_clamps() {
        assertEquals(3, manualLineTargetEp(curEp = 10, epCount = 3))
        assertEquals(1, manualLineTargetEp(curEp = 0, epCount = 3))
        assertEquals(2, manualLineTargetEp(curEp = 2, epCount = 3))
    }

    // ---- Exo userinfo 按 host ----

    @Test
    fun exoHeaders_userinfoBasicOnlySameHost() {
        val manifest = "https://user:pass@a.test/list.m3u8"
        val headers = mapOf("Cookie" to "c=1", "Referer" to "https://a.test/")
        val same = exoHeadersForHost(headers, manifest, "https://a.test/seg.ts")
        assertTrue(same["Authorization"]?.startsWith("Basic ") == true)
        assertEquals("c=1", same["Cookie"])
        val cross = exoHeadersForHost(headers, manifest, "https://cdn.b.test/seg.ts")
        assertNull(cross["Authorization"])
        assertNull(cross["Cookie"])
        assertEquals("https://a.test/", cross["Referer"])
        // SysEngine 首请求带 Basic。
        val sys = sysEngineHeaders(emptyMap(), "", manifest)
        assertTrue(sys["Authorization"]?.startsWith("Basic ") == true)
    }

    // ---- P2：直播退避清零 ----

    @Test
    fun liveAdvance_needsContinuous() {
        assertFalse(liveAdvanceClearsRetries(500L))
        assertFalse(liveAdvanceClearsRetries(2_999L))
        assertTrue(liveAdvanceClearsRetries(3_000L))
    }
}
