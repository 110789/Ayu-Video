package com.ayu.video

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import android.os.SystemClock

/**
 * v1.0.25 直播可播性探针（用户报“直播根本看不了”后的诊断与过滤）：
 *
 * 诊断结论（2026-12-08 沙箱探针，iptv4.txt 当时 340 个频道）：
 * - “电影刘德华”是 FLV（live.metshop.top → huya flv），系统
 *   MediaPlayer 没有 FLV 解封装器 → MEDIA_ERROR_UNKNOWN；
 * - 另有 P0 误判：.m3u8 频道地址被 isPlaylistUrl 当播放列表拉，
 *   HLS 文本进 LivePlaylist.parse 出 0 个频道静默丢弃——226 个
 *   可播的 .m3u8 频道在直播页根本不出现（修在 Store.fetchLivePlaylist，
 *   用 LivePlaylist.isChannelList 按文本内容分流）。
 *
 * v1.0.26：FLV 不再判 UNPLAYABLE——加直播专用内核后
 * FLV 能播了。探针结论分四档：
 * PLAYABLE 能播（系统播放器）、FLV 能播（走 Exo 直播内核）、
 * UNPLAYABLE 明确不能播（网页 / 4xx-5xx）、UNKNOWN 探不出
 * （超时/DNS/SSL/空响应/无法识别）——UNKNOWN 一律保留不删，
 * 宁可多留一个播不了的，也不误删一个能播的。
 * v1.0.31：直播专用内核由 IjkPlayer 换成 ExoPlayer（见 ExoEngine.kt）。
 */
enum class ProbeVerdict { PLAYABLE, UNPLAYABLE, UNKNOWN, FLV }

data class ProbeResult(val verdict: ProbeVerdict, val reason: String)

/** 按前几个字节判格式（纯函数，可单测）： */
fun classifyPlayableBytes(bytes: ByteArray, contentType: String?): ProbeResult {
    if (bytes.isEmpty()) return ProbeResult(ProbeVerdict.UNKNOWN, "空响应")
    fun startsWith(s: String): Boolean {
        val b = s.toByteArray(Charsets.US_ASCII)
        if (bytes.size < b.size) return false
        return b.indices.all { bytes[it] == b[it] }
    }
    if (startsWith("#EXTM3U")) {
        // #EXTM3U 开头也可能是频道列表（不是流）——是列表就判 UNKNOWN
        // （保留不删），别把列表当流判成能播。
        val head = String(bytes, Charsets.UTF_8)
        if (LivePlaylist.isChannelList(head)) return ProbeResult(ProbeVerdict.UNKNOWN, "可能是频道列表，不是流")
        return ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流")
    }
    // mp4：ftyp 在偏移 4 处
    if (bytes.size >= 8 && String(bytes, 4, 4, Charsets.US_ASCII) == "ftyp") {
        return ProbeResult(ProbeVerdict.PLAYABLE, "mp4")
    }
    // MPEG-TS：同步字节 0x47。v1.0.47 P2-3：只凭首字节判会把 G 开头的
    // 纯文本（如 GET 回显、G 开头的报错文本）误判成 TS 流——188 字节
    // 包长下两个位置都同步才算 TS，否则落到后面的文本分支判 UNKNOWN。
    if (bytes.size >= 189 && bytes[0] == 0x47.toByte() && bytes[188] == 0x47.toByte()) {
        return ProbeResult(ProbeVerdict.PLAYABLE, "ts 流")
    }
    if (startsWith("FLV")) return ProbeResult(ProbeVerdict.FLV, "FLV 格式，走 Exo 直播内核")
    val trimmed = String(bytes, Charsets.UTF_8).trimStart()
    // v1.0.29 P0-3：DASH 清单（MPD）也是 XML（以 < 开头），不能当网页判
    // 死刑——本 App 暂不支持 DASH 播放，但不断言它死了，判 UNKNOWN 保留。
    if (trimmed.startsWith("<MPD") ||
        (trimmed.startsWith("<?xml") && trimmed.contains("<MPD")) ||
        contentType?.contains("dash+xml", ignoreCase = true) == true
    ) {
        return ProbeResult(ProbeVerdict.UNKNOWN, "DASH 清单，暂不支持但保留")
    }
    if (trimmed.startsWith("<") || contentType?.contains("text/html", ignoreCase = true) == true) {
        return ProbeResult(ProbeVerdict.UNPLAYABLE, "返回了网页，不是视频流")
    }
    return ProbeResult(ProbeVerdict.UNKNOWN, "无法识别的格式")
}

