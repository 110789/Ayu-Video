package com.ayu.video

import android.os.Bundle
import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.clickable
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.Crossfade
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.em
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateListOf
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration

sealed class Screen {
    object Home : Screen()
    /** v1.0.18：搜索页改成压栈子页（首页顶部搜索栏进，不再是底部 tab；
     * 带返回、返回回首页、不显示底部导航）。 */
    object Search : Screen()
    /** v1.0.12：发现/片库改成直播（用户：“把片库改成直播吧”） */
    object Live : Screen()
    /** v1.0.15 阶段 7：我的页（历史/收藏从设置页搬过来）
     * v1.0.78 第一阶段：底部导航不再引用它（见 App() tab 层），Screen.My
     * 对象本身留着——shouldShowNav / resolveBackAction 的单测还断言它，
     * MyScreen.kt 文件第二阶段才改成最近观看。 */
    object My : Screen()
    /** v1.0.78 第一阶段：FongMi 体系路由——最近观看（FongMi HistoryActivity）、
     * 我的收藏（FongMi KeepActivity）。 */
    object History : Screen()
    object Keep : Screen()
    /** v1.0.78 第一阶段：设置 tab（FongMi SettingFragment，底部导航第三项）。 */
    object Settings : Screen()
    /** v1.0.78 第一阶段：播放设置（FongMi SettingPlayerFragment）。 */
    object PlayerSettings : Screen()
    /** v1.0.78 第一阶段：模块管理（FongMi SettingFragment 的 module 行）。 */
    object Extensions : Screen()
    /** v1.0.78 第一阶段：外观（FongMi SettingFragment 的 size / themeColor 行）。 */
    object Appearance : Screen()
    /** v1.0.78 第一阶段：关于（FongMi SettingFragment 的 version 行）。 */
    object About : Screen()
    /** v1.0.78 第一阶段：源管理入口（FongMi SettingFragment 的 vod / live 行
     * 与点播页站点菜单）。openLive = 直播源板；initialTab = "parses" 时落在解析接口板。 */
    data class Sources(val openLive: Boolean = false, val initialTab: String = "json") : Screen()
    // v1.0.16 P0-4：设置页并进“我的”页，Screen.Settings 已删（底部导航 3 标签）。
    // v1.0.78 第一阶段：设置 tab 恢复（Screen.Settings，见上），“我的”页下线。
    data class Detail(val id: String, val autoPlay: Boolean = false) : Screen()
    data class Player(val id: String, val ep: Int, val startMs: Long = 0L, val directUrl: String = "", val lineIdx: Int = 0, val referer: String = "", val headers: Map<String, String> = emptyMap(), val startPanel: String = "", val startLandscape: Boolean = false) : Screen()
}

/** v1.0.48：底部导航是否显示（纯函数，可单测）——只在三个 tab 页显示，
 * 画中画时一律不画：竖屏直播 tab 按 Home 进小窗时整个 Activity 被缩
 * 进小窗，旧条件只看 tab、不判 PiP，悬浮胶囊导航照旧画在小窗底部、
 * 盖在视频上（横屏全屏是 Screen.Player，showNav 本来就是 false，
 * 所以横屏小窗干净）。 */
/** v1.0.89：是不是常驻 tab 页（纯函数，可单测）——只有 tab 页的
 * 顶部动作（切换源/搜索/添加源等）可以活着；设置子页面等覆盖层
 * 页面顶部除返回外不得有主页动作。 */
internal fun isTabScreen(screen: Screen): Boolean =
    screen is Screen.Home || screen is Screen.Live || screen is Screen.Settings

/**
 * v1.0.89：吞掉全部触摸的隐形阻断层——常驻 tab 层以前只用 alpha=0
 * 隐藏，隐形页的工具栏 clickable 照样接触摸：设置页/播放器设置页
 * 点顶部会误触发点播页的切换源、直播页的导入直播源（真机截图）。
 * Initial pass 先于子项消费，隐形层与被覆盖层都接不到触摸。
 */
private fun Modifier.blockTouches(): Modifier = this.pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) {
            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }
}

internal fun shouldShowNav(screen: Screen, isInPip: Boolean): Boolean =
    // v1.0.78：第三个 tab 从 My 换成 Settings（FongMi 底部导航三项：点播/直播/设置）。
    // Screen.My 仍返回 true——Audit48PipTest / MyBackTest 还断言它，且 My 路由对象
    // 仍在（第二阶段 MyScreen.kt 改成最近观看时再动这里）；它已不可达，不影响界面。
    !isInPip && (screen is Screen.Home || screen is Screen.Live || screen is Screen.My || screen is Screen.Settings)

/**
 * v1.0.33：我的子页的上一级（纯函数，可单测）——现阶段 mySub 的子页
 * 全部是一级（main / sources-list / history / favs / playback /
 * appearance / extensions / about，见 MyScreen.kt），非 main 都回
 * main；未知值也回 main（不卡在陌生子页里）。以后加嵌套子页只改
 * 这一处（例如 "sources-detail" → "sources-list"）。
 */
fun mySubParent(sub: String): String = "main"

/** 返回手势的判定结果（纯函数，可单测）。 */
enum class BackAction { POP_MY_SUB, POP_STACK, NONE }

/**
 * v1.0.33：返回手势先处理 mySub（纯函数，可单测）——根因（用户
 * 2026-12-08 截图反馈：子页里手势滑动直接退出软件，只有左上角
 * 箭头能回）：mySub 是 App 级状态、进子页不压栈，子页里 backStack
 * 是空的，BackHandler(enabled = backStack.isNotEmpty()) 不启用，
 * 手势落到 Activity 默认行为直接退出。修法：
 * - 当前是 My 且 mySub 不是 main → 先回上一级 mySub；
 * - 否则 backStack 非空 → 弹栈；
 * - 否则不处理（手势落到 Activity 默认行为，正常退出）。
 * 左上角箭头的行为不要改（SubPageShell 的 backTo 默认 "main"）。
 * 其他子页审计（同批）：详情/搜索是压栈 Screen、手势走 backStack；
 * 播放器有自己的 BackHandler(enabled = true，画中画逻辑）；子页内
 * 只有弹窗（系统返回本来就能关），没有同样的“状态不在栈里、手势
 * 失效”问题，只修 MainActivity 这一处。
 */
fun resolveBackAction(screenIsMy: Boolean, mySub: String, backStackEmpty: Boolean): BackAction {
    if (screenIsMy && mySub != "main") return BackAction.POP_MY_SUB
    if (!backStackEmpty) return BackAction.POP_STACK
    return BackAction.NONE
}

/**
 * v1.0.114：系统栏恢复判定（纯函数，可单测）——横屏播放页藏系统栏后，
 * 若直接退出播放页（dispose），播放页的 LaunchedEffect(isLandscape)
 * 已取消、show 永远不跑，沉浸状态漏到首页：状态栏被挡、第一次上滑
 * 只唤出系统栏（“再次上滑退出”）、第二次才回桌面。修法：非播放页
 * 且竖屏时由 MainActivity 统一恢复系统栏并把 behavior 复位默认，
 * 第一次手势即正常返回/退出；横屏内嵌详情不抢（播放页自己管）。
 */
fun shouldRestoreSystemBars(screenIsPlayer: Boolean, isLandscape: Boolean): Boolean =
    !screenIsPlayer && !isLandscape

/**
 * v1052 part7 T-01：日志文本里嵌的 URL 脱敏（纯函数，可单测）——把文本里每个
 * http(s) URL 按 CrashLog.sanitizeUrlForLog 去签名参数，只脱敏、不改行为；
 * 不是 URL 的文本原样保留。供 Coil 日志包装与 ExoEngine onError 共用。
 */
internal fun sanitizeUrlsInLogText(text: String): String {
    if (!text.contains("http")) return text
    val urlRe = Regex("https?://[^\\s'\"<>]+")
    return urlRe.replace(text) { m ->
        val raw = m.value
        // 末尾的标点（日志拼接带的 , . ) ] ;）不是 URL 的一部分，先剥掉再脱敏、再拼回。
        val tail = raw.takeLastWhile { it == '.' || it == ',' || it == ')' || it == ']' || it == ';' }
        val core = raw.dropLast(tail.length)
        CrashLog.sanitizeUrlForLog(core) + tail
    }
}

