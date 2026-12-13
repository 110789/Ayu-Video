package com.ayu.video

import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * TVBox 格式 JSON 配置解析（v1.0.11 按 TVboxOSC 重做）。
 *
 * 对照 TVboxOSC（https://github.com/kukuqi666/TVboxOSC）：
 * - app/src/main/java/com/kukuqi/tvbox/osc/api/ApiConfig.java :: parseJson(apiUrl, jsonStr)
 *   sites：按 key 去重（重复 key 的站跳过）；name 为空时用 key；type 缺省 0，
 *   searchable / quickSearch / filterable 缺省 1，playUrl 缺省 ""，
 *   ext 是对象/数组时 toString、是字符串时原样，jar 缺省 ""，playerType 缺省 -1，
 *   categories 是字符串数组，click 缺省 ""，hide / indexs 缺省 0，header 是对象；
 *   第一个站没有已保存的 home 时成为 home 源。
 *   parses：name / url / ext / type（缺省 0），按 name 去重；之后在列表 0 号位
 *   插入一条 synthetic「自动」（type 4，代表全部接口并行竞速，VodConfig 默认解析）。
 *   lives：按 ApiConfig.loadLives 解析（见下）。
 *   rules：{host, rule[], filter[]} 或 {hosts[], regex[]}（后者按 host 展开）。
 *   flags：字符串数组（vipParseFlags）。
 *   spider：jar 地址字符串。
 * - app/src/main/java/com/kukuqi/tvbox/osc/api/ApiConfig.java :: loadLives(JsonArray)
 *   每组：group 字段按第一个 "_" 切成名字 + 密码；channels 里每条：
 *   name、tvg-id、tvg-name、epg（频道级没有就用组级）、header、urls——
 *   每个 url 按第一个 "$" 切成（显示名，地址），没 "$" 的默认叫「源N」。
 * - FindResult：非 JSON 配置先解密再解析：Base64 包裹（8 字符标记 + "**" + Base64，
 *   或 "**" + 8 字符标记 + Base64）、纯 Base64、AES-CBC hex（见 tryAesCbc）。
 * - v1.0.14 图片配置（饭太硬 /tv 实测，2026-12-06）：http://www.饭太硬.net/tv
 *   对浏览器 UA 返回 301 到首页 HTML，对 TVBox 客户端 UA（okhttp）返回
 *   一张 JPEG（18399 B），图片数据（FFD9）后面追加了 FindResult 式
 *   Base64 包裹（8 字符标记 + "**" + Base64），解开是 50 站的 JSONC
 *   配置（带 // 注释行，stripJsonComments 已能处理）。所以导入地址时
 *   拉到 HTML 要用 okhttp UA 重试一次；拉到 JPEG 要取 FFD9 后的尾巴
 *   再走 Base64 解包——不能只按“是不是 JSON”判死刑。
 *   另：MacCms.fetchConfigText 负责这套 UA 重试 + JPEG 取尾，见该函数。
 * - v1.0.14 AES 配置（公开方案）：FanchangWang/tvbox_config 的
 *   src/tvbox_config/decrypt.py :: try_aes_cbc——整段是 hex 串，以
 *   "2423"（"$#" 的 hex）开头；hex 解出文本后 "$#" 与 "#$" 之间是
 *   key（不足 16 字节补 '0'），末尾 13 个字符是 IV（同样补 '0' 到
 *   16 字节），"#$" 之后、末尾 26 个 hex 字符之前是密文 hex；
 *   AES/CBC/PKCS7 解密。本 App 按这个公开方案实现 tryAesCbc，
 *   不自己发明算法、不猜密钥——密钥就在配置文本里（$#...#$ 段）。
 * - ConfigCompat.normalize：api 是相对路径时按配置地址补全成本地/远程绝对地址。
 *
 * 本 App 与 TVboxOSC 不同的两处（有意为之，见注释）：
 * 1) 不插 synthetic「超级解析」接口——本 App 的
 *    MacCms.resolveViaParses 本来就是全部适用接口 + 通用嗅探
 *    并行竞速（v1.0.83 基线，v1.0.88 恢复），type 4 只作展开标记。
 * 2) v1.0.12：type 3（爬虫/spider）已支持——蜘蛛 jar 由 SpiderJarLoader
 *    下载 + DexClassLoader 加载（见 Spider.kt），分类/浏览/搜索/详情/
 *    播放走 Repo 的 spider 分支；jar 是 CSJ1 加密壳时明确报不可用，
 *    不再把爬虫源一律标成“暂不支持”。
 * 3) v1.0.12：lives 已有直播页（LiveScreen）——每条 lives 的 url 若是
 *    远端播放列表地址（.m3u/.txt），直播页打开时拉取解析成真频道；
 *    group/channels 形态的直接用。导入时只报组数，不谎报频道数。
 * 4) v1.0.12：JSONC 容忍——配置开头允许 // 行注释（如 liucn 的 m.json
 *    首行就是注释），解析前先剥掉开头的注释行再认 "{"。
 *    v1.0.13：升级成字符串感知扫描（stripJsonComments）——行尾注释也剥，
 *    字符串里的 //（URL）与转义 \" 不动；未闭合块注释整段判不可信。
 * 5) v1.0.13：站点分形态（BoxSite.kind：xml / json / csp / js / py /
 *    http4 / http / unknown）+ 不可用原因（reason）——JS/PY 蜘蛛不再
 *    误标成“可用爬虫”；type 4 按 HTTP 源处理（appType json）。
 *    v1.0.15：蜘蛛站 → 真实站映射表（SpiderSiteMap）已删除——它内置了
 *    真实站地址，违反“不得内置站点地址”的总约束；csp 站一律按爬虫落库，
 *    等蜘蛛 jar 加载（阶段 5）。
 *
 * 本文件只用 org.json + java.*，不引 Android / Compose，可在 JVM 上单测。
 */
