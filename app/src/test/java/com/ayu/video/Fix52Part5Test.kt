package com.ayu.video

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.52 part5（网络·备份·系统）修复测试：只覆盖本片区改的项。
 * T-05 用 JVM 单测直接验证 URL.getHost() 行为。
 */
class Fix52Part5Test {

    private fun tmpDir(): File =
        File(System.getProperty("java.io.tmpdir"), "fix52p5-${System.nanoTime()}").apply { mkdirs() }

    // ---------- T-05：URL.getHost() 对 IPv6 回环是否带括号 ----------

    @Test
    fun t05_urlGetHost_keepsBracketsForIpv6Loopback() {
        assertEquals("[::1]", java.net.URL("http://[::1]/").host)
        assertEquals("[::1]", java.net.URL("http://[::1]:8080/x.m3u8").host)
    }

    // ---------- P2-03：DoH 响应限长读 + Answer 上限 ----------

    @Test
    fun dohBody_cappedAt64k() {
        val ok = "a".repeat(100).toResponseBody("application/dns-json".toMediaType())
        assertEquals(100, AppDns.readCappedDohBody(ok)?.length)
        val exact = "a".repeat(AppDns.DOH_MAX_BODY_BYTES).toResponseBody("application/dns-json".toMediaType())
        assertEquals(AppDns.DOH_MAX_BODY_BYTES, AppDns.readCappedDohBody(exact)?.length)
        val over = "a".repeat(AppDns.DOH_MAX_BODY_BYTES + 1).toResponseBody("application/dns-json".toMediaType())
        assertNull(AppDns.readCappedDohBody(over))
    }

    @Test
    fun parseDnsJson_answerArrayCappedAt64() {
        val sb = StringBuilder("{\"Answer\":[")
        for (i in 0 until 100) {
            if (i > 0) sb.append(',')
            sb.append("{\"name\":\"x.example\",\"type\":1,\"TTL\":60,\"data\":\"1.2.3.4\"}")
        }
        sb.append("]}")
        assertEquals(AppDns.MAX_DNS_ANSWERS, AppDns.parseDnsJson(sb.toString()).size)
    }

    // ---------- P2-22：DoH 回退总预算 ----------

    @Test
    fun lookupViaDoh_totalBudgetStopsFurtherAttempts() {
        // 首个上游挂 6.5 秒（超 6 秒总预算）才回 500：预算内只应尝试
        // 这一次，之后不再问 AAAA/备选上游。注意 OkHttp 的 call 超时
        // 中断不了应用层拦截器的 sleep，所以这里用“睡满后回 500”模拟
        // 慢上游，而不是指望超时中断 sleep。
        val calls = AtomicInteger(0)
        val slowClient = OkHttpClient.Builder()
            .addInterceptor {
                calls.incrementAndGet()
                Thread.sleep(6_500)
                Response.Builder().request(it.request()).protocol(Protocol.HTTP_1_1)
                    .code(500).message("slow").body("".toResponseBody(null)).build()
            }
            .build()
        val start = System.currentTimeMillis()
        val out = AppDns.lookupViaDoh("example.com", slowClient)
        val elapsed = System.currentTimeMillis() - start
        assertTrue(out.isEmpty())
        assertEquals(1, calls.get())
        assertTrue("elapsed=$elapsed", elapsed < 12_000)
    }

    // ---------- P2-23：Request 构造在 try 内，非法 hostname 不中断整轮 ----------

    @Test
    fun lookupViaDoh_illegalHostnameReturnsEmptyWithoutThrowing() {
        assertTrue(AppDns.lookupViaDoh("bad host name").isEmpty())
    }

    // ---------- P2-04 / P2-05：CrashLog 脱敏 ----------

    @Test
    fun sanitizeUrl_ipv6SingleBrackets() {
        assertEquals(
            "https://[::1]:8080/x.m3u8",
            CrashLog.sanitizeUrlForLog("https://[::1]:8080/x.m3u8?token=abc"),
        )
    }

