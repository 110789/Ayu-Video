package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.nio.charset.Charset
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.47 infra 片区审计修复测试（Audit47InfraTest）。
 * 覆盖：P0-1 跨站剥离请求头、P0-2 KEY/MAP 改写、P1-1 守卫 client、
 * P1-2 截断 fail-open、P1-7 主列表不 forward、P1-4 点击只点第一个、
 * P1-5 UTF-8/GBK 解码、P2-2/P2-16 AppDns、P2-3 -1 守卫、P2-4 请求头
 * 上限与 absolute-form、P2-5/P2-20 LocalProxy 流式与 gzip、P2-7 设备名
 * 解实体、P2-8 cookie 上限与父域、P2-12 崩溃报告脱敏与截断、P2-14
 * originOf IPv6、P2-15 字幕解析边角、P2-21 净化缓存键含请求头。
 * 全部本地模拟接口，不碰真实站点；P2-13（DiagLog 分类）本版未修，无测试。
 */
class Audit47InfraTest {
    private lateinit var server: HttpServer
    private var port: Int = 0

    private fun respond(ex: HttpExchange, code: Int, body: ByteArray, contentType: String = "text/plain") {
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    private fun gzip(data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(data) }
        return out.toByteArray()
    }

    @Before
    fun setUp() {
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
        AppDns.putCache("other.test", listOf(InetAddress.getByName("127.0.0.1")))
        M3u8Purify.purifyCacheClear()
        WebViewSniffer.clearCookies()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.createContext("/r1") { ex ->
            ex.responseHeaders.set("Location", "http://other.test:$port/r2")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/r2") { ex ->
            val cookie = ex.requestHeaders.getFirst("Cookie") ?: ""
            val referer = ex.requestHeaders.getFirst("Referer") ?: ""
            respond(ex, 200, "cookie=$cookie;referer=$referer".toByteArray())
        }
        server.createContext("/s1") { ex ->
            ex.responseHeaders.set("Location", "/s2")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/s2") { ex ->
            val cookie = ex.requestHeaders.getFirst("Cookie") ?: ""
            respond(ex, 200, "cookie=$cookie".toByteArray())
        }
        server.createContext("/file.mp4") { ex ->
            respond(ex, 200, "MP4DATA".toByteArray(), "video/mp4")
        }
        server.createContext("/gz.mp4") { ex ->
            // 无视 Accept-Encoding 回 gzip（P2-20 的验证场景）。
            val gz = gzip("PLAINDATA".toByteArray())
            ex.responseHeaders.set("Content-Encoding", "gzip")
            ex.responseHeaders.set("Content-Type", "video/mp4")
            ex.sendResponseHeaders(200, gz.size.toLong())
            ex.responseBody.use { it.write(gz) }
        }
        server.createContext("/gz.m3u8") { ex ->
            val gz = gzip("#EXTM3U\n#EXTINF:10.0,\nseg1.ts\n".toByteArray(Charsets.UTF_8))
            ex.responseHeaders.set("Content-Encoding", "gzip")
            ex.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
            ex.sendResponseHeaders(200, gz.size.toLong())
            ex.responseBody.use { it.write(gz) }
        }
        server.createContext("/master.m3u8") { ex ->
            respond(
                ex, 200,
                "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000\nlow.m3u8\n#EXT-X-STREAM-INF:BANDWIDTH=5000\nhigh.m3u8\n"
                    .toByteArray(Charsets.UTF_8),
                "application/vnd.apple.mpegurl",
            )
        }
        server.createContext("/low.m3u8") { ex ->
            respond(
                ex, 200,
                "#EXTM3U\n#EXTINF:10.0,\nseg1.ts\n#EXTINF:10.0,\nseg2.ts\n"
                    .toByteArray(Charsets.UTF_8),
                "application/vnd.apple.mpegurl",
            )
        }
        server.createContext("/high.m3u8") { ex ->
            respond(
                ex, 200,
                "#EXTM3U\n#EXTINF:10.0,\nseg1.ts\n#EXTINF:10.0,\nseg2.ts\n"
                    .toByteArray(Charsets.UTF_8),
                "application/vnd.apple.mpegurl",
            )
        }
        server.createContext("/big.m3u8") { ex ->
            val sb = StringBuilder("#EXTM3U\n")
            var i = 0
            while (sb.length < 300 * 1024) {
                sb.append("#EXTINF:10.0,\nseg$i.ts\n")
                i++
            }
            respond(ex, 200, sb.toString().toByteArray(Charsets.UTF_8), "application/vnd.apple.mpegurl")
        }
        server.executor = null
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        AppDns.clearCache()
        M3u8Purify.purifyCacheClear()
        WebViewSniffer.clearCookies()
        try { M3u8Purify.stop() } catch (_: Exception) {}
    }