data class BoxSite(
    val key: String,
    val name: String,
    /** TVBox 原始 type 整数（0 xml / 1 json / 3 爬虫 / 其他按 api 推断） */
    val type: Int,
    /** 映射到本 App 的 VideoSource.type（xml / json / 爬虫） */
    val appType: String,
    val api: String,
    val searchable: Int,
    val quickSearch: Int,
    val filterable: Int,
    val playUrl: String,
    val ext: String,
    val jar: String,
    val playerType: Int,
    val categories: List<String>,
    val click: String,
    val hide: Int,
    val indexs: Int,
    val headers: Map<String, String>,
    /** api 是不是 http(s) 网址——不是就没法在本 App 里浏览/搜索 */
    val usable: Boolean,
    /** v1.0.13：站点形态（xml / json / csp / js / py / http4 / http / unknown），
     * 导入结论按它分组报原因，不再把 JS/PY 蜘蛛误标成“可用爬虫”。 */
    val kind: String,
    /** 不可用时的原因（可用时为空） */
    val reason: String,
    /** v1.0.15 阶段 1：配置里 class 数组的原始形态（[{type_id,type_name}]），
     * categories 为空时用它的 type_name 兜底；filters 对象的原始 JSON
     * （按分类筛选时用，阶段 7 的筛选 UI 读它）。 */
    val classList: List<Pair<String, String>> = emptyList(),
    val filtersJson: String = "",
    // v1.0.77：源配置的取播放地址超时（秒，TVBoxOS SourceBean.timeout
    // 同款；<=0 或缺失表示未配置，默认 15 秒，见 MacCms.playTimeoutSeconds）。
    val timeout: Int = 0,
)

data class BoxParse(
    val name: String,
    val url: String,
    val ext: String,
    val type: Int,
    // v1.0.86：parses 顶层 header/headers/click 变体（ext 里的同名
    // 字段在 MacCms.ParseEndpoint.of 里合并）。以前全丢，带头的解析
    // 接口导入后请求必 403、需点击的 Web 接口嗅不到。
    val header: Map<String, String> = emptyMap(),
    val click: String = "",
)

data class BoxLiveChannel(
    val name: String,
    val tvgId: String,
    val tvgName: String,
    val epg: String,
    val urls: List<String>,
    val sourceNames: List<String>,
    // v1.0.29 P1：频道自带的请求头（M3U #EXTVLCOPT / 配置 headers 字段），
    // 验活与播放器都要带上。
    val headers: Map<String, String> = emptyMap(),
    // v1.0.101：频道台标（logo / tvg-logo）；LiveChannel 暂无 logo
    // 字段（Spider.kt），先解析+持久化，UI 消费待主代理接线。
    val logo: String = "",
)

data class BoxLiveGroup(
    val name: String,
    val password: String,
    val channels: List<BoxLiveChannel>,
    // v1.0.101：lives 组级 epg/ua/header/logo——以前只读频道级 epg，
    // 组级写了也不生效；ua/header 合并进频道 headers（频道级优先），
    // epg 作频道 epg 兜底，logo 作频道 logo 兜底。
    val epg: String = "",
    val ua: String = "",
    val header: Map<String, String> = emptyMap(),
    val logo: String = "",
)

data class BoxRule(
    val host: String,
    val rules: List<String>,
    val filters: List<String>,
    // v1.0.101：规则类型——"sniff"（{host,rule,filter} 嗅探
    // include/filter）与 "purify"（{hosts,regex} 去广分片净化）必须
    // 区分：以前混在一起喂 WebViewSniffer，去广 regex 被当嗅探
    // include 用。净化消费在 M3u8Purify（不在本文件），Store 只把
    // sniff 类喂嗅探器、purify 类经 Repo.purifyRules() 暴露。
    val kind: String = KIND_SNIFF,
) {
    companion object {
        const val KIND_SNIFF = "sniff"
        const val KIND_PURIFY = "purify"
    }
}

/** v1.0.101：rules host 通配规范化（纯函数）——剥 scheme/路径/端口、
 * 小写、剥 "*. "与前导点；含正则元字符的 host 原样保留（那是正则
 * host，不是通配域名，规范化会改义）。 */
internal fun normalizeRuleHost(raw: String): String {
    var h = raw.trim()
    if (h.isEmpty()) return h
    if (h.any { it in "\\^$+()|[]{}" }) return h
    val schemeEnd = h.indexOf("://")
    if (schemeEnd >= 0) h = h.substring(schemeEnd + 3)
    h = h.substringBefore('/').substringBefore('?').substringBefore('#')
    h = h.substringAfterLast('@')
    if (!h.startsWith("[")) h = h.substringBefore(':')
    h = h.lowercase().removePrefix("*.").trimStart('.').trimEnd('.')
    return h
}

data class BoxConfig(
    val sites: List<BoxSite>,
    val parses: List<BoxParse>,
    val lives: List<BoxLiveGroup>,
    val rules: List<BoxRule>,
    val flags: List<String>,
    val spider: String,
    val error: String? = null,
)

object BoxConfigParser {

