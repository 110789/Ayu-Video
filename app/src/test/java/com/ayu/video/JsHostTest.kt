package com.ayu.video

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.0.15 阶段 4：JsHost 纯 JVM 测试（规则解析、地址模板、jsoup 宿主函数、
 * JSONPath、算术求值器）。不依赖 QuickJS（QuickJS 走 JsEngineTest）。
 */
class JsHostTest {

    // ---------- 规则解析 ----------

    @Test
    fun parseRule_fieldsAndDefaults() {
        val rule = parseDrpyRule(
            """{"title":"测试站","host":"https://example.test","url":"/list/fyclass-fypage.html","searchable":1,"timeout":8000,"limit":20,"double":true}""",
        )
        assertEquals("测试站", rule.title)
        assertEquals("https://example.test", rule.host)
        assertEquals("/list/fyclass-fypage.html", rule.url)
        assertEquals(1, rule.searchable)
        assertEquals(8000, rule.timeout)
        assertEquals(20, rule.limit)
        assertTrue(rule.double)
        assertEquals(0, rule.quickSearch)
    }

    @Test
    fun parseRule_chineseTitleAlias() {
        val rule = parseDrpyRule("""{"标题":"中文站","host":"https://example.test"}""")
        assertEquals("中文站", rule.title)
    }

    @Test
    fun parseRule_level2ObjectKept() {
        val rule = parseDrpyRule(
            """{"host":"https://example.test","二级":{"title":"h1&&Text","tabs":"#tabs&&a","lists":"#list&&li"}}""",
        )
        assertTrue(rule.level2Obj != null)
        assertEquals("h1&&Text", rule.level2Obj!!.optString("title"))
    }

    @Test
    fun staticCategories_classNameAndUrlPaired() {
        val rule = parseDrpyRule(
            """{"host":"https://example.test","class_name":"电影&电视剧","class_url":"1&2"}""",
        )
        val cats = rule.staticCategories()
        assertEquals(2, cats.size)
        assertEquals("1", cats[0].id)
        assertEquals("电影", cats[0].name)
        assertEquals("2", cats[1].id)
    }

    @Test
    fun staticCategories_missingUrlFallsBackToName() {
        val rule = parseDrpyRule("""{"host":"https://example.test","class_name":"电影&综艺"}""")
        val cats = rule.staticCategories()
        assertEquals("电影", cats[0].id)
        assertEquals("综艺", cats[1].id)
    }

    // ---------- 地址模板 ----------

    @Test
    fun expandUrlTemplate_classAndPage() {
        val req = expandUrlTemplate("/vod/fyclass/fypage.html", "https://example.test", tid = "3", pg = 2)
        assertEquals("https://example.test/vod/3/2.html", req.url)
    }

    @Test
    fun expandUrlTemplate_bracketFirstPage() {
        // [..]：第 1 页用括号里的部分（再做 fypage 替换），翻页只用括号前。
        val first = expandUrlTemplate("/vod/list[fypage].html", "https://example.test", pg = 1)
        assertEquals("https://example.test/vod/list1.html", first.url)
        val later = expandUrlTemplate("/vod/list[fypage].html", "https://example.test", pg = 3)
        assertEquals("https://example.test/vod/list.html", later.url)
    }

    @Test
    fun expandUrlTemplate_parenthesizedArithmetic() {
        val req = expandUrlTemplate("/list/(fypage*10).html", "https://example.test", pg = 3)
        assertEquals("https://example.test/list/30.html", req.url)
    }

    @Test
    fun expandUrlTemplate_searchKeywordEncoded() {
        val req = expandUrlTemplate("/s?wd=**&p=fypage", "https://example.test", pg = 1, keyword = "测试 影片")
        assertTrue(req.url.contains("wd=%E6%B5%8B%E8%AF%95+%E5%BD%B1%E7%89%87"))
        assertTrue(req.url.endsWith("p=1"))
    }

    @Test
    fun expandUrlTemplate_postSuffix() {
        val req = expandUrlTemplate("/api/list;post", "https://example.test", tid = "5", pg = 1)
        assertEquals("POST", req.method)
        assertEquals("https://example.test/api/list", req.url)
    }

    @Test
    fun buildListUrl_starReturnsNull() {
        val rule = parseDrpyRule("""{"host":"https://example.test","url":"*"}""")
        assertNull(buildListUrl(rule, "1", 1))
    }