    @Test
    fun sanitizeUrl_fragmentDroppedAndKeysExpanded() {
        assertEquals(
            "https://example.com/a?foo=bar",
            CrashLog.sanitizeUrlForLog("https://example.com/a?foo=bar#access_token=secret"),
        )
        assertEquals(
            "https://example.com/a?foo=bar",
            CrashLog.sanitizeUrlForLog("https://example.com/a?sig=1&password=2&api-key=3&sessionid=4&foo=bar"),
        )
        // 编码键 access%5Ftoken 解码后再比对，同样去掉。
        assertEquals(
            "https://example.com/a?foo=bar",
            CrashLog.sanitizeUrlForLog("https://example.com/a?access%5Ftoken=1&foo=bar"),
        )
    }

    @Test
    fun sanitizeUrl_unparseableDropsQueryButKeepsBareString() {
        assertEquals("://bad", CrashLog.sanitizeUrlForLog("://bad?token=secret"))
        assertEquals("not a url", CrashLog.sanitizeUrlForLog("not a url"))
    }

    // ---------- P2-06 / P2-07：崩溃报告上限与版本信息 ----------

    @Test
    fun writeCrashReport_capsTotalAndCarriesVersion() {
        val dir = tmpDir()
        val e = RuntimeException("x".repeat(100_000))
        e.stackTrace = Array(5000) { StackTraceElement("com.ayu.video.Foo", "bar$it", "Foo.kt", it) }
        CrashLog.writeCrashReport(dir, "main", e, null)
        val text = CrashLog.readLastCrash(dir)!!
        assertTrue(text.contains("版本："))
        assertTrue(text.contains("系统："))
        assertTrue(text.length <= CrashLog.MAX_REPORT_CHARS + 32)
    }

    // ---------- P2-08 / P2-10：备份版本门与去重 ----------

    @Test
    fun backup_versionGateRejectsV2() {
        val v2 = """{"version":2,"app":"com.ayu.video","sources":[],"parses":[],"favs":[],"history":{}}"""
        assertEquals(2, Backup.versionOf(v2))
        assertNull(Backup.parse(v2))
        val noVersion = """{"app":"com.ayu.video","sources":[],"parses":[],"favs":[],"history":{}}"""
        assertEquals(1, Backup.versionOf(noVersion))
        assertTrue(Backup.parse(noVersion) != null)
    }

    @Test
    fun backup_parseDedupsSourcesAndParses() {
        val text = """{"version":1,"app":"com.ayu.video",
            "sources":[{"api":"https://a.example/api","name":"first"},{"api":"https://a.example/api","name":"dup"},{"api":"https://b.example/api","name":"third"}],
            "parses":[{"url":"https://p1.example/"},{"url":"https://p1.example/"},{"url":"https://p2.example/"}],
            "favs":[],"history":{}}"""
        val parsed = Backup.parse(text)!!
        val sources = org.json.JSONArray(parsed.sourcesJson)
        assertEquals(2, sources.length())
        assertEquals("first", sources.getJSONObject(0).getString("name"))
        assertEquals(2, org.json.JSONArray(parsed.parsesJson).length())
    }

    // ---------- P2-11：类型化分类，kind 盖过文案 ----------

