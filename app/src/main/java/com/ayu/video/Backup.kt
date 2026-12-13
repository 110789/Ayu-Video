package com.ayu.video

import org.json.JSONArray
import org.json.JSONObject

/**
 * v1.0.15 阶段 7：备份与还原（纯函数，可 JVM 单测）。
 *
 * 备份 = 一个 JSON 对象，装六份内容：
 * - sources：VideoSource 数组 JSON 文本（与 SharedPreferences 里
 *   "sources" 存的格式完全一致，还原时走同一套 loadSources 解析，
 *   老版本备份也能读）；
 * - parses：解析接口数组 JSON 文本（同理）；
 * - favs：收藏 id 数组；history：{videoId: {pos, dur, ep}} 对象；
 * - display：片库显示源的 api。
 * - fav_meta（v1.0.47 P1-7）：收藏快照 {id: {title, pic}}。
 *
 * 还原时严格校验：顶层须是对象；sources/parses 须是数组（元素须是
 * 对象且带 api 字段）；favs 须是字符串数组；history 须是对象（值须
 * 是对象）；display 须是字符串。任一项对不上就整体拒绝（返回 null，
 * 不落库一半），不静默丢数据。顶层多余字段直接忽略（向前兼容）。
 */
object Backup {
    data class BackupData(
        val sourcesJson: String,
        val parsesJson: String,
        val favorites: List<String>,
        val historyJson: String,
        val displaySourceApi: String,
        val lastWatchedId: String = "",
        // v1.0.43 P0-6：last_watched 只保留读取兼容（老备份照常解析，不因此
        // 判格式坏）；导入时忽略它，Repo.lastWatchedId 改为从还原后的
        // history 派生（watchedAtMs 最大者），不再单独持久化。
        // v1.0.29 P2：直播分组（liveGroupsToJson 的 {"lives": [...]} 串）。
        // 老备份没有这一项，还原时按空处理。
        val livesJson: String = "{\"lives\":[]}",
        // v1.0.47 P1-7：收藏快照（prefs 键 fav_meta 的 {id:{title,pic}} 串）。
        // 老备份没有这一项，还原时按空处理（不因此判格式坏）。
        val favMetaJson: String = "{}",
        // v1.0.86：配置顶层 flags（vipParseFlags）也进备份；老备份
        // 没有这一项，还原时按空处理。
        val vipFlags: List<String> = emptyList(),
        // v1.0.98：rules 嗅探规则 JSON 数组串；老备份没有按空。
        val sniffRulesJson: String = "[]",
        // v1.0.101：蜘蛛 jar 字段 + 配置基址 + AppSettings 全量设置。
        // null = 老备份没有这一项（还原时蜘蛛清空、设置保持现状，
        // 见 Store.importBackup）；本地脚本/本地包文件本体不在备份
        // 内（drpy/py/jar 文件），还原后需重新导入本地包，导出/
        // 还原报告里明说（Repo.backupLocalFileNote）。
        val spiderField: String? = null,
        val spiderBaseUrl: String? = null,
        val appSettingsJson: String? = null,
    )

    /** v1.0.101：还原前预览（先解析展示、用户确认后再覆盖）。 */
    data class BackupPreview(
        val sources: Int,
        val parses: Int,
        val favorites: Int,
        val history: Int,
        val liveGroups: Int,
        val hasSpider: Boolean,
        val hasAppSettings: Boolean,
        val localFileSources: Int,
    )

    fun preview(text: String): BackupPreview? {
        val data = parse(text) ?: return null
        val liveGroups = try {
            JSONObject(data.livesJson).optJSONArray("lives")?.length() ?: 0
        } catch (_: Exception) {
            0
        }
        var local = 0
        try {
            val arr = JSONArray(data.sourcesJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val api = o.optString("api")
                val jar = o.optString("jar")
                if (api.startsWith("drpy://") || api.startsWith("file://") ||
                    jar.startsWith("file://") || api.contains("local-packages")
                ) local++
            }
        } catch (_: Exception) {
        }
        return BackupPreview(
            sources = JSONArray(data.sourcesJson).length(),
            parses = JSONArray(data.parsesJson).length(),
            favorites = data.favorites.size,
            history = JSONObject(data.historyJson).length(),
            liveGroups = liveGroups,
            hasSpider = !data.spiderField.isNullOrEmpty(),
            hasAppSettings = data.appSettingsJson != null,
            localFileSources = local,
        )
    }

