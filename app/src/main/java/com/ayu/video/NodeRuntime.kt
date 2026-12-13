package com.ayu.video

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.Process
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/**
 * v1.0.103 猫爪 Node 运行时。
 *
 * 做法参考成熟项目（逻辑参考、注明来源，不复制代码）：
 * - CatVodOpen：index.js.md5 配置、Basic Auth 导入、bundle 本地服务；
 * - MisaTV：全功能版内置 arm64 Node 启动器与 .so；
 * - nodejs-mobile：Bionic libnode.so + JNI node::Start()。
 *
 * 隔离：bundle 跑在独立 :node 进程（NodeProcessService），崩溃/卡死
 * 只杀该进程，主 App 不受影响；不用 Node 源时不启动、不耗电。
 * 单进程单 bundle：切换 bundle 时重启 :node 进程（与 JSTV 同款取舍）。
 * bundle 自选 9988 起端口，主进程轮询 /check、/config 探活定位。
 */
object NodeRuntime {

    /** 内置 Node 运行时版本（随 App 更新，设置页模块管理展示）。 */
    const val RUNTIME_VERSION = "18.20.4"

    private const val START_TIMEOUT_MS = 30_000L
    private const val PORT_FROM = 9988
    private const val PORT_TO = 10020

    data class Running(
        val bundleId: String,
        val md5: String,
        val baseUrl: String,
        // v1.0.105：上次远程 md5 核对时刻；10 分钟内同 bundle 在跑
        // 直接复用，不再每次站调用前先拉一遍远程 md5 文件拖慢首字。
        val checkedAtMs: Long = 0L,
    )

    private val running = AtomicReference<Running?>(null)
    private val lock = Any()

    fun bundleDir(ctx: Context, bundleId: String): File =
        File(ctx.filesDir, "node/$bundleId").apply { mkdirs() }

    /**
     * 确保 bundle 已下载校验并在跑，返回本地服务 baseUrl。
     * md5 变了才重下 index.js；校验失败如实抛错，不用坏 bundle。
     * configUrl 含账密时 AppHttp 自动 Basic Auth（同站保留跨站剥离），
     * 日志/报错一律脱敏。
     */
    fun ensureRunning(ctx: Context, configUrl: String): Running =
        ensureRunning(ctx, configUrl, forceCheck = false)

