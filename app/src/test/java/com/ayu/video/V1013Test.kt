package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.13 单元测试（纯 JVM）：
 * - BoxConfig 形态判定（kind/reason）：csp / js / py / json / xml / http4 /
 *   字符串 type "3" / 相对 api 补全；
 * - 字符串感知注释剥离（URL 里的 // 不动、行尾注释剥掉、未闭合块注释整段拒）；
 * - lives {group, url} fallback；
 * - v1.0.15：蜘蛛站 → 真实站映射表已删除（内置真实站地址，违反总约束），
 *   csp 站一律 NEEDS_JAR（ImportFormat.stateForSite）；
 * - Guard 挂钩状态文案（无包 = EncryptedCsj1；findPackage/decrypt 需
 *   Android Context + DexClassLoader，真机上验，不在 JVM 桩上跑）。
 */
class V1013Test {

    private val mixedConfig = """
        {
          "spider": "",
          "sites": [
            {"key": "j1", "name": "JSON站", "type": 1, "api": "https://example.com/api.php/provide/vod/"},
            {"key": "x1", "name": "XML站", "type": 0, "api": "https://example.com/api.php/provide/vod/at/xml/"},
            {"key": "c1", "name": "爬虫站", "type": 3, "api": "csp_Jisuzy"},
            {"key": "j2", "name": "JS站", "type": 3, "api": "https://example.com/drpy2.min.js"},
            {"key": "p1", "name": "PY站", "type": 3, "api": "py_cctv"},
            {"key": "h1", "name": "HTTP4站", "type": 4, "api": "https://example.com/js.php"},
            {"key": "s1", "name": "字符串type", "type": "3", "api": "csp_XPath"},
            {"key": "r1", "name": "相对站", "type": 1, "api": "api.php/provide/vod/"}
          ],
          "parses": [], "lives": []
        }
    """.trimIndent()

    @Test
    fun siteKindsAreClassified() {
        // v1.0.61：py 站的可用性跟“Python 蜘蛛”开关走——先显式开，保证确定性。
        AppSettings.setPyEnabled(true)
        val cfg = BoxConfigParser.parse(mixedConfig, "https://example.com/dir/tv.json")
        assertNull(cfg.error)
        assertEquals(8, cfg.sites.size)
        val byKey = cfg.sites.associateBy { it.key }
        assertEquals("json", byKey["j1"]!!.kind)
        assertEquals("xml", byKey["x1"]!!.kind)
        assertEquals("csp", byKey["c1"]!!.kind)
        assertEquals("js", byKey["j2"]!!.kind)
        assertEquals("py", byKey["p1"]!!.kind)
        assertEquals("http4", byKey["h1"]!!.kind)
        // 字符串 type "3" → 爬虫，不再被误标成可用
        assertEquals("csp", byKey["s1"]!!.kind)
        assertEquals(3, byKey["s1"]!!.type)
        // 相对 api 按配置地址补全
        assertEquals("https://example.com/dir/api.php/provide/vod/", byKey["r1"]!!.api)
        assertEquals("json", byKey["r1"]!!.kind)
        // 可用性：json/xml/http4/相对 json 可用；csp/js 不可用；
        // py 开关开时可用、关时不可用（v1.0.61 起支持 Python 蜘蛛）。
        assertTrue(byKey["j1"]!!.usable)
        assertTrue(byKey["x1"]!!.usable)
        assertTrue(byKey["h1"]!!.usable)
        assertTrue(byKey["r1"]!!.usable)
        assertTrue(byKey["p1"]!!.usable)
        assertEquals("", byKey["p1"]!!.reason)
        assertFalse(byKey["c1"]!!.usable)
        assertFalse(byKey["j2"]!!.usable)
        assertFalse(byKey["s1"]!!.usable)
        // 原因要能说明白，不许是空串或“类找不到”
        assertTrue(byKey["j2"]!!.reason.contains("JS"))
        assertTrue(byKey["c1"]!!.reason.contains("蜘蛛"))
        // 开关关时 py 站不可用，原因点名设置项。
        AppSettings.setPyEnabled(false)
        try {
            val cfgOff = BoxConfigParser.parse(mixedConfig, "https://example.com/dir/tv.json")
            val p1Off = cfgOff.sites.first { it.key == "p1" }
            assertFalse(p1Off.usable)
            assertTrue(p1Off.reason.contains("Python 蜘蛛"))
        } finally {
            AppSettings.setPyEnabled(true)
        }
    }

