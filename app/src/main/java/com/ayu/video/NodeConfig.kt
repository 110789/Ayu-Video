package com.ayu.video

import org.json.JSONObject
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest

/**
 * v1.0.103 猫爪 Node（index.js.md5）纯逻辑：api/key/ext 编解码、
 * /config 站表合成、md5 文本校验、播放回包规范化。
 * 逻辑参考 CatVodOpen / CatPawOpen 协议文档（非官方），不复制代码。
 * 本文件只用 org.json + java.*，可在 JVM 单测。
 */
object NodeConfig {

    const val API_PREFIX = "node://"

    fun isNodeApi(api: String): Boolean = api.startsWith(API_PREFIX)

    /** bundle 身份：去 userinfo 的 configUrl 的 sha256 前 16 位（账密轮换不改身份）。 */
    fun bundleId(configUrl: String): String = sha256Hex(stripUserInfo(configUrl)).take(16)

    fun stripUserInfo(url: String): String = try {
        val u = URI(url)
        URI(u.scheme, null, u.host, u.port, u.path, u.query, u.fragment).toString()
    } catch (_: Exception) {
        url.replace(Regex("^(https?://)[^/@]+@"), "$1")
    }

    fun apiFor(configUrl: String, siteKey: String): String =
        API_PREFIX + bundleId(configUrl) + "/" + URLEncoder.encode(siteKey, "UTF-8")

    fun keyFor(configUrl: String, siteKey: String): String =
        "node_" + bundleId(configUrl) + "_" + sha256Hex(siteKey).take(8)

    /** index.js.md5 -> 同目录 index.js；index.config.js.md5 -> index.config.js。 */
    fun bundleUrlFromMd5Url(md5Url: String): String {
        val q = md5Url.indexOf('?')
        val base = if (q >= 0) md5Url.substring(0, q) else md5Url
        val query = if (q >= 0) md5Url.substring(q) else ""
        return base.removeSuffix(".md5") + query
    }

    fun configJsMd5Url(md5Url: String): String =
        md5Url.replace("index.js.md5", "index.config.js.md5")

    /** md5 文件文本 -> 32 位小写 hex；容忍空白/文件名后缀，非法返回 null。 */
    fun parseMd5Text(text: String): String? {
        val m = Regex("[0-9a-fA-F]{32}").find(text.trim()) ?: return null
        return m.value.lowercase()
    }

    fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    data class NodeExt(
        val configUrl: String,
        val md5: String,
        val siteKey: String,
        val siteApi: String,
        val siteExt: String,
    )

    fun encodeExt(e: NodeExt): String = JSONObject().apply {
        put("__node", JSONObject().apply {
            put("configUrl", e.configUrl)
            put("md5", e.md5)
            put("siteKey", e.siteKey)
            put("siteApi", e.siteApi)
        })
        put("ext", e.siteExt)
    }.toString()

    fun decodeExt(ext: String): NodeExt? = try {
        val root = JSONObject(ext)
        val n = root.optJSONObject("__node") ?: return null
        val configUrl = n.optString("configUrl")
        if (configUrl.isEmpty()) return null
        NodeExt(
            configUrl = configUrl,
            md5 = n.optString("md5"),
            siteKey = n.optString("siteKey"),
            siteApi = n.optString("siteApi"),
            siteExt = root.optString("ext"),
        )
    } catch (_: Exception) {
        null
    }

