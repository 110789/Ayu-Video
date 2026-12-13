package com.ayu.video

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Size
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import android.os.SystemClock
import com.github.catvod.crawler.Spider

/** 播放列表地址（.m3u/.m3u8/.txt）——lives 里这种地址不是频道，是要拉取解析的列表 */
fun isPlaylistUrl(url: String): Boolean {
    val base = url.trim().substringBefore('?').substringBefore('#').lowercase()
    // v1.0.29 P1：脚本地址（.php/.asp/.jsp）也可能是频道列表——按返回
    // 内容识别（见 fetchLivePlaylist 的嗅探），不是列表就当直链，不丢频道。
    return base.endsWith(".m3u") || base.endsWith(".m3u8") || base.endsWith(".txt") ||
        base.endsWith(".php") || base.endsWith(".asp") || base.endsWith(".jsp")
}

/** TVBox 配置解析结果 */
data class BoxParseResult(
    val sites: Int,
    val parses: Int,
    val lives: Int,
    val sources: List<VideoSource>,
    val error: String? = null,
    /** 直播频道总数（lives 是组数） */
    val livesChannels: Int = 0,
    /** 解析到的 rules 条数 */
    val rules: Int = 0,
    /** lives 里至少有一组的频道地址是远端播放列表（.m3u/.txt），
     * 真频道数要打开直播页拉取后才知道，导入时不谎报 */
    val livesArePlaylists: Boolean = false,
    /** lives 分组名（导入结果里说清进了哪些分组） */
    val liveGroupNames: List<String> = emptyList(),
    /** v1.0.15 阶段 1：导入结果页用的逐站状态（可用 / 需要 JS / 需要 jar / 不支持 + 原因） */
    val siteReports: List<ImportSiteReport> = emptyList(),
    val jsSites: Int = 0,
    val pySites: Int = 0,
    /** v1.0.89 去重：同址跳过的视频源数。 */
    val skippedDuplicates: Int = 0,
    /** v1.0.89 去重：重名但地址不同、已保留的视频源数。 */
    val sameNameKept: Int = 0,
    /** v1.0.89 去重：同地址集合跳过的直播组数。 */
    val liveSkippedDuplicates: Int = 0,
    /** v1.0.89 去重：同名直播组按新导入更新的组数。 */
    val liveSameNameUpdated: Int = 0,
    // v1.0.101：重导入字段级合并的已有源数 / rules 超限丢弃数。
    val mergedExisting: Int = 0,
    val rulesDropped: Int = 0,
)

/** v1.0.18：改名时重写 MacCMS 视频 id 里嵌的源名（"mac:<旧名>:<vodId>" →
 * "mac:<新名>:<vodId>"；vodId 里可能含冒号，只换第一段；非 mac id 原样
 * 返回）。纯函数，可单测。 */
fun renameMacVideoId(id: String, oldName: String, newName: String): String {
    val prefix = "mac:$oldName:"
    return if (id.startsWith(prefix)) "mac:$newName:" + id.removePrefix(prefix) else id
}

// ================= v1.0.43 P0-5：id 稳定化 =================
// 新 id 形态（与源名/列表下标无关，改名/删源重加/列表重排不断链）：
//   mac   → "mac:<stableHash16(api)>:<vodId>"（MacCms.toVideo 由 W4 按同一约定改）
//   web   → "web:<stableHash16(link)>"
//   live  → "live:<stableHash16(url)>"
//   parse → "parse-<stableHash16(url)>"
//   spider id "spider:<siteKey>:<vodId>" 本来就用站 key，不受源名影响，不动。

internal fun stableMacVideoId(api: String, vodId: String): String =
    "mac:${stableHash16(api)}:$vodId"

internal fun stableWebVideoId(link: String): String = "web:${stableHash16(link)}"

internal fun stableLiveVideoId(url: String): String = "live:${stableHash16(url)}"

internal fun stableParseVideoId(url: String): String = "parse-${stableHash16(url)}"

private val NEW_MAC_ID_REGEX = Regex("^mac:[0-9a-f]{16}:.+")
private val NEW_WEB_ID_REGEX = Regex("^web:[0-9a-f]{16}$")
private val NEW_LIVE_ID_REGEX = Regex("^live:[0-9a-f]{16}$")
private val NEW_PARSE_ID_REGEX = Regex("^parse-[0-9a-f]{16}$")

/** v1.0.43 P0-5：单条 id 迁移。旧 mac key "mac:<源名>:<vodId>" 按源名找到
 * 源后迁到新 key；找不到源（已删源/改名后旧名对不上）原样保留，等源回来
 * 或由播放入口按旧形态解析。web/live/parse 旧 key 无法从 key 还原链接，
 * 一律原样保留（见 isLegacyUnplayableId）。新形态与非 mac/web/live/
 * parse id 原样返回。纯函数，可单测。 */
internal fun migrateVideoId(id: String, sources: List<VideoSource>): String {
    if (!id.startsWith("mac:")) return id
    if (NEW_MAC_ID_REGEX.matches(id)) return id
    val rest = id.removePrefix("mac:")
    val sep = rest.indexOf(':')
    if (sep <= 0 || sep == rest.length - 1) return id
    val oldName = rest.substring(0, sep)
    val vodId = rest.substring(sep + 1)
    val src = sources.firstOrNull { it.name == oldName } ?: return id
    return stableMacVideoId(src.api, vodId)
}

/** v1.0.43 P0-5：整表历史 id 迁移（loadHistoryMap / 备份还原时用）。
 * 两条旧 key 撞到同一个新 key 时（改名往返等）留 watchedAtMs 更大的那条，
 * 另一条丢弃——迁丢一条都不行指的是不静默丢数据，这里的去重只发生在
 * 两条记录确属同一部片时。纯函数，可单测。 */
internal fun migrateHistoryIds(
    history: Map<String, HistoryEntry>,
    sources: List<VideoSource>,
): Map<String, HistoryEntry> {
    val out = LinkedHashMap<String, HistoryEntry>()
    for ((k, e) in history) {
        val nk = migrateVideoId(k, sources)
        val ne = if (nk == k) e else e.copy(videoId = nk)
        val prev = out[nk]
        if (prev == null || ne.watchedAtMs >= prev.watchedAtMs) out[nk] = ne
    }
    return out
}

/** v1.0.43 P0-5：收藏 id 同款迁移（能迁的迁，不能迁的原样保留），保序去重。纯函数，可单测。 */
internal fun migrateFavIds(favs: List<String>, sources: List<VideoSource>): List<String> {
    val out = ArrayList<String>(favs.size)
    for (id in favs) {
        val nid = migrateVideoId(id, sources)
        if (nid !in out) out.add(nid)
    }
    return out
}

/** v1.0.43 P0-5：旧形态 id 是否不可播。旧 web key（"web:<源名>:<下标>:<hashCode>"）
 * 无法从 key 还原链接、旧 live/parse key 是 32 位 hashCode（且无法还原 url），
 * 即使标题/海报存档还在也只能显示、不能播——W3 的播放入口凭此拦截，绝不
 * 再跌进 videoById 的演示片回退。旧 mac key 不在此列：它仍可按源名解析
 *（见 findMacSourceForId），源还在就能播。纯函数，可单测。 */
internal fun isLegacyUnplayableId(id: String): Boolean = when {
    id.startsWith("web:") -> !NEW_WEB_ID_REGEX.matches(id)
    id.startsWith("live:") -> !NEW_LIVE_ID_REGEX.matches(id)
    id.startsWith("parse-") -> !NEW_PARSE_ID_REGEX.matches(id)
    else -> false
}

/** v1.0.43 P0-5/P0-1：按 id 找 MacCMS 源 + vodId。新形态按 api 哈希反查源，
 * 旧形态按源名查源；vodId 里可能含冒号，只切第一段。找不到返回 null。
 * 纯函数，可单测。 */
internal fun findMacSourceForId(id: String, sources: List<VideoSource>): Pair<VideoSource, String>? {
    if (!id.startsWith("mac:")) return null
    val rest = id.removePrefix("mac:")
    val sep = rest.indexOf(':')
    if (sep <= 0 || sep == rest.length - 1) return null
    val head = rest.substring(0, sep)
    val vodId = rest.substring(sep + 1)
    val src = if (NEW_MAC_ID_REGEX.matches(id)) {
        sources.firstOrNull { stableHash16(it.api) == head }
    } else {
        sources.firstOrNull { it.name == head }
    } ?: return null
    return src to vodId
}

/** v1.0.43 P0-6：lastWatchedId 改为从 history 派生——取 watchedAtMs 最大者；
 * 历史为空、或全部记录都没有时间戳（老记录 watchedAtMs=0）时返回 ""。
 * 纯函数，可单测。 */
internal fun deriveLastWatchedId(history: Map<String, HistoryEntry>): String {
    val best = history.values.maxByOrNull { it.watchedAtMs } ?: return ""
    return if (best.watchedAtMs <= 0L) "" else best.videoId
}

/** v1.0.43 P1-5：收藏快照 JSON 编解码（prefs 键 fav_meta，{id: {title, pic}}）。纯函数，可单测。 */
internal fun favMetaToJson(meta: Map<String, FavMeta>): String {
    val root = JSONObject()
    meta.forEach { (id, m) -> root.put(id, JSONObject().put("title", m.title).put("pic", m.pic)) }
    return root.toString()
}

internal fun favMetaFromJson(json: String): Map<String, FavMeta> {
    val out = LinkedHashMap<String, FavMeta>()
    try {
        val root = JSONObject(json)
        root.keys().forEach { k ->
            val o = root.optJSONObject(k) ?: return@forEach
            out[k] = FavMeta(o.optString("title", ""), o.optString("pic", ""))
        }
    } catch (_: Exception) {
    }
    return out
}

/** v1.0.43 P2-7：lastLiveChannel 的结构化 JSON 编解码（与 liveGroupsToJson 同款，
 * 组名/频道名含 ‖ 也不错位）。parseLastLiveChannel 同时兼容旧 ‖ 格式
 *（"组‖名‖url"，读到旧格式由调用方一次性迁成 JSON）。纯函数，可单测。 */
internal fun lastLiveChannelToJson(channel: LivePlaylist.LiveChannel): String =
    JSONObject().put("group", channel.group).put("name", channel.name).put("url", channel.url).toString()

internal fun parseLastLiveChannel(raw: String): LivePlaylist.LiveChannel? {
    val s = raw.trim()
    if (s.isEmpty()) return null
    if (s.startsWith("{")) {
        return try {
            val o = JSONObject(s)
            val group = o.optString("group", "")
            val name = o.optString("name", "")
            val url = o.optString("url", "")
            if (name.isEmpty() || url.isEmpty()) null else LivePlaylist.LiveChannel(name, url, group)
        } catch (_: Exception) {
            null
        }
    }
    val parts = s.split("‖")
    if (parts.size < 3) return null
    return LivePlaylist.LiveChannel(parts[1], parts[2], parts[0])
}

/** v1.0.43 P1-2/P0-7：该直播频道是否还在当前直播分组里（按 url 判）。
 * 不在 → lastLiveChannel 应清掉，不再顶着“继续观看”出现。纯函数，可单测。 */
internal fun lastLiveChannelSurvives(
    channel: LivePlaylist.LiveChannel?,
    groups: List<BoxLiveGroup>,
): Boolean {
    if (channel == null) return true
    val url = channel.url.trim()
    if (url.isEmpty()) return false
    return groups.any { g -> g.channels.any { c -> c.urls.any { it.trim() == url } } }
}

/** v1.0.69：一条海报失败记录（纯数据，可单测）——时间戳毫秒、完整地址、
 * host/path、HTTP 码或异常类、Referer 档位、是否重试后仍失败。 */
data class PosterErrorRecord(
    val atMs: Long,
    val url: String,
    val host: String,
    val path: String,
    val error: String,
    val refererAttempt: Int,
    val isFinal: Boolean,
)

/** v1.0.69：海报失败环形缓冲（纯 Kotlin，可单测）——只留最近 maxSize 条，
 * 满了丢最旧的；失败原因分布未钉死，先靠它 + logcat 聚合（暂不落盘）。 */
internal class PosterErrorRing(private val maxSize: Int = 100) {
    private val deque = ArrayDeque<PosterErrorRecord>()

    @Synchronized
    fun add(record: PosterErrorRecord) {
        deque.addLast(record)
        while (deque.size > maxSize) deque.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<PosterErrorRecord> = deque.toList()

    @Synchronized
    fun clear() {
        deque.clear()
    }
}

/** v1.0.69：从一次海报失败构造记录（纯函数，可单测）——host/path 解析
 * 失败留空，不抛。 */
internal fun posterErrorRecord(
    url: String,
    t: Throwable,
    refererAttempt: Int,
    isFinal: Boolean,
    atMs: Long = System.currentTimeMillis(),
): PosterErrorRecord {
    var host = ""
    var path = ""
    try {
        val u = java.net.URL(url)
        host = u.host.orEmpty()
        path = u.path.orEmpty()
    } catch (_: Exception) {
    }
    // v1.0.89：记录里只存脱敏地址，带账密海报不把密码留进诊断环。
    return PosterErrorRecord(atMs, CrashLog.sanitizeUrlForLog(url), host, path, CrashLog.posterErrorText(t), refererAttempt, isFinal)
}

/** v1.0.69 审计：runCatching 的不吞取消版——Kotlin 的 runCatching 会把
 * CancellationException 也包成失败结果，挂起函数里用它包网络/蜘蛛调用，
 * 取消（切源/切分类/退页）会被静默吞掉、当次调用继续跑完才停；协程取消
 * 必须原样上抛。普通异常仍返回 null（调用方按“没拿到”处理）。
 * inline：调用方可在块里直接调挂起函数（与 runCatching 同款用法）。 */
internal inline fun <T> runCatchingExceptCancellation(block: () -> T): T? {
    try {
        return block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return null
    }
}

/** v1.0.69：空 tid 浏览是否值得重试第一个真实分类（纯函数，可单测）——
 * 只在空 tid、第 1 页、首试空结果、且确有真实分类时重试一次；空 tid
 * 本来就通的源首试非空，不触发；翻页不触发（第 N 页的空 tid 与“全部”
 * 无关，重试第 1 分类会串页）。 */
internal fun shouldRetryEmptyTidBrowse(typeId: String, page: Int, firstEmpty: Boolean, retryCategoryId: String): Boolean =
    typeId.isBlank() && page == 1 && firstEmpty && retryCategoryId.isNotBlank()

/**
 * v1.0.21：首页是否需要（重）拉列表——触发逻辑纯函数，可单测。
 * displayApi：当前片库显示源 api（null = 还没有源）；currentApi：
 * 上次拉列表用的源 api；videosEmpty：当前列表是否为空；loading：
 * 是否正在拉。源变了或列表为空时要拉；正在拉时不重复触发；源一致
 * 且列表非空时不拉（保滚动位置、不闪整页）。
 */
fun shouldReloadHome(
    displayApi: String?,
    currentApi: String?,
    videosEmpty: Boolean,
    loading: Boolean,
): Boolean {
    if (loading) return false
    if (displayApi == null) return false
    if (videosEmpty) return true
    return currentApi != displayApi
}

/**
 * v1.0.47 P0-1：源列表 JSON 解析（纯函数，可单测）——逐条容错：任一
 * 元素不是对象就跳过该条（不毒死整表）；cats 里非字符串元素用
 * optString 取（空串跳过）；只有顶层 JSON 本身非法时才返回空表。
 * loadSources 只做取 prefs + 委托。
 */
internal fun parseSourcesJson(raw: String): List<VideoSource> {
    return try {
        val arr = JSONArray(raw)
        val list = mutableListOf<VideoSource>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val api = o.optString("api")
            if (api.contains("demo.example.com")) continue // 过滤 v1.0.0 的占位源
            val cats = mutableListOf<String>()
            val ca = o.optJSONArray("cats")
            if (ca != null) for (j in 0 until ca.length()) {
                val c = ca.optString(j, "")
                if (c.isNotEmpty()) cats.add(c)
            }
            val header = mutableMapOf<String, String>()
            val ho = o.optJSONObject("header")
            if (ho != null) ho.keys().forEach { k -> header[k] = ho.optString(k) }
            list.add(
                VideoSource(
                    o.optString("name"), api, o.optString("type"), cats, o.optString("searchTpl"),
                    // v1.0.11 TVBox 字段：老记录没有就走缺省（searchable/quickSearch=1）
                    key = o.optString("key"),
                    searchable = o.optInt("searchable", 1),
                    quickSearch = o.optInt("quickSearch", 1),
                    playUrl = o.optString("playUrl"),
                    ext = o.optString("ext"),
                    // v1.0.15 阶段 1 新增字段（老记录没有走缺省）
                    jar = o.optString("jar"),
                    filterable = o.optInt("filterable", 1),
                    header = header,
                    playerType = o.optInt("playerType", -1),
                    click = o.optString("click"),
                    classJson = o.optString("classJson"),
                    filtersJson = o.optString("filtersJson"),
                    enabled = o.optBoolean("enabled", true),
                    // v1.0.77：取播放地址超时（秒，TVBoxOS SourceBean.timeout 同款）。
                    timeout = o.optInt("timeout", 0),
                ),
            )
        }
        list
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * v1.0.47 P0-1：解析接口 JSON 解析（纯函数，可单测）——与
 * parseSourcesJson 同款逐条容错；url 为空的条目跳过；顶层非法返回空表。
 */
internal fun parseParsesJson(raw: String): List<MacCms.ParseEndpoint> {
    return try {
        val arr = JSONArray(raw)
        val list = mutableListOf<MacCms.ParseEndpoint>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val name = o.optString("name").ifEmpty { o.optString("url") }
            val url = o.optString("url")
            // v1.0.23：type/flags 一起存；旧数据没有这两个字段时
            // type 缺省 1（JSON）、flags 为空（不限线路），行为不变。
            val type = MacCms.ParseEndpoint.normalizeType(o.optInt("type", 1))
            val flagsArr = o.optJSONArray("flags")
            val flags = if (flagsArr == null) {
                emptyList()
            } else {
                (0 until flagsArr.length()).mapNotNull {
                    flagsArr.optString(it, "").trim().takeIf { s -> s.isNotEmpty() }
                }
            }
            // v1.0.86：header/click 一起存；也兼容直接把 TVBox parses
            // 条目（ext 对象/字符串、顶层 header/click）喂进来。
            val ext = when (val e = o.opt("ext")) {
                null, JSONObject.NULL -> ""
                is JSONObject, is JSONArray -> e.toString()
                else -> e.toString()
            }
            val header = LinkedHashMap<String, String>()
            for (field in listOf("header", "headers")) {
                val raw = o.opt(field)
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
                    header.keys.removeAll { it.equals(k, ignoreCase = true) }
                    header[k] = v.toString()
                }
            }
            val click = o.optString("click", "").trim()
            if (url.isNotEmpty()) {
                val ep = MacCms.ParseEndpoint.of(name, url, type, ext, header, click)
                // 已存 flags 优先（ext 里可能没有）；ext flag 补位。
                list.add(ep.copy(flags = flags.ifEmpty { ep.flags }))
            }
        }
        list
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * v1.0.86：普通 playUrl 与 url 组合（纯函数）——参考实现是简单
 * playUrl+url，但蜘蛛常把完整地址同时放进两处，盲拼会拼出
 * https://a/x.m3u8https://a/x.m3u8 这类死链。已包含/相等/前缀
 * 关系、playUrl 本身是视频格式完整地址时不重复拼。
 */
internal fun combinePlayUrl(playUrl: String, url: String): String {
    val p = playUrl.trim()
    val u = url.trim()
    if (p.isEmpty()) return u
    if (u.isEmpty()) return p
    if (p == u || p.endsWith(u) || p.contains(u)) return p
    val encoded = runCatching { URLEncoder.encode(u, "UTF-8") }.getOrDefault(u)
    if (encoded != u && p.contains(encoded)) return p
    if (u.startsWith(p)) return u
    if (MacCms.isVideoFormat(p)) return p
    return p + u
}

/**
 * v1.0.88：恢复 v1.0.83 蜘蛛分支的 (target, playUrl) 判定。
 * 1.0.86/1.0.87 的 spiderResolvePlan 把 parse=1、parse 缺省、
 * jx=1 分别改道单嗅探/超级解析聚合，配置接口被顶层 flags 门
 * 挡住，大多数源一起失败。v1.0.83 行为是：
 * - parse==1 或 json:/parse: 指令：target=url，playUrl 交给
 *   MacCms 选接口；playUrl 为空时 MacCms 用全部接口竞速；
 * - parse!=1 且普通 playUrl 非空：target=playUrl+url（防重复拼），
 *   playUrl 不再选接口，非直链时全部接口竞速；
 * - 其余 target=url；url/playUrl 都空才回退线路原地址（放宽项，
 *   只救 v1.0.83 必失败的空返回，不改变已有成功路径）。
 * jx/flag/jxFrom/format 不再改道；线路 flag 原样传给接口匹配。
 */
internal fun spiderResolveTarget(
    play: SpiderJson.SpiderPlay,
    raw: String,
): Pair<String, String> {
    val url = play.url.trim()
    val playUrl = play.playUrl.trim()
    val directive = playUrl.startsWith("json:") || playUrl.startsWith("parse:")
    return when {
        play.parse == 1 || directive -> when {
            url.isNotEmpty() -> url to playUrl
            directive -> raw.trim() to playUrl
            playUrl.isNotEmpty() -> playUrl to ""
            else -> raw.trim() to ""
        }
        playUrl.isNotEmpty() -> combinePlayUrl(playUrl, url) to ""
        url.isNotEmpty() -> url to ""
        else -> raw.trim() to ""
    }
}

/**
 * v1.0.47 P0-2：观看历史 JSON 解析（纯函数，可单测）——逐条容错：
 * 任一值不是对象就跳过该条（onBadEntry 收到该 key，调用方记 Log），
 * 好条目全部保留；只有顶层 JSON 本身非法时才返回空表。
 * id 迁移不在这里做，仍由 loadHistoryMap 调 migrateHistoryIds。
 */
internal fun parseHistoryJson(
    raw: String,
    onBadEntry: ((String) -> Unit)? = null,
): Map<String, HistoryEntry> {
    val out = LinkedHashMap<String, HistoryEntry>()
    try {
        val h = JSONObject(raw)
        h.keys().forEach { k ->
            val o = h.optJSONObject(k)
            if (o == null) {
                onBadEntry?.invoke(k)
                return@forEach
            }
            out[k] = historyEntryFromJson(k, o)
        }
    } catch (_: Exception) {
    }
    return out
}

/**
 * v1.0.47 P2-12：启动浏览缓存 JSON 解析（纯函数，可单测）——逐条容错：
 * 任一元素不是对象就跳过该条；顶层非法返回空表。
 */
internal fun parseBrowseCacheJson(raw: String): List<Video> {
    return try {
        val arr = JSONArray(raw)
        val list = mutableListOf<Video>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            list.add(
                Video(
                    id = o.optString("id"), title = o.optString("title"),
                    category = o.optString("category"), type = o.optString("type"),
                    year = o.optInt("year"), region = o.optString("region"),
                    genre = o.optString("genre"), rating = o.optDouble("rating").toFloat(),
                    status = o.optString("status"), badge = o.optString("badge"),
                    episodes = o.optInt("episodes", 1), desc = o.optString("desc"),
                    hot = o.optInt("hot"), c1 = o.optLong("c1"), c2 = o.optLong("c2"),
                    pic = o.optString("pic"),
                    picReferer = o.optString("picReferer"),
                    playPage = o.optString("playPage"),
                ),
            )
        }
        list
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * v1.0.47 P1-9：浏览自动换源的候选源（纯函数，可单测）——当前源在首
 * 位，其后是同类型（maccms/json/xml）的其它源；已停用的源不参与换源。
 */
internal fun browseFallbackCandidates(
    source: VideoSource,
    all: List<VideoSource>,
): List<VideoSource> =
    listOf(source) + all.filter {
        (it.type == "maccms" || it.type == "json" || it.type == "xml") &&
            it.api != source.api && it.enabled
    }

/** v1.0.71 S5：换源 race 只取前 N 个候选（纯函数，可单测）——默认 3 个，
 * 其余候选仍由调用方的串行尾巴兜底（预算内）。 */
internal fun raceBrowseGroup(candidates: List<VideoSource>, maxRacers: Int = 3): List<VideoSource> =
    candidates.take(maxRacers.coerceAtLeast(0))

/**
 * v1.0.72：换源 race 一员的三种结局（替代旧的“成功 Pair / 失败 null +
 * onError 回调”）——调用方必须区分“真失败”与“单路超时”，落败
 * （另一路先回）在这里没有位置：请求源根本不进 race（见 loadBrowse），
 * 只有它先失败/超时，剩下的候选才 race。work 的结果类型非空，所以
 * withTimeoutOrNull 返回 null 当且仅当单路预算耗尽，即 TimedOut。
 */
internal sealed interface BrowseLegOutcome {
    data class Ok(val resp: MacCms.VodResp) : BrowseLegOutcome
    data class Failed(val err: Exception) : BrowseLegOutcome
    data object TimedOut : BrowseLegOutcome
}

/**
 * v1.0.71 S5：换源 race 的一员（与 MacCms.raceCategoryLeg 同款）：
 * 阻塞 browse() 不响应协程取消，把干活的放进内层 async，外面
 * withTimeoutOrNull 卡单路超时；超时/胜者已定被取消时 finally 里
 * Call.cancel() 把卡住的读顶出来，不让输掉的路拖满 socket 超时。
 * v1.0.72：返回 BrowseLegOutcome 而不是 Pair?——超时与失败必须分开，
 * 调用方据此决定 fallback 原因与提示文案（落败 ≠ 超时）。
 */
private suspend fun raceBrowseLeg(
    cand: VideoSource,
    typeId: String,
    page: Int,
    timeoutMs: Long,
): BrowseLegOutcome = coroutineScope {
    val slot = AtomicReference<Call?>()
    val work = async(Dispatchers.IO) {
        try {
            BrowseLegOutcome.Ok(MacCms.browse(cand.api, typeId, page, callSlot = slot, siteHeaders = macSiteHeaders(cand)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BrowseLegOutcome.Failed(e)
        }
    }
    try {
        withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { work.await() }
    } finally {
        slot.get()?.cancel()
        work.cancel()
    } ?: BrowseLegOutcome.TimedOut
}

/**
 * v1.0.72：请求源那一路的失败原因（纯函数，可单测）——Ok 时 null；
 * Failed 取原异常；TimedOut 合成一条 SocketTimeoutException（带预算
 * 秒数），让原因分类与提示文案有据可依，不凭空写“超时”。
 */
internal fun browseLegError(outcome: BrowseLegOutcome, timeoutMs: Long): Exception? =
    when (outcome) {
        is BrowseLegOutcome.Ok -> null
        is BrowseLegOutcome.Failed -> outcome.err
        BrowseLegOutcome.TimedOut ->
            SocketTimeoutException("请求源加载超时（${timeoutMs / 1000} 秒）")
    }

/** v1.0.72：切源原因只分两档——真超时 / 其他失败。没有“他源先返回”
 * 这一档：请求源先单独试、不进 race，结构上就不可能“被快源赢走”，
 * 所以提示文案里也永远不出现落败被写成超时的可能。 */
internal enum class BrowseFallbackReason { TIMEOUT, FAILED }

/**
 * v1.0.72：切源原因分类（纯函数，可单测）——SocketTimeoutException、
 * 或消息里含 timeout/超时都算 TIMEOUT；其余异常与 null（无据可依时）
 * 一律算 FAILED：没证据绝不写“超时”。
 */
internal fun browseFallbackReasonOf(e: Exception?): BrowseFallbackReason =
    when {
        e is SocketTimeoutException -> BrowseFallbackReason.TIMEOUT
        e?.message?.contains("timeout", ignoreCase = true) == true -> BrowseFallbackReason.TIMEOUT
        e?.message?.contains("超时") == true -> BrowseFallbackReason.TIMEOUT
        else -> BrowseFallbackReason.FAILED
    }

/**
 * v1.0.72：自动切源提示文案（纯函数，可单测）——原因与文案一一对应：
 * TIMEOUT 沿用旧文案“加载超时，已自动切换到”；FAILED 用“加载失败，
 * 已自动切换到”。调用方只在 okSource != 请求源时调它。
 */
internal fun fallbackNoticeText(
    sourceName: String,
    okName: String,
    reason: BrowseFallbackReason,
): String = when (reason) {
    BrowseFallbackReason.TIMEOUT -> "${sourceName}加载超时，已自动切换到${okName}"
    BrowseFallbackReason.FAILED -> "${sourceName}加载失败，已自动切换到${okName}"
}

/**
 * v1.0.72：换源胜者判定（纯函数，可单测）——请求源先单独试：
 * 它成功（Ok）就留它，再慢也不切走，fallback 的胜者再快也忽略；
 * 它失败/超时才看 fallback（race/串行尾巴）的胜者；fallback 也没有
 * 时返回 null（调用方按 lastErr 报错，不切源）。
 */
internal fun pickBrowseWinner(
    requested: VideoSource,
    first: BrowseLegOutcome,
    fallbackWinner: Pair<VideoSource, MacCms.VodResp>?,
): Pair<VideoSource, MacCms.VodResp>? = when (first) {
    is BrowseLegOutcome.Ok -> requested to first.resp
    is BrowseLegOutcome.Failed -> fallbackWinner
    BrowseLegOutcome.TimedOut -> fallbackWinner
}

/**
 * v1.0.71 S2：首屏海报数——首页 3 列（见 Screens.kt chunked(3)），
 * 一屏约 4 行（估计值，未实测；只用来划预取窗口，不影响正确性）。
 */
internal const val POSTER_FIRST_SCREEN_COUNT = 12
/** v1.0.71 S2：单次海报预取量——可视区外约 1 屏，不预取整页/下一页全部。 */
internal const val POSTER_PREFETCH_COUNT = 12

/**
 * v1.0.71 S2：海报预取窗口（纯函数，可单测）——只取“可视区外约 1 屏”：
 * fresh 是本轮新拿到的那页（page<=1 时列表刚清过，fresh 就是整页；
 * 翻页时 fresh 是 beforeCount 之后新追加的部分）；skipVisibleCount
 * 是本页里用户已经看得见的张数（第 1 页与非静默翻页时为首屏 12，
 * 静默预取下一页时新页全在可视区之下、为 0），跳过它们、取接下来
 * 1 屏。列表不足一屏时返回空（没什么可预取的）；beforeCount 越界时
 * clamp，fresh 为空即不预取。
 */
internal fun posterPrefetchTargets(
    videos: List<Video>,
    page: Int,
    beforeCount: Int = 0,
    skipVisibleCount: Int = POSTER_FIRST_SCREEN_COUNT,
    prefetchCount: Int = POSTER_PREFETCH_COUNT,
): List<Video> {
    val fresh = if (page <= 1) videos
    else videos.drop(beforeCount.coerceIn(0, videos.size))
    if (fresh.isEmpty()) return emptyList()
    return fresh.drop(skipVisibleCount.coerceAtLeast(0)).take(prefetchCount.coerceAtLeast(0))
}

/**
 * v1.0.71 S2：海报预取节流判定（纯函数，可单测）——仅 WiFi/不限流量
 * 且确实有预取目标时才预取；计费网络下不预取（DNS 预热不受此限，
 * 只 lookup、几乎不耗流量）。
 */
internal fun posterPrefetchAllowed(isUnmetered: Boolean, targetCount: Int): Boolean =
    isUnmetered && targetCount > 0

/**
 * v1.0.47 P1-5：drpy 脚本名规范化——只取最后一段再过滤（只留字母数字 /
 * 下划线 / 连字符 / 点）。与 JsSpider.scriptFileNameFor 的 drpy://
 * 分支同款公式，两边算出的文件名必须一致（见 saveDrpyScript 与
 * executeImportActions 的 DrpyScript 分支）。
 */
internal fun normalizeDrpyScriptName(raw: String): String =
    raw.substringAfterLast('/').filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }

/**
 * v1.0.89：源地址规范化（纯函数，可单测）——去重判定的唯一口径：
 * 去首尾空格、scheme 与域名小写、去掉默认端口（http 80 / https 443）、
 * 路径末尾斜杠差异抹平、去掉 fragment（不发给服务器）。userinfo 原样
 * 保留且大小写敏感（账密不同就是不同源）；路径与查询串原样（大小写
 * 敏感）。非 URL 形态（drpy://名字、csp key 等）只做 trim + scheme
 * 小写 + 去末尾斜杠，不臆测等价。
 */
internal fun normalizeSourceAddress(raw: String): String {
    val t = raw.trim()
    if (t.isEmpty()) return t
    val schemeEnd = t.indexOf("://")
    if (schemeEnd <= 0) return t.trimEnd('/')
    val scheme = t.substring(0, schemeEnd).lowercase()
    val rest = t.substring(schemeEnd + 3).substringBefore('#')
    val slash = rest.indexOf('/')
    val qmark = rest.indexOf('?')
    val authEnd = listOf(slash, qmark).filter { it >= 0 }.minOrNull() ?: rest.length
    val authority = rest.substring(0, authEnd)
    val tail = rest.substring(authEnd)
    val at = authority.lastIndexOf('@')
    val userInfo = if (at >= 0) authority.substring(0, at + 1) else ""
    val hostPort = if (at >= 0) authority.substring(at + 1) else authority
    val host: String
    val port: Int?
    if (hostPort.startsWith("[")) {
        val close = hostPort.indexOf(']')
        host = if (close >= 0) hostPort.substring(0, close + 1) else hostPort
        port = if (close >= 0 && hostPort.getOrNull(close + 1) == ':') {
            hostPort.substring(close + 2).toIntOrNull()
        } else null
    } else {
        val colon = hostPort.lastIndexOf(':')
        val p = if (colon >= 0) hostPort.substring(colon + 1).toIntOrNull() else null
        if (p != null) {
            host = hostPort.substring(0, colon)
            port = p
        } else {
            host = hostPort
            port = null
        }
    }
    val isDefaultPort = (scheme == "http" && port == 80) || (scheme == "https" && port == 443)
    val portPart = if (port == null || isDefaultPort) "" else ":$port"
    val path = tail.substringBefore('?').trimEnd('/')
    val query = if ('?' in tail) "?" + tail.substringAfter('?') else ""
    return "$scheme://$userInfo${host.lowercase()}$portPart$path$query"
}

/** v1.0.89：批量加源的去重计划（纯函数产物）。 */
data class SourceDedupePlan(
    val added: List<VideoSource>,
    /** 规范化地址与已有/同批先到者相同、跳过的个数。 */
    val skippedDuplicates: Int,
    /** 与已有/同批源重名但地址不同、已保留的个数。 */
    val sameNameKept: Int,
    // v1.0.101：重导入合并后的完整源表 + 被合并更新的已有源数。
    val result: List<VideoSource> = emptyList(),
    val mergedExisting: Int = 0,
)

/**
 * v1.0.101：源身份键（纯函数）——规范化地址 + 类型 + key + ext +
 * jar。只按地址去重会把同 api 不同 ext/jar 的蜘蛛站静默丢掉；
 * 空 api 返回 null（不自动去重，无地址可比）。
 */
internal fun sourceIdentityKey(s: VideoSource): String? {
    val addr = normalizeSourceAddress(s.api)
    if (addr.isEmpty()) return null
    return listOf(addr, s.type, s.key, s.ext, s.jar).joinToString("\u0000")
}

/** v1.0.101：重导入匹配键——地址+类型+key（ext/jar/header 等是
 * 可更新字段，不进匹配键，否则配置更新 ext 时匹配不上、变成
 * 重复源）。空 api 返回 null。 */
internal fun sourceMatchKey(s: VideoSource): String? {
    val addr = normalizeSourceAddress(s.api)
    if (addr.isEmpty()) return null
    return listOf(addr, s.type, s.key).joinToString("\u0000")
}

/**
 * v1.0.101：重导入已有源的字段级合并（纯函数）——保留用户本地
 * 状态：enabled、自定义名（已有名优先）、本地超时（已有非 0
 * 优先）；其余字段新配置非空优先、为空保留旧值，不因新配置
 * 缺字段把旧配置冲掉。
 */
internal fun mergeReimportedSource(existing: VideoSource, incoming: VideoSource): VideoSource =
    existing.copy(
        type = incoming.type.ifEmpty { existing.type },
        cats = incoming.cats.ifEmpty { existing.cats },
        searchTpl = incoming.searchTpl.ifEmpty { existing.searchTpl },
        key = incoming.key.ifEmpty { existing.key },
        searchable = incoming.searchable,
        quickSearch = incoming.quickSearch,
        playUrl = incoming.playUrl.ifEmpty { existing.playUrl },
        ext = incoming.ext.ifEmpty { existing.ext },
        jar = incoming.jar.ifEmpty { existing.jar },
        filterable = incoming.filterable,
        header = incoming.header.ifEmpty { existing.header },
        playerType = if (incoming.playerType != -1) incoming.playerType else existing.playerType,
        click = incoming.click.ifEmpty { existing.click },
        classJson = incoming.classJson.ifEmpty { existing.classJson },
        filtersJson = incoming.filtersJson.ifEmpty { existing.filtersJson },
        timeout = if (existing.timeout != 0) existing.timeout else incoming.timeout,
    )

/**
 * v1.0.89：添加/导入去重（纯函数，可单测）——规范化地址相同视为同一
 * 源跳过（同名同址自然跳过）；同名但地址不同保留并计数提示（可能是
 * 不同源或新地址，不自动删，避免误删）。名字比较去首尾空格。
 */
internal fun planSourceDedupe(
    existing: List<VideoSource>,
    incoming: List<VideoSource>,
): SourceDedupePlan {
    val result = existing.toMutableList()
    val seenNames = existing.map { it.name.trim() }.toMutableSet()
    val added = mutableListOf<VideoSource>()
    var skipped = 0
    var sameName = 0
    var merged = 0
    for (s in incoming) {
        val identity = sourceIdentityKey(s)
        val matchKey = sourceMatchKey(s)
        // 同批/存量已有完全相同身份：跳过（不重复加）。
        // 与已有源匹配（地址+类型+key）但关键配置有更新：字段级
        // 合并进已有源，保留 enabled/自定义名/本地超时。
        var matchIdx = if (matchKey == null) -1 else result.indexOfFirst {
            sourceMatchKey(it) == matchKey
        }
        // 同批新加的源只认完全相同身份为重复；同地址同 key 不同
        // ext/jar 是两个站，照常都加（身份键含关键配置的意义）。
        if (matchIdx >= existing.size && identity != null &&
            sourceIdentityKey(result[matchIdx]) != identity
        ) {
            matchIdx = -1
        }
        if (matchIdx >= 0) {
            val old = result[matchIdx]
            if (identity != null && sourceIdentityKey(old) == identity &&
                mergeReimportedSource(old, s) == old
            ) {
                skipped++
                continue
            }
            val mergedSource = mergeReimportedSource(old, s)
            if (mergedSource != old) {
                result[matchIdx] = mergedSource
                merged++
            } else {
                skipped++
            }
            continue
        }
        if (s.name.trim() in seenNames) sameName++
        seenNames.add(s.name.trim())
        added.add(s)
        result.add(s)
    }
    return SourceDedupePlan(added, skipped, sameName, result.toList(), merged)
}

/** v1.0.89：存量一键去重的清理计划（纯函数产物）。 */
internal data class SourceCleanupPlan(
    val kept: List<VideoSource>,
    val removed: List<VideoSource>,
    /** 被删 api → 保留 api（收藏/历史/显示源关联迁移用）。 */
    val remap: Map<String, String>,
    /** 保留下来的源里重名（地址不同）的个数，不自动删。 */
    val sameNameKept: Int,
)

/**
 * v1.0.89：存量清理（纯函数，可单测）——同规范化地址只留一个：优先
 * 启用状态的，同为启用/停用留排序靠前的；同名不同址全部保留只计数。
 * 保留者保持原相对顺序。
 */
internal fun planSourceCleanup(existing: List<VideoSource>): SourceCleanupPlan {
    val groups = LinkedHashMap<String, MutableList<Int>>()
    existing.forEachIndexed { i, s ->
        // v1.0.101：按身份键（含关键配置）分组；空 api 每条独立、
        // 不自动清理。
        val key = sourceIdentityKey(s) ?: "empty-api:$i"
        groups.getOrPut(key) { mutableListOf() }.add(i)
    }
    val keepIdx = HashSet<Int>()
    val remap = LinkedHashMap<String, String>()
    for ((_, idxs) in groups) {
        val winner = idxs.firstOrNull { existing[it].enabled } ?: idxs.first()
        keepIdx.add(winner)
        for (i in idxs) {
            if (i != winner) remap[existing[i].api] = existing[winner].api
        }
    }
    val kept = existing.filterIndexed { i, _ -> i in keepIdx }
    val removed = existing.filterIndexed { i, _ -> i !in keepIdx }
    val nameCounts = kept.groupingBy { it.name.trim() }.eachCount()
    val sameName = kept.count { (nameCounts[it.name.trim()] ?: 0) > 1 }
    return SourceCleanupPlan(kept, removed, remap, sameName)
}

/** v1.0.89：直播组的地址集合键（纯函数）——全部频道地址规范化后
 * 排序拼接；两组键相同 = 同一份直播源（组名不同也算重复）。 */
internal fun liveGroupAddressKey(group: BoxLiveGroup): String {
    // v1.0.101：去重键补元数据——同地址但 epg/ua/header/logo/
    // 频道名/tvg/频道头不同不是同一份直播源，不再误判重复跳过。
    val head = listOf(
        group.epg, group.ua, headersDigest(group.header), group.logo,
    ).joinToString("\u0000")
    val chans = group.channels.map { ch ->
        listOf(
            ch.name.trim(), ch.tvgId, ch.tvgName, ch.epg, ch.logo,
            headersDigest(ch.headers),
            ch.urls.map { normalizeSourceAddress(it) }.sorted().joinToString(","),
            ch.sourceNames.joinToString(","),
        ).joinToString("\u0000")
    }.sorted().joinToString("\n")
    return head + "\n" + chans
}

/** v1.0.89：直播组合并的去重计划（纯函数产物）。 */
data class LiveDedupePlan(
    val merged: List<BoxLiveGroup>,
    /** 地址集合与已有组相同、跳过的组数。 */
    val skippedDuplicates: Int,
    /** 同名但地址不同、按新导入更新（整组替换）的组数。 */
    val sameNameUpdated: Int,
)

/**
 * v1.0.89：直播源导入去重（纯函数，可单测）——地址集合相同的组跳过
 * （换个组名重复导入同一份列表不再多出一组）；同名但地址不同沿用
 * v1.0.31 覆盖式语义整组替换（这是直播源的刷新方式）并计数提示；
 * 其余追加。组内频道完全重复（同名 + 同地址集合）只留一条。
 */
internal fun planLiveGroupDedupe(
    existing: List<BoxLiveGroup>,
    incoming: List<BoxLiveGroup>,
): LiveDedupePlan {
    val out = existing.toMutableList()
    var skipped = 0
    var sameName = 0
    for (g in incoming) {
        val cleaned = g.copy(channels = g.channels.distinctBy { ch ->
            // v1.0.101：组内去重键补元数据（tvg/epg/logo/headers）。
            listOf(
                ch.name.trim(), ch.tvgId, ch.epg, ch.logo,
                headersDigest(ch.headers),
                ch.urls.map { normalizeSourceAddress(it) }.sorted().joinToString("\n"),
            ).joinToString("\u0000")
        })
        val key = liveGroupAddressKey(cleaned)
        if (key.isNotEmpty() && out.any { liveGroupAddressKey(it) == key }) {
            skipped++
            continue
        }
        val idx = out.indexOfFirst { it.name == cleaned.name }
        if (idx >= 0) {
            out[idx] = cleaned
            sameName++
        } else {
            out.add(cleaned)
        }
    }
    return LiveDedupePlan(out, skipped, sameName)
}

/** v1.0.89：存量直播组清理（纯函数）——地址集合相同的组只留靠前
 * 的一组；同名不同址保留（不自动删）。返回（保留组， 删除组数）。 */
internal fun planLiveCleanup(existing: List<BoxLiveGroup>): Pair<List<BoxLiveGroup>, Int> {
    val seen = HashSet<String>()
    val kept = mutableListOf<BoxLiveGroup>()
    var removed = 0
    for (g in existing) {
        val key = liveGroupAddressKey(g)
        if (key.isNotEmpty() && !seen.add(key)) {
            removed++
            continue
        }
        kept.add(g)
    }
    return kept to removed
}

/**
 * v1.0.89：存量清理后把收藏/历史 id 里的旧源 api 哈希迁到保留源
 * （纯函数）——MacCMS id 形态 "mac:<stableHash16(api)>:<vodId>"，
 * 被删源与保留源 api 字符串不同时哈希不同，不迁就断关联。
 */
internal fun remapMacIdForCleanup(id: String, remap: Map<String, String>): String {
    if (!id.startsWith("mac:")) return id
    val rest = id.removePrefix("mac:")
    val hash = rest.substringBefore(':')
    if (hash.length != 16) return id
    for ((oldApi, newApi) in remap) {
        if (stableHash16(oldApi) == hash) {
            return "mac:" + stableHash16(newApi) + rest.substring(hash.length)
        }
    }
    return id
}

/**
 * v1.0.47 P2-7 / v1.0.89：配置重导入的源冲突分档（纯函数，可单测）
 * ——返回（同址已存在、未重复导入的站 / 重名但地址不同、已保留的站）
 * 两档文案。v1.0.89 起同名不同址不再拒绝导入，改为保留 + 提示。
 */
internal fun classifySourceImportConflicts(
    toAdd: List<VideoSource>,
    addedApis: Set<String>,
    existing: List<VideoSource>,
    mergedApis: Set<String> = emptySet(),
): Pair<List<String>, List<String>> {
    val existingAddr = existing.map { normalizeSourceAddress(it.api) }.toSet()
    val alreadyExists = toAdd
        .filter {
            it.api !in addedApis && it.api !in mergedApis &&
                normalizeSourceAddress(it.api) in existingAddr
        }
        .map { "视频源「${it.name}」已存在，未重复导入" }
        .distinct()
    val nameKept = toAdd
        .filter { s ->
            s.api in addedApis &&
                existing.any { it.name.trim() == s.name.trim() && normalizeSourceAddress(it.api) != normalizeSourceAddress(s.api) }
        }
        .map { "视频源「${it.name}」与已有源重名但地址不同，已保留" }
        .distinct()
    return alreadyExists to nameKept
}

/**
 * v1.0.101：rules 合并（纯函数）——新规则优先、同 host+kind 按新
 * 替换旧、超限截断并报告丢弃数。以前 (旧+新).distinct().take(200)
 * 是旧规则优先，新配置的规则被截断丢掉还不报告。
 * 返回（合并结果， 丢弃条数）。
 */
internal fun mergeBoxRules(
    existing: List<BoxRule>,
    incoming: List<BoxRule>,
    limit: Int = 200,
): Pair<List<BoxRule>, Int> {
    val out = ArrayList<BoxRule>()
    val seen = HashSet<String>()
    var dropped = 0
    for (r in incoming + existing) {
        val host = normalizeRuleHost(r.host)
        if (host.isEmpty()) {
            dropped++
            continue
        }
        val key = r.kind + "\u0000" + host
        if (!seen.add(key)) continue
        if (out.size >= limit) {
            dropped++
            continue
        }
        out.add(if (host == r.host) r else r.copy(host = host))
    }
    return out to dropped
}

/** v1.0.101：标题里的季/部号（纯函数）——第X季/第X部/Season X/S0X，
 * 中文数字一至十；没有返回 null。normalizeTitle 会剥季后缀，
 * 同名匹配必须在剥之前先比季号。 */
internal fun seasonNumberOf(title: String): Int? {
    val t = title.lowercase()
    val cn = mapOf(
        '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4, '五' to 5,
        '六' to 6, '七' to 7, '八' to 8, '九' to 9, '十' to 10,
    )
    Regex("第([0-9]+|[一二两三四五六七八九十])[季部]").find(t)?.let { m ->
        val g = m.groupValues[1]
        return g.toIntOrNull() ?: cn[g.firstOrNull()]
    }
    Regex("season\\s*([0-9]+)").find(t)?.let { return it.groupValues[1].toIntOrNull() }
    Regex("(?:^|[^a-z])s([0-9]{1,2})(?:[^0-9]|$)").find(t)?.let {
        return it.groupValues[1].toIntOrNull()
    }
    return null
}

/**
 * v1.0.101：自动换源同名判定（纯函数）——季/部号都明确且不同
 * 不算同名；归一化后相等算；前缀匹配只在短标题长度 >= 4 且
 * 多出部分是季/部/版/数字等后缀时算，空/短标题不前缀误匹配
 * （以前 "庆" 能匹配 "庆余年"、第二季能匹配第一季）。
 */
internal fun sameTitleMatch(wantTitle: String, candidateTitle: String): Boolean {
    val wantSeason = seasonNumberOf(wantTitle)
    val candSeason = seasonNumberOf(candidateTitle)
    if (wantSeason != null && candSeason != null && wantSeason != candSeason) return false
    val want = MacCms.normalizeTitle(wantTitle)
    val cand = MacCms.normalizeTitle(candidateTitle)
    if (want.isEmpty() || cand.isEmpty()) return false
    if (want == cand) return true
    val (shorter, longer) = if (want.length <= cand.length) want to cand else cand to want
    if (shorter.length < 4) return false
    if (!longer.startsWith(shorter)) return false
    val rest = longer.removePrefix(shorter)
    return rest.matches(
        Regex("^(第.+|season[0-9]+|s[0-9]+|[0-9]+|之.+|.+版|.+篇|.+章)$"),
    )
}

/** v1.0.101：搜索跨源去重键（纯函数）——归一化片名 + 年份 + 类型，
 * 同名不同年/不同类型不再误合并。年份未知（<=0）不进键。 */
internal fun searchDedupeKey(v: Video): String {
    val norm = MacCms.normalizeTitle(v.title)
    if (norm.isEmpty()) return ""
    val year = if (v.year > 0) v.year.toString() else ""
    val type = v.type.trim().ifEmpty { v.category.trim() }
    return listOf(norm, year, type).joinToString("\u0000")
}

/** v1.0.101：首页浏览缓存编解码（带源身份，纯函数）——以前只存
 * 影片数组，换源后启动仍显示旧源首页。旧数组格式读作无身份。 */
internal fun browseCacheToJson(videos: List<Video>, sourceApi: String): String {
    val arr = JSONArray()
    videos.take(20).forEach { v ->
        arr.put(
            JSONObject()
                .put("id", v.id).put("title", v.title).put("category", v.category)
                .put("type", v.type).put("year", v.year).put("region", v.region)
                .put("genre", v.genre).put("rating", v.rating.toDouble())
                .put("status", v.status).put("badge", v.badge)
                .put("episodes", v.episodes).put("desc", v.desc).put("hot", v.hot)
                .put("c1", v.c1).put("c2", v.c2).put("pic", v.pic)
                .put("picReferer", v.picReferer).put("playPage", v.playPage),
        )
    }
    return JSONObject().put("source_api", sourceApi).put("videos", arr).toString()
}

internal fun parseBrowseCacheWithSource(raw: String): Pair<String, List<Video>> {
    val t = raw.trim()
    if (t.startsWith("[")) return "" to parseBrowseCacheJson(raw)
    return try {
        val o = JSONObject(t)
        o.optString("source_api", "") to
            parseBrowseCacheJson(o.optJSONArray("videos")?.toString() ?: "[]")
    } catch (_: Exception) {
        "" to emptyList()
    }
}

/** v1.0.101：蜘蛛配置指纹（纯函数）——home/搜索缓存键用，配置
 * 变更（api/ext/jar/header/spider 字段）即换键，不串旧缓存。 */
internal fun spiderConfigFingerprint(
    source: VideoSource,
    spiderField: String = "",
    spiderBaseUrl: String = "",
): String = stableHash16(
    listOf(
        source.key, source.api, source.ext, source.jar,
        headersDigest(source.header), spiderField, spiderBaseUrl,
    ).joinToString("\u0000"),
)

/** v1.0.101：MacCMS 站级 header 传参准备（纯函数）——MacCms 的
 * browse/search/detail/categories 目前没有 header 参数（不在本
 * 组文件范围），主代理给 MacCms 加参后调用方传这个即可。 */
internal fun macSiteHeaders(source: VideoSource): Map<String, String> =
    source.header.filterValues { it.isNotBlank() }

/**
 * v1.0.101：URL 导入重定向后的 base（纯函数）——相对地址按
 * final URL 解析；同站时把原 userinfo 带回 base（finalUrl 已被
 * 拦截器剥掉账密），跨 host 不继承 userinfo。
 */
internal fun importBaseUrl(originalUrl: String, finalUrl: String): String {
    if (finalUrl.isBlank()) return originalUrl
    return try {
        val orig = java.net.URL(originalUrl)
        val fin = java.net.URL(finalUrl)
        val sameSite = orig.protocol.equals(fin.protocol, ignoreCase = true) &&
            orig.host.equals(fin.host, ignoreCase = true) &&
            (if (orig.port != -1) orig.port else orig.defaultPort) ==
            (if (fin.port != -1) fin.port else fin.defaultPort)
        if (!sameSite) {
            AppHttp.stripUserInfo(finalUrl)
        } else if (!orig.userInfo.isNullOrEmpty() && fin.userInfo.isNullOrEmpty()) {
            val port = if (fin.port != -1) ":${fin.port}" else ""
            val host = if (fin.host.contains(':') && !fin.host.startsWith("[")) {
                "[${fin.host}]"
            } else {
                fin.host
            }
            val query = fin.query?.let { "?$it" } ?: ""
            "${fin.protocol}://${orig.userInfo}@$host$port${fin.path}$query"
        } else {
            finalUrl
        }
    } catch (_: Exception) {
        finalUrl
    }
}

/** v1.0.101：直播组级 header/ua 与频道级合并（纯函数，频道级优先）。 */
internal fun mergeLiveHeaders(
    group: BoxLiveGroup,
    channel: BoxLiveChannel,
): Map<String, String> {
    if (group.header.isEmpty() && group.ua.isBlank()) return channel.headers
    val out = LinkedHashMap<String, String>()
    fun put(k: String, v: String) {
        if (k.isBlank() || v.isBlank()) return
        out.keys.removeAll { it.equals(k, ignoreCase = true) }
        out[k.trim()] = v.trim()
    }
    group.header.forEach { (k, v) -> put(k, v) }
    if (group.ua.isNotBlank()) put("User-Agent", group.ua)
    channel.headers.forEach { (k, v) -> put(k, v) }
    return out
}

/** v1.0.100：源健康分钳制 ±10（纯函数，可单测）。 */
internal fun clampSourceHealth(v: Int): Int = v.coerceIn(-10, 10)

object Repo {
    val videos: List<Video> = DEMO_VIDEOS
    val sources = mutableStateListOf<VideoSource>()
    val favorites = mutableStateListOf<String>()
    /** v1.0.43 P1-5：收藏的标题/海报快照（id → FavMeta），prefs 键 fav_meta
     *（JSON 持久化，老数据缺失默认空）；我的页按快照显示，查不到在线片
     * 的收藏也不再静默消失。 */
    val favMeta = mutableStateMapOf<String, FavMeta>()
    /** v1.0.24：搜索历史（最多 10 条，新的在前；prefs 存 "\n" 拼接串）。 */
    val searchHistory = mutableStateListOf<String>()
    val history = mutableStateMapOf<String, HistoryEntry>()
    /** v1.0.13 第 7 点：快线路记忆（源 api → 上次换线路成功的那条线路名）。 */
    private val fastLines = mutableMapOf<String, String>()

    /** 该源上次换线路成功的那条线路名，没有返回 null。 */
    fun fastLineFor(api: String): String? = synchronized(healthLock) {
        fastLines[api]?.takeIf { it.isNotEmpty() }
    }

    /**
     * v1.0.100：源健康分（栖影 v0.8 switch.js rate 思路，只借逻辑）——
     * 播放成功 +1、失败换线/换源 -1，钳制 ±10，持久化 prefs。
     * 自动换源候选按健康分降序试（findSameTitle），平时能播的源
     * 优先，不再按导入顺序盲试。键用源 api（对方用源名，同名不同
     * 地址会串分，我们按 api 更准）。
     */
    private val sourceHealth = mutableMapOf<String, Int>()
    // v1.0.101：健康分/快线路并发同步——播放回调与换源可能多线程
    // 同时 rate，裸 HashMap 并发写会丢分甚至死循环。
    private val healthLock = Any()

    fun sourceHealthOf(api: String): Int = synchronized(healthLock) {
        sourceHealth[api] ?: 0
    }

    fun rateSource(api: String, delta: Int) {
        if (api.isEmpty() || delta == 0) return
        val snapshot: Map<String, Int>
        synchronized(healthLock) {
            val next = clampSourceHealth((sourceHealth[api] ?: 0) + delta)
            if (next == (sourceHealth[api] ?: 0)) return
            sourceHealth[api] = next
            snapshot = sourceHealth.toMap()
        }
        if (!::prefs.isInitialized) return
        val root = JSONObject()
        snapshot.forEach { (k, v) -> root.put(k, v) }
        prefs.edit().putString("source_health", root.toString()).apply()
    }

    internal fun clearSourceHealth() {
        synchronized(healthLock) { sourceHealth.clear() }
    }

    /** 记下快线路（换线路成功后调），持久化到 prefs。 */
    fun rememberFastLine(api: String, from: String) {
        if (api.isEmpty() || from.isEmpty()) return
        val snapshot: Map<String, String>
        synchronized(healthLock) {
            if (fastLines[api] == from) return
            fastLines[api] = from
            snapshot = fastLines.toMap()
        }
        if (!::prefs.isInitialized) return
        val root = JSONObject()
        snapshot.forEach { (k, v) -> root.put(k, v) }
        prefs.edit().putString("fast_lines", root.toString()).apply()
    }
    /**
     * v1.0.4 真实缓存大小：每次现算应用缓存目录（cacheDir，含 Coil 磁盘缓存
     * cacheDir/coil 在内）的实际占用，不再写死 186.4 MB 这种假数字。
     * 显示文案如“缓存大小：12.4 MB”。
     */
    /** v1.0.116：findSameTitle 并发上限。 */
    internal const val FIND_SAME_TITLE_CONCURRENCY = 6

    val cacheSizeText = mutableStateOf("计算中…")
    val importedInfo = mutableStateOf("")

    /** 在线浏览状态（MacCMS / 自定义网站） */
    val remoteVideos = mutableStateListOf<Video>()
    val remoteLoading = mutableStateOf(false)
    val remoteError = mutableStateOf("")
    /** 源超时后自动切源时的提示（如“影子资源超时，已自动切换到暴风资源”），成功后仍保留一次 */
    val remoteNotice = mutableStateOf("")
    /** v1.0.66：py 蜘蛛最近一次取数记录（见 pybridge.last_fetch_info）——
     * 蜘蛛分类返回 0 条时，首页空态与“测试”文案据此显示诊断；非空才有值。 */
    val spiderFetchInfo = mutableStateOf("")
    /** 全站搜索：按源分组的结果（v1.0.4） */
    data class SearchGroup(
        val sourceName: String,
        val videos: List<Video>,
        val error: String = "",
        // v1.0.101：稳定源身份（LazyColumn key 用）——同名源分组
        // 以前 key 重复闪退。只含哈希，不含 userinfo。
        val sourceId: String = "",
    )
    val searchGroups = mutableStateListOf<SearchGroup>()
    val searchLoading = mutableStateOf(false)
    val searchDone = mutableStateOf(false)
    val currentSource = mutableStateOf<VideoSource?>(null)
    val remoteCats = mutableStateListOf<MacCms.MacCategory>()
    /** 当前源的分类拉取失败时为 true，发现页显示默认分类并明确标注是回退 */
    val remoteCatsFallback = mutableStateOf(false)
    val remotePage = mutableIntStateOf(1)
    val remotePageCount = mutableIntStateOf(1)
    /**
     * v1.0.43 P2-22（JsEngine pageCount 接线）：JS 蜘蛛源不再伪造
     * pageCount（恒为当前页），本页是否满由最近一次拉页决定——满页
     * 也算有下一页，否则 JS 源的翻页按钮会被修没。非蜘蛛分支拉页时
     * loadBrowse 开头清掉。
     */
    val lastSpiderPageFull = mutableStateOf(false)
    val remoteTypeId = mutableStateOf("")
    /**
     * v1.0.9 上滑提速：翻页（第 2 页起）加载中单独的状态，供列表底部脚
     * 显示“正在加载更多…”；第 1 页加载仍走 remoteLoading（整页转圈）。
     * hasMoreBrowsePages：源站还有下一页可拉（remotePage < pageCount，
     * 网站类型 pageCount=1 恒为 false）。
     */
    val remoteLoadingMore = mutableStateOf(false)
    private var prefetchInFlight = false
    private var lastPrefetchKey = ""

    fun hasMoreBrowsePages(): Boolean =
        remoteVideos.isNotEmpty() && (remotePage.intValue < remotePageCount.intValue || lastSpiderPageFull.value)

    /**
     * v1.0.9 后台预取下一页：用户还没滑到底就先把下一页拉下来，等滑到
     * 底时直接显示，不用在底边等网络。静默拉（不碰 remoteLoading /
     * remoteError，不闪整页转圈），失败也静默——正常翻页路径会重试。
     * 同一页只预取一次；在途时不重复发。
     */
    fun prefetchNextBrowsePage() {
        val src = currentSource.value ?: displaySource() ?: return
        if (remoteLoading.value || remoteLoadingMore.value || prefetchInFlight) return
        if (!hasMoreBrowsePages()) return
        val next = remotePage.intValue + 1
        val key = "${src.api}|${remoteTypeId.value}|$next"
        if (key == lastPrefetchKey) return
        lastPrefetchKey = key
        prefetchInFlight = true
        loadBrowse(src, remoteTypeId.value, next, silent = true)
    }
    /** 解析入库/自定义网站的临时影片（不在 DEMO_VIDEOS 里） */
    val tempVideos = mutableStateMapOf<String, Video>()
    /**
     * v1.0.43 P1-4（总负责人收尾）：tempVideos 的插入顺序队列——
     * mutableStateMapOf 迭代是哈希序不是插入序，keys.firstOrNull()
     * 拿到的不是最旧，LRU 淘汰会错杀。淘汰顺序以本队列为准；
     * setTempVideo 开头先 retainAll 对齐（map 被别处直接 clear 或
     * 改名后队列会过期，对不上的条目直接丢掉）。
     */
    private val tempVideoOrder = ArrayDeque<String>()
    /**
     * v1.0.6 parses 解析接口（TVBox 做法）：用户在我的 > 视频源 > 解析接口里
     * 自己加，或用 TVBox 格式 JSON 导入（parses 数组会存进来）。默认是空的——
     * 公开解析接口存活按周算，内置写死的就是写死链，不编造具体接口域名。
     */
    val parses = mutableStateListOf<MacCms.ParseEndpoint>()
    /**
     * v1.0.86：配置顶层 flags（vipParseFlags）——playerContent 第三参
     * 传的就是它（TVBoxOS ApiConfig.getVipParseFlags / FongMi
     * VodConfig.getFlags 都读顶层 flags）。v1.0.85 误用解析接口
     * ext.flag 并集，蜘蛛拿到错误 flag 集合后返回形态全变，是
     * “以前能解析现在不行”的回归点之一。导入时合并持久化；
     * 老用户重导入一次配置即可补齐，未补齐前为空表（恢复
     * v1.0.85 前的传参行为）。
     */
    internal var vipFlags: List<String> = emptyList()

    /**
     * v1.0.98：配置 rules 嗅探规则——此前只解析计数、从不使用，
     * 嗅探拿不到配置作者写的 include/filter。导入时合并持久化
     * 并同步给 WebViewSniffer.rules；老用户重导入一次配置补齐。
     */
    internal var sniffRules: List<BoxRule> = emptyList()

    internal fun sniffRulesToJson(rules: List<BoxRule>): String {
        val arr = JSONArray()
        rules.forEach { r ->
            arr.put(
                JSONObject().put("host", r.host)
                    .put("rule", JSONArray(r.rules))
                    .put("filter", JSONArray(r.filters))
                    .put("kind", r.kind),
            )
        }
        return arr.toString()
    }

    internal fun sniffRulesFromJson(raw: String): List<BoxRule> = try {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val host = o.optString("host", "").trim()
            if (host.isEmpty()) return@mapNotNull null
            fun strs(key: String): List<String> {
                val a = o.optJSONArray(key) ?: return emptyList()
                return (0 until a.length()).mapNotNull {
                    a.optString(it, "").trim().takeIf { s -> s.isNotEmpty() }
                }
            }
            BoxRule(
                host, strs("rule"), strs("filter"),
                o.optString("kind", BoxRule.KIND_SNIFF)
                    .takeIf { it == BoxRule.KIND_PURIFY } ?: BoxRule.KIND_SNIFF,
            )
        }
    } catch (_: Exception) {
        emptyList()
    }

    private fun saveSniffRules() {
        prefs.edit().putString("sniff_rules", sniffRulesToJson(sniffRules)).apply()
        syncSnifferRules()
    }

    /** v1.0.101：只有 sniff 类喂嗅探器；purify（去广）类不混入。 */
    internal fun syncSnifferRules() {
        WebViewSniffer.rules = sniffRules.filter { it.kind == BoxRule.KIND_SNIFF }
    }

    /** v1.0.101：去广净化规则（M3u8Purify 消费接口，主代理接线）。 */
    fun purifyRules(): List<BoxRule> =
        sniffRules.filter { it.kind == BoxRule.KIND_PURIFY }
    /** v1.0.11：TVBox lives 解析结果（组 + 频道），本 App 暂无直播播放页，只存不画 */
    val liveGroups = mutableStateListOf<BoxLiveGroup>()
    /** v1.0.7 片库显示源：用户在我的 > 视频源里自选哪个源拉首页/片库列表，存 api； */
    val displaySourceApi = mutableStateOf("")

    /** v1.0.12 蜘蛛 jar 状态（按站 key 存）：jar 下载/校验/加载的结果，
     * 源列表里蜘蛛站旁边显示，人话见 SpiderJarLoader.statusText。 */
    val spiderStatus = mutableStateMapOf<String, SpiderJarLoader.JarStatus>()
    /** v1.0.12 直播：已拉取解析的真频道（扁平，按组顺序）与组名列表。 */
    val liveChannels = mutableStateListOf<LivePlaylist.LiveChannel>()
    val liveGroupNames = mutableStateListOf<String>()
    val liveLoading = mutableStateOf(false)
    val liveError = mutableStateOf("")
    /** 每组播放列表拉取失败的原因（组名 → 原因），直播页里组名旁显示。 */
    val liveGroupErrors = mutableStateMapOf<String, String>()
    /** v1.0.30：拉取失败的分组任务（组名 → 任务），直播页失败行点按
     * 只重拉该组用；该组重拉成功后清掉。internal：LivePlaylistJob
     * 是 internal 类型，不能暴露给 public 属性。 */
    internal val liveFailedJobs = mutableStateMapOf<String, LivePlaylistJob>()
    // v1.0.43 P2-0：liveRetryingGroup 已删（只供已删的 retryLiveGroup 用）。
    /** 上次看的直播频道（v1.0.43 P2-7 起存结构化 JSON {"group","name","url"}，
     * 旧 ‖ 格式读到时一次性迁移；直播页顶部“继续观看”）。 */
    val lastLiveChannel = mutableStateOf("")
    // v1052 part3 D-6：liveNotice 已删（只写不读；Screens.kt:1258 的清零
    // 那一行由总负责人后续处理）。
    /** v1.0.27：后台验活进度（“正在验活 120/340…”），直播页显示；
     * 为空表示没有验活在跑。验活是后台任务，不堵导入、不堵列表。 */
    val liveProbeProgress = mutableStateOf("")
    /** v1.0.27：当前后台验活任务（新验活开始时取消旧的）。 */
    private var liveProbeJob: Job? = null
    /** v1052 part3 P2-01：直播拉取进行中时攒下的待处理重拉请求
     *（force, probe 合并，只跑一轮）；本轮收尾时消费。 */
    private var pendingLiveReload: Pair<Boolean, Boolean>? = null
    /** v1052 part3 P1-01：验活世代号——cancelLiveProbe 与每次
     * startLiveProbeFilter 都 +1；收尾提交前校验，旧世代直接丢弃。 */
    private var liveProbeGeneration = 0
    // v1.0.101：直播拉取世代——备份还原/重拉时递增，在途旧拉取
    // 的收尾不再往新列表里写、也不再落旧缓存。
    @Volatile
    private var liveLoadGeneration = 0
    // v1.0.101：EPG 地址版本号——直播列表拉回后递增，liveEpgUrls()
    // 读它进快照，直播页 derivedStateOf 才会重算 x-tvg-url。
    val epgUrlsVersion = mutableIntStateOf(0)
    internal fun bumpEpgUrlsVersion() {
        epgUrlsVersion.intValue++
    }
    // v1.0.101：历史写盘世代——还原后旧写盘任务不再覆盖新历史。
    @Volatile
    private var historyWriteGeneration = 0
    /** v1052 part3 P2-11：上次加载直播分组时顶层 JSON 是否已损坏；
     * 为真时下次 saveLiveGroups() 先把损坏原串备份到
     * lives.corrupt.<时间戳> 再写。liveGroupsCorruptBackedUp 保证
     * 同一进程里只备一次。 */
    internal var liveGroupsLoadFailed = false
    private var liveGroupsCorruptBackedUp = false
    // v1.0.15 阶段 7：最后一次看的影片 id（首页“继续观看”大卡用）。
    // v1.0.43 P0-6：不再单独持久化（prefs 键 last_watched_id 已废弃，
    // 旧值不再读、也不再写），改为从 history 派生（watchedAtMs 最大者，
    // 见 deriveLastWatchedId / refreshLastWatchedId）；每次 history 变更
    // 后重算。MutableState<String> 本身与 .value 读法不变。
    val lastWatchedId = mutableStateOf("")

    /** v1.0.43 P1-3：历史写盘节流——上次已持久化快照（JSON 文本），同一
     * 位置重复保存（ON_PAUSE + onDispose 各存一次）时第二遍直接跳过，
     * 不写两遍；与 lastHistoryPersistMs / historyPersistJob 配合做
     * 10 秒节流。IO 线程写，读它只做字符串比较。 */
    @Volatile
    private var lastPersistedHistoryJson: String? = null
    @Volatile
    private var lastHistoryPersistMs: Long = 0L
    private var historyPersistJob: Job? = null
    /** v1.0.43 P1-3：断点保存的写盘节流间隔（10 秒）。 */
    internal const val HISTORY_PERSIST_THROTTLE_MS = 10_000L
    /** v1052 part7 P1-01：历史条数上限（只留最近 500 条，按 watchedAtMs
     * 淘汰最旧；500 条约 100–150KB，onStop 落盘不再随使用时间恶化）。 */
    internal const val HISTORY_MAX_SIZE = 500
    /** v1052 part7 P1-01：单调时钟（节流/搜索计时用；JVM 单测里
     * SystemClock 是 stub，兜底回壁钟，与 PlaybackSpeedMeter 同款）。 */
    internal fun monotonicNowMs(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: Exception) {
        System.currentTimeMillis()
    }
    /** v1.0.43 P1-4：tempVideos 的 LRU 上限（200 条，超了淘汰最旧）。 */
    internal const val TEMP_VIDEOS_MAX_SIZE = 200

    /** v1.0.43 P0-6：按当前 history 重算 lastWatchedId（派生值）。 */
    private fun refreshLastWatchedId() {
        lastWatchedId.value = deriveLastWatchedId(history)
    }

    private var spiderField = ""
    private var spiderBaseUrl = ""
    /** v1.0.25：搜索代号守卫 + 父任务——新搜索开始时先取消旧搜索的
     * 父任务（各源子协程一起停，不再白跑 9 秒超时），代号守卫是
     * 第二道防线（已跑出的旧结果到 addGroup 时再拦一道）。 */
    private val searchGeneration = SearchGeneration()
    private var searchJob: Job? = null
    /**
     * v1.0.33：浏览代号守卫 + 任务（报告 §3 第 7 件：请求去重/取消，
     * 抄 FongMi ViewModelTaskRunner 的做法）——loadBrowse 以前每次
     * scope.launch 不取消上一轮，切分类快时多轮竞跑、旧响应可能覆盖
     * 新分类。现在新加载取消旧任务，代号守卫是第二道防线（阻塞式
     * 网络调用不响应取消、回来后仍可能写状态，见 loadBrowse 里的
     * isCurrent 检查）。
     */
    private val browseGeneration = SearchGeneration()
    private var browseJob: Job? = null
    /** v1.0.71 S2：在途海报预取任务——切源/切分类时随 loadBrowse 入口取消。 */
    private var posterPrefetchJob: Job? = null
    /**
     * v1.0.33：跨源同名聚合（搜索去重）——归一化片名 → 另有几个源也有
     * 同名片（先出现者胜，其余源的同名片不重复列，只计个数；搜索页
     * 卡片下标“另有 N 个源”）。每轮搜索开始时清空，只记本轮的。
     * key 是归一化片名（MacCms.normalizeTitle），UI 按同一规则查。
     */
    val searchMerged = mutableStateMapOf<String, Int>()
    private val searchSeenTitles = mutableSetOf<String>()
    /** v1.0.33：蜘蛛搜索会话缓存（同词重搜不重复跑全源；MacCMS 那路
     * 已有 MacCms.search 的内存缓存，蜘蛛这路以前没有）。 */
    private val spiderSearchCache = SearchSessionCache<List<Video>>(MacCms.SEARCH_TTL_MS)
    private var lastImportSummary = ""
    /** v1.0.15 阶段 1：最近一次导入的汇总报告（导入结果页展示，逐站状态）。 */
    val lastImportReport = mutableStateOf<ImportReport?>(null)
    /** v1.0.47 P1-14：当次导入里后台验活已剔除的不可播频道数——
     * executeImportActions 开头清零，验活完成回调（见
     * accumulateLiveSkipped）累加并刷新 lastImportReport。 */
    private var importLiveSkipped = 0
    /** v1052 part3 P2-03：导入世代号——每次导入 +1；上一轮验活的
     * onDone 回调只认当前世代，串到新一轮的剔除数直接丢弃。 */
    private var importProbeGeneration = 0

    /** v1.0.47 P1-14：一次后台验活完成，把剔除数累加进当次导入报告
     *（startLiveProbeFilter 的 onDone 回调用；主线程调，见调用处）。
     * v1052 part3 P2-03：generation 与当前导入世代不一致时直接丢弃
     *（上一轮验活在新导入清零后、取消前完成的那一拍）。 */
    internal fun accumulateLiveSkipped(removed: Int, generation: Int = importProbeGeneration) {
        if (removed <= 0) return
        if (generation != importProbeGeneration) return
        importLiveSkipped += removed
        lastImportReport.value = lastImportReport.value?.copy(liveSkipped = importLiveSkipped)
    }
    private val spiderCatsCache = mutableMapOf<String, List<MacCms.MacCategory>>()
    // v1.0.27：蜘蛛站 homeContent(true) 原始 JSON（按站缓存，与分类共用一次调用）。
    private val spiderHomeJsonCache = mutableMapOf<String, String>()
    // v1.0.27：蜘蛛站 drpy 筛选定义（homeContent 里的 filters，按站缓存）。
    private val spiderFiltersCache = mutableMapOf<String, Map<String, List<DrpyFilterGroup>>>()
    /** v1.0.27：当前片库源的筛选组（UI 订阅；key 是分类 tid，'*' 通配全部类）。 */
    val spiderFilterGroups = mutableStateOf<Map<String, List<DrpyFilterGroup>>>(emptyMap())
    /** v1.0.27：当前生效的筛选 extend（key → 值；空值 = “全部”，照常进
     * map——expandUrlTemplate 只有进 map 的键才替换 fy<key>，不进 map
     * 的键会把 fy<key> 原样留在地址里）。 */
    val spiderExtend = mutableStateOf<Map<String, String>>(emptyMap())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * v1.0.27：UI（快照）状态写操作走的 dispatcher——生产上就是
     * Dispatchers.Main；JVM 单测没有 Main Looper，测导入/验活管线时
     * 可换成 Dispatchers.Unconfined（见 LiveImportTest）。只影响
     * “回主线程写状态”这一步，不影响网络/探针跑在哪个线程。
     */
    @Volatile
    internal var uiDispatcher: CoroutineDispatcher = Dispatchers.Main

    private lateinit var prefs: SharedPreferences
    private var appCtx: Context? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        prefs = ctx.getSharedPreferences("video_app", Context.MODE_PRIVATE)
        sources.clear()
        sources.addAll(loadSources())
        parses.clear()
        parses.addAll(loadParses())
        vipFlags = try {
            val arr = JSONArray(prefs.getString("vip_flags", "[]") ?: "[]")
            (0 until arr.length()).mapNotNull {
                arr.optString(it, "").trim().takeIf { f -> f.isNotEmpty() }
            }.distinct()
        } catch (_: Exception) {
            emptyList()
        }
        // v1.0.98：rules 嗅探规则读回并同步给嗅探器。
        sniffRules = sniffRulesFromJson(prefs.getString("sniff_rules", "[]") ?: "[]")
        syncSnifferRules()
        // v1.0.27：直播分组读回（之前从不持久化，进程重启就丢，见 saveLiveGroups）。
        liveGroups.clear()
        liveGroups.addAll(loadLiveGroups())
        // v1.0.85：直播频道缓存读回——进直播页只显示缓存、不自动刷新
        // （用户：除了第一次添加，后面手动刷新才刷）。缓存为空且有
        // 直播组时，直播页 effect 才自动拉一次（首次/升级后第一次）。
        liveChannels.clear()
        liveGroupNames.clear()
        if (liveGroups.isNotEmpty()) {
            val cached = loadLiveChannelsCache()
            liveChannels.addAll(cached)
            cached.forEach { ch ->
                if (ch.group.isNotEmpty() && ch.group !in liveGroupNames) {
                    liveGroupNames.add(ch.group)
                }
            }
        }
        displaySourceApi.value = prefs.getString("display_source_api", "") ?: ""
        // v1.0.12：蜘蛛 jar 地址 + 配置地址持久化（导入时存），供蜘蛛加载用；
        // 蜘蛛基类要 Application Context，启动时就初始化（见 SpiderJarLoader）。
        spiderField = prefs.getString("spider_field", "") ?: ""
        spiderBaseUrl = prefs.getString("spider_base_url", "") ?: ""
        lastLiveChannel.value = prefs.getString("last_live_channel", "") ?: ""
        // v1.0.43 P0-6：last_watched_id 不再单独持久化/读取，lastWatchedId
        // 改为从 history 派生（见 init 末尾的 refreshLastWatchedId）。
        // v1.0.13 第 7 点：快线路记忆（源 api → 线路名），换线路成功后记下，
        // 下次自动换源优先试这条。启动时从 prefs 读回。
        fastLines.clear()
        try {
            val f = JSONObject(prefs.getString("fast_lines", "{}") ?: "{}")
            f.keys().forEach { k -> fastLines[k] = f.optString(k, "") }
            val h = JSONObject(prefs.getString("source_health", "{}") ?: "{}")
            synchronized(healthLock) {
                h.keys().forEach { k -> sourceHealth[k] = clampSourceHealth(h.optInt(k, 0)) }
            }
        } catch (_: Exception) {
        }
        SpiderJarLoader.ensureRuntime(ctx.applicationContext)
        // v1.0.28：EPG 落盘缓存目录（抄 FongMi：md5(地址) + ".xml" 存 filesDir/epg）。
        try { EpgCache.init(File(ctx.filesDir, "epg")) } catch (_: Exception) {}
        // v1.0.25：探针结果缓存（filesDir/live/probe_cache.json）启动时读回。
        LiveProbeCache.init(File(ctx.applicationContext.filesDir, "live"))
        // v1.0.44 旧直播缓存清理：filesDir/live/ 里旧 hashCode 命名的缓存
        // 文件（十进制数字名）v1.0.43 起不再被读；启动时后台删一次，只删
        // 旧名文件（新 stableHash16 名 16 位 hex，正则限 10 位数字，不会
        // 误伤），失败静默，不影响启动；只删缓存文件，不碰用户数据。
        scope.launch(Dispatchers.IO) {
            try {
                cleanupLegacyLiveCacheFiles(File(ctx.applicationContext.filesDir, "live"))
            } catch (_: Exception) {
            }
        }
        restoreCachedBrowse()
        favorites.clear()
        // v1.0.43 P0-5：收藏 id 同款迁移（能迁的迁，不能迁的原样保留）；
        // 迁了就写回 prefs，favMeta 的 key 跟着一起迁。
        val migratedFavs = migrateFavIds(
            (prefs.getStringSet("favs", emptySet()) ?: emptySet()).toList(),
            sources.toList(),
        )
        favorites.addAll(migratedFavs)
        favMeta.clear()
        favMeta.putAll(favMetaFromJson(prefs.getString("fav_meta", "{}") ?: "{}"))
        val migratedMeta = LinkedHashMap<String, FavMeta>()
        favMeta.forEach { (id, m) ->
            val nid = migrateVideoId(id, sources.toList())
            if (nid !in migratedMeta) migratedMeta[nid] = m
        }
        if (migratedMeta.keys.toSet() != favMeta.keys.toSet()) {
            favMeta.clear()
            favMeta.putAll(migratedMeta)
            persistFavMeta()
        }
        // v1.0.43 P0-5：!= 右侧不给期望类型时 elvis 里的 emptySet()
        // 推不出类型参数，先取出来显式定型再比较。
        val storedFavs: Set<String> = prefs.getStringSet("favs", emptySet()) ?: emptySet()
        if (migratedFavs.toSet() != storedFavs) {
            prefs.edit().putStringSet("favs", migratedFavs.toSet()).apply()
        }
        // v1.0.24：搜索历史读回（坏格式按空算，不抛异常）。
        searchHistory.clear()
        searchHistory.addAll(
            (prefs.getString("search_history", "") ?: "").split("\n")
                .map { it.trim() }.filter { it.isNotEmpty() }.take(10),
        )
        history.clear()
        history.putAll(loadHistoryMap())
        // v1.0.43 P0-6：lastWatchedId 从刚读回的 history 派生。
        refreshLastWatchedId()
        refreshCacheSize()
    }

    /** 读回已存观看历史（init 与备份还原共用；格式坏了返回空，不抛异常）。
     * v1.0.43 P0-5：读回时做 id 迁移（旧 mac key 按源名找源迁到新 key；
     * 旧 web/live/parse key 无法还原链接，原样保留、标记不可播，见
     * isLegacyUnplayableId）；迁了就把新形态写回 prefs，下次启动不再重复迁。 */
    private fun loadHistoryMap(): Map<String, HistoryEntry> {
        // v1.0.47 P0-2：逐条容错解析（见 parseHistoryJson）——坏条目只
        // 跳过该条并记一行日志，好条目全部保留，不再整表作废。
        val out = parseHistoryJson(prefs.getString("history", "{}") ?: "{}") { k ->
            Log.w("Repo", "历史条目格式坏，已跳过：$k")
        }.toMutableMap()
        val migrated = migrateHistoryIds(out, sources.toList())
        // v1052 part7 P1-01：读回即按上限修剪（旧数据超 500 条时只留最近
        // 的，修剪后写回，下次启动不再重复修）。
        val trimmed = pruneHistoryToLimit(migrated)
        if (trimmed.keys.toSet() != out.keys.toSet()) {
            writeHistoryJson(trimmed)
        }
        return trimmed
    }

    /** v1.0.43 P0-5/P1-3：把一份 history 快照写盘（IO 线程做 JSON 构建；
     * 与已持久化快照相同就跳过，不重复写盘）。persistHistory 的写盘本体。 */
    private fun writeHistoryJson(snapshot: Map<String, HistoryEntry>) {
        if (!::prefs.isInitialized) return
        // v1.0.101 P0：捕获世代——备份还原递增后，还原前排队的
        // 旧历史快照在 IO 线程收尾时直接丢弃，不覆盖还原结果。
        val gen = historyWriteGeneration
        // v1052 part7 P1-01：写盘前按上限修剪（防旧快照超限时全量重写越写越大）。
        val pruned = pruneHistoryToLimit(snapshot)
        scope.launch(Dispatchers.IO) {
            if (gen != historyWriteGeneration) return@launch
            val root = JSONObject()
            pruned.values.forEach { root.put(it.videoId, historyEntryToJson(it)) }
            val json = root.toString()
            if (json == lastPersistedHistoryJson) return@launch
            lastPersistedHistoryJson = json
            // v1052 part3 P2-13：节流时间戳改单调时钟（与
            // persistHistoryThrottled 的比较口径一致）。
            lastHistoryPersistMs = monotonicNowMs()
            if (gen != historyWriteGeneration) return@launch
            try {
                prefs.edit().putString("history", json).apply()
            } catch (_: Exception) {
            }
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return "%.1f KB".format(kb)
        val mb = kb / 1024.0
        if (mb < 1024) return "%.1f MB".format(mb)
        return "%.2f GB".format(mb / 1024.0)
    }

    /** 现算两套磁盘缓存（Coil + Exo）记账大小之和，刷新显示
     * v1052 part7 P2-11：不走全目录 walk，改调 diskCachesSizeBytes
     *（Coil DiskCache.size + Exo SimpleCache.cacheSpace）。 */
    fun refreshCacheSize() {
        scope.launch(Dispatchers.IO) {
            // v1.0.116 统计口径统一：总大小=分类明细之和（模块+
            // 海报+解析+磁力），不再只算 Coil+Exo 与明细对不上。
            val bytes = cacheBreakdown().sumOf { it.bytes }
            withContext(Dispatchers.Main) {
                cacheSizeText.value = "缓存大小：${formatBytes(bytes)}"
            }
        }
    }

    /** v1.0.69：海报失败最近 100 条（内存环形缓冲，见 PosterErrorRing；
     * 暂不落盘/导出——没有现成的海报诊断入口可接，只留内存缓冲 +
     * posterErrorRecords() 供后续诊断视图读；失败原因分布仍未钉死，
     * 须靠这份缓冲 + logcat 抓（见 NOTES §62）。 */
    private val posterErrorRing = PosterErrorRing()

    /** v1.0.69：最近海报失败记录快照（按时间先后，旧→新）。 */
    fun posterErrorRecords(): List<PosterErrorRecord> = posterErrorRing.snapshot()

    /** v1.0.29 海报回归：失败记错误日志（logcat，地址 + 状态码/异常），
     * 不要静默灰块。v1.0.33：文件那份（filesDir/poster_errors.txt）已删——
     * 它只被“导出闪退记录”消费，导出功能随“导出日志”一起移除后不再有
     * 读者；logcat 这份保留（排障仍看得到）。
     * v1.0.69：每次失败都记（带 Referer 档位与是否最终失败），另进内存
     * 环形缓冲（最近 100 条）；Coil 的 onError 回调跑在主线程，这里只
     * 记一行日志 + 一次入队，不做重活。 */
    fun recordPosterError(url: String, t: Throwable, refererAttempt: Int = 0, isFinal: Boolean = true) {
        val error = CrashLog.posterErrorText(t)
        Log.e("Poster", "海报加载失败 ${CrashLog.sanitizeUrlForLog(url)} $error refererAttempt=$refererAttempt final=$isFinal")
        posterErrorRing.add(posterErrorRecord(url, t, refererAttempt, isFinal))
    }

    /** v1.0.112 缓存分类：必要（jar/Node源包/蜘蛛脚本默认保留）与
     * 非必要（海报/解析/磁力分片可清，开关控制写入）。 */
    data class CacheCategory(val id: String, val label: String, val bytes: Long, val essential: Boolean)

    private fun dirBytes(dir: File?): Long {
        if (dir == null || !dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    fun cacheBreakdown(): List<CacheCategory> {
        val ctx = appCtx ?: return emptyList()
        return listOf(
            // v1.0.112 简化：jar/Node源包/蜘蛛脚本合并为模块缓存一类。
            CacheCategory("module", "模块缓存", dirBytes(File(ctx.filesDir, "spider")) +
                dirBytes(File(ctx.filesDir, "node")) + dirBytes(File(ctx.filesDir, "imported-drpy")) +
                dirBytes(File(ctx.filesDir, "imported-py")) + dirBytes(File(ctx.filesDir, "js-store")), true),
            CacheCategory("poster", "海报", dirBytes(File(ctx.cacheDir, "coil")), false),
            CacheCategory("parse", "解析", dirBytes(File(ctx.cacheDir, "http_cache")) +
                dirBytes(File(ctx.cacheDir, "exo_cache")), false),
            CacheCategory("bt", "磁力分片", dirBytes(File(ctx.cacheDir, "bt")), false),
        )
    }

    fun clearCacheCategory(id: String) {
        scope.launch(Dispatchers.IO) {
            val ctx = appCtx ?: return@launch
            val dirs = when (id) {
                "module" -> listOf(File(ctx.filesDir, "spider"), File(ctx.filesDir, "node"),
                    File(ctx.filesDir, "imported-drpy"), File(ctx.filesDir, "imported-py"), File(ctx.filesDir, "js-store"))
                "poster" -> listOf(File(ctx.cacheDir, "coil"))
                "parse" -> listOf(File(ctx.cacheDir, "http_cache"), File(ctx.cacheDir, "exo_cache"))
                "bt" -> listOf(File(ctx.cacheDir, "bt"))
                else -> emptyList()
            }
            if (id == "poster") try { coil.Coil.imageLoader(ctx).diskCache?.clear() } catch (_: Exception) {}
            dirs.forEach { try { it.deleteRecursively() } catch (_: Exception) {} }
            refreshCacheSize()
        }
    }

    /** 清缓存：先清 Coil 磁盘缓存，再删缓存目录下其余文件，清完重新现算并刷新显示
     * v1052 part7 P2-11：清前/清后大小改调 diskCachesSizeBytes 记账（Coil + Exo）。 */
    /** v1.0.116：一键清理白名单（纯函数）——只清非必要分类目录，
     * cacheDir 里其他内容（更新包/Guard 临时/WebView 等）不整删。 */
    internal fun clearableCacheDirNames(): List<String> =
        listOf("coil", "http_cache", "exo_cache", "bt")

    fun clearCache() {
        scope.launch(Dispatchers.IO) {
            val ctx = appCtx
            val before = cacheBreakdown().filter { !it.essential }.sumOf { it.bytes }
            try {
                if (ctx != null) coil.Coil.imageLoader(ctx).diskCache?.clear()
            } catch (_: Exception) {
            }
            try {
                if (ctx != null) clearableCacheDirNames().forEach { name ->
                    try { File(ctx.cacheDir, name).deleteRecursively() } catch (_: Exception) {}
                }
            } catch (_: Exception) {
            }
            val afterBreakdown = cacheBreakdown()
            val after = afterBreakdown.sumOf { it.bytes }
            val afterNonEssential = afterBreakdown.filter { !it.essential }.sumOf { it.bytes }
            val freed = (before - afterNonEssential).coerceAtLeast(0L)
            withContext(Dispatchers.Main) {
                cacheSizeText.value = "缓存大小：${formatBytes(after)}"
                importedInfo.value = "已清理 ${formatBytes(freed)} 缓存"
            }
        }
    }

    private fun loadSources(): List<VideoSource> {
        // v1.0.15 阶段 1：出厂空壳——没有已存源就返回空，不再回退内置源。
        val raw = prefs.getString("sources", null) ?: return emptyList()
        if (raw.trim() == "[]") return emptyList() // 用户亲手删空了，保持为空
        // v1.0.47 P0-1：逐条容错解析见 parseSourcesJson。
        return parseSourcesJson(raw)
    }

    private fun loadParses(): List<MacCms.ParseEndpoint> {
        val raw = prefs.getString("parses", null) ?: return emptyList()
        // v1.0.47 P0-1：逐条容错解析见 parseParsesJson。
        return parseParsesJson(raw)
    }

    private fun saveParses() {
        val arr = JSONArray()
        parses.forEach {
            val o = JSONObject().put("name", it.name).put("url", it.url).put("type", it.type)
            val flagsArr = JSONArray()
            it.flags.forEach { f -> flagsArr.put(f) }
            o.put("flags", flagsArr)
            // v1.0.86：ext.header/click 一起持久化，重启不丢。
            if (it.header.isNotEmpty()) o.put("header", JSONObject(it.header))
            if (it.click.isNotEmpty()) o.put("click", it.click)
            arr.put(o)
        }
        prefs.edit().putString("parses", arr.toString()).apply()
    }

    private fun saveVipFlags() {
        prefs.edit().putString("vip_flags", JSONArray(vipFlags).toString()).apply()
    }

    /** 加解析接口：只要 http(s) 地址，按地址去重；返回 false 表示地址无效或已存在 */
    fun addParse(name: String, url: String): Boolean {
        val u = url.trim()
        if ((!u.startsWith("http://") && !u.startsWith("https://")) ||
            !PageParser.validRemoteUrl(u) || parses.any { it.url == u }
        ) return false
        parses.add(MacCms.ParseEndpoint(name.trim().ifEmpty { u }, u))
        saveParses()
        return true
    }

    fun removeParse(ep: MacCms.ParseEndpoint) {
        parses.removeAll { it.url == ep.url }
        saveParses()
    }

    /**
     * v1.0.7 片库显示源：用户在我的 > 视频源里改选任一源（含自加源），
     * 选完立即生效并持久化（重启不丢）。首页/片库不再写死 sources[0]，
     * 一律走 displaySource()。v1.0.15：出厂空壳，没有已存的显示源时取
     * 第一个已启用的源，没有源返回 null（首页显示空状态）。
     */
    fun displaySource(): VideoSource? = pickDisplaySource(sources.toList(), displaySourceApi.value)

    /**
     * v1.0.32：显示源回退（纯函数，可单测）——已存 api 的源还在就用它，
     * 没了（多选删掉了显示源）回退到第一个已启用的源，再没有回退到
     * 第一个源；空列表返回 null（首页显示空状态）。
     */
    internal fun pickDisplaySource(all: List<VideoSource>, savedApi: String): VideoSource? {
        if (savedApi.isNotEmpty()) {
            all.firstOrNull { it.api == savedApi }?.let { return it }
        }
        return all.firstOrNull { it.enabled } ?: all.firstOrNull()
    }

    /**
     * v1.0.32 多选删除（纯函数，可单测）：从列表里去掉指定 api 的视频源，
     * 其余原样、顺序不变；空集合等于没删。供 removeSources 与单测共用
     * （Repo 本身要 SharedPreferences，不进 JVM 单测，见 SourceRenameTest
     * 的惯例——删的逻辑在纯函数里测，真机只验 UI 与写盘）。
     */
    internal fun filterOutSources(all: List<VideoSource>, apisToRemove: Set<String>): List<VideoSource> =
        all.filter { it.api !in apisToRemove }

    /** 同上：去掉指定组名的直播分组。 */
    internal fun filterOutLiveGroups(all: List<BoxLiveGroup>, namesToRemove: Set<String>): List<BoxLiveGroup> =
        all.filter { it.name !in namesToRemove }

    /**
     * v1.0.32 多选删除确认文案（纯函数，可单测）：列出待删名字，超 10 个
     * 截断写“等 N 个”；空列表返回空串（调用方不弹框）。
     */
    internal fun multiDeleteConfirmText(kindLabel: String, names: List<String>): String {
        if (names.isEmpty()) return ""
        return "确定删除以下 ${names.size} 个$kindLabel 吗？删除后需要重新添加。\n\n" +
            names.take(10).joinToString("\n") { "· $it" } +
            if (names.size > 10) "\n等 ${names.size} 个" else ""
    }

    fun setDisplaySource(api: String) {
        displaySourceApi.value = api
        prefs.edit().putString("display_source_api", api).apply()
        // v1.0.43 P1-4：换显示源时清掉 tempVideos——旧源的详情缓存与新源
        // 无关，留着会被 videoByIdOrNull 影子命中。
        tempVideos.clear()
        tempVideoOrder.clear()
        val src = sources.firstOrNull { it.api == api } ?: return
        loadBrowse(src, "", 1)
    }

    /**
     * v1.0.7 启动缓存优先（流畅）：上次成功拉到的第 1 页列表（标题/海报/评分等）
     * 存一份在 SharedPreferences，启动先显示缓存、再在后台拉新；新列表一到就
     * 替换缓存。只存第 1 页 20 条，体积小；缓存本身不决定“有没有更多页”，
     * remotePageCount 先给 2（允许继续拉第 2 页），真值由拉新后回填。
     */
    private fun saveCachedBrowse(
        videos: List<Video>,
        sourceApi: String = currentSource.value?.api ?: displaySourceApi.value,
    ) {
        try {
            prefs.edit()
                .putString("browse_cache", browseCacheToJson(videos, sourceApi))
                .apply()
        } catch (_: Exception) {
        }
    }

    private fun restoreCachedBrowse() {
        try {
            val raw = prefs.getString("browse_cache", null) ?: return
            // v1.0.101：缓存带源身份——与当前显示源不一致就不上屏
            // （换源/还原后旧源首页不再冒充）；旧格式无身份照常显示
            // 一次，下次保存即带身份。
            val (cacheApi, list) = parseBrowseCacheWithSource(raw)
            if (cacheApi.isNotEmpty()) {
                val displayApi = displaySource()?.api ?: displaySourceApi.value
                if (displayApi.isNotEmpty() && cacheApi != displayApi) return
            }
            if (list.isNotEmpty()) {
                remoteVideos.clear()
                remoteVideos.addAll(list)
                remotePage.intValue = 1
                remotePageCount.intValue = 2
            }
        } catch (_: Exception) {
        }
    }

    private fun saveSources() {
        // v1.0.89：JVM 单测不走 init、prefs 未初始化时跳过写盘
        // （与 saveLiveChannelsCache 等同款守卫）。
        if (!::prefs.isInitialized) return
        val arr = JSONArray()
        sources.forEach {
            arr.put(
                JSONObject().put("name", it.name).put("api", it.api).put("type", it.type)
                    .put("cats", JSONArray(it.cats)).put("searchTpl", it.searchTpl)
                    .put("key", it.key).put("searchable", it.searchable)
                    .put("quickSearch", it.quickSearch).put("playUrl", it.playUrl)
                    .put("ext", it.ext)
                    .put("jar", it.jar).put("filterable", it.filterable)
                    .put("header", JSONObject(it.header))
                    .put("playerType", it.playerType).put("click", it.click)
                    .put("classJson", it.classJson).put("filtersJson", it.filtersJson)
                    .put("enabled", it.enabled)
                    // v1.0.101 P1：timeout 以前不落盘，源页面改的
                    // 超时重启就丢（parseSourcesJson 一直读它）。
                    .put("timeout", it.timeout),
            )
        }
        prefs.edit().putString("sources", arr.toString()).apply()
    }

    /**
     * v1.0.27：直播分组持久化（prefs "lives"）——之前 liveGroups 只存在
     * 内存里，init() 从不读回：进程一重启（装新版、系统杀后台）导入的
     * 直播就全没了，直播页只剩“还没有直播数据”（用户 1.0.26 实测）。
     * 1.0.26 的 diff 没动 liveGroups，是装新版重启进程把内存里的数据
     * 暴露出来了。现在每次改动都全量写 prefs，启动时读回；格式坏了
     * 按空算，不抛异常。字段与 BoxConfig 的 lives 写法一致。
     */
    fun saveLiveGroups() {
        try {
            // v1052 part3 P2-11：上次加载时顶层 JSON 已损坏——先把损坏原串
            // 备份到 lives.corrupt.<时间戳> 再写（只备一次），下次保存不
            // 再把“损坏但可抢救”的旧分组永久固化丢掉。
            if (liveGroupsLoadFailed) {
                liveGroupsLoadFailed = false
                if (!liveGroupsCorruptBackedUp) {
                    liveGroupsCorruptBackedUp = true
                    try {
                        val raw = prefs.getString("lives", null)
                        if (!raw.isNullOrEmpty()) {
                            prefs.edit().putString("lives.corrupt.${System.currentTimeMillis()}", raw).apply()
                        }
                    } catch (_: Exception) {
                    }
                }
            }
            prefs.edit().putString("lives", liveGroupsToJson(liveGroups.toList())).apply()
        } catch (_: Exception) {
        }
    }

    /** v1.0.31：视频源页两节的展开状态（prefs，默认都收起）——
     * JVM 单测不走 init、prefs 未初始化时读默认、写跳过。 */
    fun isSourcesSectionExpanded(key: String, default: Boolean): Boolean {
        if (!::prefs.isInitialized) return default
        return try { prefs.getBoolean(key, default) } catch (_: Exception) { default }
    }

    fun setSourcesSectionExpanded(key: String, expanded: Boolean) {
        if (!::prefs.isInitialized) return
        try { prefs.edit().putBoolean(key, expanded).apply() } catch (_: Exception) {}
    }

    private fun loadLiveGroups(): List<BoxLiveGroup> {
        return try {
            liveGroupsLoadFailed = false
            liveGroupsFromJson(prefs.getString("lives", null) ?: return emptyList()) {
                liveGroupsLoadFailed = true
            }
        } catch (_: Exception) {
            liveGroupsLoadFailed = true
            emptyList()
        }
    }

    /** v1.0.85：直播频道缓存编解码（纯函数，可单测）——频道全字段
     * （名/地址/组/tvgId/请求头）JSON 数组存 prefs。 */
    internal fun liveChannelsCacheToJson(channels: List<LivePlaylist.LiveChannel>): String {
        val arr = JSONArray()
        channels.forEach { ch ->
            val h = JSONObject()
            ch.headers.forEach { (k, v) -> h.put(k, v) }
            arr.put(
                JSONObject().put("name", ch.name).put("url", ch.url)
                    .put("group", ch.group).put("tvgId", ch.tvgId).put("headers", h),
            )
        }
        return arr.toString()
    }

    internal fun liveChannelsCacheFromJson(json: String?): List<LivePlaylist.LiveChannel> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("url", "")
                if (url.isEmpty()) return@mapNotNull null
                val headers = HashMap<String, String>()
                o.optJSONObject("headers")?.let { h ->
                    h.keys().forEach { k -> headers[k] = h.optString(k, "") }
                }
                LivePlaylist.LiveChannel(
                    name = o.optString("name", ""),
                    url = url,
                    group = o.optString("group", ""),
                    tvgId = o.optString("tvgId", ""),
                    headers = headers,
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun loadLiveChannelsCache(): List<LivePlaylist.LiveChannel> =
        try {
            liveChannelsCacheFromJson(prefs.getString("live_channels_cache", null))
        } catch (_: Exception) {
            emptyList()
        }

    /** v1.0.85：刷新完成后把频道落盘，下次进页直接显示、不自动刷。 */
    internal fun saveLiveChannelsCache() {
        if (!::prefs.isInitialized) return
        try {
            prefs.edit()
                .putString("live_channels_cache", liveChannelsCacheToJson(liveChannels.toList()))
                .apply()
        } catch (_: Exception) {
        }
    }

    /**
     * v1.0.89 去重口径：规范化地址相同视为同一源，跳过并返回明确提示；
     * 同名但地址不同保留加入（可能是不同源或新地址，不自动删，提示由
     * 调用方在结果文案里带上）。返回 null 表示已加入。
     */
    fun addSource(s: VideoSource): String? {
        // v1.0.101：按身份键判重（同地址不同 ext/jar 是不同源）；
        // 空 api 不自动去重。
        val identity = sourceIdentityKey(s)
        if (identity != null && sources.any { sourceIdentityKey(it) == identity }) {
            return "已存在同一地址的视频源「${s.name}」，不用重复添加"
        }
        sources.add(s)
        saveSources()
        return null
    }

    /**
     * v1.0.13：批量加源（一次 saveSources）。以前 parseBoxJson 每站调
     * 一次 addSource、每次全量重写 SharedPreferences，1630 个站就是
     * 1630 次全量写；现在先攒后一次写。返回实际新加的源。
     * v1.0.89：去重走 planSourceDedupe——同址跳过、同名不同址保留；
     * 需要跳过/重名计数的调用方用 addSourcesWithReport。
     */
    fun addSources(list: List<VideoSource>): List<VideoSource> =
        addSourcesWithReport(list).added

    /** v1.0.89：批量加源 + 去重计数（导入结果提示用）。 */
    fun addSourcesWithReport(list: List<VideoSource>): SourceDedupePlan {
        val plan = planSourceDedupe(sources.toList(), list)
        if (plan.added.isNotEmpty() || plan.mergedExisting > 0) {
            // v1.0.101：合并结果整表应用（已有源字段级更新 +
            // 新源追加），一次写盘。
            sources.clear()
            sources.addAll(plan.result)
            saveSources()
        }
        return plan
    }

    fun removeSource(s: VideoSource) {
        removeSources(listOf(s))
    }

    /** v1.0.32 多选删除：一次删多个视频源，只写一次盘（逐个调 removeSource
     * 是每删一个全量写一次 SharedPreferences，58 个源多选删就写 58 次）。
     * 爬虫源同样释放蜘蛛实例；显示源被删时 displaySource() 下次调用自动
     * 回退（见 pickDisplaySource），不用这里管。空列表或一个都没删到时
     * 不写盘。 */
    /** v1.0.101：蜘蛛缓存键含配置指纹后，按 key 前缀清全部变体。 */
    private fun clearSpiderCachesFor(key: String) {
        spiderCatsCache.keys.removeAll { it == key || it.startsWith("$key|") }
        spiderHomeJsonCache.keys.removeAll { it == key || it.startsWith("$key|") }
        spiderFiltersCache.keys.removeAll { it == key || it.startsWith("$key|") }
    }

    fun removeSources(list: List<VideoSource>) {
        if (list.isEmpty()) return
        val apis = list.map { it.api }.toSet()
        val removed = sources.filter { it.api in apis }
        if (removed.isEmpty()) return
        val kept = filterOutSources(sources.toList(), apis)
        sources.clear()
        sources.addAll(kept)
        // v1.0.43 P1-4：源删了，它名下的 tempVideos 全部作废——清掉，
        // 不让旧条目继续被 videoByIdOrNull 影子命中。
        tempVideos.clear()
        tempVideoOrder.clear()
        removed.forEach { s ->
            if (s.type == "爬虫") {
                SpiderJarLoader.release(s.key)
                // v1.0.47 P0-3：JS 蜘蛛实例缓存同款释放（JsSpiderCache 由
                // H2 在 JsSpider.kt 提供；jar 源调它也是 no-op）。
                JsSpiderCache.release(s.key)
                // v1.0.116：删源补 Py 释放（此前漏，解释器实例残留）。
                PySpiderCache.release(s.key)
                NodeSpiderCache.release(s.key)
                spiderStatus.remove(s.key)
                clearSpiderCachesFor(s.key)
            }
        }
        saveSources()
    }

    /** v1.0.89：一键去重的预览计数（确认弹窗用，不动数据）。 */
    data class DedupePreview(
        val videoDuplicates: Int,
        val liveDuplicates: Int,
        val sameNameKept: Int,
    )

    fun previewDedupe(): DedupePreview {
        val v = planSourceCleanup(sources.toList())
        val (_, liveRemoved) = planLiveCleanup(liveGroups.toList())
        return DedupePreview(v.removed.size, liveRemoved, v.sameNameKept)
    }

    /** v1.0.89：一键去重结果计数。 */
    data class DedupeResult(
        val videoRemoved: Int,
        val liveRemoved: Int,
        val sameNameKept: Int,
    )

    /**
     * v1.0.89：存量一键去重——点播源同规范化地址只留一个（优先启用、
     * 其次靠前），直播组同地址集合只留靠前一组；同名不同址不删。
     * 被删源的收藏/历史 id 与显示源指向迁到保留源，不丢关联。
     */
    fun dedupeExistingSources(): DedupeResult {
        val plan = planSourceCleanup(sources.toList())
        if (plan.removed.isNotEmpty()) {
            sources.clear()
            sources.addAll(plan.kept)
            tempVideos.clear()
            tempVideoOrder.clear()
            val keptKeys = plan.kept.map { it.key }.toSet()
            plan.removed.forEach { s ->
                if (s.type == "爬虫" && s.key !in keptKeys) {
                    SpiderJarLoader.release(s.key)
                    JsSpiderCache.release(s.key)
                    PySpiderCache.release(s.key)
                    NodeSpiderCache.release(s.key)
                    spiderStatus.remove(s.key)
                    clearSpiderCachesFor(s.key)
                }
            }
            // 显示源指向被删的那个时改指保留的那个。
            plan.remap[displaySourceApi.value]?.let { keptApi ->
                displaySourceApi.value = keptApi
                if (::prefs.isInitialized) {
                    prefs.edit().putString("display_source_api", keptApi).apply()
                }
            }
            // 收藏/历史 id 里的旧 api 哈希迁到保留源。
            if (plan.remap.isNotEmpty()) {
                val favs = favorites.map { remapMacIdForCleanup(it, plan.remap) }.distinct()
                if (favs != favorites.toList()) {
                    favorites.clear()
                    favorites.addAll(favs)
                    if (::prefs.isInitialized) {
                        prefs.edit().putStringSet("favs", favorites.toSet()).apply()
                    }
                }
                val movedMeta = LinkedHashMap<String, FavMeta>()
                favMeta.forEach { (id, m) ->
                    val nid = remapMacIdForCleanup(id, plan.remap)
                    if (nid !in movedMeta) movedMeta[nid] = m
                }
                if (movedMeta.keys.toSet() != favMeta.keys.toSet()) {
                    favMeta.clear()
                    favMeta.putAll(movedMeta)
                    persistFavMeta()
                }
                val histKeys = history.keys.filter {
                    remapMacIdForCleanup(it, plan.remap) != it
                }
                histKeys.forEach { k ->
                    val e = history.remove(k) ?: return@forEach
                    val nk = remapMacIdForCleanup(k, plan.remap)
                    if (nk !in history) history[nk] = e.copy(videoId = nk)
                }
                if (histKeys.isNotEmpty()) {
                    persistHistory()
                    refreshLastWatchedId()
                }
            }
            saveSources()
        }
        val (keptLive, liveRemoved) = planLiveCleanup(liveGroups.toList())
        if (liveRemoved > 0) {
            liveGroups.clear()
            liveGroups.addAll(keptLive)
            saveLiveGroups()
        }
        return DedupeResult(plan.removed.size, liveRemoved, plan.sameNameKept)
    }

    /** v1.0.15 阶段 1：启用 / 停用单个源（导入结果页与源列表用）。
     * 停用的源不参与浏览、搜索与片库显示源选择。 */
    fun setSourceEnabled(api: String, enabled: Boolean) {
        val idx = sources.indexOfFirst { it.api == api }
        if (idx >= 0) {
            sources[idx] = sources[idx].copy(enabled = enabled)
            saveSources()
        }
    }

    /**
     * v1.0.100：源页面可改单源超时（栖影 v0.8「超时默认 15 秒，
     * 在源页面可改 5–60 秒」）。以前 timeout 只能来自配置导入，
     * 用户改不了。seconds<=0 表示恢复默认（存 0，playTimeoutSeconds
     * 按 15 秒算）；正数夹 5–60。持久化走 saveSources（timeout
     * 字段本就落盘），备份/还原同字段。返回实际生效秒数，
     * 源不存在返回 -1。
     */
    fun setSourceTimeout(api: String, seconds: Int): Int {
        val idx = sources.indexOfFirst { it.api == api }
        if (idx < 0) return -1
        val stored = if (seconds <= 0) 0 else seconds.coerceIn(5, 60)
        sources[idx] = sources[idx].copy(timeout = stored)
        saveSources()
        return MacCms.playTimeoutSeconds(stored)
    }

    /**
     * v1.0.18：给视频源改名（名字存在源数据里，持久化走 saveSources）。
     * 空名或同名冲突（另一个源已用该名）返回 false；改名成功返回 true。
     * v1.0.43 P0-5：新形态 MacCMS id（"mac:<api 哈希>:<vodId>"）不再嵌源名，
     * 改名不再断链；这里只处理启动迁移前残留的旧形态 id（"mac:<旧名>:<vodId>"）：
     * 首页列表、详情缓存、观看历史、收藏同步改写，浏览缓存直接清掉
     * （下次拉新后重建）；lastWatchedId 从 history 派生，不用单独改。
     * 蜘蛛 id 用 key，不受影响。
     * 改名后首页显示源、搜索分组名（搜索时取 src.name）、详情页线路名
     * （接口没给线路名时回退源名）都跟新名字走。
     */
    fun renameSource(api: String, newName: String): Boolean {
        val name = newName.trim()
        if (name.isEmpty()) return false
        val idx = sources.indexOfFirst { it.api == api }
        if (idx < 0) return false
        val old = sources[idx]
        if (old.name == name) return true
        if (sources.any { it.api != api && it.name == name }) return false
        sources[idx] = old.copy(name = name)
        saveSources()
        migrateMacVideoIds(old.name, name)
        return true
    }

    private fun migrateMacVideoIds(oldName: String, newName: String) {
        val prefix = "mac:$oldName:"
        // 首页/片库列表
        for (i in remoteVideos.indices) {
            val v = remoteVideos[i]
            val nv = renameMacVideoId(v.id, oldName, newName)
            if (nv != v.id) remoteVideos[i] = v.copy(id = nv)
        }
        // 详情缓存
        val tempKeys = tempVideos.keys.filter { it.startsWith(prefix) }
        tempKeys.forEach { k ->
            val v = tempVideos.remove(k) ?: return@forEach
            val nv = v.copy(id = renameMacVideoId(v.id, oldName, newName))
            tempVideos[nv.id] = nv
            // v1.0.43 P1-4（总负责人收尾）：改名后顺序队列同步跟进。
            tempVideoOrder.remove(k)
            tempVideoOrder.addLast(nv.id)
        }
        // 观看历史
        val histKeys = history.keys.filter { it.startsWith(prefix) }
        histKeys.forEach { k ->
            val e = history.remove(k) ?: return@forEach
            val nk = renameMacVideoId(k, oldName, newName)
            history[nk] = e.copy(videoId = nk)
        }
        if (histKeys.isNotEmpty()) {
            persistHistory()
            // v1.0.43 P0-6：lastWatchedId 从 history 派生，不再单独写 prefs。
            refreshLastWatchedId()
        }
        // 收藏
        val favs = favorites.filter { it.startsWith(prefix) }
        if (favs.isNotEmpty()) {
            favs.forEach { favorites.remove(it) }
            favs.forEach { favorites.add(renameMacVideoId(it, oldName, newName)) }
            prefs.edit().putStringSet("favs", favorites.toSet()).apply()
            // v1.0.43 P1-5：收藏 id 改了，快照的 key 跟着迁。
            val movedMeta = LinkedHashMap<String, FavMeta>()
            favMeta.forEach { (id, m) ->
                val nid = renameMacVideoId(id, oldName, newName)
                if (nid !in movedMeta) movedMeta[nid] = m
            }
            if (movedMeta.keys.toSet() != favMeta.keys.toSet()) {
                favMeta.clear()
                favMeta.putAll(movedMeta)
                persistFavMeta()
            }
        }
        // 浏览缓存里的旧 id 已失效，清掉（下次拉新后重建）
        prefs.edit().remove("browse_cache").apply()
    }

    /**
     * v1.0.11 粘贴链接加站的结果（结构化，调用方按 kind 决定下一步）：
     * kind：maccms（已加采集站）/ 网站（已加普通站）/ json（已导入 TVBox 配置）/
     * media（是直链，不是站，没加）/ none（加不了，message 就是原因）。
     */
    data class SiteProbeResult(val message: String, val added: Boolean, val kind: String)

    /**
     * 添加视频网址：识别逻辑在 SiteDetect.detect（纯 JVM，可单测），这里只做
     * 「把识别结果落成视频源 + 拼人话」。v1.0.11 修两点：
     * ① MacCMS 源的分类以前写死 4 类，现在用源站真实分类（SiteDetect 里
     *    MacCms.categories 拉，拉不到才回退默认 4 类并标明）；
     * ② 已存在的源不再谎称「已添加」，返回「已存在」。
     * v1.0.18：多一个 nameOverride 参数——添加来源界面里的名字输入框填
     * 了就用它（留空用识别到的名字）。同名冲突（另一个源已用该名）不添加、
     * 报“已有同名视频源，换个名字”。改名后首页显示源、搜索分组名、详情页
     * 线路名都跟新名字走。
     */
    fun addDetectedSite(d: SiteDetectOutcome, nameOverride: String? = null): SiteProbeResult {
        // SiteDetectOutcome 基类上没有 name——只在 MacCmsSite/GenericSite
        // 上有，先按分支取识别到的名字，再决定要不要用用户填的。
        val detectedName = when (d) {
            is SiteDetectOutcome.MacCmsSite -> d.name
            is SiteDetectOutcome.GenericSite -> d.name
            else -> ""
        }
        val name = nameOverride?.trim()?.takeIf { it.isNotEmpty() } ?: detectedName
        return when (d) {
            is SiteDetectOutcome.MacCmsSite -> {
                // v1.0.89：同址（规范化后相同）跳过；重名不同址保留并提示。
                val exists = sources.any { normalizeSourceAddress(it.api) == normalizeSourceAddress(d.api) }
                val sameName = sources.any { it.name.trim() == name.trim() }
                if (exists) {
                    SiteProbeResult("已存在同一地址的视频源「${d.name}」，不用重复添加", false, "maccms")
                } else {
                    // v1.0.43 P0-5：addSource 校验源名唯一，返回错误就如实报、
                    // 不设显示源（以前这里不看返回值，同名时没加上却谎称“已添加”）。
                    val err = addSource(VideoSource(name, d.api, "maccms", d.cats))
                    if (err != null) return SiteProbeResult(err, false, "none")
                    // v1.0.21：单站添加成功后自动把新源设为片库显示源
                    // （setDisplaySource 里持久化 + 调 loadBrowse 重拉），
                    // 否则首页还停在旧源列表上、非重启不刷新（用户 1.0.20
                    // 反馈的根因之一）。批量配置导入走 addSources，不动。
                    setDisplaySource(d.api)
                    val tail = (if (d.catsFromSource) "" else "（源站分类拉不到，用默认分类）") +
                        if (sameName) "（与已有源重名但地址不同，已保留）" else ""
                    // v1.0.20：识别结果只留一句话（含分类数），不再把几十个
                    // 分类全 dump 出来（用户截图里那堵分类墙）。
                    SiteProbeResult(
                        "已识别为苹果 CMS，已添加为视频源「$name」，共 ${d.cats.size} 个分类$tail，可在片库浏览",
                        true, "maccms",
                    )
                }
            }
            is SiteDetectOutcome.GenericSite -> {
                val exists = sources.any { normalizeSourceAddress(it.api) == normalizeSourceAddress(d.url) }
                val sameName = sources.any { it.name.trim() == name.trim() }
                if (exists) {
                    SiteProbeResult("已存在同一地址的视频源「${d.name}」，不用重复添加", false, "网站")
                } else {
                    // v1.0.43 P0-5：同 MacCMS 分支，addSource 报错就如实报。
                    val err = addSource(VideoSource(name, d.url, "网站", listOf("电影", "剧集", "综艺", "动漫"), d.searchTpl))
                    if (err != null) return SiteProbeResult(err, false, "none")
                    // v1.0.21：同上，单站添加成功后自动设为显示源并重拉。
                    setDisplaySource(d.url)
                    var msg = "已添加为视频源「$name」，首页识别到 ${d.linkCount} 个影片入口"
                    if (sameName) msg += "（与已有源重名但地址不同，已保留）"
                    if (d.searchTpl.isNotEmpty()) msg += "，并自动识别了搜索地址"
                    if (d.linkCount == 0) msg += "；首页没识别到影片列表（可能是 JS 渲染），搜索和链接解析仍可使用"
                    SiteProbeResult("$msg，可在片库浏览", true, "网站")
                }
            }
            is SiteDetectOutcome.NodeConfigUrl -> {
                // 同步入口无协程：提示走配置导入（importText/importFromUrl
                // 已接 Node 真导入），不在主线程下载启动运行时。
                SiteProbeResult("这是猫爪 Node 配置，请在配置导入里粘贴该地址导入", false, "node")
            }
            is SiteDetectOutcome.ConfigJson -> {
                val r = parseBoxJson(d.text)
                if (r.error != null) SiteProbeResult(r.error, false, "none")
                else SiteProbeResult(
                    "已导入 TVBox 配置：${r.sites} 个站点 · ${r.parses} 个解析接口 · ${r.lives} 个直播组",
                    true, "json",
                )
            }
            is SiteDetectOutcome.DirectMedia -> {
                SiteProbeResult("这是直链播放地址（${PageParser.mediaTypeOf(d.url)}），可直接播放，不加为视频源", false, "media")
            }
            is SiteDetectOutcome.NotASite -> SiteProbeResult(d.reason, false, "none")
        }
    }

    /**
     * v1.0.18：多一个 nameOverride 参数（名字输入框填了就用它，留空用
     * 识别到的名字），原样传给 addDetectedSite。
     */
    suspend fun probeAndAddSiteUrl(url: String, nameOverride: String? = null): SiteProbeResult {
        val detected = withContext(Dispatchers.IO) { SiteDetect.detect(url) }
        // v1.0.27 闪退修：addDetectedSite 会改 sources/liveGroups 等快照
        // 状态（parseBoxJson/addSource），只能在主线程跑；之前整个函数
        // 都在 IO（见 executeImportActions 的同类修复）。
        return withContext(uiDispatcher) { addDetectedSite(detected, nameOverride) }
    }

    // ---------- 在线浏览（MacCMS / 自定义网站） ----------

    /**
     * v1.0.43 P1-4：tempVideos 加 LRU 上限（TEMP_VIDEOS_MAX_SIZE = 200 条）——
     * 新 key 进来且已满时淘汰最旧（插入顺序最前）的一条；已存在的 key 只更新
     * 内容并移到最新（删了重插）。以前无上限、无淘汰，网站源每拉一页、
     * 每搜一次都往里加，内存常驻增长且陈旧条目长期影子命中。
     */
    fun setTempVideo(v: Video) {
        // v1.0.43 P1-4（总负责人收尾）：先对齐顺序队列（见 tempVideoOrder）。
        tempVideoOrder.retainAll(tempVideos.keys)
        if (tempVideos.containsKey(v.id)) {
            tempVideos.remove(v.id)
            tempVideos[v.id] = v
            tempVideoOrder.remove(v.id)
            tempVideoOrder.addLast(v.id)
            return
        }
        while (tempVideos.size >= TEMP_VIDEOS_MAX_SIZE) {
            val oldest = tempVideoOrder.removeFirstOrNull()
                ?: tempVideos.keys.firstOrNull() ?: break
            tempVideos.remove(oldest)
        }
        tempVideos[v.id] = v
        tempVideoOrder.addLast(v.id)
    }

    /** v1.0.31：搜索超时与限流——单源 5 秒截断；MacCMS 8 路、蜘蛛 4 路
     * 分开限流；loading 宽限 5 秒兜底（见 searchShouldFinish）。 */
    internal const val SEARCH_SOURCE_TIMEOUT_MS = 5000L
    internal const val SEARCH_EARLY_FINISH_MS = 5000L
    internal const val SEARCH_MAC_CONCURRENCY = 8
    internal const val SEARCH_SPIDER_CONCURRENCY = 4

    /** v1.0.110 搜索宽限按批次数缩放，排队源不被首批慢源连带取消。 */
    internal fun searchGraceMs(macCount: Int, spiderCount: Int): Long {
        val batches = maxOf(
            (macCount + SEARCH_MAC_CONCURRENCY - 1) / SEARCH_MAC_CONCURRENCY,
            (spiderCount + SEARCH_SPIDER_CONCURRENCY - 1) / SEARCH_SPIDER_CONCURRENCY,
            1,
        )
        return (SEARCH_EARLY_FINISH_MS * batches).coerceAtMost(30_000L)
    }

    /**
     * v1.0.31：搜索完成判定（纯函数，可单测）——loading 不等最慢的源：
     * - 全部源都回来了；
     * - MacCMS 快车道全回来了（蜘蛛慢不拖；有 MacCMS 源时才认这条）；
     * - 没有 MacCMS 源时，第一组回来就收（只剩蜘蛛时不等全收）；
     * - 自搜索开始 5 秒宽限到了（节流分批时慢源多、快车道也可能拖过 5 秒）。
     * 迟到的源分组仍继续追加（addGroup 只认 generation），本判定只决定
     * loading/空态何时收起。
     */
    internal fun searchShouldFinish(
        macDone: Int,
        macTotal: Int,
        totalDone: Int,
        total: Int,
        elapsedMs: Long,
    ): Boolean {
        if (totalDone >= total) return true
        if (macTotal > 0 && macDone >= macTotal) return true
        if (macTotal == 0 && totalDone > 0) return true
        if (elapsedMs >= SEARCH_EARLY_FINISH_MS) return true
        return false
    }

    /**
     * v1.0.33：跨源同名聚合去重（纯函数，可单测）——同一部片多源只列一次。
     * - seenTitles：本轮搜索已列出的归一化片名（先出现者胜）；
     * - mergedCounts：归一化片名 → 另有几个源也有同名片（搜索页卡片
     *   显示“另有 N 个源”）；
     * - 同一组里同一片名出现多次只去重、不计数（不算“另一个源”）；
     * - 归一化后为空的标题不参与去重（没法比对，直接保留）。
     * 返回去重后保留的影片（顺序不变）；seenTitles/mergedCounts 原地更新。
     */
    internal fun dedupeSearchGroup(
        videos: List<Video>,
        seenTitles: MutableSet<String>,
        mergedCounts: MutableMap<String, Int>,
    ): List<Video> {
        val countedThisGroup = mutableSetOf<String>()
        val kept = ArrayList<Video>(videos.size)
        for (v in videos) {
            // v1.0.101：去重键含年份+类型（searchDedupeKey）。
            val key = searchDedupeKey(v)
            if (key.isEmpty()) {
                kept.add(v)
                continue
            }
            if (key in seenTitles) {
                if (countedThisGroup.add(key)) {
                    mergedCounts[key] = (mergedCounts[key] ?: 0) + 1
                    // 兼容旧口径的归一化片名键（UI 已改读完整键）。
                    val norm = MacCms.normalizeTitle(v.title)
                    mergedCounts[norm] = (mergedCounts[norm] ?: 0) + 1
                }
                continue
            }
            seenTitles.add(key)
            kept.add(v)
        }
        return kept
    }

    /**
     * v1.0.4 全站搜索：同时搜全部 MacCMS 源（并行，单个源 9 秒超时就跳过，
     * 不卡整体），结果按源分组。搜不到时每组写明超时/无结果，不留空白。
     * v1.0.12 性能 P3：以前 barrier 等全部源（最慢的源卡 9 秒才出结果），
     * 现在每个源单独一个协程、出结果就往 searchGroups 里加，先出的先显示；
     * generation 守卫：新搜索开始后，旧搜索的协程不再往里加。
     * v1.0.12：蜘蛛源也参与全站搜索（searchable/quickSearch=0 的站不参与，
     * TVboxOSC 口径）。
     * v1.0.25：调用方改提交触发（SearchScreen 只在按搜索键/搜索按钮/
     * 点历史词条时调这里）；新查询取消旧查询（searchJob），取消的
     * 协程重抛 CancellationException，不吞成“搜索失败”组。
     * v1.0.31：loading 不等最慢的源——MacCMS 快车道全回就收 loading、
     * 置 done（蜘蛛慢不拖，迟到分组继续追加）；单源截断收紧到 5 秒
     * （MacCMS 走 socket 超时真截断，蜘蛛走 async + await 超时截断）；
     * 蜘蛛与 MacCMS 分开限流（见 SEARCH_*_CONCURRENCY）；仍是提交触发，
     * 不改回每键一搜。
     */
    fun searchAll(keyword: String) {
        val kw = keyword.trim()
        // v1.0.25：新查询先取消旧搜索（父任务一停，各源子协程一起停），
        // 再清结果；空词只清不搜，loading 也复位，不留转圈。
        // v1052 part3 P2-08：代号先推进再清结果——空词/无源路径以前在
        // next() 之前 return，代号没变，防旧结果只剩取消一道防线。
        searchJob?.cancel()
        searchJob = null
        val earlyGen = searchGeneration.next()
        searchGroups.clear()
        // v1.0.33：跨源同名聚合是按轮算的——新查询清掉上一轮的合并计数
        // 与已见片名，否则上一轮的片名会把这一轮的同名片误判成重复。
        searchMerged.clear()
        searchSeenTitles.clear()
        searchDone.value = false
        searchLoading.value = false
        if (kw.isEmpty()) return
        // v1.0.24：搜过的词记进搜索历史（搜一次记一次，重复的词顶到最前面）。
        recordSearchHistory(kw)
        val macSources = sources.filter {
            it.enabled &&
                (it.type == "maccms" || it.type == "json" || it.type == "xml") &&
                it.searchable != 0 && it.quickSearch != 0
        }
        val spiderSources = sources.filter {
            it.enabled && it.type == "爬虫" && it.searchable != 0 && it.quickSearch != 0
        }
        if (macSources.isEmpty() && spiderSources.isEmpty()) {
            searchGroups.add(
                SearchGroup("（无可搜索的视频源）", emptyList(), "没有可搜索的视频源", "none"),
            )
            searchDone.value = true
            return
        }
        searchLoading.value = true
        val gen = earlyGen
        val total = macSources.size + spiderSources.size
        // v1052 part3 P2-13：搜索计时按单调时钟算。
        val startedMs = monotonicNowMs()
        var macDone = 0
        var spiderDone = 0
        fun addGroup(g: SearchGroup, isSpider: Boolean) {
            if (!searchGeneration.isCurrent(gen)) return
            // v1.0.33：跨源同名聚合——同一部片多源只列一次（先回来的源胜，
            // 其余源的同名片不重复列，只进 searchMerged 计“另有 N 个源”；
            // 组内同名重复只去重、不计数，不算“另一个源”）。
            val kept = dedupeSearchGroup(g.videos, searchSeenTitles, searchMerged)
            searchGroups.add(if (kept.size == g.videos.size) g else g.copy(videos = kept))
            if (isSpider) spiderDone++ else macDone++
            // v1.0.31：早收 loading——不等最慢的源（判定见 searchShouldFinish）：
            // MacCMS 快车道全回就收（蜘蛛慢不拖）；没有 MacCMS 源时第一组
            // 回来就收；全回也收。迟到的源分组仍继续追加（addGroup 只认
            // generation），空态会被迟到结果替换。searchDone 同步置真，
            // 否则结果列表（搜索页只在 done 后渲染）出不来。
            if (!searchDone.value && searchShouldFinish(macDone, macSources.size, searchGroups.size, total, monotonicNowMs() - startedMs)) {
                searchLoading.value = false
                searchDone.value = true
            }
        }
        // v1.0.31：分开限流——蜘蛛（JS 引擎 + 联网，重）与 MacCMS（单次
        // HTTP GET，轻）各走一个 Semaphore，蜘蛛慢不挤占 MacCMS 的并发位。
        val macPermits = Semaphore(SEARCH_MAC_CONCURRENCY)
        val spiderPermits = Semaphore(SEARCH_SPIDER_CONCURRENCY)
        // v1.0.25：各源协程挂在一个父任务下——取消父任务即取消全部；
        // CancellationException 必须重抛，不能被通用 catch 吞成“搜索失败”组。
        // v1052 part7 P2-05：各源任务记进 sourceJobs——5 秒宽限兜底到时
        // 仍未回包的慢源直接取消，不再后台跑满超时；快车道早收（MacCMS
        // 全回）时不取消，蜘蛛迟到结果在 5 秒窗口内仍可追加（v1.0.31
        // 既定设计），5 秒一到 searchDone 即为终态，不再悄悄追加。
        val sourceJobs = ArrayList<Job>()
        searchJob = scope.launch {
            // v1.0.31：5 秒宽限兜底——节流分批时慢源多，快车道也可能拖过
            // 5 秒；宽限一到就收 loading/置 done。
            // v1052 part7 P2-05：宽限到时慢源不再继续在后台追加（见下
            // sourceJobs 取消），searchDone 即为终态。
            // 新搜索取消父任务时本协程一起取消。
            launch {
                delay(searchGraceMs(macSources.size, spiderSources.size))
                if (searchGeneration.isCurrent(gen) && !searchDone.value) {
                    searchLoading.value = false
                    searchDone.value = true
                    // v1052 part7 P2-05：宽限到时取消仍在跑的慢源协程
                    //（信号量排队中的也一起停，不再起跑又跑满 5 秒）。
                    sourceJobs.forEach { it.cancel() }
                }
            }
            macSources.forEach { src ->
                sourceJobs.add(launch {
                    val group = try {
                        val resp = macPermits.withPermit {
                            withContext(Dispatchers.IO) {
                                withTimeoutOrNull(SEARCH_SOURCE_TIMEOUT_MS) { MacCms.search(src.api, kw, SEARCH_SOURCE_TIMEOUT_MS, macSiteHeaders(src)) }
                            }
                        }
                        val sid = stableHash16(src.type + "\u0000" + src.key + "\u0000" + src.api)
                        when {
                            resp == null -> SearchGroup(src.name, emptyList(), "搜索超时，已跳过", sid)
                            resp.list.isEmpty() -> SearchGroup(src.name, emptyList(), "无结果", sid)
                            else -> SearchGroup(
                                src.name,
                                resp.list.map { MacCms.toVideo(src.name, it, src.api) },
                                sourceId = sid,
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SearchGroup(
                            src.name, emptyList(), "搜索失败：${e.message}",
                            stableHash16(src.type + "\u0000" + src.key + "\u0000" + src.api),
                        )
                    }
                    addGroup(group, false)
                })
            }
            spiderSources.forEach { src ->
                sourceJobs.add(launch {
                    val group = try {
                        // v1.0.31：蜘蛛以前没有超时——死蜘蛛能把整页 loading
                        // 永远拖住；现在与 MacCMS 同款 5 秒截断，超时记
                        // “搜索超时，已跳过”。蜘蛛调用是阻塞式 JS + 联网，
                        // withTimeoutOrNull 直接包它拦不住（阻塞调用不响应
                        // 协程取消），所以用 async + await：await 是挂起点，
                        // 超时立刻断开等待；孤儿任务尽力取消、结果丢弃；
                        // 蜘蛛异常在 async 内包成 Result，不上报未处理异常。
                        val outcome: Result<List<Video>>? = spiderPermits.withPermit {
                            val deferred = async(Dispatchers.IO) {
                                try {
                                    Result.success(spiderSearch(src, kw))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                            }
                            try {
                                withTimeoutOrNull(SEARCH_SOURCE_TIMEOUT_MS) { deferred.await() }
                            } finally {
                                deferred.cancel()
                            }
                        }
                        val sid = stableHash16(src.type + "\u0000" + src.key + "\u0000" + src.api)
                        when {
                            outcome == null -> SearchGroup(src.name, emptyList(), "搜索超时，已跳过", sid)
                            outcome.isFailure -> SearchGroup(src.name, emptyList(), "搜索失败：${outcome.exceptionOrNull()?.message}", sid)
                            outcome.getOrThrow().isEmpty() -> SearchGroup(src.name, emptyList(), "无结果", sid)
                            else -> SearchGroup(src.name, outcome.getOrThrow(), sourceId = sid)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        SearchGroup(
                            src.name, emptyList(), "搜索失败：${e.message}",
                            stableHash16(src.type + "\u0000" + src.key + "\u0000" + src.api),
                        )
                    }
                    addGroup(group, true)
                })
            }
        }
    }

    /** v1.0.24：搜索历史——记一条（新的顶到最前面、去重、最多 10 条）。 */
    fun recordSearchHistory(q: String) {
        val kw = q.trim()
        if (kw.isEmpty() || kw.contains("\n")) return
        searchHistory.remove(kw)
        searchHistory.add(0, kw)
        while (searchHistory.size > 10) searchHistory.removeAt(searchHistory.size - 1)
        persistSearchHistory()
    }

    /** v1.0.24：一键清空搜索历史。 */
    fun clearSearchHistory() {
        searchHistory.clear()
        persistSearchHistory()
    }

    private fun persistSearchHistory() {
        // JVM 单测不走 init、prefs 未初始化：只改内存列表，不写盘。
        if (!::prefs.isInitialized) return
        prefs.edit().putString("search_history", searchHistory.joinToString("\n")).apply()
    }

    /** v1.0.24：搜索结果只显示有结果的源（0 部的整行不显示，不要再列
     * “豪华 无结果”这种行）。纯函数，可单测。 */
    internal fun shownSearchGroups(groups: List<SearchGroup>): List<SearchGroup> =
        groups.filter { it.videos.isNotEmpty() }

    /** v1.0.24：全 0 时的空态只列真有错误的源（“无结果”这种行也不列，
     * 只剩“没有找到相关影片”一句）。纯函数，可单测。 */
    internal fun errorSearchGroups(groups: List<SearchGroup>): List<SearchGroup> =
        groups.filter { it.error.isNotEmpty() && it.error != "无结果" }

    /**
     * v1.0.4 自动换源：按顺序在其他源里找同名影片（同名搜索 + 标题归一化比对）。
     * 每个源 9 秒超时跳过，返回（源，详情条目）列表，按源顺序排。
     */
    suspend fun findSameTitle(title: String, excludeApi: String): List<Pair<VideoSource, MacCms.VodItem>> =
        withContext(Dispatchers.IO) {
            if (MacCms.normalizeTitle(title).isEmpty()) return@withContext emptyList()
            val macSources = sources.filter {
                // v1.0.101：停用源不参与自动换源（以前只过滤
                // searchable，停用的源仍会被换过去）。
                it.enabled &&
                    (it.type == "maccms" || it.type == "json" || it.type == "xml") &&
                    it.api != excludeApi && it.searchable != 0
            }
            // v1.0.116：同名搜索限并发 6——源多时全量并发打爆连接/
            // 触发各站限流，排队等槽位（取消时排队任务一并取消）。
            val gate = kotlinx.coroutines.sync.Semaphore(FIND_SAME_TITLE_CONCURRENCY)
            kotlinx.coroutines.coroutineScope {
                macSources.map { src ->
                    async {
                        gate.acquire()
                        try {
                            val resp = withTimeoutOrNull(9000L) {
                                MacCms.search(src.api, title, siteHeaders = macSiteHeaders(src))
                            } ?: return@async null
                            // v1.0.101：季/部参与、短标题不前缀误匹配
                            // （sameTitleMatch）；精确同名优先于后缀形。
                            val hit = resp.list.firstOrNull {
                                MacCms.normalizeTitle(it.name) ==
                                    MacCms.normalizeTitle(title) &&
                                    sameTitleMatch(title, it.name)
                            } ?: resp.list.firstOrNull {
                                sameTitleMatch(title, it.name)
                            } ?: return@async null
                            src to hit
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        } finally {
                            gate.release()
                        }
                    }
                }.mapNotNull { it.await() }
                    // v1.0.100：同名候选按源健康分降序（稳定排序，
                    // 同分保持源顺序），能播的源先试。
                    .sortedByDescending { sourceHealthOf(it.first.api) }
            }
        }

    fun loadBrowse(source: VideoSource, typeId: String = "", page: Int = 1, silent: Boolean = false) {
        // v1.0.7：换显示源时分类是旧源的，清空后重拉新源分类，不要混着用
        if (page == 1 && source.api != currentSource.value?.api) {
            remoteCats.clear()
            remoteCatsFallback.value = false
            // v1.0.27：换源时筛选也清空（筛选定义与 extend 都是按源的）。
            spiderFilterGroups.value = emptyMap()
            spiderExtend.value = emptyMap()
        }
        // v1.0.27：换分类时筛选清掉（筛选定义是按分类 tid 的，旧分类的
        // extend 拼进新分类的地址模板会错）。
        if (page == 1 && typeId != remoteTypeId.value) {
            spiderExtend.value = emptyMap()
        }
        currentSource.value = source
        remoteTypeId.value = typeId
        // v1.0.43 P2-22：满页标志只属于最近一次拉页，新一轮开始先清掉。
        lastSpiderPageFull.value = false
        // v1.0.7：remotePage 只在成功后才推进——以前请求一发就先把页码+1，
        // 第 N 页失败后下次直接要 N+1 页，失败那页永远跳过，用户看着像
        // “滑到底没新内容”。失败时页码不动，下次重试同一页。
        // v1.0.9：silent=预取——不碰 remoteLoading/remoteError（不闪整页
        // 转圈、不弹错误），只改 remoteLoadingMore 的同级预取旗标。
        if (!silent) {
            remoteLoading.value = true
            if (page > 1) remoteLoadingMore.value = true
            remoteError.value = ""
            remoteNotice.value = ""
        }
        // v1.0.33：请求去重/取消（报告 §3 第 7 件）——新加载先取消旧任务
        // （切分类快时旧轮不再竞跑）；代号守卫是第二道防线（阻塞式网络
        // 调用不响应取消，回来后 isCurrent 拦住，不写状态）。
        // prefetchInFlight 在入口同步改（silent=预取在途，非 silent=没有
        // 预取在途），不在 finally 里按旧任务清——取消的旧预取 finally
        // 晚跑时会把新任务的旗标误清（见 finally 的代号守卫）。
        browseJob?.cancel()
        // v1.0.71 S2：切源/切分类时取消上一轮在途海报预取（DNS 预热
        // 已发出则不管——只 lookup、无副作用；Coil 在途请求随任务取消
        // 在 finally 里 dispose）。
        cancelPosterPrefetch()
        // v1.0.71 S2：本轮开始前列表已有几条——翻页时 fresh = 新追加的那页，
        // 预取窗口按 fresh 算（见 posterPrefetchTargets）。
        val browseBeforeCount = remoteVideos.size
        prefetchInFlight = silent
        val gen = browseGeneration.next()
        browseJob = scope.launch {
            // v1.0.33：代号过期就停——阻塞调用回来时发现已不是最新一轮，
            // 直接 return，不写任何状态（finally 里也不碰 loading 旗标，
            // 新一轮自己管自己的旗标）。
            fun isCurrent() = browseGeneration.isCurrent(gen)
            try {
                // v1.0.38 第 3 件：DNS 预热——首页 API host 先在后台解析
                // 一次（只 lookup、不建连接，失败静默），首屏省一轮 DNS；
                // 海报 host 在列表回来后由 Coil/OkHttp 缓存接手，不在这里预热。
                if (page == 1) {
                    launch(Dispatchers.IO) {
                        AppDns.prewarm(AppDns.hostsOf(listOf(source.api)))
                    }
                }
                // v1.0.33：首页一次带回（报告 §3 第 7 件）——默认分类
                // （typeId 为空）第 1 页时先试一次 home()：一次响应里
                // 分类 + 最新列表都有，就两样都用，只发一次请求；home()
                // 失败、或分类/列表有一边为空时走下面原有并行路径
                // （browse + categoriesDetailed），不拿半份结果凑数。
                // 只在“当前源、默认分类、第 1 页、分类还没拉到”时试：
                // 翻页/指定分类没有“首页”可言，分类已在手也不用再试。
                if (source.type in setOf("maccms", "json", "xml") &&
                    page == 1 && typeId.isEmpty() && remoteCats.isEmpty()
                ) {
                    val home = runCatchingExceptCancellation { MacCms.home(source.api, siteHeaders = macSiteHeaders(source)) }
                    if (home != null && MacCms.homeFirstUsable(home) && isCurrent()) {
                        val homeVideos = home.list.map { MacCms.toVideo(source.name, it, source.api) }
                        remoteVideos.clear()
                        remoteVideos.addAll(homeVideos)
                        remotePage.intValue = 1
                        remotePageCount.intValue = home.pageCount.coerceAtLeast(1)
                        remoteCats.clear()
                        remoteCats.addAll(home.classes)
                        remoteCatsFallback.value = false
                        saveCachedBrowse(remoteVideos.toList())
                        // v1.0.71 S2：home 快捷路径提前 return，走不到 try 末尾的
                        // 统一触发点，这里单独触发一次。
                        prefetchPosterHostsAndImages(homeVideos, page, browseBeforeCount, silent)
                        return@launch
                    }
                }
                when (source.type) {
                    "maccms", "json", "xml" -> {
                        // v1.0.12 性能 P1：分类（home() 裸调）与列表（ac=detail）
                        // 以前串行（两轮往返约 1.6 秒），现在并行拉；换源后分类
                        // 才重拉（并行拉的那份是旧源的分类，不能用）。
                        val catsJob = if (page == 1 && remoteCats.isEmpty()) {
                            async(Dispatchers.IO) {
                                // v1.0.15 阶段 1：分类兜底链（categoriesDetailed）。
                                // v1.0.32：derived 不再显示（去提示注释），
                                // 但 categoriesDetailed 仍返回它（有测试覆盖）。
                                when (val r = MacCms.categoriesDetailed(source.api, siteHeaders = macSiteHeaders(source))) {
                                    is MacCms.CategoriesOutcome.Ok -> r.cats to r.derived
                                    is MacCms.CategoriesOutcome.Err -> null
                                }
                            }
                        } else null
                        // v1.0.4：源列表加载超时/失败时自动切下一个源，不要卡住。
                        // 只在第 1 页切源（翻页时切源会把两源的列表混在一起）；按源顺序
                        // 逐个试（当前源用原分类 id，换源后分类 id 不通用，改拉全部），
                        // 第一个成功的留下，全部失败才报错。
                        // v1.0.47 P1-9：候选源见 browseFallbackCandidates——
                        // 已停用的源不参与自动换源。
                        val candidates = if (page == 1) {
                            browseFallbackCandidates(source, sources.toList())
                        } else {
                            listOf(source)
                        }
                        var lastErr: Exception? = null
                        var okSource: VideoSource? = null
                        var resp: MacCms.VodResp? = null
                        // v1.0.38 第 5 件：换源串行循环加整轮总预算 20 秒——
                        // 以前逐个试全部候选源，每源最长约 24 秒，94 个源
                        // 直连慢时能拖几十秒；现在步间看墙钟，超 20 秒即
                        // 停并报当前源失败（单步仍是 AppHttp 的 Call 超时，
                        // 阻塞读拦不住协程取消，只能在步间截断）。
                        // v1.0.71 S5：前 3 个候选改并行 race（MacCms.raceFirst，
                        // 先成功者胜，输的路经 callSlot 真取消）；3 路全败
                        // 且预算还有剩时，尾部候选仍按旧串行顺序试（预算内）。
                        // v1.0.72 P0 回归修：上面那套 race 不能直接拿请求源
                        // （手动切的源 / 当前显示源）当候选——它只是 3 路
                        // 之一，别的源回得快就赢走它、再写“加载超时”，用
                        // 户选的源没失败也被切走。现在改两段式：① 先单独
                        // 试请求源（自己的 12 秒预算，与改前串行时 browse
                        // 默认 socket 超时一致；慢但回来了就留它，不切）；
                        // ② 它真失败/真超时，才对剩下候选 race 做 fallback
                        // （分类 id 不跨源，fallback 路一律拉全部），race
                        // 全败再串行试尾巴。慢 ≠ 失败、落败 ≠ 超时。
                        val fallbackStartMs = System.currentTimeMillis()
                        fun remainingFallbackMs(): Long =
                            20_000L - (System.currentTimeMillis() - fallbackStartMs)
                        // ① 请求源单独试：原分类 id 只对它有效。
                        val firstLegBudgetMs = remainingFallbackMs().coerceIn(1L, 12_000L)
                        val firstOutcome = raceBrowseLeg(source, typeId, page, firstLegBudgetMs)
                        val firstErr = browseLegError(firstOutcome, firstLegBudgetMs)
                        // v1.0.72 审查 H-1：先以请求源的真实失败原因给 lastErr
                        // 兜底——无 fallback 候选时（rest 为空）race/串行都不跑，
                        // 否则最后会丢掉 firstErr、只剩笼统的“拉取失败”；
                        // 有 fallback 时后面的失败仍会覆盖它（“最后试的赢”不变）。
                        if (firstErr != null) lastErr = firstErr
                        // ② 只有请求源真失败/真超时，才 fallback。
                        var fallbackWinner: Pair<VideoSource, MacCms.VodResp>? = null
                        if (firstOutcome !is BrowseLegOutcome.Ok) {
                            val rest = candidates.drop(1)
                            val raceGroup = raceBrowseGroup(rest)
                            val raceLastErr = AtomicReference<Exception?>(null)
                            val raceWin = MacCms.raceFirst(
                                raceGroup.map { cand ->
                                    suspend {
                                        when (val o = raceBrowseLeg(cand, "", page, remainingFallbackMs())) {
                                            is BrowseLegOutcome.Ok -> cand to o.resp
                                            is BrowseLegOutcome.Failed -> {
                                                raceLastErr.set(o.err)
                                                null
                                            }
                                            BrowseLegOutcome.TimedOut -> {
                                                raceLastErr.set(
                                                    SocketTimeoutException("候选源加载超时"),
                                                )
                                                null
                                            }
                                        }
                                    }
                                },
                                remainingFallbackMs().coerceAtLeast(1L),
                            )
                            if (raceWin != null) {
                                fallbackWinner = raceWin
                            } else {
                                // race 全败：先记下 race 里最后一条失败原因
                                // （串行尾巴再失败时会覆盖它）。
                                lastErr = raceLastErr.get() ?: lastErr
                                if (remainingFallbackMs() <= 0) {
                                    lastErr = RuntimeException("换源超时（20 秒内无可用源）")
                                }
                                for (cand in rest.drop(raceGroup.size)) {
                                    if (remainingFallbackMs() <= 0) {
                                        lastErr = RuntimeException("换源超时（20 秒内无可用源）")
                                        break
                                    }
                                    try {
                                        fallbackWinner = cand to MacCms.browse(cand.api, "", page, siteHeaders = macSiteHeaders(cand))
                                        break
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        lastErr = e
                                    }
                                }
                            }
                        }
                        val picked = pickBrowseWinner(source, firstOutcome, fallbackWinner)
                        if (picked != null) {
                            okSource = picked.first
                            resp = picked.second
                        }
                        val r = resp ?: throw (lastErr ?: RuntimeException("拉取失败"))
                        // v1.0.33：网络回来先验代号——阻塞调用不响应取消，
                        // 回来时已不是最新一轮就停，不写旧分类的列表。
                        if (!isCurrent()) return@launch
                        if (okSource != null && okSource.api != source.api) {
                            currentSource.value = okSource
                            // v1.0.47 D-P1-1：自动切源时同步把 displaySourceApi
                            // 写成 okSource.api 并持久化（与 setDisplaySource
                            // 同款写盘），让 displaySource() / currentSource /
                            // 菜单标记三方一致；不清 tempVideos、不重调
                            // loadBrowse（setDisplaySource 会递归）。
                            displaySourceApi.value = okSource.api
                            prefs.edit().putString("display_source_api", okSource.api).apply()
                            remoteTypeId.value = ""
                            // v1.0.72：切源文案按请求源的真实失败原因写——
                            // 超时才写“加载超时”，其他失败写“加载失败”；
                            // firstErr 为 null 时 browseFallbackReasonOf
                            // 兜底 FAILED，绝不无据写超时。请求源没失败
                            // 就不会走到这里（pickBrowseWinner 留它）。
                            remoteNotice.value = fallbackNoticeText(
                                source.name,
                                okSource.name,
                                browseFallbackReasonOf(firstErr),
                            )
                        }
                        if (page == 1) remoteVideos.clear()
                        // v1.0.7 去重：源站分页本身不严格，实测第 2 页与第 1 页有 9 个
                        // 重复 vod_id（列表实时变动）。id 是 Lazy 网格的稳定 key，
                        // 重复 id 会让 Compose 丢项，所以追加时按 id 排掉已有的。
                        // v1.0.43 P2-4：先取 id 集合再过滤，不再每条全表扫一遍（O(n²)）。
                        val seenIds = remoteVideos.map { it.id }.toHashSet()
                        val fresh = r.list.map { MacCms.toVideo(okSource?.name ?: source.name, it, okSource?.api ?: source.api) }
                            .filter { v -> seenIds.add(v.id) }
                        remoteVideos.addAll(fresh)
                        remotePage.intValue = page
                        remotePageCount.intValue = r.pageCount.coerceAtLeast(1)
                        // v1.0.7：启动缓存优先——第 1 页成功就存一份，下次启动先显示它
                        if (page == 1) saveCachedBrowse(remoteVideos.toList())
                        // v1.0.33：分类 await 回来再验一次代号（await 期间
                        // 可能已有新一轮开始，旧分类不能覆盖新分类）。
                        if (!isCurrent()) return@launch
                        if (remoteCats.isEmpty()) {
                            if (okSource?.api == source.api) {
                                val cats = catsJob?.await()
                                if (cats != null) {
                                    remoteCats.clear()
                                    remoteCats.addAll(cats.first)
                                    remoteCatsFallback.value = false
                                } else {
                                    remoteCatsFallback.value = true
                                }
                            } else {
                                when (val r = MacCms.categoriesDetailed(okSource?.api ?: source.api, siteHeaders = macSiteHeaders(okSource ?: source))) {
                                    is MacCms.CategoriesOutcome.Ok -> {
                                        remoteCats.clear()
                                        remoteCats.addAll(r.cats)
                                        remoteCatsFallback.value = false
                                    }
                                    is MacCms.CategoriesOutcome.Err -> {
                                        remoteCatsFallback.value = true
                                    }
                                }
                            }
                        }
                    }
                    "爬虫" -> {
                        // v1.0.12 蜘蛛站：分类（homeContent）与列表（categoryContent）
                        // 并行拉（同 P1 的做法）；jar 加密壳/类找不到/init 报错时
                        // 抛 SpiderLoadException，外层 catch 把真实原因写进 remoteError，
                        // 不谎称“没有影片”。
                        val catsJob = if (page == 1 && remoteCats.isEmpty()) {
                            async(Dispatchers.IO) {
                                runCatchingExceptCancellation { spiderCategories(source) }
                            }
                        } else null
                        // v1.0.27：drpy 筛选（与分类同一次 home 调用，不多发请求）。
                        val filtersJob = if (page == 1) {
                            async(Dispatchers.IO) {
                                runCatchingExceptCancellation { spiderFilters(source) }
                            }
                        } else null
                        // v1.0.84：默认视图第 1 页先试 homeContent 的推荐列表
                        // （TVBoxOS getSort HOME_REC 默认开：homeContent 的
                        // "list" 就是首页推荐；没有才走 categoryContent）。
                        // 以前 App 从不读它，homeContent 带 list 但空 tid
                        // 浏览为空的站，首页就是空的。非空才用，空了回退
                        // 现行浏览（含空 tid 重试）；选了具体分类时不走这里。
                        val homeList = if (page == 1 && typeId.isBlank()) {
                            // runCatchingExceptCancellation 直接返回 T?（不是 Result），
                            // 失败返 null，不用 .getOrNull()。
                            runCatchingExceptCancellation { spiderHomeList(source) } ?: emptyList()
                        } else emptyList()
                        val pageResult = if (homeList.isNotEmpty()) {
                            SpiderJson.SpiderPage(homeList, page = 1, pageCount = 1, pageFull = false)
                        } else {
                            spiderBrowse(source, typeId, page, spiderExtend.value)
                        }
                        // v1.0.33：同 MacCMS 分支，网络回来先验代号。
                        if (!isCurrent()) return@launch
                        if (page == 1) remoteVideos.clear()
                        // v1.0.43 P2-4：同上，先取 id 集合再过滤。
                        val seenSpiderIds = remoteVideos.map { it.id }.toHashSet()
                        val fresh = pageResult.videos
                            .filter { v -> seenSpiderIds.add(v.id) }
                        remoteVideos.addAll(fresh)
                        remotePage.intValue = pageResult.page.coerceAtLeast(1)
                        remotePageCount.intValue = pageResult.pageCount.coerceAtLeast(1)
                        // v1.0.43 P2-22：JS 源 pageCount 恒为当前页，满页标志
                        // 另外记（见 hasMoreBrowsePages）。
                        lastSpiderPageFull.value = pageResult.pageFull
                        if (page == 1) saveCachedBrowse(remoteVideos.toList())
                        if (remoteCats.isEmpty()) {
                            val cats = catsJob?.await()
                            if (cats != null) {
                                remoteCats.clear()
                                remoteCats.addAll(cats)
                                remoteCatsFallback.value = false
                            } else {
                                remoteCatsFallback.value = true
                            }
                        }
                        if (page == 1) {
                            spiderFilterGroups.value = filtersJob?.await() ?: emptyMap()
                        }
                    }
                    "网站" -> {
                        val (body, finalUrl) = PageParser.fetchPage(
                            source.api,
                            PageParser.originOf(source.api) + "/",
                            PageParser.BROWSER_UA,
                        )
                        // v1.0.33：同上，网络回来先验代号。
                        if (!isCurrent()) return@launch
                        val links = PageParser.extractVideoLinks(body, finalUrl)
                        if (page == 1) remoteVideos.clear()
                        links.forEach { (title, link) ->
                            val v = Video(
                                // v1.0.43 P0-5：网站 id 改稳定键 "web:<链接哈希>"——
                                // 以前 "web:<源名>:<下标>:<hashCode>" 含列表下标，
                                // 源站列表顺序一变同一 id 就指向另一部片。
                                id = stableWebVideoId(link),
                                title = title, category = "解析", type = "解析",
                                year = 2026, region = "", genre = "", rating = 0f,
                                status = "", badge = "", episodes = 1, desc = link,
                                hot = 0, c1 = 0xFF2B4C7E, c2 = 0xFF6A8FC2, playPage = link,
                            )
                            setTempVideo(v)
                            remoteVideos.add(v)
                        }
                        remotePageCount.intValue = 1
                        if (links.isEmpty()) remoteError.value = "已打开页面，但没识别到影片列表（可能是 JS 渲染）"
                    }
                    else -> remoteError.value = "该源类型暂不支持在线浏览"
                }
                // v1.0.71 S2：列表回来了——海报 host DNS 预热 + 可视区外
                // 1 屏海报预取（见 prefetchPosterHostsAndImages；home 快捷
                // 路径提前 return，走不到这里，已在那处单独触发）。
                if (isCurrent()) prefetchPosterHostsAndImages(remoteVideos.toList(), page, browseBeforeCount, silent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // v1.0.9：静默预取失败不写 remoteError（不闪红字），
                // 正常翻页路径会重试同一页。
                // v1.0.33：过期轮次的失败也不写——新一轮正在跑时旧轮的
                // 报错不能把新轮的列表清掉。
                if (!silent && isCurrent()) {
                    if (page == 1) remoteVideos.clear()
                    remoteError.value = "拉取失败：${e.message}"
                }
            } finally {
                // v1.0.33：过期轮次不碰旗标——新一轮正在跑时旧轮的 finally
                // 不能把新轮的 loading 误关（见入口的 prefetchInFlight
                // 同步改法）；只有最新一轮才复位自己的旗标。
                if (isCurrent()) {
                    if (!silent) {
                        remoteLoading.value = false
                        if (page > 1) remoteLoadingMore.value = false
                    } else {
                        prefetchInFlight = false
                    }
                }
            }
        }
    }

    /**
     * v1.0.71 S2：取消在途海报预取——切源/切分类时 loadBrowse 入口调，
     * 新一轮预取开始时也调；在途 Coil 请求随任务取消在 finally 里 dispose。
     */
    /** v1.0.90：起播时由播放器调用，取消海报预取不抢播放带宽。 */
    fun cancelPosterPrefetch() {
        posterPrefetchJob?.cancel()
        posterPrefetchJob = null
    }

    /**
     * v1.0.71 S2：当前网络是否适合预取海报——仅 WiFi 或不限流量时预取
     * （用户在意耗电与流量；DNS 预热不走这条判定，见下）。
     * 无 Context / 拿不到网络能力时按“不适合”处理（fail-closed，不预取）。
     */
    private fun isUnmeteredConnection(): Boolean {
        val ctx = appCtx ?: return false
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * v1.0.71 S2：海报 host DNS 预热 + 可视区外约 1 屏海报预取。
     * - 预热：对当页全部海报 URL 取 host 去重，调一次 AppDns.prewarm()
     *   （只 lookup、不建连，失败静默；不论计费与否都做，DNS 查询本身
     *   几乎不耗流量）；在 Dispatchers.IO 上跑（prewarm 是同步 lookup，
     *   不能占主线程）。
     * - 预取：只预取 posterPrefetchTargets 算出的窗口（约 1 屏，不预取
     *   整页/下一页全部），仅 WiFi/不限流量时做；请求与 Screens.kt 的
     *   海报请求同 .size(360,540)、同缓存键、同 Referer 档位 0，落进
     *   同一份 Coil 磁盘缓存，下滑时直接命中。失败静默（Coil 失败不抛，
     *   只是不进缓存；AsyncImage 到时照常自己拉）。
     * - 取消：任务由 posterPrefetchJob 跟踪，切源/切分类时取消；在途
     *   请求在 finally 里 dispose（Coil 的 enqueue 是 fire-and-forget，
     *   只取消协程拦不住已发出的请求）。
     * 注意：不要把本函数挂成 browseJob 的子任务——browseJob 的 finally
     * （remoteLoading 复位）要等子任务全部完成，预取拖几秒会拖住加载
     * 态；所以它走 Store.scope 上的独立任务。
     */
    private fun prefetchPosterHostsAndImages(
        videos: List<Video>,
        page: Int,
        beforeCount: Int,
        silent: Boolean,
    ) {
        cancelPosterPrefetch()
        val snapshot = videos.toList()
        if (snapshot.isEmpty()) return
        posterPrefetchJob = scope.launch(Dispatchers.IO) {
            // DNS 预热：当页全部海报 host 去重后一次 lookup。
            runCatching {
                AppDns.prewarm(
                    AppDns.hostsOf(snapshot.mapNotNull { normalizePicUrl(it.pic).takeIf { u -> u.isNotEmpty() } }),
                )
            }
            // 海报预取：节流判定（纯函数见 posterPrefetchAllowed）。
            val ctx = appCtx ?: return@launch
            val targets = posterPrefetchTargets(
                snapshot,
                page,
                beforeCount,
                skipVisibleCount = if (silent && page > 1) 0 else POSTER_FIRST_SCREEN_COUNT,
            )
            if (!posterPrefetchAllowed(isUnmeteredConnection(), targets.size)) return@launch
            val loader = runCatching { coil.Coil.imageLoader(ctx) }.getOrNull() ?: return@launch
            val disposables = mutableListOf<coil.request.Disposable>()
            try {
                for (v in targets) {
                    ensureActive()
                    val pic = normalizePicUrl(v.pic)
                    if (pic.isEmpty()) continue
                    // v1.0.77：TVBox @-后缀——干净地址 + 显式头（见
                    // stripPicUrlSuffixes，与海报卡同款；后缀自带的
                    // Referer 优先于档位 0）。
                    val (cleanPic, prefetchHeaders) = stripPicUrlSuffixes(pic)
                    val req = ImageRequest.Builder(ctx)
                        .data(cleanPic)
                        .size(Size(360, 540))
                        .memoryCacheKey(normalizedPosterCacheKey(cleanPic))
                        .diskCacheKey(normalizedPosterCacheKey(cleanPic))
                        .diskCachePolicy(CachePolicy.ENABLED)
                        .apply {
                            for ((k, hv) in prefetchHeaders) {
                                if (k.equals("Referer", ignoreCase = true)) continue
                                if (hv.isNotEmpty()) addHeader(k, hv)
                            }
                            // 与 Screens.kt 海报请求同款 Referer 档位 0
                            // （源站 origin）；空串 = 不带 Referer。
                            val r = prefetchHeaders["Referer"]
                                ?: posterRefererAttempt(cleanPic, v.picReferer, 0)
                            r?.takeIf { it.isNotEmpty() }?.let { addHeader("Referer", it) }
                        }
                        .build()
                    disposables += loader.enqueue(req)
                }
            } finally {
                // 取消时 dispose 在途请求（正常完成时不 dispose——
                // 请求已发出、结果进缓存正是想要的）。
                if (!isActive) disposables.forEach { runCatching { it.dispose() } }
            }
        }
    }

    /**
     * v1.0.7 真分页下一页：上滑到底时调这个，不要在 UI 里自己算页码。
     * 有下一页才发请求（remotePage < remotePageCount，源站真值，3398 页那种
     * 也照拉，不设 54/100 之类硬上限）；正在拉时不重复发；失败不推进页码。
     */
    fun loadNextBrowsePage() {
        val src = currentSource.value ?: displaySource() ?: return
        // v1.0.9：预取在途时不重复发（数据马上就到，等它就行）
        if (remoteLoading.value || prefetchInFlight) return
        if (remotePage.intValue >= remotePageCount.intValue) return
        loadBrowse(src, remoteTypeId.value, remotePage.intValue + 1)
    }

    // v1.0.43 P2-0：searchRemote 已删（死代码，调用方已全部改走 searchAll）。

    /** 真实解析 TVBox / 猫影视格式 JSON（v1.0.11 按 TVboxOSC 重做，见 BoxConfig.kt）：
     *  解析逻辑全在 BoxConfigParser（纯 JVM，可单测），这里只做落库：
     *  站点按 api 去重入库、parses 按地址去重入库、lives 存进 liveGroups 备查。
     *  baseUrl：从地址导入时传配置地址，站点的相对 api 按它补全。
     *  v1.0.12 诚实导入：结果分“可用 / 不可用”报；爬虫源在 jar 检测前算
     *  “待检测”（不直接算可用），jar 检测完由 probeSpiderJar 更新结论；
     *  直播组里是播放列表地址（.m3u/.txt）时只报组数，不谎报频道数。 */
    fun parseBoxJson(text: String, baseUrl: String = ""): BoxParseResult {
        val cfg = BoxConfigParser.parse(text, baseUrl)
        if (cfg.error != null) {
            return BoxParseResult(0, 0, 0, emptyList(), cfg.error)
        }
        // v1.0.15 阶段 1：蜘蛛站 → 真实站映射表（SpiderSiteMap）已删除——
        // 它内置真实站地址，违反总约束；csp 站一律按爬虫落库，等蜘蛛 jar
        // 加载（阶段 5）。落库走批量 addSources（一次写盘）。
        // 逐站状态（可用 / 需要 JS / 需要 jar / 不支持 + 原因）进 reports，
        // 供导入结果页展示；站点总数按配置算（不是按本次新加数，重复导入
        // 新加 0 个也不会报成“可用 0 个”）。
        val toAdd = mutableListOf<VideoSource>()
        val reports = mutableListOf<ImportSiteReport>()
        var jsCount = 0
        var pyCount = 0
        cfg.sites.forEach { s ->
            if (s.kind == "js") jsCount++
            if (s.kind == "py") pyCount++
            val classJson = if (s.classList.isEmpty()) "" else JSONArray().apply {
                s.classList.forEach { (id, name) ->
                    put(JSONObject().put("type_id", id).put("type_name", name))
                }
            }.toString()
            // v1.0.103：TVBox 内嵌 Node 两种形态改写成 node:// 源——
            // 单站 api 就是 index.js.md5，或 spider 字段是 md5 + csp 站。
            val nodeConfigUrl = when {
                s.kind == "node" -> s.api
                s.kind == "csp" && BoxConfigParser.isNodeConfigUrl(cfg.spider) -> cfg.spider
                else -> ""
            }
            val isNodeSite = nodeConfigUrl.isNotEmpty()
            toAdd.add(
                VideoSource(
                    s.name,
                    if (isNodeSite) NodeConfig.apiFor(nodeConfigUrl, s.key) else s.api,
                    if (isNodeSite) "爬虫" else s.appType, s.categories, "",
                    key = if (isNodeSite) NodeConfig.keyFor(nodeConfigUrl, s.key) else s.key,
                    searchable = s.searchable, quickSearch = s.quickSearch,
                    playUrl = s.playUrl,
                    ext = if (isNodeSite) NodeConfig.encodeExt(
                        NodeConfig.NodeExt(nodeConfigUrl, "", s.key, "/spider/${s.key}/3", s.ext),
                    ) else s.ext,
                    jar = s.jar, filterable = s.filterable, header = s.headers,
                    playerType = s.playerType, click = s.click,
                    classJson = classJson, filtersJson = s.filtersJson,
                    // v1.0.77：取播放地址超时（秒）随源配置一起入库。
                    timeout = s.timeout,
                ),
            )
            reports.add(
                ImportSiteReport(
                    s.name, s.api,
                    ImportFormat.stateForSite(s.kind, s.usable, s.reason, cfg.spider),
                    ImportFormat.reasonForSite(s.kind, s.usable, s.reason, cfg.spider),
                ),
            )
        }
        // v1.0.89：导入去重——同址跳过并计数，重名不同址保留并计数。
        val beforeApis = sources.map { it.api }.toSet()
        val dedupePlan = addSourcesWithReport(toAdd)
        val added = dedupePlan.added
        val addedApis = added.map { it.api }.toSet()
        val mergedApis = if (dedupePlan.mergedExisting > 0) {
            toAdd.map { it.api }.filter { it in beforeApis }.toSet()
        } else {
            emptySet()
        }
        val (alreadyExistsNotes, nameKeptNotes) =
            classifySourceImportConflicts(toAdd, addedApis, sources.toList(), mergedApis)
        val dedupeNotesExtra = mutableListOf<String>()
        val dedupeNotesBase = buildList {
            if (dedupePlan.mergedExisting > 0) {
                add("已合并更新 ${dedupePlan.mergedExisting} 个已有源（保留启用状态/自定义名/本地超时）")
            }
            if (dedupePlan.skippedDuplicates > 0) {
                add("跳过 ${dedupePlan.skippedDuplicates} 个重复源（地址相同）")
            }
            if (dedupePlan.sameNameKept > 0) {
                add("有 ${dedupePlan.sameNameKept} 个源与已有源重名但地址不同，已保留")
            }
        }
        // 走蜘蛛 jar 的站（kind == csp；JS 蜘蛛 type 3 但 kind 是 js，不算）。
        val spiderCount = cfg.sites.count { it.kind == "csp" }
        var addedParses = 0
        var parsesChanged = false
        val parseExistsNotes = mutableListOf<String>()
        cfg.parses.forEach { p ->
            // v1.0.23：配置的 type/ext 一起带上（type 缺省 1、ext 里
            // 的 flag/flags 变成线路限制），不要只存 name+url。
            // v1.0.86：ext.header/click 与顶层 header/click 一并带上。
            val incoming = MacCms.ParseEndpoint.of(
                p.name, p.url, p.type, p.ext, p.header, p.click,
            )
            val idx = this.parses.indexOfFirst { it.url == p.url }
            if (idx < 0) {
                this.parses.add(incoming)
                addedParses++
                parsesChanged = true
            } else {
                // v1.0.86：重导入时把新配置的 type/flags/header/click
                // 合并进已存接口——老用户靠重导入补齐以前丢掉的
                // header/click，不能因为 url 已存在就整条丢弃。
                val old = this.parses[idx]
                val merged = old.copy(
                    type = incoming.type,
                    flags = (old.flags + incoming.flags).distinct(),
                    header = MacCms.mergeHeaders(old.header, incoming.header),
                    click = incoming.click.ifEmpty { old.click },
                )
                if (merged != old) {
                    this.parses[idx] = merged
                    parsesChanged = true
                }
                // v1.0.47 P2-7：同 url 的解析接口静默丢弃也记一句。
                parseExistsNotes.add("解析接口「${p.name}」已存在，未重复导入")
            }
        }
        if (parsesChanged) saveParses()
        // v1.0.86：顶层 flags 合并持久化（多配置累积，不互相覆盖）。
        if (cfg.flags.isNotEmpty()) {
            val mergedFlags = (vipFlags + cfg.flags.map { it.trim() })
                .filter { it.isNotEmpty() }.distinct()
            if (mergedFlags != vipFlags) {
                vipFlags = mergedFlags
                saveVipFlags()
            }
        }
        // v1.0.101：rules 合并——新规则优先、同 host+kind 替换、
        // 超限丢弃并报告（mergeBoxRules）。
        var rulesDropped = 0
        if (cfg.rules.isNotEmpty()) {
            val (mergedRules, dropped) = mergeBoxRules(sniffRules, cfg.rules)
            rulesDropped = dropped
            if (mergedRules != sniffRules) {
                sniffRules = mergedRules
                saveSniffRules()
            }
            if (dropped > 0) {
                dedupeNotesExtra.add("rules 超过上限，丢弃 $dropped 条旧规则")
            }
        }
        // v1.0.29 P0-5：导入配置不再无条件清掉原有直播——新配置没有 lives
        // 就不动原数据；有就按组名覆盖（同名组整组替换，不同组追加，
        // 见 replaceLiveGroups），随后立即 saveLiveGroups 持久化。
        var liveDedupe = LiveDedupePlan(liveGroups.toList(), 0, 0)
        if (cfg.lives.isNotEmpty()) {
            liveDedupe = mergeLiveGroups(cfg.lives)
            // v1.0.27：配置里的 lives 也持久化（之前只进内存，重启就丢）。
            saveLiveGroups()
            bumpEpgUrlsVersion()
        }
        // v1.0.12：直播频道数不再导入时谎报——组里是播放列表地址（.m3u/.txt）
        // 时真频道数要打开直播页拉取后才知道；只有 group/channels 形态的
        // 才按 channels 计数。
        val livesArePlaylists = cfg.lives.any { g ->
            g.channels.any { c -> c.urls.any { isPlaylistUrl(it) } }
        }
        val livesChannels = if (livesArePlaylists) 0 else cfg.lives.sumOf { it.channels.size }
        // v1.0.12：spider 字段持久化（jar 地址 + 配置地址），供蜘蛛加载用；
        // 有 spider 字段就后台检测 jar，结论进 importedInfo（导入结果行）。
        if (cfg.spider.isNotEmpty()) {
            spiderField = cfg.spider
            spiderBaseUrl = baseUrl
            prefs.edit().putString("spider_field", spiderField).putString("spider_base_url", baseUrl).apply()
            probeSpiderJar()
        }
        if (cfg.sites.isEmpty()) {
            lastImportReport.value = ImportReport(
                emptyList(), cfg.parses.size, cfg.lives.size, livesArePlaylists,
                errors = listOf("没有解析到站点（sites 为空）") + dedupeNotesBase + dedupeNotesExtra + alreadyExistsNotes + parseExistsNotes,
                liveGroupNames = cfg.lives.map { it.name },
                skippedDuplicates = dedupePlan.skippedDuplicates,
                sameNameKept = dedupePlan.sameNameKept,
                liveSkippedDuplicates = liveDedupe.skippedDuplicates,
            )
            return BoxParseResult(
                0, cfg.parses.size, cfg.lives.size, emptyList(),
                "没有解析到站点（sites 为空）", livesChannels, cfg.rules.size,
                livesArePlaylists,
                liveGroupNames = cfg.lives.map { it.name },
                siteReports = reports, jsSites = jsCount, pySites = pyCount,
                skippedDuplicates = dedupePlan.skippedDuplicates,
                sameNameKept = dedupePlan.sameNameKept,
                liveSkippedDuplicates = liveDedupe.skippedDuplicates,
                liveSameNameUpdated = liveDedupe.sameNameUpdated,
                mergedExisting = dedupePlan.mergedExisting,
                rulesDropped = rulesDropped,
            )
        }
        // 可用数按配置里的站算（不是按本次新加数）；站点总数也按配置算。
        val usableCount = cfg.sites.count { it.usable }
        val unusableCount = cfg.sites.size - usableCount
        val livesText = if (cfg.lives.isNotEmpty()) {
            if (livesArePlaylists) " · ${cfg.lives.size} 个直播组（频道在直播页打开时拉取）"
            else " · ${cfg.lives.size} 个直播组（$livesChannels 个频道）"
        } else ""
        val spiderText = if (spiderCount > 0) "；其中 $spiderCount 个是爬虫源，正在检测蜘蛛 jar…" else ""
        val jsPyText = buildString {
            if (jsCount > 0) append("；其中 $jsCount 个是 JS 蜘蛛（需在我的页里开启 JS 扩展后可用）")
            if (pyCount > 0) append("；其中 $pyCount 个是 Python 蜘蛛（暂不支持）")
        }
        val dedupeText = buildString {
            if (dedupePlan.skippedDuplicates > 0) append("；跳过 ${dedupePlan.skippedDuplicates} 个重复源")
            if (dedupePlan.sameNameKept > 0) append("；${dedupePlan.sameNameKept} 个重名源已保留")
            if (liveDedupe.skippedDuplicates > 0) append("；跳过 ${liveDedupe.skippedDuplicates} 个重复直播组")
        }
        importedInfo.value =
            "已导入 ${cfg.sites.size} 个站点（可用 $usableCount 个 / 不可用 $unusableCount 个） · ${cfg.parses.size} 个解析接口$livesText$spiderText$jsPyText$dedupeText"
        lastImportSummary = importedInfo.value
        lastImportReport.value = ImportReport(
            reports, cfg.parses.size, cfg.lives.size, livesArePlaylists,
            errors = dedupeNotesBase + dedupeNotesExtra + nameKeptNotes + alreadyExistsNotes + parseExistsNotes,
            liveGroupNames = cfg.lives.map { it.name },
            skippedDuplicates = dedupePlan.skippedDuplicates,
            sameNameKept = dedupePlan.sameNameKept,
            liveSkippedDuplicates = liveDedupe.skippedDuplicates,
        )
        return BoxParseResult(
            cfg.sites.size, cfg.parses.size, cfg.lives.size, added, null,
            livesChannels, cfg.rules.size, livesArePlaylists,
            liveGroupNames = cfg.lives.map { it.name },
            siteReports = reports, jsSites = jsCount, pySites = pyCount,
            skippedDuplicates = dedupePlan.skippedDuplicates,
            sameNameKept = dedupePlan.sameNameKept,
            liveSkippedDuplicates = liveDedupe.skippedDuplicates,
            liveSameNameUpdated = liveDedupe.sameNameUpdated,
            mergedExisting = dedupePlan.mergedExisting,
            rulesDropped = rulesDropped,
        )
    }

    // ---------- v1.0.15 阶段 1：多格式导入分发（粘贴 / 本地文件 / 网址） ----------

    /** 把识别出的动作逐个执行，汇总成一份 ImportReport（导入结果页用）。 */
    private suspend fun executeImportActions(
        actions: List<ImportAction>,
        baseUrl: String,
        groupName: String,
    ): ImportReport = withContext(Dispatchers.IO) {
        val reports = mutableListOf<ImportSiteReport>()
        val errors = mutableListOf<String>()
        var parses = 0
        var lives = 0
        var livesArePlaylists = false
        var liveChannels = 0
        // v1.0.89：去重计数汇总（配置/粘贴/文件各入口同一口径）。
        var skippedDuplicates = 0
        var sameNameKept = 0
        var liveSkippedDuplicates = 0
        // v1.0.47 P1-14：当次导入的验活剔除数从 0 起算（后台验活完成
        // 后由 accumulateLiveSkipped 累加并刷新 lastImportReport）。
        // v1052 part3 P2-03：清零的同时先取消上一轮在途验活、世代号 +1——
        // 以前清零在先、取消在后（要到 LiveList 分支调 startLiveProbeFilter
        // 时才取消），上一轮验活正好在窗口内完成会把旧剔除数累加进新一轮。
        importProbeGeneration++
        val importGen = importProbeGeneration
        cancelLiveProbe()
        importLiveSkipped = 0
        val liveGroupNames = ArrayList<String>()
        for (action in actions) {
            when (action) {
                is ImportAction.JsonConfig -> {
                    // v1.0.27 闪退修：parseBoxJson 会改 sources/parses/
                    // liveGroups 快照状态，回主线程跑；解析本身是小 JSON，
                    // 主线程可承受（见下两处同类修复）。
                    val r = withContext(uiDispatcher) { parseBoxJson(action.text, baseUrl) }
                    if (r.error != null) errors.add(r.error)
                    skippedDuplicates += r.skippedDuplicates
                    sameNameKept += r.sameNameKept
                    liveSkippedDuplicates += r.liveSkippedDuplicates
                    reports.addAll(r.siteReports)
                    parses += r.parses
                    lives += r.lives
                    livesArePlaylists = livesArePlaylists || r.livesArePlaylists
                    // JSON 配置里的 lives 分组名（频道数要等直播页拉取）
                    r.liveGroupNames.forEach { g ->
                        if (g.isNotEmpty() && !liveGroupNames.contains(g)) liveGroupNames.add(g)
                    }
                }
                is ImportAction.LiveList -> {
                    val parsed = LivePlaylist.parse(action.text, groupName)
                    if (parsed.isEmpty()) {
                        errors.add("直播列表${action.fileName.ifEmpty { "（粘贴内容）" }}里没有可用的频道")
                    } else {
                        // v1.0.27：先落库再后台验活——之前是导入时对 340 个
                        // 频道全量重探（16 路并行、每地址单独超时），缓存
                        // 作废后慢网上要等好几分钟，导入一直卡在“正在拉取…”
                        // （用户 1.0.26 实测）。现在解析完立刻入库、显示出
                        // 来，验活放后台慢慢做（带进度 + 180 秒硬上限），
                        // 不可播的验出来再剔掉；导入报告里的频道数是解析数，
                        // 剔除数由直播页“已隐藏 N 个”显示。
                        // v1.0.27 闪退修：addLiveGroup 改 liveGroups 快照
                        // 状态，回主线程跑（导入协程本身在 IO，见上）。
                        val livePlan = withContext(uiDispatcher) { addLiveGroup(groupName, parsed) }
                        liveSkippedDuplicates += livePlan.skippedDuplicates
                        if (livePlan.skippedDuplicates > 0) {
                            errors.add("跳过 ${livePlan.skippedDuplicates} 个重复直播组（地址相同）")
                        }
                        // v1.0.29 P0-3：导入时才做持久化剔除（刚导入的那批，
                        // 不是用户旧数据）；打开页的重探只隐藏不删。
                        // v1.0.47 P1-14：验活完成回调把剔除数累加进当次
                        // 导入的 liveSkipped 并刷新 lastImportReport。
                        startLiveProbeFilter(parsed, persistRemoval = true) { removed ->
                            accumulateLiveSkipped(removed, importGen)
                        }
                        lives++
                        liveChannels += parsed.size
                        parsed.map { it.group }.distinct().forEach { g ->
                            if (!liveGroupNames.contains(g)) liveGroupNames.add(g)
                        }
                    }
                }
                is ImportAction.DrpyScript -> {
                    // v1.0.47 P2-6：超 512KB 的脚本不落库、不建源，直接进 errors。
                    if (action.text.toByteArray().size > JsSpider.MAX_REMOTE_JS_BYTES) {
                        errors.add("drpy 脚本 ${action.fileName} 超过 512KB，未导入")
                    } else {
                        // v1.0.47 P1-5：脚本名规范化——只取最后一段再过滤（见
                        // normalizeDrpyScriptName，与 JsSpider.scriptFileNameFor
                        // 的 drpy:// 分支同款公式）；api 与 key 同步用规范化后的名，
                        // 否则 ZIP 里 folder/player.js 写成 player.js、读侧却算
                        // 成 folderplayer.js，站加了永远找不到脚本。
                        val name = normalizeDrpyScriptName(action.fileName)
                            .removeSuffix(".js").ifEmpty { "drpy" }
                        val api = "drpy://$name"
                        // v1052 part2 P2-09（Store 侧）：跨次导入同名脚本内容不同
                        // 时不再静默覆盖——先导入的站会被后导入的同名脚本顶掉，
                        // 两个站都错且报告全是成功；内容相同则照常走保存流程。
                        val existingDrpy = drpyScriptFile(action.fileName)
                            ?.takeIf { it.exists() }
                            ?.let { f -> try { f.readText() } catch (_: Exception) { null } }
                        if (existingDrpy != null && existingDrpy != action.text) {
                            errors.add("drpy 脚本 $name 已存在且内容不同，未覆盖（先导入的脚本仍在用）")
                        } else if (saveDrpyScript(action.fileName, action.text)) {
                            if (sources.none { it.api == api }) {
                                // v1.0.27 闪退修：addSource 改 sources 快照状态，
                                // 回主线程跑（导入协程本身在 IO）。
                                // v1.0.43 P0-5：同名冲突时 addSource 报错就如实报，
                                // 不谎称已导入。
                                val err = withContext(uiDispatcher) { addSource(VideoSource(name, api, "爬虫", emptyList(), key = "drpy_$name")) }
                                if (err != null) {
                                    errors.add("drpy 脚本 $name：$err")
                                } else {
                                    reports.add(
                                        ImportSiteReport(
                                            name, api, ImportSiteState.NEEDS_JS,
                                            "JS 蜘蛛（drpy 脚本已保存），需在我的 → 扩展里开启 JS 扩展后可用",
                                        ),
                                    )
                                }
                            } else {
                                reports.add(
                                    ImportSiteReport(
                                        name, api, ImportSiteState.NEEDS_JS,
                                        "JS 蜘蛛（drpy 脚本已保存），需在我的 → 扩展里开启 JS 扩展后可用",
                                    ),
                                )
                            }
                        } else {
                            errors.add("drpy 脚本 ${action.fileName} 保存失败，未导入")
                        }
                    }
                }
                is ImportAction.PythonScript -> {
                    errors.add("Python 脚本 ${action.fileName}：需要 Python 运行时，本 App 不支持（不内嵌 Python），未导入")
                }
                is ImportAction.Unsupported -> errors.add(
                    if (action.fileName.isNotEmpty()) "${action.fileName}：${action.reason}" else action.reason,
                )
            }
        }
        ImportReport(
            reports, parses, lives, livesArePlaylists, errors,
            liveChannels = liveChannels, liveGroupNames = liveGroupNames,
            liveSkipped = importLiveSkipped,
            skippedDuplicates = skippedDuplicates,
            sameNameKept = sameNameKept,
            liveSkippedDuplicates = liveSkippedDuplicates,
        )
    }

    /** M3U/TXT 直播列表按分组进 liveGroups（v1.0.31：覆盖式——同名组
     * 整组替换，见 replaceLiveGroups；不同名组追加）。 */
    private fun addLiveGroup(
        defaultName: String,
        channels: List<LivePlaylist.LiveChannel>,
    ): LiveDedupePlan {
        val incoming = channels.groupBy { it.group.ifEmpty { defaultName } }.map { (gname, chans) ->
            // v1.0.27：tvgId 也存进 BoxLiveChannel——导入的 M3U 列表下次
            // 打开不再重解析文本，EPG 仍能按 tvg-id 匹配。
            BoxLiveGroup(gname, "", chans.map { BoxLiveChannel(it.name, it.tvgId, "", "", listOf(it.url), listOf("源1"), it.headers) })
        }
        // v1.0.89：直播导入去重（同地址集合的组跳过并计数）。
        val plan = planLiveGroupDedupe(liveGroups.toList(), incoming)
        liveGroups.clear()
        liveGroups.addAll(plan.merged)
        // v1.0.27：改动即持久化（之前只进内存，重启就丢）。
        saveLiveGroups()
        bumpEpgUrlsVersion()
        return plan
    }

    /** drpy 脚本存到 filesDir/imported-drpy/（阶段 4 的 JsSpider 从这里读）。
     * 文件名规范化见 normalizeDrpyScriptName（v1.0.47 P1-5：只取最后一段
     * 再过滤，与 JsSpider.scriptFileNameFor 的 drpy:// 分支同款公式）。 */
    /** v1052 part2 P2-09：drpy 脚本落盘的目标文件（与 saveDrpyScript 同款路径算法）。 */
    private fun drpyScriptFile(fileName: String): File? {
        val ctx = appCtx ?: return null
        val dir = File(ctx.filesDir, "imported-drpy")
        val safe = normalizeDrpyScriptName(fileName).takeIf { it.isNotEmpty() } ?: "drpy.js"
        return File(dir, if (safe.endsWith(".js")) safe else "$safe.js")
    }

    private fun saveDrpyScript(fileName: String, text: String): Boolean {
        val target = drpyScriptFile(fileName) ?: return false
        return try {
            target.parentFile?.mkdirs()
            target.writeText(text)
            true
        } catch (_: Exception) {
            false
        }
    }

    /** 粘贴内容导入：按内容识别格式（JSON / M3U / TXT / drpy / PY）。
     * v1.0.23：整段就是一个 http(s) 网址时不报格式错，直接按地址拉取
     * （importFromUrl，复用同一套拉取与识别逻辑；网址该填地址栏，
     * 但贴错框也不该只报一句看不懂的“无法识别的文件格式”）。 */
    suspend fun importText(text: String): ImportReport {
        // v1.0.101：粘贴内容大小上限（与文件导入同口径）。
        if (text.length > ImportFormat.MAX_IMPORT_BYTES) {
            val report = ImportReport(
                emptyList(), 0, 0, false,
                errors = listOf("粘贴内容超过 16 MB 上限"),
            )
            lastImportReport.value = report
            return report
        }
        val t = text.trim()
        if (ImportFormat.isSingleUrl(t)) return importFromUrl(t)
        val report = executeImportActions(ImportFormat.planText(text), "", "导入直播")
        lastImportReport.value = report
        return report
    }

    /** 本地文件导入：按内容识别格式，ZIP 递归分发。fileName 用于分组名与报错。
     * v1.0.72：先试本地包（LocalPackageImport）——zip 里含 TVBox 配置
     * 且配置引用了包内相对文件（spider / .py / .js api / 站级 jar）
     * 时，解包到 filesDir/local-packages/、相对路径按解包目录解析、
     * jar/py 缓存预种好，再走 parseBoxJson 落库；不是本地包、或
     * appCtx 还没拿到时，原有 plan() 路径一字不动。 */
    suspend fun importBytes(bytes: ByteArray, fileName: String): ImportReport {
        // v1.0.101：文件大小上限在本地包尝试之前判（以前先解包）。
        if (bytes.size > ImportFormat.MAX_IMPORT_BYTES) {
            val report = ImportReport(
                emptyList(), 0, 0, false,
                errors = listOf("文件超过 16 MB 上限"),
            )
            lastImportReport.value = report
            return report
        }
        val ctx = appCtx
        if (ctx != null) {
            val attempt = withContext(Dispatchers.IO) {
                LocalPackageImport.attemptImport(bytes, ctx.filesDir, fileName)
            }
            when (attempt) {
                is LocalPackageImport.Attempt.Ready -> {
                    val report = importPreparedLocalPackage(attempt.pkg)
                    lastImportReport.value = report
                    return report
                }
                is LocalPackageImport.Attempt.Failed -> {
                    val report = ImportReport(
                        emptyList(), 0, 0, false,
                        errors = listOf(attempt.reason),
                    )
                    lastImportReport.value = report
                    return report
                }
                LocalPackageImport.Attempt.NotLocalPackage -> Unit
            }
        }
        val groupName = fileName.substringAfterLast('/').substringBeforeLast('.').ifEmpty { "导入直播" }
        val report = executeImportActions(ImportFormat.plan(bytes, fileName), "", groupName)
        lastImportReport.value = report
        return report
    }

    /** v1.0.72：本地包落库（LocalPackageImport 已解包 + 改写 + 预种缓存，
     * 这里只调 parseBoxJson 落库并汇总报告）。parseBoxJson 会改 sources/
     * parses/liveGroups 快照状态，回主线程跑（与 executeImportActions
     * 的 JsonConfig 分支同款原因）。 */
    private suspend fun importPreparedLocalPackage(pkg: LocalPackageImport.PreparedPackage): ImportReport {
        // v1.0.101：包内多个配置逐个落库并汇总。
        val texts = pkg.configTexts.ifEmpty { listOf(pkg.configText) }
        val reports = mutableListOf<ImportSiteReport>()
        val errors = mutableListOf<String>()
        var parses = 0
        var lives = 0
        var livesArePlaylists = false
        var livesChannels = 0
        val liveGroupNames = ArrayList<String>()
        for (text in texts) {
            val r = withContext(uiDispatcher) { parseBoxJson(text, pkg.parseBaseUrl) }
            if (r.error != null) errors.add(r.error)
            reports.addAll(r.siteReports)
            parses += r.parses
            lives += r.lives
            livesArePlaylists = livesArePlaylists || r.livesArePlaylists
            livesChannels += r.livesChannels
            r.liveGroupNames.forEach { g ->
                if (g.isNotEmpty() && g !in liveGroupNames) liveGroupNames.add(g)
            }
        }
        errors.addAll(pkg.warnings)
        return ImportReport(
            reports, parses, lives, livesArePlaylists, errors,
            note = "本地包已解包到 local-packages/${pkg.dirName}（写入 ${pkg.filesWritten} 个文件，忽略 ${pkg.ignoredCount} 个无关文件），相对路径已按解包目录解析" +
                if (texts.size > 1) "；包内 ${texts.size} 个配置已逐个导入" else "",
            liveChannels = livesChannels,
            liveGroupNames = liveGroupNames,
        )
    }

    /** v1.0.101：网址导入拉取（AppHttp 手动重定向，返回字节 +
     * 重定向后 base）。非 2xx/超限抛错，文案与旧 fetchImportBytes 一致。 */
    private fun fetchImportWithFinalUrl(url: String, userAgent: String): Pair<ByteArray, String> {
        // 手动跟随（与旧 MacCms.fetchImportBytes 同口径：局域网起始
        // 地址可拉、公网跳内网拒绝、跨站剥 Authorization/userinfo），
        // 只是多返回 final URL 作相对地址 base。
        var current = url
        var headers = AppHttp.withUserInfoAuth(
            mapOf("User-Agent" to userAgent, "Accept" to "*/*"), url,
        )
        var redirects = 0
        val startMs = System.currentTimeMillis()
        while (true) {
            val remaining = (30_000L - (System.currentTimeMillis() - startMs))
                .coerceAtLeast(1L)
            if (remaining <= 1L) throw RuntimeException("拉取超时（30 秒未完成）")
            val r = AppHttp.getNoFollow(
                current, headers, minOf(10_000L, remaining).toInt(), 16 * 1024 * 1024,
            )
            if (r.code in 300..399) {
                val loc = r.location ?: throw RuntimeException("HTTP ${r.code}（重定向无地址）")
                if (++redirects > 5) throw RuntimeException("重定向超过 5 次")
                val next = java.net.URL(java.net.URL(current), loc).toString()
                if (!PageParser.redirectTargetAllowed(url, next)) {
                    throw RuntimeException(
                        "重定向地址无效或指向内网/本机：${CrashLog.sanitizeUrlForLog(next)}",
                    )
                }
                headers = AppHttp.buildRedirectHeaders(current, next, headers)
                current = next
                continue
            }
            if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
            if (r.truncated) throw RuntimeException("文件超过 16 MB 上限")
            return r.bytes to importBaseUrl(url, current)
        }
    }

    /** 网址导入：拉取（10 秒超时、16 MiB 上限、最多 5 次重定向）后按内容识别。
     * 拉到 JPEG 图片配置（饭太硬 /tv 形态）取 FFD9 后的尾巴；拉到 HTML 时用
     * TVBox UA 重试一次，再拿 HTML 就报“拉到的是网页 HTML”。 */
    /**
     * v1.0.103 猫爪 Node 配置导入：确保 bundle 下载校验并启动运行时，
     * 拉 /config 合成 VideoSource（type=爬虫、api=node://…）批量落库，
     * 去重/合并走 addSourcesWithReport 同口径。失败如实报错（脱敏）。
     */
    suspend fun importNodeConfig(configUrl: String): ImportReport = withContext(Dispatchers.IO) {
        try {
            if (!AppSettings.nodeEnabled.value) {
                return@withContext ImportReport(
                    emptyList(), 0, 0, false,
                    errors = listOf("猫爪 Node 蜘蛛已关闭，请在我的 → 扩展里开启后再导入"),
                )
            }
            val ctx = appCtx ?: throw IllegalStateException("App 未初始化")
            val running = NodeRuntime.ensureRunning(ctx, configUrl)
            val configJson = NodeRuntime.call(running.baseUrl, "/config", 30_000)
            val nodeSources = NodeConfig.sourcesFromConfig(configJson, configUrl, running.md5)
            if (nodeSources.isEmpty()) {
                return@withContext ImportReport(
                    emptyList(), 0, 0, false,
                    errors = listOf("Node 配置已启动，但 /config 没有返回站点（sites 为空）"),
                )
            }
            val plan = withContext(uiDispatcher) { addSourcesWithReport(nodeSources) }
            val reports = nodeSources.map { s ->
                ImportSiteReport(s.name, s.api, ImportSiteState.AVAILABLE, "猫爪 Node 蜘蛛")
            }
            ImportReport(
                reports, 0, 0, false,
                errors = buildList {
                    if (plan.skippedDuplicates > 0) add("跳过 ${plan.skippedDuplicates} 个重复源（地址相同）")
                    if (plan.sameNameKept > 0) add("${plan.sameNameKept} 个源与已有源重名但地址不同，已保留")
                },
                skippedDuplicates = plan.skippedDuplicates,
                sameNameKept = plan.sameNameKept,
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportReport(
                emptyList(), 0, 0, false,
                errors = listOf("Node 配置导入失败：${CrashLog.sanitizeUrlsInText(e.message ?: e.javaClass.simpleName)}"),
            )
        }
    }

    suspend fun importFromUrl(url: String): ImportReport = withContext(Dispatchers.IO) {
        try {
            // v1.0.101：改走 AppHttp.get 拿 finalUrl——重定向后相对
            // 地址按 final URL 解析（以前按原地址补全，相对 api 全
            // 指错目录）；跨 host 不继承 userinfo（buildRedirectHeaders
            // 剥 Authorization + importBaseUrl 不带账密），同站保留。
            // v1.0.103：猫爪 Node 配置（index.js.md5）真导入——下载校验
            // bundle、启动 Node 运行时、拉 /config 合成源表落库。
            if (BoxConfigParser.isNodeConfigUrl(url)) {
                val report = importNodeConfig(url)
                lastImportReport.value = report
                return@withContext report
            }
            var fetched = fetchImportWithFinalUrl(url, MacCms.UA)
            var bytes = fetched.first
            var baseUrl = fetched.second
            // v1.0.89：plan 的 fileName 只用于报错/脚本命名，传脱敏
            // 地址——带账密时完整 URL 会经导入报告上屏泄漏；真正拉取
            // 与 base 补全仍用原 url。
            val displayUrl = CrashLog.sanitizeUrlForLog(url)
            var actions = ImportFormat.plan(bytes, displayUrl)
            if (actions.size == 1 && actions[0] is ImportAction.Unsupported) {
                BoxConfigParser.extractJpegTail(bytes)?.let { tail ->
                    actions = ImportFormat.planText(tail, displayUrl)
                }
                if (actions.size == 1 && actions[0] is ImportAction.Unsupported) {
                    val head = String(bytes, Charsets.UTF_8).trimStart()
                    if (head.startsWith("<", ignoreCase = true)) {
                        fetched = fetchImportWithFinalUrl(url, MacCms.TVBOX_UA)
                        bytes = fetched.first
                        baseUrl = fetched.second
                        actions = ImportFormat.plan(bytes, displayUrl)
                        BoxConfigParser.extractJpegTail(bytes)?.let { tail ->
                            actions = ImportFormat.planText(tail, displayUrl)
                        }
                        if (actions.size == 1 && actions[0] is ImportAction.Unsupported) {
                            val report = ImportReport(
                                emptyList(), 0, 0, false,
                                errors = listOf("拉到的是网页 HTML，不是配置（该地址对浏览器返回了网页；请确认地址无误后重试）"),
                            )
                            lastImportReport.value = report
                            return@withContext report
                        }
                    }
                }
            }
            // v1.0.89：分组名从脱敏地址取——无路径的带账密地址以前会把
            // “账号:密码@host” 当分组名显示。
            val groupName = displayUrl.substringAfterLast('/').substringBefore('?')
                .substringBeforeLast('.').ifEmpty { "导入直播" }
            val report = executeImportActions(actions, baseUrl, groupName)
            lastImportReport.value = report
            report
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val report = ImportReport(
                emptyList(), 0, 0, false,
                errors = listOf("拉取失败：${e.message ?: e.javaClass.simpleName}"),
            )
            lastImportReport.value = report
            report
        }
    }

    /** v1.0.12：导入后后台检测蜘蛛 jar（只下载 + 校验 + 魔数，不初始化全部蜘蛛），
     * 结论写进 importedInfo（导入结果行）；各站的 spiderStatus
     * 由 loadBrowse 首次用该站时再填（类找不到/init 报错在那时报）。
     * v1.0.32：spiderJarStatusText 已删——全 App 去提示注释，那行检测结论
     * 的独立显示位不要了，结论只留在 importedInfo 里。 */
    fun probeSpiderJar() {
        val field = spiderField
        val ctx = appCtx ?: return
        if (field.isEmpty()) return
        // v1.0.103：spider 字段是猫爪 Node 配置时不是 jar，不下载校验。
        if (BoxConfigParser.isNodeConfigUrl(field)) return
        scope.launch(Dispatchers.IO) {
            val status = SpiderJarLoader.prepareJar(ctx, field, spiderBaseUrl)
            val spiderCount = sources.count { it.type == "爬虫" }
            val verdict = when (status) {
                // v1.0.14 P0：probe 只下载+校验，不加载蜘蛛——Ok 是
                // “已下载、未验证加载”，不是“可用”；可用要等点“测试”真正
                // 加载成功（Loaded）才算。
                is SpiderJarLoader.JarStatus.Ok -> "蜘蛛 jar 已下载，未验证加载（$spiderCount 个爬虫源待加载验证，点“测试”验证）"
                else -> "蜘蛛 jar 不可用：${SpiderJarLoader.statusText(status)}（$spiderCount 个爬虫源暂不可用）"
            }
            // v1.0.27 闪退修：spiderStatus 是快照状态 map，必须在主线程
            // 写——之前它直接跑在 IO 协程里（与下面的 Main 块只隔一行）。
            withContext(uiDispatcher) {
                sources.filter { it.type == "爬虫" }.forEach { spiderStatus[it.key] = status }
                if (lastImportSummary.contains("正在检测蜘蛛 jar")) {
                    importedInfo.value = lastImportSummary.replace("，正在检测蜘蛛 jar…", "") + "。$verdict"
                }
            }
        }
    }

    /**
     * v1.0.66：按站加载 jar 的尝试顺序（纯函数，可单测）——站点有自己的
     * jar 字段就先试本站的，失败再回退配置级 spider；没有就只试配置级。
     * 两次都失败时调用方把两次原因都写进诊断。
     */
    internal fun jarAttemptFields(siteJar: String, configField: String): List<String> {
        val site = siteJar.trim()
        return if (site.isEmpty()) listOf(configField) else listOf(site, configField).distinct()
    }

    /** v1.0.12：取某站的蜘蛛实例（jar 没下好/类找不到/init 报错都抛 SpiderLoadException，
     * 状态同时记进 spiderStatus 供源列表显示）。内部已切 IO 线程，调用方不用再包。 */
    /** v1.0.112：手动测试强制重查——清该类 jar 负缓存，负缓存不挡重查。 */
    fun invalidateJarNegativeCache(source: VideoSource) {
        val ctx = appCtx ?: return
        if (!source.api.startsWith("csp_")) return
        JarAutoSearch.ClassJarCache(File(ctx.filesDir, "spider/jar-class-cache.json"))
            .invalidate(SpiderJarSpec.classNameFor(source.api))
    }

    suspend fun spiderFor(source: VideoSource): Spider = withContext(Dispatchers.IO) {
        // v1.0.15 阶段 4：JS 蜘蛛（drpy）走 JsSpider（QuickJS）；开关在我的 →
        // 扩展（默认关），没开时拦下来并点名设置项。Python 蜘蛛仍无运行时。
        val apiPath = source.api.substringBefore('?').substringBefore('#')
        // v1.0.39：JS 判定走 BoxConfigParser.isJsApi（只认 drpy:// 或
        // .js 结尾），不用 contains("drpy")——旧判定会把 api 里带 drpy
        // 子串的 jar 蜘蛛误判成 JS 蜘蛛，开了 JS 反而解析不了。
        val isJs = BoxConfigParser.isJsApi(source.api)
        val isPy = source.api.startsWith("py_") || apiPath.lowercase().endsWith(".py")
        // v1.0.103：猫爪 Node 站（api=node://…）走 NodeSpider，绝不能
        // 落进 jar 分支被当 csp 类名找 jar。
        if (NodeConfig.isNodeApi(source.api)) {
            if (!AppSettings.nodeEnabled.value) {
                val st = SpiderJarLoader.JarStatus.UnsupportedEngine(
                    "该站是猫爪 Node 蜘蛛，需在我的 → 扩展里开启猫爪 Node 蜘蛛后才能用",
                )
                spiderStatus[source.key] = st
                throw SpiderLoadException(st)
            }
            val ctx = appCtx ?: throw SpiderLoadException(SpiderJarLoader.JarStatus.NotConfigured)
            val nodeSpider = try {
                NodeSpiderCache.spiderFor(ctx, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val st = SpiderJarLoader.JarStatus.InitFailed("Node 蜘蛛初始化失败：${e.message ?: e.javaClass.simpleName}")
                spiderStatus[source.key] = st
                throw SpiderLoadException(st)
            }
            spiderStatus[source.key] = SpiderJarLoader.JarStatus.Loaded
            ensureSpiderResolver()
            return@withContext nodeSpider
        }
        if (isPy) {
            // v1.0.61：Python 蜘蛛走 PySpider（Chaquopy 17.2.0）。开关在我的 →
            // 扩展（默认开），没开时拦下来并点名设置项，不启动解释器、不加载
            // 任何 py 蜘蛛（门控在加载之前，PyGate.disabledStatus 是纯函数）。
            PyGate.disabledStatus(AppSettings.pyEnabled.value)?.let { st ->
                spiderStatus[source.key] = st
                throw SpiderLoadException(st)
            }
            val ctx = appCtx ?: throw SpiderLoadException(SpiderJarLoader.JarStatus.NotConfigured)
            // v1.0.47 P0-3 同款：py 蜘蛛走实例缓存（PySpiderCache）——不再每次
            // 新建 PySpider + 解释器；init 失败时缓存内部已 close 并抛错。
            val pySpider = try {
                PySpiderCache.spiderFor(ctx, source.key, source.api, source.ext, spiderBaseUrl)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // PySpiderException 的 message 已含 v1.0.59 诊断链
                // （步骤名 + 首行文案 + --- 诊断 ---），直接拼进状态。
                val st = SpiderJarLoader.JarStatus.InitFailed("Python 蜘蛛初始化失败：${e.message ?: e.javaClass.simpleName}")
                spiderStatus[source.key] = st
                throw SpiderLoadException(st)
            }
            spiderStatus[source.key] = SpiderJarLoader.JarStatus.Loaded
            ensureSpiderResolver()
            return@withContext pySpider
        }
        if (isJs) {
            // v1.0.47 P1-6：疑似死循环的站不再无限重试——JsEngine 已累计
            // 超时 3 次即停用（siteKey 用 source.key，与 JsEngine 构造时
            // 传的 siteKey 一致，不用 api 查表）；状态进 spiderStatus。
            if (JsEngine.isSuspectedLoopDisabled(source.key)) {
                val st = SpiderJarLoader.JarStatus.InitFailed(
                    "该站脚本疑似死循环，已停用（累计超时 ${JsEngine.timeoutCountFor(source.key)} 次）",
                )
                spiderStatus[source.key] = st
                throw SpiderLoadException(st)
            }
            if (!AppSettings.jsEnabled.value) {
                val engineReason = "该站是 JS 蜘蛛（drpy），需在我的 → 扩展里开启 JS 扩展后才能用"
                val st = SpiderJarLoader.JarStatus.UnsupportedEngine(engineReason)
                spiderStatus[source.key] = st
                throw SpiderLoadException(st)
            }
            val ctx = appCtx ?: throw SpiderLoadException(SpiderJarLoader.JarStatus.NotConfigured)
            // v1.0.47 P0-3：JS 蜘蛛走实例缓存（JsSpiderCache 由 H2 在
            // JsSpider.kt 提供）——不再每次新建 JsSpider + JsEngine 泄漏
            // 线程与 QuickJS 实例；init 失败时缓存内部已 close 并抛错。
            val jsSpider = try {
                JsSpiderCache.spiderFor(ctx, source.key, source.api, source.ext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val st = SpiderJarLoader.JarStatus.InitFailed("JS 蜘蛛初始化失败：${e.message ?: e.javaClass.simpleName}")
                spiderStatus[source.key] = st
                throw SpiderLoadException(st)
            }
            spiderStatus[source.key] = SpiderJarLoader.JarStatus.Loaded
            // v1.0.116：JS 分支补接组合解析器（此前只有 Node/Py/jar
            // 分支接，先加载 JS 站时 /proxy?do=js 无解析器恒 404）。
            ensureSpiderResolver()
            return@withContext jsSpider
        }
        val ctx = appCtx ?: throw SpiderLoadException(SpiderJarLoader.JarStatus.NotConfigured)
        // v1.0.68 (1)：自动找 jar（通用机制，见 JarAutoSearch.kt）——
        // 加载一个蜘蛛类时按顺序试：本站 jar 字段 → 配置级 spider jar →
        // 内置常用公开 jar 清单（7 个，构建机 2026-12-10 解 dex 核对过
        // 类名）→ 配置里出现过的所有其他 jar 地址；找到就用，并把
        // “类→jar”映射记进 filesDir/spider/jar-class-cache.json，下次
        // 直接用。每个 jar 各自缓存，复用 prepareJar 的下载/缓存/32MB
        // 上限/只读/校验与 per-file 锁。原来能用的站不受影响（前两项与
        // v1.0.66 的顺序完全一致，命中即停，碰不到后面的候选）。
        // 只有“类在 jar 里不存在”（ClassNotFound）或 jar 下载失败才继续
        // 往下找；类加载成功但初始化失败（InitFailed / MissingDependency
        // 等）是另一个问题，停下来原样报，不继续找。找不到时报错列出
        // 试过的全部 jar；24 小时内查过且候选没变的站直接报负缓存，
        // 不再全量下载一遍。
        val className = SpiderJarSpec.classNameFor(source.api)
        val otherJars = sources.mapNotNull { it.jar.trim().takeIf { j -> j.isNotEmpty() } }.distinct()
        val candidates = JarAutoSearch.candidateFields(jarAttemptFields(source.jar, spiderField), otherJars)
            .mapNotNull { JarAutoSearch.resolveFieldUrl(it, spiderBaseUrl) }
            .distinct()
        val jarCache = JarAutoSearch.ClassJarCache(File(ctx.filesDir, "spider/jar-class-cache.json"))
        jarCache.lookupNegative(className, candidates)?.let { tried ->
            throw SpiderLoadException(
                SpiderJarLoader.JarStatus.ClassNotFound(
                    source.api,
                    "该蜘蛛类不在候选 jar 里，可点测试重查",
                ),
            )
        }
        // 正缓存命中时把该 jar 排到最前面——仍走同一套 prepareJar +
        // loadSpider，不跳过任何校验；若该 jar 里实际没有这个类（jar
        // 内容变了），清掉缓存继续往下找。
        val ordered = jarCache.lookupPositive(className)?.let { hit ->
            (listOf(hit) + candidates).distinct()
        } ?: candidates
        val failures = mutableListOf<String>()
        var spider: Spider? = null
        var anyPrepared = false
        for (field in ordered) {
            val st = SpiderJarLoader.prepareJar(ctx, field, spiderBaseUrl)
            if (st !is SpiderJarLoader.JarStatus.Ok) {
                failures += "jar[${CrashLog.sanitizeUrlsInText(field)}]：${SpiderJarLoader.statusText(st)}"
                continue
            }
            anyPrepared = true
            try {
                spider = SpiderJarLoader.loadSpider(ctx, source.key, source.api, source.ext, st.file)
                jarCache.putFound(className, field)
                break
            } catch (e: SpiderLoadException) {
                if (e.status is SpiderJarLoader.JarStatus.ClassNotFound) {
                    failures += "jar[${CrashLog.sanitizeUrlsInText(field)}]：类不在 jar 里"
                    jarCache.invalidate(className)
                    continue
                }
                spiderStatus[source.key] = e.status
                throw e
            }
        }
        val found = spider ?: run {
            // 负缓存只在“至少一个 jar 真下载下来并查过类”时才记——全部 jar
            // 都下载失败（没网等）时根本没查过类，不记负缓存，下次重查；
            // 报错也分两种：至少查过一个 jar 是“类不在 jar 里”，一个都没
            // 下下来是“jar 都不可用”（DownloadFailed，与 v1.0.66 同款）。
            val detail = failures.joinToString("；")
            if (anyPrepared) {
                // v1.0.69 审计：负缓存记规范顺序的 candidates——
                // lookupNegative 拿 candidates 比对，旧代码记的是正缓存
                // 重排过的 ordered（命中过的 jar 被提到最前），两边顺序
                // 一不一致负缓存就永远命中不了（jar 内容变了那次正好是
                // 需要负缓存的场景），等于每次都全量重下全部候选 jar。
                jarCache.putNotFound(className, candidates)
                throw SpiderLoadException(
                    SpiderJarLoader.JarStatus.ClassNotFound(
                        source.api,
                        JarAutoSearch.notFoundMessage(ordered.size),
                    ),
                )
            } else {
                throw SpiderLoadException(
                    SpiderJarLoader.JarStatus.DownloadFailed("全部 ${ordered.size} 个 jar 都不可用"),
                )
            }
        }
        // v1.0.14 P0：只有 DexClassLoader 真正加载成功才记 Loaded，
        // 源列表才显示“已加载可用”；prepareJar 的 Ok 只表示 jar 文件
        // 就绪（1.0.13 把 Ok 显示成“已加载”是错的，见 Spider.kt）。
        spiderStatus[source.key] = SpiderJarLoader.JarStatus.Loaded
        // v1.0.57：蜘蛛加载成功后把实例接进本机代理——蜘蛛的 proxyUrl()
        // （/proxy?do=jar）要靠它调 spider.proxy()；只设一次即可，
        // 解析器每次按 siteKey 现查实例，换 jar 后自动跟上。
        // v1.0.61：改成组合解析器（py 缓存优先，jar 实例其次），与 py 分支
        // 共用——以前的 if (== null) 写法会把先加载的 jar 站定死成 jar-only，
        // 后加载的 py 站 proxy 走不通。
        ensureSpiderResolver()
        found
    }

    /** v1.0.61：spider.proxy() 的组合解析器（py 缓存优先，jar 实例其次）——
     * LocalProxy 的 /proxy?do=jar|py 按 siteKey 现查实例，换站后自动跟上。
     * v1.0.72 JS-4：do=js 也走这个解析器，中间加一档 JS 实例缓存
     * （JsSpiderCache.instanceForSite，只读、不触发初始化）。 */
    private fun ensureSpiderResolver() {
        LocalProxy.spiderResolver = { siteKey ->
            PySpiderCache.instanceForSite(siteKey)
                ?: JsSpiderCache.instanceForSite(siteKey)
                ?: NodeSpiderCache.instanceForSite(siteKey)
                ?: SpiderJarLoader.instanceForSite(siteKey)
        }
        // v1.0.98：无 siteKey 的蜘蛛代理地址逐个问已加载蜘蛛。
        LocalProxy.allSpidersResolver = {
            PySpiderCache.allInstances() + JsSpiderCache.allInstances() +
                NodeSpiderCache.allInstances() + SpiderJarLoader.allInstances()
        }
    }

    /** v1.0.27：蜘蛛站 homeContent(true) 原始 JSON（按站缓存一次）——
     * 分类与 filters 共用同一次调用，不发两次请求。 */
    private fun spiderCacheKey(source: VideoSource): String =
        source.key + "|" + spiderConfigFingerprint(source, spiderField, spiderBaseUrl)

    /**
     * v1.0.105：蜘蛛列表/详情硬超时口径——Node 站 60 秒、其余 30 秒。
     * 猫爪 bundle 内部上游单请求超时 20 秒，慢站 home 实测 21–24 秒
     * 才回（桌面+真机黄人），30 秒硬掐会把慢但能用的 Node 站误杀；
     * jar/py/js 口径不变。
     */
    private fun spiderHardTimeoutMs(source: VideoSource): Long =
        if (NodeConfig.isNodeApi(source.api)) 60_000 else 30_000

    private suspend fun spiderHomeJson(source: VideoSource): String {
        // v1.0.101：home 缓存键含配置指纹——同 key 换 ext/jar 后
        // 不再串旧 home。
        spiderHomeJsonCache[spiderCacheKey(source)]?.let { return it }
        val spider = spiderFor(source)
        // v1.0.67：撞上验证页时走 WebView 验证 + 同步 Cookie 后自动重试一次
        // （spiderFor 初始化在重试之外；分类/筛选都经这里，自动受益）。
        val json = ChallengeGate.withRetry({ req -> ChallengeVerifier.verify(req.url, source.key) }) {
            withContext(Dispatchers.IO) {
                // v1.0.84：蜘蛛列表调用加硬超时（与 v1.0.83 spiderDetail
                // 同款）——以前完全没超时，卡住的蜘蛛（py 无超时请求、
                // jar 非 OkHttp 阻塞）会让首页分类无限等下去；30 秒到时
                // 即报超时，不再静默挂住（ChallengeGate 只在挑战信号上
                // 重试，超时原样上抛；TimeoutException 自身没有 message，
                // 翻译成可读文案再抛）。
                try {
                    SpiderJarLoader.callWithHardTimeout(spiderHardTimeoutMs(source)) {
                        SpiderJarLoader.guardSpiderCall("homeContent") { spider.homeContent(true) }
                    }
                } catch (e: TimeoutException) {
                    throw IllegalStateException("蜘蛛请求超时（${spiderHardTimeoutMs(source) / 1000} 秒）")
                }
            }
        }
        spiderHomeJsonCache[spiderCacheKey(source)] = json
        return json
    }

    /** v1.0.12：蜘蛛站分类（homeContent），按站缓存一次。 */
    suspend fun spiderCategories(source: VideoSource): List<MacCms.MacCategory> {
        val cached = spiderCatsCache[spiderCacheKey(source)]
        if (cached != null) return cached
        val cats = SpiderJson.parseHome(spiderHomeJson(source))
        val out = cats.map { MacCms.MacCategory(it.id, it.name, "0") }
        spiderCatsCache[spiderCacheKey(source)] = out
        return out
    }

    /** v1.0.27：蜘蛛站 drpy 筛选定义（homeContent 里的 filters），按站缓存。
     * 只有 drpy JS 蜘蛛返回非空；jar 蜘蛛与没有 filters 的源返回空 map。 */
    suspend fun spiderFilters(source: VideoSource): Map<String, List<DrpyFilterGroup>> {
        spiderFiltersCache[spiderCacheKey(source)]?.let { return it }
        val filters = SpiderJson.parseHomeFilters(spiderHomeJson(source))
        spiderFiltersCache[spiderCacheKey(source)] = filters
        return filters
    }

    /**
     * v1.0.84：homeContent 里的推荐列表（TVBoxOS getSort 的 HOME_REC
     * 默认开：homeContent 的 "list" 就是首页推荐；没有才走详情取推荐）。
     * 与 spiderCats/spiderFilters 同款——复用已缓存的 homeContent JSON，
     * 不多发请求；解析失败/没有 list 返回空表，调用方回退现行浏览。
     */
    suspend fun spiderHomeList(source: VideoSource): List<Video> {
        return try {
            SpiderJson.parseHomeList(spiderHomeJson(source), source.key, base = source.api)
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** v1.0.12：蜘蛛站浏览（categoryContent）。extend 是当前筛选（拼进
     * 地址模板的 fy<key>，见 JsHost.expandUrlTemplate；v1.0.27）。
     * v1.0.69：空 tid 兜底（通用机制，不针对站）——“全部”分类走空 tid，
     * 有些蜘蛛拼不出合法地址（404 或空结果）；空 tid 本来就通的源首试
     * 非空，不触发；兜底只在第 1 页、只重试一次第一个真实分类（与
     * “测试”共用 firstTestTypeId 的口径），重试有内容就用重试结果，
     * 否则保留第一次结果（含诊断）；没有真实分类时不重试。 */
    suspend fun spiderBrowse(source: VideoSource, typeId: String, page: Int, extend: Map<String, String> = emptyMap()): SpiderJson.SpiderPage {
        val first = try {
            spiderBrowseOnce(source, typeId, page, extend)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 空 tid 第 1 页抛错（蜘蛛拼不出合法地址常以异常报 404）时
            // 也试一次第一个真实分类；重试成功用重试结果，否则抛重试的错。
            if (typeId.isBlank() && page == 1) {
                val retryId = firstRealCategoryId(source)
                if (retryId.isNotEmpty()) return spiderBrowseOnce(source, retryId, page, extend)
            }
            throw e
        }
        if (typeId.isBlank() && page == 1 && first.videos.isEmpty()) {
            val retryId = firstRealCategoryId(source)
            if (shouldRetryEmptyTidBrowse(typeId, page, true, retryId)) {
                // v1.0.69 审计：重试抛错（网络/蜘蛛错）不丢首试结果——
                // 注释原意是“否则保留第一次结果（含诊断）”，但旧代码让
                // 重试的异常直接上抛，空结果变报错、首页变错误态；且重试
                // 里的 spiderBrowseOnce 会把 spiderFetchInfo 写成重试那
                // 次的诊断，首试诊断被覆盖。重试失败/仍空都回首试结果，
                // 并把诊断恢复成首试那份；取消照常上抛。
                val firstInfo = Repo.spiderFetchInfo.value
                try {
                    val retried = spiderBrowseOnce(source, retryId, page, extend)
                    if (retried.videos.isNotEmpty()) return retried
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // 重试失败 → 保留第一次空结果，不升级成报错。
                }
                Repo.spiderFetchInfo.value = firstInfo
            }
        }
        return first
    }

    /** v1.0.69：第一个真实分类 id（空 tid 浏览兜底用）——取不到返回 ""。
     * v1.0.69 审计：取消不吞（见 runCatchingExceptCancellation）。 */
    private suspend fun firstRealCategoryId(source: VideoSource): String =
        runCatchingExceptCancellation { firstTestTypeId(spiderCategories(source)) }.orEmpty()

    /** v1.0.69：蜘蛛站单次浏览（spiderBrowse 的一次尝试；重试编排见上）。 */
    private suspend fun spiderBrowseOnce(source: VideoSource, typeId: String, page: Int, extend: Map<String, String> = emptyMap()): SpiderJson.SpiderPage {
        val spider = spiderFor(source)
        // v1.0.67：撞上验证页时走 WebView 验证 + 同步 Cookie 后自动重试一次。
        return ChallengeGate.withRetry({ req -> ChallengeVerifier.verify(req.url, source.key) }) {
            withContext(Dispatchers.IO) {
                // v1.0.84：同款硬超时（见 spiderHomeJson）——浏览卡住时
                // 首页/分类无限转圈；超时按失败走（spiderBrowse 的重试
                // 编排只在空 tid 第 1 页重试一次）。
                val raw = try {
                    SpiderJarLoader.callWithHardTimeout(spiderHardTimeoutMs(source)) {
                        SpiderJarLoader.guardSpiderCall("categoryContent") { spider.categoryContent(typeId, page.toString(), true, HashMap(extend)) }
                    }
                } catch (e: TimeoutException) {
                    throw IllegalStateException("蜘蛛请求超时（${spiderHardTimeoutMs(source) / 1000} 秒）")
                }
                val result = SpiderJson.parseList(raw, source.key, base = source.api)
                // v1.0.66：列表为空时记下 py 蜘蛛最近一次取数记录（首页空态与
                // “测试”文案用它显示诊断；jar 蜘蛛没有这路记录，记空）。
                Repo.spiderFetchInfo.value = if (result.videos.isEmpty()) {
                    (spider as? PySpider)?.fetchInfo() ?: ""
                } else {
                    ""
                }
                result
            }
        }
    }

    /**
     * v1.0.27：选一个筛选值（UI 点 chip 时调）：更新 extend 后按当前
     * 分类重新拉第 1 页。value 为空 = “全部”（空值也要进 map，见
     * spiderExtend 的注释）。不是当前源/分类的调用不做任何事。
     */
    fun setSpiderFilter(key: String, value: String) {
        val src = currentSource.value ?: return
        val next = spiderExtend.value.toMutableMap()
        next[key] = value
        spiderExtend.value = next
        loadBrowse(src, remoteTypeId.value, 1)
    }

    /** v1.0.12：蜘蛛站搜索（searchContent）。 */
    suspend fun spiderSearch(source: VideoSource, kw: String): List<Video> {
        // v1.0.33：蜘蛛搜索会话缓存——同词重搜不重复跑全源（MacCMS 那路
        // 已有 MacCms.search 的内存缓存，蜘蛛这路以前每次都重跑 JS +
        // 联网）。只缓存成功结果；失败不缓存（死源可能复活）。
        // v1.0.43 P2-5：缓存键归一化（kw trim + lowercase），同词换个
        // 大小写/多空格不再缓存失效。
        // v1.0.101：搜索缓存键含 key/ext 摘要（配置指纹）——同 api
        // 不同 ext 的蜘蛛站不再串搜索结果。
        val cacheKey = spiderCacheKey(source) + "|" + kw.trim().lowercase()
        spiderSearchCache.get(cacheKey)?.let { return it }
        val spider = spiderFor(source)
        // v1.0.67：撞上验证页时走 WebView 验证 + 同步 Cookie 后自动重试一次。
        return ChallengeGate.withRetry({ req -> ChallengeVerifier.verify(req.url, source.key) }) {
            withContext(Dispatchers.IO) {
                // v1.0.84：同款硬超时（见 spiderHomeJson）——搜索卡住时
                // 搜索页无限转圈；超时按失败走（失败不缓存，下次重搜）。
                val raw = try {
                    SpiderJarLoader.callWithHardTimeout(spiderHardTimeoutMs(source)) {
                        SpiderJarLoader.guardSpiderCall("searchContent") { spider.searchContent(kw, true) }
                    }
                } catch (e: TimeoutException) {
                    throw IllegalStateException("蜘蛛请求超时（${spiderHardTimeoutMs(source) / 1000} 秒）")
                }
                SpiderJson.parseList(raw, source.key, base = source.api).videos
        // v1052 part3 P2-09：只缓存非空成功结果——空结果不缓存（与
        // SearchSessionCache 文件头“只缓存成功结果，失败/空结果不缓存”
        // 的约定一致；transient 空结果不再冻住同词重搜 180 秒）。
        }.also { if (it.isNotEmpty()) spiderSearchCache.put(cacheKey, it) }
        }
    }

    /** v1.0.12：蜘蛛站详情（detailContent），映射成 MacCms.VodItem 以便复用 lines()。
     * v1.0.77：加 30 秒上限（TVBoxOS getDetail 的蜘蛛路 future.get(30 秒)
     * 同款；以前完全没超时，卡住的蜘蛛调用会让详情页无限等下去）。
     * 超时返回 null（调用方按“未找到该影片”处理，与旧的失败路径一致）。
     * v1.0.83：上限改走 SpiderJarLoader.callWithHardTimeout（Future.get
     * 真超时）——以前是 withTimeoutOrNull 直接包阻塞调用，只是纸超时：
     * 协程取消掐不断正在跑的 detailContent（阻塞线程不响应取消），超时后
     * withTimeoutOrNull 要等调用返回才结算；卡住的蜘蛛会让详情页无限等下去
     * （与 v1.0.82 修掉的 spiderPlayUrl 同款洞）。 */
    suspend fun spiderDetail(source: VideoSource, vodId: String): MacCms.VodItem? {
        val spider = spiderFor(source)
        // v1.0.67：撞上验证页时走 WebView 验证 + 同步 Cookie 后自动重试一次。
        return ChallengeGate.withRetry({ req -> ChallengeVerifier.verify(req.url, source.key) }) {
            withContext(Dispatchers.IO) {
                try {
                    SpiderJarLoader.callWithHardTimeout(spiderHardTimeoutMs(source)) {
                        SpiderJson.parseDetail(SpiderJarLoader.guardSpiderCall("detailContent") { spider.detailContent(listOf(vodId)) }, source.key, base = source.api)
                    }
                } catch (e: TimeoutException) {
                    null
                }
            }
        }
    }

    /** v1.0.12：蜘蛛站播放地址（playerContent）。
     * v1.0.77：取播放地址按源配置超时（TVBoxOS getPlay 的 future.get(
     * getPlayTimeoutSeconds) 同款；配置值夹 5–60 秒，默认 15 秒）——
     * 超时按“取播放地址超时（N 秒）”报给调用方换线路。
     * v1.0.82：超时改走 SpiderJarLoader.callWithHardTimeout（Future.get
     * 真超时）——以前是 withTimeoutOrNull 直接包阻塞调用，只是纸超时：
     * 协程取消掐不断正在跑的 playerContent（py 无超时请求、jar 非 OkHttp
     * 阻塞时无限挂住），withTimeoutOrNull 要等调用返回才结算；调用方
     * resolveAndPlay 的 resolving 永远不复位，详情页播放钮一直灰、
     * 不进播放器也不报错（2026-12-11 用户报《斗罗大陆2》热播·APP
     * 线路二第 1 集）。现在到时即按超时报，调用方正常换线路/显示原因。
     * 注意这与 v1.0.81 的 DoH 饿死不是同一条路：DoH 失败 6 秒内即抛错、
     * 调用方会显示“该集播不了”，不会静默灰住。验证重试（ChallengeGate）
     * 在外层。 */
    suspend fun spiderPlayUrl(source: VideoSource, flag: String, epUrl: String): SpiderJson.SpiderPlay {
        val spider = spiderFor(source)
        val timeoutSec = MacCms.playTimeoutSeconds(source.timeout)
        // v1.0.67：撞上验证页时走 WebView 验证 + 同步 Cookie 后自动重试一次。
        return ChallengeGate.withRetry({ req -> ChallengeVerifier.verify(req.url, source.key) }) {
            withContext(Dispatchers.IO) {
                val json = try {
                    SpiderJarLoader.callWithHardTimeout(timeoutSec * 1000L) {
                        SpiderJarLoader.guardSpiderCall("playerContent") { spider.playerContent(flag, epUrl, vipFlags) }
                    }
                } catch (e: TimeoutException) {
                    throw IllegalStateException("取播放地址超时（${timeoutSec} 秒）")
                }
                SpiderJson.parsePlayer(json)
            }
        }
    }

    /**
     * v1.0.88：蜘蛛线路按 v1.0.83 分支恢复（见 spiderResolveTarget）。
     * 请求头只用站级 header（1.0.83 口径）：蜘蛛返回的占位空头/
     * 过期 Cookie 在 1.0.86 起会覆盖站级头，把防盗链从能播改 403。
     * click 保留（只在嗅探无候选时执行，不改变已有成功路径）；
     * msg 带可用地址先试地址，失败原因里拼上蜘蛛 msg。
     */
    suspend fun resolveSpiderLine(
        source: VideoSource,
        flag: String,
        raw: String,
        parses: List<MacCms.ParseEndpoint>,
        onStep: ((String) -> Unit)? = null,
    ): MacCms.ResolveOutcome {
        val play = spiderPlayUrl(source, flag, raw)
        val (target, playUrl) = spiderResolveTarget(play, raw)
        if (target.isEmpty()) {
            return MacCms.ResolveOutcome(null, play.msg.ifEmpty { "蜘蛛没有返回播放地址" })
        }
        val timeoutSec = MacCms.playTimeoutSeconds(source.timeout)
        val spiderHeaders = play.header.filter { (k, v) ->
            k.isNotBlank() && v.isNotBlank() && !k.equals("Cookie", true)
        }
        val outcome = MacCms.resolvePlayUrlDetailed(
            target, source.api, parses, MacCms.mergeHeaders(source.header, spiderHeaders), onStep, flag,
            playUrl = playUrl, playTimeoutSec = timeoutSec,
            click = source.click.ifEmpty { play.click },
            directHint = play.parse == 0 && play.jx == 0 && playUrl.isEmpty(),
        )
        return if (outcome.play == null && play.msg.isNotEmpty() &&
            !outcome.reason.contains(play.msg)
        ) {
            outcome.copy(
                reason = if (outcome.reason.isEmpty()) play.msg
                else "${outcome.reason}（蜘蛛提示：${play.msg}）",
            )
        } else {
            outcome
        }
    }

    /** v1.0.12 直播：把 liveGroups 里的播放列表地址拉下来解析成真频道。
     * - group/channels 形态的直接用（url 就是频道地址）；
     * - {name, url} 形态的（url 是远端 .m3u/.txt 播放列表）先拉文本再解析，
     *   文本缓存到 filesDir/live/<url 的 stableHash16>.txt，24 小时内不重拉；
     * - 单个列表拉失败不影响其他组，原因记进 liveGroupErrors。
     *
     * v1.0.30：失败的分组不再静默丢——失败原因记进 liveGroupErrors，
     * 同时进 Logcat 与 filesDir/live_fetch_errors.txt；导入/刷新后直播页
     * 显示拉到的频道总数与分组数（见 summarizeLiveFetch）。
     * v1.0.43 P2-0：失败行点按重试入口已随 retryLiveGroup 一起删掉
     * （直播页不显示拉取错误）。
     *
     * v1.0.23：改并行 + 增量——之前是顺序 for 循环、全部拉完才一次性上屏，
     * 14 个 lives 地址里几个慢的/死的能把整页拖住几分钟、期间一个频道
     * 都没有。现在：直链频道与组名先同步上屏；每个播放列表地址一个独立
     * 任务并行拉（每地址自带 10 秒连接 + 10 秒读取超时，超时记该组错误），
     * 拉到一个上屏一个，不等全部拉完；全部收尾才关掉“刷新中”。 */
    /**
     * v1.0.48：直播页加载后是否跑验活（纯函数，可单测）——用户拍板手动模式：
     * 验活只跑在两处：① 第一次导入直播源时（import 自己的 startLiveProbeFilter
     * 调用，persistRemoval=true，不走这里）；② 用户在直播页点“刷新”。
     * 进页（首次进页/切 tab 回来/导入后重载）一律不跑——用户原话“手动，
     * 我手动刷新就可以，或者第一次导入直播源的时候，验一次”。
     * manualRefresh=true 只由刷新按钮传（Screens.kt 刷新处 probe=true）。
     */
    internal fun shouldProbeLiveAfterLoad(manualRefresh: Boolean): Boolean = manualRefresh

    /**
     * v1.0.48：probe 开关——手动验活（默认 false）：平时进页只拉列表、
     * 不验活；只有直播页点“刷新”才传 true 跑验活。导入后重载不传
     * （导入时已在 import 里探过一次）。
     */
    fun loadLivePlaylists(force: Boolean = false, probe: Boolean = false) {
        // v1052 part3 P2-01：拉取进行中时不再静默丢弃——把 force/probe
        // 记成待处理标记，本轮收尾时只再跑一轮合并请求，不无限排队。
        if (liveLoading.value) {
            val prev = pendingLiveReload
            pendingLiveReload = if (prev == null) force to probe
            else (prev.first || force) to (prev.second || probe)
            return
        }
        if (liveGroups.isEmpty()) {
            liveChannels.clear()
            liveGroupNames.clear()
            return
        }
        liveLoading.value = true
        liveError.value = ""
        val loadGen = ++liveLoadGeneration
        val jobs = collectLiveJobs(liveGroups.toList())
        // 直链频道与组名先同步上屏（不用等任何网络）
        liveChannels.clear()
        liveChannels.addAll(jobs.direct)
        liveGroupNames.clear()
        liveGroupNames.addAll(jobs.groupNames)
        liveGroupErrors.clear()
        if (jobs.playlists.isEmpty()) {
            liveLoading.value = false
            // 待处理标记：有就再跑一轮（新一轮自己处理 probe），本轮不再验活。
            val pending = pendingLiveReload
            if (pending != null) {
                pendingLiveReload = null
                loadLivePlaylists(pending.first, pending.second)
                return
            }
            // v1.0.48：手动验活——直链-only 的列表进页也不再探（旧规则
            // “也要过一遍探针过滤”作废）；只手动刷新（probe=true）才跑。
            saveLiveChannelsCache()
            bumpEpgUrlsVersion()
            if (shouldProbeLiveAfterLoad(probe)) runLiveProbeFilter()
            return
        }
        scope.launch(Dispatchers.IO) {
            loadPlaylistsParallel(jobs.playlists, force, ::fetchLivePlaylist) { job, result ->
                withContext(Dispatchers.Main) {
                    // v1.0.101：旧世代（还原/重拉后）收尾直接丢弃。
                    if (loadGen == liveLoadGeneration) handleLiveJobResult(job, result)
                }
            }
            if (loadGen != liveLoadGeneration) return@launch
            // v1052 part3 P2-01：待处理标记被消费时本轮不再验活（新一轮
            // 自己按合并后的 probe 处理；return@withContext 只退
            // withContext，不拦下面这行，必须用标志位）。
            var consumedPending = false
            withContext(Dispatchers.Main) {
                if (loadGen != liveLoadGeneration) return@withContext
                liveLoading.value = false
                saveLiveChannelsCache()
                bumpEpgUrlsVersion()
                if (liveChannels.isEmpty() && liveGroupErrors.isNotEmpty()) {
                    liveError.value = "直播频道拉取失败：${liveGroupErrors.values.firstOrNull() ?: "未知错误"}"
                }
                val pending = pendingLiveReload
                if (pending != null) {
                    pendingLiveReload = null
                    consumedPending = true
                    loadLivePlaylists(pending.first, pending.second)
                }
            }
            // v1.0.48：手动验活——进页不再无条件跑（v1.0.25 的旧规则
            // “下次打开也按同一规则过滤一次”作废）；只手动刷新
            // （probe=true）才跑，见 shouldProbeLiveAfterLoad。
            if (!consumedPending && shouldProbeLiveAfterLoad(probe)) runLiveProbeFilter()
        }
    }

    /**
     * v1.0.30：单个列表任务的收尾（loadLivePlaylists 用，必须在主线程调）：
     * - 成功：新频道按（地址，分组）去重并进列表（防重试双击重复加），
     *   远端 group-title/#genre# 分组进侧栏；只有失败的正是这个任务
     *   才清该组失败（同组可能有多个列表地址，一个坏了、一个好了时
     *   失败行要留着，等坏的那个重拉成功再清）；有频道了就清整页报错。
     * - 失败：记组错误 + 记失败任务 + 原因同时进 Logcat（不再只藏在界面之外）。
     *   v1.0.43 P2-0：失败行点按重试已删，liveFailedJobs 只作失败记录。
     */
    private fun handleLiveJobResult(job: LivePlaylistJob, result: Result<List<LivePlaylist.LiveChannel>>) {
        result.onSuccess { channels ->
            liveChannels.addAll(filterNewFetchedChannels(liveChannels.toList(), channels))
            // v1.0.29 P1：远端列表里的 group-title/#genre# 分组也要
            // 进侧栏——以前只加了配置里的组名，远端分组的频道有
            // 了、分组却不在侧栏里，点不进去。
            channels.map { it.group }.distinct().forEach { g ->
                if (g.isNotEmpty() && !liveGroupNames.contains(g)) liveGroupNames.add(g)
            }
            if (liveFailedJobs[job.groupName] == job) {
                liveGroupErrors.remove(job.groupName)
                liveFailedJobs.remove(job.groupName)
            }
            if (liveChannels.isNotEmpty()) liveError.value = ""
        }
        result.onFailure { e ->
            // v1.0.24：报错文案改成人话（见 friendlyFetchError）——
            // 不再把证书 sha1/DN/subjectAltNames 原样 dump 给用户。
            // v1.0.31：超时传真实秒数 30——直播全量拉取走 fetchConfigText/
            // fetchConfigBytes（单次连接/读取 30 秒、总时限 30 秒，v1.0.28
            // 已放宽），截图里的超时行就是这里报的 SocketTimeoutException；
            // Store.kt 的 5 秒是嗅探（fetchFirstBytes，已放宽到 15 秒），
            // 嗅探超时吞掉当 UNKNOWN、不产生失败行，别跟这行混淆。
            val msg = "拉取失败：${friendlyFetchError(e as? Exception ?: Exception(e.message), timeoutSeconds = 30)}"
            liveGroupErrors[job.groupName] = msg
            liveFailedJobs[job.groupName] = job
            Log.d("LiveFetch", "${job.groupName}：$msg")
        }
    }

    // v1.0.43 P2-0：retryLiveGroup 已删（死代码；v1.0.39 起直播页不再显示拉取错误，
    // 失败行点按入口已消失；用户要求直播页不显示拉取错误，不恢复重试 UI）。

    /** 一个播放列表地址的拉取任务（url + 它所属的组，解析出的频道默认归该组）。
     * channelName：该地址在原列表里的频道名——拉回来发现是 HLS 流本身
     * （不是频道列表）时，用它当这个直链频道的名字。tvgId：原频道（JSON
     * 配置里 BoxLiveChannel 的 tvg-id）——直链频道与 HLS 流频道都带上，
     * EPG 才能按 tvg-id 匹配（v1.0.27）。
     * v1052 part3 P1-04：headers——频道自带的请求头（配置 headers /
     * #EXTVLCOPT），拉回来判成流本身时也要带上，不再丢头。 */
    internal data class LivePlaylistJob(val url: String, val groupName: String, val channelName: String = "", val tvgId: String = "", val headers: Map<String, String> = emptyMap())

    /** loadLivePlaylists 的分流结果：直链频道 / 组名 / 待拉的播放列表任务。 */
    internal data class LiveJobs(
        val direct: List<LivePlaylist.LiveChannel>,
        val groupNames: List<String>,
        val playlists: List<LivePlaylistJob>,
    )

    /** v1.0.30：直播拉取汇总（纯函数，可单测）——导入/刷新后直播页
     * 显示的“共 X 个频道 · Y 个分组”。 */
    internal data class LiveFetchSummary(
        val channelCount: Int,
        val groupCount: Int,
    )

    /** v1.0.30：从当前直播状态算汇总（纯函数，可单测）——频道数是
     * 当前列表里的条数（探针已隐藏的不计），分组数是侧栏组数。
     * v1052 part6 B-14：failedGroups 字段已删（生产只写日志/汇总文案，
     * 不读它），errors 参数随之去掉。 */
    internal fun summarizeLiveFetch(
        channelCount: Int,
        groupNames: List<String>,
    ): LiveFetchSummary = LiveFetchSummary(channelCount, groupNames.size)

    /** v1.0.31：导入覆盖式合并（纯函数，可单测）——按组名匹配：同名分组
     * 整组替换（旧频道全部换成新导入的，不再是 1.0.29 的合并补新），
     * 没有同名分组的追加到末尾；同名分组保留原位置（侧栏顺序不动）。
     * 空 incoming 原样返回（无 lives 的配置不动旧数据，见 addConfig 的
     * cfg.lives.isNotEmpty() 守卫）。两路导入共用：JSON 配置
     * （mergeLiveGroups）与直接导入直播列表（addLiveGroup）。 */
    internal fun replaceLiveGroups(
        existing: List<BoxLiveGroup>,
        incoming: List<BoxLiveGroup>,
    ): List<BoxLiveGroup> = planLiveGroupDedupe(existing, incoming).merged

    /** v1.0.30：从一批拉回的频道里挑出已有列表里没有的（纯函数，可
     * 单测）——按（地址，分组）去重、保序；同一地址在不同组里是两条
     * 不同的频道，不去重；重试双击/重复拉取不再重复加。 */
    internal fun filterNewFetchedChannels(
        existing: List<LivePlaylist.LiveChannel>,
        incoming: List<LivePlaylist.LiveChannel>,
    ): List<LivePlaylist.LiveChannel> {
        // v1.0.101：去重键补元数据（名/tvg/headers）——同地址不同
        // 头/不同 tvg 是两条频道。
        fun key(ch: LivePlaylist.LiveChannel) = listOf(
            ch.url.trim(), ch.group, ch.name.trim(), ch.tvgId,
            headersDigest(ch.headers),
        ).joinToString("\u0000")
        val seen = existing.map { key(it) }.toHashSet()
        return incoming.filter { seen.add(key(it)) }
    }

    /** 把 liveGroups 分流成直链频道与播放列表拉取任务（纯函数，可单测）：
     * 同一个（地址，组）只拉一次；同一地址在不同组里各拉一次（解析出的
     * 频道默认组不同）；空地址跳过。 */
    internal fun collectLiveJobs(groups: List<BoxLiveGroup>): LiveJobs {
        val direct = ArrayList<LivePlaylist.LiveChannel>()
        val names = ArrayList<String>()
        val playlists = ArrayList<LivePlaylistJob>()
        val seen = HashSet<String>()
        // v1.0.31：直链频道也按（名字，地址，组）去重——配置源文件本身
        // 会重复列出同一频道（如 CCTV17 两次），以前直链不去重，直接
        // 上屏就是两条；同名不同地址（多线路）与同地址不同组照常保留。
        // v1052 part3 P2-10：去重键加上 tvgId 与请求头变体——同名同地址
        // 同组、仅 tvgId 或 headers 不同时是两条不同的频道（EPG 按
        // tvg-id 匹配、防盗链头变体各不相同），不再只留第一条。
        val seenDirect = HashSet<String>()
        for (group in groups) {
            if (group.name.isNotEmpty() && !names.contains(group.name)) names.add(group.name)
            for (ch in group.channels) {
                for (url in ch.urls) {
                    val u = url.trim()
                    if (u.isEmpty()) continue
                    if (isPlaylistUrl(u)) {
                        // v1052 part3 P1-04：建任务时把频道自带的请求头带上。
                        // v1.0.101：job 键含 headers 摘要——同地址不同头
                        // 是两个任务（拉回内容可能不同）。
                        val jobKey = listOf(u, group.name, headersDigest(mergeLiveHeaders(group, ch)))
                            .joinToString("\u0000")
                        if (seen.add(jobKey)) {
                            playlists.add(
                                LivePlaylistJob(u, group.name, ch.name, ch.tvgId, mergeLiveHeaders(group, ch)),
                            )
                        }
                    } else {
                        val effectiveName = ch.name.ifEmpty { group.name }
                        val mergedHeaders = mergeLiveHeaders(group, ch)
                        val directKey = listOf(
                            effectiveName, u, group.name, ch.tvgId,
                            headersDigest(mergedHeaders),
                        ).joinToString("\u0000")
                        if (seenDirect.add(directKey)) {
                            direct.add(
                                LivePlaylist.LiveChannel(
                                    effectiveName, u, group.name, ch.tvgId, mergedHeaders,
                                ),
                            )
                        }
                    }
                }
            }
        }
        return LiveJobs(direct, names, playlists)
    }

    /** 直播列表缓存是否还新鲜（24 小时内不重拉；lastModifiedMs/nowMs 用
     * 毫秒时间戳，纯函数，可单测）。
     * v1052 part3 P2-13：文件 lastModified 是壁钟时间，只能作粗略判断
     *（审计修法允许）；内存 TTL（探针/EPG）已改单调时钟。 */
    internal fun isLiveCacheFresh(lastModifiedMs: Long, nowMs: Long): Boolean {
        // v1.0.101：文件时间在未来算过期（时钟回拨不再冻住缓存）。
        val age = nowMs - lastModifiedMs
        return age in 0 until 24 * 3600 * 1000L
    }

    /** v1.0.101：直播列表缓存文件名（纯函数）——含 headers 摘要，
     * 同地址不同头不共用缓存。 */
    internal fun livePlaylistCacheName(job: LivePlaylistJob): String =
        stableHash16(job.url + "\u0000" + headersDigest(job.headers)) + ".txt"

    /**
     * v1.0.44 旧直播缓存文件名规则：只认 32 位 Int 的十进制名（最多 10 位
     * 数字 + 可选负号）。新名是 stableHash16（固定 16 位 hex），两者无交集——
     * 数字位数限在 {1,10} 是关键：不限长的 ^-?\d+\.txt$ 会误伤全是数字的
     * 新名（如 16 位纯数字 hex，单个文件概率约 (10/16)^16 ≈ 1/2100）。
     */
    internal val LEGACY_LIVE_CACHE_NAME = Regex("^-?\\d{1,10}\\.txt$")

    /**
     * v1.0.44 旧直播缓存清理：v1.0.43 P1-6 起直播列表缓存文件名改
     * stableHash16，旧的 hashCode 十进制名（如 -123456.txt）不再被读，
     * 只占地方。启动时后台删一次，只删旧名文件，不碰 probe_cache.json
     * 等其它文件；失败静默（调用方在 IO 线程跑，不影响启动）。只删缓存
     * 文件（可再生），不碰用户数据。返回删掉的文件数（供单测断言）。
     */
    internal fun cleanupLegacyLiveCacheFiles(liveDir: File): Int {
        var deleted = 0
        try {
            val files = liveDir.listFiles() ?: return 0
            for (f in files) {
                if (!f.isFile) continue
                if (!LEGACY_LIVE_CACHE_NAME.matches(f.name)) continue
                try {
                    if (f.delete()) deleted++
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
        return deleted
    }

    /** 一个播放列表任务的拉取 + 解析：缓存新鲜直接读缓存，否则拉取并写缓存。
     * v1.0.25 P0：拉回来的文本先按内容分流，不再只看后缀——
     * - 是频道列表（LivePlaylist.isChannelList）→ 解析成频道；
     * - 不是列表、但以 #EXTM3U 开头 → 它本身就是 HLS 流，任务 URL 自己
     *   就是一个直链频道（用原频道名），以前这里进 parse() 出 0 个频道
     *   静默丢弃，226 个 .m3u8 频道在直播页根本不出现；
     * - 其它（HTML 报错页等）→ 空列表（调用方记组错误，不静默当成功）。 */
    /**
     * v1.0.25 P0：拉回来的播放列表文本按内容分流（纯函数，可单测）——
     * - 是频道列表（LivePlaylist.isChannelList）→ 解析成频道；
     * - 不是列表、但以 #EXTM3U 开头 → 它本身就是 HLS 流，任务 URL 自己
     *   就是一个直链频道（用原频道名），以前这里进 parse() 出 0 个频道
     *   静默丢弃，226 个 .m3u8 频道在直播页根本不出现；
     * - 其它（HTML 报错页等）→ 空列表（调用方记组错误，不静默当成功）。
     */
    internal fun resolveFetchedPlaylist(
        job: LivePlaylistJob,
        text: String,
    ): List<LivePlaylist.LiveChannel> = when {
        LivePlaylist.isChannelList(text) -> LivePlaylist.parse(text, job.groupName)
        text.trimStart().startsWith("#EXTM3U") -> listOf(
            // v1052 part3 P1-04：直链频道带上任务里的请求头（防盗链源验活/播放不再 403）。
            LivePlaylist.LiveChannel(job.channelName.ifEmpty { job.groupName }, job.url, job.groupName, job.tvgId, job.headers),
        )
        // v1.0.29 P1：脚本地址（.php 等）拉回来是流本身（FLV/TS/mp4 开头），
        // 不是列表——按直链频道收下，不当空结果丢掉。
        looksLikeStreamBytes(text) -> listOf(
            LivePlaylist.LiveChannel(job.channelName.ifEmpty { job.groupName }, job.url, job.groupName, job.tvgId, job.headers),
        )
        else -> emptyList()
    }

    /** 拉回来的文本是不是流本身的开头（FLV 魔数 / TS 同步字节 / mp4 ftyp）——
     * 纯函数，可单测。注意文本是 UTF-8 解码后的，TS 的 0x47 就是 'G'。 */
    internal fun looksLikeStreamBytes(text: String): Boolean {
        if (text.startsWith("FLV")) return true
        if (text.length >= 8 && text.substring(4, 8) == "ftyp") return true
        return false
    }

    /** 脚本地址（.php 等）的前 8KB 嗅探结果：LIST 列表 / STREAM 流本身 /
     * UNKNOWN 看不出（按流处理，fail-open，不丢频道）。
     * v1.0.30：从 2KB 放到 8KB——M3U 头部（#EXTM3U + 一串 #EXTGRP /
     * #EXTVLCOPT）或 TXT 开头的注释/分组行可能占满前 2KB，第一条频道
     * 行落在 2KB 外时会被误判成直链频道、整表频道只剩 1 条。 */
    internal enum class SniffKind { LIST, STREAM, UNKNOWN }

    /** 对非列表后缀的任务地址只读前 8KB 判断身份（纯内容识别，不下载整流）。
     * 可注入 fetcher 供单测；默认走真实网络。 */
    internal suspend fun sniffLiveJob(
        url: String,
        fetchHead: suspend (String) -> ByteArray? = ::fetchFirstBytes,
        headers: Map<String, String> = emptyMap(),
    ): SniffKind {
        val bytes = try {
            fetchHead(url)
        } catch (_: Exception) {
            null
        } ?: return SniffKind.UNKNOWN
        if (bytes.isEmpty()) return SniffKind.UNKNOWN
        val head = String(bytes, Charsets.UTF_8)
        if (LivePlaylist.isChannelList(head)) return SniffKind.LIST
        val trimmed = head.trimStart()
        if (trimmed.startsWith("#EXTM3U")) return SniffKind.STREAM
        if (looksLikeStreamBytes(head)) return SniffKind.STREAM
        if (bytes.isNotEmpty() && bytes[0] == 0x47.toByte()) return SniffKind.STREAM
        return SniffKind.UNKNOWN
    }

    /** Range 只读前 8KB（供嗅探用，IO 线程；v1.0.30：2KB → 8KB，
     * 见 SniffKind 的注释——列表头太长会把首条频道行挤出窗口）。
     * v1.0.31：5 秒 → 15 秒——慢列表源 5 秒就超时会被当成直链流
     * （UNKNOWN → STREAM），列表源误判成 1 条直链频道；15 秒再
     * 判。超时仍吞掉当 UNKNOWN，不产生失败行（失败行只来自下面
     * fetchLivePlaylist 的全量拉取，见 handleLiveJobResult）。 */
    internal suspend fun fetchFirstBytes(
        urlStr: String,
        headers: Map<String, String> = emptyMap(),
    ): ByteArray? = withContext(Dispatchers.IO) {
        // v1.0.38：改走 AppHttp 共享单例。Range 只读前 8KB、15 秒不变；
        // 非 2xx/206 返回 null（旧行为）。
        try {
            val r = AppHttp.get(
                urlStr,
                // v1.0.101：嗅探带频道 headers（防盗链列表不带头 403）。
                mapOf("User-Agent" to MacCms.UA) + headers,
                15_000,
                8192,
                range = "bytes=0-8191",
                // v1052 part2 P2-15：直播列表是用户自备地址，局域网源合法
                //（v1.0.29 P1 的 allowLocal 前例）；不加这一行局域网直播源嗅探全拒。
                allowLocal = true,
            )
            if (r.code !in 200..299 && r.code != 206) return@withContext null
            r.bytes
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun fetchLivePlaylist(
        job: LivePlaylistJob,
        force: Boolean,
    ): Result<List<LivePlaylist.LiveChannel>> {
        val ctx = appCtx
        // v1.0.43 P1-6：缓存文件名改 stableHash16——以前是 32 位 hashCode()，
        // 不同列表地址碰撞即共用一个缓存文件（A 列表的频道写进 B 的缓存）。
        val cacheFile = ctx?.let {
            File(File(it.filesDir, "live").apply { mkdirs() }, livePlaylistCacheName(job))
        }
        // 读缓存解析（旧版把报错页也写进了缓存，解析出空就当缓存失效）。
        fun readCached(): List<LivePlaylist.LiveChannel> {
            val f = cacheFile ?: return emptyList()
            if (!f.exists()) return emptyList()
            return try {
                resolveFetchedPlaylist(job, f.readText())
            } catch (_: Exception) {
                emptyList()
            }
        }
        // 缓存新鲜且能解析出频道，直接用。
        if (!force && cacheFile != null && cacheFile.exists() &&
            isLiveCacheFresh(cacheFile.lastModified(), System.currentTimeMillis())
        ) {
            val cached = readCached()
            if (cached.isNotEmpty()) return Result.success(cached)
        }
        return try {
            // v1.0.29 P1：脚本地址（.php 等）先嗅探前 8KB——是流本身就直接
            // 当直链频道，不下载整流；看不出也当直链（fail-open，不丢频道）；
            // 只有确认是列表才全量拉取。
            val base = job.url.trim().substringBefore('?').substringBefore('#').lowercase()
            val isListSuffix = base.endsWith(".m3u") || base.endsWith(".m3u8") || base.endsWith(".txt")
            if (!isListSuffix) {
                when (sniffLiveJob(job.url, { u -> fetchFirstBytes(u, job.headers) })) {
                    SniffKind.STREAM, SniffKind.UNKNOWN -> {
                        return Result.success(
                            listOf(
                                // v1052 part3 P1-04：嗅探判流的直链频道也带上请求头。
                                LivePlaylist.LiveChannel(
                                    job.channelName.ifEmpty { job.groupName }, job.url, job.groupName, job.tvgId, job.headers,
                                ),
                            ),
                        )
                    }
                    SniffKind.LIST -> Unit // 往下全量拉取
                }
            }
            // v1.0.101：带 headers 的列表走 AppHttp 带头拉取（旧路
            // fetchConfigText 不带头，防盗链列表 403）；无头保持旧路
            // （含 JPEG 取尾/HTML 重试语义）。
            val text = if (job.headers.isEmpty()) {
                MacCms.fetchConfigText(job.url)
            } else {
                val r = AppHttp.get(
                    job.url,
                    mapOf("User-Agent" to MacCms.UA, "Accept" to "*/*") + job.headers,
                    30_000,
                    16 * 1024 * 1024,
                    allowLocal = true,
                )
                if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
                if (r.truncated) throw RuntimeException("直播列表超过 16 MB 上限")
                ImportFormat.decodeImportText(r.bytes).removePrefix("\uFEFF")
            }
            val channels = resolveFetchedPlaylist(job, text)
            if (channels.isNotEmpty()) {
                // v1.0.29 P1：只有解析出频道才写缓存——报错页/空结果不再
                // 占 24 小时缓存坑位。
                // v1052 part3 P2-04：原子写盘——先写临时文件再 renameTo，
                // 与 EpgCache.diskWrite 同款；同地址多组并发写同一文件时，
                // 读方不再读到半截文件。
                try {
                    val f = cacheFile
                    if (f != null) {
                        f.parentFile?.mkdirs()
                        val tmp = File(
                            f.parentFile,
                            f.name + "." + java.util.UUID.randomUUID() + ".tmp",
                        )
                        tmp.writeText(text)
                        if (!tmp.renameTo(f)) {
                            try { tmp.delete() } catch (_: Exception) {}
                        }
                    }
                } catch (_: Exception) {}
                Result.success(channels)
            } else {
                // 空结果不算成功：有旧缓存就回退旧缓存，否则报错（调用方记组错误）。
                val stale = readCached()
                if (stale.isNotEmpty()) Result.success(stale)
                else Result.failure(RuntimeException("拉到的不是频道列表（可能源已失效）"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // 拉取异常也回退旧缓存（不断网就丢频道是 P0-3 同款问题）。
            val stale = readCached()
            if (stale.isNotEmpty()) Result.success(stale) else Result.failure(e)
        }
    }

    /**
     * v1.0.23：播放列表并行拉取编排（纯协程逻辑，可单测）：每个任务一个
     * async 并行跑，fetch 完成一个就调一次 onJobDone（调用方增量上屏），
     * 全部收尾才返回；一个任务失败/超时不影响其他任务（fetch 自己把异常
     * 包成 Result，不抛出来）。
     */
    internal suspend fun loadPlaylistsParallel(
        jobs: List<LivePlaylistJob>,
        force: Boolean,
        fetch: suspend (LivePlaylistJob, Boolean) -> Result<List<LivePlaylist.LiveChannel>>,
        onJobDone: suspend (LivePlaylistJob, Result<List<LivePlaylist.LiveChannel>>) -> Unit,
    ) = coroutineScope {
        // v1.0.29 P1：列表拉取限流（4 路）——以前 jobs 全量 async 并发，
        // 列表一多就几十路齐发，弱网下互相挤占、超时扎堆。
        val semaphore = Semaphore(4)
        jobs.map { job ->
            async {
                semaphore.withPermit {
                    val result = fetch(job, force)
                    onJobDone(job, result)
                }
            }
        }.awaitAll()
    }

    /** v1.0.25 直播验活过滤结果：留下的 / 剔除的（不可播）频道。 */
    data class ProbeFilterResult(
        val kept: List<LivePlaylist.LiveChannel>,
        val removed: List<LivePlaylist.LiveChannel>,
    )

    /**
     * v1.0.25：对一批直播频道做可播性检查（导入过滤与打开页过滤共用
     * 同一规则）：每地址只探一次、16 路并行、每批 awaitAll；先查
     * LiveProbeCache（24 小时），没缓存才联网探（probePlayable，
     * 默认可注入 fake 供单测）；UNPLAYABLE 剔除，PLAYABLE 与
     * UNKNOWN（探不出）保留。探完把缓存落盘。
     *
     * v1.0.27：加进度与硬上限——onProgress 每批回调（已探数/总数），
     * 调用方在直播页显示“正在验活 x/N…”；deadlineMs 是整批验活的
     * 墙钟上限（默认不限），超时后剩下的地址不再探、直接保留（宁可
     * 多留一个播不了的，也不误删、更不无限等下去）。
     */
/**
 * v1.0.47 P2-4：验活键 = 地址 + 请求头摘要（纯函数，可单测）——同地址
 * 不同头的频道是不同的验活对象，不能共用第一条的结论；请求头按 key
 * 排序后拼接再哈希，顺序不同、内容相同的头算同一个键。
 */
internal fun probeChannelKey(url: String, headers: Map<String, String>): String =
    url.trim() + "|" + headersDigest(headers)

    internal suspend fun probeFilterChannels(
        channels: List<LivePlaylist.LiveChannel>,
        probe: suspend (LivePlaylist.LiveChannel) -> ProbeResult = { probePlayable(it.url, headers = it.headers) },
        onProgress: (suspend (done: Int, total: Int) -> Unit)? = null,
        deadlineMs: Long = Long.MAX_VALUE,
    ): ProbeFilterResult = coroutineScope {
        // v1.0.101：按（地址+headers 摘要）变体逐个验活——以前同
        // 地址只探第一条的头，其余变体靠补探且缓存回退 url 键，
        // 第一组头能播、第二组头 403 时第二组被误留（或反之误杀）。
        // 有 headers 时缓存只用 variantKey，不读不写 url 键；
        // 无 headers 时同时写 url 键（PlayerScreen 单频道查缓存兼容）。
        val variants = channels
            .filter { it.url.trim().isNotEmpty() }
            .distinctBy { probeChannelKey(it.url, it.headers) }
        val verdictByKey = mutableMapOf<String, ProbeResult>()
        val deadline = if (deadlineMs == Long.MAX_VALUE) Long.MAX_VALUE
        else monotonicNowMs() + deadlineMs
        var done = 0
        onProgress?.invoke(0, variants.size)
        for (chunk in variants.chunked(8)) {
            if (monotonicNowMs() >= deadline) break
            val results = chunk.map { ch ->
                async(Dispatchers.IO) {
                    val url = ch.url.trim()
                    val variantKey = probeChannelKey(url, ch.headers)
                    if (monotonicNowMs() >= deadline) {
                        variantKey to ProbeResult(ProbeVerdict.UNKNOWN, "验活总时限到，未探")
                    } else {
                        val cached = LiveProbeCache.get(variantKey)
                            ?: if (ch.headers.isEmpty()) LiveProbeCache.get(url) else null
                        variantKey to (cached ?: probe(ch).also {
                            LiveProbeCache.put(variantKey, it)
                            if (ch.headers.isEmpty()) LiveProbeCache.put(url, it)
                        })
                    }
                }
            }.awaitAll()
            verdictByKey.putAll(results)
            done += chunk.size
            onProgress?.invoke(done.coerceAtMost(variants.size), variants.size)
        }
        LiveProbeCache.save()
        val kept = ArrayList<LivePlaylist.LiveChannel>()
        val removed = ArrayList<LivePlaylist.LiveChannel>()
        for (ch in channels) {
            val v = verdictByKey[probeChannelKey(ch.url, ch.headers)]?.verdict
            if (v == ProbeVerdict.UNPLAYABLE) removed.add(ch) else kept.add(ch)
        }
        ProbeFilterResult(kept, removed)
    }

    /**
     * v1.0.27：后台验活（导入与打开页共用）：对一批已入库的频道做
     * probeFilterChannels，UNPLAYABLE 的从 liveChannels 界面上隐藏
     * （并持久化），其余不动。整批硬上限 180 秒，超时剩下的
     * 直接保留。进度写 liveProbeProgress，直播页显示“正在验活 x/N…”；
     * 跑完清空。新验活开始时取消旧的。
     *
     * v1.0.29 P0-3：打开页的后台重探只在界面上隐藏（liveChannels），不
     * 改 liveGroups、不持久化删除——断网/临时故障不能永久删用户数据。
     * 只有导入时（persistRemoval=true）才对刚导入的那批做持久化剔除。
     */
    fun startLiveProbeFilter(
        channels: List<LivePlaylist.LiveChannel>,
        persistRemoval: Boolean = false,
        // v1.0.47 P1-14：验活完成回调（主线程调）——调用方把 removed.size
        // 累加进当次导入的 liveSkipped（见 accumulateLiveSkipped）。
        onDone: ((removed: Int) -> Unit)? = null,
    ) {
        // v1052 part3 P2-02：空判断移到取消之前——空列表调用不再先取消
        // 旧验活（全部列表拉取失败时的一次无意义刷新，会把导入时还在跑
        // 的后台验活取消掉，导入报告 liveSkipped 少计）。
        if (channels.isEmpty()) return
        liveProbeJob?.cancel()
        liveProbeGeneration++
        val gen = liveProbeGeneration
        liveProbeJob = scope.launch(Dispatchers.IO) {
            try {
                val total = channels.map { it.url.trim() }.filter { it.isNotEmpty() }.distinct().size
                withContext(uiDispatcher) { liveProbeProgress.value = "正在验活 0/$total…" }
                val filtered = probeFilterChannels(
                    channels,
                    // v1.0.43 P2-8：进度写操作直接 withContext(uiDispatcher)
                    // 切主线程，不再每批 scope.launch 一个新协程。
                    onProgress = { done, t ->
                        withContext(uiDispatcher) {
                            liveProbeProgress.value = "正在验活 $done/$t…"
                        }
                    },
                    deadlineMs = 180_000L,
                )
                // v1.0.47 P1-14：剔除 + 回调都在主线程做（onDone 里可能写
                // 快照状态）；removed 为 0 时回调照常跑（累加 0 是 no-op）。
                withContext(uiDispatcher) {
                    // v1052 part3 P1-01：世代校验——启动后又被取消/被新
                    // 验活顶掉的旧验活，收尾直接丢弃，不再按 URL 从新
                    // 恢复的 liveGroups 里删频道（备份还原后旧验活误删
                    // 新数据的根因）。
                    if (gen != liveProbeGeneration) return@withContext
                    if (filtered.removed.isNotEmpty()) {
                        // v1.0.27 闪退修：liveGroups/liveChannels 是 Compose
                        // 快照状态，只能在主线程改——之前 removeLiveChannels
                        // 直接跑在 IO 协程里，直播页主线程正读同一份列表时
                        // 并发写，闪退（liveChannels 那行原来就包了 Main，
                        // liveGroups 这行漏了）。
                        if (persistRemoval) removeLiveChannels(filtered.removed)
                        liveChannels.removeAll(filtered.removed.toSet())
                        saveLiveChannelsCache()
                        // v1052 part3 D-7：liveHiddenCount 已删（只写不读）。
                    }
                    onDone?.invoke(filtered.removed.size)
                }
            } catch (_: CancellationException) {
                // 取消即停，不报错、不清已探结果。
            } finally {
                // v1.0.47 P2-2：取消后 finally 里的挂起函数必须用 NonCancellable
                // 上下文，否则 withContext 立即抛 CancellationException、
                // 进度文案清不掉（旧验活被新验活取消时残留“正在验活 x/N…”）。
                withContext(NonCancellable + uiDispatcher) { liveProbeProgress.value = "" }
            }
        }
    }

    /** v1.0.27：取消当前后台验活（导入对话框“取消”、新验活开始时用）。
     * v1052 part3 P1-01：取消时世代号 +1，在途旧验活的收尾提交随即失效。 */
    fun cancelLiveProbe() {
        liveProbeJob?.cancel()
        liveProbeJob = null
        liveProbeGeneration++
        liveProbeProgress.value = ""
    }

    /** v1.0.27：从 liveGroups 里按地址删频道（验活剔除用），删完持久化。
     * v1.0.29 P0-4：以前一条备用线路坏了就删整个频道——现在只过滤掉坏
     * 地址，频道还有好地址就保留（urls 与 sourceNames 按下标同步过滤）；
     * 地址全空了才删频道。纯逻辑见 filterLiveGroupsByBadUrls，可单测。 */
    private fun removeLiveChannels(bad: List<LivePlaylist.LiveChannel>) {
        if (bad.isEmpty()) return
        val before = liveGroups.toList()
        // v1.0.101 P0：只删本次验活那一组、精确键命中的频道地址
        // ——以前按 URL 全组删除，同 URL 在别的组的好频道被永久删。
        val filtered = filterLiveGroupsByBadChannels(before, bad)
        if (filtered != before) {
            liveGroups.clear()
            liveGroups.addAll(filtered)
            saveLiveGroups()
            // v1.0.43 P0-7：验活剔掉的频道若正是 lastLiveChannel 指向的，
            // “继续观看”卡也不再顶它。
            if (!lastLiveChannelSurvives(lastLiveChannelParsed(), liveGroups.toList())) {
                clearLastLiveChannel()
            }
        }
    }

    /** 按组名覆盖一批直播组进 liveGroups（v1.0.31：同名组整组替换，
     * 不同组追加，见 replaceLiveGroups；供配置导入用）。调用方
     * （addConfig）在 cfg.lives 非空时调这里，随后立即 saveLiveGroups。 */
    private fun mergeLiveGroups(incoming: List<BoxLiveGroup>): LiveDedupePlan {
        val plan = planLiveGroupDedupe(liveGroups.toList(), incoming)
        liveGroups.clear()
        liveGroups.addAll(plan.merged)
        return plan
    }

    /** 打开直播页后的后台过滤：探完把不可播的从列表里剔掉并累计隐藏数。 */
    private fun runLiveProbeFilter() {
        // v1.0.27：走统一的后台验活（带进度 + 180 秒硬上限），不再各写一套。
        startLiveProbeFilter(liveChannels.toList())
    }

    /** 直播频道 → 临时 Video（id="live:<url 的 stableHash16>"），供播放页用。
     * v1.0.43 P1-6：以前是 32 位 hashCode()，不同频道地址碰撞即共用一个
     * live id（切台、台名全错）。 */
    fun liveVideo(channel: LivePlaylist.LiveChannel): Video {
        val v = Video(
            id = stableLiveVideoId(channel.url),
            title = channel.name, category = "直播", type = "直播",
            year = 0, region = "", genre = channel.group, rating = 0f,
            status = "直播", badge = "直播", episodes = 1, desc = channel.group,
            hot = 0, c1 = 0xFF2B4C7E, c2 = 0xFF6A8FC2, playPage = channel.url,
        )
        setTempVideo(v)
        return v
    }

    fun liveChannelIndex(url: String): Int = liveChannels.indexOfFirst { it.url == url }

    /** v1.0.43 P2-7：lastLiveChannel 改存结构化 JSON {"group","name","url"}
     *（与 liveGroupsToJson 同款），组名/频道名含 ‖ 也不错位。 */
    fun saveLastLiveChannel(channel: LivePlaylist.LiveChannel) {
        lastLiveChannel.value = lastLiveChannelToJson(channel)
        prefs.edit().putString("last_live_channel", lastLiveChannel.value).apply()
    }

    /**
     * v1.0.43 P2-7：读上次看的直播频道——新 JSON 格式与旧 ‖ 格式都认；
     * 读到旧格式时一次性迁成 JSON 写回 prefs（下次直接走 JSON）。
     * W3 的直播“继续观看”卡仍走这个入口。
     */
    fun lastLiveChannelParsed(): LivePlaylist.LiveChannel? {
        val raw = lastLiveChannel.value
        if (raw.isEmpty()) return null
        val parsed = parseLastLiveChannel(raw) ?: return null
        if (!raw.trimStart().startsWith("{") && ::prefs.isInitialized) {
            try {
                prefs.edit().putString("last_live_channel", lastLiveChannelToJson(parsed)).apply()
            } catch (_: Exception) {
            }
        }
        return parsed
    }

    /** v1.0.43 P0-7/P1-2：清掉 lastLiveChannel（内存 + prefs），供删组/
     * 备份还原时“指向的频道已不在”调用；公开给直播页关闭按钮与过期
     * 清理调用（界面侧写不到 prefs，私有限制会让旧值重启后读回）。 */
    fun clearLastLiveChannel() {
        lastLiveChannel.value = ""
        if (::prefs.isInitialized) {
            try { prefs.edit().remove("last_live_channel").apply() } catch (_: Exception) {}
        }
    }

    /** v1.0.43 P1-5：收藏快照写盘（prefs 键 fav_meta）。数据量小，直接 apply。 */
    private fun persistFavMeta() {
        if (!::prefs.isInitialized) return
        try {
            prefs.edit().putString("fav_meta", favMetaToJson(favMeta)).apply()
        } catch (_: Exception) {
        }
    }

    /**
     * v1.0.43 P1-5：收藏开关——签名加默认参数（title/pic），老调用方不用改。
     * 收藏时有标题/海报就同步写快照（W3 的详情页会传标题/海报）；取消收藏
     * 时快照一起删。快照与收藏列表同写 prefs。
     */
    fun toggleFav(id: String, title: String = "", pic: String = "") {
        if (favorites.contains(id)) {
            favorites.remove(id)
            favMeta.remove(id)
        } else {
            favorites.add(id)
            if (title.isNotEmpty() || pic.isNotEmpty()) {
                favMeta[id] = FavMeta(title, pic)
            }
        }
        prefs.edit().putStringSet("favs", favorites.toSet()).apply()
        persistFavMeta()
    }

    /**
     * v1.0.43 P0-2（Store 侧兜底）：videoId == "v01" 且标题为空或标题为演示片名
     * （"星河长明"）的写入直接丢弃——那是 P0-1 回退来的演示片对象反写历史，
     * 会凭空造出一条用户从没看过的星河长明记录并劫持 lastWatchedId。
     * 调用方（W3/W2）保证 id 同源是主防线，这里是最后一道。
     * v1.0.43 P0-4：每次写当前时间 watchedAtMs（历史按它倒序排）。
     * v1.0.43 P1-3：内存更新每次都做，磁盘 persist 10 秒节流一次。
     * v1.0.43 P0-6：lastWatchedId 从 history 派生，不再单独写 prefs。
     */
    fun saveHistory(videoId: String, posMs: Long, durMs: Long, ep: Int = 1, title: String = "", pic: String = "", type: String = "", genre: String = "") {
        if (durMs <= 0 || posMs <= 0) return
        // v1.0.47 P2-8：夹紧 posMs——源站重解析后总时长变短，旧断点越界
        // 不再原样存盘（续播入口不用再靠调用方夹紧）。
        val pos = posMs.coerceAtMost(durMs)
        // v1.0.22：新标题/海报为空时保留旧的（断点保存的调用点不一定每次都有
        // video 对象）；标题/海报一起存，继续观看卡不再靠 videoById() 现查。
        val old = history[videoId]
        val t = title.ifEmpty { old?.title ?: "" }
        val p = pic.ifEmpty { old?.pic ?: "" }
        // v1.0.70：type/genre 同款保留旧值——调用点不一定每次都有 video
        // 对象；老记录缺字段默认空（按未知处理，不参与推荐打分）。
        val ty = type.ifEmpty { old?.type ?: "" }
        val ge = genre.ifEmpty { old?.genre ?: "" }
        // v1.0.47 P2-8：v01 守卫只在 videoById stub 路径上拦截——stub
        // （episodes=1 且 pic 为空）只在 videoByIdOrNull 查不到时才产生；
        // 演示片本身在 videos 列表里，能查到就是用户主动在看演示片，
        // 允许写入（旧守卫不分两种情况，合法演示片观看记录永远写不进去）。
        if (videoId == "v01" && (t.isEmpty() || t == "星河长明") && videoByIdOrNull(videoId) == null) return
        // v1.0.118：saveHistory 的调用点都已核过影片+集身份（播放器
        // 引擎身份守卫 / 内嵌交接同片同集），新写入一律标已核验。
        history[videoId] = HistoryEntry(videoId, pos, durMs, ep.coerceAtLeast(1), t, p, System.currentTimeMillis(), ty, ge, identityVerified = true)
        // v1052 part7 P1-01：写入即按上限修剪（只留最近 500 条，淘汰最旧）。
        if (history.size > HISTORY_MAX_SIZE) {
            val keep = pruneHistoryToLimit(history.toMap()).keys
            history.keys.filter { it !in keep }.forEach { history.remove(it) }
        }
        refreshLastWatchedId()
        persistHistoryThrottled()
    }

    /** v1.0.118：清掉一条未核验旧断点的续播位置（真实时长核对
     * 不通过，判定为旧版串位污染）——保留标题/海报/集号供历史列表，
     * 位置清零，以后不再拿它续播。已核验记录不动。 */
    fun invalidateHistoryResume(videoId: String, actualDurMs: Long) {
        val old = history[videoId] ?: return
        if (old.identityVerified || old.posMs <= 0L) return
        history[videoId] = old.copy(
            posMs = 0L,
            durMs = if (actualDurMs > 0L) actualDurMs else old.durMs,
        )
        persistHistoryThrottled()
    }

    /** v1.0.22：详情回填——老记录没有标题/海报时，从详情取回来补上并持久化。
     * v1.0.70：type/genre 同款回填（老记录缺字段时补上，推荐打分才能用上）。 */
    fun backfillHistoryMeta(videoId: String, title: String, pic: String, type: String = "", genre: String = "") {
        val old = history[videoId] ?: return
        if (title.isEmpty() && pic.isEmpty() && type.isEmpty() && genre.isEmpty()) return
        history[videoId] = old.copy(
            title = title.ifEmpty { old.title },
            pic = pic.ifEmpty { old.pic },
            type = type.ifEmpty { old.type },
            genre = genre.ifEmpty { old.genre },
        )
        persistHistory()
    }

/**
 * v1.0.70：“猜你喜欢”个性化排序（纯函数，可单测；本地计算，不联网、
 * 不新增权限、不写死任何类型名/题材名——type/genre 全是传入数据）。
 * 打分（只排顺序，取前 6）：
 * - 本片同 type +10（相关性打底）；
 * - 用户历史里候选 type 的观看亲密度：每条同 type 记录 1 分，7 天内看的
 *   再 +2、30 天内再 +1，单 type 上限 20 分（习惯重时可盖过同 type 分，
 *   但有上限，不会让一个类型永远霸榜）；
 * - genre 与本片相同（非空）+3 分。
 * 分相同按候选原顺序（稳定排序）。排除本片与已看过的片子（标题归一化比对，
 * MacCms.normalizeTitle，与搜索同名去重同款口径），按 id 去重（旧版 P1-4）。
 * v1.0.70（⑤补丁）：候选之间再按归一化标题拦一道同名去重——同名只留一条。
 * normalizeTitle 不去“国语”这类语言后缀（“香港人在北京 国语”归一化后仍是
 * “香港人在北京国语”），所以去重键是 similarDedupeKey：normalizeTitle 后再
 * 循环剥掉末尾通用语言/版本后缀（国语/粤语/国配/粤配/台配/原声/中字/双语/
 * 中英双字/中文配音/中配/版；与 normalizeTitle 已有的季/部剥离同类通用规则，
 * 不写死站名/片名；空标题仍用 id 当键，避免空标题互相吞掉）。计分分支在排序
 * 后去重（同名留分高的那条），回退分支按原顺序留第一条；已看/当前片的排除集
 * 也换成同一键。normalizeTitle 本身不动，不影响搜索同名去重与跨源匹配。
 * 回退：历史为空、或老记录全无 type（无可用习惯数据）时，退化为旧版做法——
 * 只取本片同 type 候选、原顺序；本片 type 为空时不推荐（无法定相关性）。
 */
internal fun rankSimilarVideos(
    current: Video,
    candidates: List<Video>,
    history: Collection<HistoryEntry>,
    nowMs: Long = System.currentTimeMillis(),
    limit: Int = 6,
): List<Video> {
    if (current.type.isEmpty()) return emptyList()
    val watchedTitles = history.map { similarDedupeKey(it.title) }
        .filter { it.isNotEmpty() }.toHashSet()
    similarDedupeKey(current.title).takeIf { it.isNotEmpty() }?.let { watchedTitles.add(it) }
    // 亲密度按 type 聚合（只看有 type 的记录，老记录 type 为空不参与）。
    val affinity = HashMap<String, Int>()
    for (e in history) {
        val t = e.type
        if (t.isEmpty()) continue
        val recency = when {
            e.watchedAtMs <= 0L -> 0
            nowMs - e.watchedAtMs <= 7L * 24 * 60 * 60 * 1000 -> 2
            nowMs - e.watchedAtMs <= 30L * 24 * 60 * 60 * 1000 -> 1
            else -> 0
        }
        affinity[t] = minOf(20, (affinity[t] ?: 0) + 1 + recency)
    }
    val genreBonus = if (current.genre.isEmpty()) 0 else 3
    // 回退：无可用习惯数据时只取本片同 type、原顺序（旧版做法）。
    if (affinity.isEmpty()) {
        return candidates
            .filter { it.type == current.type && it.id != current.id }
            .distinctBy { it.id }
            .distinctBy { similarDedupeKey(it.title).ifEmpty { it.id } }
            .filter { v -> similarDedupeKey(v.title).let { n -> n.isEmpty() || n !in watchedTitles } }
            .take(limit)
    }
    return candidates
        .filter { it.id != current.id }
        .distinctBy { it.id }
        .filter { v -> similarDedupeKey(v.title).let { n -> n.isEmpty() || n !in watchedTitles } }
        .sortedWith(
            compareByDescending<Video> {
                (if (it.type == current.type) 10 else 0) +
                    (affinity[it.type] ?: 0) +
                    if (it.genre.isNotEmpty() && it.genre == current.genre) genreBonus else 0
            },
        )
        .distinctBy { similarDedupeKey(it.title).ifEmpty { it.id } }
        .take(limit)
}

/**
 * v1.0.70（⑤补丁）：“猜你喜欢”同名去重键——normalizeTitle 后再循环剥掉末尾
 * 通用语言/版本后缀。只剥 listed 后缀；标题本身就是后缀词（如就叫“国语”）
 * 时不剥；“XX 韩语版”这类后缀后还带“版”的，循环里先剥“版”再剥语言词。
 * 质量词（HD/超清/高清）不在表里，不参与合并。
 */
internal fun similarDedupeKey(title: String): String {
    var n = MacCms.normalizeTitle(title)
    if (n.isEmpty()) return ""
    val suffixes = listOf(
        "中英双字", "中文配音", "国语", "粤语", "国配", "粤配", "台配",
        "原声", "中字", "双语", "中配", "版",
    )
    var changed = true
    while (changed) {
        changed = false
        for (s in suffixes) {
            if (n.length > s.length && n.endsWith(s)) {
                n = n.dropLast(s.length)
                changed = true
            }
        }
    }
    return n
}

    /**
     * v1.0.43 P1-3：历史写盘——JSON 构建放 IO 线程（见 writeHistoryJson），
     * 与上次已持久化快照相同就跳过（退出/切后台的重复保存不写两遍）。
     * 删/清空/回填等用户动作直接调这个（立即写盘，不节流）；高频的
     * saveHistory 走下面的 persistHistoryThrottled。
     */
    private fun persistHistory() {
        if (!::prefs.isInitialized) return
        writeHistoryJson(history.toMap())
    }

    /** v1.0.43 P1-3：saveHistory 专用的 10 秒节流写盘——距上次写盘不到
     * 10 秒时只排一个延时任务（已有待写任务就不再排），到点再写一次；
     * 距上次写盘已满 10 秒立即写。 */
    private fun persistHistoryThrottled() {
        if (!::prefs.isInitialized) return
        // v1052 part3 P2-13：节流间隔按单调时钟算（改系统时间不再拉长/缩短节流）。
        val now = monotonicNowMs()
        val elapsed = now - lastHistoryPersistMs
        if (elapsed >= HISTORY_PERSIST_THROTTLE_MS) {
            // 同步先记时间戳——writeHistoryJson 的更新在 IO 协程里异步到，
            // 不先记的话 10 秒内的第二次 saveHistory 还会以为没写过。
            lastHistoryPersistMs = now
            persistHistory()
            return
        }
        if (historyPersistJob?.isActive == true) return
        historyPersistJob = scope.launch {
            delay(HISTORY_PERSIST_THROTTLE_MS - elapsed)
            persistHistory()
        }
    }

    /** v1.0.47 P1-8：历史落盘兜底——取消待写的节流任务，立即同步写盘
     *（IO 线程内 commit，不走 writeHistoryJson 的异步 launch）；
     * MainActivity.onStop 调它，进程被杀时节流窗口内的断点不再丢失。
     * v1052 part7 P1-01：去掉全仓唯一的 runBlocking + 同步 commit——
     * onStop 主线程不再等 IO。JSON 在调用线程现拼（≤500 条，约毫秒级），
     * apply() 同步更新内存态、异步落盘：进程被杀丢的只是节流窗口内
     * ≤10 秒的增量，与现有 10 秒节流是一致的取舍。 */
    fun flushHistory() {
        historyPersistJob?.cancel()
        historyPersistJob = null
        if (!::prefs.isInitialized) return
        val pruned = pruneHistoryToLimit(history.toMap())
        if (pruned.size < history.size) {
            history.keys.filter { it !in pruned.keys }.forEach { history.remove(it) }
        }
        val root = JSONObject()
        pruned.values.forEach { root.put(it.videoId, historyEntryToJson(it)) }
        val json = root.toString()
        if (json == lastPersistedHistoryJson) return
        lastPersistedHistoryJson = json
        lastHistoryPersistMs = monotonicNowMs()
        try {
            prefs.edit().putString("history", json).apply()
        } catch (_: Exception) {
        }
    }

    /** v1.0.29 P2：删除单个直播源（按组名删整个组，含该组全部频道并持久化）。
     * 调用方先弹确认框。 */
    fun removeLiveGroup(name: String) {
        removeLiveGroups(listOf(name))
    }

    /** v1.0.32 多选删除：一次删多个直播分组，只写一次盘；组内频道与组名
     * 一起清（与单删 removeLiveGroup 同款清理）。空集合或一个都没删到
     * 时不写盘。 */
    fun removeLiveGroups(names: Collection<String>) {
        if (names.isEmpty()) return
        val set = names.toSet()
        if (liveGroups.none { it.name in set }) return
        val kept = filterOutLiveGroups(liveGroups.toList(), set)
        liveGroups.clear()
        liveGroups.addAll(kept)
        liveChannels.removeAll { it.group in set }
        liveGroupNames.removeAll(set)
        // v1.0.43 P0-7/P1-2：删组时同步清掉指向已删频道的 lastLiveChannel，
        // 不让删掉的频道继续以“继续观看”形态出现。
        if (!lastLiveChannelSurvives(lastLiveChannelParsed(), liveGroups.toList())) {
            clearLastLiveChannel()
        }
        saveLiveGroups()
        saveLiveChannelsCache()
        bumpEpgUrlsVersion()
    }

    /** v1.0.15 阶段 7：我的页——单条删除历史（删的正好是最后看的那部时，
     * v1.0.43 P0-6：lastWatchedId 从剩下的 history 重新派生，不再单独写 prefs）。 */
    fun removeHistory(videoId: String) {
        history.remove(videoId)
        refreshLastWatchedId()
        persistHistory()
    }

    /** v1.0.15 阶段 7：我的页——一键清空全部观看历史。 */
    fun clearHistory() {
        history.clear()
        refreshLastWatchedId()
        persistHistory()
    }

    /** v1.0.15 阶段 7：我的页——单条取消收藏（快照一起删）。 */
    fun removeFav(id: String) {
        favorites.remove(id)
        favMeta.remove(id)
        prefs.edit().putStringSet("favs", favorites.toSet()).apply()
        persistFavMeta()
    }

    /** v1.0.15 阶段 7：我的页——一键清空全部收藏（快照一起清）。 */
    fun clearFavs() {
        favorites.clear()
        favMeta.clear()
        prefs.edit().putStringSet("favs", favorites.toSet()).apply()
        persistFavMeta()
    }

    // v1.0.43 P2-0：clearAllData 已删（死代码，无调用方；P0-7 的
    // lastLiveChannel 清理改走 removeLiveGroups）。

    /**
     * v1.0.15 阶段 7：直播 EPG 地址收集——TVBox 配置里各频道的 epg 字段，
     * 加 M3U 列表文件头里的 x-tvg-url（已缓存到 filesDir/live/ 的列表
     * 文件里就有，不用重新拉）。没有就返回空，UI 不编造节目单。
     */
    fun liveEpgUrls(): List<String> {
        // v1.0.101：读版本号进快照——列表拉回后 bump，直播页的
        // derivedStateOf 重算（x-tvg-url 在新缓存文件里）。
        epgUrlsVersion.intValue
        val out = LinkedHashSet<String>()
        liveGroups.forEach { g ->
            // 组级 epg 也收集（频道级为空时组级兜底已在解析时填，
            // 旧持久化数据可能只有组级）。
            val ge = g.epg.trim()
            if (ge.startsWith("http://") || ge.startsWith("https://")) {
                if ("{name}" in ge) {
                    g.channels.forEach { ch -> out.add(Epg.expandNameTemplate(ge, ch.name)) }
                } else {
                    out.add(ge)
                }
            }
            g.channels.forEach { ch ->
                val e = ch.epg.trim()
                if (e.startsWith("http://") || e.startsWith("https://")) {
                    // v1.0.29 P1：EPG 模板里的 {name} 按频道名展开；
                    // v1.0.33：展开逻辑抽成 Epg.expandNameTemplate（与
                    // x-tvg-url 那路共用，见下）。
                    out.add(Epg.expandNameTemplate(e, ch.name))
                }
            }
        }
        val xTvgUrls = ArrayList<String>()
        try {
            // v1.0.101：只从现存组的播放列表缓存收集 x-tvg-url——
            // 已删组的旧缓存文件不再复活它的 EPG 地址。
            val expectedNames = collectLiveJobs(liveGroups.toList()).playlists
                .map { livePlaylistCacheName(it) }.toSet()
            val dir = appCtx?.let { java.io.File(it.filesDir, "live") }
            dir?.listFiles()?.forEach { f ->
                if (!f.isFile || f.name !in expectedNames) return@forEach
                f.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val t = line.trim()
                        if (t.startsWith("#EXTM3U")) {
                            val m = Regex("x-tvg-url=\"([^\"]+)\"").find(t)
                            val u = m?.groupValues?.getOrNull(1)?.trim().orEmpty()
                            if (u.startsWith("http://") || u.startsWith("https://")) xTvgUrls.add(u)
                            break
                        }
                        if (!t.startsWith("#")) break
                    }
                }
            }
        } catch (_: Exception) {
        }
        // v1.0.33：x-tvg-url 里的 {name} 也展开（v1.0.29 只做了频道 epg
        // 字段那一路，M3U 文件头这路原样收集、模板没展开）——模板按
        // 去重后的频道名逐个展开；不含 {name} 的地址原样只加一次。
        // 频道很多时展开后的地址也多，首次拉取走直播页的 8 路并行 +
        // EpgCache 1 小时缓存，之后不再重拉（见 Screens.kt LiveScreen）。
        val names = liveGroups.flatMap { g -> g.channels.map { it.name } }
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        out.addAll(Epg.expandEpgNameTemplates(xTvgUrls, names))
        return out.toList()
    }

    /** v1.0.15 阶段 7：备份——源/解析接口/收藏/历史/片库显示源打成一个 JSON 文本（见 Backup.kt）。
     * v1052 part3 P1-02：导出前先 flushHistory()——历史写盘有 10 秒
     * 节流，刚看的断点还在内存里时直接读 prefs 旧串会丢最近 10 秒的进度。 */
    /** v1.0.101：本地脚本/本地包不能进备份的明确说明（UI 展示）。 */
    fun backupLocalFileNote(): String? {
        val localCount = sources.count { src ->
            src.api.startsWith("drpy://") || src.api.startsWith("file://") ||
                src.jar.startsWith("file://") || src.ext.contains("local-packages") ||
                src.api.contains("local-packages")
        }
        if (localCount == 0) return null
        return "注意：$localCount 个源引用本地脚本/本地包文件，文件本体不在备份内，" +
            "还原到新设备后需重新导入本地包"
    }

    /** v1.0.101：还原前预览（先解析展示，用户确认后才 importBackup）。 */
    fun backupPreview(text: String): Backup.BackupPreview? = Backup.preview(text)

    fun exportBackup(): String? {
        flushHistory()
        return Backup.build(
            Backup.BackupData(
                sourcesJson = prefs.getString("sources", "[]") ?: "[]",
                parsesJson = prefs.getString("parses", "[]") ?: "[]",
                favorites = favorites.toList(),
                historyJson = prefs.getString("history", "{}") ?: "{}",
                displaySourceApi = displaySourceApi.value,
                lastWatchedId = lastWatchedId.value,
                // v1.0.29 P2：直播分组也进备份。
                livesJson = liveGroupsToJson(liveGroups.toList()),
                // v1.0.47 P1-7：收藏快照也进备份。
                favMetaJson = favMetaToJson(favMeta),
                vipFlags = vipFlags,
                sniffRulesJson = sniffRulesToJson(sniffRules),
                spiderField = spiderField,
                spiderBaseUrl = spiderBaseUrl,
                appSettingsJson = AppSettings.exportJson(),
            ),
        )
    }

    /**
     * v1.0.15 阶段 7：还原——校验通过才落库（源/解析接口/收藏/历史/
     * 显示源全量替换），校验失败一字不改。返回（是否成功，人话结果）。
     */
    fun importBackup(text: String): Pair<Boolean, String> {
        // v1052 part3 P1-01：还原开头先取消在途直播验活（世代号 +1，
        // 旧验活收尾随即失效）——以前全程不取消，旧验活会把还原后的
        // 频道按 URL 从新 liveGroups 里删掉并持久化，重启也回不来。
        cancelLiveProbe()
        if (text.length > 16 * 1024 * 1024) return false to "备份文件太大（超过 16MB）"
        // v1052 part5 P2-08：备份版本太新（v2+）直接拒绝，不按 v1 静默解析。
        if (Backup.versionOf(text) > Backup.CURRENT_VERSION) return false to "备份版本太新，请升级 App 后再还原"
        val data = Backup.parse(text) ?: return false to "备份文件格式不对（不是本 App 的备份，或内容已损坏）"
        // v1.0.101 P0：在途任务全部取消并递增世代——旧搜索/浏览/
        // 海报预取/直播拉取/历史节流写收尾不再覆盖还原结果。
        searchJob?.cancel(); searchJob = null; searchGeneration.next()
        browseJob?.cancel(); browseJob = null; browseGeneration.next()
        posterPrefetchJob?.cancel(); posterPrefetchJob = null
        historyPersistJob?.cancel(); historyPersistJob = null
        historyWriteGeneration++
        liveLoadGeneration++
        pendingLiveReload = null
        liveLoading.value = false
        liveProbeJob?.cancel(); liveProbeJob = null; liveProbeGeneration++; liveProbeProgress.value = ""
        // v1052 part5 P1-02：还原写盘改原子——以前 4 次独立 apply() 串起
        // 一次还原，中途被杀即半还原（源新、收藏旧）。现在先把全部内容
        // 在内存里算好，再一次 commit() 同步落盘（还原是低频操作，一次
        // 同步写可接受；单次 commit 写整个 prefs 文件是原子的，失败只
        // 留旧文件）；内存清理挪到写盘成功之后。
        var wrote = false
        return try {
            // 全部内容先在内存里算好（不读 prefs、不写盘），再一次 commit。
            val newSources = parseSourcesJson(data.sourcesJson)
            val newParses = parseParsesJson(data.parsesJson)
            // v1.0.47 P1-7：收藏 id 先走 migrateFavIds 再写入（内存 +
            // prefs 同步迁，旧备份里的 mac:<源名>:<vodId> 还原后不再是旧形态）。
            val migratedFavs = migrateFavIds(data.favorites, newSources)
            // v1.0.47 P1-7：收藏快照按备份恢复（key 同样走 migrateVideoId
            // 迁移）；老备份没有 fav_meta 时按空处理（快照随之清空，与旧行为一致）。
            val restoredMeta = favMetaFromJson(data.favMetaJson)
            val migratedMeta = LinkedHashMap<String, FavMeta>()
            restoredMeta.forEach { (id, m) ->
                val nid = migrateVideoId(id, newSources)
                if (nid !in migratedMeta) migratedMeta[nid] = m
            }
            // 历史：解析 → id 迁移 → 按上限修剪；写盘用序列化后的结果，
            // 与 loadHistoryMap() 读回后写回的稳态一致。
            val histPruned = pruneHistoryToLimit(
                migrateHistoryIds(parseHistoryJson(data.historyJson), newSources),
            )
            val histRoot = JSONObject()
            histPruned.values.forEach { histRoot.put(it.videoId, historyEntryToJson(it)) }
            val histJson = histRoot.toString()
            // v1.0.29 P2：直播分组也还原（老备份 lives 为空，还原后就是空）。
            val newLiveGroups = liveGroupsFromJson(data.livesJson)
            // 上次看的直播频道是否还在新分组里（不在则随这次还原一起清掉，
            // 不再单独写一次 prefs）；这里直接解析内存值，不调
            // lastLiveChannelParsed()（后者读到旧 ‖ 格式会额外写回一次）。
            val lastLiveSurvives = lastLiveChannelSurvives(
                parseLastLiveChannel(lastLiveChannel.value), newLiveGroups,
            )
            val committed = prefs.edit()
                .putString("sources", data.sourcesJson)
                .putString("parses", data.parsesJson)
                .putString("history", histJson)
                .putString("display_source_api", data.displaySourceApi)
                // v1.0.43 P0-6：last_watched_id 不再单独持久化——备份里的
                // last_watched 字段只保留读取兼容（见 Backup.kt），导入时
                // 忽略它，lastWatchedId 改为从还原后的 history 派生。
                .putString("lives", data.livesJson)
                .putStringSet("favs", migratedFavs.toSet())
                .putString("fav_meta", favMetaToJson(migratedMeta))
                .putString("vip_flags", JSONArray(data.vipFlags).toString())
                .putString("sniff_rules", data.sniffRulesJson)
                .remove("browse_cache")
                // v1.0.101 P0：旧直播频道缓存/健康分同事务删掉，
                // 重启不再复活还原前的频道与评分。
                .remove("live_channels_cache")
                .remove("source_health")
                .putString("spider_field", data.spiderField ?: "")
                .putString("spider_base_url", data.spiderBaseUrl ?: "")
                .putString("fast_lines", "{}")
                .apply { if (!lastLiveSurvives) remove("last_live_channel") }
                .commit()
            if (!committed) return false to "还原失败：写盘未成功，请重新还原一次"
            wrote = true
            // 写盘的 history 与 writeHistoryJson 的去重口径同步，避免
            // 下次 persist 误判为“与上次写盘相同”而跳过。
            lastPersistedHistoryJson = histJson
            // 写盘成功后再动内存与缓存。
            sources.clear()
            sources.addAll(newSources)
            parses.clear()
            parses.addAll(newParses)
            vipFlags = data.vipFlags
            sniffRules = sniffRulesFromJson(data.sniffRulesJson)
            syncSnifferRules()
            // v1.0.47 P1-7：收藏 id 先走 migrateFavIds 再写入（内存 +
            // prefs 同步迁，旧备份里的 mac:<源名>:<vodId> 还原后不再是旧形态）。
            favorites.clear()
            favorites.addAll(migratedFavs)
            favMeta.clear()
            favMeta.putAll(migratedMeta)
            history.clear()
            history.putAll(histPruned)
            displaySourceApi.value = data.displaySourceApi
            // v1.0.43 P1-2：lastWatchedId 不在新 history 中则置空——派生
            // 逻辑自然覆盖（deriveLastWatchedId 只认 history 里的记录）。
            refreshLastWatchedId()
            // v1.0.29 P2：直播分组也还原（老备份 lives 为空，还原后就是空）。
            liveGroups.clear()
            liveGroups.addAll(newLiveGroups)
            liveChannels.clear()
            liveGroupNames.clear()
            // v1.0.43 P1-2：还原后清理内存缓存——旧源的 tempVideos 与三份
            // 蜘蛛缓存（spiderCatsCache/spiderHomeJsonCache/spiderFiltersCache）
            // 可能与新源同 id 影子命中；lastLiveChannel 若指向不在新
            // liveGroups 的频道则清掉。
            tempVideos.clear()
            tempVideoOrder.clear()
            spiderCatsCache.clear()
            spiderHomeJsonCache.clear()
            spiderFiltersCache.clear()
            // v1.0.47 P1-7：还原末尾再清四份残留——蜘蛛搜索缓存（旧源同
            // api 的搜索结果）、蜘蛛状态、浏览缓存、快线路记忆（已随单次
            // commit 清掉，不让旧源的记忆在新源上生效）。
            spiderSearchCache.clear()
            spiderStatus.clear()
            fastLines.clear()
            clearSourceHealth()
            // v1.0.101：蜘蛛字段随备份还原（老备份无此项则清空，
            // 不留旧配置的 jar 指向）；AppSettings 有才应用，
            // 老备份保持当前设置。
            spiderField = data.spiderField ?: ""
            spiderBaseUrl = data.spiderBaseUrl ?: ""
            data.appSettingsJson?.let { AppSettings.applyJson(it) }
            bumpEpgUrlsVersion()
            // v1052 part3 操作逻辑 4：备份还原清缓存不彻底——残留的直播/
            // EPG 缓存会“复活”旧数据：探针结论文件、EPG 内存 + 落盘缓存、
            // filesDir/live/*.txt 播放列表缓存（24 小时）全部清掉，还原
            // 的语义是全量替换，缓存层跟上。
            try { LiveProbeCache.clear() } catch (_: Exception) {}
            try { EpgCache.clear() } catch (_: Exception) {}
            try { EpgCache.clearDisk() } catch (_: Exception) {}
            try {
                appCtx?.let { ctx ->
                    File(ctx.filesDir, "live").listFiles()?.forEach { f ->
                        try {
                            if (f.isFile && f.name.endsWith(".txt")) f.delete()
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (_: Exception) {}
            // v1052 part5 P1-02：上次看的频道是否存活已在 commit 前算好
            //（lastLiveSurvives），不存活时 prefs 已随单次 commit 清掉，
            // 这里只清内存值，不再单独写一次 prefs。
            if (!lastLiveSurvives) {
                lastLiveChannel.value = ""
            }
            // 源变了，旧的浏览列表/搜索结果全部作废，下次进首页重拉
            currentSource.value = null
            remoteVideos.clear()
            remoteCats.clear()
            remoteTypeId.value = ""
            searchGroups.clear()
            searchDone.value = false
            lastImportReport.value = null
            importedInfo.value = ""
            // v1052 part3 P1-05：还原后直播页重拉——以前只清 liveChannels /
            // liveGroupNames 不重拉，tab 常驻不销毁、进页 effect 不重跑，
            // 切回直播页是空列表且旧失败行残留；现在清掉失败态并重拉一次
            //（force=true，不传 probe，还原不附带验活，与手动模式一致）。
            liveGroupErrors.clear()
            liveFailedJobs.clear()
            liveError.value = ""
            scope.launch { loadLivePlaylists(force = true) }
            true to ("已还原：${sources.size} 个源、${parses.size} 个解析接口、${favorites.size} 条收藏、${history.size} 条历史、${liveGroups.size} 个直播组" +
                (backupLocalFileNote()?.let { "；$it" } ?: ""))
        } catch (e: Exception) {
            // v1052 part5 P1-02：单次 commit() 本身是原子的，写盘失败只留
            // 旧文件；只有 commit 成功后内存更新抛错才可能留混合状态，
            // 那时才报“可能已部分还原，请重新还原一次”。
            false to if (wrote) "还原失败：${e.message}（可能已部分还原，请重新还原一次）"
            else "还原失败：${e.message}"
        }
    }

    /**
     * v1.0.1 的 bug：只在 tempVideos 和演示片里找，在线片（mac:…）永远找不到，
     * 回退到 videos[0]，导致详情页/播放页拿到的标题和集数全是错的（星河长明 24 集），
     * 播放页按错的集数换集、自动连播越界，是闪退的帮凶之一。
     * 修法：先找 tempVideos，再找在线列表 remoteVideos，最后才找演示片。
     * v1.0.22：videoById 仍保留（旧调用点不动），新调用点一律用
     * videoByIdOrNull——查不到就是查不到，绝不回退演示片冒充。
     * v1.0.43 P0-1：videoById 的演示片回退彻底删除——查不到就返回一个
     * id 保留的 stub（title 用 history 存档标题或 id 本身，episodes=1，
     * 其余为空），绝不回退 videos[0]。这只是兜底（调用方拿到 stub 时
     * 应按“影片已失效”处理）、调用方应优先用 videoByIdOrNull；
     * 真正要播历史/收藏里的片时走下面的 resolveVideoById（先拉详情
     * 注册 tempVideos，拉不到返回 null）。演示片本身不受影响：演示片
     * 的 id 在 videoByIdOrNull 里就能查到（videos 列表），走不到 stub。
     */
    fun videoById(id: String): Video =
        videoByIdOrNull(id) ?: Video(
            id = id,
            title = history[id]?.title?.ifEmpty { id } ?: id,
            category = "", type = "", year = 0, region = "", genre = "",
            rating = 0f, status = "", badge = "", episodes = 1, desc = "",
            hot = 0, c1 = 0L, c2 = 0L,
            pic = history[id]?.pic ?: "",
        )

    /** 查不到返回 null，不回退演示片（v1.0.22：继续观看/历史列表用这个）。 */
    fun videoByIdOrNull(id: String): Video? =
        tempVideos[id]
            ?: remoteVideos.firstOrNull { it.id == id }
            ?: videos.firstOrNull { it.id == id }

    /**
     * v1.0.43 P0-1（跨组契约）：按 id 重新拉详情、注册 tempVideos 后返回
     * 真实 Video，拉不到返回 null（调用方显示“影片已失效/源已删除”，
     * 绝不进播放页）。阻塞调用（内部是挂起的网络请求），调用方在 IO
     * 线程调（W3 的播放页入口用它）。
     * - mac：新/旧形态都认（findMacSourceForId：新形态按 api 哈希反查源，
     *   旧形态按源名查源）→ MacCms.detail 后 MacCms.toVideo 注册 tempVideos；
     * - spider：SpiderJson.parseSpiderVideoId 取 siteKey/vodId → Repo.spiderDetail
     *   后 SpiderJson.detailToVideo 注册 tempVideos；
     * - 已在 tempVideos/remoteVideos/演示片里的直接返回，不重复拉；
     * - 其它 id（web/live/parse/旧 web 孤儿 key 等）无法反查详情，返回 null；
     * - 任何异常都吞掉返回 null（catch 所有异常）。
     */
    suspend fun resolveVideoById(id: String): Video? {
        videoByIdOrNull(id)?.let { return it }
        return try {
            when {
                id.startsWith("mac:") -> {
                    val (src, vodId) = findMacSourceForId(id, sources.toList()) ?: return null
                    val item = MacCms.detail(src.api, vodId, macSiteHeaders(src))
                    MacCms.toVideo(src.name, item, src.api).also { setTempVideo(it) }
                }
                id.startsWith("spider:") -> {
                    val (siteKey, vodId) = SpiderJson.parseSpiderVideoId(id) ?: return null
                    val src = sources.firstOrNull { it.key == siteKey } ?: return null
                    val item = spiderDetail(src, vodId) ?: return null
                    SpiderJson.detailToVideo(siteKey, item).also { setTempVideo(it) }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }
}

/** v1052 part7 P1-01：历史按上限修剪（纯函数，可单测）——只留
 * watchedAtMs 最新的 maxSize 条（同值时按原顺序）；未超限原样返回。 */
internal fun pruneHistoryToLimit(
    entries: Map<String, HistoryEntry>,
    maxSize: Int = Repo.HISTORY_MAX_SIZE,
): Map<String, HistoryEntry> {
    if (entries.size <= maxSize) return entries
    return entries.entries.sortedByDescending { it.value.watchedAtMs }
        .take(maxSize).associate { it.key to it.value }
}

/** v1.0.22：一条历史记录的 JSON 编解码（persistHistory / loadHistoryMap 共用，JVM 测试直接测它）。
 * v1.0.43 P0-4：同步读写 watchedAtMs（老记录缺字段默认 0，排最后）。 */
internal fun historyEntryToJson(e: HistoryEntry): JSONObject =
    JSONObject().put("pos", e.posMs).put("dur", e.durMs).put("ep", e.ep)
        .put("title", e.title).put("pic", e.pic).put("watchedAtMs", e.watchedAtMs)
        // v1.0.70：type/genre 新增，老记录读盘时缺字段默认空（见下）。
        .put("type", e.type).put("genre", e.genre)
        // v1.0.118：断点身份核验标记；旧记录无此字段读盘为 false。
        .put("verified", e.identityVerified)

internal fun historyEntryFromJson(id: String, o: JSONObject): HistoryEntry =
    HistoryEntry(
        id,
        o.optLong("pos"),
        o.optLong("dur"),
        // v1.0.9：ep 字段是新增的，老记录没有就默认 1 集
        o.optInt("ep", 1).coerceAtLeast(1),
        // v1.0.22：title/pic 是新增的，老记录没有就默认空
        o.optString("title", ""),
        o.optString("pic", ""),
        // v1.0.43 P0-4：watchedAtMs 是新增的，老记录没有就默认 0（排最后）
        o.optLong("watchedAtMs", 0),
        // v1.0.70：type/genre 是新增的，老记录没有就默认空（按未知处理）
        o.optString("type", ""),
        o.optString("genre", ""),
        o.optBoolean("verified", false),
    )

// v1.0.44 P2-0：ResumeDisplay 与 resolveResumeDisplay 已删——“继续观看”卡
// 在 v1.0.43 P0-6 已删，生产代码零调用，只剩 ResumeDisplayTest 在测它。

/**
 * v1.0.27：直播分组持久化格式（纯函数，可单测）：
 * {"lives": [{"group": "…", "password": "…", "channels": [
 *   {"name": "…", "tvg-id": "…", "tvg-name": "…", "epg": "…",
 *    "urls": […], "sourceNames": […]}]}]}
 * 字段名与 BoxConfig 的 lives 写法一致。格式坏了返回空，不抛异常。
 */
/** v1.0.29 P0-4 纯函数：从直播组里去掉坏地址——urls 与 sourceNames 按
 * 下标同步过滤；某频道地址全空才删频道；空组也去掉。可单测。 */
/**
 * v1.0.101 P0：按精确键删坏频道（纯函数）——只动 bad 频道所属
 * 组里（组名+频道名+headers 摘要）命中的那条频道的那个地址；
 * 同 URL 在其他组/其他频道/不同 headers 下原样保留。频道还有
 * 好地址就保留频道，地址全空才删频道，空组去掉。
 */
internal fun filterLiveGroupsByBadChannels(
    groups: List<BoxLiveGroup>,
    bad: List<LivePlaylist.LiveChannel>,
): List<BoxLiveGroup> {
    if (bad.isEmpty()) return groups
    fun badKey(group: String, name: String, url: String, headers: Map<String, String>) =
        listOf(group, name.trim(), url.trim(), headersDigest(headers))
            .joinToString("\u0000")
    val badKeys = bad.map { badKey(it.group, it.name, it.url, it.headers) }.toSet()
    val out = ArrayList<BoxLiveGroup>()
    for (g in groups) {
        val kept = ArrayList<BoxLiveChannel>()
        for (c in g.channels) {
            val merged = mergeLiveHeaders(g, c)
            val names = listOf(c.name, c.name.ifEmpty { g.name }).distinct()
            val keptIdx = c.urls.indices.filter { idx ->
                names.none { n ->
                    badKey(g.name, n, c.urls[idx], merged) in badKeys ||
                        badKey(g.name, n, c.urls[idx], c.headers) in badKeys
                }
            }
            if (keptIdx.isEmpty()) continue
            kept.add(
                c.copy(
                    urls = keptIdx.map { c.urls[it] },
                    sourceNames = keptIdx.map { c.sourceNames.getOrElse(it) { "源${it + 1}" } },
                ),
            )
        }
        if (kept.isNotEmpty()) out.add(g.copy(channels = kept))
    }
    return out
}

internal fun filterLiveGroupsByBadUrls(groups: List<BoxLiveGroup>, badUrls: Set<String>): List<BoxLiveGroup> {
    val out = ArrayList<BoxLiveGroup>()
    for (g in groups) {
        val kept = ArrayList<BoxLiveChannel>()
        for (c in g.channels) {
            val keptIdx = c.urls.indices.filter { c.urls[it].trim() !in badUrls }
            if (keptIdx.isEmpty()) continue
            kept.add(
                c.copy(
                    urls = keptIdx.map { c.urls[it] },
                    sourceNames = keptIdx.map { c.sourceNames.getOrElse(it) { "源${it + 1}" } },
                ),
            )
        }
        if (kept.isNotEmpty()) out.add(g.copy(channels = kept))
    }
    return out
}

internal fun liveGroupsToJson(groups: List<BoxLiveGroup>): String {
    val livesArr = JSONArray()
    for (g in groups) {
        val chansArr = JSONArray()
        for (c in g.channels) {
            val chObj = JSONObject()
                .put("name", c.name)
                .put("tvg-id", c.tvgId)
                .put("tvg-name", c.tvgName)
                .put("epg", c.epg)
                .put("urls", JSONArray(c.urls))
                .put("sourceNames", JSONArray(c.sourceNames))
            // v1.0.29 P1：频道请求头（非空才写，老文件照常读）。
            if (c.headers.isNotEmpty()) chObj.put("headers", JSONObject(c.headers))
            if (c.logo.isNotEmpty()) chObj.put("logo", c.logo)
            chansArr.put(chObj)
        }
        val groupObj = JSONObject().put("group", g.name)
            .put("password", g.password).put("channels", chansArr)
        // v1.0.101：组级 epg/ua/header/logo 持久化。
        if (g.epg.isNotEmpty()) groupObj.put("epg", g.epg)
        if (g.ua.isNotEmpty()) groupObj.put("ua", g.ua)
        if (g.header.isNotEmpty()) groupObj.put("header", JSONObject(g.header))
        if (g.logo.isNotEmpty()) groupObj.put("logo", g.logo)
        livesArr.put(groupObj)
    }
    return JSONObject().put("lives", livesArr).toString()
}

internal fun liveGroupsFromJson(json: String, onTopLevelError: (() -> Unit)? = null): List<BoxLiveGroup> {
    val out = ArrayList<BoxLiveGroup>()
    try {
        val livesArr = JSONObject(json).optJSONArray("lives") ?: return out
        for (i in 0 until livesArr.length()) {
            val o = livesArr.optJSONObject(i) ?: continue
            val name = o.optString("group", "").trim()
            if (name.isEmpty()) continue
            val channels = ArrayList<BoxLiveChannel>()
            val chArr = o.optJSONArray("channels") ?: continue
            for (j in 0 until chArr.length()) {
                val c = chArr.optJSONObject(j) ?: continue
                val urls = ArrayList<String>()
                val urlsArr = c.optJSONArray("urls")
                if (urlsArr != null) {
                    for (k in 0 until urlsArr.length()) {
                        val u = urlsArr.optString(k, "").trim()
                        if (u.isNotEmpty()) urls.add(u)
                    }
                }
                if (urls.isEmpty()) continue
                val srcNames = ArrayList<String>()
                val namesArr = c.optJSONArray("sourceNames")
                if (namesArr != null) {
                    for (k in 0 until namesArr.length()) srcNames.add(namesArr.optString(k, ""))
                }
                while (srcNames.size < urls.size) srcNames.add("源${srcNames.size + 1}")
                val headers = mutableMapOf<String, String>()
                for (field in listOf("headers", "header")) {
                    val headersObj = c.optJSONObject(field) ?: continue
                    for (k in headersObj.keys()) {
                        val v = headersObj.optString(k, "").trim()
                        if (v.isNotEmpty()) headers[k] = v
                    }
                }
                channels.add(
                    BoxLiveChannel(
                        name = c.optString("name", "").trim(),
                        tvgId = c.optString("tvg-id", "").trim(),
                        tvgName = c.optString("tvg-name", "").trim(),
                        epg = c.optString("epg", "").trim(),
                        urls = urls,
                        sourceNames = srcNames,
                        headers = headers,
                        logo = c.optString("logo", "").trim()
                            .ifEmpty { c.optString("tvg-logo", "").trim() },
                    ),
                )
            }
            if (channels.isEmpty()) continue
            val groupHeader = mutableMapOf<String, String>()
            for (field in listOf("header", "headers")) {
                val ho = o.optJSONObject(field) ?: continue
                for (k in ho.keys()) {
                    val v = ho.optString(k, "").trim()
                    if (v.isNotEmpty()) groupHeader[k] = v
                }
            }
            out.add(
                BoxLiveGroup(
                    name, o.optString("password", ""), channels,
                    epg = o.optString("epg", "").trim(),
                    ua = o.optString("ua", "").trim(),
                    header = groupHeader,
                    logo = o.optString("logo", "").trim(),
                ),
            )
        }
    } catch (_: Exception) {
        // v1052 part3 P2-11：顶层损坏即整表作废——调用方（loadLiveGroups）
        // 记下失败标志，下次保存先备份损坏原串再写，不直接固化丢失。
        onTopLevelError?.invoke()
        return emptyList()
    }
    return out
}
