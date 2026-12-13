package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.15 阶段 1 单元测试（纯 JVM）：
 * - 站点字段完整读取：class 数组（对象形态）/ class 字符串 / filters 对象 /
 *   jar / playerType / click / header；
 * - class 数组为空 categories 时用 type_name 兜底。
 */
class BoxConfigClassTest {

    @Test
    fun classArrayObjectsAreRead() {
        val text = """
            {"spider": "", "sites": [
              {"key": "a", "name": "A站", "type": 1, "api": "https://example.com/api.php/provide/vod/",
               "class": [{"type_id": "1", "type_name": "电影"}, {"type_id": "2", "type_name": "剧集"}],
               "filters": {"1": [{"key": "year", "name": "年份", "value": [{"n": "2026", "v": "2026"}]}]},
               "jar": "https://example.com/spider.jar", "playerType": 1, "click": "click();",
               "header": {"User-Agent": "TestUA", "Referer": "https://example.com/"}}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val cfg = BoxConfigParser.parse(text)
        assertEquals(null, cfg.error)
        val site = cfg.sites.single()
        assertEquals(listOf("电影", "剧集"), site.categories)
        assertEquals(listOf("1" to "电影", "2" to "剧集"), site.classList)
        assertTrue(site.filtersJson.contains("年份"))
        assertEquals("https://example.com/spider.jar", site.jar)
        assertEquals(1, site.playerType)
        assertEquals("click();", site.click)
        assertEquals("TestUA", site.headers["User-Agent"])
        assertEquals("https://example.com/", site.headers["Referer"])
    }

    @Test
    fun classStringStillWorks() {
        val text = """
            {"spider": "", "sites": [
              {"key": "a", "name": "A站", "type": 1, "api": "https://example.com/api.php/provide/vod/",
               "class": "电影,电视剧,综艺"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val cfg = BoxConfigParser.parse(text)
        assertEquals(null, cfg.error)
        assertEquals(listOf("电影", "电视剧", "综艺"), cfg.sites.single().categories)
        assertTrue(cfg.sites.single().classList.isEmpty())
        assertEquals("", cfg.sites.single().filtersJson)
    }

    @Test
    fun categoriesFieldWinsOverClass() {
        val text = """
            {"spider": "", "sites": [
              {"key": "a", "name": "A站", "type": 1, "api": "https://example.com/api.php/provide/vod/",
               "categories": ["电影", "剧集"],
               "class": [{"type_id": "1", "type_name": "动漫"}]}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val cfg = BoxConfigParser.parse(text)
        assertEquals(null, cfg.error)
        // categories 优先，class 数组仍保留在 classList 里
        assertEquals(listOf("电影", "剧集"), cfg.sites.single().categories)
        assertEquals(listOf("1" to "动漫"), cfg.sites.single().classList)
    }
}
