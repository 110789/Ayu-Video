package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.39 JS 插件修复（纯 JVM）：
 * - isJsApi 只认 drpy:// 或 .js 结尾：api 里带 drpy 子串但不是 .js
 *   的站不再误判成 JS 蜘蛛（旧 contains("drpy") 会把 jar 蜘蛛/普通
 *   接口误判，开了 JS 扩展反而走 JsSpider 解析不了）；
 * - isPlausibleScript 只拦 HTML 报错页（首字符 '<'）与空内容，
 *   drpy3 的 export default {...} 不含 rule 一词也不误杀。
 */
class JsSpiderFixTest {

    @Test
    fun isJsApi_acceptsDrpyProtocolAndJsSuffix() {
        assertTrue(BoxConfigParser.isJsApi("drpy://local"))
        assertTrue(BoxConfigParser.isJsApi("https://example.com/drpy2.min.js"))
        assertTrue(BoxConfigParser.isJsApi("https://example.com/rule.js?v=1"))
        assertTrue(BoxConfigParser.isJsApi("https://example.com/a.JS"))
    }

    @Test
    fun isJsApi_rejectsDrpySubstringWithoutJsSuffix() {
        // 旧判定 contains("drpy") 会把这条误判成 JS 蜘蛛。
        assertFalse(BoxConfigParser.isJsApi("https://example.com/drpy/api"))
        assertFalse(BoxConfigParser.isJsApi("https://example.com/api?x=drpy"))
        assertFalse(BoxConfigParser.isJsApi("csp_XPath"))
        assertFalse(BoxConfigParser.isJsApi("https://example.com/api.php/provide/vod/"))
        assertFalse(BoxConfigParser.isJsApi(""))
    }

    @Test
    fun siteKindFor_drpySubstringApiIsNotJs() {
        assertEquals("http", BoxConfigParser.siteKindFor(3, "https://example.com/drpy/api"))
        assertEquals("js", BoxConfigParser.siteKindFor(3, "https://example.com/drpy2.min.js"))
        assertEquals("js", BoxConfigParser.siteKindFor(3, "drpy://local"))
        assertEquals("csp", BoxConfigParser.siteKindFor(3, "csp_XPath"))
    }

    @Test
    fun isPlausibleScript_rejectsHtmlErrorPageAndEmpty() {
        assertFalse(JsSpider.isPlausibleScript(""))
        assertFalse(JsSpider.isPlausibleScript("   "))
        assertFalse(JsSpider.isPlausibleScript("<!DOCTYPE html><html><body>404</body></html>"))
        assertFalse(JsSpider.isPlausibleScript("<html><head></head></html>"))
        assertFalse(JsSpider.isPlausibleScript("\n  <div>error</div>"))
    }

    @Test
    fun isPlausibleScript_acceptsDrpy2AndDrpy3Scripts() {
        assertTrue(JsSpider.isPlausibleScript("var rule = {title: 'test'};"))
        assertTrue(JsSpider.isPlausibleScript("export default {title: 'test', home: () => {}}"))
        assertTrue(JsSpider.isPlausibleScript("\n  var rule={};"))
    }
}