/**
 * v1052 part7 T-01：Coil 日志脱敏包装——DebugLogger 本身不动（开关与级别照旧），
 * 只在消息进 logcat 前把嵌的签名 URL 脱敏。实测依据（Coil 2.7.0 javap 核实）：
 * RealImageLoader.onSuccess 打 "Successful (…) - <完整请求 URL>"、onError 打
 * "Failed - <完整请求 URL> - <异常>"，带 ?token=/sign= 的海报地址会全文进 logcat。
 * throwable 原样透传（其栈轨不含请求 URL，见 HttpException 等常见类型）。
 */
internal class SanitizingCoilLogger(private val delegate: coil.util.Logger) : coil.util.Logger {
    override var level: Int
        get() = delegate.level
        set(value) { delegate.level = value }

    override fun log(tag: String, priority: Int, message: String?, throwable: Throwable?) {
        delegate.log(tag, priority, message?.let { sanitizeUrlsInLogText(it) }, throwable)
    }
}

/**
 * v1052 part7 P2-03：Coil 全局缓存键归一化拦截器——给没显式设键的请求补
 * memoryCacheKey/diskCacheKey（与 Screens.kt 的 normalizedPosterCacheKey
 * 同一条规则：只剥离尺寸参数，鉴权参数保留）。已显式设键的请求（海报卡/
 * 详情头图）原样放过。必须走拦截器：javap 核实 Coil 2.7.0 里磁盘键是
 * options.diskCacheKey ?: 完整 URL，不回退内存键/Keyer，单靠 Keyer 修
 * 不到磁盘键；拦截器在 EngineInterceptor 查缓存之前跑，两键都生效。
 */
internal class PosterCacheKeyInterceptor : coil.intercept.Interceptor {
    override suspend fun intercept(chain: coil.intercept.Interceptor.Chain): coil.request.ImageResult {
        val req = chain.request
        if (req.memoryCacheKey != null && req.diskCacheKey != null) return chain.proceed(req)
        val data = req.data as? String ?: return chain.proceed(req)
        val key = normalizedPosterCacheKey(data)
        val b = req.newBuilder()
        if (req.memoryCacheKey == null) b.memoryCacheKey(key)
        if (req.diskCacheKey == null) b.diskCacheKey(key)
        return chain.proceed(b.build())
    }
}

/**
 * v1052 part7 P2-11：Coil 磁盘缓存记账大小——DiskCache.size 是缓存自身维护的
 * 已用字节数，不走目录 walk；ImageLoader 未建/缓存未建时 0。
 */

/** v1.0.119：海报缓存上限 100MB，超限 Coil DiskCache 按 LRU 自动删旧。 */
internal const val POSTER_CACHE_MAX_BYTES = 100L * 1024 * 1024
internal fun coilDiskCacheSizeBytes(ctx: android.content.Context): Long =
    try { coil.Coil.imageLoader(ctx).diskCache?.size ?: 0L } catch (_: Exception) { 0L }

/**
 * v1052 part7 P2-11：两套磁盘缓存（Coil + Exo）记账大小之和——供 Store.kt 的
 * refreshCacheSize/clearCache 替换全目录 walk 用（Store.kt 不在本片区文件清单，
 * 接线由总负责人做）；Exo 缓存未建（首次建播放器前）时那一份记 0。
 */
