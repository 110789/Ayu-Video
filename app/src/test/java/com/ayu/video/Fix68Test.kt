package com.ayu.video

import app.cash.quickjs.QuickJs
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

/**
 * v1.0.68 单测（Kotlin 侧五项 + Fix61Test 的 pyquery 排除清单同步）。
 *
 * - (1) 自动找 jar：JarAutoSearch.candidateFields 候选顺序（本站→配置级→
 *   内置→配置其他、去空去重）+ resolveFieldUrl（相对地址补全、md5 后缀保留）
 *   + ClassJarCache（正缓存命中/持久化、负缓存短期有效且会过期、候选变了
 *   即失效、invalidate、损坏文件当空缓存）。
 * - (3) “测试”用第一个真实分类：firstTestTypeId（有分类取第一个、
 *   无分类回空、跳过空 id）。
 * - (4) 远端 .py/.js 下载镜像 fallback：mirrorFallbackUrl 映射 +
 *   downloadWithMirrorFallback（假 fetcher：主路失败→镜像成功、两路都失败
 *   时报错含两条路、非 raw 域不走镜像、主路重试后成功时不碰镜像）。
 * - (5-sg0) JS 蜘蛛初始化 sg0 绑定失败：hostInterfaceClass 解析出的是接口
 *   + quickjs-jvm 真实 set() 绑定能通 + proguard-rules.pro 里有 JsHostApi
 *   的两条 keep。JVM 上没有 R8，单测只覆盖机制；R8 方面由编包人构建后查
 *   dex 验证（QuickJs.d 不再硬编码合并类）。
 * - (7) MacCMS 传输层断开调查 + 诊断：classifyTransportFailure 种类区分
 *   + isRetryableBodyInterruption 可重试判定 + describeTransportFailure /
 *   TransportDiag.summary 文案 + 本地 HttpServer 端到端（读体截断后换新
 *   连接重试一次成功、两次都截断时报错含两次结果、超时不重试）。
 *
 * 未覆盖（JVM 测不到）：Store.spiderFor 里自动找 jar 的整条真机链路
 * （prepareJar 真下载 + DexClassLoader 加载，须真机/构建机验证）；
 * MacCms.get 的空 200 文案（私有函数，行为由 (7) 的诊断函数覆盖其文案
 * 生成部分）；gh-proxy 镜像本身是否可达（真机网络决定）。
 */
class Fix68Test {

    // 注：本文件 v1.0.68 时曾钉版本号（version_1_0_68），v1.0.69 起版
    // 本钉子只留最新版 Fix69Test 一处，旧钉已删——否则每次升版旧钉必炸。

    // ---------- (1) 自动找 jar：候选顺序 ----------

    @Test
    fun jarAutoSearch_candidateOrder_siteConfigBuiltinOthers() {
        val got = JarAutoSearch.candidateFields(
            listOf("site.jar", "cfg.jar"),
            listOf("other1.jar", "other2.jar"),
        )
        val builtin = JarAutoSearch.BUILTIN_JARS.map { it.url }
        assertEquals(
            "候选顺序应为本站→配置级→内置→配置其他",
            listOf("site.jar", "cfg.jar") + builtin + listOf("other1.jar", "other2.jar"),
            got,
        )
    }

    @Test
    fun jarAutoSearch_candidateOrder_dedupsAndDropsEmpty() {
        val builtin0 = JarAutoSearch.BUILTIN_JARS[0].url
        val got = JarAutoSearch.candidateFields(
            listOf("  ", "site.jar", builtin0, "site.jar"),
            listOf("", builtin0, "other.jar"),
        )
        assertEquals("空串应去掉", 0, got.count { it.isBlank() })
        assertEquals("重复应只留首次出现的位置", 1, got.count { it == builtin0 })
        assertEquals("内置 jar 在 head 里出现过就不再在内置段重复", 1, got.count { it == "site.jar" })
        assertTrue("首位应是本站 jar", got.first() == "site.jar")
        assertTrue("末位应是配置其他 jar", got.last() == "other.jar")
        assertEquals("总数 = 去重后 head + 内置 + 其他", 2 + JarAutoSearch.BUILTIN_JARS.size, got.size)
    }

