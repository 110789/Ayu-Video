package com.ayu.video

import android.app.Application
import com.github.catvod.crawler.Spider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * v1.0.72 JS-4：LocalProxy 的 /proxy?do=js 服务端分支单测。
 *
 * 覆盖：① do=js 路由正确（siteKey 找到蜘蛛、query 参数 + Range 头透传、
 * 状态码/MIME/头/体原样回）、② siteKey 不存在报明确错（404 spider not
 * loaded；缺 siteKey 时 404 unknown proxy session）、③ 蜘蛛无 proxy
 * 方法报明确错（drpy 模式的 JsSpider 回 502 js spider has no proxy
 * method，不静默透传父类默认的 404 空体）。
 * 只测本机代理一端，不碰真实站点；Store 的解析器接线（py → JS 缓存 →
 * jar）只改了一行链式查找，编译即验，真机整链待验。
 */
class Fix72JsProxyTest {

    /** 记下收到的参数、回固定响应的假蜘蛛（非 JsSpider，走通用 proxy 分工）。 */
    private class StubJsProxySpider : Spider() {
        var lastParams: Map<String, String>? = null

        override fun proxy(params: Map<String, String>): Array<Any?> {
            lastParams = params.toMap()
            val body = "js-proxy-body".toByteArray(Charsets.UTF_8)
            return arrayOf<Any?>(200, "video/mp2t", ByteArrayInputStream(body), mapOf("X-Test" to "js1"))
        }
    }

    private fun get(url: String, range: String? = null): Triple<Int, Map<String, String>, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 5000
        conn.readTimeout = 5000
        if (range != null) conn.setRequestProperty("Range", range)
        try {
            val code = conn.responseCode
            val headers = mapOf(
                "X-Test" to (conn.getHeaderField("X-Test") ?: ""),
                "Content-Type" to (conn.getHeaderField("Content-Type") ?: ""),
            )
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = stream?.readBytes()?.toString(Charsets.UTF_8) ?: ""
            return Triple(code, headers, body)
        } finally {
            conn.disconnect()
        }
    }

    @Test
    fun doJs_routesToSpiderAndPassesThrough() {
        val port = LocalProxy.ensureRunning()
        val previous = LocalProxy.spiderResolver
        val stub = StubJsProxySpider()
        LocalProxy.spiderResolver = { siteKey -> if (siteKey == "js1") stub else null }
        try {
            val (code, headers, body) = get(
                "http://127.0.0.1:$port/proxy?do=js&siteKey=js1&action=play&u=http%3A%2F%2Fx%2Fa.ts",
                range = "bytes=0-99",
            )
            assertEquals(200, code)
            assertEquals("js1", headers["X-Test"])
            assertTrue(headers["Content-Type"]?.contains("video/mp2t") == true)
            assertEquals("js-proxy-body", body)
            val params = stub.lastParams
            assertTrue("参数应透传给蜘蛛，实际：$params", params != null)
            assertEquals("js", params!!["do"])
            assertEquals("js1", params["siteKey"])
            assertEquals("play", params["action"])
            assertEquals("http://x/a.ts", params["u"])
            assertEquals("Range 头应透传为 range 参数", "bytes=0-99", params["range"])
        } finally {
            LocalProxy.spiderResolver = previous
        }
    }

    @Test
    fun doJs_unknownSiteKeyReportsExplicitError() {
        val port = LocalProxy.ensureRunning()
        val previous = LocalProxy.spiderResolver
        LocalProxy.spiderResolver = { _ -> null }
        try {
            val (code, _, body) = get("http://127.0.0.1:$port/proxy?do=js&siteKey=nope")
            assertEquals(404, code)
            assertTrue("应报明确错，实际：$body", body.contains("spider not loaded"))
            val (code2, _, body2) = get("http://127.0.0.1:$port/proxy?do=js")
            assertEquals(404, code2)
            assertTrue("缺 siteKey 应报明确错，实际：$body2", body2.contains("unknown proxy session"))
        } finally {
            LocalProxy.spiderResolver = previous
        }
    }

    @Test
    fun doJs_spiderWithoutProxyMethodReportsExplicitError() {
        val port = LocalProxy.ensureRunning()
        val previous = LocalProxy.spiderResolver
        // 未 init 的 JsSpider 与 drpy 模式走同一条路：engine 为空，
        // hasFunctionalProxy 为 false（drpy 模式 engine.functionalMode
        // 同样为 false；真 engine 的构造要 filesDir/assets，JVM 单测
        // 建不出来，这里只验分支的判定输入与分支本身）。Application()
        // 是 JVM 单测里能直接 new 的 Context（无参构造，不调任何方法）。
        val spider = JsSpider(Application(), "drpy://test.js")
        assertFalse("未 init 的 JsSpider 应无函数式 proxy", spider.hasFunctionalProxy)
        LocalProxy.spiderResolver = { siteKey -> if (siteKey == "drpy1") spider else null }
        try {
            val (code, _, body) = get("http://127.0.0.1:$port/proxy?do=js&siteKey=drpy1&action=play")
            assertEquals(502, code)
            assertTrue("应报明确错而不是静默空回，实际：$body", body.contains("js spider has no proxy method"))
        } finally {
            LocalProxy.spiderResolver = previous
        }
    }
}