    private fun ensureRunning(ctx: Context, configUrl: String, forceCheck: Boolean): Running =
        synchronized(lock) {
        val bundleId = NodeConfig.bundleId(configUrl)
        // v1.0.105 快路径：同 bundle 在跑且 10 分钟内核对过 md5，
        // 探活通就直接用（bundle 更新最迟 10 分钟后下次调用生效）。
        // 检查更新入口 forceCheck 跳过快路径，立即比对远程 md5。
        if (!forceCheck) running.get()?.takeIf {
            it.bundleId == bundleId &&
                System.currentTimeMillis() - it.checkedAtMs < 10 * 60_000L &&
                probe(it.baseUrl)
        }?.let { return@synchronized it }
        val dir = bundleDir(ctx, bundleId)
        val md5Text = AppHttp.getText(configUrl, timeoutMs = 30_000)
        val remoteMd5 = NodeConfig.parseMd5Text(md5Text)
            ?: throw IllegalStateException("Node 配置 md5 文件格式不对：${CrashLog.sanitizeUrlForLog(configUrl)}")
        val bundleFile = File(dir, "index.js")
        val metaFile = File(dir, "meta.json")
        val cachedMd5 = try {
            JSONObject(metaFile.readText()).optString("md5")
        } catch (_: Exception) {
            ""
        }
        if (!bundleFile.exists() || cachedMd5 != remoteMd5 ||
            NodeConfig.md5Hex(bundleFile.readBytes()) != remoteMd5
        ) {
            val bytes = AppHttp.getBytesOrThrow(
                NodeConfig.bundleUrlFromMd5Url(configUrl),
                timeoutMs = 60_000,
                limitBytes = 64 * 1024 * 1024,
            )
            val actual = NodeConfig.md5Hex(bytes)
            if (actual != remoteMd5) {
                throw IllegalStateException("Node bundle md5 校验失败：应为 $remoteMd5，实际 $actual")
            }
            val tmp = File(dir, "index.js.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(bundleFile)) {
                bundleFile.writeBytes(bytes)
                tmp.delete()
            }
            // index.config.js 可选：有则同步，无则忽略（404 不报错）。
            runCatching {
                val cfgMd5Text = AppHttp.getText(NodeConfig.configJsMd5Url(configUrl), timeoutMs = 15_000)
                val cfgMd5 = NodeConfig.parseMd5Text(cfgMd5Text)
                if (cfgMd5 != null) {
                    val cfgBytes = AppHttp.getBytesOrThrow(
                        NodeConfig.bundleUrlFromMd5Url(NodeConfig.configJsMd5Url(configUrl)),
                        timeoutMs = 30_000,
                        limitBytes = 16 * 1024 * 1024,
                    )
                    if (NodeConfig.md5Hex(cfgBytes) == cfgMd5) {
                        File(dir, "index.config.js").writeBytes(cfgBytes)
                    }
                }
            }
            metaFile.writeText(
                JSONObject().put("md5", remoteMd5)
                    .put("updatedAt", System.currentTimeMillis()).toString(),
            )
            // bundle 变了：旧进程必须重启吃新代码。
            stopLocked(ctx)
        }
        running.get()?.takeIf { it.bundleId == bundleId && it.md5 == remoteMd5 && probe(it.baseUrl) }
            ?.let {
                val refreshed = it.copy(checkedAtMs = System.currentTimeMillis())
                running.set(refreshed)
                return@synchronized refreshed
            }
        stopLocked(ctx)
        File(dir, "runner.js").writeText(RUNNER_JS)
        val intent = Intent(ctx, NodeProcessService::class.java)
            .putExtra(NodeProcessService.EXTRA_BUNDLE_DIR, dir.absolutePath)
        ctx.startService(intent)
        val deadline = System.currentTimeMillis() + START_TIMEOUT_MS
        var lastErr = ""
        while (System.currentTimeMillis() < deadline) {
            for (port in PORT_FROM..PORT_TO) {
                val base = "http://127.0.0.1:$port"
                if (probe(base)) {
                    val r = Running(bundleId, remoteMd5, base, System.currentTimeMillis())
                    running.set(r)
                    return@synchronized r
                }
            }
            Thread.sleep(300)
        }
        stopLocked(ctx)
        // v1.0.110 导入失败文案简洁：只给一句真因，不贴堆栈。
        val logTail = runCatching {
            File(dir, "node.log").readLines().lastOrNull { it.isNotBlank() }
                ?.substringBefore(" at ")?.take(120).orEmpty()
        }.getOrDefault("")
        throw IllegalStateException(
            "Node 源启动失败，请重试或换源" +
                if (logTail.isNotEmpty()) "（$logTail）" else lastErr,
        )
    }

    private fun probe(baseUrl: String): Boolean = try {
        val r = AppHttp.get("$baseUrl/check", timeoutMs = 800, allowLocal = true)
        r.code in 200..299
    } catch (_: Exception) {
        try {
            val r = AppHttp.get("$baseUrl/config", timeoutMs = 800, allowLocal = true)
            r.code in 200..299
        } catch (_: Exception) {
            false
        }
    }

    /** 当前 bundle 本地信息（设置页模块管理展示）：md5 + 更新时间。 */
    data class BundleInfo(val md5: String, val updatedAtMs: Long)

    fun bundleInfo(ctx: Context, configUrl: String): BundleInfo {
        val dir = bundleDir(ctx, NodeConfig.bundleId(configUrl))
        val meta = runCatching { JSONObject(File(dir, "meta.json").readText()) }.getOrNull()
        val md5 = meta?.optString("md5").orEmpty()
        val updatedAt = meta?.optLong("updatedAt", 0L) ?: 0L
        val fallback = File(dir, "index.js").takeIf { it.exists() }?.lastModified() ?: 0L
        return BundleInfo(md5, if (updatedAt > 0) updatedAt else fallback)
    }

