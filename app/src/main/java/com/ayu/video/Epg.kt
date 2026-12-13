package com.ayu.video
import java.util.zip.GZIPInputStream
import java.time.format.DateTimeFormatter
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.security.MessageDigest
import java.io.File
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder

import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Locale
import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element

/**
 * v1.0.15 阶段 7：直播 EPG（XMLTV + JSON）。
 *
 * 数据来源（只用配置里带的，不编造）：
 * - TVBox 配置里各频道的 epg 字段（BoxLiveChannel.epg）；
 * - M3U 列表文件头里的 x-tvg-url（Repo.liveEpgUrls 收集）。
 * 没有 EPG 地址的频道不显示节目单，不拿别台的节目充数。
 *
 * v1.0.27：匹配优先按 tvg-id——M3U 频道的 tvg-id 与 XMLTV 的
 * <channel id="…"> 精确比对（去空白、不区分大小写）；tvg-id 为空
 * 或对不上再回退按频道名比对 display-name。TXT 频道没有 tvg-id，
 * 仍按频道名。LiveChannel.tvgId 见 LivePlaylist.parse，
 * BoxLiveChannel.tvgId 见配置/导入（Store.addLiveGroup）。
 *
 * 时间：XMLTV 格式 "20261207120000 +0800"，按自带时区解析成 epoch
 * 毫秒；解析失败的节目直接跳过（不拿错时间显示）。
 *
 * v1.0.33：JSON 格式 EPG（实测格式，见 parseJson）——只实测了 51zmt
 * 这一家免费服务（http://epg.51zmt.top:8000/api/diyp/?ch=CCTV1&date=2026-12-08，
 * 2026-12-08 实测能拉到当天全天节目单）；别家 EPG 地址格式可能不一样，
 * 解析器按缺字段容忍来写（缺字段跳过那条，整包坏了就当无节目单）。
 * 两个坑：① 只用 ?ch=，不用 ?channel=（后者返回的 24 条全是占位数据，
 * channel_name 是“未提供”）；② https://epg.112114.xyz/pp.json 是 404，
 * 那家真的入口是 /pp.xml（走 XMLTV 那路）和同样的 ?ch= 接口。
 * 频道匹配不拿 channel_name 对（CCTV1 返回的是“CCTV-1综合”，对不上），
 * 仍按 tvg-id 优先、频道名兜底；JSON 里的频道 id 取 URL 的 ch= 参数。
 */
data class EpgProgramme(
    val channelId: String,
    val startMs: Long,
    val stopMs: Long,
    val title: String,
    val desc: String = "",
)

data class EpgChannel(val id: String, val names: List<String>)