    /**
     * /config 回包 -> VideoSource 列表。形态兼容：
     * {video:{sites:[...]}} / {sites:[...]}。只收 type 3/4 或缺省的视频站；
     * type 4 是推送站，保留（indexs 语义由上层处理）。
     */
    fun sourcesFromConfig(configJson: String, configUrl: String, md5: String): List<VideoSource> {
        val root = JSONObject(configJson)
        val sites = root.optJSONObject("video")?.optJSONArray("sites")
            ?: root.optJSONArray("sites")
            ?: return emptyList()
        val out = ArrayList<VideoSource>()
        for (i in 0 until sites.length()) {
            val s = sites.optJSONObject(i) ?: continue
            val siteKey = s.optString("key").ifEmpty { continue }
            val name = s.optString("name").ifEmpty { siteKey }
            val siteApi = s.optString("api").ifEmpty { "/spider/$siteKey/3" }
            val cats = ArrayList<String>()
            s.optJSONArray("categories")?.let { arr ->
                for (j in 0 until arr.length()) arr.optString(j).takeIf { it.isNotEmpty() }?.let(cats::add)
            }
            out += VideoSource(
                name = name,
                api = apiFor(configUrl, siteKey),
                type = "爬虫",
                cats = cats,
                key = keyFor(configUrl, siteKey),
                searchable = s.optInt("searchable", 1),
                quickSearch = s.optInt("quickSearch", 1),
                playUrl = s.optString("playUrl"),
                ext = encodeExt(NodeExt(configUrl, md5, siteKey, siteApi, s.optString("ext"))),
                filterable = s.optInt("filterable", 1),
                timeout = s.optInt("timeout", 0),
            )
        }
        return out
    }

    /** 站接口路径：siteApi 前缀 + /home 等；siteApi 可能是 /spider/<key>/3 或完整 URL。 */
    fun endpointPath(siteApi: String, action: String): String {
        val base = siteApi.trim().trimEnd('/')
        return if (base.startsWith("http://") || base.startsWith("https://")) {
            try {
                val u = URI(base)
                (u.path.trimEnd('/') + "/" + action)
            } catch (_: Exception) {
                "/$action"
            }
        } else {
            (if (base.startsWith("/")) base else "/$base") + "/" + action
        }
    }

    /**
     * v1.0.104 站接口请求体（桌面实跑公开 bundle 探明，两代 bundle 一致）：
     * 路由只注册 POST（GET /spider/<key>/3/home 必 404，真机首测证实），
     * 参数在 JSON body 里、类型化（filter/quick 是布尔、filters 是对象，
     * 不是 query 字符串）。/config、/check 仍是 GET，不走这里。
     */
    fun initBody(siteExt: String): String =
        JSONObject().apply { if (siteExt.isNotEmpty()) put("ext", siteExt) }.toString()

    fun homeBody(filter: Boolean): String =
        JSONObject().put("filter", filter).toString()

    fun categoryBody(id: String, page: String, filter: Boolean, extend: Map<String, String>): String =
        JSONObject()
            .put("id", id)
            .put("page", page)
            .put("filter", filter)
            .put("filters", JSONObject(extend as Map<*, *>))
            .toString()

    fun detailBody(ids: List<String>): String =
        if (ids.size == 1) {
            JSONObject().put("id", ids[0]).toString()
        } else {
            JSONObject().put("id", org.json.JSONArray(ids)).toString()
        }

    fun searchBody(wd: String, page: String, quick: Boolean): String =
        JSONObject().put("wd", wd).put("page", page).put("quick", quick).toString()

    fun playBody(flag: String, id: String): String =
        JSONObject().put("flag", flag).put("id", id).toString()

    /** 服务端错误回包（Fastify {message,error,statusCode} 等）-> 人话原因，截断防刷屏。 */
    fun serverErrorMessage(body: String): String {
        val msg = try {
            val root = JSONObject(body)
            root.optString("message").ifEmpty { root.optString("msg") }
                .ifEmpty { root.optString("error") }
        } catch (_: Exception) {
            ""
        }
        return msg.trim().take(160)
    }

