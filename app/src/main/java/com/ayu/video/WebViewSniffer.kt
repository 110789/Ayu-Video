package com.ayu.video

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.HttpAuthHandler
import java.io.ByteArrayInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Collections
import java.util.LinkedHashMap

/**
 * v1.0.15 阶段 6：WebView 嗅探（任务 §27 第三步 + §26 隐藏 WebView 取验证 cookie）。
 *
 * 链路里的位置：直链失败 → parses JSON 接口逐个失败 → 走这里 → 最后才是
 * 静态页面嗅探（PageParser，不执行 JS）。只有 JS 渲染后才出直链的页面
 * （如 v.qq.com 播放器页、artPlayer + hls.js 动态取流的站），静态嗅探
 * 拿不到，本步用真 WebView 跑 JS、拦截网络请求里的 .m3u8/.mp4。
 *
 * 做法：隐藏 WebView（不 attach 到界面），loadUrl 时带站点 header；
 * shouldInterceptRequest 里认 MacCms.isVideoFormat 的地址，找到就停；
 * 超时（默认 15 秒）或页面加载完仍没找到就返回失败原因。
 *
 * 验证 cookie（任务 §26）：不管嗅到与否，结束后都读 CookieManager 里该
 * 站的 cookie，记进内存表（host → cookie）；后续同站请求（直链验活、
 * 解析接口）会带上这份 Cookie——过验证页的站，第一次嗅探取到 cookie，
 * 第二次再解析就能通。cookie 只放内存、不落盘，App 重启即失。
 *
 * 线程：WebView 必须在主线程建/用，本函数内部切 Dispatchers.Main；
 * 调用方在 IO 线程调没问题。JVM 单元测试里没有 WebView（android 存根
 * 会抛异常），测试注入 backend 假实现（见 WebViewSnifferTest 思路，
 * 实际在 ResolveChainTest 里注入）；真机上 backend 为空时走真实现。
 */
data class WebViewSniffResult(
    val url: String?,
    val cookie: String?,
    val reason: String,
    // v1.0.86：媒体请求实际带的请求头（Referer/UA/Cookie 等）。
    // 以前只回 URL，防盗链直链验活/播放丢头 403（NOTES §79）。
    val headers: Map<String, String> = emptyMap(),
    // 嗅到的是无后缀 HLS（靠 JS 钩子/内容识别）时为 true。
    val hls: Boolean = false,
)

interface WebViewSniffBackend {
    suspend fun sniff(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        clickSelectors: List<String> = WebViewSniffer.DEFAULT_CLICK_SELECTORS,
    ): WebViewSniffResult

    /** v1.0.86：带 click 脚本/选择器的嗅探。默认实现退回旧 sniff，
     * 测试假实现不用改；真实现覆盖它执行脚本。 */
    suspend fun sniffWithClick(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        click: String,
    ): WebViewSniffResult {
        val (selectors, _) = WebViewSniffer.clickPlan(click)
        return sniff(url, headers, timeoutMs, selectors)
    }
}

object WebViewSniffer {
    /** 测试注入的假实现（生产代码不设）；设了就优先用它，不碰真 WebView。 */
    @Volatile
    var backend: WebViewSniffBackend? = null

    /** MainActivity.onCreate 里设 applicationContext；没设时嗅探报“未初始化”。 */
    @Volatile
    var appContext: Context? = null

    // v1.0.47 P2-8：cookie 表 64 条上限（插入序 LinkedHashMap，满了
    // 淘汰最旧一条）——以前无上限，长期用 + 多站验证 cookie 只增不减。
    private const val MAX_COOKIES = 64
    private val cookieStore = Collections.synchronizedMap(LinkedHashMap<String, String>())

    // v1.0.96：嗅探并发恢复上限 1。v1.0.95 放宽到 2 后，通用
    // 嗅探与 type 0 接口嗅探两个隐藏 WebView 同时加载整页（含
    // 广告/统计资源），与解析请求和起播抢带宽、CPU，网速明显
    // 变差。排队等待计入预算（见 sniff），单许可不卡死。
    internal const val SNIFF_CONCURRENCY = 1
    private val sniffSemaphore = Semaphore(SNIFF_CONCURRENCY)

    // v1.0.96：先出预告/广告地址时等正片的上限。v1.0.95 等 4 秒，
    // 期间 WebView 继续加载页面抢带宽、解析结果迟迟不返回；
    // 钩子命中正片通常很快，2 秒足够区分。
    internal const val BAD_MEDIA_WAIT_MS = 2_000L

    // v1.0.43 P1-43：首个视频地址命中后继续等多久，看有无更高分地址。
    // v1.0.100 对照栖影 v0.8「首个候选后等 2.5 秒」：我们等 1.5 秒
    // 收集更高分候选、先出广告再等最多 2 秒正片，最坏总等更长、
    // 好候选起播更快，不改成固定 2.5 秒拖慢起播。
    const val CANDIDATE_WAIT_MS = 1500L

