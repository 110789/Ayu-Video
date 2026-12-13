package com.ayu.video

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.github.catvod.crawler.Spider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * v1.0.103 猫爪 Node 蜘蛛薄包装：继承 catvod Spider 基类，
 * 内部调 bundle 本地服务（CatPawOpen 协议）：
 * /init /home /category /detail /play /search，参数与回包按协议文档。
 * 回包是 TVBox JSON 形态，透传给 SpiderJson 解析，复用现有
 * 浏览/详情/换线/健康分全链。
 */
class NodeSpider(
    private val ctx: Context,
    private val ext: NodeConfig.NodeExt,
) : Spider() {

    @Volatile
    private var baseUrl: String = ""

    @Volatile
    private var initedFor: String = ""

    private fun ensureBase(): String {
        val r = NodeRuntime.ensureRunning(ctx, ext.configUrl)
        baseUrl = r.baseUrl
        val initKey = r.bundleId + "|" + r.md5 + "|" + ext.siteKey
        if (initedFor != initKey) {
            runCatching {
                NodeRuntime.callAction(
                    r.baseUrl,
                    NodeConfig.endpointPath(ext.siteApi, "init"),
                    NodeConfig.initBody(ext.siteExt),
                    30_000,
                )
            }
            initedFor = initKey
        }
        return r.baseUrl
    }

    /**
     * v1.0.104：站接口 POST JSON body（GET 必 404，见 NodeRuntime.callAction）。
     * v1.0.105：默认超时 30→45 秒——bundle 内部上游单请求超时就是
     * 20 秒（桌面实测黄人 home 21–24 秒才回），30 秒口径慢站必被掐。
     */
    private fun call(action: String, jsonBody: String, timeoutMs: Int = 45_000): String {
        val base = ensureBase()
        val body = NodeRuntime.callAction(base, NodeConfig.endpointPath(ext.siteApi, action), jsonBody, timeoutMs)
        return handleAction(body) ?: body
    }

    /**
     * Action 通道（协议文档 8 项）：toast 弹提示、saveProfile/queryProfile
     * 本地存取、urlPush 转播放地址、openInternal/ExternalWebview 打开网页、
     * danmuPush/getPlayInfo 如实说明不支持（返回 msg，不假装）。
     * 非 action 回包返回 null（原样透传）。
     */
    private fun handleAction(body: String): String? {
        val root = try { JSONObject(body) } catch (_: Exception) { return null }
        val action = root.optString("action")
        if (action.isEmpty()) return null
        val opt = root.optJSONObject("opt") ?: JSONObject()
        return when (action) {
            "toast" -> {
                val msg = opt.optString("message")
                if (msg.isNotEmpty()) {
                    Handler(Looper.getMainLooper()).post {
                        // v1.0.108：不显示浮层提示
                    }
                }
                JSONObject().put("list", JSONArray()).toString()
            }
            "saveProfile" -> {
                profileFile().apply { parentFile?.mkdirs() }.writeText(opt.toString())
                JSONObject().put("code", 0).toString()
            }
            "queryProfile" -> {
                val saved = runCatching { JSONObject(profileFile().readText()) }.getOrDefault(JSONObject())
                JSONObject().put("code", 0).put("data", saved).toString()
            }
            "urlPush" -> {
                val url = opt.optString("url")
                JSONObject().put("parse", 0).put("url", url).toString()
            }
            "openInternalWebview", "openExternalWebview" -> {
                val url = opt.optString("url")
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    runCatching {
                        ctx.startActivity(
                            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                }
                JSONObject().put("list", JSONArray()).toString()
            }
            else -> JSONObject()
                .put("msg", "该 Node 源的 $action 动作本 App 暂不支持")
                .put("list", JSONArray())
                .toString()
        }
    }

    private fun profileFile(): File =
        File(NodeRuntime.bundleDir(ctx, NodeConfig.bundleId(ext.configUrl)), "profile.json")

    override fun homeContent(filter: Boolean): String =
        absolutizePics(call("home", NodeConfig.homeBody(filter)))

    override fun homeVideoContent(): String =
        try {
            // 部分 bundle 首页推荐单独走 homeVod；没注册该路由的站 404，回退 home。
            absolutizePics(call("homeVod", NodeConfig.homeBody(false)))
        } catch (e: NodeRuntime.NodeHttpException) {
            if (e.code == 404) homeContent(false) else throw e
        }

    override fun categoryContent(
        tid: String,
        pg: String,
        filter: Boolean,
        extend: HashMap<String, String>,
    ): String = absolutizePics(
        call("category", NodeConfig.categoryBody(tid, pg, filter, extend)),
    )

    override fun detailContent(ids: List<String>): String =
        absolutizePics(call("detail", NodeConfig.detailBody(ids)))

    override fun searchContent(key: String, quick: Boolean, pg: String): String =
        absolutizePics(call("search", NodeConfig.searchBody(key, pg, quick)))

    override fun playerContent(flag: String, id: String, vipFlags: List<String>): String {
        val body = call("play", NodeConfig.playBody(flag, id), 60_000)
        return rewriteLocalPlayUrls(NodeConfig.normalizePlayJson(body))
    }

    /** 相对 vod_pic 按运行时 base 绝对化，避免 node:// 伪地址拼死链。 */
    private fun absolutizePics(json: String): String {
        val base = baseUrl
        if (base.isEmpty() || !json.contains("vod_pic")) return json
        return try {
            val root = JSONObject(json)
            val list = root.optJSONArray("list") ?: return json
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                val pic = item.optString("vod_pic")
                if (pic.startsWith("/")) item.put("vod_pic", base + pic)
            }
            root.toString()
        } catch (_: Exception) {
            json
        }
    }

    /**
     * play 回的本机运行时地址（127.0.0.1:<node端口>/...）改写成本地代理
     * /s/<token> 形再给播放器：不扩大 127 放行面，Range/请求头经
     * LocalProxy 转发（网盘 proxy 长连接同理）。
     */
    private fun rewriteLocalPlayUrls(json: String): String {
        val base = baseUrl
        if (base.isEmpty()) return json
        return try {
            val root = JSONObject(json)
            val headers = LinkedHashMap<String, String>()
            root.optJSONObject("header")?.let { h ->
                val keys = h.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val v = h.optString(k)
                    if (v.isNotEmpty()) headers[k] = v
                }
            }
            fun rewrite(u: String): String =
                // v1.0.116：只改写 Node 本机 origin（scheme+host+port
                // 与运行时 base 完全一致）的地址；任意 127.0.0.1 端口
                // 不再借代理放行（本机其他服务不暴露给播放链路）。
                if (isNodeOriginUrl(u, base)) {
                    LocalProxy.urlFor(u, headers, allowLocalTarget = true)
                } else {
                    u
                }
            when (val url = root.opt("url")) {
                is String -> root.put("url", rewrite(url))
                is JSONArray -> {
                    for (i in 0 until url.length()) {
                        val v = url.optString(i)
                        if (v.startsWith("http")) url.put(i, rewrite(v))
                    }
                }
            }
            root.toString()
        } catch (_: Exception) {
            json
        }
    }

    override fun destroy() {
        // 运行时是共享进程，不随单个站销毁；切换 bundle/关开关时由
        // NodeRuntime.stop 统一停。
    }
}

