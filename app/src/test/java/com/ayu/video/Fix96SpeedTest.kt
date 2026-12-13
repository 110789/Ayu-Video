package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.96 网速修复量化：探测单请求、嗅探并发/等待上限、静态总时限。 */
class Fix96SpeedTest {

    @Test
    fun extensionlessProbeIsSingleRequestAndAliveOnHls() {
        var calls = 0
        val probe = MacCms.probeMediaKindWith(
            "https://a.example/play?id=1", emptyMap(), "https://r.example/",
        ) { _, _, timeoutMs ->
            calls++
            assertEquals(3_000, timeoutMs)
            MacCms.VerifyFetchResp(200, "application/vnd.apple.mpegurl", "#EXTM3U\n#EXTINF:1,\nx.ts".toByteArray())
        }
        assertEquals(1, calls)
        assertEquals(MacCms.MediaKind.HLS, probe.kind)
        assertEquals(200, probe.code)
    }

    @Test
    fun extensionlessProbe403Unknown404DeadHtmlNotMedia() {
        val p403 = MacCms.probeMediaKindWith("https://a.example/play?id=1", emptyMap(), "") { _, _, _ ->
            MacCms.VerifyFetchResp(403, "text/html", ByteArray(0))
        }
        assertEquals(MacCms.MediaKind.UNKNOWN, p403.kind)
        assertTrue(p403.reason.contains("HTTP 403"))

        val p404 = MacCms.probeMediaKindWith("https://a.example/play?id=1", emptyMap(), "") { _, _, _ ->
            MacCms.VerifyFetchResp(404, "text/html", ByteArray(0))
        }
        assertEquals(404, p404.code)

        val pHtml = MacCms.probeMediaKindWith("https://a.example/play?id=1", emptyMap(), "") { _, _, _ ->
            MacCms.VerifyFetchResp(200, "text/html", "<html>player</html>".toByteArray())
        }
        assertEquals(MacCms.MediaKind.NOT_MEDIA, pHtml.kind)
    }

    @Test
    fun sniffConcurrencyAndBadMediaWaitBounded() {
        assertEquals(1, WebViewSniffer.SNIFF_CONCURRENCY)
        assertTrue(WebViewSniffer.BAD_MEDIA_WAIT_MS <= 2_000L)
        assertEquals(8, MacCms.RACE_CONCURRENCY)
    }

    @Test
    fun staticParseRemainingNeverNegative() {
        assertEquals(0L, PageParser.remainingMs(1_000L, 2_000L))
        assertEquals(5_000L, PageParser.remainingMs(6_000L, 1_000L))
    }
}
