package com.ayu.video

import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.HttpAuthHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.github.catvod.net.ChallengeException
import com.github.catvod.net.VerifiedCookieStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

/**
 * v1.0.67：Cookie 万能自动化——WebView 同步（通用兜底）。
 *
 * 触发：蜘蛛某次请求撞上验证页（ChallengeException / py 的
 * ChallengeError），Store 的 withChallengeRetry 认它调 verify()。
 * v1.0.66 的 RedTube 表驱动自动 Cookie 保留（轻量路径），本版是通用兜底。
 *
 * 流程：
 * 1. 后台悄悄过：隐藏 WebView（真实浏览器环境）打开目标地址，等
 *    Turnstile 自己跑完；cf_clearance 一出现（或页里验证特征消失）
 *    即成功，不打扰用户。
 * 2. 要点一下的：弹“需要验证”提示，把 WebView 展现给用户点一下；
 *    点完自动继续（轮询 CookieManager 看到 clearance 即成功），
 *    不用用户再手动重试。图片验证码 / hCaptcha 不自动点——只等用户
 *    在页面里自己完成，App 不代点。
 * 3. 通过后：从 CookieManager 读出该域名 Cookie（主要是 cf_clearance），
 *    按站点持久化存本地（VerifiedCookieStore，同时写进 CookieManager
 *    与共享内存 CookieJar，Net / py / JS 三路共用），注入后自动重试
 *    当次蜘蛛请求。
 * 4. UA 一致：用了同步来的 Cookie 的请求，蜘蛛必须用与 WebView 相同的
 *    UA（cf_clearance 绑定 UA 与 IP，换 UA 就不认）——UA 随 Cookie
 *    一起存进 VerifiedCookieStore，Net.buildRequest / performJsReq /
 *    pybridge 三路都按它强制。
 * 5. 过期重跑：凭证过期、之后某次请求又被挑战时，自动再跑一遍上面流程。
 *
 * 边界：Cookie 只存本地、不上传、不进日志与诊断；验证只在撞上挑战时
 * 触发，正常请求不受影响；不做登录墙绕过；一次只跑一个验证
 * （Semaphore(1)，第二个挑战排队等前一个完）。
 * 复用 WebViewSniffer.appContext（MainActivity.onCreate 里设）。
 */

/** 验证流程的后端（真机用 Android 实现；JVM 单测注入假实现）。 */
interface ChallengeVerifyBackend {
    suspend fun verify(url: String, siteKey: String): ChallengeVerifier.VerifyOutcome
}

object ChallengeVerifier {

    sealed interface VerifyOutcome {
        /** 验证通过，Cookie 已同步，可重试当次请求。 */
        data object Success : VerifyOutcome

        /** 用户点了取消。 */
        data object Cancelled : VerifyOutcome

        /** 验证失败（超时 / 内置浏览器不可用等），reason 只写原因不含 Cookie。 */
        data class Failed(val reason: String) : VerifyOutcome
    }

    /** 正在向用户展示的验证提示（MainActivity.App() 里收集渲染）。 */
    data class VerifyPrompt(val url: String, val host: String, val siteKey: String)

    private val _prompt = MutableStateFlow<VerifyPrompt?>(null)
    val prompt: StateFlow<VerifyPrompt?> = _prompt.asStateFlow()

    /** 测试注入的假后端（生产代码不设）；设了就优先用它，不碰真 WebView。 */
    @Volatile
    var backend: ChallengeVerifyBackend? = null

    private val verifySemaphore = Semaphore(1)

    /** 后台悄悄过的最长等待（Turnstile 通常 2–5 秒完成）。 */
    const val BACKGROUND_TIMEOUT_MS = 20_000L

    /** 弹给用户点验证的最长等待。 */
    const val INTERACTIVE_TIMEOUT_MS = 180_000L

    private val interactiveResult = AtomicReference<CompletableDeferred<VerifyOutcome>?>(null)
    @Volatile
    private var interactiveUrl: String? = null

    @Volatile
    private var interactiveUa: String? = null

    suspend fun verify(url: String, siteKey: String): VerifyOutcome {
        backend?.let { return it.verify(url, siteKey) }
        return verifySemaphore.withPermit {
            AndroidChallengeVerifyBackend.verify(url, siteKey)
        }
    }

