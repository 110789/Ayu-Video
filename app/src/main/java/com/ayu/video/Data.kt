package com.ayu.video

import org.json.JSONObject

/** 一部影片（v1.0.0 全部为演示数据，不接真实抓取） */
data class Video(
    val id: String,
    val title: String,
    /** 推荐 / 电影 / 剧集 / 综艺 / 动漫 / 短剧 */
    val category: String,
    val type: String,
    val year: Int,
    val region: String,
    val genre: String,
    val rating: Float,
    /** 更新至20集 / 已完结 / 全集 等 */
    val status: String,
    val badge: String,
    val episodes: Int,
    val desc: String,
    val hot: Int,
    val c1: Long,
    val c2: Long,
    /** 需要万能解析才能播的详情页地址（MacCMS 直链、自定义网站为空） */
    val playPage: String = "",
    /** 海报图地址（MacCMS 的 vod_pic；演示片为空，用渐变占位） */
    val pic: String = "",
    /** 海报请求的 Referer（源站 api 的 origin，见 toVideo；防盗链的图床
     * 无 Referer 会 403，见 Screens.kt 的 posterReferer） */
    val picReferer: String = "",
)

/** 海报地址归一化：MacCMS 的 vod_pic 常有 // 开头、相对路径、含空格的情况 */
fun normalizePicUrl(pic: String, base: String = ""): String {
    val p = pic.trim()
    if (p.isEmpty() || p.startsWith("data:")) return ""
    if (p.startsWith("//")) return "https:" + p.replace(" ", "%20")
    if (p.startsWith("http://") || p.startsWith("https://")) return p.replace(" ", "%20")
    if (p.startsWith("/")) {
        // v1.0.89：相对海报按 base 补全时保留 userinfo 与端口——以前
        // protocol://host 重组把账密（和端口）丢了，带账密图床 401。
        val origin = originWithUserInfo(base)
        return if (origin.isEmpty()) "" else origin + p.replace(" ", "%20")
    }
    // v1.0.43 P2-6：无前导斜杠的相对路径（如 images/x.jpg）以前直接丢弃
    // 返回 ""，海报永久不显示；现在按 base 的目录拼接，拼不出才返回 ""。
    if (base.isNotEmpty()) {
        try {
            val u = java.net.URL(base)
            val dir = u.path.substringBeforeLast('/', "")
            // v1.0.89：同上，保留 userinfo。
            val joined = originWithUserInfo(base) +
                (if (dir.isEmpty()) "" else dir) + "/" + p
            return joined.replace(" ", "%20")
        } catch (_: Exception) {
            return ""
        }
    }
    return ""
}

/** v1.0.43 P0-5：稳定短哈希（供全项目用）——SHA-256 hex 取前 16 字符。
 * 影片/直播 id 与缓存文件名一律用它做键，不再用 32 位 hashCode()
 *（碰撞即串片/串缓存）或源名/列表下标（改名/重排即断链）。 */
internal fun stableHash16(input: String): String {
    val bytes = java.security.MessageDigest.getInstance("SHA-256")
        .digest(input.toByteArray(Charsets.UTF_8))
    val sb = StringBuilder(16)
    for (b in bytes) {
        sb.append("%02x".format(b.toInt() and 0xFF))
        if (sb.length >= 16) break
    }
    return sb.toString()
}

/** v1.0.101：请求头摘要（纯函数）——键大小写不敏感排序后哈希，
 * 同内容不同顺序/大小写算同一摘要；缓存键/去重键/验活键共用。 */
internal fun headersDigest(headers: Map<String, String>): String {
    if (headers.isEmpty()) return stableHash16("")
    val joined = headers.entries
        .map { it.key.trim().lowercase() to it.value.trim() }
        .sortedWith(compareBy({ it.first }, { it.second }))
        .joinToString("&") { "${it.first}=${it.second}" }
    return stableHash16(joined)
}

/** v1.0.101：UI 显示用地址脱敏（纯函数）——剥 userinfo 与敏感查询
 * 参数；非 URL 原样返回（drpy://名字、csp key 没有账密可剥）。 */
fun maskUrlForDisplay(url: String): String {
    val t = url.trim()
    if (!t.startsWith("http://", ignoreCase = true) &&
        !t.startsWith("https://", ignoreCase = true)
    ) return t
    return CrashLog.sanitizeUrlForLog(t)
}

/** 地址的 origin（scheme://host[:port]，纯函数，可单测）——海报 Referer
 * 与列表拉取 Referer 用；解析失败返回 ""。 */
