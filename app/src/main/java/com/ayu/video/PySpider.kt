package com.ayu.video

import android.content.Context
import android.webkit.WebSettings
import com.chaquo.python.PyObject
import com.github.catvod.Proxy
import com.github.catvod.crawler.Spider
import com.github.catvod.net.Net
import com.github.catvod.utils.Js
import com.github.catvod.utils.Local
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * v1.0.61：Python 蜘蛛（Chaquopy 17.2.0）。
 *
 * 做法（用户 2026-12-10 03:00 拍板：按 FongMi/TV 的 chaquo 模块抄；
 * 直接复制 FongMi 文件那步被执行风险检查拦下，改为按其设计自己实现——
 * 接口遵循 CatVod 蜘蛛协议，与 FongMi 的 chaquo / CatVodSpider 的
 * Python 范例同款，文件全部是本 App 原创；见 NOTES.md §54）：
 * - Chaquopy 只在 app 模块用（一个 App 只能在一个模块里用插件），
 *   Python 3.12（本机只有 3.12.3），ABI 只留 arm64-v8a，
 *   pip 只装 5 个包（见 app/build.gradle.kts 的 chaquopy 块）。
 * - Python 侧（app/src/main/python/）：base/spider.py 是 py 蜘蛛的基类
 *   （方法名与返回形状与 Java Spider 接口一致），pybridge.py 是宿主桥
 *   （load / bind_net / init_spider / invoke_* / destroy_spider + net/local 适配器）。
 * - Kotlin 侧：PySpider 继承 catvod Spider 基类，方法委托给 Python 实例；
 *   PySpiderCache 按 siteKey 缓存（与 JsSpiderCache 同款）。
 * - 开关：AppSettings.pyEnabled（默认开，DataStore 持久化）。关时
 *   Store.spiderFor 的 py 分支直接拦下，不启动解释器、不加载 py 蜘蛛，
 *   py 站显示“需开启 Python 蜘蛛”，不报成加载失败。
 * - v1.0.72 PY-1/PY-3/PY-6/PY-7：loadAt（带源地址 + 兄弟文件下载器，
 *   多文件蜘蛛按源 URL/目录相对解析）与 bindNetFull（js/UA 提供方/
 *   streams 全量绑定）——PyEngine 上的两个方法带默认实现（退回旧的
 *   load/bindNet），单测的 FakePyEngine 不用改；PyModuleDownloader
 *   （404 返回 null，其余原样抛）、PyUserAgentProvider（真实 WebView
 *   UA）、PyStreams（字节流式体桥，见类注释）。self.dialog 本版仍不接
 *   （待另一位实现员的共享通道）。
 *
 * 结构注意（JVM 单测跑不起来 Chaquopy）：
 * - 所有 Chaquopy 调用只在 ChaquopyPyEngine 内部，其余代码只认
 *   PyEngine 接口（句柄是不透明 Any）。单测换 FakePyEngine，不碰真解释器。
 * - PySpider 的方法失败一律包成 PySpiderException（步骤名 + 首行可读文案
 *   + v1.0.59 的诊断链），不把原始 PyException 裸着抛给调用方。
 */

/** Python 解释器 + 桥调用的最小接口（Chaquopy 只在真实现里出现）。 */
interface PyEngine {
    /** 启动解释器（已启动时 no-op）。调用方保证开关已开。 */
    fun ensureStarted(context: Context)

    /** 解释器是否已启动。 */
    fun isStarted(): Boolean

    /** 加载 .py 源码并实例化蜘蛛，返回不透明句柄。 */
    fun load(source: String, siteKey: String, proxyBaseUrl: String): Any

    /**
     * v1.0.72 PY-3：带源地址加载（多文件蜘蛛按源 URL/目录相对解析兄弟文件）。
     * 默认实现退回 load()（无源地址、无下载器时兄弟文件下载报明确错）。
     */
    fun loadAt(
        sourceUrl: String,
        source: String,
        siteKey: String,
        proxyBaseUrl: String,
        downloader: PyModuleDownloader?,
    ): Any = load(source, siteKey, proxyBaseUrl)

    /** 给蜘蛛绑 net/local（Java Net/Local 对象直接传进 Python）。 */
    fun bindNet(handle: Any, javaNet: Net, javaLocal: Local)