/**
 * v1.0.28：上游错误短片地址（纯函数，可单测）——跟随重定向后的最终
 * 地址文件名以 error_ 开头且是媒体后缀（error_account_pirated.mp4 /
 * error_unauthorized.mp4）时，不是直播流，是上游拒掉后给的错误视频
 * （如 264788.xyz 全批 26 个共用一个失效 livekey，302 后全是
 * static.tv.darwinchow.com/status/error_account_pirated.mp4）。
 * 内容本身是合法 mp4，不加这一条探针会误判 PLAYABLE，播放器就放一段
 * “账号异常”短片。正常直播流的文件名不会以 error_ 开头。
 */
fun isUpstreamErrorClipUrl(url: String): Boolean {
    val name = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    if (!name.startsWith("error_", ignoreCase = true)) return false
    val lower = name.lowercase()
    return lower.endsWith(".mp4") || lower.endsWith(".m3u8") || lower.endsWith(".flv") || lower.endsWith(".ts")
}

/**
 * v1.0.29 P0-3：探针失败映射（纯函数，可单测）——只有明确不是流的
 * 才判 UNPLAYABLE（网页 / 4xx / 上游错误短片）。网络异常（连接被拒
 * 绝、域名无法解析、超时、SSL）分不清是源死了还是本机断网/弱网，
 * 一律判 UNKNOWN 保留——断网打开直播页不能把全表频道永久删掉。
 * HTTP 5xx 是服务端临时故障，也判 UNKNOWN；HTTP 200 但 0 字节同理
 * （可能是服务端一时没吐数据）。
 */
/** v1.0.116：探针 HTTP 码分类（纯函数）。 */
fun probeHttpVerdict(code: Int): ProbeResult = when {
    code in 500..599 -> ProbeResult(ProbeVerdict.UNKNOWN, "HTTP $code（服务端临时故障，保留）")
    code == 401 || code == 403 || code == 429 ->
        ProbeResult(ProbeVerdict.UNKNOWN, "HTTP $code（鉴权/防盗链/限流，保留）")
    else -> ProbeResult(ProbeVerdict.UNPLAYABLE, "HTTP $code")
}

fun probeFailureVerdict(e: Exception): ProbeResult = when (e) {
    is java.net.ConnectException -> ProbeResult(ProbeVerdict.UNKNOWN, "连接被拒绝（网络异常，保留）")
    is java.net.UnknownHostException -> ProbeResult(ProbeVerdict.UNKNOWN, "域名无法解析（网络异常，保留）")
    else -> {
        val msg = (e.message ?: e.javaClass.simpleName).take(60)
        ProbeResult(ProbeVerdict.UNKNOWN, "${e.javaClass.simpleName}：$msg")
    }
}

/**
 * v1.0.43 P2-22：探针专用的 no-follow client 单例。
 * AppHttp.getNoFollow 每次调用都 newBuilder() 一个新 client（连接池/
 * DNS 虽共享，但 client 对象与拦截器链每次重建）；探针一跳调一次，
 * 5 跳就是 5 个。AppHttp.kt 不在本次分工内，这里从 AppHttp.client
 * 派生一个关闭跟随的单例复用（仍共享同一套连接池/DNS/信任配置），
 * 读循环与 AppHttp.getNoFollow 同款（限长 body + Location）。
 */
private val liveProbeNoFollowClient: OkHttpClient by lazy {
    AppHttp.client.newBuilder().followRedirects(false).followSslRedirects(false).build()
}

