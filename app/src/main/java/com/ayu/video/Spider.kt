package com.ayu.video

import android.content.Context
import android.util.Log
import com.github.catvod.Runtime
import com.github.catvod.crawler.Spider
import dalvik.system.DexClassLoader
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v1.0.12 蜘蛛源支持（最高优先级）。
 *
 * 对照 TVboxOSC（https://github.com/kukuqi666/TVboxOSC，AGPL-3.0）：
 * - JarLoader.parseJar(key, jar)：spider 字段按 ";md5;" 切分，md5 只做校验
 *   （不匹配抛异常、重新下载），缓存 jar 命中同 md5 直接加载；
 *   load() 用 DexClassLoader(file, cachePath, cachePath, 父加载器)。
 * - JarLoader.getSpider(key, api, ext, jar)：类名 = "com.github.catvod.spider."
 *   + api 去掉 "csp_" 前缀；newInstance() 后 spider.prepare(key)，
 *   再 SpiderLoader.load 调 spider.init(context, ext)。
 * - 基类 API（com.github.catvod.crawler.Spider）：homeContent(filter) 返回
 *   {"class":[...]}；categoryContent(tid, pg, filter, extend) 返回
 *   list/page/pagecount；detailContent(ids) 返回 vod_* 字段；
 *   searchContent(key, quick[, pg]) 返回 list；
 *   playerContent(flag, id, vipFlags) 返回 {"parse":0/1,"url":...,
 *   "header":{...},"playUrl":...}。
 * 本 App 的对应关系：
 * - SpiderJson（纯 JVM）：蜘蛛返回的 TVBox 格式 JSON → App 的 Video /
 *   MacCms.VodItem（detail 直接复用 MacCms.lines() 解析线路/集数）。
 * - SpiderJarLoader（Android）：下载 jar（相对地址按配置地址补全）→
 *   md5 校验 → 魔数检查 → DexClassLoader 加载 → 实例化 + prepare + init。
 * - Repo（见 Store.kt）：spider 分支接进 loadBrowse / searchAll /
 *   DetailScreen 详情 / PlayerScreen 播放。
 *
 * 诚实边界（实测结论，见汇报）：
 * - 用户 gitee 配置的 spider.jar.enc 是 CSJ1 加密壳（饭太硬 Guard），
 *   整个文件是密文、解密用的 native .so 不在文件里，沙箱与手机都解不开——
 *   SpiderJarLoader 遇到 CSJ1 明确报 EncryptedCsj1，不假装加载。
 *   v1.0.13 第 1 点做法 B：留了 GuardDecryptHook（用户自备解密包挂钩，
 *   见下）；做法 A（蜘蛛站 → 真实站映射表）已在 v1.0.15 删除——映射表
 *   内置真实站地址，违反“不得内置站点地址”的总约束；csp 站一律按爬虫
 *   落库，等蜘蛛 jar 加载（阶段 5）。
 * - 纯 dex jar（如 liucn 的 fty.jar，51 个标准 csp 类）与 Guard ZIP jar
 *   （fan.jar：stub dex + .so + .guard，解密在蜘蛛自己的 init() 里跑）
 *   走同一条加载路径。
 * - JS（drpy/函数式，见 JsSpider/JsEngine）与 Python（py_，见
 *   PySpider/pybridge）蜘蛛已由各自引擎支持，不走本 jar 加载路径；
 *   Js/Dialog 是真实实现（见 com.github.catvod.utils），不是存根。
 */

// ===================== 蜘蛛返回 JSON → App 模型（纯 JVM，可单元测试） =====================

object SpiderJson {

    data class SpiderCategory(val id: String, val name: String)
    data class SpiderPage(val videos: List<Video>, val page: Int, val pageCount: Int, val pageFull: Boolean = false)
    data class SpiderPlay(
        val parse: Int,
        val url: String,
        val header: Map<String, String>,
        val playUrl: String,
        // v1.0.85：对照 TVBoxOS normalizePlayerResult/getHeaders 补齐——
        // msg 是蜘蛛报错/提示，jx==1 走配置解析接口，click 是嗅探时
        // 要执行的点击脚本/选择器。以前全丢弃，报错变通用失败、jx 被忽略。
        // v1.0.86：再补 code/flag/jxFrom/format/key。code 非零时按
        // FongMi Result.getMsg 口径抑制 msg；flag 覆盖线路名供解析接口
        // 匹配，jxFrom 优先级更高；format 是蜘蛛声明的媒体类型。
        val msg: String = "",
        val jx: Int = 0,
        val click: String = "",
        val code: Int = 0,
        val flag: String = "",
        val jxFrom: String = "",
        val format: String = "",
        val key: String = "",
        // parse 是否由蜘蛛显式给出；缺省推断与显式 parse=1 在
        // format 声明媒体类型时口径不同（见 Store 决策层）。
        val parseExplicit: Boolean = false,
    )

    // siteKey 本身可含冒号：拼 id 前把 % 与 : 转义（%25/%3A），解析时
    // 还原——以前直接拼 "spider:$siteKey:$vodId"，siteKey 带冒号时
    // parseSpiderVideoId 在第一个冒号处切错站。无 %/: 的旧 id 不变。
    private fun escapeSiteKey(siteKey: String): String =
        siteKey.replace("%", "%25").replace(":", "%3A")

    private fun unescapeSiteKey(siteKey: String): String =
        siteKey.replace("%3A", ":", ignoreCase = true).replace("%25", "%")

    fun spiderVideoId(siteKey: String, vodId: String): String =
        "spider:${escapeSiteKey(siteKey)}:$vodId"

    /** "spider:<siteKey>:<vodId>" → (siteKey, vodId)，不是蜘蛛 id 返回 null。 */
    fun parseSpiderVideoId(id: String): Pair<String, String>? {
        if (!id.startsWith("spider:")) return null
        val rest = id.removePrefix("spider:")
        val sep = rest.indexOf(':')
        if (sep <= 0 || sep == rest.length - 1) return null
        return unescapeSiteKey(rest.substring(0, sep)) to rest.substring(sep + 1)
    }

    /** 条目有没有可用 id（vod_id，缺了退到 url 字段）；都没有的条目
     * 点进去也取不到详情，列表解析时直接丢弃，不再以空 id 占位。 */
    internal fun usableVodId(item: JSONObject): String =
        item.optString("vod_id", "").trim()
            .ifEmpty { item.optString("url", "").trim().substringBefore('|') }

    /** homeContent：{"class":[{"type_id":"1","type_name":"电影"}]}
     * v1.0.84：对照 TVBoxOS AbsSortJson.AbsJsonClass（type_id 备用键
     * "id"、type_name 备用键 "name"）——只认 type_id/type_name 时，返
     * 回 {"id":…,"name":…} 的蜘蛛一个分类都解析不出来，首页分类轨是空
     * 的（用户：TVBoxOS 能把分类解析完整，这里不行）。 */
    fun parseHome(json: String): List<SpiderCategory> {
        val root = JSONObject(json)
        val classes = root.optJSONArray("class") ?: return emptyList()
        val out = ArrayList<SpiderCategory>(classes.length())
        for (i in 0 until classes.length()) {
            val item = classes.optJSONObject(i) ?: continue
            val id = item.optString("type_id", "").trim()
                .ifEmpty { item.optString("id", "").trim() }
            val name = item.optString("type_name", "").trim()
                .ifEmpty { item.optString("name", "").trim() }
            if (id.isNotEmpty() && name.isNotEmpty()) out.add(SpiderCategory(id, name))
        }
        return out
    }

    /**
     * v1.0.84：homeContent 里的推荐列表（TVBoxOS getSort 的 HOME_REC
     * 默认开：homeContent 的 "list" 就是首页推荐；没有才走详情取推荐）。
     * 以前 App 从不读它，首页一律走 categoryContent（空 tid/首分类），
     * homeContent 带 list 但空 tid 浏览为空的站，首页就是空的。
     * 与 parseList 同款 toVideo 映射 + 去重；没有 list 返回空表。 */
    fun parseHomeList(json: String, siteKey: String, base: String = ""): List<Video> {
        return try {
            val root = JSONObject(json)
            val list = root.optJSONArray("list") ?: return emptyList()
            val videos = ArrayList<Video>(list.length())
            for (i in 0 until list.length()) {
                val item = list.optJSONObject(i) ?: continue
                if (usableVodId(item).isEmpty()) continue
                videos.add(toVideo(siteKey, item, base))
            }
            dedupeVideoList(videos)
        } catch (_: Exception) {
            emptyList()
        }
    }