    /** TVBox type 整数 → 本 App 的源类型；api 不是网址的非 0/1 型一律按爬虫算 */
    fun appTypeFor(type: Int, api: String): String = if (isNodeConfigUrl(api)) "爬虫" else when (type) {
        0 -> "xml"
        1 -> "json"
        3 -> "爬虫"
        else -> if (api.startsWith("http://") || api.startsWith("https://")) "json" else "爬虫"
    }

    /**
     * v1.0.39：JS 蜘蛛判定（BoxConfig.siteKindFor 与 Store.spiderFor 共用）。
     * 只认两形：drpy:// 协议，或去掉查询串后以 .js 结尾的地址。旧判定
     * `api.contains("drpy")` 太宽——api 里任何位置出现 drpy 子串（比如
     * jar 蜘蛛的地址/查询串里带 drpy）都会被误判成 JS 蜘蛛，开了 JS 扩展
     * 反而走 JsSpider 解析不了；关了则走 jar 路径能播。
     */
    fun isJsApi(api: String): Boolean {
        val a = api.trim().lowercase()
        if (a.startsWith("drpy://")) return true
        val path = a.substringBefore('?').substringBefore('#')
        return path.endsWith(".js")
    }

    /**
     * v1.0.89：猫爪 Node 配置地址判定（照 FongMi NodeRuntime.isConfig
     * 的口径，只借判定逻辑）：路径以 /index.js.md5 结尾。这类地址
     * 拉到的是 index.js 的 md5 值，真正的蜘蛛是同目录 index.js 的
     * Node 运行时包（catvod node），不是 TVBox JSON 配置、也不是
     * drpy 的 .js 脚本——本 App 没有 Node 运行时，拉得到也跑不了，
     * 导入时要如实报清，不要报成“配置不是 JSON”让用户猜。注意与
     * spider 字段的 "url;md5;<hash>" 约定（JarLoader.parseJar）不是
     * 一回事：那个是 jar 地址后拼的校验值，这个是路径本身的后缀。
     */
    fun isNodeConfigUrl(url: String): Boolean {
        val path = url.trim().substringBefore('?').substringBefore('#').lowercase()
        return path.endsWith("/index.js.md5") || path == "index.js.md5"
    }

    /**
     * v1.0.13：站点形态判定（按 api 形状优先，再按 type）。
     * 语料实测：type 3 的 http api 全是 JS 文件（有的带 ?v= 查询串，
     * 判 .js 前要先去查询串）或 .py 文件；csp_ 是 jar 蜘蛛；type 4 是
     * HTTP 源（tvbox-harmonyos 设计文档：HttpSourceAdapter 覆盖 XML、
     * JSON 与 type-4 HTTP 源，按 JSON 源处理）。
     */
    fun siteKindFor(type: Int, api: String): String {
        val a = api.trim()
        val path = a.substringBefore('?').substringBefore('#').lowercase()
        return when {
            // v1.0.89：index.js.md5 是猫爪 Node 蜘蛛，不是 drpy .js——
            // 以前落进 "http" 算可用源，点开才失败且原因不明。
            isNodeConfigUrl(a) -> "node"
            isJsApi(a) -> "js"
            a.startsWith("py_") || path.endsWith(".py") -> "py"
            a.startsWith("csp_") -> "csp"
            type == 0 -> "xml"
            type == 1 -> "json"
            type == 4 -> "http4"
            a.startsWith("http://") || a.startsWith("https://") -> "http"
            else -> "unknown"
        }
    }

    /** 形态 → 不可用原因（可用时返回 ""）。csp 的可用性要看蜘蛛 jar，
     * 解析时还不知道，先算不可用，导入结论由 probeSpiderJar 再更新。 */
    fun unusableReasonFor(kind: String, api: String): String = when (kind) {
        "node" -> if (AppSettings.nodeEnabled.value) "" else "猫爪 Node 蜘蛛（index.js.md5），需在我的 → 扩展里开启“猫爪 Node 蜘蛛”后可用"
        "csp" -> "需蜘蛛 jar 加载（见导入结论）"
        "js" -> "JS 蜘蛛（drpy），需在我的页里开启 JS 扩展后可用"
        // v1.0.61：py 蜘蛛已支持（Chaquopy）。开关开时可用；关时点名设置项。
        "py" -> if (AppSettings.pyEnabled.value) "" else "Python 蜘蛛（py），需在我的 → 扩展里开启“Python 蜘蛛”后可用"
        "unknown" -> "api 形态无法识别：${CrashLog.sanitizeUrlForLog(api)}"
        else -> ""
    }

    /** 相对 api 按配置地址补全（ConfigCompat.normalize 的等价实现） */
    fun normalizeApi(api: String, baseUrl: String): String {
        val a = api.trim()
        if (a.isEmpty() || baseUrl.isEmpty()) return a
        if (a.startsWith("http://") || a.startsWith("https://")) return a
        // v1.0.101：protocol-relative（//host/path）按 base 的 scheme
        // 补全，没有 base 时按 https——以前原样保留，下游 startsWith
        // http 判定全落空，站被判不可用。
        if (a.startsWith("//")) {
            val scheme = baseUrl.substringBefore("://", "").lowercase()
            return (if (scheme == "http" || scheme == "https") scheme else "https") + ":" + a
        }
        // 蜘蛛名（如 csp_XBiubiu）不含 "/"，不是相对路径，不动它
        if (!a.contains("/")) return a
        return try {
            URL(URL(baseUrl), a).toString()
        } catch (_: Exception) {
            a
        }
    }