internal fun diskCachesSizeBytes(ctx: android.content.Context): Long =
    coilDiskCacheSizeBytes(ctx) + ExoPlayerHolder.cacheSizeBytes()

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // v1.0.72 S7：Response Cache 须在首次访问 AppHttp.client 之前
        // 定 cacheDir（client 是 lazy，建好后改了不生效）；不加这行
        // 10MB 缓存机制存在但永不启用。
        AppHttp.httpCacheDir = cacheDir
        // v1.0.15 阶段 6：WebView 嗅探需要 applicationContext（建隐藏
        // WebView 用）；没设时嗅探直接报“未初始化”，不崩。
        WebViewSniffer.appContext = applicationContext
        BtEngine.appContext = applicationContext
        // v1052 part2 P2-28：App 启动时把本机代理实际端口设进 catvod Proxy，
        // 否则 Proxy.getUrl() 拿不到端口（以前返回 http://127.0.0.1:-1/proxy
        // 坏地址，现在抛错）；同时接 Runtime.setToast，蜘蛛 toast 不再因回调
        // 未设置而空指针/静默丢弃（toast 须发主线程，用 Handler 转发）。
        try { com.github.catvod.Proxy.set(LocalProxy.ensureRunning()) } catch (_: Exception) { }
        com.github.catvod.Runtime.setToast(java.util.function.Consumer { text ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                // v1.0.108：全软件不显示浮层提示，蜘蛛 toast 不再弹出
            }
        })
        // v1.0.72（G）：共享 dialog 通道——蜘蛛要弹窗输入（验证码/账号）时
        // 走 Runtime.dialog → DialogHost.show 弹原生对话框；没装这里时
        // Runtime.dialog 会直接让 future 以 UnsupportedOperationException
        // 完成（见 Runtime.java），蜘蛛看到的是明确原因不是空指针。
        com.github.catvod.Runtime.setDialog(java.util.function.BiFunction { options, callback ->
            DialogHost.show(options, callback)
        })
        // v1.0.7 全面屏去白边：enableEdgeToEdge() 让内容铺到状态栏/导航栏底下，
        // 系统栏透明，不再留白条。注意 Ayu-go 的教训：Window.getInsetsController()
        // 绝不能在 setContentView 之前调（ColorOS 空指针）；enableEdgeToEdge()
        // 是官方安全写法，在 setContent 之前调没问题，内部自己处理 DecorView。
        // 播放页另外不吃 Scaffold 的 padding（见下面 Player 分支），视频铺满全屏。
        try {
            enableEdgeToEdge()
        } catch (_: Exception) {
        }
        // v1.0.4：Coil 全局缓存限额——内存 25%、磁盘 100MB（v1.0.119）；快滑时不重复解码、
        // 不无限涨内存。crossfade 只在单张请求上开 120ms，不在全局开。
        // v1.0.11：豆瓣已移除，doubanio Referer 拦截器随之删除——不再按域名改请求头。
        // v1.0.29 海报回归：图片请求与点播 API 用同一个 Chrome UA
        // （MacCms.UA），不留 okhttp 默认 UA 这个变量；读超时 30 秒与
        // 点播拉取一致（默认 10 秒在大图/慢路上偏紧）。
        // 注意：Coil 2.7.0 没有 coil-network-okhttp 这个 artifact（那是 Coil 3 的），
        // okHttpClient() 是 coil-base 里 ImageLoader.Builder 自带的成员
        // 方法（javap 实测），不用加依赖。海报加载失败用 DebugLogger
        // 写 logcat（URL 可查），不要静默黑块。
        try {
            coil.Coil.setImageLoader(
                coil.ImageLoader.Builder(this)
                    .okHttpClient {
                        // v1.0.38 第 4 件：海报改走 AppHttp 共享单例（newBuilder
                        // 复制连接池/DNS，只加 UA 拦截器；超时以统一单例
                        // 30 秒 ×3 为准，原 15/30/15 秒不再单独设）。海报
                        // host 与 API host 大量重合，合一后海报复用 API
                        // 已建好的连接，不再各付一次 DNS + TCP + TLS。
                        // v1.0.47 P1-1：改走 guardedClient（跟随开 + 网络层
                        // 重定向守卫，每跳复检地址）——以前直接拿 AppHttp.client，
                        // 海报图床 302 跳到内网/本机时 Coil 会替它请求、旧
                        // P0-11 的修法覆盖不到；拦截器按起始地址打守卫标记。
                        // v1.0.69 (D)：评估后不把 v1.0.68 的读体中断重试扩展到
                        // Coil 海报拦截器层——响应体是 Coil 解码时才消费的，
                        // 拦截器返回时体还没读，拦截器里根本看不到读体中断；
                        // 想在拦截器里重试就得把整张图先缓冲进内存再重建响应，
                        // 逐张图的流式加载就没了；而且 OkHttp 自身的
                        // retryOnConnectionFailure(true) 已覆盖连接建立阶段的
                        // 失败，拦截器再按 IOException 重试会把同一类连接失败
                        // 多算一轮、总尝试次数失控。海报失败已有 Referer 三档
                        // 自动重试 + 标题占位兜底，不再叠加这一层。
                        AppHttp.guardedClient.newBuilder()
                            .addInterceptor { chain ->
                                val req = chain.request()
                                val allowLocal = !PageParser.validRemoteUrl(req.url.toString())
                                val b = req.newBuilder()
                                    .header(
                                        AppHttp.REDIRECT_GUARD_HEADER,
                                        if (allowLocal) "local" else "remote",
                                    )
                                // v1.0.77：图地址自带的 @User-Agent= 优先
                                // （TVBox @-后缀同款，见 stripPicUrlSuffixes）——
                                // 只有请求里没有 UA 时才补默认 Chrome UA；
                                // 以前无条件 header() 会把显式 UA 覆盖掉。
                                if (req.header("User-Agent") == null) {
                                    b.header("User-Agent", MacCms.UA)
                                }
                                chain.proceed(b.build())
                            }
                            .build()
                    }
                    .components { add(PosterCacheKeyInterceptor()) }
                    // v1052 part7 T-01：DebugLogger 开关本身不动，仍打完整调试日志；
                    // 只包一层 SanitizingCoilLogger，消息进 logcat 前先脱敏签名 URL。
                    .logger(SanitizingCoilLogger(coil.util.DebugLogger()))
                    .memoryCache {
                        coil.memory.MemoryCache.Builder(this)
                            .maxSizePercent(0.25).build()
                    }
                    .diskCache {
                        coil.disk.DiskCache.Builder()
                            .directory(cacheDir.resolve("coil"))
                            .maxSizeBytes(POSTER_CACHE_MAX_BYTES).build()
                    }
                    .crossfade(false)
                    .build(),
            )
        } catch (_: Exception) {
        }
        // v1052 part7 P1-03：Repo.init 不再在主线程同步跑完才 setContent——
        // 启动链的磁盘读 + JSON 解析改到 IO 线程做（见 Boot）；首帧先出
        // 启动画面，初始化完成且 0.8 秒动画播完后才进主界面。
        AppSettings.init(applicationContext)
        // v1.0.27：崩溃现场记录——接管未捕获异常处理器，闪退瞬间把堆栈
        // 写进 filesDir（见 CrashLog），下次打开在“我的 → 关于”能
        // 看到摘要；App 照常闪退，只是多了现场记录。
        CrashLog.install(applicationContext)
        setContent { Boot() }
    }

    // v1.0.47 R3：onStop 孤儿清理——Activity 停止时若共享引擎已无主且心跳过期，
    // 直接释放（releaseIfOrphaned 内判：有主/心跳未过期都不动）；画中画期间
    // Activity 不走 onStop，仍加显式守卫，绝不在 PiP 里触发。
    override fun onStart() {
        super.onStart()
        // v1.0.105：回前台取消 Node 后台停机计划（常驻口径）。
        try { NodeRuntime.onAppForeground() } catch (_: Exception) {}
    }

    override fun onStop() {
        super.onStop()
        // v1.0.105：进后台 30 分钟后才停 :node 进程；短切后台不回收，
        // 避免频繁重启 bundle 反增开销。
        if (!isInPictureInPictureMode) {
            try { NodeRuntime.onAppBackground(applicationContext) } catch (_: Exception) {}
        }
        // v1052 part7 D-1：判定接回 EmbeddedPlayer.shouldRunOrphanCleanupOnStop，删内联重复实现（与 !isInPictureInPictureMode 同值）。
        if (shouldRunOrphanCleanupOnStop(isInPictureInPictureMode)) {
            try { SharedEngineHolder.releaseIfOrphaned() } catch (_: Exception) {}
            // v1.0.47 P1-8：停止时把节流窗口内的历史断点落盘；v1052 part7
            // P1-01：flushHistory 已去掉 runBlocking + 同步 commit，改为
            // apply()（内存态同步更新、落盘异步，不再堵 onStop 主线程；
            // 进程被杀丢的只是节流窗口内 ≤10 秒的增量）。
            // v1.0.47 播放器 P2-12：共享引擎无主时顺手释放闲置
            // 的 ExoPlayer（currentEngine != null 时是 no-op，不打断播放）。
            try { Repo.flushHistory() } catch (_: Exception) {}
            try { ExoPlayerHolder.releaseIfIdle() } catch (_: Exception) {}
        }
    }

    // v1.0.27：按 Home 时播放页进画中画（PlayerScreen 挂载时把入口登
    // 记在 PipController.onLeaveHint；不在播放页时为 null，不做任何事）。
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        try { PipController.onLeaveHint?.invoke() } catch (_: Exception) {}
    }
}

/**
 * v1052 启动动画（用户已批准，不进审计范围）+ part7 P1-03：
 * - Repo.init 在 IO 线程做（磁盘读 + JSON 解析不再堵主线程首帧）；
 * - 启动画面先显示，主界面在“初始化完成且 0.8 秒动画播完”后才出现：
 *   启动画面不阻塞初始化（初始化在后台跑），初始化完成也不瞬间闪掉
 *   动画（未满 0.8 秒就补足等待）。
 * - v1.0.78 第一阶段：启动画面改成 FongMi 式——整底固定 #141218
 *   （FongMi splash_background，不跟深浅），中央只有 “Ayu”，浅蓝
 *   #6FB3FF → 白渐变字、64sp 系统粗体，淡入 + 轻微放大（0.96→1，
 *   0.8 秒）。品牌只出现在这里：首页工具栏标题改放当前页名“点播”，
 *   不再放应用名。旧的两套深浅底（浅 #F6F6F8 / 深 #0B1D3A→#05070D）
 *   与深蓝→紫字渐变随之删除。
 * - v1.0.82 液态玻璃（预览第 1 屏）：启动底改整页蓝紫渐变 + 三团光晕，
 *   中央一张玻璃卡（28dp 圆角）装品牌字——“Ayu” 54sp、强调色 →
 *   #B06BFF 渐变字，下方“全能影视”15sp、字距 0.35em，再加三点
 *   加载圆点；淡入 + 轻微放大 0.8 秒不动。#141218 整底随之删除。
 * - v1.0.83：中央玻璃卡去掉（用户 2026-12-11：开屏 Ayu 不要方框），
 *   品牌字与加载圆点直接放底上；浅色整页底同时改纯白（见 Glass.kt）。
 * - v1.0.70：退出不再硬切——ready 翻转时用 Crossfade（250ms）让启动画面
 *   淡出、主页淡入；Ayu 本身的 0.8 秒淡入放大动画不动。硬切时启动画面底
 *   （浅 #F6F6F8 / 深 #0B1D3A→#05070D 渐变）与主页底色不同，切换那一帧
 *   就是一闪；淡入淡出过渡期间启动画面仍盖着，App 冷挂载的首帧就算慢
 *   也不会露出一帧窗口底色。初始化慢时（>800ms）Ayu 播完动画后仍静止
 *   等 ready（初始化必须完成），那段静止保留，只修退出这一刀。
 */
@Composable
private fun Boot() {
    var ready by remember { mutableStateOf(false) }
    val appCtx = LocalContext.current.applicationContext
    LaunchedEffect(Unit) {
        val startMs = SystemClock.elapsedRealtime()
        withContext(Dispatchers.IO) {
            try { Repo.init(appCtx) } catch (_: Exception) {}
        }
        val elapsed = SystemClock.elapsedRealtime() - startMs
        if (elapsed < 800L) delay(800L - elapsed)
        ready = true
    }
    Crossfade(targetState = ready, animationSpec = tween(250)) { isReady ->
        if (isReady) App() else SplashScreen()
    }
}