    /**
     * v1.0.72 PY-1/PY-6/PY-7：绑 net/local/js/UA 提供方/streams（Python
     * 侧 bind_net 的全量入参）。默认实现退回 bindNet（js/UA/streams 未接，
     * self.js 保持 None、getUserAgent 回 ""、字节流式体报明确错）。
     */
    fun bindNetFull(
        handle: Any,
        javaNet: Net,
        javaLocal: Local,
        javaJs: Js,
        uaProvider: PyUserAgentProvider?,
        streams: PyStreams?,
    ) {
        bindNet(handle, javaNet, javaLocal)
    }

    fun initSpider(handle: Any, extend: String)
    fun invokeJson(handle: Any, method: String, argsJson: String): String
    fun invokeBool(handle: Any, method: String, argsJson: String): Boolean
    fun invokeStr(handle: Any, method: String, argsJson: String): String

    /** 返回 [status(Int), mime(String), body(String|ByteArray), headers(Map?)]。 */
    fun invokeProxy(handle: Any, paramsJson: String): List<Any?>
    fun destroy(handle: Any)

    /** 该蜘蛛最近一次网络失败（无记录返回 ""，供诊断用）。 */
    fun lastNetError(handle: Any): String

    /** v1.0.66：该蜘蛛最近一次取数记录（见 pybridge.last_fetch_info），
     * 无记录返回 ""。默认实现供单测的 FakePyEngine 用，不强制实现。 */
    fun lastFetchInfo(handle: Any): String = ""
}

/** PyEngine 的 Chaquopy 真实现。 */
object ChaquopyPyEngine : PyEngine {
    private val startLock = Any()

    override fun isStarted(): Boolean = try {
        com.chaquo.python.Python.isStarted()
    } catch (_: Exception) {
        false
    }

    override fun ensureStarted(context: Context) {
        synchronized(startLock) {
            if (!com.chaquo.python.Python.isStarted()) {
                com.chaquo.python.Python.start(
                    com.chaquo.python.android.AndroidPlatform(context.applicationContext),
                )
            }
        }
    }

    private fun bridge(): com.chaquo.python.PyObject {
        return com.chaquo.python.Python.getInstance().getModule("pybridge")
    }

    override fun load(source: String, siteKey: String, proxyBaseUrl: String): Any {
        return bridge().callAttr("load", source, siteKey, proxyBaseUrl)
    }

    override fun loadAt(
        sourceUrl: String,
        source: String,
        siteKey: String,
        proxyBaseUrl: String,
        downloader: PyModuleDownloader?,
    ): Any {
        return bridge().callAttr("load", source, siteKey, proxyBaseUrl, sourceUrl, downloader)
    }

    override fun bindNet(handle: Any, javaNet: Net, javaLocal: Local) {
        bridge().callAttr("bind_net", handle, javaNet, javaLocal)
    }

    override fun bindNetFull(
        handle: Any,
        javaNet: Net,
        javaLocal: Local,
        javaJs: Js,
        uaProvider: PyUserAgentProvider?,
        streams: PyStreams?,
    ) {
        bridge().callAttr("bind_net", handle, javaNet, javaLocal, javaJs, uaProvider, streams)
    }

    override fun initSpider(handle: Any, extend: String) {
        bridge().callAttr("init_spider", handle, extend)
    }

    override fun invokeJson(handle: Any, method: String, argsJson: String): String {
        return bridge().callAttr("invoke_json", handle, method, argsJson)
            .toJava(String::class.java)
    }

    override fun invokeBool(handle: Any, method: String, argsJson: String): Boolean {
        return bridge().callAttr("invoke_bool", handle, method, argsJson).toBoolean()
    }

    override fun invokeStr(handle: Any, method: String, argsJson: String): String {
        return bridge().callAttr("invoke_str", handle, method, argsJson)
            .toJava(String::class.java)
    }

