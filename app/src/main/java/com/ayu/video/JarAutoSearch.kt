package com.ayu.video

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * v1.0.68 (1)：自动找 jar（通用机制，不针对任何单个站）。
 *
 * 背景：TVBox 配置只有一个 spider 字段、一次只能挂一个 jar；换 jar 是拆东墙
 * 补西墙（新 jar 有的站能用、旧 jar 才有的站全挂）。用户要的是全能：加载一个
 * 蜘蛛类时当前 jar 没有，就自动去别的 jar 里找，找到就用并记住，哪个站都
 * 不用手动指 jar。
 *
 * 候选顺序（纯函数 candidateFields，可单测）：
 *   本站 jar 字段 → 配置级 spider jar → 内置常用公开 jar 清单（BUILTIN_JARS，
 *   13 个）→ 配置里出现过的所有其他 jar 地址。
 * 前两项与 v1.0.66 的顺序完全一致，原来能用的站不受影响（先试本站与配置级，
 * 命中即停，根本碰不到后面的候选）。
 *
 * 适用范围：所有 jar 蜘蛛站（csp_Xxx）；JS / Python 蜘蛛不走这里。
 * 只有“类在 jar 里不存在”（ClassNotFound）或 jar 下载失败才继续往下找；
 * 类加载成功但初始化失败（InitFailed / MissingDependency 等）是另一个问题，
 * 停下来原样报，不继续找（换 jar 掩盖不了初始化失败）。
 *
 * 缓存（filesDir/spider/jar-class-cache.json，小 JSON 文件）：
 * - 正缓存“类→jar”：命中后把该 jar 排到最前面，仍走同一套 prepareJar
 *   （下载/缓存/32MB 上限/只读/校验）+ loadSpider，不跳过任何校验；
 *   若该 jar 里实际没有这个类（jar 内容变了），清掉缓存继续往下找。
 * - 负缓存“类→未找到”：只记 24 小时（NEGATIVE_TTL_MS），且只在候选
 *   列表与记录时完全一致时生效（用户改了配置、加了新 jar 就重查，不把
 *   新 jar 挡在门外）；过期或候选变了就重查。
 *
 * 内置清单（jar 是代码库地址，不是内容地址；每个都写清来源与验证日期，
 * 构建机已实际下载解 dex 核对存在）。v1.0.112 扩池：cluntop xc/xb/qf/
 * zc0202/xc0126 与 clun.top pg.jar（2026-12-13 下载验存在；yt.jar 9MB
 * 过大不进池）。通配机制：任意 csp_ 类在候选池逐个 jar 查找，类名
 * 大小写/分隔符别名归一匹配（见 matchClassNames），不写单站分支。
 */
object JarAutoSearch {

    /** 内置常用公开 jar 清单里的一条（url + 来源/内容说明）。 */
    data class BuiltinJar(val url: String, val note: String)

    /**
     * 内置常用公开 jar 清单（2026-12-10 构建机解 dex 核对过类名）：
     * - bizhangjie custom_spider.jar：461,714 B；已验含 XMVideo、Doll、
     *   Jable、JavDb、XVideos、Hanime、CaoLiu、RouVideo、Eighteen；
     *   无 GM / XBPQ / XYQHiker / Sukebei。
     * - cluntop gm.jar：1,148,485 B；已验含 GM、Jable、AList。
     * - cluntop xs.jar：2,019,727 B；已验含 XBPQ、XYQHiker、AList。
     * - cluntop xyqxbpq.jar：1,896,724 B；已验含 XBPQ、XYQHiker。
     * - cluntop xbpq.jar：671,316 B；已验含 XBPQ、XYQHiker。
     * - FongMi custom_spider.jar：167,813 B；FongMi 官方，含 Demo、AList；
     *   XMVideo、Doll、GM、Sukebei 四个成人站类都没有。
     * - fty.jar（xxNull-lsk/TVBoxRes，liucn）：661,089 B；含标准 csp 类，
     *   已验含 XBPQ、AList。
     */
    val BUILTIN_JARS: List<BuiltinJar> = listOf(
        BuiltinJar(
            "https://raw.githubusercontent.com/bizhangjie/CatVodSpider/main/jar/custom_spider.jar",
            "bizhangjie/CatVodSpider，461,714 B；2026-12-10 已验含 XMVideo、Doll、Jable、JavDb、XVideos、Hanime、CaoLiu、RouVideo、Eighteen；无 GM/XBPQ/XYQHiker/Sukebei",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/gm.jar",
            "cluntop/tvbox，1,148,485 B；2026-12-10 已验含 GM、Jable、AList",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/xs.jar",
            "cluntop/tvbox，2,019,727 B；2026-12-10 已验含 XBPQ、XYQHiker、AList",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/xyqxbpq.jar",
            "cluntop/tvbox，1,896,724 B；2026-12-10 已验含 XBPQ、XYQHiker",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/xbpq.jar",
            "cluntop/tvbox，671,316 B；2026-12-10 已验含 XBPQ、XYQHiker",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/FongMi/CatVodSpider/main/jar/custom_spider.jar",
            "FongMi/CatVodSpider 官方，167,813 B；2026-12-10 已验含 Demo、AList；XMVideo、Doll、GM、Sukebei 四个成人站类都没有",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/xc.jar",
            "cluntop/tvbox，782,449 B；2026-12-13 下载验存在",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/xb.jar",
            "cluntop/tvbox，397,355 B；2026-12-13 下载验存在",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/qf.jar",
            "cluntop/tvbox，2,507,151 B；2026-12-13 下载验存在",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/zc0202.jar",
            "cluntop/tvbox，1,917,204 B；2026-12-13 下载验存在",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/cluntop/tvbox/main/jar/xc0126.jar",
            "cluntop/tvbox，798,177 B；2026-12-13 下载验存在",
        ),
        BuiltinJar(
            "https://clun.top/pg.jar",
            "clun.top PG jar，4,729,862 B；2026-12-13 下载验存在",
        ),
        BuiltinJar(
            "https://raw.githubusercontent.com/xxNull-lsk/TVBoxRes/master/fty.jar",
            "xxNull-lsk/TVBoxRes（liucn），661,089 B；含标准 csp 类，2026-12-10 已验含 XBPQ、AList",
        ),
    )

