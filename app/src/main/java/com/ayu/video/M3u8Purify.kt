package com.ayu.video

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * m3u8 净化（TVboxOSC PlayFragment.playUrl + removeMinorityUrl 的移植）：
 *
 * TVboxOSC 播 m3u8 之前不是直接把主列表喂给播放器，而是先自己取一次：
 *  - 主列表（第一条非 # 行是另一个 .m3u8）就跟到变体列表；
 *  - 变体列表里按分片地址前缀计数，2~5 个不同前缀时只保留出现次数最多的
 *    那一拨分片，其余分片行与其前面的 # 行清空（去广告分片），同时把
 *    #EXT-X-KEY 的相对 URI 与保留的分片相对地址都补成绝对地址；
 *  - 清理出内容就通过本机 HTTP 服务（TVboxOSC 的 RemoteServer，地址
 *    http://127.0.0.1:端口/m3u8）喂给播放器；没清理出东西就直接播变体地址；
 *  - 任何一步失败都直接播原始地址（fail-open），不因为净化失败就播不了。
 *
 * 实测（2026-12-06）：多喜一家人第14集、D宿舍第1集、床B·E·D 第1集三条
 * 变体列表都只有一个分片前缀，removeMinorityUrl 返回 null——本机服务
 * 平时不会启动，直接播变体地址。只有含广告分片的流才会走本机服务。
 *
 * 有意没抄的：PlayFragment.startPlayUrl 里重试时把 m3u8 拼到第三方去 BOM
 * 服务（home.jundie.top:666/unBom.php）再播——那是写死的第三方依赖，
 * 不抄；BOM 问题真出现时再另行处理。
 */
object M3u8Purify {

    private const val FETCH_TIMEOUT_MS = 3000
    private const val TOTAL_BUDGET_MS = 5000L
    private const val BODY_CAP = 256 * 1024
    // v1.0.24 网速：净化结果缓存 5 分钟（与解析缓存同 TTL）——重播/
    // 重试/换集回来不再重复拉主列表 + 变体列表（播放器自己还会再拉
    // 一次，净化这次能省就省）。只缓存普通地址结果：去广告走本机服务
    // 时 serve() 的地址带 token、槽位在退出播放页时就停掉，缓存下来的
    // 本机地址下次再播会 404，所以那路不缓存。
    private data class PurifyEntry(val result: String, val atMs: Long)
    private val purifyCache = Collections.synchronizedMap(mutableMapOf<String, PurifyEntry>())
    private const val PURIFY_CACHE_TTL_MS = 5 * 60 * 1000L

    /**
     * v1.0.47 P2-21：净化缓存键含请求头——同一变体地址在不同线路/
     * 不同 Referer 下内容可能不同（源站按 Referer 返回不同分片/广告），
     * 以前只用裸 url 做键，先播的线路结果会被后播的线路直接复用。
     * 键 = url + "|" + stableHash16(按 key 排序后的请求头拼接)。
     */
    internal fun purifyCacheKey(url: String, headers: Map<String, String>): String {
        if (headers.isEmpty()) return url
        val joined = headers.entries
            .sortedBy { it.key.lowercase() }
            .joinToString("\n") { "${it.key.lowercase()}=${it.value}" }
        return url + "|" + stableHash16(joined)
    }

    fun purifyCacheGet(url: String, headers: Map<String, String> = emptyMap()): String? {
        val key = purifyCacheKey(url, headers)
        val e = purifyCache[key] ?: return null
        if (System.currentTimeMillis() - e.atMs > PURIFY_CACHE_TTL_MS) {
            purifyCache.remove(key)
            return null
        }
        return e.result
    }

    fun purifyCachePut(url: String, result: String, headers: Map<String, String> = emptyMap()) {
        // v1.0.25 P2：缓存只留最近 128 条——以前只增不减（过期项只在
        // 读到时才清），播得越多攒得越多。
        if (purifyCache.size >= 128) {
            val oldest = purifyCache.entries.minByOrNull { it.value.atMs }?.key
            if (oldest != null) purifyCache.remove(oldest)
        }
        purifyCache[purifyCacheKey(url, headers)] = PurifyEntry(result, System.currentTimeMillis())
    }

    /** 测试用：清缓存。 */
    fun purifyCacheClear() {
        purifyCache.clear()
    }

    @Volatile
    private var server: ServerSocket? = null
    private var port: Int = 0
    private val lock = Any()