    @Test
    fun jarAutoSearch_builtinList_hasSevenVerifiedJars() {
        assertEquals("内置清单扩池 13 个已验 jar", 13, JarAutoSearch.BUILTIN_JARS.size)
        val urls = JarAutoSearch.BUILTIN_JARS.map { it.url }
        assertEquals("内置 jar 不应重复", urls.size, urls.toSet().size)
        assertTrue("清单里应有 bizhangjie 的 custom_spider.jar", urls.any { it.contains("bizhangjie/CatVodSpider") })
        assertTrue("清单里应有 cluntop 的 gm.jar", urls.any { it.endsWith("/cluntop/tvbox/main/jar/gm.jar") })
        assertTrue("清单里应有 cluntop 的 xs.jar", urls.any { it.endsWith("/cluntop/tvbox/main/jar/xs.jar") })
        assertTrue("清单里应有 FongMi 的 custom_spider.jar", urls.any { it.contains("FongMi/CatVodSpider") })
        assertTrue("清单里应有 fty.jar", urls.any { it.endsWith("TVBoxRes/master/fty.jar") })
        assertTrue("每条都应写清来源与验证日期", JarAutoSearch.BUILTIN_JARS.all { it.note.contains("2026-12-1") })
    }

    @Test
    fun jarAutoSearch_resolveFieldUrl_keepsMd5AndResolvesRelative() {
        assertEquals(
            "裸绝对地址原样返回",
            "https://example.com/a.jar",
            JarAutoSearch.resolveFieldUrl("https://example.com/a.jar", "https://cfg.example.com/tv.json"),
        )
        assertEquals(
            "相对地址按配置 baseUrl 补全",
            "https://cfg.example.com/jar/a.jar",
            JarAutoSearch.resolveFieldUrl("jar/a.jar", "https://cfg.example.com/tv.json"),
        )
        assertEquals(
            "md5 后缀应保留",
            "https://example.com/a.jar;md5;0123456789abcdef0123456789abcdef",
            JarAutoSearch.resolveFieldUrl(
                "https://example.com/a.jar;md5;0123456789abcdef0123456789abcdef",
                null,
            ),
        )
        assertNull("空字段解析不出地址", JarAutoSearch.resolveFieldUrl("   ", null))
    }

    // ---------- (1) 自动找 jar：类→jar 缓存 ----------

    private var fakeNow = 1_000_000L
    private lateinit var cacheDir: File

    private fun newCache(): JarAutoSearch.ClassJarCache {
        cacheDir = Files.createTempDirectory("jar-cache68").toFile()
        return JarAutoSearch.ClassJarCache(File(cacheDir, "jar-class-cache.json")) { fakeNow }
    }

    @Test
    fun jarClassCache_positiveHitAndPersistence() {
        val cache = newCache()
        assertNull("没记过应命中不到", cache.lookupPositive("com.github.catvod.spider.XMVideo"))
        cache.putFound("com.github.catvod.spider.XMVideo", "https://example.com/xs.jar")
        assertEquals(
            "正缓存应命中",
            "https://example.com/xs.jar",
            cache.lookupPositive("com.github.catvod.spider.XMVideo"),
        )
        // 同一文件再建一个实例（模拟下次启动）仍应命中。
        val reopened = JarAutoSearch.ClassJarCache(File(cacheDir, "jar-class-cache.json")) { fakeNow }
        assertEquals(
            "正缓存应落盘持久化",
            "https://example.com/xs.jar",
            reopened.lookupPositive("com.github.catvod.spider.XMVideo"),
        )
        reopened.invalidate("com.github.catvod.spider.XMVideo")
        assertNull("invalidate 后应命中不到", reopened.lookupPositive("com.github.catvod.spider.XMVideo"))
    }

    @Test
    fun jarClassCache_negativeShortLivedAndExpires() {
        val cache = newCache()
        val tried = listOf("https://example.com/a.jar", "https://example.com/b.jar")
        cache.putNotFound("com.github.catvod.spider.NoSuch", tried)
        assertEquals("负缓存短期内应有效", tried, cache.lookupNegative("com.github.catvod.spider.NoSuch", tried))
        assertNull(
            "候选变了（加了新 jar）就应失效重查",
            cache.lookupNegative("com.github.catvod.spider.NoSuch", tried + "https://example.com/c.jar"),
        )
        fakeNow += JarAutoSearch.NEGATIVE_TTL_MS + 1
        assertNull("负缓存 24 小时后应过期", cache.lookupNegative("com.github.catvod.spider.NoSuch", tried))
    }

