package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.12 单元测试（纯 JVM）：TVBox JSON 配置解析。
 * 用的就是用户那个 gitee 配置的原文件（app/src/test/resources/tv.json，
 * 2026-12-06 从 https://gitee.com/gongchuang666/newtvbox/raw/master/tv.json
 * 拉的，7954 字节）与 liucn 的 m.json（首行是 // 注释的 JSONC）。
 */
class BoxConfigTest {

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResource(name)!!.readText()

    @Test
    fun userGiteeConfigParses() {
        val cfg = BoxConfigParser.parse(resource("tv.json"))
        assertNull(cfg.error)
        // 14 个站，全是爬虫源（csp_*）
        assertEquals(14, cfg.sites.size)
        assertTrue(cfg.sites.all { it.appType == "爬虫" })
        assertTrue(cfg.sites.all { it.api.startsWith("csp_") })
        assertEquals("csp_Jisuzy", cfg.sites[0].api)
        assertEquals("极速资源（秒播放）", cfg.sites[0].name)
        assertEquals("csp_Ppnix", cfg.sites[13].api)
        // 0 个解析接口、0 个 rules、0 个 flags
        assertEquals(0, cfg.parses.size)
        assertEquals(0, cfg.rules.size)
        assertEquals(0, cfg.flags.size)
        // spider 字段指向加密 jar（;md5; 后面是校验值）
        assertTrue(cfg.spider.startsWith("https://gitee.com/gongchuang666/newtvbox/raw/master/spider.jar.enc"))
        val spec = SpiderJarSpec.split(cfg.spider)
        assertEquals("94311f244ca340a7ee8a8d319eebd548", spec!!.md5)
        // 14 个 lives，全是 {name, url} 播放列表形态
        assertEquals(14, cfg.lives.size)
        assertEquals("稳定央卫", cfg.lives[0].name)
        assertEquals(1, cfg.lives[0].channels.size)
        assertTrue(cfg.lives[0].channels[0].urls[0].endsWith("iptv.m3u"))
        assertEquals("江苏移动", cfg.lives[1].name)
        assertEquals("清舒直播", cfg.lives[8].name)
        assertEquals("AI直播", cfg.lives[9].name)
    }

    @Test
    fun jsoncLeadingCommentIsTolerated() {
        // liucn 的 m.json 首行就是 // 注释（JSONC），以前的 parse 要求
        // raw 以 "{" 开头，会直接报“不是 JSON 格式”。
        val text = resource("liucn-m.json")
        assertTrue(text.trimStart().startsWith("//"))
        val cfg = BoxConfigParser.parse(text)
        assertNull(cfg.error)
        assertTrue(cfg.sites.isNotEmpty())
        assertTrue(cfg.spider.isNotEmpty())
        // spider 是相对地址 ./fty.jar（按配置地址补全后才能下）
        val resolved = SpiderJarSpec.resolveUrl(
            SpiderJarSpec.split(cfg.spider)!!.url,
            "https://raw.liucn.cc/box/m.json",
        )
        assertEquals("https://raw.liucn.cc/box/fty.jar", resolved)
    }

    @Test
    fun inlineLeadingCommentsStripped() {
        val text = """
            // 这是注释行
            /* 块注释 */
            // 另一行注释
            {"sites":[{"key":"k1","name":"站1","type":1,"api":"https://example.com/api.php","searchable":1,"quickSearch":1}],"spider":"","parses":[],"lives":[]}
        """.trimIndent()
        val cfg = BoxConfigParser.parse(text)
        assertNull(cfg.error)
        assertEquals(1, cfg.sites.size)
        assertEquals("站1", cfg.sites[0].name)
    }

    @Test
    fun spiderFieldSplitFromUserConfig() {
        val cfg = BoxConfigParser.parse(resource("tv.json"))
        val spec = SpiderJarSpec.split(cfg.spider)!!
        // spider.jar.enc 是加密壳文件名（.enc），不是普通 jar
        assertTrue(spec.url.endsWith("spider.jar.enc?v=47"))
        assertEquals("94311f244ca340a7ee8a8d319eebd548", spec.md5)
    }
}