/**
 * v1.0.89：带 userinfo 的 origin（scheme://[账号:密码@]host[:port]，
 * 纯函数）——相对地址补全（海报/播放/采集候选）用，账密随补全保留；
 * Referer 等对外头仍用 originOf（不带账密）。解析失败返回 ""。
 */
fun originWithUserInfo(urlStr: String): String {
    return try {
        val u = java.net.URL(urlStr)
        val port = if (u.port != -1) ":${u.port}" else ""
        val host = if (u.host.contains(':') && !u.host.startsWith("[")) "[${u.host}]" else u.host
        val auth = u.userInfo?.takeIf { it.isNotEmpty() }?.let { "$it@" } ?: ""
        "${u.protocol}://$auth$host$port"
    } catch (_: Exception) {
        ""
    }
}

fun originOf(urlStr: String): String {
    return try {
        val u = java.net.URL(urlStr)
        val port = if (u.port != -1) ":${u.port}" else ""
        // v1.0.47 P2-14：IPv6 host 不加方括号拼出的 origin 非法
        //（https://::1:8080 再解析会失败）——含 : 的 host 包一层 []。
        // 注意 java.net.URL.getHost() 对 IPv6 字面量本来就带方括号
        //（返回 "[::1]"），已带括号的不再重复包，否则成 [[::1]]。
        val host = if (u.host.contains(':') && !u.host.startsWith("[")) "[${u.host}]" else u.host
        "${u.protocol}://$host$port"
    } catch (_: Exception) {
        ""
    }
}

/** 海报请求的 Referer（纯函数，可单测）：源站域名优先（Video.picReferer，
 * 即源站 api 的 origin）；没有源站信息时用图自己的 origin；都没有就不带。
 * v1.0.31：picmeta2025.sbs / avre06.com 的海报 403 就是无 Referer 被
 * 防盗链拦了（见用户 2026-12-08 10:51 的导出记录 poster_errors.txt）。 */
fun posterReferer(picUrl: String, siteReferer: String): String =
    siteReferer.ifEmpty { originOf(picUrl) }

/**
 * v1.0.69：海报 Referer 降级策略（纯函数，可单测）——同一张图加载失败时
 * 自动换 Referer 再试，不针对站：候选档按顺序去重——①源站 origin（现状，
 * 即 posterReferer），②图自身 origin，③不带 Referer；attempt 超出档数
 * 返回 null（没有新策略可试，调用方停止重试）。图床认的 Referer 各不
 * 相同（有的认 API origin、有的只认图自身 origin、有的要求无 Referer），
 * 三档都试过仍失败才是真失败。
 */
fun posterRefererAttempt(picUrl: String, siteReferer: String, attempt: Int): String? {
    if (attempt < 0) return null
    val ordered = linkedSetOf<String>()
    // v1.0.69 审计：第 0 档即 posterReferer（源站 origin，现状口径），
    // 直接复用、不再各写一份 ifEmpty 逻辑，免得两处口径漂移。
    val first = posterReferer(picUrl, siteReferer)
    if (first.isNotEmpty()) ordered += first
    val picOrigin = originOf(picUrl)
    if (picOrigin.isNotEmpty()) ordered += picOrigin
    ordered += ""
    val list = ordered.toList()
    return if (attempt < list.size) list[attempt] else null
}

/**
 * v1.0.77：TVBox 风格的图片地址后缀（纯函数，可单测）——FongMi ImgUtil /
 * TVBoxOS ImgUtil 与 MyOkhttpDownLoader 同款约定：图地址尾部可带
 * `@Headers=<urlencoded JSON>@` / `@Cookie=…@` / `@User-Agent=…@` /
 * `@Referer=…@`，表示这张图要带的请求头（有的图床无 Referer/UA 就 403）。
 * 返回（干净地址，提取出的请求头）；没有已知后缀时原样返回、头为空。
 * 只从第一个“已知键 @”处截断，路径里其它合法 @（如 a@b.jpg、userinfo）
 * 不动；@Headers= 的值是 URL 编码的 JSON 对象；同名头后出现的覆盖先
 * 出现的；未知键忽略（与两家参考同款口径）。
 * 注意：normalizePicUrl 不在这里剥（它只做地址形态归一化）；剥后缀是
 * 请求层的事，调用方（海报卡/头图/历史缩略图/预取）用这里的干净地址
 * 当 .data()、用头当请求头——以前整串含后缀的地址被当成路径原样请求，
 * 图床回 404，三档 Referer 重试也救不了（错的是地址本身，不是 Referer）。
 */
