package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.76：播放地址是 JSON 数组时的抽取（PageParser.normalizePlayUrl
 * 最先的 JSON 数组一步，对照 TVBoxOS VodController.firstUrlByArray）——
 * 瓜子源《我家有个孙悟空》在 v1.0.75 上仍报“地址无效”，新报错带上原
 * 地址后看清了：源站给的播放地址是 `["1080","https://vd.wmvbo.com/…/
 * decry/vd/…"]` 的 JSON 数组，整串当 URL 校验必然失败。修法是先抽出
 * 第一个含 "http" 的字符串元素再走现有规整；抽不到原样返回，让下游
 * “地址无效”如实报错（带原地址）。
 * 抽出的地址继续走现有规整与解析器判定；`vd.wmvbo.com/…/decry/vd/`
 * 不带视频后缀，isVideoFormat 为 false、走解析链是对的，不特判。
 */
class Fix76UrlJsonArrayTest {

    private val macApi = "http://api.example.com/api.php/provide/vod/"

    // ---------- 扁平 [清晰度, 地址] ----------

    @Test
    fun flatArray_extractsUrl() {
        // 瓜子源原样：JSON 里斜杠是 \/ 转义，org.json 应解成 /。
        val raw = "[\"1080\",\"https:\\/\\/vd.wmvbo.com\\/d2e19f82e8b640841caf8bc7ffea20cc\\/20261211013316\\/825932267394b4d809cc68ea\\/decry\\/vd\\/abc123\"]"
        assertEquals(
            "https://vd.wmvbo.com/d2e19f82e8b640841caf8bc7ffea20cc/20261211013316/825932267394b4d809cc68ea/decry/vd/abc123",
            PageParser.normalizePlayUrl(raw, macApi),
        )
    }

    @Test
    fun flatArray_firstHttpWins() {
        assertEquals(
            "https://cdn.example.com/a.m3u8",
            PageParser.normalizePlayUrl(
                "[\"1080\",\"https://cdn.example.com/a.m3u8\",\"https://cdn.example.com/b.m3u8\"]",
                macApi,
            ),
        )
    }

    // ---------- 嵌套数组与对象 ----------

    @Test
    fun nestedArray_extractsUrl() {
        assertEquals(
            "https://cdn.example.com/a.m3u8",
            PageParser.normalizePlayUrl(
                "[[\"1080\",\"https://cdn.example.com/a.m3u8\"]]",
                macApi,
            ),
        )
    }

    @Test
    fun objectInArray_extractsUrl() {
        assertEquals(
            "https://cdn.example.com/a.m3u8",
            PageParser.normalizePlayUrl(
                "[{\"label\":\"1080\",\"url\":\"https://cdn.example.com/a.m3u8\"}]",
                macApi,
            ),
        )
    }

    // ---------- 抽不到时原样返回 ----------

    @Test
    fun noHttpElement_returnsRaw() {
        val raw = "[\"1080\",\"720\"]"
        assertEquals(raw, PageParser.normalizePlayUrl(raw, macApi))
    }

    @Test
    fun emptyArray_returnsRaw() {
        val raw = "[]"
        assertEquals(raw, PageParser.normalizePlayUrl(raw, macApi))
    }

    @Test
    fun malformedJson_returnsRaw() {
        // 未加引号的地址不是合法 JSON，解析失败，原样返回。
        val raw = "[\"1080\", https://cdn.example.com/a.m3u8]"
        assertEquals(raw, PageParser.normalizePlayUrl(raw, macApi))
    }

    @Test
    fun proxyElement_skippedReturnsRaw() {
        // proxy:// 是 TVBoxOS 自家代理 scheme，我们的 LocalProxy 不认，
        // 抽出来也播不了，跳过；没有别的含 http 元素时原样返回。
        val raw = "[\"1080\",\"proxy://http://cdn.example.com/a.m3u8\"]"
        assertEquals(raw, PageParser.normalizePlayUrl(raw, macApi))
    }

    // ---------- video:// 前缀与非 JSON 回归 ----------

    @Test
    fun videoPrefix_stripped() {
        assertEquals(
            "https://cdn.example.com/a.m3u8",
            PageParser.normalizePlayUrl(
                "[\"1080\",\"video://https://cdn.example.com/a.m3u8\"]",
                macApi,
            ),
        )
    }

    @Test
    fun plainUrl_untouched() {
        assertEquals(
            "https://cdn.example.com/a.m3u8",
            PageParser.normalizePlayUrl("https://cdn.example.com/a.m3u8", macApi),
        )
    }
}