    /**
     * v1.0.27：homeContent 里的 filters（drpy 筛选定义）：
     * {"filters": {tid: [{key, name, value: [{n, v}]}]}}，'*' 通配全部类。
     * 只有 drpy JS 蜘蛛的 homeContent 带 filters（JsEngine.homeContent
     * 在 filter=true 时放进去）；jar 蜘蛛的 homeContent 没有，返回空。
     * 形态不对返回空，不让筛选写错的站打不开。纯函数，可测。
     */
    fun parseHomeFilters(json: String): Map<String, List<DrpyFilterGroup>> {
        return try {
            val root = JSONObject(json)
            val f = root.opt("filters") ?: return emptyMap()
            parseDrpyFilters(f.toString())
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** v1.0.27：当前分类的筛选组（tid 优先，'*' 通配兜底；纯函数，可测）。 */
    fun filtersForType(filters: Map<String, List<DrpyFilterGroup>>, typeId: String): List<DrpyFilterGroup> {
        if (filters.isEmpty()) return emptyList()
        return filters[typeId] ?: filters["*"] ?: emptyList()
    }

    /** categoryContent / searchContent：{"list":[...],"page":1,"pagecount":10} */
    fun parseList(json: String, siteKey: String, base: String = ""): SpiderPage {
        val root = JSONObject(json)
        val list = root.optJSONArray("list") ?: JSONArray()
        val videos = ArrayList<Video>(list.length())
        for (i in 0 until list.length()) {
            val item = list.optJSONObject(i) ?: continue
            if (usableVodId(item).isEmpty()) continue
            videos.add(toVideo(siteKey, item, base))
        }
        return SpiderPage(
            // v1.0.80：列表去重（源站把同一条反复返回时，不再被同一条刷满）。
            videos = dedupeVideoList(videos),
            page = root.optInt("page", 1),
            pageCount = root.optInt("pagecount", 1),
            // v1.0.43 P2-22：本页满标志（JsEngine.listJson 带出，缺省 false）。
            pageFull = root.optBoolean("pagefull", false),
        )
    }

    /**
     * v1.0.80：蜘蛛列表去重（纯函数，可测）——与 MacCms.dedupeVodList 同口径：
     * 非空 id、片名+海报+年份两层去重，保序留首条；id 与标题都空的异常条目
     * 丢掉。蜘蛛 Video 没有播放地址字段，第三层（按播放地址）不适用。
     * 空 vod_id 且无 url 兜底的条目已在 parseList/parseHomeList 丢弃，
     * 这里再兜底丢掉 id 以 ":" 结尾（空 vod 段）的条目。
     */
    internal fun dedupeVideoList(items: List<Video>): List<Video> {
        val seenIds = HashSet<String>()
        val seenNamePic = HashSet<String>()
        val out = ArrayList<Video>(items.size)
        for (it in items) {
            val id = it.id.trim()
            val title = it.title.trim()
            if (id.isEmpty() && title.isEmpty()) continue
            if (id.startsWith("spider:") && id.endsWith(":")) continue
            if (id.isNotEmpty() && !seenIds.add(id)) continue
            if (title.isNotEmpty() && it.pic.trim().isNotEmpty()) {
                val key = title.lowercase() + "\u0001" + it.pic.trim().lowercase() +
                    "\u0001" + it.year.toString()
                if (!seenNamePic.add(key)) continue
            }
            out.add(it)
        }
        return out
    }

    /** detailContent：{"list":[{vod_id, vod_name, vod_pic, vod_remarks,
     * vod_play_from, vod_play_url, vod_year, vod_area, vod_actor,
     * vod_director, vod_content, type_name, vod_class, vod_score}]}。
     * 直接映射成 MacCms.VodItem，线路/集数解析复用 MacCms.lines()。 */
    fun parseDetail(
        json: String,
        siteKey: String,
        base: String = "",
        wantedId: String = "",
    ): MacCms.VodItem? {
        val root = JSONObject(json)
        val list = root.optJSONArray("list") ?: return null
        if (list.length() == 0) return null
        // detail 按 id 匹配：多条时挑 vod_id 与请求 id 一致的那条，
        // 不再无条件取第一条（蜘蛛返回多条/顺序不定会串片）；单条时
        // 蜘蛛可能回规范化后的不同 id，照旧取它；多条且无一匹配返回
        // null，不拿错片充数。
        val wanted = wantedId.trim().substringBefore('|')
        val item = if (wanted.isEmpty() || list.length() == 1) {
            list.optJSONObject(0)
        } else {
            var matched: JSONObject? = null
            for (i in 0 until list.length()) {
                val candidate = list.optJSONObject(i) ?: continue
                if (candidate.optString("vod_id", "").trim().substringBefore('|') == wanted) {
                    matched = candidate
                    break
                }
            }
            matched
        } ?: return null
        return MacCms.VodItem(
            id = item.optString("vod_id", ""),
            name = MacCms.decodeHtmlEntities(item.optString("vod_name", "")),
            // v1.0.83：结构化字段先解实体、再展平 JSON 数组串（与 MacCms
            // parseItem 同款；源站可能把演员以 ["A","B"] 形式返回）。
            typeName = MacCms.flattenJsonArrayText(MacCms.decodeHtmlEntities(item.optString("type_name", ""))),
            // v1052 part2 P2-18：相对海报按 base 补全——以前不传 base，相对地址直接丢成 ""。
            pic = normalizePicUrl(item.optString("vod_pic", ""), base),
            remarks = MacCms.decodeHtmlEntities(item.optString("vod_remarks", "")),
            playFrom = item.optString("vod_play_from", ""),
            playUrl = item.optString("vod_play_url", ""),
            year = item.optString("vod_year", ""),
            area = MacCms.flattenJsonArrayText(MacCms.decodeHtmlEntities(item.optString("vod_area", ""))),
            actor = MacCms.flattenJsonArrayText(MacCms.decodeHtmlEntities(item.optString("vod_actor", ""))),
            director = MacCms.flattenJsonArrayText(MacCms.decodeHtmlEntities(item.optString("vod_director", ""))),
            // v1.0.79：先剥标签再解实体（顺序不能反，否则 "&lt;b&gt;" 解成
            // "<b>" 后会被当成标签剥掉）；实体只在这里解一次，detailToVideo
            // 不再解。
            content = MacCms.decodeHtmlEntities(item.optString("vod_content", "").replace(Regex("<[^>]+>"), "").trim()),
            vodClass = MacCms.flattenJsonArrayText(MacCms.decodeHtmlEntities(item.optString("vod_class", ""))),
            score = item.optString("vod_score", ""),
        )
    }

    /**
     * playerContent：{"parse":0/1,"jx":0/1,"url":...,"header":{...},
     * "playUrl":...}。
     *
     * v1.0.86 回归修复：字段语义逐项对照 TVBoxOS
     * SourceViewModel.normalizePlayerResult + PlayFragment、FongMi
     * SiteApi/Result/ParseJob 与 catvod 公开约定（来源与许可见
     * NOTES.md §80；只借逻辑，不复制参考仓文件）：
     * - parse=0/jx=0 是直链，parse=1 是 Web 嗅探，jx=1 是走配置
     *   parses 解析接口；三者不能再被下游压成“只看 URL 后缀”。
     * - parse 缺省时 TVBoxOS PlayFragment 按 1 处理，但
     *   normalizePlayerResult 会把无 parse/jx 的视频格式地址改 0；
     *   显式 parse（含字符串/布尔）必须原样尊重。
     * - url 可为字符串、JSON 数组字符串或真正的 JSON 数组
     *   （[清晰度, 地址, ...]）；header/headers 可为对象或 JSON
     *   字符串。空 header 值保留下来，下游合并时表示清掉站级同名头。
     * - code 非零抑制 msg（FongMi Result.getMsg）；flag/jxFrom/click
     *   不再丢弃。
     */
    fun parsePlayer(json: String): SpiderPlay {
        val root = JSONObject(json)
        val header = LinkedHashMap<String, String>()
        fun putHeader(key: String, value: String) {
            val k = key.trim()
            if (k.isEmpty()) return
            header.keys.removeAll { it.equals(k, ignoreCase = true) }
            header[k] = value
        }
        fun absorbHeader(raw: Any?) {
            val obj = when (raw) {
                is JSONObject -> raw
                is String -> runCatching { JSONObject(raw.trim()) }.getOrNull()
                else -> null
            } ?: return
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = obj.opt(key)
                if (value == null || value == JSONObject.NULL) continue
                putHeader(key, value.toString())
            }
        }
        absorbHeader(root.opt("header"))
        absorbHeader(root.opt("headers"))

        fun intField(name: String): Int? = when (val raw = root.opt(name)) {
            is Number -> raw.toInt()
            is Boolean -> if (raw) 1 else 0
            is String -> raw.trim().let {
                when {
                    it.isEmpty() -> null
                    it.equals("true", true) -> 1
                    it.equals("false", true) -> 0
                    else -> it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt()
                }
            }
            else -> null
        }

        val rawUrl = root.opt("url")
        val urlText = when (rawUrl) {
            is JSONArray -> rawUrl.toString()
            null, JSONObject.NULL -> ""
            else -> rawUrl.toString().trim()
        }
        var url = PageParser.normalizePlayUrl(urlText, "")
        if (url.isEmpty()) url = urlText
        val playUrl = root.optString("playUrl", "").trim()
        val jx = intField("jx") ?: 0
        val explicitParse = intField("parse")
        // v1.0.88 恢复 v1.0.83：parse 缺省为 0。1.0.84 起缺省推断
        // 为 1 后，大量不写 parse 的蜘蛛线被改道单嗅探；缺省 0 时
        // 非视频地址仍进全部接口竞速，成功面与基线一致。
        val parse = explicitParse ?: 0
        val code = intField("code") ?: 0
        val msg = if (code != 0) "" else root.optString("msg", "").trim()
        return SpiderPlay(
            parse = parse,
            url = url,
            header = header,
            playUrl = playUrl,
            msg = msg,
            jx = jx,
            click = root.optString("click", "").trim(),
            code = code,
            flag = root.optString("flag", "").trim(),
            jxFrom = root.optString("jxFrom", "").trim(),
            format = root.optString("format", "").trim(),
            key = root.optString("key", "").trim(),
            parseExplicit = explicitParse != null,
        )
    }

    /** 详情 VodItem → Video（id 保持 "spider:<siteKey>:<vodId>"，集数按 lines() 算）。 */
    fun detailToVideo(siteKey: String, item: MacCms.VodItem): Video {
        val typeName = item.typeName
        return Video(
            id = spiderVideoId(siteKey, item.id),
            title = item.name,
            category = typeName,
            type = typeName,
            year = item.year.toIntOrNull() ?: 0,
            region = item.area,
            genre = item.vodClass.split(",", "，").firstOrNull { it.isNotBlank() }?.trim() ?: typeName,
            rating = item.score.toFloatOrNull() ?: 0f,
            status = item.remarks,
            badge = "",
            episodes = MacCms.bestEpisodes(item).size.coerceAtLeast(1),
            desc = item.content,
            hot = 0,
            c1 = 0,
            c2 = 0,
            pic = item.pic,
        )
    }

    fun toVideo(siteKey: String, item: JSONObject, base: String = ""): Video {
        val vodId = usableVodId(item)
        // 标题等文本字段与 parseDetail 同口径解 HTML 实体（以前列表
        // 不解、详情解，同一片名两处显示不一致）。
        val typeName = MacCms.decodeHtmlEntities(
            item.optString("vod_type", item.optString("type_name", "")),
        )
        val year = item.optString("vod_year", "").toIntOrNull() ?: 0
        return Video(
            id = spiderVideoId(siteKey, vodId),
            title = MacCms.decodeHtmlEntities(item.optString("vod_name", "")),
            category = typeName,
            type = typeName,
            year = year,
            region = MacCms.decodeHtmlEntities(item.optString("vod_area", "")),
            genre = typeName,
            rating = item.optString("vod_score", "").toFloatOrNull() ?: 0f,
            status = MacCms.decodeHtmlEntities(item.optString("vod_remarks", "")),
            badge = "",
            episodes = 0,
            desc = "",
            hot = 0,
            c1 = 0,
            c2 = 0,
            // v1052 part2 P2-18：相对海报按 base 补全（base 为空时保持现状返回 ""）。
            pic = normalizePicUrl(item.optString("vod_pic", ""), base),
        )
    }
}

// ===================== 直播播放列表解析（纯 JVM，可单元测试） =====================

/**
 * m3u / txt 播放列表解析（TVBox lives 里每条 lives 的 url 指向的远端列表）。
 * - m3u：#EXTINF:-1 tvg-name="..." group-title="..."，下一行是地址。
 * - txt："频道名,地址"，#genre# 开头的行是分组。
 * 清理（实测用户配置的 14 个列表后定的规则）：
 * - 分组名去尾巴：去掉 ",,DE=3" 这类后缀与尾部逗号；
 * - 地址去尾巴：去掉末尾 "$..." 后缀（如 "...index.m3u8$1M"）；
 * - 垃圾行过滤：名字像日期（2026-12-06 10:24:24）、含“列表更新时间 /
 *   温馨提示 / 请勿相信 / 广告”等提示语的行。
 */
object LivePlaylist {

    // v1.0.27：tvgId 是 M3U 的 tvg-id（EPG 优先按它匹配，见 Epg.channelIdFor）；
    // TXT 频道与直链频道没有 tvg-id，留空、按频道名回退。
    data class LiveChannel(
        val name: String,
        val url: String,
        val group: String,
        val tvgId: String = "",
        // v1.0.29 P1：#EXTVLCOPT 带来的请求头（UA/Referer/Cookie），验活与
        // 播放器都要带上（防盗链的源不带头会 403）。
        val headers: Map<String, String> = emptyMap(),
    )

    private val junkName = listOf("列表更新", "更新时间", "温馨提示", "请勿相信", "广告", "公告", "防走失")
    private val dateName = Regex("^\\d{4}-\\d{2}-\\d{2}.*")