@Composable
private fun SplashScreen() {
    val alpha = remember { Animatable(0f) }
    val scale = remember { Animatable(0.96f) }
    LaunchedEffect(Unit) {
        launch { alpha.animateTo(1f, tween(800)) }
        launch { scale.animateTo(1f, tween(800)) }
    }
    // v1.0.82：液态玻璃启动（预览第 1 屏）——整页渐变底 + 三团光晕，
    // 中央玻璃卡（28dp 圆角）装品牌字；#141218 整底已删。
    // v1.0.83：中央玻璃卡去掉（用户 2026-12-11：开屏 Ayu 不要方框）——
    // “Ayu”渐变字 + “全能影视”副标题 + 三点加载圆点直接放底上，动画不动。
    val dark = resolveIsDark()
    val accent = if (dark) DarkPrimary else LightPrimary
    val textBrush = Brush.linearGradient(listOf(accent, FongMiSplashBrandEnd))
    // 加载圆点：三点依次脉冲（预览 .dots 同款）。
    val dotsTransition = rememberInfiniteTransition(label = "splashDots")
    val dotAlphas = listOf(0, 1, 2).map { i ->
        dotsTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1200, delayMillis = i * 200),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "splashDot$i",
        )
    }
    Box(
        Modifier.fillMaxSize().liquidGlassPageBackground(dark),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer {
                this.alpha = alpha.value
                scaleX = scale.value
                scaleY = scale.value
            },
        ) {
            Text(
                "Ayu",
                style = TextStyle(brush = textBrush, fontSize = 54.sp, fontWeight = FontWeight.ExtraBold),
            )
            Text(
                "全能影视",
                fontSize = 15.sp,
                color = LocalGlass.current.sub,
                letterSpacing = 0.35.em,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 6.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier.padding(top = 18.dp),
            ) {
                dotAlphas.forEach { dotAlpha ->
                    Box(
                        Modifier.size(7.dp).alpha(dotAlpha.value)
                            .clip(CircleShape)
                            .background(accent),
                    )
                }
            }
        }
    }
}

