package com.ayu.video

import com.github.catvod.net.NetOptions
import com.github.catvod.utils.Json
import com.github.catvod.utils.Trans
import com.github.catvod.utils.UriUtil
import com.github.catvod.utils.Util
import com.google.gson.JsonObject
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.101 蜘蛛/宿主审计修复的纯函数单测（只测无 Android 依赖的逻辑）。
 */
class Fix101SpiderTest {

    @Test
    fun spiderVideoIdRoundTripsColonSiteKey() {
        val id = SpiderJson.spiderVideoId("site:with:colons", "vod/1")
        val parsed = SpiderJson.parseSpiderVideoId(id)
        assertEquals("site:with:colons" to "vod/1", parsed)
        // 无特殊字符的 siteKey 保持旧格式不变。
        assertEquals("spider:plain:42", SpiderJson.spiderVideoId("plain", "42"))
        // siteKey 含 % 时先转义，不与冒号转义混淆。
        val pct = SpiderJson.spiderVideoId("a%3Ab", "1")
        assertEquals("a%3Ab" to "1", SpiderJson.parseSpiderVideoId(pct))
    }

    @Test
    fun parseListDropsEmptyVodIdAndFallsBackToUrl() {
        val json = """
            {"list":[
              {"vod_id":"","vod_name":"无 id"},
              {"vod_id":"  ","vod_name":"空白 id"},
              {"vod_name":"url 兜底","url":"u123|extra"},
              {"vod_id":"9","vod_name":"正常"}
            ],"page":1,"pagecount":1}
        """.trimIndent()
        val page = SpiderJson.parseList(json, "site")
        assertEquals(2, page.videos.size)
        assertEquals("spider:site:u123", page.videos[0].id)
        assertEquals("spider:site:9", page.videos[1].id)
    }

    @Test
    fun parseDetailMatchesWantedId() {
        val json = """
            {"list":[
              {"vod_id":"1","vod_name":"第一部"},
              {"vod_id":"2","vod_name":"第二部"}
            ]}
        """.trimIndent()
        assertEquals("第二部", SpiderJson.parseDetail(json, "site", "", "2")?.name)
        assertNull(SpiderJson.parseDetail(json, "site", "", "404"))
        // 单条时蜘蛛回规范化 id 也照旧取它。
        val single = """{"list":[{"vod_id":"canonical","vod_name":"唯一"}]}"""
        assertEquals("唯一", SpiderJson.parseDetail(single, "site", "", "old")?.name)
    }

    @Test
    fun parseListDecodesTitleEntities() {
        val json = """{"list":[{"vod_id":"1","vod_name":"A &amp; B &lt;3&gt;","vod_remarks":"更新&amp;完结"}]}"""
        val video = SpiderJson.parseList(json, "site").videos.single()
        assertEquals("A & B <3>", video.title)
    }

    @Test
    fun expandUrlTemplateReplacesSearchPostBody() {
        val form = expandUrlTemplate(
            template = "https://example.com/search#keyword=**&page=fypage&area=fyarea;post",
            host = "https://example.com",
            pg = 3,
            keyword = "a b",
            extend = mapOf("area" to "内地"),
        )
        assertEquals("POST", form.method)
        assertTrue(form.body.contains("keyword=a+b"))
        assertTrue(form.body.contains("page=3"))
        assertFalse(form.body.contains("**"))
        assertFalse(form.body.contains("fyarea"))

        val json = expandUrlTemplate(
            template = "https://example.com/search#{\"kw\":\"**\",\"page\":fypage};postjson",
            host = "https://example.com",
            pg = 2,
            keyword = "a\"b",
        )
        assertTrue(json.body.contains("\"kw\":\"a\\\"b\""))
        assertTrue(json.body.contains("\"page\":2"))
    }

    @Test
    fun lazyResultExplicitParseZeroWinsAndFieldsPassThrough() {
        val parsed = JSONObject(
            """{"parse":0,"jx":1,"url":"https://example.com/v.m3u8",""" +
                """"header":{"Referer":"https://example.com/"},"playUrl":"https://p/","format":"hls"}""",
        )
        val out = JSONObject(JsEngine.lazyResultToJson(parsed, playParseDefault = true))
        assertEquals(0, out.optInt("parse", -1))
        assertEquals("https://example.com/v.m3u8", out.optString("url"))
        assertEquals("https://example.com/", out.optJSONObject("header")?.optString("Referer"))
        assertEquals("https://p/", out.optString("playUrl"))
        assertEquals("hls", out.optString("format"))
    }

