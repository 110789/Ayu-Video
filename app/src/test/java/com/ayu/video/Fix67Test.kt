package com.ayu.video

import com.github.catvod.net.ChallengeDetector
import com.github.catvod.net.ChallengeException
import com.github.catvod.net.Net
import com.github.catvod.net.NetOptions
import com.github.catvod.net.VerifiedCookieStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
import java.util.concurrent.TimeUnit

/**
 * v1.0.67 单测（Cookie 万能自动化——WebView 同步）。
 * - ChallengeDetector：纯函数判定（403/503 + 特征词；cf-mitigated 头；
 *   挑战平台表单任一状态码；正常空列表与年龄确认页不误判；body-only 规则）。
 * - ChallengeException：字段与文案（只带 URL/状态码/特征词名，不带响应体）。
 * - VerifiedCookieStore：JVM 护栏（无 Android context 时全部静默 no-op、
 *   不抛错）+ parentDomain 纯函数（反射）。
 * - ChallengeGate：requiredFrom（直接 / cause 链 / CHALLENGE_REQUIRED 文案 /
 *   非挑战返回 null）+ withRetry（成功重试一次；取消/失败抛原错；非挑战不验）。
 * - Net.request：本地 HttpServer 端到端——403 验证页抛 ChallengeException，
 *   普通 404 仍走 Result.failure（不抛）。
 * - performJsReq：本地 HttpServer 端到端——403 验证页抛 ChallengeException，
 *   正常 200 返回 JSON。
 * 未覆盖（JVM 测不到）：VerifiedCookieStore 持久化合并与 UA 强制——
 * JVM 上 Runtime.context() 为 null，store 全是 no-op，buildRequest 里
 * 的合并分支走不到；与 WebViewCookieStore/AgeGateCookies 的合并形态一致，
 * 待真机验（NOTES.md §60 清单）。ChallengeVerifier 的 WebView 编排
 * （后台悄悄过 / 弹给用户点 / 轮询 clearance）同样只走真机。
 * Python 侧（pybridge is_challenge / ChallengeError / 同步 Cookie 应用）
 * 由构建机系统 Python 冒烟覆盖（见 /tmp/test_pybridge_v1067.py）。
 */
class Fix67Test {

    private var server: HttpServer? = null
    private var base: String = ""