    /**
     * v1.0.105：bundle 回 500 多是站上游连不上（桌面实跑公开 bundle 对照：
     * 太奇 home 三次全 timeout of 20000ms、伊影 certificate has expired、
     * 黄人 21–24 秒慢但通），不是协议错。按服务端 message 里的网络错误
     * 形态分类，展示时如实标“站上游连不上”，不误报成接口问题。
     */
    fun isUpstreamNetworkError(code: Int, serverMsg: String): Boolean {
        if (code !in 500..599) return false
        val m = serverMsg.lowercase()
        return listOf(
            "econnreset", "socket hang up", "econnaborted", "etimedout",
            "timeout of", "timed out", "enotfound", "eai_again",
            "econnrefused", "certificate", "cert_", "network error",
            "read econnreset", "connection reset",
            // v1.0.106 真机新形态（通用归类，不针对单站）：category
            // aborted、站地址初始化失败——都是站上游/蜘蛛初始化层
            // 拿不到可用地址，不是我们协议拼错。
            "aborted", "初始化失败", "地址初始化", "init failed",
            "failed to fetch", "fetch failed", "request failed",
            "bad gateway", "service unavailable", "gateway timeout",
        ).any { m.contains(it) }
    }

    /** v1.0.106：空分类+空列表（站回了但没内容）统一站暂不可用文案。 */
    fun emptySiteMessage(): String =
        "站暂不可用（蜘蛛没出分类、列表也是空的），稍后重试或换站"

    /**
     * v1.0.105：快速失败的上游重置（连接被掐）重试一次常能通（连接预热/
     * 换一条连接）；已等满 bundle 内部 20 秒超时的不再重试，避免双倍等待。
     */
    fun shouldRetryNodeCall(code: Int, serverMsg: String, elapsedMs: Long): Boolean {
        if (!isUpstreamNetworkError(code, serverMsg)) return false
        if (elapsedMs > 15_000) return false
        val m = serverMsg.lowercase()
        return listOf("econnreset", "socket hang up", "econnrefused", "connection reset")
            .any { m.contains(it) }
    }

    /** Node 站接口错误的人话文案：上游连不上与协议/服务端错分开报。 */
    fun nodeErrorMessage(code: Int, path: String, serverMsg: String): String =
        if (isUpstreamNetworkError(code, serverMsg)) {
            "站上游连不上（$serverMsg），稍后重试或换站"
        } else {
            "Node 源接口 HTTP $code：$path" +
                if (serverMsg.isNotEmpty()) "（$serverMsg）" else ""
        }

    /**
     * /play 回包规范化为 SpiderJson.parsePlayer 认的形态：
     * - push:// 前缀剥掉、parse=0；
     * - url 数组 [清晰度, 地址, ...] 取第一个 http 地址（parsePlayer 已支持则透传）；
     * - action 回包转 msg（toast/urlPush 特殊处理在 NodeSpider）。
     * 本机运行时地址改写在 NodeSpider（需 LocalProxy），不在纯层。
     */
    fun normalizePlayJson(json: String): String {
        val root = try { JSONObject(json) } catch (_: Exception) { return json }
        val url = root.optString("url")
        if (url.startsWith("push://")) {
            root.put("url", url.removePrefix("push://"))
            if (!root.has("parse")) root.put("parse", 0)
        }
        return root.toString()
    }

    /** v1.0.105 Node 模块更新比对：本地 bundle md5 vs 远程 md5。 */
    enum class UpdateDecision { UP_TO_DATE, UPDATE_AVAILABLE, NO_LOCAL }

    fun updateDecision(localMd5: String, remoteMd5: String): UpdateDecision = when {
        localMd5.isEmpty() -> UpdateDecision.NO_LOCAL
        localMd5.equals(remoteMd5, ignoreCase = true) -> UpdateDecision.UP_TO_DATE
        else -> UpdateDecision.UPDATE_AVAILABLE
    }

    fun decodeSiteKey(api: String): String? {
        if (!isNodeApi(api)) return null
        val rest = api.removePrefix(API_PREFIX)
        val enc = rest.substringAfter('/', "")
        if (enc.isEmpty()) return null
        return try { URLDecoder.decode(enc, "UTF-8") } catch (_: Exception) { enc }
    }
}