    // v1.0.100：嗅探无候选时重试静音播放+点播放键的间隔
    // （栖影 v0.8 每 2 秒一次；以前 1.5 秒、最多 3 次）。
    internal const val CLICK_RETRY_MS = 2_000L

    /**
     * v1.0.98：配置 rules 嗅探规则（整合 QiyingBox v0.7 的
     * include/exclude 思路，落到 TVBox 配置已有的 rules 形态；
     * 此前 rules 只解析计数、从不使用）。Store 导入/启动时写入，
     * 嗅探时只读。判定见 ruleVerdict：filter 命中排除候选，
     * rule 命中把无后缀地址也收为候选；不匹配 rule 的后缀媒体
     * 不拒绝（fail-open，不把规则当准入门，保护已有成功路径）。
     */
    @Volatile
    var rules: List<BoxRule> = emptyList()

    enum class RuleVerdict { NONE, INCLUDE, EXCLUDE }

    private fun regexOrLiteralHit(pattern: String, text: String): Boolean {
        if (pattern.isEmpty()) return false
        return try {
            Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(text)
        } catch (_: Exception) {
            text.contains(pattern, ignoreCase = true)
        }
    }

    /** rules 判定（纯函数，可单测）：host 命中（相等/子域/正则命中
     * host 或整址）才看该条；filter 先于 rule。 */
    internal fun ruleVerdict(url: String, rules: List<BoxRule>): RuleVerdict {
        if (rules.isEmpty()) return RuleVerdict.NONE
        val host = hostOf(url)
        for (r in rules) {
            val h = r.host.trim()
            if (h.isEmpty()) continue
            val hostHit = host.equals(h, ignoreCase = true) ||
                host.endsWith("." + h.lowercase()) ||
                regexOrLiteralHit(h, host) || regexOrLiteralHit(h, url)
            if (!hostHit) continue
            if (r.filters.any { regexOrLiteralHit(it, url) }) return RuleVerdict.EXCLUDE
            if (r.rules.any { regexOrLiteralHit(it, url) }) return RuleVerdict.INCLUDE
        }
        return RuleVerdict.NONE
    }

    // v1.0.98：无后缀请求内容探测上限（整合 QiyingBox v0.7
    // SniffActivity.probe 思路，只借逻辑并收紧边界）：对方对
    // 80 个未知 GET 全探测、3 并发，会抢带宽（v1.0.96 教训）；
    // 这里只探带媒体线索的请求、每嗅探最多 12 个、2 并发、
    // Range 只取前 512 字节、单探 3 秒、嗅探结束全取消。
    internal const val MAX_PROBES_PER_SNIFF = 12
    internal const val PROBE_TIMEOUT_MS = 3_000L
    private val staticExts = setOf(
        "js", "css", "png", "jpg", "jpeg", "gif", "webp", "svg", "ico",
        "woff", "woff2", "ttf", "otf", "json", "xml", "txt", "html", "htm",
    )