    @Test
    fun commentStrippingIsStringAware() {
        // URL 里的 // 与转义 \" 不能动；行尾 // 注释与块注释要剥掉。
        val text = """
            // 首行注释
            {
              "spider": "",
              "sites": [
                {"key": "a", "name": "A\"站", "type": 1, "api": "https://example.com/api.php/provide/vod/"}, // 行尾注释
                {"key": "b", "name": "B站", "type": 3, "api": "csp_XPath"} /* 块注释 */
              ]
            }
        """.trimIndent()
        val cfg = BoxConfigParser.parse(text)
        assertNull(cfg.error)
        assertEquals(2, cfg.sites.size)
        assertEquals("https://example.com/api.php/provide/vod/", cfg.sites[0].api)
        assertEquals("A\"站", cfg.sites[0].name)
        // 未闭合块注释：整段不可信，报 error，不静默丢站
        val bad = BoxConfigParser.parse("{ /* 未闭合 ")
        assertTrue(bad.error!!.contains("注释"))
        assertEquals(0, bad.sites.size)
    }

    @Test
    fun livesGroupUrlFallback() {
        val text = """
            {"spider": "", "sites": [],
             "lives": [{"group": "央视", "url": "https://example.com/cctv.m3u"},
                       {"name": "卫视", "url": "https://example.com/ws.m3u"}]}
        """.trimIndent()
        val cfg = BoxConfigParser.parse(text)
        assertNull(cfg.error)
        assertEquals(2, cfg.lives.size)
        assertEquals("央视", cfg.lives[0].name)
        assertEquals(1, cfg.lives[0].channels.size)
        assertTrue(cfg.lives[0].channels[0].urls[0].endsWith("cctv.m3u"))
        assertEquals("卫视", cfg.lives[1].name)
    }

    @Test
    fun cspSitesAreNoLongerMapped() {
        // v1.0.15：蜘蛛站 → 真实站映射表已删除（内置真实站地址，违反总约束）；
        // csp 站一律按爬虫落库，状态 NEEDS_JAR，等蜘蛛 jar 加载。
        // v1.0.61：py 站的导入状态跟“Python 蜘蛛”开关走（开时 AVAILABLE）。
        AppSettings.setPyEnabled(true)
        val cfg = BoxConfigParser.parse(mixedConfig)
        val csp = cfg.sites.first { it.key == "c1" }
        assertEquals(ImportSiteState.NEEDS_JAR, ImportFormat.stateForSite(csp.kind, csp.usable, csp.reason, ""))
        assertTrue(ImportFormat.reasonForSite(csp.kind, csp.usable, csp.reason, "").contains("蜘蛛 jar"))
        val js = cfg.sites.first { it.key == "j2" }
        assertEquals(ImportSiteState.NEEDS_JS, ImportFormat.stateForSite(js.kind, js.usable, js.reason, ""))
        val py = cfg.sites.first { it.key == "p1" }
        assertEquals(ImportSiteState.AVAILABLE, ImportFormat.stateForSite(py.kind, py.usable, py.reason, ""))
        val json = cfg.sites.first { it.key == "j1" }
        assertEquals(ImportSiteState.AVAILABLE, ImportFormat.stateForSite(json.kind, json.usable, json.reason, ""))
        // 开关关时 py 站回到 UNSUPPORTED，原因点名设置项。
        AppSettings.setPyEnabled(false)
        try {
            val cfgOff = BoxConfigParser.parse(mixedConfig)
            val pyOff = cfgOff.sites.first { it.key == "p1" }
            assertEquals(ImportSiteState.UNSUPPORTED, ImportFormat.stateForSite(pyOff.kind, pyOff.usable, pyOff.reason, ""))
            assertTrue(ImportFormat.reasonForSite(pyOff.kind, pyOff.usable, pyOff.reason, "").contains("Python 蜘蛛"))
        } finally {
            AppSettings.setPyEnabled(true)
        }
    }

    @Test
    fun guardHookStatusTextsAreHonest() {
        val enc = SpiderJarLoader.statusText(SpiderJarLoader.JarStatus.EncryptedCsj1)
        assertTrue(enc.contains("CSJ1"))
        assertTrue(enc.contains("GuardDecryptHook"))
        val js = SpiderJarLoader.statusText(
            SpiderJarLoader.JarStatus.UnsupportedEngine("该站是 JS 蜘蛛（drpy），需要 JS 引擎，本 App 暂不支持"),
        )
        assertTrue(js.contains("JS 蜘蛛"))
        // CSJ1 / ZIP 魔数
        assertTrue(SpiderJarSpec.isCsj1("CSJ1xxxx".toByteArray()))
        assertFalse(SpiderJarSpec.isCsj1("PK\u0003\u0004xxxx".toByteArray()))
        assertTrue(SpiderJarSpec.isZip(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertFalse(SpiderJarSpec.isZip("CSJ1".toByteArray()))
        assertEquals(
            "com.github.catvod.spider.Jisuzy",
            SpiderJarSpec.classNameFor("csp_Jisuzy"),
        )
    }
}
