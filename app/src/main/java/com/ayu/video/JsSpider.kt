package com.ayu.video

import android.content.Context
import com.github.catvod.crawler.Spider
import com.github.catvod.net.OkHttp
import com.github.catvod.utils.Crypto
import java.io.File
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * v1.0.15 阶段 4：drpy JS 蜘蛛的 Android 薄包装。
 *
 * 继承 catvod Spider 基类（与 jar 蜘蛛同一接口），内部委托给 JsEngine。
 * 脚本来源：
 * - api 是 drpy://<名>：读 filesDir/imported-drpy/<名>.js（阶段 1
 *   导入时保存的，文件名只留字母数字/下划线/连字符/点）；
 * - api 是远端 .js 地址：先下载到 imported-drpy/ 再跑（25 秒超时、
 *   512KB 上限；已存在则复用，不重下）。
 * CryptoJS 从 assets/js-host/crypto-js.js 读。
 * getItem/setItem 存 filesDir/js-store/<站 key>/store.json（本站名下）。
 */
class JsSpider(
    private val ctx: Context,
    private val api: String,
    private val ext: String = "",
) : Spider() {

    companion object {
        const val REMOTE_JS_TIMEOUT_MS = 25_000L
        const val MAX_REMOTE_JS_BYTES = 512 * 1024L

        /**
         * 缓存文件名（v1.0.43 P1-39）：
         * - 远端 .js：sha256(api) + "_" + 文件名——以前只取 URL 最后一段
         *   文件名，两个不同站的 player.js 会互相投毒（后下的覆盖先下的，
         *   或缓存命中直接用错站的脚本）。
         * - drpy:// 本地脚本：保持原名不动——Store.saveDrpyScript 存本地
         *   脚本时用的就是这个原名，改了它本地站就找不到了。
         */
        fun scriptFileNameFor(api: String): String {
            val raw = when {
                // v1.0.47 P1-5：drpy:// 分支先取最后一段再过滤——写侧
                // saveDrpyScript 存的是最后一段（folder/player.js → player.js），
                // 读侧以前直接过滤整串（/ 被滤掉 → folderplayer.js），嵌套
                // ZIP 里的脚本永远找不到。公式与写侧完全一致。
                api.startsWith("drpy://") -> api.removePrefix("drpy://").substringAfterLast('/')
                api.startsWith("http://") || api.startsWith("https://") ->
                    api.substringAfterLast('/').substringBefore('?').substringBefore('#')
                else -> api
            }
            val safe = raw.filter { it.isLetterOrDigit() || it == '_' || it == '-' || it == '.' }
                .takeIf { it.isNotEmpty() } ?: "drpy"
            val name = if (safe.endsWith(".js")) safe else "$safe.js"
            if (api.startsWith("http://") || api.startsWith("https://")) {
                return "${Crypto.sha256(api)}_$name"
            }
            return name
        }

        /**
         * v1.0.43 P1-39：init 失败时能不能删缓存——只有文件内容确实是
         * 本次下载的才删（比对字节），不删别的站的同名好脚本，也不删
         * 用户以前下好的旧缓存（那份缓存是上次能跑的，不背这次的锅）。
         */
        internal fun isDownloadedCache(file: File, downloadedBytes: ByteArray?): Boolean {
            if (downloadedBytes == null) return false
            return try {
                file.exists() && file.readBytes().contentEquals(downloadedBytes)
            } catch (_: Exception) {
                false
            }
        }

        /**
         * 站目录名：可读前缀 + siteKey 全文 sha256 前 16 位。以前只滤
         * 字符，"a/b" 与 "ab"、"站1" 与 "站2" 会撞同一目录串数据。
         */
        fun safeSiteKey(siteKey: String): String {
            val safe = siteKey.filter { it.isLetterOrDigit() || it == '_' || it == '-' }
                .take(32).ifEmpty { "site" }
            return safe + "-" + Crypto.sha256(siteKey).take(16)
        }

        /**
         * v1052 part2 P1-04：脚本文件指纹（mtime:长度）——JsSpiderCache 据此
         * 判断缓存实例是不是还在跑旧脚本：重导入覆盖同名文件后指纹变了，
         * 下次 spiderFor 即丢弃重建，不用等 Store 侧调 release。
         * 文件不存在返回 null（视为 stale，下次访问重建/报错）。
         */
        fun scriptFingerprintFor(api: String, ctx: Context): String? {
            return try {
                val file = File(File(ctx.filesDir, "imported-drpy"), scriptFileNameFor(api))
                if (!file.exists()) null else "${file.lastModified()}:${file.length()}"
            } catch (_: Exception) {
                null
            }
        }

        /**
         * v1.0.39：远端 .js 是不是像个 drpy 脚本。只拦一种确定的坏内容：
         * 首个非空字符是 '<'（服务器回了 HTML 报错页/首页，却按 .js 存
         * 下来了）。不要求含 "rule"——drpy3 的 export default {...}
         * 顶层对象本身就是规则，未必出现 rule 这个词，硬要求会误杀。
         */
        fun isPlausibleScript(text: String): Boolean {
            val t = text.trimStart()
            return t.isNotEmpty() && !t.startsWith("<")
        }
    }

    private var engine: JsEngine? = null

    /** v1052 part2 P1-04：缓存验鲜用——本实例建起来时用的 api 与脚本指纹。 */
    internal val spiderApi: String get() = api

    /** ext 指纹：缓存键的一部分，ext 变了不命中旧实例。 */
    internal val extFingerprint: String get() = Crypto.sha256(ext)
    internal var cachedScriptFingerprint: String? = null
        private set

    /** v1052 part2 P1-05：引擎是否已因超时毒化（JsSpiderCache 据此丢弃重建）。 */
    val isPoisoned: Boolean get() = engine?.isPoisoned == true

    // v1.0.43 P1-39：本次 init 刚下载的远端脚本缓存（文件 + 内容字节）。
    // init 失败删缓存前凭它校验——只删本次刚下载的，不删别的站的同名
    // 好脚本（缓存文件名已带 sha256(api)，同名投毒已无可能；这里防的是
    // “缓存是以前下好的旧文件，本次只是复用它”的误删）。
    private var downloadedCacheFile: File? = null
    private var downloadedCacheBytes: ByteArray? = null

    // v1.0.47 P1-4：本次 init 复用的旧缓存文件（不是本次下载的）。求值
    // 失败时它也要删掉重下一次——以前只删本次刚下载的，复用的坏缓存
    // 永久投毒、该站永远解析失败。
    private var usedCacheFile: File? = null

    @Throws(Exception::class)
    override fun init(context: Context) {
        // v1.0.47 P1-4：远端脚本求值失败且本次用的是缓存文件时，删缓存
        // 并立即重下一次（initOnce 里重试）；重下回来的仍失败才抛错。
        // 本地 drpy:// 脚本是用户自己的文件，不删不重试。
        try {
            initOnce(context)
        } catch (e: Exception) {
            val isRemote = api.startsWith("http://") || api.startsWith("https://")
            val reused = usedCacheFile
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
        val scriptText = resolveScript()
        // v1052 part2 P1-04：记下本次加载的脚本指纹，供缓存验鲜用。
        cachedScriptFingerprint = scriptFingerprintFor(api, context)
        val cryptoJsText = context.assets.open("js-host/crypto-js.js").bufferedReader(Charsets.UTF_8).use { it.readText() }
        val storeDir = File(context.filesDir, "js-store/${safeSiteKey(siteKey)}")
        // v1.0.72 JS-2/JS-8：Cookie 作用域按脚本来源 host 初值（init 后按
        // rule.host 再更新）；跨文件 import/require 按脚本 URL 相对解析。
        val cookieScopeHost = if (api.startsWith("http://") || api.startsWith("https://")) {
            try {
                URL(api).host
            } catch (_: Exception) {
                ""
            }
        } else {
            ""
        }
        val js = JsEngine(
            siteKey = siteKey,
            scriptText = scriptText,
            cryptoJsText = cryptoJsText,
            httpClient = OkHttp.client(),
            store = FileJsStore(storeDir),
            importResolver = buildImportResolver(context),
            cookieScopeHost = cookieScopeHost,
        )
        // v1.0.39：JS 初始化失败时，远端下载的缓存脚本删掉——坏内容
        // （HTML 报错页、截断文件）下次重下，不再拿坏缓存反复失败；
        // drpy:// 本地导入的脚本是用户自己的文件，不删。
        // v1.0.43 P1-39：删之前校验文件内容确实是本次下载的（见
        // isDownloadedCache）——缓存是复用的旧文件时不删。
        try {
            js.init(ext)
        } catch (e: Exception) {
            if (api.startsWith("http://") || api.startsWith("https://")) {
                val f = downloadedCacheFile
                if (f != null && isDownloadedCache(f, downloadedCacheBytes)) {
                    try {
                        f.delete()
                    } catch (_: Exception) {
                    }
                }
            }
            throw e
        }
        engine = js
    }

    /** 读本地脚本，或下载远端 .js（已存在则复用，但要先验是不是 JS）。
     * v1.0.39：缓存投毒修——以前文件存在就直接用，第一次下到 HTML
     * 报错页也会当脚本存下来，之后开了 JS 也永远解析不了。缓存内容
     * 不是 JS 就删掉重下；重下回来的也不是 JS 就报错、不存盘。 */
    private fun resolveScript(): String {
        val dir = File(ctx.filesDir, "imported-drpy").apply { mkdirs() }
        val fileName = scriptFileNameFor(api)
        val file = File(dir, fileName)
        if (api.startsWith("drpy://")) {
            if (!file.exists()) throw IllegalStateException("drpy 脚本文件不存在：$fileName（请重新导入该站）")
            // v1.0.43 P2-22：本地脚本同样先判大小再读（与远端 512KB 上限一致）。
            if (file.length() > MAX_REMOTE_JS_BYTES) {
                throw IllegalStateException("drpy 脚本 $fileName 太大（超过 512KB），拒绝加载")
            }
            val text = file.readText()
            if (!isPlausibleScript(text)) throw IllegalStateException("drpy 脚本 $fileName 内容不是 JS（可能是导入时存错了内容），请重新导入该站")
            return text
        }
        if (api.startsWith("http://") || api.startsWith("https://")) {
            if (file.exists()) {
                // v1.0.43 P2-22：缓存文件同样先判大小再读；超限的缓存删掉
                // 重下（下载本身有 512KB 上限，超了会报错，不会再存坏缓存）。
                if (file.length() > MAX_REMOTE_JS_BYTES) {
                    try {
                        file.delete()
                    } catch (_: Exception) {
                    }
                } else {
                    val cached = file.readText()
                    // v1.0.47 P1-4：记下本次复用的缓存文件——求值失败时
                    // init() 会删掉它并重下一次，不再拿坏缓存反复失败。
                    if (isPlausibleScript(cached)) {
                        usedCacheFile = file
                        return cached
                    }
                    try {
                        file.delete()
                    } catch (_: Exception) {
                    }
                }
            }
            val bytes = downloadBytes(api)
            val text = String(bytes, Charsets.UTF_8)
            if (!isPlausibleScript(text)) throw IllegalStateException("远端 drpy 脚本不是 JS（服务器返回了非脚本内容）：${CrashLog.sanitizeUrlForLog(api)}")
            file.writeText(text)
            // v1.0.43 P1-39：记下本次刚下载的文件与内容（以实际写入磁盘
            // 的字节为准），供 init 失败时校验。
            downloadedCacheFile = file
            downloadedCacheBytes = text.toByteArray(Charsets.UTF_8)
            return text
        }
        throw IllegalStateException("无法识别的 drpy 脚本地址：${CrashLog.sanitizeUrlForLog(api)}")
    }

    // v1.0.39：远端 .js 改走 AppHttp（与主路径同一套连接池/DNS/DoH），
    // 不再单开 HttpURLConnection；25 秒超时、512KB 上限、非 2xx 抛。
    // v1.0.64：超时/网络错时重试一次（与 .py 下载同一条 downloadWithRetry）。
    // v1.0.68 (4)：主路失败后走 gh-proxy 镜像再试一次（与 .py 同款
    // downloadWithMirrorFallback，通用机制）；两路都失败才报错。
    private fun downloadBytes(url: String): ByteArray {
        // v1.0.72 S10：改走可续传版 downloadWithMirrorFallback
        // （断点续传 + 镜像 fallback；超时/上限与老路一致）。
        return AppHttp.downloadWithMirrorFallback(
            url,
            headers = mapOf("User-Agent" to MacCms.UA),
            timeoutMs = REMOTE_JS_TIMEOUT_MS.toInt(),
            limitBytes = MAX_REMOTE_JS_BYTES.toInt(),
        )
    }

    /**
     * v1.0.72 JS-8：跨文件 import/require 的解析器（按脚本 URL 相对解析）。
     * - 远程 api（http/https）：URL(api, spec) 解析，用与主脚本同款缓存
     *   目录 + 文件名规则（imported-drpy/<sha256(完整URL)>.js），25 秒/
     *   512KB 上限（与 downloadBytes 同款，含 gh-proxy 镜像 fallback），
     *   内容须过 isPlausibleScript；不是 JS 抛错，不静默跳过。
     * - 本地 drpy://：按 imported-drpy 目录下兄弟文件读，canonical 路径
     *   检查防 ../ 逃逸出目录。
     * - 其他形态（api 不是远程也不是 drpy://）返回 null（不支持跨文件，
     *   import/require 照旧抛错）。
     * 内置模块（catvod/net.js/dialog.js/spider.js 等）由 JsHost 的
     * resolveJsImports 直接丢弃，不走到这里。
     */
    private fun buildImportResolver(context: Context): ((String) -> String?)? {
        val dir = File(context.filesDir, "imported-drpy")
        val isRemote = api.startsWith("http://") || api.startsWith("https://")
        val isLocal = api.startsWith("drpy://")
        if (!isRemote && !isLocal) return null
        return { spec ->
            if (isRemote) {
                val resolved = try {
                    URL(URL(api), spec).toString()
                } catch (_: Exception) {
                    throw IllegalArgumentException("import/require 的地址解析失败（相对脚本 ${CrashLog.sanitizeUrlForLog(api)} 解析 $spec）")
                }
                val file = File(dir, scriptFileNameFor(resolved))
                if (file.exists() && file.length() <= MAX_REMOTE_JS_BYTES) {
                    val cached = file.readText()
                    if (isPlausibleScript(cached)) {
                        cached
                    } else {
                        try {
                            file.delete()
                        } catch (_: Exception) {
                        }
                        downloadImport(resolved, file)
                    }
                } else {
                    downloadImport(resolved, file)
                }
            } else {
                val mainFile = File(dir, scriptFileNameFor(api))
                val target = File(mainFile.parentFile, spec).canonicalFile
                if (!target.path.startsWith(dir.canonicalFile.path + File.separator)) {
                    throw IllegalArgumentException("import/require 的路径越出了脚本目录：$spec")
                }
                if (!target.exists()) throw IllegalStateException("import/require 的文件不存在：$spec")
                if (target.length() > MAX_REMOTE_JS_BYTES) {
                    throw IllegalStateException("import/require 的文件太大（超过 512KB）：$spec")
                }
                val text = target.readText()
                if (!isPlausibleScript(text)) throw IllegalStateException("import/require 的文件不是 JS：$spec")
                text
            }
        }
    }

    /** JS-8 远程 import 文件的下载 + 校验 + 存缓存（与 resolveScript 同款规则）。 */
    private fun downloadImport(url: String, file: File): String {
        val bytes = downloadBytes(url)
        val text = String(bytes, Charsets.UTF_8)
        if (!isPlausibleScript(text)) throw IllegalStateException("import/require 下到的不是 JS（服务器返回了非脚本内容）：${CrashLog.sanitizeUrlForLog(url)}")
        file.writeText(text)
        return text
    }

    private fun eng(): JsEngine = engine ?: throw IllegalStateException("JsSpider 未初始化（请先调 init）")

    @Throws(Exception::class)
    override fun homeContent(filter: Boolean): String = eng().homeContent(filter)

    @Throws(Exception::class)
    override fun homeVideoContent(): String = eng().homeVideoContent()

    @Throws(Exception::class)
    override fun categoryContent(tid: String, pg: String, filter: Boolean, extend: HashMap<String, String>): String {
        val page = pg.toIntOrNull() ?: 1
        return eng().categoryContent(tid, page, filter, extend)
    }

    @Throws(Exception::class)
    override fun detailContent(ids: List<String>): String = eng().detailContent(ids)

    @Throws(Exception::class)
    override fun searchContent(key: String, quick: Boolean, pg: String): String {
        val page = pg.toIntOrNull() ?: 1
        return eng().searchContent(key, quick, page)
    }

    @Throws(Exception::class)
    override fun playerContent(flag: String, id: String, vipFlags: List<String>): String =
        eng().playerContent(flag, id, vipFlags)

    /**
     * v1.0.72 JS-1：函数式蜘蛛的 liveContent/action——函数式模式走引擎，
     * drpy 模式走父类默认实现（基类默认返回空串，不抛错）。
     */
    @Throws(Exception::class)
    override fun liveContent(url: String): String {
        val e = engine ?: return super.liveContent(url)
        return if (e.functionalMode) e.liveContent(url) else super.liveContent(url)
    }

    @Throws(Exception::class)
    override fun action(action: String): String {
        val e = engine ?: return super.action(action)
        return if (e.functionalMode) e.action(action) else super.action(action)
    }

    /**
     * v1.0.72 JS-1/JS-4：函数式蜘蛛的 proxy(params)——调脚本 proxy 方法，
     * 返回 [状态码, MIME, body, headers]；drpy 模式走父类默认实现（404）。
     */
    @Throws(Exception::class)
    override fun proxy(params: Map<String, String>): Array<Any> {
        val e = engine ?: return super.proxy(params)
        return e.functionalProxy(params) ?: super.proxy(params)
    }

    /**
     * v1.0.72 JS-4：本站有没有函数式 proxy 方法（LocalProxy 的 do=js
     * 分支据此判断）。drpy 模式的蜘蛛没有 proxy 方法——proxy() 直接走
     * 父类默认实现回 404 空体，照实透传就是静默空回；引擎未建时同样
     * false。函数式蜘蛛没写 proxy 时这里仍为 true，调 proxy() 时引擎
     * 抛“没有实现 proxy”，由代理包成 502 报出去。
     */
    internal val hasFunctionalProxy: Boolean get() = engine?.functionalMode == true

    @Throws(Exception::class)
    override fun manualVideoCheck(): Boolean = engine?.manualVideoCheck() ?: false

    @Throws(Exception::class)
    override fun isVideoFormat(url: String): Boolean = engine?.isVideoFormat(url) ?: false

    override fun close() {
        try {
            engine?.close()
        } catch (_: Exception) {
        }
        engine = null
    }
}

/**
 * v1.0.47 P0-3：JS 蜘蛛实例缓存（与 SpiderJarLoader.instances 同款语义）。
 * 以前每次 spiderFor 都新建 JsSpider + JsEngine（独占一条守护线程 +
 * 一个 QuickJS 运行时），成功路径永不 close()，浏览/搜索/详情每调一次
 * 就泄漏一套；删源时也没有清理入口。现在按 siteKey（source.key）缓存
 * 一个实例复用，init 失败时 close 实例、不进缓存、原样抛错；
 * release(siteKey) 时 close 并移除。
 * 调用方（Store.spiderFor 的 JS 分支）按此 API 取实例，不再自己 new。
 */
object JsSpiderCache {
    private val instances = ConcurrentHashMap<String, JsSpider>()
    private val locks = ConcurrentHashMap<String, Any>()
    // release 与创建竞态：代次守卫 + 引用计数延迟关闭（与
    // SpiderJarLoader 同款安全子集；acquire/releaseUse 配对使用）。
    private val generations = ConcurrentHashMap<String, Long>()
    private val useRefs = ConcurrentHashMap<JsSpider, Int>()
    private val pendingClose = ConcurrentHashMap.newKeySet<JsSpider>()

    private fun generationOf(siteKey: String): Long = generations[siteKey] ?: 0L

    private fun isFresh(cached: JsSpider, ctx: Context, api: String, ext: String?): Boolean =
        cached.spiderApi == api &&
            cached.extFingerprint == Crypto.sha256(ext ?: "") &&
            cached.cachedScriptFingerprint == JsSpider.scriptFingerprintFor(api, ctx) &&
            !cached.isPoisoned

    /** 取本站的 JS 蜘蛛（没有就新建并 init；init 失败时 close 后抛错，不缓存）。 */
    fun spiderFor(ctx: Context, siteKey: String, api: String, ext: String?): JsSpider {
        instances[siteKey]?.let { cached ->
            if (isFresh(cached, ctx, api, ext)) return cached
            release(siteKey)
        }
        val lock = locks.computeIfAbsent(siteKey) { Any() }
        synchronized(lock) {
            // 双检锁内复查 api/ext 指纹/脚本指纹/poisoned：等锁期间
            // 可能已被并发建好（用它）或建好的是旧配置（释放重建）。
            instances[siteKey]?.let { cached ->
                if (isFresh(cached, ctx, api, ext)) return cached
                releaseLocked(siteKey)
            }
            val generation = generationOf(siteKey)
            val spider = JsSpider(ctx, api, ext ?: "")
            try {
                spider.prepare(siteKey)
                spider.init(ctx, ext ?: "")
            } catch (e: Exception) {
                try {
                    spider.close()
                } catch (_: Exception) {
                }
                throw e
            }
            if (generationOf(siteKey) != generation) {
                // 创建期间被 release：不进缓存，关掉并明确报错重试。
                try {
                    spider.close()
                } catch (_: Exception) {
                }
                throw IllegalStateException("JS 蜘蛛加载期间本站被释放（$siteKey），请重试")
            }
            instances[siteKey] = spider
            return spider
        }
    }

    /** 借用已缓存实例（引用 +1），用完 releaseUse；release 时仍被
     * 借用的实例延迟到引用归零才 close。 */
    fun acquire(siteKey: String): JsSpider? {
        // 与 release 同一把站锁：取实例与引用 +1 原子完成，
        // 不会出现 release 已判定无人使用并 close 后才 +1。
        val lock = locks.computeIfAbsent(siteKey) { Any() }
        synchronized(lock) {
            val spider = instances[siteKey] ?: return null
            synchronized(useRefs) { useRefs[spider] = (useRefs[spider] ?: 0) + 1 }
            return spider
        }
    }

    fun releaseUse(spider: JsSpider) {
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

    /** v1.0.72 JS-4：按 siteKey 取已缓存的 JS 蜘蛛实例（只读，不建不
     * init）——LocalProxy 的 /proxy?do=js 按 siteKey 现查实例；本站没
     * 浏览过（实例不在缓存）时返回 null，代理照实 404，不在代理请求里
     * 触发蜘蛛初始化/脚本下载。 */
    fun instanceForSite(siteKey: String): JsSpider? = instances[siteKey]

    /** v1.0.98：全部已加载 JS 蜘蛛（见 SpiderJarLoader.allInstances）。 */
    fun allInstances(): List<Spider> = instances.values.toList()

    /** 释放本站的实例（删源 / 重新导入时调）：close 后从缓存移除。 */
    fun release(siteKey: String) {
        val lock = locks.computeIfAbsent(siteKey) { Any() }
        synchronized(lock) { releaseLocked(siteKey) }
    }

    private fun releaseLocked(siteKey: String) {
        generations[siteKey] = generationOf(siteKey) + 1
        val spider = instances.remove(siteKey) ?: return
        // v1052 part2 P2-27：locks 表里的锁对象永不删除（见旧注释）。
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

    // v1052 part6 A-11：releaseAll() 已删（无调用方；逐站释放走 release(siteKey)）。
}
