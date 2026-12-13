package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.75：播放地址规整（PageParser.normalizePlayUrl，纯函数单测）——
 * 修 v1.0.2 那道过严的门前关卡：相对地址/协议相对地址/带空格的地址以前
 * 在 resolveAndPlay 门前直接报“地址无效”，连试都不试（瓜子源《我家有个
 * 孙悟空》就是被它拦了）。对照 FongMi 的 SiteApi.loadPlayerContent 与
 * Source.fetch：详情给的地址直接进解析链试错，没有任何事前拦阻——
 * 所以本版把门前校验整个拿掉（只留空地址一条），规整挪到
 * MacCms.resolvePlayUrlDetailed 入口（先规整再判定，直链验活/解析链/
 * 嗅探照旧；规整后仍是空、非 http(s)、localhost/内网 IP 的才拒绝）。
 * 这里只测规整本身；门前关卡已删是删除项（全量单测 + 编译覆盖）。
 */
class Fix75UrlNormalizeTest {

    private val macApi = "http://api.example.com/api.php/provide/vod/"
    private val httpsApi = "https://api.example.com:8080/vod"

    // ---------- 相对地址与协议相对地址 ----------

    @Test
    fun relativePath_completedFromBase() {
        assertEquals(
            "http://api.example.com/vodplay/abc.m3u8",
            PageParser.normalizePlayUrl("/vodplay/abc.m3u8", macApi),
        )
    }

    @Test
    fun protocolRelative_usesBaseScheme() {
        assertEquals(
            "http://cdn.example.com/x.m3u8",
            PageParser.normalizePlayUrl("//cdn.example.com/x.m3u8", macApi),
        )
        assertEquals(
            "https://cdn.example.com/x.m3u8",
            PageParser.normalizePlayUrl("//cdn.example.com/x.m3u8", httpsApi),
        )
    }

    @Test
    fun bareHost_onlySchemeAdded() {
        assertEquals(
            "http://cdn.example.com/x.m3u8",
            PageParser.normalizePlayUrl("cdn.example.com/x.m3u8", macApi),
        )
        // 带端口的裸域名同样只补 scheme。
        assertEquals(
            "http://cdn.example.com:8080/x.m3u8",
            PageParser.normalizePlayUrl("cdn.example.com:8080/x.m3u8", macApi),
        )
    }

    @Test
    fun barePath_completedUnderBaseHost() {
        assertEquals(
            "http://api.example.com/vodplay/abc.m3u8",
            PageParser.normalizePlayUrl("vodplay/abc.m3u8", macApi),
        )
    }

    @Test
    fun baseWithPort_keptInCompletion() {
        assertEquals(
            "https://api.example.com:8080/x.m3u8",
            PageParser.normalizePlayUrl("/x.m3u8", httpsApi),
        )
    }

    @Test
    fun relativeWithoutBase_staysInvalid() {
        // base 为空时不补全、不编造域名：相对地址规整后仍是相对地址，
        // validRemoteUrl 照实判 false。
        val out = PageParser.normalizePlayUrl("/vodplay/abc.m3u8", null)
        assertEquals("/vodplay/abc.m3u8", out)
        assertFalse(PageParser.validRemoteUrl(out))
    }

    // ---------- 空格与换行 ----------

    @Test
    fun spaces_escapedToPercent20() {
        assertEquals(
            "http://h.example.com/a%20b.m3u8",
            PageParser.normalizePlayUrl("http://h.example.com/a b.m3u8", macApi),
        )
        // 首尾空白 trim + 内嵌空格转义。
        assertEquals(
            "http://h.example.com/a%20b.m3u8",
            PageParser.normalizePlayUrl("  http://h.example.com/a b.m3u8  ", macApi),
        )
    }

    @Test
    fun newlines_stripped() {
        assertEquals(
            "http://h.example.com/ab.m3u8",
            PageParser.normalizePlayUrl("http://h.example.com/a\nb.m3u8", macApi),
        )
        assertEquals(
            "http://h.example.com/ab.m3u8",
            PageParser.normalizePlayUrl("http://h.example.com/a\r\nb.m3u8", macApi),
        )
    }

