package com.ayu.video

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress

/**
 * v1.0.15 阶段 4：JsEngine 端到端测试（quickjs-jvm + 本地 HttpServer）。
 * 两个模拟规则，全部地址都是 127.0.0.1 本地模拟接口，不碰真实站点：
 * - JSON-API 规则：json: 一级/推荐/搜索 + js: 二级 + lazy；
 * - HTML 规则：class_parse 动态分类 + 五段式一级 + 二级对象形态。
 * 验分类/推荐/搜索/详情/播放全链路 + 宿主函数（req/pdfh/CryptoJS/md5）。
 */
class JsEngineTest {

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
            val (code, body, type) = when {
                path == "/" -> Triple(200, homeJson(), "application/json")
                path.startsWith("/list/") -> Triple(200, listJson(), "application/json")
                path.startsWith("/search") -> Triple(200, searchJson(ex.requestURI.rawQuery ?: ""), "application/json")
                path.startsWith("/detail/") -> Triple(200, detailJson(), "application/json")
                path.startsWith("/html") -> Triple(200, htmlPage(path), "text/html")
                path.startsWith("/play/") -> Triple(200, "#EXTM3U\n#EXT-X-VERSION:3\n", "application/x-mpegURL")
                else -> Triple(404, "not found", "text/plain")
            }
            val bytes = body.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.set("Content-Type", "$type; charset=utf-8")
            ex.sendResponseHeaders(code, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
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

    private fun htmlPage(path: String): String {
        val cats = """<div class="cats"><a href="/html/list/1">电影</a><a href="/html/list/2">电视剧</a></div>"""
        val list = """
            <ul class="list">
              <li><a href="/html/detail/201"><img src="/p/201.jpg"><span class="t">网页影片一</span><em>2024</em></a></li>
              <li><a href="/html/detail/202"><img src="/p/202.jpg"><span class="t">网页影片二</span><em>2023</em></a></li>
            </ul>
        """.trimIndent()
        val detail = """
            <h1 class="title">网页影片一</h1>
            <div class="poster"><img src="/p/201.jpg"></div>
            <div class="desc">网页详情简介</div>
            <div id="tabs"><a>线路A</a><a>线路B</a></div>
            <div id="eps"><ul><li><a href="$base/play/201-1.m3u8">第1集</a></li><li><a href="$base/play/201-2.m3u8">第2集</a></li></ul></div>
        """.trimIndent()
        return when {
            path == "/html" -> "<html><body>$cats$list</body></html>"
            path.startsWith("/html/list/") -> "<html><body>$list</body></html>"
            path.startsWith("/html/detail/") -> "<html><body>$detail</body></html>"
            else -> "<html><body></body></html>"
        }
    }

    // ---------- 模拟规则 ----------

    private fun jsonApiRule(): String = """
        var rule = {
            title: '本地JSON站',
            host: '$base',
            homeUrl: '$base/',
            url: '/list/fyclass-fypage',
            searchUrl: '/search?wd=**&page=fypage',
            detailUrl: '/detail/fyid.html',
            class_name: '电影&电视剧',
            class_url: '1&2',
            headers: {'User-Agent': 'MOBILE_UA'},
            timeout: 5000,
            searchable: 1,
            推荐: 'json:$.data.list;title;pic;remark;id',
            一级: 'json:$.data.list;title;pic;remark;id',
            搜索: '*',
            二级: 'js:let j = JSON.parse(html); let d = j.data; VOD = {vod_id: d.id, vod_name: d.title, vod_pic: d.pic, vod_remarks: d.remark, vod_content: d.desc}; TABS = d.tabs; LISTS = d.lists;',
            lazy: 'js:input = {parse: 0, url: input};'
        };
    """.trimIndent()

    private fun htmlRule(): String = """
        var rule = {
            title: '本地HTML站',
            host: '$base',
            homeUrl: '$base/html',
            url: '/html/list/fyclass-fypage',
            searchUrl: '/html/search?wd=**&page=fypage',
            class_parse: 'div.cats&&a;Text;a&&href',
            headers: {},
            timeout: 5000,
            searchable: 0,
            一级: 'ul.list&&li;.t&&Text;img&&src;em&&Text;a&&href',
            二级: {title: 'h1.title&&Text', img: 'div.poster&&img&&src', desc: 'div.desc&&Text', content: 'div.desc&&Text', tabs: '#tabs&&a', lists: '#eps&&li'}
        };
    """.trimIndent()

    private fun engineFor(script: String, key: String): JsEngine {
        val e = JsEngine(key, script, cryptoJs, OkHttpClient.Builder().build(), MemoryJsStore(), allowLocal = true)
        e.init()
        return e
    }

    // ---------- JSON-API 规则全链路 ----------

    @Test
    fun jsonApi_homeContent_staticCategories() {
        engineFor(jsonApiRule(), "json-api").use { e ->
            val home = JSONObject(e.homeContent(true))
            val cls = home.getJSONArray("class")
            assertEquals(2, cls.length())
            assertEquals("电影", cls.getJSONObject(0).optString("type_name"))
            assertEquals("1", cls.getJSONObject(0).optString("type_id"))
        }
    }

    @Test
    fun jsonApi_homeVideoContent_recommend() {
        engineFor(jsonApiRule(), "json-api").use { e ->
            val list = JSONObject(e.homeVideoContent()).getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("推荐一", list.getJSONObject(0).optString("vod_name"))
            assertEquals("h1", list.getJSONObject(0).optString("vod_id"))
        }
    }

    @Test
    fun jsonApi_categoryContent_jsonList() {
        engineFor(jsonApiRule(), "json-api").use { e ->
            val page = JSONObject(e.categoryContent("1", 1, false, emptyMap()))
            val list = page.getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("影片甲", list.getJSONObject(0).optString("vod_name"))
            assertEquals("101", list.getJSONObject(0).optString("vod_id"))
            assertEquals("$base/p/101.jpg", list.getJSONObject(0).optString("vod_pic"))
            assertEquals(1, page.optInt("page"))
        }
    }

    @Test
    fun jsonApi_searchContent_reusesLevel1() {
        engineFor(jsonApiRule(), "json-api").use { e ->
            val page = JSONObject(e.searchContent("甲", true, 1))
            val list = page.getJSONArray("list")
            assertEquals(1, list.length())
            assertEquals("影片甲", list.getJSONObject(0).optString("vod_name"))
        }
    }

    @Test
    fun jsonApi_detailContent_jsSecondary() {
        engineFor(jsonApiRule(), "json-api").use { e ->
            val detail = JSONObject(e.detailContent(listOf("101"))).getJSONArray("list").getJSONObject(0)
            assertEquals("影片甲", detail.optString("vod_name"))
            assertEquals("一部测试影片", detail.optString("vod_content"))
            assertEquals("线路一\$\$\$线路二", detail.optString("vod_play_from"))
            val playUrl = detail.optString("vod_play_url")
            assertTrue(playUrl.contains("第1集\$$base/play/1.m3u8"))
            assertTrue(playUrl.contains("\$\$\$"))
        }
    }

    @Test
    fun jsonApi_playerContent_lazyObject() {
        engineFor(jsonApiRule(), "json-api").use { e ->
            val play = JSONObject(e.playerContent("线路一", "$base/play/1.m3u8", emptyList()))
            assertEquals(0, play.optInt("parse"))
            assertEquals("$base/play/1.m3u8", play.optString("url"))
        }
    }

    @Test
    fun jsonApi_hostFunctions_cryptoJsAndMd5() {
        // 宿主函数：CryptoJS AES 往返 + md5，与 node 实测一致。
        val script = """
            var rule = {title: '宿主函数站', host: '$base', url: '/list/fyclass-fypage',
                一级: 'json:$.data.list;title;pic;remark;id'};
            var _enc = CryptoJS.AES.encrypt('hello', 'key123').toString();
            var _dec = CryptoJS.AES.decrypt(_enc, 'key123').toString(CryptoJS.enc.Utf8);
            if (_dec !== 'hello') throw new Error('CryptoJS AES 往返失败: ' + _dec);
            if (md5('abc') !== '900150983cd24fb0d6963f7d28e17f72') throw new Error('md5 失败');
            if (CryptoJS.MD5('abc').toString() !== '900150983cd24fb0d6963f7d28e17f72') throw new Error('CryptoJS.MD5 失败');
            if (base64.encode('test') !== 'dGVzdA==') throw new Error('base64 失败');
        """.trimIndent()
        engineFor(script, "host-fns").use { e ->
            assertEquals("宿主函数站", e.rule.title)
        }
    }

    @Test
    fun jsonApi_hostFunctions_reqAndPdfh() {
        // req + pdfh 走真实本地 HTTP：脚本在 init 后的调用里取页并解析。
        val script = """
            var rule = {title: '请求站', host: '$base', url: '/html/list/fyclass-fypage',
                一级: 'js:let h = req(input); let items = JSON.parse(pdfa(h, "ul.list&&li")); VODS = items.map(function(it){ return {vod_id: pd(it, "a&&href"), vod_name: pdfh(it, ".t&&Text"), vod_pic: pd(it, "img&&src"), vod_remarks: pdfh(it, "em&&Text")}; });'};
        """.trimIndent()
        engineFor(script, "req-fns").use { e ->
            val page = JSONObject(e.categoryContent("1", 1, false, emptyMap()))
            val list = page.getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("网页影片一", list.getJSONObject(0).optString("vod_name"))
            assertEquals("$base/html/detail/201", list.getJSONObject(0).optString("vod_id"))
        }
    }

    // ---------- HTML 规则全链路 ----------

    @Test
    fun html_homeContent_classParse() {
        engineFor(htmlRule(), "html-site").use { e ->
            val home = JSONObject(e.homeContent(true))
            val cls = home.getJSONArray("class")
            assertEquals(2, cls.length())
            assertEquals("电影", cls.getJSONObject(0).optString("type_name"))
            assertEquals("$base/html/list/1", cls.getJSONObject(0).optString("type_id"))
        }
    }

    @Test
    fun html_categoryContent_segments() {
        engineFor(htmlRule(), "html-site").use { e ->
            val page = JSONObject(e.categoryContent("/html/list/1", 1, false, emptyMap()))
            val list = page.getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("网页影片一", list.getJSONObject(0).optString("vod_name"))
            assertEquals("$base/html/detail/201", list.getJSONObject(0).optString("vod_id"))
        }
    }

    @Test
    fun html_detailContent_objectForm() {
        engineFor(htmlRule(), "html-site").use { e ->
            val detail = JSONObject(e.detailContent(listOf("$base/html/detail/201"))).getJSONArray("list").getJSONObject(0)
            assertEquals("网页影片一", detail.optString("vod_name"))
            assertEquals("网页详情简介", detail.optString("vod_content"))
            assertEquals("线路A\$\$\$线路B", detail.optString("vod_play_from"))
            val playUrl = detail.optString("vod_play_url")
            assertTrue(playUrl.contains("第1集\$$base/play/201-1.m3u8"))
            assertTrue(playUrl.contains("第2集\$$base/play/201-2.m3u8"))
        }
    }

    @Test
    fun html_playerContent_noLazyReturnsId() {
        engineFor(htmlRule(), "html-site").use { e ->
            val play = JSONObject(e.playerContent("线路A", "$base/play/201-1.m3u8", emptyList()))
            assertEquals(0, play.optInt("parse"))
            assertEquals("$base/play/201-1.m3u8", play.optString("url"))
        }
    }

    @Test
    fun html_searchNotSupported_throws() {
        engineFor(htmlRule(), "html-site").use { e ->
            try {
                e.searchContent("甲", true, 1)
                throw AssertionError("searchable=0 的站搜索应抛错")
            } catch (ex: IllegalStateException) {
                assertTrue(ex.message!!.contains("不支持搜索"))
            }
        }
    }

    // ---------- 失败路径 ----------

    @Test
    fun init_missingRule_throws() {
        try {
            engineFor("var x = 1;", "bad-rule").use { }
            throw AssertionError("没有 var rule 的脚本应抛错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("var rule"))
        }
    }

    @Test
    fun categoryContent_missingLevel1_throws() {
        val script = "var rule = {title: '空站', host: '$base', url: '/list/fyclass-fypage'};"
        engineFor(script, "empty-rule").use { e ->
            try {
                e.categoryContent("1", 1, false, emptyMap())
                throw AssertionError("没有 一级 规则应抛错")
            } catch (ex: IllegalStateException) {
                assertTrue(ex.message!!.contains("一级"))
            }
        }
    }

    @Test
    fun detailContent_starReturnsDirectEpisode() {
        val script = "var rule = {title: '直连站', host: '$base', url: '/list/fyclass-fypage', 二级: '*'};"
        engineFor(script, "star-rule").use { e ->
            val detail = JSONObject(e.detailContent(listOf("$base/play/9.m3u8|片名|${base}/p/9.jpg")))
                .getJSONArray("list").getJSONObject(0)
            assertEquals("片名", detail.optString("vod_name"))
            assertEquals("第1集\$$base/play/9.m3u8", detail.optString("vod_play_url"))
        }
    }
}