    /** v1052 part5 P2-08：备份格式版本号——parse 读 version：缺失按 1
     * 处理（老备份），> 1 直接拒绝（旧版不按 v1 静默解析丢数据）。 */
    const val CURRENT_VERSION = 1

    /** 读备份的 version 字段（-1 = 不是合法 JSON 对象；调用方用它在
     * parse 之前先报“备份版本太新，请升级 App 后再还原”）。 */
    fun versionOf(text: String): Int = try {
        JSONObject(text).optInt("version", 1)
    } catch (_: Exception) {
        -1
    }

    /** v1.0.43 P2-22：入参 JSON 非法时返回 null（调用方报“备份失败”），
     * 不再让 JSONArray/JSONObject 的原始异常直接抛出去。 */
    fun build(data: BackupData): String? {
        return try {
            val root = JSONObject()
            root.put("version", CURRENT_VERSION)
            root.put("app", "com.ayu.video")
            root.put("sources", JSONArray(data.sourcesJson))
            root.put("parses", JSONArray(data.parsesJson))
            root.put("favs", JSONArray(data.favorites))
            root.put("history", JSONObject(data.historyJson))
            root.put("display", data.displaySourceApi)
            root.put("last_watched", data.lastWatchedId)
            // v1.0.29 P2：直播分组也进备份（以前备份不含直播源，换机还原就丢了）。
            root.put("lives", JSONObject(data.livesJson))
            // v1.0.47 P1-7：收藏快照也进备份（以前只备收藏 id，跨设备还原
            // 后全部收藏丢标题/海报快照，查不到在线片的收藏静默消失）。
            root.put("fav_meta", JSONObject(data.favMetaJson))
            root.put("vip_flags", JSONArray(data.vipFlags))
            root.put("sniff_rules", JSONArray(data.sniffRulesJson))
            if (data.spiderField != null) root.put("spider_field", data.spiderField)
            if (data.spiderBaseUrl != null) root.put("spider_base_url", data.spiderBaseUrl)
            if (data.appSettingsJson != null) {
                root.put("app_settings", JSONObject(data.appSettingsJson))
            }
            root.toString()
        } catch (_: Exception) {
            null
        }
    }

    /** v1.0.116：任意层级出现 NaN/Infinity 数值即拒绝（纯函数）——
     * org.json 能解析 NaN 字面量，Number 检查会放行，落库后
     * history pos 等变成垃圾值。 */
    internal fun hasNonFiniteNumber(v: Any?): Boolean = when (v) {
        is Double -> !v.isFinite()
        is Float -> !v.isFinite()
        is JSONObject -> v.keys().asSequence().any { hasNonFiniteNumber(v.opt(it)) }
        is JSONArray -> (0 until v.length()).any { hasNonFiniteNumber(v.opt(it)) }
        else -> false
    }

