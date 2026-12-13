package com.ayu.video

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import java.util.Collections
import kotlin.math.abs

/**
 * MacCMS（苹果 CMS）采集接口客户端，按 TVboxOSC 的解析链路对齐
 * （https://github.com/kukuqi666/TVboxOSC，主分支 main，提交 793e60e）：
 *
 * - 采集调用 SiteApi.call：type<=2 的源先去掉接口地址里同名 query 参数再拼
 *   参数；ext 超 1000 字符改 POST（本站无 ext，不触发）；只带站级 header，
 *   本 App 的源没有站级 header，所以只发浏览器 UA，不发 Referer。
 *   超时 12 秒、失败不重试是本 App 保留的快失败策略（TVboxOSC
 *   TIMEOUT_VOD 是 30 秒、不重试），见 get()。
 *   v1.0.43 P1-28：以前注释称“失败重试 1 次”，实际 maxAttempts 默认 1
 *   且 repeat 里的 Thread.sleep 只在 attempt>0 时执行、永远走不到，
 *   是死代码——已删掉 maxAttempts 参数与 Thread.sleep，注释与实现一致。
 * - 首页 SiteApi.homeContent：type<=2 的源直接裸调接口（不带 ac），一次返回
 *   class 分类 + list 列表；分类 SiteApi.categoryContent：ac/t/pg，
 *   type==1 时 ac=detail（type==0 才是 videolist）；详情
 *   SiteApi.detailContent：ac + ids；搜索 SiteApi.searchContent：
 *   wd/quick/extend + ac + pg。见 home()/browse()/detail()/search()。
 * - 响应解析 Result.fromType：去 BOM；以 { 开头走 JSON，要求含 list 或
 *   class 数组，否则抛“采集接口数据格式错误”；以 <?xml/<rss 开头走 XML
 *   （parseXmlResp：<rss><list><video> 映射为 VodResp，<class><ty> 为分类）；
 *   code 字段不校验（有 list 就算数）。XML 分支 v1.0.64 实现——白嫖/大地
 *   两个 xml 源实测返回有效 <rss>，以前按“不是 JSON”报错是我们的缺口。
 * - 海报补全 SiteApi.fetchPic：列表里缺海报的项，用 ids 批量再调一次详情补。
 * - 线路/选集 Vod.setFlags + Flag.setEpisodes：vod_play_from 与 vod_play_url
 *   按 $$$ 对齐（空 flag 跳过）；线路内按 # 分集，集内“名称$地址”或裸地址，
 *   空名按序号 %02d 补（01、02…），$ 后地址为空跳过，（集名，地址）去重；
 *   线路保持源站顺序，不按 m3u8 优先排序。见 lines()/lineEpisodes()。
 * - 播放 SiteApi.playerContent（type<=2）：不另发请求，parse =
 *   Sniffer.isVideoFormat(集地址) && 站级 playUrl 为空 ? 0 : 1；本站级
 *   playUrl 恒为空，所以直链（m3u8/mp4 等视频后缀）parse=0 直接播，
 *   非直链（/play/、/share/、页面地址）parse=1 走 ParseJob。见
 *   resolvePlayUrlDetailed() + isVideoFormat()。
 * - 解析接口：v1.0.88 恢复 v1.0.83 成功路径——全部适用接口 +
 *   通用嗅探并行竞速（每接口 8 秒、总超时 max(20 秒, 源超时+1 秒)），
 *   全败静态嗅探兜底；json: 前缀定 type 1 内联接口，parse: 前缀
 *   定名接口（见 selectParsesForPlayUrl），指令选定后仍有通用
 *   嗅探与静态兜底；
 *   type 1 请求是
 *   接口地址 + URL 编码的待解析地址，响应按 JsonParseResult.read 取
 *   url（data.url 优先、否则 root.url——v1.0.77 按 TVBoxOS jsonParse
 *   改，以前是 root 优先；// 按接口协议补全，不只补 http:），header
 *   从 data/root 的 header 与 headers 两层对象与 ua/referer/cookie/origin
 *   顶级字段合并（data 优先于 root，v1.0.77 按 TVBoxOS 改，以前只读
 *   header 且 root 优先；video:// 去前缀）；
 *   type 0 是 WebView 嗅探（WebViewSniffer）；type 2/3 的
 *   Parallel/Sequence/Demo/Web 聚合形态按配置接口展开，真地址形态
 *   走 jsonExtend/jsonMix 串联。v1.0.87 单 ParseJob 真机造成
 *   大多数源不能解析，v1.0.88 已回滚到 v1.0.83 竞速/兜底/验活，
 *   只保留取消败者、手动打断与总时限防卡死（见 NOTES §82）。
 * - 播放器失败重试 PlayFragment.autoRetry：先试嗅探到的其余视频地址，
 *   再换播放器一次（TVBoxOS 是 IJK↔Exo；本 App 自动档只在系统→Exo，
 *   见 attemptSwitch），再换线路（需 AUTO_SWITCH_LINE 开，默认开），
 *   60 秒窗口重置重试计数；已开播（位置前进过）时错误/超时不重试、
 *   不换线（errorWithRetry 语义，v1.0.77 对齐）。本 App 的 attemptSwitch
 *   在此基础上多做了自动换源（跨源同名片，TVBoxOS 没有这一步）。
 * - m3u8 净化 PlayFragment.playUrl + removeMinorityUrl：见 M3u8Purify.kt。
 *
 * 与 TVboxOSC 有意不同的地方（均有实测依据，见报告）：
 * - 线路默认选第一条（源站顺序）不变；播放失败时本 App 自动换线路/换源
 *   （TVBoxOS 也换线路——autoRetry 走 tryNextLine；以前 KDoc 写“只重播
 *   一次就报错”是错的，v1.0.77 按原码 PlayFragment.autoRetry 订正）。
 * - 直链播前 Range 验活（verifyDirectLink，v1.0.83 基线）；
 *   probeMaster 只留给播放失败后的分片诊断。
 * - 响应限 16 MiB、列表 180 秒 / 详情 6 小时内存缓存是本 App 保留的
 *   （列表 TTL 见 LIST_TTL_MS，v1.0.33 由 45 分钟改为 180 秒）。
 */
object MacCms {
    const val PATH = "/api.php/provide/vod/"
    const val UA =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"
    private const val BODY_LIMIT = 16 * 1024 * 1024
    /**
     * v1.0.33：列表 TTL 45 分钟 → 180 秒（报告 §3 第 7 件：短 TTL 列表缓存
     * 是 FongMi 缺的、性价比最高的补强；报告建议 60–300 秒）。
     * 取 180 秒的理由：列表更新频繁（新片上架、更新集数），45 分钟会把
     * “已更新”藏半小时；180 秒覆盖切分类、从详情返回、会话内重搜这
     * 三个高频回访（都在 3 分钟内），又不至于让列表半天不刷新。
     * browse/home/cats 共用；搜索另用 SEARCH_TTL_MS（同值，语义分开，
     * 搜索会话缓存见 Store.spiderSearch）。
     * v1052 part7 P2-10：180 秒放宽到 15 分钟——详情页停留 3 分钟以上回
     * 首页、同一词 3 分钟后重搜都要重拉，弱网下回首页转圈；列表更新没
     * 那么快，15 分钟仍在详情 TTL（6 小时）一个量级以下，冷启动缓存与
     * 手动刷新不受影响。
     */
    internal const val LIST_TTL_MS = 15 * 60 * 1000L
    internal const val SEARCH_TTL_MS = 15 * 60 * 1000L
    private const val DETAIL_TTL_MS = 6 * 60 * 60 * 1000L
    /**
     * v1.0.12 性能（线路加载快）：解析结果缓存——解析过的地址（原始地址 →
     * 解析出的可播地址 + Referer）存 5 分钟、最多 64 条。切集/切回上一集/
     * 换线路再点同一集时，不再重走重定向 + 解析竞速（最慢 15 秒），直接播。
     * 只缓存成功结果：失败不缓存（死链可能复活，失败原因每次现算）。
     * TTL 故意只给 5 分钟：解析出的 m3u8 可能带限时 token，过期由播放器
     * 失败后的自动换源接手，不让过期地址在缓存里躺太久。
     */
    private const val RESOLVE_TTL_MS = 5 * 60 * 1000L
    private val resolveCache =
        Collections.synchronizedMap(object : LinkedHashMap<String, Pair<Long, ResolvedPlay>>() {
            override fun removeEldestEntry(eldest: Map.Entry<String, Pair<Long, ResolvedPlay>>): Boolean =
                size > 64
        })

    /**
     * v1.0.47 P1-3：解析缓存键（rawUrl + headers 摘要）——以前 key 只有
     * rawUrl，同一地址在 A 站（Referer R1）解析成功进缓存后，B 站（需
     * Referer R2 或无 Referer）直接命中 A 的结果，带错 Referer 被防盗链
     * 403 或走了 A 的代理地址。headers 为空时 key 就是旧 key（兼容旧语义）。
     */
    internal fun resolveCacheKey(
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        context: String = "",
    ): String {
        if (headers.isEmpty() && context.isEmpty()) return rawUrl
        val joined = headers.entries.sortedBy { it.key.lowercase() }
            .joinToString("&") { "${it.key.lowercase()}=${it.value}" }
        // v1.0.86：缓存键带解析上下文（mode/playUrl/flag/click）——同一
        // URL 在 parse=0 直链、parse=1 嗅探、jx 解析接口下结果可能完全
        // 不同，只按 URL+headers 命中会把上一条线的直链/解析结果串给
        // 下一条线（NOTES §79 未对齐项，本版补上）。
        return "$rawUrl|${stableHash16(context + "\u0001" + joined)}"
    }

    /**
     * v1.0.97：手动选线的试线顺序（纯函数，可单测）。手动选线只试
     * 用户选的那条：选线失败就如实报错，不再静默顺试其他线、播回
     * 旧线还显示已切换（用户真机：手动换源像假的）。非手动（点
     * 播放/选集/自动）保持选中线优先、失败逐线试的旧顺序。
     */
    internal fun manualLineOrder(selectedIdx: Int, lineCount: Int, manualOnly: Boolean): List<Int> {
        if (lineCount <= 0) return emptyList()
        val sel = selectedIdx.coerceIn(0, lineCount - 1)
        return if (manualOnly) listOf(sel)
        else listOf(sel) + (0 until lineCount).filter { it != sel }
    }

    /** v1.0.97：解析结果与当前播放地址是否同一条（纯函数）——手动
     * 换线路解析回同一地址不算切换成功，继续找下一条，不假闪
     * “已切换”。 */
    internal fun isSamePlayUrl(a: String, b: String): Boolean =
        a.trim().isNotEmpty() && a.trim() == b.trim()

    /** 解析缓存读：命中且未过期返回可播地址，否则 null。 */
    fun resolveCacheGet(
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        context: String = "",
    ): ResolvedPlay? {
        val key = resolveCacheKey(rawUrl, headers, context)
        val (at, play) = resolveCache[key] ?: return null
        if (System.currentTimeMillis() - at > RESOLVE_TTL_MS) {
            resolveCache.remove(key)
            return null
        }
        // v1.0.101 P1-4：缓存里存原始地址、命中时重新 wrap（代理
        // 会话可能已逐出/端口已变，旧包装地址播不了）；万一存的是
        // 旧版包装地址且会话已失效，逐出当未命中，不喂死地址。
        if (LocalProxy.isProxyUrlShape(play.url) &&
            LocalProxy.sessionFor(play.url) == null
        ) {
            resolveCache.remove(key)
            return null
        }
        return wrapForPlayer(play)
    }

    /** v1.0.101 P1-4：parses 指纹（纯函数）——解析接口集合/顺序/
     * 头/click 变了，旧解析结果不能再命中。 */
    internal fun parsesFingerprint(parses: List<ParseEndpoint>): String =
        stableHash16(
            parses.joinToString("\n") { ep ->
                "${ep.type}|${ep.name}|${ep.url}|${ep.flags.joinToString(",")}|" +
                    "${ep.header.entries.sortedBy { it.key.lowercase() }.joinToString("&") { "${it.key.lowercase()}=${it.value}" }}|" +
                    "${ep.click}|${ep.appendRaw}"
            },
        )

    /** v1.0.101：解析缓存上下文统一拼装（预加载 peek 与正式解析
     * 共用同一口径，含 parses 指纹与 directHint）。 */
    internal fun resolveCacheContext(
        sourceApi: String,
        playUrl: String,
        flag: String,
        click: String,
        directHint: Boolean,
        parses: List<ParseEndpoint>,
    ): String = "$sourceApi|$playUrl|$flag|$click|direct=$directHint|parses=${parsesFingerprint(parses)}"

    /** 解析缓存写：成功结果才进缓存（internal，仅供单元测试放数）。 */
    internal fun resolveCachePut(
        rawUrl: String,
        play: ResolvedPlay,
        headers: Map<String, String> = emptyMap(),
        context: String = "",
    ) {
        // v1.0.101 P1-3/P1-4：只缓存已验活的 http(s) 原始地址——
        // 非 http scheme（rtmp/rtsp/file/content）未验活不进缓存；
        // 本机代理包装地址不进缓存（会话会失效，命中时重新 wrap）。
        val scheme = play.url.substringBefore(":", "").lowercase()
        if (!play.verified || (scheme != "http" && scheme != "https")) return
        if (LocalProxy.isProxyUrlShape(play.url)) return
        resolveCache[resolveCacheKey(rawUrl, headers, context)] = System.currentTimeMillis() to play
    }

    /** 包一层：代理包装（需要时）+ 存缓存 + 返回成功结果（快路用）。 */
    private fun cachedResolve(
        rawUrl: String,
        play: ResolvedPlay,
        headers: Map<String, String> = emptyMap(),
        context: String = "",
    ): ResolveOutcome {
        // v1.0.101：缓存原始地址，返回包装后的（见 resolveCacheGet）。
        resolveCachePut(rawUrl, play, headers, context)
        return ResolveOutcome(wrapForPlayer(play), "")
    }

    data class VodItem(
        val id: String,
        val name: String,
        val typeName: String,
        val pic: String,
        val remarks: String,
        val playFrom: String,
        val playUrl: String,
        val year: String,
        val area: String,
        val actor: String,
        val director: String,
        val content: String,
        val vodClass: String,
        val score: String,
        /** v1.0.15 阶段 1：影片所属分类 id（分类兜底时按它去重生成分类） */
        val typeId: String = "",
    )

    data class VodResp(
        val code: Int,
        val msg: String,
        val page: Int,
        val pageCount: Int,
        val total: Int,
        val list: List<VodItem>,
        /** 首页裸调才带的 class 分类（ac=detail 的响应里没有） */
        val classes: List<MacCategory> = emptyList(),
    )

    data class MacCategory(val id: String, val name: String, val parentId: String)

    data class Ep(val name: String, val url: String)

    data class MacLine(val from: String, val eps: List<Ep>)

    fun endpoint(base: String): String {
        val b = base.trim().trimEnd('/')
        val low = b.lowercase()
        return when {
            low.endsWith(".php") -> b
            low.contains("/provide/vod") -> "$b/"
            else -> b + PATH
        }
    }

    /** 兼容字符串/数字混写的字段读取 */
    fun optStr(o: JSONObject, key: String): String {
        if (o.isNull(key)) return ""
        return when (val v = o.opt(key)) {
            is String -> v
            is Number -> if (v.toDouble() == v.toLong().toDouble()) v.toLong().toString() else v.toString()
            else -> ""
        }
    }

    fun optInt(o: JSONObject, key: String): Int {
        if (o.isNull(key)) return 0
        return when (val v = o.opt(key)) {
            is Number -> v.toInt()
            is String -> v.toIntOrNull() ?: 0
            else -> 0
        }
    }

    /**
     * TVboxOSC SiteApi.call 的拼参规则：type<=2 的源先去掉接口地址里与本次
     * 参数同名的 query 参数，再把新参数拼上去（避免 ??ac=detail&ac=detail
     * 这种重复）。值由调用方事先 URL 编码好，这里只做拼接。
     */
    private fun buildUrl(ep: String, params: List<Pair<String, String>>): String {
        val keys = params.map { it.first }.toSet()
        val base = ep.substringBefore("?")
        val kept = ep.substringAfter("?", "").split("&")
            .filter { it.isNotEmpty() && it.substringBefore("=") !in keys }
        val all = kept + params.map { "${it.first}=${it.second}" }
        return if (all.isEmpty()) base else "$base?${all.joinToString("&")}"
    }

    /**
     * 采集接口 GET（TVboxOSC SiteApi.call：只带站级 header；本站没有站级
     * header，所以只发浏览器 UA，不发 Referer——11 个源实测无 Referer 也
     * 全部 200，死链加 Referer 也一样 404/403，见报告）。
     * 超时 12 秒、失败不重试是本 App 的快失败策略（TVboxOSC
     * TIMEOUT_VOD=30 秒、不重试；死源等 30 秒才报错太影响流畅）。
     * v1.0.31：timeoutMs 可调——搜索那路传 5 秒，慢源 5 秒真截断，
     * 不拖整页（阻塞的 HttpURLConnection 读不到协程取消，
     * 只认 socket 超时；外层 withTimeoutOrNull 拦不住它，见 searchAll）。
     * 默认值不变，其他调用方不受影响。
     * v1.0.43 P1-28：删掉 maxAttempts 参数与 Thread.sleep（死代码，
     * 见文件头注释）；失败即停，让上层回退链或手动刷新处理。
     * body 超 16MB 即抛“响应超过 16 MB 上限”，不再静默截断后报
     * 毫不相关的 JSON 解析错（v1.0.43 P1-32）。
     */
    /** v1.0.101：站级 header 合并（纯函数）——站级覆盖默认 UA/Accept，
     * 键大小写不敏感去重，空值丢弃。跨站重定向剥敏感头由 AppHttp 负责。 */
    internal fun mergedSiteHeaders(siteHeaders: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["User-Agent"] = UA
        out["Accept"] = "application/json, text/plain, */*"
        for ((k, v) in siteHeaders) {
            if (k.isBlank() || v.isBlank()) continue
            out.keys.firstOrNull { it.equals(k, ignoreCase = true) }?.let { out.remove(it) }
            out[k] = v
        }
        return out
    }

    internal fun siteHeadersDigest(siteHeaders: Map<String, String>): String =
        if (siteHeaders.isEmpty()) "" else siteHeaders.entries.sortedBy { it.key.lowercase() }
            .joinToString("&") { "${it.key.lowercase()}=${it.value.hashCode()}" }

    private fun get(urlStr: String, timeoutMs: Int = 12_000, callSlot: AtomicReference<Call?>? = null, siteHeaders: Map<String, String> = emptyMap()): String {
        // v1.0.38 直连提速第 1+6 件：主路径改走共享 OkHttp 单例（AppHttp，
        // 连接池/DNS/TLS 会话与海报/播放/EPG/探针共用，HTTP/2 多路复用），
        // 不再用 HttpURLConnection（HTTP/1.1、无共享池）；失败即停、
        // 让上层回退链或手动刷新处理，照 FongMi 单次拉取不重试。
        // 4xx（除 429）仍直接抛不重试；body 超 16MB 抛错（旧行为是截断）。
        // v1.0.68 (7)：传输层诊断（通用机制，AppHttp.TransportDiag，见
        // AppHttp.kt 的调查结论）——IO 失败时写清失败种类（timeout / DNS
        // 失败 / 连接被重置 / 响应中途截断等）+ 解析出的 IP + 连接是新建
        // 还是池复用 + 是否重试，不再只留一句“connection closed”。
        // HTTP 码与超限的文案不动（不是传输失败）。空 200（HTTP 200 但
        // body 为空）单独报 EMPTY_200——以前是 parseResp 报“源返回的不是
        // JSON”，分不清是站没回数据还是传输层空手而归。
        val diag = AppHttp.TransportDiag()
        val r = try {
            AppHttp.get(
                urlStr,
                mergedSiteHeaders(siteHeaders),
                timeoutMs,
                BODY_LIMIT,
                callSlot = callSlot,
                diag = diag,
            )
        } catch (e: IOException) {
            throw RuntimeException(AppHttp.describeTransportFailure(e, diag), e)
        }
        if (r.code in 400..499 && r.code != 429) throw RuntimeException("HTTP ${r.code}")
        if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
        if (r.truncated) throw RuntimeException("响应超过 16 MB 上限")
        val text = r.text()
        if (text.isBlank()) {
            throw RuntimeException(
                "源返回空响应（${AppHttp.TransportFailureKind.EMPTY_200.label}；传输诊断：${diag.summary()}）",
            )
        }
        return text
    }

    /**
     * v1.0.79：通用 HTML 实体解码（纯函数，可单测）——源站详情文字（简介/
     * 标题/演员/导演/备注）里常带 HTML 实体（&nbsp; &amp; &lt; &gt; &quot;
     * &apos;、&#160; / &#xA0; 数字实体），原样显示会出“&nbsp;大漠之上…”
     * 这种字面量。单次正则替换（不再扫描结果，所以 "&amp;nbsp;" 只解成
     * "&nbsp;" 字面量，不会二次解码）；命名实体大小写不敏感；不认识的实体
     * 原样保留。只在 VodItem 构造层（parseItem / parseXmlVideo /
     * SpiderJson.parseDetail）解一次，显示层不再解。
     */
    private val entityRegex = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")

    internal fun decodeHtmlEntities(text: String): String {
        if (!text.contains('&')) return text
        return entityRegex.replace(text) { m ->
            val body = m.groupValues[1]
            when {
                body.startsWith("#x", ignoreCase = true) ->
                    codePointToString(body.substring(2).toIntOrNull(16)) ?: m.value
                body.startsWith("#") ->
                    codePointToString(body.substring(1).toIntOrNull()) ?: m.value
                else -> when (body.lowercase()) {
                    "nbsp" -> " "
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    else -> m.value
                }
            }
        }
    }