    /** 弹出的验证页里用户点了“我已完成验证”：立即读 Cookie 保存并继续。 */
    fun onInteractiveDone(url: String) {
        if (url != interactiveUrl) return
        val ua = interactiveUa
        val cookie = readCookies(url)
        saveVerified(url, cookie, ua)
        interactiveResult.get()?.complete(VerifyOutcome.Success)
    }

    /** 弹出的验证页里用户点了取消。 */
    fun onInteractiveCancelled() {
        interactiveResult.get()?.complete(VerifyOutcome.Cancelled)
    }

    /** 轮询看到 clearance 时由内部调用（与按钮回调同一路完成）。 */
    internal fun completeInteractive(outcome: VerifyOutcome) {
        interactiveResult.get()?.complete(outcome)
    }

    /** 交互验证开始：记下待完成的 deferred 与当次 URL/UA，弹出提示。 */
    internal fun beginInteractive(
        deferred: CompletableDeferred<VerifyOutcome>,
        url: String,
        siteKey: String,
        userAgent: String,
    ) {
        interactiveResult.set(deferred)
        interactiveUrl = url
        interactiveUa = userAgent
        _prompt.value = VerifyPrompt(url, hostOf(url), siteKey)
    }

    /** 交互验证结束：收起提示，清掉待完成态。 */
    internal fun endInteractive() {
        _prompt.value = null
        interactiveResult.set(null)
        interactiveUrl = null
        interactiveUa = null
    }