    override fun invokeProxy(handle: Any, paramsJson: String): List<Any?> {
        val list = bridge().callAttr("invoke_proxy", handle, paramsJson).asList()
        if (list.size < 3) throw IllegalArgumentException("Spider proxy must return [status, mime, body]")
        val status = list[0]?.toInt()
            ?: throw IllegalArgumentException("Spider proxy status requires an integer")
        val mime = list[1]?.toJava(String::class.java)
            ?: throw IllegalArgumentException("Spider proxy MIME requires a string")
        val body = list[2]?.toJava(Any::class.java)
        val headers = if (list.size > 3 && list[3] != null) {
            @Suppress("UNCHECKED_CAST")
            (list[3].toJava(Map::class.java) as? Map<*, *>)
                ?.entries
                ?.filter { (k, v) -> k != null && v != null }
                ?.associate { (k, v) -> k.toString() to v.toString() }
        } else {
            null
        }
        return listOf(status, mime, body, headers)
    }

    override fun destroy(handle: Any) {
        bridge().callAttr("destroy_spider", handle)
    }

    override fun lastNetError(handle: Any): String = try {
        bridge().callAttr("last_net_error", handle).toJava(String::class.java)
    } catch (_: Exception) {
        ""
    }

    override fun lastFetchInfo(handle: Any): String = try {
        bridge().callAttr("last_fetch_info", handle).toJava(String::class.java)
    } catch (_: Exception) {
        ""
    }
}

/** py 蜘蛛某一步失败（步骤名 + 可读文案 + 原始异常作 cause，诊断链用）。 */
class PySpiderException(val step: String, message: String, cause: Throwable? = null) :
    Exception(message, cause)

/** Python 蜘蛛开关门控（纯函数，可单测）。 */
object PyGate {
    /** 开关关时返回拦路状态（点名设置项），开时返回 null（放行）。 */
    fun disabledStatus(pyEnabled: Boolean): SpiderJarLoader.JarStatus? =
        if (pyEnabled) {
            null
        } else {
            SpiderJarLoader.JarStatus.UnsupportedEngine(
                "该站是 Python 蜘蛛（py），需在我的 → 扩展里开启“Python 蜘蛛”后才能用",
            )
        }
}

/**
 * v1.0.72 PY-3：多文件蜘蛛的兄弟文件下载器（Python 侧 _PyModuleRuntime
 * 的 read 回调）。与主脚本同一条下载策略（25 秒超时 + 重试一次 +
 * gh-proxy 镜像 fallback，见 PySpider.resolveScript）。
 * 约定：HTTP 404（主路与镜像都 404）返回 null（Python 侧认作“文件不
 * 存在”），其他失败原样抛。
 */
class PyModuleDownloader {
    fun read(url: String): ByteArray? {
        return try {
            // v1.0.72 S10：改走可续传版 downloadWithMirrorFallback
            // （断点续传 + 镜像 fallback；超时/上限与老路一致）。
            AppHttp.downloadWithMirrorFallback(
                url,
                headers = mapOf("User-Agent" to MacCms.UA),
                timeoutMs = PySource.REMOTE_PY_TIMEOUT_MS,
                limitBytes = PySource.MAX_PY_BYTES.toInt(),
            )
        } catch (e: Exception) {
            if ((e.message ?: "").contains("HTTP 404")) null else throw e
        }
    }
}

/**
 * v1.0.72 PY-7：真实 WebView UA 提供方（WebSettings.getDefaultUserAgent，
 * 不建 WebView 实例）。拿不到时回 ""（Python 侧认作无 UA，与 FongMi
 * 无提供方时回 "" 同款）。
 */
class PyUserAgentProvider(private val appContext: Context) {
    fun getUserAgent(): String = try {
        WebSettings.getDefaultUserAgent(appContext) ?: ""
    } catch (_: Exception) {
        ""
    }
}

/**
 * v1.0.72 PY-6：py 字节流式体的 Java 侧桥（与 FongMi chaquo Streams
 * 同款分工，实现自己写）。
 * - open(net, url, options)：同步打开流，返回 Net.StreamResult（与
 *   Net.openStream 同款语义，供 Python 侧 _open_stream 走 _streams 时用）。
 * - body(source)：把 Python 字节可迭代体（有 pull(size) 方法的
 *   _StreamBody）包成 InputStream，每次 read 向 Python 要一块；
 *   pull 返回 null 即流尽（-1），空块跳过再要一块。
 * 生命周期归 Python 侧：destroy_spider 时调 close() 关掉全部已建的体。
 */
