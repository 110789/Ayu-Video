package com.ayu.video

import com.github.catvod.crawler.Spider
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Collections
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * v1.0.15 阶段 6：本机代理转发（任务 §28“支持代理转发地址”）。
 *
 * 为什么需要它（两件事，系统播放器自己都做不到）：
 * 1) parses 返回的地址可能是 proxy:// 形态（TVBox 的代理转发地址），
 *    播放器播不了这种 scheme，得有个本地端点把它转成 http://127.0.0.1。
 * 2) 需要验证头（Referer / Cookie）的 HLS：系统播放器只在 setDataSource
 *    时带一次请求头，分片是播放器内部另起的请求、不带自定义头，防盗链的
 *    源会 403；本机代理在服务端带头取流，并把 m3u8 里的分片地址也改写成
 *    代理地址，分片请求同样带头。
 * mp4 不走代理（单请求 + Range，播放器自带请求头就够了）；代理起不来
 * 就直连（至少首请求带头），不因此判死刑（见 MacCms.wrapForPlayer）。
 *
 * 实现：127.0.0.1 上的临时端口 ServerSocket（只绑本机，不对外暴露），
 * 每个转发目标一个 session（id → 目标地址 + 请求头）；播放器播
 * http://127.0.0.1:<port>/s/<id>，代理按 session 的头去源站取流。
 * m3u8 响应会改写：每条非注释行（分片/变体地址）改成同 session 的代理
 * 地址（?u= 绝对地址），分片同样走代理、同样带头；Range 请求原样转发，
 * 206 + Content-Range 原样回传。纯 java.net，不引新依赖，JVM 可单测。
 */
object LocalProxy {
    private data class Session(val target: String, val headers: Map<String, String>, val allowLocalTarget: Boolean = false)

    private val sessions = Collections.synchronizedMap(mutableMapOf<String, Session>())

    /**
     * v1.0.57：蜘蛛 proxy() 解析器（Store 在加载 jar 蜘蛛时设置，
     * 见 SpiderJarLoader.instanceForSite）。蜘蛛的 proxyUrl() 拼的
     * 是 /proxy?do=jar&siteKey=...&...，以前 serve() 只认 /s/<会话>，
     * 这类地址一律 404（Demo 的 proxy 播放源、AList/WebDAV 的代理
     * 地址都播不了）。未设置或查不到实例时照实 404，不伪造响应。
     */
    @Volatile
    var spiderResolver: ((siteKey: String) -> Spider?)? = null

    /**
     * v1.0.98：全部已加载蜘蛛实例（整合 QiyingBox v0.7
     * JarLoader.proxy 思路）：蜘蛛返回的代理地址不带 siteKey、
     * do 是蜘蛛自有动作名（如 do=live）时，逐个问已加载蜘蛛的
     * proxy()，第一个返回非空结果的接管。Store 接线。
     */
    @Volatile
    var allSpidersResolver: (() -> List<Spider>)? = null

    /** v1.0.98：TVBox 约定本机代理端口（整合 QiyingBox v0.7
     * 固定 9978 思路）：优先绑 9978，蜘蛛写死
     * http://127.0.0.1:9978/proxy?... 的地址也能通；被占时
     * 回退临时端口，Proxy.set 仍报实际端口，不因此起不来。 */
    internal const val PREFERRED_PORT = 9978

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var boundPort: Int = 0

    /**
     * v1.0.43 P2-21：线程池设上限（以前是 newCachedThreadPool 无上限，
     * 每个连接一个线程）。4 核心 / 32 上限 / 128 队列，满了由 accept
     * 线程自己跑（CallerRunsPolicy，不丢连接、不无限建线程）。
     */
    private val pool = ThreadPoolExecutor(
        4, 32, 60L, TimeUnit.SECONDS,
        LinkedBlockingQueue(128),
        { r -> Thread(r).apply { isDaemon = true; name = "local-proxy-worker" } },
        ThreadPoolExecutor.CallerRunsPolicy(),
    )