internal fun liveProbeGetNoFollow(
    url: String,
    headers: Map<String, String>,
    timeoutMs: Int,
    limitBytes: Int,
    range: String?,
): AppHttp.Result {
    val builder = Request.Builder().url(url)
    for ((k, v) in headers) {
        if (v.isNotEmpty()) builder.header(k, v)
    }
    if (range != null) builder.header("Range", range)
    val call = liveProbeNoFollowClient.newCall(builder.build())
    call.timeout().timeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
    call.execute().use { resp ->
        val out = ByteArrayOutputStream()
        resp.body?.byteStream()?.use { input ->
            val buf = ByteArray(8192)
            var total = 0
            while (total < limitBytes) {
                val n = input.read(buf, 0, minOf(buf.size, limitBytes - total))
                if (n < 0) break
                total += n
                out.write(buf, 0, n)
            }
        }
        return AppHttp.Result(
            resp.code,
            resp.request.url.toString(),
            resp.header("Content-Type"),
            out.toByteArray(),
            resp.header("Location"),
        )
    }
}

/**
 * 对一个频道地址做快速可播性检查：Range 只读前 2048 字节，连接/读取
 * 各 5 秒；手动跟随重定向最多 5 跳（与 MacCms.fetchConfigBytes 同款）；
 * 403 时用 TVBox UA 重试一次；证书信任全部（v1.0.32，对齐 FongMi，
 * 见 MacCms.applyTrustAll；旧的 TLS 域名不符改 http 重试已删）。
 * 4xx 判 UNPLAYABLE；5xx/超时/DNS/SSL/空响应判 UNKNOWN（保留不删）。
 *
 * v1.0.27：整次探针总时限 totalTimeoutMs（默认 15 秒）——connectTimeout /
 * readTimeout 都是“每次调用”的超时：滴答式回包（每 4 秒 1 字节）能把
 * 读循环拖到小时级；withTimeout 拦不住阻塞的 socket read（不是挂起
 * 点），只能在循环里自己看墙钟。超时按 UNKNOWN（保留不删），不判死刑。
 * 取消（CancellationException）必须原样抛出，不能被下面的 catch 吃掉
 * 变成 UNKNOWN——否则取消后台验活时当前批会继续等下去。
 */