    @Test
    fun safeSiteKeyHashDistinguishesFilteredCollisions() {
        assertNotEquals(JsSpider.safeSiteKey("a/b"), JsSpider.safeSiteKey("ab"))
        assertNotEquals(JsSpider.safeSiteKey("站1"), JsSpider.safeSiteKey("站2"))
        assertEquals(JsSpider.safeSiteKey("site"), JsSpider.safeSiteKey("site"))
    }

    @Test
    fun pySourceResolveUrlUnifiesRelativeForms() {
        assertEquals(
            "https://cdn.example.com/a.py",
            PySource.resolveUrl("//cdn.example.com/a.py", "https://example.com/dir/"),
        )
        assertEquals(
            "https://example.com/dir/b.py",
            PySource.resolveUrl("b.py", "https://example.com/dir/a.py"),
        )
        assertEquals(
            "https://other.example.com/c.py",
            PySource.resolveUrl("https://other.example.com/c.py", "https://example.com/"),
        )
        assertEquals("b.py", PySource.resolveUrl("b.py", ""))
    }

    @Test
    fun uriUtilSchemeNullIsEmpty() {
        assertEquals("", UriUtil.scheme("example.com/path"))
        assertEquals("https", UriUtil.scheme("https://example.com/path"))
        assertEquals("", UriUtil.scheme(null as String?))
    }

    @Test
    fun jsonIsEmptyAndSafeListStringBoundaries() {
        val obj = JsonObject().apply {
            addProperty("num", 0)
            addProperty("bool", false)
            addProperty("blank", "  ")
            addProperty("word", "x")
            add("emptyObj", JsonObject())
            add("obj", JsonObject().apply { addProperty("a", 1) })
        }
        assertFalse(Json.isEmpty(obj, "num"))
        assertFalse(Json.isEmpty(obj, "bool"))
        assertTrue(Json.isEmpty(obj, "blank"))
        assertTrue(Json.isEmpty(obj, "emptyObj"))
        assertFalse(Json.isEmpty(obj, "obj"))
        assertTrue(Json.isEmpty(obj, "missing"))
        assertTrue(Json.isEmpty(null, "x"))
        // 原语值当单元素列表，不抛错。
        assertEquals(listOf("x"), Json.safeListString(obj, "word"))
        assertEquals(emptyList<String>(), Json.safeListString(obj, "missing"))
        assertEquals(emptyList<String>(), Json.safeListString(null, "x"))
    }

    @Test
    fun netOptionsRedirectBooleanAndNullData() {
        assertFalse(NetOptions.from("""{"redirect":false}""").isRedirect)
        assertTrue(NetOptions.from("""{"redirect":true}""").isRedirect)
        assertFalse(NetOptions.from("""{"redirect":0}""").isRedirect)
        assertTrue(NetOptions.from("""{}""").isRedirect)
        assertNull(NetOptions.from("""{"data":null}""").data)
        assertNull(NetOptions.from("""{"params":null}""").params)
        // timeout 夹范围。
        assertEquals(120_000, NetOptions.from("""{"timeout":999999}""").timeout)
        assertEquals(0, NetOptions.from("""{"timeout":-5}""").timeout)
    }

    @Test
    fun utilBoundaries() {
        assertEquals("ab", Util.substring("abcd", 2))
        assertEquals("", Util.substring("ab", 5))
        assertEquals("ab", Util.substring("ab", -1))
        assertNull(Util.substring(null, 1))
        assertEquals(2, Util.hex2byte("0aFF").size)
        assertEquals(0x0a, Util.hex2byte("0aFF")[0].toInt())
        assertEquals(0, Util.hex2byte(null).size)
        assertEquals(0, Util.hex2byte("").size)
    }

    @Test
    fun transNullSafe() {
        assertNull(Trans.s2t(false, null))
        assertNull(Trans.t2s(false, null))
        assertEquals("", Trans.s2t(false, ""))
    }
}