@Composable
fun App() {
    var screen by remember { mutableStateOf<Screen>(Screen.Home) }
    // v1.0.8 真返回栈（后进先出）：v1.0.7 只有一个 screen 状态、没有栈，
    // Detail 的 onBack 写死回 Home，所以从发现/搜索/设置历史点进详情，
    // 返回却回首页。修法：进详情/播放先把当前屏压栈，返回弹栈回上一层；
    // 点底部导航切 tab 时清空栈；播放页内换集直接替换当前屏，不压栈。
    val backStack = remember { mutableStateListOf<Screen>() }
    fun navigateTo(target: Screen) {
        if (target == screen) return
        backStack.add(screen)
        screen = target
    }
    // v1.0.16 P0-4：“我的”页子页（main / sources-list）提升到 App 级——
    // 首页/直播的“去视频源导入”要直接打开“我的 > 视频源”（sub="sources-list"），
    // 子页状态留在 MyScreen 内部就做不到。原 settingsSub 改名 mySub。
    // v1.0.32：“片源与配置”中间页已删，旧的 sub="sources" 不再有页面接，
    // 统一走 sources-list。
    var mySub by remember { mutableStateOf("main") }
    // v1.0.81：首页顶部切源弹窗开关——点标题位只弹切源框（SourceSwitchDialog），
    // 不进源管理页；切源后标题位与列表由 Repo.displaySourceApi / loadBrowse
    // 跟着变。源设置仍从设置页“点播配置”进。
    var showSourceSwitch by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    // v1.0.78：点播页工具栏“连接”提示用的应用上下文（组合时取，点按时用；
    // 不能在点按回调里再调 LocalContext.current，组合外没有 CompositionLocal）。
    val appContext = LocalContext.current.applicationContext
    // v1.0.43 P0-1：播放页入口的解析态——查到真实 Video 才进播放页；
    // 解析中显示“正在打开…”、仍查不到显示失效空态并拒绝进播放页，
    // 绝不回退演示片（以前这里直接 Repo.videoById(s.id)，查不到就播星河长明）。
    var playerVideo by remember { mutableStateOf<Video?>(null) }
    var playerVideoId by remember { mutableStateOf("") }
    var playerResolving by remember { mutableStateOf(false) }
    var playerMissing by remember { mutableStateOf(false) }
    // v1.0.18：底部 tab 切换节流（TabSwitchThrottle，150ms）——快速连点
    // 只响应第一次，150ms 后的一次点按（连点中的最后一次）正常执行；
    // 点已选中的 tab 回顶部沿用现有做法。
    val tabThrottle = remember { TabSwitchThrottle() }
    fun goTab(target: Screen) {
        // v1.0.43 P2-10：同 tab 回顶分支移到节流判断之前——回顶是幂等
        // 滚动，不需要节流；以前先节流，150ms 内双击已选 tab 回顶被吞。
        if (target == screen) {
            scope.launch {
                when (target) {
                    is Screen.Home -> ScrollMemory.homeListState.scrollToTopSafe()
                    is Screen.Live -> ScrollMemory.liveListState.scrollToTopSafe()
                    // v1.0.78：我的 tab 已撤（Screen.My 不再是 tab），同 tab 回顶
                    // 只剩点播/直播；设置 tab 没有可回顶的列表，这里不做任何事。
                    is Screen.Settings -> {}
                    else -> {}
                }
            }
            return
        }
        if (!tabThrottle.trySwitch()) return
        backStack.clear()
        // v1.0.47 R4：切走直播 tab 时丢弃待恢复的直播地址——全屏返回后立刻切 tab
        // 时 takeLiveRestore 永远不跑，标志粘住会让之后每次退出都误判 RETAIN。
        // 只在“离开直播 tab”时清，其他 tab 切换不动它。
        // v1052 part7 D-1：判定接回 EmbeddedPlayer.shouldClearLiveRestoreOnTabLeave，删内联重复实现。
        if (shouldClearLiveRestoreOnTabLeave(screen is Screen.Live, target is Screen.Live)) SharedEngineHolder.clearLiveRestore()
        screen = target
    }
    // v1.0.80：点播页工具栏“重置”随 ⋮ 菜单一起删（只剩自动触发，源/分类
    // 变时 HomeScreen.resetHomeList 自己调）；MainActivity 的这份
    // resetHomeList 只被菜单调，不留死代码。
    // v1.0.78 第一阶段：解析片入口（从 MyScreen 的 onPlayUrl 原样搬过来，
    // MyScreen 不再挂载后由源管理页共用）——解析 id 用新形态
    // "parse-<stableHash16(url)>"，进详情页内嵌播（autoPlay），不直达播放页。
    fun openParseUrl(title: String, url: String) {
        val v = Video(
            id = stableParseVideoId(url), title = title,
            category = "解析", type = "解析", year = 2026,
            region = "", genre = "", rating = 0f, status = "",
            badge = "", episodes = 1, desc = url, hot = 0,
            c1 = 0xFF2B4C7E, c2 = 0xFF6A8FC2, playPage = url,
        )
        Repo.setTempVideo(v)
        navigateTo(Screen.Detail(v.id, autoPlay = true))
    }
    // v1.0.33：返回手势先处理 mySub（见 resolveBackAction）——子页里
    // 手势回上一级 mySub，mySub 已是 main 时再弹 backStack。
    fun popBack(): Boolean {
        return when (resolveBackAction(screen is Screen.My, mySub, backStack.isEmpty())) {
            BackAction.POP_MY_SUB -> {
                mySub = mySubParent(mySub)
                true
            }
            BackAction.POP_STACK -> {
                screen = backStack.removeAt(backStack.lastIndex)
                true
            }
            BackAction.NONE -> false
        }
    }
    // v1.0.15 阶段 2：主题走 Theme.kt（固定色板 / 动态取色 / 跟随系统），
    // 设置改完立即生效，不重启。状态栏/导航栏图标颜色随主题切（深色底用
    // 浅图标，浅色底用深图标）；播放页沉浸式由 PlayerScreen 自己管。
    val dark = resolveIsDark()
    val view = LocalView.current
    val isLandscapeNow = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    SideEffect {
        try {
            val window = (view.context as Activity).window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
                // v1.0.114：非播放页竖屏统一恢复系统栏（见
                // shouldRestoreSystemBars），behavior 复位默认，
                // 不吞第一次返回/上滑手势。
                if (shouldRestoreSystemBars(screen is Screen.Player, isLandscapeNow)) {
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                    show(WindowInsetsCompat.Type.systemBars())
                }
            }
        } catch (_: Exception) {
        }
    }
    // v1.0.15 阶段 7：界面缩放（我的 → 外观 → 界面缩放 100%/110%/120%）：
    // 通过 LocalDensity 的 fontScale 放大/缩小全 App 的 sp 文字（dp
    // 布局尺寸不动，只动文字，图标与间距不跟着乱）。改完立即生效。
    val uiScale by AppSettings.uiScale.collectAsState()
    val baseDensity = LocalDensity.current
    CompositionLocalProvider(
        LocalAppColors provides appSemanticColors(dark),
        LocalGlass provides appGlassPalette(dark),
        // v1.0.78 第一阶段：FongMi token（见 Theme.kt）按深浅提供。
        LocalFongMi provides fongMiPalette(dark),
    ) {
    CompositionLocalProvider(
        LocalDensity provides Density(baseDensity.density, fontScale = baseDensity.fontScale * uiScale),
    ) {
    MaterialTheme(colorScheme = videoColorScheme()) {
        BackHandler(enabled = resolveBackAction(screen is Screen.My, mySub, backStack.isEmpty()) != BackAction.NONE) { popBack() }
        // v1.0.67：验证提示对话框——某站撞上验证页、后台 WebView 没过掉时，
        // ChallengeVerifier 把 prompt 置上，弹内置浏览器给用户点一下确认；
        // 通过后轮询看到 clearance 即自动继续并关框（Dialog 自带窗口层级，
        // 放在 Scaffold 之前组合也不影响遮盖）。
        val verifyPrompt by ChallengeVerifier.prompt.collectAsState()
        verifyPrompt?.let { ChallengeVerifyDialog(it) }
        // v1.0.72（G）：蜘蛛弹窗——DialogHost 把 prompt 置上，弹原生对话
        // 框给用户输入/选择；结果经 DialogHost 回传给蜘蛛线程。
        val dialogPrompt by DialogHost.prompt.collectAsState()
        dialogPrompt?.let { SpiderDialogPrompt(it) }
        // v1.0.48：底部导航再加画中画门（见 shouldShowNav）——竖屏直播
        // tab 进小窗时导航胶囊不再盖在视频上。
        val showNav = shouldShowNav(screen, PipController.isInPip)
        Scaffold(
            bottomBar = {
                if (showNav) {
                    // v1.0.78 第一阶段：底部导航改成 FongMi 式（activity_home.xml）——
                    // 56dp 高、透明底、elevation 0、无文字、只有图标；三项：点播/直播/设置
                    // （menu_nav.xml）。选中图标走主色、未选走 LocalFongMi
                    // navIconUnselected（FongMi selector_nav 未选态是白；浅色主题下
                    // 白图标在浅底上看不见，改走文字色 60%，见 UI_SPEC_FONGMI.md §8）。
                    // 旧的悬浮玻璃胶囊 + 滑动选中 pill（SlidingPillBox）整段删除；
                    // SlidingPillBox 函数本身留在 Screens.kt 不动（第二阶段再清）。
                    FongMiBottomNav(
                        screen = screen,
                        onTab = { goTab(it) },
                    )
                    }
            }
        ) { pad ->
            // v1.0.82：内容区是整页液态玻璃底（蓝紫纵向渐变 + 三团光晕，
            // 静态画一次）；旧的 scheme.background 纯色底已删，
            // background 色只当兜底（窗口底色见 setContent 处）。
            Box(Modifier.fillMaxSize().liquidGlassPageBackground(dark)) {
                val m = Modifier.padding(pad)
                // v1.0.18：三个 tab 常驻组合不销毁——tab 层一直组合，Detail /
                // Player / Search 覆盖在它之上。根因见 NOTES.md §11：以前
                // when(screen) 每次切 tab 都把离场 tab 整个销毁，切回重组
                // 全部可见项 + 海报重请求 + 收集器重启，快速连点就堆起来
                // 卡死。现在切 tab 只是改可见性，不重组、不重拉、不重启
                // 收集器。key(tab) 固定组合身份；显示中的 tab 正常绘制、
                // 排在最上，其余 tab 透明度 0 排在下面（全屏盖住，接不到触摸）。
                // v1.0.89：覆盖层页面（详情/搜索/设置子页面等）显示时，
                // 整个 tab 层阻断触摸——覆盖层顶部没有 clickable 的
                // 区域不再漏给下面隐形/被盖住的 tab 页工具栏。
                Box(
                    m.fillMaxSize()
                        .then(if (isTabScreen(screen)) Modifier else Modifier.blockTouches()),
                ) {
                    // v1.0.78：三个 tab 改成 FongMi 式（HomeActivity）：点播 / 直播 / 设置。
                    // 我的页下线（MyScreen.kt 第二阶段改成最近观看），tab 层不再组合它。
                    val tabs = listOf(Screen.Home, Screen.Live, Screen.Settings)
                    val orderedTabs = tabs.sortedBy { it == screen }
                    orderedTabs.forEach { tab ->
                        key(tab) {
                            Box(
                                Modifier.fillMaxSize()
                                    .alpha(if (tab == screen) 1f else 0f)
                                    // v1.0.89：隐形 tab 不接触摸、不进无障碍树。
                                    .then(
                                        if (tab == screen) Modifier
                                        else Modifier.blockTouches().clearAndSetSemantics {},
                                    ),
                            ) {
                                when (tab) {
                                    is Screen.Home -> Column(Modifier.fillMaxSize()) {
                                        // v1.0.78：点播页工具栏（FongMi fragment_vod.xml
                                        // toolbar + menu_vod）——标题放当前页名“点播”
                                        // 不放应用名；右侧菜单见 VodToolbar。首页原有的
                                        // 顶部搜索栏仍在下面（第二阶段 HomeScreen 按
                                        // FongMi 版式重做时再处理，见 UI_SPEC_FONGMI.md）。
                                        VodToolbar(
                                            onSearch = { navigateTo(Screen.Search) },
                                            onKeep = { navigateTo(Screen.Keep) },
                                            onHistory = { navigateTo(Screen.History) },
                                            // v1.0.81：点标题位只弹切源框，不进源
                                            // 管理页（用户 2026-12-11）。
                                            onSite = { showSourceSwitch = true },
                                        )
                                        HomeScreen(
                                            Modifier.weight(1f),
                                            onOpen = { navigateTo(Screen.Detail(it)) },
                                            onOpenSearch = { navigateTo(Screen.Search) },
                                            // v1052 part4 P2-05：首页无源时“去添加视频源”入口。
                                            // v1.0.78：改走源管理页（Screen.Sources），
                                            // 不再进“我的 > 视频源”。
                                            onOpenSources = { navigateTo(Screen.Sources()) },
                                        )
                                    }
                                    is Screen.Live -> LiveScreen(
                                        Modifier,
                                        // v1.0.43 P2-2：EPG ticker 与拉取只在直播 tab
                                        // 可见时运行（tab 常驻组合，不可见时不耗电）。
                                        visible = tab == screen,
                                        onOpenChannel = { ch, target ->
                                            val v = Repo.liveVideo(ch)
                                            Repo.saveLastLiveChannel(ch)
                                            // v1.0.48 修 1：url/headers 用小窗当时
                                            // 正在播的 PlayTarget（tryNextLiveSameName
                                            // 换台后 inlineChannel 还是旧频道，旧签
                                            // 名单传频道会按旧地址建 key、失配新建
                                            // 引擎真重缓冲，见 NOTES §41 真因 1）；
                                            // target 为空才回退用频道自身的；频道 id
                                            // 仍按 ch 算。headers 即使是 emptyMap
                                            // 也照用（那就是内嵌引擎 key 里的一份）。
                                            val url = target?.url?.takeIf { it.isNotEmpty() } ?: ch.url
                                            val headers = target?.headers ?: ch.headers
                                            // v1.0.29 P1：频道自带的请求头（#EXTVLCOPT/配置 headers）带进播放页。
                                            // v1.0.46：这是直播小窗全屏按钮的唯一调用方
                                            // （频道卡点按只走小窗 playInline）——一键直达
                                            // 横屏（startLandscape=true），不要先落竖屏播放页；
                                            // 武装交接，小窗退出时保留共享引擎、不释放。
                                            SharedEngineHolder.armHandover(url, isLive = true)
                                            // v1.0.47 P0-1 配套：直播全屏入口无条件记恢复——“回小窗复用”有显式的
                                            // restorePending 可依，不再依赖已删的粘性接管标志。
                                            SharedEngineHolder.noteLiveRestore(url)
                                            navigateTo(Screen.Player(v.id, 1, 0L, url, headers = headers, startLandscape = true))
                                        },
                                    )
                                    is Screen.Settings -> FongMiSettingsContent(
                                        Modifier,
                                        navigateTo = { navigateTo(it) },
                                    )
                                    else -> {}
                                }
                            }
                        }
                    }
                }
                // v1.0.81：首页顶部切源弹窗（盖在 tab 层之上；点外面/取消
                // 收起，点一个源即切过去，不进源管理页）。
                if (showSourceSwitch) {
                    SourceSwitchDialog(onDismiss = { showSourceSwitch = false })
                }
                // 覆盖层：详情 / 播放 / 搜索（不常驻；播放器有 MediaPlayer
                // 生命周期，不许常驻）。搜索页 v1.0.18 起是压栈子页（带返回、
                // 不显示底部导航），不再是 tab。
                when (val s = screen) {
                // v1.0.86：搜索页左上角不再画返回箭头；退出仍走上方
                // BackHandler（系统返回键/手势 popBack），不靠页面按钮。
                is Screen.Search -> SearchScreen(m,
                    onOpen = { navigateTo(Screen.Detail(it)) })
                // v1.0.78 第一阶段：FongMi 体系压栈页——最近观看 / 我的收藏
                // 复用 MyScreen.kt 现成的 HistorySubPage / FavsSubPage（函数
                // 本身不动；返回箭头原来回 "main"，这里改走 popBack() 弹栈。
                // 标题仍是旧文案“观看历史”/“我的收藏”，第二阶段按 FongMi
                // 改成“最近观看”/“我的收藏”并补同步菜单，见 UI_SPEC_FONGMI.md）。
                is Screen.History -> HistorySubPage(m, onSubChange = { popBack() }, onOpenDetail = { navigateTo(Screen.Detail(it)) })
                is Screen.Keep -> FavsSubPage(m, onSubChange = { popBack() }, onOpenDetail = { navigateTo(Screen.Detail(it)) })
                // v1.0.78 第一阶段：播放设置 / 模块管理 / 外观 / 关于——复用
                // SettingsScreens.kt 现成的细分页（函数本身不动），只套一个
                // SubPageShell 当标题 + 返回（MyScreen.kt 的外壳，本身不动）。
                // v1.0.94：所有子页面顶栏统一无框（plainTopBar）。
                is Screen.PlayerSettings -> SubPageShell(m, "播放器设置", onSubChange = { popBack() }) { PlaybackSettings() }
                is Screen.Extensions -> SubPageShell(m, "模块管理", onSubChange = { popBack() }) { ExtensionsSettings() }
                is Screen.Appearance -> SubPageShell(m, "外观", onSubChange = { popBack() }) { AppearanceSettings() }
                is Screen.About -> SubPageShell(m, "关于", onSubChange = { popBack() }) { AboutSettings() }
                // v1.0.78 第一阶段：源管理入口——复用 MyScreen.kt 的 SourcesListPage
                // （函数本身不动；返回改走 popBack()）。解析片点按走 openParseUrl。
                is Screen.Sources -> SourcesListPage(m, onSubChange = { popBack() }, onPlayUrl = { title, url -> openParseUrl(title, url) }, openLive = s.openLive, initialTab = s.initialTab)
                is Screen.Detail -> DetailScreen(m, s.id,
                    autoPlay = s.autoPlay,
                    onBack = { popBack() },
                    onOpenDetail = { navigateTo(Screen.Detail(it)) },
                    onPlay = { id, ep, url, lineIdx, referer, headers, openCast, startLandscape ->
                        // v1.0.9 第 7 点第 6 条：断点续播——同一集才从上次位置继续；
                        // 不同集或已看到结尾（剩不到 10 秒）都从头播。
                        // v1.0.15 阶段 3：“记住进度”关了就不续播（从头播）。
                        // v1.0.37：详情页投屏按钮点进来（openCast）时进页即打开
                        // 投屏面板（startPanel = "cast"）。
                        // v1.0.45：内嵌点全屏进来（startLandscape）时进页即转横屏；
                        // 内嵌点全屏前已把当前位置写进 history，这里读到的
                        // startMs 就是该位置（同一条直链，不重新解析）。
                        val h = Repo.history[id]
                        // v1.0.118：只认已核验断点；旧未核验断点等播放器
                        // 拿到真实时长核对后再 seek（legacyResumeSeekMs）。
                        val startMs = resumeStartMs(
                            h?.posMs ?: 0L, h?.durMs ?: 0L, h?.ep ?: -1, ep,
                            AppSettings.playRememberProgress.value,
                            h?.identityVerified == true,
                        )
                        navigateTo(Screen.Player(id, ep, startMs, url, lineIdx, referer, headers, startPanel = if (openCast) "cast" else "", startLandscape = startLandscape))
                    })
                is Screen.Player -> {
                    // v1.0.43 P0-1：播放页入口先解析真实 Video——内存/列表/
                    // 演示片里查得到直接用，查不到调 W1 的 Repo.resolveVideoById
                    //（IO 线程）按 id 形态拉详情注册 tempVideos，仍查不到
                    // 显示失效空态并拒绝进播放页，绝不回退演示片。
                    // 旧形态 web/live/parse id 无法从 key 还原地址，直接失效。
                    val cachedPlayerVideo = Repo.videoByIdOrNull(s.id)
                    LaunchedEffect(s.id) {
                        if (cachedPlayerVideo != null) {
                            playerVideo = cachedPlayerVideo
                            playerVideoId = s.id
                            playerMissing = false
                            playerResolving = false
                            return@LaunchedEffect
                        }
                        if (isLegacyUnplayableId(s.id)) {
                            playerVideo = null
                            playerVideoId = ""
                            playerMissing = true
                            playerResolving = false
                            return@LaunchedEffect
                        }
                        playerResolving = true
                        playerMissing = false
                        playerVideo = null
                        // resolveVideoById 内部的 MacCms.detail 已切 IO，这里
                        // 再包一层 IO 与任务书“在 IO 线程调”一致。
                        val resolvedRaw = withContext(Dispatchers.IO) { Repo.resolveVideoById(s.id) }
                        // v1.0.43 跨组注意：W1 的 resolveVideoById 在 mac 分支
                        // 调 MacCms.toVideo(src.name, …)——W4 把 toVideo 改成
                        // 按 api 哈希生成稳定 id 之前，返回的 Video.id 是旧
                        // 的源名形态、与请求的新形态 id 不一致；这里把 id 矫
                        // 正回请求的 id 并重新注册 tempVideos，否则播放页退
                        // 出时历史会存到另一个 id 下、与原记录脱节。W4 改完
                        // toVideo 后这一步是空操作。
                        val resolved = resolvedRaw?.let {
                            if (it.id == s.id) it
                            else it.copy(id = s.id).also { fixed -> Repo.setTempVideo(fixed) }
                        }
                        val cur = screen
                        if (cur is Screen.Player && cur.id == s.id) {
                            playerResolving = false
                            if (resolved != null) {
                                playerVideo = resolved
                                playerVideoId = s.id
                                playerMissing = false
                            } else {
                                playerVideo = null
                                playerVideoId = ""
                                playerMissing = true
                            }
                        }
                    }
                    // 内存里查得到的立即用（换集同 id 不闪加载态）；解析
                    // 到的用解析结果；都没的才走加载/失效态。
                    val entryVideo = if (playerVideoId == s.id) playerVideo else cachedPlayerVideo
                    if (entryVideo != null) {
                    // v1.0.118：点播按影片 id 做组合 key——直接换片时
                    // PlayerScreen 全部 remember 状态重建，上一部的进度/
                    // 拖动/lastLoad 身份不复用。直播换台保持复用（恒 0 起）。
                    key(if (s.id.startsWith("live:")) "live" else s.id) {
                    PlayerScreen(
                    // v1.0.7：播放页不吃 Scaffold padding，视频画面铺满可用区域
                    Modifier.fillMaxSize(), entryVideo, s.ep, s.startMs, s.directUrl,
                    // v1.0.7：把源站 api/name 传给播放器（换源时要用）；Referer
                    // 不再按源站根地址默认给，只用详情页解析结果里带回来的那份
                    // （TVboxOSC 做法：直链不带 Referer，只有解析接口返回的
                    // header 里可能带），见 MacCms.kt 文件头。
                    // v1.0.43 跨组契约：源站 api/name 按 api 哈希反查源
                    // （W1 的 findMacSourceForId，新形态 id 第二段是哈希
                    // 不是源名，按名查源会取错/查不到）。
                    sourceApi = run {
                        findMacSourceForId(s.id, Repo.sources.toList())?.first?.api ?: ""
                    },
                    sourceName = run {
                        findMacSourceForId(s.id, Repo.sources.toList())?.first?.name ?: ""
                    },
                    lineIdx = s.lineIdx,
                    initialReferer = s.referer,
                    initialPanel = s.startPanel,
                    // v1.0.15 阶段 6：详情页解析带回来的请求头
                    initialHeaders = s.headers,
                    // v1.0.12 直播模式：id 以 "live:" 开头（见 Repo.liveVideo），
                    // 播放器按直播处理（无总时长/不拖进度/“直播”标识/上下切频道）。
                    isLive = s.id.startsWith("live:"),
                    liveName = run {
                        if (!s.id.startsWith("live:")) "" else
                            Repo.liveChannels.firstOrNull { liveIdMatchesChannel(it, s.id) }?.name ?: ""
                    },
                    liveGroup = run {
                        if (!s.id.startsWith("live:")) "" else
                            Repo.liveChannels.firstOrNull { liveIdMatchesChannel(it, s.id) }?.group ?: ""
                    },
                    // v1.0.12：上下切频道只替换当前播放屏（不压栈），返回回直播页，
                    // 不会一路回退到上一个频道。
                    onPrevChannel = {
                        // v1.0.43 跨组契约：直播 id 双形态比对（liveIdMatchesChannel，
                        // 新 stableHash16 形态与旧 hashCode 形态都认）。
                        val cur = Repo.liveChannels.firstOrNull { liveIdMatchesChannel(it, s.id) }
                        if (cur != null) {
                            val idx = Repo.liveChannelIndex(cur.url)
                            if (idx >= 0 && Repo.liveChannels.isNotEmpty()) {
                                val prev = Repo.liveChannels[(idx - 1 + Repo.liveChannels.size) % Repo.liveChannels.size]
                                val v = Repo.liveVideo(prev)
                                Repo.saveLastLiveChannel(prev)
                                // v1.0.46：全屏里换台记 LiveRestore——返回时直播页
                                // 小窗按新台恢复（旧台引擎在换台时已释放）；全屏内
                                // 换台仍是横屏，startLandscape=true 显式标明。
                                SharedEngineHolder.noteLiveRestore(prev.url)
                                screen = Screen.Player(v.id, 1, 0L, prev.url, headers = prev.headers, startLandscape = true)
                            }
                        }
                    },
                    onNextChannel = {
                        val cur = Repo.liveChannels.firstOrNull { liveIdMatchesChannel(it, s.id) }
                        if (cur != null) {
                            val idx = Repo.liveChannelIndex(cur.url)
                            if (idx >= 0 && Repo.liveChannels.isNotEmpty()) {
                                val next = Repo.liveChannels[(idx + 1) % Repo.liveChannels.size]
                                val v = Repo.liveVideo(next)
                                Repo.saveLastLiveChannel(next)
                                // v1.0.46：同上（换台记 LiveRestore + 横屏标明）。
                                SharedEngineHolder.noteLiveRestore(next.url)
                                screen = Screen.Player(v.id, 1, 0L, next.url, headers = next.headers, startLandscape = true)
                            }
                        }
                    },
                    onBack = { popBack() },
                    // v1.0.7 切集不退页：直链是按集解析出来的，换集要在播放页内
                    // 重新解析对应集的地址（PlayerScreen.loadEpisode），不能复用
                    // 本集直链，也绝不能回详情页——v1.0.6 这里 directUrl 非空时
                    // 直接 Screen.Detail，就是“点下一集回到上一页”的根因。
                    // 现在永远留在播放页，只改集数，解析在页内做。
                    // v1.0.2：换集先 clamp 到 1..总集数。以前 videoById 找不到在线片会
                    // 回退到演示片（24 集），而在线片可能有 1000+ 集或只有 1 集，
                    // onEpChange(ep+1) 越界后播放页拿到的集数对不上，是闪退的帮凶之一。
                    onEpChange = { ep, li ->
                        // v1.0.43 P0-1：换集上限用解析后视频的集数；查不到
                        // 时不 clamp 到演示片的 24 集，用当前集号兜底。
                        val maxEp = (entryVideo?.episodes ?: s.ep).coerceAtLeast(1)
                        val next = ep.coerceIn(1, maxEp)
                        // v1.0.46：全屏内换集仍是横屏，startLandscape=true 显式标明
                        //（方向本来就已是横屏，这里只是不让新挂载的播放页回竖屏）。
                        screen = Screen.Player(s.id, next, 0L, "", li, startLandscape = true)
                    },
                    // v1.0.43 P0-2（W2 接线）：把播放页入口的原始 id 传给
                    // PlayerScreen——video 可能是回退来的演示片，存历史时
                    // 以这个原始 id 为准，video.id 与它不一致拒绝写入。
                    originalVideoId = s.id,
                    // v1.0.45：内嵌点全屏进来时进页即转横屏（startLandscape）；
                    // v1.0.46：竖屏整页播放页退役——Screen.Player 只剩横屏全屏
                    // 这一种形态，所有入口都带 startLandscape=true。
                    initialFullscreen = s.startLandscape,
                    )
                    }
                    } else {
                        // v1.0.43 P0-1：解析中 / 仍查不到——加载态或失效空态，
                        // 拒绝进播放页，给返回按钮。
                        Column(
                            Modifier.fillMaxSize().padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            if (playerResolving || !playerMissing) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), color = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.height(12.dp))
                                Text("正在打开…", fontSize = 14.sp)
                            } else {
                                Text("影片已失效/源已删除", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    "该影片的源已被删除，或详情拉取失败，无法播放。",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.65f),
                                )
                            }
                            Spacer(Modifier.height(16.dp))
                            TextButton(onClick = { popBack() }) { Text("返回") }
                        }
                    }
                }
                // tab 屏已在上面的常驻 tab 层里，这里不用重复组合。
                else -> {}
            }
            } // 背景 Box 闭合（只包背景，不动子项）
        }
    }
    }
    }
}