    private val cfBody = """
        <html><head><title>Just a moment...</title></head>
        <body><div id="cf-challenge">Please verify you are human</div>
        <script src="/cdn-cgi/challenge-platform/scripts/jsd/main.js"></script></body></html>
    """.trimIndent()

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/challenge") { ex ->
                val bytes = cfBody.toByteArray(Charsets.UTF_8)
                ex.responseHeaders.set("Content-Type", "text/html")
                ex.sendResponseHeaders(403, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            createContext("/notfound") { ex ->
                val bytes = "no such page".toByteArray(Charsets.UTF_8)
                ex.sendResponseHeaders(404, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            createContext("/ok") { ex ->
                val bytes = """{"list":[]}""".toByteArray(Charsets.UTF_8)
                ex.responseHeaders.set("Content-Type", "application/json")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            start()
        }
        base = "http://127.0.0.1:${server!!.address.port}"
    }

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    private fun headers(vararg pairs: Pair<String, List<String>>): Map<String, List<String>> =
        mapOf(*pairs)

    // 注：本文件 v1.0.67 时曾钉版本号（version_1_0_67），v1.0.68 起版
    // 本钉子只留最新版 Fix68Test 一处，旧钉已删——否则每次升版旧钉必炸。

    // ---------- ChallengeDetector ----------

    @Test
    fun detector_403WithCfMarkers_isChallenge() {
        assertTrue(ChallengeDetector.isChallenge(403, null, cfBody))
        val markers = ChallengeDetector.findMarkers(403, null, cfBody)
        // 命中 4 个特征词，按 MARKERS 顺序只取前 3 个（"just a moment"
        // 排第 4 被截掉，见 503 单独测它）。
        assertEquals(3, markers.size)
        assertTrue(markers.contains("/cdn-cgi/challenge-platform/"))
        assertTrue(markers.contains("cf-challenge"))
        assertTrue(markers.contains("verify you are human"))
    }

    @Test
    fun detector_503WithJustAMoment_isChallenge() {
        assertTrue(ChallengeDetector.isChallenge(503, null, "<title>Just a moment...</title>"))
    }

    @Test
    fun detector_cfMitigatedHeader_anyStatus_isChallenge() {
        assertTrue(ChallengeDetector.isChallenge(200, headers("cf-mitigated" to listOf("challenge")), "ok"))
        assertEquals(
            listOf("cf-mitigated: challenge"),
            ChallengeDetector.findMarkers(200, headers("CF-Mitigated" to listOf("Challenge")), "ok"),
        )
    }

    @Test
    fun detector_challengePlatformForm_anyStatus_isChallenge() {
        val body = """<form action="/cdn-cgi/challenge-platform/h/g/generate/ov1/...">"""
        assertTrue(ChallengeDetector.isChallenge(200, null, body))
    }

    @Test
    fun detector_200NormalJson_notChallenge() {
        assertFalse(ChallengeDetector.isChallenge(200, null, """{"code":1,"list":[{"vod_id":1}]}"""))
    }

    @Test
    fun detector_200EmptyList_notChallenge() {
        // 正常空列表（站真没数据）不要误判成验证。
        assertFalse(ChallengeDetector.isChallenge(200, null, """{"list":[]}"""))
        assertTrue(ChallengeDetector.findMarkers(200, null, """{"list":[]}""").isEmpty())
    }

    @Test
    fun detector_403GenericWithoutMarkers_notChallenge() {
        assertFalse(ChallengeDetector.isChallenge(403, null, "Forbidden"))
        assertFalse(ChallengeDetector.isChallenge(403, null, ""))
    }

    @Test
    fun detector_200TurnstileWidgetOnly_notChallenge() {
        // 200 正常页里嵌 Turnstile 挂件不算（只在 403/503 时认一般特征词）。
        assertFalse(ChallengeDetector.isChallenge(200, null, """<div class="cf-turnstile"></div>"""))
    }

    @Test
    fun detector_200AgeGatePage_notChallenge() {
        assertFalse(ChallengeDetector.isChallenge(200, null, """<div id="age_disclaimer">You must be 18</div>"""))
    }

    @Test
    fun detector_bodyOnly_challengePlatformTrue_plainCaptchaFalse() {
        assertTrue(ChallengeDetector.isChallengeBodyOnly(cfBody))
        assertTrue(ChallengeDetector.isChallengeBodyOnly("""<script src="https://challenges.cloudflare.com/turnstile/v0/api.js">"""))
        assertFalse(ChallengeDetector.isChallengeBodyOnly("please solve the captcha below"))
        assertFalse(ChallengeDetector.isChallengeBodyOnly(""))
    }

    // ---------- ChallengeException ----------

    @Test
    fun challengeException_fieldsAndMessage() {
        val e = ChallengeException("https://example.com/x", 403, listOf("cf-challenge", "just a moment"))
        assertEquals("https://example.com/x", e.url)
        assertEquals(403, e.status)
        assertEquals(listOf("cf-challenge", "just a moment"), e.markers)
        assertTrue(e.message!!.contains("example.com"))
        assertTrue(e.message!!.contains("403"))
        assertFalse(e.message!!.contains("verify you are human"))
    }

    // ---------- VerifiedCookieStore（JVM 护栏 + parentDomain） ----------

    @Test
    fun verifiedCookieStore_jvmGuards_noThrow() {
        // JVM 上无 Android context：全部静默 no-op，不抛错、不返回值。
        VerifiedCookieStore.save("https://www.example.com/x", "cf_clearance=abc; Path=/", "UA/1")
        assertNull(VerifiedCookieStore.cookieFor("https://www.example.com/x"))
        assertNull(VerifiedCookieStore.userAgentFor("https://www.example.com/x"))
        assertFalse(VerifiedCookieStore.hasVerified("https://www.example.com/x"))
        VerifiedCookieStore.noteClearance("https://www.example.com/x", "UA/1")
        VerifiedCookieStore.clearFor("https://www.example.com/x")
        VerifiedCookieStore.clearAll()
    }

    private fun parentDomain(host: String?): String? {
        val m = VerifiedCookieStore::class.java.getDeclaredMethod("parentDomain", String::class.java)
        m.isAccessible = true
        return m.invoke(null, host) as String?
    }

    @Test
    fun verifiedCookieStore_parentDomain() {
        // 去一级标签（无点时返回 null）："com" 不是可存 Cookie 的父域，
        // 读时上查到它查无记录即止，无害。
        assertEquals("example.com", parentDomain("www.example.com"))
        assertEquals("com", parentDomain("example.com"))
        assertEquals("b.example.co.uk", parentDomain("a.b.example.co.uk"))
        assertNull(parentDomain("localhost"))
        assertNull(parentDomain(null))
        assertNull(parentDomain(""))
    }

    // ---------- ChallengeGate ----------

    @Test
    fun gate_requiredFrom_directChallengeException() {
        val req = ChallengeGate.requiredFrom(ChallengeException("https://example.com/x", 403, listOf("cf-challenge")))
        assertEquals("https://example.com/x", req?.url)
        assertEquals(403, req?.status)
        assertEquals(listOf("cf-challenge"), req?.markers)
    }

    @Test
    fun gate_requiredFrom_causeChain() {
        val root = ChallengeException("https://example.com/y", 503, listOf("just a moment"))
        val wrapped = RuntimeException("请求失败", IllegalStateException("wrap", root))
        val req = ChallengeGate.requiredFrom(wrapped)
        assertEquals("https://example.com/y", req?.url)
        assertEquals(503, req?.status)
    }

    @Test
    fun gate_requiredFrom_pyChallengeMessage() {
        val py = RuntimeException(
            "py.detailContent 失败：com.chaquo.python.PyException: " +
                "CHALLENGE_REQUIRED url=https://example.com/z status=403 markers=cf-challenge,just a moment",
        )
        val req = ChallengeGate.requiredFrom(py)
        assertEquals("https://example.com/z", req?.url)
        assertEquals(403, req?.status)
        assertEquals(listOf("cf-challenge", "just a moment"), req?.markers)
    }

    @Test
    fun gate_requiredFrom_pyChallengeMessage_statusNone() {
        val py = RuntimeException("CHALLENGE_REQUIRED url=https://example.com/z status=None markers=challenges.cloudflare.com")
        val req = ChallengeGate.requiredFrom(py)
        assertEquals("https://example.com/z", req?.url)
        assertNull(req?.status)
    }

    @Test
    fun gate_requiredFrom_nonChallenge_null() {
        assertNull(ChallengeGate.requiredFrom(RuntimeException("boom")))
        assertNull(ChallengeGate.requiredFrom(null))
        assertNull(ChallengeGate.requiredFrom(IllegalStateException("CHALLENGE_REQUIRED url=")))
    }

    @Test
    fun gate_withRetry_successRetriesOnce() = runBlocking {
        var calls = 0
        var verifies = 0
        val out = ChallengeGate.withRetry(
            verify = { _: ChallengeGate.Required ->
                verifies++
                ChallengeVerifier.VerifyOutcome.Success
            },
        ) {
            calls++
            if (calls == 1) throw ChallengeException("https://example.com/x", 403, listOf("cf-challenge"))
            "done"
        }
        assertEquals("done", out)
        assertEquals(2, calls)
        assertEquals(1, verifies)
    }

    @Test
    fun gate_withRetry_cancelledRethrowsOriginal() = runBlocking {
        var calls = 0
        val original = ChallengeException("https://example.com/x", 403, listOf("cf-challenge"))
        try {
            ChallengeGate.withRetry(
                verify = { _: ChallengeGate.Required -> ChallengeVerifier.VerifyOutcome.Cancelled },
            ) {
                calls++
                throw original
            }
            fail("应抛原错")
        } catch (e: ChallengeException) {
            assertEquals(original, e)
        }
        assertEquals(1, calls)
    }

    @Test
    fun gate_withRetry_failedRethrowsOriginal() = runBlocking {
        var calls = 0
        val original = ChallengeException("https://example.com/x", 403, listOf("cf-challenge"))
        try {
            ChallengeGate.withRetry(
                verify = { _: ChallengeGate.Required -> ChallengeVerifier.VerifyOutcome.Failed("超时") },
            ) {
                calls++
                throw original
            }
            fail("应抛原错")
        } catch (e: ChallengeException) {
            assertEquals(original, e)
        }
        assertEquals(1, calls)
    }

    @Test
    fun gate_withRetry_nonChallengeNeverVerifies() = runBlocking {
        var verifies = 0
        try {
            ChallengeGate.withRetry(
                verify = { _: ChallengeGate.Required ->
                    verifies++
                    ChallengeVerifier.VerifyOutcome.Success
                },
            ) { throw IllegalStateException("boom") }
            fail("应抛原错")
        } catch (e: IllegalStateException) {
            assertEquals("boom", e.message)
        }
        assertEquals(0, verifies)
    }

    @Test
    fun gate_withRetry_fakeBackendVerify() = runBlocking {
        // ChallengeVerifier.backend 注入假实现：verify 走假后端，不碰真 WebView。
        val fake = object : ChallengeVerifyBackend {
            override suspend fun verify(url: String, siteKey: String): ChallengeVerifier.VerifyOutcome =
                ChallengeVerifier.VerifyOutcome.Success
        }
        ChallengeVerifier.backend = fake
        try {
            assertEquals(
                ChallengeVerifier.VerifyOutcome.Success,
                ChallengeVerifier.verify("https://example.com/x", "k"),
            )
        } finally {
            ChallengeVerifier.backend = null
        }
    }

    // ---------- Net.request 端到端 ----------

    @Test
    fun netRequest_challengePage_throwsChallengeException() {
        val net = Net()
        try {
            net.request("$base/challenge", NetOptions.from("{}"))
            fail("验证页应抛 ChallengeException")
        } catch (e: ChallengeException) {
            assertEquals(403, e.status)
            assertTrue(e.markers.isNotEmpty())
            assertTrue(e.url.contains("/challenge"))
        }
    }

    @Test
    fun netRequest_plain404_returnsResultNotThrow() {
        val net = Net()
        val result = net.request("$base/notfound", NetOptions.from("{}"))
        assertEquals(404, result.code)
        assertNull(result.error)
    }

    // ---------- performJsReq 端到端 ----------

    @Test
    fun performJsReq_challengePage_throwsChallengeException() {
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        try {
            performJsReq("$base/challenge", "{}", emptyMap(), 5000, client, 1_000_000, allowLocal = true)
            fail("验证页应抛 ChallengeException")
        } catch (e: ChallengeException) {
            assertEquals(403, e.status)
        }
    }

    @Test
    fun performJsReq_normal200_returnsJson() {
        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val out = performJsReq("$base/ok", "{}", emptyMap(), 5000, client, 1_000_000, allowLocal = true)
        assertTrue(out.contains("\"code\":200") || out.contains("\"code\": 200"))
        assertTrue(out.contains("list"))
    }
}