    @Test
    fun typedKindBeatsTextFallback() {
        // “连接超时”按旧子串规则是 NO_ADDRESS；typed kind 是 PLAYER_ERROR 时以 kind 为准。
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.classifyPlayFailure(
                DiagLog.PlayFailure(DiagLog.PlayFailureKind.PLAYER_ERROR, "连接超时（45 秒无画面）"),
            ),
        )
        // fromText 回退保持旧规则，一个字没动。
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.PlayFailure.fromText("连接超时（45 秒无画面）").kind,
        )
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.PlayFailure.fromText("系统播放器失败 what=1 extra=-1004").kind,
        )
        assertEquals(
            DiagLog.PlayFailureKind.UNKNOWN,
            DiagLog.classifyPlayFailure(
                DiagLog.PlayFailure(DiagLog.PlayFailureKind.UNKNOWN, "换源异常：boom"),
            ),
        )
    }

    @Test
    fun aggregateKind_priorityPlayerErrorFirst() {
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.aggregateKind(
                listOf(
                    DiagLog.PlayFailure(DiagLog.PlayFailureKind.NO_ADDRESS, "a"),
                    DiagLog.PlayFailure(DiagLog.PlayFailureKind.PLAYER_ERROR, "b"),
                ),
            ),
        )
        assertEquals(
            DiagLog.PlayFailureKind.DEAD_ADDRESS,
            DiagLog.aggregateKind(
                listOf(
                    DiagLog.PlayFailure(DiagLog.PlayFailureKind.NO_ADDRESS, "a"),
                    DiagLog.PlayFailure(DiagLog.PlayFailureKind.DEAD_ADDRESS, "b"),
                ),
            ),
        )
    }

    // ---------- P2-12：画面比例归一化在数据层 ----------

    @Test
    fun normalizeAspect_movedToAppSettings() {
        assertEquals("铺满屏幕", AppSettings.normalizeAspect("裁剪铺满"))
        assertEquals("原始尺寸", AppSettings.normalizeAspect("9:16"))
        assertEquals("原始尺寸", AppSettings.normalizeAspect("xxx"))
        assertEquals("16:9", AppSettings.normalizeAspect("16:9"))
        // PlayerScreen 的同名函数仍是委托，行为一致。
        assertEquals("铺满屏幕", normalizeAspect("裁剪铺满"))
    }

    // ---------- P2-14 / P2-19：字幕解码 ----------

    @Test
    fun decodeSubtitleBytes_utf16Bom() {
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hello 你好".toByteArray(Charsets.UTF_16LE)
        assertEquals("Hello 你好", decodeSubtitleBytes(le))
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "Hello 你好".toByteArray(Charsets.UTF_16BE)
        assertEquals("Hello 你好", decodeSubtitleBytes(be))
    }

    @Test
    fun decodeSubtitleBytes_utf16NoBomByNulHeuristic() {
        val text = "Hello subtitle test"
        assertEquals(text, decodeSubtitleBytes(text.toByteArray(Charsets.UTF_16LE)))
    }

    @Test
    fun decodeSubtitleBytes_gbkMisreadAsUtf8FallsBack() {
        // 字节 E3 90 80 按 UTF-8 是罕见区汉字 U+3400，按 GBK 是常用字
        // U+9297：可疑时比合理性分，GBK 胜出，不再静默出罕见字。
        val bytes = byteArrayOf(0xE3.toByte(), 0x90.toByte(), 0x80.toByte())
        val got = decodeSubtitleBytes(bytes)
        assertEquals(String(bytes, Charset.forName("GBK")), got)
        assertTrue(got != "\u3400")
    }

    // ---------- P2-15 / P2-16 / P2-17：字幕解析边角 ----------

    @Test
    fun parseSubtitle_fallbackTriesAss() {
        val ass = """
            [Script Info]
            Title: t

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,ASS fallback
        """.trimIndent()
        val cues = parseSubtitle(ass, "noext")
        assertEquals(1, cues.size)
        assertEquals("ASS fallback", cues[0].text)
    }

    @Test
    fun parseVtt_cueIdStartingWithNoteKept() {
        val text = """
            WEBVTT

            NOTE-1
            00:00:01.000 --> 00:00:04.000
            Hello

            NOTE 这是注释块，跳过

            00:00:05.000 --> 00:00:06.000
            Second
        """.trimIndent()
        val cues = parseVtt(text)
        assertEquals(2, cues.size)
        assertEquals("Hello", cues[0].text)
    }

    @Test
    fun parseAss_textColumnFirst() {
        val text = """
            [Events]
            Format: Text, Start, End, Style
            Dialogue: Hello world,0:00:01.00,0:00:04.00,Default
        """.trimIndent()
        val cues = parseAss(text)
        assertEquals(1, cues.size)
        assertEquals(SubtitleCue(1000, 4000, "Hello world"), cues[0])
    }

    // ---------- P2-18：限长文案按 maxBytes 拼 ----------

    @Test
    fun readSubtitleBytes_messageUsesMaxBytes() {
        try {
            readSubtitleBytes(ByteArrayInputStream(ByteArray(1001)), 1000)
            assertTrue("应抛超限", false)
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("1KB"))
        }
        try {
            readSubtitleBytes(ByteArrayInputStream(ByteArray(2_000_001)), 2_000_000)
            assertTrue("应抛超限", false)
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("2MB"))
        }
    }
}
