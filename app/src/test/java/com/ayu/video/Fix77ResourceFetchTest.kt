package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.77 第四项：资源获取对齐——TVBox 风格图片地址后缀（纯函数单测）。
 * 约定来源：FongMi ImgUtil / TVBoxOS ImgUtil 与 MyOkhttpDownLoader
 * （图地址尾部 @Headers=/@Cookie=/@User-Agent=/@Referer=）。
 */
class Fix77ResourceFetchTest {

    @Test
    fun strip_noSuffix_unchanged() {
        val (clean, headers) = stripPicUrlSuffixes("https://img.example/x.jpg")
        assertEquals("https://img.example/x.jpg", clean)
        assertTrue(headers.isEmpty())
    }

    @Test
    fun strip_refererSuffix() {
        val (clean, headers) = stripPicUrlSuffixes(
            "https://img.example/x.jpg@Referer=https://site.example/",
        )
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("https://site.example/", headers["Referer"])
    }

    @Test
    fun strip_userAgentAndCookieSuffixes() {
        val (clean, headers) = stripPicUrlSuffixes(
            "https://img.example/x.jpg@User-Agent=Dalvik/2.1.0@Cookie=age=1",
        )
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("Dalvik/2.1.0", headers["User-Agent"])
        assertEquals("age=1", headers["Cookie"])
    }

    @Test
    fun strip_headersJsonSuffix_urlEncoded() {
        // @Headers= 的值是 URL 编码的 JSON（TVBoxOS UserFragment 同款写法）。
        val (clean, headers) = stripPicUrlSuffixes(
            "https://img.example/x.jpg@Headers=%7B%22Referer%22%3A%22https%3A%2F%2Fsite.example%2F%22%2C%22User-Agent%22%3A%22UA%2F1%22%7D@",
        )
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("https://site.example/", headers["Referer"])
        assertEquals("UA/1", headers["User-Agent"])
    }

    @Test
    fun strip_laterSegmentWins() {
        val (clean, headers) = stripPicUrlSuffixes(
            "https://img.example/x.jpg@Headers=%7B%22Referer%22%3A%22https%3A%2F%2Ffirst.example%2F%22%7D@@Referer=https://second.example/",
        )
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("https://second.example/", headers["Referer"])
    }

    @Test
    fun strip_atInPathWithoutKnownKey_preserved() {
        // 路径里的合法 @（无已知键跟随）不动，不误截。
        val (clean, headers) = stripPicUrlSuffixes("https://img.example/a@b.jpg")
        assertEquals("https://img.example/a@b.jpg", clean)
        assertTrue(headers.isEmpty())
    }

    @Test
    fun strip_unknownKey_ignoredAndUncut() {
        val (clean, headers) = stripPicUrlSuffixes("https://img.example/x.jpg@Foo=bar")
        assertEquals("https://img.example/x.jpg@Foo=bar", clean)
        assertTrue(headers.isEmpty())
    }

    @Test
    fun strip_emptyValueIgnored() {
        val (clean, headers) = stripPicUrlSuffixes("https://img.example/x.jpg@Referer=@User-Agent=UA/1")
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("UA/1", headers["User-Agent"])
        assertTrue(!headers.containsKey("Referer"))
    }

    @Test
    fun strip_refererValueWithQueryAndEquals() {
        // Referer 值里含 ? 与 = 时只按第一个 = 切键值，值原样保留。
        val (clean, headers) = stripPicUrlSuffixes(
            "https://img.example/x.jpg@Referer=https://site.example/?a=b&c=d",
        )
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("https://site.example/?a=b&c=d", headers["Referer"])
    }

    @Test
    fun strip_headersJsonLowercaseKeys_normalized() {
        val (clean, headers) = stripPicUrlSuffixes(
            "https://img.example/x.jpg@Headers=%7B%22user-agent%22%3A%22UA%2F1%22%2C%22referer%22%3A%22https%3A%2F%2Fsite.example%2F%22%7D@",
        )
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("UA/1", headers["User-Agent"])
        assertEquals("https://site.example/", headers["Referer"])
    }

    @Test
    fun strip_headersJsonBroken_ignoredOthersKept() {
        val (clean, headers) = stripPicUrlSuffixes(
            "https://img.example/x.jpg@Headers=not-json@Referer=https://site.example/",
        )
        assertEquals("https://img.example/x.jpg", clean)
        assertEquals("https://site.example/", headers["Referer"])
    }
}