fun stripPicUrlSuffixes(raw: String): Pair<String, Map<String, String>> {
    val keys = listOf("@Headers=", "@Cookie=", "@User-Agent=", "@Referer=")
    val cut = keys.mapNotNull { k -> raw.indexOf(k).takeIf { it >= 0 } }.minOrNull()
        ?: return raw to emptyMap()
    val clean = raw.substring(0, cut)
    val suffix = raw.substring(cut + 1) // 跳过截断处的 '@'
    val headers = LinkedHashMap<String, String>()
    fun put(name: String, value: String) {
        if (value.isEmpty()) return
        val canonical = when (name.lowercase()) {
            "ua", "user-agent" -> "User-Agent"
            "referer" -> "Referer"
            "cookie" -> "Cookie"
            "origin" -> "Origin"
            else -> name
        }
        headers[canonical] = value
    }
    for (seg in suffix.split("@")) {
        if (seg.isEmpty()) continue
        val eq = seg.indexOf('=')
        if (eq <= 0) continue
        val k = seg.substring(0, eq)
        val v = seg.substring(eq + 1)
        when (k) {
            "Headers" -> {
                val json = try {
                    java.net.URLDecoder.decode(v, "UTF-8")
                } catch (_: Exception) {
                    continue
                }
                try {
                    val obj = JSONObject(json)
                    val it = obj.keys()
                    while (it.hasNext()) {
                        val hk = it.next()
                        put(hk, obj.optString(hk))
                    }
                } catch (_: Exception) {
                    // JSON 解析失败就丢掉这段，不影响其它段。
                }
            }
            "Cookie", "User-Agent", "Referer" -> put(k, v)
            else -> { /* 未知键忽略 */ }
        }
    }
    return clean to headers
}

/** 一个视频源（MacCMS 接口 / 网站 / TVBox 导入） */
data class VideoSource(
    val name: String,
    val api: String,
    /** maccms / json / xml / 爬虫 / 网站 / 远程 */
    val type: String,
    val cats: List<String>,
    /** 自定义网站的搜索地址模板，含 {kw}（自动识别得到） */
    val searchTpl: String = "",
    // v1.0.11 TVBox 字段（ApiConfig.parseJson）：searchable/quickSearch
    // 决定全站搜索搜不搜它（TVboxOSC 口径），key 是配置里的唯一标识，
    // playUrl 是站级播放地址模板，ext 是蜘蛛扩展配置（本 App 不执行蜘蛛，
    // 只保存、不谎称能用）。老记录没有这些字段时全走缺省值。
    val key: String = "",
    val searchable: Int = 1,
    val quickSearch: Int = 1,
    val playUrl: String = "",
    val ext: String = "",
    // v1.0.15 阶段 1：完整读取并持久化 TVBox 站点字段（见 BoxConfig.BoxSite）。
    // jar：蜘蛛 jar 地址；filterable：是否支持按分类筛选；
    // header：站级请求头（User-Agent / Referer 等，播放解析时带上）；
    // playerType：播放器类型（-1 未指定）；click：点击事件 JS；
    // classJson：配置里 class 数组的原始 JSON（[{type_id,type_name}]），
    //   分类兜底时用；filtersJson：配置里 filters 对象的原始 JSON；
    // enabled：导入结果页 / 源列表里的启用开关，停用后不参与浏览与搜索。
    val jar: String = "",
    val filterable: Int = 1,
    val header: Map<String, String> = emptyMap(),
    val playerType: Int = -1,
    val click: String = "",
    val classJson: String = "",
    val filtersJson: String = "",
    val enabled: Boolean = true,
    // v1.0.77：源配置的取播放地址超时（秒，TVBoxOS SourceBean.timeout
    // 同款字段；<=0 或缺失表示未配置，按 playTimeoutSeconds 默认 15 秒；
    // 配置值夹 5–60 秒，见 MacCms.playTimeoutSeconds）。
    val timeout: Int = 0,
)