suspend fun probePlayable(urlStr: String, totalTimeoutMs: Long = 15_000, headers: Map<String, String> = emptyMap()): ProbeResult = withContext(Dispatchers.IO) {
    // v1052 part3 P2-13：总时限按单调时钟算（改系统时间不再拉长/缩短探针）。
    val startMs = LiveProbeCache.monoNowMs()
    var url = urlStr
    // v1.0.29 P1：频道自带的 UA 优先（防盗链的源不带头会 403 误判死链）。
    var ua = headers["User-Agent"]?.takeIf { it.isNotEmpty() } ?: MacCms.UA
    var redirects = 0
    var tvboxRetried = false
    // v1.0.89：重定向逐跳携带的头——以前每跳用原始频道头重建，频道头
    // 里的 Cookie/Authorization 跨 host 跳转会原样带过去（现存泄漏）；
    // 现在经 AppHttp.buildRedirectHeaders 同站保留、跨站剥离，userinfo
    // 的 Basic 头也靠它同站保留（首跳由 withUserInfoAuth 种子）。
    var hopHeaders: Map<String, String>? = null
    while (true) {
        if (LiveProbeCache.monoNowMs() - startMs > totalTimeoutMs) {
            return@withContext ProbeResult(ProbeVerdict.UNKNOWN, "探针超时（${totalTimeoutMs / 1000} 秒无结果）")
        }
        try {
            // v1.0.38：改走 AppHttp 共享单例（手动 5 跳、403 换 UA、Range
            // 只读 2048 字节、5 秒单次超时、整次 15 秒墙钟，行为不变）。
            val reqHeaders = mutableMapOf("User-Agent" to ua, "Accept" to "*/*")
            (hopHeaders ?: headers).forEach { (k, v) ->
                if (!k.equals("User-Agent", ignoreCase = true) && v.isNotEmpty()) {
                    reqHeaders[k] = v
                }
            }
            val sendHeaders = AppHttp.withUserInfoAuth(reqHeaders, url)
            // v1.0.43 P2-22：用本文件复用的 no-follow 单例（见
            // liveProbeGetNoFollow），不再每跳调 AppHttp.getNoFollow
            // 新建一个 client。
            val r = liveProbeGetNoFollow(url, sendHeaders, 5_000, 2048, range = "bytes=0-2047")
            val code = r.code
            if (code in 300..399) {
                val loc = r.location
                    ?: return@withContext ProbeResult(ProbeVerdict.UNKNOWN, "HTTP $code（重定向无地址）")
                if (++redirects > 5) return@withContext ProbeResult(ProbeVerdict.UNKNOWN, "重定向超过 5 次")
                val next = java.net.URL(java.net.URL(url), loc).toString()
                // v1.0.47 P1-1：手动跟随前复检目标地址（与 MacCms
                // fetchImportBytes 同款）——公网频道地址 302 到内网/本机
                // 时不替它请求，判 UNKNOWN 保留频道。
                if (!PageParser.redirectTargetAllowed(urlStr, next)) {
                    return@withContext ProbeResult(ProbeVerdict.UNKNOWN, "重定向地址无效或指向内网/本机")
                }
                hopHeaders = AppHttp.buildRedirectHeaders(url, next, sendHeaders)
                url = next
                continue
            }
            if (code == 403 && !tvboxRetried) {
                tvboxRetried = true
                ua = MacCms.TVBOX_UA
                continue
            }
            // v1.0.116：401/403/429 不判死——鉴权/防盗链/限流时
            // 播放器带头或稍后重试可能能播，判 UNKNOWN 保留；
            // 404/410 等其余 4xx 仍判死，5xx 保留。
            if (code !in 200..299) {
                return@withContext probeHttpVerdict(code)
            }
            // v1.0.28：上游错误短片（见 isUpstreamErrorClipUrl）——内容是
            // 合法 mp4，探针会误判 PLAYABLE；直接判 UNPLAYABLE，过滤隐藏。
            if (isUpstreamErrorClipUrl(url)) {
                return@withContext ProbeResult(ProbeVerdict.UNPLAYABLE, "上游返回错误视频，不是直播流")
            }
            val contentType = r.contentType
            val total = r.bytes.size
            // v1.0.29 P0-3：HTTP 200 但 0 字节可能是服务端一时没吐数据，
            // 不判死刑，UNKNOWN 保留（旧版判 UNPLAYABLE，断网时误删频道）。
            if (total == 0) return@withContext ProbeResult(ProbeVerdict.UNKNOWN, "空响应（保留）")
            // v1.0.43 P2-22：r.bytes 已经是刚读出来的新数组，copyOf 是多余拷贝。
            return@withContext classifyPlayableBytes(r.bytes, contentType)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext probeFailureVerdict(e)
        }
    }
    // 循环内所有路径都 return 或 continue，到不了这里；写给编译器看
    // （while(true) 本身的类型是 Unit，不写这行 lambda 的返回类型对不上）。
    throw IllegalStateException("probe loop exited unexpectedly")
}

/**
 * 探针结果缓存（UNPLAYABLE/PLAYABLE/FLV 24 小时 TTL，UNKNOWN 只 10 分钟，
 * 见 P1-37）：内存 + 落盘 filesDir/live/probe_cache_v2.json，
 * 打开直播页不每次全量重探，只探没缓存的地址。UNPLAYABLE 也缓存——
 * 网页/死链不会过 24 小时就变成能播的；UNKNOWN 只短缓存（保留不删，
 * 缓存它只是省一次重探，10 分钟后就重探，不把临时故障冻住一天）。
 * 文件损坏直接丢弃重建，不报错。
 *
 * v1.0.26：缓存文件名从 probe_cache.json 换成 probe_cache_v2.json——
 * 旧缓存里 FLV 记的是 UNPLAYABLE（v1.0.25 的结论），沿用会继续藏
 * FLV 频道；当时是整文件作废删除，下次打开全量重探。
 *
 * v1.0.27：旧缓存不再整删——init 时先读旧文件迁移：旧结论里 FLV 的
 * （UNPLAYABLE 且原因里带 FLV）改判 FLV，其余结论原样沿用；真正过期
 * 的（超过 24 小时 TTL）才丢弃。迁移完删旧文件、合并写进 v2 文件，
 * 避免每次升版全量重探（340 个频道在慢网上要好几分钟）。
 */
