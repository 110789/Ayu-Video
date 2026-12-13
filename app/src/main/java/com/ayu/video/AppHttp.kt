package com.ayu.video

import okhttp3.Cache
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Connection
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.brotli.BrotliInterceptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * v1.0.38 直连提速第 1 件：全 App 共享的 OkHttp 单例。
 *
 * 背景（调研报告 research_notes/video-app-direct-slow-20261208-1834/report.md §1.1）：
 * 原来全 App 有 4 套互不共享的 HTTP 栈（HttpURLConnection 主路径、catvod 单例、
 * LiveHttpClient、Coil 自带），同一 CDN 域名 API/海报/播放各建各的连接，
 * 各付一次 DNS + TCP + TLS。FongMi/TV 是反面：全站一套 OkHttp。
 * 本文件是那“一套”：MacCms 主路径、Coil 海报、Exo 播放、EPG、直播探针、
 * 直播列表嗅探都走它（蜘蛛的 catvod 单例不动，jar 里直接调它；MediaPlayer
 * 与 WebView 的平台栈改不了）。
 *
 * 参数照 FongMi：连接/读取/写入各 30 秒；retryOnConnectionFailure(true)；
 * followRedirects(true)；信任全部证书 + 恒真 hostname（复用 MacCms 的
 * trustAll，行为不变，见 MacCms.kt v1.0.32）；dns(AppDns)。
 * v1.0.71 S3：连接池与 Dispatcher 显式调优（只动这两个数，超时不动）——
 * 连接池 15 条空闲 / 5 分钟、Dispatcher 总 64 不动、每 host 5→10；
 * HTTP/2 多路复用仍靠 OkHttp 默认 ALPN。
 *
 * 注意：不要给每次调用 newBuilder() 改超时——newBuilder 会复制连接池/DNS，
 * 仍共享；但 per-call 超时请用 Call.timeout()，不要另建 client。
 * 127.0.0.1 / localhost 的调用（LocalProxy、本地 HttpServer 单测）走同一
 * client 也没问题：AppDns 对本机 host 走 Dns.SYSTEM，不发 DoH。
 *
 * v1.0.43 P0-11：get() 不再用 client 的自动跟随，改走统一手动跟随 +
 * 复检（noFollowClient，最多 5 跳，每跳对新 URL 调
 * PageParser.validRemoteUrl() 复检，跳到内网/本机即停并原样返回
 * 该 3xx 结果，不再替它请求内网地址）。client 本身保持
 * followRedirects(true) 不动。
 * v1.0.47 P1-1：Coil/Exo 不再直接拿 client（那路跟随无复检）——改走
 * guardedClient（跟随开 + redirectGuardInterceptor 每跳复检地址）。
 * v1.0.47 P0-1：get() 手动跟随时跨站剥离 Cookie/Authorization/
 * Referer（buildRedirectHeaders）。
 * v1.0.47 P2-9 收尾：getText() 曾按“零调用方”删除，但 AppHttpTest /
 * Audit43NetTest 仍有 4 处测试调用，已恢复并补上 truncated 判超限。
 * v1.0.43 P1-32：get()/getNoFollow() 不再静默截断超限 body——
 * Result 带 truncated 标志，调用方自己决定抛还是截断。
 */
object AppHttp {
    /**
     * v1.0.72 S7：OkHttp Response Cache 的磁盘目录（10MB，见下）。
     * 必须在第一次访问 AppHttp.client 之前设置（应用启动时由
     * MainActivity.onCreate 第一行写 AppHttp.httpCacheDir = cacheDir，
     * 接线见汇报；client 是 lazy，建好后改这里不再生效，须重启进程）。
     * JVM 单测不设它，直接调 buildClient(临时目录) 验缓存行为。
     */
    @Volatile
    var httpCacheDir: File? = null

    /** v1.0.72 S7：Response Cache 上限 10MB（调研报告 §②-4 S7 的数）。 */
    const val HTTP_CACHE_MAX_BYTES = 10L * 1024 * 1024

    val client: OkHttpClient by lazy { buildClient(httpCacheDir) }