    /**
     * v1052 part2 P2-06：净化服务的有界线程池（与 LocalProxy 同款 4 / 32 /
     * 128 + CallerRunsPolicy）——以前每连接一个裸 Thread，无上限、无复用。
     */
    private val servePool = ThreadPoolExecutor(
        4, 32, 60L, TimeUnit.SECONDS,
        LinkedBlockingQueue(128),
        { r -> Thread(r).apply { isDaemon = true; name = "m3u8-purify-worker" } },
        ThreadPoolExecutor.CallerRunsPolicy(),
    )

    /**
     * v1.0.43 P0-14：净化内容按 token 多槽位存放（token → 净化后的列表字节），
     * serve() 返回带 token 的地址（如 /m3u8/<token>），stop(token) 只清
     * 自己的槽——以前是单个 content + 单个 /m3u8 路径，A 集净化完 serve()
     * 后、B 集净化覆盖 content，A 的播放器再来取 /m3u8 拿到的是 B 的列表，
     * 切集/换线路/预加载并发时会播错集数；stop() 关服务后另一路的播放器
     * 也会断流。
     */
    // v1.0.101 P1-13：槽位带引用计数——stop(token) 只减引用，减到
    // 0 才清；旧屏 dispose 与新屏 serve 竞态时不误杀新 slot。
    private class Slot(val body: ByteArray, var refs: Int = 1)
    private val slots = Collections.synchronizedMap(mutableMapOf<String, Slot>())

    /**
     * 给播放器准备最终地址：m3u8 走“主列表→变体→去广告”净化，非 m3u8 或
     * 已是本机地址的原样返回；任何失败都返回原地址。
     * headers 是播放器会用的请求头（UA + 可能有的 Referer）。
     */
    suspend fun purifyForPlay(url: String, headers: Map<String, String>): String =
        withContext(Dispatchers.IO) {
            // v1.0.101 P1-13：无后缀 HLS（已登记 HlsHints）也净化；
            // 普通无后缀地址不猜，避免给 mp4 多发一次请求。
            val looksHls = url.contains(".m3u8") || MacCms.HlsHints.has(url)
            if (!looksHls || url.contains("://127.0.0.1/")) return@withContext url
            // v1.0.24 网速：缓存命中直接用，不再拉列表。超时预算 8 秒→
            // 5 秒、单次 5 秒→3 秒：净化只是优化，失败就播原地址，
            // 播放器自己会跟变体列表；慢网下不要让净化拖首帧 8 秒。
            purifyCacheGet(url, headers)?.let { return@withContext it }
            // v1.0.101 P1-13：只缓存成功/明确干净的结果——抓取失败/
            // 非 m3u8/超时回原地址不进缓存（旧逻辑把失败也缓存
            // 5 分钟，源站恢复了还一直跳过净化）。
            val outcome = withTimeoutOrNull(TOTAL_BUDGET_MS) { purify(url, headers) }
            val result = outcome?.first ?: url
            if (outcome?.second == true && !result.contains("://127.0.0.1/")) {
                purifyCachePut(url, result, headers)
            }
            result
        }

    /**
     * v1.0.47 P2-1：从本机净化地址里取槽位 token（纯函数，可单测）——
     * 调用方（PlayerScreen 起播处）持有它，换集/换源起播前对旧 token
     * 调 stop(token)，不用等到退出播放页才整清；不是本机净化地址返回 null。
     */
    fun tokenOf(url: String): String? =
        Regex("^http://127\\.0\\.0\\.1:\\d+/m3u8/([0-9a-f]{16})$")
            .matchEntire(url.trim())?.groupValues?.getOrNull(1)

