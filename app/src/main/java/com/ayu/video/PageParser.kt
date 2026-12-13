package com.ayu.video

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Base64

/**
 * 万能解析引擎，按 Ayu jable-go/parse_engine.go + parse_deep.go 移植：
 * 页面源码正则、eval 打包解包、base64/百分号/转义还原、苹果 CMS 播放器配置解码、
 * <video>/og:video/JSON-LD、file/src/source/hls/video_url 字段、iframe 跟进 2 层、
 * 同站外部脚本扫描、候选地址逐个验证（Referer 轮换、m3u8 画质列表、DRM 识别）。
 * 口径与 Ayu README 一致：解析的是页面里公开的播放地址，不处理 DRM 加密流，
 * 不绕过登录、付费或人机验证。
 */
object PageParser {

    val BROWSER_UA = MacCms.UA
    private const val DESKTOP_UA =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val MOBILE_UA =
        "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1"

    data class Variant(val label: String, val height: Int, val bandwidth: Int, val url: String)

    data class MediaSource(
        val url: String,
        var type: String, // hls | mp4 | auto
        val via: String,
        var ref: String = "",
        var verified: Boolean = false,
        var note: String = "",
        var variants: List<Variant> = emptyList(),
        var score: Int = 0,
    )

    data class Episode(val name: String, val page: String)

    data class ParseResult(
        val ok: Boolean,
        val error: String = "",
        val hint: String = "",
        val pageUrl: String = "",
        val title: String = "",
        val cover: String = "",
        val desc: String = "",
        val duration: String = "",
        val sources: List<MediaSource> = emptyList(),
        val episodes: List<Episode> = emptyList(),
    )

    // ---------- 正则（与 parse_engine.go / parse_deep.go 同款） ----------