class PyStreams {
    private val bodies = Collections.synchronizedSet(mutableSetOf<InputStream>())

    fun open(net: Net, url: String, options: String): Net.StreamResult =
        net.openStream(url, options)

    fun body(source: Any): InputStream {
        val py = source as? PyObject
            ?: throw IllegalArgumentException("Stream body requires a Python iterable")
        val stream = object : InputStream() {
            private var buf: ByteArray? = null
            private var pos = 0
            private var ended = false
            private var closedFlag = false

            override fun read(): Int {
                val one = ByteArray(1)
                val n = read(one, 0, 1)
                return if (n == -1) -1 else one[0].toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                // 边界校验（InputStream 契约）：越界抛 IndexOutOfBounds，
                // 不让 copyInto 抛更难懂的错或静默截断。
                if (off < 0 || len < 0 || len > b.size - off) {
                    throw IndexOutOfBoundsException("off=$off len=$len size=${b.size}")
                }
                if (ended || closedFlag) return -1
                if (len == 0) return 0
                if (buf == null || pos >= buf!!.size) {
                    // 空块跳过再要一块（_StreamBody.pull 正常不返回空块，
                    // 这里只作防御）；null 即流尽。
                    while (true) {
                        val chunk: ByteArray? = try {
                            py.callAttr("pull", len)?.toJava(ByteArray::class.java)
                        } catch (e: Throwable) {
                            // LinkageError 等 Error 也转 IOException，
                            // 不让它以原始 Error 崩掉读流的调用方。
                            if (e is InterruptedException) throw e
                            throw java.io.IOException("Stream body pull failed", e)
                        }
                        if (chunk == null) {
                            ended = true
                            return -1
                        }
                        if (chunk.isNotEmpty()) {
                            buf = chunk
                            pos = 0
                            break
                        }
                    }
                }
                val n = minOf(len, buf!!.size - pos)
                buf!!.copyInto(b, off, pos, pos + n)
                pos += n
                return n
            }

            override fun close() {
                // 幂等：重复 close 不重复调 Python 侧 close。
                if (closedFlag) return
                closedFlag = true
                ended = true
                bodies.remove(this)
                try {
                    py.callAttr("close")
                } catch (_: Throwable) {
                }
            }
        }
        bodies.add(stream)
        return stream
    }

    fun close() {
        val pending = synchronized(bodies) { bodies.toList() }
        bodies.clear()
        for (stream in pending) {
            try {
                stream.close()
            } catch (_: Throwable) {
            }
        }
    }
}

/**
 * py 蜘蛛的 Android 薄包装（与 JsSpider 同款结构）。
 * 继承 catvod Spider 基类（与 jar 蜘蛛同一接口），内部委托给 Python 实例。
 * 脚本来源（PySource.resolve）：
 * - api 本身是 .py 地址：直接下；
 * - api 是 py_xxx：ext 里是 .py 地址或含 py_url 的 JSON。
 * 缓存：filesDir/imported-py/<sha256(地址)>_<名>.py（与 JsSpider 同款防投毒）。
 */