    /**
     * v1.0.25：拉回来的文本是不是频道列表（而不是 HLS 流本身）？
     * .m3u8 地址有两种身份：频道列表（M3U 列表文件）与 HLS 流（媒体
     * 播放列表）。以前 isPlaylistUrl 只看后缀，.m3u8 频道地址一律当
     * 列表拉，HLS 文本进 parse() 出 0 个频道、静默丢弃——226 个可播
     * 的 .m3u8 频道在直播页根本不出现。
     * 判据（只看文本，不看后缀）：
     * - 有 txt 行“频道名,http…” → 频道列表；
     * - 有 #EXTINF 行带非空标题（逗号后有名），且下一非空行是 http(s)
     *   地址且不是 .ts 分片 → 频道列表。
     * HLS 媒体列表的 #EXTINF 是“#EXTINF:8.000,”（逗号后无标题），
     * 下一行是 .ts 分片路径——两条都不命中。纯函数，可单测。
     */
    fun isChannelList(text: String): Boolean {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        for (i in lines.indices) {
            val line = lines[i]
            if (line.startsWith("#EXTINF")) {
                val title = line.substringAfter(",", "").trim()
                if (title.isNotEmpty()) {
                    val next = lines.drop(i + 1).firstOrNull { !it.startsWith("#") } ?: continue
                    val u = next.lowercase()
                    if ((u.startsWith("http://") || u.startsWith("https://")) && !u.endsWith(".ts")) return true
                }
                continue
            }
            if (line.startsWith("#")) continue
            // txt 行：频道名,地址
            val comma = line.indexOf(',')
            if (comma > 0) {
                val url = line.substring(comma + 1).trim().lowercase()
                if (url.startsWith("http://") || url.startsWith("https://")) return true
            }
        }
        return false
    }

    fun parse(text: String, defaultGroup: String): List<LiveChannel> {
        val out = ArrayList<LiveChannel>()
        val lines = text.lines()
        var group = defaultGroup
        var pendingName = ""
        var pendingGroup = ""
        var pendingTvg = ""
        var pendingTvgId = ""
        // v1.0.29 P1：#EXTVLCOPT 累积的请求头（跟在 #EXTINF 后、地址行前）。
        val pendingHeaders = mutableMapOf<String, String>()
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#genre#")) {
                group = cleanGroup(line.removePrefix("#genre#"))
                continue
            }
            // txt 形式分组头是“分组名,#genre#”（#genre# 在逗号后），
            // 之前只认行首 #genre#，txt 列表的分组全掉成默认组。
            if (line.endsWith(",#genre#")) {
                group = cleanGroup(line.removeSuffix(",#genre#"))
                continue
            }
            if (line.startsWith("#EXTINF")) {
                // v1.0.43 P2-22：每次 #EXTINF 开始先清上一个频道的请求头——
                // 连续两个 #EXTINF（或无逗号的 TXT 行/垃圾行把 addChannel
                // 顶回去）时，旧的 #EXTVLCOPT 头否则会泄漏到下一个频道，
                // 下个频道的验活/播放会带上上个频道的 UA/Referer/Cookie。
                pendingHeaders.clear()
                pendingGroup = cleanGroup(attr(line, "group-title"))
                pendingTvg = attr(line, "tvg-name")
                // v1.0.27：tvg-id 也留下来（之前解析时就丢了，EPG 只能按名对）。
                pendingTvgId = attr(line, "tvg-id")
                // v1.0.29 P1：属性值里可能带逗号（如 tvg-name="a,b"），
                // 直接 substringAfter(",") 会切错，取引号外的第一个逗号。
                pendingName = substringAfterCommaOutsideQuotes(line).trim()
                if (pendingName.isEmpty()) pendingName = pendingTvg
                continue
            }
            // v1.0.29 P1：#EXTVLCOPT:http-user-agent/referrer/cookie → 请求头。
            if (line.startsWith("#EXTVLCOPT:")) {
                vlcOptToHeader(line.removePrefix("#EXTVLCOPT:"))?.let { (k, v) -> pendingHeaders[k] = v }
                continue
            }
            if (line.startsWith("#")) continue
            if (line.startsWith("http://") || line.startsWith("https://") || line.startsWith("rtmp://") || line.startsWith("rtsp://")) {
                // m3u 形式：地址行紧跟 #EXTINF
                val name = pendingName.ifEmpty { line.substringBeforeLast("/").substringAfterLast("/") }
                val g = pendingGroup.ifEmpty { group }
                addChannel(out, name, cleanUrl(line), g, pendingTvgId, pendingHeaders.toMap())
                pendingName = ""
                pendingGroup = ""
                pendingTvg = ""
                pendingTvgId = ""
                pendingHeaders.clear()
                continue
            }
            // txt 形式：频道名,地址1#地址2（多线路按 # 拆，一行多址）。
            val comma = line.indexOf(',')
            if (comma > 0) {
                val name = line.substring(0, comma).trim()
                val urlPart = line.substring(comma + 1).trim()
                for (rawUrl in urlPart.split('#')) {
                    val url = cleanUrl(rawUrl.trim())
                    if (url.isNotEmpty()) addChannel(out, name, url, group, headers = pendingHeaders.toMap())
                }
                // v1.0.47 P2-11：TXT 行同样清 pendingName/pendingGroup/
                // pendingTvg/pendingTvgId——混排文件（#EXTINF → TXT 行 →
                // 裸地址行）里，裸地址行以前会沿用上一个 #EXTINF 的名字与
                // tvg-id，频道名与 EPG 匹配全错（M3U 地址分支早就在清）。
                pendingName = ""
                pendingGroup = ""
                pendingTvg = ""
                pendingTvgId = ""
                // v1.0.43 P2-22：addChannel 拒绝（垃圾名/空地址）时也要清——
                // 这行本身不是频道，不能把它的头留给下一行。
                pendingHeaders.clear()
            } else {
                // v1.0.43 P2-22：既不是 # 行、不是地址、也不是“名,地址”
                // 的行是垃圾行，同样清掉待处理的请求头，不让它漏到下个频道。
                // v1.0.47 P2-11：垃圾行同样清名字/tvg-id（与 pendingHeaders 同款处理）。
                pendingName = ""
                pendingGroup = ""
                pendingTvg = ""
                pendingTvgId = ""
                pendingHeaders.clear()
            }
        }
        // v1.0.31：源文件本身会重复列出同一频道（同组、同名、同地址，
        // 如 CCTV17 在 iptv4.txt 里出现两次）——同组内（名字，地址）
        // 相同的只留第一条；同名不同地址（多线路）与同地址不同组照常保留。
        val seen = HashSet<Triple<String, String, String>>()
        return out.filter { seen.add(Triple(it.group, it.name, it.url)) }
    }

    private fun addChannel(out: MutableList<LiveChannel>, name: String, url: String, group: String, tvgId: String = "", headers: Map<String, String> = emptyMap()) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() || url.isEmpty()) return
        if (dateName.matches(cleanName)) return
        if (junkName.any { cleanName.contains(it) }) return
        if (!url.startsWith("http://") && !url.startsWith("https://") && !url.startsWith("rtmp://") && !url.startsWith("rtsp://")) return
        out.add(LiveChannel(cleanName, url, group.ifEmpty { "未分组" }, tvgId.trim(), headers))
    }

    /** 取 M3U #EXTINF 行里引号外的第一个逗号之后的内容（频道名）——属性值
     * 里可能带逗号（如 tvg-name="a,b"），直接 substringAfter(",") 会切错。
     * 纯函数，可单测。 */
    fun substringAfterCommaOutsideQuotes(line: String): String {
        var inQuotes = false
        for (i in line.indices) {
            val c = line[i]
            if (c == '"') inQuotes = !inQuotes
            if (c == ',' && !inQuotes) return line.substring(i + 1)
        }
        return ""
    }

    /** #EXTVLCOPT:http-user-agent=… / http-referrer=… / http-cookie=… → 请求头。
     * 只认这三个（其余如 network-caching 与播放无关，直接忽略）。纯函数，可单测。 */
    fun vlcOptToHeader(opt: String): Pair<String, String>? {
        val eq = opt.indexOf('=')
        if (eq <= 0) return null
        val key = opt.substring(0, eq).trim().lowercase()
        val value = opt.substring(eq + 1).trim()
        if (value.isEmpty()) return null
        return when (key) {
            "http-user-agent" -> "User-Agent" to value
            "http-referrer" -> "Referer" to value
            "http-cookie" -> "Cookie" to value
            else -> null
        }
    }

    /** 分组名清理：去掉 ",,DE=3" 这类尾巴与尾部逗号。 */
    fun cleanGroup(raw: String): String {
        var g = raw.trim()
        val de = g.indexOf(",,")
        if (de >= 0) g = g.substring(0, de)
        return g.trim().trimEnd(',').trim()
    }

    /** 地址清理：去掉末尾 "$..." 后缀（如 "...index.m3u8$1M"）。 */
    fun cleanUrl(raw: String): String {
        val url = raw.trim()
        val dollar = url.indexOf('$')
        return if (dollar > 0) url.substring(0, dollar) else url
    }

    /**
     * v1.0.27 闪退修：直播列表项的 LazyColumn key——同 URL 常以不同
     * 名字出现两次（如 CCTV-1 / 央视 1 同流），只用 url 做 key 会在
     * 组成时因重复 key 抛 IllegalArgumentException 直接闪退；下标
     * 后缀保证唯一（列表只追加/过滤，不重排，下标 key 足够）。
     */
    fun liveItemKey(ch: LiveChannel, index: Int): String = "${ch.url}#$index"

    private fun attr(line: String, key: String): String {
        val m = Regex("$key=\"([^\"]*)\"").find(line)
        return m?.groupValues?.getOrNull(1) ?: ""
    }

    /** 播放格式（去掉 query 后按后缀判）：m3u8 / flv / mp4 / 其他。
     * FLV 系统播放器播不了（MediaPlayer 不支持），直播页会明说，不假装能播。 */
    fun formatOf(url: String): String {
        val base = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            base.endsWith(".m3u8") -> "m3u8"
            base.endsWith(".flv") -> "flv"
            base.endsWith(".mp4") -> "mp4"
            else -> "其他"
        }
    }
}

// ===================== jar 规格 / 魔数（纯 JVM，可单元测试） =====================

object SpiderJarSpec {

    data class Spec(val url: String, val md5: String?)

    /** spider 字段格式（TVboxOSC JarLoader.parseJar）："url;md5;<md5>"，或裸 url。 */
    fun split(spec: String): Spec? {
        val text = spec.trim()
        if (text.isEmpty()) return null
        val parts = text.split(";md5;")
        return if (parts.size >= 2) {
            Spec(parts[0].trim(), parts[1].trim().takeIf { it.isNotEmpty() })
        } else {
            Spec(text, null)
        }
    }

    /** 相对地址按配置地址补全（TVboxOSC 的做法：jar 相对配置路径）。 */
    fun resolveUrl(url: String, baseUrl: String?): String {
        val u = url.trim()
        if (u.startsWith("http://") || u.startsWith("https://")) return u
        if (baseUrl.isNullOrEmpty()) return u
        return try {
            URL(URL(baseUrl), u).toString()
        } catch (_: Exception) {
            u
        }
    }