/** v1.0.9：观看历史带集数（断点续播要知道上次看到第几集的哪个位置，只存位置会串集） */
/** 一条观看历史。v1.0.22：存标题与海报——以前只存 id/位置/集数，继续观看卡靠 videoById() 现查，App 重启后在线列表是空的就查不到、回退到演示片星河长明；现在播放时就把标题/海报一起存下来，卡片优先用存档，老记录缺字段默认空（由详情回填补）。
 * v1.0.43 P0-4：加 watchedAtMs（本次观看时间戳，saveHistory 每次写当前
 * 时间）——历史列表按它倒序排，老记录缺字段默认 0、排最后；lastWatchedId
 * 改为从 history 派生（取 watchedAtMs 最大者，见 Repo.deriveLastWatchedId）。
 * v1.0.70：加 type/genre（影片类型/题材）——“猜你喜欢”要按用户习惯筛，
 * 只靠标题算不出用户常看什么类型；saveHistory 看片时一并记，老记录缺字段
 * 默认空（按未知处理，不参与打分）。 */
data class HistoryEntry(
    val videoId: String,
    val posMs: Long,
    val durMs: Long,
    val ep: Int = 1,
    val title: String = "",
    val pic: String = "",
    val watchedAtMs: Long = 0,
    val type: String = "",
    val genre: String = "",
    /** v1.0.118：断点来源是否经影片+集身份核验。旧版记录无此字段，
     * 读盘为 false——旧版串位可能把上一部的位置写进这一部，旧断点
     * 不直接续播，须等真实时长核对通过才用（见 legacyResumeSeekMs）。 */
    val identityVerified: Boolean = false,
)

/** v1.0.43 P1-5：收藏的标题/海报快照——收藏只存 id 时，重启后在线片查不到
 * 的收藏整行消失、但顶部计数照算；现在收藏时把标题/海报一起存下来
 *（Repo.favMeta，prefs 键 fav_meta），查不到时按存档显示。 */
data class FavMeta(val title: String, val pic: String)

val LIB_CATS = listOf("电影", "剧集", "综艺", "动漫", "短剧")

/** 演示播放地址：公开测试流（Google 官方示例 mp4 与 Mux 公开 HLS 测试流） */
object DemoStreams {
    // 注意：Google 示例桶 gtv-videos-bucket 已收回匿名访问（2026-12-05 实测 403
    // AccessDenied），旧的 BigBuckBunny/Sintel/TearsOfSteel 直链播不了，改用以下仍公开的源
    const val BUNNY = "https://media.w3.org/2010/05/bunny/movie.mp4"
    const val SINTEL = "https://media.w3.org/2010/05/sintel/trailer.mp4"
    const val TEARS = "https://demo.unified-streaming.com/k8s/features/stable/video/tears-of-steel/tears-of-steel.ism/.m3u8"
    const val ELEPHANTS = "https://devstreaming-cdn.apple.com/videos/streaming/examples/bipbop_4x3/bipbop_4x3_variant.m3u8"
    const val HLS = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"

    fun urlFor(quality: String, ep: Int): String = when (quality) {
        "原画·HLS" -> HLS
        "超清" -> TEARS
        "高清" -> SINTEL
        else -> when (ep % 2) {
            0 -> BUNNY
            else -> ELEPHANTS
        }
    }
}