    // ---------- P0-1：跨站剥离请求头 ----------

    @Test
    fun buildRedirectHeaders_sameSiteKeepsSensitive() {
        val h = mapOf("Cookie" to "k=v", "Referer" to "https://a.test/", "Authorization" to "Bearer x", "User-Agent" to "UA")
        assertEquals(h, AppHttp.buildRedirectHeaders("https://a.test/x", "https://a.test/y", h))
        // 显式默认端口与隐式默认端口算同站。
        assertEquals(h, AppHttp.buildRedirectHeaders("https://a.test:443/x", "https://a.test/y", h))
    }

    @Test
    fun buildRedirectHeaders_crossSiteStripsSensitiveKeepsHarmless() {
        val h = mapOf("Cookie" to "k=v", "Referer" to "https://a.test/", "Authorization" to "Bearer x", "User-Agent" to "UA", "Range" to "bytes=0-9")
        val out = AppHttp.buildRedirectHeaders("https://a.test/x", "https://b.test/y", h)
        assertEquals(mapOf("User-Agent" to "UA", "Range" to "bytes=0-9"), out)
        // 端口不同、scheme 不同都算跨站；头名大小写不敏感。
        val out2 = AppHttp.buildRedirectHeaders("https://a.test/x", "https://a.test:8443/y", mapOf("cookie" to "k=v", "User-Agent" to "UA"))
        assertEquals(mapOf("User-Agent" to "UA"), out2)
        val out3 = AppHttp.buildRedirectHeaders("https://a.test/x", "http://a.test/y", mapOf("REFERER" to "https://a.test/", "User-Agent" to "UA"))
        assertEquals(mapOf("User-Agent" to "UA"), out3)
        // 地址解不出按跨站处理。
        val out4 = AppHttp.buildRedirectHeaders("not a url", "https://b.test/y", h)
        assertFalse(out4.containsKey("Cookie"))
    }

    @Test
    fun appHttpGet_crossSiteRedirectStripsCookieAndReferer() {
        val r = AppHttp.get(
            "http://public.test:$port/r1",
            mapOf("Cookie" to "k=v", "Referer" to "https://public.test/", "User-Agent" to "UA"),
        )
        assertEquals(200, r.code)
        assertEquals("cookie=;referer=", r.text())
    }

    @Test
    fun appHttpGet_sameSiteRedirectKeepsCookie() {
        val r = AppHttp.get(
            "http://public.test:$port/s1",
            mapOf("Cookie" to "k=v", "User-Agent" to "UA"),
        )
        assertEquals(200, r.code)
        assertEquals("cookie=k=v", r.text())
    }

    // ---------- P1-1：守卫 client ----------

    @Test
    fun isLocalServiceUrl_onlyPurifyShape() {
        assertTrue(AppHttp.isLocalServiceUrl("http://127.0.0.1:1234/m3u8/0123456789abcdef"))
        assertTrue(AppHttp.isLocalServiceUrl("http://localhost:1234/m3u8/0123456789abcdef"))
        assertFalse(AppHttp.isLocalServiceUrl("http://127.0.0.1:1234/s/0123456789abcdef"))
        assertFalse(AppHttp.isLocalServiceUrl("http://127.0.0.1:1234/m3u8/short"))
        assertFalse(AppHttp.isLocalServiceUrl("http://127.0.0.1:1234/"))
        assertFalse(AppHttp.isLocalServiceUrl("https://example.com/m3u8/0123456789abcdef"))
        assertFalse(AppHttp.isLocalServiceUrl("not a url"))
    }

