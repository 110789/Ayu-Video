package com.ayu.video

import com.github.catvod.Init
import com.github.catvod.net.OkHttp
import com.github.catvod.utils.Crypto
import com.github.catvod.utils.Js
import com.github.catvod.utils.Json
import com.github.catvod.utils.Trans
import com.github.catvod.utils.Util
import com.google.gson.JsonSyntaxException
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.util.Locale

/**
 * v1.0.15 阶段 5：catvod 接口类的直接单元测试（纯 JVM）。
 * 注意：JVM 单元测试里 android 框架方法是存根（调了就抛 Stub!），所以
 * 只测不碰 android 框架的方法——用到 android.util.Base64 的
 * （Util.base64/decode、Crypto.aes/des/rsa/randomUrlSafe）和用到
 * android.text.TextUtils 的（Json.isObj/isArray/toMap(String)）不在
 * 这里测，只能在真机上验；其余方法都是纯 JDK / Gson / OkHttp。
 */
class CatvodApiTest {

    private var server: HttpServer? = null

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/hello") { ex ->
                val bytes = "hello".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            executor = null
            start()
        }
    }

    @After
    fun tearDown() {
        server?.stop(0)
    }

    // ---------- Init ----------

    @Test
    fun init_contextRoundTrip() {
        Init.set(null)
        assertEquals(null, Init.context())
    }

    // ---------- Util ----------

    @Test
    fun util_hex2byte() {
        val bytes = Util.hex2byte("00ff10")
        assertEquals(3, bytes.size)
        assertEquals(0, bytes[0].toInt())
        assertEquals(-1, bytes[1].toInt())
        assertEquals(16, bytes[2].toInt())
    }

    @Test
    fun util_containOrMatch() {
        assertTrue(Util.containOrMatch("hello world", "world"))
        assertTrue(Util.containOrMatch("abc123", ".*\\d+.*"))
        assertTrue(!Util.containOrMatch("abc", "zzz"))
        assertTrue(!Util.containOrMatch("abc", "[invalid"))
    }

    @Test
    fun util_substring() {
        assertEquals("hell", Util.substring("hello"))
        assertEquals("hel", Util.substring("hello", 2))
        // 上游 substring(text, num) 是“长度 > num 就砍掉末尾 num 个字符”，
        // 2 字符的 "hi" 砍 1 个剩 "h"，不是原样返回。
        assertEquals("h", Util.substring("hi"))
    }

    @Test
    fun util_getIp_doesNotThrow() {
        assertNotNull(Util.getIp())
    }

    // ---------- Crypto ----------

    @Test
    fun crypto_md5_sha256() {
        assertEquals("900150983cd24fb0d6963f7d28e17f72", Crypto.md5("abc"))
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Crypto.sha256("abc"))
        assertEquals("", Crypto.md5(null as String?))
        assertEquals("", Crypto.sha256(null as String?))
    }

    @Test
    fun crypto_file() {
        val f = File.createTempFile("crypto-test", ".txt").apply { writeText("abc") }
        try {
            assertEquals("900150983cd24fb0d6963f7d28e17f72", Crypto.md5(f))
            assertEquals(32, Crypto.sha256(f).size)
            assertTrue(Crypto.equals(f, "900150983cd24fb0d6963f7d28e17f72"))
            assertTrue(!Crypto.equals(f, "00000000000000000000000000000000"))
        } finally {
            f.delete()
        }
    }

    @Test
    fun crypto_newDigest() {
        assertNotNull(Crypto.newDigest("MD5"))
        assertNotNull(Crypto.newDigest("SHA-256"))
    }

    // ---------- Trans ----------

    @Test
    fun trans_s2t_t2s() {
        assertEquals("電影", Trans.s2t(false, "电影"))
        assertEquals("电影", Trans.t2s(false, "電影"))
        // v1.0.101：null 文本安全返回空串，不再裸 NPE。
        assertEquals(null, Trans.s2t(false, null))
        assertEquals("", Trans.s2t(false, ""))
    }

    @Test
    fun trans_convert_lang() {
        assertEquals("電影", Trans.convert("电影", "zh-tw"))
        assertEquals("电影", Trans.convert("電影", "zh-cn"))
        assertEquals("电影", Trans.convert("电影", "xx"))
    }

    @Test
    fun trans_pass_matchesLocale() {
        assertEquals("TW" != Locale.getDefault().country, Trans.pass())
    }

    // ---------- Json (Gson) ----------

    @Test
    fun json_strict() {
        assertNotNull(Json.strict("{\"a\":1}"))
        assertNotNull(Json.strict("[1,2]"))
        try {
            Json.strict("{bad json")
            throw AssertionError("非法 JSON 应抛错")
        } catch (e: JsonSyntaxException) {
            assertTrue(e.message!!.contains("Malformed"))
        }
        try {
            Json.strict("")
            throw AssertionError("空串应抛错")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("JSON"))
        }
    }

    @Test
    fun json_parse_and_safe() {
        val el = Json.parse("{\"a\":\" x \",\"b\":[\"1\",\"2\"],\"c\":{\"d\":1}}")
        val obj = el.asJsonObject
        assertEquals("x", Json.safeString(obj, "a"))
        assertEquals(listOf("1", "2"), Json.safeListString(obj, "b"))
        assertEquals(1, Json.safeListElement(obj, "c").size)
        assertEquals("", Json.safeString(obj, "missing"))
        assertTrue(Json.isEmpty(obj, "missing"))
        assertTrue(!Json.isEmpty(obj, "a"))
    }

    @Test
    fun json_toMap_and_link() {
        val el = Json.parse("{\"k1\":\"v1\",\"k2\":\"v2\"}")
        val map = Json.toMap(el)
        assertEquals("v1", map["k1"])
        assertEquals("v2", map["k2"])
        val link = Json.link("名字", el.asJsonObject)
        assertTrue(link.contains("名字"))
        assertTrue(link.contains("k1"))
    }

    // ---------- OkHttp helpers ----------

    @Test
    fun okHttp_newCall_buildsRequest() {
        val call = OkHttp.newCall("http://127.0.0.1:9/x")
        assertEquals("http://127.0.0.1:9/x", call.request().url.toString())
        val tagged = OkHttp.newCall("http://127.0.0.1:9/x", "tag1")
        assertEquals("tag1", tagged.request().tag())
        val withHeaders = OkHttp.newCall("http://127.0.0.1:9/x", mapOf("X-A" to "1"))
        assertEquals("1", withHeaders.request().header("X-A"))
    }

    @Test
    fun okHttp_client_variants() {
        val timed = OkHttp.client(1234)
        assertEquals(1234, timed.connectTimeoutMillis)
        val noRedir = OkHttp.noRedirect()
        assertTrue(!noRedir.followRedirects)
        assertTrue(!noRedir.followSslRedirects)
        val redir = OkHttp.client(true, 1234)
        assertTrue(redir.followRedirects)
        val noRedir2 = OkHttp.client(false, 1234)
        assertTrue(!noRedir2.followRedirects)
        assertNotNull(OkHttp.player())
        OkHttp.cancelAll()
    }

    @Test
    fun okHttp_string_localServer() {
        val port = server!!.address.port
        assertEquals("hello", OkHttp.string("http://127.0.0.1:$port/hello"))
        assertEquals(
            "hello",
            OkHttp.string("http://127.0.0.1:$port/hello", mapOf("User-Agent" to "test")),
        )
        assertEquals("", OkHttp.string("not-a-url"))
        assertEquals("", OkHttp.string("http://127.0.0.1:9/unreachable"))
    }

    // ---------- Js (经 JsEval 真跑 QuickJS) ----------

    @Test
    fun js_eval_arithmetic() {
        Js().use { js ->
            assertEquals("2", js.eval("1+1"))
            assertEquals("hello", js.eval("'hello'"))
            assertEquals("", js.eval("var x = 1;"))
        }
    }

    @Test
    fun js_eval_object_stringified() {
        Js().use { js ->
            assertEquals("{\"a\":1}", js.eval("({a:1})"))
            assertEquals("[1,2]", js.eval("[1,2]"))
        }
    }

    @Test
    fun js_eval_hostFunctions() {
        Js().use { js ->
            // pdfh/pd（jsoup）与 md5 在通用求值里也可用。
            val html = "<ul><li><a href=\"/v/1\">片名</a></li></ul>"
            val out = js.eval("pdfh(`$html`, 'a&&Text')")
            assertEquals("片名", out)
            assertEquals("900150983cd24fb0d6963f7d28e17f72", js.eval("md5('abc')"))
        }
    }

    @Test
    fun js_eval_error_propagates() {
        Js().use { js ->
            try {
                js.eval("throw new Error('boom')")
                throw AssertionError("抛错的脚本应抛错")
            } catch (e: Exception) {
                assertTrue(e.message!!.contains("boom"))
            }
        }
    }

    @Test
    fun js_evalAsync_and_close() {
        val js = Js()
        val future = js.evalAsync("40+2", "{}")
        assertEquals("42", future.get())
        js.close()
        try {
            js.evalAsync("1", "{}")
            throw AssertionError("close 后 evalAsync 应抛错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("closed"))
        }
    }
}