    /** CSJ1 加密壳（饭太硬 Guard 的单文件形态）：前 4 字节是 "CSJ1"，之后全是密文。 */
    fun isCsj1(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 'C'.code.toByte() && bytes[1] == 'S'.code.toByte() &&
            bytes[2] == 'J'.code.toByte() && bytes[3] == '1'.code.toByte()

    /** 正常 dex jar：ZIP 魔数 PK\x03\x04。 */
    fun isZip(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte() &&
            bytes[2] == 0x03.toByte() && bytes[3] == 0x04.toByte()

    /** csp_Xxx → com.github.catvod.spider.Xxx（TVboxOSC JarLoader.getSpider）。 */
    fun classNameFor(api: String): String = "com.github.catvod.spider." + api.removePrefix("csp_")

    /**
     * v1.0.66：类名大小写变体（实测所有公开 jar 里只有大写 XBPQ，小写 xBPQ
     * 一个都没有，而配置里写的是 csp_xBPQ）。精确名在前，首字母大写/
     * 小写变体在后，去重；调用方按顺序逐个 Class.forName，命中即用。
     */
    fun classNameVariants(api: String): List<String> {
        val simple = api.removePrefix("csp_")
        return listOf(
            simple,
            simple.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() },
            simple.replaceFirstChar { if (it.isUpperCase()) it.lowercase() else it.toString() },
        ).distinct().map { "com.github.catvod.spider.$it" }
    }
}

/**
 * v1.0.13 第 1 点做法 B：Guard 解密包挂钩（用户自备包）。
 *
 * 查到的事实（同类项目对照调研，见汇报第 1 点对照表）：没有任何公开项目
 * 随代码自带 Guard 解密机制——TVBoxOS / TVboxOSC / takagen99/Box /
 * FongMi/TV 的 JarLoader 只有 DexClassLoader + md5，没有 .enc / CSJ1 /
 * Guard / native 分支；CatVodTVJarLoader 仓库本身已 404；生态里对
 * Guard 蜘蛛的公开做法是离线解密（qist/tvbox 的 CI python 脚本）或
 * JS 重写蜘蛛（tvbox-silicon / jadehh/TVSpider）。所以本 App 不编造
 * Guard 接口、不打包任何泄露的 SDK，只留一个“用户自备解密包”的挂钩：
 *
 * 包长什么样（本 App 自己定的接口，不是 Guard 官方接口）：
 * - 目录：App 私有目录 filesDir/guard/（用户用 root 或文件管理器放进去）
 * - decryptor.json：{"class": "com.example.guard.MyDecryptor"}
 *   ——实现下面 GuardDecryptor 接口的类全名；
 * - decryptor.jar：含该类的 dex jar（与蜘蛛 jar 同款：ZIP 里的 classes.dex）；
 * - lib/（可选）：该类要用的 native .so，按 abi 分目录放
 *   （如 lib/arm64-v8a/libxxx.so），加载前 System.load。
 * App 怎么认：prepareJar 遇到 CSJ1 时，先看 filesDir/guard/
 * decryptor.json + decryptor.jar 是否存在；存在就按上面接口加载、
 * 调 decrypt() 解出明文 jar 再走正常校验加载；不存在、类不对、
 * 解密失败，都明说，不假装能解。
 * 没有包在手时不要假装能解密：默认路径仍是 EncryptedCsj1。
 * 待用户提供包后按包内文档接——包里的类名、so 布局以包内文档为准，
 * 这里只定“包放在哪、App 怎么认、解密器实现什么接口”。
 */
interface GuardDecryptor {
    /** 入参是加密壳文件，返回解密后的明文 jar 文件（须在 workDir 内，
     * App 用完即删）；抛异常即解密失败。 */
    fun decrypt(encrypted: File, workDir: File): File
}

object GuardDecryptHook {

    data class Package(val dir: File, val className: String, val jar: File)

    /** 解密工作目录按加密文件指纹隔离（路径+长度+mtime 的 sha256）：
     * 多个 CSJ1 并发解密不再共用一个 guard-decrypt 目录互相删残留。 */
    fun workDirFor(context: Context, encrypted: File): File {
        val fingerprint = com.github.catvod.utils.Crypto.sha256(
            encrypted.absolutePath + "|" + encrypted.length() + "|" + encrypted.lastModified(),
        )
        return File(File(context.cacheDir, "guard-decrypt"), fingerprint)
    }

    /** 有没有用户放的解密包（只认 filesDir/guard/decryptor.json + decryptor.jar）。 */
    fun findPackage(context: Context): Package? {
        val dir = File(context.filesDir, "guard")
        val cfgFile = File(dir, "decryptor.json")
        val jar = File(dir, "decryptor.jar")
        if (!cfgFile.exists() || !jar.exists() || jar.length() == 0L) return null
        return try {
            val cfg = JSONObject(cfgFile.readText())
            val cls = cfg.optString("class", "").trim()
            if (cls.isEmpty()) null else Package(dir, cls, jar)
        } catch (_: Exception) {
            null
        }
    }

    /** 用包里的解密器解出明文 jar（返回明文文件；失败抛异常，调用方转状态）。 */
    fun decrypt(context: Context, encrypted: File, pkg: Package): File {
        // 先加载包自带的 .so（按当前 abi 挑目录，没有就跳过）。
        // v1.0.43 P1-42：System.load 失败抛的是 UnsatisfiedLinkError
        // （Error 族），只接 Exception 会穿出——改接 Throwable，并把
        // 没加载上的 .so 名字记下来，解密失败时写进失败原因（缺哪个库
        // 一眼可见；MacCms.describeRootCause 同款写法，见 SpiderJarLoader）。
        val abi = android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: ""
        val failedSos = ArrayList<String>()
        listOf(File(File(pkg.dir, "lib"), abi), File(pkg.dir, "lib")).forEach { d ->
            d.listFiles()?.filter { it.name.endsWith(".so") }?.forEach { so ->
                try {
                    System.load(so.absolutePath)
                } catch (_: Throwable) {
                    failedSos.add(so.name)
                }
            }
        }
        val workDir = workDirFor(context, encrypted).apply { mkdirs() }
        // v1.0.14 P0：解密包自己的 jar 同样会撞上“Writable dex file”
        // 拒载——加载前先置只读；优化目录同样用 codeCacheDir。
        SpiderJarLoader.ensureLoadable(pkg.jar)
        val dexDir = SpiderJarLoader.dexCacheDir(context)
        val loader = DexClassLoader(
            pkg.jar.absolutePath,
            dexDir.absolutePath,
            null,
            GuardDecryptor::class.java.classLoader,
        )
        val clazz = Class.forName(pkg.className, true, loader)
        val decryptor = clazz.getDeclaredConstructor().newInstance() as GuardDecryptor
        // v1.0.43 P1-42：解密器里抛出的 Error（如解密用的 .so 缺失时的
        // UnsatisfiedLinkError）也接住，转成带原因的异常——否则会以原始
        // Error 崩掉调用方，而不是 GuardDecryptFailed。
        val out = try {
            decryptor.decrypt(encrypted, workDir)
        } catch (t: Throwable) {
            val soNote = if (failedSos.isNotEmpty()) {
                "加载失败的 native 库：${failedSos.joinToString("、")}；"
            } else {
                ""
            }
            throw IllegalStateException("Guard 解密失败：$soNote${SpiderJarLoader.describeRootCause(t)}")
        }
        require(out.exists() && out.length() > 0) { "解密器没有返回有效的明文 jar" }
        // v1.0.47 P2-15：校验解密器返回的文件确实在 workDir 内——接口注释
        // 要求“须在 workDir 内”，以前只判存在与非空；解密器返回工作目录
        // 外的文件时，调用方会对它 markReadOnly + renameTo，即把该文件
        // 从原位置移走。
        val workCanonical = workDir.canonicalPath
        val outCanonical = out.canonicalPath
        require(outCanonical == workCanonical || outCanonical.startsWith(workCanonical + File.separator)) {
            "解密器返回的文件不在工作目录内：$outCanonical"
        }
        return out
    }
}

// ===================== jar 下载 + DexClassLoader 加载（Android） =====================

class SpiderLoadException(val status: SpiderJarLoader.JarStatus) : Exception(SpiderJarLoader.statusText(status))

object SpiderJarLoader {

    sealed class JarStatus {
        /** jar 文件已下载（已下载、md5/魔数校验通过、已置只读）——但还
         * 没有真正走 DexClassLoader 加载。v1.0.16 起文案写明“未验证加载”，
         * 不再说“已就绪”（旧文案读起来像可用，实际是从没验证过加载）。
         * 真正加载成功的状态是 Loaded，只有 loadSpider 成功后才记。 */
        data class Ok(val file: File, val md5: String?) : JarStatus()
        /** DexClassLoader 已真正加载并实例化过蜘蛛类（loadSpider 成功
         * 后才记，见 Store.spiderFor）。只有这个状态才能显示“已加载”。 */
        object Loaded : JarStatus()
        object NotConfigured : JarStatus()
        data class DownloadFailed(val reason: String) : JarStatus()
        data class ChecksumMismatch(val expected: String, val actual: String) : JarStatus()
        object EncryptedCsj1 : JarStatus()
        data class InvalidJar(val reason: String) : JarStatus()
        data class ClassNotFound(val api: String, val reason: String) : JarStatus()
        data class InitFailed(val reason: String) : JarStatus()
        /** v1.0.13：JS / Python 蜘蛛——api 是 .js/.py 或 py_，本 App
         * 没有 JS/Python 运行时，不是 jar 能解决的问题。 */
        data class UnsupportedEngine(val reason: String) : JarStatus()
        /** v1.0.13：用户提供了 Guard 解密包，但解密失败（包不对/入口不对）。 */
        data class GuardDecryptFailed(val reason: String) : JarStatus()
        /** v1.0.15 阶段 5：jar 引用了 App 里没有的类/方法（链接时才暴露，
         * 原因里写明缺哪个类、哪个方法）。 */
        data class MissingDependency(val reason: String) : JarStatus()
    }

    fun statusText(status: JarStatus): String = when (status) {
        // v1.0.16 P1：“jar 已就绪（待加载验证）”读起来像可用，实际是从没
        // 验证过加载——改成明确的“未验证加载”，并点名点“测试”验证。
        is JarStatus.Ok -> "jar 已下载，未验证加载（点“测试”验证加载）"
        JarStatus.Loaded -> "已加载可用"
        JarStatus.NotConfigured -> "配置里没有 spider 字段"
        is JarStatus.DownloadFailed -> "jar 下载失败：${status.reason}"
        is JarStatus.ChecksumMismatch -> "jar 校验失败：md5 应为 ${status.expected}，实际 ${status.actual}"
        JarStatus.EncryptedCsj1 -> "jar 是加密壳（CSJ1，饭太硬 Guard），本 App 无法解密——需要未加密的 jar，或提供 Guard 解密包（见 Spider.kt 的 GuardDecryptHook 说明）"
        is JarStatus.InvalidJar -> "jar 无效：${status.reason}"
        is JarStatus.ClassNotFound -> "蜘蛛类 ${status.api} 不在 jar 里：${status.reason}"
        is JarStatus.InitFailed -> "蜘蛛初始化失败：${status.reason}"
        is JarStatus.UnsupportedEngine -> status.reason
        is JarStatus.GuardDecryptFailed -> "Guard 解密包解密失败：${status.reason}"
        is JarStatus.MissingDependency -> "蜘蛛 jar 缺依赖：${status.reason}"
    }