    @Test
    fun normalizedUrls_passValidRemoteUrl() {
        // 规整后的三类地址都要能过原来的 validRemoteUrl 校验——这就是修的关卡。
        assertTrue(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("/vodplay/abc.m3u8", macApi)))
        assertTrue(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("//cdn.example.com/x.m3u8", macApi)))
        assertTrue(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("http://h.example.com/a b.m3u8", macApi)))
        assertTrue(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("cdn.example.com/x.m3u8", macApi)))
    }

    // ---------- 已有 scheme 的不动 ----------

    @Test
    fun absoluteHttpUnchanged_exceptSpaces() {
        assertEquals(
            "https://cdn.example.com/x.m3u8",
            PageParser.normalizePlayUrl("https://cdn.example.com/x.m3u8", macApi),
        )
    }

    @Test
    fun specialSchemes_untouched() {
        // video:/magnet:/rtmp: 等有 scheme 的原样返回，下游协议分支处理；
        // 规整不许把它们拼成站内路径。
        assertEquals("video:https://h.example.com/x", PageParser.normalizePlayUrl("video:https://h.example.com/x", macApi))
        assertEquals("magnet:?xt=urn:btih:abc", PageParser.normalizePlayUrl("magnet:?xt=urn:btih:abc", macApi))
        assertEquals("rtmp://live.example.com/app/s", PageParser.normalizePlayUrl("rtmp://live.example.com/app/s", macApi))
    }

    // ---------- 规整后仍无效（防闪退的本意保留） ----------

    @Test
    fun stillInvalid_empty() {
        assertEquals("", PageParser.normalizePlayUrl("", macApi))
        assertEquals("", PageParser.normalizePlayUrl("   ", macApi))
        assertFalse(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("", macApi)))
    }

    @Test
    fun stillInvalid_ftp() {
        assertEquals("ftp://h.example.com/x", PageParser.normalizePlayUrl("ftp://h.example.com/x", macApi))
        assertFalse(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("ftp://h.example.com/x", macApi)))
    }

    @Test
    fun stillInvalid_localhostAndPrivateIp() {
        assertFalse(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("http://localhost/x.m3u8", macApi)))
        assertFalse(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("http://127.0.0.1/x.m3u8", macApi)))
        assertFalse(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("http://192.168.1.10/x.m3u8", macApi)))
        assertFalse(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("http://10.0.0.5/x.m3u8", macApi)))
        // 内网 base 也会补全成内网地址，但 validRemoteUrl 照实拦住——
        // 补全不等于放行，防闪退/防内网的本意保留在校验层。
        assertFalse(PageParser.validRemoteUrl(PageParser.normalizePlayUrl("/x.m3u8", "http://192.168.1.1/api")))
    }

    @Test
    fun filenameLikeSegment_notMistakenForHost() {
        // "a.m3u8" 末段含数字、不是域名：当站内路径补全，不当成裸域名。
        assertEquals(
            "http://api.example.com/a.m3u8",
            PageParser.normalizePlayUrl("a.m3u8", macApi),
        )
    }

    // ---------- baseOrigin / looksLikeHost ----------

    @Test
    fun baseOrigin_parsing() {
        assertEquals("http://api.example.com", PageParser.baseOrigin(macApi))
        assertEquals("https://api.example.com:8080", PageParser.baseOrigin(httpsApi))
        assertEquals(null, PageParser.baseOrigin(null))
        assertEquals(null, PageParser.baseOrigin(""))
        assertEquals(null, PageParser.baseOrigin("not a url"))
        assertEquals(null, PageParser.baseOrigin("ftp://h.example.com/x"))
    }

    @Test
    fun looksLikeHost_cases() {
        assertTrue(PageParser.looksLikeHost("cdn.example.com"))
        assertTrue(PageParser.looksLikeHost("192.168.1.10"))
        assertFalse(PageParser.looksLikeHost("vodplay"))
        assertFalse(PageParser.looksLikeHost("a.m3u8"))
        assertFalse(PageParser.looksLikeHost(""))
    }

    // ---------- 原因里的原地址 ----------

    @Test
    fun reasonSnippet_singleLineAndTruncated() {
        assertEquals("http://h/a b", PageParser.reasonUrlSnippet("http://h/a b"))
        assertEquals("http://h/a b", PageParser.reasonUrlSnippet("http://h/a\nb"))
        assertEquals("http://h/a b", PageParser.reasonUrlSnippet("http://h/a\rb"))
        val long = "http://h.example.com/" + "x".repeat(200)
        assertEquals(120, PageParser.reasonUrlSnippet(long).length)
        assertTrue(PageParser.reasonUrlSnippet(long).startsWith("http://h.example.com/"))
    }
}