object Epg {
    // v1052 part7 P2-01：SimpleDateFormat 非线程安全，不可放全局单例，
    // 改 ThreadLocal 复用（每节目新建 2 次的构造开销省掉）；两个 Regex
    // 提升为文件级常量（每节目现编 2–3 次的编译开销省掉）。桌面 JVM 计时
    // 未在本沙箱执行（无 JDK，Gradle 禁跑），数字待总负责人单测复核。
    private val xmltvTimeFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US).apply { isLenient = false }
    }
    private val jsonDateFormats: Map<String, ThreadLocal<SimpleDateFormat>> = mapOf(
        "yyyy-MM-dd HH:mm:ss" to ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { isLenient = false }
        },
        "yyyy-MM-dd HH:mm" to ThreadLocal.withInitial {
            SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { isLenient = false }
        },
    )
    private val hmRegex = Regex("^(\\d{1,2}):(\\d{2})$")
    private val hmOnlyRegex = Regex("^\\d{1,2}:\\d{2}$")

    /** "20261207120000 +0800" → epoch 毫秒；解析失败返回 0（调用方跳过该节目）。 */
    fun parseXmltvTime(raw: String): Long {
        val t = raw.trim()
        if (t.isEmpty()) return 0L
        return try {
            val fmt = xmltvTimeFormat.get() ?: return 0L
            fmt.parse(t)?.time ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    /**
     * 解析 XMLTV 文本（纯函数）。返回（频道列表，节目列表）。
     * 格式不对/空文本返回空列表，不抛异常；DOCTYPE 被禁掉（不读外部实体）。
     */
    fun parseXmltv(xml: String): Pair<List<EpgChannel>, List<EpgProgramme>> {
        if (xml.isBlank()) return emptyList<EpgChannel>() to emptyList()
        return try {
            val factory = DocumentBuilderFactory.newInstance()
            try { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) } catch (_: Exception) {}
            try { factory.isExpandEntityReferences = false } catch (_: Exception) {}
            val doc = factory.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
            doc.documentElement.normalize()
            val channels = ArrayList<EpgChannel>()
            val channelNodes = doc.getElementsByTagName("channel")
            for (i in 0 until channelNodes.length) {
                val el = channelNodes.item(i) as? Element ?: continue
                val id = el.getAttribute("id").trim()
                if (id.isEmpty()) continue
                val names = ArrayList<String>()
                val nameNodes = el.getElementsByTagName("display-name")
                for (j in 0 until nameNodes.length) {
                    val n = nameNodes.item(j).textContent?.trim().orEmpty()
                    if (n.isNotEmpty()) names.add(n)
                }
                channels.add(EpgChannel(id, names))
            }
            val programmes = ArrayList<EpgProgramme>()
            val progNodes = doc.getElementsByTagName("programme")
            for (i in 0 until progNodes.length) {
                val el = progNodes.item(i) as? Element ?: continue
                val ch = el.getAttribute("channel").trim()
                val start = parseXmltvTime(el.getAttribute("start"))
                val stop = parseXmltvTime(el.getAttribute("stop"))
                if (ch.isEmpty() || start <= 0L || stop <= start) continue
                // v1052 part7 P2-01：title/desc 改遍历子节点一次取齐，
                // 不再每节目调两次 getElementsByTagName（每次都是全子树扫）。
                var title = ""
                var desc = ""
                val kids = el.childNodes
                for (k in 0 until kids.length) {
                    val n = kids.item(k) as? Element ?: continue
                    when (n.tagName) {
                        "title" -> if (title.isEmpty()) title = n.textContent?.trim().orEmpty()
                        "desc" -> if (desc.isEmpty()) desc = n.textContent?.trim().orEmpty()
                    }
                }
                programmes.add(EpgProgramme(ch, start, stop, title, desc))
            }
            programmes.sortBy { it.startMs }
            channels to programmes
        } catch (_: Exception) {
            emptyList<EpgChannel>() to emptyList()
        }
    }

    /**
     * v1.0.33：JSON 格式 EPG 的时间解析（纯函数）。day 是“请求的那天”
     * （URL 的 date= 参数，或 JSON 自己的 date 字段，见 parseJson）：
     * - "HH:mm"（51zmt 实测格式，只有时分）→ 映射到 day 的那天；
     * - epoch 秒/毫秒：按数值范围判定（< 1e11 按秒 ×1000，>= 1e11 按毫秒，
     *   见 v1.0.43 P2-22）；
     * - "yyyy-MM-dd HH:mm:ss" / "yyyy-MM-dd HH:mm" / ISO8601。
     * 解析失败返回 0（调用方跳过该节目）。
     */
    fun parseJsonTime(raw: String, day: LocalDate, zone: ZoneId = ZoneId.of("Asia/Shanghai")): Long {
        val t = raw.trim()
        if (t.isEmpty()) return 0L
        // "HH:mm"：只有时分，映射到请求的那天。
        // v1.0.47 P1-10：JSON EPG（51zmt 等国内服务）的时间是北京时间，
        // 以前三处都按设备默认时区算，换时区后节目单整体错位；现在默认
        // 按 Asia/Shanghai 算（XMLTV 那路自带 +0800 后缀，不动）。
        val hm = hmRegex.matchEntire(t)
        if (hm != null) {
            return try {
                val h = hm.groupValues[1].toInt()
                val m = hm.groupValues[2].toInt()
                if (h !in 0..23 || m !in 0..59) 0L
                else day.atTime(LocalTime.of(h, m)).atZone(zone).toInstant().toEpochMilli()
            } catch (_: Exception) {
                0L
            }
        }
        // 纯数字：epoch 秒/毫秒。
        // v1.0.43 P2-22：按数值范围判定——< 1e11 按秒（×1000），>= 1e11
        // 按毫秒。以前按位数算（≤10 位按秒），11 位 epoch 秒（公元 5138
        // 年）与 11 位毫秒（1970 年 4 月）两种读法差 5000 年，13 位秒
        // 同样被当毫秒。
        if (t.all { it.isDigit() }) {
            return try {
                val v = t.toLong()
                if (v < 100_000_000_000L) v * 1000L else v
            } catch (_: Exception) {
                0L
            }
        }
        // ISO8601（含 T）：带时区直接转，不带按传入的时区（默认北京时间）。
        if ('T' in t) {
            return try {
                java.time.Instant.parse(t).toEpochMilli()
            } catch (_: Exception) {
                try {
                    LocalDateTime.parse(t).atZone(zone).toInstant().toEpochMilli()
                } catch (_: Exception) {
                    0L
                }
            }
        }
        // "yyyy-MM-dd HH:mm:ss" / "yyyy-MM-dd HH:mm"。
        // v1052 part7 P2-01：SimpleDateFormat 改 ThreadLocal 复用（见
        // 文件头常量）；时区仍按每次调用的 zone 现设（只设字段，不构造）。
        for (pattern in listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd HH:mm")) {
            try {
                val fmt = jsonDateFormats[pattern]?.get() ?: continue
                // v1.0.47 P1-10：无时区的时间戳同样按传入的时区算。
                fmt.timeZone = java.util.TimeZone.getTimeZone(zone)
                val d = fmt.parse(t) ?: continue
                return d.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }

    /** 51zmt 免费服务的水印后缀（每个标题结尾都带），显示时去掉。 */
    private const val FREE_WATERMARK_SUFFIX = " --免费使用"

    /** 占位节目（?channel= 返回的那种“暂未提供节目预告信息”），不显示。 */
    private const val PLACEHOLDER_TITLE = "精彩节目-暂未提供节目预告信息"

    /** 标题清洗（纯函数）：去水印后缀；占位标题返回 ""（调用方跳过该条）。 */
    fun cleanEpgTitle(raw: String): String {
        val t = raw.trim().removeSuffix(FREE_WATERMARK_SUFFIX).trim()
        if (t == PLACEHOLDER_TITLE) return ""
        return t
    }

    private val JSON_START_KEYS = listOf("start", "start_time", "startTime", "begin", "st")
    private val JSON_END_KEYS = listOf("end", "end_time", "endTime", "stop", "et")
    private val JSON_TITLE_KEYS = listOf("title", "name", "program", "programme")
    private val JSON_DESC_KEYS = listOf("desc", "description", "descr", "info")
    private val JSON_CHANNEL_KEYS = listOf("channel", "channel_id", "channelId", "id", "tvg-id", "tvg_id")
    private val JSON_LIST_KEYS = listOf("epg_data", "epg", "programs", "programmes", "list")

    private fun jsonOptString(o: JSONObject, keys: List<String>): String {
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                val v = o.opt(k)
                if (v is String && v.isNotBlank()) return v
                if (v is Number) return v.toString()
            }
        }
        return ""
    }

    private fun jsonOptArray(o: JSONObject, keys: List<String>): JSONArray? {
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                val v = o.opt(k)
                if (v is JSONArray) return v
            }
        }
        return null
    }

    /** JSON 对象的 date 字段（"yyyy-MM-dd"），读不到返回 null。 */
    private fun dateField(o: JSONObject): LocalDate? =
        o.optString("date", "").trim().let { d -> runCatching { LocalDate.parse(d) }.getOrNull() }

    /**
     * v1.0.33：解析 JSON 格式 EPG（纯函数）。返回（频道列表，节目列表），
     * 格式不对/空文本返回空列表，不抛异常。
     *
     * 首要格式（实测，51zmt）：
     * {"channel_name": "CCTV-1综合", "date": "2026-12-08",
     *  "epg_data": [{"start": "01:16", "end": "02:00", "title": "… --免费使用"}]}
     * - start/end 只有 "HH:mm"，映射到请求的那天（urlDay：URL 的 date=
     *   参数；没有时用 JSON 自己的 date 字段；再没有用今天）；
     * - 没有 desc 字段；标题结尾的 " --免费使用" 水印去掉；
     * - 频道 id 取 channelId 参数（调用方从 URL 的 ch= 参数取，见 parseAuto）——
     *   不拿 channel_name 对（CCTV1 返回的是“CCTV-1综合”，对不上），
     *   匹配仍按 tvg-id 优先、频道名兜底（见 channelIdFor）；channel_name
     *   只进 EpgChannel.names 当兜底候选。
     *
     * 兼容格式（别家 EPG，未实测，按缺字段容忍写）：{"data": …} 包裹；
     * 数组形式 [{channel, title, start, end}]；map 形式
     * {"cctv1": [{title, start, end}]}。时间除 HH:mm 外还认 epoch 秒/毫秒、
     * "yyyy-MM-dd HH:mm:ss" 与 ISO8601。
     *
     * 容忍规则：缺字段跳过那条（时间解析失败、结束 ≤ 开始、频道 id 为空
     * 都跳过）；整包坏了返回空（调用方当无节目单）。跨午夜防御：HH:mm
     * 的 end ≤ start 时按次日算（end + 24 小时，这次实测没见到，先防着）。
     */
    fun parseJson(
        text: String,
        channelId: String = "",
        urlDay: LocalDate? = null,
        today: LocalDate = LocalDate.now(),
        // v1.0.47 P1-10：JSON EPG 的时间默认按北京时间算（见 parseJsonTime）。
        zone: ZoneId = ZoneId.of("Asia/Shanghai"),
    ): Pair<List<EpgChannel>, List<EpgProgramme>> {
        // v1052 part3 P2-12：先去 BOM——Kotlin trim() 去不掉 \uFEFF，
        // 带 BOM 的 JSON 首字符是 BOM，走错分支会被当 XML 解析出空。
        val t = text.trim().removePrefix("\uFEFF")
        if (t.isEmpty()) return emptyList<EpgChannel>() to emptyList()
        return try {
            val channels = LinkedHashMap<String, EpgChannel>()
            val programmes = ArrayList<EpgProgramme>()
            fun addChannel(id: String, displayName: String = "") {
                if (id.isEmpty()) return
                val names = linkedSetOf<String>()
                if (displayName.isNotBlank()) names.add(displayName)
                names.add(id)
                val prev = channels[id]
                channels[id] = EpgChannel(id, (prev?.names.orEmpty() + names).distinct())
            }
            fun addProgramme(chId: String, o: JSONObject, day: LocalDate) {
                if (chId.isEmpty()) return
                val startRaw = jsonOptString(o, JSON_START_KEYS)
                val endRaw = jsonOptString(o, JSON_END_KEYS)
                val title = cleanEpgTitle(jsonOptString(o, JSON_TITLE_KEYS))
                if (startRaw.isEmpty() || endRaw.isEmpty() || title.isEmpty()) return
                val start = parseJsonTime(startRaw, day, zone)
                var stop = parseJsonTime(endRaw, day, zone)
                if (start <= 0L || stop <= 0L) return
                val hmPair = hmOnlyRegex.matches(startRaw) &&
                    hmOnlyRegex.matches(endRaw)
                // 跨午夜防御：HH:mm 的 end ≤ start 按次日算；完整时间戳仍按
                // 老规则（stop ≤ start 跳过，不拿错时间显示）。
                if (hmPair && stop <= start) stop += 24 * 3600_000L
                if (stop <= start) return
                val desc = jsonOptString(o, JSON_DESC_KEYS)
                programmes.add(EpgProgramme(chId, start, stop, title, desc))
                addChannel(chId)
            }
            // 数组形式 [{channel, title, start, end}]：根上就是数组，
            // 先处理，不包进 JSONObject（包进去反而分不清）。
            if (t.startsWith("[")) {
                val arr = JSONArray(t)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val ch = jsonOptString(o, JSON_CHANNEL_KEYS).ifEmpty { channelId }
                    addProgramme(ch, o, urlDay ?: today)
                }
                programmes.sortBy { it.startMs }
                return channels.values.toList() to programmes
            }
            if (!t.startsWith("{")) return emptyList<EpgChannel>() to emptyList()
            val root = JSONObject(t)
            // {"data": …} 包裹一层。
            val data = root.opt("data")
            val body: Any = when (data) {
                is JSONObject, is JSONArray -> data
                else -> root
            }
            // v1.0.47 P2-16：根对象的 date 字段——数组/map 分支以前只用
            // urlDay ?: today，JSON 自身的 date 丢了，跨天节目算到今天。
            // day = urlDay ?: bodyDay ?: rootDay ?: today 三路统一
            // （顶层数组形无根对象，仍用 urlDay ?: today）。
            val rootDay = dateField(root)
            val bodyDay = if (body is JSONObject) dateField(body) else null
            val jsonDay = bodyDay ?: rootDay
            when (body) {
                is JSONArray -> {
                    for (i in 0 until body.length()) {
                        val o = body.optJSONObject(i) ?: continue
                        val ch = jsonOptString(o, JSON_CHANNEL_KEYS).ifEmpty { channelId }
                        addProgramme(ch, o, urlDay ?: jsonDay ?: today)
                    }
                }
                is JSONObject -> {
                    val list = jsonOptArray(body, JSON_LIST_KEYS)
                    if (list != null) {
                        // 51zmt 形：{"channel_name", "date", "epg_data": [...]}。
                        val day = urlDay ?: jsonDay ?: today
                        val ch = channelId.ifEmpty {
                            jsonOptString(body, JSON_CHANNEL_KEYS).ifEmpty { body.optString("channel_name", "") }
                        }
                        val displayName = body.optString("channel_name", "")
                        if (ch.isNotEmpty()) addChannel(ch, displayName)
                        for (i in 0 until list.length()) {
                            val o = list.optJSONObject(i) ?: continue
                            // v1052 part3 P1-03：每条按条目级 channel 字段
                            // 取频道 id，整包固定值 ch 只作兜底——单列表
                            // 多频道 JSON 以前全算到一个台头上（或全丢）。
                            val itemCh = jsonOptString(o, JSON_CHANNEL_KEYS).ifEmpty { ch }
                            addProgramme(itemCh, o, day)
                        }
                    } else {
                        // map 形：{"cctv1": [{...}]}；值也可能是单个对象
                        // 或含 programs 列表的对象。
                        val keys = body.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            if (key == "data") continue
                            val v = body.opt(key)
                            when (v) {
                                is JSONArray -> {
                                    for (i in 0 until v.length()) {
                                        val o = v.optJSONObject(i) ?: continue
                                        addProgramme(key, o, urlDay ?: jsonDay ?: today)
                                    }
                                }
                                is JSONObject -> {
                                    val sub = jsonOptArray(v, JSON_LIST_KEYS)
                                    if (sub != null) {
                                        for (i in 0 until sub.length()) {
                                            val o = sub.optJSONObject(i) ?: continue
                                            addProgramme(key, o, urlDay ?: jsonDay ?: today)
                                        }
                                    } else {
                                        addProgramme(key, v, urlDay ?: jsonDay ?: today)
                                    }
                                }
                                else -> Unit
                            }
                        }
                    }
                }
            }
            programmes.sortBy { it.startMs }
            channels.values.toList() to programmes
        } catch (_: Exception) {
            emptyList<EpgChannel>() to emptyList()
        }
    }

    /** URL 查询参数（纯函数）：?ch=CCTV1&date=2026-12-08 里的值，URL 解码；没有返回 null。 */
    fun urlQueryParam(url: String, name: String): String? {
        return try {
            val q = url.substringAfter('?', "")
            if (q.isEmpty()) return null
            for (part in q.split('&')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                if (part.substring(0, eq) == name) {
                    return URLDecoder.decode(part.substring(eq + 1), "UTF-8").trim().takeIf { it.isNotEmpty() }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    /**
     * v1.0.33：EPG 文本自动分流（纯函数）——首个非空字符是 { 或 [，
     * 或 Content-Type 是 application/json 时走 JSON 解析，否则走现有
     * XMLTV 解析；JSON 解析结果为空时再试一次 XML（内容标错了也能兜底）。
     * URL 的 ch= 参数当 JSON 频道 id、date= 参数当请求的那天（见 parseJson）。
     */
    fun parseAuto(
        text: String,
        url: String = "",
        contentType: String? = null,
        today: LocalDate = LocalDate.now(),
        // v1.0.47 P1-10：JSON EPG 的时间默认按北京时间算（见 parseJsonTime）。
        zone: ZoneId = ZoneId.of("Asia/Shanghai"),
    ): Pair<List<EpgChannel>, List<EpgProgramme>> {
        // v1052 part3 P2-12：先去 BOM（与 parseJson 同款；trim() 去不掉
        // \uFEFF，带 BOM 的 JSON 首字符是 BOM，looksJson 会判假）。
        val t = text.trim().removePrefix("\uFEFF")
        if (t.isEmpty()) return emptyList<EpgChannel>() to emptyList()
        val first = t.first()
        val looksJson = contentType?.contains("json", ignoreCase = true) == true ||
            first == '{' || first == '['
        if (!looksJson) return parseXmltv(text)
        val ch = urlQueryParam(url, "ch") ?: ""
        val urlDay = urlQueryParam(url, "date")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val json = parseJson(t, ch, urlDay, today, zone)
        if (json.first.isNotEmpty() || json.second.isNotEmpty()) return json
        return parseXmltv(text)
    }

    /**
     * v1.0.33：EPG 地址模板里的 {name} 按频道名展开（纯函数，URL 编码后拼入）。
     * 频道 epg 字段那路（v1.0.29 已有）与 x-tvg-url 那路共用。
     */
    fun expandNameTemplate(url: String, name: String): String =
        if ("{name}" in url) url.replace("{name}", URLEncoder.encode(name, "UTF-8")) else url

    /**
     * v1.0.33：批量展开（纯函数）——不含 {name} 的地址原样只加一次；
     * 含 {name} 的模板按去重后的频道名逐个展开；没有频道名可展时模板
     * 直接丢掉（展不开的地址拉了也没用）。结果去重保序。
     */
    fun expandEpgNameTemplates(urls: List<String>, names: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (u in urls) {
            if ("{name}" !in u) {
                out.add(u)
                continue
            }
            for (n in names) out.add(expandNameTemplate(u, n))
        }
        return out.toList()
    }

    /** 按频道名找 XMLTV 频道 id（display-name 去空白、不区分大小写；没有返回 null）。 */
    /**
     * v1.0.27：优先按 tvg-id 匹配（M3U 频道），再回退按频道名。
     * - tvgId 非空时先在全部 channel 的 id 里精确找（去空白、不区分
     *   大小写）；找得到就返回，不再看名字——名字经常对不上（如
     *   “CCTV-1 综合” vs “cctv1”），tvg-id 是 XMLTV 的主键；
     * - tvgId 为空或没对上时，按老规则：channel id 或任一 display-name
     *   与频道名相等（去空白、不区分大小写）。
     */
    fun channelIdFor(channels: List<EpgChannel>, channelName: String, tvgId: String = ""): String? {
        val id = tvgId.trim()
        if (id.isNotEmpty()) {
            for (ch in channels) {
                if (ch.id.equals(id, ignoreCase = true)) return ch.id
            }
        }
        val want = channelName.trim()
        if (want.isEmpty()) return null
        for (ch in channels) {
            if (ch.id.equals(want, ignoreCase = true)) return ch.id
            if (ch.names.any { it.equals(want, ignoreCase = true) }) return ch.id
        }
        return null
    }

    /** 某频道在 now 时刻的（当前节目，下一个节目）；都没有返回 (null, null)。 */
    fun nowAndNext(
        programmes: List<EpgProgramme>,
        channelId: String,
        nowMs: Long,
    ): Pair<EpgProgramme?, EpgProgramme?> {
        var current: EpgProgramme? = null
        var next: EpgProgramme? = null
        for (p in programmes) {
            if (p.channelId != channelId) continue
            if (p.startMs <= nowMs && nowMs < p.stopMs) {
                current = p
            } else if (p.startMs > nowMs && next == null) {
                next = p
            }
            if (current != null && next != null) break
        }
        return current to next
    }

    /**
     * v1052 part7 P1-02：EPG 节目预索引——按频道 id 分组、组内按开始时间排好。
     * 建一次（EPG 数据更新时重建），60 秒 ticker 只查索引，不再每频道全量扫节目单。
     * 量级是静态推算，注释里只写做法、不写实测数字。
     */
    fun buildProgrammeIndex(programmes: List<EpgProgramme>): Map<String, List<EpgProgramme>> =
        programmes.groupBy { it.channelId }.mapValues { (_, list) -> list.sortedBy { it.startMs } }

    /**
     * v1052 part7 P1-02：查索引取（当前节目，下一个节目）——与 nowAndNext(List)
     * 同语义：二分定位第一个 startMs > now 的节目（即下个），再往回找覆盖 now
     * 的节目（即当前，取开始最晚的那个，与线性版“后匹配的覆盖前一个”一致）。
     * 常规不重叠的节目单往回只看前一个（前一个不覆盖则更早的结束得更早）；
     * 时间重叠时往回多走几步，最坏退化到重叠深度。
     */
    fun nowAndNext(
        index: Map<String, List<EpgProgramme>>,
        channelId: String,
        nowMs: Long,
    ): Pair<EpgProgramme?, EpgProgramme?> {
        val list = index[channelId] ?: return null to null
        var lo = 0
        var hi = list.size
        while (lo < hi) {
            val mid = (lo + hi) / 2
            if (list[mid].startMs > nowMs) hi = mid else lo = mid + 1
        }
        val next = list.getOrNull(lo)
        var current: EpgProgramme? = null
        var i = lo - 1
        while (i >= 0) {
            val p = list[i]
            if (p.startMs <= nowMs && nowMs < p.stopMs) {
                current = p
                break
            }
            i--
        }
        return current to next
    }

    /** v1052 part7 P1-02：给一份拉回的 EPG 建预索引（频道 + 节目各建一次）。 */
    fun indexEpgPart(channels: List<EpgChannel>, programmes: List<EpgProgramme>): EpgPartIndex =
        EpgPartIndex(EpgChannelIndex(channels), buildProgrammeIndex(programmes))
}

/**
 * v1052 part7 P1-02：EPG 频道 id 预索引——建一次（EPG 数据更新时重建），
 * 查 id 不再每频道线性扫全部 EpgChannel。语义与 Epg.channelIdFor 一致：
 * tvgId 只在 id 里精确找（不区分大小写），找不到再回退按频道名（id 或任一
 * display-name，不区分大小写）；byAny 按频道顺序先到先得，与原线性扫的
 * 先后口径一致。
 */
class EpgChannelIndex(channels: List<EpgChannel>) {
    private val byId: Map<String, String> = buildMap {
        for (ch in channels) {
            val k = ch.id.lowercase(Locale.ROOT)
            if (!containsKey(k)) put(k, ch.id)
        }
    }
    private val byAny: Map<String, String> = buildMap {
        for (ch in channels) {
            val idKey = ch.id.lowercase(Locale.ROOT)
            if (!containsKey(idKey)) put(idKey, ch.id)
            for (n in ch.names) {
                val nameKey = n.lowercase(Locale.ROOT)
                if (!containsKey(nameKey)) put(nameKey, ch.id)
            }
        }
    }

    fun idFor(channelName: String, tvgId: String = ""): String? {
        val id = tvgId.trim()
        if (id.isNotEmpty()) {
            byId[id.lowercase(Locale.ROOT)]?.let { return it }
        }
        val want = channelName.trim()
        if (want.isEmpty()) return null
        return byAny[want.lowercase(Locale.ROOT)]
    }
}

/** v1052 part7 P1-02：一份 EPG 的预索引（频道 id 索引 + 节目按频道分组排序）。 */
data class EpgPartIndex(
    val channels: EpgChannelIndex,
    val programmesByChannel: Map<String, List<EpgProgramme>>,
)

/**
 * EPG 拉取 + 1 小时内存缓存（按地址缓存整份解析结果）。
 * 拉取失败返回 null（调用方只显示无节目单，不报错、不重试刷屏）；
 * 同一地址 1 小时内不再重复拉。缓存只放内存，App 重启即失。
 */
/**
 * EPG 拉取 + 1 小时缓存（按地址缓存整份解析结果）。
 * 拉取失败返回 null（调用方只显示无节目单，不报错、不重试刷屏）；
 * 同一地址 1 小时内不再重复拉。
 *
 * v1.0.28（抄 FongMi 三点）：
 * 1. 落盘缓存：解析前的原始 XML 按 md5(地址) + ".xml" 存 filesDir/epg，
 *    重启直接读（1 小时 TTL 按文件时间算），不用每次重拉；内存仍是 L1。
 * 2. gzip 嗅探：.xml.gz 靠魔数 1f 8b 识别解压，不靠后缀。
 * 3. 模板型按天拉三天：地址含 {date} 时拉昨天/今天/明天三份合并
 *    （日期格式 yyyy-MM-dd）；全量 XMLTV 不用。
 */
object EpgCache {
    // v1052 part3 P2-13：内存缓存 TTL 改单调时钟——atMs 仍存壁钟（仅作
    // 记录/调试），atMonoMs 存 SystemClock.elapsedRealtime()，TTL 按
    // 单调时钟算，改系统时间不再冻住或冲掉缓存。JVM 单测里 SystemClock
    // 是 stub，monoNowMs() 兜底回壁钟（与 PlaybackSpeedMeter 同款）。
    internal fun monoNowMs(): Long = try {
        SystemClock.elapsedRealtime()
    } catch (_: Exception) {
        System.currentTimeMillis()
    }

    private data class Entry(
        val atMs: Long,
        val atMonoMs: Long,
        val channels: List<EpgChannel>,
        val programmes: List<EpgProgramme>,
        // v1.0.101：模板型（{date}）合并条目记拉取日期——跨天后
        // TTL 没到也失效（昨天/今天/明天三份的窗口已移位）。
        val day: LocalDate = LocalDate.now(),
    )

    /** v1.0.101：缓存是否新鲜（纯函数）——未来时间（时钟回拨/
     * 文件时间在未来）一律算过期，不冻住；模板条目跨天过期。 */
    internal fun isEntryFresh(
        atMonoMs: Long,
        monoNowMs: Long,
        day: LocalDate,
        today: LocalDate,
        isTemplate: Boolean,
    ): Boolean {
        val age = monoNowMs - atMonoMs
        if (age < 0 || age >= TTL_MS) return false
        if (isTemplate && day != today) return false
        return true
    }

    const val TTL_MS = 3600_000L

    // v1.0.43 P1-44：get() 的总超时（昨天/今天/明天三份并行拉的等待上限）。
    const val GET_TOTAL_TIMEOUT_MS = 15_000L

    // v1052 part3 P2-07：空节目单负缓存——空结果只记 10 分钟 tombstone
    //（与 LiveProbeCache 的 UNKNOWN TTL 同款），到期再重拉；不再每次
    // 进页/切组都重拉常年返回 200 空节目单的端点。
    internal const val NEGATIVE_TTL_MS = 10 * 60 * 1000L
    private val negativeUntil = Collections.synchronizedMap(mutableMapOf<String, Long>())

    private val cache = Collections.synchronizedMap(mutableMapOf<String, Entry>())

    // v1.0.47 P2-1：按地址的 Mutex——get() 里“查缓存 → 拉取 → 写缓存”
    // 三步原子化，同一地址并发只拉一次（以前 synchronizedMap 只保证
    // 单步原子，并发下同一地址会重复拉取多次）。
    private val urlMutexes = ConcurrentHashMap<String, Mutex>()

    /** 落盘目录（Repo.init 时设 filesDir/epg；没设时只用内存）。 */
    @Volatile
    private var dir: File? = null

    fun init(dir: File?) {
        this.dir = dir
    }

    suspend fun get(epgUrl: String): Pair<List<EpgChannel>, List<EpgProgramme>>? {
        val mutex = urlMutexes.computeIfAbsent(epgUrl) { Mutex() }
        try {
            return mutex.withLock {
                val now = System.currentTimeMillis()
                val monoNow = monoNowMs()
                cache[epgUrl]?.let {
                    if (isEntryFresh(
                            it.atMonoMs, monoNow, it.day, LocalDate.now(),
                            epgUrl.contains("{date}"),
                        )
                    ) return@withLock it.channels to it.programmes
                }
                // v1052 part3 P2-07：负缓存期内直接返回 null（无节目单），
                // 不再重拉；过期条目顺手清掉。
                negativeUntil[epgUrl]?.let { until ->
                    if (monoNow < until) return@withLock null
                    negativeUntil.remove(epgUrl)
                }
                try {
                    // v1.0.43 P1-44：三份并行拉（async + awaitAll），不再串行等
                    // 三个 10 秒；get() 加总超时 15 秒，超时按拉取失败返回 null
                    // （调用方只显示无节目单）。注意：超时的取消拦不住 OkHttp
                    // 的阻塞读（与探针同款限制），总超时是调用方的等待上限。
                    val merged = withTimeoutOrNull(GET_TOTAL_TIMEOUT_MS) {
                        coroutineScope {
                            val parts = expandEpgTemplate(epgUrl)
                                .map { url -> async { fetchOne(url) } }
                                .awaitAll().filterNotNull()
                            if (parts.isEmpty()) null else mergeEpgParts(parts)
                        }
                    } ?: return@withLock null
                    // v1.0.47 P1-13：空节目单不进缓存（见 fetchOne）——坏响应
                    // （200 空节目单）不再冻住一小时。
                    if (merged.second.isNotEmpty()) {
                        cache[epgUrl] = Entry(now, monoNow, merged.first, merged.second)
                    } else {
                        // v1052 part3 P2-07：空节目单记 10 分钟负缓存。
                        negativeUntil[epgUrl] = monoNow + NEGATIVE_TTL_MS
                        if (negativeUntil.size > 512) {
                            synchronized(negativeUntil) {
                                negativeUntil.entries.removeIf { it.value <= monoNow }
                            }
                        }
                    }
                    merged
                } catch (_: Exception) {
                    null
                }
            }
        } finally {
            // v1052 part3 P2-06：用完删 map 项——正在等锁的协程持有的是
            // Mutex 对象本身，删项不影响它；新来的调用方会建一把新锁、
            // 最多多拉一次，不 corrupt。
            urlMutexes.remove(epgUrl, mutex)
        }
    }

    /** 单个地址：内存 → 落盘 → 网络（网络部分除外，可单测其余逻辑）。 */
    private suspend fun fetchOne(url: String, zone: ZoneId = ZoneId.of("Asia/Shanghai")): Pair<List<EpgChannel>, List<EpgProgramme>>? {
        val now = System.currentTimeMillis()
        val monoNow = monoNowMs()
        cache[url]?.let {
            // v1052 part3 P2-13：内存 TTL 按单调时钟算（见 Entry）。
            if (isEntryFresh(it.atMonoMs, monoNow, it.day, LocalDate.now(), false)) {
                return it.channels to it.programmes
            }
        }
        // v1.0.29 P1：磁盘读 + XML 解析放 IO 线程——以前跑在调用方
        // （直播页 LaunchedEffect 是主线程），大节目单会卡死界面。
        val diskText = withContext(Dispatchers.IO) { diskRead(url, now) }
        diskText?.let { text ->
            // v1.0.33：按内容分流（JSON 走 parseJson，XML 走 parseXmltv，
            // 见 Epg.parseAuto）；落盘文件后缀仍是历史遗留的 .xml（内容
            // 可能是 XML 或 JSON，别按后缀认格式）。
            val parsed = withContext(Dispatchers.IO) { Epg.parseAuto(text, url, null, LocalDate.now(), zone) }
            // v1.0.47 P1-13：解析出空节目单时不写内存缓存，删磁盘文件
            // 而不是缓存它——200 空/占位响应不再冻住一小时，下次启动
            // 重拉时也不再读到这份坏磁盘缓存。
            if (parsed.second.isEmpty()) {
                withContext(Dispatchers.IO) { deleteDisk(url) }
            } else {
                cache[url] = Entry(now, monoNow, parsed.first, parsed.second)
            }
            return parsed
        }
        return try {
            val (text, contentType) = withContext(Dispatchers.IO) { fetchText(url) }
            val parsed = withContext(Dispatchers.IO) { Epg.parseAuto(text, url, contentType, LocalDate.now(), zone) }
            // v1.0.47 P1-13：网络分支同理——空节目单不写内存缓存与磁盘缓存。
            if (parsed.second.isNotEmpty()) {
                cache[url] = Entry(now, monoNow, parsed.first, parsed.second)
                diskWrite(url, text)
            }
            parsed
        } catch (_: Exception) {
            null
        }
    }

    /** 测试用：清空缓存。 */
    fun clear() {
        cache.clear()
        negativeUntil.clear()
    }

    /** v1052 part3 操作逻辑 4：备份还原清 EPG 落盘缓存用——删 dir 下
     * 全部落盘文件（可再生），不碰别的目录。 */
    fun clearDisk() {
        val d = dir ?: return
        try {
            d.listFiles()?.forEach { f ->
                try {
                    if (f.isFile) f.delete()
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    /** 模板展开（纯函数，可单测）：含 {date} 拉昨天/今天/明天三份。 */
    fun expandEpgTemplate(epgUrl: String, today: LocalDate = LocalDate.now()): List<String> {
        if (!epgUrl.contains("{date}")) return listOf(epgUrl)
        val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        return listOf(-1L, 0L, 1L).map { off ->
            epgUrl.replace("{date}", today.plusDays(off).format(fmt))
        }
    }

    /** 多份合并（纯函数，可单测）：频道按 id 去重，节目按（频道，开始时间）去重。 */
    fun mergeEpgParts(
        parts: List<Pair<List<EpgChannel>, List<EpgProgramme>>>,
    ): Pair<List<EpgChannel>, List<EpgProgramme>> {
        val channels = LinkedHashMap<String, EpgChannel>()
        val seenProgrammes = LinkedHashSet<Triple<String, Long, String>>()
        val programmes = ArrayList<EpgProgramme>()
        for ((chs, progs) in parts) {
            for (c in chs) channels.putIfAbsent(c.id, c)
            for (p in progs) {
                if (seenProgrammes.add(Triple(p.channelId, p.startMs, p.title))) programmes.add(p)
            }
        }
        // v1.0.43 P2-22：合并后按开始时间重排——目前三份按昨天/今天/
        // 明天顺序拼恰好有序，换顺序的调用方会踩坑。
        programmes.sortBy { it.startMs }
        return channels.values.toList() to programmes
    }

    /** gzip 嗅探（纯函数，可单测）：魔数 1f 8b 就解压，否则按 UTF-8 读。
     * v1.0.29 P1：解压后同样限量 16MB——gzip 炸弹（小文件解出几个 GB）
     * 以前会直接 OOM。 */
    fun decompressIfGzip(bytes: ByteArray): String {
        if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            val out = GZIPInputStream(ByteArrayInputStream(bytes)).use { readLimited(it, 16 * 1024 * 1024) }
            return out.toString(Charsets.UTF_8)
        }
        return bytes.toString(Charsets.UTF_8)
    }

    /** 流式限量读（纯函数，可单测）：最多读 limit 字节，超了就停
     * （不装箱成 List<Byte>、不 OOM；以前 readBytes().take(16M)
     * 会把整流读进内存再装箱）。 */
    fun readLimited(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(limit, 8192))
        val buf = ByteArray(8192)
        var total = 0
        while (total < limit) {
            val n = input.read(buf, 0, minOf(buf.size, limit - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    /** 落盘读：md5(地址) + ".xml"，1 小时内有效。
     * v1052 part3 P2-13：文件 lastModified 是壁钟时间，只能作粗略判断
     *（审计修法允许）；内存 TTL 已改单调时钟，见 Entry.atMonoMs。 */
    fun diskRead(url: String, nowMs: Long = System.currentTimeMillis()): String? {
        val d = dir ?: return null
        return try {
            val f = File(d, diskName(url))
            if (!f.exists()) return null
            // v1.0.101：文件时间在未来（时钟回拨）算过期。
            val age = nowMs - f.lastModified()
            if (age < 0 || age >= TTL_MS) return null
            // v1.0.43 P1-44：diskRead 改 readLimited（限量 16MB，与
            // decompressIfGzip 一致）——以前 f.readText() 无上限，
            // 大 XMLTV 文件可把内存打爆。
            val bytes = f.inputStream().use { readLimited(it, 16 * 1024 * 1024) }
            String(bytes, Charsets.UTF_8).takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    /** v1.0.47 P1-13：删磁盘缓存文件（解析出空节目单时调，不缓存坏结果）。 */
    fun deleteDisk(url: String) {
        val d = dir ?: return
        try {
            File(d, diskName(url)).delete()
        } catch (_: Exception) {
        }
    }

    /** v1.0.47 P2-1：原子写盘——先写临时文件再 renameTo 换名，不再直接
     * 截断写目标文件（并发同地址拉取时读方不再读到半截内容）。
     * renameTo 失败时删临时文件、不写目标文件。 */
    fun diskWrite(url: String, xml: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val target = File(d, diskName(url))
            // v1.0.101：tmp 随机后缀——同地址并发写不再共用一个
            // tmp 文件互相截断。
            val tmp = File(
                d,
                diskName(url) + "." + java.util.UUID.randomUUID().toString() + ".tmp",
            )
            tmp.writeText(xml, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                try {
                    tmp.delete()
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    fun diskName(url: String): String {
        val md = MessageDigest.getInstance("MD5")
        // 注意："%02x".format(byte) 对 ≥0x80 的字节会按有符号 long 展开
        // （见 MacCms AES 的同款坑），先 and 0xFF 再格式化。
        val hex = md.digest(url.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "$hex.xml"
    }

    /** 拉取 EPG 文本 + Content-Type（v1.0.33：Content-Type 是 JSON 判定的
     * 第二路信号，见 Epg.parseAuto；首选信号仍是首个非空字符）。
     * v1.0.38：改走 AppHttp 共享单例。Accept-Encoding 不手动设——
     * OkHttp 自己加 gzip 并透明解压，decompressIfGzip 对已解压的
     * 文本直接按 UTF-8 读（魔数不对就不解压），行为不变；10 秒超时不变。 */
    private fun fetchText(urlStr: String): Pair<String, String?> {
        val r = AppHttp.get(
            urlStr,
            mapOf(
                "User-Agent" to MacCms.UA,
                "Accept" to "application/xml, text/xml, application/json, */*",
            ),
            10_000,
            16 * 1024 * 1024,
            // v1052 part2 P2-15：EPG 地址与直播列表同属用户自备地址，局域网
            // EPG（如自建 IPTV 服务）合法，与 fetchFirstBytes 的 allowLocal 前例一致。
            allowLocal = true,
        )
        if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
        // v1.0.47（infra P1-2 残留）：超 16MB 即抛错，不拿截断的 XML/JSON
        // 当完整内容解析——与 MacCms.kt:249/679/823/1482 四处判超限一致。
        if (r.truncated) throw RuntimeException("EPG 响应超过 16 MB 上限")
        return decompressIfGzip(r.bytes) to r.contentType
    }
}
