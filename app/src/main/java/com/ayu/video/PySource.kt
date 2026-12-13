package com.ayu.video

import com.github.catvod.utils.Crypto
import org.json.JSONObject

/**
 * v1.0.61：py 蜘蛛源解析（纯 Kotlin，可 JVM 单测）。
 *
 * 站的 api 有两种形态（与 BoxConfigParser.siteKindFor 的 "py" 判定一致）：
 * - api 本身是 .py 地址（http(s) 或相对路径）：源就是 api；ext 原样当
 *   init 的 extend（一般是 JSON 配置，见 CatVodSpider 的 Python 范例）。
 * - api 是 py_xxx：源在 ext 里——ext 是 URL 直接用；ext 是 JSON 且含
 *   py_url 时取 py_url，extend 仍用 ext 原文（蜘蛛 init 自己解析 JSON）。
 * 相对地址按 baseUrl 补全（与 BoxConfig.normalizeApi 同款）。
 *
 * 多文件蜘蛛已支持（getDependence 预下载 + 兄弟文件按源地址相对
 * 解析，见 pybridge 的 _PyModuleRuntime）；本文件只负责入口地址解析。
 */
object PySource {

    /** 远端 .py 下载上限（JsSpider 的 512KB 不够——py 蜘蛛常带大段示例数据；
     * jar 上限 32MB 太大；2MB 居中，超了报明确原因）。 */
    const val MAX_PY_BYTES = 2 * 1024 * 1024L

    /** 远端 .py 下载超时（与 JsSpider.REMOTE_JS_TIMEOUT_MS 一致；v1.0.64 由 10 秒放宽到 25 秒）。 */
    const val REMOTE_PY_TIMEOUT_MS = 25_000

    /** resolve 的结果：.py 下载地址 + 传给蜘蛛 init() 的 extend。 */
    data class Resolved(val url: String, val initExtend: String)

    fun resolve(api: String, ext: String, baseUrl: String): Resolved {
        val a = api.trim()
        val path = a.substringBefore('?').substringBefore('#')
        if (path.lowercase().endsWith(".py")) {
            return Resolved(resolveUrl(a, baseUrl), ext)
        }
        if (a.startsWith("py_")) {
            val e = ext.trim()
            if (e.isEmpty()) {
                throw IllegalStateException("py 站 ${a} 需要在 ext 里填 .py 地址（或含 py_url 的 JSON），现在 ext 是空的")
            }
            if (e.startsWith("http://") || e.startsWith("https://")) {
                return Resolved(e.substringBefore('#'), "")
            }
            if (e.startsWith("{")) {
                val pyUrl = try {
                    JSONObject(e).optString("py_url", "").trim()
                } catch (_: Exception) {
                    ""
                }
                if (pyUrl.isNotEmpty()) return Resolved(resolveUrl(pyUrl, baseUrl), ext)
                throw IllegalStateException("py 站 ${a} 的 ext 是 JSON，但里面没有 py_url")
            }
            // ext 是相对 .py 路径。
            if (e.substringBefore('?').substringBefore('#').lowercase().endsWith(".py")) {
                return Resolved(resolveUrl(e, baseUrl), "")
            }
            throw IllegalStateException("py 站 ${a} 的 ext 既不是 .py 地址也不是含 py_url 的 JSON：$e")
        }
        throw IllegalStateException("不是 py 蜘蛛地址：${CrashLog.sanitizeUrlForLog(api)}")
    }

    /** 相对 .py 地址按 baseUrl 补全（与 JsSpider/SpiderJarSpec 同口径）：
     * 绝对地址原样，// 协议相对补 https:，其余（含裸文件名）按
     * baseUrl 相对解析；baseUrl 为空或解析失败原样返回。 */
    internal fun resolveUrl(url: String, baseUrl: String): String {
        val u = url.trim()
        if (u.isEmpty()) return u
        if (u.startsWith("http://") || u.startsWith("https://")) return u
        if (u.startsWith("//")) return "https:$u"
        if (baseUrl.isEmpty()) return u
        return try {
            java.net.URL(java.net.URL(baseUrl), u).toString()
        } catch (_: Exception) {
            u
        }
    }

    /**
     * 远端 .py 的缓存文件名（与 JsSpider.scriptFileNameFor 同款防投毒）：
     * sha256(下载地址) + "_" + 安全名——两个不同站的同名 .py 不会互相覆盖。
     * py_xxx 的站没有 URL 文件名时用 api 本身当名。
     */
    fun scriptFileNameFor(sourceUrl: String, api: String): String {
        val raw = sourceUrl.substringAfterLast('/').substringBefore('?').substringBefore('#')
            .ifEmpty { api }
        val safe = raw.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
            .takeIf { it.isNotEmpty() } ?: "py_spider"
        val name = if (safe.endsWith(".py")) safe else "$safe.py"
        return "${Crypto.sha256(sourceUrl)}_$name"
    }

    /**
     * .py 内容是不是像个 py 蜘蛛。只拦一种确定的坏内容：首个非空字符是 '<'
     * （服务器回了 HTML 报错页/首页，却按 .py 存下来了；与
     * JsSpider.isPlausibleScript 同款）。不要求含 "class Spider"——
     * 有的蜘蛛先 import 再定义类，硬要求会误杀。
     */
    fun isPlausiblePyScript(text: String): Boolean {
        val t = text.trimStart()
        return t.isNotEmpty() && !t.startsWith("<")
    }
}
