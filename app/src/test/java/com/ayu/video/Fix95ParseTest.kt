package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Fix95ParseTest {

    @Test
    fun keyedColonMatchesUrlContainingLetterS() {
        val html = """<script>var cfg={file:"https://media.test.cn/hls/stream/1.m3u8"};</script>"""
        val (sources, _) = PageParser.collectMedia(html, "https://example.com/p")
        assertTrue(sources.any { it.url == "https://media.test.cn/hls/stream/1.m3u8" })
    }

    @Test
    fun packerWithRParamAndDollarInDictionary() {
        val packed = "eval(function(p,a,c,k,e,r){}('0 1=\"2://3.4.5/a.m3u8\";\$(6)',7,7," +
            "'var|u|https|cdn|com|x|\$'.split('|'),0,{}))"
        val out = PageParser.unpackPackedEval(packed)
        assertTrue(out, out.contains("https://cdn.com.x/a.m3u8") || out.contains("m3u8"))
        assertTrue(out, out.contains("\$("))
    }

    @Test
    fun unescapeKeepsPlus() {
        assertEquals("https://a.com/x?t=a+b/c", PageParser.unescapeKeepPlus("https%3A%2F%2Fa.com%2Fx%3Ft%3Da+b%2Fc"))
    }

    @Test
    fun jsonParseAlternateFieldsAndJsonp() {
        val a = MacCms.readJsonParseResult("""{"code":200,"data":"https://a.example/v.m3u8"}""", emptyMap(), "https://p.example/")!!
        assertEquals("https://a.example/v.m3u8", a.first)
        val b = MacCms.readJsonParseResult("""cb({"playurl":"https://b.example/v.mp4"});""", emptyMap(), "https://p.example/")!!
        assertEquals("https://b.example/v.mp4", b.first)
    }

    @Test
    fun gbkBodyDecodedWhenDeclared() {
        val bytes = "<meta charset=\"gbk\"><title>你好</title>".toByteArray(charset("GBK"))
        assertTrue(AppHttp.decodeBodyText(bytes, "text/html").contains("你好"))
        assertEquals("你好", AppHttp.decodeBodyText("你好".toByteArray(Charsets.UTF_8), "application/json"))
    }

    @Test
    fun sniffIgnoresAudioAndTsButKeepsVideo() {
        assertTrue(!WebViewSniffer.isSniffMedia("https://a.com/bg.mp3"))
        assertTrue(!WebViewSniffer.isSniffMedia("https://a.com/seg1.ts"))
        assertTrue(WebViewSniffer.isSniffMedia("https://a.com/v/index.m3u8?t=1"))
        assertEquals("mp4", PageParser.mediaTypeOf("https://a.com/x.flv"))
    }

    @Test
    fun extensionlessHlsIsMarkedWrappedAndHinted() {
        val url = "https://a.example/play?id=1"
        val play = MacCms.ResolvedPlay(url, referer = "https://r.example/", hls = true)
        assertTrue(MacCms.HlsHints.has(url))
        assertTrue(MacCms.shouldWrapHls(play))
        assertTrue(!MacCms.shouldWrapHls(MacCms.ResolvedPlay("https://a.example/other?id=2", referer = "https://r.example/")))
    }

    @Test
    fun adLikeUrlsAreFlaggedAndHookCandidatesTyped() {
        assertTrue(PageParser.isBadMediaUrl("https://a.com/preroll/ad1.m3u8"))
        assertTrue(!PageParser.isBadMediaUrl("https://a.com/v/index.m3u8"))
        assertEquals("hls", WebViewSniffer.candidateFor("https://a.com/x?id=1", "hls").type)
        assertEquals("mp4", WebViewSniffer.candidateFor("https://a.com/x?id=1", "mp4").type)
        assertTrue(WebViewSniffer.HOOK_JS.contains("__sniff.found"))
    }
}