val DEMO_VIDEOS = listOf(
    Video("v01", "星河长明", "剧集", "剧集", 2026, "大陆", "古装", 8.6f, "更新至20集", "推荐", 24, "星河坠落之夜，少年将军与天文少女携手改写天命。", 9821, 0xFF2B4C7E, 0xFF6A8FC2),
    Video("v02", "山海谣", "电影", "电影", 2026, "大陆", "剧情", 8.2f, "全集", "多人收藏", 1, "一封旧信引出横跨山海的寻亲之旅。", 8740, 0xFF7E2B2B, 0xFFC26A6A),
    Video("v03", "大祭司", "短剧", "短剧", 2025, "大陆", "悬疑", 7.9f, "全集", "推荐", 30, "古镇祭典背后，藏着三十年前的真相。", 12045, 0xFF1F1F2E, 0xFF8E2B2B),
    Video("v04", "至爱的亲爱的", "综艺", "综艺", 2026, "大陆", "爱情", 7.5f, "更新至12期", "多人收藏", 12, "六对素人嘉宾的慢节奏恋爱观察。", 6530, 0xFF4C7E5A, 0xFF9AC2A4),
    Video("v05", "恶缘", "剧集", "剧集", 2025, "韩国", "悬疑", 8.8f, "已完结", "多人收藏", 16, "六个陌生人的命运在一场意外中绞在一起。", 15320, 0xFF222222, 0xFF5A5A6E),
    Video("v06", "朋友请吃饭", "综艺", "综艺", 2026, "大陆", "喜剧", 8.0f, "更新至20期", "推荐", 20, "两位好友走街串巷，吃遍市井烟火。", 7210, 0xFFB07E2B, 0xFFE8B04C),
    Video("v07", "听谁在唱歌", "综艺", "综艺", 2025, "大陆", "剧情", 7.8f, "更新至20期", "多人收藏", 20, "蒙面歌手的身份竞猜音乐秀。", 5940, 0xFF2B6A7E, 0xFF7EC2D4),
    Video("v08", "天青一好", "综艺", "综艺", 2026, "台湾", "爱情", 7.0f, "更新至20期", "7.0", 20, "雨天小店里的心动故事。", 3210, 0xFFE8A0B8, 0xFFB04C6A),
    Video("v09", "沧海云帆", "电影", "电影", 2025, "大陆", "动作", 8.4f, "共1集", "", 1, "退役船长最后一次出海，追回失落的宝藏图。", 9100, 0xFF1E3A5F, 0xFF4C8EC2),
    Video("v10", "逆天丹神", "动漫", "动漫", 2026, "大陆", "科幻", 8.9f, "更新至66集", "多人收藏", 66, "少年炼丹师逆天改命，登顶丹道巅峰。", 18230, 0xFF7E4C2B, 0xFFD4883A),
    Video("v11", "小黄人大眼萌", "电影", "电影", 2026, "美国", "喜剧", 7.3f, "共1集全", "推荐", 1, "小黄人们的爆笑大冒险。", 11200, 0xFFE8C832, 0xFF2B2B2B),
    Video("v12", "蜘蛛侠：新纪元", "电影", "电影", 2026, "美国", "科幻", 8.5f, "2026年07月", "多人收藏", 1, "新一代蜘蛛侠面对多重宇宙的危机。", 16400, 0xFF8E1F2B, 0xFF2B4C8E),
    Video("v13", "从邪恶中拯救", "电影", "电影", 2025, "韩国", "动作", 7.3f, "第16集", "7.3", 1, "杀手金盆洗手前最后一单，却救下了一个孩子。", 9800, 0xFF3A3A3A, 0xFF8E8E8E),
    Video("v14", "性爱之旅", "电影", "电影", 2024, "美国", "喜剧", 6.8f, "超清", "推荐", 1, "一辆旧车，一场说走就走的公路旅行。", 5400, 0xFF6A4C2B, 0xFFC29A6A),
    Video("v15", "欢迎来龙餐馆", "电影", "电影", 2025, "大陆", "剧情", 8.1f, "共1集", "多人收藏", 1, "一家老餐馆里的人间烟火与亲情。", 7600, 0xFF8E2B1F, 0xFFE8A04C),
    Video("v16", "泥面人", "电影", "电影", 2026, "美国", "悬疑", 7.6f, "正片", "多人收藏", 1, "泥塑面具之下，藏着小镇连环案的真相。", 8900, 0xFF7E1F1F, 0xFFD4A0A0),
    Video("v17", "蚊子碗", "电影", "电影", 2024, "美国", "剧情", 7.1f, "共1集", "多人收藏", 1, "战火年代里两个少年的生存故事。", 4100, 0xFF4C5A6A, 0xFF9AA8B8),
    Video("v18", "星空下的约定", "动漫", "动漫", 2025, "日本", "爱情", 8.3f, "更新至12集", "", 12, "天文社的少女与转学生许下流星之约。", 6900, 0xFF2B2B5E, 0xFF7E7EC2),
    Video("v19", "荒野求生记", "纪录片", "纪录片", 2026, "美国", "剧情", 8.7f, "更新至8集", "推荐", 8, "跟随探险家深入无人之境。", 5800, 0xFF2B5E3A, 0xFF6AC28E),
    Video("v20", "电竞少年", "短剧", "短剧", 2026, "大陆", "动作", 7.7f, "更新至40集", "", 40, "网吧少年一路打进职业联赛。", 8300, 0xFF1F2B3A, 0xFF4C7EC2),
)

/**
 * v1.0.15 阶段 1：内置源已全部去掉（任务总约束：不得内置任何影视资源、
 * 站点地址、订阅地址或账号）。App 出厂是空壳，用户自己导入站点；
 * 已导入到用户手机里的旧源是用户自己的数据，不动（仍存在 SharedPreferences 里）。
 * 旧的 11 个内置 MacCMS 源与 SAMPLE_BOX_JSON 模板已删除，不再提供“恢复内置源”。
 */