    /**
     * v1.0.44 P2-22b：fetchAndServe 专用的 no-follow client 单例（与
     * LiveProbe 的 liveProbeNoFollowClient 同款做法：AppHttp.kt 不在
     * 本次分工内，从 AppHttp.client 派生，仍共享同一套连接池/DNS/信任
     * 配置）。连接/读取各 30 秒，与 AppHttp 的 30 秒对齐（v1.0.47
     * P2-5：以前 15 秒，弱网下分片两次读之间停顿超 15 秒就中途掐断；
     * 流式直传的空闲上限另由读循环里的 lastReadAt 管，见 fetchAndServe）。
     * 不用 Call.timeout() 总超时——流式大体（mp4/分片）慢慢传也可能超
     * 总预算，旧 readTimeout 只是单次读空闲超时。
     */
    private val noFollowClient: OkHttpClient by lazy {
        AppHttp.client.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** v1.0.44 P2-22b：手动跟随重定向的上限（与 AppHttp.get 的 5 跳一致）。 */
    private const val MAX_REDIRECTS = 5

    /** 注册一个转发目标，返回播放器可直接播的本机地址。
     * v1.0.25 P2：会话只留最近 64 个——以前只增不减，播得越多
     * 攒得越多（小泄漏）；旧会话本来也不会再被播。 */
    @Synchronized
    fun urlFor(
        target: String,
        headers: Map<String, String>,
        // v1.0.116：仅 Node origin 本机地址由调用方核对 origin 后
        // 传 true；普通会话本机/内网目标仍在 serve 处拒绝。
        allowLocalTarget: Boolean = false,
    ): String {
        val port = ensureStarted()
        // v1.0.29 P2：会话号改随机 token（以前是顺序 s1、s2…，本机别的
        // App 猜到就能借代理把带 Cookie 的请求发到任意地址）。
        val id = UUID.randomUUID().toString().replace("-", "").take(16)
        sessions[id] = Session(target, cleanProxyHeaders(headers), allowLocalTarget)
        while (sessions.size > 64) {
            val oldest = sessions.keys.firstOrNull() ?: break
            sessions.remove(oldest)
        }
        return "http://127.0.0.1:$port/s/$id"
    }

    /** 启动本机代理并返回绑定端口（供 App 启动时接线 Proxy.set 用；
     * ensureStarted 是 private，启动逻辑只此一处）。
     * v1052 part6 B-18：port() 访问器已删（生产零调用），取端口一律
     * 调 ensureRunning()（未启动时拉起，已启动时直接返回绑定端口）。 */
    fun ensureRunning(): Int = ensureStarted()

    /**
     * v1.0.116：会话头清洗（纯函数）——去掉逐跳/长度类头
     * （Host/Content-Length/Connection/Transfer-Encoding/
     * Accept-Encoding 由代理自己定），头名只留 token 字符、
     * 头值剥 CR/LF 与控制字符，防蜘蛛/接口返回的脏头注入
     * 请求行或让 OkHttp 抛错整流失败。
     */
    internal fun cleanProxyHeaders(headers: Map<String, String>): Map<String, String> {
        val drop = setOf("host", "content-length", "connection", "transfer-encoding", "accept-encoding")
        val out = LinkedHashMap<String, String>()
        for ((k, v) in headers) {
            val name = k.trim()
            if (name.isEmpty() || name.lowercase() in drop) continue
            if (!name.all { it.isLetterOrDigit() || it in "!#$%&'*+-.^_`|~" }) continue
            val value = v.filter { it == '\t' || it.code in 0x20..0x7e || it.code > 0x7f }.trim()
            if (value.isNotEmpty()) out[name] = value
        }
        return out
    }

    /** v1.0.116：响应头值/类型清洗（纯函数）——剥 CR/LF 防注入。 */
    internal fun cleanHeaderValue(v: String): String =
        v.filter { it == '\t' || it.code in 0x20..0x7e || it.code > 0x7f }.trim()

    /**
     * v1.0.33：把本机代理地址解回原始地址 + 会话头（纯函数，只认严格
     * 的 /s/<id> 形，供 ExoEngine 的 HLS 直注用——OkHttpDataSource
     * 自己带请求头去源站取流，不再经本地代理绕一圈）。
     * 只解这一种：host 须是 127.0.0.1、端口须等于当前绑定端口、路径须
     * 匹配 ^/s/[0-9a-f]{16}$、无 query；命中返回（目标地址，会话头），
     * 否则 null。
     * 不解的：?u= 形（跨 host 代理，v1.0.29 的 400 守卫仍在 serve 那路）、
     * M3u8Purify 自己的本机服务地址（净化后的地址，那边自己管）、
     * 任意外网地址。session 不存在也返回 null（已被逐出或从未注册）。
     */
    fun sessionFor(proxyUrl: String): Pair<String, Map<String, String>>? {
        val parsed = try {
            URL(proxyUrl)
        } catch (_: Exception) {
            return null
        }
        if (parsed.host != "127.0.0.1") return null
        if (boundPort == 0 || parsed.port != boundPort) return null
        if (!parsed.query.isNullOrEmpty()) return null
        val id = Regex("^/s/([0-9a-f]{16})$").matchEntire(parsed.path)?.groupValues?.get(1) ?: return null
        val session = sessions[id] ?: return null
        return session.target to session.headers
    }

    /** 取 URL 的 host（取不到返回 null；纯函数，可单测）。 */
    fun hostOf(url: String): String? = try {
        URL(url).host?.takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }

    /**
     * v1.0.101 P0-2：跨 host 分片的会话头过滤（纯函数，可单测）——
     * HLS 清单与分片常在不同 CDN host，旧逻辑带 Referer 会话就对跨
     * host ?u= 直接回 400，整条流播不了。改：跨 host 允许 Referer/
     * Origin/UA（防盗链靠它们），只剥 Cookie/Authorization（凭据不
     * 跨站）；同 host 原样。host 取不到按跨 host 处理（剥凭据保安全，
     * 不挡播放）。
     */
    internal fun headersForProxyTarget(
        sessionHeaders: Map<String, String>,
        sessionTarget: String,
        target: String,
    ): Map<String, String> {
        val a = hostOf(sessionTarget)
        val b = hostOf(target)
        if (a != null && b != null && a.equals(b, ignoreCase = true)) return sessionHeaders
        return sessionHeaders.filterKeys {
            !it.equals("Cookie", ignoreCase = true) &&
                !it.equals("Authorization", ignoreCase = true)
        }
    }

    /** v1.0.101 P1-12：响应正文开头是不是 m3u8 播放列表（纯函数）——
     * 无后缀地址 Content-Type 常是 text/plain/octet-stream，只能按
     * #EXTM3U 正文识别（容 BOM/前导空白）。 */
    internal fun looksLikePlaylistHead(head: ByteArray): Boolean {
        val text = String(head, Charsets.UTF_8)
            .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        return text.startsWith("#EXTM3U")
    }

    /** v1.0.101：重定向逐跳头过滤（纯函数）——跨 host 只剥
     * Cookie/Authorization，保留 Referer/Origin/UA；同 host 保留全部
     * 并把上一跳 userinfo 的 Basic 种进来（与 AppHttp 同口径，但
     * AppHttp 跨站白名单会连 Referer 一起剥，分片防盗链会 403）。 */
    internal fun redirectHeadersForProxy(
        prevUrl: String,
        nextUrl: String,
        headers: Map<String, String>,
    ): Map<String, String> {
        val filtered = headersForProxyTarget(headers, prevUrl, nextUrl)
        val a = hostOf(prevUrl); val b = hostOf(nextUrl)
        return if (a != null && b != null && a.equals(b, ignoreCase = true)) {
            AppHttp.withUserInfoAuth(filtered, prevUrl)
        } else {
            AppHttp.withUserInfoAuth(filtered, nextUrl)
        }
    }

    /**
     * v1.0.79：本机代理地址的形状判定（纯函数）——host 须是 127.0.0.1、路径须
     * 匹配 ^/s/[0-9a-f]{16}$（与 sessionFor 同款形状）；不要求会话仍在、不要求
     * 端口等于当前绑定端口（会话被逐出/代理重启后旧地址进引擎报网络错、走重试
     * 阶梯，不在播放器入口判死刑）。供 isPlayableUrl 放行自家代理地址——
     * 解析成功的 HLS（带验证头时 wrapForPlayer 改写成本机代理地址）否则会被
     * validRemoteUrl 当内网地址拒掉，解析成功了也播不了。
     */
    fun isProxyUrlShape(url: String): Boolean {
        val parsed = try {
            URL(url.trim())
        } catch (_: Exception) {
            return false
        }
        if (parsed.host != "127.0.0.1") return false
        if (Regex("^/s/([0-9a-f]{16})$").matches(parsed.path)) {
            return parsed.query.isNullOrEmpty()
        }
        // v1.0.98：蜘蛛代理地址 /proxy?do=... 同样是自家本机代理，
        // 播放器入口放行（此前只认 /s/ 形，蜘蛛 proxy 地址解析
        // 成功了也被入口当内网地址拒掉）。
        return parsed.path == "/proxy" &&
            parsed.query?.contains("do=") == true
    }

    /**
     * v1.0.98：蜘蛛写死的本机代理地址改写到实际绑定端口（纯
     * 函数）：host 是 127.0.0.1/localhost、路径 /proxy 的地址，
     * 端口与 boundPort 不同时换成 boundPort，其余原样；不是
     * 本机代理形态返回 null。boundPort 未知（0）时原样返回
     * （优先绑 9978 时写死地址本来就对）。
     */
    /** 是否本机代理形态地址（纯函数；调用方先判形再 ensureRunning，
     * 普通解析不因此拉起代理）。 */
    internal fun isLocalProxyAddress(url: String): Boolean {
        val parsed = try {
            URL(url.trim())
        } catch (_: Exception) {
            return false
        }
        return (parsed.host == "127.0.0.1" ||
            parsed.host.equals("localhost", true)) && parsed.path == "/proxy"
    }

    internal fun rewriteLocalProxyUrl(url: String, boundPort: Int): String? {
        val parsed = try {
            URL(url.trim())
        } catch (_: Exception) {
            return null
        }
        if (parsed.host != "127.0.0.1" && !parsed.host.equals("localhost", true)) return null
        if (parsed.path != "/proxy") return null
        if (boundPort <= 0 || parsed.port == boundPort) return url.trim()
        val query = parsed.query?.let { "?$it" } ?: ""
        return "http://127.0.0.1:$boundPort/proxy$query"
    }

    @Synchronized
    private fun ensureStarted(): Int {
        if (boundPort != 0 && serverSocket?.isClosed == false) return boundPort
        // v1.0.98：优先 9978（见 PREFERRED_PORT），被占回退临时端口。
        val ss = try {
            ServerSocket(PREFERRED_PORT, 50, InetAddress.getByName("127.0.0.1"))
        } catch (_: Exception) {
            ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        }
        serverSocket = ss
        boundPort = ss.localPort
        Thread({
            while (!ss.isClosed) {
                try {
                    val sock = ss.accept()
                    pool.execute { handle(sock) }
                } catch (_: Exception) {
                    // 关闭时 accept 抛异常是正常的
                }
            }
        }, "local-proxy-accept").apply { isDaemon = true }.start()
        return boundPort
    }

    private fun handle(sock: Socket) {
        try {
            sock.soTimeout = 30_000
            val reader = sock.getInputStream().bufferedReader(Charsets.US_ASCII)
            // v1052 part2 P2-29 / part5 P2-24：请求行同样限长读（8KB）——以前
            // readLine() 无上限，本机进程发几 MB 的单行请求行会整行进内存。
            val requestLine = readLineCapped(reader, MAX_REQUEST_LINE_CHARS) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val rawPath = parts[1]
            val reqHeaders = mutableMapOf<String, String>()
            // v1.0.47 P2-4：请求头加 32 行 / 8KB 上限——以前无上限，本机
            // 进程发超大请求头会把工作线程拖住；超了直接关连接。
            // v1052 part2 P2-29 / part5 P2-24：头行也改限长读，读满上限即抛错
            // 关连接（readLineCapped 超限抛 IOException，由外层 catch 关流），
            // 不先整行进内存再判超限。
            var headerLines = 0
            var headerBytes = 0
            while (true) {
                val line = readLineCapped(reader, MAX_REQUEST_LINE_CHARS) ?: break
                if (line.isEmpty()) break
                headerBytes += line.length
                if (++headerLines > 32 || headerBytes > 8192) return
                val idx = line.indexOf(':')
                if (idx > 0) {
                    reqHeaders[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }
            serve(rawPath, reqHeaders, sock.getOutputStream())
            sock.getOutputStream().flush()
        } catch (_: Exception) {
        } finally {
            try {
                sock.close()
            } catch (_: Exception) {
            }
        }
    }

    /** 请求行/头行单行长度上限（与头循环的 8KB 总量上限一致）。 */
    private const val MAX_REQUEST_LINE_CHARS = 8192

    /**
     * v1052 part2 P2-29 / part5 P2-24：限长读一行——逐字符读、满上限即抛
     * IOException（调用方关连接），不像 readLine() 那样先把整行攒进内存。
     * 流到末尾且已读到字符时返回已读内容；无字符即返回 null。
     */
    private fun readLineCapped(reader: java.io.BufferedReader, maxChars: Int): String? {
        val sb = StringBuilder()
        while (true) {
            val c = reader.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) break
            if (c == '\r'.code) continue
            sb.append(c.toChar())
            if (sb.length > maxChars) throw IOException("request line too long")
        }
        return sb.toString()
    }

    private fun serve(rawPath: String, reqHeaders: Map<String, String>, out: OutputStream) {
        // v1.0.47 P2-4：absolute-form 请求行（GET http://127.0.0.1:<port>/s/<id>
        // HTTP/1.1）先还原成 path + query 再解析——以前直接把 "http:" 当
        // 会话 id 查，404。其它 host 的绝对地址还原后同样按路径查会话，
        // 查不到仍 404，不放行。
        val effectivePath = if (rawPath.startsWith("http://") || rawPath.startsWith("https://")) {
            runCatching { URL(rawPath) }.getOrNull()
                ?.let { u -> u.path + (u.query?.let { "?$it" } ?: "") } ?: rawPath
        } else {
            rawPath
        }
        val path = effectivePath.substringBefore('?')
        val query = effectivePath.substringAfter('?', "")
        // v1.0.57：蜘蛛代理（/proxy?do=jar|py|js&siteKey=...）先分流，不走
        // /s/<会话> 的表——蜘蛛的 proxyUrl() 就是这个形态。
        // v1.0.72 JS-4：do=js 也走这里（JS 蜘蛛的 proxyUrl() 拼
        // ?do=js&siteKey=...，见 JsEngine.proxyUrl）。
        if (path == "/proxy") {
            serveJarProxy(query, reqHeaders, out)
            return
        }
        val id = path.removePrefix("/s/").substringBefore('/')
        val session = sessions[id]
        if (session == null) {
            writeSimple(out, 404, "text/plain", "unknown proxy session".toByteArray(Charsets.UTF_8))
            return
        }
        // 分片/变体地址走 ?u= 绝对地址（m3u8 改写时拼上）；没有 u 就用注册时的目标地址。
        val target = query.split('&').firstOrNull { it.startsWith("u=") }
            ?.removePrefix("u=")?.let { URLDecoder.decode(it, "UTF-8") }
            ?: session.target
        // v1.0.101 P0-2：跨 host 分片不再回 400——会话头在
        // fetchAndServe 里按 headersForProxyTarget 过滤（剥
        // Cookie/Authorization，留 Referer/Origin/UA）。
        // v1.0.116：本机目标只放行注册时已核对 Node origin 的会话
        // 且目标与注册目标同 origin；?u= 换到其他本机端口仍拒。
        val localOk = session.allowLocalTarget &&
            isNodeOriginUrl(target, session.target)
        if (!localOk && !PageParser.validRemoteUrl(target)) {
            writeSimple(out, 400, "text/plain", "bad target".toByteArray(Charsets.UTF_8))
            return
        }
        fetchAndServe(target, session, id, reqHeaders, out)
    }

    /**
     * v1.0.57：蜘蛛代理端点。蜘蛛的 proxy(Map) 按上游约定返回
     * Object[]{status(Int), mime(String), body(InputStream|byte[]|String)
     * [, headers(Map)]}，这里原样回给播放器（流式直传，不整段读进内存）。
     * Range 头透传给蜘蛛（param "range"；蜘蛛不认就忽略——Demo 的
     * stream 动作就不认）。蜘蛛抛错 / 返回格式不对时回 502，不崩代理。
     * v1.0.61：do=py 也走这里（py 蜘蛛的 proxyUrl() 是 /proxy?do=py），
     * 解析器按 siteKey 先查 py 缓存再查 jar 实例（Store.ensureSpiderResolver），
     * 其余逻辑与 jar 共用。
     * v1.0.72 JS-4：do=js 也走这里（JS 蜘蛛的 proxyUrl() 是 /proxy?do=js），
     * 解析器按 siteKey 查 py 缓存、JS 实例缓存、jar 实例
     * （Store.ensureSpiderResolver）。JS 蜘蛛没有 proxy 方法时（drpy
     * 模式）不透传父类默认的 404 空体，改回 502 明错；函数式蜘蛛没写
     * proxy 时引擎抛“没有实现 proxy”，下面 spider.proxy() 的 catch
     * 包成 502。超时同样走该 catch（“spider proxy failed: …”），不静默空回。
     */
    private fun serveJarProxy(query: String, reqHeaders: Map<String, String>, out: OutputStream) {
        val params = parseQuery(query)
        // v1.0.98：do=ck 探活（整合 QiyingBox v0.7 ProxyServer
        // 思路）：蜘蛛/配置先探本机代理在不在，答 ok。
        if (params["do"] == "ck") {
            writeSimple(out, 200, "text/plain", "ok".toByteArray(Charsets.UTF_8))
            return
        }
        val siteKey = params["siteKey"]
        val resolver = spiderResolver
        val spider = if (!siteKey.isNullOrEmpty() && resolver != null) {
            try {
                resolver(siteKey)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        if (spider == null && params["do"] in setOf("jar", "py", "js") &&
            siteKey.isNullOrEmpty()
        ) {
            // do=jar/py/js 是本 App 的保留路由，缺 siteKey 是坏地址，
            // 明确报错不进通用兜底（v1.0.72 口径）。
            writeSimple(out, 404, "text/plain", "unknown proxy session".toByteArray(Charsets.UTF_8))
            return
        }
        if (spider == null) {
            // v1.0.98：无 siteKey / do 是蜘蛛自有动作名时，逐个问
            // 已加载蜘蛛（见 allSpidersResolver）；都没接管才 404。
            val proxyParams = params.toMutableMap()
            reqHeaders["range"]?.let { proxyParams["range"] = it }
            val all = try {
                allSpidersResolver?.invoke().orEmpty()
            } catch (_: Exception) {
                emptyList()
            }
            for (candidate in all) {
                val result = try {
                    candidate.proxy(proxyParams)
                } catch (_: Exception) {
                    null
                }
                // v1.0.110 默认 404 不截胡：继续问下一个蜘蛛。
                val status = (result?.getOrNull(0) as? Number)?.toInt()
                if (result != null && result.size >= 3 && status != 404 &&
                    serveSpiderProxyResult(result, out)
                ) return
            }
            writeSimple(out, 404, "text/plain", "spider not loaded".toByteArray(Charsets.UTF_8))
            return
        }
        // v1.0.72 JS-4：do=js 且蜘蛛是 JS 蜘蛛但没有函数式 proxy 方法时
        // 报明确错（见 JsSpider.hasFunctionalProxy）。非 JS 蜘蛛（手拼的
        // do=js 地址撞上 jar/py 站）照旧走 spider.proxy()，与 jar/py
        // 分支同款分工，不另发明协议。
        if (params["do"] == "js" && spider is JsSpider && !spider.hasFunctionalProxy) {
            writeSimple(out, 502, "text/plain", "js spider has no proxy method (drpy spider)".toByteArray(Charsets.UTF_8))
            return
        }
        val proxyParams = params.toMutableMap()
        reqHeaders["range"]?.let { proxyParams["range"] = it }
        val result = try {
            spider.proxy(proxyParams)
        } catch (e: Exception) {
            writeSimple(out, 502, "text/plain", ("spider proxy failed: " + (e.message ?: e.javaClass.simpleName)).toByteArray(Charsets.UTF_8))
            return
        }
        if (result == null || result.size < 3 || !serveSpiderProxyResult(result, out)) {
            writeSimple(out, 502, "text/plain", "spider proxy returned bad result".toByteArray(Charsets.UTF_8))
            return
        }
    }

    /** 蜘蛛 proxy() 结果回写（status/mime/body/headers 约定见
     * serveJarProxy 注释）；格式不对返回 false 且不写响应。 */
    private fun serveSpiderProxyResult(result: Array<*>, out: OutputStream): Boolean {
        val status = (result[0] as? Number)?.toInt() ?: 200
        val mime = result[1] as? String ?: "application/octet-stream"
        val body: InputStream = when (val raw = result[2]) {
            is InputStream -> raw
            is ByteArray -> ByteArrayInputStream(raw)
            is String -> ByteArrayInputStream(raw.toByteArray(Charsets.UTF_8))
            else -> return false
        }
        @Suppress("UNCHECKED_CAST")
        val extraHeaders = result.getOrNull(3) as? Map<String, String> ?: emptyMap()
        try {
            val safeStatus = status.coerceIn(100, 599)
            val head = StringBuilder()
            head.append("HTTP/1.1 $safeStatus ${if (safeStatus == 206) "Partial Content" else "OK"}\r\n")
            head.append("Content-Type: ${cleanHeaderValue(mime).ifEmpty { "application/octet-stream" }}\r\n")
            for ((k, v) in cleanProxyHeaders(extraHeaders)) {
                if (k.equals("Content-Type", ignoreCase = true)) continue
                head.append("$k: $v\r\n")
            }
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.US_ASCII))
            body.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            }
            out.flush()
            return true
        } catch (_: Exception) {
            return false
        } finally {
            try {
                body.close()
            } catch (_: Exception) {
            }
        }
    }

    /** 解析 query 串（URL 解码；重复键取最后一个）。 */
    internal fun parseQuery(query: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        if (query.isEmpty()) return result
        for (part in query.split('&')) {
            if (part.isEmpty()) continue
            val idx = part.indexOf('=')
            val key = URLDecoder.decode(if (idx < 0) part else part.substring(0, idx), "UTF-8")
            val value = if (idx < 0) "" else URLDecoder.decode(part.substring(idx + 1), "UTF-8")
            result[key] = value
        }
        return result
    }

    /**
     * v1.0.44 P2-22b：改走 AppHttp 共享单例（连接池/AppDns/信任全部证书），
     * 不再自建 HttpURLConnection。AppHttp.get/getNoFollow 都是整段读
     * body（限长 16MB），播 mp4/分片这种流式大体不能走它们，这里用上面
     * 的 noFollowClient 自己手动跟随、流式直传到底。
     * 每跳按 v1.0.43 P0-11 的 PageParser.redirectTargetAllowed() 复检
     * （起点是原始 target，最多 5 跳；跳内网/本机就停在该 3xx、按原有
     * 非 2xx 分支回 502，不替它请求内网地址）。
     * 其余行为不变：会话头透传（Referer/Cookie 等）、Range/206 透传、
     * Accept-Encoding: identity（见 v1.0.43 P2-21）、源站非 2xx 回 502、
     * 异常回 502（“代理起不来就直连、不判死刑”的兜底在
     * MacCms.wrapForPlayer，这里只负责回 502）。
     * 一处有意的修正：m3u8 判定与改写基准改用跟随后的最终地址——旧代码
     * 用跟随前的 target 判后缀/解相对分片地址，重定向到 .m3u8 时会判错。
     */
    private fun fetchAndServe(
        target: String,
        session: Session,
        sessionId: String,
        reqHeaders: Map<String, String>,
        out: OutputStream,
    ) {
        var resp: Response? = null
        // v1.0.47 P2-5：响应头是否已写出——写出后再出错不许补写 502
        //（502 头会写进 body 中间，流直接损坏），直接关流。
        var headersSent = false
        try {
            var currentUrl = target
            // v1.0.47 P0-1 同款：跟随循环里会话头按跳重建，跨站跳转时
            // Cookie/Authorization/Referer 不带到别的站。
            var hopHeaders = AppHttp.withUserInfoAuth(
                headersForProxyTarget(session.headers, session.target, target), target,
            )
            var redirects = 0
            while (true) {
                val reqBuilder = Request.Builder().url(currentUrl)
                    // v1.0.43 P2-21：强制 identity，不让上游发 gzip——OkHttp
                    // 只在自己加 Accept-Encoding 时才透明解压，显式写 identity
                    // 后长度与实际写出的字节数一致，播放器按它 seek 不错位。
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", MacCms.headerOf(hopHeaders, "User-Agent") ?: MacCms.UA)
                hopHeaders.forEach { (k, v) ->
                    if (!k.equals("User-Agent", ignoreCase = true) && v.isNotEmpty()) {
                        reqBuilder.header(k, v)
                    }
                }
                reqHeaders["range"]?.let { reqBuilder.header("Range", it) }
                resp = noFollowClient.newCall(reqBuilder.build()).execute()
                val code = resp.code
                val location = resp.header("Location")
                if (code in 300..399 && location != null && redirects < MAX_REDIRECTS) {
                    val next = try {
                        URL(URL(currentUrl), location).toString()
                    } catch (_: Exception) {
                        null
                    }
                    if (next != null && PageParser.redirectTargetAllowed(target, next, allowLocal = session.allowLocalTarget && isNodeOriginUrl(next, session.target))) {
                        redirects++
                        hopHeaders = redirectHeadersForProxy(currentUrl, next, hopHeaders)
                        currentUrl = next
                        resp.close()
                        resp = null
                        continue
                    }
                    // 复检不通过（跳内网/本机）或地址解不出：停在这里，
                    // 下面按非 2xx 回 502，不替它请求内网地址。
                }
                break
            }
            val finalResp = resp ?: return
            val code = finalResp.code
            if (code !in 200..299 && code != 206) {
                writeSimple(out, 502, "text/plain", "origin HTTP $code".toByteArray(Charsets.UTF_8))
                return
            }
            val contentType = finalResp.header("Content-Type") ?: ""
            val finalUrl = finalResp.request.url.toString()
            var isPlaylist = contentType.contains("mpegurl", ignoreCase = true) ||
                finalUrl.substringBefore('?').lowercase().endsWith(".m3u8") ||
                MacCms.HlsHints.has(target) || MacCms.HlsHints.has(finalUrl)
            // v1.0.101 P1-12：无后缀播放列表按正文 #EXTM3U 识别——
            // 先 peek 前 512 字节（mark/reset，不消费流），是列表就
            // 走改写路，否则原样流式直传。gzip 体先解压再 peek。
            val peekEncoding = finalResp.header("Content-Encoding")?.trim()?.lowercase()
            val peekRaw = finalResp.body?.byteStream() ?: throw IOException("empty response body")
            val peekStream = java.io.BufferedInputStream(
                if (peekEncoding == "gzip") java.util.zip.GZIPInputStream(peekRaw) else peekRaw,
                8192,
            )
            if (!isPlaylist) {
                peekStream.mark(1024)
                val headBuf = ByteArray(512)
                var hn = 0
                while (hn < 16) {
                    val n = peekStream.read(headBuf, hn, headBuf.size - hn)
                    if (n < 0) break
                    hn += n
                }
                isPlaylist = looksLikePlaylistHead(headBuf.copyOf(hn))
                peekStream.reset()
            }
            if (isPlaylist) {
                // m3u8 一般很小（<1MB），整段读出来改写；超限就当普通流直传（不改写）。
                // v1.0.47 P2-20：上游无视 identity 回 gzip 时先解压再改写——
                // 以前直接按 UTF-8 解 gzip 体，改写出的全是乱码。
                val input = peekStream
                val buf = ByteArray(1024 * 1024)
                var total = 0
                while (total < buf.size) {
                    val n = input.read(buf, total, buf.size - total)
                    if (n < 0) break
                    total += n
                }
                // v1052 part5 P2-25：读满 1MB 后再试读 1 字节——读到才算超限，
                // 读到 EOF 说明恰好 1MB 的完整列表，不误判（与 AppHttp.readCapped 同款探测）。
                val probe = if (total >= buf.size) input.read() else -1
                if (probe < 0) {
                    val text = String(buf.copyOf(total), Charsets.UTF_8)
                    val base = "http://127.0.0.1:${boundPort}/s/$sessionId"
                    val rewritten = rewritePlaylist(text, finalUrl, base)
                    val bytes = rewritten.toByteArray(Charsets.UTF_8)
                    writeSimple(out, code, "application/vnd.apple.mpegurl", bytes)
                    return
                }
                // v1052 part2 P2-20：超限按注释直传（不改写），不再回 502——
                // 已读的字节 + 试读的 1 字节 + 剩余流原样写出，不写 Content-Length。
                val head = StringBuilder()
                head.append("HTTP/1.1 $code ${if (code == 206) "Partial Content" else "OK"}\r\n")
                head.append("Content-Type: application/vnd.apple.mpegurl\r\n")
                head.append("Connection: close\r\n\r\n")
                out.write(head.toString().toByteArray(Charsets.US_ASCII))
                headersSent = true
                out.write(buf, 0, total)
                out.write(probe)
                input.copyTo(out)
                out.flush()
                return
            }
            // 非列表：流式直传（分片 / mp4），状态码与 Range 头原样回传。
            // v1.0.47 P2-20：上游无视 identity 回 gzip 时解压后再透传——
            // 以前丢弃 Content-Encoding、把 gzip 体按视频字节原样透传，
            // Content-Length 是 gzip 长，播放器按视频格式解会失败；解压后
            // 长度未知，不写 Content-Length（Connection: close 兜底），
            // 其它非 identity 编码原样透传该头、长度仍是原长。
            val contentEncoding = finalResp.header("Content-Encoding")?.trim()?.lowercase()
            val isGzip = contentEncoding == "gzip"
            val head = StringBuilder()
            head.append("HTTP/1.1 $code ${if (code == 206) "Partial Content" else "OK"}\r\n")
            if (contentType.isNotEmpty()) head.append("Content-Type: ${cleanHeaderValue(contentType)}\r\n")
            if (!isGzip) finalResp.header("Content-Length")?.let { head.append("Content-Length: $it\r\n") }
            if (contentEncoding != null && contentEncoding != "identity" && !isGzip) {
                head.append("Content-Encoding: $contentEncoding\r\n")
            }
            // gzip 解压后原 Content-Range（指 gzip 体的范围）已失效，一并去掉。
            if (!isGzip) finalResp.header("Content-Range")?.let { head.append("Content-Range: $it\r\n") }
            finalResp.header("Accept-Ranges")?.let { head.append("Accept-Ranges: $it\r\n") }
            head.append("Connection: close\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.US_ASCII))
            headersSent = true
            peekStream.use { input ->
                val buf = ByteArray(8192)
                // v1.0.47 P2-5：总超时与空闲超时分离——慢速流式传输两个字节块
                // 之间停顿久是正常的，只看空闲：30 秒读超时先不判死刑，空闲
                // 满 60 秒才断流（读循环自己记 lastReadAt）。
                var lastReadAt = System.currentTimeMillis()
                while (true) {
                    val n = try {
                        input.read(buf)
                    } catch (e: java.net.SocketTimeoutException) {
                        if (System.currentTimeMillis() - lastReadAt >= 60_000L) break else continue
                    }
                    if (n < 0) break
                    lastReadAt = System.currentTimeMillis()
                    // v1.0.40：实测网速——分片流进播放器的字节按块记进
                    // PlaybackSpeedMeter，加载时画在转圈下面。
                    PlaybackSpeedMeter.addBytes(n.toLong())
                    out.write(buf, 0, n)
                }
            }
            out.flush()
        } catch (e: Exception) {
            // v1.0.47 P2-5：响应头已写出时不再补写 502，直接关流。
            if (!headersSent) {
                try {
                    writeSimple(out, 502, "text/plain", "proxy fetch failed: ${e.message}".toByteArray(Charsets.UTF_8))
                } catch (_: Exception) {
                }
            }
        } finally {
            try {
                resp?.close()
            } catch (_: Exception) {
            }
        }
    }

    private fun writeSimple(out: OutputStream, code: Int, contentType: String, body: ByteArray) {
        val reason = when (code) {
            200 -> "OK"
            206 -> "Partial Content"
            404 -> "Not Found"
            400 -> "Bad Request"
            502 -> "Bad Gateway"
            else -> "OK"
        }
        val head = "HTTP/1.1 $code $reason\r\n" +
            "Content-Type: $contentType\r\n" +
            "Content-Length: ${body.size}\r\n" +
            "Connection: close\r\n\r\n"
        out.write(head.toByteArray(Charsets.US_ASCII))
        out.write(body)
        out.flush()
    }

    /**
     * 把 m3u8 文本里每条非注释行（分片/变体地址）改写成本机代理地址。
     * proxyBase 是同 session 的代理前缀（如 http://127.0.0.1:端口/s/s1），
     * 相对地址先按原列表地址补全再拼 ?u=。注释行（# 开头）与空行原样保留。
     * v1.0.47 P0-2：#EXT-X-KEY / #EXT-X-MAP 行的相对 URI 同款处理——
     * 先按原列表地址补成绝对地址，再改写成代理地址（?u= 绝对地址），
     * 取 KEY 同样走代理带头；绝对地址只补代理前缀、不改地址本身。
     * 以前注释行原样保留，加密 HLS 的相对 KEY 经代理取不到（serve 把
     * key.key 当会话 id 查，404），整条流播不了。纯函数，供单元测试直接验。
     * v1052 part2 P2-30：#EXT-X-SESSION-KEY 同款处理——会话级密钥相对 URI
     * 不改写时，播放器按代理 base 取 KEY 会 404，加密流播不了。
     */
    fun rewritePlaylist(text: String, baseUrl: String, proxyBase: String): String {
        val sb = StringBuilder()
        text.lines().forEach { line ->
            val t = line.trim()
            if (t.isEmpty()) {
                sb.append(line).append("\n")
            } else if (t.startsWith("#") && t.contains("URI=", ignoreCase = true)) {
                // v1.0.101 P1-12：所有带 URI= 的标签都改写（KEY/MAP/
                // SESSION-KEY 之外还有 EXT-X-MEDIA 字幕/音轨、
                // I-FRAME-STREAM-INF 等），以前只认三类，其余相对
                // URI 按代理 base 解析 404。
                sb.append(rewriteKeyOrMapLine(line, baseUrl, proxyBase)).append("\n")
            } else if (t.startsWith("#")) {
                sb.append(line).append("\n")
            } else {
                val abs = PageParser.resolveUrl(baseUrl, t)
                sb.append(proxyBase).append("?u=")
                    .append(URLEncoder.encode(abs, "UTF-8")).append("\n")
            }
        }
        return sb.toString()
    }

    /** 标签行里全部 URI= 属性改写成代理地址（纯函数，可单测）——
     * 引号/单引号/无引号三种写法都认；data: 内嵌 URI 不动。 */
    internal fun rewriteKeyOrMapLine(line: String, baseUrl: String, proxyBase: String): String {
        return Regex("""URI=(?:"([^"]*)"|'([^']*)'|([^,\s]+))""", RegexOption.IGNORE_CASE)
            .replace(line) { m ->
                val uri = m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty()
                if (uri.isEmpty() || uri.startsWith("data:", ignoreCase = true)) {
                    m.value
                } else {
                    val abs = PageParser.resolveUrl(baseUrl, uri)
                    if (abs.isEmpty()) m.value
                    else "URI=\"" + proxyBase + "?u=" + URLEncoder.encode(abs, "UTF-8") + "\""
                }
            }
    }
}