    /**
     * v1.0.105 检查更新：强制重新取 index.js.md5 比对——变了下载新
     * bundle、校验后重启 :node 进程生效（ensureRunning force 路径）；
     * 没变返回 UP_TO_DATE 不重启。失败如实抛错，调用方展示原因。
     */
    fun checkUpdate(ctx: Context, configUrl: String): NodeConfig.UpdateDecision {
        val local = bundleInfo(ctx, configUrl).md5
        val remoteText = AppHttp.getText(configUrl, timeoutMs = 30_000)
        val remote = NodeConfig.parseMd5Text(remoteText)
            ?: throw IllegalStateException("Node 配置 md5 文件格式不对")
        val decision = NodeConfig.updateDecision(local, remote)
        if (decision != NodeConfig.UpdateDecision.UP_TO_DATE) {
            // 下载校验 + 重启进程吃新 bundle；站表下次导入/打开时刷新。
            ensureRunning(ctx, configUrl, forceCheck = true)
        }
        return decision
    }

    fun stop(ctx: Context) = synchronized(lock) { stopLocked(ctx) }

    /**
     * v1.0.105 常驻口径（用户定）：App 存活期间 :node 进程常驻，
     * 不做短空闲回收——频繁停/重启 bundle（解压、起服务、站 init）
     * 反增开销与等待，成熟项目同款。只在三处停：开关关闭（设置页
     * 立即 stop）、App 退出（进程同死）、长时间后台（30 分钟，
     * 见下）。空闲时 CPU 0%，内存 RES 约 185MB 是 libnode+bundle
     * 常驻占用，不耗电；下次用 Node 站自动拉起。
     */
    private val bgHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var bgStopRunnable: Runnable? = null

    /** App 进后台：30 分钟后仍在后台才停 :node（Handler 延时不唤醒设备）。 */
    fun onAppBackground(ctx: Context) {
        val appCtx = ctx.applicationContext
        bgStopRunnable?.let { bgHandler.removeCallbacks(it) }
        val r = Runnable { stop(appCtx) }
        bgStopRunnable = r
        bgHandler.postDelayed(r, 30 * 60_000L)
    }

    /** App 回前台：取消后台停机计划，继续常驻。 */
    fun onAppForeground() {
        bgStopRunnable?.let { bgHandler.removeCallbacks(it) }
        bgStopRunnable = null
    }

    private fun stopLocked(ctx: Context) {
        running.set(null)
        runCatching { ctx.stopService(Intent(ctx, NodeProcessService::class.java)) }
    }

    /**
     * 宿主 runner（自写，按 bundle 契约）：猫爪 bundle 两代——
     * 旧式自带服务、自启动条件含 argv[1] 以 /index.js 结尾；
     * 新式导出 {start,stop} 不自启动、宿主 require 后调 start()。
     * 先把 argv[1] 改回 index.js 再 require，两代都覆盖；
     * top-level await 的旧式 require 抛错时改 dynamic import。
     * 都起不来就退出进程，主进程探活失败带日志如实报错。
     */
    private const val RUNNER_JS = """
        const path = require('path');
        const http = require('http');
        // v1.0.110 新一代 bundle 宿主契约：fastify serverFactory 与
        // Dart 宿主端口由宿主注入（成熟 Cat 宿主同款），缺了报
        // catServerFactory is not defined。messageToDart 由 bundle
        // 自设，端口 0 时其内部返回 null，profile 可选。
        globalThis.catServerFactory = (handler) => http.createServer(handler);
        globalThis.catDartServerPort = () => 0;
        const hostConfig = { color: [], danmu: {}, sites: { list: [] } };
        const bundle = path.join(__dirname, 'index.js');
        process.argv[1] = bundle;
        (async () => {
          try {
            const m = require(bundle);
            if (m && typeof m.start === 'function') await m.start(hostConfig);
          } catch (e1) {
            try {
              const m = await import('file://' + bundle);
              const start = m.start || (m.default && m.default.start);
              if (typeof start === 'function') await start(hostConfig);
              else if (!String(e1 && e1.message).match(/await|import|export/i)) throw e1;
            } catch (e2) {
              console.error('bundle start failed:', (e2 && e2.stack) || e2);
              process.exit(1);
            }
          }
        })();
    """

    /**
     * Node 服务非 2xx：带状态码与服务端 message，调用方可按码分流
     * （如 homeVod 404 回退 home）。v1.0.105：上游连不上（500+网络错误
     * 形态）文案如实标“站上游连不上”，不误报协议错。
     */
    class NodeHttpException(val code: Int, path: String, val serverMsg: String) :
        IllegalStateException(NodeConfig.nodeErrorMessage(code, path, serverMsg))

