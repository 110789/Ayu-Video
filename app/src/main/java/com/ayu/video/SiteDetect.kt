package com.ayu.video

import kotlinx.coroutines.CancellationException
import java.net.URL

/**
 * 粘贴链接识别（v1.0.11 第 6 点）：
 * 视频源页「链接解析」以前只解析单个视频——粘贴一个视频站地址，
 * 它按视频页流程跑，找不到单条 m3u8 就报失败，站加不进来，没用。
 * 现在入口的主用途改成「加整个站」：先识别这是什么，再决定怎么做。
 *
 * 识别顺序（只用 MacCms / PageParser / BoxConfigParser，都是纯 JVM 逻辑）：
 * 1) 直链（.m3u8/.mp4 等）→ DirectMedia：不是站，走原来的单视频解析播它；
 * 2) 地址以 .json 结尾 → 拉下来按 TVBox 配置解析，能解析出站点 → ConfigJson，
 *    解析不出 → NotASite（写明为什么不是有效的 TVBox 配置）；
 * 3) MacCMS 采集接口探测（与 Ayu AddCustomSite 同款候选：/api.php 前路径、
 *    站点根、子目录前两级）→ 命中 → MacCmsSite，分类用源站真实分类
 *    （MacCms.categories，拉不到才用默认 4 类，并标明 catsFromSource=false）；
 * 4) 普通视频站：抓首页，extractVideoLinks 找影片入口 + detectSearchTpl
 *    识别搜索地址 → 有入口 → GenericSite；没入口但页面含视频站关键词
 *    （播放/影片/视频/电影/剧集/vod/play）→ 仍按站加，附注「未识别到影片入口」；
 *    既没入口也没关键词 → NotASite（明说为什么加不了，不静默失败）。
 *
 * 识别不了、或只是普通视频页时，调用方再回落到 PageParser.parseUrl
 * 做单视频解析（那条能力保留，不砍）。
 */
sealed class SiteDetectOutcome {
    /** 苹果 CMS 采集站：name / api 基地址 / 真实分类 / 分类是不是源站返回的 */
    data class MacCmsSite(
        val name: String,
        val api: String,
        val cats: List<String>,
        val catsFromSource: Boolean,
    ) : SiteDetectOutcome()

    /** 普通视频网站：name / 站地址 / 首页影片入口数 / 识别到的搜索模板 / 入口数是不是 0 */
    data class GenericSite(
        val name: String,
        val url: String,
        val linkCount: Int,
        val searchTpl: String,
    ) : SiteDetectOutcome()

    /** TVBox 格式 JSON 配置文本（已验证能解析出站点） */
    data class ConfigJson(val text: String) : SiteDetectOutcome()

    /** 猫爪 Node 配置（index.js.md5），走 Node 导入 */
    data class NodeConfigUrl(val url: String) : SiteDetectOutcome()

    /** 直链播放地址，不是站 */
    data class DirectMedia(val url: String) : SiteDetectOutcome()

    /** 加不了站的原因（调用方回落单视频解析或直接显示这句） */
    data class NotASite(val reason: String) : SiteDetectOutcome()
}

object SiteDetect {

    // v1.0.43 P1-30：MacCMS 探测循环的总预算（步间检查）。probeApi 单候选
    // 最长约 12 秒、最多 4 候选，另加 categories 一步——不限总预算时粘贴
    // 一个站地址最坏等 1 分钟以上；超预算就提前退出探测循环（不是报错，
    // 继续走后面的普通视频站识别）。
    const val DETECT_PROBE_BUDGET_MS = 30_000L

    /** MacCMS 采集接口探测的候选基地址（与 Ayu AddCustomSite 同款） */
    fun macCmsCandidates(url: String): List<String> {
        val parsed = try {
            URL(url)
        } catch (_: Exception) {
            return emptyList()
        }
        // v1.0.89：候选基地址保留 userinfo 与端口——以前 protocol://host
        // 重组把账密丢了，命中的采集源存进去不带账密、浏览必 401。
        val origin = originWithUserInfo(url)
        val cands = mutableListOf<String>()
        val idx = parsed.path.indexOf("/api.php")
        if (idx >= 0) cands.add(origin + parsed.path.substring(0, idx))
        cands.add(origin)
        val parts = parsed.path.trim('/').split("/").filter { it.isNotEmpty() }
        for (i in 1..minOf(2, parts.size)) {
            cands.add(origin + "/" + parts.take(i).joinToString("/"))
        }
        return cands.distinct()
    }

    private val videoSiteWords = listOf("播放", "影片", "视频", "电影", "剧集", "综艺", "动漫", "vod", "/play/", "在线观看")