    // ---------- P0-2：KEY / MAP 改写 ----------

    @Test
    fun rewritePlaylist_relativeKeyAndMapGoThroughProxy() {
        val base = "http://127.0.0.1:9999/s/0123456789abcdef"
        val text = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key.key\"\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:10.0,\nseg1.ts\n"
        val out = LocalProxy.rewritePlaylist(text, "http://public.test:$port/list.m3u8", base)
        assertTrue(out.contains("URI=\"$base?u=http%3A%2F%2Fpublic.test%3A$port%2Fkey.key\""))
        assertTrue(out.contains("URI=\"$base?u=http%3A%2F%2Fpublic.test%3A$port%2Finit.mp4\""))
        assertTrue(out.contains("$base?u=http%3A%2F%2Fpublic.test%3A$port%2Fseg1.ts"))
    }

    @Test
    fun rewritePlaylist_absoluteKeyKeepsAddressButProxies() {
        val base = "http://127.0.0.1:9999/s/0123456789abcdef"
        val text = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"https://cdn.example.com/key.key\"\n#EXTINF:10.0,\nseg1.ts\n"
        val out = LocalProxy.rewritePlaylist(text, "http://public.test:$port/list.m3u8", base)
        assertTrue(out.contains("URI=\"$base?u=https%3A%2F%2Fcdn.example.com%2Fkey.key\""))
        // 无 URI 的 KEY 行与普通注释行原样保留。
        val text2 = "#EXTM3U\n#EXT-X-KEY:METHOD=NONE\n#EXT-X-VERSION:3\n#EXTINF:10.0,\nseg1.ts\n"
        val out2 = LocalProxy.rewritePlaylist(text2, "http://public.test:$port/list.m3u8", base)
        assertTrue(out2.contains("#EXT-X-KEY:METHOD=NONE"))
        assertTrue(out2.contains("#EXT-X-VERSION:3"))
    }

    // ---------- P2-4：absolute-form 与请求头上限 ----------

