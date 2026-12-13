package com.ayu.video

import com.github.catvod.crawler.Spider
import com.github.catvod.net.AgeGateCookies
import com.github.catvod.net.Net
import com.github.catvod.net.NetOptions
import com.github.catvod.net.OkHttp
import com.github.catvod.net.WebViewCookieStore
import com.sun.net.httpserver.HttpServer
import okhttp3.Cookie
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit

/**
 * v1.0.66 单测（六项；第（6）项“已回到顶部”提示是用户明确不要的，不做、无测试）。
 * - (1) 改名：“我的”页 MyRow("扩展")，MyScreen.kt 里无“加扩展”/“JS 扩展”
 *   残留（读源码断言，Fix65Test 同款做法）。
 * - (2) 按站加载 jar：Repo.jarAttemptFields 纯函数（本站优先、去重、空值回退）。
 * - (3) 类名大小写兜底：SpiderJarSpec.classNameVariants 顺序/去重；
 *   createSpiderInstance 全部变体找不到时诊断列出试过的名字。
 * - (4) 诊断 P0：Repo.spiderFetchInfo 缺省为空；Python 侧（pybridge
 *   _summarize_fetch / 确认 Cookie / 8 个新方法）由构建机系统 Python
 *   冒烟覆盖（见 /tmp/test_pybridge_v1066.py，46 项），JVM 测不到。
 * - (5) 首屏空态：homeListMode 各分支（无源也走 EMPTY，见 Audit47HomeTest
 *   的 homeMode_noSources_showsEmpty；这里补其余分支）。
 * - (7) self.net + 共享 Cookie + 自动过年龄确认门：AgeGateCookies 表
 *   （匹配/合并）、WebViewCookieStore 的 JVM 护栏、Net.buildRequest 的
 *   Cookie 头（反射）、openStream/StreamResult（本地 HttpServer 端到端）、
 *   OkHttp.saveCookie 进共享 jar、Spider.prepare 接线。
 * Compose 层（首屏空态 UI、蜘蛛分类空态 UI、回顶部按钮）JVM 测不到，待真机验。
 */
class Fix66Test {

    private val fileBytes = ByteArray(4096) { (it % 251).toByte() }