    @Test
    fun jarClassCache_negativeOrderSensitive_callersMustPassCanonicalOrder() {
        // v1.0.69 审计回归：lookupNegative 按列表全等比对（含顺序）；调用方
        // 记负缓存时必须传规范顺序的 candidates，不能传正缓存重排过的
        // ordered，否则负缓存永远命中不了、每次都全量重下全部候选 jar。
        val cache = newCache()
        val tried = listOf("https://example.com/a.jar", "https://example.com/b.jar")
        cache.putNotFound("com.github.catvod.spider.NoSuch", tried)
        assertNull(
            "只换顺序也应视为候选变了（重查，不挡新顺序）",
            cache.lookupNegative("com.github.catvod.spider.NoSuch", tried.reversed()),
        )
        assertEquals(
            "原顺序仍应命中",
            tried,
            cache.lookupNegative("com.github.catvod.spider.NoSuch", tried),
        )
    }

    @Test
    fun jarClassCache_corruptFileTreatedAsEmpty() {
        cacheDir = Files.createTempDirectory("jar-cache68-bad").toFile()
        val file = File(cacheDir, "jar-class-cache.json")
        file.writeText("{not json,,,")
        val cache = JarAutoSearch.ClassJarCache(file) { fakeNow }
        assertNull("损坏文件应当前空缓存、不抛错", cache.lookupPositive("com.github.catvod.spider.XMVideo"))
        assertNull("损坏文件负缓存也应查不到", cache.lookupNegative("com.github.catvod.spider.XMVideo", emptyList()))
        cache.putFound("com.github.catvod.spider.XMVideo", "https://example.com/xs.jar")
        assertEquals("损坏后仍能正常写缓存", "https://example.com/xs.jar", cache.lookupPositive("com.github.catvod.spider.XMVideo"))
    }

    // ---------- (3) “测试”用第一个真实分类 ----------

    @Test
    fun firstTestTypeId_picksFirstRealCategory() {
        val cats = listOf(
            MacCms.MacCategory("1", "电影", "0"),
            MacCms.MacCategory("2", "电视剧", "0"),
        )
        assertEquals("有分类应取第一个", "1", firstTestTypeId(cats))
        assertEquals("无分类应回空", "", firstTestTypeId(emptyList()))
        assertEquals(
            "第一个 id 为空时应取第一个非空 id",
            "5",
            firstTestTypeId(
                listOf(
                    MacCms.MacCategory("", "空", "0"),
                    MacCms.MacCategory(" 5 ", "剧", "0"),
                ),
            ),
        )
    }

    // ---------- (4) 远端下载镜像 fallback ----------

    @Test
    fun mirrorFallbackUrl_mapping() {
        assertEquals(
            "raw 域应映射到 gh-proxy 镜像",
            "https://mirror.ghproxy.com/https://raw.githubusercontent.com/o/r/main/a.py",
            AppHttp.mirrorFallbackUrl("https://raw.githubusercontent.com/o/r/main/a.py"),
        )
        assertNull("其他域不走镜像", AppHttp.mirrorFallbackUrl("https://example.com/a.py"))
        assertNull("http 的 raw 也不走镜像（只认 https 前缀）", AppHttp.mirrorFallbackUrl("http://raw.githubusercontent.com/o/r/main/a.py"))
        assertEquals(
            "前后空白应去掉再映射",
            "https://mirror.ghproxy.com/https://raw.githubusercontent.com/o/r/main/a.py",
            AppHttp.mirrorFallbackUrl("  https://raw.githubusercontent.com/o/r/main/a.py  "),
        )
    }

    @Test
    fun downloadWithMirrorFallback_mainFailsMirrorSucceeds() {
        val calls = mutableListOf<String>()
        val out = AppHttp.downloadWithMirrorFallback("https://raw.githubusercontent.com/o/r/main/a.py") { u ->
            calls += u
            if (u.startsWith("https://mirror.ghproxy.com/")) "mirror-bytes".toByteArray(Charsets.UTF_8)
            else throw IOException("connection closed")
        }
        assertEquals("镜像成功应返回镜像内容", "mirror-bytes", String(out, Charsets.UTF_8))
        assertTrue("主路应先试过", calls.any { it == "https://raw.githubusercontent.com/o/r/main/a.py" })
        assertTrue("镜像应只试一次", calls.count { it.startsWith("https://mirror.ghproxy.com/") } == 1)
    }

    @Test
    fun downloadWithMirrorFallback_bothFailErrorMentionsBothRoads() {
        try {
            AppHttp.downloadWithMirrorFallback("https://raw.githubusercontent.com/o/r/main/a.py") { u ->
                throw IOException("boom-$u")
            }
            fail("两路都失败应抛错")
        } catch (e: RuntimeException) {
            val msg = e.message ?: ""
            assertTrue("报错应写清主路", msg.contains("主路 https://raw.githubusercontent.com/o/r/main/a.py"))
            assertTrue(
                "报错应写清镜像路",
                msg.contains("镜像 https://mirror.ghproxy.com/https://raw.githubusercontent.com/o/r/main/a.py"),
            )
        }
    }