    /**
     * v1.0.98：jar 字段相对地址补全（整合 QiyingBox v0.7 的 abs()
     * 思路，只借逻辑）：jar 可能是 "相对路径;md5;校验值"，只补全
     * 第一段地址，校验段原样保留；绝对地址与无 base 时不动。
     */
    fun normalizeJarField(jar: String, baseUrl: String): String {
        val j = jar.trim()
        if (j.isEmpty() || baseUrl.isEmpty()) return j
        val parts = j.split(";md5;", limit = 2)
        val head = normalizeApi(parts[0].trim(), baseUrl)
        return if (parts.size > 1) head + ";md5;" + parts[1] else head
    }

    private fun stringList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) out.add(s)
        }
        return out
    }

    /** v1.0.101：字符串或字符串数组都认（rules 的 rule/filter/hosts、
     * categories、flags、lives urls 常有单字符串形态）；单字符串整串
     * 作一条（regex 里有逗号，不能按逗号切）。 */
    private fun stringOrList(o: JSONObject, key: String): List<String> =
        when (val v = o.opt(key)) {
            is JSONArray -> stringList(v)
            is String -> v.trim().takeIf { it.isNotEmpty() }?.let { listOf(it) } ?: emptyList()
            else -> emptyList()
        }

    /** v1.0.101：整数字段容错——数字 / 数字字符串 / 布尔（true=1）
     * 都认（hide/indexs/searchable/timeout 常被写成 "1"）。 */
    private fun intField(o: JSONObject, key: String, default: Int): Int =
        when (val v = o.opt(key)) {
            is Number -> v.toInt()
            is Boolean -> if (v) 1 else 0
            is String -> v.trim().toIntOrNull()
                ?: when (v.trim().lowercase()) {
                    "true" -> 1
                    "false" -> 0
                    else -> default
                }
            else -> default
        }

    private fun extString(o: JSONObject): String {
        return when (val e = o.opt("ext")) {
            null, JSONObject.NULL -> ""
            is JSONObject, is JSONArray -> e.toString()
            is String -> e
            else -> e.toString()
        }
    }

    private fun headerMap(o: JSONObject): Map<String, String> {
        // v1.0.86：header/headers 都认，值可为对象或 JSON 字符串
        // （与蜘蛛 playerContent 返回同款容错）；大小写不敏感去重，
        // 后者胜。空值保留，下游合并时表示清掉同名头。
        val out = LinkedHashMap<String, String>()
        for (name in listOf("header", "headers")) {
            val raw = o.opt(name)
            val h = when (raw) {
                is JSONObject -> raw
                is String -> runCatching { JSONObject(raw.trim()) }.getOrNull()
                else -> null
            } ?: continue
            val keys = h.keys()
            while (keys.hasNext()) {
                val k = keys.next().trim()
                val v = h.opt(k)
                if (k.isEmpty() || v == null || v == JSONObject.NULL) continue
                out.keys.removeAll { it.equals(k, ignoreCase = true) }
                out[k] = v.toString()
            }
        }
        return out
    }

    /** 解开 FindResult 式的 Base64 包裹；解不开返回 null。
     *  两种真实形态都要认（公开做法：FanchangWang/tvbox_config
     *  extract_base64 用正则 [A-Za-z0-9]{8}\*\* 定位标记）：
     *  - 标记在前：8 字符标记 + "**" + Base64（饭太硬 /tv 的图片尾巴就是这个形态，
     *    旧实现只认 "**" 在前，所以 1.0.13 的解析链在这里断了——这是本版的
     *    真正漏网，不是密钥问题）
     *  - "**" 在前："**" + 8 字符标记 + Base64
     *  另外整段就是纯 Base64 时整段解。 */
    private fun unwrapBase64Wrapped(text: String): String? {
        val t = text.trim()
        val markerMatch = Regex("[A-Za-z0-9]{8}\\*\\*").find(t)
        val payload = when {
            t.startsWith("**") && t.length > 10 -> t.substring(10)
            t.length > 10 && t[8] == '*' && t[9] == '*'
                && t.substring(0, 8).all { it.isLetterOrDigit() } -> t.substring(10)
            markerMatch != null -> t.substring(markerMatch.range.last + 1)
            t.length >= 16 && t.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' } -> t
            else -> return null
        }
        val padded = payload + "=".repeat((4 - payload.length % 4) % 4)
        for (decode in listOf(
            { x: String -> Base64.getDecoder().decode(x) },
            { x: String -> Base64.getUrlDecoder().decode(x) },
            { x: String -> Base64.getMimeDecoder().decode(x) },
        )) {
            try {
                val s = String(decode(padded), Charsets.UTF_8).trim()
                if (s.startsWith("{")) return s
            } catch (_: Exception) {
            }
        }
        return null
    }

    /** JSONC 容忍（v1.0.13 字符串感知版）：剥掉字符串外的 // 行注释与
     * /* */ 块注释。旧版只剥整行注释——行尾注释（如 "key": "v", // 说明）
     * 会留在文本里让 org.json 报错；新版逐字符扫描，字符串内（包括 URL
     * 里的 //）与转义 \" 都不动。未闭合的块注释返回 ""（整段不可信）。 */
    fun stripJsonComments(text: String): String {
        val sb = StringBuilder()
        var i = 0
        val n = text.length
        var inStr = false
        var esc = false
        while (i < n) {
            val c = text[i]
            if (inStr) {
                sb.append(c)
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                i++
                continue
            }
            when {
                c == '"' -> {
                    inStr = true
                    sb.append(c)
                    i++
                }
                c == '/' && i + 1 < n && text[i + 1] == '/' -> {
                    while (i < n && text[i] != '\n') i++
                }
                c == '/' && i + 1 < n && text[i + 1] == '*' -> {
                    val end = text.indexOf("*/", i + 2)
                    if (end < 0) return ""
                    i = end + 2
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        return sb.toString().trim().removePrefix("\uFEFF")
    }

    /** 图片配置取尾（v1.0.14 饭太硬 /tv 实测）：JPEG 文件（FFD8 开头）
     * 里图片数据结束标记 FFD9 后面追加的文本就是配置（FindResult 式
     * Base64 包裹）。不是 JPEG 或 FFD9 后没有内容返回 null。 */
    fun extractJpegTail(bytes: ByteArray): String? {
        if (bytes.size < 4) return null
        if (bytes[0] != 0xFF.toByte() || bytes[1] != 0xD8.toByte()) return null
        var eoi = -1
        var i = bytes.size - 2
        while (i >= 0) {
            if (bytes[i] == 0xFF.toByte() && bytes[i + 1] == 0xD9.toByte()) {
                eoi = i
                break
            }
            i--
        }
        if (eoi < 0 || eoi + 2 >= bytes.size) return null
        val tail = String(bytes, eoi + 2, bytes.size - eoi - 2, Charsets.UTF_8).trim()
        return tail.ifEmpty { null }
    }

    /** AES-CBC 配置解密（v1.0.14，公开方案：FanchangWang/tvbox_config
     * src/tvbox_config/decrypt.py :: try_aes_cbc，原样移植）。
     * 载荷是“混合 hex”：外层 = hex("$#") + hex(key) + hex("#$") + ctHex + hex(iv)，
     * 其中 ctHex 是密文本身的 hex（标记/密钥/IV 是 hex 编码的文本，密文直接拼
     * hex，不要把整段 inner 再 hex 编码一次——那样等于把 ctHex 双重编码，
     * 切出来的就不是密文，解密报 BadPadding；v1.0.14 调试时测试就犯过这个错）。
     * hex 解出的文本里 "$#" 与 "#$" 之间是 key（不足 16 字节补 '0' 到 16
     * 字节），末尾 13 个字符是 IV（同样补 '0' 到 16 字节）；"#$" 之后、
     * 末尾 26 个 hex 字符之前是密文 hex；AES/CBC/PKCS7 解密。解不开返回 null，
     * 不抛异常（调用方继续走别的解包路径或报“不是有效配置”）。 */
    fun tryAesCbc(data: String): String? {
        return try {
            val hex = data.replace("\\s".toRegex(), "")
            if (hex.length < 64 || !hex.startsWith("2423", ignoreCase = true)) return null
            val raw = String(hexToBytes(hex), Charsets.UTF_8).lowercase()
            val keyStart = raw.indexOf("\$#")
            val keyEnd = raw.indexOf("#\$", keyStart + 2)
            if (keyStart < 0 || keyEnd <= keyStart + 2) return null
            val keyStr = raw.substring(keyStart + 2, keyEnd)
            val key = padTo16(keyStr)
            val lowerHex = hex.lowercase()
            // v1.0.43 P2-22：密文起点不再在 hex 串里全文搜 "2324"
            // （"#$" 的 hex）——key 或密文 hex 里先出现 2324 就会切错。
            // 按解码后文本里 "#$" 的位置换算回 hex 下标：解码文本每 1 个
            // 字符对应 2 个 hex 字符，"#$" 占 2 字符，密文从它之后开始。
            // 顺带校验该位置的 4 个 hex 字符确实是 "2324"，对不上说明
            // 文本/hex 对不齐，整段不可信。
            val ctStart = (keyEnd + 2) * 2
            val ctEnd = lowerHex.length - 26
            if (ctStart < 4 || ctEnd <= ctStart || (ctEnd - ctStart) % 2 != 0) return null
            if (lowerHex.substring(ctStart - 4, ctStart) != "2324") return null
            // v1.0.43 P2-22：IV 同步修正——不再取解码文本的末尾 13 个字符
            // （解码文本含非 UTF-8 字节时会被替换字符破坏，尾部直接错位），
            // 改取末尾 26 个 hex 字符解码（13 个字符的 IV，与 ctEnd 的算法一致）。
            val ivStr = String(hexToBytes(lowerHex.takeLast(26)), Charsets.UTF_8)
            val iv = padTo16(ivStr)
            val ct = hexToBytes(lowerHex.substring(ctStart, ctEnd))
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            // javax 的 PKCS5Padding 在 doFinal 时已去掉 PKCS7 填充
            // （Python 版 decrypt.py 要手动去填充，Java 不用再做一次，
            // 再做会误伤正常结尾的字节）。
            val plain = cipher.doFinal(ct)
            val text = String(plain, Charsets.UTF_8).trim()
            if (text.startsWith("{")) text else null
        } catch (_: Exception) {
            null
        }
    }

    /** key/IV 字符串补 '0' 到 16 字节（FanchangWang pad_end 的原意；
     * 超过 16 字节截断——公开实现里超过会直接报错，本 App 截断更宽容）。 */
    private fun padTo16(s: String): ByteArray {
        val b = s.toByteArray(Charsets.UTF_8)
        if (b.size == 16) return b
        if (b.size > 16) return b.copyOfRange(0, 16)
        return (b + ByteArray(16 - b.size) { '0'.code.toByte() })
    }

    private fun hexToBytes(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "hex 长度不是偶数" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun parse(text: String, baseUrl: String = ""): BoxConfig {
        val raw = stripJsonComments(text)
        if (raw.isEmpty()) {
            // stripJsonComments 在未闭合块注释时返回 ""（整段不可信）——
            // 与“真的空配置”分开报错，别让用户以为文件没传上来。
            val err = if (text.contains("/*") && !text.contains("*/")) {
                "配置里的块注释未闭合（/* 没有对应的 */），无法解析"
            } else {
                "配置是空的"
            }
            return BoxConfig(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), "", err)
        }
        val jsonText = when {
            raw.startsWith("{") -> raw
            else -> unwrapBase64Wrapped(raw)
                ?: tryAesCbc(raw)
                ?: return BoxConfig(
                    emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), "",
                    if (raw.trimStart().startsWith("<", ignoreCase = true)) {
                        "拉到的是网页 HTML，不是配置（该地址对浏览器返回了网页；饭太硬这类地址需 TVBox 客户端访问，请确认地址无误后重试）"
                    } else {
                        "配置不是 JSON 格式（已试过明文、Base64 包裹与 AES 解密，均未成功；若是加密配置，请确认配置来源）"
                    },
                )
        }
        // 解包（Base64/AES）出来的 JSONC 同样可能带注释，必须再剥一次；
        // v1.0.14 调试：饭太硬图片配置解出的 JSONC 里有 // 注释行，旧代码
        // 只在入口剥一次，解包后直接 JSONObject 就在第 17 行报 Missing value。
        // stripJsonComments 是幂等的（字符串内 // 不动），明文分支重复剥也无害。
        val root = try {
            JSONObject(stripJsonComments(jsonText))
        } catch (e: Exception) {
            return BoxConfig(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), "", "JSON 解析失败：${e.message}")
        }
        return parseRoot(root, baseUrl)
    }

    fun parseRoot(root: JSONObject, baseUrl: String = ""): BoxConfig {
        // ---------- sites：按 key 去重（ApiConfig.parseJson） ----------
        val sites = mutableListOf<BoxSite>()
        val seenKeys = mutableSetOf<String>()
        val sitesArr = root.optJSONArray("sites")
        if (sitesArr != null) {
            for (i in 0 until sitesArr.length()) {
                val o = sitesArr.optJSONObject(i) ?: continue
                val key = o.optString("key", "").trim()
                val name = o.optString("name", "").trim().ifEmpty { key }
                if (name.isEmpty()) continue
                val rawApi = o.optString("api", "").trim()
                val api = normalizeApi(rawApi, baseUrl)
                // v1.0.101：去重键含关键配置（key+api+type+ext+jar）——
                // 以前只按 key，同 key 不同 ext/jar 的站（同蜘蛛不同
                // 配置）被静默跳过；空 api 不自动去重（无地址可比，
                // 每条都保留，导入报告里如实呈现）。
                if (api.isNotEmpty()) {
                    val dedupKey = listOf(
                        key, api, o.opt("type")?.toString().orEmpty(),
                        extString(o), o.optString("jar", "").trim(),
                    ).joinToString("\u0000")
                    if (!seenKeys.add(dedupKey)) continue
                }
                val type = when (val t = o.opt("type")) {
                    is Number -> t.toInt()
                    is String -> t.trim().toIntOrNull() ?: when (t.trim().lowercase()) {
                        "xml" -> 0
                        "json", "maccms" -> 1
                        "爬虫", "csp", "spider" -> 3
                        else -> -1
                    }
                    else -> o.optInt("type", -1)
                }
                // v1.0.15 阶段 1：class 字段有两种形态——字符串 "电影,电视剧"
                // 与对象数组 [{type_id,type_name}]，两种都认；对象数组同时
                // 留进 classList（VideoSource.classJson），分类兜底时用。
                val classList = mutableListOf<Pair<String, String>>()
                val classArr = o.optJSONArray("class")
                if (classArr != null) {
                    for (j in 0 until classArr.length()) {
                        // v1.0.101：class 字符串数组形态（["电影","剧集"]）
                        // 以前整表跳过、分类为空；字符串即 type_name，
                        // type_id 同名兜底。
                        val cs = classArr.optString(j, "").trim()
                        if (cs.isNotEmpty() && classArr.optJSONObject(j) == null) {
                            classList.add(cs to cs)
                            continue
                        }
                        val co = classArr.optJSONObject(j) ?: continue
                        val tid = co.optString("type_id", "")
                        val tname = co.optString("type_name", "")
                        if (tname.isNotEmpty()) classList.add(tid to tname)
                    }
                }
                // class 字符串形态才按逗号切；对象数组形态不走字符串切分
                // （optString 会把整个数组打成一段文本再切，得到的是
                // {"type_name":"电影" 这种碎片——BoxConfigClassTest 曾报此错），
                // 对象数组走下面的 classList 兜底。
                val classStringCats = when (val c = o.opt("class")) {
                    is String -> c.split(",").map { it.trim() }.filter { it.isNotEmpty() }
                    else -> emptyList()
                }
                val cats = stringOrList(o, "categories").ifEmpty {
                    classStringCats
                }.ifEmpty { classList.map { it.second } }
                val kind = siteKindFor(type, api)
                val reason = unusableReasonFor(kind, api)
                sites.add(
                    BoxSite(
                        key = key,
                        name = name,
                        type = type,
                        appType = appTypeFor(type, api),
                        api = api,
                        // TVboxOSC 缺省：searchable / quickSearch / filterable 都是 1
                        searchable = intField(o, "searchable", 1),
                        quickSearch = intField(o, "quickSearch", 1),
                        filterable = intField(o, "filterable", 1),
                        playUrl = normalizeApi(o.optString("playUrl", ""), baseUrl),
                        ext = extString(o),
                        jar = normalizeJarField(o.optString("jar", ""), baseUrl),
                        playerType = intField(o, "playerType", -1),
                        categories = cats,
                        click = o.optString("click", ""),
                        hide = intField(o, "hide", 0),
                        indexs = intField(o, "indexs", 0),
                        headers = headerMap(o),
                        // v1.0.13：可用 = 形态是直连型且 api 是网址；csp/js
                        // 在解析时算不可用（csp 等 jar 检测结论，js 需开扩展）。
                        // v1.0.61：py 蜘蛛已支持——开关开时（reason 为空）算
                        // 可用，开关关时 reason 点名设置项、算不可用；源是否
                        // 真能跑由“测试”验证（与 csp/js 同款两段式）。
                        usable = (kind in setOf("xml", "json", "http4", "http") &&
                            (api.startsWith("http://") || api.startsWith("https://"))) ||
                            (kind == "py" && reason.isEmpty()) ||
                            (kind == "node" && reason.isEmpty()),
                        kind = kind,
                        reason = reason,
                        classList = classList,
                        // v1.0.101：filters 字符串形态（JSON 串）也保留。
                        filtersJson = when (val f = o.opt("filters")) {
                            is JSONObject, is JSONArray -> f.toString()
                            is String -> f.trim()
                            else -> ""
                        },
                        // v1.0.77：取播放地址超时（秒，TVBoxOS SourceBean.timeout 同款）。
                        timeout = intField(o, "timeout", 0),
                    ),
                )
            }
        }
        // ---------- parses：按 name 去重（ApiConfig.parseJson） ----------
        val parses = mutableListOf<BoxParse>()
        val seenParseKeys = mutableSetOf<String>()
        val parsesArr = root.optJSONArray("parses")
        if (parsesArr != null) {
            for (i in 0 until parsesArr.length()) {
                val o = parsesArr.optJSONObject(i) ?: continue
                val url = normalizeApi(o.optString("url", ""), baseUrl)
                if (url.isEmpty()) continue
                val name = o.optString("name", "").trim().ifEmpty { url }
                val parseHeader = headerMap(o)
                // v1.0.101：解析接口去重键含关键配置——以前只按 name，
                // 同名不同 url/type/ext/header 的接口被静默跳过。
                val parseKey = listOf(
                    name, url, intField(o, "type", 1).toString(),
                    extString(o), headersDigest(parseHeader),
                    o.optString("click", "").trim(),
                ).joinToString("\u0000")
                if (!seenParseKeys.add(parseKey)) continue
                parses.add(
                    BoxParse(
                        name = name,
                        url = url,
                        ext = extString(o),
                        // v1.0.23：type 缺省按 1（JSON）算——旧版全按 JSON 试，
                        // 缺省 0 会把没写 type 的接口全变成 Web 嗅探，行为变了。
                        type = intField(o, "type", 1),
                        header = parseHeader,
                        click = o.optString("click", "").trim(),
                    ),
                )
            }
        }
        // ---------- lives：按 ApiConfig.loadLives 解析 ----------
        // v1.0.101：组级/频道级 epg、ua、header(s)、logo 全读——组级
        // 作兜底、频道级优先；ua 并入 headers 的 User-Agent。
        fun liveHeaders(o: JSONObject, groupHeader: Map<String, String>, groupUa: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            fun put(k: String, v: String) {
                if (k.isBlank() || v.isBlank()) return
                out.keys.removeAll { it.equals(k, ignoreCase = true) }
                out[k.trim()] = v.trim()
            }
            groupHeader.forEach { (k, v) -> put(k, v) }
            if (groupUa.isNotBlank()) put("User-Agent", groupUa)
            headerMap(o).forEach { (k, v) -> put(k, v) }
            val ua = o.optString("ua", "").trim().ifEmpty { o.optString("userAgent", "").trim() }
            if (ua.isNotEmpty()) put("User-Agent", ua)
            return out
        }
        fun liveLogo(o: JSONObject, fallback: String): String =
            normalizeApi(
                o.optString("logo", "").trim()
                    .ifEmpty { o.optString("tvg-logo", "").trim() }
                    .ifEmpty { o.optString("icon", "").trim() },
                baseUrl,
            ).ifEmpty { fallback }
        val lives = mutableListOf<BoxLiveGroup>()
        val livesArr = root.optJSONArray("lives")
        if (livesArr != null) {
            for (i in 0 until livesArr.length()) {
                val o = livesArr.optJSONObject(i) ?: continue
                val groupRaw = o.optString("group", "").trim()
                val groupEpg = normalizeApi(o.optString("epg", ""), baseUrl)
                val groupUa = o.optString("ua", "").trim()
                    .ifEmpty { o.optString("userAgent", "").trim() }
                val groupHeader = headerMap(o)
                val groupLogo = liveLogo(o, "")
                if (groupRaw.isEmpty() && o.optJSONArray("channels") == null) {
                    // m3u 链接形态的容错：{name, url}——TVboxOSC 只认 group/channels，
                    // 这里不断然丢弃，记成单频道组，URL 原样保留
                    val url = normalizeApi(o.optString("url", ""), baseUrl)
                    val gname = o.optString("name", "").trim()
                    if (gname.isNotEmpty() && url.isNotEmpty()) {
                        lives.add(
                            BoxLiveGroup(
                                gname, "",
                                listOf(
                                    BoxLiveChannel(
                                        gname, o.optString("tvg-id", "").trim(),
                                        o.optString("tvg-name", "").trim(), groupEpg,
                                        listOf(url), listOf("源1"),
                                        liveHeaders(o, emptyMap(), ""),
                                        groupLogo,
                                    ),
                                ),
                                groupEpg, groupUa, groupHeader, groupLogo,
                            ),
                        )
                    }
                    continue
                }
                // v1.0.29 P2：组名里的 _ 不再当密码分隔符——密码解析了却从不
                // 校验（全仓无一处使用），切分只会把“央视_高清”这类真组名
                // 切坏。组名原样保留，密码留空（等真要做密码校验时再定分隔规则）。
                val name: String = groupRaw
                val password: String = ""
                // v1.0.43 P2-22：匿名组（group 为空但 channels 非空）不再
                // 静默丢弃，用 "未分组" 兜底。
                val effectiveName = name.ifEmpty { "未分组" }
                val channels = mutableListOf<BoxLiveChannel>()
                val chArr = o.optJSONArray("channels")
                if (chArr != null) {
                    for (j in 0 until chArr.length()) {
                        val c = chArr.optJSONObject(j) ?: continue
                        val urls = mutableListOf<String>()
                        val srcNames = mutableListOf<String>()
                        // v1.0.101：urls 字符串形态与单 url 字段都认。
                        val rawUrls = stringOrList(c, "urls").ifEmpty {
                            c.optString("url", "").trim()
                                .takeIf { it.isNotEmpty() }?.let { listOf(it) }
                                ?: emptyList()
                        }
                        for (raw in rawUrls) {
                            val u = raw.trim()
                            if (u.isEmpty()) continue
                            val dollar = u.indexOf('$')
                            if (dollar > 0) {
                                srcNames.add(u.substring(0, dollar))
                                urls.add(u.substring(dollar + 1))
                            } else {
                                srcNames.add("源${urls.size + 1}")
                                urls.add(u)
                            }
                        }
                        if (urls.isEmpty()) continue
                        channels.add(
                            BoxLiveChannel(
                                name = c.optString("name", "").trim(),
                                tvgId = c.optString("tvg-id", "").trim()
                                    .ifEmpty { c.optString("tvgId", "").trim() },
                                tvgName = c.optString("tvg-name", "").trim()
                                    .ifEmpty { c.optString("tvgName", "").trim() },
                                epg = normalizeApi(c.optString("epg", ""), baseUrl).ifEmpty { groupEpg },
                                urls = urls.map { normalizeApi(it, baseUrl) },
                                sourceNames = srcNames,
                                headers = liveHeaders(c, groupHeader, groupUa),
                                logo = liveLogo(c, groupLogo),
                            ),
                        )
                    }
                }
                if (channels.isEmpty()) {
                    // v1.0.13：{group, url} 形态——组名 + 单个播放列表地址
                    // （TVBox loadLives 也认这种写法）；url 为空的组直接丢弃。
                    val url = normalizeApi(o.optString("url", ""), baseUrl)
                    if (url.isNotEmpty()) {
                        channels.add(
                            BoxLiveChannel(
                                effectiveName, "", "", groupEpg, listOf(url), listOf("源1"),
                                liveHeaders(o, emptyMap(), ""), groupLogo,
                            ),
                        )
                    }
                }
                if (channels.isNotEmpty()) {
                    lives.add(
                        BoxLiveGroup(
                            effectiveName, password, channels,
                            groupEpg, groupUa, groupHeader, groupLogo,
                        ),
                    )
                }
            }
        }
        // ---------- rules：{host, rule[], filter[]} 或 {hosts[], regex[]} ----------
        // v1.0.101：前者是嗅探规则（sniff），后者是去广净化规则
        // （purify），kind 标明、host 通配规范化；rule/filter/regex/
        // hosts 的单字符串形态也认。{host, regex} 同样算 purify。
        val rules = mutableListOf<BoxRule>()
        val rulesArr = root.optJSONArray("rules")
        if (rulesArr != null) {
            for (i in 0 until rulesArr.length()) {
                val o = rulesArr.optJSONObject(i) ?: continue
                val ruleList = stringOrList(o, "rule")
                val filterList = stringOrList(o, "filter")
                val regexes = stringOrList(o, "regex")
                val host = normalizeRuleHost(o.optString("host", ""))
                if (host.isNotEmpty()) {
                    if (ruleList.isEmpty() && regexes.isNotEmpty()) {
                        rules.add(BoxRule(host, regexes, filterList, BoxRule.KIND_PURIFY))
                    } else {
                        rules.add(BoxRule(host, ruleList, filterList, BoxRule.KIND_SNIFF))
                    }
                    continue
                }
                val hosts = stringOrList(o, "hosts")
                if (regexes.isNotEmpty()) {
                    hosts.forEach { h ->
                        rules.add(
                            BoxRule(
                                normalizeRuleHost(h), regexes, filterList,
                                BoxRule.KIND_PURIFY,
                            ),
                        )
                    }
                } else {
                    hosts.forEach { h ->
                        rules.add(
                            BoxRule(
                                normalizeRuleHost(h), ruleList, filterList,
                                BoxRule.KIND_SNIFF,
                            ),
                        )
                    }
                }
            }
        }
        // ---------- flags / spider ----------
        val flags = stringOrList(root, "flags")
        val spider = normalizeJarField(root.optString("spider", ""), baseUrl)
        return BoxConfig(sites, parses, lives, rules, flags, spider)
    }
}