    @Test
    fun buildDetailUrl_fyid() {
        val rule = parseDrpyRule("""{"host":"https://example.test","detailUrl":"/detail/fyid.html"}""")
        assertEquals("https://example.test/detail/123.html", buildDetailUrl(rule, "123")?.url)
    }

    @Test
    fun resolveUa_placeholders() {
        assertTrue(resolveUa("PC_UA").contains("Windows"))
        assertTrue(resolveUa("MOBILE_UA").contains("Android"))
        assertEquals("Custom/1.0", resolveUa("Custom/1.0"))
    }

    // ---------- 算术求值器 ----------

    @Test
    fun evalArithmetic_basic() {
        assertEquals(30L, evalArithmetic("fypage*10", 3))
        assertEquals(4L, evalArithmetic("(fypage+1)*2", 1))
        assertEquals(2L, evalArithmetic("fypage/2", 5))
        assertNull(evalArithmetic("fypage/0", 5))
        assertNull(evalArithmetic("abc", 1))
    }

    // ---------- jsoup 宿主函数 ----------

    private val sampleHtml = """
        <html><body>
        <ul class="list">
          <li><a href="/v/1.html"><img src="/p/1.jpg"><span class="t">片名一</span></a><em>2024</em></li>
          <li><a href="/v/2.html"><img src="/p/2.jpg"><span class="t">片名二</span></a><em>2023</em></li>
        </ul>
        <h1 class="title">详情标题</h1>
        </body></html>
    """.trimIndent()

    @Test
    fun pdfh_bareTextReturnsFragmentText() {
        val item = JSONArray(JsoupHost.pdfa(sampleHtml, "ul.list&&li")).optString(0)
        assertEquals("片名一2024", JsoupHost.pdfh(item, "Text"))
    }

    @Test
    fun pdfa_selectsItems() {
        val arr = JSONArray(JsoupHost.pdfa(sampleHtml, "ul.list&&li"))
        assertEquals(2, arr.length())
        assertTrue(arr.optString(0).contains("片名一"))
    }

    @Test
    fun pdfh_textAndAttr() {
        val item = JSONArray(JsoupHost.pdfa(sampleHtml, "ul.list&&li")).optString(0)
        assertEquals("片名一", JsoupHost.pdfh(item, ".t&&Text"))
        assertEquals("/p/1.jpg", JsoupHost.pdfh(item, "img&&src"))
        assertEquals("详情标题", JsoupHost.pdfh(sampleHtml, "h1.title&&Text"))
    }

    @Test
    fun pd_resolvesRelativeUrl() {
        val item = JSONArray(JsoupHost.pdfa(sampleHtml, "ul.list&&li")).optString(0)
        assertEquals("https://example.test/v/1.html", JsoupHost.pd(item, "a&&href", "https://example.test"))
        assertEquals("https://example.test/p/1.jpg", JsoupHost.pd(item, "img&&src", "https://example.test"))
    }

    @Test
    fun pdfl_titleUrlPairs() {
        val arr = JSONArray(JsoupHost.pdfl(sampleHtml, "ul.list&&li", "https://example.test"))
        assertEquals(2, arr.length())
        val first = arr.getJSONObject(0)
        assertEquals("片名一", first.optString("title"))
        assertEquals("https://example.test/v/1.html", first.optString("url"))
    }

    @Test
    fun joinUrl_variants() {
        assertEquals("https://example.test/a/b.html", JsoupHost.joinUrl("https://example.test/x/", "/a/b.html"))
        assertEquals("https://other.test/c.html", JsoupHost.joinUrl("https://example.test", "https://other.test/c.html"))
        assertEquals("", JsoupHost.joinUrl("https://example.test", ""))
    }

    // ---------- JSONPath ----------

    private val sampleJson = """
        {"data":{"list":[{"id":"1","title":"A"},{"id":"2","title":"B"}],"total":2}}
    """.trimIndent()

    @Test
    fun pj_singleValue() {
        assertEquals("A", JsoupHost.pj(sampleJson, "$.data.list[0].title"))
        assertEquals("2", JsoupHost.pj(sampleJson, "$.data.total"))
    }

    @Test
    fun pjfa_array() {
        val arr = JSONArray(JsoupHost.pjfa(sampleJson, "$.data.list[*].title"))
        assertEquals(2, arr.length())
        assertEquals("B", arr.optString(1))
    }

