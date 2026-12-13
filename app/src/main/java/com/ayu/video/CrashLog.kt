package com.ayu.video

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.0.27 崩溃现场记录（纯文件 IO，可 JVM 单测）。
 *
 * 用户报“直播页面很大几率闪退”：Java 层闪退（重复 key、快照状态
 * 并发修改等）堆栈只在 logcat 里，闪退后用户拿不到；原生层闪退
 * （v1.0.30 前 Ijk 的 use-after-free）连 Java 堆栈都没有。所以记两份现场：
 *
 * 1. 未捕获异常报告（crash_last.txt）：App 启动时 [install] 接管
 *    默认未捕获异常处理器，闪退瞬间把线程、异常、完整堆栈、当时
 *    在播什么写进 filesDir，再交给原处理器（App 照常闪退，只是
 *    多了现场记录）。下次打开在“我的 → 关于”能看到、能导出。
 * 2. 播放标记（last_play.txt）：进播放页就写频道名、内核、地址；
 *    正常退出播放页清掉。闪退（包括 Java 拦不住的原生闪退）后
 *    文件还在，下次打开就知道上次死在哪个频道、哪个内核上。
 *
 * 两个文件都在 filesDir，不进备份、不上传；下次打开在“我的 → 关于”
 * 能看到摘要，点“清除闪退记录”删掉。
 * v1.0.33：导出功能已移除——“导出日志/导出闪退记录”入口与随之
 * 只被导出消费的日志写入（原生崩溃证据、海报失败文件、直播拉取
 * 失败文件、播放事件日志 PlayJournal）一并删除；崩溃报告与播放
 * 标记本身保留（关于页摘要显示 + 闪退报告里带当时播放信息）。
 */
object CrashLog {
    private const val CRASH_FILE = "crash_last.txt"
    private const val PLAY_FILE = "last_play.txt"

    data class PlayMarker(
        val title: String,
        val engine: String,
        val url: String,
        val atMs: Long,
        val lastError: String = "",
    )

    fun timeText(atMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(atMs))

    // ---------- 未捕获异常（Java 层闪退） ----------

    // v1.0.43 P2-22：已安装守卫——install 调两次以前会包两层 handler，
    // 闪退时写两次报告、调两次原处理器；第二次调用直接返回。
    private val installed = AtomicBoolean(false)