object LiveProbeCache {
    // v1052 part3 P2-13：TTL 按单调时钟算——atMs 仍存壁钟（落盘格式不
    // 变，老文件照读），atMonoMs 存 elapsedRealtime；从盘读回时按壁钟
    // 年龄折算成单调时刻（未来时间戳按全新算）。JVM 单测里 SystemClock
    // 是 stub，兜底回壁钟（与 PlaybackSpeedMeter 同款）。
    internal fun monoNowMs(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: Exception) {
        System.currentTimeMillis()
    }

    private data class Entry(val verdict: ProbeVerdict, val reason: String, val atMs: Long, val atMonoMs: Long)

    /** 从盘读回的一条：壁钟年龄折算成单调时刻。 */
    private fun entryForLoaded(verdict: ProbeVerdict, reason: String, atMs: Long): Entry {
        val ageMs = (System.currentTimeMillis() - atMs).coerceAtLeast(0L)
        return Entry(verdict, reason, atMs, monoNowMs() - ageMs)
    }

    private fun isExpired(e: Entry): Boolean =
        monoNowMs() - e.atMonoMs > ttlForVerdict(e.verdict)

    private const val TTL_MS = 24 * 3600 * 1000L
    // v1.0.43 P1-37：UNKNOWN（超时/DNS/SSL/空响应/5xx）只缓存短 TTL——
    // 以前与 UNPLAYABLE 一样缓存 24 小时，断网那一刻探过的频道联网后
    // 24 小时内仍不重探；临时 5xx 的频道同样被冻住一天。
    // UNPLAYABLE（明确死链）保持 24 小时；PLAYABLE/FLV 同样 24 小时。
    private const val UNKNOWN_TTL_MS = 10 * 60 * 1000L

    /** 按结论取 TTL（可单测）：UNKNOWN 10 分钟，其余 24 小时。 */
    internal fun ttlForVerdict(verdict: ProbeVerdict): Long =
        if (verdict == ProbeVerdict.UNKNOWN) UNKNOWN_TTL_MS else TTL_MS

    private val mem = mutableMapOf<String, Entry>()
    private var file: File? = null

    @Synchronized
    fun init(dir: File) {
        file = File(dir, "probe_cache_v2.json")
        mem.clear()
        // 先读 v2 文件（新结论优先）。
        readInto(file)
        // v1.0.27：再读旧文件迁移（v2 里没有的地址才补）：FLV 改判 FLV，
        // 其余结论沿用，过期丢弃；迁移完删旧文件（只删这一次）。
        val old = File(dir, "probe_cache.json")
        if (old.exists()) {
            val migrated = readEntries(old)
            for ((url, e) in migrated) {
                if (mem.containsKey(url)) continue
                // v1.0.43 P1-37：先迁移结论再按迁移后的结论取 TTL（旧版
                // 断网时写的 UNPLAYABLE 会被改判 UNKNOWN，只留 10 分钟）。
                val migratedVerdict = migrateVerdict(e.verdict, e.reason)
                // v1052 part3 P2-13/P2-05：过期按单调时钟判（见 isExpired）。
                if (isExpired(e.copy(verdict = migratedVerdict))) continue
                mem[url] = Entry(migratedVerdict, e.reason, e.atMs, e.atMonoMs)
            }
            try { old.delete() } catch (_: Exception) {}
            save()
        }
    }