    /**
     * v1.0.15 阶段 5：把链接错误翻译成可读文本（写明缺哪个类、哪个方法）。
     * v1.0.58：修解析 bug——安卓真机上 NoClassDefFoundError 的 message 是
     * "Failed resolution of: L<斜杠类名>;"，以前 substringBefore(' ') 取第一
     * 个词，报出 "Failed" 这种根本不存在的假类名（同型旧例："Could not
     * initialize …" 被报成 "jar 需要类 Could"，见 NOTES.md）。现在先按安卓
     * 格式抽真类名；抽不出来时报完整原文，绝不截词冒充类名。
     */
    fun describeLinkageError(e: Throwable): String {
        val raw = (e.message ?: "").trim()
        return when (e) {
            is NoClassDefFoundError -> {
                val cls = extractMissingClassName(raw)
                when {
                    cls != null -> "jar 需要类 $cls，但 App 里没有这个类（该类不在本 App 的 catvod 接口里，见 NOTES.md 阶段 5）"
                    raw.isEmpty() -> "jar 需要的类缺失（${e.javaClass.simpleName}）"
                    else -> "jar 加载失败（${e.javaClass.simpleName}）：$raw"
                }
            }
            is NoSuchMethodError -> {
                val m = extractMissingMethod(raw)
                if (m != null) {
                    "jar 调用了 ${m.first}.${m.second}()，但 App 里没有这个方法（该方法不在本 App 的 catvod 接口里，见 NOTES.md 阶段 5）"
                } else {
                    "jar 调用了 App 里没有的方法：${raw.ifEmpty { e.javaClass.simpleName }}"
                }
            }
            is VerifyError -> "jar 类校验失败，该 jar 与当前系统不兼容，可换源或等 jar 更新"
            is LinkageError -> "jar 链接失败（${e.javaClass.simpleName}）：${raw.ifEmpty { "未知原因" }}"
            else -> "${e.javaClass.simpleName}：${raw.ifEmpty { "未知错误" }}"
        }
    }

    /**
     * v1.0.58：从 NoClassDefFoundError 的 message 里抽真类名，抽不到返回 null
     * （调用方报完整原文，不截词冒充）。支持的格式：
     * - 安卓："Failed resolution of: Lcom/foo/Bar;" → com.foo.Bar
     * - 初始化失败："Could not initialize class com.foo.Bar" → com.foo.Bar
     * - JVM 裸类名："com/foo/Bar" 或 "com.foo.Bar" → com.foo.Bar
     */
    internal fun extractMissingClassName(raw: String): String? {
        val msg = raw.trim()
        if (msg.isEmpty()) return null
        Regex("""Failed resolution of:\s*L([^;]+);""").find(msg)?.let {
            return it.groupValues[1].replace('/', '.').trim().ifEmpty { null }
        }
        Regex("""Could not initialize class\s+([^\s;]+)""").find(msg)?.let {
            return it.groupValues[1].replace('/', '.').trim().ifEmpty { null }
        }
        // 裸类名：只能是类名字符 + / 或 . 分隔，不能含空格或其它标点。
        if (msg.matches(Regex("""[A-Za-z_$][\w$]*(?:[/.][A-Za-z_$][\w$]*)+"""))) {
            return msg.replace('/', '.')
        }
        return null
    }

    /**
     * v1.0.58：从 NoSuchMethodError 的 message 里抽（类，方法），抽不到返回 null。
     * 支持安卓格式 "No virtual method foo(...) in class Lcom/foo/Bar; …" 与
     * JVM 格式 "com.foo.Bar.foo(...)…"；顺带修旧正则把类名尾巴的 ';' 一起
     * 带进来的小毛病。
     */
    internal fun extractMissingMethod(raw: String): Pair<String, String>? {
        val msg = raw.trim()
        if (msg.isEmpty()) return null
        Regex("""No (?:virtual|static|direct) method (\w+|<init>)\([^)]*\)[^(]*?in class L([^;]+);""").find(msg)?.let {
            val cls = it.groupValues[2].replace('/', '.').trim()
            if (cls.isNotEmpty()) return cls to it.groupValues[1]
        }
        Regex("""([\w.$/]+)\.(\w+)\(""").find(msg)?.let {
            val cls = it.groupValues[1].replace('/', '.').trimEnd(';').trim()
            if (cls.isNotEmpty()) return cls to it.groupValues[2]
        }
        return null
    }

    /**
     * v1.0.16 P1：沿 cause 链拆到根因。构造方法里抛的异常会被反射包进
     * InvocationTargetException（message 是 null），只取 e.message 就只
     * 剩一个壳，看不到构造方法里到底抛了什么（用户截图的
     * “InvocationTargetException”就是这么来的）。
     */
    fun unwrapRootCause(e: Throwable): Throwable {
        var cur = e
        val seen = HashSet<Throwable>()
        while (true) {
            val cause = cur.cause ?: break
            if (cause === cur || !seen.add(cause)) break
            cur = cause
        }
        return cur
    }

    /**
     * v1.0.16 P1：构造/初始化失败按根因报，不报壳：
     * - UnsatisfiedLinkError：点名缺哪个 .so（message 里一般带库名），并写清
     *   很可能是 Guard 加密 jar 的壳在构造时加载解密用的 .so。
     * - LinkageError：走 describeLinkageError（缺哪个类/方法）。
     * - 其他：报“构造方法抛了 <类名>：<message>”（根因的类名与 message）。
     * 注意 UnsatisfiedLinkError 也是 LinkageError 的子类，必须先判它。
     */
    fun describeRootCause(e: Throwable): String {
        val root = unwrapRootCause(e)
        return when (root) {
            is UnsatisfiedLinkError -> {
                val so = Regex("""[\w.\-]+\.so(?:\.\d+)*""").find(root.message ?: "")?.value
                if (so != null) {
                    "缺 native 库 $so（很可能是 Guard 加密 jar 的壳在构造时加载解密用的 .so；" +
                        "该 jar 须换未加密版，或用用户自备的 Guard 解密包解密）"
                } else {
                    "加载 native 库失败：${root.message ?: root.javaClass.simpleName}"
                }
            }
            is LinkageError -> describeLinkageError(root)
            else -> "${root.javaClass.simpleName}：${root.message ?: "未知错误"}"
        }
    }

    /** v1.0.59：诊断链里的栈帧封顶行数（cause 链全留，只截栈帧）。 */
    private const val MAX_DIAG_FRAMES = 20

    /**
     * v1.0.59：诊断版——蜘蛛加载失败时输出完整诊断链（步骤 + 异常 + 完整 cause
     * 链 + 栈顶帧），只加诊断，不改加载逻辑、不改 WasmRuntime 桩、不改报错
     * 解析、不改任何蜘蛛行为。
     *
     * 背景：v1.0.58 之后用户真机上 Demo 仍不通，报错点名 Demo 本身（“jar 需要类
     * com.github.catvod.spider.Demo”），但 Demo 明明在 jar 里（GitHub 上的 jar
     * 当场重下，md5 与核查用的同一文件一致）；真正原因藏在加载链下面，静态查
     * 不出来；logcat 也抓不到（本 App 的蜘蛛路径里没有 Log.e，报错只显示在界面
     * 上）。所以每个 catch 点都把完整链记下来：界面上显示一份（用户截图发回
     * 来就能看到全链），logcat 里用 SpiderDiag 标签再写一份。
     *
     * 用法：catch 点调 diag(step, firstLine, e)——firstLine 是现有的可读首行
     * （describeLinkageError / describeRootCause 的输出），原样不动；诊断链
     * 追加在后面（另起一行 “--- 诊断 ---” 再贴链）。cause 链的遍历与
     * unwrapRootCause 同款防环逻辑，只是把每一级都列出来、不只取根因；
     * 栈帧只留 com.ayu.video / com.github.catvod / dalvik.system /
     * java.lang 相关的前 20 帧，cause 链全留不截。
     */
    internal fun diagSuffix(step: String, e: Throwable): String {
        val sb = StringBuilder()
        sb.append("\n--- 诊断 ---")
        sb.append("\n步骤：").append(step)
        sb.append("\n异常：").append(e.javaClass.name).append("：").append(e.message ?: "（无 message）")
        var cur: Throwable? = e.cause
        var i = 1
        val seen = HashSet<Throwable>()
        seen.add(e)
        while (cur != null && seen.add(cur)) {
            sb.append("\n原因[$i]：").append(cur.javaClass.name).append("：").append(cur.message ?: "（无 message）")
            cur = cur.cause
            i++
        }
        val frames = e.stackTrace.filter { st ->
            val cn = st.className
            cn.startsWith("com.ayu.video") || cn.startsWith("com.github.catvod") ||
                cn.startsWith("dalvik.system") || cn.startsWith("java.lang")
        }.take(MAX_DIAG_FRAMES)
        if (frames.isNotEmpty()) {
            sb.append("\n栈顶：")
            for (st in frames) {
                sb.append("\n  at ").append(st.className).append('.').append(st.methodName)
                    .append('(').append(st.fileName ?: "?").append(':')
                    .append(if (st.lineNumber >= 0) st.lineNumber.toString() else "?").append(')')
            }
        }
        // v1.0.89：诊断文案进 logcat 且回拼界面，内嵌地址先脱敏。
        return CrashLog.sanitizeUrlsInText(sb.toString())
    }

    internal fun logDiag(step: String, e: Throwable) {
        try {
            Log.e("SpiderDiag", diagSuffix(step, e))
        } catch (_: Exception) {
            // JVM 单测里 android.util.Log 是存根、调用即抛；诊断日志是尽力而为，
            // 抛了就吞掉，不让它影响加载流程与单测。真机上正常写 logcat。
        }
    }

    /** 首行可读文案不变，诊断链追加在后，并同步写一份到 logcat（SpiderDiag 标签）。 */
    internal fun diag(step: String, firstLine: String, e: Throwable): String {
        logDiag(step, e)
        // v1.0.111：VerifyError 的 message 是整段校验详情，贴出来满屏红字；
        // 界面只给一句真因，详情留在 logcat。
        if (unwrapRootCause(e) is VerifyError) return firstLine
        return firstLine + diagSuffix(step, e)
    }

    /** 蜘蛛方法调用时的链接错误守卫：jar 在方法体里引用了 App 没有的
     * 类/方法时，JVM 在第一次执行到那行才抛 NoClassDefFoundError /
     * NoSuchMethodError（加载时不一定抛），这里把它翻译成可读的
     * MissingDependency，而不是让它以原始 Error 崩掉调用方的协程。
     * 其他异常原样放过。v1.0.59：加 step 参数（默认 spiderCall），让诊断链
     * 写明是哪个蜘蛛方法在调。 */
    fun <T> guardSpiderCall(step: String = "spiderCall", block: () -> T): T {
        return try {
            block()
        } catch (e: LinkageError) {
            throw SpiderLoadException(JarStatus.MissingDependency(diag(step, describeLinkageError(e), e)))
        }
    }