    fun parse(text: String): BackupData? {
        return try {
            val root = JSONObject(text)
            if (hasNonFiniteNumber(root)) return null
            if (root.optString("app").isNotEmpty() && root.optString("app") != "com.ayu.video") {
                return null
            }
            // v1052 part5 P2-08：version 只写不读的门补上——v2+ 备份
            // 直接拒绝，不按 v1 静默解析（缺字段按空处理会丢数据）。
            // v1.0.101 严格校验：version 存在时须是整数。
            if (root.has("version") && root.opt("version") !is Number) return null
            if (root.optInt("version", 1) > CURRENT_VERSION) return null
            for (k in listOf("display", "last_watched", "spider_field", "spider_base_url")) {
                if (root.has(k) && root.opt(k) !is String) return null
            }
            if (root.has("app_settings") && root.optJSONObject("app_settings") == null) return null
            val sourcesArr = root.optJSONArray("sources") ?: return null
            // v1052 part5 P2-10：还原时按 api 去重（保留第一条）——重复
            // api 的源以前随备份写回，绕过 addSource 的唯一性守卫。
            val seenApis = HashSet<String>()
            val dedupedSources = JSONArray()
            for (i in 0 until sourcesArr.length()) {
                val o = sourcesArr.optJSONObject(i) ?: return null
                // v1.0.101：api 须是字符串（数字会被 optString 偷转）。
                if (o.opt("api") !is String) return null
                val api = o.optString("api")
                if (api.isBlank()) return null
                for (k in listOf("name", "type", "key", "ext", "jar", "playUrl")) {
                    if (o.has(k) && o.opt(k) !is String) return null
                }
                for (k in listOf("searchable", "quickSearch", "filterable", "timeout", "playerType")) {
                    if (o.has(k) && o.opt(k) !is Number) return null
                }
                if (o.has("enabled") && o.opt("enabled") !is Boolean) return null
                if (seenApis.add(api)) dedupedSources.put(o)
            }
            val parsesArr = root.optJSONArray("parses") ?: return null
            // v1052 part5 P2-10：解析接口按 url 去重（保留第一条），同上。
            val seenUrls = HashSet<String>()
            val dedupedParses = JSONArray()
            for (i in 0 until parsesArr.length()) {
                val o = parsesArr.optJSONObject(i) ?: return null
                if (o.opt("url") !is String) return null
                val url = o.optString("url")
                if (url.isBlank()) return null
                if (seenUrls.add(url)) dedupedParses.put(o)
            }
            val favsArr = root.optJSONArray("favs") ?: return null
            val favs = ArrayList<String>()
            for (i in 0 until favsArr.length()) {
                // 注意：optString 会把数字 1 偷偷转成 "1"，这里必须按类型验
                val v = favsArr.get(i)
                if (v !is String) return null
                favs.add(v)
            }
            val historyObj = root.optJSONObject("history") ?: return null
            historyObj.keys().forEach { k ->
                val e = historyObj.optJSONObject(k) ?: return null
                if (k.isBlank()) return null
                for (f in listOf("pos", "dur", "ep", "watchedAtMs")) {
                    if (e.has(f) && e.opt(f) !is Number) return null
                }
                for (f in listOf("title", "pic", "type", "genre")) {
                    if (e.has(f) && e.opt(f) !is String) return null
                }
            }
            val display = root.optString("display", "")
            // v1.0.29 P2：老备份没有 lives 项，还原时按空处理（不因此判格式坏）。
            // v1.0.43 P2-22：lives 项存在但不是对象时严格拒绝（其他数组同款）。
            if (root.has("lives") && root.optJSONObject("lives") == null) return null
            val livesObj = root.optJSONObject("lives")
            if (livesObj != null && livesObj.has("lives") &&
                livesObj.optJSONArray("lives") == null
            ) return null
            // v1.0.47 P1-7：fav_meta 项存在时须是对象，且每个值也须是对象
            //（{id:{title,pic}}）；老备份没有这一项，还原时按空处理。
            if (root.has("fav_meta")) {
                val fm = root.optJSONObject("fav_meta") ?: return null
                fm.keys().forEach { k ->
                    if (fm.optJSONObject(k) == null) return null
                }
            }
            val favMetaObj = root.optJSONObject("fav_meta")
            // v1.0.86：vip_flags 存在时须是字符串数组；老备份没有按空。
            val vipFlags = ArrayList<String>()
            if (root.has("vip_flags")) {
                val arr = root.optJSONArray("vip_flags") ?: return null
                for (i in 0 until arr.length()) {
                    val v = arr.get(i)
                    if (v !is String) return null
                    v.trim().takeIf { it.isNotEmpty() }?.let { vipFlags.add(it) }
                }
            }
            // v1.0.98：sniff_rules 存在时须是数组；老备份没有按空。
            if (root.has("sniff_rules") && root.optJSONArray("sniff_rules") == null) return null
            root.optJSONArray("sniff_rules")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: return null
                    if (o.has("host") && o.opt("host") !is String) return null
                    for (k in listOf("rule", "filter")) {
                        val v = o.opt(k)
                        if (v != null && v !is JSONArray) return null
                    }
                }
            }
            BackupData(
                sourcesJson = dedupedSources.toString(),
                parsesJson = dedupedParses.toString(),
                favorites = favs.distinct(),
                historyJson = historyObj.toString(),
                displaySourceApi = display,
                lastWatchedId = root.optString("last_watched", ""),
                livesJson = livesObj?.toString() ?: "{\"lives\":[]}",
                favMetaJson = favMetaObj?.toString() ?: "{}",
                vipFlags = vipFlags.distinct(),
                sniffRulesJson = root.optJSONArray("sniff_rules")?.toString() ?: "[]",
                spiderField = if (root.has("spider_field")) root.optString("spider_field") else null,
                spiderBaseUrl = if (root.has("spider_base_url")) root.optString("spider_base_url") else null,
                appSettingsJson = root.optJSONObject("app_settings")?.toString(),
            )
        } catch (_: Exception) {
            null
        }
    }
}