    /**
     * v1.0.83：源站把人名/分类等结构化字段以 JSON 数组字符串形式返回时
     * （如 vod_actor = "[\"章若楠\",\"金靖\",\"任彬\"]"，详情页演员行会原样
     * 显示带括号引号的原始 JSON），展平成中文顿号分隔的干净文本
     * （“章若楠、金靖、任彬”）。非数组串原样返回；解析失败、数组含非字符
     * 串元素或空元素时也原样返回（不丢数据、不猜）。纯函数，可单测。
     * 调用方先解实体、再展平（顺序见 parseItem / parseXmlVideo /
     * SpiderJson.parseDetail）。
     */
    internal fun flattenJsonArrayText(text: String): String {
        val t = text.trim()
        if (!t.startsWith("[") || !t.endsWith("]")) return text
        return try {
            val arr = JSONArray(t)
            val parts = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val v = arr.opt(i) as? String ?: return text
                if (v.isBlank()) return text
                parts.add(v.trim())
            }
            if (parts.isEmpty()) text else parts.joinToString("、")
        } catch (_: Exception) {
            text
        }
    }

    /**
     * v1.0.80：列表去重（纯函数，可测）——源站可能把同一条反复返回（瓜子源
     * 抓到的视频全是同一个视频广告：同一条广告在列表里反复出现），去重后
     * 列表不再被同一条刷满。保序、留首条；三层键依次判：
     * ① 非空 id（同一条目重复）；② 片名+海报+年份（同一条广告换 id
     * 重发）；③ 非空播放地址（同一地址挂不同条目）。id 与片名都空的
     * 异常条目直接丢掉（打不开也显示不了，不污染列表）。
     * 两路列表漏斗（parseJsonResp / parseXmlResp）都在返回前过一遍。
     */
    internal fun dedupeVodList(items: List<VodItem>): List<VodItem> {
        val seenIds = HashSet<String>()
        val seenNamePic = HashSet<String>()
        val seenPlayUrl = HashSet<String>()
        val out = ArrayList<VodItem>(items.size)
        for (it in items) {
            val id = it.id.trim()
            val name = it.name.trim()
            // v1.0.118：无 vod_id 的条目直接丢弃——留着会让同源所有
            // 空 id 影片共用一个 mac:<源>: 身份，历史断点/详情互相串。
            if (id.isEmpty()) continue
            if (!seenIds.add(id)) continue
            if (name.isNotEmpty() && it.pic.trim().isNotEmpty()) {
                val key = name.lowercase() + "\u0001" + it.pic.trim().lowercase() +
                    "\u0001" + it.year.trim()
                if (!seenNamePic.add(key)) continue
            }
            val play = it.playUrl.trim()
            if (play.isNotEmpty() && !seenPlayUrl.add(play)) continue
            out.add(it)
        }
        return out
    }

    private fun codePointToString(cp: Int?): String? {
        if (cp == null || cp < 0 || cp > 0x10FFFF || cp in 0xD800..0xDFFF) return null
        // v1.0.79：160（不换行空格）归一化成普通空格——与命名 &nbsp; 同款，
        // 否则行首的 &#160; 会被 trim() 漏掉（trim 只去 <= U+0020 的空白），
        // 简介行首留下一串看不见的空白；简介显示不需要不换行属性。
        if (cp == 160) return " "
        return try {
            String(Character.toChars(cp))
        } catch (_: Exception) {
            null
        }
    }

    private fun parseItem(o: JSONObject): VodItem = VodItem(
        id = optStr(o, "vod_id"),
        name = decodeHtmlEntities(optStr(o, "vod_name")),
        // v1.0.83：结构化字段先解实体、再展平 JSON 数组串（源站可能把演员/
        // 导演/类型/地区以 ["A","B"] 形式返回，原样上屏就是带括号引号的 JSON）。
        typeName = flattenJsonArrayText(decodeHtmlEntities(optStr(o, "type_name"))),
        pic = optStr(o, "vod_pic"),
        remarks = decodeHtmlEntities(optStr(o, "vod_remarks")),
        playFrom = optStr(o, "vod_play_from"),
        playUrl = optStr(o, "vod_play_url"),
        year = optStr(o, "vod_year"),
        area = flattenJsonArrayText(decodeHtmlEntities(optStr(o, "vod_area"))),
        actor = flattenJsonArrayText(decodeHtmlEntities(optStr(o, "vod_actor"))),
        director = flattenJsonArrayText(decodeHtmlEntities(optStr(o, "vod_director"))),
        content = decodeHtmlEntities(optStr(o, "vod_content")),
        vodClass = flattenJsonArrayText(decodeHtmlEntities(optStr(o, "vod_class"))),
        score = optStr(o, "vod_score"),
        typeId = optStr(o, "type_id"),
    )

    /**
     * TVboxOSC Result.fromType：响应必须是 JSON 对象且含 list 或 class 数组，
     * 否则抛“采集接口数据格式错误”；code 字段不校验（有 list 就算数，空 list
     * 就是没数据）。XML 分支（<?xml/<rss）v1.0.64 实现：<rss><list><video>
     * 映射为 VodResp，<class><ty> 为分类；字段缺失按空串处理，不抛错。
     */
    fun parseResp(body: String): VodResp {
        val t = body.trim().removePrefix("\uFEFF")
        if (t.startsWith("{")) {
            return parseJsonResp(t)
        }
        if (t.startsWith("<?xml") || t.startsWith("<rss")) {
            return parseXmlResp(t)
        }
        // 有些源不支持某操作时会直接返回纯文本（如“暂不支持搜索”），不是 JSON
        val snippet = t.take(40).replace("\n", " ")
        throw RuntimeException(if (snippet.isNotEmpty()) "该源返回：$snippet" else "源返回的不是 JSON")
    }

    /**
     * v1.0.64：XML 采集源解析（MacCMS XML 约定，与 JSON 侧同一套 VodResp）。
     * - <list page/pagecount/recordcount> 进 page/pageCount/total；
     * - <video> 的 id/tid/name/type/pic/note/year/area/actor/director/des
     *   分别映射 id/typeId/name/typeName/pic/remarks/year/area/actor/
     *   director/content；<dl><dd flag> 的 flag 与文本按 $$$ 拼成 playFrom /
     *   playUrl（与 JSON 的 vod_play_from/vod_play_url 同款分隔符）；
     * - <class><ty id> 映射分类（parentId 恒为 "0"，XML 里没有 pid）；
     * - 缺 <list> 视为格式错（与 JSON 侧无 list/class 时同款报错）；空 list
     *   不抛错，返回空列表由上层按“0 条”处理；CDATA 由解析器自动还原。
     * 解析器与 Epg.parseXmltv 同款（JAXP，DOCTYPE 禁掉，不读外部实体）。
     */
    fun parseXmlResp(xml: String): VodResp {
        val doc = try {
            val factory = DocumentBuilderFactory.newInstance()
            try {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            } catch (_: Exception) {
            }
            try {
                factory.isExpandEntityReferences = false
            } catch (_: Exception) {
            }
            factory.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
        } catch (e: Exception) {
            throw RuntimeException("XML 解析失败：${e.message ?: e.javaClass.simpleName}")
        }
        doc.documentElement.normalize()
        val listEls = doc.getElementsByTagName("list")
        if (listEls.length == 0) {
            throw RuntimeException("采集接口数据格式错误，请检查 XML/JSON 接口")
        }
        val listEl = listEls.item(0) as Element
        val page = listEl.getAttribute("page").toIntOrNull() ?: 0
        val pageCount = listEl.getAttribute("pagecount").toIntOrNull() ?: 0
        val total = listEl.getAttribute("recordcount").toIntOrNull() ?: 0
        val items = mutableListOf<VodItem>()
        val videos = doc.getElementsByTagName("video")
        for (i in 0 until videos.length) {
            val v = videos.item(i) as? Element ?: continue
            items.add(parseXmlVideo(v))
        }
        val classes = mutableListOf<MacCategory>()
        val classEls = doc.getElementsByTagName("class")
        if (classEls.length > 0) {
            val tys = (classEls.item(0) as Element).getElementsByTagName("ty")
            for (i in 0 until tys.length) {
                val ty = tys.item(i) as? Element ?: continue
                val id = ty.getAttribute("id").trim()
                val name = ty.textContent?.trim().orEmpty()
                if (id.isNotEmpty() && name.isNotEmpty()) {
                    classes.add(MacCategory(id, name, "0"))
                }
            }
        }
        return VodResp(
            code = 1,
            msg = "",
            page = page,
            pageCount = pageCount,
            total = total,
            list = dedupeVodList(items),
            classes = classes,
        )
    }

    /** 取子元素文本（CDATA 已还原）；元素缺失或无文本返回 ""。 */
    private fun xmlText(el: Element, tag: String): String {
        val nodes = el.getElementsByTagName(tag)
        if (nodes.length == 0) return ""
        return nodes.item(0)?.textContent?.trim().orEmpty()
    }

    /** <video> 一项映射为 VodItem（字段缺失按空串，不抛错）。 */
    private fun parseXmlVideo(v: Element): VodItem {
        val flags = mutableListOf<String>()
        val urls = mutableListOf<String>()
        val dlNodes = v.getElementsByTagName("dl")
        if (dlNodes.length > 0) {
            val dds = (dlNodes.item(0) as Element).getElementsByTagName("dd")
            for (i in 0 until dds.length) {
                val dd = dds.item(i) as? Element ?: continue
                flags.add(dd.getAttribute("flag").trim())
                urls.add(dd.textContent?.trim().orEmpty())
            }
        }
        return VodItem(
            id = xmlText(v, "id"),
            name = decodeHtmlEntities(xmlText(v, "name")),
            // v1.0.83：结构化字段先解实体、再展平 JSON 数组串（与 JSON 侧同款）。
            typeName = flattenJsonArrayText(decodeHtmlEntities(xmlText(v, "type"))),
            pic = xmlText(v, "pic"),
            remarks = decodeHtmlEntities(xmlText(v, "note")),
            playFrom = flags.joinToString("\$\$\$"),
            playUrl = urls.joinToString("\$\$\$"),
            year = xmlText(v, "year"),
            area = flattenJsonArrayText(decodeHtmlEntities(xmlText(v, "area"))),
            actor = flattenJsonArrayText(decodeHtmlEntities(xmlText(v, "actor"))),
            director = flattenJsonArrayText(decodeHtmlEntities(xmlText(v, "director"))),
            content = decodeHtmlEntities(xmlText(v, "des")),
            vodClass = "",
            score = "",
            typeId = xmlText(v, "tid"),
        )
    }

    /** JSON 分支（原 parseResp 的 JSON 部分，原样不动）。 */
    private fun parseJsonResp(body: String): VodResp {
        val root = JSONObject(body)
        // v1.0.15 阶段 1：有些站对所有 ac 都回 {"code":1,"msg":"unknown act"}，
        // 没有 list/class，根本不是可用的采集接口——在这里就点名，不让调用方
        // 误判成“采集接口数据格式错误”。
        if (optStr(root, "msg").contains("unknown act", ignoreCase = true)) {
            throw RuntimeException("源站返回 unknown act：不是苹果 CMS 采集接口")
        }
        if (root.optJSONArray("list") == null && root.optJSONArray("class") == null) {
            throw RuntimeException("采集接口数据格式错误，请检查 XML/JSON 接口")
        }
        val list = mutableListOf<VodItem>()
        val arr = root.optJSONArray("list")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                list.add(parseItem(o))
            }
        }
        val classes = mutableListOf<MacCategory>()
        val carr = root.optJSONArray("class")
        if (carr != null) {
            for (i in 0 until carr.length()) {
                val o = carr.optJSONObject(i) ?: continue
                classes.add(MacCategory(optStr(o, "type_id"), optStr(o, "type_name"), optStr(o, "type_pid")))
            }
        }
        return VodResp(
            code = optInt(root, "code"),
            msg = optStr(root, "msg"),
            page = optInt(root, "page"),
            pageCount = optInt(root, "pagecount"),
            total = optInt(root, "total"),
            list = dedupeVodList(list),
            classes = classes,
        )
    }

    // ---------- 简易内存缓存 ----------

    private data class CacheEntry(val at: Long, val value: Any)
    private val cache = mutableMapOf<String, CacheEntry>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> cached(key: String, ttlMs: Long): T? {
        val e = synchronized(cache) { cache[key] } ?: return null
        if (System.currentTimeMillis() - e.at > ttlMs) {
            synchronized(cache) { cache.remove(key) }
            return null
        }
        return e.value as? T
    }

    private fun putCache(key: String, value: Any) {
        synchronized(cache) {
            // v1.0.43 P1-45：超 128 条时淘汰最旧一条（照 purifyCachePut
            // 的做法）——以前 cache.clear() 全清，第 129 条写入瞬间清空
            // 全部热缓存，随后所有请求重新落网，形成周期性缓存雪崩。
            if (cache.size >= 128) {
                val oldest = cache.entries.minByOrNull { it.value.at }?.key
                if (oldest != null) cache.remove(oldest)
            }
            cache[key] = CacheEntry(System.currentTimeMillis(), value)
        }
    }

    // ---------- 列表 / 搜索 / 详情 / 分类 ----------

    /** 列表：TVboxOSC SiteApi.categoryContent——ac=detail&pg=N[&t=分类id]。
     * v1.0.43 P1-30：timeoutMs 供 categoriesDetailed 把 15 秒总预算
     * 传进来（perCallMs = min(剩余, 12_000)），默认 12 秒不动。 */
    suspend fun browse(api: String, typeId: String, page: Int, timeoutMs: Long = 12_000, callSlot: AtomicReference<Call?>? = null, siteHeaders: Map<String, String> = emptyMap()): VodResp = withContext(Dispatchers.IO) {
        val key = "browse|$api|$typeId|$page|${siteHeadersDigest(siteHeaders)}"
        cached<VodResp>(key, LIST_TTL_MS)?.let { return@withContext it }
        val params = mutableListOf("ac" to "detail", "pg" to page.coerceAtLeast(1).toString())
        if (typeId.isNotEmpty()) params.add("t" to URLEncoder.encode(typeId, "UTF-8"))
        var resp = parseResp(get(buildUrl(endpoint(api), params), timeoutMs.toInt(), callSlot, siteHeaders))
        // TVboxOSC 不校验 code；有 list 就算数，空 list 就是没数据。
        resp = resp.copy(list = fetchPic(api, resp.list, callSlot = callSlot, siteHeaders = siteHeaders))
        // 父分类本身没直属影片时（如“电影”只有子分类动作/爱情/科幻），
        // 按 Ayu macAggregateCategory 的做法合并子分类第一页
        if (typeId.isNotEmpty() && resp.list.isEmpty()) {
            aggregateChildren(api, typeId, siteHeaders)?.let { resp = it }
        }
        putCache(key, resp)
        resp
    }

    /** 合并某父分类下各子分类的第一页（最多 20 条），子分类为空返回 null。
     * v1.0.12 性能：子分类以前是 for 循环逐个 browse()（每调约 0.6 秒，
     * 5 个子分类就是 3 秒串行），现在并行拉、按子分类顺序拼结果。 */
    private suspend fun aggregateChildren(api: String, parentId: String, siteHeaders: Map<String, String> = emptyMap()): VodResp? {
        return try {
            val cats = categories(api, siteHeaders = siteHeaders)
            val children = cats.filter { it.parentId == parentId }
            if (children.isEmpty()) return null
            val results = coroutineScope {
                children.map { child ->
                    async { runCatching { browse(api, child.id, 1, siteHeaders = siteHeaders) }.getOrNull() }
                }.awaitAll()
            }
            val merged = mutableListOf<VodItem>()
            var total = 0
            for (r in results) {
                if (r == null) continue
                if (merged.size >= 20) break
                total += r.total
                merged.addAll(r.list.take(20 - merged.size))
            }
            if (merged.isEmpty()) null
            // v1.0.80：子分类各自已去重，拼成父分类时再过一遍（同一部片挂
            // 两个子分类时，父分类里不再出现两次）。
            else VodResp(1, "", 1, (total + 19) / 20, total, dedupeVodList(merged))
        } catch (_: Exception) {
            null
        }
    }

    /** 搜索：TVboxOSC SiteApi.searchContent——wd/quick/extend + ac + pg。
     * v1.0.31：timeoutMs 只给搜索调（默认 12 秒不动）——全站搜索传 5 秒、
     * 不重试（见 get），慢源 5 秒真截断，不拖整页。
     * v1.0.43 P1-29：搜索的总预算含 fetchPic——总预算耗尽就不补海报，
     * 否则 fetchPic 只拿剩余预算（fetchPic 内部再卡 3 秒小超时）。 */
    suspend fun search(api: String, keyword: String, timeoutMs: Long = 12_000, siteHeaders: Map<String, String> = emptyMap()): VodResp = withContext(Dispatchers.IO) {
        // v1.0.47 P2-5：搜索缓存键归一化（去空格 + 小写）——同词换大小写/
        // 多一个空格以前就多一次网络请求（蜘蛛搜索侧 1.0.43 已修，MacCMS
        // 侧没同步）。
        val key = "search|$api|${keyword.trim().lowercase()}|${siteHeadersDigest(siteHeaders)}"
        cached<VodResp>(key, SEARCH_TTL_MS)?.let { return@withContext it }
        val startMs = System.currentTimeMillis()
        val u = buildUrl(
            endpoint(api),
            listOf(
                "wd" to URLEncoder.encode(keyword, "UTF-8"),
                "quick" to "true",
                "extend" to "",
                "ac" to "detail",
                "pg" to "1",
            ),
        )
        val resp = parseResp(get(u, timeoutMs.toInt(), siteHeaders = siteHeaders)).let {
            val remaining = timeoutMs - (System.currentTimeMillis() - startMs)
            if (remaining <= 0) it else it.copy(list = fetchPic(api, it.list, remaining, siteHeaders = siteHeaders))
        }
        putCache(key, resp)
        resp
    }

    /**
     * 详情：TVboxOSC SiteApi.detailContent——ac + ids。注意 detailItems 不走
     * 单条缓存（批量补海报用），调用方已在 IO 线程。
     * v1.0.77：默认超时 12 秒 → 20 秒（TVBoxOS getDetail 的 MacCMS 路走
     * OkGo 默认 20 秒；12 秒会把 12–20 秒才回的慢源整个详情页判死，
     * 违背“慢但能看不许切走”；fetchPic 仍走自己传进来的小超时，不受影响）。
     */
    private suspend fun detailItems(api: String, ids: String, timeoutMs: Long = 20_000, callSlot: AtomicReference<Call?>? = null, siteHeaders: Map<String, String> = emptyMap()): List<VodItem> {
        val u = buildUrl(endpoint(api), listOf("ac" to "detail", "ids" to URLEncoder.encode(ids, "UTF-8")))
        return parseResp(get(u, timeoutMs.toInt(), callSlot, siteHeaders)).list
    }

    suspend fun detail(api: String, id: String, siteHeaders: Map<String, String> = emptyMap()): VodItem = withContext(Dispatchers.IO) {
        val key = "detail|$api|$id|${siteHeadersDigest(siteHeaders)}"
        cached<VodItem>(key, DETAIL_TTL_MS)?.let { return@withContext it }
        val item = detailItems(api, id, siteHeaders = siteHeaders).firstOrNull() ?: throw RuntimeException("未找到该影片")
        putCache(key, item)
        item
    }

    /**
     * TVboxOSC SiteApi.fetchPic：列表里缺海报的项，用 ids 批量再调一次详情补海报；
     * 补不到也不报错，保留原始列表。11 个源实测缺海报极少（非凡 1/20），
     * 平时不触发，不多一次请求。
     * v1.0.43 P1-29：补海报用独立小超时——传入的 timeoutMs 再卡到 3 秒
     * 上限（搜索 5 秒截断以前被这里另起一次最长 12 秒请求拖成约 10 秒）。
     */
    private suspend fun fetchPic(api: String, items: List<VodItem>, timeoutMs: Long = 12_000, callSlot: AtomicReference<Call?>? = null, siteHeaders: Map<String, String> = emptyMap()): List<VodItem> {
        if (items.isEmpty()) return items
        val missing = items.filter { it.pic.isBlank() && it.id.isNotEmpty() }
        if (missing.isEmpty()) return items
        return try {
            val picTimeoutMs = minOf(timeoutMs, 3_000L)
            val byId = detailItems(api, missing.joinToString(",") { it.id }, picTimeoutMs, callSlot, siteHeaders).associateBy { it.id }
            items.map { item ->
                val pic = byId[item.id]?.pic.orEmpty()
                if (pic.isNotBlank()) item.copy(pic = pic) else item
            }
        } catch (e: CancellationException) {
            // v1.0.43 P0-10：取消不吞（fetchPic 在 home/browse/search 路径上）。
            throw e
        } catch (_: Exception) {
            items
        }
    }

    /**
     * 首页：TVboxOSC SiteApi.homeContent——type<=2 的源直接裸调接口（不带 ac），
     * 一次返回 class 分类 + list 最新列表。11 个源实测裸调全部 200、
     * code=1、class 29~63 个、list 20 条，见报告。
     * v1.0.43 P1-30：timeoutMs 供 categoriesDetailed 把 15 秒总预算
     * 传进来（perCallMs = min(剩余, 12_000)），默认 12 秒不动。
     */
    suspend fun home(api: String, timeoutMs: Long = 12_000, callSlot: AtomicReference<Call?>? = null, siteHeaders: Map<String, String> = emptyMap()): VodResp = withContext(Dispatchers.IO) {
        val key = "home|$api|${siteHeadersDigest(siteHeaders)}"
        cached<VodResp>(key, LIST_TTL_MS)?.let { return@withContext it }
        // v1.0.33：与 browse() 同款 fetchPic——首页一次带回（见 Store
        // loadBrowse）时列表直接上屏，缺海报的项不留空。
        val resp = parseResp(get(endpoint(api), timeoutMs.toInt(), callSlot, siteHeaders)).let { it.copy(list = fetchPic(api, it.list, timeoutMs, callSlot, siteHeaders)) }
        putCache(key, resp)
        resp
    }

    /**
     * v1.0.33：首页一次带回的可用判定（纯函数，可单测）——一次 home()
     * 必须分类与列表都非空才两样都用；只有一边的、或 home() 本身失败时
     * 调用方走原有并行路径（browse + categoriesDetailed），不拿半份
     * 结果凑数。
     */
    internal fun homeFirstUsable(resp: VodResp?): Boolean =
        resp != null && resp.classes.isNotEmpty() && resp.list.isNotEmpty()

    /**
     * v1.0.15 阶段 1：分类兜底链（class 为空时不再直接报“分类加载失败”）。
     * v1.0.71 S5：四路并行 race，先回有效分类者胜：① 首页裸调的 class；
     * ② ac=list 的 class；③ ac=videolist 的 class，没有就用它 list 里
     * 每条影片的 type_id/type_name 去重生成；④ ac=detail 第一页 list 派生。
     * derived=true 表示分类是派生的
     * （列表页会标注“分类由影片生成”，不是源站官方分类）。
     * 全部失败返回 Err，原因具体到：网页 HTML / HTTP 403 / unknown act /
     * 超时 / 其他，让调用方如实显示，不笼统报“分类加载失败”。
     */
    sealed interface CategoriesOutcome {
        data class Ok(val cats: List<MacCategory>, val derived: Boolean) : CategoriesOutcome
        data class Err(val reason: String) : CategoriesOutcome
    }

    /** 用列表里每条影片的 type_id/type_name 去重生成分类（保持源站顺序） */
    fun deriveCategories(items: List<VodItem>): List<MacCategory> {
        val seen = LinkedHashMap<String, MacCategory>()
        items.forEach {
            if (it.typeName.isNotEmpty()) {
                val key = it.typeId.ifEmpty { it.typeName }
                if (!seen.containsKey(key)) seen[key] = MacCategory(it.typeId, it.typeName, "0")
            }
        }
        return seen.values.toList()
    }

    private fun categoryFailReason(e: Exception): String {
        val m = e.message ?: ""
        return when {
            m.contains("HTTP 403") -> "源站拒绝访问（HTTP 403）"
            m.contains("HTTP 404") -> "源站返回 HTTP 404：采集接口地址不存在"
            m.startsWith("HTTP ") -> "源站请求失败：$m"
            m.contains("unknown act", ignoreCase = true) -> "源站返回 unknown act：不是苹果 CMS 采集接口"
            m.contains("<!") || m.contains("<html", ignoreCase = true) ->
                "源站返回了网页 HTML（可能被拦截或需要验证），不是采集接口数据"
            e is SocketTimeoutException || m.contains("timeout", ignoreCase = true) || m.contains("超时") ->
                "连接超时（12 秒），请检查网络或换源"
            m.contains("该源返回") -> "源站返回了非 JSON/XML 文本：$m"
            m.isNotEmpty() -> "分类加载失败：$m"
            else -> "分类加载失败：${e.javaClass.simpleName}"
        }
    }

    suspend fun categoriesDetailed(api: String, budgetMs: Long = 15_000L, siteHeaders: Map<String, String> = emptyMap()): CategoriesOutcome = withContext(Dispatchers.IO) {
        // v1.0.71 S5：四步兜底链改 4 路并行 race（先回有效分类者胜，
        // 其余路经 callSlot 真取消，总预算 15 秒保留）。
        // v1.0.43 P1-30：15 秒预算传进每步的 get()（perCallMs =
        // min(剩余, 12_000)，与 fetchImportBytes 同款写法）。
        // v1.0.47 P1-12：总预算可由调用方传进来（SiteDetect.detect 把
        // 探测循环的剩余预算传进来，不再各算各的 15 秒）。
        val chainStartMs = System.currentTimeMillis()
        fun perCallMs(): Long =
            (budgetMs - (System.currentTimeMillis() - chainStartMs)).coerceIn(1L, 12_000L)
        val legTimeoutMs = perCallMs()
        // 各路失败原因（并行记，用同步表；最后一条失败原因进 Err）。
        val reasons = Collections.synchronizedList(mutableListOf<String>())
        val legs: List<suspend (AtomicReference<Call?>) -> CategoriesOutcome?> = listOf(
            { slot ->
                try {
                    val c = home(api, perCallMs(), slot, siteHeaders).classes
                    coroutineContext.ensureActive()
                    if (c.isNotEmpty()) CategoriesOutcome.Ok(c, false) else null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reasons.add(categoryFailReason(e))
                    null
                }
            },
            { slot ->
                try {
                    val c = parseResp(get(buildUrl(endpoint(api), listOf("ac" to "list", "pg" to "1")), perCallMs().toInt(), slot, siteHeaders)).classes
                    coroutineContext.ensureActive()
                    if (c.isNotEmpty()) CategoriesOutcome.Ok(c, false) else null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reasons.add(categoryFailReason(e))
                    null
                }
            },
            { slot ->
                try {
                    val r = parseResp(get(buildUrl(endpoint(api), listOf("ac" to "videolist", "pg" to "1")), perCallMs().toInt(), slot, siteHeaders))
                    coroutineContext.ensureActive()
                    if (r.classes.isNotEmpty()) CategoriesOutcome.Ok(r.classes, false)
                    else {
                        val d = deriveCategories(r.list)
                        if (d.isNotEmpty()) CategoriesOutcome.Ok(d, true) else null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reasons.add(categoryFailReason(e))
                    null
                }
            },
            { slot ->
                try {
                    val d = deriveCategories(browse(api, "", 1, perCallMs(), slot, siteHeaders).list)
                    coroutineContext.ensureActive()
                    if (d.isNotEmpty()) CategoriesOutcome.Ok(d, true) else null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reasons.add(categoryFailReason(e))
                    null
                }
            },
        )
        val winner = raceFirst(legs.map { leg -> suspend { raceCategoryLeg(legTimeoutMs, leg) } }, budgetMs)
        categoryRaceOutcome(winner, reasons.toList(), budgetMs)
    }

    /** v1.0.71 S5：分类 race 收尾（纯函数，可单测）——有胜者用胜者；
     * 全败用最后一条失败原因；一路都没回原因时报总超时。 */
    internal fun categoryRaceOutcome(
        winner: CategoriesOutcome?,
        reasons: List<String>,
        budgetMs: Long,
    ): CategoriesOutcome =
        winner ?: CategoriesOutcome.Err(
            reasons.lastOrNull() ?: "分类拉取超时（${budgetMs / 1000} 秒）",
        )

    /**
     * v1.0.71 S5：分类 race 的一员（与解析链 runParseEndpoint 同款）：
     * 阻塞 get() 不响应协程取消，把干活的放进内层 async，外面
     * withTimeoutOrNull 卡单路超时；超时/胜者已定被取消时 finally 里
     * Call.cancel() 把卡住的读顶出来，不让输掉的路拖满 socket 超时。
     * block 收到的 slot 须传进 home()/browse()/get()（已 threading）。
     */
    private suspend fun raceCategoryLeg(
        timeoutMs: Long,
        block: suspend (AtomicReference<Call?>) -> CategoriesOutcome?,
    ): CategoriesOutcome? = coroutineScope {
        val slot = AtomicReference<Call?>()
        val work = async(Dispatchers.IO) {
            try {
                block(slot)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // block 内部已记原因并返回 null；这里只防未预期的抛错
                // （如解析时抛 RuntimeException）吞进 race，不炸整轮。
                null
            }
        }
        try {
            withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { work.await() }
        } finally {
            slot.get()?.cancel()
            work.cancel()
        }
    }

    /**
     * v1.0.71 S5：通用并行 race（解析链 raceParses 的 select 模式抽出）：
     * 全部任务同时跑，先回非空结果者胜；胜者一定或总预算耗尽后取消其余
     * 任务（各任务自己的 finally 负责停掉阻塞中的活，如 Call.cancel）。
     * 全败（全部返回 null）或总超时返回 null。任务内部失败应返回 null
     * 并自行记原因，不要抛非 CancellationException 的异常（会直接炸出
     * 整轮，见 raceParses 同款约定）；CancellationException 不吞。
     */
    internal suspend fun <T> raceFirst(
        tasks: List<suspend () -> T?>,
        budgetMs: Long,
    ): T? = coroutineScope {
        if (tasks.isEmpty()) return@coroutineScope null
        val deferreds = tasks.map { task -> async { task() } }
        val pending = deferreds.toMutableList()
        var winner: T? = null
        try {
            withTimeout(budgetMs.coerceAtLeast(1L)) {
                while (pending.isNotEmpty() && winner == null) {
                    select<Unit> {
                        pending.forEach { d ->
                            d.onAwait { r ->
                                pending.remove(d)
                                if (r != null) winner = r
                            }
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            // 总超时：胜者没有，全败按 null 处理（原因由调用方记）。
        }
        // 输的一路取消干净（胜者已定或总超时）。
        pending.forEach { it.cancel() }
        winner
    }

    /** 分类：首页裸调里带的 class（TVboxOSC homeContent 的 setTypes 那一路），
     * 拿不到时走 categoriesDetailed 的兜底链，仍失败抛具体原因。
     * v1.0.47 P1-12：budgetMs 由调用方传剩余总预算（SiteDetect.detect），
     * 默认 15 秒不动。 */
    suspend fun categories(api: String, budgetMs: Long = 15_000L, siteHeaders: Map<String, String> = emptyMap()): List<MacCategory> = withContext(Dispatchers.IO) {
        val key = "cats|$api|${siteHeadersDigest(siteHeaders)}"
        cached<List<MacCategory>>(key, LIST_TTL_MS)?.let { return@withContext it }
        when (val r = categoriesDetailed(api, budgetMs, siteHeaders)) {
            is CategoriesOutcome.Ok -> {
                putCache(key, r.cats)
                r.cats
            }
            is CategoriesOutcome.Err -> throw RuntimeException(r.reason)
        }
    }

    /**
     * v1.0.15 阶段 1：导入地址用的通用拉取——10 秒超时、16 MiB 上限、
     * 最多 5 次重定向（HttpURLConnection 默认跟 20 次，这里手动跟并计数，
     * 避免重定向循环拖垮导入）。UA 由调用方定（浏览器 UA 或 TVBox UA）。
     * 非 2xx、超限、重定向超限都抛 RuntimeException 写明原因。
     *
     * v1.0.27：整次拉取总时限 totalTimeoutMs（默认 30 秒）——connectTimeout /
     * readTimeout 都是“每次调用”的超时，滴答式回包（每 9 秒 1 字节）能把
     * 读循环拖到 16MB 读满为止；withTimeout 拦不住阻塞的 socket read，
     * 只能在循环里自己看墙钟。超时抛 RuntimeException 写明原因。
     */
    fun fetchImportBytes(urlStr: String, userAgent: String, totalTimeoutMs: Long = 30_000): ByteArray {
        // v1.0.38：改走 AppHttp 共享单例（手动 5 跳重定向保留，OkHttp
        // 自动跟随关掉、调用方自己数跳数；单次 10 秒、整次 30 秒墙钟不变）。
        val startMs = System.currentTimeMillis()
        fun checkTimeout() {
            if (System.currentTimeMillis() - startMs > totalTimeoutMs) {
                throw RuntimeException("拉取超时（${totalTimeoutMs / 1000} 秒未完成）")
            }
        }
        // v1.0.43 P0-11：每次跳转后对新 URL 调 validRemoteUrl() 复检
        // （redirectTargetAllowed：公网起始跳到内网/本机即抛错，
        // 不替它请求内网地址；起始本身是本机时才允许跳到本机）。
        var url = urlStr
        var redirects = 0
        // v1.0.89：逐跳携带的头——userinfo 的 Basic 头首跳种子，之后经
        // buildRedirectHeaders 同站保留、跨站剥离（以前每跳只发
        // UA/Accept，靠拦截器逐跳生成，同站绝对重定向会丢账密）。
        var hopHeaders = AppHttp.withUserInfoAuth(
            mapOf("User-Agent" to userAgent, "Accept" to "*/*"), urlStr,
        )
        while (true) {
            checkTimeout()
            // v1.0.38 补：OkHttp 的 Call 超时是一次性读完 body 的总超时，
            // 旧代码在读循环里逐字节看墙钟——滴答式回包下整次总时限要
            // 靠本次调用的超时来落实：单次超时取 min(10 秒, 整次剩余)，
            // 超时抛出的 InterruptedIOException 在这里换成旧文案的
            // RuntimeException“拉取超时”，调用方与单测都按旧文案认。
            val remaining = (totalTimeoutMs - (System.currentTimeMillis() - startMs)).coerceAtLeast(1L)
            val perCallMs = minOf(10_000L, remaining).toInt()
            val r = try {
                AppHttp.getNoFollow(
                    url,
                    hopHeaders,
                    perCallMs,
                    BODY_LIMIT,
                )
            } catch (e: Exception) {
                if (System.currentTimeMillis() - startMs >= totalTimeoutMs) {
                    throw RuntimeException("拉取超时（${totalTimeoutMs / 1000} 秒未完成）")
                }
                throw e
            }
            val code = r.code
            if (code in 300..399) {
                val loc = r.location ?: throw RuntimeException("HTTP $code（重定向无地址）")
                if (++redirects > 5) throw RuntimeException("重定向超过 5 次")
                val next = URL(URL(url), loc).toString()
                // v1.0.43 P0-11：跳转后复检新地址。
                if (!PageParser.redirectTargetAllowed(urlStr, next)) {
                    // v1.0.89：报错地址脱敏，带 userinfo 时不把账密写进文案。
                    throw RuntimeException("重定向地址无效或指向内网/本机：${CrashLog.sanitizeUrlForLog(next)}")
                }
                hopHeaders = AppHttp.buildRedirectHeaders(url, next, hopHeaders)
                url = next
                continue
            }
            if (code !in 200..299) throw RuntimeException("HTTP $code")
            // v1.0.43 P1-32：超限抛错（与 fetchConfigBytes 统一）——
            // 以前是 get(limit+1) 后比大小，这里直接看 truncated 标志。
            if (r.truncated) throw RuntimeException("文件超过 16 MB 上限")
            return r.bytes
        }
    }

    /** TVBox 客户端 UA（v1.0.14）：饭太硬 /tv 这类地址会对浏览器 UA
     * 返回 301 到首页 HTML，只有 TVBox 客户端 UA 才返回带配置的 JPEG
     * （见 BoxConfig.kt 头注释）。导入地址时浏览器 UA 拿不到配置就
     * 用这个 UA 重试一次，不是换掉默认 UA（别的配置站用浏览器 UA
     * 本来就通，动它没必要）。 */
    const val TVBOX_UA = "okhttp/3.12.0"

    /** 拉取 JSON 配置文本：10 秒超时、16 MiB 上限、BOM 剔除（供“导入地址”用）。
     * v1.0.14：按字节拉，处理两种“拉到的不是 JSON 文本”的情况——
     * 1) JPEG 图片配置（饭太硬 /tv）：取 FFD9 后的尾巴当配置文本；
     * 2) 拉到网页 HTML：浏览器 UA 被 301 到首页时，用 TVBox UA 重试一次，
     *    再拿 HTML 就原样返回，parse() 会报“拉到的是网页 HTML”。
     * v1.0.32：allowHttpFallback 参数已删——证书校验改走下面的信任全部
     * 证书（对齐 FongMi），不再降级 http。 */
    suspend fun fetchConfigText(urlStr: String): String = withContext(Dispatchers.IO) {
        val bytes = fetchConfigBytes(urlStr, UA)
        BoxConfigParser.extractJpegTail(bytes)?.let { return@withContext it }
        val text = String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")
        // v1.0.47 P2-13：拉到 HTML 时不再无条件用 TVBox UA 重拉一整遍
        // （又一个 30 秒总时限；坏地址导入最坏 30+30+30 秒）——只有内容
        // 含饭太硬特征（饭太硬 /tv 这类地址会对浏览器 UA 返回 301 到
        // 首页 HTML，只有 TVBox UA 才返回带配置的 JPEG）时才重试；
        // 其他 HTML 原样返回，parse() 会报“拉到的是网页 HTML”。
        if (text.trimStart().startsWith("<", ignoreCase = true) &&
            (text.contains("饭太硬") || urlStr.contains("饭太硬"))
        ) {
            val retryBytes = fetchConfigBytes(urlStr, TVBOX_UA)
            BoxConfigParser.extractJpegTail(retryBytes)?.let { return@withContext it }
            return@withContext String(retryBytes, Charsets.UTF_8).removePrefix("\uFEFF")
        }
        text
    }

    /**
     * v1.0.32：信任全部证书（对齐 FongMi 的 OkHttp 信任全部证书）——
     * 原因：个别直播站（如音乐频道）的证书与域名对不上，严格校验会把
     * 整组列表拉失败；旧的 http 回退救不了（该站只提供 https），还白白
     * 走一遍明文。列表/配置/解析拉取只拿公开播放列表文本，不走账号口
     * 令，所以放行证书是可接受的；App 里本来就没有登录/支付。
     * 只用在本文件各拉取点与 LiveProbe 探针、Store.fetchFirstBytes
     * （直播列表嗅探）；EPG / PageParser / 蜘蛛 / 本地代理 / DLNA
     * 各走各的连接，仍严格校验，本版不动。
     * 旧的 http 回退（fetchConfigBytesWithHttpFallback / httpFallbackUrl）
     * 随信任全部证书一起删：域名不符再也不会抛，降级路径已不可达。
     */
    internal val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    internal val trustAllHostnameVerifier = HostnameVerifier { _, _ -> true }

    internal val trustAllSslSocketFactory: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }.socketFactory
    }

    /** 异常链里是不是 TLS 域名不符（证书是别的域名的）：Android 侧抛
     * SSLPeerUnverifiedException（“Hostname … not verified”），JVM 侧是
     * CertificateException（“No subject alternative … matching”）——两种
     * 文案都认。只认这一类才降级 http；其它 TLS 失败（过期、自签、握手
     * 失败）不降级——降了也一样失败，还白白走明文。 */
    internal fun isHostnameMismatch(e: Throwable?): Boolean {
        var t = e
        while (t != null) {
            if (t is SSLPeerUnverifiedException) return true
            val m = t.message ?: ""
            if (m.contains("not verified", ignoreCase = true)) return true
            if (m.contains("subject alternative", ignoreCase = true)) return true
            t = t.cause
        }
        return false
    }

    /** 拉取配置原始字节（16 MiB 上限；HTTP 非 2xx 抛异常）。
     * v1.0.24：手动跟随重定向（与 fetchImportBytes 同款：300–399、
     * Location、最多 5 跳、跨 http/https 也跟）——以前非 2xx 直接抛
     * “HTTP 301”，直播列表 301 就当失败；现在 301/302/307/308 都跟过去。
     * v1.0.28：单次连接/读取超时从 10 秒放宽到 30 秒（抄 FongMi OkHttp
     * TIMEOUT=30 秒；地方/纪录频道在 10 秒下报失败，30 秒能多救回来
     * 一些；整次总时限仍是 30 秒，并行 + 增量上屏，单个死地址不堵整体）。
     * 失败不自动重试，手动点“刷新”再拉（同 FongMi）。 */
    private fun fetchConfigBytes(urlStr: String, userAgent: String, totalTimeoutMs: Long = 30_000): ByteArray {
        val startMs = System.currentTimeMillis()
        fun checkTimeout() {
            if (System.currentTimeMillis() - startMs > totalTimeoutMs) {
                throw RuntimeException("拉取超时（${totalTimeoutMs / 1000} 秒未完成）")
            }
        }
        // v1.0.43 P0-11：与 fetchImportBytes 同款——每次跳转后对新 URL
        // 调 validRemoteUrl() 复检（起始本机才允许跳到本机）。
        var url = urlStr
        var redirects = 0
        // v1.0.31：403 防盗链重试（同探针 probePlayable 的做法）——第一次
        // 403 时换 TVBox UA 再试一次；两次都 403 才报错，报错里写清试过
        // 什么（调用方记进 live_fetch_errors.txt，不静默丢）。
        var ua = userAgent
        var tvboxRetried = false
        // v1.0.89：逐跳携带的头（userinfo Basic 同站保留、跨站剥离，
        // 与 fetchImportBytes 同款）；UA/Referer 每跳按现状重算，不进携带。
        var hopHeaders: Map<String, String>? = null
        while (true) {
            checkTimeout()
            // v1.0.38：改走 AppHttp 共享单例。Referer 仍带拉取地址自己的
            // origin（防盗链，无 Referer 会 403）；单次 30 秒、整次 30 秒不变。
            val headers = mutableMapOf(
                "User-Agent" to ua,
                "Accept" to "application/json, text/plain, */*",
            )
            hopHeaders?.forEach { (k, v) ->
                if (!k.equals("User-Agent", ignoreCase = true) &&
                    !k.equals("Accept", ignoreCase = true) &&
                    !k.equals("Referer", ignoreCase = true) && v.isNotEmpty()
                ) {
                    headers[k] = v
                }
            }
            val referer = originOf(url)
            if (referer.isNotEmpty()) headers["Referer"] = referer
            val sendHeaders = AppHttp.withUserInfoAuth(headers, url)
            // v1.0.38 补：同 fetchImportBytes，单次超时取 min(30 秒,
            // 整次剩余)，滴答回包下整次总时限靠本次调用超时落实，超时
            // 的 InterruptedIOException 换成旧文案 RuntimeException。
            val remaining = (totalTimeoutMs - (System.currentTimeMillis() - startMs)).coerceAtLeast(1L)
            val r = try {
                AppHttp.getNoFollow(url, sendHeaders, minOf(30_000L, remaining).toInt(), BODY_LIMIT)
            } catch (e: Exception) {
                if (System.currentTimeMillis() - startMs >= totalTimeoutMs) {
                    throw RuntimeException("拉取超时（${totalTimeoutMs / 1000} 秒未完成）")
                }
                throw e
            }
            val code = r.code
            if (code in 300..399) {
                val loc = r.location ?: throw RuntimeException("HTTP $code（重定向无地址）")
                if (++redirects > 5) throw RuntimeException("重定向超过 5 次")
                val next = URL(URL(url), loc).toString()
                // v1.0.43 P0-11：跳转后复检新地址。
                if (!PageParser.redirectTargetAllowed(urlStr, next)) {
                    // v1.0.89：报错地址脱敏，带 userinfo 时不把账密写进文案。
                    throw RuntimeException("重定向地址无效或指向内网/本机：${CrashLog.sanitizeUrlForLog(next)}")
                }
                hopHeaders = AppHttp.buildRedirectHeaders(url, next, sendHeaders)
                url = next
                continue
            }
            if (code == 403 && !tvboxRetried) {
                tvboxRetried = true
                ua = TVBOX_UA
                continue
            }
            if (code !in 200..299) {
                if (code == 403) throw RuntimeException("HTTP 403（已试 Referer + 备用 UA）")
                throw RuntimeException("HTTP $code")
            }
            // v1.0.43 P1-32：超限抛错——以前是 copyOf(minOf(size,
            // BODY_LIMIT)) 静默截断，与 fetchImportBytes 的“超限抛错”
            // 不一致，现统一为抛错（看 truncated 标志）。
            if (r.truncated) throw RuntimeException("文件超过 16 MB 上限")
            return r.bytes
        }
    }

    /** 探测 base 是不是苹果 CMS 采集接口（与 Ayu probeMacCMSAPI 一致） */
    suspend fun probeApi(base: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val body = get(buildUrl(endpoint(base), listOf("ac" to "list", "pg" to "1")))
            val root = JSONObject(body)
            // v1.0.13 修：只看 code==1 会误判——xianyu8.my 对所有 ac 都回
            // {"code":1,"msg":"unknown act"}，没有 list/class，根本不是
            // 可用的采集接口。必须同时带 list 或 class 数组才算命中。
            optInt(root, "code") == 1 &&
                (root.optJSONArray("list") != null || root.optJSONArray("class") != null)
        } catch (e: CancellationException) {
            // v1.0.43 P0-10：取消必须透传，不能被当成“接口不可用”吞掉。
            throw e
        } catch (_: Exception) {
            false
        }
    }

    // ---------- 线路 / 选集 ----------

    /**
     * TVboxOSC Flag.setEpisodes 的逐行移植：线路串按 # 分集；每条 trim 后跳过
     * 空串；按 $ 切成最多 2 段（$ 后地址为空跳过）；空名按原始下标 +1 补 %02d
     *（01、02…）；（集名，地址）去重。注意：不像旧代码那样只在非 http 开头
     * 时才切 $——TVboxOSC 是无条件切的。
     */
    private fun lineEpisodes(src: String): List<Ep> {
        val out = mutableListOf<Ep>()
        val seen = mutableSetOf<Pair<String, String>>()
        src.split("#").forEachIndexed { i, seg ->
            val s = seg.trim()
            if (s.isEmpty()) return@forEachIndexed
            val kv = s.split("$", limit = 2)
            val name: String
            val u: String
            if (kv.size == 2) {
                if (kv[1].trim().isEmpty()) return@forEachIndexed
                name = kv[0].trim().ifEmpty { "%02d".format(i + 1) }
                u = kv[1].trim()
            } else {
                name = "%02d".format(i + 1)
                u = s
            }
            if (u.isEmpty()) return@forEachIndexed
            if (seen.add(name to u)) out.add(Ep(name, u))
        }
        return out
    }

    /**
     * TVboxOSC Vod.setFlags 的逐行移植：vod_play_from 与 vod_play_url 按 $$$
     * 对齐，空 flag 或对应地址缺失/为空的线路跳过；线路保持源站顺序，
     * 不按 m3u8 优先排序（旧的 lineScore 排序已删）。实测 11 个源的列表项
     * 都有 playFrom，空 playFrom 的兜底只在 playUrl 非空但全部 flag 都
     * 为空时才触发（TVboxOSC 原版这种情况下是 0 条线路、播不了；这里留
     * 一条无名线路是本 App 的容错，不是 TVboxOSC 的做法）。
     */
    fun lines(item: VodItem): List<MacLine> {
        val froms = item.playFrom.split("$$$")
        val urls = item.playUrl.split("$$$")
        val lines = mutableListOf<MacLine>()
        froms.forEachIndexed { i, from ->
            val f = from.trim()
            if (f.isEmpty()) return@forEachIndexed
            if (i >= urls.size) return@forEachIndexed
            val eps = lineEpisodes(urls[i])
            if (eps.isEmpty()) return@forEachIndexed
            lines.add(MacLine(f, eps))
        }
        if (lines.isEmpty() && item.playUrl.isNotBlank()) {
            // v1052 part2 P2-23：兜底先按 $$$ 切段，每段各算一条无名线路——
            // 以前整串 playUrl 直接进 lineEpisodes，第二段起的地址会被拼进
            // 第一集的 URL 里（URL 含 $$$...），整条线路播不了。
            for (seg in item.playUrl.split("$$$")) {
                val eps = lineEpisodes(seg)
                if (eps.isNotEmpty()) lines.add(MacLine("", eps))
            }
        }
        return lines
    }

    /** 源站顺序第一条线路的选集（TVboxOSC 默认选第一条 flag） */
    fun bestEpisodes(item: VodItem): List<Ep> = lines(item).firstOrNull()?.eps ?: emptyList()

    /**
     * v1.0.85：跨线对集（纯函数，可单测；对照 TVBoxOS
     * findSameEpisodeIndex）——各线集数/命名不一致时按下标硬对会拿错集
     * 或空集、把线误判“没有播放地址”。先按集名精确匹配，再按集名里
     * 的数字匹配 epIndex，再退下标；单集线（电影正片）直接取唯一集；
     * epIndex 超出且无匹配返回 null（不夹到最后一集播错集）。
     */
    internal fun episodeForLine(line: MacLine, epIndex: Int, epName: String = ""): Ep? {
        if (line.eps.isEmpty()) return null
        if (line.eps.size == 1) return line.eps[0]
        val name = epName.trim()
        if (name.isNotEmpty()) {
            val currentEpisode = extractEpisodeNumber(name)
            var best: Ep? = null
            var bestScore = 0
            for (ep in line.eps) {
                val target = ep.name.trim()
                val score = when {
                    target.equals(name, ignoreCase = true) -> 100
                    currentEpisode != null && extractEpisodeNumber(target) == currentEpisode -> 80
                    currentEpisode == null && name.length >= 2 &&
                        target.lowercase().contains(name.lowercase()) -> 70
                    currentEpisode == null && target.length >= 2 &&
                        name.lowercase().contains(target.lowercase()) -> 60
                    else -> 0
                }
                if (score > bestScore) {
                    bestScore = score
                    best = ep
                }
            }
            if (best != null) return best
        }
        // v1.0.86：无匹配时按下标夹回有效范围（TVBoxOS
        // findSameEpisodeIndex 同款 fallback），不再返回 null 把整条线
        // 判成“没有播放地址”。v1.0.85 的“任意数字相等”会把
        // “2024 第2集 1080p”里的年份/清晰度误当集号，现只认集号位置。
        return line.eps[(epIndex - 1).coerceIn(0, line.eps.lastIndex)]
    }

    /**
     * v1.0.86：从集名抽集号（纯函数，可单测；逻辑对照 TVBoxOS
     * PlayFragment.extractEpisodeNumber，AGPL-3.0，只借判定口径）——
     * 先去掉括号内容、年份与清晰度/编码标记，再认“第N集/话/期、
     * EP N、E N、- N、. N、空格 N”；整名就是数字时认数字本身。
     * 抽不到返回 null，不拿年份/清晰度凑数。
     */
    internal fun extractEpisodeNumber(name: String): Int? {
        if (name.isBlank()) return null
        var text = name.replace(Regex("""\[[^\]]*]|\([^)]*\)|（[^）]*）|【[^】]*】"""), "")
        text = text.replace(Regex("""\b(?:19|20)\d{2}\b"""), "")
        text = text.lowercase().replace(
            Regex("""2160p|1080p|720p|480p|360p|4k|8k|h26[45]|x26[45]|mp4|m3u8"""),
            "",
        )
        Regex("""(?:第\s*(\d{1,4})\s*[集话期回]|ep\s*(\d{1,4})|\be\s*(\d{1,4})\b|[-.\s](\d{1,4})(?:\s|$))""")
            .find(text)?.let { m ->
                return m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }?.toIntOrNull()
            }
        val digits = text.trim()
        return if (digits.isNotEmpty() && digits.all { it.isDigit() }) digits.toIntOrNull() else null
    }

    // ---------- 播放地址解析（v1.0.7：按 TVboxOSC 的链路重写） ----------
    //
    // TVboxOSC 的链路（SiteApi.playerContent + Source.fetch + ParseJob）：
    //  - MacCMS 不另发请求：parse = Sniffer.isVideoFormat(集地址) &&
    //    站级 playUrl 为空 ? 0 : 1。本 App 站级 playUrl 恒为空，所以直链
    //    （m3u8/mp4/mkv/flv 等视频后缀，见 isVideoFormat）直接喂播放器，
    //    不预先验主列表；非直链才走解析。
    //  - 直链直接播是 TVboxOSC 的做法，也是流畅要求：v1.0.5 的 probeMaster
    //    每播一次多一次 8 秒超时的主列表请求，是“点播放等半天”的主因之一。
    //    死链不再播前判死，交给播放失败后的自动换线路/换源（attemptSwitch，
    //    比 TVboxOSC 只重播一次更积极，是 v1.0.6 已确认功能）；probeMaster
    //    只留给播放失败后的分片诊断（diagnoseSegments）。
    //  - 非直链的快路保留（/play/ 猜 index.m3u8、跟跳转、静态页面嗅探），
    //    再走 ParseJob 式竞合（resolveViaParses）；解析接口也没有或全失败，
    //    才报真实原因。内置不带任何解析接口地址（公开接口存活按周算，
    //    写死就是写死链），用户在我的 > 视频源 > 解析接口里自己加，
    //    或用 TVBox 格式 JSON 导入（parses 数组会存进来）。
    //  - Referer：TVboxOSC 的采集调用与直链播放都不带 Referer（只带站级
    //    header，本 App 的源没有站级 header），只有解析接口返回的 header
    //    里可能带 Referer。所以 ResolvedPlay.referer 只在解析结果里出现，
    //    直链的 referer 恒为空；旧的 refererFor（源站根地址作 Referer）已删。
    //  - 特殊协议按 Source.fetch：video: 去前缀后继续判定；magnet/thunder/
    //    ed2k 等需专用展开器，本 App 没有，直接报不支持（TVboxOSC 在详情
    //    时用 30 秒线程池并行展开 Thunder/YouTube 链接，本 App 未实现）。
    data class ResolvedPlay(
        val url: String,
        val referer: String = "",
        val note: String = "",
        /**
         * v1.0.15 阶段 6：播放器请求时要带的请求头（User-Agent / Referer /
         * Cookie 等，任务 §28）。直链取站点配置的 header；解析接口返回的
         * 取接口响应里的 header（接口返回的优先，站点配置的补位）。
         * 播放器（SysEngine）发首请求时带上；需要验证头的 HLS 还会经
         * LocalProxy 转发，让分片请求也带头（见 wrapForPlayer）。
         */
        val headers: Map<String, String> = emptyMap(),
        /**
         * v1.0.89：验活结论——true 已证实可播（竞速可立即胜出、可进
         * 缓存）；false 验活不确定（403/reset/超时等，未证实已死，
         * fail-open 交给播放器试，竞速里只作兜底、不进缓存）。
         */
        val verified: Boolean = true,
        /** v1.0.90：验活不确定时的原因（403/reset/超时…），决定要不要
         * 经本地代理带头试播（见 shouldForceProxy）；已验活时为空。 */
        val verifyReason: String = "",
        /** 无后缀的 HLS（内容是 #EXTM3U）：播放器按 mime 走 HLS、本地代理按列表改写。 */
        val hls: Boolean = false,
    ) {
        init {
            if (hls) HlsHints.mark(url)
        }
    }

    /** 无后缀 HLS 地址登记表（最近 256 条）：ExoEngine 设 mime、LocalProxy 判列表时查。 */
    internal object HlsHints {
        private val urls = object : LinkedHashMap<String, Boolean>() {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 256
        }

        fun mark(url: String) {
            if (url.isEmpty()) return
            synchronized(urls) { urls[url] = true }
        }

        fun has(url: String): Boolean = synchronized(urls) { urls.containsKey(url) }
    }

    /**
     * v1052 part2 P2-11：大小写不敏感的取头——BoxConfig 的 headerMap 保留配置
     * 原文大小写，配置里写小写 referer/cookie/user-agent 时，精确匹配的
     * headers["Referer"] 会静默丢头（Referer/UA 没有兜底）。
     */
    internal fun headerOf(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /**
     * v1.0.86：请求头大小写不敏感合并（纯函数，可单测）——override
     * 覆盖 base 的同名头（Referer/referer 只留一份，后者胜）；override
     * 值为空表示明确清掉 base 的同名头（蜘蛛返回空值时不再被丢弃后
     * 又把站级旧头带回去）。v1.0.85 用普通 map `+` 合并，大小写不同
     * 会同时留两份，播放器/代理取哪份全看遍历顺序。
     */
    internal fun mergeHeaders(
        base: Map<String, String>,
        override: Map<String, String>,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        fun put(key: String, value: String, clearEmpty: Boolean) {
            val k = key.trim()
            if (k.isEmpty()) return
            out.keys.removeAll { it.equals(k, ignoreCase = true) }
            if (value.isNotEmpty() || !clearEmpty) out[k] = value
        }
        base.forEach { (k, v) -> put(k, v, clearEmpty = true) }
        override.forEach { (k, v) -> put(k, v, clearEmpty = true) }
        return out
    }

    /**
     * v1052 part2 P2-04：验活失败原因分流——HTTP 4xx / 不是 m3u8 正文是真死链，
     * 传输异常（DNS 失败、超时、连接被拒）只是网络异常，未证实地址已死。
     * 网络异常时原样返回 "网络异常：…" 的原因（不拼“已失效”），DiagLog 的
     * 关键词回退才不会把它归到 DEAD_ADDRESS；真死链才拼 deadText。
     */
    internal fun linkFailureReason(deadText: String, aliveErr: String): String =
        if (aliveErr.startsWith("网络异常")) aliveErr else "$deadText：$aliveErr"

    /** v1.0.88：恢复 v1.0.83 的 /play/ 快路探针与结果验活。
     * 1.0.87 取消验活后，竞速里最快返回的死链/页面地址会抢先
     * 获胜并取消其它接口，表现为大多数源“解析了但播不了”。
     * 验活只读前 512 字节、5 秒封顶；请求带全部已合并 header，
     * 不因漏 Authorization/Origin 等头误杀防盗链直链。 */
    private fun verifyHeaders(url: String, headers: Map<String, String>): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["User-Agent"] = headerOf(headers, "User-Agent")?.takeIf { it.isNotEmpty() } ?: UA
        out["Accept"] = "*/*"
        headers.forEach { (k, v) ->
            if (v.isNotEmpty() && !k.equals("User-Agent", true) && !k.equals("Accept", true) &&
                !k.equals("Host", true) && !k.equals("Content-Length", true)
            ) out[k] = v
        }
        if (headerOf(out, "Cookie").isNullOrEmpty()) {
            val cookie = WebViewSniffer.cookieFor(url)
            if (cookie.isNotEmpty()) out["Cookie"] = cookie
        }
        return out
    }

    private fun headIsM3u8(url: String, headers: Map<String, String> = emptyMap()): Boolean {
        return try {
            val r = AppHttp.get(url, verifyHeaders(url, headers), 9_000, 64)
            if (r.code !in 200..299) return false
            val ct = (r.contentType ?: "").lowercase()
            val head = String(r.bytes, Charsets.UTF_8)
            ct.contains("mpegurl") || head.contains("#EXTM3U")
        } catch (_: Exception) {
            false
        }
    }

    /** v1.0.89：验活三态——只有 404/410 是确定失效；403 防盗链、
     * reset/PROTOCOL_ERROR、超时、5xx、非 m3u8 正文都只是不确定，
     * 不能判死（真机：虎牙 hym3u8 reset、华数 403 都被误判失效）。 */
    internal enum class VerifyVerdict { ALIVE, DEAD, UNCERTAIN }

    internal data class VerifyResult(
        val verdict: VerifyVerdict,
        val reason: String = "",
        /** 验活实际用且应传给播放器/代理的头（403 重试补的 Referer 在内）。 */
        val headers: Map<String, String> = emptyMap(),
    ) {
        val alive: Boolean get() = verdict == VerifyVerdict.ALIVE
        val dead: Boolean get() = verdict == VerifyVerdict.DEAD
    }

    /** v1.0.89：验活响应分类（纯函数，可单测）。 */
    internal fun classifyVerifyResponse(
        code: Int,
        isHls: Boolean,
        contentType: String?,
        head: String,
    ): VerifyResult = when {
        code == 404 || code == 410 ->
            VerifyResult(VerifyVerdict.DEAD, "直链 HTTP $code")
        code in 200..299 || code == 206 -> {
            // v1.0.116：非 HLS 地址返回 HTML 正文（登录/报错/落地页）
            // 不是媒体，不判已验活胜者；只判不确定交播放器/竞速，
            // 不判死（防盗链站也可能回 HTML 挑战页）。
            val ct = (contentType ?: "").lowercase()
            val headTrim = head.trimStart()
            val looksHtml = ct.contains("text/html") ||
                headTrim.startsWith("<!DOCTYPE", ignoreCase = true) ||
                headTrim.startsWith("<html", ignoreCase = true)
            if (!isHls && looksHtml) {
                VerifyResult(VerifyVerdict.UNCERTAIN, "直链返回的是网页正文（未证实已死）")
            } else if (isHls && !ct.contains("mpegurl") &&
                !head.contains("#EXTM3U")
            ) {
                VerifyResult(VerifyVerdict.UNCERTAIN, "直链返回的不是 m3u8 正文（未证实已死）")
            } else {
                VerifyResult(VerifyVerdict.ALIVE)
            }
        }
        else -> VerifyResult(VerifyVerdict.UNCERTAIN, "直链 HTTP $code（未证实已死）")
    }

    /** v1.0.89：是不是 HTTP/2 reset 类传输错误（纯函数）——是则降
     * HTTP/1.1 重试一次。 */
    internal fun isStreamResetError(message: String?): Boolean {
        val m = (message ?: "").lowercase()
        return "protocol_error" in m || "stream was reset" in m ||
            "connection reset" in m || "stream closed" in m
    }

    /** v1.0.89：403 重试的补头（纯函数）——没有 Referer 时用来源
     * 页/站源 origin 补 Referer + Origin；已有 Referer 原样返回。 */
    internal fun enrichHeadersFor403(
        headers: Map<String, String>,
        refererHint: String,
    ): Map<String, String> {
        if (!headerOf(headers, "Referer").isNullOrEmpty()) return headers
        val hint = refererHint.trim()
        if (hint.isEmpty()) return headers
        val origin = originOf(hint)
        if (origin.isEmpty()) return headers
        val out = LinkedHashMap(headers)
        out["Referer"] = "$origin/"
        if (headerOf(out, "Origin").isNullOrEmpty()) out["Origin"] = origin
        return out
    }

    internal data class VerifyFetchResp(val code: Int, val contentType: String?, val bytes: ByteArray)

    /**
     * v1.0.89：验活本体（fetch 可注入，单测模拟 403/reset）——
     * 首试带齐播放同款头；403 且能补 Referer 时带头重试一次；
     * reset/PROTOCOL_ERROR 时降 HTTP/1.1 重试一次；仍不确定就
     * UNCERTAIN 交回调用方 fail-open，不判死。
     */
    internal fun verifyDirectLinkWith(
        url: String,
        headers: Map<String, String>,
        refererHint: String,
        fetch: (String, Map<String, String>, Boolean, Int) -> VerifyFetchResp,
    ): VerifyResult {
        // v1.0.99：首试 1.5 秒、重试 1 秒（v1.0.93 是 3+2 秒）——
        // 向极简壳学习少层直达：验活只在竞速/静态兜底里防快而坏的
        // 候选抢先胜出，不确定 fail-open 交播放器；慢 CDN 验活超时
        // 只降为不确定候选、不判死，封顶缩短不伤成功率，只少等。
        fun attempt(h: Map<String, String>, http1: Boolean, timeoutMs: Int): VerifyResult = try {
            val r = fetch(url, h, http1, timeoutMs)
            classifyVerifyResponse(
                r.code,
                PageParser.mediaTypeOf(url) == "hls",
                r.contentType,
                String(r.bytes, Charsets.UTF_8),
            ).copy(headers = h)
        } catch (e: Exception) {
            VerifyResult(
                VerifyVerdict.UNCERTAIN,
                "网络异常：直链请求失败：${e.message}（未证实地址已死）",
                h,
            )
        }
        val first = attempt(headers, false, 1_500)
        if (first.verdict != VerifyVerdict.UNCERTAIN) return first
        // 403 防盗链：补 Referer/Origin 带头重试。
        if (first.reason.contains("HTTP 403") || first.reason.contains("HTTP 401")) {
            val enriched = enrichHeadersFor403(headers, refererHint)
            if (enriched != headers) {
                val second = attempt(enriched, false, 1_000)
                if (second.verdict != VerifyVerdict.UNCERTAIN) return second
                return second.copy(
                    reason = second.reason + "（已带 Referer 重试）",
                )
            }
        }
        // HTTP/2 reset：降 HTTP/1.1 重试。
        if (isStreamResetError(first.reason)) {
            val second = attempt(headers, true, 1_000)
            if (second.verdict != VerifyVerdict.UNCERTAIN) return second
            return second.copy(reason = second.reason + "（已降 HTTP/1.1 重试）")
        }
        return first
    }

    private fun verifyDirectLink(
        url: String,
        headers: Map<String, String> = emptyMap(),
        refererHint: String = "",
        callSlot: AtomicReference<Call?>? = null,
    ): VerifyResult = verifyDirectLinkWith(url, headers, refererHint) { u, h, http1, timeoutMs ->
        // v1.0.90：验活请求也进 callSlot——竞速败者被取消时 socket
        // 真断。v1.0.89 验活没挂槽位，取消协程后阻塞读还占着连接
        // 与带宽跑满 5 秒（重试再 5 秒），起播后还在抢网速。
        val r = AppHttp.get(
            u, verifyHeaders(u, h), timeoutMs, 512,
            range = "bytes=0-511", http1Only = http1, callSlot = callSlot,
        )
        VerifyFetchResp(r.code, r.contentType, r.bytes)
    }

    /**
     * v1.0.7：probeMaster 不再用于播前验链（TVboxOSC 直链直接喂播放器，
     * 见 resolvePlayUrlDetailed），只留给播放失败后的分片诊断
     * （diagnoseSegments）：主列表 200 不等于能播——分片在 kkzycdn.com:65
     * 这种非常规端口 + 境外 CDN 上，用户手机跑透明代理时可能被拦，
     * 表现就是“主列表 200、画面一直转圈”。只在失败后调一次，不要每个
     * 地址都调。返回三元：HTTP 码 / 是不是 m3u8 正文 / 失败原因。
     * v1.0.88：播前验活已按 v1.0.83 恢复（见 verifyDirectLink），
     * probeMaster 仍只做失败后诊断。
     */
    fun probeMaster(
        url: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = 8_000,
    ): Triple<Int, Boolean, String> {
        // v1.0.38：改走 AppHttp 共享单例。只读前 512 字节、8 秒超时不变。
        return try {
            // v1.0.101：完整头（Origin/Authorization 等也带），与
            // 播放同款，不因诊断漏头误报主列表异常。
            val reqHeaders = verifyHeaders(url, headers)
            val r = AppHttp.get(url, reqHeaders, timeoutMs, 512)
            val code = r.code
            if (code !in 200..299) return Triple(code, false, "主列表 HTTP $code")
            val ct = (r.contentType ?: "").lowercase()
            val head = String(r.bytes, Charsets.UTF_8)
            val isM3u8 = ct.contains("mpegurl") || head.contains("#EXTM3U")
            Triple(code, isM3u8, if (isM3u8) "" else "主列表不是 m3u8 正文")
        } catch (e: Exception) {
            // 传输异常不算地址已死。
            Triple(-1, false, "网络异常：主列表请求失败：${e.message}（未证实地址已死）")
        }
    }

    /** 带失败原因的解析结果：play 为 null 时 reason 一定非空，调用方照实显示/记录。
     * candidates：其它已验活直链（不含 play.url），播放器失败
     * 重试阶梯第一步用；静态页面嗅探兜底会填它。 */
    data class ResolveOutcome(
        val play: ResolvedPlay?,
        val reason: String,
        val candidates: List<String> = emptyList(),
    )

    /**
     * v1.0.77：TVBoxOS SourceBean.getPlayTimeoutSeconds 的等价实现——
     * 源配置 timeout（秒）夹在 5–60 之间；未配置（<=0）默认 15 秒。
     * 取播放地址（蜘蛛 playerContent）与解析总超时都按它算。
     */
    fun playTimeoutSeconds(timeout: Int): Int =
        if (timeout > 0) timeout.coerceIn(5, 60) else 15

    /**
     * v1.0.88：恢复 v1.0.83 的接口集合口径。1.0.87 的
     * aggregateParses 只要有一条 ext.flag 点名当前线路，就把
     * flags 为空的通用接口全部排除，且只聚合 type 0/1；配置里
     * 一条点名接口失效或以 type 2/3 为主时整线失败。这里回到
     * matchesFlag：不限线路的与点名对上的都参加，type 2/3 真
     * 地址串联接口也参加竞速。元解析器只负责展开，不收窄集合。
     */
    internal fun aggregateParses(
        all: List<ParseEndpoint>,
        flag: String,
        types: Set<Int>,
        ignoreFlag: Boolean = false,
    ): List<ParseEndpoint> {
        val out = LinkedHashMap<String, ParseEndpoint>()
        for (ep in all) {
            if (ep.type in types && (ignoreFlag || ep.matchesFlag(flag))) {
                out.putIfAbsent("${ep.type}|${ep.name}|${ep.url}", ep)
            }
        }
        return out.values.toList()
    }

    internal fun expandMetaParses(
        selected: List<ParseEndpoint>,
        all: List<ParseEndpoint>,
        flag: String,
        ignoreFlag: Boolean = false,
    ): List<ParseEndpoint> {
        val out = LinkedHashMap<String, ParseEndpoint>()
        fun add(ep: ParseEndpoint) {
            out.putIfAbsent("${ep.type}|${ep.name}|${ep.url}", ep)
        }
        for (ep in selected) {
            val literal = ep.url.trim()
            val expanded = when {
                ep.type == 2 && (literal.equals("Parallel", true) || literal.equals("Sequence", true)) ->
                    aggregateParses(all, flag, setOf(1), ignoreFlag)
                ep.type == 3 && literal.equals("Demo", true) ->
                    aggregateParses(all, flag, setOf(1), ignoreFlag)
                ep.type == 3 && literal.equals("Web", true) ->
                    aggregateParses(all, flag, setOf(0), ignoreFlag)
                // 超级解析展开全部适用接口（含 type 2/3 串联），
                // 不再只剩 type 0/1。
                ep.type == 4 -> aggregateParses(all, flag, setOf(0, 1, 2, 3), ignoreFlag)
                else -> null
            }
            if (expanded.isNullOrEmpty()) add(ep) else expanded.forEach(::add)
        }
        return out.values.toList()
    }

    /**
     * v1.0.89：解析接口分两档（纯函数，可单测）——flag 匹配的优先
     * 竞速；flag 不匹配的不再全跳过没兜底，作第二档兜底竞速
     * （真机：hyyun 线路下十几个平台 flag 接口全被跳过，只剩嗅探）。
     * 返回（优先档， 兜底档）。
     */
    internal fun planParseStages(
        parses: List<ParseEndpoint>,
        flag: String,
    ): Pair<List<ParseEndpoint>, List<ParseEndpoint>> =
        parses.partition { it.matchesFlag(flag) }

    /**
     * v1.0.88：恢复 v1.0.83 的 playUrl 接口选择。
     * - playUrl 为空返回 null：调用方用全部配置接口竞速；
     * - json: 只选内联 type 1；parse: 只选同名接口；
     * - parse: 找不到返回空表：调用方回退全部接口；
     * - 普通 playUrl 只选 type 0 前缀（URL 编码拼接，1.0.83 口径）。
     * 指令选定后 resolveViaParses 仍并行加通用嗅探、全败静态兜底，
     * 指令接口失效不再整线判死。顶层 flags 不再作准入门：
     * 老用户未重导入时 vipFlags 为空、Mac 线路名也不在 VIP flag
     * 表里，1.0.87 因此把大多数非直链线挡在配置接口之外。
     */
    fun selectParsesForPlayUrl(playUrl: String, parses: List<ParseEndpoint>): List<ParseEndpoint>? {
        val p = playUrl.trim()
        if (p.isEmpty()) return null
        if (p.startsWith("json:")) {
            val api = p.removePrefix("json:").trim()
            if (api.isEmpty()) return null
            return listOf(ParseEndpoint(name = "json: 内联接口", url = api, type = 1))
        }
        if (p.startsWith("parse:")) {
            val name = p.removePrefix("parse:").trim()
            val found = parses.firstOrNull { it.name == name }
            return if (found != null) listOf(found) else emptyList()
        }
        // v1.0.101 P1-3：appendRaw 接通——站级 playUrl 前缀按
        // TVBoxOS/FongMi 原样拼接（playUrl + url），不做 URL 编码；
        // 以前字段恒 false 且调用点不传，等于死代码。
        return listOf(
            ParseEndpoint(name = "站级解析", url = p, type = 0, appendRaw = true, fromPlayUrl = true),
        )
    }

    /**
     * TVboxOSC Sniffer.isVideoFormat 的逐行移植（不含 RuleConfig 的站规则，
     * 本 App 没有那套规则配置）：含 url=http / v=http / .html 的不是视频；
     * 否则按后缀正则判定（m3u8/mp4/mkv/flv/mpd 等，允许 ?/# 后缀；
     * video/tos 与 rtmps 也算）。这是 playerContent 里 parse=0/1 的分界。
     */
    private val SNIFFER_RE = Regex(
        """^https?://[^\s?#]+\.(?:m3u8|mp4|mkv|flv|mp3|m4a|aac|mpd|avi|rm|rmvb|wmv|mpg|mpeg|mov|webm|m4v|ts|wav|flac|ogg|opus)(?:[?#][^\s]*)?$|^https?://.*?video/tos[^\s]*$|^rtmps?://[^\s]+$""",
        RegexOption.IGNORE_CASE,
    )

    fun isVideoFormat(url: String): Boolean {
        val lower = url.lowercase()
        if (lower.contains("url=http") || lower.contains("v=http") || lower.contains(".html")) return false
        return SNIFFER_RE.containsMatchIn(url)
    }

    /**
     * TVboxOSC SiteApi.playerContent（type<=2 的 MacCMS）+ ParseJob 的
     * Kotlin 等价实现，见文件头注释的链路说明。sourceApi 只留作兼容（站级
     * playUrl 恒为空，不参与判定）。
     *
     * v1.0.15 阶段 6（任务 §27–28）：headers 是站点配置里的 header
     * （User-Agent / Referer / Cookie 等），直链验活、跳转跟随、解析
     * 接口请求、嗅探都带上；onStep 是解析进度回调（调用方在主线程更新
     * 提示，如“正在用解析接口「XX」解析…”）。链路顺序见 resolveViaParses。
     */
    suspend fun resolvePlayUrlDetailed(
        rawUrl: String,
        sourceApi: String,
        parses: List<ParseEndpoint> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        onStep: ((String) -> Unit)? = null,
        // v1.0.23：线路 flag（MacLine.from，如 "mgtv"）——parses 按 flag
        // 匹配，只试 flag 对得上的解析接口；空 flag 时带 flag 限制的接口跳过。
        flag: String = "",
        // v1.0.77：解析接口侧 playUrl（蜘蛛 playerContent 的 playUrl /
        // 站级 playUrl）——见 selectParsesForPlayUrl；空表示无覆盖。
        playUrl: String = "",
        // v1.0.77：源配置的取播放地址超时（秒，见 playTimeoutSeconds；
        // 默认 15）——解析总超时按 max(20 秒, 超时+1 秒) 算。
        playTimeoutSec: Int = 15,
        // 嗅探点击脚本/选择器（站级/蜘蛛 click）。
        click: String = "",
        directHint: Boolean = false,
    ): ResolveOutcome =
        withContext(Dispatchers.IO) {
            // v1.0.75：入口先规整再校验（相对地址/协议相对地址按 sourceApi
            // 补全、空格转义），规整完仍无效才报“地址无效”；原因里带原地址
            // （截 120 字），下次再失败一眼能看到到底是什么地址。
            val url = PageParser.normalizePlayUrl(rawUrl, sourceApi)
            if (url.isEmpty()) {
                return@withContext ResolveOutcome(null, "地址无效或指向内网/本机")
            }
            // Source.fetch 的协议分支：video: 去前缀后继续判定；磁力/Thunder/
            // ed2k 等需专用展开器，本 App 没有，直接报不支持。
            val scheme = url.substringBefore(":", "").lowercase()
            if (scheme == "video") {
                // v1052 part2 P2-24：去前缀要去掉 "video:" 本身——以前用
                // substringAfter("://") 取第一个 "://"，video:https://… 会被
                // 切成 cdn/…（https:// 里的 :// 被当成了分隔符）。
                val inner = url.removePrefix("video:").removePrefix("//")
                if (inner.isEmpty()) return@withContext ResolveOutcome(null, "video: 地址为空")
                return@withContext resolvePlayUrlDetailed(
                    inner, sourceApi, parses, headers, onStep, flag,
                    playUrl = playUrl, playTimeoutSec = playTimeoutSec, click = click,
                    directHint = directHint,
                )
            }
            // v1.0.108：磁力/.torrent 走 BT 引擎边下边播，本机流地址喂播放器
            if (scheme == "magnet" || ThunderLink.classify(url) == ThunderLink.Kind.TORRENT) {
                return@withContext try {
                    onStep?.invoke("磁力边下边播，获取种子信息…")
                    ResolveOutcome(ResolvedPlay(BtEngine.streamUrlFor(url), "", "磁力", headers), "")
                } catch (e: Exception) {
                    ResolveOutcome(null, e.message ?: "磁力播放失败")
                }
            }
            if (scheme in setOf("thunder", "ed2k", "strm", "tvbus", "push", "force")) {
                return@withContext ResolveOutcome(null, "暂不支持 $scheme 协议（需专用展开器）")
            }
            // v1.0.85：proxy:// 是蜘蛛/解析返回的本机代理指令（TVBoxOS
            // normalizePlayerResult 转本机代理）——以前落到 validRemoteUrl
            // 被判“地址无效”，整条线判死。目标合法就经 LocalProxy 转发。
            if (scheme == "proxy") {
                val target = url.removePrefix("proxy://").trim()
                // v1.0.98：proxy:// 后面是蜘蛛写死的本机代理地址时，
                // 改写到实际端口直给播放器，不当内网地址判死。
                (if (LocalProxy.isLocalProxyAddress(target)) {
                    LocalProxy.rewriteLocalProxyUrl(target, LocalProxy.ensureRunning())
                } else {
                    null
                })
                    ?.let {
                        return@withContext ResolveOutcome(
                            ResolvedPlay(it, "", "本机代理", headers), "",
                        )
                    }
                if (!PageParser.validRemoteUrl(target)) {
                    return@withContext ResolveOutcome(null, "代理地址无效：${PageParser.reasonUrlSnippet(rawUrl)}")
                }
                return@withContext try {
                    ResolveOutcome(
                        ResolvedPlay(LocalProxy.urlFor(target, headers), "", "代理转发", headers), "",
                    )
                } catch (e: Exception) {
                    ResolveOutcome(null, "代理转发启动失败：${e.message}")
                }
            }
            // v1.0.98：蜘蛛直接返回写死的本机代理地址
            // （127.0.0.1:9978/proxy?do=...）时改写到实际端口
            // 直给播放器，不当内网地址判死（整合 QiyingBox v0.7
            // 固定端口约定思路）。
            (if (LocalProxy.isLocalProxyAddress(url)) {
                LocalProxy.rewriteLocalProxyUrl(url, LocalProxy.ensureRunning())
            } else {
                null
            })?.let {
                return@withContext ResolveOutcome(
                    ResolvedPlay(it, "", "本机代理", headers), "",
                )
            }
            // v1.0.106：自家 LocalProxy 地址直喂播放器，不进解析竞速、
            // 不被内网拦截误杀。
            if (LocalProxy.isProxyUrlShape(url)) {
                return@withContext ResolveOutcome(
                    ResolvedPlay(url, "", "本机代理", headers), "",
                )
            }
            if (!PageParser.validRemoteUrl(url)) {
                // v1.0.107：非 URL 加密 token（蜘蛛返回长串）先走解析
                // 接口尝试，失败归“加密地址解析失败”不贴整串；真内网
                // 地址仍按内网拦截文案。
                val looksToken = !url.contains("://") && url.length >= 24 &&
                    url.none { it.isWhitespace() }
                if (looksToken) {
                    if (parses.isNotEmpty()) {
                        val pr = resolveViaParses(
                            url, parses, headers, onStep, flag,
                            playTimeoutSec = playTimeoutSec, click = click,
                        )
                        if (pr.play != null) return@withContext pr
                    }
                    return@withContext ResolveOutcome(
                        null, "蜘蛛返回加密地址、解析失败，可换其他线路",
                    )
                }
                return@withContext ResolveOutcome(
                    null,
                    "地址无效或指向内网/本机（原地址：${PageParser.reasonUrlSnippet(rawUrl)}）",
                )
            }
            // v1.0.88 回滚基线：顶层 flags 不再决定能不能用配置
            // 解析接口。1.0.87 用顶层 flags 作准入门，老用户未重导入
            // 时 vipFlags 为空、Mac 线路名也不在 VIP flag 表里，大多数
            // 非直链线只剩单嗅探。恢复 v1.0.83 成功路径：视频格式直链
            // 验活后播；非直链走 /play/、/share/ 快路，再全部适用接口
            // + 通用嗅探并行竞速，全败静态嗅探兜底。竞速胜者取消败者
            // 立即返回，总时限与单线硬超时防卡死，不串行叠满。
            // v1.0.97：缓存上下文带源标识——同一原始地址在不同源下
            // 解析结果/请求头可能不同，只按 playUrl/flag/click 命中
            // 会把旧源结果串给手动换到的新源，看着像没换。
            val cacheContext = resolveCacheContext(
                sourceApi, playUrl, flag, click, directHint, parses,
            )
            val cleanHeaders = mergeHeaders(emptyMap(), headers)
            // v1.0.96：无后缀直链只发一次内容探测请求，探测响应同时
            // 当验活结果用。v1.0.95 先 sniffMediaKind（4 秒）再
            // verifyDirectLink（3+2 秒）串行请求同一地址，慢源起播前
            // 白等数秒、还多占一倍连接。探测 2xx 且是媒体＝已验活；
            // 404/410＝判死；403/超时等不确定直接 fail-open 交播放器，
            // 不再第二轮验活叠等。HTML/JSON 正文才落回解析链。
            if (!isVideoFormat(url) && directHint) {
                resolveCacheGet(url, cleanHeaders, cacheContext)?.let { return@withContext ResolveOutcome(it, "") }
                val probe = probeMediaKind(url, cleanHeaders, sourceApi)
                when (probe.kind) {
                    MediaKind.MEDIA, MediaKind.HLS -> {
                        val playHeaders = mergeHeaders(cleanHeaders, probe.headers)
                        return@withContext cachedResolve(
                            url,
                            ResolvedPlay(
                                url, headerOf(playHeaders, "Referer").orEmpty(),
                                "直链（已验活）", playHeaders, hls = probe.kind == MediaKind.HLS,
                            ),
                            cleanHeaders,
                            cacheContext,
                        )
                    }
                    MediaKind.UNKNOWN -> {
                        if (probe.code == 404 || probe.code == 410) {
                            return@withContext ResolveOutcome(
                                null, linkFailureReason("直链已失效", probe.reason),
                            )
                        }
                        val playHeaders = mergeHeaders(cleanHeaders, probe.headers)
                        return@withContext ResolveOutcome(
                            wrapForPlayer(
                                ResolvedPlay(
                                    url, headerOf(playHeaders, "Referer").orEmpty(),
                                    "直链（验活不确定，先试播）", playHeaders,
                                    verified = false, verifyReason = probe.reason,
                                ),
                            ),
                            "",
                        )
                    }
                    MediaKind.NOT_MEDIA -> Unit // 落回下方解析链
                }
            }
            if (isVideoFormat(url)) {
                resolveCacheGet(url, cleanHeaders, cacheContext)?.let { return@withContext ResolveOutcome(it, "") }
                // v1.0.99：视频格式直链零串行验活、直喂播放器——对照
                // QiyingBox 极简壳与 FongMi/TVBoxOS：详情给的直链不做
                // 播前请求，播放器自己请求播放列表，验活是同一地址的
                // 重复请求（首试 1.5 秒、403/reset 再重试 1 秒），每集
                // 起播前白等一个 RTT 起步、慢源等满封顶。死链由播放器
                // 硬错误触发换线阶梯（见 PlayerScreen onError），与
                // 极简壳“错误才兜底”同口径；防盗链敏感头仍经
                // wrapForPlayer 走本地代理带头。未验活不进缓存（解析
                // 本身零请求，不需要缓存）。竞速候选的验活保留（防快
                // 而坏的接口抢先胜出），只封顶缩短，见 verifyDirectLinkWith。
                return@withContext ResolveOutcome(
                    wrapForPlayer(
                        ResolvedPlay(
                            url, headerOf(cleanHeaders, "Referer").orEmpty(),
                            "直链", cleanHeaders, verified = false,
                        ),
                    ),
                    "",
                )
            }
            resolveCacheGet(url, cleanHeaders, cacheContext)?.let { return@withContext ResolveOutcome(it, "") }
            val selectedParses = selectParsesForPlayUrl(playUrl, parses)
            val parsesToUse = when {
                selectedParses == null -> parses
                selectedParses.isEmpty() -> parses
                else -> selectedParses
            }
            // v1.0.120：/play/、/share/ 快路与解析竞速并行、先出可播
            // 地址先播、败者取消——旧逻辑快路串行在前（/share/ 跟
            // 跳转封顶 9 秒、/play/ 两次探测），慢快路把解析接口+
            // 嗅探整轮堵在后面，起播白等。快路结果口径不变（猜
            // index.m3u8 仍先 headIsM3u8 证实、跳转后仍须视频格式/
            // mpegurl），解析竞速的验活/宽限/广告过滤不变；只是
            // 谁先拿到可播地址谁赢，总等待取两者较短者而非相加。
            // 无快路形态时与旧逻辑完全一致（单跑解析竞速）。
            val parseTask: suspend () -> ResolveOutcome = {
                val pr = resolveViaParses(
                    url, parsesToUse, cleanHeaders, onStep, flag,
                    playTimeoutSec = playTimeoutSec, click = click,
                    allParses = parses,
                )
                if (pr.play != null) {
                    // v1.0.89：验活不确定的 HLS 经本地代理带头转发
                    // 试播；未验活结果不进缓存（v1.0.88 口径）。
                    val final = wrapForPlayer(pr.play)
                    if (pr.play.verified) {
                        resolveCachePut(url, pr.play, cleanHeaders, cacheContext)
                    }
                    ResolveOutcome(final, "", pr.candidates)
                } else {
                    pr
                }
            }
            if (!url.contains("/play/") && !url.contains("/share/")) {
                return@withContext parseTask()
            }
            val reasons = mutableListOf<String>()
            val winner = coroutineScope {
                firstPlayOutcome(
                    listOf(
                        async { fastPathResolve(url, cleanHeaders, cacheContext) },
                        async { parseTask() },
                    ),
                    reasons,
                )
            }
            winner ?: ResolveOutcome(null, reasons.distinct().joinToString("；"))
        }

    /**
     * v1.0.120：快路（/play/ 猜 index.m3u8、/share/ 跟跳转）本体，
     * 从 resolvePlayUrlDetailed 串行段原样抽出供并行竞速；判定口径
     * 与 v1.0.83 快路一致，失败只回原因不判死整线（解析竞速还在跑）。
     */
    private fun fastPathResolve(
        url: String,
        cleanHeaders: Map<String, String>,
        cacheContext: String,
    ): ResolveOutcome {
        var lastReason = ""
        // v1.0.83 快路：/play/ 页猜 index.m3u8 或本身就是 m3u8。
        if (url.contains("/play/")) {
            val cand = url.trimEnd('/') + "/index.m3u8"
            if (headIsM3u8(cand, cleanHeaders)) {
                return cachedResolve(
                    url,
                    ResolvedPlay(cand, headerOf(cleanHeaders, "Referer").orEmpty(), "播放页 index.m3u8", cleanHeaders),
                    cleanHeaders,
                    cacheContext,
                )
            }
            val (code, isM3u8, err) = probeMaster(url, cleanHeaders)
            if (code in 200..299 && isM3u8) {
                return cachedResolve(
                    url,
                    ResolvedPlay(url, headerOf(cleanHeaders, "Referer").orEmpty(), "播放页本身就是 m3u8", cleanHeaders),
                    cleanHeaders,
                    cacheContext,
                )
            } else {
                lastReason = "播放页 $err"
            }
        }
        // v1.0.83 快路：/share/ 短链跟跳转到直链/m3u8。
        if (url.contains("/share/")) try {
            val reqHeaders = verifyHeaders(url, cleanHeaders)
            val r = AppHttp.get(url, reqHeaders, 9_000, 64)
            val code = r.code
            val finalUrl = r.finalUrl
            val ct = (r.contentType ?: "").lowercase()
            if (code in 200..299 && isVideoFormat(finalUrl)) {
                return cachedResolve(
                    url,
                    ResolvedPlay(finalUrl, headerOf(cleanHeaders, "Referer").orEmpty(), "跳转后直链", cleanHeaders),
                    cleanHeaders,
                    cacheContext,
                )
            } else if (code in 400..499) {
                lastReason = "短链 HTTP $code（已失效）"
            } else if (ct.contains("mpegurl")) {
                return cachedResolve(
                    url,
                    ResolvedPlay(finalUrl, headerOf(cleanHeaders, "Referer").orEmpty(), "跳转后 m3u8", cleanHeaders),
                    cleanHeaders,
                    cacheContext,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        return ResolveOutcome(null, lastReason)
    }

    /**
     * v1.0.120：并行任务先出可播地址先赢（可单测）——任一任务先
     * 返回 play 非空即胜出并取消其余任务；先返回失败的只记原因、
     * 继续等其余任务；全部失败返回 null，原因进 reasons。手动
     * 换线/换集取消外层时 finally 一并取消在途任务，不留后台抢网。
     */
    internal suspend fun firstPlayOutcome(
        tasks: List<Deferred<ResolveOutcome>>,
        reasons: MutableList<String>,
    ): ResolveOutcome? {
        val pending = tasks.toMutableList()
        try {
            while (pending.isNotEmpty()) {
                val done = select<Deferred<ResolveOutcome>> {
                    pending.forEach { d -> d.onAwait { d } }
                }
                pending.remove(done)
                val r = done.await()
                if (r.play != null) return r
                if (r.reason.isNotEmpty()) reasons.add(r.reason)
            }
            return null
        } finally {
            pending.forEach { it.cancel() }
        }
    }

    internal enum class MediaKind { MEDIA, HLS, NOT_MEDIA, UNKNOWN }

    /**
     * 无后缀地址按响应内容判断是不是媒体（蜘蛛 parse=0 的直链常是
     * /play?id=、.php、带签名的无后缀地址）：看 Content-Type 与前 512 字节
     * （#EXTM3U / ftyp / EBML / FLV）。HTML/JSON 正文才判 NOT_MEDIA；
     * 403/超时等拿不到正文判 UNKNOWN，交给播放器试。
     */
    /** v1.0.96：内容探测结果——一次请求同时给出媒体类型与验活结论，
     * 调用方不再对同一地址串行发第二轮验活请求。 */
    internal data class MediaProbe(
        val kind: MediaKind,
        val code: Int = -1,
        val reason: String = "",
        val headers: Map<String, String> = emptyMap(),
    )

    /** 探测本体（fetch 可注入，单测计数请求次数）。 */
    internal fun probeMediaKindWith(
        url: String,
        headers: Map<String, String>,
        refererHint: String,
        fetch: (String, Map<String, String>, Int) -> VerifyFetchResp,
    ): MediaProbe {
        val h = enrichHeadersFor403(verifyHeaders(url, headers), refererHint)
        return try {
            // 与验活首试同为 3 秒：探测只是读前 512 字节，等满 4 秒
            // 纯拖起播（v1.0.95 口径）。
            val r = fetch(url, h, 3_000)
            if (r.code !in 200..299) {
                return MediaProbe(MediaKind.UNKNOWN, r.code, "直链 HTTP ${r.code}（未证实已死）", h)
            }
            val ct = (r.contentType ?: "").lowercase()
            val b = r.bytes
            val head = String(b, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
            val kind = when {
                head.startsWith("#EXTM3U") || ct.contains("mpegurl") -> MediaKind.HLS
                ct.startsWith("video/") || ct.startsWith("audio/") -> MediaKind.MEDIA
                b.size >= 8 && String(b.copyOfRange(4, 8), Charsets.US_ASCII) == "ftyp" -> MediaKind.MEDIA
                b.size >= 4 && b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() &&
                    b[2] == 0xDF.toByte() && b[3] == 0xA3.toByte() -> MediaKind.MEDIA
                b.size >= 3 && b[0] == 'F'.code.toByte() && b[1] == 'L'.code.toByte() &&
                    b[2] == 'V'.code.toByte() -> MediaKind.MEDIA
                ct.startsWith("text/") || ct.contains("json") || ct.contains("html") -> MediaKind.NOT_MEDIA
                head.startsWith("<") || head.startsWith("{") || head.startsWith("[") -> MediaKind.NOT_MEDIA
                else -> MediaKind.UNKNOWN
            }
            MediaProbe(
                kind, r.code,
                if (kind == MediaKind.UNKNOWN) "直链返回内容无法识别（未证实已死）" else "",
                h,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            MediaProbe(
                MediaKind.UNKNOWN, -1,
                "网络异常：直链请求失败：${e.message}（未证实地址已死）", h,
            )
        }
    }

    internal fun probeMediaKind(
        url: String,
        headers: Map<String, String>,
        refererHint: String = "",
        callSlot: AtomicReference<Call?>? = null,
    ): MediaProbe = probeMediaKindWith(url, headers, refererHint) { u, h, timeoutMs ->
        // 进 callSlot：竞速败者被取消时 socket 真断，不占带宽跑满。
        val r = AppHttp.get(u, h, timeoutMs, 512, range = "bytes=0-511", callSlot = callSlot)
        VerifyFetchResp(r.code, r.contentType, r.bytes)
    }

    internal fun sniffMediaKind(
        url: String,
        headers: Map<String, String>,
        refererHint: String = "",
    ): MediaKind = probeMediaKind(url, headers, refererHint).kind

    /**
     * v1.0.77：重试阶梯第一步——试一条嗅探到的直链：是视频格式且验活
     * 通过就按 wrapForPlayer 规则包好返回；否则返回 null（调用方试
     * 下一条）。不走完整解析链（直链不需要再解析）。
     */
    internal suspend fun trySniffedCandidate(
        url: String,
        headers: Map<String, String>,
        // v1.0.100：嗅探靠内容认出的无后缀 HLS（WebViewSniffResult.hls）
        // 后缀判定不过，但已是媒体，放行验活并标 hls 给播放器/代理。
        hlsHint: Boolean = false,
    ): ResolvedPlay? =
        withContext(Dispatchers.IO) {
            if (!isVideoFormat(url) && !hlsHint) return@withContext null
            val verify = verifyDirectLink(url, headers)
            if (verify.dead) return@withContext null
            val playHeaders = mergeHeaders(headers, verify.headers)
            wrapForPlayer(
                ResolvedPlay(
                    url, headerOf(playHeaders, "Referer").orEmpty(),
                    "嗅探到的直链", playHeaders, verified = verify.alive,
                    verifyReason = verify.reason, hls = hlsHint,
                ),
            )
        }

    /**
     * v1.0.15 阶段 6：需要验证头（Referer / Cookie）的 HLS 走本机代理转发
     * （见 LocalProxy）：系统播放器只在 setDataSource 时带一次请求头，
     * HLS 分片是播放器内部另起的请求、不带自定义头，防盗链的源会 403；
     * 代理在服务端带头取流，并把 m3u8 里的分片地址也改写成代理地址，
     * 分片请求同样带头。mp4 不走代理（单请求 + Range，播放器自带请求头
     * 就够了）；代理起不来就直连（至少首请求带头），不因此判死刑。
     */
    /**
     * v1.0.86：HLS 是否需要本机代理带头（纯函数，可单测）——只有
     * Referer/Cookie/Authorization/Origin 这类防盗链头才 wrap。
     * v1.0.85 把“自定义 UA”也算进去，蜘蛛只要返回一个浏览器 UA，
     * 以前直连的 HLS 就被改道本机代理，签名分片/跳转/跨域 key 任一
     * 环节对不上就黑屏；UA 单独防盗链的站由播放失败后自动切 Exo
     * （Exo 分片请求带全头）兜底，不再为它改道全部直链。
     */
    internal fun shouldWrapHls(play: ResolvedPlay): Boolean {
        if (PageParser.mediaTypeOf(play.url) != "hls" && !play.hls) return false
        return play.referer.isNotEmpty() ||
            headerOf(play.headers, "Referer").orEmpty().isNotEmpty() ||
            headerOf(play.headers, "Cookie").orEmpty().isNotEmpty() ||
            headerOf(play.headers, "Authorization").orEmpty().isNotEmpty() ||
            headerOf(play.headers, "Origin").orEmpty().isNotEmpty() ||
            // v1.0.89：播放地址本身带账号密码（userinfo）同样要代理
            // 带头——分片地址多半不带 userinfo，系统播放器分片请求
            // 不带 Basic 会 401。
            AppHttp.basicAuthHeaderValue(play.url) != null
    }

    /**
     * v1.0.90：验活不确定时是否强制本地代理（纯函数，可单测）。
     * 对照 FongMi/TVBoxOS：解析结果带头直喂播放器、不用本地代理；
     * v1.0.89 把全部不确定 HLS（reset/超时/5xx 也算）强制改道
     * 本地代理，分片多一跳本地转发拖慢播放。只剩 403/401 防盗链
     * 类不确定才强制代理带头；敏感头/userinfo 仍走 shouldWrapHls。
     */
    internal fun shouldForceProxy(play: ResolvedPlay): Boolean =
        !play.verified &&
            (PageParser.mediaTypeOf(play.url) == "hls" || play.hls) &&
            (play.verifyReason.contains("HTTP 403") || play.verifyReason.contains("HTTP 401"))

    private fun wrapForPlayer(play: ResolvedPlay): ResolvedPlay {
        if (!shouldForceProxy(play) && !shouldWrapHls(play)) return play
        return try {
            // v1.0.89：userinfo 的 Basic 种进代理会话头，分片请求也带。
            val proxyHeaders = AppHttp.withUserInfoAuth(
                mergeHeaders(play.headers, emptyMap()), play.url,
            ).toMutableMap()
            if (play.referer.isNotEmpty()) {
                proxyHeaders.keys.removeAll { it.equals("Referer", true) }
                proxyHeaders["Referer"] = play.referer
            }
            val proxyUrl = LocalProxy.urlFor(play.url, proxyHeaders)
            play.copy(url = proxyUrl, note = play.note + "（经本地代理转发）")
        } catch (_: Exception) {
            play
        }
    }

    // ---------- parses 解析接口兜底（v1.0.6，TVBox 做法） ----------

    /**
     * TVBox 配置里的 parses 一条：名字 + 解析接口地址（后面拼待解析 URL）+
     * 类型 + 适用线路 flag。
     *
     * type（TVBoxOSC Parse.type，自己实现、不搬代码）：0=Web 嗅探（把
     * 接口地址 + 待解析地址放进 WebView 嗅探）、1=JSON（默认）、
     * 2=jsonExtend（url=Parallel/Sequence 时聚合全部 type 1；url 是
     * 真地址时第一级返回非视频地址再串联一级）、3=jsonMix
     * （url=Demo/Web 时聚合 type 1/type 0；真地址时 WebView 嗅探
     * 第一级返回地址）、4=超级解析（type 1+type 0 聚合）；
     * 不在 0..4 的值按 1 算。
     * flags：配置 ext 里的 flag/flags 字段（{"flag": ["youku"]}、
     * {"flags": [...]} 或裸数组/裸字符串）；空表示不限线路。
     * matchesFlag：不限全试；有限制时 flag 必须在列（忽略大小写）；
     * flag 为空且有限制时跳过（不知道是哪条线路，不敢乱试）。
     */
    data class ParseEndpoint(
        val name: String,
        val url: String,
        val type: Int = 1,
        val flags: List<String> = emptyList(),
        // v1.0.86：parses[].ext.header / ext.click（及顶层 header/click
        // 变体）以前导入时全丢，带头的 JSON 接口请求必 403、需要点击
        // 的 Web 接口嗅不到。header 是请求解析接口时带的头，click 是
        // Web 嗅探时执行的点击脚本/选择器。
        val header: Map<String, String> = emptyMap(),
        val click: String = "",
        // playUrl 普通前缀选出的 type 0 接口：目标地址原样拼接
        // （TVBoxOS/FongMi initParse/ParseJob 都是 playUrl + url），
        // 不做 URL 编码；配置里的 type 0 仍走编码拼接，不改旧行为。
        val appendRaw: Boolean = false,
        // 由蜘蛛 playUrl 指令选出的接口：ext 没给 header 时可用蜘蛛
        // 返回的 header 请求它（FongMi ParseJob.resolveHeaders 口径）。
        val fromPlayUrl: Boolean = false,
    ) {
        fun matchesFlag(flag: String): Boolean {
            if (flags.isEmpty()) return true
            if (flag.isEmpty()) return false
            return flags.any { it.equals(flag, ignoreCase = true) }
        }

        companion object {
            // v1.0.86：type 4 是 FongMi 的超级解析（type1+type0 聚合），
            // 以前 normalize 成 1 后拿字面量去请求 JSON 接口，必失败。
            fun normalizeType(t: Int): Int = if (t in 0..4) t else 1

            /** 配置 ext（JSON 字符串）里取 flag 列表：对象里的 flag/flags
             *  字段（数组或单个字符串）、裸数组、裸字符串；读不到返回空。 */
            fun flagsFromExt(ext: String): List<String> {
                val t = ext.trim()
                if (t.isEmpty()) return emptyList()
                return try {
                    when {
                        t.startsWith("[") -> {
                            val arr = JSONArray(t)
                            (0 until arr.length()).mapNotNull {
                                arr.optString(it, "").trim().takeIf { s -> s.isNotEmpty() }
                            }
                        }
                        t.startsWith("{") -> {
                            val o = JSONObject(t)
                            val raw = o.opt("flag") ?: o.opt("flags") ?: return emptyList()
                            when (raw) {
                                is JSONArray -> (0 until raw.length()).mapNotNull {
                                    raw.optString(it, "").trim().takeIf { s -> s.isNotEmpty() }
                                }
                                is String -> listOf(raw.trim()).filter { it.isNotEmpty() }
                                else -> emptyList()
                            }
                        }
                        // 裸字符串：只认长得像 flag 的单个词（无空白、无 JSON
                        // 标点）；"not json {" 这种乱贴的内容不算 flag，返回空。
                        else -> if (t.none { it.isWhitespace() || it in "{}[]\",:;" }) {
                            listOf(t)
                        } else {
                            emptyList()
                        }
                    }
                } catch (_: Exception) {
                    emptyList()
                }
            }

            /** v1.0.86：ext 里的 header/headers（对象或 JSON 字符串）。 */
            fun headerFromExt(ext: String): Map<String, String> {
                val t = ext.trim()
                if (!t.startsWith("{")) return emptyMap()
                return try {
                    val o = JSONObject(t)
                    val out = LinkedHashMap<String, String>()
                    for (name in listOf("header", "headers")) {
                        val raw = o.opt(name)
                        val obj = when (raw) {
                            is JSONObject -> raw
                            is String -> runCatching { JSONObject(raw.trim()) }.getOrNull()
                            else -> null
                        } ?: continue
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next().trim()
                            val v = obj.opt(k)
                            if (k.isEmpty() || v == null || v == JSONObject.NULL) continue
                            out.keys.removeAll { it.equals(k, ignoreCase = true) }
                            out[k] = v.toString()
                        }
                    }
                    mergeHeaders(emptyMap(), out)
                } catch (_: Exception) {
                    emptyMap()
                }
            }

            /** v1.0.86：ext 里的 click 点击脚本/选择器。 */
            fun clickFromExt(ext: String): String {
                val t = ext.trim()
                if (!t.startsWith("{")) return ""
                return try {
                    JSONObject(t).optString("click", "").trim()
                } catch (_: Exception) {
                    ""
                }
            }

            fun of(
                name: String,
                url: String,
                type: Int,
                ext: String,
                header: Map<String, String> = emptyMap(),
                click: String = "",
            ): ParseEndpoint = ParseEndpoint(
                name = name,
                url = url,
                type = normalizeType(type),
                flags = flagsFromExt(ext),
                // 顶层 header/click 变体优先，ext 里的补位。
                header = mergeHeaders(headerFromExt(ext), header),
                click = click.ifEmpty { clickFromExt(ext) },
            )
        }
    }

    /** 解析接口请求地址：接口地址里有 {url} 占位符就替换，否则直接拼编码后的待解析地址。 */
    fun parseRequestUrl(api: String, rawUrl: String, appendRaw: Boolean = false): String {
        val a = api.trim()
        return when {
            a.contains("{url}") -> a.replace(
                "{url}",
                if (appendRaw) rawUrl else URLEncoder.encode(rawUrl, "UTF-8"),
            )
            appendRaw -> a + rawUrl
            else -> a + URLEncoder.encode(rawUrl, "UTF-8")
        }
    }

    /**
     * TVboxOSC JsonParseResult.read 的移植：解析接口响应里取 url——先 data.url
     * 再 root.url（v1.0.77 按 TVBoxOS jsonParse 改：data 优先，以前是
     * root 优先）；// 开头按请求端点的协议补全（TVBoxOS 固定补 http:，
     * 这里按端点协议、https 不降级，更优）；video:// 去前缀（TVBoxOS
     * 同款：去前缀后 parse=1，本 App 去前缀后按正常格式判定——非视频
     * 格式的走 NotVideo 串联，见 jsonParseAttempt）；协议必须在白名单内
     * （http/https/rtmp/rtmps/rtsp/proxy/file/content），http(s) 必须有
     * authority，否则算无效。data:application（DASH）不在白名单——本 App
     * 没有 TVBoxOS 那套本地 dash 代理接线，加了也播不了，不谎称支持。
     * header 从解析接口自带 header + data/root 的 header 与 headers 两层
     * 对象（或 JSON 字符串）与 ua/user-agent/referer/cookie/origin
     * 顶级字段合并，键名归一化（ua→User-Agent 等），后出现的覆盖前面的
     * （同名不区分大小写去重；顺序：root 对象 → data 对象 → root 顶级
     * 字段 → data 顶级字段，data 优先，TVBoxOS 同款；TVBoxOS 给 UA/
     * Referer 值前加一个空格的怪癖不抄，这里用 trim 后的值）。
     * 返回 null 表示响应里没有有效播放地址。
     */
    private val jsonpRegex = Regex("""^[\w.$]+\s*\(\s*(\{.*\})\s*\)\s*;?$""", RegexOption.DOT_MATCHES_ALL)
    private val altUrlKeys = listOf(
        "playurl", "play_url", "playUrl", "m3u8", "m3u8_url", "video", "video_url",
        "link", "src", "file", "stream", "hls",
    )

    /** data / root 的 url 都为空时的兜底：data 本身是地址字符串，或常见别名字段，再向 data/result 多下一层。 */
    internal fun alternateUrlField(data: JSONObject?, root: JSONObject): String {
        fun httpOnly(s: String): String = s.trim().takeIf {
            it.startsWith("http", true) || it.startsWith("//") || it.startsWith("video://")
        }.orEmpty()
        val rootData = root.opt("data")
        if (rootData is String) httpOnly(rootData).let { if (it.isNotEmpty()) return it }
        for (o in listOfNotNull(data, root, root.optJSONObject("result"), data?.optJSONObject("data"))) {
            for (k in altUrlKeys) {
                val v = o.opt(k)
                if (v is String) httpOnly(v).let { if (it.isNotEmpty()) return it }
            }
            val u = o.opt("url")
            if (u is JSONObject) {
                val inner = u.optString("url").ifEmpty { u.optString("playUrl") }
                httpOnly(inner).let { if (it.isNotEmpty()) return it }
            }
        }
        return ""
    }

    fun readJsonParseResult(
        body: String,
        fallback: Map<String, String>,
        endpoint: String,
    ): Pair<String, Map<String, String>>? {
        var t = body.trim()
        jsonpRegex.matchEntire(t)?.let { t = it.groupValues[1].trim() }
        if (!t.startsWith("{")) return null
        val root = try { JSONObject(t) } catch (_: Exception) { return null }
        val data = root.optJSONObject("data")
        // v1.0.77：data.url 优先（TVBoxOS jsonParse：playData = data ?: root，
        // url 取 playData.url、缺时才取 root.url；以前这里反了）。
        var url = data?.optString("url").orEmpty().trim()
        if (url.isEmpty()) url = root.optString("url").trim()
        if (url.isEmpty()) url = alternateUrlField(data, root)
        if (url.isEmpty()) return null
        if (url.startsWith("//")) url = (if (endpoint.startsWith("https:")) "https:" else "http:") + url
        // v1.0.77：video:// 去前缀（TVBoxOS jsonParse 同款；去前缀后的
        // 地址继续走下面的格式判定，不在这里定 parse 标志）。
        if (url.startsWith("video://")) url = url.removePrefix("video://")
        if (url.isEmpty()) return null
        try {
            val uri = java.net.URI(url)
            val scheme = (uri.scheme ?: "").lowercase()
            val okSchemes = setOf("http", "https", "rtmp", "rtmps", "rtsp", "proxy", "file", "content")
            if (scheme !in okSchemes) return null
            if ((scheme == "http" || scheme == "https") && uri.rawAuthority.isNullOrEmpty()) return null
        } catch (_: Exception) {
            return null
        }
        val headers = LinkedHashMap<String, String>()
        fun put(key: String, value: String) {
            if (value.isEmpty()) return
            val name = when (key.lowercase()) {
                "ua", "user-agent" -> "User-Agent"
                "referer" -> "Referer"
                "cookie" -> "Cookie"
                "origin" -> "Origin"
                else -> key
            }
            headers.keys.removeAll { it.equals(name, ignoreCase = true) }
            headers[name] = value
        }
        fallback.forEach { (k, v) -> put(k, v) }
        fun addHeaderObjects(obj: JSONObject?) {
            if (obj == null) return
            // v1.0.77：header 与 headers 两层都读（TVBoxOS getHeaders 同款；
            // 以前只读 header，headers 键的头全丢了）；值是 JSON 字符串时解析。
            for (key in listOf("header", "headers")) {
                var header = obj.opt(key)
                if (header is String) {
                    header = try { JSONObject(header) } catch (_: Exception) { null }
                }
                if (header is JSONObject) {
                    val keys = header.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        put(k, header.optString(k))
                    }
                }
            }
        }
        fun addTopLevel(obj: JSONObject?) {
            if (obj == null) return
            for (k in listOf("ua", "user-agent", "referer", "cookie", "origin")) {
                if (obj.has(k)) put(k, obj.optString(k))
            }
        }
        // v1.0.77：合并顺序按 TVBoxOS（root 对象 → data 对象 → root 顶级
        // 字段 → data 顶级字段，后出现的覆盖前面的，data 优先；以前是
        // data 先、root 后，root 反而赢了）。
        addHeaderObjects(root)
        addHeaderObjects(data)
        addTopLevel(root)
        addTopLevel(data)
        return url to headers
    }

    /**
     * TVboxOSC ParseJob.jsonParse 的单条移植：GET（接口地址 + URL 编码的待解析
     * 地址），非 2xx 或空体算失败；响应按 readJsonParseResult 取地址与 header；
     * 纯文本 m3u8 响应用正则兜底（TVboxOSC 原版会直接抛错，这里留一条活路）。
     * v1.0.88 恢复 v1.0.83：结果先验格式再验活，死链/垃圾结果
     * 不抢赢慢的好接口，未验活结果不进缓存。
     *
     * v1.0.15 阶段 6（任务 §28）：发往解析接口的请求不带站点 header
     * （接口是另一台主机，站点的 Referer/Cookie 发过去是跨站泄露）；
     * 只带 WebView 嗅探取到的、属于接口本站的 cookie。返回的播放地址
     * 再把站点 header 合并进去（接口返回的优先、站点配置的补位），随
     * ResolvedPlay.headers 一路带给播放器；proxy:// 形态的返回走
     * LocalProxy 转发（播放器播不了 proxy:// scheme）。
     */
    /**
     * v1.0.23：JSON 解析接口一次尝试的结果（jsonParseAttempt）：
     * Ok——拿到已验活的可播地址；NotVideo——接口返回了
     * http(s) 地址但标了 parse=1/video://、需要再嗅探一层
     * （TVBoxOS jsonParse 的 parse 判定），或 type 2/3 要串联的
     * 中间地址；Failed——
     * 接口本身失败或返回里没有可用地址。
     * v1.0.43：internal——Audit43NetTest 直接验 jsonParseUrl 的超限行为。
     */
    internal sealed interface JsonAttempt {
        data class Ok(val play: ResolvedPlay) : JsonAttempt
        data class NotVideo(val url: String, val headers: Map<String, String> = emptyMap()) : JsonAttempt
        data class Failed(val reason: String) : JsonAttempt
    }

    /**
     * TVboxOSC ParseJob.jsonParse 的单条移植：GET（接口地址 + URL 编码的待解析
     * 地址），非 2xx 或空体算失败；响应按 readJsonParseResult 取地址与 header；
     * 纯文本 m3u8 响应用正则兜底（TVboxOSC 原版会直接抛错，这里留一条活路）。
     * v1.0.88 恢复 v1.0.83：结果先验格式再验活，死链/垃圾结果
     * 不抢赢慢的好接口，未验活结果不进缓存。
     *
     * v1.0.15 阶段 6（任务 §28）：发往解析接口的请求不带站点 header
     * （接口是另一台主机，站点的 Referer/Cookie 发过去是跨站泄露）；
     * 只带 WebView 嗅探取到的、属于接口本站的 cookie。返回的播放地址
     * 再把站点 header 合并进去（接口返回的优先、站点配置的补位），随
     * ResolvedPlay.headers 一路带给播放器；proxy:// 形态的返回走
     * LocalProxy 转发（播放器播不了 proxy:// scheme）。
     *
     * v1.0.23：返回拆成 JsonAttempt（给 type 2/3 在 NotVideo 时串联用）；
     * timeoutMs 是连接/读取超时（race 里每接口 8 秒）；阻塞读本身不响应
     * 协程取消，connSlot 让 race 在超时/有胜者时从另一线程 cancel 掉
     * 正在执行的 Call，把卡住的读立刻顶出来（否则输掉的任务要拖满
     * socket 超时才收尾；v1.0.43 P1-34：HttpURLConnection 的 disconnect
     * 等价机制改成 OkHttp 的 Call.cancel()，connSlot 语义不丢）。
     * CancellationException 不吞（结构化并发的取消语义）。
     */
    /**
     * v1.0.87：解析接口响应是否要求再嗅探一层（纯函数，可单测）——
     * TVBoxOS PlayFragment.jsonParse 口径：url 带 video:// 前缀，
     * 或 data/root 的 parse == 1。FongMi 的 jsonParse 不看这个
     * 标志、非空 url 直接喂播放器；这里按 TVBoxOS 多嗅一层，
     * 以前靠它能播的接口不回退。
     */
    internal fun jsonParseNeedsSniff(body: String): Boolean {
        val t = body.trim()
        if (!t.startsWith("{")) return false
        val root = try { JSONObject(t) } catch (_: Exception) { return false }
        val data = root.optJSONObject("data")
        val url = data?.optString("url").orEmpty().ifEmpty { root.optString("url") }.trim()
        if (url.startsWith("video://")) return true
        fun parseFlag(o: JSONObject?): Int = when (val v = o?.opt("parse")) {
            is Number -> v.toInt()
            is String -> v.trim().toIntOrNull() ?: 0
            is Boolean -> if (v) 1 else 0
            else -> 0
        }
        return parseFlag(data) == 1 || parseFlag(root) == 1
    }

    private suspend fun jsonParseAttempt(
        ep: ParseEndpoint,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 8_000L,
        connSlot: AtomicReference<Call?>? = null,
    ): JsonAttempt {
        val api = ep.url.trim()
        if (api.isEmpty() || !PageParser.validRemoteUrl(api)) {
            return JsonAttempt.Failed("解析接口「${ep.name}」地址无效")
        }
        return jsonParseUrl(ep, parseRequestUrl(api, rawUrl, ep.appendRaw), headers, timeoutMs, connSlot)
    }

    /**
     * v1.0.23：直接 GET 一个完整地址并按 JSON 解析结果取播放地址
     * （jsonExtend 第二级用它——第一级返回的地址是直取目标，
     * 不能再拼回解析接口地址上，否则会反复命中同一接口）。
     * v1.0.43：internal——Audit43NetTest 直接验超 512KB 的行为；
     * P1-34 改走 AppHttp 共享单例，connSlot 从 HttpURLConnection
     * 改成 OkHttp Call（cancel 等价 disconnect 顶读）。
     */
    internal suspend fun jsonParseUrl(
        ep: ParseEndpoint,
        reqUrl: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 8_000L,
        connSlot: AtomicReference<Call?>? = null,
    ): JsonAttempt =
        withContext(Dispatchers.IO) {
            if (!PageParser.validRemoteUrl(reqUrl)) {
                return@withContext JsonAttempt.Failed("解析接口「${ep.name}」地址无效")
            }
            // v1.0.43 P1-34：改走 AppHttp 共享单例（连接池/AppDns/信任全部
            // 证书）；重定向由 AppHttp 统一手动跟随 + 复检（P0-11）。
            // “另一线程 disconnect 顶读”的等价机制是 callSlot +
            // Call.cancel()（见 runParseEndpoint 的 finally），connSlot
            // 语义不丢；AppHttp.get 执行完/抛错后自己清槽位。
            // v1.0.88 回滚：请求解析接口不带站级/蜘蛛 header，也不带
            // 1.0.86 新发送的 ext.header。陈旧 Cookie/Referer 会让
            // 1.0.83 本来能用的接口变 403；ext.header 仍导入保存，
            // 但不改变已验证的成功请求形态。只带接口本站 cookie。
            val endpointHeaders = ep.header.filter { (k, v) ->
                k.isNotBlank() && v.isNotBlank() && !k.equals("Cookie", true) && !k.equals("Host", true)
            }
            val reqHeaders = LinkedHashMap(
                mergeHeaders(
                    mapOf(
                        "User-Agent" to UA,
                        "Accept" to "application/json, text/plain, */*",
                    ),
                    endpointHeaders,
                ),
            )
            if (headerOf(reqHeaders, "Cookie").isNullOrEmpty()) {
                val ownCookie = WebViewSniffer.cookieFor(reqUrl)
                if (ownCookie.isNotEmpty()) reqHeaders["Cookie"] = ownCookie
            }
            // v1.0.101 P1-1：请求本身预留验活预算——接口响应回来
            // 还要验活（首试 1.5 秒+重试 1 秒），请求吃满 timeoutMs
            // 时验活被外层截断、已验活胜者变不确定。
            val httpTimeoutMs = jsonParseHttpTimeoutMs(timeoutMs)
            val r = try {
                AppHttp.get(
                    reqUrl, reqHeaders,
                    httpTimeoutMs.toInt().coerceIn(1000, 15_000),
                    512 * 1024,
                    callSlot = connSlot,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext JsonAttempt.Failed("解析接口「${ep.name}」请求失败：${e.message}")
            }
            val code = r.code
            if (code !in 200..299) {
                return@withContext JsonAttempt.Failed("解析接口「${ep.name}」HTTP $code")
            }
            // v1.0.43 P1-33：读满 512KB 即报 Failed，不再用截断 body 继续解析。
            if (r.truncated) {
                return@withContext JsonAttempt.Failed("解析接口「${ep.name}」响应超过 512KB")
            }
            val finalUrl = r.finalUrl
            val body = r.text()
            try {
                if (isVideoFormat(finalUrl) && finalUrl != reqUrl) {
                    val verify = verifyDirectLink(finalUrl, headers, refererHint = reqUrl, callSlot = connSlot)
                    if (verify.dead) {
                        return@withContext JsonAttempt.Failed(
                            linkFailureReason("解析接口「${ep.name}」跳转到的地址已失效", verify.reason),
                        )
                    }
                    return@withContext JsonAttempt.Ok(
                        ResolvedPlay(
                            finalUrl, "", "解析接口「${ep.name}」",
                            mergeHeaders(headers, verify.headers),
                            verified = verify.alive,
                            verifyReason = verify.reason,
                        ),
                    )
                }
                val parsed = readJsonParseResult(body, emptyMap(), reqUrl)
                if (parsed != null) {
                    val (direct, pheaders) = parsed
                    // 接口返回的 header 优先，站点配置的 header 补位
                    val playHeaders = mergeHeaders(headers, pheaders)
                    if (direct.startsWith("proxy://")) {
                        val target = direct.removePrefix("proxy://").trim()
                        if (!PageParser.validRemoteUrl(target)) {
                            return@withContext JsonAttempt.Failed(
                                "解析接口「${ep.name}」返回的代理地址无效：$direct",
                            )
                        }
                        if (!isVideoFormat(target)) {
                            return@withContext JsonAttempt.Failed(
                                "解析接口「${ep.name}」返回的代理地址不是视频格式（播不了）：$target",
                            )
                        }
                        val targetVerify = verifyDirectLink(target, playHeaders, refererHint = reqUrl, callSlot = connSlot)
                        if (targetVerify.dead) {
                            return@withContext JsonAttempt.Failed(
                                linkFailureReason("解析接口「${ep.name}」返回的代理地址已失效", targetVerify.reason),
                            )
                        }
                        return@withContext try {
                            val proxyUrl = LocalProxy.urlFor(target, playHeaders)
                            JsonAttempt.Ok(
                                ResolvedPlay(
                                    proxyUrl, "", "解析接口「${ep.name}」（代理转发）",
                                    mergeHeaders(playHeaders, targetVerify.headers),
                                    verified = targetVerify.alive,
                                    verifyReason = targetVerify.reason,
                                ),
                            )
                        } catch (e: Exception) {
                            JsonAttempt.Failed("解析接口「${ep.name}」代理转发启动失败：${e.message}")
                        }
                    }
                    // v1.0.88 恢复 v1.0.83：解析结果先验格式、再验活
                    // 才算竞速胜者。非视频格式走 NotVideo 串联/嗅探；
                    // 死链判 Failed，竞速继续等其它接口，不让快而坏的
                    // 接口抢先获胜并进缓存。
                    val directScheme = direct.substringBefore(":", "").lowercase()
                    if (directScheme == "http" || directScheme == "https") {
                        var extensionlessHls = false
                        // v1.0.96：无后缀结果内容探测一次即验活，不再
                        // 探测后串行 verifyDirectLink 请求同一地址第二遍。
                        var probeVerify: VerifyResult? = null
                        if (!isVideoFormat(direct)) {
                            val probe = if (jsonParseNeedsSniff(body)) {
                                MediaProbe(MediaKind.NOT_MEDIA)
                            } else {
                                probeMediaKind(direct, playHeaders, reqUrl, connSlot)
                            }
                            if (probe.kind != MediaKind.MEDIA && probe.kind != MediaKind.HLS) {
                                return@withContext JsonAttempt.NotVideo(direct, playHeaders)
                            }
                            extensionlessHls = probe.kind == MediaKind.HLS
                            probeVerify = VerifyResult(VerifyVerdict.ALIVE, "", probe.headers)
                        }
                        val verify = probeVerify
                            ?: verifyDirectLink(direct, playHeaders, refererHint = reqUrl, callSlot = connSlot)
                        if (verify.dead) {
                            return@withContext JsonAttempt.Failed(
                                linkFailureReason("解析接口「${ep.name}」返回的地址已失效", verify.reason),
                            )
                        }
                        return@withContext JsonAttempt.Ok(
                            ResolvedPlay(
                                direct, headerOf(pheaders, "Referer").orEmpty(),
                                "解析接口「${ep.name}」",
                                mergeHeaders(playHeaders, verify.headers),
                                verified = verify.alive,
                                verifyReason = verify.reason,
                                hls = extensionlessHls,
                            ),
                        )
                    }
                    // v1.0.101 P1-3：非 http scheme（rtmp/rtsp/file/
                    // content/proxy）没法验活，不判已验活胜者、不进
                    // 缓存——竞速里只作不确定兜底，播放器播不了再换线。
                    return@withContext JsonAttempt.Ok(
                        ResolvedPlay(
                            direct, headerOf(pheaders, "Referer").orEmpty(),
                            "解析接口「${ep.name}」", playHeaders,
                            verified = false, verifyReason = "非 HTTP 协议未验活",
                        ),
                    )
                }
                val m = Regex(
                    """https?://[^\s"'<>\\]+?\.m3u8(?:\?[^\s"'<>\\]*)?""",
                    RegexOption.IGNORE_CASE,
                ).find(body)
                if (m != null) {
                    val verify = verifyDirectLink(m.value, headers, refererHint = reqUrl, callSlot = connSlot)
                    if (verify.dead) {
                        return@withContext JsonAttempt.Failed(
                            linkFailureReason("解析接口「${ep.name}」抠出的 m3u8 已失效", verify.reason),
                        )
                    }
                    return@withContext JsonAttempt.Ok(
                        ResolvedPlay(
                            m.value, "", "解析接口「${ep.name}」",
                            mergeHeaders(headers, verify.headers),
                            verified = verify.alive,
                            verifyReason = verify.reason,
                        ),
                    )
                }
                JsonAttempt.Failed("解析接口「${ep.name}」返回里没有可播地址")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                JsonAttempt.Failed("解析接口「${ep.name}」请求失败：${e.message}")
            }
        }

    /**
     * type 1（JSON）：一次尝试。返回非视频地址时再 WebView
     * 嗅探一层；视频地址已在 jsonParseUrl 验活后才接受。
     */
    private suspend fun jsonParseOne(
        ep: ParseEndpoint,
        rawUrl: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Long = 8_000L,
        connSlot: AtomicReference<Call?>? = null,
        click: String = "",
    ): ResolveOutcome {
        val startedAt = System.nanoTime() / 1_000_000L
        return when (val a = jsonParseAttempt(
            ep, rawUrl, headers, firstStageBudgetMs(timeoutMs).coerceAtLeast(timeoutMs / 2), connSlot,
        )) {
            is JsonAttempt.Ok -> ResolveOutcome(a.play, "")
            is JsonAttempt.NotVideo -> runWebViewSniffTask(
                "解析接口「${ep.name}」",
                a.url,
                a.headers.ifEmpty { headers },
                remainingStageBudgetMs(timeoutMs, System.nanoTime() / 1_000_000L - startedAt),
                ep.click.ifEmpty { click },
                connSlot,
            )
            is JsonAttempt.Failed -> ResolveOutcome(null, a.reason)
        }
    }

    /**
     * type 2 jsonExtend / type 3 jsonMix（真地址形态）：第一级
     * 返回中间地址时再走一级。jsonExtend 直接 GET 中间地址按
     * JSON 结果取址；jsonMix WebView 嗅探中间地址。嗅到/取到
     * 的地址验活后才接受（v1.0.88 恢复 v1.0.83）。
     */
    private suspend fun jsonParseChained(
        ep: ParseEndpoint,
        rawUrl: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        connSlot: AtomicReference<Call?>?,
        click: String,
    ): ResolveOutcome {
        val startedAt = System.nanoTime() / 1_000_000L
        val first = jsonParseAttempt(ep, rawUrl, headers, firstStageBudgetMs(timeoutMs), connSlot)
        val (nextUrl, nextHeaders) = when (first) {
            is JsonAttempt.Ok -> return ResolveOutcome(first.play, "")
            is JsonAttempt.Failed -> return ResolveOutcome(null, first.reason)
            is JsonAttempt.NotVideo -> first.url to first.headers.ifEmpty { headers }
        }
        val secondBudget = remainingStageBudgetMs(
            timeoutMs, System.nanoTime() / 1_000_000L - startedAt,
        )
        return if (ep.type == 3) {
            runWebViewSniffTask(
                "解析接口「${ep.name}」（jsonMix 嗅探）",
                nextUrl,
                nextHeaders,
                secondBudget,
                ep.click.ifEmpty { click },
                connSlot,
            )
        } else {
            when (val second = jsonParseUrl(ep, nextUrl, nextHeaders, secondBudget, connSlot)) {
                is JsonAttempt.Ok -> ResolveOutcome(
                    second.play.copy(note = second.play.note + "（jsonExtend 串联）"), "",
                )
                is JsonAttempt.NotVideo -> runWebViewSniffTask(
                    "解析接口「${ep.name}」（jsonExtend 嗅探）",
                    second.url,
                    second.headers.ifEmpty { nextHeaders },
                    remainingStageBudgetMs(timeoutMs, System.nanoTime() / 1_000_000L - startedAt),
                    ep.click.ifEmpty { click },
                )
                is JsonAttempt.Failed -> ResolveOutcome(
                    null, "解析接口「${ep.name}」jsonExtend 串联失败：${second.reason}",
                )
            }
        }
    }

    /**
     * 一个解析接口任务：按 type 分流，timeoutMs 内没结果算失败。
     * v1.0.87：子任务跑在独立 SupervisorJob 上，超时/取消时
     * cancel 子任务 + Call 后立即返回、不等子任务收尾——以前
     * coroutineScope 要等全部子任务真结束，输家卡在阻塞读里
     * 就拖住胜者与换线（见 NOTES §81）。
     */
    private suspend fun runParseEndpoint(
        ep: ParseEndpoint,
        rawUrl: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        click: String,
    ): ResolveOutcome {
        val slot = AtomicReference<Call?>()
        // v1.0.96：嗅探预算恢复每接口 8 秒口径。v1.0.95 给 type 0
        // 与通用嗅探各加 4 秒，败者 WebView 多加载 4 秒页面抢带宽，
        // 胜者已出还要等取消收尾；JS 钩子让命中更快，不需要加时。
        val sniffBudget = timeoutMs
        val scope = kotlinx.coroutines.CoroutineScope(
            currentCoroutineContext() + SupervisorJob(),
        )
        val work = scope.async(Dispatchers.IO) {
            when {
                // 元解析器没展开出可用接口时照实报，不拿
                // Parallel/Demo 等字面量当 URL 去请求。
                ep.type == 4 || (ep.type == 2 &&
                    (ep.url.equals("Parallel", true) || ep.url.equals("Sequence", true))) ||
                    (ep.type == 3 &&
                        (ep.url.equals("Demo", true) || ep.url.equals("Web", true))) ->
                    ResolveOutcome(null, "解析接口「${ep.name}」没有可聚合的接口")
                ep.type == 0 -> {
                    // v1.0.88 恢复 v1.0.83：type 0 接口地址须非空且合法，
                    // 目标地址 URL 编码拼接；不发送 ext.header，避免陈旧
                    // Cookie/Referer 把本来能用的接口改成 403。
                    if (ep.url.isBlank() || !PageParser.validRemoteUrl(ep.url)) {
                        ResolveOutcome(null, "解析接口「${ep.name}」地址无效")
                    } else {
                        runWebViewSniffTask(
                            "解析接口「${ep.name}」",
                            parseRequestUrl(ep.url, rawUrl, ep.appendRaw),
                            headers,
                            sniffBudget,
                            ep.click.ifEmpty { click },
                            slot,
                        )
                    }
                }
                ep.type == 2 || ep.type == 3 ->
                    jsonParseChained(ep, rawUrl, headers, timeoutMs, slot, click)
                else -> jsonParseOne(ep, rawUrl, headers, timeoutMs, slot, click)
            }
        }
        return try {
            withTimeoutOrNull(sniffBudget.coerceAtLeast(1L)) { work.await() }
                ?: ResolveOutcome(null, "解析接口「${ep.name}」超时（${sniffBudget / 1000} 秒）")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ResolveOutcome(null, "解析接口「${ep.name}」请求失败：${e.message}")
        } finally {
            slot.get()?.cancel()
            work.cancel()
        }
    }

    /** WebView 嗅探任务：嗅到的地址验活后才接受（v1.0.88 恢复 v1.0.83）。 */
    private suspend fun runWebViewSniffTask(
        label: String,
        url: String,
        headers: Map<String, String>,
        timeoutMs: Long,
        click: String,
        callSlot: AtomicReference<Call?>? = null,
    ): ResolveOutcome {
        val sniff = try {
            WebViewSniffer.sniff(url, headers, timeoutMs, clickScript = click)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ResolveOutcome(null, "$label 失败：${e.message}")
        }
        val found = sniff.url
        if (found == null) return ResolveOutcome(null, "$label：${sniff.reason}")
        // v1.0.86：嗅探请求实际带的 header（Referer/UA/Cookie 等）
        // 一并带回并覆盖输入头，防盗链直链播放时不丢头。
        val playHeaders = mergeHeaders(headers, sniff.headers)
        val verify = withContext(Dispatchers.IO) {
            verifyDirectLink(found, playHeaders, refererHint = url, callSlot = callSlot)
        }
        if (verify.dead) {
            return ResolveOutcome(null, linkFailureReason("$label 嗅到的地址已失效", verify.reason))
        }
        val finalHeaders = mergeHeaders(playHeaders, verify.headers)
        return ResolveOutcome(
            ResolvedPlay(
                found,
                headerOf(finalHeaders, "Referer").orEmpty().ifEmpty { url },
                label, finalHeaders, verified = verify.alive,
                verifyReason = verify.reason,
                hls = sniff.hls,
            ),
            "",
        )
    }

    /**
     * v1.0.101 P1-1：单接口串联预算分配（纯函数）——一个接口总
     * 预算 timeoutMs 内要串两级（jsonExtend 第一级+第二级 /
     * jsonParse 返回非视频再嗅探），旧逻辑每级都拿满 timeoutMs，
     * 外层 withTimeout 一到第二级被截断。分配：第一级 40%，第二级
     * 拿剩余全部；实际用时短时第二级自动多拿（调用方按已用时算）。
     */
    /**
     * v1.0.116：JSON 接口请求超时下限（纯函数）——预留验活预算
     * 不能把请求本身压到 1–1.5 秒（第一级 4 秒预算旧式减 2.5 秒
     * 只剩 1.5 秒，慢接口必超时）。请求至少拿 3 秒（总预算不足
     * 3 秒时拿满），验活靠外层总超时/不确定宽限兜底。
     */
    internal fun jsonParseHttpTimeoutMs(timeoutMs: Long): Long =
        minOf(timeoutMs.coerceAtLeast(1L), maxOf(3_000L, timeoutMs - 2_500L))

    internal fun firstStageBudgetMs(totalMs: Long): Long =
        (totalMs * 2 / 5).coerceAtLeast(1_000L).coerceAtMost(totalMs.coerceAtLeast(1L))

    internal fun remainingStageBudgetMs(totalMs: Long, elapsedMs: Long): Long =
        (totalMs - elapsedMs).coerceAtLeast(1L)

    /** v1.0.101 P1-1：静态候选验活预留（纯函数）——静态总预算
     * 15 秒里给候选复验留 4 秒，抓页 deadline 相应提前，不再抓页
     * 吃满 15 秒把验活截断。 */
    internal fun staticParseDeadlineMs(nowMs: Long, totalMs: Long = 15_000L): Long =
        nowMs + (totalMs - 4_000L).coerceAtLeast(1_000L)

    /**
     * v1.0.101 P1-2：不确定候选宽限按原因分级（纯函数，封顶
     * 3 秒不拖起播）——403/401 防盗链多半真播不了，短等 1 秒；
     * 网络超时/reset 可能只是慢，多等到 3 秒看有无已验活者；
     * 其余 2 秒。旧统一 1 秒，慢接口的已验活结果常被截掉。
     */
    internal fun uncertainGraceMs(verifyReason: String): Long = when {
        verifyReason.contains("HTTP 403") || verifyReason.contains("HTTP 401") ->
            UNCERTAIN_GRACE_MS
        verifyReason.contains("网络异常") || verifyReason.contains("超时") ||
            isStreamResetError(verifyReason) -> 1_500L
        else -> 1_000L
    }

    /** v1.0.90：竞速并发上限（接口任务；通用嗅探单独一个）。 */
    internal const val RACE_CONCURRENCY = 8

    /** v1.0.99：有解析接口时通用嗅探的延后启动（毫秒）；v1.0.120 缩到 800——只给 JSON 接口一个抢跑窗口，嗅探与解析基本并行，接口慢时不再白等 1.2 秒才开始加载页面。 */
    internal const val GENERIC_SNIFF_DELAY_MS = 800L

    /** v1.0.99：不确定候选的宽限（毫秒，v1.0.90 是 2.5 秒）——
     * 已有可播候选时只等 1 秒看有无已验活者，宽限到立即交播放器
     * 试、取消败者；等满 2.5 秒是纯串行等待，极简壳拿到地址即播。 */
    internal const val UNCERTAIN_GRACE_MS = 600L

    /**
     * v1.0.90 竞速收割（可单测）：对照 FongMi ParseJob.superParse
     * ——全部候选并发、第一个成功立即胜出、stop() 取消全部
     * Call/WebView。v1.0.89 的偏差：验活不确定候选被攥住等全部
     * 任务跑完/总超时（20 秒级），已有可播候选也迟迟不返回，
     * 还叠第二档与静态解析，硬超时一到候选丢失＝抓不到地址。
     * 改回有界：已验活者立即胜；不确定者只等 2.5 秒宽限内有无
     * 已验活者，宽限到就返回不确定候选并取消败者。
     */
    internal suspend fun raceOutcomes(
        tasks: List<kotlinx.coroutines.Deferred<ResolveOutcome>>,
        totalTimeoutMs: Long,
        reasons: MutableList<String>,
        graceMs: Long? = null,
    ): ResolveOutcome? {
        val pending = tasks.toMutableList()
        var winner: ResolveOutcome? = null
        var uncertain: ResolveOutcome? = null
        var graceDeadline = Long.MAX_VALUE
        val start = System.nanoTime()
        try {
            withTimeout(totalTimeoutMs.coerceAtLeast(1L)) {
                while (pending.isNotEmpty() && winner == null) {
                    val remain = graceDeadline - (System.nanoTime() - start) / 1_000_000
                    if (uncertain != null && remain <= 0) break
                    val wait = if (uncertain == null) totalTimeoutMs else remain
                    val done = withTimeoutOrNull(wait.coerceAtLeast(1L)) {
                        select<kotlinx.coroutines.Deferred<ResolveOutcome>> {
                            pending.forEach { d -> d.onAwait { d } }
                        }
                    } ?: break
                    pending.remove(done)
                    val r = done.await()
                    when {
                        r.play == null -> reasons.add(r.reason)
                        r.play.verified -> winner = r
                        uncertain == null -> {
                            uncertain = r
                            graceDeadline = (System.nanoTime() - start) / 1_000_000 +
                                (graceMs ?: uncertainGraceMs(r.play.verifyReason))
                        }
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            reasons.add("并行解析总超时（${totalTimeoutMs / 1000} 秒）")
        } finally {
            pending.forEach { it.cancel() }
        }
        return winner ?: uncertain
    }

    /**
     * v1.0.93 竞速排队顺序（纯函数，可单测）：限并发 8 时排队顺序
     * 决定谁先跑——配置里几十个接口按原序排，真正能解的接口可能
     * 被 8 个慢接口堵在队尾，总超时到了还没轮到＝抓不到地址。
     * 顺序：显式 flag 点名匹配 > 通用 type 1（JSON，快）> 通用
     * type 2/3 > 通用 type 0（Web 嗅探，慢）> flag 不匹配兜底。
     * 同档保持配置原序（stable sort）。flag 只排顺序、不作准入门。
     */
    internal fun orderRaceEndpoints(
        endpoints: List<ParseEndpoint>,
        flag: String,
    ): List<ParseEndpoint> {
        fun rank(ep: ParseEndpoint): Int {
            val explicit = ep.flags.isNotEmpty() &&
                flag.isNotEmpty() &&
                ep.flags.any { it.equals(flag, ignoreCase = true) }
            val mismatched = ep.flags.isNotEmpty() && !explicit
            return when {
                explicit -> 0
                mismatched -> 4
                ep.type == 1 -> 1
                ep.type == 2 || ep.type == 3 -> 2
                else -> 3
            }
        }
        return endpoints.sortedBy(::rank)
    }

    /**
     * 竞速本体：适用接口（限并发 8，按 orderRaceEndpoints 排队）
     * + 通用 WebView 嗅探并行。
     * v1.0.90 限并发：配置里几十个接口全量并发抢带宽，起播前
     * 互相拖慢；排队等槽位，败者取消时排队任务一并取消。
     */
    private suspend fun raceParses(
        rawUrl: String,
        endpoints: List<ParseEndpoint>,
        headers: Map<String, String>,
        totalTimeoutMs: Long,
        perEndpointTimeoutMs: Long,
        reasons: MutableList<String>,
        click: String = "",
        includeSniff: Boolean = true,
        flag: String = "",
    ): ResolveOutcome? {
        val scope = kotlinx.coroutines.CoroutineScope(
            currentCoroutineContext() + SupervisorJob(),
        )
        val gate = kotlinx.coroutines.sync.Semaphore(RACE_CONCURRENCY)
        val tasks = mutableListOf<kotlinx.coroutines.Deferred<ResolveOutcome>>()
        orderRaceEndpoints(endpoints, flag).forEach { ep ->
            tasks.add(
                scope.async {
                    // v1.0.116：release 守卫——acquire 被取消/抛错时不
                    // release（超额 release 会抛 IllegalState 并把信号量
                    // 撑大、限并发失效）；只有真拿到许可才在 finally 还。
                    var acquired = false
                    try {
                        gate.acquire()
                        acquired = true
                        runParseEndpoint(ep, rawUrl, headers, perEndpointTimeoutMs, click)
                    } finally {
                        if (acquired) gate.release()
                    }
                },
            )
        }
        if (includeSniff) {
            // v1.0.99：有解析接口时通用嗅探延后 GENERIC_SNIFF_DELAY_MS
            // 再启动——v1.0.96 只是排在任务表后面，async 仍立即加载
            // 整页与 JSON 接口抢带宽。JSON 接口通常 1 秒内出结果，
            // 先胜则嗅探在延后期被取消、零流量；接口慢/全败时嗅探
            // 延后 1.2 秒启动、预算仍是完整 8 秒。无接口时立即嗅探
            // （极简壳口径：需要嗅探才嗅探，不需要不加载页面）。
            tasks.add(scope.async {
                if (endpoints.isNotEmpty()) delay(GENERIC_SNIFF_DELAY_MS)
                runWebViewSniffTask(
                    "内置浏览器嗅探", rawUrl, headers,
                    perEndpointTimeoutMs,
                    click,
                )
            })
        }
        return raceOutcomes(tasks, totalTimeoutMs, reasons)
    }

    /**
     * v1.0.77：解析总超时（纯函数，可单测）——TVBoxOS
     * getResolvePlayUrlTimeoutMs 口径：max(调用方总超时, 源超时+1 秒)。
     * v1.0.88 恢复 v1.0.83：竞速总超时随源 timeout 延长。
     */
    internal fun resolveTotalTimeoutMs(totalTimeoutMs: Long, playTimeoutSec: Int): Long =
        if (playTimeoutSec <= 0) totalTimeoutMs
        else maxOf(totalTimeoutMs, (playTimeoutSec + 1) * 1000L)

    /**
     * 单线路解析硬超时预算（纯函数，可单测）：与 v1.0.83 同式，
     * 解析竞速总超时 + 静态嗅探 15 秒 + 10 秒余量，默认 45 秒。
     * 只掐本线路、不掐全局；手动取消可立即打断。
     */
    internal fun resolveHardTimeoutMs(playTimeoutSec: Int): Long =
        resolveTotalTimeoutMs(20_000L, playTimeoutSec) + 15_000L + 10_000L

    /**
     * v1.0.88 恢复 v1.0.83 解析链：
     * ① flag 过滤只用 matchesFlag（不限 + 点名对上都参加）；
     * ② 元解析器展开后，全部适用接口 + 通用嗅探并行竞速，
     *    每接口 8 秒、总超时 max(20 秒, 源超时+1 秒)；
     * ③ 全败静态页面嗅探兜底 15 秒，候选验活后才接受。
     * 指令选定的 parses 只含一条时也照此跑（通用嗅探 + 静态兜底
     * 仍在），指令接口失效不再整线判死。allParses 供元解析器展开。
     */
    suspend fun resolveViaParses(
        rawUrl: String,
        parses: List<ParseEndpoint>,
        headers: Map<String, String> = emptyMap(),
        onStep: ((String) -> Unit)? = null,
        flag: String = "",
        totalTimeoutMs: Long = 20_000L,
        perEndpointTimeoutMs: Long = 8_000L,
        playTimeoutSec: Int = 15,
        click: String = "",
        allParses: List<ParseEndpoint> = parses,
    ): ResolveOutcome {
        val totalTimeout = resolveTotalTimeoutMs(totalTimeoutMs, playTimeoutSec)
        val reasons = mutableListOf<String>()
        // v1.0.89：flag 匹配优先、flag 不匹配作兜底档——不再全跳过
        // 后只剩嗅探（真机 hyyun 线路十几个接口被跳过的整屏诊断）。
        val (applicable, mismatched) = planParseStages(parses, flag)
        // v1.0.90 对照 FongMi VodConfig.getParses(type, flag)：
        // flag 过滤后为空就用全部接口、同一轮竞速——v1.0.89 先
        // 嗅探一轮再第二档全量竞速，串行叠满总时限。适用档非空
        // 时仍只竞速适用档（v1.0.83 口径），不匹配档只在第一档
        // 连不确定候选都没有时有界兜底（见下）。
        val firstStage = if (applicable.isEmpty()) parses else applicable
        val endpoints = expandMetaParses(firstStage, allParses, flag, ignoreFlag = applicable.isEmpty())
        onStep?.invoke(
            if (endpoints.isEmpty()) "正在用内置浏览器嗅探播放地址…"
            else "正在并行解析（${endpoints.size} 个接口 + 内置浏览器）…",
        )
        var uncertain: ResolveOutcome? = null
        val winner = raceParses(rawUrl, endpoints, headers, totalTimeout, perEndpointTimeoutMs, reasons, click, flag = flag)
        if (winner?.play?.verified == true) return winner
        // v1.0.90：已有不确定候选就直接交播放器试，不再叠第二档
        // 竞速与静态解析（v1.0.89 叠满 20+10+15 秒，硬超时把
        // 候选一起丢掉）。播放器报错再换线，与成熟项目一致。
        if (winner != null) return winner
        if (applicable.isNotEmpty() && mismatched.isNotEmpty()) {
            val tried = endpoints.map { "${it.type}|${it.name}|${it.url}" }.toSet()
            val fallback = expandMetaParses(mismatched, allParses, flag, ignoreFlag = true)
                .filter { "${it.type}|${it.name}|${it.url}" !in tried }
            if (fallback.isNotEmpty()) {
                onStep?.invoke("正在用其余 ${fallback.size} 个解析接口兜底解析…")
                // 兜底档只在第一档全败（连候选都没有）时跑，
                // 封顶 8 秒、不重复嗅探，不拖长换线。
                val fbWinner = raceParses(
                    rawUrl, fallback, headers,
                    8_000L,
                    perEndpointTimeoutMs, reasons, click,
                    includeSniff = false, flag = flag,
                )
                if (fbWinner != null) return fbWinner
            }
            reasons.add("${mismatched.size} 个解析接口与当前线路 flag 不匹配（已作兜底尝试）")
        }
        onStep?.invoke("正在静态解析页面…")
        val static = try {
            withTimeout(15_000L) {
                // v1.0.101 P1-1：抓页 deadline 提前，给候选复验预留预算。
                val r = PageParser.parseUrl(
                    rawUrl, headers = headers,
                    deadlineMs = staticParseDeadlineMs(System.currentTimeMillis()),
                )
                val verified = r.sources.filter { it.verified }
                if (verified.isEmpty()) {
                    if (r.sources.isEmpty()) {
                        ResolveOutcome(null, "页面解析没找到可播地址")
                    } else {
                        ResolveOutcome(null, "页面解析找到地址但都没验活（可能需要登录或被防盗链）")
                    }
                } else {
                    // v1.0.101 P1-5：逐个复验候选，死链试下一条——
                    // 旧逻辑只试第一条，第一条复验 404 整轮静态判死，
                    // 后面明明还有已验活候选。
                    var outcome: ResolveOutcome? = null
                    var lastDeadReason = ""
                    for ((index, candidate) in verified.withIndex()) {
                        val vref = candidate.ref
                        val vHeaders = if (vref.isNotEmpty()) {
                            mergeHeaders(headers, mapOf("Referer" to vref))
                        } else headers
                        val verify = withContext(Dispatchers.IO) {
                            verifyDirectLink(candidate.url, vHeaders, refererHint = rawUrl)
                        }
                        if (verify.dead) {
                            lastDeadReason = linkFailureReason(
                                "页面解析找到的地址验活失败", verify.reason,
                            )
                            continue
                        }
                        val others = verified.drop(index + 1).map { it.url }
                            .filter { it != candidate.url }.distinct()
                        outcome = ResolveOutcome(
                            ResolvedPlay(
                                candidate.url, vref, "页面解析",
                                mergeHeaders(vHeaders, verify.headers),
                                verified = verify.alive,
                                verifyReason = verify.reason,
                                hls = candidate.type == "hls" &&
                                    PageParser.mediaTypeOf(candidate.url) != "hls",
                            ),
                            "", others,
                        )
                        break
                    }
                    outcome ?: ResolveOutcome(null, lastDeadReason.ifEmpty {
                        "页面解析找到的地址验活失败"
                    })
                }
            }
        } catch (_: TimeoutCancellationException) {
            ResolveOutcome(null, "页面解析超时（15 秒）")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ResolveOutcome(null, "页面解析失败：${e.message}")
        }
        if (static.play?.verified == true) return static
        if (uncertain == null && static.play != null) uncertain = static
        // v1.0.89：验活不确定的地址最后交给播放器试，播放器报错再
        // 换线——不因 403/reset 在解析层判死整条线路。
        if (uncertain != null) return uncertain
        reasons.add(static.reason)
        val tail = if (parses.isEmpty()) "（未配置解析接口，可在我的 > 视频源 > 解析接口里添加）" else ""
        // v1.0.89：失败原因封顶条数，完整诊断进日志（详情页只显示
        // 一句摘要，见 DiagLog.summarizeResolveFailure）。
        val distinct = reasons.distinct()
        val capped = distinct.take(6).joinToString("；") +
            if (distinct.size > 6) "；等 ${distinct.size} 条" else ""
        return ResolveOutcome(null, capped + tail)
    }

    // ---------- 分片自查诊断（v1.0.6） ----------
    //
    // 多喜一家人第 14 集的教训：主列表 200 不等于能播——分片在
    // kkzycdn.com:65 这种非常规端口 + 境外 CDN 上，用户手机跑 mihomo
    // eBPF / sing-box / honk 透明代理时，端口可能被代理规则或运营商拦住，
    // 表现就是“主列表 200、画面一直转圈”。播放失败时调用本函数区分两种
    // 情况：主列表本身 404/403，还是主列表 200 但首分片下不到；后者要在
    // 失败原因里写明，并给自查命令。

    private fun fetchPlaylistText(
        url: String,
        referer: String,
        timeoutMs: Int = 3_000,
        headers: Map<String, String> = emptyMap(),
    ): String? {
        // v1.0.43 P1-34：改走 AppHttp 共享单例（连接池/AppDns/信任全部证书），
        // 不再自建 HttpURLConnection。256KB 上限不变。
        // v1.0.47（infra P1-2 残留）：超限按 fail-open 返回 null（调用方
        // diagnoseSegments 按“重读主列表失败”处理），不再拿截断的列表当
        // 完整列表净化/诊断——与 MacCms.kt:249/679/823/1482 四处判超限一致。
        return try {
            val merged = if (referer.isNotEmpty()) {
                mergeHeaders(headers, mapOf("Referer" to referer))
            } else headers
            val r = AppHttp.get(url, verifyHeaders(url, merged), timeoutMs, 256 * 1024)
            if (r.code !in 200..299) return null
            if (r.truncated) return null
            r.text()
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 诊断一条已解析出的 m3u8：返回 null 表示主列表 + 首分片都通；
     * 非 null 是写给用户看的诊断（已区分主列表失败 vs 分片失败）。
     * 只在播放失败后调一次，不要每个地址都调（多一次分片请求）。
     */
    suspend fun diagnoseSegments(
        playUrl: String,
        referer: String,
        headers: Map<String, String> = emptyMap(),
    ): String? =
        withContext(Dispatchers.IO) {
            // v1.0.101 P0-1：诊断封顶——每步 3 秒（旧 8+12+12+12
            // 最长 44 秒串行拖换线）；调用方并行跑、手动换线跳过。
            // 分片按变体 URL 解析（旧逻辑按主列表 URL 解相对分片，
            // 变体在别的目录/CDN 时解错地址），带完整头。
            val fullHeaders = if (referer.isNotEmpty()) {
                mergeHeaders(headers, mapOf("Referer" to referer))
            } else headers
            // 本机代理包装地址先还原原址+会话头再诊断。
            val session = LocalProxy.sessionFor(playUrl)
            val realUrl = session?.first ?: playUrl
            val diagHeaders = if (session != null) {
                mergeHeaders(fullHeaders, session.second)
            } else fullHeaders
            if (PageParser.mediaTypeOf(realUrl) != "hls" && !HlsHints.has(realUrl)) {
                return@withContext null
            }
            val (code, isM3u8, err) = probeMaster(realUrl, diagHeaders, timeoutMs = 3_000)
            if (code !in 200..299 || !isM3u8) return@withContext "主列表异常：$err（不是分片问题）"
            var baseUrl = realUrl
            var text = fetchPlaylistText(realUrl, referer, headers = diagHeaders)
                ?: return@withContext "主列表 200，但重读主列表失败"
            if (text.contains("#EXT-X-STREAM-INF")) {
                val lines = text.split("\n").map { it.trim() }
                val idx = lines.indexOfFirst { it.startsWith("#EXT-X-STREAM-INF") }
                val variant = (idx + 1 until lines.size)
                    .firstOrNull { lines[it].isNotEmpty() && !lines[it].startsWith("#") }
                    ?.let { lines[it] } ?: return@withContext "主列表 200，但变体列表里没有分档地址"
                val variantUrl = PageParser.resolveUrl(realUrl, variant)
                text = fetchPlaylistText(variantUrl, referer, headers = diagHeaders)
                    ?: return@withContext "主列表 200，但分档列表下载失败"
                baseUrl = variantUrl
            }
            val segLine = text.split("\n").map { it.trim() }
                .firstOrNull { it.isNotEmpty() && !it.startsWith("#") }
                ?: return@withContext "主列表 200，但列表里没有分片地址"
            val segUrl = PageParser.resolveUrl(baseUrl, segLine)
            try {
                val segHeaders = LocalProxy.headersForProxyTarget(diagHeaders, baseUrl, segUrl)
                val r = AppHttp.get(
                    segUrl, verifyHeaders(segUrl, segHeaders), 3_000, 1024,
                    range = "bytes=0-1023",
                )
                val sc = r.code
                if (sc in 200..299 || sc == 206) return@withContext null
                "主列表 200，但首分片 HTTP $sc：分片可能被拦截，换源试试（不同源的分片在不同端口）"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "主列表 200，但首分片下载失败/超时（${e.message}）：分片在非常规端口或境外 CDN 时，" +
                    "可能被透明代理/运营商拦截；自查：在 Termux 里跑 curl -I $segUrl，看通不通；" +
                    "或换源试试（红牛/豪华/速播的分片在不同端口）"
            }
        }

    // v1.0.43 P2-0：resolvePlayUrl() 已删（全仓零调用方，见审计死代码总表）。
    // 新调用请用 resolvePlayUrlDetailed，拿不到地址时原因要照实记录/显示。

    // v1.0.4 的旧 resolvePlayUrl 已删除：直链盲信、不验主列表，导致 404/403
    // 死链被当成可播地址喂给播放器和自动换源。见 probeMaster /
    // resolvePlayUrlDetailed（多喜一家人第 14 集实测：暴风 404、量子 404、
    // 无尽 403、非凡 403、U酷 403）。

    /** 跨源同名匹配用：去空格/标点/季/部等写法差异，只留中英文数字 */
    fun normalizeTitle(t: String): String {
        return t.lowercase()
            .replace(Regex("[\\s\\p{Punct}·・\\[\\]()（）《》\"'“”‘’]"), "")
            .replace(Regex("(第.+?季|第.+?部|season\\d+|s\\d+)$"), "")
    }

    // ---------- 映射到 App 的 Video ----------

    fun mapCategory(typeName: String): String = when {
        typeName.contains("短剧") -> "短剧"
        typeName.contains("动漫") || typeName.contains("动画") -> "动漫"
        typeName.contains("综艺") -> "综艺"
        typeName.contains("纪录") -> "纪录片"
        typeName.contains("剧") || typeName.contains("连续") -> "剧集"
        else -> "电影"
    }

    fun toVideo(site: String, item: VodItem, api: String = ""): Video {
        val cat = mapCategory(item.typeName)
        val year = item.year.toIntOrNull() ?: 2026
        val genre = item.vodClass.split(",", "，").firstOrNull { it.isNotBlank() }?.trim()
            ?: item.typeName.ifEmpty { cat }
        val rating = item.score.toFloatOrNull() ?: 0f
        val eps = bestEpisodes(item).size.coerceAtLeast(1)
        val h = abs(item.name.hashCode())
        val palette = listOf(
            0xFF2B4C7EL to 0xFF6A8FC2L, 0xFF7E2B2BL to 0xFFC26A6AL,
            0xFF1F1F2EL to 0xFF8E2B2BL, 0xFF4C7E5AL to 0xFF9AC2A4L,
            0xFF2B6A7EL to 0xFF7EC2D4L, 0xFF7E4C2BL to 0xFFD4883AL,
        )
        val (c1, c2) = palette[h % palette.size]
        val desc = item.content
            // v1.0.79：实体已在 parseItem / parseXmlVideo 解过一遍（单层解码），
            // 这里只剥标签、不再解实体（否则 "&amp;nbsp;" 会被二次解成空格）。
            .replace(Regex("<[^>]+>"), "")
            .trim()
            .ifEmpty { item.name }
        return Video(
            // v1.0.43 P0-5 跨组契约：id 改为 "mac:<stableHash16(api)>:<vodId>"，
            // 与源名/列表下标无关（改名/删源重加/列表重排不断链；stableHash16
            // 是 Data.kt 的 SHA-256 hex 前 16 字符，见 Store.stableMacVideoId）。
            id = "mac:${stableHash16(api)}:${item.id}",
            title = item.name,
            category = cat,
            type = cat,
            year = year,
            region = item.area.ifEmpty { "大陆" },
            genre = genre,
            rating = rating,
            status = item.remarks.ifEmpty { "更新中" },
            badge = "",
            episodes = eps,
            desc = desc,
            hot = 0,
            c1 = c1,
            c2 = c2,
            // 海报是真数据：vod_pic 原样传给 Coil 加载，不丢弃
            pic = normalizePicUrl(item.pic, api),
            // v1.0.31：海报 Referer 用源站 api 的 origin（防盗链图床 403 用）。
            picReferer = originOf(api),
        )
    }
}