    /** 返回（最终地址， 是否可缓存）——可缓存只限成功净化或明确
     * 干净（主/变体列表确实读到且无广告分片/多变体交播放器自适应）。 */
    private fun purify(url: String, headers: Map<String, String>): Pair<String, Boolean> {
        val master = fetchText(url, headers) ?: return url to false
        if (!master.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")) {
            return url to false
        }
        // 主列表：第一条非 # 行是另一个 .m3u8 就跟过去（PlayFragment.playUrl）
        if (master.contains("#EXT-X-STREAM-INF")) {
            val lines = master.split("\n").map { it.trim() }
            val idx = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
            val rel = (idx + 1 until lines.size)
                .firstOrNull { lines[it].isNotEmpty() && !lines[it].startsWith("#") }
                ?.let { lines[it] } ?: return url to false
            // v1.0.101：变体行无后缀也跟（STREAM-INF 后一行即变体，
            // 内容是不是列表由 fetchText + removeMinorityUrl 把关）。
            val forward = resolveVariantUrl(url, rel)
            if (forward.isEmpty()) return url to false
            val variant = fetchText(forward, headers) ?: return url to false
            if (!variant.trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")) {
                return url to false
            }
            val ruleCleaned = applyPurifyRules(forward, variant, Repo.purifyRules())
            val cleaned = if (ruleCleaned != variant) absolutizePlaylist(forward, ruleCleaned)
                else removeMinorityUrl(forward.substring(0, forward.lastIndexOf('/') + 1), variant)
            if (cleaned != null) {
                val variantCount = lines.count { it.startsWith("#EXT-X-STREAM-INF") }
                if (variantCount <= 1) {
                    val served = serve(cleaned)
                    return if (served != null) served to false else url to false
                }
                // 多变体明确干净口径：交播放器自适应，可缓存此结论。
                return url to true
            }
            return url to true
        }
        val ruleCleaned = applyPurifyRules(url, master, Repo.purifyRules())
        val cleaned = if (ruleCleaned != master) absolutizePlaylist(url, ruleCleaned)
            else removeMinorityUrl(url.substring(0, url.lastIndexOf('/') + 1), master)
        if (cleaned != null) {
            val served = serve(cleaned)
            return if (served != null) served to false else url to false
        }
        return url to true
    }

    /** 变体地址解析（PlayFragment.playUrl：绝对 / 根相对 / 相对三档） */
    private fun resolveVariantUrl(base: String, rel: String): String {
        return when {
            rel.startsWith("http://") || rel.startsWith("https://") -> rel
            rel.startsWith("/") -> {
                val i = base.indexOf('/', 9) // 跳过 https:// / http://
                if (i < 0) "" else base.substring(0, i) + rel
            }
            else -> base.substring(0, base.lastIndexOf('/') + 1) + rel
        }
    }

    private fun fetchText(url: String, headers: Map<String, String>): String? {
        // v1.0.43 P1-34：改走 AppHttp 共享单例（连接池/AppDns/信任全部证书），
        // 不再自建 HttpURLConnection。3 秒超时、256KB 上限不变，超了按旧行为截断。
        return try {
            val reqHeaders = headers.toMutableMap()
            reqHeaders["Accept"] = "*/*"
            val r = AppHttp.get(url, reqHeaders, FETCH_TIMEOUT_MS, BODY_CAP)
            if (r.code !in 200..299) return null
            // v1.0.47 P1-2：超 256KB 的列表被截断后不能当完整列表净化——
            // 截断文本仍以 #EXTM3U 开头，净化会产出缺尾的残缺列表；直接
            // 返回 null，fail-open 播原地址。
            if (r.truncated) return null
            r.text()
        } catch (_: Exception) {
            null
        }
    }

    /** v1.0.101：TVBox {hosts,regex} 去广规则消费（纯函数）——
     * host 精确/子域/通配命中后，regex 匹配到的广告段文本删除；
     * 删完仍须是 #EXTM3U 且留有分片行，否则原样返回（fail-open）。
     * regex 非法跳过，不抛。 */
    internal fun applyPurifyRules(url: String, content: String, rules: List<BoxRule>): String {
        if (rules.isEmpty() || !content.startsWith("#EXTM3U")) return content
        val host = runCatching { java.net.URI(url).host?.lowercase() }.getOrNull() ?: return content
        var out = content
        for (rule in rules) {
            val rh = rule.host.lowercase()
            val hit = rh == "*" || rh.isEmpty() || host == rh || host.endsWith(".$rh")
            if (!hit) continue
            for (pattern in rule.rules) {
                if (pattern.isBlank()) continue
                out = runCatching { Regex(pattern).replace(out, "") }.getOrDefault(out)
            }
        }
        if (out == content) return content
        val hasSegment = out.lineSequence().any { it.isNotBlank() && !it.startsWith("#") }
        return if (out.trimStart().startsWith("#EXTM3U") && hasSegment) out else content
    }