    /** App 启动时调一次：记下堆栈再交给原处理器（App 照常闪退）。 */
    fun install(context: Context) {
        if (!installed.compareAndSet(false, true)) return
        val dir = context.filesDir
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            try {
                writeCrashReport(dir, thread.name, e, readPlayMarker(dir))
            } catch (_: Exception) {
            }
            prev?.uncaughtException(thread, e)
        }
    }

    /** 写一次闪退报告（供 install 的处理器调；测试直接调这个）。 */
    fun writeCrashReport(dir: File, threadName: String, e: Throwable, play: PlayMarker?) {
        try {
            val sb = StringBuilder()
            sb.append("时间：").append(timeText(System.currentTimeMillis())).append('\n')
            // v1052 part5 P2-07：报告带 App 版本与系统信息，否则拿到的
            // 报告对应不上版本；JVM 单测下 Build 字段为空，用 ? 兜底。
            sb.append("版本：").append(BuildConfig.VERSION_NAME)
                .append("（").append(BuildConfig.VERSION_CODE).append("）\n")
            sb.append("系统：Android ").append(android.os.Build.VERSION.RELEASE ?: "?")
                .append(" / ").append(android.os.Build.MODEL ?: "?").append('\n')
            sb.append("线程：").append(threadName).append('\n')
            play?.let {
                // v1052 part5 P2-06：标题 / 最后报错各截断（见下）。
                sb.append("当时播放：").append(truncateText(it.title, MAX_TITLE_CHARS)).append("（内核 ").append(it.engine).append("）\n")
                // v1.0.47 P2-12：地址先去签名参数再写（见 sanitizeUrlForLog）。
                sb.append("地址：").append(sanitizeUrlForLog(it.url)).append('\n')
                if (it.lastError.isNotEmpty()) sb.append("最后报错：").append(truncateText(sanitizeUrlsInText(it.lastError), MAX_LAST_ERROR_CHARS)).append('\n')
            }
            // v1052 part5 P2-06：异常 message 同样截断——以前直接拼，
            // message 可由上游拼进 URL/响应体，异常大。
            sb.append("异常：").append(e.javaClass.name).append(": ").append(truncateText(sanitizeUrlsInText(e.message ?: ""), MAX_MESSAGE_CHARS)).append('\n')
            // v1.0.47 P2-12：堆栈截断到 64KB（见 truncateStack）。
            sb.append(truncateStack(e.stackTraceToString()))
            dir.mkdirs()
            // v1052 part5 P2-06：整份报告再做一次总上限 70KB，超了截断并注明。
            val text = sb.toString()
            val capped = if (text.length > MAX_REPORT_CHARS) {
                text.take(MAX_REPORT_CHARS) + "\n…（报告已截断）"
            } else {
                text
            }
            File(dir, CRASH_FILE).writeText(capped)
        } catch (_: Exception) {
        }
    }

    fun readLastCrash(dir: File): String? = try {
        File(dir, CRASH_FILE).takeIf { it.exists() }?.readText()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun clearCrash(dir: File) {
        try {
            File(dir, CRASH_FILE).delete()
        } catch (_: Exception) {
        }
    }

    // ---------- 播放标记（进播放页写，正常退出清） ----------

    /**
     * v1.0.47 P2-12：写盘前去掉 URL 查询参数里的签名类参数（token /
     * sign / signature / key / apikey / access_token / expire /
     * expires）——带签名的播放地址明文落盘，又随 allowBackup=true 的
     * 系统备份出设备。只去参数、保留 origin + path + 其余参数。
     *
     * v1052 part5 P2-05：黑名单补三处漏网——① fragment 直接丢弃
     * （#access_token=… 形隐式授权回调以前原样落盘，崩溃排障不需要
     * 它）；② 键表扩到 sig/password/passwd/pwd/secret/client_secret/
     * session/sessionid/code/api-key/x-api-key，键名先 URL 解码再比对
     * （access%5Ftoken 形编码键以前绕过比对）；③ 解析失败不再原样
     * 返回（fail-open 的方向反了），给固定占位。
     */
    internal fun sanitizeUrlForLog(url: String): String {
        return try {
            val u = java.net.URL(url)
            val kept = (u.query ?: "").split('&').filter { part ->
                if (part.isEmpty()) return@filter false
                val key = runCatching {
                    java.net.URLDecoder.decode(part.substringBefore('='), "UTF-8")
                }.getOrNull() ?: part.substringBefore('=')
                key.lowercase() !in SENSITIVE_QUERY_KEYS
            }
            // 只写 origin + path + 其余参数：连 authority 里的 userInfo
            // 也不留（user:pass@host 形地址会把账密带出来）。
            // v1052 part5 P2-04：IPv6 host 已带括号的不再重复包（照
            // Data.originOf() 的守卫），否则写成 [[::1]] 非法地址。
            val host = if (u.host.contains(':') && !u.host.startsWith("[")) "[${u.host}]" else u.host
            val port = if (u.port != -1) ":${u.port}" else ""
            val base = "${u.protocol}://$host$port${u.path}"
            val q = kept.joinToString("&")
            base + (if (q.isEmpty()) "" else "?$q")
        } catch (_: Exception) {
            // v1052 part5 P2-05：解析失败不再原样返回整串（fail-open 的方向
            // 反了——畸形地址的签名参数会原样写盘）；但已有测试要求无查询串
            // 的裸串原样通过，故只切掉第一个 ?/# 之后的内容（查询串与
            // fragment 永远不从解析失败的地址里漏出去），其余部分保留。
            val cut = url.indexOfFirst { it == '?' || it == '#' }
            val head = if (cut < 0) url else url.substring(0, cut)
            // v1.0.89：解析失败回退也要剥 authority 里的 userinfo——
            // 畸形带账密地址以前整串漏出。
            val schemeEnd = head.indexOf("://")
            if (schemeEnd < 0) {
                head
            } else {
                val rest = head.substring(schemeEnd + 3)
                val at = rest.lastIndexOf('@')
                val slash = rest.indexOf('/')
                if (at >= 0 && (slash < 0 || at < slash)) {
                    head.substring(0, schemeEnd + 3) + rest.substring(at + 1)
                } else {
                    head
                }
            }
        }
    }

    /**
     * v1.0.89：把文本里嵌的 http(s) 地址逐个脱敏（纯函数）——异常
     * message/最后报错/诊断文案里常拼完整 URL，带账密时截图与落盘
     * 都会泄漏。MainActivity 的同名逻辑与此同款口径。
     */
    internal fun sanitizeUrlsInText(text: String): String =
        Regex("""https?://[^\s"'<>）)]+""").replace(text) { m ->
            sanitizeUrlForLog(m.value)
        }

    private val SENSITIVE_QUERY_KEYS = setOf(
        "token", "sign", "sig", "signature", "key", "apikey", "api_key",
        "api-key", "x-api-key", "access_token", "expire", "expires",
        "password", "passwd", "pwd", "secret", "client_secret",
        "session", "sessionid", "code",
    )

    /** 堆栈截断上限（64KB）——深堆栈异常（如 StackOverflowError）的报告
     * 以前无上限，数 MB 全写进 crash_last.txt，关于页整读进内存显示。 */
    internal const val MAX_STACK_CHARS = 64 * 1024

    /** v1052 part5 P2-06：异常 message / 标题 / 最后报错的各截断上限——
     * 以前只有堆栈截 64KB，三处不限长仍可把报告顶到数百 KB。 */
    internal const val MAX_MESSAGE_CHARS = 2 * 1024
    internal const val MAX_TITLE_CHARS = 512
    internal const val MAX_LAST_ERROR_CHARS = 2 * 1024

    /** v1052 part5 P2-06：整份报告总上限 70KB，超了截断并注明。 */
    internal const val MAX_REPORT_CHARS = 70 * 1024

    internal fun truncateText(s: String, max: Int): String =
        if (s.length > max) s.take(max) + "…（已截断）" else s

    internal fun truncateStack(stack: String): String =
        if (stack.length > MAX_STACK_CHARS) stack.take(MAX_STACK_CHARS) + "\n…（堆栈已截断）" else stack

    fun markPlayStart(context: Context, title: String, engine: String, url: String) =
        markPlayStart(context.filesDir, title, engine, url)

    fun markPlayStart(dir: File, title: String, engine: String, url: String) {
        writePlayMarker(dir, PlayMarker(oneLine(title), engine, oneLine(url), System.currentTimeMillis()))
    }

    fun recordPlayError(context: Context, title: String, engine: String, url: String, message: String) =
        recordPlayError(context.filesDir, title, engine, url, message)

    fun recordPlayError(dir: File, title: String, engine: String, url: String, message: String) {
        val cur = readPlayMarker(dir)
        val marker = (cur ?: PlayMarker(oneLine(title), engine, oneLine(url), System.currentTimeMillis()))
            .copy(lastError = oneLine(message))
        writePlayMarker(dir, marker)
    }

    fun markPlayCleanExit(context: Context) = markPlayCleanExit(context.filesDir)

    fun markPlayCleanExit(dir: File) {
        try {
            File(dir, PLAY_FILE).delete()
        } catch (_: Exception) {
        }
    }

    fun readPlayMarker(context: Context): PlayMarker? = readPlayMarker(context.filesDir)

    fun readPlayMarker(dir: File): PlayMarker? = try {
        val f = File(dir, PLAY_FILE)
        if (!f.exists()) return null
        var atMs = 0L
        var title = ""
        var engine = ""
        var url = ""
        var lastError = ""
        for (line in f.readLines()) {
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            when (line.substring(0, eq)) {
                "atMs" -> atMs = line.substring(eq + 1).toLongOrNull() ?: 0L
                "title" -> title = line.substring(eq + 1)
                "engine" -> engine = line.substring(eq + 1)
                "url" -> url = line.substring(eq + 1)
                "lastError" -> lastError = line.substring(eq + 1)
            }
        }
        if (title.isEmpty() && url.isEmpty()) null else PlayMarker(title, engine, url, atMs, lastError)
    } catch (_: Exception) {
        null
    }

    // ---------- 海报加载失败原因文案（v1.0.29：失败不再静默灰块） ----------

    /** 失败原因写成人话：HTTP 状态码优先，其余写异常类名 + 信息。 */
    fun posterErrorText(t: Throwable): String = try {
        val http = t as? coil.network.HttpException
        if (http != null) "HTTP ${http.response.code}" else "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
    } catch (_: Exception) {
        "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
    }

    private fun oneLine(s: String): String = s.replace('\n', ' ').replace('\r', ' ').trim()

    private fun writePlayMarker(dir: File, m: PlayMarker) {
        try {
            dir.mkdirs()
            // v1.0.47 P2-12：播放标记里的地址同样先去签名参数再落盘。
            // v1052 part5 P2-06：标题 / 最后报错同样截断（与报告同款上限）。
            File(dir, PLAY_FILE).writeText(
                "atMs=${m.atMs}\ntitle=${truncateText(m.title, MAX_TITLE_CHARS)}\nengine=${m.engine}\nurl=${sanitizeUrlForLog(m.url)}\nlastError=${truncateText(sanitizeUrlsInText(m.lastError), MAX_LAST_ERROR_CHARS)}\n",
            )
        } catch (_: Exception) {
        }
    }
}