// ---------- v1.0.78 第一阶段：FongMi 导航 / 工具栏 / 设置页（只 MainActivity.kt 内） ----------

/**
 * FongMi 图标：pathData 原样取自 fongmi-tv-ref（GPL-3.0）。
 * - FongMiNavVod：main/res/drawable/ic_nav_vod.xml（960 viewport 胶片形）。
 * - FongMiActionSearch / Keep / History：mobile/res/drawable/ic_action_search.xml、
 *   ic_action_keep.xml（星形）、ic_action_history.xml（24 viewport）。
 * - 直播导航图标复用 AppIcons.LiveTvOutlined（官方 outlined live_tv，与
 *   FongMi ic_nav_live.xml 的电视 + 播放三角同款画法）；设置导航图标用
 *   material-icons-core 的 Icons.Outlined.Settings（core 里有，无需再抄
 *   FongMi ic_nav_setting.xml 的齿轮 path）。
 * PathParser 解析格式与 AppIcons.icon() 同款（toNodes()）。
 */
private fun fongMiIcon(name: String, viewport: Float, pathData: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, viewport, viewport)
        .addPath(
            pathData = PathParser().parsePathString(pathData).toNodes(),
            pathFillType = PathFillType.NonZero,
            fill = SolidColor(Color.Black),
        )
        .build()

