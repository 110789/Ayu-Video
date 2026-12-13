package com.ayu.video

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress

/**
 * v1.0.16 P0-3：JS 扩展开关门控测试（本地 HttpServer + 模拟规则，不用真实站点）。
 * 覆盖：① AppSettings 开关往返（set true → value true，set false → value false）、
 * ② 开关关时 spiderFor 拦下 drpy 站并点名“我的 → 扩展”、③ 开关开时门控放行
 * （JVM 测试里没有 Android Context，走不到 JsSpider 的文件读，拦在 NotConfigured
 * 即证明门已开；真机整链仍待 PJZ110 验）、④ 开关开时 drpy 站走通分类到播放
 * （JsEngine 同款本地模拟规则：分类/详情/播放全链路）。
 */
class JsGateTest {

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
                path.startsWith("/detail/") -> Triple(200, detailJson(), "application/json")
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
        // 别把开关状态留给别的测试：默认关。
        runCatching { AppSettings.setJsEnabled(false) }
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

    private fun homeJson() = JSONObject().put(
        "data", JSONObject().put(
            "list", JSONArray().apply {
                put(JSONObject().put("id", "h1").put("title", "推荐一").put("pic", "$base/p/h1.jpg").put("remark", "2024"))
            },
        ),
    ).toString()

    private fun listJson() = JSONObject().put(
        "data", JSONObject().put(
            "list", JSONArray().apply {
                put(JSONObject().put("id", "101").put("title", "影片甲").put("pic", "$base/p/101.jpg").put("remark", "完结"))
            },
        ),
    ).toString()

    private fun detailJson() = JSONObject().put(
        "data", JSONObject()
            .put("id", "101").put("title", "影片甲").put("pic", "$base/p/101.jpg")
            .put("remark", "完结").put("desc", "一部测试影片")
            .put("tabs", JSONArray().apply { put("线路一") })
            .put(
                "lists", JSONArray().apply {
                    put(JSONArray().apply { put("第1集\$$base/play/1.m3u8") })
                },
            ),
    ).toString()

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

    @Test
    fun jsSwitch_roundTrip() {
        AppSettings.setJsEnabled(true)
        assertTrue(AppSettings.jsEnabled.value)
        AppSettings.setJsEnabled(false)
        assertFalse(AppSettings.jsEnabled.value)
    }

    @Test
    fun spiderFor_blockedWhenJsDisabled_namesMySettings() = runBlocking {
        AppSettings.setJsEnabled(false)
        val src = VideoSource("本地drpy", "drpy://local", "爬虫", emptyList(), key = "drpy_local")
        try {
            Repo.spiderFor(src)
            fail("JS 扩展关着时 drpy 站应被拦下")
        } catch (e: SpiderLoadException) {
            val st = e.status as? SpiderJarLoader.JarStatus.UnsupportedEngine
                ?: error("应为 UnsupportedEngine，实际是 ${e.status}")
            assertTrue("拦下时要点名设置项，实际：${st.reason}", st.reason.contains("我的 → 扩展"))
            assertTrue("拦下时要点名 JS 扩展，实际：${st.reason}", st.reason.contains("JS 扩展"))
        }
    }

    @Test
    fun spiderFor_gatePassesWhenJsEnabled() = runBlocking {
        AppSettings.setJsEnabled(true)
        val src = VideoSource("本地drpy", "drpy://local", "爬虫", emptyList(), key = "drpy_local")
        try {
            Repo.spiderFor(src)
            fail("JVM 测试里没有 Android Context，JsSpider 应在门控之后因缺 Context 失败")
        } catch (e: SpiderLoadException) {
            // 门已开：不再是“需开启 JS 扩展”的拦路，而是缺 Context（NotConfigured）。
            assertTrue(
                "开关开时门控应放行、不再报未开启，实际是 ${e.status}",
                e.status is SpiderJarLoader.JarStatus.NotConfigured,
            )
        } finally {
            AppSettings.setJsEnabled(false)
        }
    }

    @Test
    fun jsEngine_drpySite_endToEnd_whenEnabled() {
        // 开关开时，一个 drpy 站走通分类 → 详情 → 播放（JsEngine 级，本地模拟规则）。
        AppSettings.setJsEnabled(true)
        try {
            JsEngine("json-api", jsonApiRule(), cryptoJs, OkHttpClient.Builder().build(), MemoryJsStore(), allowLocal = true).use { e ->
                e.init()
                val home = JSONObject(e.homeContent(true))
                assertEquals("电影", home.getJSONArray("class").getJSONObject(0).optString("type_name"))
                val page = JSONObject(e.categoryContent("1", 1, false, emptyMap()))
                assertEquals("影片甲", page.getJSONArray("list").getJSONObject(0).optString("vod_name"))
                val detail = JSONObject(e.detailContent(listOf("101"))).getJSONArray("list").getJSONObject(0)
                assertTrue(detail.optString("vod_play_url").contains("$base/play/1.m3u8"))
                val play = JSONObject(e.playerContent("线路一", "$base/play/1.m3u8", emptyList()))
                assertEquals(0, play.optInt("parse"))
                assertEquals("$base/play/1.m3u8", play.optString("url"))
            }
        } finally {
            AppSettings.setJsEnabled(false)
        }
    }
}