    @Test
    fun downloadWithMirrorFallback_nonRawDomainNoMirror() {
        var calls = 0
        try {
            AppHttp.downloadWithMirrorFallback("https://example.com/a.py") {
                calls++
                throw IOException("boom")
            }
            fail("应抛错")
        } catch (e: IOException) {
            assertEquals("非 raw 域没有镜像，应原样抛主路错", "boom", e.message)
        }
        assertEquals("非 raw 域主路重试一次共 2 次，不走镜像", 2, calls)
    }

    @Test
    fun downloadWithMirrorFallback_mainRetrySucceedsWithoutMirror() {
        val calls = mutableListOf<String>()
        val out = AppHttp.downloadWithMirrorFallback("https://raw.githubusercontent.com/o/r/main/a.py") { u ->
            calls += u
            if (calls.size == 1) throw IOException("timeout")
            "ok".toByteArray(Charsets.UTF_8)
        }
        assertEquals("主路重试成功应返回主路内容", "ok", String(out, Charsets.UTF_8))
        assertEquals("主路重试成功就不应碰镜像", 0, calls.count { it.startsWith("https://mirror.ghproxy.com/") })
    }

    // ---------- (5-sg0) JS 宿主绑定 ----------

    /** 最小 JsHostApi 实现（只给绑定测试用；md5 返回可断言的标记值）。 */
    private class TestHost : JsHostApi {
        override fun req(url: String, optionsJson: String): String = "{}"
        override fun pdfh(html: String, rule: String): String = ""
        override fun pdfa(html: String, rule: String): String = ""
        override fun pd(html: String, rule: String, base: String): String = ""
        override fun pdfl(html: String, rule: String, base: String): String = ""
        override fun pj(json: String, path: String): String = ""
        override fun pjfa(json: String, path: String): String = ""
        override fun joinUrl(base: String, rel: String): String = base + rel
        override fun md5(text: String): String = "md5:$text"
        override fun base64Encode(text: String): String =
            java.util.Base64.getEncoder().encodeToString(text.toByteArray(Charsets.UTF_8))

        override fun base64Decode(text: String): String =
            String(java.util.Base64.getDecoder().decode(text.trim()), Charsets.UTF_8)

        override fun jsonpath(json: String, expr: String): String = ""
        override fun log(msg: String) {}
        override fun getItem(key: String): String = ""
        override fun setItem(key: String, value: String) {}

        // ---- v1.0.72 JsHostApi 新增方法桩（只给绑定测试用；返回最简默认值） ----
        override fun getCookie(url: String, sessionId: String): String = ""
        override fun setCookie(url: String, cookie: String, sessionId: String): String = ""
        override fun getUserAgent(): String = ""
        override fun proxyUrl(paramsJson: String, local: String): String = ""
        override fun danmakuUrl(id: String): String = ""
        override fun emitDanmaku(id: String, itemJson: String): String = ""
        override fun cacheProbe(key: String, optionsJson: String): String = ""
        override fun cachePut(key: String, value: String, optionsJson: String): String = ""
        override fun cachePeek(key: String): String = ""
        override fun cacheClear(key: String): String = ""
        override fun localOp(operation: String, key: String, value: String): String = ""
        override fun session(): String = ""
        override fun closeSession(sessionId: String): String = ""
        override fun sleep(ms: String, sessionId: String): String = ""
        override fun openStream(url: String, optionsJson: String): String = ""
        override fun streamRead(token: String, size: String): String = ""
        override fun streamClose(token: String): String = ""
        override fun streamBodyCreate(contentBase64: String): String = ""
        override fun socketConnect(url: String, optionsJson: String): String = ""
        override fun socketSend(socketId: String, text: String, base64: String): String = ""
        override fun socketPoll(socketId: String): String = ""
        override fun socketClose(socketId: String, cancel: String): String = ""
        override fun sha256(text: String): String = ""
        override fun randomX(size: String): String = ""
        override fun aesX(mode: String, encrypt: String, input: String, inBase64: String, key: String, iv: String, outBase64: String): String = ""
        override fun desX(mode: String, encrypt: String, input: String, inBase64: String, key: String, iv: String, outBase64: String): String = ""
        override fun rsaX(mode: String, pub: String, encrypt: String, input: String, inBase64: String, key: String, outBase64: String): String = ""
        override fun evalJs(source: String, optionsJson: String): String = ""
        override fun dialog(optionsJson: String, callbackId: String): String = ""
        override fun openWeb(url: String): String = ""
    }