private val FongMiNavVod: ImageVector by lazy {
    fongMiIcon(
        "FongMiNavVod", 960f,
        "M140,160L214,312L344,312L270,160L359,160L433,312L563,312L489,160L578,160L652,312L782,312L708,160L820,160Q844,160 862,178Q880,196 880,220L880,740Q880,764 862,782Q844,800 820,800L140,800Q116,800 98,782Q80,764 80,740L80,220Q80,196 98,178Q116,160 140,160L140,160ZM140,372L140,740Q140,740 140,740Q140,740 140,740L820,740Q820,740 820,740Q820,740 820,740L820,372L140,372ZM140,372L140,372L140,740Q140,740 140,740Q140,740 140,740L140,740Q140,740 140,740Q140,740 140,740L140,372Z",
    )
}

private val FongMiActionSearch: ImageVector by lazy {
    fongMiIcon(
        "FongMiActionSearch", 24f,
        "M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14z",
    )
}

private val FongMiActionKeep: ImageVector by lazy {
    fongMiIcon(
        "FongMiActionKeep", 24f,
        "M12,17.27l4.15,2.51c0.76,0.46 1.69,-0.22 1.49,-1.08l-1.1,-4.72l3.67,-3.18c0.67,-0.58 0.31,-1.68 -0.57,-1.75l-4.83,-0.41l-1.89,-4.46c-0.34,-0.81 -1.5,-0.81 -1.84,0L9.19,8.63L4.36,9.04c-0.88,0.07 -1.24,1.17 -0.57,1.75l3.67,3.18l-1.1,4.72c-0.2,0.86 0.73,1.54 1.49,1.08L12,17.27z",
    )
}