    /** v1.0.27：旧缓存结论迁移（纯函数，可单测）——v1.0.25 把 FLV 记成
     * UNPLAYABLE（原因里带 FLV），改判 FLV；其余结论原样沿用。
     * v1.0.29 P0-3：旧版把网络异常（断网/DNS/5xx/空响应）也记成
     * UNPLAYABLE，加载时一律改判 UNKNOWN 保留，否则断网那次的死刑
     * 结论还要再误删频道 24 小时。 */
    internal fun migrateVerdict(verdict: ProbeVerdict, reason: String): ProbeVerdict {
        if (verdict == ProbeVerdict.UNPLAYABLE && reason.contains("FLV", ignoreCase = true)) {
            return ProbeVerdict.FLV
        }
        if (verdict == ProbeVerdict.UNPLAYABLE && isNetworkFailureReason(reason)) {
            return ProbeVerdict.UNKNOWN
        }
        return verdict
    }

    /** 原因串是不是网络异常（而非明确死链）——纯函数，可单测。 */
    internal fun isNetworkFailureReason(reason: String): Boolean {
        if (reason.contains("域名无法解析") || reason.contains("连接被拒绝") ||
            reason.contains("空响应") || reason.contains("探针超时") ||
            reason.contains("UnknownHost") || reason.contains("ConnectException") ||
            reason.contains("SocketTimeout") || reason.contains("SocketException") ||
            reason.contains("SSL")
        ) return true
        // "HTTP 5xx" 形式的服务端临时故障
        if (Regex("HTTP 5\\d\\d").containsMatchIn(reason)) return true
        return false
    }

    /** 读一个缓存文件里的全部条目（损坏返回空，不抛异常）。 */
    private fun readEntries(f: File?): Map<String, Entry> {
        val out = LinkedHashMap<String, Entry>()
        try {
            val file = f ?: return out
            if (!file.exists()) return out
            val root = JSONObject(file.readText())
            for (key in root.keys()) {
                val o = root.optJSONObject(key) ?: continue
                val v = runCatching { ProbeVerdict.valueOf(o.optString("v")) }.getOrNull() ?: continue
                out[key] = entryForLoaded(v, o.optString("r"), o.optLong("t"))
            }
        } catch (_: Exception) {
            out.clear()
        }
        return out
    }

    private fun readInto(f: File?) {
        // v1.0.29 P0-3：v2 文件里也可能躺着旧版断网时写的 UNPLAYABLE
        // 死刑结论，加载时同样迁移（改判 UNKNOWN 保留），不直接沿用。
        // v1052 part3 P2-05：已过期条目加载时直接丢掉，不再永久留在
        // 内存与文件里（与迁移分支同款过滤）。
        for ((url, e) in readEntries(f)) {
            val migrated = Entry(migrateVerdict(e.verdict, e.reason), e.reason, e.atMs, e.atMonoMs)
            if (isExpired(migrated)) continue
            mem[url] = migrated
        }
    }

    @Synchronized
    fun get(url: String): ProbeResult? {
        val e = mem[url] ?: return null
        // v1.0.43 P1-37：TTL 按结论取（UNKNOWN 10 分钟，其余 24 小时）。
        // v1052 part3 P2-13：按单调时钟判过期。
        if (isExpired(e)) {
            mem.remove(url)
            return null
        }
        return ProbeResult(e.verdict, e.reason)
    }

    @Synchronized
    fun put(url: String, result: ProbeResult) {
        mem[url] = Entry(result.verdict, result.reason, System.currentTimeMillis(), monoNowMs())
    }

    @Synchronized
    fun save() {
        try {
            val f = file ?: return
            f.parentFile?.mkdirs()
            // v1052 part3 P2-05：落盘前清掉已过期条目，文件不再只增不减。
            mem.entries.removeIf { isExpired(it.value) }
            val root = JSONObject()
            for ((url, e) in mem) {
                root.put(url, JSONObject().put("v", e.verdict.name).put("r", e.reason).put("t", e.atMs))
            }
            // v1052 part3 P2-16：原子写盘——先写临时文件再 renameTo，
            // 与 EpgCache.diskWrite 同款；写一半崩溃不再整份缓存作废。
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(f)) {
                try { tmp.delete() } catch (_: Exception) {}
            }
        } catch (_: Exception) {
        }
    }

    @Synchronized
    fun clear() {
        mem.clear()
        try { file?.delete() } catch (_: Exception) {}
    }
}