object NodeSpiderCache {
    private val cache = ConcurrentHashMap<String, NodeSpider>()

    fun spiderFor(ctx: Context, source: VideoSource): NodeSpider {
        val ext = NodeConfig.decodeExt(source.ext)
            ?: throw IllegalStateException("Node 源配置损坏（ext 缺失），请重新导入该配置")
        return cache.computeIfAbsent(source.key) { NodeSpider(ctx.applicationContext, ext) }
    }

    fun instanceForSite(siteKey: String): Spider? = cache[siteKey]

    fun allInstances(): List<Spider> = cache.values.toList()

    fun release(siteKey: String) {
        cache.remove(siteKey)?.runCatching { close() }
    }
}

/** v1.0.116：地址是否与 Node 运行时 base 同 origin（纯函数）。 */
internal fun isNodeOriginUrl(url: String, baseUrl: String): Boolean {
    fun origin(s: String): String? = try {
        val u = java.net.URL(s.trim())
        val port = if (u.port >= 0) u.port else u.defaultPort
        "${u.protocol.lowercase()}://${u.host.lowercase()}:$port"
    } catch (_: Exception) { null }
    val a = origin(url) ?: return false
    val b = origin(baseUrl) ?: return false
    return a == b && url.trim().startsWith("http", ignoreCase = true)
}