    suspend fun detect(rawUrl: String): SiteDetectOutcome {
        val u = rawUrl.trim()
        if (u.isEmpty() || (!u.startsWith("http://") && !u.startsWith("https://"))) {
            return SiteDetectOutcome.NotASite("地址无效，请粘贴 http(s) 开头的网址")
        }
        if (!PageParser.validRemoteUrl(u)) {
            return SiteDetectOutcome.NotASite("地址无效或指向内网/本机")
        }
        // v1.0.89：猫爪 Node 配置（index.js.md5）不是 TVBox JSON 配置
        // 也不是采集接口，别再拿它去探 MacCMS，直接报清。
        if (BoxConfigParser.isNodeConfigUrl(u)) {
            return SiteDetectOutcome.NodeConfigUrl(u)
        }
        val parsed = try {
            URL(u)
        } catch (_: Exception) {
            return SiteDetectOutcome.NotASite("网址格式不对")
        }
        // 1) 直链：不是站
        if (PageParser.mediaTypeOf(u).isNotEmpty()) {
            return SiteDetectOutcome.DirectMedia(u)
        }
        val origin = "${parsed.protocol}://${parsed.host}"
        val name = parsed.host.removePrefix("www.")
        // 2) TVBox JSON 配置地址
        val path = parsed.path.lowercase()
        if (path.endsWith(".json")) {
            return try {
                val text = MacCms.fetchConfigText(u)
                val cfg = BoxConfigParser.parse(text, u)
                if (cfg.error == null && cfg.sites.isNotEmpty()) {
                    SiteDetectOutcome.ConfigJson(text)
                } else {
                    SiteDetectOutcome.NotASite(
                        "该地址是 JSON，但不是有效的 TVBox 配置：${cfg.error ?: "没有解析到站点（sites 为空）"}",
                    )
                }
            } catch (e: CancellationException) {
                // v1.0.43 P0-10：取消必须原样抛出，不能被下面的 catch 吃掉
                // 变成“拉取失败”继续跑（外层的 withTimeout 否则失效）。
                throw e
            } catch (e: Exception) {
                SiteDetectOutcome.NotASite("配置地址拉取失败：${e.message}")
            }
        }
        // 3) MacCMS 采集接口
        // v1.0.43 P1-30：探测循环加总预算（步间检查，见 DETECT_PROBE_BUDGET_MS）。
        val probeStartMs = System.currentTimeMillis()
        val probeDeadlineMs = probeStartMs + DETECT_PROBE_BUDGET_MS
        for (base in macCmsCandidates(u)) {
            if (System.currentTimeMillis() > probeDeadlineMs) break
            try {
                if (MacCms.probeApi(base)) {
                    var cats: List<String>? = null
                    // v1.0.47 P1-12：把探测循环的剩余预算传进 categories
                    // （MacCms.categoriesDetailed(api, budgetMs)）——以前
                    // 这里只在步间检查，categories 内部还有独立的 15 秒
                    // 预算，命中后总耗时可达约 55 秒，超 30 秒总预算。
                    val remainingMs = probeDeadlineMs - System.currentTimeMillis()
                    if (remainingMs > 0) {
                        try {
                            cats = MacCms.categories(base, remainingMs).map { it.name }.distinct()
                        } catch (e: CancellationException) {
                            // v1.0.43 P0-10：取消原样抛出。
                            throw e
                        } catch (_: Exception) {
                        }
                    }
                    // v1.0.11 修：以前这里写死 4 类；现在用源站真实分类，
                    // 拉不到才回退默认 4 类并标明
                    return if (!cats.isNullOrEmpty()) {
                        SiteDetectOutcome.MacCmsSite(name, base, cats, true)
                    } else {
                        SiteDetectOutcome.MacCmsSite(
                            name, base, listOf("电影", "剧集", "综艺", "动漫"), false,
                        )
                    }
                }
            } catch (e: CancellationException) {
                // v1.0.43 P0-10：取消原样抛出（probeApi/分类任一步的取消
                // 都不再被吃掉去试下一个候选）。
                throw e
            } catch (_: Exception) {
            }
        }
        // 4) 普通视频站：抓首页
        // v1.0.47 P1-12：fetchPage 的 10 秒改成 min（10 秒，剩余预算）——
        // 探测循环已耗近 30 秒时首页不再另跑满 10 秒；预算已耗尽时直接
        // 报探测超时，不再抓首页。
        val homeRemainingMs = probeDeadlineMs - System.currentTimeMillis()
        if (homeRemainingMs <= 0) {
            return SiteDetectOutcome.NotASite("探测超时（30 秒），未确认是视频站")
        }
        return try {
            val (body, finalUrl) = PageParser.fetchPage(
                u, "$origin/", PageParser.BROWSER_UA,
                timeoutMs = minOf(10_000L, homeRemainingMs).toInt(),
            )
            val links = PageParser.extractVideoLinks(body, finalUrl)
            val tpl = PageParser.detectSearchTpl(body, finalUrl)
            if (links.isNotEmpty()) {
                SiteDetectOutcome.GenericSite(name, u, links.size, tpl)
            } else {
                val low = body.lowercase()
                if (videoSiteWords.any { low.contains(it) }) {
                    SiteDetectOutcome.GenericSite(name, u, 0, tpl)
                } else {
                    SiteDetectOutcome.NotASite(
                        "该页面不像视频站：首页没找到影片入口，也没看到视频站的特征词（播放/影片/电影等）" +
                            "；可能是 JS 渲染、需要登录或人机验证的站。可把站里的某个影片页地址粘贴到这里按单视频解析。",
                    )
                }
            }
        } catch (e: CancellationException) {
            // v1.0.43 P0-10：取消原样抛出，不包成 NotASite。
            throw e
        } catch (e: Exception) {
            SiteDetectOutcome.NotASite("网络请求失败/超时，请检查网络（${e.message}）")
        }
    }
}
