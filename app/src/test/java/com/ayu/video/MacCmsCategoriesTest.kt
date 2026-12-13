package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.15 阶段 1 单元测试（纯 JVM，本地模拟接口）：
 * - 分类兜底链：只返回 list、没有 class 的模拟接口，能自动从影片的
 *   type_id/type_name 派生出分类（derived=true）；
 * - ac=videolist 返回 class 时走该路；
 * - 失败原因具体到：网页 HTML / HTTP 403 / unknown act。
 * 模拟接口全是 JDK 内置 HttpServer 的本地回环服务，不用真实站点。
 * v1052：起始地址改走 public.test（AppDns 缓存指到本机）——AppHttp.get
 * 的 SSRF 校验（part2 P2-15）拒掉 127.0.0.1 起始地址，categoriesDetailed
 * 收到的是“起始地址无效”的 Err；public.test 在校验眼里是公网，OkHttp
 * 按缓存连本机服务，行为与 Audit43NetTest 同款。
 */
class MacCmsCategoriesTest {

    @Before
    fun setUp() {
        AppDns.clearCache()
        AppDns.putCache("public.test", listOf(InetAddress.getByName("127.0.0.1")))
    }

    @After
    fun tearDown() {
        AppDns.clearCache()
    }

    private fun server(handler: (HttpExchange) -> Unit): HttpServer {
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { ex -> handler(ex) }
        s.executor = null
        s.start()
        return s
    }

    private fun base(s: HttpServer) = "http://public.test:${s.address.port}"

    private fun reply(ex: HttpExchange, code: Int, body: String, contentType: String = "application/json") {
        val b = body.toByteArray(Charsets.UTF_8)
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, b.size.toLong())
        ex.responseBody.use { it.write(b) }
    }

    private val listOnlyBody = """
        {"code":1,"msg":"ok","page":1,"pagecount":1,"total":3,"list":[
          {"vod_id":"1","vod_name":"片A","type_id":"1","type_name":"电影","vod_pic":"","vod_remarks":"","vod_play_from":"","vod_play_url":"","vod_year":"","vod_area":"","vod_actor":"","vod_director":"","vod_content":"","vod_class":"","vod_score":""},
          {"vod_id":"2","vod_name":"片B","type_id":"1","type_name":"电影","vod_pic":"","vod_remarks":"","vod_play_from":"","vod_play_url":"","vod_year":"","vod_area":"","vod_actor":"","vod_director":"","vod_content":"","vod_class":"","vod_score":""},
          {"vod_id":"3","vod_name":"片C","type_id":"2","type_name":"剧集","vod_pic":"","vod_remarks":"","vod_play_from":"","vod_play_url":"","vod_year":"","vod_area":"","vod_actor":"","vod_director":"","vod_content":"","vod_class":"","vod_score":""}
        ]}
    """.trimIndent()

    @Test
    fun listOnlyResponseDerivesCategories() = runBlocking {
        val s = server { ex -> reply(ex, 200, listOnlyBody) }
        try {
            when (val r = MacCms.categoriesDetailed(base(s))) {
                is MacCms.CategoriesOutcome.Ok -> {
                    assertTrue("只返回 list 时应派生分类", r.derived)
                    assertEquals(listOf("电影", "剧集"), r.cats.map { it.name })
                    assertEquals(listOf("1", "2"), r.cats.map { it.id })
                }
                is MacCms.CategoriesOutcome.Err -> throw AssertionError("不应失败：${r.reason}")
            }
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun deriveCategoriesDedupsByTypeId() {
        val items = listOf(
            MacCms.VodItem("1", "A", "电影", "", "", "", "", "", "", "", "", "", "", "", typeId = "1"),
            MacCms.VodItem("2", "B", "电影", "", "", "", "", "", "", "", "", "", "", "", typeId = "1"),
            MacCms.VodItem("3", "C", "", "", "", "", "", "", "", "", "", "", "", "", typeId = "9"),
            MacCms.VodItem("4", "D", "剧集", "", "", "", "", "", "", "", "", "", "", "", typeId = ""),
        )
        val cats = MacCms.deriveCategories(items)
        // type_name 为空的跳过；同 type_id 去重；无 type_id 时按 type_name 去重
        assertEquals(listOf("电影", "剧集"), cats.map { it.name })
    }

    @Test
    fun videolistClassIsUsedWhenHomeHasNone() = runBlocking {
        val s = server { ex ->
            val q = ex.requestURI.rawQuery ?: ""
            if (q.contains("ac=videolist")) {
                reply(ex, 200, """{"code":1,"class":[{"type_id":"5","type_name":"综艺","type_pid":"0"}],"list":[]}""")
            } else {
                reply(ex, 200, """{"code":1,"list":[]}""")
            }
        }
        try {
            when (val r = MacCms.categoriesDetailed(base(s))) {
                is MacCms.CategoriesOutcome.Ok -> {
                    assertFalse("videolist 的 class 是官方分类，不是派生", r.derived)
                    assertEquals(listOf("综艺"), r.cats.map { it.name })
                }
                is MacCms.CategoriesOutcome.Err -> throw AssertionError("不应失败：${r.reason}")
            }
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun homeClassIsPreferred() = runBlocking {
        val s = server { ex ->
            reply(ex, 200, """{"code":1,"class":[{"type_id":"1","type_name":"电影","type_pid":"0"}],"list":[]}""")
        }
        try {
            when (val r = MacCms.categoriesDetailed(base(s))) {
                is MacCms.CategoriesOutcome.Ok -> {
                    assertFalse(r.derived)
                    assertEquals(listOf("电影"), r.cats.map { it.name })
                }
                is MacCms.CategoriesOutcome.Err -> throw AssertionError("不应失败：${r.reason}")
            }
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun htmlResponseGivesSpecificReason() = runBlocking {
        val s = server { ex ->
            reply(ex, 200, "<html><head><title>验证</title></head></html>", "text/html")
        }
        try {
            when (val r = MacCms.categoriesDetailed(base(s))) {
                is MacCms.CategoriesOutcome.Ok -> throw AssertionError("返回 HTML 不应成功")
                is MacCms.CategoriesOutcome.Err -> assertTrue("应点名 HTML，实际：${r.reason}", r.reason.contains("HTML"))
            }
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun http403GivesSpecificReason() = runBlocking {
        val s = server { ex -> reply(ex, 403, "Forbidden") }
        try {
            when (val r = MacCms.categoriesDetailed(base(s))) {
                is MacCms.CategoriesOutcome.Ok -> throw AssertionError("403 不应成功")
                is MacCms.CategoriesOutcome.Err -> assertTrue("应点名 403，实际：${r.reason}", r.reason.contains("403"))
            }
        } finally {
            s.stop(0)
        }
    }

    @Test
    fun unknownActGivesSpecificReason() = runBlocking {
        val s = server { ex -> reply(ex, 200, """{"code":1,"msg":"unknown act"}""") }
        try {
            when (val r = MacCms.categoriesDetailed(base(s))) {
                is MacCms.CategoriesOutcome.Ok -> throw AssertionError("unknown act 不应成功")
                is MacCms.CategoriesOutcome.Err -> assertTrue("应点名 unknown act，实际：${r.reason}", r.reason.contains("unknown act"))
            }
        } finally {
            s.stop(0)
        }
    }
}
