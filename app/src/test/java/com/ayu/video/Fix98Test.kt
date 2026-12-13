package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.io.File

/**
 * v1.0.98：整合 QiyingBox v0.7 逻辑（只借思路，未复制代码；
 * 对方无许可证文件，来源注明见 THIRD_PARTY_NOTICES 与 NOTES §92）。
 * - 配置相对地址补全扩到 jar/spider/解析接口/直播/EPG/playUrl。
 * - 配置 rules 嗅探规则接线：filter 排除、rule 收无后缀，
 *   不匹配 rule 的后缀媒体不拒绝（fail-open）。
 * - 嗅探无后缀请求有界内容探测：只探带媒体线索的 GET，
 *   静态资源/包装页/广告类不探；探测响应按内容分类。
 */
class Fix98Test {

    private fun readFile(name: String): String {
        val candidates = listOf(
            File("app/src/main/java/com/ayu/video/$name"),
            File("src/main/java/com/ayu/video/$name"),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun relativeUrls_completedForJarSpiderParsesLives() {
        val cfg = BoxConfigParser.parse(
            JSONObject(
                """
                {"spider":"jar/spider.jar;md5;abc123",
                 "sites":[{"key":"a","name":"A","type":3,"api":"csp_Foo",
                           "jar":"jar/site.jar;md5;def456","playUrl":"jx/?url="}],
                 "parses":[{"name":"P","url":"parse/?url=","type":1}],
                 "lives":[{"name":"直播","url":"live/list.m3u"}],
                 "rules":[{"host":"example.com","rule":["\\.m3u8"],"filter":["/ads/"]}]}
                """.trimIndent(),
            ).toString(),
            "https://cfg.example.com/box/tv.json",
        )
        assertEquals(
            "https://cfg.example.com/box/jar/spider.jar;md5;abc123", cfg.spider,
        )
        assertEquals(
            "https://cfg.example.com/box/jar/site.jar;md5;def456", cfg.sites[0].jar,
        )
        assertEquals("https://cfg.example.com/box/jx/?url=", cfg.sites[0].playUrl)
        assertEquals("https://cfg.example.com/box/parse/?url=", cfg.parses[0].url)
        assertEquals(
            "https://cfg.example.com/box/live/list.m3u",
            cfg.lives[0].channels[0].urls[0],
        )
        assertEquals(1, cfg.rules.size)
    }

    @Test
    fun relativeUrls_absoluteAndNoBaseUnchanged() {
        assertEquals(
            "https://x.example.com/a.jar;md5;h",
            BoxConfigParser.normalizeJarField(
                "https://x.example.com/a.jar;md5;h", "https://cfg.example.com/tv.json",
            ),
        )
        assertEquals(
            "jar/a.jar;md5;h",
            BoxConfigParser.normalizeJarField("jar/a.jar;md5;h", ""),
        )
        // 蜘蛛名不是相对路径，不动。
        assertEquals(
            "csp_Foo",
            BoxConfigParser.normalizeApi("csp_Foo", "https://cfg.example.com/tv.json"),
        )
    }

    @Test
    fun ruleVerdict_filterExcludesRuleIncludesFailOpen() {
        val rules = listOf(
            BoxRule("example.com", listOf("""/play/\d+"""), listOf("/ads/", "preview")),
        )
        // filter 命中排除（子域也算 host 命中）。
        assertEquals(
            WebViewSniffer.RuleVerdict.EXCLUDE,
            WebViewSniffer.ruleVerdict("https://cdn.example.com/ads/x.m3u8", rules),
        )
        // rule 命中收无后缀地址。
        assertEquals(
            WebViewSniffer.RuleVerdict.INCLUDE,
            WebViewSniffer.ruleVerdict("https://example.com/play/123", rules),
        )
        // 不匹配 rule 的后缀媒体不拒绝（fail-open 保护成功路径）。
        assertEquals(
            WebViewSniffer.RuleVerdict.NONE,
            WebViewSniffer.ruleVerdict("https://example.com/vod/movie.m3u8", rules),
        )
        // host 不命中、空规则都不干预。
        assertEquals(
            WebViewSniffer.RuleVerdict.NONE,
            WebViewSniffer.ruleVerdict("https://other.com/ads/x.m3u8", rules),
        )
        assertEquals(
            WebViewSniffer.RuleVerdict.NONE,
            WebViewSniffer.ruleVerdict("https://example.com/ads/x.m3u8", emptyList()),
        )
    }

    @Test
    fun shouldProbe_onlyHintedGetNotStaticWrapperAds() {
        // 带媒体线索的无后缀 GET 探。
        assertTrue(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://cdn.example.com/hls/abc?token=1", "GET", "*/*",
            ),
        )
        assertTrue(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://cdn.example.com/getstream?id=9", "GET",
                "application/vnd.apple.mpegurl",
            ),
        )
        // 静态资源、包装页、广告类、非 GET、已是后缀媒体都不探。
        assertFalse(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://x.example.com/app.js", "GET", "*/*",
            ),
        )
        assertFalse(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://x.example.com/jx?url=https://y.example.com/stream", "GET", "*/*",
            ),
        )
        assertFalse(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://x.example.com/ads/stream", "GET", "*/*",
            ),
        )
        assertFalse(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://x.example.com/hls/abc", "POST", "*/*",
            ),
        )
        assertFalse(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://x.example.com/v/movie.m3u8", "GET", "*/*",
            ),
        )
        // 无媒体线索的普通接口不探（不抢带宽）。
        assertFalse(
            WebViewSniffer.shouldProbeSniffRequest(
                "https://x.example.com/api/detail?id=1", "GET", "application/json",
            ),
        )
    }

    @Test
    fun probeMediaKind_classifiesByContent() {
        assertEquals(
            "hls",
            WebViewSniffer.probeMediaKind(
                "text/plain", "#EXTM3U\n#EXT-X-VERSION:3".toByteArray(),
            ),
        )
        assertEquals(
            "hls",
            WebViewSniffer.probeMediaKind("application/vnd.apple.mpegurl", ByteArray(0)),
        )
        assertEquals(
            "mp4",
            WebViewSniffer.probeMediaKind("video/mp4", ByteArray(0)),
        )
        assertEquals(
            "mp4",
            WebViewSniffer.probeMediaKind(
                "application/octet-stream",
                byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray(),
            ),
        )
        // ts 分片与普通文本不收。
        assertNull(WebViewSniffer.probeMediaKind("video/mp2t", ByteArray(0)))
        assertNull(
            WebViewSniffer.probeMediaKind("text/html", "<html>".toByteArray()),
        )
    }

    @Test
    fun localProxy_hardcoded9978RewrittenAndShapeAllowed() {
        // 蜘蛛写死 9978、实际端口不同：改写到实际端口。
        assertEquals(
            "http://127.0.0.1:12345/proxy?do=live&id=1",
            LocalProxy.rewriteLocalProxyUrl(
                "http://127.0.0.1:9978/proxy?do=live&id=1", 12345,
            ),
        )
        // 端口一致或未知：原样。
        assertEquals(
            "http://127.0.0.1:9978/proxy?do=ck",
            LocalProxy.rewriteLocalProxyUrl("http://127.0.0.1:9978/proxy?do=ck", 9978),
        )
        assertEquals(
            "http://127.0.0.1:9978/proxy?do=ck",
            LocalProxy.rewriteLocalProxyUrl("http://127.0.0.1:9978/proxy?do=ck", 0),
        )
        // 非本机代理形态不改写。
        assertNull(
            LocalProxy.rewriteLocalProxyUrl("https://example.com/proxy?do=live", 12345),
        )
        assertNull(
            LocalProxy.rewriteLocalProxyUrl("http://127.0.0.1:9978/s/0123456789abcdef", 12345),
        )
        assertTrue(LocalProxy.isLocalProxyAddress("http://localhost:9978/proxy?do=x"))
        assertFalse(LocalProxy.isLocalProxyAddress("https://example.com/proxy?do=x"))
        // 播放器入口形状：/proxy?do= 放行，普通本机地址不放行。
        assertTrue(LocalProxy.isProxyUrlShape("http://127.0.0.1:9978/proxy?do=live&id=1"))
        assertTrue(LocalProxy.isProxyUrlShape("http://127.0.0.1:9978/s/0123456789abcdef"))
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:9978/proxy"))
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:9978/admin"))
    }

    @Test
    fun localProxy_ckAndGenericDoWiring() {
        val proxy = readFile("LocalProxy.kt")
        assertTrue(proxy.contains("PREFERRED_PORT = 9978"))
        assertTrue(proxy.contains("params[\"do\"] == \"ck\""))
        assertTrue(proxy.contains("allSpidersResolver"))
        val store = readFile("Store.kt")
        assertTrue(store.contains("LocalProxy.allSpidersResolver"))
        // 代理并发/会话上限不回归。
        assertTrue(proxy.contains("LinkedBlockingQueue(128)"))
        assertTrue(proxy.contains("sessions.size > 64"))
    }

    @Test
    fun wiring_rulesPersistedAndProbeBounded() {
        val store = readFile("Store.kt")
        assertTrue(store.contains("sniff_rules"))
        assertTrue(store.contains("WebViewSniffer.rules = sniffRules"))
        val sniffer = readFile("WebViewSniffer.kt")
        assertTrue(sniffer.contains("MAX_PROBES_PER_SNIFF = 12"))
        assertTrue(sniffer.contains("probePool.shutdownNow()"))
        // v1.0.96 网速边界不回归：嗅探单许可、广告等待 2 秒。
        assertTrue(sniffer.contains("SNIFF_CONCURRENCY = 1"))
        assertTrue(sniffer.contains("BAD_MEDIA_WAIT_MS = 2_000L"))
    }
}