    @Test
    fun jsHostApi_helperResolvesToInterface() {
        val clazz = JsEngine.hostInterfaceClass()
        assertEquals("应解析出 JsHostApi", "com.ayu.video.JsHostApi", clazz.name)
        assertTrue("解析出的类必须是接口（QuickJs.set 只认接口）", clazz.isInterface)
    }

    @Test
    fun jsHostApi_bindViaHelper_realQuickJsSet() {
        val js = QuickJs.create()
        try {
            JsEngine.bindHost(js, TestHost())
            val out = js.evaluate("__host.md5('abc')", "bind-test.js")
            assertEquals("真实 set() 绑定后 JS 应能调到宿主方法", "md5:abc", out)
        } finally {
            js.close()
        }
    }

    /** 从 user.dir 向上找 app/proguard-rules.pro（与 Fix60Test 同款写法）。 */
    private fun proguardFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val direct = File(dir, "proguard-rules.pro")
            if (direct.isFile) return direct
            val nested = File(dir, "app/proguard-rules.pro")
            if (nested.isFile) return nested
            dir = dir.parentFile
        }
        fail("找不到 proguard-rules.pro（从 user.dir 向上找）")
        throw IllegalStateException("unreachable")
    }

    @Test
    fun proguard_keepsJsHostApiInterfaceAndImplementors() {
        val text = proguardFile().readText()
        assertTrue(
            "proguard 必须 keep JsHostApi 接口（QuickJs.set 只认接口，R8 改名/剪掉即炸）",
            text.contains("-keep interface com.ayu.video.JsHostApi"),
        )
        assertTrue(
            "proguard 必须 keep 所有 JsHostApi 实现类（R8 不许把它们合并成 sg0/zb0 这类 concrete 类）",
            text.contains("-keep class * implements com.ayu.video.JsHostApi"),
        )
    }

    // ---------- (7) 传输层诊断与中断重试 ----------

    @Test
    fun transportFailureKind_classification() {
        assertEquals(AppHttp.TransportFailureKind.DNS_FAILED, AppHttp.classifyTransportFailure(UnknownHostException("x")))
        assertEquals(AppHttp.TransportFailureKind.TIMEOUT, AppHttp.classifyTransportFailure(SocketTimeoutException("timeout")))
        assertEquals(
            AppHttp.TransportFailureKind.BODY_TRUNCATED,
            AppHttp.classifyTransportFailure(IOException("unexpected end of stream on http://example.com/api")),
        )
        assertEquals(
            AppHttp.TransportFailureKind.BODY_TRUNCATED,
            AppHttp.classifyTransportFailure(IOException("connection closed")),
        )
        assertEquals(
            AppHttp.TransportFailureKind.CONNECTION_RESET,
            AppHttp.classifyTransportFailure(IOException("Connection reset by peer")),
        )
        assertEquals(
            AppHttp.TransportFailureKind.CANCELED,
            AppHttp.classifyTransportFailure(IOException("Canceled")),
        )
        assertEquals(
            AppHttp.TransportFailureKind.CONNECTION_FAILED,
            AppHttp.classifyTransportFailure(IOException("Socket closed")),
        )
        assertEquals(
            AppHttp.TransportFailureKind.UNKNOWN,
            AppHttp.classifyTransportFailure(RuntimeException("HTTP 404")),
        )
    }

    @Test
    fun transportFailure_isRetryableBodyInterruption() {
        assertTrue("响应中途截断应可重试", AppHttp.isRetryableBodyInterruption(IOException("unexpected end of stream on http://x")))
        assertTrue("连接被重置应可重试", AppHttp.isRetryableBodyInterruption(IOException("Connection reset")))
        assertFalse("超时不应重试", AppHttp.isRetryableBodyInterruption(SocketTimeoutException("timeout")))
        assertFalse("取消不应重试", AppHttp.isRetryableBodyInterruption(IOException("Canceled")))
        assertFalse("Socket closed（取消的常见形态）不应重试", AppHttp.isRetryableBodyInterruption(IOException("Socket closed")))
        assertFalse("DNS 失败不应重试", AppHttp.isRetryableBodyInterruption(UnknownHostException("x")))
    }

    @Test
    fun transportFailure_describeWritesKindAndDiag() {
        val diag = AppHttp.TransportDiag().apply {
            host = "api.example.com"
            peerIp = "1.2.3.4"
            connectionReused = true
        }
        val text = AppHttp.describeTransportFailure(IOException("unexpected end of stream on http://api.example.com/x"), diag)
        assertTrue("文案应写清失败种类", text.contains("响应中途截断"))
        assertTrue("文案应写清解析出的 IP", text.contains("1.2.3.4"))
        assertTrue("文案应写清连接是池复用", text.contains("连接池复用"))
        assertTrue("文案应保留原始信息", text.contains("unexpected end of stream"))
    }

    @Test
    fun transportDiag_summaryWithoutData() {
        val text = AppHttp.TransportDiag().summary()
        assertTrue("没解析出 IP 应明写", text.contains("未解析出"))
        assertTrue("没建连应明写", text.contains("未建连"))
    }

    // ---------- (7) 端到端：本地 HttpServer 验重试 ----------

    private var server: HttpServer? = null
    private var base: String = ""
    private val truncCalls = AtomicInteger(0)
    private val alwaysTruncCalls = AtomicInteger(0)
    private val slowCalls = AtomicInteger(0)

    @Before
    fun setUpServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/trunc-once") { ex ->
                val n = truncCalls.incrementAndGet()
                if (n == 1) {
                    // 宣称 100 字节，只写 10 字节就关——客户端读体中途断开。
                    val bytes = "0123456789".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, 100)
                    ex.responseBody.use { it.write(bytes) }
                } else {
                    val bytes = "hello-world".toByteArray(Charsets.UTF_8)
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
            }
            createContext("/trunc-always") { ex ->
                alwaysTruncCalls.incrementAndGet()
                val bytes = "0123456789".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, 100)
                ex.responseBody.use { it.write(bytes) }
            }
            createContext("/slow") { ex ->
                slowCalls.incrementAndGet()
                Thread.sleep(1500)
                val bytes = "slow".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            start()
        }
        base = "http://127.0.0.1:${server!!.address.port}"
    }

    @After
    fun tearDownServer() {
        server?.stop(0)
        server = null
    }

    @Test
    fun httpGet_bodyTruncatedOnce_retriesWithFreshConnectionAndSucceeds() {
        val diag = AppHttp.TransportDiag()
        val r = AppHttp.get("$base/trunc-once", emptyMap(), 5_000, 16 * 1024 * 1024, allowLocal = true, diag = diag)
        assertEquals("重试后应拿到完整 body", "hello-world", r.text())
        assertEquals("读体截断应只重试一次（首次 + 重试 = 2 次请求）", 2, truncCalls.get())
        assertTrue("诊断应记下重试过", diag.retriedWithFreshConnection)
        assertEquals("对端 IP 应记下本机地址", "127.0.0.1", diag.peerIp)
    }

    @Test
    fun httpGet_bodyTruncatedAlways_failsAfterOneRetryWithBothAttempts() {
        val diag = AppHttp.TransportDiag()
        try {
            AppHttp.get("$base/trunc-always", emptyMap(), 5_000, 16 * 1024 * 1024, allowLocal = true, diag = diag)
            fail("两次都截断应抛错")
        } catch (e: IOException) {
            val msg = e.message ?: ""
            assertTrue("报错应写清两次尝试", msg.contains("两次尝试都失败"))
            assertTrue("报错应写清首次结果", msg.contains("首次"))
            assertTrue("报错应写清重试结果", msg.contains("重试（新连接）"))
            assertTrue("报错应含传输诊断", msg.contains("传输诊断"))
        }
        assertEquals("两次都截断也只重试一次", 2, alwaysTruncCalls.get())
        assertTrue("诊断应记下重试过", diag.retriedWithFreshConnection)
    }

    @Test
    fun httpGet_timeoutNotRetried() {
        val diag = AppHttp.TransportDiag()
        try {
            AppHttp.get("$base/slow", emptyMap(), 300, 16 * 1024 * 1024, allowLocal = true, diag = diag)
            fail("超时应抛错")
        } catch (e: IOException) {
            assertTrue(
                "超时文案应能归类为超时",
                AppHttp.classifyTransportFailure(e) == AppHttp.TransportFailureKind.TIMEOUT,
            )
        }
        assertEquals("超时不应重试（只发一次请求）", 1, slowCalls.get())
        assertFalse("超时不应记重试", diag.retriedWithFreshConnection)
    }
}