private val FongMiActionHistory: ImageVector by lazy {
    fongMiIcon(
        "FongMiActionHistory", 24f,
        "M13,3c-4.97,0 -9,4.03 -9,9L1,12l3.89,3.89 0.07,0.14L9,12L6,12c0,-3.87 3.13,-7 7,-7s7,3.13 7,7 -3.13,7 -7,7c-1.93,0 -3.68,-0.79 -4.94,-2.06l-1.42,1.42C8.27,19.99 10.51,21 13,21c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9zM12,8v5l4.28,2.54 0.72,-1.21 -3.5,-2.08L13.5,8L12,8z",
    )
}

/**
 * v1.0.107 底部 tab：图标名字保持原样，只做小一点的悬浮
 * 液态玻璃胶囊，选中 pill 整体滑动，无阴影（elevation 0）。
 */
@Composable
private fun FongMiBottomNav(screen: Screen, onTab: (Screen) -> Unit) {
    val glass = LocalGlass.current
    val items = listOf(
        Triple("点播", FongMiNavVod, Screen.Home),
        Triple("直播", AppIcons.LiveTvOutlined, Screen.Live),
        Triple("设置", Icons.Outlined.Settings, Screen.Settings),
    )
    val selectedIndex = items.indexOfFirst { it.third == screen }.coerceAtLeast(0)
    val pillOffset = remember { Animatable(selectedIndex * 76f) }
    LaunchedEffect(selectedIndex) {
        pillOffset.animateTo(selectedIndex * 76f, tween(260))
    }
    Box(
        Modifier.fillMaxWidth().padding(bottom = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.height(60.dp)
                .navGlassSurface(CircleShape)
                .border(0.5.dp, glass.sub.copy(alpha = 0.25f), CircleShape)
                .padding(4.dp),
        ) {
            // 选中淡蓝 pill 整体滑动（单 pill 位移，不拖影）。
            Box(
                Modifier.offset(x = pillOffset.value.dp)
                    .size(width = 76.dp, height = 50.dp)
                    .background(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f),
                        CircleShape,
                    ),
            )
            Row {
                items.forEach { (label, icon, target) ->
                    val selected = screen == target
                    Box(
                        Modifier.size(width = 76.dp, height = 50.dp)
                            .clip(CircleShape)
                            .clickable { onTab(target) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            icon, contentDescription = label,
                            tint = if (selected) MaterialTheme.colorScheme.primary else glass.sub,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * v1.0.81：首页顶部切源弹窗——点标题位只弹这个框，不进源管理页（用户
 * 2026-12-11：只要能切源，不用显示的那么详细）。只列当前所有源的名字
 * （已停用的跟源管理页同款缀“（已停用）”），当前源打勾；点一个就切
 * （Repo.setDisplaySource：写盘 + 重拉首页列表，标题位与列表跟着变），
 * 点外面/取消收起。源设置仍从设置页“点播配置”进。
 */
@Composable
private fun SourceSwitchDialog(onDismiss: () -> Unit) {
    val currentApi = Repo.displaySource()?.api
    // v1.0.85：切源框随非播放器弹窗统一轻透底（90% 不透明，
    // dialogContainerColor）——透一点但源名仍清晰，不再单独传实底。
    GlassAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("切换源", fontSize = 18.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
            ) {
                Repo.sources.toList().forEach { s ->
                    val isCurrent = s.api == currentApi
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable {
                                Repo.setDisplaySource(s.api)
                                onDismiss()
                            }
                            .padding(vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (isCurrent) "✓" else "",
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(24.dp),
                        )
                        Text(
                            s.name + if (s.enabled) "" else "（已停用）",
                            fontSize = 16.sp,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

/**
 * 点播页工具栏（FongMi fragment_vod.xml toolbar + menu_vod.xml）：
 * 左边标题位显示当前所使用的源名（v1.0.80：以前固定写“点播”；点标题位
 * 就打开切换源，源切换整合进标题位，标题旁小三角表示可点），右侧三个常驻
 * 图标是 FongMi menu_vod 的三项（搜索 / 我的收藏 / 最近观看，图标
 * 白、showAsAction=always）。v1.0.80：顶部 ⋮ 溢出菜单删掉——里面的“站点”
 * 并进标题位，“连接”没有独立页、点按只给一句提示（死功能，去掉），
 * “重置”只剩自动触发（源/分类变时 HomeScreen.resetHomeList 自己调，
 * 见 Screens.kt；MainActivity.resetHomeList 随菜单一起删）。
 * 图标着色走 onBackground（FongMi 原值是白；浅色主题下白图标在浅底上
 * 看不见，见 UI_SPEC_FONGMI.md §8）。
 * v1.0.94：工具栏无框（上边 8dp、左右 12dp、高 56dp），标题与图标
 * 直接放在页面背景上，不画圆角容器、玻璃底或描边。
 */
@Composable
private fun VodToolbar(
    onSearch: () -> Unit,
    onKeep: () -> Unit,
    onHistory: () -> Unit,
    onSite: () -> Unit,
) {
    // 当前所使用的源（Repo.displaySource；没源时回退到“点播”）。
    // v1.0.94：工具栏走共享 plainTopBar()（56dp 高、边距与原顶栏相同，
    // 无圆角框/玻璃底/描边），标题行不另加 start 边距。
    val displaySrc = Repo.displaySource()
    Row(
        Modifier.plainTopBar(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f).clickable { onSite() }.padding(end = 4.dp),
        ) {
            Text(
                displaySrc?.name?.takeIf { it.isNotBlank() } ?: "点播",
                fontSize = FongMiToolbarTitleSize,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // 小三角：标题位是可点的源切换入口（不是纯标题）。
            Text(
                "▾",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 4.dp),
            )
        }
        IconButton(onClick = onSearch) {
            Icon(FongMiActionSearch, contentDescription = "搜索", tint = MaterialTheme.colorScheme.onBackground)
        }
        IconButton(onClick = onKeep) {
            Icon(FongMiActionKeep, contentDescription = "我的收藏", tint = MaterialTheme.colorScheme.onBackground)
        }
        IconButton(onClick = onHistory) {
            Icon(FongMiActionHistory, contentDescription = "最近观看", tint = MaterialTheme.colorScheme.onBackground)
        }
    }
}


