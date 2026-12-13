package com.ayu.video

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress

/**
 * v1.0.23 drpy3 补全（quickjs-jvm + 本地 HttpServer，不碰真实站点）。
 * 覆盖：① export default + async 一级函数（await 同步宿主调用改写后跑通，
 * 返回影片数组）、② 一级函数只写 VODS 全局变量、③ 模板继承（对象形态 +
 * 模板名字符串 + 找不到模板报根因）、④ import/require 报错、
 * ⑤ 函数返回 Promise 报根因、⑥ lazy 函数、⑦ 二级函数（VOD 全局变量）、
 * ⑧ filters 进 homeContent + extend 替换地址模板 fy<key>。
 */
class Drpy3Test {

    private lateinit var server: HttpServer
    private lateinit var base: String
    private lateinit var cryptoJs: String
    private var lastListPath: String? = null

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        base = "http://127.0.0.1:${server.address.port}"
        cryptoJs = readCryptoJs()
        server.createContext("/") { ex ->
            val path = ex.requestURI.path
            val rawQuery = ex.requestURI.rawQuery ?: ""
            val (code, body, type) = when {
                path.startsWith("/list/") -> {
                    lastListPath = path
                    Triple(200, listHtml(), "text/html")
                }
                path.startsWith("/search") -> Triple(200, listHtml(), "text/html")
                path.startsWith("/detail/") -> Triple(200, detailHtml(), "text/html")
                else -> Triple(404, "not found: $path?$rawQuery", "text/plain")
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

    private fun listHtml(): String = """
        <html><body><ul class="list">
        <li><a href="/detail/1.html"><img src="/p/1.jpg"><span class="t">片一</span><em>2024</em></a></li>
        <li><a href="/detail/2.html"><img src="/p/2.jpg"><span class="t">片二</span><em>2023</em></a></li>
        </ul></body></html>
    """.trimIndent()

    private fun detailHtml(): String = """
        <html><body><h1 class="title">片一</h1><div class="desc">简介一</div>
        <div id="tabs"><a>线路一</a></div>
        <div id="eps"><li><a href="/play/1.m3u8">第1集</a></li></div>
        </body></html>
    """.trimIndent()

    private fun engineFor(script: String, key: String): JsEngine {
        val e = JsEngine(key, script, cryptoJs, OkHttpClient.Builder().build(), MemoryJsStore(), allowLocal = true)
        e.init()
        return e
    }

    private fun drpy3ListRule(extra: String = ""): String = """
        export default {
            title: '本地drpy3站',
            host: '$base',
            url: '/list/fyclass-fypage',
            detailUrl: '/detail/fyid.html',
            class_name: '电影&电视剧',
            class_url: '1&2',
            headers: {},
            timeout: 5000,
            searchable: 0,
            一级: async function(tid, pg) {
                var items = JSON.parse(pdfa(html, 'ul.list&&li'));
                var vods = [];
                for (var i = 0; i < items.length; i++) {
                    var t = pdfh(items[i], '.t&&Text');
                    var u = pd(items[i], 'a&&href');
                    vods.push({vod_id: u, vod_name: t, vod_pic: '', vod_remarks: ''});
                }
                return vods;
            }
            $extra
        };
    """.trimIndent()

    @Test
    fun exportDefault_asyncListFunction_returnsVods() {
        engineFor(drpy3ListRule(), "drpy3-list").use { e ->
            assertEquals("本地drpy3站", e.rule.title)
            assertTrue("一级" in e.rule.functionFields)
            val list = JSONObject(e.categoryContent("1", 1, false, emptyMap())).getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("片一", list.getJSONObject(0).optString("vod_name"))
            assertTrue(list.getJSONObject(0).optString("vod_id").contains("/detail/1.html"))
            assertEquals("片二", list.getJSONObject(1).optString("vod_name"))
        }
    }

    @Test
    fun asyncListFunction_awaitSyncHostCall_rewritten() {
        // 一级函数里 await req(...)：预处理把 await 去掉，req 是同步宿主函数，
        // 改写后照常跑通（探针已证实 QuickJS 不泵 Promise，await 留着会永远等不到）。
        val script = """
            export default {
                title: 'await站', host: '$base',
                url: '/list/fyclass-fypage',
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000,
                一级: async (tid, pg) => {
                    var h = await req(input);
                    var items = JSON.parse(pdfa(h, 'ul.list&&li'));
                    return items.map(function(it) {
                        return {vod_id: pd(it, 'a&&href'), vod_name: pdfh(it, '.t&&Text'), vod_pic: '', vod_remarks: ''};
                    });
                }
            };
        """.trimIndent()
        engineFor(script, "drpy3-await").use { e ->
            val list = JSONObject(e.categoryContent("1", 1, false, emptyMap())).getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("片一", list.getJSONObject(0).optString("vod_name"))
        }
    }

    @Test
    fun listFunction_writesVodsGlobal() {
        val script = """
            export default {
                title: 'VODS站', host: '$base',
                url: '/list/fyclass-fypage',
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000,
                一级: function(tid, pg) {
                    VODS = [{vod_id: '/detail/9.html', vod_name: '全局片', vod_pic: '', vod_remarks: '9分'}];
                }
            };
        """.trimIndent()
        engineFor(script, "drpy3-vods").use { e ->
            val list = JSONObject(e.categoryContent("1", 1, false, emptyMap())).getJSONArray("list")
            assertEquals(1, list.length())
            assertEquals("全局片", list.getJSONObject(0).optString("vod_name"))
        }
    }

    @Test
    fun templateObject_mergedOwnWins() {
        val script = """
            export default {
                模板: {
                    host: '$base',
                    headers: {'User-Agent': 'MOBILE_UA', 'X-Base': '1'},
                    url: '/list/fyclass-fypage',
                    一级: 'ul.list&&li;.t&&Text;img&&src;em&&Text;a&&href'
                },
                title: '模板站',
                headers: {'X-Base': '2'},
                class_name: '电影', class_url: '1',
                timeout: 5000
            };
        """.trimIndent()
        engineFor(script, "drpy3-tpl-obj").use { e ->
            // 模板的字段继承下来了，自己的字段优先
            assertEquals("模板站", e.rule.title)
            assertEquals("$base", e.rule.host)
            assertEquals("ul.list&&li;.t&&Text;img&&src;em&&Text;a&&href", e.rule.level1)
            // headers 按键合并：自己的 X-Base=2 优先，模板的 User-Agent 留下
            //（rule.headers 里是原始占位符 MOBILE_UA；真正发请求时用的
            // ruleHeaders 才把它展开成 Mozilla UA）
            assertEquals("2", e.rule.headers["X-Base"])
            assertEquals("MOBILE_UA", e.rule.headers["User-Agent"])
            val list = JSONObject(e.categoryContent("1", 1, false, emptyMap())).getJSONArray("list")
            assertEquals(2, list.length())
            assertEquals("片一", list.getJSONObject(0).optString("vod_name"))
        }
    }

    @Test
    fun templateByName_fromInFileCollection() {
        val script = """
            var 模板 = {
                base: {
                    host: '$base',
                    url: '/list/fyclass-fypage',
                    一级: 'ul.list&&li;.t&&Text;img&&src;em&&Text;a&&href'
                }
            };
            export default {
                title: '模板名站',
                模板: 'base',
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000
            };
        """.trimIndent()
        engineFor(script, "drpy3-tpl-name").use { e ->
            assertEquals("$base", e.rule.host)
            val list = JSONObject(e.categoryContent("1", 1, false, emptyMap())).getJSONArray("list")
            assertEquals(2, list.length())
        }
    }

    @Test
    fun templateMissing_reportsCause() {
        val script = """
            export default {
                title: '坏模板站',
                模板: '不存在的模板',
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000
            };
        """.trimIndent()
        try {
            engineFor(script, "drpy3-tpl-missing")
            fail("找不到模板时 init 应该抛错")
        } catch (e: Exception) {
            assertTrue("message=${e.message}", e.message?.contains("找不到模板") == true)
        }
    }

    @Test
    fun import_reportsCause() {
        val script = """
            import { foo } from './foo.js';
            export default { title: 'x', host: '$base', headers: {} };
        """.trimIndent()
        try {
            engineFor(script, "drpy3-import")
            fail("import 应该抛错")
        } catch (e: Exception) {
            assertTrue("message=${e.message}", e.message?.contains("import") == true)
        }
    }

    @Test
    fun listFunction_returnsPromise_reportsCause() {
        val script = """
            export default {
                title: 'Promise站', host: '$base',
                url: '/list/fyclass-fypage',
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000,
                一级: (tid, pg) => Promise.resolve([{vod_id: '1', vod_name: '片一'}])
            };
        """.trimIndent()
        engineFor(script, "drpy3-promise").use { e ->
            try {
                e.categoryContent("1", 1, false, emptyMap())
                fail("返回 Promise 时应该抛错")
            } catch (ex: Exception) {
                assertTrue("message=${ex.message}", ex.message?.contains("Promise") == true)
            }
        }
    }

    @Test
    fun lazyFunction_returnsUrl() {
        val script = """
            export default {
                title: 'lazy站', host: '$base',
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000,
                lazy: (input) => { return {parse: 0, url: input + '?play=1'}; }
            };
        """.trimIndent()
        engineFor(script, "drpy3-lazy").use { e ->
            val out = JSONObject(e.playerContent("", "/play/1.m3u8", emptyList()))
            assertEquals(0, out.optInt("parse"))
            assertEquals("/play/1.m3u8?play=1", out.optString("url"))
        }
    }

    @Test
    fun detailFunction_writesVodGlobals() {
        val script = """
            export default {
                title: '二级函数站', host: '$base',
                detailUrl: '/detail/fyid.html',
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000,
                二级: function(input) {
                    VOD = {vod_id: '1', vod_name: pdfh(html, 'h1.title&&Text'), vod_content: pdfh(html, 'div.desc&&Text')};
                    TABS = ['线路一'];
                    LISTS = [[ '第1集\$/play/1.m3u8' ]];
                }
            };
        """.trimIndent()
        engineFor(script, "drpy3-detail").use { e ->
            val item = JSONObject(e.detailContent(listOf("1"))).getJSONArray("list").getJSONObject(0)
            assertEquals("片一", item.optString("vod_name"))
            assertEquals("简介一", item.optString("vod_content"))
            assertEquals("线路一", item.optString("vod_play_from"))
            assertTrue(item.optString("vod_play_url").contains("/play/1.m3u8"))
        }
    }

    @Test
    fun searchFunction_calledNotLevel1() {
        // 搜索本身是函数：不能当成“没配搜索规则”复用一级，要调搜索函数。
        val script = """
            export default {
                title: '搜索函数站', host: '$base',
                url: '/list/fyclass-fypage',
                searchUrl: '/search?wd=**',
                searchable: 1,
                class_name: '电影', class_url: '1',
                headers: {}, timeout: 5000,
                一级: 'ul.list&&li;.t&&Text;img&&src;em&&Text;a&&href',
                搜索: function(key, pg) {
                    VODS = [{vod_id: '/detail/7.html', vod_name: '搜到片', vod_pic: '', vod_remarks: ''}];
                }
            };
        """.trimIndent()
        engineFor(script, "drpy3-search-fn").use { e ->
            val list = JSONObject(e.searchContent("片", false, 1)).getJSONArray("list")
            assertEquals(1, list.length())
            assertEquals("搜到片", list.getJSONObject(0).optString("vod_name"))
        }
    }

    @Test
    fun filters_homeContentIncludesFilters_extendReplacesPlaceholder() {
        val script = """
            export default {
                title: '筛选站', host: '$base',
                url: '/list/fyclass-fyarea-fypage',
                class_name: '电影&电视剧', class_url: '1&2',
                headers: {}, timeout: 5000,
                filter: {
                    "1": [{"key": "area", "name": "地区", "value": [{"n": "大陆", "v": "cn"}, {"n": "港台", "v": "hk"}]}],
                    "*": [{"key": "year", "name": "年份", "value": [{"n": "2024", "v": "2024"}]}]
                },
                一级: 'ul.list&&li;.t&&Text;img&&src;em&&Text;a&&href'
            };
        """.trimIndent()
        engineFor(script, "drpy3-filter").use { e ->
            val home = JSONObject(e.homeContent(true))
            assertTrue(home.has("filters"))
            val filters = home.getJSONObject("filters")
            assertEquals("地区", filters.getJSONArray("1").getJSONObject(0).optString("name"))
            // extend 值替换地址模板里的 fyarea
            lastListPath = null
            val list = JSONObject(
                e.categoryContent("1", 1, true, mapOf("area" to "cn")),
            ).getJSONArray("list")
            assertEquals(2, list.length())
            assertTrue("path=$lastListPath", lastListPath?.contains("cn") == true)
            assertTrue("path=$lastListPath", lastListPath?.contains("fyarea") == false)
        }
    }
}