    /** 负缓存有效期：24 小时（过期即重查，不永久记死）。 */
    const val NEGATIVE_TTL_MS = 24 * 60 * 60 * 1000L

    /**
     * 候选顺序（纯函数，可单测）：head（本站 → 配置级，调用方用
     * Repo.jarAttemptFields 算好传进来）→ 内置清单 → 配置里出现过的
     * 其他 jar 地址；去空、去重（先出现的位置为准）。
     */
    fun candidateFields(head: List<String>, otherConfigJars: List<String>): List<String> {
        val cleanedHead = head.map { it.trim() }.filter { it.isNotEmpty() }
        val others = otherConfigJars.map { it.trim() }.filter { it.isNotEmpty() }
        return (cleanedHead + BUILTIN_JARS.map { it.url } + others).distinct()
    }

    /**
     * 把 jar 字段解析成绝对地址（相对地址按配置 baseUrl 补全，与
     * prepareJar 内部同款规则；";md5;..." 后缀原样保留，校验还用它）。
     * 字段本身非法返回 null（调用方跳过该候选）。
     */
    fun resolveFieldUrl(field: String, baseUrl: String?): String? {
        val spec = SpiderJarSpec.split(field) ?: return null
        val url = SpiderJarSpec.resolveUrl(spec.url, baseUrl)
        return if (spec.md5 != null) "$url;md5;${spec.md5}" else url
    }

    /** 类名归一（通配匹配）：小写 + 去分隔符 _-.，大小写/别名写法都命中。 */
    fun normalizeClassSimple(simple: String): String =
        simple.lowercase().filter { it.isLetterOrDigit() }

    /**
     * 通配匹配（纯函数）：在 jar 的 dex 类描述符里找与 csp_ 类归一相等的
     * 类，spider 包优先、其他包其次，返回全限定类名列表。任意 csp_ 类
     * 通用，不针对单站。
     */
    fun matchClassNames(descriptors: Collection<String>, api: String): List<String> {
        val want = normalizeClassSimple(api.removePrefix("csp_"))
        if (want.isEmpty()) return emptyList()
        val hits = descriptors.mapNotNull { d ->
            val name = d.removePrefix("L").removeSuffix(";").replace('/', '.')
            val simple = name.substringAfterLast('.')
            if (normalizeClassSimple(simple) == want) name else null
        }.distinct()
        return hits.sortedBy { if (it.startsWith("com.github.catvod.spider.")) 0 else 1 }
    }

    /** 扫 jar 内 dex 的类描述符（字符串表里 ascii 描述符直接可寻）。 */
    fun scanJarDescriptors(jarFile: File): List<String> {
        val out = mutableSetOf<String>()
        try {
            java.util.zip.ZipFile(jarFile).use { zip ->
                for (entry in zip.entries()) {
                    if (!entry.name.endsWith(".dex")) continue
                    val bytes = zip.getInputStream(entry).readBytes()
                    val text = String(bytes, Charsets.ISO_8859_1)
                    var i = text.indexOf("Lcom/")
                    while (i >= 0) {
                        val end = text.indexOf(';', i)
                        if (end > i && end - i < 200) out += text.substring(i, end + 1)
                        i = text.indexOf("Lcom/", i + 1)
                    }
                }
            }
        } catch (_: Exception) {
            // 扫不到当无匹配，走原 ClassNotFound 链。
        }
        return out.toList()
    }

