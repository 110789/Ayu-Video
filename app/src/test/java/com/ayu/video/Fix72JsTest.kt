package com.ayu.video

import com.github.catvod.Proxy
import com.github.catvod.utils.Dialog
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress

/**
 * v1.0.72 JS 蜘蛛补全（JS-1～JS-8）的单测。
 *
 * 覆盖：JS-1 形态判定与分流（顶层函数 / class extends Spider /
 * export default class 三种函数式形态走全链路，Promise.all 报明确错）、
 * JS-2 Cookie 作用域与 UA、JS-4 proxyUrl/danmakuUrl/functionalProxy、
 * JS-5 cached/peek/clearCache/local、JS-6 会话隔离/sleep/流式/streamBody/
 * WebSocket、JS-7 console/sha256/aes/evalJs/JsStore 64KB 抛错、
 * JS-8 跨文件 import（预处理层 + drpy 引擎层）、drpy 回归。
 * JS-3 dialog/openWeb：通道由另一路实现员 G 搭建，本版只留明确抛错的
 * 占位（测占位报错文案，不测通道本身）。
 * 全部地址都是 127.0.0.1 本地模拟接口，不碰真实站点。
 */
class Fix72JsTest {

    private lateinit var server: HttpServer
    private lateinit var base: String
    private lateinit var cryptoJs: String

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        base = "http://127.0.0.1:${server.address.port}"
        cryptoJs = readCryptoJs()
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            when {
                path == "/stream" -> {
                    val bytes = "hello-stream-content".toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                path == "/echo" -> {
                    val body = ex.requestBody.readAllBytes()
                    ex.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
                    ex.sendResponseHeaders(200, body.size.toLong())
                    ex.responseBody.use { it.write(body) }
                }
                path == "/setcookie" -> {
                    val bytes = "ok".toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
                    ex.responseHeaders.set("Set-Cookie", "s1=abc; Path=/")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                path == "/whoami" -> {
                    val cookie = ex.requestHeaders.getFirst("Cookie") ?: ""
                    val bytes = cookie.toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    val (code, body, type) = when {
                        path == "/" -> Triple(200, homeJson(), "application/json")
                        path.startsWith("/list/") -> Triple(200, listJson(), "application/json")
                        path.startsWith("/search") -> Triple(200, searchJson(ex.requestURI.rawQuery ?: ""), "application/json")
                        path.startsWith("/detail/") -> Triple(200, detailJson(), "application/json")
                        else -> Triple(404, "not found", "text/plain")
                    }
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    ex.responseHeaders.set("Content-Type", "$type; charset=utf-8")
                    ex.sendResponseHeaders(code, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
        }
        server.executor = null
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun readCryptoJs(): String {
        val candidates = listOf(
            File("src/main/assets/js-host/crypto-js.js"),
            File("app/src/main/assets/js-host/crypto-js.js"),
        )
        val f = candidates.firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到 crypto-js.js（工作目录=${File(".").absolutePath}）")
        return f.readText()
    }

    // ---------- 模拟接口数据 ----------

    private fun homeJson() = JSONObject().put(
        "data", JSONObject().put(
            "list", JSONArray().apply {
                put(JSONObject().put("id", "h1").put("title", "推荐一").put("pic", "$base/p/h1.jpg").put("remark", "2024"))
                put(JSONObject().put("id", "h2").put("title", "推荐二").put("pic", "$base/p/h2.jpg").put("remark", "2023"))
            },
        ),
    ).toString()

    private fun listJson() = JSONObject().put(
        "data", JSONObject().put(
            "list", JSONArray().apply {
                put(JSONObject().put("id", "101").put("title", "影片甲").put("pic", "$base/p/101.jpg").put("remark", "完结"))
                put(JSONObject().put("id", "102").put("title", "影片乙").put("pic", "$base/p/102.jpg").put("remark", "连载"))
            },
        ),
    ).toString()

    private fun searchJson(query: String): String {
        val kw = query.substringAfter("wd=", "").substringBefore("&")
        val decoded = java.net.URLDecoder.decode(kw, "UTF-8")
        return JSONObject().put(
            "data", JSONObject().put(
                "list", JSONArray().apply {
                    if (decoded.contains("甲")) {
                        put(JSONObject().put("id", "101").put("title", "影片甲").put("pic", "$base/p/101.jpg").put("remark", "完结"))
                    }
                },
            ),
        ).toString()
    }

    private fun detailJson() = JSONObject().put(
        "data", JSONObject()
            .put("id", "101").put("title", "影片甲").put("pic", "$base/p/101.jpg")
            .put("remark", "完结").put("desc", "一部测试影片")
            .put("tabs", JSONArray().apply { put("线路一"); put("线路二") })
            .put(
                "lists", JSONArray().apply {
                    put(JSONArray().apply { put("第1集\$$base/play/1.m3u8"); put("第2集\$$base/play/2.m3u8") })
                    put(JSONArray().apply { put("第1集\$$base/play/1.m3u8") })
                },
            ),
    ).toString()

    // ---------- 引擎构造 ----------

    private fun engineFor(
        script: String,
        key: String,
        extend: String = "",
        importResolver: ((String) -> String?)? = null,
        cookieJar: JsCookieJar = MemoryJsCookieJar(),
        cookieScopeHost: String = "",
        dialogProvider: JsDialogProvider? = null,
    ): JsEngine {
        val e = JsEngine(
            key, script, cryptoJs, OkHttpClient.Builder().build(), MemoryJsStore(),
            allowLocal = true, importResolver = importResolver,
            cookieJar = cookieJar, cookieScopeHost = cookieScopeHost,
            dialogProvider = dialogProvider,
        )
        e.init(extend)
        return e
    }

    private fun bridgeFor(scope: String = ""): JsBridgeState = JsBridgeState(
        siteKey = "t",
        store = MemoryJsStore(),
        cookieJar = MemoryJsCookieJar(),
        cookieScopeHost = { scope },
        jsEval = { "" },
    )

    /** 断言抛错且文案含指定片段（JS 侧抛的 Error 经 Cash 包成 QuickJsException，类型不固定，只认文案）。 */
    private fun assertThrowsWith(fragment: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            assertTrue("异常文案应含 [$fragment]，实际：${e.message}", (e.message ?: "").contains(fragment))
            return
        }
        fail("应抛错（含 [$fragment]），但没抛")
    }

    // ---------- 函数式脚本（JS-1 端到端） ----------

    private fun plainFunctionScript(): String = """
        function getJson(url) { return JSON.parse(req(url, {})); }
        var seenExt = '';
        function init(extend) { seenExt = extend; }
        async function homeContent(filter) {
            var j = await getJson('$base/');
            var cats = [];
            var list = j.data.list;
            for (var i = 0; i < list.length; i++) cats.push({type_id: list[i].id, type_name: list[i].title});
            return {class: cats, ext: seenExt};
        }
        async function homeVideoContent() {
            var j = await getJson('$base/');
            var vods = [];
            var list = j.data.list;
            for (var i = 0; i < list.length; i++) vods.push({vod_id: list[i].id, vod_name: list[i].title, vod_pic: list[i].pic, vod_remarks: list[i].remark});
            return {list: vods};
        }
        async function categoryContent(tid, pg, filter, extend) {
            var j = await getJson('$base/list/' + tid + '?pg=' + pg);
            var vods = [];
            var list = j.data.list;
            for (var i = 0; i < list.length; i++) vods.push({vod_id: list[i].id, vod_name: list[i].title, vod_pic: list[i].pic, vod_remarks: list[i].remark});
            return {list: vods, page: pg, pagecount: 1};
        }
        async function detailContent(ids) {
            var j = await getJson('$base/detail/' + ids[0] + '.html');
            var d = j.data;
            return {list: [{vod_id: d.id, vod_name: d.title, vod_pic: d.pic, vod_remarks: d.remark, vod_content: d.desc}]};
        }
        async function searchContent(key, quick, pg) {
            var j = await getJson('$base/search?wd=' + encodeURIComponent(key) + '&page=' + pg);
            var vods = [];
            var list = j.data.list;
            for (var i = 0; i < list.length; i++) vods.push({vod_id: list[i].id, vod_name: list[i].title, vod_pic: list[i].pic, vod_remarks: list[i].remark});
            return {list: vods, page: pg, pagecount: 1};
        }
        async function playerContent(flag, id, vipFlags) {
            return {parse: 0, url: id, header: {}, playUrl: ''};
        }
    """.trimIndent()

    private fun classFormScript(): String = """
        class MySpider extends Spider {
            async homeContent(filter) {
                var r = await this.net.req('$base/', {});
                var j = JSON.parse(r.content);
                var cats = [];
                var list = j.data.list;
                for (var i = 0; i < list.length; i++) cats.push({type_id: list[i].id, type_name: list[i].title});
                return {class: cats};
            }
            async detailContent(ids) {
                var r = await this.net.req('$base/detail/' + ids[0] + '.html', {});
                var d = JSON.parse(r.content).data;
                return {list: [{vod_id: d.id, vod_name: d.title}]};
            }
        }
    """.trimIndent()

    private fun exportDefaultClassScript(): String = """
        class MySpider extends Spider {
            async homeContent(filter) {
                var j = JSON.parse(req('$base/', {}));
                var cats = [];
                var list = j.data.list;
                for (var i = 0; i < list.length; i++) cats.push({type_id: list[i].id, type_name: list[i].title});
                return {class: cats};
            }
        }
        export default MySpider;
    """.trimIndent()

    // ---------- drpy 规则（回归 + JS-8 引擎层） ----------

    private fun drpyRule(
        level2: String = "'js:let j = JSON.parse(html); let d = j.data; VOD = {vod_id: d.id, vod_name: d.title, vod_pic: d.pic, vod_remarks: d.remark, vod_content: d.desc}; TABS = d.tabs; LISTS = d.lists;'",
        lazy: String = "'js:input = {parse: 0, url: input};'",
    ): String = """
        var rule = {
            title: '本地JSON站',
            host: '$base',
            homeUrl: '$base/',
            url: '/list/fyclass-fypage',
            searchUrl: '/search?wd=**&page=fypage',
            detailUrl: '/detail/fyid.html',
            class_name: '电影&电视剧',
            class_url: '1&2',
            headers: {},
            timeout: 5000,
            searchable: 1,
            推荐: 'json:$.data.list;title;pic;remark;id',
            一级: 'json:$.data.list;title;pic;remark;id',
            搜索: '*',
            二级: $level2,
            lazy: $lazy
        };
    """.trimIndent()

    // ===================== JS-1：形态判定与预处理 =====================

    @Test
    fun js1_detectJsSpiderForm_threeStates() {
        assertEquals(JsSpiderForm.DRPY, detectJsSpiderForm("var rule = {title: 't'};"))
        assertEquals(JsSpiderForm.DRPY, detectJsSpiderForm("export default {title: 't'};"))
        // v1.0.72 审查 JS-1：对象字面量里写 Spider 方法 = 函数式蜘蛛，
        // 不再被 drpy 正则截走（以前这里断言 DRPY，homeContent 只回空分类）。
        assertEquals(JsSpiderForm.FUNCTIONAL, detectJsSpiderForm("module.exports = {homeContent: function(){}};"))
        assertEquals(JsSpiderForm.FUNCTIONAL, detectJsSpiderForm("export default { homeContent() { return {class: []}; } };"))
        assertEquals(JsSpiderForm.FUNCTIONAL, detectJsSpiderForm("var rule = { categoryContent: function(tid, pg) { return {list: []}; } };"))
        // 有 drpy 强标记（host/class_parse）时仍走 drpy，不抢：
        assertEquals(JsSpiderForm.DRPY, detectJsSpiderForm("var rule = {title: 't', host: 'https://x/', class_parse: 'div', homeContent: function(){}};"))
        assertEquals(JsSpiderForm.FUNCTIONAL, detectJsSpiderForm("async function homeContent(filter) { return {class: []}; }"))
        assertEquals(JsSpiderForm.FUNCTIONAL, detectJsSpiderForm("function categoryContent(tid, pg) { return {list: []}; }"))
        assertEquals(JsSpiderForm.FUNCTIONAL, detectJsSpiderForm("class MySpider extends Spider { homeContent() { return {}; } }"))
        assertEquals(JsSpiderForm.FUNCTIONAL, detectJsSpiderForm("export default class extends Spider { homeContent() { return {}; } }"))
        assertEquals(JsSpiderForm.UNKNOWN, detectJsSpiderForm("var x = 1; console.log(x);"))
        // 字符串/注释里的 Spider 方法名不算（代码感知扫描）：
        assertEquals(JsSpiderForm.UNKNOWN, detectJsSpiderForm("var s = 'function homeContent() {}'; // class X extends Spider"))
    }

    @Test
    fun js8_resolveJsImports_inlinesImportAndRequire() {
        val resolver: (String) -> String? = { spec ->
            when (spec) {
                "./util.js" -> "export function helper() { return 'ok'; }"
                "./other.js" -> "module.exports = {v: 42};"
                else -> null
            }
        }
        val main = """
            import {helper} from './util.js';
            var u = require('./other.js');
            var rule = {title: helper()};
        """.trimIndent()
        val out = resolveJsImports(main, resolver)
        assertFalse("import 语句应被拼入替代", out.contains("from './util.js'"))
        assertFalse("require 语句应被拼入替代", out.contains("require('./other.js')"))
        assertTrue("util 内容应拼入", out.contains("function helper()"))
        assertTrue("other 内容应拼入", out.contains("__jsModuleExports"))
        assertTrue("rule 本体应保留", out.contains("var rule"))
    }

    @Test
    fun js8_resolveJsImports_builtinModulesDroppedWithoutResolver() {
        val counting: (String) -> String? = { throw IllegalStateException("内置模块不应走解析器：$it") }
        val out = resolveJsImports(
            "import * as entry from 'assets://js/lib/spider.js';\nimport {net} from './net.js';\nvar rule = {};",
            counting,
        )
        assertFalse("内置模块 import 应丢弃", out.contains("spider.js"))
        assertFalse("相对路径的 ./net.js 是内置别名，应丢弃", out.contains("./net.js"))
        assertTrue("rule 本体应保留", out.contains("var rule"))
    }

    @Test
    fun js8_resolveJsImports_noResolverThrows() {
        assertThrowsWith("import") {
            resolveJsImports("import {a} from './x.js';\nvar rule = {};", null)
        }
        assertThrowsWith("require") {
            resolveJsImports("var a = require('./x.js');", null)
        }
    }

    @Test
    fun js8_resolveJsImports_missingFileThrows() {
        assertThrowsWith("import") {
            resolveJsImports("import {a} from './gone.js';\nvar rule = {};", { null })
        }
    }

    @Test
    fun js8_resolveJsImports_circularImportInlinedOnce() {
        val resolver: (String) -> String? = { spec ->
            when (spec) {
                "./a.js" -> "import './b.js';\nfunction aFn() { return 1; }"
                "./b.js" -> "import './a.js';\nfunction bFn() { return 2; }"
                else -> null
            }
        }
        val out = resolveJsImports("import './a.js';\nvar rule = {};", resolver)
        assertEquals("循环 import 应只拼一次 aFn", 1, out.split("function aFn").size - 1)
        assertEquals("循环 import 应只拼一次 bFn", 1, out.split("function bFn").size - 1)
    }

    @Test
    fun js8_resolveJsImports_deepChainThrows() {
        val files = (0..6).associate { i -> "./f$i.js" to "import './f${i + 1}.js';\nvar v$i = $i;" }
        val resolver: (String) -> String? = { spec -> files[spec] }
        assertThrowsWith("import") {
            resolveJsImports("import './f0.js';\nvar rule = {};", resolver)
        }
    }

    @Test
    fun js1_preprocessFunctionalScript_stripsAsyncAwaitAndCapturesClass() {
        val plain = "async function homeContent(filter) { var r = await req('http://x/', {}); return r; }"
        val stripped = preprocessFunctionalScript(plain, null)
        assertFalse("async 应被剥离", stripped.contains("async"))
        assertFalse("await 应被剥离", stripped.contains("await"))
        assertTrue("函数声明应保留", stripped.contains("function homeContent(filter)"))
        val cls = "class MySpider extends Spider { async homeContent(filter) { var r = await this.net.req('http://x/', {}); return r; } }"
        val strippedCls = preprocessFunctionalScript(cls, null)
        assertFalse("类方法里的 async 应被剥离", strippedCls.contains("async"))
        assertFalse("类方法里的 await 应被剥离", strippedCls.contains("await"))
        assertTrue("顶层 class 应被捕获成 __FunctionalSpiderClass", strippedCls.contains("__FunctionalSpiderClass"))
    }

    @Test
    fun js8_preprocessDrpyScriptWithImports_exportPrefixStripped() {
        val out = preprocessDrpyScriptWithImports(
            "export var x = 1;\nexport function f() { return x; }\nvar rule = {title: 't'};",
            null,
        )
        assertFalse("export 前缀应去掉", out.contains("export "))
        assertTrue("var 声明应保留", out.contains("var x = 1;"))
        assertTrue("函数声明应保留", out.contains("function f()"))
    }

    // ===================== JS-1：函数式端到端 =====================

    @Test
    fun js1_functional_plainFunctions_fullFlow() {
        engineFor(plainFunctionScript(), "fix72-fn", extend = "hello-ext").use { e ->
            assertTrue("顶层函数形态应进函数式模式", e.functionalMode)
            val home = JSONObject(e.homeContent(true))
            val cls = home.getJSONArray("class")
            assertEquals(2, cls.length())
            assertEquals("推荐一", cls.getJSONObject(0).optString("type_name"))
            assertEquals("h1", cls.getJSONObject(0).optString("type_id"))
            assertEquals("init(extend) 应收到 extend", "hello-ext", home.optString("ext"))
            val rec = JSONObject(e.homeVideoContent()).getJSONArray("list")
            assertEquals(2, rec.length())
            assertEquals("推荐一", rec.getJSONObject(0).optString("vod_name"))
            val page = JSONObject(e.categoryContent("1", 1, false, emptyMap()))
            val list = page.getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("影片甲", list.getJSONObject(0).optString("vod_name"))
            assertEquals("101", list.getJSONObject(0).optString("vod_id"))
            val detail = JSONObject(e.detailContent(listOf("101"))).getJSONArray("list")
            assertEquals(1, detail.length())
            assertEquals("影片甲", detail.getJSONObject(0).optString("vod_name"))
            val search = JSONObject(e.searchContent("甲", false, 1)).getJSONArray("list")
            assertEquals(1, search.length())
            assertEquals("影片甲", search.getJSONObject(0).optString("vod_name"))
            val player = JSONObject(e.playerContent("线路一", "$base/play/1.m3u8", emptyList()))
            assertEquals("$base/play/1.m3u8", player.optString("url"))
            assertEquals(0, player.optInt("parse"))
        }
    }

    @Test
    fun js1_functional_classForm_netReq() {
        engineFor(classFormScript(), "fix72-class").use { e ->
            assertTrue("class extends Spider 应进函数式模式", e.functionalMode)
            val home = JSONObject(e.homeContent(false))
            assertEquals(2, home.getJSONArray("class").length())
            assertEquals("推荐一", home.getJSONArray("class").getJSONObject(0).optString("type_name"))
            val detail = JSONObject(e.detailContent(listOf("101"))).getJSONArray("list")
            assertEquals("影片甲", detail.getJSONObject(0).optString("vod_name"))
        }
    }

    @Test
    fun js1_functional_exportDefaultClass() {
        engineFor(exportDefaultClassScript(), "fix72-export").use { e ->
            assertTrue("export default class 应进函数式模式", e.functionalMode)
            val home = JSONObject(e.homeContent(false))
            assertEquals(2, home.getJSONArray("class").length())
            assertEquals("推荐二", home.getJSONArray("class").getJSONObject(1).optString("type_name"))
        }
    }

    // v1.0.72 审查 JS-1：对象字面量蜘蛛端到端——以前 detect 把它判成
    // drpy，homeContent 只回空分类；现在应进函数式模式并返回真实分类。
    @Test
    fun js1_functional_objectLiteral_fullFlow() {
        val script = """
            export default {
                homeContent(filter) {
                    return {class: [{type_id: 'o1', type_name: '对象一'}, {type_id: 'o2', type_name: '对象二'}]};
                },
                homeVideoContent() {
                    return {list: [{vod_id: '201', vod_name: '对象影片', vod_pic: '', vod_remarks: ''}]};
                },
                categoryContent(tid, pg, filter, extend) {
                    return {list: [{vod_id: '201', vod_name: '对象影片', vod_pic: '', vod_remarks: ''}], page: pg, pagecount: 1};
                }
            };
        """.trimIndent()
        engineFor(script, "fix72-obj").use { e ->
            assertTrue("对象字面量蜘蛛应进函数式模式", e.functionalMode)
            val home = JSONObject(e.homeContent(false))
            assertEquals(2, home.getJSONArray("class").length())
            assertEquals("对象一", home.getJSONArray("class").getJSONObject(0).optString("type_name"))
            val rec = JSONObject(e.homeVideoContent()).getJSONArray("list")
            assertEquals(1, rec.length())
            assertEquals("对象影片", rec.getJSONObject(0).optString("vod_name"))
        }
        // module.exports 对象字面量同款：
        val script2 = """
            module.exports = {
                homeContent: function(filter) {
                    return {class: [{type_id: 'm1', type_name: '模块一'}]};
                }
            };
        """.trimIndent()
        engineFor(script2, "fix72-obj2").use { e ->
            assertTrue("module.exports 对象字面量应进函数式模式", e.functionalMode)
            assertEquals("模块一", JSONObject(e.homeContent(false)).getJSONArray("class").getJSONObject(0).optString("type_name"))
        }
    }

    @Test
    fun js1_functional_promiseAll_reportsClearError() {
        val script = """
            async function homeContent(filter) {
                var r = await Promise.all([req('$base/', {})]);
                return {class: []};
            }
        """.trimIndent()
        engineFor(script, "fix72-promise").use { e ->
            // 原型结论：真 Promise/async 运行时做不了；Promise.all 形态
            // 在调用时报明确错误，不静默返回空。
            assertThrowsWith("Promise") { e.homeContent(false) }
        }
    }

    @Test
    fun js1_functional_proxyReturnsArray() {
        val script = """
            async function homeContent(filter) { return {class: []}; }
            function proxy(params) { return [200, 'text/plain', 'hello-proxy', {}]; }
        """.trimIndent()
        engineFor(script, "fix72-proxy").use { e ->
            val arr = e.functionalProxy(mapOf("a" to "b"))
                ?: throw AssertionError("函数式 proxy 应返回数组")
            assertEquals(200, arr[0])
            assertEquals("text/plain", arr[1])
            assertEquals("hello-proxy", arr[2])
        }
    }

    // ===================== JS-3：dialog / openWeb（G 的 DialogHost 通道） =====================

    /** 记下收到的 options、跑一遍回调、返回定好的结果（模拟 DialogHost.show 的行为）。 */
    private class CapturingDialogProvider(
        var result: JSONObject? = null,
        var throwError: Exception? = null,
    ) : JsDialogProvider {
        var seenOptions: String? = null
        var seenEvent: JSONObject? = null
        var seenPatch: JSONObject? = null

        override fun show(optionsJson: String, callback: Dialog.Callback?): JSONObject? {
            seenOptions = optionsJson
            throwError?.let { throw it }
            if (callback != null) {
                val event = JSONObject().put("button", "go").put("values", JSONObject().put("q", "1"))
                seenEvent = event
                seenPatch = callback.onAction(event)
            }
            return result
        }
    }

    @Test
    fun js3_dialog_returnsResultObject() {
        val provider = CapturingDialogProvider(
            result = JSONObject().put("button", "ok").put("values", JSONObject().put("name", "x")),
        )
        val script = """
            async function homeContent(filter) {
                var r = await dialog({title: 't', message: 'm'});
                return {class: [], button: r.button, name: r.values.name};
            }
        """.trimIndent()
        engineFor(script, "fix72-dialog", dialogProvider = provider).use { e ->
            val home = JSONObject(e.homeContent(false))
            assertEquals("ok", home.optString("button"))
            assertEquals("x", home.optString("name"))
            assertTrue("options JSON 应原样传给 Dialog.show", (provider.seenOptions ?: "").contains("\"title\":\"t\""))
        }
    }

    @Test
    fun js3_dialog_cancelReturnsNull() {
        val provider = CapturingDialogProvider(result = null)
        val script = """
            async function homeContent(filter) {
                var r = await dialog({title: 't'});
                return {class: [], cancelled: r === null};
            }
        """.trimIndent()
        engineFor(script, "fix72-dialog-cancel", dialogProvider = provider).use { e ->
            assertTrue(JSONObject(e.homeContent(false)).optBoolean("cancelled"))
        }
    }

    @Test
    fun js3_dialog_callbackRoundTrip() {
        val provider = CapturingDialogProvider(
            result = JSONObject().put("button", "go").put("values", JSONObject()),
        )
        val script = """
            var __lastEvent = null;
            async function homeContent(filter) {
                var r = await dialog({title: 't', buttons: [{id: 'go', label: 'Go', close: false}]}, function(e) {
                    __lastEvent = e;
                    return {values: {q: 'patched'}};
                });
                return {class: [], button: r.button, evButton: __lastEvent ? __lastEvent.button : ''};
            }
        """.trimIndent()
        engineFor(script, "fix72-dialog-cb", dialogProvider = provider).use { e ->
            val home = JSONObject(e.homeContent(false))
            assertEquals("go", home.optString("button"))
            assertEquals("JS 回调应收到 DialogHost 发来的事件", "go", home.optString("evButton"))
            assertEquals("go", provider.seenEvent?.optString("button"))
            assertEquals("patched", provider.seenPatch?.optJSONObject("values")?.optString("q"))
        }
    }

    @Test
    fun js3_dialog_providerErrorSurfaces() {
        val provider = CapturingDialogProvider(throwError = IllegalArgumentException("bad options"))
        val script = """
            async function homeContent(filter) {
                var r = await dialog({title: 't'});
                return {class: []};
            }
        """.trimIndent()
        engineFor(script, "fix72-dialog-err", dialogProvider = provider).use { e ->
            // DialogHost 解析失败时 future 以 IllegalArgumentException 完成，
            // Dialog.show 把真实 cause 原样抛给蜘蛛（不包一层）。
            assertThrowsWith("bad options") { e.homeContent(false) }
        }
    }

    @Test
    fun js3_dialog_functionalSpiderThisDialog() {
        val provider = CapturingDialogProvider(
            result = JSONObject().put("button", "ok").put("values", JSONObject()),
        )
        val script = """
            class S extends Spider {
                async homeContent(filter) {
                    var r = await this.dialog({title: 't'});
                    return {class: [], button: r ? r.button : 'none'};
                }
            }
        """.trimIndent()
        engineFor(script, "fix72-dialog-fn", dialogProvider = provider).use { e ->
            assertTrue("class 形态应进函数式模式", e.functionalMode)
            assertEquals("ok", JSONObject(e.homeContent(false)).optString("button"))
        }
    }

    @Test
    fun js3_openWeb_viaFakeBackend() {
        val outcomes = ArrayDeque<ChallengeVerifier.VerifyOutcome>()
        outcomes.add(ChallengeVerifier.VerifyOutcome.Success)
        outcomes.add(ChallengeVerifier.VerifyOutcome.Cancelled)
        outcomes.add(ChallengeVerifier.VerifyOutcome.Failed("no webview"))
        val fake = object : ChallengeVerifyBackend {
            override suspend fun verify(url: String, siteKey: String): ChallengeVerifier.VerifyOutcome =
                outcomes.removeFirst()
        }
        ChallengeVerifier.backend = fake
        try {
            val b = bridgeFor()
            assertEquals("验证通过应返回 true", "true", b.openWeb("https://example.com/x"))
            assertEquals("用户取消应返回 false", "false", b.openWeb("https://example.com/y"))
            assertThrowsWith("no webview") { b.openWeb("https://example.com/z") }
            assertThrowsWith("openWeb") { b.openWeb("not-a-url") }
        } finally {
            ChallengeVerifier.backend = null
        }
    }

    // ===================== JS-8：drpy 跨文件（引擎层） =====================

    @Test
    fun js8_drpy_importUsedByLazy() {
        val main = """
            import {playUrl} from './util.js';
            ${drpyRule(lazy = "'js:input = playUrl(input);'")}
        """.trimIndent()
        val resolver: (String) -> String? = { spec ->
            if (spec == "./util.js") "export function playUrl(u){ return {parse: 0, url: 'played://' + u}; }" else null
        }
        engineFor(main, "fix72-js8", importResolver = resolver).use { e ->
            assertFalse("带 import 的 drpy 仍走 drpy 路", e.functionalMode)
            val player = JSONObject(e.playerContent("线路一", "v1", emptyList()))
            assertEquals("played://v1", player.optString("url"))
        }
    }

    // ===================== drpy 回归（JS-1 分流不能弄坏旧路） =====================

    @Test
    fun drpy_regression_fullFlow() {
        engineFor(drpyRule(), "fix72-drpy").use { e ->
            assertFalse("var rule 应走 drpy 路", e.functionalMode)
            val home = JSONObject(e.homeContent(true))
            assertEquals(2, home.getJSONArray("class").length())
            assertEquals("电影", home.getJSONArray("class").getJSONObject(0).optString("type_name"))
            val rec = JSONObject(e.homeVideoContent()).getJSONArray("list")
            assertEquals(2, rec.length())
            assertEquals("推荐一", rec.getJSONObject(0).optString("vod_name"))
            val page = JSONObject(e.categoryContent("1", 1, false, emptyMap()))
            assertEquals(2, page.getJSONArray("list").length())
            assertEquals("影片甲", page.getJSONArray("list").getJSONObject(0).optString("vod_name"))
            val detail = JSONObject(e.detailContent(listOf("101"))).getJSONArray("list")
            assertEquals("影片甲", detail.getJSONObject(0).optString("vod_name"))
            val search = JSONObject(e.searchContent("甲", false, 1)).getJSONArray("list")
            assertEquals(1, search.length())
            val player = JSONObject(e.playerContent("线路一", "v1", emptyList()))
            assertEquals("v1", player.optString("url"))
        }
    }

    // ===================== JS-2：Cookie / UA =====================

    @Test
    fun js2_cookieJarRoundTripAndScope() {
        val b = bridgeFor(scope = "example.com")
        assertEquals("本站 Cookie 应写成功", "true", b.setCookie("http://example.com/a", "a=1", ""))
        assertEquals("本站 Cookie 应读回", "a=1", b.getCookie("http://example.com/b", ""))
        assertEquals("子域写 Cookie 应放行", "true", b.setCookie("http://sub.example.com/a", "b=2", ""))
        assertTrue("子域 Cookie 应读回", b.getCookie("http://sub.example.com/b", "").contains("b=2"))
        assertEquals("跨站写 Cookie 应拒绝", "false", b.setCookie("http://evil.com/a", "x=1", ""))
        assertEquals("跨站 Cookie 不应读到", "", b.getCookie("http://evil.com/", ""))
        assertEquals("UA 应为 MacCms.UA", MacCms.UA, b.getUserAgent())
        // 作用域为空时不限（JsEval 形态）：
        val open = bridgeFor(scope = "")
        assertEquals("true", open.setCookie("http://any.example/a", "z=9", ""))
        assertEquals("z=9", open.getCookie("http://any.example/b", ""))
    }

    @Test
    fun js2_engineCookieScopeFromRuleHost() {
        // drpy 规则 host 是 127.0.0.1：同站写读放行，跨站写拒绝。
        val rule = drpyRule(lazy = "'js:var ok = setCookie(\"http://127.0.0.1:9/x\", \"a=1\"); var got = getCookie(\"http://127.0.0.1:9/y\"); var bad = setCookie(\"http://evil.example/x\", \"b=2\"); input = {parse: 0, url: ok + \":\" + got + \":\" + bad};'")
        engineFor(rule, "fix72-cookie").use { e ->
            val player = JSONObject(e.playerContent("线路一", "v1", emptyList()))
            assertEquals("true:a=1:false", player.optString("url"))
        }
    }

    // ===================== JS-4：proxyUrl / danmaku =====================

    @Test
    fun js4_proxyUrlAndDanmaku() {
        Proxy.set(18080)
        try {
            val b = bridgeFor()
            val url = b.proxyUrl("""{"foo":"bar","x":"1"}""", "true")
            assertTrue("proxyUrl 应含 do=js 路由：$url", url.contains("do=js"))
            assertTrue("proxyUrl 应含本站 key：$url", url.contains("siteKey=t"))
            assertTrue("proxyUrl 应含透传参数：$url", url.contains("foo=bar"))
            assertTrue("proxyUrl 应走本地代理端口：$url", url.contains("18080"))
            assertThrowsWith("proxyUrl") { b.proxyUrl("""{"do":"py"}""", "true") }
            assertEquals("spider://t/123", b.danmakuUrl("123"))
            assertEquals("true", b.emitDanmaku("123", "{}"))
            assertThrowsWith("danmakuUrl") { b.danmakuUrl("") }
        } finally {
            Proxy.set(-1)
        }
    }

    // ===================== JS-5：cached / peek / clearCache / local =====================

    @Test
    fun js5_cachedLoaderRunsOnceAndLocal() {
        val script = """
            var calls = 0;
            async function homeContent(filter) {
                var v = cached('fix72-k1', {}, function() { calls++; return 'hello'; });
                return {class: [], cachedValue: v, calls: calls};
            }
        """.trimIndent()
        engineFor(script, "fix72-cached").use { e ->
            val first = JSONObject(e.homeContent(false))
            assertEquals("hello", first.optString("cachedValue"))
            assertEquals(1, first.optInt("calls"))
            val second = JSONObject(e.homeContent(false))
            assertEquals("第二次应命中缓存、不再调 loader", 1, second.optInt("calls"))
            assertEquals("hello", second.optString("cachedValue"))
        }
    }

    @Test
    fun js5_bridgeCacheAndLocalOps() {
        val b = bridgeFor()
        assertEquals("true", b.cachePut("k1", "v1", "{}"))
        val peeked = JSONObject(b.cachePeek("k1"))
        assertTrue(peeked.optBoolean("found"))
        assertEquals("v1", peeked.optString("value"))
        assertEquals("probe 应命中", "v1", b.cacheProbe("k1", "{}"))
        assertEquals("未命中 probe 应为空", "", b.cacheProbe("missing", "{}"))
        assertEquals("true", b.cacheClear("k1"))
        assertFalse(JSONObject(b.cachePeek("k1")).optBoolean("found"))
        assertEquals("true", b.cacheClear(""))
        assertEquals("lv", JSONObject(b.localOp("set", "lk", "lv")).optString("value"))
        assertEquals("lv", JSONObject(b.localOp("get", "lk", "")).optString("value"))
        assertTrue(JSONObject(b.localOp("delete", "lk", "")).isNull("value"))
        assertTrue(JSONObject(b.localOp("get", "lk", "")).isNull("value"))
        assertTrue(JSONObject(b.localOp("bogus", "k", "")).has("error"))
    }

    // ===================== JS-6：会话 / sleep / 流式 / WebSocket =====================

    @Test
    fun js6_sessionCookieIsolation() {
        val script = """
            async function homeContent(filter) {
                var s = session();
                await req('$base/setcookie', {netId: parseInt(s)});
                var who = JSON.parse(reqMeta('$base/whoami', {netId: parseInt(s)})).content;
                var c = getCookie('$base/whoami', s);
                var who2 = JSON.parse(reqMeta('$base/whoami', {})).content;
                closeSession(s);
                return {class: [], who: who, cookie: c, who2: who2};
            }
        """.trimIndent()
        engineFor(script, "fix72-session").use { e ->
            val home = JSONObject(e.homeContent(false))
            assertEquals("会话内第二次请求应带上会话 Cookie", "s1=abc", home.optString("who"))
            assertEquals("s1=abc", home.optString("cookie"))
            assertEquals("不用会话的请求不应带上会话 Cookie", "", home.optString("who2"))
        }
    }

    @Test
    fun js6_sleepStreamAndSocket() {
        val b = bridgeFor()
        assertEquals("", b.sleep("0", ""))
        assertEquals("", b.sleep("5", ""))
        assertThrowsWith("sleep") { b.sleep("-1", "") }
        // 流式：openStream → streamRead（base64）→ EOF 空串 → streamClose。
        val meta = JSONObject(b.openStream("$base/stream", "{}"))
        assertEquals(200, meta.optInt("code"))
        val token = meta.optString("stream")
        assertEquals("s1", token)
        val chunk = java.util.Base64.getDecoder().decode(b.streamRead(token, "100"))
        assertEquals("hello-stream-content", String(chunk, Charsets.UTF_8))
        assertEquals("流尽应返回空串", "", b.streamRead(token, "100"))
        assertEquals("true", b.streamClose(token))
        assertEquals("重复关闭应返回 false", "false", b.streamClose(token))
        assertThrowsWith("流不存在") { b.streamRead(token, "100") }
        // 未知 id 的 socket 操作不抛、返回 false/空串：
        assertEquals("false", b.socketSend("w999", "hi", ""))
        assertEquals("", b.socketPoll("w999"))
        assertEquals("false", b.socketClose("w999", "false"))
        assertEquals("false", b.closeSession("999"))
    }

    @Test
    fun js6_streamBodyCreateAndReqBodyStream() {
        val script = """
            async function homeContent(filter) {
                var b = streamBody('ping-body');
                var echoed = JSON.parse(reqMeta('$base/echo', {method: 'POST', bodyStream: b.token})).content;
                return {class: [], echoed: echoed};
            }
        """.trimIndent()
        engineFor(script, "fix72-streambody").use { e ->
            val home = JSONObject(e.homeContent(false))
            assertEquals("ping-body", home.optString("echoed"))
        }
        val b = bridgeFor()
        assertThrowsWith("base64") { b.streamBodyCreate("!!!not-base64!!!") }
    }

    @Test
    fun js6_socketConnectBadUrlReportsError() {
        val b = bridgeFor()
        assertThrowsWith("URL") { b.socketConnect("not-a-url", "{}") }
    }

    // ===================== JS-7：console / 裸函数 / evalJs / JsStore =====================

    @Test
    fun js7_consoleSha256AesEvalJs() {
        assertEquals("ok", JsEval.eval("console.log('hi'); 'ok'"))
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            JsEval.eval("sha256('abc')"),
        )
        assertEquals("900150983cd24fb0d6963f7d28e17f72", JsEval.eval("md5X('abc')"))
        assertEquals(
            "hello",
            JsEval.eval("var c = aesX('AES/CBC/PKCS5Padding', true, 'hello', false, 'key12345', 'iv123456', true); aesX('AES/CBC/PKCS5Padding', false, c, true, 'key12345', 'iv123456', false)"),
        )
        assertEquals("3", JsEval.eval("evalJs('1+2', {})"))
        assertEquals("""{"a":1}""", JsEval.eval("evalJs('({a:1})', {})"))
    }

    // v1.0.72 审查：JS-7 的抛错改回静默拒写（见 JsEngine.kt 注释）——
    // 抛错不是 JS-5/JS-7 机制必需的，且会炸掉 drpy 主路的整次调用；
    // 本断言与 Audit47SourcesTest 两个旧用例一致：超限静默拒写、旧值保留。
    @Test
    fun js7_jsStoreOversizeSilentlyRejected() {
        val store = MemoryJsStore()
        store.set("k", "small")
        store.set("k", "x".repeat(65 * 1024))
        assertEquals("small", store.get("k"))
        store.set("big", "x".repeat(65 * 1024))
        assertNull(store.get("big"))
    }
}