    internal fun readCookies(url: String): String? {
        return try {
            CookieManager.getInstance().getCookie(url)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    internal fun hasClearance(url: String): Boolean {
        val cookie = readCookies(url) ?: return false
        return cookie.split(";").any { it.trim().startsWith("cf_clearance=") }
    }

    /** 验证通过后的保存：持久化记录 + WebViewSniffer 内存表（MacCms 海报路读它）。
     * Cookie 值不进日志。ua 为空时不覆盖已存 UA（VerifiedCookieStore 内判）。 */
    internal fun saveVerified(url: String, cookie: String?, userAgent: String?) {
        try {
            VerifiedCookieStore.save(url, cookie ?: "", userAgent ?: "")
            if (!cookie.isNullOrEmpty()) {
                WebViewSniffer.rememberCookie(url, cookie)
            }
        } catch (_: Exception) {
        }
    }

    internal fun hostOf(url: String): String = try {
        java.net.URL(url).host.lowercase()
    } catch (_: Exception) {
        url
    }
}

/** 真实现：隐藏 WebView 后台尝试 + 弹给用户点的交互验证。 */
private object AndroidChallengeVerifyBackend {

    suspend fun verify(url: String, siteKey: String): ChallengeVerifier.VerifyOutcome {
        val ctx = WebViewSniffer.appContext
            ?: return ChallengeVerifier.VerifyOutcome.Failed("内置浏览器不可用（未初始化）")
        return withContext(Dispatchers.Main) {
            var webView: WebView? = null
            try {
                webView = WebView(ctx.applicationContext)
                val settings = webView.settings
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // 不开 mixedContent ALWAYS_ALLOW（嗅探那路才放宽）：验证页
                // 是 https 站自己的挑战页，默认策略就够；也不挂 JS 桥、
                // 不输入账号密码。
                val userAgent = settings.userAgentString ?: ""
                var pageFinished = false
                var pageError = false
                webView.webViewClient = object : WebViewClient() {
                    // v1.0.89：目标地址带账号密码（userinfo）时应答
                    // Basic 挑战（只应答同 host），否则停在 401 页过
                    // 不了验证。
                    override fun onReceivedHttpAuthRequest(
                        view: WebView,
                        handler: HttpAuthHandler,
                        host: String,
                        realm: String,
                    ) {
                        val cred = AppHttp.userInfoCredentials(url)
                        val targetHost = try {
                            java.net.URL(url).host
                        } catch (_: Exception) {
                            null
                        }
                        if (cred != null && host.equals(targetHost, ignoreCase = true)) {
                            handler.proceed(cred.first, cred.second)
                        } else {
                            handler.cancel()
                        }
                    }

                    override fun onPageFinished(view: WebView, loadedUrl: String) {
                        super.onPageFinished(view, loadedUrl)
                        if (loadedUrl == view.url) pageFinished = true
                    }

                    override fun onReceivedError(
                        view: WebView,
                        request: WebResourceRequest,
                        error: WebResourceError,
                    ) {
                        super.onReceivedError(view, request, error)
                        if (request.isForMainFrame) pageError = true
                    }
                }
                webView.loadUrl(url)
                // 后台悄悄过：轮询 clearance Cookie 与页里验证特征。
                val bgDeadline = System.currentTimeMillis() + ChallengeVerifier.BACKGROUND_TIMEOUT_MS
                while (System.currentTimeMillis() < bgDeadline) {
                    if (ChallengeVerifier.hasClearance(url)) {
                        ChallengeVerifier.saveVerified(url, ChallengeVerifier.readCookies(url), userAgent)
                        return@withContext ChallengeVerifier.VerifyOutcome.Success
                    }
                    if (pageFinished && !pageError && pageHasNoChallenge(webView)) {
                        ChallengeVerifier.saveVerified(url, ChallengeVerifier.readCookies(url), userAgent)
                        return@withContext ChallengeVerifier.VerifyOutcome.Success
                    }
                    delay(500)
                }
                // 后台没过掉：弹给用户点一下。后台 WebView 先销毁（一次
                // 只留一个 WebView 活着；Cookie 走 CookieManager 共享，
                // 换一个实例不丢）。
                try {
                    webView.stopLoading()
                    webView.destroy()
                } catch (_: Exception) {
                }
                webView = null
                verifyInteractive(url, siteKey, userAgent)
            } catch (e: Exception) {
                ChallengeVerifier.VerifyOutcome.Failed("验证失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                try {
                    webView?.stopLoading()
                    webView?.destroy()
                } catch (_: Exception) {
                }
            }
        }
    }

    /** 页里是否已无验证特征（JS 只回 boolean，不把页面内容带回 Kotlin）。 */
    private suspend fun pageHasNoChallenge(webView: WebView): Boolean {
        val result = CompletableDeferred<Boolean>()
        try {
            webView.evaluateJavascript(
                "(function(){var t=(document.title||'')+' '+((document.body?document.body.innerText.slice(0,3000):''));" +
                    "return !/challenges\\.cloudflare\\.com|cf-challenge|just a moment|verify you are human/i.test(t);})()",
            ) { value -> result.complete(value?.trim() == "true") }
        } catch (_: Exception) {
            result.complete(false)
        }
        return withTimeoutOrNull(3_000) { result.await() } ?: false
    }

    /** 弹给用户点的交互验证：提示由 MainActivity 渲染，轮询 CookieManager 等 clearance。 */
    private suspend fun verifyInteractive(
        url: String,
        siteKey: String,
        userAgent: String,
    ): ChallengeVerifier.VerifyOutcome = coroutineScope {
        val deferred = CompletableDeferred<ChallengeVerifier.VerifyOutcome>()
        ChallengeVerifier.beginInteractive(deferred, url, siteKey, userAgent)
        try {
            // 轮询：用户在弹出的页面里点完确认后，clearance 一出现即成功。
            val poller = launch(Dispatchers.Main) {
                while (true) {
                    delay(1_000)
                    if (ChallengeVerifier.hasClearance(url)) {
                        ChallengeVerifier.saveVerified(url, ChallengeVerifier.readCookies(url), userAgent)
                        ChallengeVerifier.completeInteractive(ChallengeVerifier.VerifyOutcome.Success)
                        break
                    }
                }
            }
            try {
                withTimeoutOrNull(ChallengeVerifier.INTERACTIVE_TIMEOUT_MS) {
                    deferred.await()
                } ?: ChallengeVerifier.VerifyOutcome.Failed("验证超时（180 秒内未完成）")
            } finally {
                poller.cancel()
            }
        } finally {
            ChallengeVerifier.endInteractive()
        }
    }
}

/**
 * v1.0.67：验证触发的信号识别与“验证一次、重试一次”编排（纯逻辑，可单测）。
 * Store 的蜘蛛方法（spiderBrowse / spiderSearch / spiderDetail /
 * spiderPlayUrl / spiderHomeJson）都包它：第一次撞验证 → verify() →
 * 通过了再跑一次原调用；验证取消/失败时原样抛原错。
 */
object ChallengeGate {

    /** 一次验证请求（URL + 状态码 + 特征词名；不含响应体、不含 Cookie）。 */
    data class Required(val url: String, val status: Int?, val markers: List<String>)

    private val markerRegex = Regex("""CHALLENGE_REQUIRED\s+url=(\S+)\s+status=(\S+)\s+markers=([^\n]*)""")

    /** 从异常链里认出验证信号：Java 的 ChallengeException 直接认；py 的
     * ChallengeError 经 Chaquopy 包进 PyException 消息，认固定文案
     * "CHALLENGE_REQUIRED url=... status=... markers=..."；其他异常返回 null。 */
    fun requiredFrom(e: Throwable?): Required? {
        var cur = e
        while (cur != null) {
            if (cur is ChallengeException) {
                return Required(cur.url, cur.status, cur.markers)
            }
            cur.message?.let { msg ->
                markerRegex.find(msg)?.let { m ->
                    val status = m.groupValues[2].toIntOrNull()
                    val markers = m.groupValues[3].split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    return Required(m.groupValues[1], status, markers)
                }
            }
            cur = cur.cause
        }
        return null
    }

    /** 验证一次、重试一次。verify 由调用方传（生产走 ChallengeVerifier.verify，
     * 单测传假实现）。重试那次再撞验证即原样抛，不循环。 */
    suspend fun <T> withRetry(
        verify: suspend (Required) -> ChallengeVerifier.VerifyOutcome,
        block: suspend () -> T,
    ): T {
        try {
            return block()
        } catch (e: Exception) {
            val req = requiredFrom(e) ?: throw e
            return when (verify(req)) {
                is ChallengeVerifier.VerifyOutcome.Success -> block()
                else -> throw e
            }
        }
    }
}

/** 弹给用户点的验证对话框：内置 WebView 加载目标站，用户在里面点一下确认；
 * 通过后 ChallengeVerifier 的轮询看到 clearance 即自动继续并关掉本框。 */
@Composable
fun ChallengeVerifyDialog(prompt: ChallengeVerifier.VerifyPrompt) {
    Dialog(
        onDismissRequest = { ChallengeVerifier.onInteractiveCancelled() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // v1.0.82 玻璃：窗口真模糊 + 玻璃底 + 1px 玻璃描边（与 GlassAlertDialog
        // 同款；surface 在玻璃主题下是半透明色，直接用会透、深色下近乎透明）。
        // v1.0.85：底改轻透（dialogContainerColor，90% 不透明，与
        // GlassAlertDialog 默认底同款）——透一点但字不叠；只改底的
        // 透明度，描边与窗口真模糊不动。播放器弹窗不走这里。
        // v1.0.123 KSU：弹窗实底，不再窗口模糊/透出海报。
        Surface(
            // v1.0.82 玻璃：弹窗圆角改 GlassSheetRadius（24dp，预览弹窗值），不再是 28dp。
            shape = RoundedCornerShape(GlassSheetRadius),
            color = dialogContainerColor(resolveIsDark()),
            modifier = Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(16.dp)
                .border(1.dp, LocalGlass.current.border, RoundedCornerShape(GlassSheetRadius)),
        ) {
            Column(Modifier.fillMaxSize().padding(20.dp)) {
                Text("需要验证", style = MaterialTheme.typography.titleLarge)
                Text(
                    "该站要求验证你是真人（Cloudflare 人机验证）。请在下方页面点一下确认，" +
                        "验证通过后会自动继续，不用重新操作；验证信息只存本机，不上传。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
                )
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            // v1.0.89：同后台验证，带账密地址应答 Basic
                            // 挑战（只应答同 host）。
                            webViewClient = object : WebViewClient() {
                                override fun onReceivedHttpAuthRequest(
                                    view: WebView,
                                    handler: HttpAuthHandler,
                                    host: String,
                                    realm: String,
                                ) {
                                    val cred = AppHttp.userInfoCredentials(prompt.url)
                                    val targetHost = try {
                                        java.net.URL(prompt.url).host
                                    } catch (_: Exception) {
                                        null
                                    }
                                    if (cred != null && host.equals(targetHost, ignoreCase = true)) {
                                        handler.proceed(cred.first, cred.second)
                                    } else {
                                        handler.cancel()
                                    }
                                }
                            }
                            loadUrl(prompt.url)
                        }
                    },
                    onRelease = { view ->
                        try {
                            view.stopLoading()
                            view.destroy()
                        } catch (_: Exception) {
                        }
                    },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                )
                Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    TextButton(onClick = { ChallengeVerifier.onInteractiveCancelled() }) {
                        Text("取消")
                    }
                    Spacer(Modifier.weight(1f))
                    Button(onClick = { ChallengeVerifier.onInteractiveDone(prompt.url) }) {
                        Text("我已完成验证")
                    }
                }
            }
        }
    }
}