    /** GET 调 bundle 本地服务（/config、/check 这类 GET 路由）；非 2xx 如实抛错带服务端原因。 */
    fun call(baseUrl: String, path: String, timeoutMs: Int): String {
        val r = AppHttp.get(baseUrl + path, timeoutMs = timeoutMs, allowLocal = true)
        if (r.code !in 200..299) {
            throw NodeHttpException(r.code, path, NodeConfig.serverErrorMessage(r.text()))
        }
        return r.text()
    }

    /**
     * v1.0.104：站接口一律 POST JSON body。桌面实跑公开 bundle 探明
     * 两代 bundle 都只注册 POST 路由（init/home/category/detail/play/search），
     * v1.0.103 用 GET query 拼必吃 404（真机首测证实）；参数形态见
     * NodeConfig 的 *Body 构造器。
     */
    // v1.0.105：站接口并发限流——单 bundle 单进程，用户连点多站测试/
    // 聚合搜索多 Node 站齐发时，上游连接扎堆互相重置（真机 500
    // socket hang up/ECONNRESET 扎堆）；限 4 路排队，不互相拖死。
    private val callPermits = java.util.concurrent.Semaphore(4)

    fun callAction(baseUrl: String, path: String, jsonBody: String, timeoutMs: Int): String {
        callPermits.acquire()
        try {
            val t0 = System.currentTimeMillis()
            val r = AppHttp.postJson(baseUrl + path, jsonBody, timeoutMs = timeoutMs, allowLocal = true)
            if (r.code in 200..299) return r.text()
            val msg = NodeConfig.serverErrorMessage(r.text())
            // v1.0.105：快速失败的上游重置重试一次；等满超时的不重试。
            if (NodeConfig.shouldRetryNodeCall(r.code, msg, System.currentTimeMillis() - t0)) {
                val r2 = AppHttp.postJson(baseUrl + path, jsonBody, timeoutMs = timeoutMs, allowLocal = true)
                if (r2.code in 200..299) return r2.text()
                throw NodeHttpException(r2.code, path, NodeConfig.serverErrorMessage(r2.text()))
            }
            throw NodeHttpException(r.code, path, msg)
        } finally {
            callPermits.release()
        }
    }
}

/**
 * :node 独立进程宿主。onStartCommand 在子线程调 JNI 启动 libnode
 * 跑 bundle/index.js（工作目录与 NODE_PATH 都指向 bundle 目录，
 * bundle 的 db.json 类缓存落自己目录）。进程被杀即停，不拖主 App。
 */
class NodeProcessService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val dirPath = intent?.getStringExtra(EXTRA_BUNDLE_DIR)
        if (dirPath.isNullOrEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (started.compareAndSet(false, true)) {
            Thread({
                try {
                    NodeBridge.ensureLoaded(this@NodeProcessService)
                    NodeBridge.startNode(dirPath)
                } catch (t: Throwable) {
                    runCatching {
                        File(dirPath, "node.log").appendText("bridge error: ${t.message}\n")
                    }
                }
                // node 退出（bundle 崩溃/正常结束）：整个 :node 进程退出，
                // 主进程探活失败后会按需重启，不留僵尸。
                Process.killProcess(Process.myPid())
            }, "node-main").apply { isDaemon = true }.start()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // 主进程 stopService 后直接结束本进程，确保 bundle 真停。
        Process.killProcess(Process.myPid())
        super.onDestroy()
    }

    companion object {
        const val EXTRA_BUNDLE_DIR = "bundle_dir"
        private val started = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}

/** JNI 桥：libnode_bridge.so 调 libnode.so 的 node::Start()。 */
object NodeBridge {
    @Volatile private var loaded = false

    /**
     * v1.0.107 上游热替换：先 System.load 暂存的 libnode.so（SONAME
     * 命中后桥的 DT_NEEDED 用已加载库），失败删暂存回滚内置版。
     */
    fun ensureLoaded(ctx: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val staged = java.io.File(ctx.filesDir, "modules/node/libnode.so")
            if (staged.exists() && staged.length() > 0) {
                try {
                    System.load(staged.absolutePath)
                } catch (_: Throwable) {
                    staged.delete()
                    java.io.File(ctx.filesDir, "modules/node/version.txt").delete()
                }
            }
            System.loadLibrary("node_bridge")
            loaded = true
        }
    }

    external fun startNode(bundleDir: String): Int
}