    /** 一句真因文案（不贴长 URL 列表）。 */
    fun notFoundMessage(candidateCount: Int): String =
        "试过 $candidateCount 个 jar 都没有这个类，可点测试重查"

    /**
     * “类→jar”缓存（filesDir/spider/jar-class-cache.json，小 JSON 文件）。
     * file 以参数传进来，以便 JVM 测试用临时目录；nowMs 以参数传进来，
     * 以便测试控制过期。文件损坏（读不出/JSON 不合法）时当空缓存，
     * 不抛错（下次查找重建）。
     */
    class ClassJarCache(
        private val file: File,
        private val nowMs: () -> Long = { System.currentTimeMillis() },
    ) {
        private data class Entry(
            val found: Boolean,
            val jarUrl: String?,
            val tried: List<String>,
            val expiresAtMs: Long,
        )

        private var entries: MutableMap<String, Entry>? = null

        /** 正缓存命中时返回该 jar 的字段（已解析过的绝对地址形态）；没有返回 null。 */
        @Synchronized
        fun lookupPositive(className: String): String? {
            val e = load()[className] ?: return null
            return if (e.found) e.jarUrl else null
        }

        /**
         * 负缓存命中时返回记录时试过的候选列表（调用方直接报，不再重查）；
         * 未记、已过期、或当前候选与记录时不一致时返回 null（重查）。
         */
        @Synchronized
        fun lookupNegative(className: String, currentCandidates: List<String>): List<String>? {
            val e = load()[className] ?: return null
            if (e.found) return null
            if (nowMs() >= e.expiresAtMs) return null
            if (e.tried != currentCandidates) return null
            return e.tried
        }

        /** 记正缓存（类→jar，无过期时间；jar 内容变了导致类找不到时由调用方 invalidate）。 */
        @Synchronized
        fun putFound(className: String, jarField: String) {
            val map = load()
            map[className] = Entry(found = true, jarUrl = jarField, tried = emptyList(), expiresAtMs = Long.MAX_VALUE)
            save(map)
        }

        /** 记负缓存（类→未找到，24 小时过期；tried 是本次实际试过的候选列表）。 */
        @Synchronized
        fun putNotFound(className: String, tried: List<String>) {
            val map = load()
            map[className] = Entry(found = false, jarUrl = null, tried = tried, expiresAtMs = nowMs() + NEGATIVE_TTL_MS)
            save(map)
        }

        /** 清掉某类的缓存条目（正缓存指向的 jar 已证实没有这个类时调）。 */
        @Synchronized
        fun invalidate(className: String) {
            val map = load()
            if (map.remove(className) != null) save(map)
        }

        private fun load(): MutableMap<String, Entry> {
            entries?.let { return it }
            val map = mutableMapOf<String, Entry>()
            try {
                if (file.exists()) {
                    val root = JSONObject(file.readText())
                    for (key in root.keys()) {
                        val o = root.optJSONObject(key) ?: continue
                        val found = o.optBoolean("found", false)
                        val jar = o.optString("jar", "").takeIf { it.isNotEmpty() }
                        val tried = mutableListOf<String>()
                        val arr: JSONArray? = o.optJSONArray("tried")
                        if (arr != null) {
                            for (i in 0 until arr.length()) {
                                tried += arr.optString(i, "")
                            }
                        }
                        val expires = o.optLong("expiresAt", 0L)
                        map[key] = Entry(found, jar, tried.filter { it.isNotEmpty() }, expires)
                    }
                }
            } catch (_: Exception) {
                // 文件损坏当空缓存，不抛错。
                map.clear()
            }
            entries = map
            return map
        }

        private fun save(map: Map<String, Entry>) {
            try {
                val root = JSONObject()
                for ((key, e) in map) {
                    val o = JSONObject()
                    o.put("found", e.found)
                    if (e.jarUrl != null) o.put("jar", e.jarUrl)
                    val arr = JSONArray()
                    for (t in e.tried) arr.put(t)
                    o.put("tried", arr)
                    o.put("expiresAt", e.expiresAtMs)
                    root.put(key, o)
                }
                file.parentFile?.mkdirs()
                file.writeText(root.toString())
            } catch (_: Exception) {
                // 缓存写不进去不影响主流程（下次查找重建），静默。
            }
        }
    }
}
