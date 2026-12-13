package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.103 猫爪 Node：导入/校验/协议映射纯逻辑单测（假账密占位）。 */
class Fix103NodeTest {

    private val configUrl = "https://account:password@example.com/cat/index.js.md5"

    @Test
    fun md5Text_parsedAndRejected() {
        assertEquals(
            "033dc6bbb3fb3b14cd42893cfc696f04",
            NodeConfig.parseMd5Text("033DC6BBB3FB3B14CD42893CFC696F04\n"),
        )
        assertEquals(
            "033dc6bbb3fb3b14cd42893cfc696f04",
            NodeConfig.parseMd5Text("033dc6bbb3fb3b14cd42893cfc696f04  index.js"),
        )
        assertNull(NodeConfig.parseMd5Text("not a md5"))
        assertNull(NodeConfig.parseMd5Text(""))
    }

    @Test
    fun md5Hex_matchesKnown() {
        assertEquals(
            "5d41402abc4b2a76b9719d911017c592",
            NodeConfig.md5Hex("hello".toByteArray()),
        )
    }

    @Test
    fun bundleUrl_derived() {
        assertEquals(
            "https://account:password@example.com/cat/index.js",
            NodeConfig.bundleUrlFromMd5Url(configUrl),
        )
        assertEquals(
            "https://example.com/index.config.js.md5",
            NodeConfig.configJsMd5Url("https://example.com/index.js.md5"),
        )
    }

    @Test
    fun apiKey_uniquePerSiteAndStableAcrossPasswordRotation() {
        val apiA = NodeConfig.apiFor(configUrl, "demo")
        val apiB = NodeConfig.apiFor(configUrl, "other")
        assertNotEquals(apiA, apiB)
        assertTrue(NodeConfig.isNodeApi(apiA))
        // 账密轮换不改身份（健康分/收藏不断链）。
        assertEquals(
            apiA,
            NodeConfig.apiFor("https://account:newpass@example.com/cat/index.js.md5", "demo"),
        )
        assertFalse(NodeConfig.keyFor(configUrl, "demo").contains(":"))
        assertEquals("demo", NodeConfig.decodeSiteKey(apiA))
    }

    @Test
    fun ext_roundTrip() {
        val ext = NodeConfig.NodeExt(configUrl, "abc", "demo", "/spider/demo/3", "{\"k\":1}")
        assertEquals(ext, NodeConfig.decodeExt(NodeConfig.encodeExt(ext)))
        assertNull(NodeConfig.decodeExt("{}"))
        assertNull(NodeConfig.decodeExt("not json"))
    }

    @Test
    fun sourcesFromConfig_videoSites() {
        val json = """
            {"video":{"sites":[
              {"key":"demo","name":"演示站","type":3,"api":"/spider/demo/3",
               "searchable":1,"quickSearch":1,"filterable":1,"ext":"e1"},
              {"key":"push","name":"推送","type":4,"api":"/spider/push/4"}
            ]}}
        """.trimIndent()
        val sources = NodeConfig.sourcesFromConfig(json, configUrl, "md5value")
        assertEquals(2, sources.size)
        assertEquals("演示站", sources[0].name)
        assertEquals("爬虫", sources[0].type)
        assertTrue(NodeConfig.isNodeApi(sources[0].api))
        val ext = NodeConfig.decodeExt(sources[0].ext)!!
        assertEquals(configUrl, ext.configUrl)
        assertEquals("md5value", ext.md5)
        assertEquals("/spider/demo/3", ext.siteApi)
        assertEquals("e1", ext.siteExt)
        assertNotEquals(sources[0].api, sources[1].api)
    }

    @Test
    fun sourcesFromConfig_topLevelSitesAndEmpty() {
        val sources = NodeConfig.sourcesFromConfig(
            """{"sites":[{"key":"a","name":"A"}]}""", configUrl, "",
        )
        assertEquals(1, sources.size)
        assertEquals("/spider/a/3", NodeConfig.decodeExt(sources[0].ext)!!.siteApi)
        assertTrue(NodeConfig.sourcesFromConfig("""{}""", configUrl, "").isEmpty())
    }

    @Test
    fun endpointPath_joined() {
        assertEquals("/spider/demo/3/home", NodeConfig.endpointPath("/spider/demo/3", "home"))
        assertEquals("/spider/demo/3/play", NodeConfig.endpointPath("http://127.0.0.1:9988/spider/demo/3", "play"))
    }

    @Test
    fun normalizePlay_pushStripped() {
        val out = NodeConfig.normalizePlayJson("""{"url":"push://https://example.com/v.m3u8"}""")
        assertTrue(out.contains("https://example.com/v.m3u8"))
        assertFalse(out.contains("push://"))
        assertTrue(out.contains("\"parse\":0"))
    }

    @Test
    fun appTypeFor_nodeAlwaysSpider() {
        assertEquals("爬虫", BoxConfigParser.appTypeFor(1, configUrl))
        assertEquals("爬虫", BoxConfigParser.appTypeFor(4, configUrl))
    }
}
