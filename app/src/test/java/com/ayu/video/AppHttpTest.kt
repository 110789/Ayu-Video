package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.38 直连提速：AppDns + AppHttp（全部本地 HttpServer 模拟，不用真实站点）。
 * 覆盖：① AppDns.parseDnsJson 只取 type=1 的 A 记录；② sortIpv4First 把
 * IPv4 排前面；③ hostsOf 从 URL 抽 host；④ AppHttp.get 本地 200 文本；
 * ⑤ 404 抛 HTTP 404（getText）；⑥ Range 只读前 512 字节；⑦ 手动重定向
 * getNoFollow 返回 302 + Location，调用方能数跳数；⑧ 缓存命中不重复查
 * （putCache/cachedLookup）。
 */
class AppHttpTest {
    private lateinit var server: HttpServer
    private var port: Int = 0

    private fun respond(ex: HttpExchange, code: Int, body: ByteArray, contentType: String = "text/plain") {
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    @Before
    fun setUp() {
        // v1.0.44 P1-47：全局测试开关已删。本文件调的
        // AppHttp.get/getText 自带 allowLocal 参数，直接传 true；
        // AppHttp.get 起始地址本身不做 validRemoteUrl 校验（重定向
        // 靠 redirectMayGoLocal：本机起始跳本机不算提权，见
        // http_get_followRedirect），所以不传也能通，传参只为显式。
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        val base = "http://127.0.0.1:$port"
        server.createContext("/ok") { ex -> respond(ex, 200, "hello".toByteArray(Charsets.UTF_8)) }
        server.createContext("/notfound") { ex -> respond(ex, 404, "no".toByteArray(Charsets.UTF_8)) }
        server.createContext("/redir") { ex ->
            ex.responseHeaders.set("Location", "$base/ok")
            ex.sendResponseHeaders(302, -1)
            ex.responseBody.close()
        }
        server.createContext("/range") { ex ->
            val bytes = ByteArray(4096) { 'x'.code.toByte() }
            val range = ex.requestHeaders.getFirst("Range") ?: ""
            if (range == "bytes=0-511") {
                ex.responseHeaders.set("Content-Type", "text/plain")
                ex.sendResponseHeaders(206, 512)
                ex.responseBody.use { it.write(bytes, 0, 512) }
            } else {
                respond(ex, 200, bytes)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
        AppDns.clearCache()
    }

    private fun url(p: String) = "http://127.0.0.1:$port$p"

    @Test
    fun dnsJson_onlyType1() {
        val body = """{"Answer":[{"name":"a.example","type":1,"TTL":60,"data":"1.2.3.4"},{"name":"a.example","type":28,"TTL":60,"data":"::1"},{"name":"a.example","type":5,"TTL":60,"data":"b.example"}]}"""
        val addrs = AppDns.parseDnsJson(body)
        assertEquals(1, addrs.size)
        assertEquals("1.2.3.4", addrs[0].hostAddress)
    }

    @Test
    fun dnsJson_badBody_empty() {
        assertTrue(AppDns.parseDnsJson("not json").isEmpty())
        assertTrue(AppDns.parseDnsJson("{}").isEmpty())
    }

    @Test
    fun sortIpv4First_v4BeforeV6() {
        val v6 = java.net.InetAddress.getByName("::1")
        val v4 = java.net.InetAddress.getByName("127.0.0.1")
        val sorted = AppDns.sortIpv4First(listOf(v6, v4))
        assertEquals("127.0.0.1", sorted[0].hostAddress)
    }

    @Test
    fun hostsOf_extractsHosts() {
        val hosts = AppDns.hostsOf(listOf("https://api.example.com/vod/", "http://pic.example.org/a.jpg", "not a url"))
        assertEquals(listOf("api.example.com", "pic.example.org"), hosts)
    }

    @Test
    fun dnsCache_putAndHit() {
        val addr = java.net.InetAddress.getByName("127.0.0.1")
        AppDns.putCache("cache.test", listOf(addr))
        assertEquals(listOf(addr), AppDns.cachedLookup("cache.test"))
        assertEquals(null, AppDns.cachedLookup("other.test"))
    }

    @Test
    fun http_getText_ok() {
        assertEquals("hello", AppHttp.getText(url("/ok"), allowLocal = true))
    }

    @Test
    fun http_getText_404Throws() {
        try {
            AppHttp.getText(url("/notfound"), allowLocal = true)
            throw AssertionError("应抛 HTTP 404")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("404"))
        }
    }

    @Test
    fun http_range_512() {
        val r = AppHttp.get(url("/range"), emptyMap(), 5_000, 512, range = "bytes=0-511", allowLocal = true)
        assertEquals(206, r.code)
        assertEquals(512, r.bytes.size)
    }

    @Test
    fun http_noFollow_302WithLocation() {
        val r = AppHttp.getNoFollow(url("/redir"), emptyMap(), 5_000, 1024)
        assertEquals(302, r.code)
        assertTrue(r.location!!.endsWith("/ok"))
    }

    @Test
    fun http_get_followRedirect() {
        assertEquals("hello", AppHttp.getText(url("/redir"), allowLocal = true))
    }
}