    /** 阻塞型蜘蛛调用的硬超时线程池（守护线程）：只跑蜘蛛的阻塞调用，
     * 不跑别的——卡住的线程只泄漏在池里，不阻塞调用方。 */
    // 有界池：卡死的蜘蛛调用最多占满 max 线程 + 队列，超出直接拒绝
    // （RejectedExecutionException），不再无上限建守护线程。
    private val blockingCallPool = java.util.concurrent.ThreadPoolExecutor(
        4, 16, 60L, TimeUnit.SECONDS,
        java.util.concurrent.ArrayBlockingQueue(64),
        { r -> Thread(r).apply { isDaemon = true; name = "spider-blocking-call" } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
    ).apply { allowCoreThreadTimeOut(true) }

    /**
     * v1.0.82：阻塞型蜘蛛调用的硬超时（Future.get 同款，见 JsEngine.runJs
     * 的 runOnThread；TVBoxOS getPlay 的 future.get 同款语义）。
     * withTimeoutOrNull 直接包阻塞调用只是纸超时——协程取消掐不断正在
     * 跑的 playerContent/detailContent（阻塞线程不响应取消），超时后
     * withTimeoutOrNull 要等调用返回才结算；卡住的蜘蛛（py 无超时请求、
     * jar 非 OkHttp 阻塞）会让调用方无限等下去。Future.get 是真超时：
     * 到时即抛 TimeoutException，调用方立刻按超时处理；孤儿任务尽力
     * cancel、结果丢弃（守护线程，不阻塞调用方）。其它异常原样抛
     * （ExecutionException 拆包取 cause，与 runOnThread 同款）。
     * 调用方把 TimeoutException 翻译成自己的超时文案（如“取播放地址
     * 超时（N 秒）”），不要直接把 TimeoutException 透给用户。
     */
    fun <T> callWithHardTimeout(timeoutMs: Long, block: () -> T): T {
        val future = blockingCallPool.submit(Callable(block))
        return try {
            future.get(timeoutMs.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw e
        } catch (e: InterruptedException) {
            // 调用方被中断：取消任务、恢复中断标志、原样上抛。
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw e
        } catch (e: ExecutionException) {
            throw (e.cause ?: e)
        }
    }

    /**
     * 挂起型调用的硬超时：块跑在独立 Job 的 IO 子任务里，
     * 调用方用 withTimeoutOrNull 等它——到时取消子任务、抛
     * TimeoutException，调用方按超时换下一条线；调用方被取消
     * （手动选线/选集、页面退出）时同样立刻取消子任务并上传
     * CancellationException。
     *
     * v1.0.87 前调用方线程阻塞在 CompletableFuture.get 上：
     * 协程取消掐不断 future.get，也掐不到独立 Job 的子任务，
     * 孤儿继续跑满整条解析链、占着 WebView 嗅探单许可，手动
     * 操作打不断、正式解析排队等，播放钮一直灰。改成挂起等待
     * 后，超时与手动取消都能真正停掉子任务（阻塞式蜘蛛调用
     * 本身仍可能留孤儿线程，但结果丢弃、不再挡解析链）。
     */
    /** withHardTimeout 的结果区分：完成 / 超时 / 取消，不靠 null 猜。 */
    sealed class HardTimeoutResult<out T> {
        data class Completed<T>(val value: T) : HardTimeoutResult<T>()
        object TimedOut : HardTimeoutResult<Nothing>()
        object Cancelled : HardTimeoutResult<Nothing>()
    }

    /**
     * 同 withHardTimeout，但以 sealed 结果区分完成/超时/取消：
     * - block 正常返回（含返回 null）→ Completed；
     * - 到时未完成 → 取消子任务并回 TimedOut；
     * - block 自己抛 CancellationException 且调用方协程仍活跃 →
     *   Cancelled；调用方协程被取消时按结构化并发原样上抛
     *   CancellationException（不吞取消）。
     */
    suspend fun <T> withHardTimeoutResult(timeoutMs: Long, block: suspend () -> T): HardTimeoutResult<T> {
        val scope = CoroutineScope(Dispatchers.IO + Job())
        val job = scope.async { block() }
        return try {
            val result = withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { job.await() }
            if (result == null && !job.isCompleted) {
                job.cancel()
                currentCoroutineContext().ensureActive()
                HardTimeoutResult.TimedOut
            } else {
                @Suppress("UNCHECKED_CAST")
                HardTimeoutResult.Completed(result as T)
            }
        } catch (e: CancellationException) {
            job.cancel()
            // 调用方已被取消：ensureActive 抛 CancellationException 上抛；
            // 调用方仍活跃说明是 block 内部的取消，回 Cancelled。
            currentCoroutineContext().ensureActive()
            HardTimeoutResult.Cancelled
        }
    }

    suspend fun <T> withHardTimeout(timeoutMs: Long, block: suspend () -> T): T =
        when (val result = withHardTimeoutResult(timeoutMs, block)) {
            is HardTimeoutResult.Completed -> result.value
            HardTimeoutResult.TimedOut -> throw TimeoutException()
            HardTimeoutResult.Cancelled -> throw CancellationException("spider call cancelled")
        }

    /** 实例缓存结构化键：站 + api + jar 路径 + ext 指纹。ext 变了
     * （同站改配置）不再命中旧 ext 初始化的实例；字段分开存，不再靠
     * "|" 拼接解析（siteKey/api 含 "|" 时旧键会串站）。 */
    data class InstanceKey(
        val siteKey: String,
        val api: String,
        val jarPath: String,
        val extFingerprint: String,
    )

    internal fun extFingerprint(ext: String): String =
        com.github.catvod.utils.Crypto.sha256(ext)

    private val instances = ConcurrentHashMap<InstanceKey, Spider>()
    // release 与创建的竞态守卫：instanceLock 串行化缓存增删，
    // generations 记每站释放代次——创建期间被 release 的新实例
    // 不进缓存、直接 close 后重试，不复活已释放的站。
    private val instanceLock = Any()
    private val generations = ConcurrentHashMap<String, Long>()
    // 引用计数（acquire/releaseUse 配对）：release 时仍被借用的
    // 实例延迟到引用归零才 close。现有调用方未迁移到 acquire 时
    // 引用恒为 0、release 立即 close，行为与旧版一致。
    private val useRefs = ConcurrentHashMap<Spider, Int>()
    private val pendingClose = ConcurrentHashMap.newKeySet<Spider>()

    private fun generationOf(siteKey: String): Long = generations[siteKey] ?: 0L

    /** 借用已加载实例（引用 +1）；用完必须 releaseUse。用在
     * release 可能并发发生的长调用上，避免实例被中途 close。 */
    fun acquire(siteKey: String): Spider? = synchronized(instanceLock) {
        val spider = instanceForSiteLocked(siteKey) ?: return null
        useRefs[spider] = (useRefs[spider] ?: 0) + 1
        spider
    }

    /** 归还 acquire 借用的实例；引用归零且已被 release 时真正 close。 */
    fun releaseUse(spider: Spider) {
        var toClose: Spider? = null
        synchronized(instanceLock) {
            val refs = (useRefs[spider] ?: 0) - 1
            if (refs <= 0) {
                useRefs.remove(spider)
                if (pendingClose.remove(spider)) toClose = spider
            } else {
                useRefs[spider] = refs
            }
        }
        toClose?.let { closeQuietly(it) }
    }

    private fun closeQuietly(spider: Spider) {
        try {
            spider.close()
        } catch (_: Throwable) {
        }
    }

    /** 蜘蛛基类要 Application Context（Local 用 SharedPreferences），init 前保证已调。
     * Init 与 Runtime 同时设：jar 蜘蛛可能读任一入口，只设一个时
     * 另一个 context() 曾裸 NPE（见 Init/Runtime 的空守卫）。 */
    fun ensureRuntime(context: Context) {
        val app = context.applicationContext
        Runtime.set(app)
        com.github.catvod.Init.set(app)
    }

    /**
     * v1.0.14 P0：把 jar 置为只读。Android 公开行为——ART 拒绝加载
     * 可写位置的 dex 文件（"Writable dex file ... is not allowed"），
     * 下载下来的 jar 默认是可写的（-rw-------），不置只读就必被拒载，
     * box 类开源软件都是下载完先 chmod 444 再加载。返回 true 表示
     * 文件现在不可写；置不成功返回 false（调用方不得继续加载）。
     * 注意：删只读文件没问题（删文件只要目录可写），下次重新下载
     * 前 prepareJar 的 file.delete() 不受影响。
     * 纯文件操作，可在 JVM 上单测（V1014Test）。
     */
    /** 文件是否可写。注意：canWrite() 在 root 下不可靠（root 绕过
     * 权限位，0444 文件 canWrite() 仍为 true），优先看 POSIX 权限位
     * 里有没有 WRITE 位；取不到权限位时才回退 canWrite()。 */
    fun isWritable(file: File): Boolean {
        return try {
            val perms = java.nio.file.Files.getPosixFilePermissions(file.toPath())
            perms.any { it.name.endsWith("_WRITE") }
        } catch (_: Exception) {
            file.canWrite()
        }
    }

    fun markReadOnly(file: File): Boolean {
        return try {
            file.setReadOnly()
            !isWritable(file)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * v1.0.14 P0：加载前最后一道关——jar 必须是只读的，否则 ART 拒载。
     * 可写就先置只读；置完还可写就抛错，不让 DexClassLoader 去撞墙。
     */
    fun ensureLoadable(file: File) {
        if (isWritable(file) && !markReadOnly(file)) {
            throw SpiderLoadException(
                JarStatus.InvalidJar("jar 文件无法置为只读，ART 会拒载（Writable dex file is not allowed）：${file.absolutePath}"),
            )
        }
    }

    /** DexClassLoader 的优化目录：必须用应用私有目录。v1.0.14 起用
     * codeCacheDir（Android 文档推荐的优化 dex 位置），不用 files/ 下
     * 的目录；loadSpider 与 GuardDecryptHook.decrypt 共用。 */
    fun dexCacheDir(context: Context): File =
        File(context.codeCacheDir, "spider-dex").apply { mkdirs() }

    // v1.0.17：每个 jar 文件一个 DexClassLoader（按绝对路径缓存，同一个
    // jar 不重复建加载器、不重复调 Init.init；文件名本身就是 md5/sha256，
    // 内容变了文件名就变，不会拿到旧加载器）。
    private class LoaderEntry(val loader: DexClassLoader) {
        var refs: Int = 0
    }

    private val loaders = HashMap<String, LoaderEntry>()

    // v1.0.43 P1-40：Init.init 的 per-jar 细粒度锁 + 已初始化标记。
    // jarLoader 不再在 synchronized(loaders) 里调 init（jar 自带代码
    // 可能耗时/联网，会阻塞其他站的加载）；每个 jar 各拿一把锁串行
    // init，其他 jar 不受影响；init 失败不记标记，下次调用重试。
    private val jarInitLocks = ConcurrentHashMap<String, Any>()
    private val jarInitialized = ConcurrentHashMap.newKeySet<String>()

    /**
     * v1.0.17：取 jar 的 DexClassLoader（建出来先调一次 jar 自带的
     * Init.init 再返回——见 initJarRuntime）。TVBox 系宿主的通用约定：
     * 先对 jar 调一次 Init.init(context)，再实例化蜘蛛。
     */
    private fun jarLoader(context: Context, jarFile: File): DexClassLoader {
        val path = jarFile.absolutePath
        // loader 引用计数：每个存活实例持一份引用，release 时减引用，
        // 归零才摘 loader/初始化标记——多站共用同一 jar 时释放一站
        // 不再把别站还在用的 loader 摘掉。
        val loader = synchronized(loaders) {
            val entry = loaders.getOrPut(path) {
                LoaderEntry(
                    DexClassLoader(
                        jarFile.absolutePath,
                        dexCacheDir(context).absolutePath,
                        null,
                        Spider::class.java.classLoader,
                    ),
                )
            }
            entry.refs++
            entry.loader
        }
        // v1.0.43 P1-40：Init.init 移出 synchronized(loaders)，只用
        // per-jar 锁串行；已初始化过的 jar 直接返回，不重复调 init。
        val lock = jarInitLocks.computeIfAbsent(path) { Any() }
        synchronized(lock) {
            if (!jarInitialized.contains(path)) {
                initJarRuntime(loader, context.applicationContext)
                jarInitialized.add(path)
            }
        }
        return loader
    }

    /** 减一份 loader 引用；归零时摘掉 loader 与已初始化标记。 */
    private fun releaseLoaderRef(jarPath: String) {
        var drop = false
        synchronized(loaders) {
            val entry = loaders[jarPath]
            if (entry != null) {
                entry.refs--
                if (entry.refs <= 0) {
                    loaders.remove(jarPath)
                    drop = true
                }
            }
        }
        if (drop) jarInitialized.remove(jarPath)
    }

    /**
     * v1.0.17：对 jar 调一次它自带的 com.github.catvod.spider.Init.init(context)。
     * 根因（用户 2026-12-07 在 PJZ110 上实测的红字）：壳里的 DexNative 类
     * 一加载就调 Init.context().getCacheDir() 把 .so 释放到缓存目录再加载，
     * 但 Init.context() 只有宿主先调过 jar 自带的 Init.init(Application)
     * 之后才有值；App 以前从来没调过它，结果空指针变成
     * ExceptionInInitializerError，再被反射包成 InvocationTargetException。
     * 这只是调 jar 自带的公开 Init.init（TVBox 宿主的通用约定），不做静态
     * 解密、不拆 jar，不违反 Guard 边界。
     * 没有 Init 类（ClassNotFoundException）或没有 init 方法
     * （NoSuchMethodException）的 jar 照旧能跑（老 jar / 非 Guard 壳）。
     * Init.init 里抛出来的异常（InvocationTargetException）拆壳到根因再报
     * （describeRootCause；用户原话里的 describeFailure 在代码里不存在，
     * 等价物就是它）。
     * internal 以便 JVM 测试用 URLClassLoader + 测试 jar 验同一段逻辑
     * （DexClassLoader/Context 在 JVM 上跑不起来；测试 jar 的 Init.init
     * 同样签成 init(Context)，initArg 传 ContextWrapper 实例）。
     */
    internal fun initJarRuntime(loader: ClassLoader, initArg: Any?) {
        try {
            Class.forName("com.github.catvod.spider.Init", true, loader)
                .getMethod("init", Context::class.java)
                .invoke(null, initArg)
        } catch (_: ClassNotFoundException) {
        } catch (_: NoSuchMethodException) {
        } catch (_: VerifyError) {
            // v1.0.111：jar 自带 Init 类校验被 ART 拒（混淆合并类层级，
            // 糯米 csp_Wwys 实测）时不阻断整包——Init.init 只是宿主约定，
            // 蜘蛛类本身可能不依赖它；跳过 init 继续加载蜘蛛，真依赖
            // Init.context 的会在蜘蛛调用时以简洁文案报错。
        } catch (e: java.lang.reflect.InvocationTargetException) {
            throw SpiderLoadException(JarStatus.InitFailed(diag("Init.init", "jar 初始化失败：${describeRootCause(e)}", e)))
        } catch (e: Throwable) {
            // v1.0.43 P1-41：Class.forName 触发的 ExceptionInInitializerError /
            // LinkageError（正是注释里用户实测的红字根因）以前直接上抛，
            // 调用方协程收到原始 Error 而非可读的 InitFailed——末尾接住
            // 全部 Throwable（含 Error）转 InitFailed。
            throw SpiderLoadException(JarStatus.InitFailed(diag("Init.init", describeRootCause(e), e)))
        }
    }

    // v1.0.43 P0-12：jar 下载大小上限（与 ImportFormat.extractZip 的
    // 32MB 总上限一致），超了删 tmp 报 DownloadFailed，不让恶意/损坏
    // 的 spider 地址把磁盘写满。
    const val MAX_JAR_BYTES = 32 * 1024 * 1024

    // v1.0.47 P0-4：prepareJar 的 per-file 锁（与 jarInitLocks 同款写法）——
    // 多站共用同一 spider 地址时，并发 prepareJar 会往同一个 .tmp 写，
    // 互相截断导致校验失败或“假成功”（A 校验完、B 截断重写、A 把 B 的
    // 半截文件 rename 成正式 jar）。锁内做“缓存命中 → 下载 → 校验 →
    // rename”全程。测试用 prepareJarLockFor 取同一 fileName 的同一把锁。
    private val prepareJarLocks = ConcurrentHashMap<String, Any>()

    internal fun prepareJarLockFor(fileName: String): Any =
        prepareJarLocks.computeIfAbsent(fileName) { Any() }

    /**
     * 下载（或复用缓存）jar。同步调用，须在 IO 线程。
     * 缓存文件：filesDir/spider/<md5 或 url 的 sha256>.jar；md5 对不上重新下载。
     */
    fun prepareJar(context: Context, spiderField: String, baseUrl: String?): JarStatus {
        val spec = SpiderJarSpec.split(spiderField) ?: return JarStatus.NotConfigured
        val url = SpiderJarSpec.resolveUrl(spec.url, baseUrl)
        val dir = File(context.filesDir, "spider").apply { mkdirs() }
        // v1052 part2 P2-19：配置里的 md5 直接作文件名可穿越目录（"../../x" 会
        // 让 .tmp 路径逃出 spider 目录，校验失败时 tmp.delete() 删掉别处文件）。
        // 只认 32 位 hex 的 md5，否则改走 sha256(url)；校验仍用原始 spec.md5。
        val safeMd5 = spec.md5?.takeIf { it.matches(Regex("^[0-9a-fA-F]{32}$")) }
        val fileName = (safeMd5 ?: com.github.catvod.utils.Crypto.sha256(url)) + ".jar"
        val lock = prepareJarLockFor(fileName)
        synchronized(lock) {
            return prepareJarUnderLock(context, spec, url, dir, fileName)
        }
    }

    /** 无 md5 的 jar 缓存新鲜期：过了就尝试重下重验（下载接口不回
     * ETag/Last-Modified，做不到条件请求；重验失败保留旧缓存）。 */
    const val NO_MD5_JAR_TTL_MS = 24L * 60 * 60 * 1000

    private fun prepareJarUnderLock(
        context: Context,
        spec: SpiderJarSpec.Spec,
        url: String,
        dir: File,
        fileName: String,
    ): JarStatus {
        val file = File(dir, fileName)
        // 无 md5 且缓存过期时先留作兜底：重下成功才换，失败照旧用它。
        var staleFallback: JarStatus.Ok? = null
        if (file.exists() && file.length() > 0) {
            val cached = checkFile(file, spec.md5)
            if (cached is JarStatus.Ok) {
                // v1.0.14 P0：缓存的 jar 也要在返回前置只读——旧版本
                // 下载的 jar 是可写的，loadSpider 一律拒载。置不成功
                // 就删掉重新下载（删只读/可写文件都只要目录可写）。
                if (!markReadOnly(file)) {
                    file.delete()
                } else if (spec.md5.isNullOrEmpty() &&
                    System.currentTimeMillis() - file.lastModified() > NO_MD5_JAR_TTL_MS
                ) {
                    staleFallback = cached
                } else {
                    return cached
                }
            } else {
                // 缓存坏了（加密壳/损坏/md5 不对）：删掉重新下载
                file.delete()
            }
        }
        // v1.0.72 S10：jar 下载改走可续传版 downloadWithMirrorFallback
        // （断点续传 + gh-proxy 镜像 fallback）；非 2xx/超限时新 API
        // 抛错，外层 catch 按老口径映射成 DownloadFailed。
        val tmp = File(dir, fileName + ".tmp")
        return try {
            val bytes = AppHttp.downloadWithMirrorFallback(
                url,
                headers = mapOf("User-Agent" to MacCms.UA),
                timeoutMs = 60_000,
                limitBytes = MAX_JAR_BYTES + 1,
            )
            if (bytes.size > MAX_JAR_BYTES) {
                tmp.delete()
                return staleFallback ?: JarStatus.DownloadFailed("jar 文件超过 32MB 上限（$url）")
            }
            // 重验下到的内容与缓存一致：只刷新 mtime 重置 TTL，不换文件
            // （换文件会让已加载 loader 指向被替换的路径）。
            if (staleFallback != null &&
                com.github.catvod.utils.Crypto.md5(file) ==
                com.github.catvod.utils.Crypto.md5(tmp.apply { writeBytes(bytes) })
            ) {
                tmp.delete()
                file.setLastModified(System.currentTimeMillis())
                return staleFallback
            }
            tmp.writeBytes(bytes)
            val checked = checkFile(tmp, spec.md5)
            if (checked is JarStatus.Ok) {
                // v1.0.43 P0-12：renameTo 返回值必须校验——跨设备或权限
                // 原因失败时不得再报 Ok，否则后续 loadSpider 才报类找不
                // 到，报错与根因完全脱节。
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    return staleFallback ?: JarStatus.DownloadFailed("jar 缓存重命名失败（$tmp → $file）")
                }
                // v1.0.14 P0：下载完先置只读再返回——顺序写死在这里，
                // 不许“先加载后置只读”。置不成功就删掉报 InvalidJar，
                // 不把可写文件交出去。
                if (!markReadOnly(file)) {
                    file.delete()
                    JarStatus.InvalidJar("jar 文件无法置为只读，ART 会拒载（Writable dex file is not allowed）")
                } else {
                    JarStatus.Ok(file, spec.md5)
                }
            } else if (checked is JarStatus.EncryptedCsj1) {
                // v1.0.13 做法 B：CSJ1 加密壳——有用户自备的 Guard 解密包
                // 才试解密（tryGuardDecrypt）；没有包返回 null，这里照实
                // 报 EncryptedCsj1。解出的明文 jar 会缓存成 file，下次
                // 导入直接命中 Ok，不再重复解密。
                val hooked = tryGuardDecrypt(context, tmp, spec.md5)
                tmp.delete()
                when (hooked) {
                    null -> staleFallback ?: checked
                    is JarStatus.Ok -> {
                        // v1.0.43 P0-12：这里的 renameTo 同款校验。
                        if (!hooked.file.renameTo(file)) {
                            hooked.file.delete()
                            JarStatus.DownloadFailed("解密出的 jar 缓存重命名失败（${hooked.file} → $file）")
                        } else if (!markReadOnly(file)) {
                            file.delete()
                            JarStatus.InvalidJar("解密出的 jar 无法置为只读，ART 会拒载（Writable dex file is not allowed）")
                        } else {
                            JarStatus.Ok(file, spec.md5)
                        }
                    }
                    else -> hooked
                }
            } else {
                tmp.delete()
                staleFallback ?: checked
            }
        } catch (e: Exception) {
            // v1.0.43 P0-12：下载中途失败残留的 .tmp 要删掉，不越积越多。
            tmp.delete()
            staleFallback ?: JarStatus.DownloadFailed("${e.javaClass.simpleName}：${e.message ?: "未知错误"}（${CrashLog.sanitizeUrlForLog(url)}）")
        }
    }

    /** 魔数 + md5 检查（只读文件前 8 字节 + 全文件 md5）。 */
    private fun checkFile(file: File, expectedMd5: String?): JarStatus {
        return try {
            // v1.0.43 P2-22：单次 InputStream.read 不保证读满 8 字节
            // （minSdk 26 用不了 readNBytes，循环读满；短文件按实际
            // 读到的字节判，不拿 0 填充的尾巴冒充文件头）。
            val buf = ByteArray(8)
            var read = 0
            file.inputStream().use { input ->
                while (read < buf.size) {
                    val n = input.read(buf, read, buf.size - read)
                    if (n < 0) break
                    read += n
                }
            }
            val head = buf.copyOf(read)
            if (SpiderJarSpec.isCsj1(head)) return JarStatus.EncryptedCsj1
            if (!SpiderJarSpec.isZip(head)) {
                return JarStatus.InvalidJar("文件头不是 dex jar（ZIP），前 4 字节=${head.take(4).joinToString(" ") { "%02X".format(it.toInt() and 0xFF) }}")
            }
            if (!expectedMd5.isNullOrEmpty()) {
                val actual = com.github.catvod.utils.Crypto.md5(file)
                if (!actual.equals(expectedMd5, ignoreCase = true)) {
                    return JarStatus.ChecksumMismatch(expectedMd5, actual)
                }
            }
            JarStatus.Ok(file, expectedMd5)
        } catch (e: Exception) {
            JarStatus.InvalidJar(e.message ?: "读取失败")
        }
    }

    /**
     * v1.0.13 做法 B：CSJ1 时试用户自备的 Guard 解密包。没有包返回 null
     * （调用方照实报 EncryptedCsj1）；有包但解密失败返回失败状态。
     * 注意：配置里的 md5 是加密壳文件的 md5——解密前先验它（文件不对
     * 就不值得解密）；解出的明文 jar 不再按这个 md5 校验，只验魔数。
     */
    private fun tryGuardDecrypt(context: Context, encrypted: File, expectedMd5: String?): JarStatus? {
        val pkg = GuardDecryptHook.findPackage(context) ?: return null
        return try {
            if (!expectedMd5.isNullOrEmpty()) {
                val actual = com.github.catvod.utils.Crypto.md5(encrypted)
                if (!actual.equals(expectedMd5, ignoreCase = true)) {
                    return JarStatus.ChecksumMismatch(expectedMd5, actual)
                }
            }
            val plain = GuardDecryptHook.decrypt(context, encrypted, pkg)
            // v1.0.14 P0：解密出的明文 jar 同样先置只读再校验/加载。
            if (!markReadOnly(plain)) {
                plain.delete()
                return JarStatus.InvalidJar("解密出的 jar 无法置为只读，ART 会拒载（Writable dex file is not allowed）")
            }
            val checked = checkFile(plain, null)
            if (checked is JarStatus.Ok) JarStatus.Ok(plain, null) else {
                plain.delete()
                checked
            }
        } catch (e: Throwable) {
            // v1.0.43 P1-42：解密器里抛出的 Error（如 .so 缺失）也要转成
            // GuardDecryptFailed，不让原始 Error 崩掉调用方。
            // v1.0.47 P2-15：解密失败时删掉本次解密的工作目录——解密器
            // 中途写出的明文残留以前一直躺在 cacheDir/guard-decrypt/ 里。
            // 成功路径的 plain 已被 renameTo 移走，无残留，不删。
            try {
                // 只删本次解密的隔离目录，不动并发解密的别站目录。
                GuardDecryptHook.workDirFor(context, encrypted).deleteRecursively()
            } catch (_: Exception) {
            }
            JarStatus.GuardDecryptFailed(SpiderJarLoader.describeRootCause(e))
        }
    }

    /**
     * 实例化蜘蛛类并调 init(ext)。同步调用，须在 IO 线程。
     * 实例按 siteKey+api+jar 文件名缓存（TVboxOSC 的 SpiderLoader 也是 FutureTask 缓存）。
     */
    fun loadSpider(context: Context, siteKey: String, api: String, ext: String, jarFile: File): Spider {
        ensureRuntime(context)
        val key = InstanceKey(siteKey, api, jarFile.absolutePath, extFingerprint(ext))
        // 双检锁：先无锁查缓存，创建（下载外的工作：建 loader/实例化/
        // init）不持 instanceLock，入缓存时再锁内复查——同键已被并发
        // 建好就关掉自己这份用现成的；创建期间本站被 release（代次
        // 变了）就关掉重建，不把已释放站的实例塞回缓存。
        var attempt = 0
        while (true) {
            instances[key]?.let { return it }
            val generation = generationOf(siteKey)
            val spider = createSpider(context, siteKey, api, ext, jarFile)
            var raced: Spider? = null
            var staleGeneration = false
            synchronized(instanceLock) {
                val existing = instances[key]
                when {
                    existing != null -> raced = existing
                    generationOf(siteKey) != generation -> staleGeneration = true
                    else -> instances[key] = spider
                }
            }
            if (raced == null && !staleGeneration) return spider
            closeQuietly(spider)
            releaseLoaderRef(jarFile.absolutePath)
            raced?.let { return it }
            if (++attempt >= 3) {
                throw SpiderLoadException(
                    JarStatus.InitFailed("蜘蛛加载期间本站被反复释放（$siteKey），请重试"),
                )
            }
        }
    }

    private fun createSpider(
        context: Context,
        siteKey: String,
        api: String,
        ext: String,
        jarFile: File,
    ): Spider {
        // v1.0.14 P0：加载前最后一道关——jar 必须是只读的（prepareJar
        // 正常应已置好，这里是防“别处传进来的可写文件”的兜底）。
        ensureLoadable(jarFile)
        val className = SpiderJarSpec.classNameFor(api)
        // v1.0.17：走 jarLoader（建加载器时先调一次 jar 自带的 Init.init，
        // 再实例化蜘蛛；见 initJarRuntime）。jarLoader 已为本实例记一份
        // loader 引用，创建失败时在这里减回去。
        val loader = jarLoader(context, jarFile)
        try {
            val spider = createSpiderInstance(loader, className, api, jarFile)
            // v1.0.59：prepare 与 init 分开 try，诊断链才能写明是哪一步失败；
            // 异常映射与原来单 try 时完全一致（链接错误 → MissingDependency，
            // 其他 → InitFailed），只加诊断，不改行为。
            try {
                spider.prepare(siteKey)
            } catch (e: LinkageError) {
                throw SpiderLoadException(JarStatus.MissingDependency(diag("prepare", describeLinkageError(e), e)))
            } catch (e: Exception) {
                // v1.0.16 P1：prepare/init 失败同样先拆壳再报（见 describeRootCause）。
                throw SpiderLoadException(JarStatus.InitFailed(diag("prepare", describeRootCause(e), e)))
            }
            try {
                spider.init(context, ext)
            } catch (e: LinkageError) {
                throw SpiderLoadException(JarStatus.MissingDependency(diag("init", describeLinkageError(e), e)))
            } catch (e: Exception) {
                throw SpiderLoadException(JarStatus.InitFailed(diag("init", describeRootCause(e), e)))
            }
            return spider
        } catch (t: Throwable) {
            releaseLoaderRef(jarFile.absolutePath)
            throw t
        }
    }

    /**
     * 用给定的 ClassLoader 加载蜘蛛类并实例化（DexClassLoader 与 JVM
     * 测试的 URLClassLoader 共用这一段；链接错误统一映射成可读的
     * MissingDependency）。注意：NoClassDefFoundError / NoSuchMethodError
     * 是 Error 不是 Exception，必须单独 catch，否则会穿过 Exception
     * 捕获直接崩掉。
     */
    internal fun createSpiderInstance(loader: ClassLoader, className: String, api: String, jarFile: File? = null): Spider {
        // v1.0.66：类名大小写兜底——精确名找不到时按变体再试（csp_xBPQ → XBPQ）。
        // 只有 ClassNotFoundException 才试下一个变体；链接错误/可写 dex 等
        // 说明类本身存在但有问题，立即按原逻辑报，不换变体掩盖真因。
        val candidates = (listOf(className) + SpiderJarSpec.classNameVariants(api)).distinct()
        var lastNotFound: ClassNotFoundException? = null
        var loaded: Class<*>? = null
        for (candidate in candidates) {
            try {
                loaded = Class.forName(candidate, true, loader)
                break
            } catch (e: ClassNotFoundException) {
                lastNotFound = e
            } catch (e: LinkageError) {
                throw SpiderLoadException(JarStatus.MissingDependency(diag("Class.forName($candidate)", describeLinkageError(e), e)))
            } catch (e: Exception) {
                // v1.0.14 P0：ART 拒载可写 dex 时报错里带 "Writable dex file"，
                // 别把它笼统报成“类找不到”——原因和修法都不同。
                val msg = e.message ?: ""
                if (msg.contains("Writable dex file")) {
                    throw SpiderLoadException(
                        JarStatus.InvalidJar(diag("Class.forName($candidate)", "ART 拒载可写 dex 文件：$msg（jar 必须先置只读再加载）", e)),
                    )
                }
                throw SpiderLoadException(JarStatus.ClassNotFound(api, diag("Class.forName($candidate)", msg.ifEmpty { "类加载失败" }, e)))
            }
        }
        // v1.0.112 通配：变体都没中时扫 jar dex 类名，大小写/分隔符
        // 别名归一匹配任意 csp_ 类（通用机制，不写单站分支）。
        if (loaded == null && jarFile != null) {
            for (candidate in JarAutoSearch.matchClassNames(JarAutoSearch.scanJarDescriptors(jarFile), api)) {
                if (candidate in candidates) continue
                try {
                    loaded = Class.forName(candidate, true, loader)
                    break
                } catch (e: ClassNotFoundException) {
                    lastNotFound = e
                } catch (e: LinkageError) {
                    throw SpiderLoadException(JarStatus.MissingDependency(diag("Class.forName($candidate)", describeLinkageError(e), e)))
                }
            }
        }
        val clazz = loaded ?: throw SpiderLoadException(
            JarStatus.ClassNotFound(
                api,
                diag(
                    "Class.forName($className)",
                    "jar 里没有 $className（该 jar 不含这个蜘蛛类；试过：${candidates.joinToString("、")}）",
                    lastNotFound ?: ClassNotFoundException(className),
                ),
            ),
        )
        return try {
            clazz.getDeclaredConstructor().newInstance() as Spider
        } catch (e: LinkageError) {
            throw SpiderLoadException(JarStatus.MissingDependency(diag("newInstance($className)", describeLinkageError(e), e)))
        } catch (e: Exception) {
            // v1.0.16 P1：构造异常会被包进 InvocationTargetException（message
            // 是 null）——先拆壳到根因再报，不只报个壳。
            throw SpiderLoadException(JarStatus.InitFailed(diag("newInstance($className)", "实例化 $className 失败：${describeRootCause(e)}", e)))
        }
    }

    /** v1.0.57：按 siteKey 取已加载的蜘蛛实例（LocalProxy 的 do=jar
     * 代理用它调 spider.proxy()；没加载过返回 null）。 */
    fun instanceForSite(siteKey: String): Spider? =
        instances.entries.firstOrNull { it.key.siteKey == siteKey }?.value

    private fun instanceForSiteLocked(siteKey: String): Spider? = instanceForSite(siteKey)

    /** v1.0.98：全部已加载 jar 蜘蛛（LocalProxy 无 siteKey 时
     * 逐个问 proxy() 用，只读不触发加载）。 */
    fun allInstances(): List<Spider> = instances.values.toList()

    /** 释放某个站的蜘蛛实例（删源 / 重新导入时调）。与创建竞态由
     * instanceLock + 代次守卫（见 loadSpider）；仍被 acquire 借用的
     * 实例延迟到 releaseUse 归零才 close，其余立即 close（异常隔离，
     * 一只关失败不影响其他）；loader 引用随之减，归零才摘。 */
    fun release(siteKey: String) {
        val removed = ArrayList<Pair<InstanceKey, Spider>>()
        val toClose = ArrayList<Spider>()
        synchronized(instanceLock) {
            generations[siteKey] = generationOf(siteKey) + 1
            val keys = instances.keys.filter { it.siteKey == siteKey }
            for (key in keys) {
                val spider = instances.remove(key) ?: continue
                removed.add(key to spider)
                if ((useRefs[spider] ?: 0) > 0) {
                    pendingClose.add(spider)
                } else {
                    toClose.add(spider)
                }
            }
        }
        for ((key, _) in removed) releaseLoaderRef(key.jarPath)
        for (spider in toClose) closeQuietly(spider)
    }
}