    private var server: HttpServer? = null
    private var base: String = ""

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/hello") { ex ->
                val bytes = "hello".toByteArray(Charsets.UTF_8)
                ex.responseHeaders.set("Content-Type", "text/plain")
                ex.responseHeaders.add("Set-Cookie", "srv=1; Path=/")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            createContext("/stream") { ex ->
                ex.responseHeaders.set("Content-Type", "application/octet-stream")
                ex.responseHeaders.add("Set-Cookie", "srv=1; Path=/")
                ex.sendResponseHeaders(200, fileBytes.size.toLong())
                ex.responseBody.use { it.write(fileBytes) }
            }
            executor = null
            start()
        }
        base = "http://127.0.0.1:${server!!.address.port}"
    }

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    private fun readMyScreen(): String {
        // v1.0.116：MyScreen 死代码已删，“扩展”行在 SettingsScreens。
        return listOf(
            File("app/src/main/java/com/ayu/video/SettingsScreens.kt"),
            File("src/main/java/com/ayu/video/SettingsScreens.kt"),
        ).firstOrNull { it.exists() }?.readText()
            ?: throw IllegalStateException("找不到 SettingsScreens.kt")
    }

    // ---------- (1) 改名 ----------

    @Test
    fun rename_myRow_isExtension() {
        val src = readMyScreen()
        assertTrue(src.contains("\"模块\""))
        assertFalse(src.contains("加扩展"))
    }

    // ---------- (2) 按站加载 jar ----------

    @Test
    fun jarAttemptFields_noSiteJar_onlyConfig() {
        assertEquals(listOf("cfg.jar"), Repo.jarAttemptFields("", "cfg.jar"))
        assertEquals(listOf("cfg.jar"), Repo.jarAttemptFields("   ", "cfg.jar"))
    }

    @Test
    fun jarAttemptFields_siteFirst_thenConfig() {
        assertEquals(listOf("site.jar", "cfg.jar"), Repo.jarAttemptFields("site.jar", "cfg.jar"))
    }

    @Test
    fun jarAttemptFields_sameJar_dedup() {
        assertEquals(listOf("cfg.jar"), Repo.jarAttemptFields("cfg.jar", "cfg.jar"))
    }

    // ---------- (3) 类名大小写兜底 ----------

    @Test
    fun classNameVariants_xbpq() {
        // 精确名在前、首字母大写变体在后；首字母小写变体与精确名重复，去掉。
        assertEquals(
            listOf("com.github.catvod.spider.xBPQ", "com.github.catvod.spider.XBPQ"),
            SpiderJarSpec.classNameVariants("csp_xBPQ"),
        )
    }

    @Test
    fun classNameVariants_upperFirst() {
        assertEquals(
            listOf("com.github.catvod.spider.XYQHiker", "com.github.catvod.spider.xYQHiker"),
            SpiderJarSpec.classNameVariants("csp_XYQHiker"),
        )
        assertEquals(
            listOf("com.github.catvod.spider.Demo", "com.github.catvod.spider.demo"),
            SpiderJarSpec.classNameVariants("csp_Demo"),
        )
    }

    @Test
    fun createSpiderInstance_listsTriedNames() {
        val loader = Fix66Test::class.java.classLoader!!
        try {
            SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.xBPQ", "csp_xBPQ")
            fail("应抛 SpiderLoadException")
        } catch (e: SpiderLoadException) {
            val msg = e.message ?: ""
            assertTrue(msg.contains("com.github.catvod.spider.xBPQ"))
            assertTrue(msg.contains("com.github.catvod.spider.XBPQ"))
        }
    }

    // ---------- (4) 诊断 P0 ----------

    @Test
    fun spiderFetchInfo_defaultEmpty() {
        assertEquals("", Repo.spiderFetchInfo.value)
    }

    // ---------- (5) 首屏空态 ----------

    @Test
    fun homeMode_branches() {
        assertEquals(HomeListMode.REMOTE, homeListMode(remoteEmpty = false, loading = false, hasSources = true, remoteError = ""))
        assertEquals(HomeListMode.LOADING, homeListMode(remoteEmpty = true, loading = true, hasSources = true, remoteError = ""))
        assertEquals(HomeListMode.ERROR, homeListMode(remoteEmpty = true, loading = false, hasSources = true, remoteError = "拉取失败"))
        assertEquals(HomeListMode.EMPTY, homeListMode(remoteEmpty = true, loading = false, hasSources = true, remoteError = ""))
        assertEquals(HomeListMode.EMPTY, homeListMode(remoteEmpty = true, loading = false, hasSources = false, remoteError = "拉取失败"))
    }

    // ---------- (7) 确认 Cookie 表 ----------

    @Test
    fun ageGate_redtubeHosts_match() {
        assertEquals(".redtube.com", AgeGateCookies.domainForHost("www.redtube.com"))
        assertEquals("showAgeDisclaimer=1", AgeGateCookies.cookieForHost("www.redtube.com"))
        assertEquals("showAgeDisclaimer=1", AgeGateCookies.cookieForHost("redtube.com"))
        assertEquals("showAgeDisclaimer=1", AgeGateCookies.cookieForHost("api.redtube.com"))
        assertEquals("showAgeDisclaimer=1", AgeGateCookies.cookieForHost("WWW.REDTUBE.COM"))
    }

    @Test
    fun ageGate_otherHosts_noMatch() {
        assertNull(AgeGateCookies.cookieForHost("evilredtube.com"))
        assertNull(AgeGateCookies.cookieForHost("redtube.com.evil.com"))
        assertNull(AgeGateCookies.cookieForHost("example.com"))
        assertNull(AgeGateCookies.cookieForHost(""))
        assertNull(AgeGateCookies.cookieForHost(null))
        assertNull(AgeGateCookies.domainForHost("notredtube.com"))
    }

    @Test
    fun ageGate_mergeCookie() {
        assertEquals("showAgeDisclaimer=1", AgeGateCookies.mergeCookie(null, "showAgeDisclaimer=1"))
        assertEquals("showAgeDisclaimer=1", AgeGateCookies.mergeCookie("", "showAgeDisclaimer=1"))
        assertEquals("a=1; showAgeDisclaimer=1", AgeGateCookies.mergeCookie("a=1", "showAgeDisclaimer=1"))
        // 同名已存在时不覆盖已有值。
        assertEquals("showAgeDisclaimer=0; a=1", AgeGateCookies.mergeCookie("showAgeDisclaimer=0; a=1", "showAgeDisclaimer=1"))
        assertEquals("a=1", AgeGateCookies.mergeCookie("a=1", null))
    }

    // ---------- (7) WebViewCookieStore 护栏 ----------

    @Test
    fun webViewCookieStore_jvmGuards() {
        // JVM 单测里 android.webkit.CookieManager 是桩，一调就抛错——
        // 护栏应返回 null/false，不让请求失败。
        val store = WebViewCookieStore()
        assertNull(store.getCookie("https://example.com"))
        assertFalse(store.setCookie("https://example.com", "a=1"))
        assertNull(store.getCookie("ftp://example.com/x"))
        assertFalse(store.setCookie("https://example.com", "a=1\nb=2"))
    }

    @Test
    fun webViewCookieStore_looksLikeSetCookie() {
        assertTrue(WebViewCookieStore.looksLikeSetCookie("a=1; expires=Wed, 21 Oct 2026 07:28:00 GMT; path=/"))
        assertTrue(WebViewCookieStore.looksLikeSetCookie("a=1; Path=/; Secure"))
        assertFalse(WebViewCookieStore.looksLikeSetCookie("a=1; b=2"))
        assertFalse(WebViewCookieStore.looksLikeSetCookie("a=1"))
    }

    // ---------- (7) buildRequest 的 Cookie 头 ----------

    private fun buildRequest(net: Net, url: String, optionsJson: String): okhttp3.Request {
        val m = Net::class.java.getDeclaredMethod("buildRequest", String::class.java, NetOptions::class.java)
        m.isAccessible = true
        return m.invoke(net, url, NetOptions.from(optionsJson)) as okhttp3.Request
    }

    @Test
    fun buildRequest_redtubeGetsConfirmCookie() {
        val req = buildRequest(Net(), "https://www.redtube.com/redtube/amateur", "{}")
        assertEquals("showAgeDisclaimer=1", req.header("Cookie"))
    }

    @Test
    fun buildRequest_otherHostNoCookie() {
        val req = buildRequest(Net(), "https://example.com/x", "{}")
        assertNull(req.header("Cookie"))
    }

    @Test
    fun buildRequest_explicitCookieMergedWithTable() {
        val req = buildRequest(Net(), "https://www.redtube.com/x", "{\"headers\":{\"Cookie\":\"session=abc\"}}")
        assertEquals("session=abc; showAgeDisclaimer=1", req.header("Cookie"))
    }

    @Test
    fun buildRequest_explicitCookieKeptWhenNoTable() {
        val req = buildRequest(Net(), "https://example.com/x", "{\"headers\":{\"Cookie\":\"session=abc\"}}")
        assertEquals("session=abc", req.header("Cookie"))
    }

    @Test
    fun buildRequest_storedCookieOnlyWhenCookieOption() {
        val stub = object : Net.Cookies {
            override fun getCookie(url: String): String = "web=1"
            override fun setCookie(url: String, cookie: String): Boolean = true
        }
        val withFlag = buildRequest(Net(stub), "https://example.com/x", "{\"cookie\":true}")
        assertEquals("web=1", withFlag.header("Cookie"))
        // 没开 cookie 选项时不带存量 Cookie（FongMi 同款门控，不跨站漏 Cookie）。
        val withoutFlag = buildRequest(Net(stub), "https://example.com/x", "{}")
        assertNull(withoutFlag.header("Cookie"))
    }

    // ---------- (7) openStream / StreamResult ----------

    @Test
    fun openStream_metadataAndChunks() {
        val net = Net()
        val stream = net.openStream("$base/stream", "{\"timeout\":5000}")
        try {
            assertEquals(200, stream.code)
            assertTrue(stream.contentType.contains("octet-stream"))
            val meta = JSONObject(stream.metadata())
            assertEquals(200, meta.getInt("code"))
            assertTrue(meta.getString("contentType").contains("octet-stream"))
            val out = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val chunk = stream.readChunk(1024)
                if (chunk.isEmpty()) break
                total += chunk.size
                out.write(chunk)
            }
            assertEquals(fileBytes.size, total)
            assertTrue(fileBytes.contentEquals(out.toByteArray()))
        } finally {
            try {
                stream.close()
            } catch (_: Exception) {
            }
            net.close()
        }
    }

    @Test
    fun openStream_savesResponseCookiesWhenCookieOption() {
        val saved = mutableListOf<Pair<String, String>>()
        val stub = object : Net.Cookies {
            override fun getCookie(url: String): String? = null
            override fun setCookie(url: String, cookie: String): Boolean {
                saved += url to cookie
                return true
            }
        }
        val net = Net(stub)
        val stream = net.openStream("$base/stream", "{\"timeout\":5000,\"cookie\":true}")
        try {
            stream.close()
        } finally {
            net.close()
        }
        assertTrue(saved.any { it.second.startsWith("srv=1") })
    }

    @Test
    fun request_savesResponseCookiesOnlyWhenCookieOption() {
        val saved = mutableListOf<Pair<String, String>>()
        val stub = object : Net.Cookies {
            override fun getCookie(url: String): String? = null
            override fun setCookie(url: String, cookie: String): Boolean {
                saved += url to cookie
                return true
            }
        }
        val net = Net(stub)
        try {
            net.request("$base/hello", NetOptions.from("{}"))
            assertTrue(saved.isEmpty())
            net.request("$base/hello", NetOptions.from("{\"cookie\":true}"))
            assertTrue(saved.any { it.second.startsWith("srv=1") })
        } finally {
            net.close()
        }
    }

    // ---------- (7) OkHttp.saveCookie 进共享 jar ----------

    @Test
    fun saveCookie_visibleInSharedJar() {
        OkHttp.client()
        OkHttp.saveCookie("https://www.redtube.com/", "showAgeDisclaimer=1; domain=.redtube.com")
        val jarField = OkHttp::class.java.getDeclaredField("cookieJar").apply { isAccessible = true }
        val jar = jarField.get(null) ?: throw IllegalStateException("jar 未初始化")
        val load = jar.javaClass.getDeclaredMethod("loadForRequest", HttpUrl::class.java).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val cookies = load.invoke(jar, "https://www.redtube.com/redtube/amateur".toHttpUrl()) as List<Cookie>
        assertTrue(cookies.any { it.name == "showAgeDisclaimer" && it.value == "1" })
        @Suppress("UNCHECKED_CAST")
        val other = load.invoke(jar, "https://example.com/".toHttpUrl()) as List<Cookie>
        assertFalse(other.any { it.name == "showAgeDisclaimer" })
    }

    // ---------- (7) Spider.prepare 接线 ----------

    @Test
    fun spiderPrepare_usesWebViewCookieStore() {
        val spider = object : Spider() {}
        spider.prepare("fix66-test")
        try {
            val cookiesField = Net::class.java.getDeclaredField("cookies").apply { isAccessible = true }
            val cookies = cookiesField.get(spider.net)
            assertEquals("WebViewCookieStore", cookies?.javaClass?.simpleName)
        } finally {
            spider.close()
        }
    }

    // 注：本文件 v1.0.66 时曾钉版本号（version_1_0_66），v1.0.67 起版
    // 本钉子只留最新版 Fix67Test 一处，旧钉已删——否则每次升版旧钉必炸。
}
