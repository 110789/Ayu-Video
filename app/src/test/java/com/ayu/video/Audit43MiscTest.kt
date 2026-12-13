package com.ayu.video

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.43 审计修复的单测（W5：蜘蛛/JS/EPG/导入/杂项层）。
 * 只覆盖不依赖 Android 运行时与网络的纯函数/状态函数。
 */
class Audit43MiscTest {

    // ---------- P1-37：LiveProbeCache UNKNOWN 短 TTL ----------

    @Test
    fun liveProbeCache_ttlForVerdict_unknownIs10MinOthers24h() {
        assertEquals(10 * 60 * 1000L, LiveProbeCache.ttlForVerdict(ProbeVerdict.UNKNOWN))
        assertEquals(24 * 3600 * 1000L, LiveProbeCache.ttlForVerdict(ProbeVerdict.UNPLAYABLE))
        assertEquals(24 * 3600 * 1000L, LiveProbeCache.ttlForVerdict(ProbeVerdict.PLAYABLE))
        assertEquals(24 * 3600 * 1000L, LiveProbeCache.ttlForVerdict(ProbeVerdict.FLV))
    }

    @Test
    fun liveProbeCache_unknownExpiresAfter10MinButUnplayableSurvives() {
        val dir = Files.createTempDirectory("probe-cache-test").toFile()
        try {
            val now = System.currentTimeMillis()
            val elevenMinAgo = now - 11 * 60 * 1000L
            val unknownUrl = "http://audit43.test/unknown-" + UUID.randomUUID()
            val deadUrl = "http://audit43.test/dead-" + UUID.randomUUID()
            File(dir, "probe_cache_v2.json").writeText(
                "{\"" + unknownUrl + "\": {\"v\": \"UNKNOWN\", \"r\": \"探针超时\", \"t\": " + elevenMinAgo + "}," +
                    "\"" + deadUrl + "\": {\"v\": \"UNPLAYABLE\", \"r\": \"HTTP 404\", \"t\": " + elevenMinAgo + "}}",
            )
            LiveProbeCache.init(dir)
            // UNKNOWN 写了 11 分钟前：已过 10 分钟 TTL，重探。
            assertNull(LiveProbeCache.get(unknownUrl))
            // UNPLAYABLE 写了 11 分钟前：24 小时 TTL 内，仍缓存。
            val kept = LiveProbeCache.get(deadUrl)
            assertTrue(kept != null)
            assertEquals(ProbeVerdict.UNPLAYABLE, kept!!.verdict)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- P1-39：JsSpider 远端脚本缓存文件名 ----------

    @Test
    fun jsSpider_scriptFileNameFor_hashesRemoteSameNameApart() {
        val a = JsSpider.scriptFileNameFor("https://site-a.example.com/player.js")
        val b = JsSpider.scriptFileNameFor("https://site-b.example.com/player.js")
        // 同名不同站：文件名不同（sha256(api) 前缀隔离，不会互相投毒）。
        assertNotEquals(a, b)
        assertTrue(a.endsWith("_player.js"))
        assertTrue(b.endsWith("_player.js"))
        // 同一 api：稳定不变。
        assertEquals(a, JsSpider.scriptFileNameFor("https://site-a.example.com/player.js"))
    }

    @Test
    fun jsSpider_scriptFileNameFor_drpyKeepsPlainName() {
        assertEquals("player.js", JsSpider.scriptFileNameFor("drpy://player.js"))
        assertEquals("mysite.js", JsSpider.scriptFileNameFor("drpy://mysite"))
    }

    @Test
    fun jsSpider_isDownloadedCache_onlyDeletesWhatItDownloaded() {
        val dir = Files.createTempDirectory("js-cache-test").toFile()
        try {
            val f = File(dir, "player.js")
            val downloaded = "var rule = {};".toByteArray(Charsets.UTF_8)
            f.writeBytes(downloaded)
            assertTrue(JsSpider.isDownloadedCache(f, downloaded))
            assertFalse(JsSpider.isDownloadedCache(f, "other script".toByteArray(Charsets.UTF_8)))
            assertFalse(JsSpider.isDownloadedCache(f, null))
            assertFalse(JsSpider.isDownloadedCache(File(dir, "missing.js"), downloaded))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- P1-38：JsEngine 超时计数状态 ----------

    @Test
    fun jsEngine_timeoutCounting_freshKeyIsZeroAndNotDisabled() {
        val key = "audit43-test-" + UUID.randomUUID()
        assertEquals(0, JsEngine.timeoutCountFor(key))
        assertFalse(JsEngine.isSuspectedLoopDisabled(key))
        assertEquals(3, JsEngine.MAX_TIMEOUTS_BEFORE_DISABLE)
        // 清理接口本身不抛异常（计数只增不减，换脚本请换站 key）。
        JsEngine.clearTimeoutCountsForTest()
        assertEquals(0, JsEngine.timeoutCountFor(key))
    }

    // ---------- P2-22：ImportFormat.detectText ----------

    @Test
    fun importFormat_detectText_drpyVariants() {
        assertEquals(ImportKind.DRPY, ImportFormat.detectText("let rule = {\"title\": \"x\"}"))
        assertEquals(ImportKind.DRPY, ImportFormat.detectText("const rule = {\"title\": \"x\"}"))
        assertEquals(ImportKind.DRPY, ImportFormat.detectText("export default {title: 'x'}"))
        assertEquals(ImportKind.DRPY, ImportFormat.detectText("var rule = {\"title\": \"x\"}"))
    }

    @Test
    fun importFormat_detectText_jsonBeatsPythonMarker() {
        // JSON 配置文本里含 "from base.spider" 字符串：以前误判 PYTHON。
        assertEquals(
            ImportKind.JSON,
            ImportFormat.detectText("{\"sites\": [], \"note\": \"from base.spider import Spider\"}"),
        )
        // 真 Python 脚本仍判 PYTHON。
        assertEquals(
            ImportKind.PYTHON,
            ImportFormat.detectText("from base.spider import Spider\nclass MySpider(Spider):\n    pass\n"),
        )
    }

    @Test
    fun importFormat_detectText_jsonBeatsExportDefault() {
        // v1.0.47 P2-14：JSON 配置文本里某站的 name/desc 含 "export default"
        // 字符串：以前误判 DRPY，站点一个都导不进来；现在先认 JSON。
        assertEquals(
            ImportKind.JSON,
            ImportFormat.detectText("{\"sites\": [{\"name\": \"export default 站\", \"api\": \"https://x.example.com/api\"}]}"),
        )
        // 真 drpy3 脚本仍判 DRPY。
        assertEquals(ImportKind.DRPY, ImportFormat.detectText("export default {title: 'x'}"))
    }

    // ---------- P2-22：BoxConfig 匿名 lives 组与空 key 去重 ----------

    @Test
    fun boxConfig_anonymousLivesGroupFallsBackToUngrouped() {
        val cfg = BoxConfigParser.parse(
            "{\"lives\": [{\"group\": \"\", \"channels\": [{\"name\": \"CCTV1\", \"urls\": [\"http://x.example.com/1.m3u8\"]}]}]}",
        )
        assertEquals(1, cfg.lives.size)
        assertEquals("未分组", cfg.lives[0].name)
        assertEquals(1, cfg.lives[0].channels.size)
        assertEquals("CCTV1", cfg.lives[0].channels[0].name)
    }

    @Test
    fun boxConfig_emptyKeySitesDedupByApi() {
        val cfg = BoxConfigParser.parse(
            "{\"sites\": [" +
                "{\"name\": \"同名站\", \"api\": \"http://a.example.com/api\"}," +
                "{\"name\": \"同名站\", \"api\": \"http://b.example.com/api\"}," +
                "{\"name\": \"同名站\", \"api\": \"http://a.example.com/api\"}" +
                "]}",
        )
        // 同名不同 api：两站都保留；同名同 api：去重只剩一站。
        assertEquals(2, cfg.sites.size)
        assertEquals("http://a.example.com/api", cfg.sites[0].api)
        assertEquals("http://b.example.com/api", cfg.sites[1].api)
    }

    // ---------- P2-22：Epg.parseJsonTime 数值范围判定 ----------

    @Test
    fun epg_parseJsonTime_valueRangeNotDigitCount() {
        val day = LocalDate.of(2026, 12, 8)
        // 10 位秒 → ×1000。
        assertEquals(1_700_000_000_000L, Epg.parseJsonTime("1700000000", day))
        // 11 位、< 1e11：仍是秒 → ×1000（以前按位数算会当成毫秒）。
        assertEquals(99_999_999_999_000L, Epg.parseJsonTime("99999999999", day))
        // 12 位、>= 1e11：毫秒，原样。
        assertEquals(100_000_000_000L, Epg.parseJsonTime("100000000000", day))
        // 13 位毫秒，原样。
        assertEquals(1_700_000_000_000L, Epg.parseJsonTime("1700000000000", day))
    }

    @Test
    fun epg_mergeEpgParts_sortedByStartMs() {
        val late = EpgProgramme("cctv1", 3000L, 4000L, "晚节目")
        val early = EpgProgramme("cctv1", 1000L, 2000L, "早节目")
        val merged = EpgCache.mergeEpgParts(
            listOf(
                listOf(EpgChannel("cctv1", listOf("CCTV1"))) to listOf(late),
                listOf(EpgChannel("cctv1", listOf("CCTV1"))) to listOf(early),
            ),
        )
        assertEquals(listOf(early, late), merged.second)
    }

    // ---------- P1-42 / P2-22：GuardImport ----------

    @Test
    fun guardImport_isValidGuardSo() {
        assertTrue(isValidGuardSo("arm64-v8a", "libfoo.so"))
        assertTrue(isValidGuardSo("armeabi-v7a", "libfoo.so"))
        assertFalse(isValidGuardSo("", "libfoo.so"))
        assertFalse(isValidGuardSo("arm64 v8a", "libfoo.so"))
        assertFalse(isValidGuardSo("arm64-v8a", "../libfoo.so"))
        assertFalse(isValidGuardSo("arm64-v8a", "a/../libfoo.so"))
        assertFalse(isValidGuardSo("../x", "libfoo.so"))
        assertFalse(isValidGuardSo("arm64-v8a", ""))
    }

    @Test
    fun guardImport_validateGuardPackage_emptyZipReportsEmptyJar() {
        val json = "{\"class\": \"com.example.Decryptor\"}".toByteArray(Charsets.UTF_8)
        // 空 zip：只有 EOCD 记录（PK\x05\x06 + 18 字节）。
        val emptyZip = ByteArray(22) { 0 }.also {
            it[0] = 0x50.toByte()
            it[1] = 0x4B.toByte()
            it[2] = 0x05.toByte()
            it[3] = 0x06.toByte()
        }
        val result = validateGuardPackage(json, emptyZip)
        assertTrue(result is GuardValidation.Fail)
        assertEquals("decryptor.jar 是空 jar（没有文件）", (result as GuardValidation.Fail).reason)
    }

    // ---------- P2-22：PlaybackSpeedMeter 实际采样跨度 ----------

    @Test
    fun playbackSpeedMeter_bytesPerSecond_usesActualSpan() {
        PlaybackSpeedMeter.reset()
        assertEquals(0, PlaybackSpeedMeter.bytesPerSecond())
        PlaybackSpeedMeter.addBytes(4096)
        // 单笔刚采样：跨度 < 100ms，按满窗口算（旧行为 2048 B/s）。
        assertEquals(2048, PlaybackSpeedMeter.bytesPerSecond())
        // 500ms 后再算：4096 字节 / 0.5 秒 ≈ 8192 B/s（不再固定除 2000ms）。
        val bps = PlaybackSpeedMeter.bytesPerSecond(nowMs = System.currentTimeMillis() + 500)
        assertTrue("expected ~8192 B/s, got $bps", bps in 8000..8400)
        PlaybackSpeedMeter.reset()
        assertEquals(0, PlaybackSpeedMeter.bytesPerSecond())
    }

    // ---------- P1-43：WebViewSniffer 候选评分 ----------

    @Test
    fun webViewSniffer_pickBestCandidate_prefersNonAdHls() {
        val adHls = PageParser.MediaSource("https://cdn.example.com/trailer-preview.m3u8", "hls", "WebView嗅探")
        val cleanMp4 = PageParser.MediaSource("https://cdn.example.com/movie.mp4", "mp4", "WebView嗅探")
        // 预告 hls（50 + 50 - 70 = 30）输给干净 mp4（50）。
        assertEquals(cleanMp4.url, WebViewSniffer.pickBestCandidate(listOf(adHls, cleanMp4)))
        val cleanHls = PageParser.MediaSource("https://cdn.example.com/movie.m3u8", "hls", "WebView嗅探")
        // 干净 hls（100）赢过干净 mp4（50）。
        assertEquals(cleanHls.url, WebViewSniffer.pickBestCandidate(listOf(cleanMp4, cleanHls)))
        // 同分取先嗅到的。
        val mp4a = PageParser.MediaSource("https://cdn.example.com/a.mp4", "mp4", "WebView嗅探")
        val mp4b = PageParser.MediaSource("https://cdn.example.com/b.mp4", "mp4", "WebView嗅探")
        assertEquals(mp4a.url, WebViewSniffer.pickBestCandidate(listOf(mp4a, mp4b)))
        assertNull(WebViewSniffer.pickBestCandidate(emptyList()))
    }

    // ---------- P2-22：JsHost.evalArithmetic 溢出 ----------

    @Test
    fun jsHost_evalArithmetic_overflowReturnsNull() {
        assertEquals(14L, evalArithmetic("2+3*4", 1))
        assertEquals(2L, evalArithmetic("(fypage-1)", 3))
        assertNull(evalArithmetic("9223372036854775807+1", 1))
        assertNull(evalArithmetic("9223372036854775807*2", 1))
        assertNull(evalArithmetic("3037000500*3037000500", 1))
        assertNull(evalArithmetic("(-9223372036854775807-1)/-1", 1))
    }

    // ---------- P2-22：LivePlaylist #EXTVLCOPT 请求头隔离 ----------

    @Test
    fun livePlaylist_headersDoNotLeakAcrossExtinf() {
        val text = "#EXTM3U\n" +
            "#EXTINF:-1,频道A\n" +
            "#EXTVLCOPT:http-user-agent=UA-A\n" +
            "#EXTINF:-1,频道B\n" +
            "http://b.example.com/2\n"
        // 两个 #EXTINF 之间没有地址行：A 没有地址落不了库，B 的头必须是空的
        // （A 的 UA-A 不能泄漏到 B）。
        val channels = LivePlaylist.parse(text, "默认")
        assertEquals(1, channels.size)
        assertEquals("频道B", channels[0].name)
        assertTrue(channels[0].headers.isEmpty())
    }

    @Test
    fun livePlaylist_headersClearedWhenTxtRowRefused() {
        val text = "#EXTVLCOPT:http-user-agent=UA-X\n" +
            "广告,http://bad.example.com/x\n" +
            "正常频道,http://good.example.com/1\n"
        // “广告”行被 addChannel 拒绝（垃圾名），它的头不能留给下一行。
        val channels = LivePlaylist.parse(text, "默认")
        assertEquals(1, channels.size)
        assertEquals("正常频道", channels[0].name)
        assertTrue(channels[0].headers.isEmpty())
    }

    @Test
    fun livePlaylist_headersKeptForOwnChannel() {
        val text = "#EXTM3U\n" +
            "#EXTINF:-1,频道A\n" +
            "#EXTVLCOPT:http-user-agent=UA-A\n" +
            "http://a.example.com/1\n"
        val channels = LivePlaylist.parse(text, "默认")
        assertEquals(1, channels.size)
        assertEquals("UA-A", channels[0].headers["User-Agent"])
    }
}
