package com.ayu.video

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.104 Node 路由形态单测：桌面实跑公开 bundle（9280 王二小系 +
 * 4TVBox 小包两代）探明站接口只注册 POST、参数在 JSON body 且类型化；
 * v1.0.103 用 GET query 拼 /spider/<key>/3/home 真机必吃 404。
 */
class Fix104NodeRouteTest {

    @Test
    fun endpointPath_siteApiForms() {
        // /config 的 api 形态：key 带 nodejs_ 前缀、api 是 /spider/<短key>/3。
        assertEquals("/spider/bobo/3/home", NodeConfig.endpointPath("/spider/bobo/3", "home"))
        assertEquals(
            "/spider/wexaitiantang/3/category",
            NodeConfig.endpointPath("/spider/wexaitiantang/3/", "category"),
        )
        assertEquals(
            "/spider/demo/3/play",
            NodeConfig.endpointPath("http://127.0.0.1:9988/spider/demo/3", "play"),
        )
        assertEquals("/spider/demo/3/search", NodeConfig.endpointPath("spider/demo/3", "search"))
    }

    @Test
    fun bodies_typedJson() {
        val home = JSONObject(NodeConfig.homeBody(true))
        assertTrue(home.getBoolean("filter"))
        assertFalse(JSONObject(NodeConfig.homeBody(false)).getBoolean("filter"))

        val cat = JSONObject(
            NodeConfig.categoryBody("6", "1", true, mapOf("class" to "动作")),
        )
        assertEquals("6", cat.getString("id"))
        assertEquals("1", cat.getString("page"))
        assertTrue(cat.getBoolean("filter"))
        // filters 是对象不是 JSON 字符串。
        assertEquals("动作", cat.getJSONObject("filters").getString("class"))

        assertEquals("85889", JSONObject(NodeConfig.detailBody(listOf("85889"))).getString("id"))
        val multi = JSONObject(NodeConfig.detailBody(listOf("1", "2"))).getJSONArray("id")
        assertEquals(2, multi.length())
        assertEquals("2", multi.getString(1))

        val search = JSONObject(NodeConfig.searchBody("流浪地球", "1", quick = true))
        assertEquals("流浪地球", search.getString("wd"))
        assertEquals("1", search.getString("page"))
        assertTrue(search.getBoolean("quick"))

        val play = JSONObject(NodeConfig.playBody("线路1", "https://example.com/v.m3u8"))
        assertEquals("线路1", play.getString("flag"))
        assertEquals("https://example.com/v.m3u8", play.getString("id"))

        assertEquals("{}", NodeConfig.initBody(""))
        assertEquals("e1", JSONObject(NodeConfig.initBody("e1")).getString("ext"))
    }

    @Test
    fun serverErrorMessage_fastifyAndFallbacks() {
        assertEquals(
            "Route GET:/spider/bobo/3/home not found",
            NodeConfig.serverErrorMessage(
                """{"message":"Route GET:/spider/bobo/3/home not found","error":"Not Found","statusCode":404}""",
            ),
        )
        assertEquals(
            "timeout of 15000ms exceeded",
            NodeConfig.serverErrorMessage(
                """{"statusCode":500,"code":"ECONNABORTED","error":"Internal Server Error","message":"timeout of 15000ms exceeded"}""",
            ),
        )
        assertEquals("站点维护中", NodeConfig.serverErrorMessage("""{"msg":"站点维护中"}"""))
        assertEquals("", NodeConfig.serverErrorMessage("not json"))
        assertEquals("", NodeConfig.serverErrorMessage("{}"))
    }
}