    @Test
    fun proxyServesAbsoluteFormRequestLine() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/file.mp4", emptyMap())
        val id = proxyUrl.substringAfterLast("/s/")
        val sock = Socket("127.0.0.1", LocalProxy.ensureRunning())
        sock.soTimeout = 5000
        try {
            val req = "GET http://127.0.0.1:${LocalProxy.ensureRunning()}/s/$id HTTP/1.1\r\n" +
                "Host: 127.0.0.1\r\nConnection: close\r\n\r\n"
            sock.getOutputStream().write(req.toByteArray(Charsets.US_ASCII))
            sock.getOutputStream().flush()
            val body = sock.getInputStream().readBytes().toString(Charsets.UTF_8)
            assertTrue(body.startsWith("HTTP/1.1 200"))
            assertTrue(body.contains("MP4DATA"))
        } finally {
            sock.close()
        }
    }

    @Test
    fun proxyClosesConnectionOnOversizedHeaders() {
        LocalProxy.urlFor("http://public.test:$port/file.mp4", emptyMap())
        val sock = Socket("127.0.0.1", LocalProxy.ensureRunning())
        sock.soTimeout = 5000
        try {
            val sb = StringBuilder("GET /s/0123456789abcdef HTTP/1.1\r\n")
            repeat(40) { sb.append("X-Test-$it: v\r\n") }
            sb.append("\r\n")
            sock.getOutputStream().write(sb.toString().toByteArray(Charsets.US_ASCII))
            sock.getOutputStream().flush()
            // 超 32 行直接关连接：读到 EOF（-1），而不是 200 响应。
            assertEquals(-1, sock.getInputStream().read())
        } finally {
            sock.close()
        }
    }

    // ---------- P2-20：gzip 直传解压 ----------

    @Test
    fun proxyDecompressesGzipMp4() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/gz.mp4", emptyMap())
        val conn = URL(proxyUrl).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.connect()
        assertEquals(200, conn.responseCode)
        assertEquals("PLAINDATA", conn.inputStream.readBytes().toString(Charsets.UTF_8))
        conn.disconnect()
    }

    @Test
    fun proxyDecompressesGzipPlaylistThenRewrites() {
        val proxyUrl = LocalProxy.urlFor("http://public.test:$port/gz.m3u8", emptyMap())
        val conn = URL(proxyUrl).openConnection() as java.net.HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        conn.connect()
        assertEquals(200, conn.responseCode)
        val body = conn.inputStream.readBytes().toString(Charsets.UTF_8)
        assertTrue(body.contains("#EXTM3U"))
        assertTrue(body.contains("?u="))
        assertTrue(body.lines().none { it.trim() == "seg1.ts" })
        conn.disconnect()
    }

    // ---------- P1-2 / P1-7：净化 fail-open 与主列表 ----------

    @Test
    fun purifyForPlay_cleanVariantReturnsMasterNotFirstVariant() = runBlocking {
        val master = "http://public.test:$port/master.m3u8"
        assertEquals(master, M3u8Purify.purifyForPlay(master, emptyMap()))
    }

    @Test
    fun purifyForPlay_truncatedPlaylistFailsOpenToOriginal() = runBlocking {
        val big = "http://public.test:$port/big.m3u8"
        assertEquals(big, M3u8Purify.purifyForPlay(big, emptyMap()))
    }

    // ---------- P2-3：-1 守卫 ----------

    @Test
    fun removeMinorityUrl_shortHostDoesNotThrow() {
        val content = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"/key.key\"\n" +
            "#EXTINF:10.0,\n/cdn1/seg1.ts\n#EXTINF:10.0,\n/cdn1/seg2.ts\n" +
            "#EXTINF:10.0,\n/cdn2/seg3.ts\n"
        val out = M3u8Purify.removeMinorityUrl("http://a/", content)
        assertTrue(out != null)
        assertTrue(out!!.contains("URI=\"/key.key\""))
        assertTrue(out.contains("/cdn1/seg1.ts"))
        assertFalse(out.contains("/cdn2/seg3.ts"))
    }

    @Test
    fun removeMinorityUrl_normalHostAbsolutizesKey() {
        val content = "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"/key.key\"\n" +
            "#EXTINF:10.0,\n/cdn1/seg1.ts\n#EXTINF:10.0,\n/cdn1/seg2.ts\n" +
            "#EXTINF:10.0,\n/cdn2/seg3.ts\n"
        val out = M3u8Purify.removeMinorityUrl("http://cdn.example.com/v/", content)
        assertTrue(out != null)
        assertTrue(out!!.contains("URI=\"http://cdn.example.com/key.key\""))
    }

    // ---------- P2-1 / P2-21：token 与缓存键 ----------

    @Test
    fun tokenOf_extractsPurifyTokenOnly() {
        assertEquals("0123456789abcdef", M3u8Purify.tokenOf("http://127.0.0.1:1234/m3u8/0123456789abcdef"))
        assertNull(M3u8Purify.tokenOf("http://127.0.0.1:1234/s/0123456789abcdef"))
        assertNull(M3u8Purify.tokenOf("https://example.com/m3u8/0123456789abcdef"))
        assertNull(M3u8Purify.tokenOf("not a url"))
    }

    @Test
    fun purifyCacheKey_includesHeaders() {
        val url = "http://public.test:$port/low.m3u8"
        M3u8Purify.purifyCachePut(url, "R1", mapOf("Referer" to "https://a.test/"))
        assertEquals("R1", M3u8Purify.purifyCacheGet(url, mapOf("Referer" to "https://a.test/")))
        assertNull(M3u8Purify.purifyCacheGet(url, mapOf("Referer" to "https://b.test/")))
        assertNull(M3u8Purify.purifyCacheGet(url))
        // 头顺序不同命中同一条。
        M3u8Purify.purifyCachePut(url, "R2", mapOf("B" to "2", "A" to "1"))
        assertEquals("R2", M3u8Purify.purifyCacheGet(url, mapOf("A" to "1", "B" to "2")))
    }

    // ---------- P1-4：点击只点第一个 ----------

    @Test
    fun buildClickJs_clicksOnlyFirstMatchPerSelector() {
        val js = WebViewSniffer.buildClickJs(listOf(".play-btn", "video"))
        assertTrue(js.contains(".play-btn"))
        assertTrue(js.contains("video"))
        assertTrue(js.contains("click()"))
        assertTrue(js.contains("play()"))
        assertTrue(js.contains("querySelector("))
        assertFalse(js.contains("querySelectorAll"))
        assertFalse(js.contains("els.length"))
        assertEquals("", WebViewSniffer.buildClickJs(emptyList()))
    }

    // ---------- P2-8：cookie 上限与父域 ----------

    @Test
    fun cookieFor_fallsBackToParentDomain() {
        WebViewSniffer.rememberCookie("https://example.com/x", "c=1")
        assertEquals("c=1", WebViewSniffer.cookieFor("https://a.b.example.com/y"))
        assertEquals("c=1", WebViewSniffer.cookieFor("https://example.com/z"))
        // 精确 host 优先于父域。
        WebViewSniffer.rememberCookie("https://a.b.example.com/y", "c=2")
        assertEquals("c=2", WebViewSniffer.cookieFor("https://a.b.example.com/y"))
        assertEquals("", WebViewSniffer.cookieFor("https://other.com/"))
    }

    @Test
    fun cookieStore_evictsOldestOver64() {
        repeat(65) { i -> WebViewSniffer.rememberCookie("https://h$i.test/", "c=$i") }
        assertEquals("", WebViewSniffer.cookieFor("https://h0.test/"))
        assertEquals("c=64", WebViewSniffer.cookieFor("https://h64.test/"))
        assertEquals("c=1", WebViewSniffer.cookieFor("https://h1.test/"))
    }

    // ---------- P1-5：UTF-8 / GBK 解码 ----------

    @Test
    fun decodeSubtitleBytes_utf8AndGbkAndBom() {
        assertEquals("中文 hello", decodeSubtitleBytes("中文 hello".toByteArray(Charsets.UTF_8)))
        val gbk = "中文 hello".toByteArray(Charset.forName("GBK"))
        assertEquals("中文 hello", decodeSubtitleBytes(gbk))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "abc".toByteArray(Charsets.UTF_8)
        assertEquals("abc", decodeSubtitleBytes(bom))
        assertEquals("", decodeSubtitleBytes(ByteArray(0)))
        // 纯 ASCII 按 UTF-8 走，不回退 GBK。
        assertEquals("hello", decodeSubtitleBytes("hello".toByteArray(Charsets.UTF_8)))
    }

    @Test
    fun readSubtitleBytes_overCapThrows() {
        try {
            readSubtitleBytes(ByteArrayInputStream(ByteArray(100)), 10)
            assertTrue("应抛超限", false)
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("太大"))
        }
        assertEquals(5, readSubtitleBytes(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5)), 10).size)
    }

    // ---------- P2-15：字幕解析边角 ----------

    @Test
    fun parseSrt_threeDigitHour() {
        val text = "1\n100:00:00,000 --> 100:00:04,000\n三位数小时\n"
        val cues = parseSrt(text)
        assertEquals(1, cues.size)
        assertEquals(360_000_000L, cues[0].startMs)
        assertEquals("三位数小时", cues[0].text)
    }

    @Test
    fun parseAss_lowercaseFormatAndDialogue() {
        val text = "[Events]\n" +
            "format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            "dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,小写行\n"
        val cues = parseAss(text)
        assertEquals(1, cues.size)
        assertEquals(1000L, cues[0].startMs)
        assertEquals("小写行", cues[0].text)
    }

    @Test
    fun cleanSrtVttText_keepsNonTagAngleBrackets() {
        val text = "1\n00:00:01,000 --> 00:00:04,000\na < b and <3\n\n" +
            "2\n00:00:05,000 --> 00:00:08,000\n<i>斜体</i>正文\n"
        val cues = parseSrt(text)
        assertEquals(2, cues.size)
        assertEquals("a < b and <3", cues[0].text)
        assertEquals("斜体正文", cues[1].text)
    }

    // ---------- P2-14：originOf IPv6 ----------

    @Test
    fun originOf_bracketsIpv6Host() {
        assertEquals("https://[::1]:8080", originOf("https://[::1]:8080/x"))
        assertEquals("http://[2001:db8::1]", originOf("http://[2001:db8::1]/a/b"))
        assertEquals("https://example.com:8443", originOf("https://example.com:8443/x"))
        assertEquals("https://example.com", originOf("https://example.com/x"))
        assertEquals("", originOf("not a url"))
    }

    // ---------- P2-16：DoH 字面量校验 ----------

    @Test
    fun parseDnsJson_rejectsNonIpData() {
        val body = """{"Answer":[
            {"name":"x.test","type":1,"data":"93.184.216.34"},
            {"name":"x.test","type":1,"data":"evil.example.com"},
            {"name":"x.test","type":28,"data":"2606:2800:220:1:248:1893:25c8:1946"},
            {"name":"x.test","type":28,"data":"not-an-ip"},
            {"name":"x.test","type":5,"data":"alias.example.com"}
        ]}"""
        val addrs = AppDns.parseDnsJson(body, setOf(1, 28))
        assertEquals(2, addrs.size)
        assertEquals("93.184.216.34", addrs[0].hostAddress)
        assertEquals("2606:2800:220:1:248:1893:25c8:1946", addrs[1].hostAddress)
    }

    @Test
    fun parseIpv6Address_literals() {
        assertEquals("0:0:0:0:0:0:0:1", AppDns.parseIpv6Address("::1")?.hostAddress)
        assertEquals("2001:db8:0:0:0:0:0:1", AppDns.parseIpv6Address("2001:db8::1")?.hostAddress)
        // v1.0.47 收尾：JDK 的 InetAddress.getByAddress() 会把 IPv4 映射
        // 地址（::ffff:192.0.2.1）折叠成 Inet4Address，hostAddress 即
        // "192.0.2.1"——实现没错，断言按 JDK 实际行为写。
        assertEquals("192.0.2.1", AppDns.parseIpv6Address("::ffff:192.0.2.1")?.hostAddress)
        assertNull(AppDns.parseIpv6Address("not-an-ip"))
        assertNull(AppDns.parseIpv6Address("1::2::3"))
        assertNull(AppDns.parseIpv6Address("example.com"))
        assertNull(AppDns.parseIpv6Address("192.0.2.1"))
    }

    // ---------- P2-7：设备名解实体 ----------

    @Test
    fun parseDeviceDescription_unescapesFriendlyName() {
        val xml = """<?xml version="1.0"?>
<root><device><friendlyName>客厅 &amp; 卧室</friendlyName>
<serviceList><service>
<serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
<controlURL>/avt/control</controlURL>
</service></serviceList></device></root>"""
        val d = parseDeviceDescription(xml, "http://192.168.1.10:8080/desc.xml")
        assertEquals("客厅 & 卧室", d?.name)
    }

    // ---------- P2-12：崩溃报告脱敏与截断 ----------

    @Test
    fun sanitizeUrlForLog_stripsSignedParams() {
        val url = "https://cdn.example.com/play/index.m3u8?token=secret123&foo=bar&sign=abc&expire=999"
        assertEquals(
            "https://cdn.example.com/play/index.m3u8?foo=bar",
            CrashLog.sanitizeUrlForLog(url),
        )
        assertEquals(
            "https://cdn.example.com/x?k=1",
            CrashLog.sanitizeUrlForLog("https://cdn.example.com/x?key=zzz&k=1"),
        )
        // 无查询参数的地址原样（不丢 path）；userinfo 不留。
        assertEquals("https://example.com/a", CrashLog.sanitizeUrlForLog("https://example.com/a"))
        assertEquals("https://example.com/a", CrashLog.sanitizeUrlForLog("https://user:pass@example.com/a"))
        // 非法地址原样返回，不抛错。
        assertEquals("not a url", CrashLog.sanitizeUrlForLog("not a url"))
    }

    @Test
    fun truncateStack_capsAt64k() {
        val long = "x".repeat(200 * 1024)
        val out = CrashLog.truncateStack(long)
        assertTrue(out.length <= CrashLog.MAX_STACK_CHARS + 32)
        assertTrue(out.contains("已截断"))
        assertEquals("short", CrashLog.truncateStack("short"))
    }
}