    /** 相对分片/KEY 行绝对化（规则净化后经本机服务发出必须绝对）。 */
    internal fun absolutizePlaylist(baseUrl: String, content: String): String {
        val base = baseUrl.substring(0, baseUrl.lastIndexOf('/') + 1)
        return content.lineSequence().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> line
                t.startsWith("#") && t.contains("URI=\"") -> absolutizeKeyUri(line, base)
                t.startsWith("#") -> line
                t.startsWith("http://") || t.startsWith("https://") -> line
                t.startsWith("//") -> (if (baseUrl.startsWith("https://")) "https:" else "http:") + t
                t.startsWith("/") -> {
                    val i = base.indexOf('/', 9)
                    if (i >= 0) base.substring(0, i) + t else line
                }
                else -> base + t
            }
        }
    }

    /**
     * TVboxOSC PlayFragment.removeMinorityUrl 的逐行移植：
     * 分片地址去掉末尾 4 字符扩展名（.ts 之类）后按前缀计数；只有 2~5 个
     * 不同前缀时才动手（1 个说明干净，多于 5 个无法判定广告）；只保留
     * 出现次数最多的前缀，其余分片行与其前面的 # 行清空；每个 #EXT-X-KEY /
     * #EXT-X-MAP / #EXT-X-SESSION-KEY 的相对 URI 与保留的分片相对地址都
     * 补成绝对地址。返回 null 表示不用清理。
     */
    fun removeMinorityUrl(tsUrlPre: String, m3u8content: String): String? {
        if (!m3u8content.startsWith("#EXTM3U")) return null
        val linesplit = if (m3u8content.contains("\r\n")) "\r\n" else "\n"
        val lines = m3u8content.split(linesplit).toMutableList()
        val preUrlMap = LinkedHashMap<String, Int>()
        for (line in lines) {
            if (line.isEmpty() || line[0] == '#') continue
            val ilast = line.lastIndexOf('.')
            if (ilast <= 4) continue
            val preUrl = line.substring(0, ilast - 4)
            preUrlMap[preUrl] = (preUrlMap[preUrl] ?: 0) + 1
        }
        if (preUrlMap.size <= 1) return null
        if (preUrlMap.size > 5) return null // 分片前缀太多，无法判定广告
        var maxTimes = 0
        var maxTimesPreUrl = ""
        for ((preUrl, cnt) in preUrlMap) {
            if (cnt > maxTimes) {
                maxTimes = cnt
                maxTimesPreUrl = preUrl
            }
        }
        if (maxTimes == 0) return null
        for (i in lines.indices) {
            // v1052 part2 P2-05：每一个 #EXT-X-KEY / #EXT-X-MAP / #EXT-X-SESSION-KEY
            // 行的相对 URI 都绝对化——以前只处理第一个 KEY（dealedExtXKey 标志位），
            // 第 2 个及以后的 KEY、全部 MAP 行原样保留，经本机服务发出后按本机
            // base 解析会 404（KEY 轮换的加密流、带 fMP4 初始化段的流播不了）。
            if (lines[i].startsWith("#EXT-X-KEY") || lines[i].startsWith("#EXT-X-MAP") ||
                lines[i].startsWith("#EXT-X-SESSION-KEY")
            ) {
                lines[i] = absolutizeKeyUri(lines[i], tsUrlPre)
            }
            if (lines[i].isEmpty() || lines[i][0] == '#') continue
            if (lines[i].startsWith(maxTimesPreUrl)) {
                if (!lines[i].startsWith("http://") && !lines[i].startsWith("https://")) {
                    if (lines[i][0] == '/') {
                        // v1.0.47 P2-3：同上，indexOf('/', 9) 补 -1 守卫——
                        // 绝对化不了就留原行（保留的分片不丢），不抛异常。
                        val ifirst = tsUrlPre.indexOf('/', 9)
                        if (ifirst >= 0) lines[i] = tsUrlPre.substring(0, ifirst) + lines[i]
                    } else {
                        lines[i] = tsUrlPre + lines[i]
                    }
                }
            } else {
                if (i > 0 && lines[i - 1].isNotEmpty() && lines[i - 1][0] == '#') {
                    lines[i - 1] = ""
                }
                lines[i] = ""
            }
        }
        return lines.joinToString(linesplit)
    }

    /** #EXT-X-KEY / #EXT-X-MAP / #EXT-X-SESSION-KEY 行里的相对 URI 补成绝对地址（与 LocalProxy 同款处理）。 */
    private fun absolutizeKeyUri(line: String, tsUrlPre: String): String {
        val keyStart = line.indexOf("URI=\"")
        val keyEnd = if (keyStart < 0) -1 else line.indexOf('"', keyStart + 5)
        val keyUrl = if (keyEnd < 0) null else line.substring(keyStart + 5, keyEnd)
        if (keyUrl.isNullOrEmpty() || keyUrl.startsWith("http://") || keyUrl.startsWith("https://")) return line
        val newKeyUrl = if (keyUrl[0] == '/') {
            // v1.0.47 P2-3：indexOf('/', 9) 无 -1 守卫——短 host
            //（如 http://a/x.m3u8）会抛 StringIndexOutOfBounds，
            // 违背 fail-open；守卫住，绝对化不了就留原地址。
            val ifirst = tsUrlPre.indexOf('/', 9) // 跳过 https:// / http://
            if (ifirst < 0) keyUrl else tsUrlPre.substring(0, ifirst) + keyUrl
        } else {
            tsUrlPre + keyUrl
        }
        return line.replace("URI=\"$keyUrl\"", "URI=\"$newKeyUrl\"")
    }

    /**
     * 本机净化服务（TVboxOSC RemoteServer 的最小等价实现）：按 token
     * 多槽位服务 /m3u8/<token>，每路净化各占一个槽、互不覆盖。
     * 播放器取一次列表后就直接找 CDN 要分片，服务本身不参与分片传输。
     * v1.0.43 P0-14：单槽位改多槽位（见 slots 注释）；internal——
     * Audit43NetTest 直接验并发净化不串内容。
     */
    internal fun serve(cleaned: String): String? {
        synchronized(lock) {
            try {
                val token = java.util.UUID.randomUUID().toString().replace("-", "").take(16)
                if (server == null || server?.isClosed == true) {
                    val s = ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"))
                    port = s.localPort
                    server = s
                    Thread({
                        while (!s.isClosed) {
                            try {
                                val client = s.accept()
                                // v1052 part2 P2-06：连接进有界线程池，不再每连接一个裸线程；
                                // 读超时 10 秒，半开连接不永久占住工作线程。
                                servePool.execute {
                                    try {
                                        client.soTimeout = 10_000
                                        client.use { c ->
                                            val requestLine = try {
                                                c.getInputStream().bufferedReader(Charsets.US_ASCII).readLine()
                                            } catch (_: Exception) {
                                                null
                                            } ?: return@execute
                                            val path = requestLine.split(" ").getOrNull(1) ?: return@execute
                                            val reqToken = path.removePrefix("/m3u8/")
                                                .substringBefore('?').substringBefore('/')
                                            val body = slots[reqToken]?.body ?: run {
                                                // 未知 token（已停掉或从未注册）：404，
                                                // 绝不返回别的槽位的内容。
                                                val notFound = "HTTP/1.1 404 Not Found\r\n" +
                                                    "Content-Length: 0\r\n" +
                                                    "Connection: close\r\n\r\n"
                                                val out = c.getOutputStream()
                                                out.write(notFound.toByteArray(Charsets.US_ASCII))
                                                out.flush()
                                                return@execute
                                            }
                                            val head = "HTTP/1.1 200 OK\r\n" +
                                                "Content-Type: application/vnd.apple.mpegurl\r\n" +
                                                "Content-Length: ${body.size}\r\n" +
                                                "Connection: close\r\n\r\n"
                                            val out = c.getOutputStream()
                                            out.write(head.toByteArray(Charsets.US_ASCII))
                                            out.write(body)
                                            out.flush()
                                        }
                                    } catch (_: Exception) {
                                    }
                                }
                            } catch (_: Exception) {
                                break
                            }
                        }
                    }, "m3u8-purify-server").apply { isDaemon = true }.start()
                }
                // 服务起好后再注册槽位：起服务失败时不留孤儿槽位。
                slots[token] = Slot(cleaned.toByteArray(Charsets.UTF_8))
                return "http://127.0.0.1:$port/m3u8/$token"
            } catch (_: Exception) {
                return null
            }
        }
    }

    /**
     * 只停掉一个槽位（本路净化结束时调）：清掉自己的内容，别路的播放器
     * 不受影响；槽位空了才关服务（端口可复用，下次 serve 再起）。
     * v1.0.43 P0-14。
     */
    fun stop(token: String) {
        synchronized(lock) {
            val slot = slots[token]
            if (slot != null && --slot.refs > 0) return
            slots.remove(token)
            if (slots.isEmpty()) {
                try { server?.close() } catch (_: Exception) {}
                server = null
                port = 0
            }
        }
    }

    /** 同一 token 再被一路持有时引用 +1（交接复用同一净化地址）。 */
    internal fun retain(token: String) {
        synchronized(lock) { slots[token]?.let { it.refs++ } }
    }

    /** 退出播放页时停掉本机服务（播放器已取完列表，分片走 CDN，不受影响） */
    fun stop() {
        synchronized(lock) {
            slots.clear()
            try { server?.close() } catch (_: Exception) {}
            server = null
            port = 0
        }
    }
}