    private val reMediaAbs = Regex(
        """https?://[^\s'"<>\\)]+?\.(?:m3u8|mp4|m4v|webm|flv|mkv)\b(?:\?[^\s'"<>\\)]*)?""",
        RegexOption.IGNORE_CASE,
    )
    private val reMediaRel = Regex(
        """['"]((?:\.{1,2}/|/)?[^\s'"<>\\]+?\.(?:m3u8|mp4|flv|mkv)\b(?:\?[^\s'"<>\\]*)?)['"]""",
        RegexOption.IGNORE_CASE,
    )
    private val reVideoSrc = Regex(
        """<(?:video|source)\b[^>]*?\bsrc\s*=\s*["']([^"']+)["']""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val reIframeSrc = Regex(
        """<iframe\b[^>]*?\b(?:data-src|src)\s*=\s*["']([^"']+)["']""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val reAtob = Regex("""atob\(\s*['"]([A-Za-z0-9+/=_-]{16,})['"]\s*\)""")
    private val reB64Lit = Regex("""['"]([A-Za-z0-9+/]{40,}={0,2})['"]""")
    private val rePctURL = Regex("""https?%3A%2F%2F[A-Za-z0-9%._~\-]+""", RegexOption.IGNORE_CASE)
    private val rePlayerCfg = Regex(
        """(?:player_[A-Za-z0-9_]+|player_data|MacPlayer)\s*=\s*(\{.*?\})\s*(?:;|</script>|\n)""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val rePlayerURL = Regex(
        """(?:new\s+(?:DPlayer|Artplayer|XGPlayer|Aliplayer|ckplayer|Player)\b[^;]{0,1000}?|\bvideo\s*:\s*\{[^{}]{0,400}?)\burl\s*:\s*["']([^"']+)["']""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val reJSONLDURL = Regex(
        """"(contentUrl|embedUrl)"\s*:\s*"([^"]+)"""",
        RegexOption.IGNORE_CASE,
    )
    private val reKeyedColon = Regex(
        """["']?\b(?:file|src|source|video_?url|hls_?url|hls|stream_?url|play_?url|m3u8_?url|mp4_?url|video_?src|sd|hd|fhd|uhd)["']?\s*:\s*["']((?:https?:)?//[^"'\s<>]+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val reKeyedAssign = Regex(
        """\b(?:video_?url|hls_?url|stream_?url|play_?url|m3u8_?url|mp4_?url|video_?src|source_?url|file_?url)\s*=\s*["']((?:https?:)?//[^"'\s<>]+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val reDataMedia = Regex(
        """\bdata-(?:video|video-url|video-src|m3u8|hls|stream|mp4|file|play-url|source)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val reLoadSource = Regex("""loadSource\(\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val reFromCharCode = Regex("""String\.fromCharCode\(\s*([0-9]+(?:\s*,\s*[0-9]+){5,})\s*\)""")
    private val reUnescapeJS = Regex("""(?:unescape|decodeURIComponent)\(\s*['"]([^'"]{8,})['"]\s*\)""")
    private val reRevURL = Regex("""[A-Za-z0-9%._~/?=&+\-:]{6,}//:s?ptth""", RegexOption.IGNORE_CASE)
    private val rePacked = Regex(
        """eval\(function\(p,a,c,k,e,[dr]\)\{.*?\}\('((?:\\.|[^'])*)',(\d+),(\d+),'((?:\\.|[^'])*)'\.split\('\|'\)""",
        RegexOption.DOT_MATCHES_ALL,
    )
    private val reAnyURL = Regex("""https?://(?:[^\s<>"'，。；、（）()]|\([^\s<>"'()]*\))+""", RegexOption.IGNORE_CASE)
    private val reBandwidth = Regex("""[,:]BANDWIDTH=(\d+)""", RegexOption.IGNORE_CASE)
    private val reResolution = Regex("""RESOLUTION=(\d+)x(\d+)""", RegexOption.IGNORE_CASE)
    private val reEpName = Regex(
        """^(?:第\s*\d{1,4}\s*[集话話期回章](?:\s*\S.{0,24})?|第\s*\d{1,4}|(?:ep|e)?\s*\d{1,4}|\d{1,4}\s*[集话話期]|正片|全集|完整版|高清|超清|蓝光|立即播放|立即观看|在线播放|播放|hd|bd|tc|hc|tv版|剧场版)$""",
        RegexOption.IGNORE_CASE,
    )
    private val reHexEsc = Regex("""\\x([0-9a-fA-F]{2})""")
    private val reUniEsc = Regex("""\\u([0-9a-fA-F]{4})""")
    private val reTitleTag = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val reH1 = Regex("""<h1[^>]*>(.*?)</h1>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val reMetaTag = Regex("""<meta\b[^>]+>""", RegexOption.IGNORE_CASE)
    private val reAttr = Regex("""\b([A-Za-z-]+)\s*=\s*["']([^"']*)["']""")
    private val reAnchor = Regex(
        """<a\b[^>]*?href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val reScriptSrc = Regex(
        """<script\b[^>]*?\bsrc\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val reForm = Regex(
        """<form\b([^>]*)>(.*?)</form>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val reInputTag = Regex("""<input\b[^>]*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    private val adFrameWords = listOf(
        "doubleclick", "googlesyndication", "adservice", "/ads/", "/ad/", "banner",
        "recaptcha", "googletagmanager", "facebook.com/plugins", "twitter.com/widgets",
        "histats", "popads", "exoclick", "juicyads", "trafficjunky", "adsterra", "disqus",
    )
    private val badMediaWords = listOf(
        "preview", "trailer", "teaser", "sample", "/ad/", "/ads/", "advert",
        "preroll", "intro", "loading", "logo", "thumb", "promo",
    )
    private val searchFieldNames = setOf(
        "q", "s", "kw", "keyword", "keywords", "wd", "key", "search", "searchword",
        "query", "k", "word", "text", "title", "searchkey", "search_key",
    )

    // ---------- 基础工具 ----------

    fun mediaTypeOf(raw: String): String {
        return try {
            val p = URL(raw).path.lowercase()
            when {
                p.endsWith(".m3u8") -> "hls"
                p.endsWith(".mp4") || p.endsWith(".m4v") || p.endsWith(".webm") ||
                    p.endsWith(".flv") || p.endsWith(".mkv") -> "mp4"
                else -> ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    fun originOf(raw: String): String {
        return try {
            val u = URL(raw)
            "${u.protocol}://${u.host}"
        } catch (_: Exception) {
            ""
        }
    }

    fun hostOf(raw: String): String = try { URL(raw).host } catch (_: Exception) { "" }

    fun resolveUrl(base: String, rel: String): String {
        // v1.0.13 修：页面里的 href 常写成 &amp;（HTML 转义），不还原就
        // 原样发给服务器——SOTVLA 的 detail.php?api_id=1&amp;vod_id=78806
        // 就是这么 404 的。真实 URL 里不会出现裸 &amp;（真 & 写成 %26）。
        val r = rel.trim().replace("&amp;", "&")
        if (r.isEmpty()) return ""
        if (r.startsWith("//")) {
            return try { URL(base).protocol + ":" + r } catch (_: Exception) { "" }
        }
        return try { URL(URL(base), r).toString() } catch (_: Exception) { "" }
    }

    fun sameSite(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        if (a.equals(b, ignoreCase = true)) return true
        return a.endsWith(".$b", ignoreCase = true) || b.endsWith(".$a", ignoreCase = true)
    }

    /** v1.0.101 P1-11：大小写不敏感取头（纯函数）——配置里写
     * 小写 referer/user-agent 时精确匹配会静默丢头。 */
    internal fun headerOf(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    /**
     * v1.0.101 P1-11：敏感头跨站剥离（纯函数）——headers 是站点
     * 配置头（属于 originUrl 那站），抓 iframe/脚本/候选地址到别的
     * 站时 Cookie/Authorization 不带过去；Referer/Origin/UA 保留
     * （防盗链靠它们）。同站（含子域/父域）原样；origin 取不到
     * host 时剥敏感头（保安全，不挡抓取）。
     */
    internal fun headersForTarget(
        headers: Map<String, String>,
        originUrl: String,
        targetUrl: String,
    ): Map<String, String> {
        val originHost = hostOf(originUrl)
        val targetHost = hostOf(targetUrl)
        if (originHost.isNotEmpty() && targetHost.isNotEmpty() &&
            sameSite(originHost, targetHost)
        ) return headers
        return headers.filterKeys {
            !it.equals("Cookie", ignoreCase = true) &&
                !it.equals("Authorization", ignoreCase = true)
        }
    }

    /** 拒绝内网/本机地址（与 Ayu validRemoteURL 口径一致） */
    // v1.0.44 P1-47：全局测试开关已删——SSRF 守卫不再留
    // 测试后门。测试放行本机地址只用 validRemoteUrl(raw, allowLocal = true)
    // 参数（AppHttp.get/getText 同款参数），或走 public.test + AppDns
    // 缓存（见 Audit43NetTest：主机名看似公网，OkHttp 按缓存连本机）。
    // 注意：MacCms 解析链与 LocalProxy.serve 内部调的是无参版
    // validRemoteUrl、没有 allowLocal 参数，见各测试文件的迁移说明。

    /**
     * v1.0.43 P1-47：inet_aton 语义的手工 IPv4 字面量解析——
     * 1~4 段，每段十进制 / 0 前缀八进制 / 0x 前缀十六进制；单数字是
     * 32 位整体（如 2130706433 = 127.0.0.1）。非法返回 null（当主机名处理）。
     * 必须手工解析：JDK 的 InetAddress.getByName 不认 0x7f.0.0.1 这类
     * 十六进制段（直接抛 UnknownHostException），0177.0.0.1 会被当成
     * 十进制的 177.0.0.1——单靠它挡不住编码绕过（JVM 实测，2026-12-08）。
     */
    internal fun parseIpv4Literal(host: String): Long? {
        if (host.isEmpty()) return null
        // v1052 part2 P1-02：尾点主机名（"127.0.0.1."）先去掉末尾的点再解析，
        // 否则 split 出 5 段（含空串）返回 null，被当成公网主机名放行。
        val host = host.trimEnd('.')
        if (host.isEmpty()) return null
        val parts = host.split(".")
        if (parts.size > 4 || parts.any { it.isEmpty() }) return null
        val vals = LongArray(parts.size)
        for ((i, p) in parts.withIndex()) {
            val v: Long = when {
                p.startsWith("0x", ignoreCase = true) -> {
                    val hex = p.substring(2)
                    if (hex.isEmpty() ||
                        hex.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }
                    ) return null
                    hex.toLongOrNull(16) ?: return null
                }
                p.length > 1 && p[0] == '0' -> {
                    if (p.any { it !in '0'..'7' }) return null
                    p.toLongOrNull(8) ?: return null
                }
                p.all { it in '0'..'9' } -> p.toLongOrNull(10) ?: return null
                else -> return null
            }
            if (v < 0 || v > 0xFFFFFFFFL) return null
            vals[i] = v
        }
        val n = parts.size
        for (i in 0 until n - 1) if (vals[i] > 255) return null
        val lastMax = when (n) {
            1 -> 0xFFFFFFFFL
            2 -> 0xFFFFFFL
            3 -> 0xFFFFL
            else -> 255L
        }
        if (vals[n - 1] > lastMax) return null
        var ip = 0L
        for (i in 0 until n - 1) ip = ip or (vals[i] shl (24 - 8 * i))
        ip = ip or vals[n - 1]
        return ip
    }

    /**
     * v1.0.43 P1-47：host 字面量是不是回环/内网/链路本地地址。
     * v4 走上面的手工解析；v6（含冒号的才是字面量）调
     * InetAddress.getByName——字面量解析不触发 DNS，
     * ::ffff:127.0.0.1 这类映射地址能正确判为回环。
     * 主机名返回 false（不做 DNS 解析：每次 validRemoteUrl 都解析
     * 既慢又依赖 DNS，DNS 重绑定也不靠这一层挡）。
     */
    internal fun isPrivateOrLoopbackLiteral(host: String): Boolean {
        if (host.contains(":")) {
            // IPv6 字面量；冒号 host 却解析不出——不是合法主机名，拒掉。
            return try {
                val a = InetAddress.getByName(host)
                a.isLoopbackAddress || a.isSiteLocalAddress ||
                    a.isLinkLocalAddress || a.isAnyLocalAddress
            } catch (_: Exception) {
                true
            }
        }
        val ip = parseIpv4Literal(host) ?: return false
        val b0 = (ip ushr 24) and 0xFF
        return b0 == 127L || b0 == 10L || b0 == 0L ||
            ((ip ushr 16) and 0xFFFF) == 0xC0A8L || // 192.168/16
            ((ip ushr 16) and 0xFFFF) == 0xA9FEL || // 169.254/16
            ((ip ushr 20) and 0xFFFL) == 0xAC1L // 172.16/12
    }

    /**
     * v1.0.43 P0-11：重定向起点本身就是本机/内网地址时，跳到本机地址
     * 不算提权（调用方本来就在请求本机，如本地 HttpServer 单测）；
     * 公网起点跳到本机一律拒。供手动跟随重定向的各处共用。
     */
    internal fun redirectMayGoLocal(startUrl: String): Boolean = !validRemoteUrl(startUrl)

    /**
     * v1.0.43 P0-11：重定向目标是否可跟随（纯函数，可单测）——
     * AppHttp.get / fetchImportBytes / fetchConfigBytes 三处跟随点
     * 共用这一个判定，不各写一份。公网起始跳到内网/本机一律拒；
     * 起始本身是本机/内网时跳到本机放行（无提权）。
     */
    internal fun redirectTargetAllowed(startUrl: String, nextUrl: String, allowLocal: Boolean = false): Boolean =
        validRemoteUrl(nextUrl, allowLocal || redirectMayGoLocal(startUrl))

    /** v1.0.29 P1：allowLocal=true 时放行局域网地址（用户导入的直播源），
     * 供直播校验用；点播与解析仍只认公网。
     * v1.0.43 P1-47：内网判定改按解析后的地址判——0x7f.0.0.1、
     * 2130706433（十进制 IP）、0177.0.0.1（八进制）、::ffff:127.0.0.1
     * 等编码绕过全部挡掉（以前只做 127./10./192.168. 等字符串前缀匹配）。
     * 只看 host 字面量，不做 DNS 解析。 */
    /**
     * v1.0.106：自家 LocalProxy 形状一律放行——127.0.0.1 任意实际
     * 端口的 /s/<16hex> 与 /proxy?do= 是我们自己生成的播放地址，
     * 被内网拦截误杀过（哔哩 B站线路 127.0.0.1:9978/s/… 报地址
     * 无效）。外部内网地址仍拦（形状不符即不放行）。
     */
    fun isOwnLocalProxyShape(raw: String): Boolean {
        val u = try { URL(raw.trim()) } catch (_: Exception) { return false }
        if (u.protocol != "http" && u.protocol != "https") return false
        if (u.host.lowercase().trimEnd('.') != "127.0.0.1") return false
        if (Regex("^/s/[0-9a-f]{16}$").matches(u.path)) return u.query.isNullOrEmpty()
        return u.path == "/proxy" && u.query?.contains("do=") == true
    }

    fun validRemoteUrl(raw: String, allowLocal: Boolean = false): Boolean {
        if (isOwnLocalProxyShape(raw)) return true
        return try {
            val u = URL(raw)
            if (u.protocol != "http" && u.protocol != "https") return false
            // v1052 part2 P1-02：判前去掉 host 末尾的点——"localhost." /
            // "127.0.0.1." 与无点写法是同一主机，DoH 会把前者解析到 127.0.0.1。
            val h = u.host.lowercase().trimEnd('.')
            if (h.isEmpty()) return false
            if (allowLocal) return true
            if (h == "localhost") return false
            if (isPrivateOrLoopbackLiteral(h)) return false
            true
        } catch (_: Exception) {
            false
        }
    }

    /**
     * v1.0.75：播放地址规整（纯函数，可单测）——TVBox 那套先规整再播，
     * 不先拦：trim → 去掉内嵌 \r/\n → 空格转义为 %20 → 相对地址与
     * 协议相对地址按 base（源站 api 的 scheme+host）补全；规整完再走
     * validRemoteUrl 校验，仍无效（空、非 http(s)、localhost/内网 IP）
     * 才报“地址无效”。v1.0.2 那道关（raw 含空格/换行或 validRemoteUrl
     * 为 false 就直接拦）把相对地址、带空格的地址也拦了——能播的片
     * 报“地址无效”，本函数就是修那道关（见 NOTES.md §69）。
     * v1.0.76：最先加 JSON 数组一步（TVBoxOS VodController.firstUrlByArray）——
     * 源站给的播放地址可能是 `[清晰度, 真实地址]` 的 JSON 数组（如瓜子源
     * 《我家有个孙悟空》的 `["1080","https://vd.wmvbo.com/…/decry/vd/…"]`），
     * 整串当 URL 校验必然失败；先抽出第一个含 "http" 的字符串元素再走
     * 现有规整。解析失败或找不到含 "http" 的元素时原样返回 raw，让下游
     * “地址无效”如实报错（带原地址），不编造地址；proxy:// 元素跳过
     * （TVBoxOS 自家代理 scheme，我们的 LocalProxy 不认它）。
     * - "//host/path" → "<base-scheme>://host/path"
     * - "/path" → "<base-scheme>://<base-host>/path"
     * - 无 scheme 且首段像域名/IP（"cdn.example.com/x"、"1.2.3.4/x"）
     *   → 只补 scheme；无 scheme 的其他（"vodplay/…"）→ 当站内路径补全。
     * - 已有 scheme（http(s)/video:/magnet:/rtmp:…）→ 只做前三步，
     *   原样返回，下游的协议分支（video: 去前缀、磁力报不支持）不受影响。
     * - base 为空或解析不出 http(s) origin 时只做前三步，不补全
     *   （相对地址仍无效，诚实报“地址无效”，不编造域名）。
     */
    fun normalizePlayUrl(raw: String, base: String?): String {
        // v1.0.76：JSON 数组一步（见上）——trim 后的 raw 以 `[` 开头时先抽
        // 地址；抽不到原样返回 raw（不进下面的 %20/补全，免得把 JSON 串改
        // 得面目全非，下游“地址无效”才能如实报出原地址）。
        val trimmed = raw.trim()
        // v1.0.106：thunder:// 解出真实地址（Base64 AA…ZZ），解出
        // http 直链直接播、magnet/ed2k 交下游 Thunder 模块分支。
        if (ThunderLink.isThunderUrl(trimmed)) {
            ThunderLink.decodeThunder(trimmed)?.let { return normalizePlayUrl(it, base) }
        }
        val input = if (trimmed.startsWith("[")) {
            firstUrlByJsonArray(trimmed) ?: return raw
        } else {
            trimmed
        }
        var url = input.replace("\r", "").replace("\n", "").replace(" ", "%20")
        if (url.isEmpty()) return ""
        // 已有 scheme（冒号在第一个斜杠之前，如 http:/video:/magnet:）→ 不动。
        // 注意：冒号前含点号的不是 scheme，是裸域名的端口（"cdn.example.com:8080/x"），
        // 不能当 scheme 原样返回，否则补全丢了（v1.0.75 单测 bareHost 钉死）。
        val colonIdx = url.indexOf(':')
        val slashIdx = url.indexOf('/')
        val schemePrefix = if (colonIdx > 0) url.substring(0, colonIdx) else ""
        if (colonIdx > 0 && (slashIdx < 0 || colonIdx < slashIdx) && !schemePrefix.contains('.')) return url
        val origin = baseOrigin(base) ?: return url
        val scheme = origin.substringBefore("://")
        return when {
            url.startsWith("//") -> "$scheme:$url"
            url.startsWith("/") -> origin + url
            looksLikeHost(url.substringBefore('/').substringBefore(':')) -> "$scheme://$url"
            else -> "$origin/$url"
        }
    }

    /**
     * v1.0.76：TVBoxOS VodController.firstUrlByArray 的 Kotlin 等价实现——
     * JSON 数组里取第一个含 "http" 的字符串元素；元素是嵌套数组或 JSON 对象
     * 时递归找第一个含 "http" 的字符串值。找不到或解析失败返回 null。
     * 与 TVBoxOS 的两点不同：① proxy:// 元素跳过（TVBoxOS 自家代理 scheme，
     * 我们的 LocalProxy 不认它，抽出来也播不了）；② 抽出的元素带 video://
     * 前缀时去掉（TVBoxOS normalizePlayerResult 同款，与 MacCms 的 video:
     * 处理一致）。来源与许可证见 NOTES.md §70。
     */
    internal fun firstUrlByJsonArray(json: String): String? {
        return try {
            firstHttpString(JSONArray(json))
        } catch (_: Exception) {
            null
        }
    }

    private fun firstHttpString(value: Any?): String? {
        return when (value) {
            is String -> {
                if (value.startsWith("proxy://")) return null
                if (!value.contains("http")) return null
                if (value.startsWith("video://")) value.substring(8) else value
            }
            is JSONArray -> {
                for (i in 0 until value.length()) {
                    firstHttpString(value.opt(i))?.let { return it }
                }
                null
            }
            is JSONObject -> {
                val keys = value.keys()
                while (keys.hasNext()) {
                    firstHttpString(value.opt(keys.next()))?.let { return it }
                }
                null
            }
            else -> null
        }
    }

    /** v1.0.75：base（源站 api 地址）→ "scheme://host[:port]"（纯函数，可单测）。 */
    internal fun baseOrigin(base: String?): String? {
        if (base.isNullOrBlank()) return null
        return try {
            val u = URL(base.trim())
            if (u.protocol != "http" && u.protocol != "https") return null
            val host = u.host?.takeIf { it.isNotEmpty() } ?: return null
            val port = if (u.port != -1) ":${u.port}" else ""
            // v1.0.89：相对播放地址补全保留 base 的 userinfo。
            val auth = u.userInfo?.takeIf { it.isNotEmpty() }?.let { "$it@" } ?: ""
            "${u.protocol}://$auth$host$port"
        } catch (_: Exception) {
            null
        }
    }

    /** v1.0.75：首段像不像域名/IP（纯函数，可单测）——末段全字母且 ≥2 位
     * （com/cn/net…；"a.m3u8" 的 m3u8 含数字，不算），或 IPv4 字面量。 */
    internal fun looksLikeHost(firstSegment: String): Boolean {
        val seg = firstSegment.trimEnd('.')
        if (seg.isEmpty()) return false
        if (parseIpv4Literal(seg) != null) return true
        val tld = seg.substringAfterLast('.', "")
        return tld.length >= 2 && tld.all { it.isLetter() } && seg.contains('.')
    }

    /** v1.0.75：失败原因里的原地址——压成单行、截断到约 120 字（纯函数，可单测）。 */
    fun reasonUrlSnippet(raw: String): String =
        raw.replace('\r', ' ').replace('\n', ' ').trim().take(120)

    fun htmlUnescape(s: String): String {
        var out = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&#x27;", "'")
        out = Regex("&#(\\d+);").replace(out) {
            val n = it.groupValues[1].toIntOrNull() ?: return@replace it.value
            // v1052 part2 P2-25：超 BMP 码点（>0xFFFF）不能用 Char（只取低 16
            // 位，😀 会变成私用区字符）；代理区码点按原值返回，不产出孤代理。
            codePointToString(n) ?: it.value
        }
        out = Regex("&#x([0-9a-fA-F]+);").replace(out) {
            val n = it.groupValues[1].toIntOrNull(16) ?: return@replace it.value
            codePointToString(n) ?: it.value
        }
        return out
    }

    /** 码点 → 字符串：有效标量值用 Character.toChars（超 BMP 成代理对）；0 与代理区返回 null（调用方保留原文）。 */
    internal fun codePointToString(n: Int): String? {
        if (n < 1 || n >= 0x110000) return null
        if (n in 0xD800..0xDFFF) return null
        return String(Character.toChars(n))
    }

    /** JS unescape 口径的百分号解码：'+' 保持原样（URLDecoder 会把它变成空格，破坏 token/base64） */
    internal fun unescapeKeepPlus(s: String): String =
        URLDecoder.decode(s.replace("+", "%2B"), "UTF-8")

    fun deEscape(s: String): String {
        return s.replace("\\/", "/").replace("\\u002F", "/").replace("\\u002f", "/")
            .replace("\\u0026", "&").replace("\\u003D", "=").replace("\\u003d", "=")
            .replace("\\x2F", "/").replace("\\x2f", "/")
            .replace("&amp;", "&").replace("&#x2F;", "/").replace("&#47;", "/")
    }

    fun decodeJsEscapes(s: String): String {
        if (!s.contains("\\x") && !s.contains("\\u")) return s
        var out = reHexEsc.replace(s) {
            val n = it.groupValues[1].toIntOrNull(16) ?: return@replace it.value
            n.toChar().toString()
        }
        out = reUniEsc.replace(out) {
            val n = it.groupValues[1].toIntOrNull(16) ?: return@replace it.value
            n.toChar().toString()
        }
        return out
    }

    private fun jsUnquote(s: String): String {
        val b = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] != '\\' || i + 1 >= s.length) {
                b.append(s[i])
                i++
                continue
            }
            i++
            when (s[i]) {
                'n' -> b.append('\n')
                'r' -> b.append('\r')
                't' -> b.append('\t')
                else -> b.append(s[i])
            }
            i++
        }
        return b.toString()
    }

    private const val PACK_DIGITS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"
    private val reWord = Regex("""\b\w+\b""")

    private fun parseBaseN(word: String, radix: Int): Int? {
        var v = 0L
        for (ch in word) {
            val d = PACK_DIGITS.indexOf(ch)
            if (d < 0 || d >= radix) return null
            v = v * radix + d
            if (v > Int.MAX_VALUE) return null
        }
        return v.toInt()
    }

    /** Dean Edwards eval 打包解包：单遍替换，词典里含 $ 或 \ 也不会被当成替换语法 */
    fun unpackPackedEval(script: String): String {
        val m = rePacked.find(script) ?: return script
        return try {
            val payload = jsUnquote(m.groupValues[1])
            val radix = m.groupValues[2].toIntOrNull() ?: return script
            if (radix < 2 || radix > 62) return script
            val words = jsUnquote(m.groupValues[4]).split("|")
            reWord.replace(payload) { w ->
                val idx = parseBaseN(w.value, radix)
                if (idx != null && idx < words.size && words[idx].isNotEmpty()) words[idx] else w.value
            }
        } catch (_: Exception) {
            script
        }
    }

    private fun tryDecodeB64(s: String): String? {
        val t = s.trim()
        if (t.length < 8) return null
        val padded = t + "=".repeat((4 - t.length % 4) % 4)
        val decoders = listOf(
            { x: String -> Base64.getDecoder().decode(x) },
            { x: String -> Base64.getUrlDecoder().decode(x) },
            { x: String -> Base64.getMimeDecoder().decode(x) },
        )
        for (d in decoders) {
            try {
                val b = d(padded)
                if (b.size > 8) {
                    val str = String(b, Charsets.UTF_8)
                    if (str.contains("http") || str.contains(".m3u8") || str.contains(".mp4")) return str
                }
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** 页面文本的各种“还原版本”：转义还原、eval 解包、base64、百分号编码 */
    fun textVariants(body: String): List<String> {
        val out = mutableListOf(deEscape(body))
        rePacked.findAll(body).take(8).forEach { m ->
            val un = unpackPackedEval(m.value)
            if (un != m.value) out.add(deEscape(un))
        }
        val seen = mutableSetOf<String>()
        fun decode(s: String) {
            if (seen.contains(s) || seen.size >= 40) return
            seen.add(s)
            tryDecodeB64(s)?.let { out.add(deEscape(it)) }
        }
        reAtob.findAll(body).take(20).forEach { decode(it.groupValues[1]) }
        reB64Lit.findAll(body).take(40).forEach { decode(it.groupValues[1]) }
        rePctURL.findAll(body).take(20).forEach { m ->
            try {
                out.add(URLDecoder.decode(m.value, "UTF-8"))
            } catch (_: Exception) {
            }
        }
        out.addAll(extraVariants(body))
        return out
    }

    private fun extraVariants(body: String): List<String> {
        val out = mutableListOf<String>()
        fun useful(t: String) = t.contains("http") || t.contains("m3u8") || t.contains(".mp4")
        val d = decodeJsEscapes(body)
        if (d != body && useful(d)) out.add(deEscape(d))
        reFromCharCode.findAll(body).take(10).forEach { m ->
            val sb = StringBuilder()
            m.groupValues[1].split(",").forEach { n ->
                val v = n.trim().toIntOrNull()
                // v1052 part2 P2-25：同 htmlUnescape，超 BMP 用代理对、代理区跳过。
                if (v != null) codePointToString(v)?.let { sb.append(it) }
            }
            val t = sb.toString()
            if (useful(t)) out.add(deEscape(t))
        }
        reUnescapeJS.findAll(body).take(10).forEach { m ->
            try {
                val t = unescapeKeepPlus(m.groupValues[1])
                if (t != m.groupValues[1] && useful(t)) out.add(deEscape(t))
            } catch (_: Exception) {
            }
        }
        reRevURL.findAll(body).take(10).forEach { m ->
            val t = m.value.reversed()
            if (useful(t)) out.add(t)
        }
        return out
    }

    /** 苹果 CMS 播放器配置解码：player_xxx = {url, encrypt}，encrypt 1=unescape，2=base64+unescape */
    fun playerConfigUrls(body: String): List<String> {
        val out = mutableListOf<String>()
        rePlayerCfg.findAll(body).take(6).forEach { m ->
            try {
                val cfg = JSONObject(m.groupValues[1])
                var raw = cfg.optString("url")
                if (raw.isEmpty()) return@forEach
                val enc = when (val e = cfg.opt("encrypt")) {
                    is Number -> e.toInt()
                    is String -> e.toIntOrNull() ?: 0
                    else -> 0
                }
                when (enc) {
                    1 -> raw = try { unescapeKeepPlus(raw) } catch (_: Exception) { raw }
                    2 -> {
                        try {
                            raw = String(Base64.getDecoder().decode(raw), Charsets.UTF_8)
                            raw = try { unescapeKeepPlus(raw) } catch (_: Exception) { raw }
                        } catch (_: Exception) {
                        }
                    }
                }
                out.add(deEscape(raw))
            } catch (_: Exception) {
            }
        }
        return out
    }

    // ---------- 候选收集 ----------

    private class CandSet {
        val seen = mutableSetOf<String>()
        val list = mutableListOf<MediaSource>()
        var autoN = 0

        fun add(raw: String, base: String, via: String, defaultType: String) {
            var r = htmlUnescape(deEscape(raw.trim())).trim('\'', '"')
            r = r.removePrefix("function/0/")
            if (badMediaRaw(r)) return
            val abs = resolveUrl(base, r)
            if (abs.isEmpty()) return
            val u = try { URL(abs) } catch (_: Exception) { return }
            if (u.host.isEmpty() || (u.protocol != "http" && u.protocol != "https")) return
            var typ = mediaTypeOf(abs)
            if (typ.isEmpty()) {
                val ext = u.path.substringAfterLast('.', "").lowercase()
                if (ext in setOf("jpg", "jpeg", "png", "gif", "webp", "svg", "js", "css", "html", "htm", "swf", "ico")) return
                typ = defaultType
            }
            if (typ.isEmpty() || seen.contains(abs)) return
            if (typ == "auto") {
                if (autoN >= 10) return
                autoN++
            }
            seen.add(abs)
            list.add(MediaSource(abs, typ, via))
        }
    }

    private fun badMediaRaw(raw: String): Boolean {
        if (raw.isEmpty() || raw.any { it == '{' || it == '}' || it == '$' || it == '<' || it == '>' || it == ' ' || it == '\t' || it == '\r' || it == '\n' } ||
            raw.contains("%7B")
        ) return true
        val low = raw.lowercase()
        return low.startsWith("data:") || low.startsWith("blob:") || low.startsWith("javascript:")
    }

    /** 地址里带预告/广告/片头等词（与 scoreSource 的扣分词表同一份）。 */
    fun isBadMediaUrl(url: String): Boolean {
        val low = url.lowercase()
        return badMediaWords.any { low.contains(it) }
    }

    private fun isAdFrame(raw: String): Boolean {
        val low = raw.lowercase()
        return adFrameWords.any { low.contains(it) }
    }

    fun collectMedia(body: String, pageUrl: String): Pair<List<MediaSource>, List<String>> {
        val cs = CandSet()
        val iframes = mutableListOf<String>()
        val iframeSeen = mutableSetOf<String>()
        fun addFrame(raw: String) {
            val r = htmlUnescape(deEscape(raw.trim()))
            if (badMediaRaw(r) || r.startsWith("about:")) return
            val abs = resolveUrl(pageUrl, r)
            if (abs.isEmpty()) return
            val u = try { URL(abs) } catch (_: Exception) { return }
            if (u.host.isEmpty() || (u.protocol != "http" && u.protocol != "https") ||
                isAdFrame(abs) || iframeSeen.contains(abs) || abs == pageUrl
            ) return
            iframeSeen.add(abs)
            iframes.add(abs)
        }
        fun classify(raw: String, via: String, defaultType: String) {
            val r = htmlUnescape(deEscape(raw.trim()))
            if (badMediaRaw(r)) return
            val abs = resolveUrl(pageUrl, r)
            if (abs.isEmpty()) return
            if (mediaTypeOf(abs).isNotEmpty()) {
                cs.add(abs, pageUrl, via, "")
            } else if (defaultType.isNotEmpty()) {
                cs.add(abs, pageUrl, via, defaultType)
            } else {
                addFrame(abs)
            }
        }

        playerConfigUrls(body).forEach { classify(it, "播放器配置", "") }
        metaContents(body).forEach { (key, value) ->
            if (key in setOf("og:video", "og:video:url", "og:video:secure_url", "twitter:player:stream", "twitter:player")) {
                classify(value, "meta标签", "")
            }
        }
        val deBody = deEscape(body)
        reJSONLDURL.findAll(deBody).take(10).forEach { m ->
            if (m.groupValues[1].equals("contentUrl", ignoreCase = true)) classify(m.groupValues[2], "JSON-LD", "")
            else addFrame(m.groupValues[2])
        }
        reVideoSrc.findAll(deBody).take(20).forEach { classify(it.groupValues[1], "video标签", "mp4") }
        reDataMedia.findAll(deBody).take(20).forEach { classify(it.groupValues[1], "data属性", "auto") }
        reLoadSource.findAll(deBody).take(10).forEach { classify(it.groupValues[1], "loadSource", "hls") }
        rePlayerURL.findAll(deBody).take(10).forEach { classify(it.groupValues[1], "播放器配置·url", "auto") }
        textVariants(body).forEachIndexed { i, t ->
            val via = if (i > 0) "脚本解码" else "页面源码"
            reKeyedColon.findAll(t).take(40).forEach { classify(it.groupValues[1], "$via·字段", "auto") }
            reKeyedAssign.findAll(t).take(20).forEach { classify(it.groupValues[1], "$via·字段", "auto") }
            reMediaAbs.findAll(t).take(60).forEach { cs.add(it.value, pageUrl, via, "") }
            reMediaRel.findAll(t).take(60).forEach { cs.add(it.groupValues[1], pageUrl, via, "") }
        }
        reIframeSrc.findAll(deBody).take(20).forEach { m ->
            val abs = resolveUrl(pageUrl, htmlUnescape(m.groupValues[1].trim()))
            if (abs.isNotEmpty()) {
                try {
                    val u = URL(abs)
                    u.query?.split("&")?.forEach { kv ->
                        val v = kv.substringAfter("=", "")
                        if (v.startsWith("http")) {
                            val dec = try { URLDecoder.decode(v, "UTF-8") } catch (_: Exception) { v }
                            if (mediaTypeOf(dec).isNotEmpty()) cs.add(dec, pageUrl, "解析接口参数", "")
                        }
                    }
                } catch (_: Exception) {
                }
            }
            addFrame(abs)
        }
        return cs.list to iframes
    }

    private fun metaContents(body: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        reMetaTag.findAll(body).forEach { m ->
            val attrs = mutableMapOf<String, String>()
            reAttr.findAll(m.value).forEach { attrs[it.groupValues[1].lowercase()] = it.groupValues[2] }
            val key = attrs["property"] ?: attrs["name"] ?: return@forEach
            val content = attrs["content"] ?: return@forEach
            out.add(key.lowercase() to content)
        }
        return out
    }

    fun scoreSource(s: MediaSource) {
        var sc = 50
        if (s.type == "hls") sc += 50
        val low = s.url.lowercase()
        if (badMediaWords.any { low.contains(it) }) sc -= 70
        if (listOf("master", "playlist", "index", "main").any { low.contains(it) }) sc += 5
        when {
            // v1.0.100：rules include 命中 +5（栖影候选评分同款）。
            s.via.startsWith("规则命中") -> sc += 5
            s.via.startsWith("播放器配置") -> sc += 30
            s.via.startsWith("video标签") -> sc += 20
            s.via.startsWith("meta标签") || s.via.startsWith("JSON-LD") -> sc += 15
        }
        s.score = sc
    }

    fun rankSources(list: List<MediaSource>): List<MediaSource> {
        list.forEach { scoreSource(it) }
        return list.sortedWith(compareByDescending<MediaSource> { it.score })
    }

    fun hasGoodSource(list: List<MediaSource>): Boolean {
        list.forEach { scoreSource(it) }
        return list.any { it.type != "auto" && it.score > 0 }
    }

    fun pageMeta(body: String, pageUrl: String): Triple<String, String, String> {
        val metas = metaContents(body)
        var title = metas.firstOrNull { it.first == "og:title" }?.second ?: ""
        if (title.isEmpty()) {
            title = reH1.find(body)?.groupValues?.getOrNull(1)?.let { stripTags(it).trim() } ?: ""
        }
        if (title.isEmpty()) {
            title = reTitleTag.find(body)?.groupValues?.getOrNull(1)?.let { stripTags(it).trim() } ?: ""
        }
        var cover = metas.firstOrNull { it.first == "og:image" || it.first == "twitter:image" }?.second ?: ""
        if (cover.isEmpty()) {
            cover = reVideoSrc.find(body)?.groupValues?.getOrNull(1) ?: ""
        }
        cover = cover.trim()
        if (cover.isNotEmpty() && !cover.startsWith("data:")) cover = resolveUrl(pageUrl, cover) else cover = ""
        var desc = metas.firstOrNull { it.first == "og:description" }?.second ?: ""
        return Triple(cleanTitle(title), cover, desc.trim())
    }

    private fun stripTags(s: String): String = s.replace(Regex("<[^>]+>"), "").let { htmlUnescape(it) }

    private fun cleanTitle(t: String): String {
        return stripTags(t).trim().replace(Regex("\\s+"), " ")
    }

    fun extractEpisodes(body: String, pageUrl: String): List<Episode> {
        val out = mutableListOf<Episode>()
        val seen = mutableSetOf<String>()
        val host = hostOf(pageUrl)
        // v1.0.43 P2-22：以前是 forEach 里 `if (out.size >= 40) return@forEach`，
        // 只跳过本次循环、不终止扫描，400 个锚点会全扫完；改成 for + break，
        // 满 40 条就真正停。
        for (m in reAnchor.findAll(body).take(400)) {
            if (out.size >= 40) break
            val href = m.groupValues[1].trim()
            val text = stripTags(m.groupValues[2]).trim()
            if (text.isEmpty() || !reEpName.matches(text)) continue
            val abs = resolveUrl(pageUrl, href)
            if (abs.isEmpty() || seen.contains(abs)) continue
            if (host.isNotEmpty() && !sameSite(host, hostOf(abs))) continue
            seen.add(abs)
            out.add(Episode(text, abs))
        }
        return out
    }

    // ---------- 联网 ----------

    /**
     * 取页面：10 秒超时、6 MiB 上限，返回（正文，最终地址）。
     * v1.0.43 P1-34：改走 AppHttp 共享单例（连接池/AppDns/信任全部证书），
     * 不再自建 HttpURLConnection；重定向由 AppHttp 统一手动跟随 + 复检。
     * v1.0.43 P1-35：超时 20 秒→10 秒；limitBytes 供 deepScan 传 1MB
     * （单脚本上限 6MB→1MB）。超限 body 按旧行为静默截断到上限
     * （页面/脚本截断后解析不到就当没找到，不因此报超限错）。
     */
    suspend fun fetchPage(
        urlStr: String,
        ref: String,
        ua: String,
        limitBytes: Int = 6 * 1024 * 1024,
        // v1.0.47 P1-12：超时可调——SiteDetect.detect 把剩余总预算传进来，
        // 不再固定 10 秒（默认 10 秒不动，其他调用方不受影响）。
        timeoutMs: Int = 10_000,
        extra: Map<String, String> = emptyMap(),
        // v1.0.101：extra 头属于哪站（跨站剥 Cookie/Authorization）；
        // 空表示就属于 urlStr 本站。
        extraOrigin: String = "",
    ): Pair<String, String> =
        withContext(Dispatchers.IO) {
            val headers = mutableMapOf(
                "User-Agent" to ua,
                "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
                "Accept-Language" to "zh-CN,zh;q=0.9,en;q=0.8",
            )
            headersForTarget(extra, extraOrigin.ifEmpty { urlStr }, urlStr).forEach { (k, v) ->
                if (v.isNotEmpty() && !k.equals("User-Agent", true) && !k.equals("Referer", true) &&
                    !k.equals("Host", true) && !k.equals("Content-Length", true) &&
                    !k.equals("Accept", true) && !k.equals("Range", true)
                ) headers[k] = v
            }
            if (ref.isNotEmpty()) headers["Referer"] = ref
            val r = AppHttp.get(urlStr, headers, timeoutMs, limitBytes)
            if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
            r.text() to r.finalUrl
        }

    private data class Analysis(
        val sources: List<MediaSource>,
        val iframes: List<String>,
        val meta: Triple<String, String, String>,
        val finalUrl: String,
        val body: String,
    )

    /** v1.0.96：距总时限还剩多少毫秒（纯函数，可测）；阻塞请求
     * 的超时一律按它封顶，静态解析孤儿不再超时后继续占带宽。 */
    internal fun remainingMs(deadlineMs: Long, nowMs: Long = System.currentTimeMillis()): Long =
        (deadlineMs - nowMs).coerceAtLeast(0L)

    private suspend fun fetchAndAnalyze(
        rawUrl: String,
        ref: String,
        headers: Map<String, String> = emptyMap(),
        overallDeadlineMs: Long = Long.MAX_VALUE,
        headersOrigin: String = "",
    ): Analysis? {
        // v1.0.43 P1-35：总墙钟预算 15 秒，步间检查——以前 3 个 UA 各调
        // 一次 fetchPage（20 秒）+ deepScan（4 脚本 × 20 秒），单页最坏
        // 300 秒，resolveViaParses 的 15 秒兜底标称完全失真。
        // v1.0.96：再与 parseUrl 总时限取小，单次 fetch 超时按剩余
        // 封顶——v1.0.95 把页面数/深度/脚本数调大后，阻塞请求可
        // 超出外层 15 秒继续跑，起播/换线后还在抢带宽。
        val deadlineMs = minOf(System.currentTimeMillis() + 15_000L, overallDeadlineMs)
        var best: Analysis? = null
        var lastErr: Exception? = null
        // v1.0.15 阶段 6：站点配置了 User-Agent 就先用它抓（有的站只认自己的 UA），
        // 抓不到再按旧顺序换桌面/移动 UA 轮换。
        val uas = listOf(headerOf(headers, "User-Agent") ?: BROWSER_UA, DESKTOP_UA, MOBILE_UA).distinct()
        for (ua in uas) {
            if (System.currentTimeMillis() >= deadlineMs) break
            try {
                val (body, finalUrl) = fetchPage(
                    rawUrl, ref, ua,
                    timeoutMs = remainingMs(deadlineMs).coerceIn(1L, 10_000L).toInt(),
                    extra = headers,
                    extraOrigin = headersOrigin.ifEmpty { rawUrl },
                )
                val (sources, iframes) = collectMedia(body, finalUrl)
                val meta = pageMeta(body, finalUrl)
                val cur = Analysis(sources, iframes, meta, finalUrl, body)
                val prev = best
                if (prev == null || sources.size + iframes.size > prev.sources.size + prev.iframes.size) best = cur
                if (hasGoodSource(sources)) break
                // 深度扫描：同站外部脚本里再找（页面源码找不到时）
                if (!hasGoodSource(sources)) {
                    val deep = deepScan(finalUrl, body, deadlineMs)
                    if (deep.isNotEmpty()) {
                        val merged = (sources + deep).distinctBy { it.url }
                        best = Analysis(merged, iframes, meta, finalUrl, body)
                        if (hasGoodSource(merged)) break
                    }
                }
            } catch (e: CancellationException) {
                // v1.0.43 P0-10：取消不吞——外层 withTimeout(15 秒) 的
                // 取消信号以前被这里吃掉，parseUrl 会继续跑完 3 个 UA，
                // 用户点播放后界面假死在“正在静态解析页面…”。
                throw e
            } catch (e: Exception) {
                lastErr = e
            }
        }
        if (best == null && lastErr != null) throw lastErr
        return best
    }

    /**
     * 深度扫描：取同站外部脚本（最多 2 个），从中提取媒体地址。
     * v1.0.43 P1-35：脚本数 4→2、单脚本上限 6MB→1MB、步间看总预算。
     */
    private suspend fun deepScan(pageUrl: String, body: String, deadlineMs: Long = Long.MAX_VALUE): List<MediaSource> {
        val out = mutableListOf<MediaSource>()
        val host = hostOf(pageUrl)
        val scripts = reScriptSrc.findAll(body).take(40).map { it.groupValues[1] }
            .map { resolveUrl(pageUrl, it) }
            .filter { it.isNotEmpty() && sameSite(host, hostOf(it)) && !isLibScript(it) }
            .distinct()
            .sortedByDescending { scriptPriority(it) }
            .take(3).toList()
        for (src in scripts) {
            if (System.currentTimeMillis() >= deadlineMs) break
            try {
                val (js, _) = fetchPage(
                    src, pageUrl, BROWSER_UA, limitBytes = 1 * 1024 * 1024,
                    timeoutMs = remainingMs(deadlineMs).coerceIn(1L, 10_000L).toInt(),
                )
                val (list, _) = collectMedia(js, pageUrl)
                list.forEach { if (out.none { o -> o.url == it.url }) out.add(it) }
            } catch (e: CancellationException) {
                // v1.0.43 P0-10：与 fetchAndAnalyze 同款，取消不吞。
                throw e
            } catch (_: Exception) {
            }
        }
        return out
    }

    private val libScriptWords = listOf(
        "jquery", "bootstrap", "swiper", "layui", "vue.", "react", "lodash", "analytics",
        "hm.js", "tongji", "stat.", "adsbygoogle", "clipboard", "lazyload", "slick",
    )
    private val playerScriptWords = listOf(
        "player", "play", "config", "video", "hls", "dplayer", "artplayer", "init", "main", "app", "common",
    )

    private fun isLibScript(u: String): Boolean {
        val name = u.substringBefore('?').substringAfterLast('/').lowercase()
        return libScriptWords.any { name.contains(it) }
    }

    private fun scriptPriority(u: String): Int {
        val name = u.substringBefore('?').substringAfterLast('/').lowercase()
        val i = playerScriptWords.indexOfFirst { name.contains(it) }
        return if (i < 0) 0 else playerScriptWords.size - i
    }

    /** 解析 m3u8 主播放列表里的画质分档（BANDWIDTH/RESOLUTION） */
    fun parseVariants(text: String, base: String): List<Variant> {
        val lines = text.split("\n")
        val out = mutableListOf<Variant>()
        var i = 0
        while (i < lines.size) {
            val l = lines[i].trim()
            if (!l.startsWith("#EXT-X-STREAM-INF:")) {
                i++
                continue
            }
            var bw = 0
            var h = 0
            reBandwidth.find(l)?.let { bw = it.groupValues[1].toIntOrNull() ?: 0 }
            reResolution.find(l)?.let { h = it.groupValues[2].toIntOrNull() ?: 0 }
            var url = ""
            var j = i + 1
            while (j < lines.size) {
                val n = lines[j].trim()
                if (n.isEmpty() || n.startsWith("#")) {
                    j++
                    continue
                }
                url = resolveUrl(base, n)
                i = j
                break
            }
            val label = when {
                h > 0 -> "${h}p"
                bw > 0 -> "${bw / 1000}k"
                else -> "默认"
            }
            if (url.isNotEmpty()) out.add(Variant(label, h, bw, url))
            i++
        }
        return out.sortedWith(compareByDescending<Variant> { it.height }.thenByDescending { it.bandwidth })
    }

    data class ProbeResult(val verified: Boolean, val realType: String, val variants: List<Variant>, val note: String)

    /** 逐个验证候选地址：Referer 轮换，m3u8 验 #EXTM3U、DRM 识别，mp4 验 Range + ftyp。
     * v1.0.43 P1-34：改走 AppHttp 共享单例（连接池/AppDns/信任全部证书），
     * 不再自建 HttpURLConnection；重定向由 AppHttp 统一手动跟随 + 复检。 */
    suspend fun probeOnce(raw: String, ref: String, type: String, extra: Map<String, String> = emptyMap(), deadlineMs: Long = Long.MAX_VALUE, extraOrigin: String = ""): ProbeResult =
        withContext(Dispatchers.IO) {
            try {
                val limit = when (type) {
                    "mp4" -> 64 * 1024
                    "auto" -> 256 * 1024
                    else -> 1024 * 1024
                }
                // 有些站（如 w3.org）会按 UA 返回 403：先用浏览器 UA，403 就换通用 UA 再试一次
                val uas = listOf(BROWSER_UA, "Mozilla/5.0")
                var lastCode = 0
                // v1.0.43 P1-36：记下最后一次异常——两次请求都抛异常（DNS/
                // 超时）时 bytes 仍是 null，以前报 "HTTP 0"，与实际不符。
                var lastErr: Exception? = null
                var bytes: ByteArray? = null
                var contentType = ""
                for (ua in uas) {
                    val headers = mutableMapOf(
                        "User-Agent" to ua,
                        "Accept" to "*/*",
                    )
                    headersForTarget(extra, extraOrigin.ifEmpty { raw }, raw).forEach { (k, v) ->
                        if (v.isNotEmpty() && !k.equals("User-Agent", true) && !k.equals("Referer", true) &&
                            !k.equals("Accept", true) && !k.equals("Host", true) &&
                            !k.equals("Range", true) && !k.equals("Content-Length", true)
                        ) headers[k] = v
                    }
                    if (ref.isNotEmpty()) headers["Referer"] = ref
                    val range = if (type == "mp4") "bytes=0-2047" else null
                    // v1.0.96：单次探测超时按总时限剩余封顶（原固定
                    // 9 秒 × 2 UA，候选多时孤儿可跑远超外层 15 秒）。
                    val probeTimeout = remainingMs(deadlineMs).coerceIn(1L, 9_000L).toInt()
                    val r = try {
                        AppHttp.get(raw, headers, probeTimeout, limit, range = range)
                    } catch (e: CancellationException) {
                        // v1.0.43 P0-10：取消不吞（与 fetchAndAnalyze 同款）。
                        throw e
                    } catch (e: Exception) {
                        lastErr = e
                        continue
                    }
                    // v1.0.43 P0-10（总负责人收尾）：阻塞 get() 拦不住取消，
                    // 返回后先补检，否则取消会被当成正常返回吞掉。
                    coroutineContext.ensureActive()
                    val code = r.code
                    if (code == 403 && ua == uas.first()) {
                        lastCode = code
                        continue
                    }
                    if (code != 200 && code != 206) return@withContext ProbeResult(false, type, emptyList(), "HTTP $code")
                    contentType = (r.contentType ?: "")
                    bytes = r.bytes
                    break
                }
                // v1.0.43 P1-36：bytes 为空说明两次请求都没拿到响应体——
                // 报真实的连接失败原因，不再报 "HTTP 0"。
                val b = bytes ?: return@withContext ProbeResult(
                    false, type, emptyList(),
                    "连接失败：${lastErr?.message ?: "HTTP $lastCode"}",
                )
                run {
                    val text = String(b, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
                    if (text.startsWith("#EXTM3U")) {
                        val low = text.lowercase()
                        if (low.contains("sample-aes") || low.contains("streamingkeydelivery") ||
                            low.contains("widevine") || low.contains("playready")
                        ) {
                            return@withContext ProbeResult(false, "hls", emptyList(), "DRM 加密流，无法播放")
                        }
                        return@withContext ProbeResult(true, "hls", parseVariants(text, raw), "")
                    }
                    if (type == "hls") return@withContext ProbeResult(false, type, emptyList(), "返回的不是 m3u8")
                    val ct = contentType.lowercase()
                    if (ct.startsWith("text/") || ct.contains("json") || ct.contains("html")) {
                        return@withContext ProbeResult(false, type, emptyList(), "返回的不是视频")
                    }
                    val isMp4 = b.size >= 8 && String(b.copyOfRange(4, 8), Charsets.US_ASCII) == "ftyp"
                    val isWebM = b.size >= 4 && b[0] == 0x1A.toByte() && b[1] == 0x45.toByte() &&
                        b[2] == 0xDF.toByte() && b[3] == 0xA3.toByte()
                    if (isMp4 || isWebM || ct.startsWith("video/") || (ct == "application/octet-stream" && b.isNotEmpty())) {
                        return@withContext ProbeResult(true, "mp4", emptyList(), "")
                    }
                    ProbeResult(false, type, emptyList(), "无法识别的内容")
                }
            } catch (e: CancellationException) {
                // v1.0.43 P0-10：取消不吞（与 fetchAndAnalyze 同款）。
                throw e
            } catch (e: Exception) {
                ProbeResult(false, type, emptyList(), "连接失败：${e.message}")
            }
        }

    // v1.0.47 P1-11：Referer 从 5 个减到 2 个——候选自带的 Referer
    // （finalUrl 的 Referer）与源站 origin 即可；以前 5 个 Referer ×
    // 8 候选 × 每次 9 秒，验活循环最坏 360 秒。
    private fun probeRefs(pageUrl: String, source: MediaSource): List<String> {
        val refs = listOf(source.ref, originOf(pageUrl) + "/")
            .filter { it.isNotEmpty() }.distinct()
        return refs.ifEmpty { listOf("") }
    }

    /**
     * 万能解析入口：给一个任意网址（视频页/嵌入播放器页/直链），找出可播放的 m3u8/mp4。
     * v1.0.15 阶段 6：headers 是站点配置里的 header（User-Agent / Referer /
     * Cookie 等），抓页面时带上；不传时走默认浏览器 UA（旧行为）。
     */
    suspend fun parseUrl(
        input: String,
        doProbe: Boolean = true,
        headers: Map<String, String> = emptyMap(),
        // v1.0.96：整次静态解析总时限（抓页+深扫+候选探测共用），
        // 默认 15 秒与 resolveViaParses 外层对齐；以前探测阶段另起
        // 15 秒预算，总时长可达外层两倍且取消拦不住阻塞读。
        deadlineMs: Long = System.currentTimeMillis() + 15_000L,
    ): ParseResult {
        val urls = extractUrls(input)
        if (urls.isEmpty()) return ParseResult(false, error = "没有找到有效的链接")
        val raw = urls[0]
        if (!validRemoteUrl(raw)) return ParseResult(false, error = "地址无效或指向内网/本机")
        if (mediaTypeOf(raw).isNotEmpty()) {
            return ParseResult(
                ok = true, pageUrl = raw, title = titleFromUrl(raw),
                sources = listOf(MediaSource(raw, mediaTypeOf(raw), "直链", verified = true)),
            )
        }
        val queue = ArrayDeque<Triple<String, String, Int>>()
        queue.add(Triple(raw, headerOf(headers, "Referer") ?: originOf(raw) + "/", 0))
        val visited = mutableSetOf<String>()
        var title = ""
        var cover = ""
        var desc = ""
        var episodes: List<Episode> = emptyList()
        val found = mutableListOf<MediaSource>()
        var firstErr: String? = null
        var pages = 0
        var finalUrl = raw
        while (queue.isNotEmpty() && pages < 6) {
            val (url, ref, depth) = queue.removeFirst()
            if (depth > 0 && hasGoodSource(found)) break
            if (visited.contains(url) || !validRemoteUrl(url)) continue
            visited.add(url)
            val analysis = try {
                fetchAndAnalyze(url, ref, headers, deadlineMs, headersOrigin = raw)
            } catch (e: CancellationException) {
                // v1.0.43 P0-10：取消不吞——外层 withTimeout(15 秒) 的
                // 取消信号以前被这里吃掉，parseUrl 会继续跑完队列。
                throw e
            } catch (e: Exception) {
                if (depth == 0) firstErr = e.message
                continue
            } ?: continue
            pages++
            val sources = analysis.sources
            val iframes = analysis.iframes
            val meta = analysis.meta
            if (depth == 0) {
                finalUrl = analysis.finalUrl
                title = meta.first
                cover = meta.second
                desc = meta.third
                episodes = extractEpisodes(analysis.body, analysis.finalUrl)
            } else {
                if (title.isEmpty()) title = meta.first
                if (cover.isEmpty()) cover = meta.second
            }
            val have = found.map { it.url }.toSet()
            sources.forEach { s ->
                if (!have.contains(s.url)) {
                    if (depth > 0) {
                        found.add(s.copy(via = "嵌入播放器 · " + s.via, ref = url))
                    } else {
                        found.add(s)
                    }
                }
            }
            if (depth < 3) {
                iframes.forEach { queue.add(Triple(it, url, depth + 1)) }
            }
        }
        // 选集在首页面上取，episodes 已在 depth==0 时提取
        if (found.isEmpty() && episodes.isEmpty()) {
            val fe = firstErr
            if (fe != null) {
                val hint = if (fe.contains("403") || fe.contains("503")) {
                    "站点可能有反爬/验证。可在浏览器里打开页面，用开发者工具 Network 搜索 m3u8，把那条地址直接粘贴过来。"
                } else ""
                return ParseResult(false, error = "页面请求失败：$fe", hint = hint, pageUrl = raw)
            }
            return ParseResult(
                false,
                error = "已打开页面，但没找到可播放的 m3u8/mp4 地址",
                hint = "可能是页面靠 JS/接口动态加载、需要登录或点击后才出现地址、或有人机验证。可在浏览器开发者工具 Network 里搜索 m3u8/mp4，把那条地址直接粘贴过来。",
                pageUrl = raw,
            )
        }
        if (title.isEmpty()) title = titleFromUrl(finalUrl)
        var ranked = rankSources(found)
        if (ranked.size > 8) ranked = ranked.take(8)
        if (doProbe && ranked.isNotEmpty()) {
            // v1.0.47 P1-11：验活循环的总预算 15 秒（与 resolveViaParses
            // 外层的 withTimeout(15 秒) 对齐）——以前无总预算，8 候选 ×
            // 5 Referer × 每次 9 秒阻塞读最坏 360 秒，外层取消还拦不住
            // 阻塞读，孤儿循环在后台继续跑完。超时即停，把已验活的结果返回。
            val probeDeadlineMs = deadlineMs
            val verified = mutableListOf<MediaSource>()
            val bad = mutableListOf<MediaSource>()
            outer@ for (s in ranked) {
                if (System.currentTimeMillis() >= probeDeadlineMs) break
                var ok = false
                var note = ""
                for (ref in probeRefs(finalUrl, s)) {
                    if (System.currentTimeMillis() >= probeDeadlineMs) break@outer
                    val r = probeOnce(s.url, ref, s.type, headers, probeDeadlineMs)
                    if (r.verified) {
                        s.verified = true
                        s.type = r.realType
                        s.ref = ref
                        s.variants = r.variants
                        s.note = ""
                        ok = true
                        break
                    }
                    if (note.isEmpty() || r.note.startsWith("DRM")) note = r.note
                    if (r.note.startsWith("DRM")) break
                }
                if (!ok) {
                    s.note = note
                    if (s.type == "auto") s.type = "mp4"
                }
                if (ok) verified.add(s) else bad.add(s)
            }
            ranked = if (verified.isNotEmpty()) verified else bad.take(3)
        }
        val hint = if (ranked.isNotEmpty() && ranked.none { it.verified } && doProbe) {
            "已找到地址但未能验证（可能需要登录、特定 Referer，或被防盗链/地区限制），仍可尝试播放。"
        } else ""
        return ParseResult(
            ok = ranked.isNotEmpty() || episodes.isNotEmpty(),
            pageUrl = finalUrl, title = title, cover = cover, desc = desc,
            sources = ranked, episodes = episodes, hint = hint,
        )
    }

    private fun extractUrls(text: String): List<String> {
        val out = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        text.split("\n").forEach { line ->
            val l = line.trim()
            if (l.isEmpty()) return@forEach
            val found = reAnyURL.findAll(l).map { it.value.trimEnd('.', ',', ';', ':', '!', '?') }.toList()
            if (found.isEmpty()) {
                if (!l.contains(" ") && !l.contains("\t") && l.contains(".") && !l.startsWith(".") && !l.startsWith("//")) {
                    val u = "https://$l"
                    if (seen.add(u)) out.add(u)
                }
                return@forEach
            }
            found.forEach { if (seen.add(it)) out.add(it) }
        }
        return out
    }

    private fun titleFromUrl(raw: String): String {
        return try {
            val u = URL(raw)
            var seg = u.path.trim('/')
            val i = seg.lastIndexOf('/')
            if (i >= 0) seg = seg.substring(i + 1)
            val j = seg.lastIndexOf('.')
            if (j > 0) seg = seg.substring(0, j)
            seg = try { URLDecoder.decode(seg, "UTF-8") } catch (_: Exception) { seg }
            if (seg.isEmpty() || seg.equals("index", ignoreCase = true) ||
                seg.equals("playlist", ignoreCase = true) || seg.equals("master", ignoreCase = true)
            ) u.host else seg
        } catch (_: Exception) {
            raw
        }
    }

    // ---------- 自定义网站：搜索地址识别 / 列表识别 ----------

    /** 自动识别搜索地址：优先 OpenSearch，其次页面 GET 搜索表单，生成 {kw} 模板 */
    suspend fun detectSearchTpl(html: String, pageUrl: String): String {
        val host = hostOf(pageUrl)
        // OpenSearch
        val linkTag = Regex(
            """<link\b[^>]*opensearchdescription[^>]*>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)?.value
        if (linkTag != null) {
            val href = reAttr.findAll(linkTag).firstOrNull { it.groupValues[1].equals("href", ignoreCase = true) }?.groupValues?.get(2)
            if (!href.isNullOrEmpty()) {
                val xmlUrl = resolveUrl(pageUrl, htmlUnescape(href))
                // v1052 part2 P2-14：拉 XML 前验 sameSite——跨站地址不拉（模板
                // 结果本身有 sameSite 检查，拉取这一步之前没有）。
                if (validRemoteUrl(xmlUrl) && sameSite(host, hostOf(xmlUrl))) {
                    try {
                        val (xml, _) = fetchPage(xmlUrl, pageUrl, BROWSER_UA)
                        Regex("""template\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                            .findAll(xml).take(6).forEach { m ->
                                var tpl = htmlUnescape(m.groupValues[1])
                                if (!tpl.contains("{searchTerms}")) return@forEach
                                tpl = Regex("""[&?][A-Za-z_]+=\{[^}]*\?\}""").replace(tpl, "")
                                tpl = tpl.replace("{searchTerms}", "{kw}")
                                if (tpl.startsWith("http") && sameSite(host, hostOf(tpl)) && tpl.contains("{kw}")) {
                                    return tpl
                                }
                            }
                    } catch (_: Exception) {
                    }
                }
            }
        }
        // GET 搜索表单
        reForm.findAll(html).take(10).forEach { fm ->
            val attrs = fm.groupValues[1]
            val inner = fm.groupValues[2]
            val method = reAttr.findAll(attrs).firstOrNull { it.groupValues[1].equals("method", ignoreCase = true) }?.groupValues?.get(2)
            if (method != null && method.equals("post", ignoreCase = true)) return@forEach
            var action = pageUrl
            val actionAttr = reAttr.findAll(attrs).firstOrNull { it.groupValues[1].equals("action", ignoreCase = true) }?.groupValues?.get(2)
            if (!actionAttr.isNullOrBlank()) action = resolveUrl(pageUrl, htmlUnescape(actionAttr))
            var field = ""
            val hidden = mutableMapOf<String, String>()
            reInputTag.findAll(inner).take(20).forEach { inp ->
                val map = mutableMapOf<String, String>()
                reAttr.findAll(inp.value).forEach { map[it.groupValues[1].lowercase()] = it.groupValues[2] }
                val name = map["name"] ?: return@forEach
                val type = (map["type"] ?: "text").lowercase()
                when (type) {
                    "hidden" -> hidden[name] = htmlUnescape(map["value"] ?: "")
                    "text", "search" -> {
                        if (field.isEmpty()) {
                            val holder = (map["placeholder"] ?: "").lowercase()
                            if (searchFieldNames.contains(name.lowercase()) || holder.contains("搜") || holder.contains("search")) {
                                field = name
                            }
                        }
                    }
                }
            }
            if (field.isEmpty()) return@forEach
            val u = try { URL(action) } catch (_: Exception) { return@forEach }
            if (u.host.isEmpty() || !sameSite(host, u.host)) return@forEach
            val q = StringBuilder()
            u.query?.split("&")?.forEach { kv ->
                if (kv.isNotEmpty()) {
                    if (q.isNotEmpty()) q.append("&")
                    q.append(kv)
                }
            }
            hidden.forEach { (k, v) ->
                if (q.isNotEmpty()) q.append("&")
                q.append(URLEncoder.encode(k, "UTF-8")).append("=").append(URLEncoder.encode(v, "UTF-8"))
            }
            // v1.0.89：搜索模板保留 userinfo，存进源后搜索请求才带账密。
            val auth = u.userInfo?.takeIf { it.isNotEmpty() }?.let { "$it@" } ?: ""
            var tpl = "${u.protocol}://$auth${u.host}${if (u.port != -1) ":${u.port}" else ""}${u.path}?"
            if (q.isNotEmpty()) tpl += "$q&"
            return tpl + URLEncoder.encode(field, "UTF-8") + "={kw}"
        }
        return ""
    }

    /** 通用列表识别：从首页提取影片入口链接（标题，地址），用于自定义网站浏览 */
    fun extractVideoLinks(html: String, base: String): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val seen = mutableSetOf<String>()
        val host = hostOf(base)
        // v1052 part2 P2-08：for + break——满 60 条即停，不再扫完 400 个锚点
        //（旧 return@forEach 只跳本次循环；与 extractEpisodes 同款修法）。
        for (m in reAnchor.findAll(html).take(400)) {
            val href = m.groupValues[1].trim()
            val text = stripTags(m.groupValues[2]).trim()
            if (text.length < 2 || text.length > 40) continue
            val abs = resolveUrl(base, href)
            if (abs.isEmpty() || seen.contains(abs)) continue
            if (host.isNotEmpty() && !sameSite(host, hostOf(abs))) continue
            val path = try { URL(abs).path.lowercase() } catch (_: Exception) { "" }
            // v1.0.13 修：/list/ 是分类列表页（如鱼的 /list/1.html“电影片”），
            // 不是影片页——旧规则里 /\d+ 把它也当影片链接，搜出来第一条
            // 就是分类页，点进去解析不到地址。
            val looksVideo = (path.contains("/vod/") || path.contains("/play/") ||
                path.contains("/detail") || path.contains("/play.php") || path.contains("/video/") ||
                path.contains("/view/") || path.contains("/movie/") ||
                path.contains("/tv/") || path.contains("/anime/") ||
                path.contains("/show/") || Regex("""/\d+""").containsMatchIn(path)) &&
                !path.contains("/list/")
            if (!looksVideo) continue
            seen.add(abs)
            out.add(text to abs)
            if (out.size >= 60) break
        }
        return out
    }
}