    @Test
    fun jsonpath_recursiveDescent() {
        val out = JsoupHost.jsonpath(sampleJson, "$..title")
        val arr = JSONArray(out)
        assertEquals(2, arr.length())
    }

    @Test
    fun evalJsonPath_unsupportedFilterReturnsNull() {
        assertNull(evalJsonPath(JSONObject(sampleJson), "\$.data.list[?(@.id=='1')]"))
    }

    // ---------- 五段式 ----------

    @Test
    fun parseListRule_segments() {
        val five = parseListRule("ul.list&&li;.t&&Text;img&&src;em&&Text;a&&href", false)
        assertTrue(five != null)
        assertEquals("ul.list&&li", five!!.itemSel)
        assertEquals(".t&&Text", five.titleRule)
        assertEquals("a&&href", five.linkRule)
    }

    @Test
    fun parseListRule_doubleSixSegments() {
        val five = parseListRule("div.page&&div.box;ul&&li;.t&&Text;img&&src;em&&Text;a&&href", true)
        assertTrue(five != null)
        assertEquals("div.page&&div.box", five!!.containerSel)
        assertEquals("ul&&li", five.itemSel)
    }

    @Test
    fun parseListRule_jsonPrefix() {
        val five = parseListRule("json:\$.data.list;title;pic;remark;id", false)
        assertTrue(five != null)
        assertTrue(five!!.isJson)
        assertEquals("\$.data.list", five.jsonPath)
        assertEquals("title", five.titleRule)
    }

    @Test
    fun isJsSnippet_onlyJsPrefix() {
        assertTrue(isJsSnippet("js:let a=1;"))
        assertTrue(!isJsSnippet("ul&&li;.t&&Text"))
        assertTrue(!isJsSnippet("json:\$.list;title;pic;remark;id"))
    }

    // ---------- v1.0.23 drpy3：预处理 / 筛选 / extend（纯函数） ----------

    @Test
    fun preprocess_exportDefaultBecomesVarRule() {
        val out = preprocessDrpyScript("export default {\n title: 'x',\n host: 'https://a.com'\n};")
        assertTrue(out.startsWith("var rule = {"))
        assertTrue(!out.contains("export"))
    }

    @Test
    fun preprocess_exportConstRuleAndModuleExports() {
        assertTrue(preprocessDrpyScript("export const rule = {title: 'x'};").startsWith("var rule = {"))
        assertTrue(preprocessDrpyScript("module.exports = {title: 'x'};").startsWith("var rule = {"))
    }

    @Test
    fun preprocess_asyncAwaitRewritten() {
        val src = "var rule = {一级: async function(tid, pg) { var h = await req(input); return h; }};"
        val out = preprocessDrpyScript(src)
        assertTrue(out.contains("一级: function(tid, pg)"))
        assertTrue(out.contains("var h = req(input)"))
        assertTrue(!out.contains("async") && !out.contains("await"))
        // async 箭头函数与 async 方法也去掉 async
        assertTrue(preprocessDrpyScript("var f = async (a) => a;").contains("var f = (a) => a;"))
        assertTrue(preprocessDrpyScript("var o = {async foo() { return 1; }};").contains("foo() { return 1; }"))
        assertTrue(preprocessDrpyScript("var f = async x => x;").contains("var f = x => x;"))
    }

    @Test
    fun preprocess_stringsAndCommentsUntouched() {
        val src = "var s = \"await import\"; // await 注释\n/* async 注释 */ var t = `x \${await y} z`;"
        val out = preprocessDrpyScript(src)
        assertTrue(out.contains("\"await import\""))
        assertTrue(out.contains("// await 注释"))
        assertTrue(out.contains("/* async 注释 */"))
        // 模板字面量里的 ${} 表达式是代码：await 要改写
        assertTrue(out.contains("`x \${y} z`"))
    }

    @Test
    fun preprocess_asyncAsPropertyKept() {
        assertTrue(preprocessDrpyScript("var o = {async: true};").contains("{async: true}"))
        assertTrue(preprocessDrpyScript("var x = obj.await;").contains("obj.await"))
    }

