package com.ayu.video

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

/**
 * v1.0.15 阶段 1：导入格式按内容识别，不看后缀。纯 JVM（不引 Android），可单测。
 *
 * 识别顺序（任务 §3.1）：
 * - ZIP：PK 头（03 04 / 05 06 空包 / 07 08）
 * - M3U：去 BOM 后以 #EXTM3U 开头
 * - drpy 脚本：含 `var rule =`
 * - Python：含 `from base.spider` / `from base import spider` / `import base.spider`
 * - JSON：剥掉 JSONC 注释后以 { 或 [ 开头
 * - TXT 播放列表：含 #genre#，或有“频道名,http(s)://地址”行
 * - 其余：UNKNOWN（不猜、不谎报）
 */

/** 导入后单个站点的状态（导入结果页用） */
enum class ImportSiteState {
    /** 可直接浏览/搜索 */
    AVAILABLE,
    /** JS 蜘蛛（drpy），JsEngine 执行（需在我的页里开启 JS 扩展） */
    NEEDS_JS,
    /** csp 蜘蛛，等蜘蛛 jar 加载（阶段 5） */
    NEEDS_JAR,
    /** 明确不支持（Python / 形态无法识别等），附原因 */
    UNSUPPORTED,
}

data class ImportSiteReport(
    val name: String,
    val api: String,
    val state: ImportSiteState,
    val reason: String,
    val enabled: Boolean = true,
)

/** 一次导入（可能含多个文件，如 ZIP）的汇总报告，供导入结果页展示 */
data class ImportReport(
    val sites: List<ImportSiteReport>,
    val parses: Int,
    val lives: Int,
    val livesArePlaylists: Boolean,
    val errors: List<String> = emptyList(),
    val note: String = "",
    // v1.0.23：直播导入说清数——直接解析出的频道数（M3U/TXT 直播列表），
    // 与涉及的分组名（JSON 配置只填分组名，频道数要等直播页拉取才知道）。
    val liveChannels: Int = 0,
    val liveGroupNames: List<String> = emptyList(),
    /** v1.0.25：导入时验活过滤跳过的不可播频道数（网页、死链等；v1.0.26 起 FLV 不跳过）。 */
    val liveSkipped: Int = 0,
    /** v1.0.89 去重：同址跳过的视频源数。 */
    val skippedDuplicates: Int = 0,
    /** v1.0.89 去重：重名但地址不同、已保留的视频源数。 */
    val sameNameKept: Int = 0,
    /** v1.0.89 去重：同地址集合跳过的直播组数。 */
    val liveSkippedDuplicates: Int = 0,
)

enum class ImportKind { JSON, M3U, TXT, ZIP, DRPY, PYTHON, UNKNOWN }

/** 识别出的一个导入动作（ZIP 里每个文件各一个，递归分发） */
sealed interface ImportAction {
    /** TVBox JSON 配置文本 */
    data class JsonConfig(val text: String, val fileName: String = "") : ImportAction
    /** M3U / TXT 直播列表文本 */
    data class LiveList(val text: String, val kind: ImportKind, val fileName: String = "") : ImportAction
    /** drpy 脚本（JsEngine 执行；导入时只保存 + 报告 NEEDS_JS） */
    data class DrpyScript(val text: String, val fileName: String) : ImportAction
    /** Python 脚本：本 App 不内嵌 Python，只报告不支持，不落库 */
    data class PythonScript(val text: String, val fileName: String) : ImportAction
    /** 无法识别 / 超限 / 非法路径等 */
    data class Unsupported(val fileName: String, val reason: String) : ImportAction
}

object ImportFormat {
    const val MAX_ZIP_FILES = 100
    const val MAX_ZIP_TOTAL_BYTES = 32L * 1024 * 1024
    const val MAX_ZIP_ENTRY_BYTES = 16L * 1024 * 1024
    const val MAX_ZIP_DEPTH = 3
    const val MAX_IMPORT_BYTES = 16L * 1024 * 1024

    fun detect(bytes: ByteArray): ImportKind = detectWithText(bytes).first

    /**
     * v1.0.43 P2-22：一次检测 + 一次 String 解码（供 plan() 用）。
     * ZIP 只看前 4 字节魔数，不解码；其余先解一次码再走 detectText。
     */
    internal fun detectWithText(bytes: ByteArray): Pair<ImportKind, String> {
        if (bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()) {
            val b2 = bytes[2].toInt() and 0xFF
            val b3 = bytes[3].toInt() and 0xFF
            if ((b2 == 3 && b3 == 4) || (b2 == 5 && b3 == 6) || (b2 == 7 && b3 == 8)) return ImportKind.ZIP to ""
        }
        val text = decodeImportText(bytes)
        return detectText(text) to text
    }