    /**
     * v1.0.72 S7：建共享 OkHttp 单例（client 的 lazy 体抽出来，单测可
     * 直调、传临时目录验缓存；App 内只走 client，不直调它）。
     * - cacheDir 非空时加 .cache(Cache(File(cacheDir, "http_cache"),
     *   10MB))：只缓存 GET 且服务端允许的响应（OkHttp 默认按
     *   Cache-Control 行事）；列表类接口若服务端不给缓存头则不缓存，
     *   不强行写死 TTL。进程重启后、TTL 过期后的重复访问可命中磁盘缓存。
     * - cacheDir 为空时不加 cache（JVM 单测与未接线的启动路径行为不变）。
     * 注意：noFollowClient / guardedClient / freshNoFollowClient 由
     * client.newBuilder() 派生，共用这份缓存（OkHttp 的 Builder 复制
     * 引用）；MacCms JSON 主路径走 noFollowClient，同样吃到缓存。
     * Coil 海报与 Exo 分片也经 guardedClient 走这份缓存，但两者都有
     * 自己的磁盘缓存（Coil 128MB、Exo 128MB），这里 10MB 只是第二层、
     * 且只按服务端缓存头行事，不会把直播分片缓存成旧节目单。
     */
    internal fun buildClient(cacheDir: File?): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .dns(AppDns)
            // v1.0.89：URL 带账号密码（https://账号:密码@host/…）时自动
            // 补 Authorization: Basic 头——OkHttp 只解析 userinfo、不发
            // 头，服务器回 401，带账密的配置/源/海报/播放地址以前一律
            // 拉不到。拦截器在共享 client 上，派生的 noFollow/guarded/
            // fresh 与 Coil/Exo 一并覆盖；请求已带 Authorization 时不
            // 覆盖。自动跟随重定向时 OkHttp 跨 host 自行剥离
            // Authorization，同 host 保留（RetryAndFollowUpInterceptor）。
            .addInterceptor(userinfoAuthInterceptor())
            // v1.0.72 S10：Brotli（只对 JSON 文本请求生效，见下）。
            .addInterceptor(brotliJsonInterceptor())
            // v1.0.71 S3：连接池与每 host 并发显式调优（只动这两个数，
            // 超时不动）——连接池 15 条空闲 / 5 分钟、Dispatcher 总 64
            // 不动、每 host 5→10：一屏 20 张同 host 海报在 HTTP/1.1
            // 下并行度翻倍，空闲连接多留一会儿、少重建 TLS。
            // newBuilder() 派生的 noFollowClient / guardedClient 与
            // base 共享同一连接池与 Dispatcher（OkHttp 的 Builder
            // 复制引用，见 Fix71NetworkTest 的 identity 断言）；
            // freshNoFollowClient 例外——它显式配了容量 0 的池
            // （重试必建新连接，见下），不受这里影响。
            .connectionPool(ConnectionPool(15, 5, TimeUnit.MINUTES))
            .dispatcher(Dispatcher().apply { maxRequests = 64; maxRequestsPerHost = 10 })
            .sslSocketFactory(MacCms.trustAllSslSocketFactory, MacCms.trustAllManager)
            .hostnameVerifier(MacCms.trustAllHostnameVerifier)
            // v1.0.68 (7)：传输层诊断的采集点（共享层）——请求打上
            // TransportDiag tag 才有监听器（见 TransportEventListener），
            // 没打 tag 的请求（Coil/Exo 的 guardedClient 等）走
            // EventListener.NONE，行为不变。
            .eventListenerFactory { call ->
                call.request().tag(TransportDiag::class.java)?.let { TransportEventListener(it) }
                    ?: EventListener.NONE
            }
        if (cacheDir != null) {
            builder.cache(Cache(File(cacheDir, "http_cache"), HTTP_CACHE_MAX_BYTES))
        }
        return builder.build()
    }

    /**
     * v1.0.72 S10：Brotli 拦截器（只对 JSON 文本生效）。
     * 做法：请求头 Accept 里声明了 JSON（MacCms 主路径发
     * application/json, text/plain 及通配符，EPG 发含 application/json
     * 的 Accept）才交给 stock 的 BrotliInterceptor（okhttp-brotli
     * 4.12.0，与 OkHttp 同版本）；其它请求（海报、播放分片、探针、
     * 导入，Accept 是星号或缺失）原样放行，不广告 br、不改行为。
     * stock 拦截器本身是安全的：没 Accept-Encoding 时它发
     * "Accept-Encoding: br,gzip"，br 与 gzip 响应都由它自己解压
     * （源码已核实：uncompress() 同时处理 br 与 gzip），所以 gzip
     * 不会因此丢掉（它注明 "replaces the transparent gzip in
     * BridgeInterceptor" 是指由它接手解压，不是去掉 gzip）；请求
     * 已带 Accept-Encoding 时它直接放行。
     * 收益预期小（JSON 体普遍几十–几百 KB，Brotli 省 15–25%），
     * 按报告 S10 只做这一档，不扩到图片/视频。
     */
    /**
     * v1.0.89：URL userinfo（https://账号:密码@host/…）→ Authorization:
     * Basic 头的值。OkHttp 只解析 userinfo、不自动发头，服务器回 401，
     * 带账号密码的配置/源/脚本地址以前一律拉不到。百分号编码的账号
     * 密码先解码再 Base64（RFC 7617 按 UTF-8）；无 userinfo、账号为空、
     * 地址解析不出时返回 null（行为不变）。纯函数，可单测。
     */
    fun basicAuthHeaderValue(url: String): String? {
        val (user, pass) = userInfoCredentials(url) ?: return null
        val raw = "$user:$pass".toByteArray(Charsets.UTF_8)
        return "Basic " + java.util.Base64.getEncoder().encodeToString(raw)
    }

    /** URL userinfo 里的（账号, 密码），百分号已解码；无 userinfo、
     *  账号为空、地址解析不出时返回 null。WebView 的
     *  onReceivedHttpAuthRequest 用它应答 Basic 挑战。纯函数，可单测。 */
    fun userInfoCredentials(url: String): Pair<String, String>? {
        val userInfo = try {
            java.net.URL(url.trim()).userInfo
        } catch (_: Exception) {
            null
        } ?: return null
        if (userInfo.isEmpty()) return null
        val user = percentDecodeUserInfo(userInfo.substringBefore(':'))
        // v1.0.101：空用户名带密码（https://:pass@host）也生成
        // Basic（":pass"）——以前账号为空直接返回 null，服务器 401。
        // 只有既无账号又无冒号（https://@host）才算无 userinfo。
        if (user.isEmpty() && ':' !in userInfo) return null
        val pass = if (':' in userInfo) percentDecodeUserInfo(userInfo.substringAfter(':')) else ""
        return user to pass
    }

    /**
     * userinfo 百分号解码（纯函数）：只解 %XX，+ 是字面加号不转空格
     * （URLDecoder 是表单口径，会把密码里的 + 改成空格）；非法 % 序列
     * 原样保留，不抛。
     */
    internal fun percentDecodeUserInfo(s: String): String {
        if ('%' !in s) return s
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.write(hex)
                    i += 3
                    continue
                }
            }
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /** 地址带 userinfo 时把 Basic 头种进 headers（已有 Authorization
     *  不覆盖，显式头优先）；无 userinfo 原样返回。手动跟随重定向的
     *  各处入口用它种子，之后由 buildRedirectHeaders 管同站保留/
     *  跨站剥离。纯函数，可单测。 */
    fun withUserInfoAuth(headers: Map<String, String>, url: String): Map<String, String> {
        if (headers.keys.any { it.equals("Authorization", ignoreCase = true) }) return headers
        val auth = basicAuthHeaderValue(url) ?: return headers
        return headers + ("Authorization" to auth)
    }

    /** 剥掉 URL 的 userinfo（纯函数）：给不认 userinfo 的平台栈
     *  （MediaPlayer）用，账密改走 Authorization 头；无 userinfo 或
     *  解析不出时原样返回。 */
    fun stripUserInfo(url: String): String {
        return try {
            val u = java.net.URL(url.trim())
            if (u.userInfo.isNullOrEmpty()) return url
            val host = if (u.host.contains(':') && !u.host.startsWith("[")) "[${u.host}]" else u.host
            val port = if (u.port != -1) ":${u.port}" else ""
            val query = u.query?.let { "?$it" } ?: ""
            val ref = u.ref?.let { "#$it" } ?: ""
            "${u.protocol}://$host$port${u.path}$query$ref"
        } catch (_: Exception) {
            url
        }
    }

    /**
     * v1.0.89：userinfo → Basic 头的共享拦截器。装进两个 OkHttp 根
     * client（AppHttp.buildClient 与 catvod OkHttp.client），派生的
     * noFollow/guarded/fresh、LocalProxy、LiveProbe、Coil 海报、Exo、
     * Net/JsEngine/Download 全部继承，零调用点改动。
     * - 请求已带 Authorization 时不覆盖（蜘蛛/解析接口自带头优先）。
     * - 顺带把 userinfo 从请求 URL 剥掉：userinfo 本不上线，剥掉后
     *   finalUrl、OkHttp/Coil/Exo 缓存键、报错文案都不再含明文账密；
     *   内置跟随的相对重定向不再继承 userinfo，靠 Authorization 头
     *   同 host 保留、跨 host 被 OkHttp 剥离，正是想要的语义。
     * - 用 application interceptor（CacheInterceptor 之前），带鉴权
     *   响应缓存语义正确；手动跟随每跳新 call 都会重新经过它。
     */
    fun userinfoAuthInterceptor(): Interceptor = Interceptor { chain ->
        val req = chain.request()
        // v1.0.90 快路：URL 没带 userinfo 就直接放行——v1.0.89 对
        // 每个请求（海报/分片/解析全算）都 toString + java.net.URL
        // 解析一遍找账密，纯开销。HttpUrl.username/password 已是
        // 解析好的字段，先看它再决定要不要算 Basic。
        if (req.url.username.isEmpty() && req.url.password.isEmpty()) {
            return@Interceptor chain.proceed(req)
        }
        val auth = if (req.header("Authorization") == null) {
            basicAuthHeaderValue(req.url.toString())
        } else {
            null
        }
        val stripped = if (req.url.username.isNotEmpty() || req.url.password.isNotEmpty()) {
            req.url.newBuilder().username("").password("").build()
        } else {
            null
        }
        if (auth == null && stripped == null) {
            chain.proceed(req)
        } else {
            val b = req.newBuilder()
            if (stripped != null) b.url(stripped)
            if (auth != null) b.header("Authorization", auth)
            chain.proceed(b.build())
        }
    }

    internal fun brotliJsonInterceptor(): Interceptor = Interceptor { chain ->
        val req = chain.request()
        val accept = req.header("Accept").orEmpty()
        if (!accept.contains("json", ignoreCase = true)) {
            chain.proceed(req)
        } else {
            BrotliInterceptor.intercept(chain)
        }
    }

    /** 不自动跟随的共享 client（newBuilder 复制连接池/DNS，不另建池）。 */
    val noFollowClient: OkHttpClient by lazy {
        client.newBuilder().followRedirects(false).followSslRedirects(false).build()
    }

    /**
     * v1.0.68 (7)：重试专用 client——连接池容量 0（不复用旧连接），
     * 经它发出的重试请求必建新连接；其余配置（DNS、超时、证书、
     * EventListener）从 client 继承。只在 get() 的一次重试里用。
     */
    /** v1.0.89：HTTP/1.1 专用 client——HTTP/2 stream reset
     * （PROTOCOL_ERROR）时降级重试一次用；其余配置从 client 继承。 */
    private val http1NoFollowClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .protocols(listOf(Protocol.HTTP_1_1))
            // v1.0.90：独立零保留连接池——newBuilder 默认共享主池，
            // 降级重试建的 HTTP/1.1 连接会留在共享池里被后续正常
            // 请求复用，同 host 从此不再协商 HTTP/2，等于把一次
            // reset 降级扩散成整站降速。降级只许作用于那条重试。
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MINUTES))
            .build()
    }

    private val freshNoFollowClient: OkHttpClient by lazy {
        client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectionPool(ConnectionPool(0, 1, TimeUnit.MINUTES))
            .build()
    }

    /**
     * v1.0.47 P1-1：重定向守卫标记头——Coil/Exo 的请求在发出去之前由
     * 调用方打上这个头，值是起始地址的性质：起始地址是本机/内网时
     * "local"（跟随到本机不算提权），公网起始时 "remote"。网络拦截器
     * 按它决定本跳是否允许本机/内网目标；标记头随请求一路保留到跟随
     * 跳（OkHttp 的跟随请求继承原请求头），不能在拦截器里去掉。
     */
    const val REDIRECT_GUARD_HEADER = "X-Ayu-Redirect-Guard"

    /**
     * v1.0.47 P1-1：网络层重定向守卫（供 Coil/Exo 的跟随 client 用）——
     * Media3 1.7.1 的 OkHttpDataSource.Factory 没有逐跳回调、也没有
     * setFollowRedirects（javap 核实：open 内只调一次 executeCall，
     * 跟随全靠 OkHttp client 内置），逐跳复检只能放在 OkHttp 的网络
     * 拦截器里：RetryAndFollowUpInterceptor 的每次跟随都会重新经过
     * 网络拦截器，每跳的 URL 都在这里按 PageParser.validRemoteUrl()
     * 复检，不过就抛 IOException 断掉本次请求（fail-closed）。标记头
     * 缺失时只放行本机净化服务形 /m3u8/<16 位随机 token>（token 猜不到，
     * 跳过去也拿不到内容），其它本机/内网地址一律不放行。
     */
    fun redirectGuardInterceptor(): Interceptor = Interceptor { chain ->
        val req = chain.request()
        val url = req.url.toString()
        val allowLocal = when (req.header(REDIRECT_GUARD_HEADER)) {
            "local" -> true
            "remote" -> false
            null -> isLocalServiceUrl(url)
            else -> false
        }
        if (!PageParser.validRemoteUrl(url, allowLocal)) {
            // v1052 part5 P2-02：拒绝重定向时异常信息只写脱敏后的地址——以前
            // 拼完整目标 URL，播放地址常带 token/sign/expire 签名参数，会经
            // Coil 日志 / Exo 错误回调进 logcat 与失败屏文案。
            throw IOException("redirect target not allowed: ${CrashLog.sanitizeUrlForLog(url)}")
        }
        chain.proceed(req)
    }

    /** 无标记请求的兜底：只认本机净化服务形地址（纯函数，可单测）。 */
    internal fun isLocalServiceUrl(url: String): Boolean {
        return try {
            val u = java.net.URL(url)
            (u.host == "127.0.0.1" || u.host.equals("localhost", ignoreCase = true)) &&
                Regex("^/m3u8/[0-9a-f]{16}$").matches(u.path)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * v1.0.47 P1-1：Coil 海报与 Exo 播放共用的跟随守卫 client——
     * newBuilder 共享连接池/DNS，只加 redirectGuardInterceptor；
     * followRedirects 保持 true（Media3 没有逐跳回调，跟随只能走
     * OkHttp 内置），每跳由网络拦截器复检地址。不要直接拿 AppHttp.client
     * 给 Coil/Exo（那路跟随无复检，旧 P0-11 的残留）。
     */
    val guardedClient: OkHttpClient by lazy {
        client.newBuilder().addNetworkInterceptor(redirectGuardInterceptor()).build()
    }

    // ===================== v1.0.68 (7)：传输层诊断 + 中断重试 =====================
    //
    // 背景（调查结论，见 MacCms.get / AppHttp.get 的调用处注释）：
    // - OkHttp 的 retryOnConnectionFailure 只覆盖连接建立阶段的可重试失败；
    //   响应体读取中途断开（unexpected end of stream / connection closed）
    //   不会自动重试——4 个 MacCMS 采集源（爱坤/索尼 connection closed、
    //   量子/新浪 unexpected end of stream）在构建机上全是 HTTP 200 有效
    //   JSON，站没死，失败族类就是“响应体读到一半断开”，与奥斯卡手机拿
    //   空体、py 站 0 字节是同一族。
    // - AppDns：成功解析缓存 120 秒、失败不缓存、系统 DNS 慢/失败时回退
    //   DoH、IPv4 在前；DNS 本身有回退，不太可能是这 4 个站同时在手机上
    //   解析失败（且报错是读体中断、不是 DNS 失败）。
    // - MacCms.get：12 秒超时、失败即停、无重试——体读取中断没有任何
    //   二次机会。
    // 所以 App 侧确实有一个可修的小缺口：体读取中断后换新连接重试一次
    // （只限幂等 GET、只重试一次，见 get()）。手机到站的线路（代理路由/
    // DNS/运营商）仍可能是另一半原因——重试解决不了线路问题时，诊断文案
    // 至少能写清是哪一族失败、解析出的 IP 与连接是新建还是池复用，
    // 不再只留一句“connection closed”。

    /** 一次请求的传输层诊断（OkHttp EventListener 回填，供失败文案用）。 */
    class TransportDiag {
        @Volatile var host: String? = null
        @Volatile var peerIp: String? = null
        @Volatile var connectionReused: Boolean? = null
        @Volatile var retriedWithFreshConnection: Boolean = false

        /** 一行诊断摘要（失败文案里直接拼；没采到的项写明“未解析出/未建连”，不留空）。 */
        fun summary(): String {
            val conn = when (connectionReused) {
                true -> "连接池复用"
                false -> "新建连接"
                null -> "未建连"
            }
            val retry = if (retriedWithFreshConnection) "；已用新连接重试一次" else ""
            return "host=${host ?: "?"}；解析 IP=${peerIp ?: "未解析出"}；连接=$conn$retry"
        }
    }

    /** 传输失败的种类（纯函数 classifyTransportFailure 的返回值，文案按种类区分）。 */
    enum class TransportFailureKind(val label: String) {
        DNS_FAILED("DNS 解析失败"),
        TIMEOUT("超时"),
        BODY_TRUNCATED("响应中途截断"),
        CONNECTION_RESET("连接被重置"),
        CANCELED("请求被取消"),
        CONNECTION_FAILED("连接失败"),
        EMPTY_200("HTTP 200 但 body 为空"),
        UNKNOWN("未知传输失败"),
    }

    /** 按异常把传输失败分种类（纯函数，可单测）。 */
    fun classifyTransportFailure(e: Throwable): TransportFailureKind {
        if (e is UnknownHostException) return TransportFailureKind.DNS_FAILED
        if (e is SocketTimeoutException) return TransportFailureKind.TIMEOUT
        val m = (e.message ?: "").lowercase()
        return when {
            m.contains("canceled") || m.contains("cancelled") -> TransportFailureKind.CANCELED
            m.contains("unexpected end of stream") || m.contains("connection closed") -> TransportFailureKind.BODY_TRUNCATED
            m.contains("connection reset") || m.contains("broken pipe") -> TransportFailureKind.CONNECTION_RESET
            m.contains("timeout") -> TransportFailureKind.TIMEOUT
            e is IOException -> TransportFailureKind.CONNECTION_FAILED
            else -> TransportFailureKind.UNKNOWN
        }
    }

    /**
     * 是否值得换新连接重试一次（纯函数，可单测）：只认响应体读取中断类
     * （截断 / 连接被重置）；超时、取消、连接建立失败不重试——超时重试
     * 只会把慢源的等待翻倍，取消重试会顶掉调用方的取消意图（race 超时
     * 经 callSlot 取消的那路正是靠它停下来的）。
     */
    fun isRetryableBodyInterruption(e: Throwable): Boolean {
        val kind = classifyTransportFailure(e)
        return kind == TransportFailureKind.BODY_TRUNCATED ||
            kind == TransportFailureKind.CONNECTION_RESET
    }

    /** 失败文案：种类 + 原始信息 + 传输诊断摘要（纯函数，可单测）。 */
    fun describeTransportFailure(e: Throwable, diag: TransportDiag?): String {
        val kind = classifyTransportFailure(e)
        val base = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
        val d = diag?.summary() ?: "无传输诊断"
        return "${kind.label}：$base（传输诊断：$d）"
    }

    /**
     * 传输层事件监听器（每 call 一个实例，OkHttp 的 eventListenerFactory
     * 按请求 tag 里的 TransportDiag 建）：connectStart 记下实际建连的
     * 对端 IP（即 DNS 解析后真正用的地址）；connectionAcquired 时若前面
     * 没走过 connectStart，说明复用了池连接；dnsStart 记 host。
     * 只记第一个 connectionAcquired（手动跟随每跳是新 call，不影响）。
     */
    private class TransportEventListener(private val diag: TransportDiag) : EventListener() {
        private var connectStarted = false

        override fun dnsStart(call: Call, domainName: String) {
            diag.host = domainName
        }

        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            connectStarted = true
            diag.peerIp = inetSocketAddress.address?.hostAddress ?: inetSocketAddress.hostString
        }

        override fun connectionAcquired(call: Call, connection: Connection) {
            if (diag.connectionReused == null) diag.connectionReused = !connectStarted
        }
    }

    /**
     * 响应体读取中途断开的标记（只在已收到响应头、读体时抛 IOException
     * 才包成它；连接建立阶段的失败不包——那路 OkHttp 自己的
     * retryOnConnectionFailure 已处理过）。get() 据此换新连接重试一次。
     */
    internal class BodyReadInterrupted(val ioCause: IOException) :
        IOException("响应体读取中途断开：${ioCause.message}", ioCause)

    // ===================== v1.0.68 (7) 结束 =====================

    /**
     * v1.0.47 P0-1：手动跟随重定向时按跳重建请求头（纯函数，可单测）——
     * 同站（scheme + host + 端口都相同）原样保留；跨站时只留白名单里的
     * 无害头。
     * v1052 part5 P1-01：黑名单改白名单——以前只去掉 Cookie/Authorization/
     * Referer，源配置自带的自定义头（X-Token / X-Api-Key 等）会原样带到
     * 别站；现在跨站只留 User-Agent / Accept / Range（与函数注释里自称
     * 照抄的 OkHttp 规则一致，注释与实现终于对上）。
     * 地址解不出时按跨站处理（fail-closed，去掉敏感头）。
     */
    fun buildRedirectHeaders(prevUrl: String, nextUrl: String, headers: Map<String, String>): Map<String, String> {
        val sameSite = try {
            val a = java.net.URL(prevUrl)
            val b = java.net.URL(nextUrl)
            a.protocol.equals(b.protocol, ignoreCase = true) &&
                a.host.equals(b.host, ignoreCase = true) &&
                (if (a.port != -1) a.port else a.defaultPort) ==
                (if (b.port != -1) b.port else b.defaultPort)
        } catch (_: Exception) {
            false
        }
        // v1.0.89：同站保留全部头；headers 里还没有 Authorization 而
        // 上一跳 URL 带 userinfo 时把 Basic 种进来——同站绝对 Location
        // 不带 userinfo 时拦截器逐跳生成会丢头，这里补上。跨站仍走
        // 下面白名单，Authorization 不带到别的站。
        if (sameSite) return withUserInfoAuth(headers, prevUrl)
        return headers.filterKeys {
            it.equals("User-Agent", ignoreCase = true) ||
                it.equals("Accept", ignoreCase = true) ||
                it.equals("Range", ignoreCase = true)
        }
    }

    /** 手动跟随重定向的上限（与 fetchImportBytes/fetchConfigBytes 的 5 跳一致）。 */
    private const val MAX_REDIRECTS = 5

    data class Result(
        val code: Int,
        val finalUrl: String,
        val contentType: String?,
        val bytes: ByteArray,
        val location: String? = null,
        /**
         * v1.0.43 P1-32：body 是否因超 limitBytes 被截断。true 时 bytes
         * 只有前 limitBytes 字节，内容不完整——调用方不要拿它当完整
         * JSON/配置解析，想保真就抛错（见 getBytesOrThrow）。
         */
        val truncated: Boolean = false,
    ) {
        fun text(): String = decodeBodyText(bytes, contentType)
    }

    private val reCharsetHeader = Regex("""charset\s*=\s*["']?([\w-]+)""", RegexOption.IGNORE_CASE)
    private val reCharsetMeta = Regex("""<meta[^>]+charset\s*=\s*["']?([\w-]+)""", RegexOption.IGNORE_CASE)

    /** 只在响应头或 meta 明确声明 GBK/GB2312/GB18030/Big5 时按该编码解码，其余一律 UTF-8（行为不变）。 */
    internal fun decodeBodyText(bytes: ByteArray, contentType: String?): String {
        var cs = reCharsetHeader.find(contentType ?: "")?.groupValues?.get(1)
        if (cs == null) {
            val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
            cs = reCharsetMeta.find(head)?.groupValues?.get(1)
        }
        val name = when (cs?.lowercase()) {
            "gbk", "gb2312" -> "GBK"
            "gb18030" -> "GB18030"
            "big5" -> "Big5"
            else -> null
        }
        val charset = try {
            if (name != null) java.nio.charset.Charset.forName(name) else Charsets.UTF_8
        } catch (_: Exception) {
            Charsets.UTF_8
        }
        return String(bytes, charset).removePrefix("\uFEFF")
    }

    private fun buildRequest(
        url: String,
        headers: Map<String, String>,
        range: String?,
        diag: TransportDiag? = null,
    ): Request {
        val b = Request.Builder().url(url)
        for ((k, v) in headers) {
            if (v.isNotEmpty()) b.header(k, v)
        }
        if (range != null) b.header("Range", range)
        // v1.0.68 (7)：diag 打上 tag，OkHttp 的 eventListenerFactory 按它
        // 建 TransportEventListener（不打 tag 的请求走 NONE，不采诊断）。
        if (diag != null) b.tag(TransportDiag::class.java, diag)
        return b.build()
    }

    /**
     * v1.0.43 P2-22：get() 与 getNoFollow() 共用的限长读循环——
     * 最多读 limitBytes 字节，超了返回 truncated=true（不再静默截断）。
     */
    private fun readCapped(input: InputStream, limitBytes: Int): Pair<ByteArray, Boolean> {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        while (total < limitBytes) {
            val n = input.read(buf, 0, minOf(buf.size, limitBytes - total))
            if (n < 0) break
            total += n
            out.write(buf, 0, n)
        }
        // 读满上限后若流里还有字节，说明 body 超限（不是恰好读完）。
        if (total >= limitBytes && input.read() >= 0) truncated = true
        return out.toByteArray() to truncated
    }

    /**
     * 通用 GET：返回码 + 最终地址 + Content-Type + 限长 body。
     * - timeoutMs：整次调用的连接/读取/写入超时（Call.timeout，全覆盖，
     *   不是 client 默认 30 秒；v1052 part5 P2-01：是含全部重定向跳在内
     *   的总预算，不再每跳重置）。
     * - limitBytes：body 上限，超了截断并置 truncated=true（调用方按
     *   旧行为决定是抛还是截断，这里只截断不抛，见 getBytesOrThrow
     *   的超限抛）。
     * - 4xx/5xx 不抛，调用方按码处理（与旧 HttpURLConnection 的
     *   responseCode 分支一致）。
     * - allowLocal：重定向目标允许是本机/内网地址（默认 false；另见
     *   下面的起始地址规则——起始地址本身是本机时，本机跳转不算提权）。
     * - callSlot：不为空时把正在执行的 Call 放进去，供另一线程
     *   Call.cancel() 顶掉卡住的读（见 MacCms.jsonParseUrl 的
     *   connSlot 等价机制）；执行完/抛错后清掉。
     * - diag：不为空时收传输层诊断（v1.0.68 (7)：对端 IP / 新建还是池
     *   复用 / 是否重试；读体中途断开时换新连接重试一次，只限幂等
     *   GET、只重试一次）。
     *
     * v1.0.43 P0-11：手动跟随重定向（最多 5 跳），每跳对新 URL 调
     * validRemoteUrl() 复检——公网起始地址跳到内网/本机即停，
     * 返回该 3xx 结果（调用方按非 2xx 处理），不替它请求内网。
     */
    fun get(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        limitBytes: Int = 16 * 1024 * 1024,
        range: String? = null,
        allowLocal: Boolean = false,
        callSlot: AtomicReference<Call?>? = null,
        // v1.0.68 (7)：调用方传 TransportDiag 即收传输层诊断（对端 IP /
        // 新建还是池复用 / 是否重试）；不传则不采，行为不变。
        diag: TransportDiag? = null,
        // v1.0.89：true 时只走 HTTP/1.1（HTTP/2 reset 降级重试）。
        http1Only: Boolean = false,
    ): Result {
        // v1052 part2 P2-15：起始地址也校验——以前只复检重定向目标，配置驱动
        // 的拉取（jar 下载、远端 .js、源 api）可直通内网；确需本机的调用方
        // 传 allowLocal = true（LiveProbe / 单测的本地 HttpServer）。
        if (!PageParser.validRemoteUrl(url, allowLocal)) {
            throw IllegalArgumentException("AppHttp.get 起始地址无效或指向内网/本机")
        }
        // v1052 part5 P2-01：总预算——timeoutMs 是整次调用（含全部重定向跳）
        // 的预算，不再每跳重置（以前 5 跳 × 30 秒 = 单次调用最长 150 秒）；
        // 每跳取 min(单跳超时, 剩余预算）。
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        // v1.0.68 (7)：响应体读取中途断开时换新连接重试一次（只限幂等 GET、
        // 只重试一次；连接建立阶段的失败不归这里管——OkHttp 自己的
        // retryOnConnectionFailure 已处理过，getOnce 只把“已收到响应头、
        // 读体时断开”包成 BodyReadInterrupted）。两次都失败时报错写清
        // 两次结果；不可重试的失败原样抛，不重试。重试共享同一个总预算
        // （deadlineMs 不重置），不把单次调用的最长等待翻倍。
        var first: BodyReadInterrupted? = null
        var attempt = 0
        // v1.0.89：userinfo 的 Basic 头先种进 headers，手动跟随重定向
        // 时由 buildRedirectHeaders 管同站保留/跨站剥离（拦截器只做
        // 逐跳兜底，同站绝对 Location 不带 userinfo 时会丢头）。
        val startHeaders = withUserInfoAuth(headers, url)
        while (true) {
            try {
                return getOnce(url, startHeaders, timeoutMs, limitBytes, range, allowLocal, callSlot, diag, deadlineMs, useFreshConnection = attempt > 0, http1Only = http1Only)
            } catch (e: BodyReadInterrupted) {
                if (attempt == 0 && isRetryableBodyInterruption(e.ioCause)) {
                    first = e
                    diag?.retriedWithFreshConnection = true
                    attempt++
                    continue
                }
                val prev = first
                if (prev != null) {
                    throw IOException(
                        "响应体读取中途断开，两次尝试都失败：首次 ${prev.ioCause.message}；重试（新连接）${e.ioCause.message}（传输诊断：${diag?.summary() ?: "无"}）",
                        e.ioCause,
                    )
                }
                throw e.ioCause
            }
        }
    }

    /**
     * get() 的单次尝试（不重试；重试逻辑在 get()）。useFreshConnection
     * 为真时走 freshNoFollowClient（连接池容量 0，必建新连接）。
     */
    private fun getOnce(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        limitBytes: Int,
        range: String?,
        allowLocal: Boolean,
        callSlot: AtomicReference<Call?>?,
        diag: TransportDiag?,
        deadlineMs: Long,
        useFreshConnection: Boolean,
        http1Only: Boolean = false,
    ): Result {
        var currentUrl = url
        var currentHeaders = headers
        var redirects = 0
        // v1052 part5 P2-01：总预算——timeoutMs 是整次调用（含全部重定向跳在内）
        // 的预算，不再每跳重置（以前 5 跳 × 30 秒 = 单次调用最长 150 秒）；
        // 每跳取 min(单跳超时, 剩余预算）。
        // 注意：deadlineMs 由 get() 算好传进来（重试共享同一个总预算）。
        val httpClient = when {
            http1Only -> http1NoFollowClient
            useFreshConnection -> freshNoFollowClient
            else -> noFollowClient
        }
        while (true) {
            val call = httpClient.newCall(buildRequest(currentUrl, currentHeaders, range, diag))
            callSlot?.set(call)
            // OkHttp 4.12 的 Call.timeout() 只有总超时（timeout），没有
            // connect/read/write 分项——总超时即本次调用的连接+读取+写入
            // 上限，够用了（client 默认 30 秒是另一层上限）。
            val remainingMs = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(1L)
            call.timeout().timeout(minOf(timeoutMs.toLong(), remainingMs), TimeUnit.MILLISECONDS)
            try {
                call.execute().use { resp ->
                    val code = resp.code
                    val finalUrl = resp.request.url.toString()
                    val contentType = resp.header("Content-Type")
                    val location = resp.header("Location")
                    if (code in 300..399 && location != null && redirects < MAX_REDIRECTS) {
                        val next = try {
                            java.net.URL(java.net.URL(currentUrl), location).toString()
                        } catch (_: Exception) {
                            null
                        }
                        if (next != null && PageParser.redirectTargetAllowed(url, next, allowLocal)) {
                            redirects++
                            // v1.0.47 P0-1：跨站跳转时按跳重建请求头——
                            // Cookie/Authorization/Referer 不许带到别的站。
                            currentHeaders = buildRedirectHeaders(currentUrl, next, currentHeaders)
                            currentUrl = next
                            return@use // 关掉本次响应，继续下一跳（body 不读）
                        }
                        // 复检不通过（跳到内网/本机）或地址解不出：停在这里，
                        // 把该 3xx 结果原样返回，不替它请求内网地址。
                    }
                    val body = resp.body
                    val (bytes, truncated) = if (body != null) {
                        // v1.0.68 (7)：读体时断开（unexpected end of stream /
                        // connection closed 等）包成 BodyReadInterrupted——
                        // 响应头已收到，说明连接建起来了，断在读体上，值得
                        // 换新连接重试一次（get() 里做）；连接建立阶段的失败
                        // 不走这里（call.execute() 抛出的原样出，不重试）。
                        try {
                            body.byteStream().use { readCapped(it, limitBytes) }
                        } catch (e: IOException) {
                            throw BodyReadInterrupted(e)
                        }
                    } else {
                        ByteArray(0) to false
                    }
                    return Result(code, finalUrl, contentType, bytes, location, truncated)
                }
            } finally {
                callSlot?.set(null)
            }
            // 上面 return@use 的那次循环：resp 已关，currentUrl 已是下一跳。
            // 注意：use 块里 return@use 只结束 use，不结束 while——走到
            // 这里说明本次是可跟随的重定向，继续循环发下一跳。
            if (redirects == 0 && currentUrl == url) {
                // 不可能分支：防御性兜底，避免 return@use 后死循环。
                throw RuntimeException("重定向跟随异常")
            }
        }
    }

    /**
     * GET 文本：非 2xx 抛 RuntimeException("HTTP <码>")，与旧 MacCms.get 一致。
     * v1.0.47 P2-9 收尾：本函数曾因“零调用方”被删，但 AppHttpTest /
     * Audit43NetTest 里 4 处测试仍在调它（grep 漏查），故恢复；恢复时
     * 按 P1-32 的修法精神补上 truncated 判超限（超 16MB 抛错，不再
     * 静默拿截断文本）。
     */
    /**
     * v1.0.104：POST JSON（猫爪 Node 站接口只注册 POST 路由，GET 必 404，
     * 真机首测证实）。不自动跟随重定向；4xx/5xx 不抛，调用方按码处理；
     * allowLocal 语义与 get() 一致（本机 Node 服务传 true）。
     */
    fun postJson(
        url: String,
        jsonBody: String,
        timeoutMs: Int = 30_000,
        limitBytes: Int = 16 * 1024 * 1024,
        allowLocal: Boolean = false,
    ): Result {
        if (!PageParser.validRemoteUrl(url, allowLocal)) {
            throw IllegalArgumentException("AppHttp.postJson 起始地址无效或指向内网/本机")
        }
        val request = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val call = noFollowClient.newCall(request)
        call.timeout().timeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        call.execute().use { resp ->
            val body = resp.body
            val (bytes, truncated) = if (body != null) {
                readCapped(body.byteStream(), limitBytes)
            } else {
                ByteArray(0) to false
            }
            return Result(
                code = resp.code,
                finalUrl = url,
                contentType = body?.contentType()?.toString(),
                bytes = bytes,
                location = resp.header("Location"),
                truncated = truncated,
            )
        }
    }

    fun getText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 12_000,
        allowLocal: Boolean = false,
    ): String {
        val r = get(url, headers, timeoutMs, allowLocal = allowLocal)
        if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
        if (r.truncated) throw RuntimeException("文件超过 16 MB 上限")
        return r.text()
    }

    /**
     * GET 字节：非 2xx 抛；body 超 limitBytes 抛。
     * v1.0.43 P1-32：用 Result.truncated 判超限，不再靠 limit+1 的
     *  trick（get() 只截断不抛的旧写法）。
     * v1052 part2 P2-15：allowLocal 透传给 get()（默认 false，起始地址校验用）。
     */
    fun getBytesOrThrow(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        limitBytes: Int = 16 * 1024 * 1024,
        allowLocal: Boolean = false,
    ): ByteArray {
        val r = get(url, headers, timeoutMs, limitBytes, allowLocal = allowLocal)
        if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
        if (r.truncated) {
            throw RuntimeException(
                if (limitBytes == 16 * 1024 * 1024) "文件超过 16 MB 上限"
                else "文件超过 ${limitBytes / 1024} KB 上限",
            )
        }
        return r.bytes
    }

    /** 远端脚本（.py/.js）下载总尝试次数（v1.0.64：首次 + 重试 1 次）。 */
    const val REMOTE_DOWNLOAD_ATTEMPTS = 2

    /**
     * v1.0.64：远端脚本下载重试——只对超时/网络错重试（总尝试 attempts 次），
     * 其它错（HTTP 4xx、超限）立即抛。两次尝试之间不 sleep：失败形态多是
     * 网络一时停住或首字节慢，重开一条新连接往往就通；sleep 只会拖长用户
     * 等待。fetcher 只包网络调用本身（getBytesOrThrow），不包内容校验。
     */
    internal fun downloadWithRetry(
        fetcher: () -> ByteArray,
        attempts: Int = REMOTE_DOWNLOAD_ATTEMPTS,
    ): ByteArray {
        var last: Exception? = null
        repeat(attempts.coerceAtLeast(1)) {
            try {
                return fetcher()
            } catch (e: Exception) {
                last = e
                if (!isRetryableDownloadError(e)) throw e
            }
        }
        throw last!!
    }

    /** 可重试的下载错：IO 异常（含 OkHttp 的超时取消）、超时文案、HTTP 5xx。 */
    internal fun isRetryableDownloadError(e: Exception): Boolean {
        if (e is java.io.IOException) return true
        val m = e.message.orEmpty()
        return m.contains("timeout", ignoreCase = true) || m.startsWith("HTTP 5")
    }

    /**
     * v1.0.68 (4)：远端脚本下载的镜像 fallback（通用机制，不针对任何单个站）。
     * raw.githubusercontent.com 前缀的地址才有镜像（gh-proxy 的通用前缀
     * 代理：https://mirror.ghproxy.com/<原地址>）；其他域返回 null，不走镜像。
     * 纯函数，可单测。
     */
    fun mirrorFallbackUrl(url: String): String? {
        val u = url.trim()
        return if (u.startsWith("https://raw.githubusercontent.com/")) {
            "https://mirror.ghproxy.com/$u"
        } else {
            null
        }
    }

    /**
     * v1.0.68 (4)：主路 + 镜像两段下载（通用机制）——主路走现有
     * downloadWithRetry（25 秒 + 重试一次），失败后若有镜像地址则用单次
     * fetcher 试镜像（同超时/同上限，不再重试）；两路都失败才报错，文案
     * 写清两条路都试过。fetcher 只包单次网络调用（getBytesOrThrow），
     * 由调用方按脚本类型传超时与上限；只做下载 fallback，不改蜘蛛逻辑；
     * 下载成功才缓存（缓存逻辑仍在调用方，见 PySpider/JsSpider）。
     * 背景：手机到 raw.githubusercontent.com 有时基本不通，25 秒 + 重试
     * 一次不够；镜像是同一份文件的另一个入口，不是针对某个站的特例。
     */
    internal fun downloadWithMirrorFallback(
        url: String,
        fetcher: (String) -> ByteArray,
    ): ByteArray {
        try {
            return downloadWithRetry({ fetcher(url) })
        } catch (mainErr: Exception) {
            val mirror = mirrorFallbackUrl(url) ?: throw mainErr
            try {
                return fetcher(mirror)
            } catch (mirrorErr: Exception) {
                throw RuntimeException(
                    // v1.0.89：报错文案里的地址先脱敏——带 userinfo 的
                    // 地址会把账密带进错误提示与日志。
                    "下载失败（主路与镜像都试过）：主路 ${CrashLog.sanitizeUrlForLog(url)}：${mainErr.message ?: mainErr.javaClass.simpleName}；" +
                        "镜像 ${CrashLog.sanitizeUrlForLog(mirror)}：${mirrorErr.message ?: mirrorErr.javaClass.simpleName}",
                    mirrorErr,
                )
            }
        }
    }

    // ===================== v1.0.72 S10：Range 断点续传 =====================
    //
    // 背景：.py/.js/jar 的下载失败以前是整文件重下（downloadWithRetry，
    // 25 秒 + 重试一次 + gh-proxy 镜像 fallback）；文件普遍 <1MB，续传
    // 收益有限，但中断后重下整文件在弱网下会反复超时——续传只对“已收到
    // 一部分、读体中途断开”的那一类失败生效，连接建立阶段就失败（0 字
    // 节）时没东西可续，按老路整文件重试一次。
    // 适用范围只限本节的 downloadResumable（.py/.js/jar 下载）；通用
    // get()/getBytesOrThrow 不动（JSON API 等不走续传，避免 Range 语义
    // 扩到全站）。服务端不支持 206 时回退整文件下载（200 全量），绝不
    // 拼出损坏的文件（206 的 Content-Range 起点对不上时也回退整文件）。

    /** getPartial 的一次尝试结果（读体中途断开时 bytes 是已读到的部分）。 */
    internal data class PartialResult(
        val code: Int,
        val bytes: ByteArray,
        /** 读到流末尾（未超限、未中断）才为 true。 */
        val complete: Boolean,
        val contentRange: String?,
        val contentLength: Long?,
    )

    /**
     * 解析 Content-Range 起点（纯函数，可单测）——"bytes 123-456/789"
     * 返回 123；"bytes *" 形式（未知总长）、缺失、格式不对返回 null。
     */
    internal fun parseContentRangeStart(contentRange: String?): Long? {
        if (contentRange == null) return null
        val m = Regex("^bytes (\\d+)-\\d+/").find(contentRange.trim()) ?: return null
        return m.groupValues[1].toLongOrNull()
    }

    /**
     * 单次 Range 感知 GET（内部用；与 getOnce 同一套重定向规则：手动跟随
     * 最多 5 跳、每跳复检、跨站剥离敏感头、共享总预算；区别只有两处：
     * ① 读体中途断开不抛，返回已读到的部分（complete=false）供续传；
     * ② 响应头里的 Content-Range / Content-Length 原样带回。
     * 连接建立阶段失败（execute 抛）仍原样抛——那时 0 字节，无可续传。
     * body 超 limitBytes 时抛 RuntimeException（与 getBytesOrThrow 的
     * 超限口径一致，不静默截断）。
     */
    internal fun getPartial(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 25_000,
        limitBytes: Int = 16 * 1024 * 1024,
        range: String? = null,
        allowLocal: Boolean = false,
    ): PartialResult {
        if (!PageParser.validRemoteUrl(url, allowLocal)) {
            throw IllegalArgumentException("AppHttp.getPartial 起始地址无效或指向内网/本机")
        }
        val deadlineMs = System.currentTimeMillis() + timeoutMs
        var currentUrl = url
        // v1.0.89：同 get()，userinfo Basic 先种子，重定向按
        // buildRedirectHeaders 保留/剥离。
        var currentHeaders = withUserInfoAuth(headers, url)
        var redirects = 0
        while (true) {
            val call = noFollowClient.newCall(buildRequest(currentUrl, currentHeaders, range))
            val remainingMs = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(1L)
            call.timeout().timeout(minOf(timeoutMs.toLong(), remainingMs), TimeUnit.MILLISECONDS)
            call.execute().use { resp ->
                val code = resp.code
                val location = resp.header("Location")
                if (code in 300..399 && location != null && redirects < MAX_REDIRECTS) {
                    val next = try {
                        java.net.URL(java.net.URL(currentUrl), location).toString()
                    } catch (_: Exception) {
                        null
                    }
                    if (next != null && PageParser.redirectTargetAllowed(url, next, allowLocal)) {
                        redirects++
                        currentHeaders = buildRedirectHeaders(currentUrl, next, currentHeaders)
                        currentUrl = next
                        return@use
                    }
                }
                val contentRange = resp.header("Content-Range")
                val contentLength = resp.header("Content-Length")?.toLongOrNull()
                val body = resp.body
                if (body == null) return PartialResult(code, ByteArray(0), true, contentRange, contentLength)
                // 读体中途断开（unexpected end of stream / connection
                // closed）不抛：已读到的字节留给续传；只在读满上限后
                // 发现还有数据时按超限抛（与 getBytesOrThrow 同口径）。
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                var interrupted: IOException? = null
                try {
                    body.byteStream().use { input ->
                        while (total < limitBytes) {
                            val n = input.read(buf, 0, minOf(buf.size, limitBytes - total))
                            if (n < 0) break
                            total += n
                            out.write(buf, 0, n)
                        }
                        if (total >= limitBytes && input.read() >= 0) {
                            throw RuntimeException("文件超过 ${limitBytes / 1024} KB 上限")
                        }
                    }
                } catch (e: IOException) {
                    interrupted = e
                }
                val bytes = out.toByteArray()
                // 循环正常结束只有两种可能：读到 EOF（total < limit），或
                // 恰好读满 limit 且补读到 EOF——都是完整；超限已在上面
                // 抛 RuntimeException；中断时 interrupted 非空。
                val complete = interrupted == null
                return PartialResult(code, bytes, complete, contentRange, contentLength)
            }
            if (redirects == 0 && currentUrl == url) {
                throw RuntimeException("重定向跟随异常")
            }
        }
    }

    /**
     * 可续传下载（.py/.js/jar 下载用；通用机制，不针对任何单个站）：
     * ① 先整文件拉一次；完整即返回。
     * ② 读体中途断开且已读到一部分字节时，用 Range: bytes=<已有>- 续传
     * 一次：服务端回 206 且 Content-Range 起点对得上就拼接返回；
     * 回 200（服务端不支持 Range）就用这次的全量体（回退整文件下载）；
     * 206 但 Content-Range 缺失/起点对不上时再整文件拉一次（不拼损坏
     * 文件）；续传那次本身又中断则抛错（只续传一次，不无限续）。
     * ③ 第一次 0 字节就失败（连接建立阶段）时没东西可续，整文件重试
     * 一次（与 downloadWithRetry 同节奏）；两次都拿不到完整文件时抛错。
     * 非 2xx 按 getBytesOrThrow 的口径抛 RuntimeException("HTTP <码>")。
     */
    fun downloadResumable(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 25_000,
        limitBytes: Int = 16 * 1024 * 1024,
        allowLocal: Boolean = false,
    ): ByteArray {
        val first = try {
            getPartial(url, headers, timeoutMs, limitBytes, range = null, allowLocal = allowLocal)
        } catch (e: Exception) {
            // 连接建立阶段就失败（0 字节）：没东西可续，整文件重试一次
            // （与 downloadWithRetry 的节奏一致）。
            return retryFullDownload(url, headers, timeoutMs, limitBytes, allowLocal, "首次连接失败：${e.message ?: e.javaClass.simpleName}")
        }
        if (first.code in 500..599) {
            // 服务端 5xx：整文件重试一次（与 downloadWithRetry 的 5xx
            // 可重试一致）；4xx 立即抛（老路同样不重试 4xx）。
            return retryFullDownload(url, headers, timeoutMs, limitBytes, allowLocal, "首次 HTTP ${first.code}")
        }
        if (first.code !in 200..299) throw RuntimeException("HTTP ${first.code}")
        if (first.complete) return first.bytes
        if (first.bytes.isEmpty()) {
            // 0 字节就断：没东西可续，整文件重试一次。
            return retryFullDownload(url, headers, timeoutMs, limitBytes, allowLocal, "首次 0 字节就断开")
        }
        val have = first.bytes.size
        val resumed = getPartial(url, headers, timeoutMs, limitBytes, range = "bytes=$have-", allowLocal = allowLocal)
        return when (resumed.code) {
            206 -> {
                val start = parseContentRangeStart(resumed.contentRange)
                if (start == have.toLong()) {
                    if (!resumed.complete) {
                        throw IOException("续传中途又断开（已读 $have + ${resumed.bytes.size} 字节）")
                    }
                    first.bytes + resumed.bytes
                } else {
                    // 206 但 Content-Range 缺失/起点对不上：不拼损坏文件，
                    // 整文件重拉一次（服务端行为异常时仍有老路可走）。
                    val full = getPartial(url, headers, timeoutMs, limitBytes, range = null, allowLocal = allowLocal)
                    if (full.code !in 200..299) throw RuntimeException("HTTP ${full.code}")
                    if (!full.complete) {
                        throw IOException("续传起点不对且整文件重拉也中途断开（已读 ${full.bytes.size} 字节）")
                    }
                    full.bytes
                }
            }
            200 -> {
                // 服务端不支持 Range（忽略 Range 回全量）：回退整文件下载。
                if (!resumed.complete) {
                    throw IOException("服务端不支持 Range 且整文件下载中途断开（已读 ${resumed.bytes.size} 字节）")
                }
                resumed.bytes
            }
            else -> throw RuntimeException("HTTP ${resumed.code}")
        }
    }

    /** downloadResumable 的整文件重试一次（内部用；重试也拿不到完整文件时抛）。 */
    private fun retryFullDownload(
        url: String,
        headers: Map<String, String>,
        timeoutMs: Int,
        limitBytes: Int,
        allowLocal: Boolean,
        note: String,
    ): ByteArray {
        val retry = getPartial(url, headers, timeoutMs, limitBytes, range = null, allowLocal = allowLocal)
        if (retry.code !in 200..299) throw RuntimeException("HTTP ${retry.code}（$note）")
        if (retry.complete) return retry.bytes
        throw IOException("下载中途断开，两次尝试都未拿到完整文件（已读 ${retry.bytes.size} 字节；$note）")
    }

    /**
     * v1.0.72 S10：可续传版的主路 + 镜像两段下载（与上面 fetcher 版同款
     * 文案与 fallback 顺序，区别是每段都走 downloadResumable 而不是
     * 整文件重下）。调用方切换方法见汇报（PySpider / JsSpider 各一行，
     * jar 下载同款）：把 downloadWithMirrorFallback(url) { u ->
     * getBytesOrThrow(...) } 换成 downloadWithMirrorFallback(url,
     * headers, timeoutMs, limitBytes)。在调用方切换前，本函数无调用
     * 方——机制先行、接线后生效，不改现有下载路径、不带回归风险。
     */
    internal fun downloadWithMirrorFallback(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 25_000,
        limitBytes: Int = 16 * 1024 * 1024,
        allowLocal: Boolean = false,
    ): ByteArray {
        try {
            return downloadResumable(url, headers, timeoutMs, limitBytes, allowLocal)
        } catch (mainErr: Exception) {
            val mirror = mirrorFallbackUrl(url) ?: throw mainErr
            try {
                return downloadResumable(mirror, headers, timeoutMs, limitBytes, allowLocal)
            } catch (mirrorErr: Exception) {
                throw RuntimeException(
                    // v1.0.89：报错文案里的地址先脱敏——带 userinfo 的
                    // 地址会把账密带进错误提示与日志。
                    "下载失败（主路与镜像都试过）：主路 ${CrashLog.sanitizeUrlForLog(url)}：${mainErr.message ?: mainErr.javaClass.simpleName}；" +
                        "镜像 ${CrashLog.sanitizeUrlForLog(mirror)}：${mirrorErr.message ?: mirrorErr.javaClass.simpleName}",
                    mirrorErr,
                )
            }
        }
    }

    // ===================== v1.0.72 S10 Range 续传结束 =====================

    /**
     * 不自动跟随重定向的 GET（供 fetchImportBytes / fetchConfigBytes /
     * probePlayable 的手动 5 跳逻辑用：3xx 时调用方自己读 Location 再发
     * 下一跳，跳数超 5 才报错。共享 noFollowClient，不再每次
     * newBuilder() 新建 client）。
     */
    fun getNoFollow(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 30_000,
        limitBytes: Int = 16 * 1024 * 1024,
        range: String? = null,
    ): Result {
        val call = noFollowClient.newCall(buildRequest(url, withUserInfoAuth(headers, url), range))
        call.timeout().timeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        call.execute().use { resp ->
            val code = resp.code
            val finalUrl = resp.request.url.toString()
            val contentType = resp.header("Content-Type")
            val location = resp.header("Location")
            val body = resp.body
            val (bytes, truncated) = if (body != null) {
                body.byteStream().use { readCapped(it, limitBytes) }
            } else {
                ByteArray(0) to false
            }
            return Result(code, finalUrl, contentType, bytes, location, truncated)
        }
    }
}