    @Test
    fun preprocess_importRequireThrow() {
        try {
            preprocessDrpyScript("import foo from './foo.js'; var rule = {};")
            fail("import 应该抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("import") == true)
        }
        try {
            preprocessDrpyScript("var x = require('./foo.js');")
            fail("require 应该抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message?.contains("require") == true)
        }
        // import.meta 是普通标识符，不抛
        assertTrue(preprocessDrpyScript("var u = import.meta.url;").contains("import.meta.url"))
    }

    @Test
    fun parseDrpyFilters_tvboxShape() {
        val json = """{"1": [{"key": "area", "name": "地区", "value": [{"n": "大陆", "v": "cn"}, {"n": "港台", "v": "hk"}]}], "*": [{"key": "year", "name": "年份", "value": [{"n": "2024", "v": "2024"}]}]}"""
        val filters = parseDrpyFilters(json)
        assertEquals(2, filters.size)
        val g1 = filters["1"]!!.single()
        assertEquals("area", g1.key)
        assertEquals("地区", g1.name)
        assertEquals(listOf("大陆" to "cn", "港台" to "hk"), g1.values)
        assertEquals("year", filters["*"]!!.single().key)
        assertEquals(emptyMap<String, List<DrpyFilterGroup>>(), parseDrpyFilters("not json"))
        assertEquals(emptyMap<String, List<DrpyFilterGroup>>(), parseDrpyFilters(""))
        // 缺 key 的组跳过，不让整个筛选垮掉
        assertEquals(emptyMap<String, List<DrpyFilterGroup>>(), parseDrpyFilters("""{"1": [{"name": "无key", "value": []}]}"""))
    }

    // v1.0.27：homeContent 里的 filters 解析（UI 的筛选定义来源）与
    // 当前分类取组（tid 优先、'*' 通配兜底）。
    @Test
    fun parseHomeFilters_fromHomeJson() {
        val home = """{"class": [{"type_id": "1", "type_name": "电影"}], "filters": {"1": [{"key": "area", "name": "地区", "value": [{"n": "大陆", "v": "cn"}]}], "*": [{"key": "year", "name": "年份", "value": [{"n": "2024", "v": "2024"}]}]}}"""
        val filters = SpiderJson.parseHomeFilters(home)
        assertEquals(2, filters.size)
        assertEquals("area", filters["1"]!!.single().key)
        // 没有 filters 的 home 返回空（jar 蜘蛛就是这样）
        assertEquals(emptyMap<String, List<DrpyFilterGroup>>(), SpiderJson.parseHomeFilters("""{"class": []}"""))
        assertEquals(emptyMap<String, List<DrpyFilterGroup>>(), SpiderJson.parseHomeFilters("not json"))
    }

    @Test
    fun filtersForType_tidFirstStarFallback() {
        val filters = mapOf(
            "1" to listOf(DrpyFilterGroup("area", "地区", listOf("大陆" to "cn"))),
            "*" to listOf(DrpyFilterGroup("year", "年份", listOf("2024" to "2024"))),
        )
        assertEquals(listOf("area"), SpiderJson.filtersForType(filters, "1").map { it.key })
        assertEquals(listOf("year"), SpiderJson.filtersForType(filters, "2").map { it.key })
        assertEquals(listOf("year"), SpiderJson.filtersForType(filters, "").map { it.key })
        assertTrue(SpiderJson.filtersForType(emptyMap(), "1").isEmpty())
    }

    @Test
    fun parseDrpyRule_filtersAndFunctionFields() {
        val rule = parseDrpyRule(
            """{"title": "x", "filter": {"1": [{"key": "area", "name": "地区", "value": []}]}}""",
            listOf("一级", "lazy"),
        )
        assertTrue(rule.filtersJson.contains("area"))
        assertEquals(listOf("一级", "lazy"), rule.functionFields)
        val rule2 = parseDrpyRule("""{"title": "x", "筛选": {"*": []}}""")
        assertTrue(rule2.filtersJson.contains("*"))
    }

    @Test
    fun expandUrlTemplate_extendReplacesFyKey() {
        val req = expandUrlTemplate("/list/fyclass-fyarea-fypage", "https://a.com", tid = "1", pg = 2, extend = mapOf("area" to "cn"))
        assertEquals("https://a.com/list/1-cn-2", req.url)
        // extend 不带时占位符原样保留（调用方没传筛选就不替换）
        val req2 = expandUrlTemplate("/list/fyclass-fyarea-fypage", "https://a.com", tid = "1", pg = 2)
        assertTrue(req2.url.contains("fyarea"))
        // extend 键与标准占位符重名时标准占位符优先
        val req3 = expandUrlTemplate("/list/fyclass-fypage", "https://a.com", tid = "1", pg = 2, extend = mapOf("class" to "X"))
        assertEquals("https://a.com/list/1-2", req3.url)
    }
}