class PySpider(
    private val api: String,
    private val ext: String = "",
    private val baseUrl: String = "",
    private val engine: PyEngine = ChaquopyPyEngine,
) : Spider() {

    companion object {
        /**
         * 脚本文件指纹（mtime:长度）——PySpiderCache 据此判断缓存实例是不是
         * 还在跑旧脚本：重导入覆盖同名文件后指纹变了，下次 spiderFor 即丢弃
         * 重建（与 JsSpider.scriptFingerprintFor 同款）。文件不存在返回
         * null（视为 stale，下次访问重建/报错）。
         */
        fun scriptFingerprintFor(api: String, ext: String, baseUrl: String, ctx: Context): String? {
            return try {
                val resolved = PySource.resolve(api, ext, baseUrl)
                val file = File(
                    File(ctx.filesDir, "imported-py"),
                    PySource.scriptFileNameFor(resolved.url, api),
                )
                if (!file.exists()) null else "${file.lastModified()}:${file.length()}"
            } catch (_: Exception) {
                null
            }
        }
    }

    private var handle: Any? = null

    /** v1052 part2 P1-04 同款：缓存验鲜用——本实例建起来时用的 api 与脚本指纹。 */
    internal val spiderApi: String get() = api
    internal val extFingerprint: String
        get() = com.github.catvod.utils.Crypto.sha256(ext + "\u0001" + baseUrl)
    internal var cachedScriptFingerprint: String? = null
        private set

    // 本次 init 刚下载的远端脚本缓存（文件 + 内容字节）与复用的旧缓存文件
    // （与 JsSpider 同款：init 失败时只删本次刚下载的，不删别的站的好脚本；
    // 复用的坏缓存删掉重下一次）。
    private var downloadedCacheFile: File? = null
    private var downloadedCacheBytes: ByteArray? = null
    private var usedCacheFile: File? = null

    /** 单元测试用：直接挂一个已加载的句柄（不走 init/下载/解释器启动）。 */
    internal fun attachForTest(handle: Any) {
        this.handle = handle
    }

    @Throws(Exception::class)
    override fun init(context: Context) {
        try {
            initOnce(context)
        } catch (e: Exception) {
            // 本次刚下载的脚本导致 init 失败：删掉坏缓存下次重下
            // （只删内容与本次下载一致的文件，不误删好缓存）。
            val downloaded = downloadedCacheFile
            if (downloaded != null && downloadedCacheBytes != null) {
                try {
                    if (downloaded.exists() &&
                        downloaded.readBytes().contentEquals(downloadedCacheBytes)
                    ) {
                        downloaded.delete()
                    }
                } catch (_: Exception) {
                }
            }
            val reused = usedCacheFile
            val isRemote = try {
                PySource.resolve(api, ext, baseUrl).url.startsWith("http")
            } catch (_: Exception) {
                false
            }
            if (isRemote && reused != null && reused.exists()) {
                try {
                    reused.delete()
                } catch (_: Exception) {
                }
                // 缓存已删，resolveScript 会重新下载；第二次失败就原样抛。
                initOnce(context)
            } else {
                throw e
            }
        }
    }

    @Throws(Exception::class)
    private fun initOnce(context: Context) {
        downloadedCacheFile = null
        downloadedCacheBytes = null
        usedCacheFile = null
        val resolved = try {
            PySource.resolve(api, ext, baseUrl)
        } catch (e: Exception) {
            throw PySpiderException(
                "py.resolve",
                SpiderJarLoader.diag("py.resolve", e.message ?: e.javaClass.simpleName, e),
                e,
            )
        }
        val sourceText = try {
            resolveScript(context, resolved.url)
        } catch (e: PySpiderException) {
            throw e
        } catch (e: Exception) {
            throw PySpiderException(
                "py.download",
                SpiderJarLoader.diag("py.download", e.message ?: e.javaClass.simpleName, e),
                e,
            )
        }
        // v1052 part2 P1-04：记下本次加载的脚本指纹，供缓存验鲜用。
        cachedScriptFingerprint = scriptFingerprintFor(api, ext, baseUrl, context)
        // 代理基地址（蜘蛛的 proxyUrl() 用；拿不到时传 ""，用到时再报——
        // 不让它挡住蜘蛛加载）。
        val proxyBase = try {
            Proxy.getUrl(true)
        } catch (_: Exception) {
            ""
        }
        val javaNet = net ?: throw IllegalStateException("PySpider 未 prepare（请先调 prepare）")
        val javaLocal = local ?: throw IllegalStateException("PySpider 未 prepare（请先调 prepare）")
        val javaJs = js ?: throw IllegalStateException("PySpider 未 prepare（请先调 prepare）")
        val h: Any = try {
            engine.ensureStarted(context)
            engine.loadAt(resolved.url, sourceText, siteKey, proxyBase, PyModuleDownloader())
        } catch (e: Exception) {
            throw PySpiderException(
                "py.load",
                SpiderJarLoader.diag("py.load", SpiderJarLoader.describeRootCause(e), e),
                e,
            )
        }
        handle = h
        try {
            engine.bindNetFull(
                h,
                javaNet,
                javaLocal,
                javaJs,
                PyUserAgentProvider(context.applicationContext),
                PyStreams(),
            )
            engine.initSpider(h, resolved.initExtend)
        } catch (e: Exception) {
            // 诊断顺序：先取网络错误再 destroy——destroy 会清掉
            // pybridge 的诊断字典，之后再取就只剩空。
            val message = withNetError(
                h,
                SpiderJarLoader.diag("py.init", SpiderJarLoader.describeRootCause(e), e),
            )
            try {
                engine.destroy(h)
            } catch (_: Exception) {
            }
            handle = null
            throw PySpiderException("py.init", message, e)
        }
    }

    /** 读本地缓存，或下载远端 .py（已存在则复用，但要先验是不是 Python）。 */
    private fun resolveScript(context: Context, sourceUrl: String): String {
        val dir = File(context.filesDir, "imported-py").apply { mkdirs() }
        val fileName = PySource.scriptFileNameFor(sourceUrl, api)
        val file = File(dir, fileName)
        if (file.exists()) {
            if (file.length() > PySource.MAX_PY_BYTES) {
                try {
                    file.delete()
                } catch (_: Exception) {
                }
            } else {
                val cached = file.readText()
                if (PySource.isPlausiblePyScript(cached)) {
                    usedCacheFile = file
                    return cached
                }
                try {
                    file.delete()
                } catch (_: Exception) {
                }
            }
        }
        if (!sourceUrl.startsWith("http://") && !sourceUrl.startsWith("https://")) {
            throw IllegalStateException("无法下载 .py：地址不是 http(s)：${CrashLog.sanitizeUrlForLog(sourceUrl)}")
        }
        // v1.0.64：超时/网络错时重试一次（与 .js 下载同一条 downloadWithRetry）。
        // v1.0.68 (4)：主路（25 秒 + 重试一次）失败后走 gh-proxy 镜像再试
        // 一次（downloadWithMirrorFallback，通用机制）；两路都失败才报错，
        // 文案写清两条路。只做下载 fallback，不改蜘蛛逻辑；下载成功才缓存。
        // v1.0.72 S10：改走可续传版 downloadWithMirrorFallback
        // （断点续传 + 镜像 fallback；超时/上限与老路一致）。
        val bytes = AppHttp.downloadWithMirrorFallback(
            sourceUrl,
            headers = mapOf("User-Agent" to MacCms.UA),
            timeoutMs = PySource.REMOTE_PY_TIMEOUT_MS,
            limitBytes = PySource.MAX_PY_BYTES.toInt(),
        )
        val text = String(bytes, Charsets.UTF_8)
        if (!PySource.isPlausiblePyScript(text)) {
            throw IllegalStateException("远端 .py 不是 Python（服务器返回了非脚本内容）：${CrashLog.sanitizeUrlForLog(sourceUrl)}")
        }
        file.writeText(text)
        downloadedCacheFile = file
        downloadedCacheBytes = text.toByteArray(Charsets.UTF_8)
        return text
    }

    /** v1.0.66：该蜘蛛最近一次取数记录（见 pybridge.last_fetch_info），无记录返回 ""。 */
    fun fetchInfo(): String = try {
        handle?.let { engine.lastFetchInfo(it) } ?: ""
    } catch (_: Exception) {
        ""
    }

    private fun h(): Any = handle ?: throw IllegalStateException("PySpider 未初始化（请先调 init）")

    /** v1.0.63：方法失败时若该蜘蛛最近有网络失败，一并写进诊断——蜘蛛
     * 自己把 net 异常吞掉时也能看到原因（首行可读文案不动，只追加）。 */
    private fun withNetError(handle: Any?, base: String): String {
        val netErr = try {
            handle?.let { engine.lastNetError(it) }?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
        return if (netErr != null) "$base\n--- 网络 ---\n上次网络失败：$netErr" else base
    }

    /** Python 方法调用守卫：失败包成 PySpiderException（步骤名 + 诊断链）。 */
    private inline fun <T> callPy(step: String, block: () -> T): T {
        return try {
            block()
        } catch (e: PySpiderException) {
            throw e
        } catch (e: Exception) {
            throw PySpiderException(
                step,
                withNetError(handle, SpiderJarLoader.diag(step, SpiderJarLoader.describeRootCause(e), e)),
                e,
            )
        }
    }

    @Throws(Exception::class)
    override fun homeContent(filter: Boolean): String = callPy("py.homeContent") {
        engine.invokeJson(h(), "homeContent", JSONArray().put(filter).toString())
    }

    @Throws(Exception::class)
    override fun homeVideoContent(): String = callPy("py.homeVideoContent") {
        engine.invokeJson(h(), "homeVideoContent", "[]")
    }

    @Throws(Exception::class)
    override fun categoryContent(tid: String, pg: String, filter: Boolean, extend: HashMap<String, String>): String =
        callPy("py.categoryContent") {
            val args = JSONArray().put(tid).put(pg).put(filter).put(JSONObject(extend)).toString()
            engine.invokeJson(h(), "categoryContent", args)
        }

    @Throws(Exception::class)
    override fun detailContent(ids: List<String>): String = callPy("py.detailContent") {
        engine.invokeJson(h(), "detailContent", JSONArray().put(JSONArray(ids)).toString())
    }

    @Throws(Exception::class)
    override fun searchContent(key: String, quick: Boolean, pg: String): String =
        callPy("py.searchContent") {
            val args = JSONArray().put(key).put(quick).put(pg).toString()
            engine.invokeJson(h(), "searchContent", args)
        }

    @Throws(Exception::class)
    override fun playerContent(flag: String, id: String, vipFlags: List<String>): String =
        callPy("py.playerContent") {
            val args = JSONArray().put(flag).put(id).put(JSONArray(vipFlags)).toString()
            engine.invokeJson(h(), "playerContent", args)
        }

    @Throws(Exception::class)
    override fun liveContent(url: String): String = callPy("py.liveContent") {
        engine.invokeStr(h(), "liveContent", JSONArray().put(url).toString())
    }

    @Throws(Exception::class)
    override fun manualVideoCheck(): Boolean = callPy("py.manualVideoCheck") {
        engine.invokeBool(h(), "manualVideoCheck", "[]")
    }

    @Throws(Exception::class)
    override fun isVideoFormat(url: String): Boolean = callPy("py.isVideoFormat") {
        engine.invokeBool(h(), "isVideoFormat", JSONArray().put(url).toString())
    }

    @Throws(Exception::class)
    override fun action(action: String): String = callPy("py.action") {
        engine.invokeJson(h(), "action", JSONArray().put(action).toString())
    }

    @Throws(Exception::class)
    override fun proxy(params: Map<String, String>): Array<Any> = callPy("py.proxy") {
        val result = engine.invokeProxy(h(), JSONObject(params).toString())
        val status = (result.getOrNull(0) as? Number)?.toInt() ?: 200
        val mime = result.getOrNull(1) as? String ?: "application/octet-stream"
        val body = result.getOrNull(2)
        @Suppress("UNCHECKED_CAST")
        val headers = result.getOrNull(3) as? Map<String, String>
        val bodyObj: Any = when (body) {
            is java.io.InputStream -> body
            is ByteArray -> ByteArrayInputStream(body)
            is String -> ByteArrayInputStream(body.toByteArray(Charsets.UTF_8))
            null -> ByteArrayInputStream(ByteArray(0))
            else -> throw IllegalArgumentException("Spider proxy body must be text, bytes or InputStream")
        }
        val out = ArrayList<Any>(4)
        out += status
        out += mime
        out += bodyObj
        if (headers != null) out += headers
        out.toTypedArray()
    }

    override fun close() {
        val h = handle
        handle = null
        if (h != null) {
            try {
                engine.destroy(h)
            } catch (_: Exception) {
            }
        }
        try {
            super.close()
        } catch (_: Exception) {
        }
    }
}

/**
 * v1.0.61：py 蜘蛛实例缓存（与 JsSpiderCache 同款语义）。
 * 按 siteKey 缓存一个实例复用，init 失败时 close 实例、不进缓存、原样抛错；
 * release(siteKey) 时 close 并移除。engine 可换（单测用 FakePyEngine）。
 * 调用方（Store.spiderFor 的 py 分支）按此 API 取实例，不再自己 new。
 */
object PySpiderCache {
    @Volatile
    var engine: PyEngine = ChaquopyPyEngine

    private val instances = ConcurrentHashMap<String, PySpider>()
    private val locks = ConcurrentHashMap<String, Any>()
    // release 与创建竞态：代次守卫 + 引用计数延迟关闭（与 JsSpiderCache 同款）。
    private val generations = ConcurrentHashMap<String, Long>()
    private val useRefs = ConcurrentHashMap<PySpider, Int>()
    private val pendingClose = ConcurrentHashMap.newKeySet<PySpider>()

    private fun generationOf(siteKey: String): Long = generations[siteKey] ?: 0L

    private fun isFresh(
        cached: PySpider,
        ctx: Context,
        api: String,
        ext: String?,
        baseUrl: String,
    ): Boolean =
        cached.spiderApi == api &&
            cached.extFingerprint ==
            com.github.catvod.utils.Crypto.sha256((ext ?: "") + "\u0001" + baseUrl) &&
            cached.cachedScriptFingerprint ==
            PySpider.scriptFingerprintFor(api, ext ?: "", baseUrl, ctx)

    /** 取本站的 py 蜘蛛（没有就新建并 init；init 失败时 close 后抛错，不缓存）。 */
    fun spiderFor(ctx: Context, siteKey: String, api: String, ext: String?, baseUrl: String): PySpider {
        instances[siteKey]?.let { cached ->
            if (isFresh(cached, ctx, api, ext, baseUrl)) return cached
            release(siteKey)
        }
        val lock = locks.computeIfAbsent(siteKey) { Any() }
        synchronized(lock) {
            // 双检锁内复查 api/ext 指纹/脚本指纹。
            instances[siteKey]?.let { cached ->
                if (isFresh(cached, ctx, api, ext, baseUrl)) return cached
                releaseLocked(siteKey)
            }
            val generation = generationOf(siteKey)
            val spider = PySpider(api, ext ?: "", baseUrl, engine)
            try {
                spider.prepare(siteKey)
                spider.init(ctx)
            } catch (e: Exception) {
                try {
                    spider.close()
                } catch (_: Exception) {
                }
                throw e
            }
            if (generationOf(siteKey) != generation) {
                try {
                    spider.close()
                } catch (_: Exception) {
                }
                throw IllegalStateException("py 蜘蛛加载期间本站被释放（$siteKey），请重试")
            }
            instances[siteKey] = spider
            return spider
        }
    }

    /** 借用已缓存实例（引用 +1），用完 releaseUse。 */
    fun acquire(siteKey: String): PySpider? {
        // 与 release 同一把站锁：取实例与引用 +1 原子完成，
        // 不会出现 release 已判定无人使用并 close 后才 +1。
        val lock = locks.computeIfAbsent(siteKey) { Any() }
        synchronized(lock) {
            val spider = instances[siteKey] ?: return null
            synchronized(useRefs) { useRefs[spider] = (useRefs[spider] ?: 0) + 1 }
            return spider
        }
    }

    fun releaseUse(spider: PySpider) {
        var toClose = false
        synchronized(useRefs) {
            val refs = (useRefs[spider] ?: 0) - 1
            if (refs <= 0) {
                useRefs.remove(spider)
                toClose = pendingClose.remove(spider)
            } else {
                useRefs[spider] = refs
            }
        }
        if (toClose) {
            try {
                spider.close()
            } catch (_: Exception) {
            }
        }
    }

    /** 释放本站的实例（删源 / 重新导入时调）：close 后从缓存移除。 */
    fun release(siteKey: String) {
        val lock = locks.computeIfAbsent(siteKey) { Any() }
        synchronized(lock) { releaseLocked(siteKey) }
    }

    private fun releaseLocked(siteKey: String) {
        generations[siteKey] = generationOf(siteKey) + 1
        val spider = instances.remove(siteKey) ?: return
        val inUse = synchronized(useRefs) { (useRefs[spider] ?: 0) > 0 }
        if (inUse) {
            pendingClose.add(spider)
            return
        }
        try {
            spider.close()
        } catch (_: Exception) {
        }
    }

    /** 已加载的实例（LocalProxy 的 spiderResolver 用，不新建）。 */
    fun instanceForSite(siteKey: String): Spider? = instances[siteKey]

    /** v1.0.98：全部已加载 py 蜘蛛（见 SpiderJarLoader.allInstances）。 */
    fun allInstances(): List<Spider> = instances.values.toList()
}