    /** 该网络请求值不值得内容探测（纯函数，可单测）：GET、非静态
     * 资源、非包装页（url=http/v=http/.html）、非广告类，且带媒体
     * 线索（Accept 声明媒体，或路径含 m3u8/playlist/hls/stream）。
     * 已是后缀媒体的走候选路，不重复探测。 */
    internal fun shouldProbeSniffRequest(url: String, method: String, accept: String): Boolean {
        if (!method.equals("GET", ignoreCase = true)) return false
        val lower = url.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (isSniffMedia(url)) return false
        if (lower.contains("url=http") || lower.contains("v=http")) return false
        if (PageParser.isBadMediaUrl(url)) return false
        val path = lower.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "")
        if (ext in staticExts || ext in nonVideoExts) return false
        val a = accept.lowercase()
        if (a.contains("mpegurl") || a.contains("dash+xml") || a.startsWith("video/")) return true
        return lower.contains("m3u8") || lower.contains("playlist") ||
            lower.contains("/hls") || lower.contains("stream")
    }

    /** 探测响应分类（纯函数，可单测）：正文 #EXTM3U / mpegurl /
     * dash+xml 算 hls；video 类型（非 mp2t 分片）/ ftyp / FLV 头算
     * mp4；其余 null 不收。 */
    internal fun probeMediaKind(contentType: String, head: ByteArray): String? {
        val type = contentType.lowercase()
        val text = String(head, Charsets.UTF_8)
        if (text.startsWith("#EXTM3U") || type.contains("mpegurl") ||
            type.contains("dash+xml")
        ) return "hls"
        if (type.startsWith("video/") && !type.contains("mp2t")) return "mp4"
        if (head.size >= 8 && String(head.copyOfRange(4, 8), Charsets.UTF_8) == "ftyp") return "mp4"
        if (text.startsWith("FLV")) return "mp4"
        return null
    }

    private fun hostOf(url: String): String = try {
        java.net.URL(url).host.lowercase()
    } catch (_: Exception) {
        ""
    }

    /** 记下某站验证后的 cookie（嗅探结束时调）。 */
    fun rememberCookie(url: String, cookie: String) {
        val host = hostOf(url)
        if (host.contains('.') && cookie.isNotEmpty()) {
            synchronized(cookieStore) {
                cookieStore[host] = cookie
                while (cookieStore.size > MAX_COOKIES) {
                    val oldest = cookieStore.keys.firstOrNull() ?: break
                    cookieStore.remove(oldest)
                }
            }
        }
    }

    /**
     * 取某地址所属站的已存 cookie，没有返回 ""。
     * v1.0.47 P2-8：精确 host 查不到时再试父域（逐级去一级子域，如
     * a.b.example.com → b.example.com → example.com）——以前只认
     * 精确 host，父域的验证 cookie 不会给子域 API 用。
     */
    fun cookieFor(url: String): String {
        val host = hostOf(url)
        if (host.isEmpty()) return ""
        // v1.0.101 P1-6：只给同站/父域，且父域至少两段——旧逻辑
        // 一路剥到 "com" 这种公共后缀，存过公共后缀 cookie 会发给
        // 全部 .com 站。rememberCookie 同样拒绝单段 host。
        var cur: String? = host
        while (cur != null && cur.contains('.')) {
            cookieStore[cur]?.let { return it }
            val dot = cur.indexOf('.')
            cur = if (dot < 0) null else cur.substring(dot + 1)
        }
        return ""
    }

    /** cookie 域是否适用于目标地址（纯函数）：同 host 或目标是
     * cookie 域的子域；父域 cookie 给子域，子域 cookie 不给父域/
     * 兄弟域。 */
    internal fun cookieDomainApplies(cookieUrl: String, targetUrl: String): Boolean {
        val domain = hostOf(cookieUrl)
        val host = hostOf(targetUrl)
        if (domain.isEmpty() || host.isEmpty() || !domain.contains('.')) return false
        return host == domain || host.endsWith(".$domain")
    }

    /** v1.0.101 P1-6：给真后端留的预算——比外层总预算少一截，
     * 后端内部超时先到、能把已收集候选带回来，而不是被外层
     * withTimeoutOrNull 取消后候选全丢。 */
    internal fun backendTimeoutMs(remainingMs: Long): Long =
        if (remainingMs > 1_000L) remainingMs - 300L else remainingMs.coerceAtLeast(1L)

    /** 测试用：清空内存 cookie 表。 */
    fun clearCookies() {
        cookieStore.clear()
    }

    /**
     * v1.0.23：有些站要点一下播放键才出地址（播放器是点击后才建 video
     * 标签/才发 m3u8 请求）。嗅探在页面加载完后按这些选择器点一遍
     * （buildClickJs 生成的 JS，一次 onPageFinished 只点一次）。
     * 选择器按常见播放按钮写法列出，调用方也可传自己的列表；空列表
     * 表示不自动点击。
     * v1.0.43 P1-43：点击选择器收窄到 video 容器内的播放键——以前
     * [class*=play] / [id*=play] / .play-btn / .btn-play 会点中页面上
     * 所有含 play 的元素，包括广告播放键，点到广告后页面跳转、嗅探
     * 失败。现在只点各播放器的大播放键、video 元素本身，以及播放器/
     * 视频容器内的播放键。
     */
    val DEFAULT_CLICK_SELECTORS: List<String> = listOf(
        ".vjs-big-play-button",
        ".prism-big-play-btn",
        ".dplayer-mobile-play",
        "video",
        "[class*=player] [class*=play]",
        "[class*=video] [class*=play]",
        "[id*=player] [class*=play]",
    )

    /**
     * v1.0.43 P1-43：从候选地址里挑分最高的（纯函数，可测）。分用
     * PageParser.scoreSource 的去广告分（hls 加分，preview/trailer/
     * ad 等 badMediaWords 扣 70 分）；分相同时取先嗅到的。
     */
    fun pickBestCandidate(candidates: List<PageParser.MediaSource>): String? {
        if (candidates.isEmpty()) return null
        candidates.forEach { PageParser.scoreSource(it) }
        return candidates.maxByOrNull { it.score }?.url
    }

    internal val nonVideoExts = setOf("mp3", "m4a", "aac", "wav", "flac", "ogg", "opus", "ts")

    /** 嗅探只收视频：isVideoFormat 里的音频与 .ts 分片（背景音乐、广告分片）不当候选。 */
    internal fun isSniffMedia(u: String): Boolean {
        if (!MacCms.isVideoFormat(u)) return false
        val path = u.substringBefore('?').substringBefore('#').lowercase()
        val ext = path.substringAfterLast('.', "")
        return ext !in nonVideoExts
    }

    /** 拦截到的一个视频地址记成候选（纯函数，可测）：类型按后缀判，
     * 分在 pickBestCandidate 里统一打。 */
    internal fun candidateFor(
        url: String,
        kind: String = "",
        // v1.0.100：rules include 命中标记（栖影候选评分 include+5，
        // 见 PageParser.scoreSource 的「规则命中」加分）。
        ruleInclude: Boolean = false,
    ): PageParser.MediaSource {
        val lower = url.substringBefore('?').substringBefore('#').lowercase()
        val type = if (lower.endsWith(".m3u8") || kind == "hls") "hls" else "mp4"
        val via = when {
            ruleInclude -> "规则命中"
            kind.isEmpty() -> "WebView嗅探"
            else -> "WebView脚本钩子"
        }
        return PageParser.MediaSource(url, type, via)
    }

    /**
     * 页内 JS 钩子：捕获 XHR/fetch 返回的 #EXTM3U 正文或 mpegurl/video 类型响应、
     * video.src 赋值与 setAttribute('src')、video 元素的 currentSrc——无后缀的流地址
     * shouldInterceptRequest 按后缀认不出，靠这里补。只通过 __sniff.found(url, kind)
     * 回报地址，不读写页面数据；脚本幂等，可重复注入。
     */
    const val HOOK_JS = """(function(){
if(window.__sn)return;window.__sn=1;
function abs(u){try{return new URL(u,location.href).href}catch(e){return ''}}
function rep(u,k){try{if(!u||typeof u!=='string')return;var a=abs(u);if(/^https?:\/\//i.test(a))__sniff.found(a,k||'')}catch(e){}}
try{var xo=XMLHttpRequest.prototype.open;XMLHttpRequest.prototype.open=function(m,u){var self=this;try{self.__su=u;self.addEventListener('load',function(){try{var t=(self.responseType===''||self.responseType==='text')?self.responseText:'';if(t&&t.indexOf('#EXTM3U')===0)rep(self.__su,'hls')}catch(e){}})}catch(e){}return xo.apply(this,arguments)}}catch(e){}
try{var f=window.fetch;if(f)window.fetch=function(i,o){var u=(typeof i==='string')?i:(i&&i.url);var p=f.apply(this,arguments);try{p.then(function(r){try{var ct=(r.headers.get('content-type')||'').toLowerCase();if(ct.indexOf('mpegurl')>=0){rep(u,'hls')}else if(ct.indexOf('video/')===0){rep(u,'mp4')}else if(ct===''||ct.indexOf('text/plain')===0||ct.indexOf('octet-stream')>=0){var rd=r.clone().body.getReader();rd.read().then(function(x){try{rd.cancel();if(x.value&&new TextDecoder().decode(x.value.subarray(0,7))==='#EXTM3U')rep(u,'hls')}catch(e){}})}}catch(e){}}).catch(function(){})}catch(e){}return p}}catch(e){}
try{var d=Object.getOwnPropertyDescriptor(HTMLMediaElement.prototype,'src');if(d&&d.set){Object.defineProperty(HTMLMediaElement.prototype,'src',{get:d.get,set:function(v){rep(v,'mp4');return d.set.call(this,v)},configurable:true})}}catch(e){}
try{var sa=Element.prototype.setAttribute;Element.prototype.setAttribute=function(k,v){try{if(String(k).toLowerCase()==='src'&&(this.tagName==='VIDEO'||this.tagName==='SOURCE'))rep(v,'mp4')}catch(e){}return sa.apply(this,arguments)}}catch(e){}
setInterval(function(){try{var vs=document.getElementsByTagName('video');for(var i=0;i<vs.length;i++){var s=vs[i].currentSrc||vs[i].src;if(s&&s.indexOf('blob:')!==0)rep(s,'mp4')}}catch(e){}},1000);
})();"""

    /**
     * 生成“点一遍选择器”的 JS（纯函数，可测）：每个选择器只取第一个匹配
     * 元素调 click()；video 元素调 play()（mediaPlaybackRequiresUserGesture
     * 已关）；全部包在 try 里，点不到/点失败不报错、不中断嗅探。
     * v1.0.47 P1-4：querySelector 只取第一个——以前 querySelectorAll
     * 循环点遍全部匹配元素，剧集列表/相关推荐/广告的播放键全被点中，
     * 点到广告会跳转、点到剧集列表会切集、嗅到错误剧集的地址。
     */
    fun buildClickJs(selectors: List<String>): String {
        if (selectors.isEmpty()) return ""
        val list = selectors.joinToString(",") { JSONObject.quote(it) }
        return "(function(){var s=[$list];for(var i=0;i<s.length;i++){try{" +
            "var el=document.querySelector(s[i]);" +
            "if(!el)continue;" +
            "if(el.tagName==='VIDEO'){el.muted=true;el.play().catch(function(){});}else{el.click();}" +
            "}catch(e){}}})();"
    }

    /**
     * v1.0.86：蜘蛛/站级/解析接口 click 分流（纯函数，可单测）——
     * FongMi 的 click 是在解析 WebView 里执行的 JS 脚本，TVBox 系
     * 也有只给 CSS 选择器的写法。像脚本（含 ;、()、document/window、
     * 赋值、function/箭头）就原样执行；像选择器就并进默认点击列表；
     * 空 click 只用默认列表。返回 (选择器列表, 脚本)。
     */
    internal fun clickPlan(click: String): Pair<List<String>, String> {
        val c = click.trim()
        if (c.isEmpty()) return DEFAULT_CLICK_SELECTORS to ""
        // 选择器里的 :nth-child(2) 也带括号，不能只看 '('；
        // 脚本认 ;/document/window/function/赋值/裸函数调用。
        val looksScript = c.contains(';') || c.contains('{') ||
            c.contains("document") || c.contains("window") || c.contains("function") ||
            c.contains("=>") || Regex("""(^|\s)(var|let|const)\s""").containsMatchIn(c) ||
            Regex("""[A-Za-z_$][\w$]*(\.[A-Za-z_$][\w$]*)+\s*=""").containsMatchIn(c) ||
            Regex("""^[A-Za-z_$][\w$]*(\.[A-Za-z_$][\w$]*)*\(.*\)$""").containsMatchIn(c)
        return if (looksScript) {
            DEFAULT_CLICK_SELECTORS to c
        } else {
            (listOf(c) + DEFAULT_CLICK_SELECTORS).distinct() to ""
        }
    }

    suspend fun sniff(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 15_000L,
        clickSelectors: List<String> = DEFAULT_CLICK_SELECTORS,
        clickScript: String = "",
    ): WebViewSniffResult {
        // v1.0.87：超时从排队开始计。以前 timeoutMs 是拿到单许可
        // 信号量之后才开始计，排在孤儿预解析后面的正式嗅探可以
        // 无限等、播放钮一直灰。现在排队 + 嗅探总时长封顶
        // timeoutMs，到时放弃并释放排队位置；手动取消同样立刻
        // 退出排队（withTimeoutOrNull 取消 withPermit 的等待）。
        val budget = timeoutMs.coerceAtLeast(1L)
        val started = System.nanoTime() / 1_000_000L
        val result = withTimeoutOrNull(budget) {
            sniffSemaphore.withPermit {
                val remaining = (budget - (System.nanoTime() / 1_000_000L - started))
                    .coerceAtLeast(1L)
                val backendBudget = backendTimeoutMs(remaining)
                val ctx = appContext
                if (clickScript.isNotBlank()) {
                    backend?.let {
                        return@withPermit it.sniffWithClick(url, headers, backendBudget, clickScript)
                    }
                    if (ctx == null) {
                        return@withPermit WebViewSniffResult(null, null, "内置浏览器嗅探不可用（未初始化）")
                    }
                    return@withPermit AndroidWebViewBackend(ctx)
                        .sniffWithClick(url, headers, backendBudget, clickScript)
                }
                backend?.let { return@withPermit it.sniff(url, headers, backendBudget, clickSelectors) }
                if (ctx == null) {
                    return@withPermit WebViewSniffResult(null, null, "内置浏览器嗅探不可用（未初始化）")
                }
                AndroidWebViewBackend(ctx).sniff(url, headers, backendBudget, clickSelectors)
            }
        }
        return result ?: WebViewSniffResult(
            null, null, "内置浏览器嗅探超时（${budget / 1000} 秒，含排队）",
        )
    }
}