    /**
     * v1.0.101：导入文本解码——UTF-16 BOM 按 UTF-16；UTF-8 严格
     * 解码失败（或出现替换字符）时按 GB18030 兜底（GBK 直播列表/
     * 配置以前整表乱码、频道名全是 �）。纯函数，可单测。
     */
    internal fun decodeImportText(bytes: ByteArray): String {
        if (bytes.size >= 2 &&
            ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()))
        ) {
            return String(bytes, Charsets.UTF_16).removePrefix("\uFEFF")
        }
        val utf8 = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: Exception) {
            null
        }
        if (utf8 != null && '\uFFFD' !in utf8) return utf8
        return try {
            String(bytes, java.nio.charset.Charset.forName("GB18030"))
        } catch (_: Exception) {
            utf8 ?: String(bytes, Charsets.UTF_8)
        }
    }

    /** v1.0.101：限长读流（文件导入用）——累计超 limit 返回 null，
     * 不把整文件读进内存再判大小。 */
    fun readLimitedBytes(input: java.io.InputStream, limit: Long = MAX_IMPORT_BYTES): ByteArray? {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > limit) return null
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    fun detectText(rawText: String): ImportKind {
        val text = rawText.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return ImportKind.UNKNOWN
        if (text.startsWith("#EXTM3U")) return ImportKind.M3U
        // v1.0.101：无 #EXTM3U 头、只有 #EXTINF 行的 M3U 也认。
        if (text.lineSequence().any { it.trimStart().startsWith("#EXTINF") }) {
            return ImportKind.M3U
        }
        // v1.0.43 P2-22：JSON 检查提前到 PYTHON 之前——JSON 配置文本里
        // 含 "from base.spider" 字符串时，以前会被误判为 PYTHON。
        val stripped = BoxConfigParser.stripJsonComments(text)
        if (stripped.startsWith("{") || stripped.startsWith("[")) return ImportKind.JSON
        // v1052 part2 P2-03：var/let/const rule 判定移到 JSON 检查之后——与
        // export default 同款（v1047 P2-14 只移了 export default 这一支，
        // var rule 漏了）；JSON 配置任一字符串值含 "var rule =" 时以前会把
        // 整包配置误判为 DRPY。drpy3 脚本不以 { 或 [ 开头，不会被 JSON 检查误认。
        if (Regex("""(var|let|const)\s+rule\s*=""").containsMatchIn(text)) return ImportKind.DRPY
        // v1.0.47 P2-14：export default 判定移到 JSON 检查之后——JSON
        // 配置文本里任一字符串值含 "export default"（如某站的 name/desc
        // 字段）以前会被误判为 DRPY，站点一个都导不进来；drpy3 脚本不以
        // { 或 [ 开头，不会被上面的 JSON 检查误认。
        if (Regex("""export\s+default""").containsMatchIn(text)) return ImportKind.DRPY
        if (text.contains("from base.spider") || text.contains("from base import spider") ||
            text.contains("import base.spider")
        ) return ImportKind.PYTHON
        if (text.contains("#genre#")) return ImportKind.TXT
        // TXT 播放列表的典型行：频道名,http(s)://地址（至少一行即认）
        if (text.lines().any { it.trim().matches(Regex("""[^,]{1,80},https?://\S+""")) }) return ImportKind.TXT
        // v1.0.101：Base64 包裹 / AES hex 配置——以前 detectText 只认
        // 明文 JSON，粘贴/文件导入加密配置直接报无法识别（只有网址
        // 导入经 parseBoxJson 能解）。UNKNOWN 前先试 BoxConfigParser，
        // 解得开就是 JSON 配置（原文交给 parseBoxJson 再解一次）。
        val cfg = BoxConfigParser.parse(text)
        if (cfg.error == null &&
            (cfg.sites.isNotEmpty() || cfg.parses.isNotEmpty() || cfg.lives.isNotEmpty())
        ) {
            return ImportKind.JSON
        }
        return ImportKind.UNKNOWN
    }

    /**
     * v1.0.23：整段内容是不是单独一个 http(s) 网址（前后空白 trim 掉，
     * 单行、无空白、主机名里有点）。网址不是文件内容——粘贴内容框收到它时，
     * 调用方（Repo.importText）直接按地址拉取；文件里只有一个网址时，
     * plan() 用它给一句能看懂的报错，而不是“无法识别的文件格式”。
     */
    fun isSingleUrl(rawText: String): Boolean {
        val t = rawText.trim()
        if (t.isEmpty() || t.lines().size != 1) return false
        if (!t.startsWith("http://") && !t.startsWith("https://")) return false
        if (t.any { it.isWhitespace() }) return false
        // v1.0.89：先剥 userinfo（账号:密码@）再取 host——以前
        // https://user:pass@example.com/… 的 host 被截成 "user"，
        // 不含点被误判为非网址，粘贴导入直接拒绝。
        val host = t.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@').substringBefore(':')
        // v1052 part5 P2-26：localhost 也认——以前只认 host 里有点，
        // http://localhost:8080/tv.json 得不到“检测到网址”的指引。
        return host.contains('.') || host.equals("localhost", ignoreCase = true)
    }

    data class ZipEntry(val path: String, val bytes: ByteArray)

    /**
     * 安全解压：防 zip slip（拒绝绝对路径与含 .. 的路径），限制文件数、
     * 单文件与总大小。非法/超限抛 RuntimeException，原因写进导入报告，
     * 不静默跳过。
     */
    fun extractZip(bytes: ByteArray): List<ZipEntry> {
        val out = mutableListOf<ZipEntry>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zin ->
            while (true) {
                val entry = zin.nextEntry ?: break
                val name = entry.name.replace('\\', '/')
                if (entry.isDirectory) continue
                if (name.startsWith("/") || name.length >= 2 && name[1] == ':' ||
                    name.split("/").any { it == ".." }
                ) {
                    throw RuntimeException("ZIP 里有非法路径：$name（已拒绝，防止解压到包外）")
                }
                if (out.size >= MAX_ZIP_FILES) throw RuntimeException("ZIP 里文件超过 $MAX_ZIP_FILES 个上限")
                val buf = ByteArrayOutputStream()
                val tmp = ByteArray(8192)
                var entrySize = 0L
                while (true) {
                    val n = zin.read(tmp)
                    if (n < 0) break
                    entrySize += n
                    total += n
                    if (entrySize > MAX_ZIP_ENTRY_BYTES) throw RuntimeException("ZIP 里文件 $name 超过 16 MB 上限")
                    if (total > MAX_ZIP_TOTAL_BYTES) throw RuntimeException("ZIP 解压后总大小超过 32 MB 上限")
                    buf.write(tmp, 0, n)
                }
                out.add(ZipEntry(name, buf.toByteArray()))
            }
        }
        if (out.isEmpty()) throw RuntimeException("ZIP 里没有文件")
        return out
    }

    /**
     * 按内容分发：ZIP 递归识别每个文件（嵌套 ZIP 最多 [MAX_ZIP_DEPTH] 层）。
     * 每个动作的执行（落库/存脚本）由调用方（Repo）做，这里只做纯识别。
     */
    fun plan(bytes: ByteArray, fileName: String = "", depth: Int = 0): List<ImportAction> =
        planInternal(bytes, fileName, depth, longArrayOf(MAX_IMPORT_BYTES + MAX_ZIP_TOTAL_BYTES))

    // v1.0.101：累计限额——嵌套 ZIP 每层各有 32MB 上限，层层展开
    // 总量无上限（zip 炸弹）；全程共用一个预算（顶层文件 + 全部
    // 解压条目累计），超了整支报不支持，不继续展开。
    private fun planInternal(
        bytes: ByteArray,
        fileName: String,
        depth: Int,
        budget: LongArray,
    ): List<ImportAction> {
        budget[0] -= bytes.size
        if (budget[0] < 0) {
            return listOf(
                ImportAction.Unsupported(
                    fileName.ifEmpty { "导入的文件" },
                    "导入内容累计超过 ${(MAX_IMPORT_BYTES + MAX_ZIP_TOTAL_BYTES) / 1024 / 1024} MB 上限",
                ),
            )
        }
        if (bytes.size > MAX_IMPORT_BYTES && depth == 0) {
            return listOf(ImportAction.Unsupported(fileName.ifEmpty { "导入的文件" }, "文件超过 16 MB 上限"))
        }
        if (bytes.size > MAX_ZIP_ENTRY_BYTES && depth > 0) {
            return listOf(ImportAction.Unsupported(fileName.ifEmpty { "导入的文件" }, "文件超过 16 MB 上限"))
        }
        // v1.0.43 P2-22：同一内容只 detect 一次、只解码一次（以前每分支
        // 各调一次 detect(bytes) 再各 String(bytes) 解一次）。
        val (kind, text) = detectWithText(bytes)
        return when (kind) {
            ImportKind.JSON -> listOf(
                ImportAction.JsonConfig(text, fileName),
            )
            ImportKind.M3U, ImportKind.TXT -> listOf(
                ImportAction.LiveList(text, kind, fileName),
            )
            ImportKind.DRPY -> listOf(
                ImportAction.DrpyScript(text, fileName.ifEmpty { "drpy.js" }),
            )
            ImportKind.PYTHON -> listOf(
                ImportAction.PythonScript(text, fileName.ifEmpty { "spider.py" }),
            )
            ImportKind.ZIP -> {
                if (depth >= MAX_ZIP_DEPTH) {
                    return listOf(
                        ImportAction.Unsupported(
                            fileName.ifEmpty { "ZIP" },
                            "ZIP 嵌套层数超过 $MAX_ZIP_DEPTH 层，已停止",
                        ),
                    )
                }
                val entries = try {
                    extractZip(bytes)
                } catch (e: Exception) {
                    return listOf(ImportAction.Unsupported(fileName.ifEmpty { "ZIP" }, e.message ?: "ZIP 解压失败"))
                }
                val actions = entries.flatMap { planInternal(it.bytes, it.path, depth + 1, budget) }
                // v1052 part2 P2-09：同一 ZIP 里两个不同文件夹的同名 drpy 脚本
                // （a/player.js 与 b/player.js）规范化后同名、同 api、同一文件，
                // 后导入的会静默覆盖先导入的——后一个直接报冲突，不落库。
                // 注：分两次导入的同名冲突在 Store.saveDrpyScript 侧（写盘时
                // 已存在同名文件），不在本函数管辖内，仍需 Store 侧比对内容后
                // 报错/改名，见总报告。
                val seenDrpy = mutableMapOf<String, String>()
                val out = mutableListOf<ImportAction>()
                for (a in actions) {
                    if (a is ImportAction.DrpyScript) {
                        val norm = a.fileName.substringAfterLast('/').filter {
                            it.isLetterOrDigit() || it == '_' || it == '-' || it == '.'
                        }
                        val prev = seenDrpy.putIfAbsent(norm, a.fileName)
                        if (prev != null && prev != a.fileName) {
                            out.add(
                                ImportAction.Unsupported(
                                    a.fileName,
                                    "与 $prev 同名（导入后会互相覆盖），请改名后重新导入",
                                ),
                            )
                            continue
                        }
                    }
                    out.add(a)
                }
                out
            }
            ImportKind.UNKNOWN -> listOf(
                ImportAction.Unsupported(
                    fileName.ifEmpty { "导入的内容" },
                    // 只有一个网址：用户把地址贴错了框——说清去哪，而不是
                    // 只报“无法识别的文件格式”。
                    if (isSingleUrl(text)) {
                        "检测到网址，请填到上方地址栏点‘导入地址’"
                    } else {
                        "无法识别的文件格式（不是 JSON / M3U / TXT / ZIP / drpy 脚本 / Python 脚本）"
                    },
                ),
            )
        }
    }

    fun planText(text: String, fileName: String = ""): List<ImportAction> =
        plan(text.toByteArray(Charsets.UTF_8), fileName)

    /** 按 BoxSite.kind 判定导入后单个站点的状态与原因（供 parseBoxJson 用） */
    fun stateForSite(kind: String, usable: Boolean, reason: String, spiderField: String): ImportSiteState =
        when {
            kind == "js" -> ImportSiteState.NEEDS_JS
            // v1.0.61：py 蜘蛛已支持（Chaquopy）——开关开时可用，否则不可用。
            kind == "py" -> if (usable) ImportSiteState.AVAILABLE else ImportSiteState.UNSUPPORTED
            kind == "node" -> if (usable) ImportSiteState.AVAILABLE else ImportSiteState.UNSUPPORTED
            kind == "csp" -> ImportSiteState.NEEDS_JAR
            kind == "unknown" -> ImportSiteState.UNSUPPORTED
            usable -> ImportSiteState.AVAILABLE
            else -> ImportSiteState.UNSUPPORTED
        }

    fun reasonForSite(kind: String, usable: Boolean, reason: String, spiderField: String): String =
        when {
            kind == "js" -> "JS 蜘蛛（drpy），需在我的页里开启 JS 扩展后可用"
            // v1.0.61：py 的原因就是 BoxConfig 的 reason（开关开时为空，
            // 关时点名“我的 → 扩展”里的“Python 蜘蛛”开关）。
            kind == "py" -> reason
            kind == "node" -> reason.ifEmpty { "猫爪 Node 蜘蛛" }
            kind == "csp" -> if (spiderField.isNotEmpty()) "爬虫源，需蜘蛛 jar 加载（配置已带 spider 字段，点“测试”验证）"
                else "爬虫源，需蜘蛛 jar 加载（配置里没有 spider 字段，无法加载）"
            kind == "unknown" -> reason.ifEmpty { "api 形态无法识别" }
            usable -> ""
            else -> reason.ifEmpty { "api 不是网址，无法浏览" }
        }
}