/** JS 钩子回报通道：只接收地址字符串，长度/协议在回调里再校验。 */
private class SniffBridge(private val onFound: (String, String) -> Unit) {
    @android.webkit.JavascriptInterface
    fun found(url: String?, kind: String?) {
        if (url.isNullOrEmpty() || url.length > 2048) return
        onFound(url, kind.orEmpty())
    }
}

/** 真实现：隐藏 WebView + shouldInterceptRequest 拦截媒体地址。 */
private class AndroidWebViewBackend(private val ctx: Context) : WebViewSniffBackend {
    override suspend fun sniff(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        clickSelectors: List<String>,
    ): WebViewSniffResult = sniffInternal(url, headers, timeoutMs, clickSelectors, "")

    override suspend fun sniffWithClick(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        click: String,
    ): WebViewSniffResult {
        val (selectors, script) = WebViewSniffer.clickPlan(click)
        return sniffInternal(url, headers, timeoutMs, selectors, script)
    }

    private suspend fun sniffInternal(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        clickSelectors: List<String>,
        clickScript: String,
    ): WebViewSniffResult = withContext(Dispatchers.Main) {
        // v1.0.43 P1-43：首个视频地址先记为候选，不再立即返回；等
        // 1–2 秒看有无更高分地址再按去广告分挑最高分（见下面 loadUrl 后）。
        // shouldInterceptRequest 跑在 WebView 线程——候选用同步列表。
        val candidates = Collections.synchronizedList(ArrayList<PageParser.MediaSource>())
        val candidateHeaders = Collections.synchronizedMap(HashMap<String, Map<String, String>>())
        val first = CompletableDeferred<Unit>()
        // v1.0.98：无后缀请求有界内容探测（见 shouldProbeSniffRequest）。
        val probePool = java.util.concurrent.Executors.newFixedThreadPool(2)
        val probeSeen = Collections.synchronizedSet(HashSet<String>())
        val probeCount = java.util.concurrent.atomic.AtomicInteger(0)
        val probeCalls = Collections.synchronizedList(ArrayList<okhttp3.Call>())
        // v1.0.101 P1-6：结束标志——探测线程取消竞态时先查它，
        // 嗅探已结束就不再加候选/不再发请求，不留孤儿。
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        fun addCandidate(u: String, kind: String, hdrs: Map<String, String>) {
            if (finished.get()) return
            synchronized(candidates) {
                if (candidates.none { it.url == u }) {
                    candidates.add(
                        WebViewSniffer.candidateFor(
                            u, kind,
                            WebViewSniffer.ruleVerdict(u, WebViewSniffer.rules) ==
                                WebViewSniffer.RuleVerdict.INCLUDE,
                        ),
                    )
                    candidateHeaders[u] = hdrs
                }
            }
            if (!first.isCompleted) first.complete(Unit)
        }
        fun scheduleProbe(u: String, hdrs: Map<String, String>) {
            if (finished.get()) return
            if (!probeSeen.add(u)) return
            if (probeCount.incrementAndGet() > WebViewSniffer.MAX_PROBES_PER_SNIFF) return
            try {
                probePool.execute {
                    if (finished.get()) return@execute
                    try {
                        val builder = okhttp3.Request.Builder().url(u)
                            .header("Range", "bytes=0-511")
                        hdrs.forEach { (k, v) ->
                            if (!k.equals("Host", true) &&
                                !k.equals("Content-Length", true) &&
                                !k.equals("Accept-Encoding", true) &&
                                !k.equals("Range", true)
                            ) builder.header(k, v)
                        }
                        val call = AppHttp.client.newCall(builder.build())
                        call.timeout().timeout(
                            WebViewSniffer.PROBE_TIMEOUT_MS,
                            java.util.concurrent.TimeUnit.MILLISECONDS,
                        )
                        probeCalls.add(call)
                        if (finished.get()) {
                            call.cancel()
                            return@execute
                        }
                        call.execute().use { resp ->
                            if (resp.code !in 200..299) return@use
                            // minSdk 26 无 readNBytes，循环读满 512。
                            val buf = ByteArray(512)
                            var n = 0
                            resp.body?.byteStream()?.use { input ->
                                while (n < buf.size) {
                                    val r = input.read(buf, n, buf.size - n)
                                    if (r <= 0) break
                                    n += r
                                }
                            }
                            val head = buf.copyOf(n)
                            val kind = WebViewSniffer.probeMediaKind(
                                resp.header("Content-Type").orEmpty(), head,
                            ) ?: return@use
                            addCandidate(u, kind, hdrs)
                        }
                    } catch (_: Exception) {
                    }
                }
            } catch (_: Exception) {
            }
        }
        val start = System.nanoTime() / 1_000_000L
        var webView: WebView? = null
        try {
            webView = WebView(ctx.applicationContext)
            val settings: WebSettings = webView.settings
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            // v1052 part2 P2-07（有意放宽，备查）：嗅探要加载任意视频页（含 http
            // 子资源），mixedContentMode 保持 ALWAYS_ALLOW；WebView 无 JS 桥、
            // 不输入账号密码，影响面是 http 脚本可在 https 页里跑——
            // 改成 COMPATIBILITY_MODE 须真机验嗅探仍能命中再定，不强行改。
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            MacCms.headerOf(headers, "User-Agent")?.takeIf { it.isNotEmpty() }
                ?.let { settings.userAgentString = it }
            val clickJs = WebViewSniffer.buildClickJs(clickSelectors)
            try {
                CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)
            } catch (_: Exception) {
            }
            webView.addJavascriptInterface(
                SniffBridge { found, kind ->
                    if (!found.startsWith("http://", true) && !found.startsWith("https://", true)) return@SniffBridge
                    val ext = found.substringBefore('?').substringBefore('#').lowercase().substringAfterLast('.', "")
                    if (kind != "hls" && !found.substringBefore('?').lowercase().endsWith(".m3u8") &&
                        ext in WebViewSniffer.nonVideoExts
                    ) return@SniffBridge
                    if (WebViewSniffer.ruleVerdict(found, WebViewSniffer.rules) ==
                        WebViewSniffer.RuleVerdict.EXCLUDE
                    ) return@SniffBridge
                    addCandidate(found, kind, mapOf("Referer" to url))
                },
                "__sniff",
            )
            webView.webViewClient = object : WebViewClient() {
                private var clicked = false

                override fun onReceivedSslError(
                    view: WebView,
                    handler: android.webkit.SslErrorHandler,
                    error: android.net.http.SslError,
                ) {
                    handler.proceed()
                }

                // v1.0.89：嗅探目标带账号密码（userinfo）时应答 Basic
                // 挑战——WebView 不自动用 URL 里的账密，不应答就停在
                // 401 页、嗅不到地址。只应答与目标同 host 的挑战，
                // 账密不发给别的站。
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

                override fun shouldInterceptRequest(
                    view: WebView,
                    request: WebResourceRequest,
                ): WebResourceResponse? {
                    val u = request.url.toString()
                    val reqHeaders = try {
                        request.requestHeaders
                            ?.filterKeys { it.isNotBlank() }
                            ?.filterValues { it.isNotEmpty() }
                            ?: emptyMap()
                    } catch (_: Exception) {
                        emptyMap()
                    }
                    val verdict = WebViewSniffer.ruleVerdict(u, WebViewSniffer.rules)
                    if (verdict == WebViewSniffer.RuleVerdict.EXCLUDE) {
                        return super.shouldInterceptRequest(view, request)
                    }
                    val accept = MacCms.headerOf(reqHeaders, "Accept").orEmpty()
                    val acceptHls = accept.lowercase().contains("mpegurl")
                    if (WebViewSniffer.isSniffMedia(u) ||
                        verdict == WebViewSniffer.RuleVerdict.INCLUDE || acceptHls
                    ) {
                        // v1.0.86：记下媒体请求实际带的头。
                        addCandidate(u, if (acceptHls) "hls" else "", reqHeaders)
                        // 预告/广告类地址放行给页面自己加载：返回空响应会让页面的广告流程
                        // 报错卡住，正片地址就迟迟不出（后面按分数避开它）。
                        if (PageParser.isBadMediaUrl(u)) return super.shouldInterceptRequest(view, request)
                        // v1.0.47 P2-8：命中视频地址后返回空响应截断 WebView
                        // 自己的下载——以前 return super（即 null），WebView
                        // 会自己再下载/播放该媒体一次，双倍流量。
                        val mime = if (u.substringBefore('?').substringBefore('#').lowercase().endsWith(".m3u8")) {
                            "application/vnd.apple.mpegurl"
                        } else {
                            "video/mp4"
                        }
                        return WebResourceResponse(mime, "UTF-8", ByteArrayInputStream(ByteArray(0)))
                    }
                    // v1.0.98：无后缀但带媒体线索的请求有界内容探测
                    // （iframe 播放器/无后缀播放列表 JS 钩子够不着时补）。
                    if (WebViewSniffer.shouldProbeSniffRequest(
                            u, request.method.orEmpty(), accept,
                        )
                    ) scheduleProbe(u, reqHeaders)
                    return super.shouldInterceptRequest(view, request)
                }

                // v1.0.23：有些站要点一下播放键才出地址。页面加载完点一遍
                // （只点一次——onPageFinished 每个 frame 都会调，重复点
                // 会把已打开的播放器又点停）；点完出的 m3u8 请求由
                // shouldInterceptRequest 接住。
                // v1.0.57：只在主 frame 加载完时点（url == view.url）——
                // onPageFinished 每个 frame（广告/统计 iframe）都会调，
                // 以前 iframe 先完成就把唯一一次点击吃掉，那时主页面
                // 的播放器还没出来，点不到、也不会再点，嗅探直接失败。
                override fun onPageStarted(view: WebView, url: String, favicon: android.graphics.Bitmap?) {
                    super.onPageStarted(view, url, favicon)
                    try {
                        view.evaluateJavascript(WebViewSniffer.HOOK_JS, null)
                    } catch (_: Exception) {
                    }
                }

                override fun onPageFinished(view: WebView, url: String) {
                    super.onPageFinished(view, url)
                    try {
                        view.evaluateJavascript(WebViewSniffer.HOOK_JS, null)
                    } catch (_: Exception) {
                    }
                    if (url != view.url) return
                    if (!clicked && candidates.isEmpty() &&
                        (clickJs.isNotEmpty() || clickScript.isNotBlank())
                    ) {
                        clicked = true
                        // v1.0.86：click 脚本先执行（蜘蛛点名了它），
                        // 再点默认播放键；任一失败不中断嗅探。
                        if (clickScript.isNotBlank()) {
                            try {
                                view.evaluateJavascript(clickScript, null)
                            } catch (_: Exception) {
                            }
                        }
                        if (clickJs.isNotEmpty()) {
                            try {
                                view.evaluateJavascript(clickJs, null)
                            } catch (_: Exception) {
                            }
                        }
                    }
                }
            }
            // v1.0.89：主框架首请求也带 userinfo 的 Basic 头（子资源
            // 靠上面的 onReceivedHttpAuthRequest 应答挑战）。
            webView.loadUrl(
                url,
                AppHttp.withUserInfoAuth(headers, url).filterValues { it.isNotEmpty() },
            )
            // 等首个候选，再等 CANDIDATE_WAIT_MS（受剩余 timeout 限制）
            // 收集更多候选，最后按去广告分挑最高分；一直没候选等到超时。
            val got = withTimeoutOrNull(timeoutMs) {
                var retries = 0
                while (!first.isCompleted) {
                    withTimeoutOrNull(WebViewSniffer.CLICK_RETRY_MS) { first.await() }
                    if (!first.isCompleted && retries < 3 && clickJs.isNotEmpty()) {
                        retries++
                        try {
                            webView?.evaluateJavascript(WebViewSniffer.HOOK_JS, null)
                            webView?.evaluateJavascript(clickJs, null)
                        } catch (_: Exception) {
                        }
                    }
                }
                val elapsed = System.nanoTime() / 1_000_000L - start
                val waitMs = (WebViewSniffer.CANDIDATE_WAIT_MS)
                    .coerceAtMost((timeoutMs - elapsed).coerceAtLeast(0L))
                if (waitMs > 0) delay(waitMs)
                var best = WebViewSniffer.pickBestCandidate(candidates.toList())
                // 先出的是预告/广告地址：再等最多 2 秒看正片地址，出现就换。
                if (best != null && PageParser.isBadMediaUrl(best)) {
                    var n = 0
                    while (n < WebViewSniffer.BAD_MEDIA_WAIT_MS / 500) {
                        delay(500)
                        n++
                        val cand = WebViewSniffer.pickBestCandidate(candidates.toList())
                        if (cand != null && !PageParser.isBadMediaUrl(cand)) {
                            best = cand
                            break
                        }
                    }
                }
                best
            }
            // v1.0.101 P1-6：超时保留已收集候选——等更高分/等正片
            // 的等待被总超时截断时 got 为 null，但候选表里已有可播
            // 地址，挑最高分带回，不整轮判失败。
            val gotOrCollected = got ?: WebViewSniffer.pickBestCandidate(
                synchronized(candidates) { candidates.toList() },
            )
            val cookie = try {
                CookieManager.getInstance().getCookie(url)
            } catch (_: Exception) {
                null
            }
            if (!cookie.isNullOrEmpty()) WebViewSniffer.rememberCookie(url, cookie)
            if (gotOrCollected != null) {
                val captured = synchronized(candidateHeaders) {
                    candidateHeaders[gotOrCollected] ?: emptyMap()
                }
                // v1.0.101 P1-6：页面 cookie 只给同站/父域候选——
                // 候选在跨站 CDN 时不把页面站 cookie 带过去。
                val withCookie = if (!cookie.isNullOrEmpty() &&
                    MacCms.headerOf(captured, "Cookie").isNullOrEmpty() &&
                    WebViewSniffer.cookieDomainApplies(url, gotOrCollected)
                ) {
                    captured + ("Cookie" to cookie)
                } else {
                    captured
                }
                val gotHls = synchronized(candidates) {
                    candidates.firstOrNull { it.url == gotOrCollected }?.type == "hls"
                }
                WebViewSniffResult(gotOrCollected, cookie, "", withCookie, gotHls)
            } else {
                val host = try {
                    java.net.URL(url).host
                } catch (_: Exception) {
                    ""
                }
                val cookieNote = if (!cookie.isNullOrEmpty()) {
                    "已取得 $host 的验证 cookie，下次请求会带上"
                } else {
                    "未取得验证 cookie"
                }
                WebViewSniffResult(
                    null, cookie,
                    "内置浏览器打开了页面但没嗅探到可播地址（可能是 JS 渲染后仍无直链，或需要验证；$cookieNote）",
                )
            }
        } catch (e: CancellationException) {
            // v1.0.87：取消不吞——手动换线/换集要能立刻停掉嗅探、
            // 释放单许可，不能伪装成一次正常失败继续占着。
            throw e
        } catch (e: Exception) {
            WebViewSniffResult(null, null, "内置浏览器嗅探失败：${e.message ?: e.javaClass.simpleName}")
        } finally {
            finished.set(true)
            // v1.0.98：嗅探结束取消全部探测，不留孤儿抢带宽。
            try {
                synchronized(probeCalls) { probeCalls.forEach { it.cancel() } }
                probePool.shutdownNow()
            } catch (_: Exception) {
            }
            try {
                webView?.stopLoading()
                webView?.destroy()
            } catch (_: Exception) {
            }
        }
    }
}
