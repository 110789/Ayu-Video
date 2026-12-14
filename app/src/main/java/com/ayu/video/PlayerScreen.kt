package com.ayu.video

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.net.TrafficStats
import android.os.Process
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.provider.Settings
import android.provider.OpenableColumns
import android.graphics.Matrix
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.util.Consumer
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

fun fmt(ms: Long): String {
    if (ms < 0) return "00:00"
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%02d:%02d".format(m, sec)
}

/** v1.0.119：进度条同行时间（用户选 B）——左当前时间、右总时长；
 * 直播无总时长，左显示已播时长、右标“直播”；点播时长未知右显 --:--。 */
internal fun seekTimeLabels(posMs: Long, durMs: Long, isLive: Boolean): Pair<String, String> =
    if (isLive) fmt(posMs) to "直播"
    else fmt(posMs) to if (durMs > 0L) fmt(durMs) else "--:--"

val SPEEDS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

/**
 * v1.0.20：画面尺寸分两组（照 MX Player / 哔哩哔哩的做法：画面缩放与
 * 强制比例是两个概念，旧的 7 个选项混在一张表里才显得重复）。
 * 显示方式：原始尺寸（跟原片比例完整显示）、铺满屏幕（等比放大裁掉超出）、
 * 拉伸铺满（变形填满）；强制比例：16:9 / 4:3 / 21:9（强制拉伸到该比例）。
 * 9:16 已删（竖屏视频用原始尺寸就能正确显示，横屏全屏下 9:16 没有意义）；
 * “裁剪铺满”改名“铺满屏幕”（旧名已废弃，见 normalizeAspect）。
 */
val ASPECT_GROUPS = listOf(
    "显示方式" to listOf("原始尺寸", "铺满屏幕", "拉伸铺满"),
    "强制比例" to listOf("16:9", "4:3", "21:9"),
)
val ASPECTS = ASPECT_GROUPS.flatMap { it.second }

/** 旧存量迁移：v1.0.19 及以前存的“裁剪铺满”/“9:16”映射到新名字，
 * 不在新表里的值回落到“原始尺寸”。
 * v1052 part5 P2-12：归一化已移到数据层 AppSettings.normalizeAspect，
 * 这里只留委托（数据层不再依赖 UI 层）；AppSettings.setPlayAspect
 * 写侧同样归一化，脏值不再进盘。 */
fun normalizeAspect(mode: String): String = AppSettings.normalizeAspect(mode)

/**
 * TextureView transform 参数（纯 Kotlin，可单测）：把视频原始尺寸
 * (videoW×videoH) 的画面映射到视图 (viewW×viewH) 里的目标矩形。
 * 矩阵是先缩放后平移：目标矩形是 (dx, dy, dw, dh)。
 *
 * 关键语义（v1.0.21 修 1.0.20 的 bug）：TextureView 的纹理默认已拉
 * 伸到视图大小，setTransform 的矩阵作用在这个视图大小的四边形上，
 * 所以缩放因子是目标矩形相对视图的比例 (dw/vw, dh/vh)，不是相对视频
 * 原始尺寸 (dw/iw, dh/ih)——这是 ExoPlayer AspectRatioFrameLayout 与
 * GSYVideoPlayer 的标准公式。旧公式用 dw/iw、dh/ih：1080p 片子进横屏
 * 视图时缩放因子 ~1.17，画面被放大裁掉一圈，正脸都看不见；“拉伸铺满”
 * 旧公式下同样是放大裁剪，根本不是拉伸。用户原话“视频被你裁剪到都不
 * 能看到正脸了”就是它。
 * 目标矩形按模式算：
 * - 原始尺寸：按视频原始比例完整显示（contain，取 min 缩放，居中，
 *   有黑边也不动，不裁剪、不变形）；
 * - 铺满屏幕：按原始比例放大填满（cover，取 max 缩放，居中，超出裁掉，
 *   不变形）；
 * - 拉伸铺满：变形拉伸填满整个视图（dw=vw、dh=vh，矩阵是单位变换，
 *   无黑边，画面会变胖或变瘦）；
 * - 16:9/4:3/21:9：强制按该比例显示（取视图内能放下的最大该比例矩形，
 *   居中，原片比例不同时画面会被拉伸）。
 * 尺寸非法（≤0）时返回单位变换，调用方不应用。
 */
data class VideoTransform(val scaleX: Float, val scaleY: Float, val dx: Float, val dy: Float) {
    fun toMatrix(): Matrix = Matrix().apply {
        setScale(scaleX, scaleY)
        postTranslate(dx, dy)
    }
}

/**
 * v1.0.27：播放页 loading 状态机（纯函数，可单测）。
 * 同一时刻只返回一个 loading 文案（调用方只画一个圈 + 这行字）：
 * - 有错误 → null（错误屏接管，不画圈）；
 * - 换源/解析提示非空 → 原文（“正在加载第 N 集…”/“正在切换线路…”/解析步骤）；
 * - 正在缓冲 → “正在加载…”；
 * - 还没出首帧 → “正在加载…”（buffering 标志翻回 false、首帧还没渲染
 *   的窗口也不留纯黑屏；出首帧后 firstFrameDone 为真，不再显示）。
 * 之前 buffering 与 switchNotice 各画一个圈、都居中：拖进度条后位置
 * 冻住触发换源时两者同时为真，两个圈叠在同一个位置（用户 PJZ110 实测）。
 */
internal fun loadingTextFor(
    playerError: String?,
    switchNotice: String?,
    buffering: Boolean,
    firstFrameDone: Boolean,
): String? = when {
    playerError != null -> null
    switchNotice != null -> switchNotice
    buffering -> "正在加载…"
    !firstFrameDone -> "正在加载…"
    else -> null
}

/** v1.0.110 加载分区：顶栏区/中间区/底栏区互不重叠，撤掉整体上移 hack。 */
internal fun loadingZoneTopDp(embedded: Boolean): Int = if (embedded) 52 else 56
internal fun loadingZoneBottomDp(embedded: Boolean): Int = if (embedded) 72 else 96
/** v1.0.110 内嵌播放器圆角；全屏/画中画不裁切。 */
internal fun playerCornerRadiusDp(embedded: Boolean, isInPip: Boolean): Int =
    if (embedded && !isInPip) 24 else 0

/**
 * v1.0.28：直播失败文案人话化（纯函数，可单测）——死链/网络不通不要
 * 只甩一串 what/extra 码（用户看到“what=-10000 extra=0”不知道是源
 * 死了还是 App 坏了）。原始码已记进 CrashLog（recordPlayError），
 * 界面只说人话；同名重试与失败页逻辑不变。
 * - v1.0.31：Ijk 的 what=-10000 已随 Ijk 移除（Exo 报错已是人话，
 *   见 ExoEngine.exoErrorText）；这里只剩系统播放器
 *   extra=-1004（IO 错）/-110（连接超时）：网络不通。
 */
internal fun liveFailureText(msg: String): String = when {
    msg.contains("extra=-1004") || msg.contains("extra=-110") -> "网络不通，拉不到直播流"
    else -> msg
}

/** v1.0.43 P0-8：直播断流重试梯子（纯状态机，可单测）——同地址退避重试
 * 3 次（1s/2s/4s），第 4 次冻住才走到同名切换/报错。计数必须活在不随
 * playerEpoch 重建的状态里（v1052 part1 P2-05：按地址存在
 * SharedEngineHolder.liveStallStateFor 里，切屏重建 PlayerScreen 不
 * 再归零），绝不能在 load effect 里清零，否则每次重建都回到第 1 次、
 * else 分支永远不可达（v1.0.42 的 bug 就在这里）。 */
internal sealed interface LiveStallDecision {
    data class Retry(val backoffMs: Long) : LiveStallDecision
    object Exhausted : LiveStallDecision
}

internal class LiveStallRetryState {
    var retries: Int = 0
        private set
    // v1052 part7：notBeforeMs 用单调钟（SystemClock.elapsedRealtime()，调用方传）——
    // 与 StallDetector 的 P2-06 修法同款；壁钟会被用户改时间/NTP 跳变撑爆或清零冻结计时。
    var notBeforeMs: Long = 0L
        private set

    fun onStall(nowMs: Long): LiveStallDecision {
        if (retries < 3) {
            retries++
            val backoffMs = when (retries) {
                1 -> 1_000L
                2 -> 2_000L
                else -> 4_000L
            }
            notBeforeMs = nowMs + backoffMs
            return LiveStallDecision.Retry(backoffMs)
        }
        retries = 0
        notBeforeMs = 0L
        return LiveStallDecision.Exhausted
    }

    /** 只在真正换地址（playTarget.url 变化、同名切换成功、用户手动重试）
     * 或位置重新前进（流没断）时清零；load effect 重建引擎时不调。 */
    fun reset() {
        retries = 0
        notBeforeMs = 0L
    }
}

/** v1.0.90：下一集预解析延迟（对照 FongMi VodPreloader 15 秒）。 */
internal const val PRELOAD_DELAY_MS = 15_000L

/** v1.0.43 P1-23：onPlayingChanged(true) 是否重置卡顿检测的门（纯状态机，
 * 可单测）——只在新地址首播或用户主动从暂停恢复时重置；Exo 进出缓冲导致
 * 的 isPlaying 翻转不重置，否则慢性卡顿永远攒不够触发条件。 */
internal class StallResetGate {
    private var newLoadPending = true
    private var userResumePending = false

    fun onNewLoad() {
        newLoadPending = true
    }

    fun onUserResume() {
        userResumePending = true
    }

    fun shouldResetOnPlaying(): Boolean {
        val reset = newLoadPending || userResumePending
        newLoadPending = false
        userResumePending = false
        return reset
    }
}

/** v1.0.43 P1-24：换集即新一轮——清掉本集的失败汇总与去重集合（纯函数，
 * 可单测）。loadEpisode 开头调；不放在 remember(curEp) 里是因为三者里
 * switchFailures 是 mutableStateListOf，换 key 重建会丢掉错误页正在读
 * 的列表引用。 */
internal fun resetEpisodeAttempts(
    triedUrls: MutableSet<String>,
    triedSourceNames: MutableSet<String>,
    // v1052 part5 P2-11：失败汇总改 typed（DiagLog.PlayFailure）；这里只做
    // clear，用 MutableList<*> 兼容旧测试传的 String 列表（只清不读元素）。
    switchFailures: MutableList<*>,
    // v1.0.100：失败直链嗅探记录同属本集一轮，换集清掉。
    sniffedFailedUrls: MutableSet<String> = mutableSetOf(),
) {
    triedUrls.clear()
    triedSourceNames.clear()
    switchFailures.clear()
    sniffedFailedUrls.clear()
}


/** v1.0.116：横竖切换后是否续播（纯函数）——任一暂停/结束/
 * 报错/加载态都不无条件 play 覆盖。 */
internal fun shouldResumeAfterOrientation(
    userPaused: Boolean,
    backgroundPaused: Boolean,
    endedNotice: Boolean,
    playerError: String?,
    epLoading: Boolean,
    switching: Boolean,
): Boolean = !userPaused && !backgroundPaused && !endedNotice &&
    playerError == null && !epLoading && !switching

/** v1.0.43 P1-20：首帧看门狗触发条件（纯函数，可单测）——只看解析中状态
 *（epLoading/switching），不再依赖 switchNotice：换源成功后 switchNotice
 * 若长期残留，黑屏无报错时看门狗会被它挡住而永久失明。 */
internal fun shouldFireFirstFrameWatchdog(
    firstFrameDone: Boolean,
    playerError: String?,
    switching: Boolean,
    epLoading: Boolean,
    // v1.0.47 R9/L7：暂停时不触发——暂停在 0 位置交接后 firstFrameDone 恒 false，
    // 45 秒后会误报“连接超时”走 attemptSwitch。默认 true，保持旧调用点行为；
    // 调用点传当前 playing。注意：本看门狗只盯“在播却 45 秒无首帧”，起播卡住
    // （buffering 恒真）走上面那个缓冲看门狗，不归这里管。
    isPlaying: Boolean = true,
    // v1.0.101 播放器 P1-1/2：后台暂停/用户暂停不触发——回前台
    // 后 effect 按 backgroundPaused 重启计时，不再立刻换线出声。
    backgroundPaused: Boolean = false,
    userPaused: Boolean = false,
    // v1052 part1 P2-02：缓冲中不触发——缓冲看门狗已在盯同一段卡住（45 秒
    // 预算），两路同时开火会双倍消耗重试梯子；缓冲标志掉了却仍无首帧时
    // 才归这里管。默认 false，旧测试不传参行为不变。
    isBuffering: Boolean = false,
): Boolean = !firstFrameDone && playerError == null && !switching && !epLoading && isPlaying && !isBuffering &&
    !backgroundPaused && !userPaused

/**
 * v1.0.72：自动换线/换源的触发原因（纯枚举 + 纯函数，可单测）——用户
 * 2026-12-10 16:17 补充：慢但能播/能拉到内容 ≠ 失败，只在真失败/真卡死
 * 到播不下去时才切；切走时的提示必须写真实原因，不许把慢写成超时。
 *
 * 原因分四种（调用方按真实触发点传，attemptSwitch 不再猜）：
 * - TIMEOUT：45 秒看门狗（缓冲/首帧 45 秒无画面、无进展）；
 * - FAILURE：引擎报错 / 播放器初始化失败（真失败，不是慢）；
 * - STALLED：StallDetector（位置冻住 8 秒，或 60 秒内卡顿 2 次）——
 *   位置久没动 = 卡死，不是慢；
 * - REBUFFERING：RebufferTracker（60 秒内进缓冲 3 次）——反复缓冲。
 * 判定条件总表（v1.0.72 审查结论，见各纯函数与调用点注释）：
 * - 缓冲看门狗：缓冲满 45 秒且缓冲期内位置一次没前进 → 切；位置动过 → 不切
 *   （shouldFireBufferWatchdog；旧 !playing 门误伤系统内核，已删）；
 * - 首帧看门狗：45 秒无首帧（位置前进会置 firstFrameDone，动过即不触发）→ 切；
 * - StallDetector：位置冻住 ≥8 秒，或 60 秒内冻住 ≥2 秒攒够 2 次 → 切；
 *   位置一前进就清零，慢但在前进永不触发；
 * - RebufferTracker：首帧后 60 秒内进缓冲 3 次 → 切；消费时 3 秒内位置
 *   刚前进过 → 不切（shouldSuppressStallSwitch）；
 * - 直播：位置冻住 ≥8 秒 → 同地址退避重试 3 次（1s/2s/4s）→ 同名地址；
 *   缓冲超 45 秒同梯子（位置前进过则不进梯子）。
 */
internal enum class SwitchCause { TIMEOUT, FAILURE, STALLED, REBUFFERING }

/** v1.0.72：换源进行中的提示按真实原因写（纯函数，可单测）——旧代码不论
 * 什么原因一律写“当前源超时，正在切换线路…”：卡顿/反复缓冲/引擎报错触发
 * 的换源也被写成“超时”，与真实原因不符。manual（用户手动换线路）不是
 * 失败，仍写“正在切换线路…”。 */
internal fun switchNoticeFor(cause: SwitchCause, manual: Boolean = false): String = when {
    manual -> "正在切换线路…"
    cause == SwitchCause.TIMEOUT -> "连接超时，正在切换线路…"
    cause == SwitchCause.STALLED -> "播放卡住，正在切换线路…"
    cause == SwitchCause.REBUFFERING -> "播放中反复缓冲，正在切换线路…"
    else -> "播放失败，正在切换线路…"
}

/**
 * v1.0.84：梯子写回是否过期（纯函数，可单测）——手动操作把代次 +1 后，
 * 在途梯子的代次就对不上了，它的写回（换地址/报错/清 switching）一律
 * 丢弃，手动选的线路不被抢回去。
 */
internal fun isStaleSwitchWriteback(writebackGeneration: Int, currentGeneration: Int): Boolean =
    writebackGeneration != currentGeneration

/** v1.0.72：跨源换源时的中途提示（纯函数，可单测）——与 switchNoticeFor
 * 同一套原因文案，只把“正在切换线路”换成“正在切换到<源名>”。 */
internal fun switchToSourceNoticeFor(cause: SwitchCause, sourceName: String): String = when (cause) {
    SwitchCause.TIMEOUT -> "连接超时，正在切换到${sourceName}…"
    SwitchCause.STALLED -> "播放卡住，正在切换到${sourceName}…"
    SwitchCause.REBUFFERING -> "播放中反复缓冲，正在切换到${sourceName}…"
    SwitchCause.FAILURE -> "播放失败，正在切换到${sourceName}…"
}

/** v1.0.72 规则 B：换源失败记录带 typed kind（纯函数，可单测）——
 * 调用方已知触发原因（SwitchCause）时直构造 PlayFailure，不许经手
 * fromText 拿文案猜分类：旧路把“连接超时（45 秒无画面）”猜成
 * NO_ADDRESS（“超时”关键字），失败屏标题写“解析没有拿到可播地址”——
 * 地址明明拿到了，是流死了/供不上，该是 DEAD_ADDRESS。
 * TIMEOUT/STALLED/REBUFFERING 三种都是“地址拿到了但流不交付”，
 * 统一 DEAD_ADDRESS；FAILURE 的 reason 是异构纯文本（引擎报错 /
 * 解析失败 / 未知），kind 在此拿不到，显式走 fromText 回退（旧规则不动）。*/
internal fun switchFailureFor(cause: SwitchCause, reasonText: String): DiagLog.PlayFailure =
    when (cause) {
        SwitchCause.TIMEOUT, SwitchCause.STALLED, SwitchCause.REBUFFERING ->
            DiagLog.PlayFailure(DiagLog.PlayFailureKind.DEAD_ADDRESS, reasonText)
        SwitchCause.FAILURE -> DiagLog.PlayFailure.fromText(reasonText)
    }

/**
 * v1.0.72：缓冲看门狗触发条件（纯函数，可单测）——只看“缓冲期内位置有
 * 没有前进”，不再看 playing。
 * 旧条件是“缓冲 45 秒 + !playing”：系统内核中途缓冲时 playing 仍为真
 * （BUFFERING_START/END 不改 playing 标志），单次缓冲超 45 秒永远够不着
 * 这路看门狗——已知缺口（调研报告 §①-1）：起播阶段位置一次没前进过时
 * StallDetector 也不启用（started=false），真卡死却不切；播中途则要等
 * StallDetector 的缓冲暂停上限 45 秒 + 再冻 8 秒（约 53 秒）。
 * 新条件：缓冲满 45 秒、且缓冲期内位置一次没前进 → 真卡死，切；位置动过
 * （哪怕只动一点）→ 慢但在前进，不切。playing 不再作为条件——它只是
 * “引擎处在播放态”，不是“内容在前进”的证据；位置才是。
 * positionAdvanced 由调用方用缓冲起点/终点的位置快照 + lastAdvanceAt
 * 变化算（有任一证据即为真）；读不到位置又无前进记录时为假，按旧行为切
 * ——无证据时按卡死处理，不放过真卡死。用户手动暂停不触发（暂停的缓冲
 * 是用户停住的，不是卡住）。
 */
internal fun shouldFireBufferWatchdog(
    buffering: Boolean,
    playerError: String?,
    switching: Boolean,
    userPaused: Boolean,
    positionAdvanced: Boolean,
    // v1.0.101 P1-1/2/6：后台暂停、换集解析期不触发。
    backgroundPaused: Boolean = false,
    epLoading: Boolean = false,
): Boolean = buffering && playerError == null && !switching && !userPaused && !positionAdvanced &&
    !backgroundPaused && !epLoading

/** v1.0.72 决定②：无进展看门狗的预算（毫秒）——与首帧/缓冲两路看门狗
 * 同 horizon（45 秒）。 */
internal const val NO_PROGRESS_WATCHDOG_MS = 45_000L

/**
 * v1.0.72 决定②：无进展看门狗触发条件（纯函数，可单测）——堵“系统内核
 * 下单次缓冲超 45 秒换不了线”的缺口。
 *
 * 已有三路都够不着的僵住态：引擎既不播也不缓冲、也无报错、位置 45 秒
 * 不动（系统内核僵住时 playing/buffering 两标志可能都是假）：
 * - 首帧看门狗要求 isPlaying（位置没动过 + playing 假 → 不开火）；
 * - 缓冲看门狗挂在 LaunchedEffect(buffering) 上（buffering 假 → 不计时）；
 * - StallDetector.onTick 在 !playing 时直接返回 null（paused 分支），
 *   且位置一次没前进过时也不启用（started=false）。
 * 本函数只看“位置前进记录”（调用方在 500ms 轮询里维护
 * noProgressSinceMs：位置一动就重记为现在），不看 playing、不看
 * buffering——参数里根本没有这两项，僵住态必开火。
 * 排除的情形（不动 ≠ 卡死）：用户暂停、切后台暂停（系统行为，见
 * backgroundPaused）、播放已结束、正在解析/加载中、正在切换中、
 * 有播放器硬报错（硬报错走原有立即切的路）；直播不走这里（沿用
 * 现有重试梯子语义）。
 * noProgressSinceMs == 0 表示调用方还没记过起点，不开火（防首拍误判）。
 */
internal fun shouldFireNoProgressWatchdog(
    noProgressSinceMs: Long,
    nowMs: Long,
    userPaused: Boolean,
    backgroundPaused: Boolean,
    switching: Boolean,
    epLoading: Boolean,
    playerError: String?,
    playbackEnded: Boolean,
    isLive: Boolean,
): Boolean = !isLive && playerError == null && !switching && !epLoading
    && !userPaused && !backgroundPaused && !playbackEnded
    && noProgressSinceMs > 0L && nowMs - noProgressSinceMs >= NO_PROGRESS_WATCHDOG_MS

/**
 * v1.0.72：attemptSwitch 入口守卫（纯函数，可单测）——只拦反复缓冲触发
 * 的换线。反复缓冲的计数是跨拍攒的，位置可能刚前进过（“缓冲→走几秒→
 * 再缓冲”）：3 秒内位置还在走说明在播，换线是误报（慢但在前进，不切）。
 * StallDetector 触发的不拦：onTick 只在位置本拍没动时才返回原因，且单冻
 * 要求冻满 8 秒（距上次前进 ≥7 秒）、计次要求单次冻满 2 秒——verdict 本身
 * 已含“位置久没动”，再拿 3 秒门拦会把“60 秒内卡顿 2 次”触发吞掉（触发时
 * 距上次前进恰好约 2 秒，常 <3 秒，属真卡死不切；旧守卫不分触发种类一律拦）。
 * TIMEOUT/FAILURE 不走这个守卫（调用方 fromStall=false，本函数恒 false）。
 */
internal fun shouldSuppressStallSwitch(
    cause: SwitchCause,
    hasAdvanced: Boolean,
    msSinceLastAdvance: Long,
): Boolean = cause == SwitchCause.REBUFFERING && hasAdvanced && msSinceLastAdvance < 3000L

/**
 * v1.0.77：重试窗口是否到期（TVBoxOS PlayFragment.autoRetry 的 60 秒
 * 窗口同款）——60 秒内同一轮重试只换一次播放器；窗口过了重置（换播放器
 * 标志清零、已试地址集合清掉，本轮可重走完整阶梯）。lastRetryMs==0
 * 表示还没开过窗。
 */
internal fun shouldResetRetryWindow(lastRetryMs: Long, nowMs: Long): Boolean =
    lastRetryMs == 0L || nowMs - lastRetryMs > 60_000L

/**
 * v1.0.77：本轮是否该换播放器（TVBoxOS autoRetry 的换播放器一步）——
 * 只自动档、当前是系统内核（Exo 不再换）、本窗口还没换过、失败或
 * 超时原因（卡顿类原因走换线，不换播放器）。
 */
internal fun shouldAutoSwitchPlayer(
    engineMode: EngineMode,
    useExoEngine: Boolean,
    hasAutoSwitchedPlayer: Boolean,
    cause: SwitchCause,
): Boolean =
    engineMode == EngineMode.AUTO && !useExoEngine &&
        !hasAutoSwitchedPlayer && (cause == SwitchCause.FAILURE || cause == SwitchCause.TIMEOUT)

/** v1.0.100：直链失败先嗅探一次该地址的预算（栖影 v0.8 逻辑）——
 * 与竞速通用嗅探同为 8 秒封顶，不用源超时 15 秒拖慢换线。 */
internal const val FAILED_DIRECT_SNIFF_TIMEOUT_MS = 8_000L

/**
 * v1.0.100：直链报错/持续卡死先嗅探一次该地址（纯函数，可单测）——
 * 栖影 v0.8「直链报错或持续缓冲超时 → 先嗅探一次该地址，嗅探出的
 * 地址仍失败 → 换线路」。有些所谓直链其实是网页/挑战页/跳转页，
 * 播放器直接播必失败，WebView 打开能嗅到真地址。边界：手动换线
 * 不嗅（用户要的就是换）、直播不嗅、反复缓冲不嗅（v1.0.99 已定
 * 位置前进是慢但能播、不自动换线，更不该嗅探打断）、同一地址
 * 本轮只嗅一次防循环、本机代理/蜘蛛 proxy 地址不嗅（调用方先经
 * LocalProxy.sessionFor 还原原址再判）。
 */
internal fun shouldSniffFailedDirect(
    manual: Boolean,
    isLive: Boolean,
    cause: SwitchCause,
    url: String,
    alreadySniffed: Boolean,
): Boolean {
    if (manual || isLive || alreadySniffed) return false
    if (cause == SwitchCause.REBUFFERING) return false
    val u = url.trim().lowercase()
    if (!u.startsWith("http://") && !u.startsWith("https://")) return false
    if (u.contains("://127.0.0.1") || u.contains("://localhost")) return false
    return true
}

/** v1.0.77：45 秒超时原因——引擎有错误详情时缀上（其它引擎返回 null，原因不变）。 */
internal fun engineTimeoutReason(base: String, engineDetail: String?): String =
    if (engineDetail.isNullOrBlank()) base else "$base（$engineDetail）"

/**
 * v1.0.47 P0-2：同集换源的起播位置决策（纯函数，可单测）——只在同一集换源
 * 时用当前位置（引擎实时位置优先，读不到/为 0 时用 InlineHandover 快照），
 * 不用进页的 startMs；换集/首播一律用进页 startMs。引擎位置为 0 可能是
 * 刚重建的新引擎（remember key 含 playTarget，换源即新引擎），此时快照
 * 才是真实进度，不要把 0 当成“在开头”。
 */
internal fun decideLoadStartMs(
    sameEpisode: Boolean,
    entryStartMs: Long,
    enginePosMs: Long?,
    handoverPosMs: Long?,
): Long {
    if (!sameEpisode) return entryStartMs
    if (enginePosMs != null && enginePosMs > 0L) return enginePosMs
    if (handoverPosMs != null && handoverPosMs > 0L) return handoverPosMs
    return entryStartMs
}

/**
 * v1.0.117：起播位置按影片+集隔离（纯函数，可单测）——上一部拖到的
 * 位置串到下一部，根因是首载也被判成“同集换源”：lastLoadEp 初值等于
 * 进页集号，共享引擎里上一部的位置被 decideLoadStartMs 当成本集进度。
 * 现在只有“本 PlayerScreen 已成功走过一次同影片同集 load”才算同集
 * 换源/重试，可用引擎实时位置或同身份交接快照；首载、新影片、新集
 * 一律不用旧引擎位置，只用与当前影片+集对得上的进页起播位置，或本片
 * 本集自己的历史断点（ownHistoryStartMs，调用方按 resumeStartMs 算，
 * 历史集号对不上即 0）。换集后切回历史集可续自己的断点；同集换线
 * 仍保留当前进度。
 */
internal fun decideIsolatedLoadStartMs(
    currentVideoId: String,
    currentEp: Int,
    lastLoadVideoId: String,
    lastLoadEp: Int,
    entryVideoId: String,
    entryEp: Int,
    entryStartMs: Long,
    ownHistoryStartMs: Long,
    enginePosMs: Long?,
    handoverPosMs: Long?,
): Long {
    // v1.0.118：进页 startMs 不再无条件信任——它必须能被本片本集的
    // 已核验历史断点或同身份交接快照佐证（正常入口的 startMs 正是
    // 从这两处算的）；佐证不了的（旧页残留、污染历史算出的）一律
    // 丢弃，只认本片自己的已核验断点，没有就从 0。
    val entryCorroborated = entryStartMs > 0L &&
        (entryStartMs == ownHistoryStartMs || entryStartMs == handoverPosMs)
    val ownStartMs = if (entryVideoId == currentVideoId && entryEp == currentEp &&
        entryCorroborated
    ) {
        entryStartMs
    } else {
        ownHistoryStartMs.coerceAtLeast(0L)
    }
    val sameIdentityAsLastLoad = lastLoadVideoId.isNotEmpty() &&
        lastLoadVideoId == currentVideoId && lastLoadEp == currentEp
    if (!sameIdentityAsLastLoad) return ownStartMs
    if (enginePosMs != null && enginePosMs > 0L) return enginePosMs
    if (handoverPosMs != null && handoverPosMs > 0L) return handoverPosMs
    return ownStartMs
}

/** v1.0.101 P1-5：起播位置夹紧（纯函数）——直播恒 0（不串旧台
 * 位置）；点播夹到 [0, duration]，duration 未知只夹非负。 */
internal fun clampLoadStartMs(isLive: Boolean, startMs: Long, durationMs: Long): Long =
    if (isLive) 0L
    else if (durationMs > 0L) startMs.coerceIn(0L, durationMs)
    else startMs.coerceAtLeast(0L)

/** v1.0.101 P1-9：triedUrls 键带上下文（纯函数）——同一 raw 地址
 * 在不同源/线路/集是不同候选，不能互相去重；resolved 地址单独
 * 一类键去重。 */
internal fun triedRawKey(sourceApi: String, lineFrom: String, ep: Int, rawUrl: String): String =
    "raw\u0001$sourceApi\u0001$lineFrom\u0001$ep\u0001${rawUrl.trim()}"

internal fun triedResolvedKey(ep: Int, url: String): String =
    "resolved\u0001$ep\u0001${url.trim()}"

/** v1.0.101 P0-4：预加载缓存键带源身份（纯函数）——跨源后旧源
 * 预加载不能串给新源。 */
internal fun preloadCacheKey(videoId: String, sourceKey: String, ep: Int, lineIdx: Int): String =
    "$videoId\u0001$sourceKey\u0001$ep\u0001$lineIdx"

/** v1.0.101 P0-3：手动换线夹集目标（纯函数）。 */
internal fun manualLineTargetEp(curEp: Int, epCount: Int): Int =
    curEp.coerceIn(1, epCount.coerceAtLeast(1))

/**
 * v1.0.101 播放器 P1-3：attemptSwitch 写回前原线路已恢复则放弃
 * 切换（纯函数）——自动梯子跑的过程中位置又前进（慢但能播恢复
 * 了），不许把正在播的线换走。手动换线不放弃（用户明确要换）。
 */
internal fun shouldAbandonSwitchWriteback(
    manual: Boolean,
    playing: Boolean,
    firstFrameDone: Boolean,
    lastAdvanceAtMs: Long,
    advanceAtStartMs: Long,
    nowMs: Long,
): Boolean = !manual && playing && firstFrameDone &&
    lastAdvanceAtMs > advanceAtStartMs && nowMs - lastAdvanceAtMs < 3_000L

/** v1.0.101 P1-14：预加载只做直链/缓存命中（纯函数）——非直链
 * 且无缓存命中不跑完整竞速嗅探抢带宽。 */
internal fun shouldPreloadResolve(isDirectFormat: Boolean, cacheHit: Boolean): Boolean =
    isDirectFormat || cacheHit

/** v1.0.101 P2：直播退避清零需连续前进（纯函数）——单拍前进
 * 不清零，连续前进满 3 秒才清重试计数。 */
internal fun liveAdvanceClearsRetries(continuousAdvanceMs: Long): Boolean =
    continuousAdvanceMs >= 3_000L

/**
 * v1.0.47 P1-11：全屏返回恢复快照的 startMs 决策（纯函数，可单测）——
 * startMs 是复用失败时的唯一回退值，不许写死 0：优先用 InlineHandover
 * 快照（轮询每 500ms 写的位置），拿不到再用引擎实时位置/时长现算，
 * 两者都拿不到才写 0L。位置一律过 computeHandoverStartMs（看到结尾
 * 10 秒内算看完、从头播）。
 */
internal fun computeInlineRestoreStartMs(
    handoverPosMs: Long?,
    handoverDurMs: Long,
    enginePosMs: Long?,
    engineDurMs: Long?,
): Long = when {
    handoverPosMs != null -> computeHandoverStartMs(handoverPosMs, handoverDurMs)
    enginePosMs != null && engineDurMs != null -> computeHandoverStartMs(enginePosMs, engineDurMs)
    else -> 0L
}

/** v1.0.48 修 3：看门狗剩余时间下限（毫秒）——剩余耗尽时按它计，绝不
 * 让任何看门狗在交接后 delay(0) 立即判定（真因 3）。 */
internal const val WATCHDOG_MIN_REMAINING_MS = 5_000L

/**
 * v1.0.47 P2-11：看门狗剩余时间（纯函数，可单测）——计时起点随引擎走
 * （SharedEngineHolder.loadStartMs()，markLoaded 时记）；未记过（0）
 * 按 fullMs 全额计；剩余已耗尽时按最小值计（v1.0.48 修 3：返回 0 会让
 * delay(0) 立即开火，交接后看门狗误判；delay(负数) 会抛异常）。
 */
internal fun watchdogRemainingMs(loadStartMs: Long, nowMs: Long, fullMs: Long = 45_000L): Long =
    if (loadStartMs <= 0L) fullMs else (fullMs - (nowMs - loadStartMs)).coerceAtLeast(WATCHDOG_MIN_REMAINING_MS)

/**
 * v1.0.84：解析硬超时原因文案（纯函数，可单测）——TimeoutException 自身
 * 没有 message，直接拼进“解析异常：${e.message}”会变成“解析异常：null”；
 * 超时按硬超时预算的秒数记（默认 45 秒，随源超时延长）。
 */
internal fun parseHardTimeoutReason(timeoutMs: Long): String = "解析超时（${timeoutMs / 1000} 秒）"

/** v1.0.43 P0-2：存历史前的兜底断言（纯函数，可单测）——只有播放页手里
 * 的 video.id 与进页时的原始 id 一致才写；回退来的演示片（video.id 是
 * "v01" 之类、与原始 id 不符）拒绝写入，防幽灵历史反写。 */
internal fun shouldSaveHistory(archiveVideoId: String, videoId: String): Boolean =
    archiveVideoId.isNotEmpty() && archiveVideoId == videoId

/** v1.0.43 P1-25：字幕上限（2MB，按字节算）。
 * v1052 part5 P2-18：常量实际是字节数（SIZE 快拒与 readSubtitleBytes
 * 的 maxBytes 都是字节；字符单位的 readCappedText 已在 v1052 D-5 删掉），
 * 旧名按字符命名是错的，改名 SUBTITLE_MAX_BYTES，三处统一按字节算。 */
internal const val SUBTITLE_MAX_BYTES = 2_000_000

/** v1.0.85：attemptSwitch 整体上限（毫秒）——以前 60 秒总超时会把
 * 后面的线路一刀切掉（每线硬超时 45 秒，两条线就超），与“超时自动
 * 换下一条继续加载”正相反。改 10 分钟兜底防真卡死，逐线试完才
 * 报错；手动换线/换集随时可打断（代次）。 */
internal const val ATTEMPT_SWITCH_TIMEOUT_MS = 600_000L

/** v1.0.27：画中画（PiP）入口共享——MainActivity.onUserLeaveHint（按 Home）
 * 时调这里（PlayerScreen 挂载时登记、卸载时清掉）。
 * v1.0.48：isInPip 共享状态——PlayerScreen 的 PiP 监听器（约 L2713）
 * 在本地 isInPip 之外同步写这里；MainActivity 的 showNav 与直播页
 * 在 PiP 时只留视频（竖屏直播 tab 进小窗时导航胶囊/标题行不再盖在
 * 视频上）。mutableStateOf，读它的 composable 会随翻转重组。 */
object PipController {
    var onLeaveHint: (() -> Unit)? = null
    var isInPip by mutableStateOf(false)
}

private const val PIP_TOGGLE_ACTION = "com.ayu.video.PIP_TOGGLE"

/**
 * v1.0.27：画中画窗口比例（纯函数，可单测）——用视频原始尺寸，夹在
 * 系统允许的 0.42（≈1/2.39）~ 2.39 之间；尺寸未知时默认 16:9。
 * 返回 (分子, 分母)，调用方包成 android.util.Rational（Rational 本身
 * 是 android.jar stub，JVM 测试里不能直接碰）。
 */
internal fun pipAspectRatio(videoW: Int, videoH: Int): Pair<Int, Int> {
    val ratio = if (videoW > 0 && videoH > 0) videoW.toFloat() / videoH else 16f / 9f
    val clamped = ratio.coerceIn(1f / 2.39f, 2.39f)
    return (clamped * 1000).toInt() to 1000
}

/**
 * v1.0.44 P2-22a：点按/双击判定（纯函数，可单测）——第一击抬手即判单击，
 * 不等双击窗口；第二击的抬手时刻落在双击窗口内（距第一击抬手
 * <= doubleTapTimeoutMs）即判双击，调用方须把第一击的单击效果反转
 * 一次、再执行双击动作，第二击本身不再触发单击。
 */
enum class TapKind { SINGLE, DOUBLE }

fun classifyTap(lastTapUpMs: Long, nowMs: Long, doubleTapTimeoutMs: Long): TapKind =
    if (lastTapUpMs != 0L && nowMs - lastTapUpMs <= doubleTapTimeoutMs) TapKind.DOUBLE else TapKind.SINGLE

/**
 * v1.0.44 返回键不进画中画：返回路由（纯函数，可单测）——面板开着先关
 * 面板；画中画里按返回退出播放页；其余一律退出播放页、回到内嵌继续播。
 * v1.0.47 P2-7：inPip/isLandscape 两个死参数已删（判定里从来没用过），
 * 签名只剩 panelOpen；调用点同步只传 panel。
 */
enum class PlayerBackAction { CLOSE_PANEL, EXIT_PLAYER }

fun decideBackAction(panelOpen: Boolean): PlayerBackAction =
    when {
        panelOpen -> PlayerBackAction.CLOSE_PANEL
        else -> PlayerBackAction.EXIT_PLAYER
    }

/**
 * v1.0.121：横屏全屏返回的决策（纯函数，可单测）——退全屏不是切后台：
 * 面板开着先关面板，其余一律退回竖屏内嵌同位置继续播。后台播放档位
 * （画中画/后台音频/关闭）只管真正离开 App（Home/切后台），不许再绑架
 * 退全屏：旧逻辑关闭档 pause+清恢复快照停播、画中画档进小窗，只有
 * 后台音频档回内嵌续播，用户横屏按返回就停播（2026-12-14 反馈）。
 * backgroundMode 参数保留在签名里，就是为了单测能逐档证明结果一致。
 */
enum class FullscreenBackAction { CLOSE_PANEL, EXIT_TO_INLINE }

fun decideFullscreenBack(panelOpen: Boolean, backgroundMode: BackgroundMode): FullscreenBackAction =
    if (panelOpen) FullscreenBackAction.CLOSE_PANEL else FullscreenBackAction.EXIT_TO_INLINE

/**
 * v1.0.121：全屏画面上下边缘的系统手势区高度（dp）——底部上滑是系统
 * 回桌面/切后台手势、顶部下拉是通知栏手势。左右边缘返回手势既有排除
 * 区是 32dp；上下取 40dp 略宽：横屏时拇指起手位置比竖屏更靠内，且
 * 沉浸模式第一次边缘滑动只唤出系统栏，排除区太窄会让第二次上滑仍被
 * 判成亮度/音量。只在整页全屏生效，内嵌小窗的上下边不是屏幕边缘。
 */
internal const val SYSTEM_GESTURE_EDGE_DP = 40

/** v1.0.121：纵向拖动起手是否落在上下系统手势区（纯函数，可单测）。 */
internal fun isInSystemGestureEdge(startYPx: Float, heightPx: Int, edgePx: Float): Boolean =
    heightPx > 0 && edgePx > 0f && (startYPx < edgePx || startYPx > heightPx - edgePx)

/**
 * v1.0.78 C 组：FongMi 控制层图标——pathData 逐字取自 FongMi TV 5.9.3
 * （~/workspace/fongmi-tv-ref/app/src/mobile/res/drawable/ic_control_*.xml，
 * GPL-3.0；NOTES 补来源说明时一并写。本 App 不许动 AppIcons.kt（任务限定
 * 只改三个文件），所以这几个控制层图标内联在这里，不进共享图标表。
 * - 返回 = 左尖括号（ic_control_back）；信息 = 圆圈 i（ic_control_info）；
 * - 收藏关/开 = 空心/实心五角星（ic_control_keep_off/on）；旋转 = 屏幕旋转
 *   （ic_control_rotate）；弹幕图标已删（v1.0.81：App 没有弹幕功能，
 *   v1.0.10 删按钮、v1.0.80 删设置行，v1.0.78 照 FongMi 画回来的死按钮
 *   本版连图标定义一起删，不留死代码）。
 * - 投屏复用 AppIcons.Cast（与 FongMi ic_control_cast 同一官方 path）；
 * - 设置用 Icons.Outlined.Settings（core 自带，见 UI_SPEC_FONGMI.md §8 偏差 5）；
 * - 锁复用 Icons.Filled.Lock / AppIcons.LockOpen；上一集/下一集复用
 *   AppIcons.SkipPrevious/SkipNext（与 Media3 exo_icon_previous/next 同形）；
 * - 播放/暂停复用 Icons.Filled.PlayArrow / AppIcons.Pause。
 */
private fun fongMiControlIcon(name: String, pathData: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(
            pathData = PathParser().parsePathString(pathData).toNodes(),
            pathFillType = PathFillType.NonZero,
            fill = SolidColor(Color.Black),
        )
        .build()

private val FongMiBackIcon: ImageVector by lazy { fongMiControlIcon("FongMiBackIcon", "M17.77,3.77l-1.77,-1.77l-10,10l10,10l1.77,-1.77l-8.23,-8.23z") }
private val FongMiInfoIcon: ImageVector by lazy { fongMiControlIcon("FongMiInfoIcon", "M11,7h2v2h-2zM11,11h2v6h-2zM12,2C6.48,2 2,6.48 2,12s4.48,10 10,10 10,-4.48 10,-10S17.52,2 12,2zM12,20c-4.41,0 -8,-3.59 -8,-8s3.59,-8 8,-8 8,3.59 8,8 -3.59,8 -8,8z") }
private val FongMiKeepOffIcon: ImageVector by lazy { fongMiControlIcon("FongMiKeepOffIcon", "M22,9.24l-7.19,-0.62L12,2 9.19,8.63 2,9.24l5.46,4.73L5.82,21 12,17.27 18.18,21l-1.63,-7.03L22,9.24zM12,15.4l-3.76,2.27 1,-4.28 -3.32,-2.88 4.38,-0.38L12,6.1l1.71,4.04 4.38,0.38 -3.32,2.88 1,4.28L12,15.4z") }
private val FongMiKeepOnIcon: ImageVector by lazy { fongMiControlIcon("FongMiKeepOnIcon", "M14.43,10l-2.43,-8l-2.43,8l-7.57,0l6.18,4.41l-2.35,7.59l6.17,-4.69l6.18,4.69l-2.35,-7.59l6.17,-4.41z") }
private val FongMiRotateIcon: ImageVector by lazy { fongMiControlIcon("FongMiRotateIcon", "M16.48,2.52c3.27,1.55 5.61,4.72 5.97,8.48h1.5C23.44,4.84 18.29,0 12,0l-0.66,0.03 3.81,3.81 1.33,-1.32zM10.23,1.75c-0.59,-0.59 -1.54,-0.59 -2.12,0L1.75,8.11c-0.59,0.59 -0.59,1.54 0,2.12l12.02,12.02c0.59,0.59 1.54,0.59 2.12,0l6.36,-6.36c0.59,-0.59 0.59,-1.54 0,-2.12L10.23,1.75zM14.83,21.19L2.81,9.17l6.36,-6.36 12.02,12.02 -6.36,6.36zM7.52,21.48C4.25,19.94 1.91,16.76 1.55,13L0.05,13C0.56,19.16 5.71,24 12,24l0.66,-0.03 -3.81,-3.81 -1.33,1.32z") }

/** v1.0.78 C 组：播放器核心三档循环（纯函数，可单测）——操作行 EXO 格与
 * “播放设置”面板共用：自动 → 系统 → Exo → 自动。只改 AppSettings 里的
 * 真实设置（setPlayEngineMode），不碰引擎选择逻辑本身。 */
internal fun nextEngineMode(mode: EngineMode): EngineMode = when (mode) {
    EngineMode.AUTO -> EngineMode.SYSTEM
    EngineMode.SYSTEM -> EngineMode.EXO
    EngineMode.EXO -> EngineMode.AUTO
}

/** v1.0.78 C 组：解码三档循环（纯函数，可单测）——操作行解码格与“播放设置”
 * 面板共用：自动 → 硬解 → 软解 → 自动。只改真实设置（setPlayDecodeMode），
 * 解码器选择逻辑（DecodeModeSelector）不动。 */
internal fun nextDecodeMode(mode: DecodeMode): DecodeMode = when (mode) {
    DecodeMode.AUTO -> DecodeMode.HARDWARE
    DecodeMode.HARDWARE -> DecodeMode.SOFTWARE
    DecodeMode.SOFTWARE -> DecodeMode.AUTO
}

/**
 * v1.0.78 C 组：FongMi 控制层顶栏/右侧条图标钮（view_control_*.xml 顶栏
 * 与 view_control_right.xml：48dp 热区、24dp 白图标，无底色、只留
 * ripple）。FongMi 顶栏图标无选中态，不画选中标记。
 */
@Composable
private fun FongMiControlIconBtn(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(FongMiControlIconSize),
    ) {
        Icon(icon, label, tint = FongMiTextWhite, modifier = Modifier.size(24.dp))
    }
}

/**
 * v1.0.78 C 组：FongMi 底部操作行格子（view_control_*_action.xml 的
 * Control 样式：14sp、8dp 内边距、横向滚动；文字色是 yellow.xml 选择器——
 * 未选白、选中/开关开时黄 #FFEB3B；无 48dp 最小触控，照 FongMi 原样）。
 */
@Composable
private fun FongMiControlCell(
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Text(
        label,
        // v1.0.82：黄色走 LocalFongMi.controlYellow（浅 #F5C400 / 深 #FFE14D，
        // 跟随系统；旧的单值 FongMiControlYellow 只剩浅色定义，见 Theme.kt）。
        color = if (selected) LocalFongMi.current.controlYellow else FongMiTextWhite,
        fontSize = FongMiControlSize,
        maxLines = 1,
        // v1.0.78 C 组：padding 在 clickable 之前——8dp 内边距算进触控区
        // （FongMi Control 样式的 padding 在 TextView 视图内，点内边距也
        // 触发；反过来写会把内边距排除在触控区外）。
        modifier = Modifier
            .padding(FongMiControlPadding)
            .clickable(onClick = onClick),
    )
}

/**
 * v1.0.78 C 组：FongMi 中央圆形钮（view_control_*.xml center：黑 30%
 * 椭圆底 + 8dp padding，上一集/下一集 40dp、播放 48dp，24dp 白图标，
 * ripple 白 60%——Compose clickable 默认 ripple 近似）。
 */
@Composable
private fun FongMiRoundBtn(
    icon: ImageVector,
    label: String,
    size: Dp,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(size)
            .clip(CircleShape)
            // v1.0.83：中央上一集/播放/下一集去玻璃底与描边（用户 2026-12-11：
            // 播放器里加轮廓太丑）——白图标直接浮在视频上，可读性靠控制层
            // 整层 20% 黑遮罩（FongMiScrim20，本来就有）；只改控制层，
            // 面板里的 ChipBtn 与频道拉手不动。
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, label, tint = FongMiTextWhite, modifier = Modifier.size(24.dp))
    }
}

/**
 * v1.0.78 C 组：影片信息面板内容（小作用域 composable，只读 posState/
 * durState——500ms 位置刷新只重组这一小块，不触发整页重组；与
 * （片名/集数/来源/线路/播放器核心），进度行由它自己读 pos/dur 拼。
 */
@Composable
private fun FongMiInfoPanel(
    posState: State<Long>,
    durState: State<Long>,
    listMaxH: Dp,
    rows: List<Pair<String, String>>,
) {
    val pos = posState.value
    val dur = durState.value
    Column(Modifier.heightIn(max = listMaxH).verticalScroll(rememberScrollState())) {
        rows.forEach { (label, value) ->
            PanelRow(label = label, desc = value, selected = false) {}
        }
        PanelRow(label = "进度", desc = "${fmt(pos)} / ${fmt(dur)}", selected = false) {}
    }
}

fun computeVideoTransform(mode: String, viewW: Int, viewH: Int, videoW: Int, videoH: Int): VideoTransform {
    if (viewW <= 0 || viewH <= 0 || videoW <= 0 || videoH <= 0) {
        return VideoTransform(1f, 1f, 0f, 0f)
    }
    val vw = viewW.toFloat()
    val vh = viewH.toFloat()
    val iw = videoW.toFloat()
    val ih = videoH.toFloat()
    val (dw, dh) = when (mode) {
        "铺满屏幕" -> {
            val s = maxOf(vw / iw, vh / ih)
            iw * s to ih * s
        }
        "拉伸铺满" -> vw to vh
        "16:9" -> forcedBox(vw, vh, 16f / 9f)
        "4:3" -> forcedBox(vw, vh, 4f / 3f)
        "21:9" -> forcedBox(vw, vh, 21f / 9f)
        else -> { // 原始尺寸（默认）
            val s = minOf(vw / iw, vh / ih)
            iw * s to ih * s
        }
    }
    // v1.0.21：缩放因子是目标矩形相对视图的比例（dw/vw, dh/vh），
    // 不是相对视频原始尺寸——见上面注释。旧的 dw/iw、dh/ih 会把画面
    // 放大裁掉（1.0.20 的“自适应”实际是裁剪铺满的根因）。
    return VideoTransform(dw / vw, dh / vh, (vw - dw) / 2f, (vh - dh) / 2f)
}

/** 视图内能放下的最大给定比例矩形（宽、高），居中用。 */
private fun forcedBox(vw: Float, vh: Float, ratio: Float): Pair<Float, Float> {
    val w = minOf(vw, vh * ratio)
    return w to w / ratio
}

/**
 * v1.0.2 播放地址校验——这是 v1.0.1 点播放闪退的主因之一：
 * MediaItem.fromUri(空 Uri) 会直接抛 IllegalArgumentException（"Uri must not be empty"），
 * 而 v1.0.1 的 url 可能是空串/空白/含空格/非法字符的地址（MacCMS 详情解析出的地址
 * 没经过校验就直接进了播放器），异常抛在 LaunchedEffect 里无人接住，App 直接崩。
 * 修法：进播放器前先校验，不合格就不建播放任务，显示明确错误并可返回。
 */
/**
 * v1.0.17 B：挖孔左右统一边距——取 displayCutout 左右两边的较大值，两边
 * 都按它留。旧做法 displayCutoutPadding 只在挖孔所在的一边留边：两个横屏
 * 方向左右边距不对称，挖孔对侧的顶栏/底部会贴边、遮罩还盖不到，留一条
 * 没变暗的竖条。统一边距后两个方向左右完全一致。
 */
@Composable
private fun cutoutSide(): Dp {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    return with(density) {
        maxOf(
            cutout.getLeft(density, layoutDirection).toDp(),
            cutout.getRight(density, layoutDirection).toDp(),
        )
    }
}

/**
 * v1.0.73 (2)：导航栏下边距（忽略可见性）——沉浸全屏下系统栏已
 * 隐藏，navigationBars 下边距为 0，须用 IgnoringVisibility 取
 * 栏位本身的高度。navigationBarsIgnoringVisibility 是实验 API，
 * opt-in 收口在本函数内，不扩散到调用方。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun navBarBottomIgnoringVisibility(): Dp =
    WindowInsets.navigationBarsIgnoringVisibility
        .asPaddingValues().calculateBottomPadding()

/**
 * v1.0.73 (2)：频道列表拉手位置——竖屏居中贴左（CenterStart，
 * 不动）；横屏贴左下角（BottomStart），避开横屏后落在侧边
 * 中间的挖孔。纯函数，便于单测；真机目视仍须确认。
 */
internal fun channelListHandleAlignment(isLandscape: Boolean): Alignment =
    if (isLandscape) Alignment.BottomStart else Alignment.CenterStart

/**
 * v1.0.73 (2)：拉手是否压住挖孔的几何校核。横屏时挖孔在左缘
 * （旋转方向 A）或右缘（旋转方向 B）：
 * 方向 B——拉手在左缘、挖孔在右缘，横向无交叠，恒不压；
 * 方向 A——挖孔竖直居中、拉手贴底，只须拉手顶边不高于挖孔
 * 底边（竖直方向无交叠）。本函数只校方向 A 的竖直条件。
 * 参数均为 dp：screenHeightDp 为横屏屏高，handleHeightDp 为
 * 拉手实高，bottomOffsetDp 为底部留白（导航栏下边距 + 边距），
 * cutoutBottomDp 为挖孔底边到屏顶的距离。顶边恰好贴着挖孔
 * 底边（相等）算不压。
 */
internal fun channelListHandleClearsCutout(
    screenHeightDp: Float,
    handleHeightDp: Float,
    bottomOffsetDp: Float,
    cutoutBottomDp: Float,
): Boolean {
    val handleTopDp = screenHeightDp - bottomOffsetDp - handleHeightDp
    return handleTopDp >= cutoutBottomDp
}

/**
 * v1.0.74 (1)：拉手入口提示是否应开始——控制栏隐藏后拉手才
 * 作为入口提示再留 3 秒；控制栏显示/列表打开/锁定时不提示。
 * 纯函数，便于单测；LaunchedEffect 只按它置提示态。
 */
internal fun channelListHandleHintShouldShow(
    controlsVisible: Boolean,
    channelListOpen: Boolean,
    locked: Boolean,
): Boolean = !controlsVisible && !channelListOpen && !locked

/**
 * v1.0.74 (1)：拉手是否显示——列表未开、未锁定、提示态仍在
 * （控制栏隐藏后 3 秒内）。纯函数，便于单测。
 */
internal fun channelListHandleVisible(
    channelListOpen: Boolean,
    locked: Boolean,
    handleHint: Boolean,
): Boolean = !channelListOpen && !locked && handleHint

fun isPlayableUrl(raw: String, isLive: Boolean = false): Boolean {
    val u = raw.trim()
    if (u.isEmpty() || u.contains(" ") || u.contains("\n") || u.contains("\t")) return false
    // v1.0.29 P1：直播单独校验——解析接受 RTMP/RTSP，播放页以前却拒绝，
    // 导致这类频道一点就报“没有可播放地址”；局域网源（用户导入的）也放行。
    // 点播仍只认 http(s) 公网地址。
    val scheme = u.substringBefore("://", "").lowercase()
    if (isLive && (scheme == "rtmp" || scheme == "rtsp")) return true
    // v1.0.79：自家本机代理地址放行——解析成功的 HLS（带 Referer/Cookie 等
    // 验证头时 wrapForPlayer 改写成 http://127.0.0.1:端口/s/<id>）否则会被
    // 下面 validRemoteUrl 当内网地址拒掉，解析成功了也播不了（详情页点播放
    // 后播放器直接报“该集没有可播放地址”）；直播 isLive 时 allowLocal 已
    // 放行，不受影响，所以用户看到“直播能播、点播播不了”。
    if (LocalProxy.isProxyUrlShape(u)) return true
    if (!PageParser.validRemoteUrl(u, allowLocal = isLive)) return false
    return try {
        val uri = android.net.Uri.parse(u)
        (uri.scheme == "http" || uri.scheme == "https") && uri.host?.isNotEmpty() == true
    } catch (_: Exception) {
        false
    }
}

/**
 * v1.0.5：播放地址和 Referer 必须是一个状态（PlayTarget），不要两个
 * mutableState 分两次改（见 PlayerScreen 内 playTarget 处的注释）。
 * v1.0.48 修 1：从 PlayerScreen 局部类提到文件级——onRequestFullscreen
 * 签名要把它传出去（内嵌屏当时的 playTarget 为准，不要页面层旧快照），
 * 局部类不能出现在外围函数的签名里；Screens.kt / MainActivity.kt
 * 同包直接用（直播 onOpenChannel、详情 goFullscreenFromInline）。
 */
data class PlayTarget(
    val url: String,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
)

/**
 * 浮层式播放器（v1.0.7，按 GSYVideoPlayer / 影视仓 / 爱奇艺播放器逐项抄；
 * v1.0.15 阶段 3 按任务 §13–§19 重做手势与控制层）：
 * - 画面铺满，控制全浮在画面上，不在视频下方另排按钮；单击显示/隐藏，
 *   3 秒无操作自动隐藏（面板打开时不隐藏）
 * - 顶栏：返回 + 片名加集数 + 线路 + 清晰度；中间：后退 10 秒 / 播放暂停 /
 *   快进 10 秒；底部：进度条（已缓冲 + 已播放两色）+ 时间，下面一排选集 /
 *   倍速 / 画面比例 / 字幕 / 下一集（v1.0.17 C：底部行的“锁定”已删，
 *   锁定只保留左侧圆形锁按钮）
 * - 倍速/画面尺寸/选集/字幕点开后在画面内弹底部小面板选，不跳页；
 *   下一集只换集不退出播放页（页内重新解析该集地址）
 * - 双击画面暂停/继续；左右滑动快进快退（显示目标时间，松手才 seek）；
 *   长按 2 倍速，松手恢复；左半屏上下滑亮度、右半屏上下滑音量（侧边竖条）
 * - 锁定后只响应解锁；缓冲显示加载；出错显示原因 + “换线路”按钮
 * - 记住进度续播、自动下一集、外挂字幕（SRT/VTT/ASS，本地文件导入）
 * - 系统播放器（唯一内核）、真全屏、切后台暂停、旋转不重载都在
 */
    // v1.0.10：当前资源名是状态，不是进页参数——进页时取传入的 sourceName，
    // 自动换源/换线路成功时立即更新（见 attemptSwitch），顶栏副标题实时
    // 跟着变。v1.0.9 的根因：副标题只读进页参数，切换时从来没人更新它，
    // 所以切源后还显示旧名字（用户截图：切了还在显示“暴风资源”）。

@Composable
fun PlayerScreen(
    mod: Modifier,
    video: Video,
    ep: Int,
    startMs: Long = 0L,
    directUrl: String = "",
    sourceApi: String = "",
    sourceName: String = "",
    /** 详情页选的那条线路下标，切集时保持同一线路，不要每集跳回首选线路 */
    lineIdx: Int = 0,
    /** 详情页解析本集得到的 Referer（只在解析接口返回的 header 里才有，直链为空） */
    initialReferer: String = "",
    /** v1.0.37：详情页投屏按钮点进来时进页即打开投屏面板（"cast"，否则 ""）。 */
    initialPanel: String = "",
    /** v1.0.15 阶段 6：详情页解析本集得到的请求头（站点配置 + 解析接口返回） */
    initialHeaders: Map<String, String> = emptyMap(),
    /** v1.0.77：本次解析嗅探到的其它已验活直链（重试阶梯第一步用，
     * 见 MacCms.ResolveOutcome.candidates；全屏交接时丢掉——全屏屏
     * 只拿到 PlayTarget，没有这份列表，见 NOTES §71）。 */
    initialCandidates: List<String> = emptyList(),
    /** v1.0.12 直播模式：无总时长/不拖进度/“直播”标识/上下切频道（见 MainActivity） */
    isLive: Boolean = false,
    liveName: String = "",
    liveGroup: String = "",
    onPrevChannel: () -> Unit = {},
    onNextChannel: () -> Unit = {},
    onBack: () -> Unit,
    /** v1.0.37：换集回调带当前线路下标（集数，线路下标）——播放器内换了
     * 线路后切集不能跳回详情页选的线路（见 curLineIdx）。 */
    onEpChange: (Int, Int) -> Unit,
    /** v1.0.43 P0-2：播放页进页时的原始 id（调用方传 Screen.Player 的 s.id）。
     * video 可能是 videoById() 回退来的演示片，存历史一律用这个原始 id、
     * 且 video.id 与它不一致时拒绝写入；不传时默认 video.id（老调用点
     * 行为不变）。放末尾带默认值，不动前面位置参数的顺序。 */
    originalVideoId: String = "",
    /** v1.0.45：内嵌模式——详情页/直播页把同一个 PlayerScreen 嵌进 16:9
     * 小窗里复用（同一套引擎/解析/换源/看门狗/断点存档，不是第二套播放器）。
     * 内嵌时：不接系统返回（详情页/直播页自己管返回）、控制层 3 秒自动隐藏、
     * 不画中间大播放钮与锁（小窗里放不下，播放/暂停走底栏小图标按钮）、退出时
     * 不强制回竖屏（全屏交接靠 onRequestFullscreen 走 Screen.Player 入口）。
     * 全屏按钮在内嵌时不直接转横屏，改调 onRequestFullscreen 交给调用方。
     * v1.0.46：内嵌控制层全部改小图标（24dp 图标 + 40dp 热区，顶栏返回/
     * 标题/投屏/画中画/全屏，底栏播放/暂停、进度条 + 时间、下一集、选集、
     * 线路、倍速小字、画面、字幕；直播底栏是播放/暂停、上一台、下一台、
     * 画面、投屏、画中画、线路），不画大 pill；进度条改细（3dp 轨 /
     * 28dp 触控 / 10dp 滑块）；跳过按钮与字幕 cue 贴在底栏上方 92dp
     *（整页仍是 118dp），不顶到顶栏；选项面板只改大小样式（卡片收小、
     * 行高收紧、当前项打勾/高亮，内嵌时不溢出小窗），功能与开关逻辑不动。
     * v1.0.70 (4)：内嵌控制层按竖屏新设计预览改玻璃语言（PlayerGlass.kt
     * 的共享组件，点播与直播同一套）：顶栏只剩返回（点播）+ 标题，底行
     * 点播是下一集/倍速/选集/“更多”靠左 + 全屏靠右，直播是上一台/下一台/
     * “更多”靠左 + 全屏靠右，其余入口收进“更多”小卡；播放/暂停只留中央
     * 一个大玻璃钮，不再进底行；电影时顶栏标题只剩片名、底行下一集与选集
     * 钮一并隐藏。 */
    embedded: Boolean = false,
    /** v1.0.45：内嵌时点全屏的回调（当前 PlayTarget、当前位置毫秒，
     * 总时长毫秒）——调用方按传进来的 PlayTarget（内嵌屏当时的地址/
     * Referer/请求头）构造全屏入口，不要用页面层旧快照（attemptSwitch/
     * tryNextLiveSameName 改 playTarget 后页面层快照还是旧地址，key
     * 对不上即新建引擎真重缓冲，见 NOTES §41 真因 1，v1.0.48 修 1）。
     * 调用方先把位置写进同一份 history，再走 Screen.Player 入口从该位置起播。 */
    onRequestFullscreen: ((PlayTarget, Long, Long) -> Unit)? = null,
    /** v1.0.45：从内嵌点全屏进来时进页即转横屏（Screen.Player.startLandscape
     * 透传）；竖屏点播放进页仍是竖屏（v1.0.44），本标志只在内嵌全屏交接时为真。 */
    initialFullscreen: Boolean = false,
    /** v1.0.46：直播小窗内“线路”小图标的回调（切到同名频道下一条地址，
     * 与小窗下方“换线路”pill 同一条逻辑，见 Screens.kt LiveScreen）——
     * 点播没有它（null 时不画线路钮）；只在有多条同名地址时由调用方传入。 */
    onNextLine: (() -> Unit)? = null,
    /** v1.0.70 (4)：总时长读出后的回调（毫秒，只在 dur 首次 > 0 时调一次，
     * 调用方用它补详情页播放中的片名信息行“年份 · 类型 · 片长”里的片长；
     * 不传时不回调，老调用点行为不变）。 */
    onDurationKnown: ((Long) -> Unit)? = null,
) {
    val ctx = LocalContext.current
    val activity = ctx as? Activity
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    // v1.0.17 B：挖孔左右统一边距（两个横屏方向一致，见 cutoutSide）。
    val side = cutoutSide()
    // v1.0.73 (2)：横屏时频道列表拉手贴左下角，底部留出导航栏
    // 安全区——沉浸全屏下系统栏已隐藏，navigationBars 下边距为
    // 0，须用 IgnoringVisibility 取栏位本身的高度，再加 12dp
    // 边距（与 v1.0.11 锁按钮的 side + 12dp 同一量级的边距）。
    val navBarBottom = navBarBottomIgnoringVisibility()
    // v1.0.44 竖屏进页：横竖屏判断（返回键与全屏按钮共用；进页不再强制横屏，
    // 按当前方向进，见下面 enterFullscreen/exitFullscreen）。
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    // v1.0.44 竖屏进页：底栏竖屏横滑的滚动状态——必须无条件 remember（不能
    // 写进 if/else 分支里，横竖屏切换时 remember 调用顺序会变）。
    val bottomRowScrollState = rememberScrollState()
    // v1.0.15 阶段 3：默认倍速/画面比例/自动下一集/记住进度/跳过秒数读
    // 设置（AppSettings，阶段 7 的设置页再画 UI；首次读异步，先用缺省值）。
    val playSettingsSpeed by AppSettings.playSpeed.collectAsState()
    val playSettingsAspect by AppSettings.playAspect.collectAsState()
    val playSettingsAutoNext by AppSettings.playAutoNext.collectAsState()
    val playSettingsRemember by AppSettings.playRememberProgress.collectAsState()
    val playSettingsSkip by AppSettings.playSkipSeconds.collectAsState()
    // v1.0.43 P1-17：三处本地值是进页时从设置读的快照（无 key 的 remember，
    // 取舍：播放中途在设置页改值不同步进当前页，与 P1-17 修法一致——播放器
    // 内点选才持久化回设置；见下面面板点选处的 AppSettings.setPlay*）。
    // v1.0.43 P2-0：quality 已删（没有任何 UI 能改它，纯死状态；演示片
    // 兜底两处改传常量 "流畅"）。
    var speed by remember { mutableFloatStateOf(playSettingsSpeed) }
    var aspect by remember { mutableStateOf(normalizeAspect(playSettingsAspect)) }
    // v1052 part1 P1-05：设置里的画面比例一变就同步到本屏 aspect——aspect
    // 是无 key 的 remember，另一屏（全屏/内嵌）的面板改了比例只写设置，
    // 本屏还停在旧值，切屏回来就丢。与上面 P1-17 的快照取舍不同：比例是
    // 两屏共用的显示状态，须跟设置走；设置页改值也会跟进，是同一机制。
    LaunchedEffect(playSettingsAspect) {
        aspect = normalizeAspect(playSettingsAspect)
    }
    // v1.0.43 P0-2：存档用的原始 id（见参数 originalVideoId）。
    val archiveVideoId = originalVideoId.ifEmpty { video.id }
    /** 存历史统一入口：ep 与 pos 同源（调用方保证），且 video.id 与原始
     * id 不一致时拒绝写入（回退演示片不许反写历史）。 */
    fun saveHistoryIfValid(
        posMs: Long,
        durMs: Long,
        epNo: Int,
        historyEngine: PlayEngine? = null,
        historyVideoId: String = archiveVideoId,
    ) {
        if (!shouldSaveHistory(historyVideoId, video.id)) return
        // v1.0.117：共享引擎还没 load 本影片本集时，它的位置是上一部
        // 的，绝不能存进本片历史（否则下次按自己的历史续播也会串）。
        // 旧集引擎 dispose 时按它实际 load 过的身份存，仍可落旧集断点。
        if (historyEngine != null &&
            !SharedEngineHolder.wasLoadedAs(historyEngine, historyVideoId, epNo)
        ) return
        try {
            // v1.0.118：标题/海报只在存的就是本页这部片时才带——按旧
            // 身份存断点时带本页标题会把两部片的历史元数据串在一起。
            val sameFilm = historyVideoId == archiveVideoId
            Repo.saveHistory(
                historyVideoId, posMs, durMs, epNo,
                if (sameFilm) video.title else "",
                if (sameFilm) video.pic else "",
                if (sameFilm) video.type else "",
                if (sameFilm) video.genre else "",
            )
        } catch (_: Exception) {
        }
    }
    // v1.0.20：TextureView transform 的输入——视频原始尺寸（引擎回调推过来）
    // 与视图尺寸（onGloballyPositioned 量）；textureViewRef 供 transform
    // effect 用。换集时 loadEpisode 把 videoSize 清零，等新尺寸回调。
    var videoSize by remember { mutableStateOf(0 to 0) }
    var viewSize by remember { mutableStateOf(IntSize.Zero) }
    // v1.0.50：单 TextureView——引用归 SharedVideoSurface 所有（三个
    // PlayerScreen 共用同一实例），这里直接 alias 它的 viewState，不再
    // 每屏一个 remember；以下所有读 textureViewRef.value 的地方（transform
    // effect、500ms 轮询、dispose）都不用改。
    val textureViewRef = SharedVideoSurface.viewState
    // v1.0.21 A：正在 seek 的标志——seekTo 是异步的，发出后、位置实际跳变前，
    // 位置在旧值上冻住 + 正在缓冲，看门狗必须暂停（见下面轮询传给
    // StallDetector.onTick 的 seeking 参数）；位置一动轮询就把它清掉
    // （下面 `if (pos != lastPos)` 那一处），StallDetector 内部的位置
    // 变化分支清的是它自己的暂停计时。所有 seek 都走 doSeek（在 poke() 旁定义），
    // 不直接调 engine.seekTo。
    var seeking by remember { mutableStateOf(false) }
    // v1.0.15 阶段 3：控制层改成两态（显示/隐藏），单击切换，4 秒无操作
    // 自动隐藏（面板打开时不隐藏）。v1.0.9 的三态（全展开/简洁/全隐藏）
    // 与任务“单击呼出/隐藏控制层，4 秒无操作自动隐藏”不符，简洁态已删。
    var controlsVisible by remember { mutableStateOf(true) }
    // v1.0.10：面板只剩三种——speed（只调倍速）、aspect（只选画面尺寸）、
    // episodes（选集 + 连播开关）。settings 面板已删（倍速里不许再掺画面
    // 尺寸、连播、清晰度等别的选项，用户点名）。
    // speed | aspect | episodes | subtitle | cast | line | ""
    // v1.0.78 C 组新增面板：info（影片信息，只读）、settings（播放设置，
    // 核心/解码/倍速/画面比例四行）。
    var panel by remember { mutableStateOf(initialPanel) }
    // v1.0.78 C 组：当前集是否走了 parse（操作行 Parse 格的显示条件，
    // 只在 loadEpisode / attemptSwitch 的解析成功路径里写回；详情直给
    // 地址与预加载命中不写，保持上一次的值，不猜）。
    var usedParse by remember { mutableStateOf(false) }
    // v1.0.78 C 组：当前片是否已收藏（顶栏 keep 星标态，读 Repo 真实收藏；
    // favorites 是 mutableStateListOf，收藏变化即重组）。
    val isKept = Repo.favorites.contains(archiveVideoId)
    // v1.0.72：直播全屏频道列表——当前频道是 PlayerScreen 内部状态（进页
    // 参数 liveName/liveGroup/directUrl 只作初始值；全屏里原地换台后它们
    // 还是旧台，标题/分组/线路/EPG 一律读这里，不读参数）。
    // 初始值按地址找（最准），找不到按台名找，再找不到按参数拼一个
    // （Repo.liveChannels 还没拉回来时，台名/分组/地址仍是对的）。
    var curLiveChannel by remember {
        mutableStateOf(
            if (!isLive) null
            else Repo.liveChannels.firstOrNull { it.url == directUrl }
                ?: Repo.liveChannels.firstOrNull { liveName.isNotEmpty() && it.name == liveName }
                ?: LivePlaylist.LiveChannel(liveName.ifEmpty { video.title }, directUrl, liveGroup),
        )
    }
    // 当前台名（派生值，每轮组合重算；tryNextLiveSameName、顶栏标题、
    // 底部节目行、信息卡都读它，不读进页参数）。v1.0.79：curLiveGroup 删掉——
    // 它只被直播操作行的分组名格用，格子改名“换台”后不再有人读。
    val curLiveName = curLiveChannel?.name ?: liveName.ifEmpty { video.title }
    // v1.0.72：频道列表面板开/关 + 5 秒计时（打开时即开始计时，面板内
    // 的点按/滚动/搜索/换组调 pokeChannelList() 重置；见下面的 effect）。
    var channelListOpen by remember { mutableStateOf(false) }
    var channelListTick by remember { mutableIntStateOf(0) }
    // v1.0.74 (1)：拉手入口提示态——控制栏隐藏后拉手只留 3 秒
    // （LIVE_CONTROLS_AUTO_HIDE_MS）然后藏起来；控制栏再显示/
    // 开列表/锁定即藏（见控制栏自动隐藏 effect 后的 LaunchedEffect）。
    var channelListHint by remember { mutableStateOf(false) }
    // v1.0.72：右上角节目信息卡开/关（顶栏信息钮打开，打开频道列表时关掉；
    // ×/→/Esc/返回关闭）。
    var infoCardOpen by remember { mutableStateOf(false) }
    // v1.0.72：切台 OSD（台号 + 台名 + 当前节目，约 2.3 秒）+ 计时。
    var channelOsd by remember { mutableStateOf<LiveChannelOsd?>(null) }
    var channelOsdTick by remember { mutableIntStateOf(0) }
    // v1.0.72：面板搜索框是否正聚焦（聚焦时键盘 ↑↓ 留给输入框移光标，
    // 不换台；见根 Box 的 onPreviewKeyEvent）。
    var liveSearchFocused by remember { mutableStateOf(false) }
    // v1.0.72：直播全屏键盘焦点的持有者——根 Box 挂 focusRequester；
    // 进全屏直播 / 列表关闭后焦点要回根 Box（搜索框拿走焦点后列表一关
    // 输入框就没了，焦点不回来键盘 ↑↓/← 就收不到，见下面的 effect）。
    val liveKeyFocus = remember { FocusRequester() }
    // v1.0.72：直播 EPG（频道列表/底部节目行/信息卡共用）——原始分片
    // （EpgCache 拉回）与按频道算好的当前/下个节目；epgNowMs 是重算
    // 时的“现在”（进度条按它算，60 秒 ticker 推一次）。
    var epgFetchedParts by remember { mutableStateOf<List<EpgPartIndex>>(emptyList()) }
    var epgByChannel by remember { mutableStateOf<Map<String, Pair<EpgProgramme?, EpgProgramme?>>>(emptyMap()) }
    var epgTick by remember { mutableIntStateOf(0) }
    var epgNowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // v1.0.18：选集面板分组状态（沿用详情页逻辑：超过 50 集才分组，
    // 每 50 集一档；正序/倒序只在分组时出现）。
    var epGroup by remember { mutableIntStateOf(0) }
    var epDesc by remember { mutableStateOf(false) }
    var autoPlay by remember { mutableStateOf(playSettingsAutoNext) }
    // v1.0.9：播到最后一集的提示（不要卡在最后一帧没反应）
    var endedNotice by remember { mutableStateOf(false) }
    // v1.0.10：弹幕按钮整个删掉（用户点名），连带提示状态一起删。
    // v1.0.9：MediaPlayer 原生缓冲进度（0..100），进度条已缓冲段用它画
    val bufferedPctState = remember { mutableIntStateOf(0) }
    var bufferedPct by bufferedPctState
    var curSourceName by remember { mutableStateOf(sourceName) }
    // v1.0.37：播放器内当前线路下标（构造参数 lineIdx 是进页时的初始值；
    // keyed remember：主界面重建播放页传新 lineIdx 时自动跟新值）。
    // 解析/预加载/换集都读它，换线路后切集不再跳回详情页选的线路。
    var curLineIdx by remember(lineIdx) { mutableIntStateOf(lineIdx) }
    // v1.0.7 锁定（GSY/爱奇艺做法）。
    // v1.0.12：锁的行为按用户最新要求改回商业播放器做法（爱奇艺/腾讯视频）——
    // 注意这与 v1.0.9 的要求相反：v1.0.9 时他明确要求“锁定后锁不要消失、
    // 一直显示在播放器上”，v1.0.10 就是按那个做的；现在他反过来认为点了锁
    // 之后锁一直显示在画面上是错的。按最新要求：点锁后锁图标只短暂显示
    // 确认一下（2.5 秒），然后随控制栏一起自动隐藏，锁定播放时画面保持
    // 干净；想解锁时点一下屏幕，锁图标再出现，点它解锁。画面上不许再有
    // 永久悬浮的锁图标。
    var locked by remember { mutableStateOf(false) }
    // 锁图标当前是否可见 + 短暂显示的触发计数（点锁/点屏幕时 +1）
    var lockVisible by remember { mutableStateOf(false) }
    var lockFlashTick by remember { mutableIntStateOf(0) }
    // v1.0.43 P2-17：pos/dur/bufferedPct/subtitles 用显式 State 持有者，
    // 500ms 轮询写它们时只重组读它们的进度条/时间行/字幕小作用域
    // 不再触发整页重组；本页其他地方读 pos/dur 仍走下面的委托属性。
    val posState = remember { mutableLongStateOf(0L) }
    var pos by posState
    val durState = remember { mutableLongStateOf(0L) }
    var dur by durState
    // v1.0.106：点播详情里播直播流（虎牙 flv）识别——时长异常后置真，
    // 按直播处理（不拖进度/不跳过/跑完不切源/看门狗不按点播判定）。
    var detectedLive by remember { mutableStateOf(false) }
    // v1.0.43 P1-18：playing 初始 false，直到首个 onPlayingChanged(true)
    // 才变真——加载中点暂停在 SysEngine 侧记下来（pendingPlayWhenReady），
    // 不再出现“初始 true + onPrepared 无条件 start”的假播状态。
    var playing by remember { mutableStateOf(false) }
    // v1052 part1 P1-02/P1-03：用户手动暂停意图——togglePlay()（按钮/
    // 双击/PiP 拨动，唯一的用户播停入口）写它；load effect 起播后若它
    // 为真立即 engine.pause()（同集换源/重试不丢暂停意图），缓冲看门狗
    // 与直播断流检查凭它冻结；真正换集/换台时清零（新内容默认自动播）。
    // 生命周期的 ON_PAUSE/ON_STOP 后台暂停不写它（那是系统行为）。
    var userPaused by remember { mutableStateOf(false) }
    // v1.0.72 决定②：切后台暂停标志——ON_PAUSE 监听（非画中画时）调
    // engine.pause() 的同时置真，ON_RESUME 置假；userPaused 只记用户
    // 手动播停，不写它（见上）。无进展看门狗凭它排除后台暂停态——
    // 后台 45 秒位置不动是系统停住的，不是卡死；且后台开火走
    // attemptSwitch 会在用户没看着时换线、load 后自动出声。
    var backgroundPaused by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    // v1.0.40：加载时实时网速（画在转圈下面，见下面 ticker 与 loading
    // 覆盖层）；空串 = 没采到样，不显示速度，只写“正在加载…”。
    var speedText by remember { mutableStateOf("") }
    // v1.0.24 网速埋点（只记 Logcat，不上界面）：点播→首帧耗时分两段记——
    // 解析段（loadEpisode 起 → 地址到手）与起播段（地址到手 → 首帧渲染）；
    // bufferingCount 记 MEDIA_INFO_BUFFERING_START 进缓冲的次数（seek
    // 引起的也算，首帧前那次是起播缓冲）；StallDetector 的 stallCount
    // 是位置冻住 ≥2 秒的卡顿次数。看日志：adb logcat -s PlaySpeed。
    var playStartMs by remember { mutableLongStateOf(0L) }
    var resolvedAtMs by remember { mutableLongStateOf(0L) }
    var firstFrameDone by remember { mutableStateOf(false) }
    // v1.0.101：健康分 +1 等首帧再记（解析拿到死地址不加分）。
    // v1.0.116：pending 带代次+目标地址，快线路也等首帧——旧写法
    // 只在 onFirstFrame 消费，复用/轮询先置 firstFrameDone 时
    // pending 漏到下一集/下一源误记分，快线路解析成功即记。
    var pendingHealthApi by remember { mutableStateOf("") }
    var pendingHealthGen by remember { mutableIntStateOf(-1) }
    var pendingHealthUrl by remember { mutableStateOf("") }
    var pendingFastLine by remember { mutableStateOf<Pair<String, String>?>(null) }
    // v1.0.116：换集解析失败的目标集（curEp 已恢复旧集，重试须
    // 重试目标集不是旧集）。
    var failedTargetEp by remember { mutableIntStateOf(0) }
    var bufferingCount by remember { mutableIntStateOf(0) }
    // v1052 part1 P2-03：音量初始值读系统音量（STREAM_MUSIC 当前值 /
    // 最大值），不再写死 0.5f——否则系统音量 20% 时滑条一碰就跳到一半。
    // 读不到（无 AudioManager/异常）才回落 0.5f。
    var volume by remember {
        mutableFloatStateOf(
            try {
                val audioMgr = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val max = audioMgr.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                (audioMgr.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max).coerceIn(0f, 1f)
            } catch (_: Exception) {
                0.5f
            }
        )
    }
    // v1.0.16 P0-2：亮度手势基线 = 进场时的系统/窗口亮度，不许写死 0.6f
    // （用户晚上系统亮度 0.15 时，左半屏一滑就抬到 0.6 附近、屏幕突然变亮）。
    // 进场只读、不写窗口（BrightnessHelper.resolveBaseline 是纯换算）；
    // entryBrightness 是进场前窗口值（-1 = 跟随系统），退出播放器时恢复它
    // （见下面的 DisposableEffect(Unit)）。
    // v1.0.116：进场方向，退出时恢复它（不再强制锁竖屏带回首页）。
    val entryOrientation: Int = remember {
        try { activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        catch (_: Exception) { ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    val entryBrightness: Float = remember {
        try {
            activity?.window?.attributes?.screenBrightness ?: -1f
        } catch (_: Exception) {
            -1f
        }
    }
    var brightness by remember {
        mutableFloatStateOf(
            try {
                val sys = try {
                    Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS)
                } catch (_: Exception) {
                    128
                }
                BrightnessHelper.resolveBaseline(entryBrightness, sys)
            } catch (_: Exception) {
                0.6f
            }
        )
    }
    // 上下滑动调音量/亮度时才出现的中央临时提示（label, 0..1）
    var overlay by remember { mutableStateOf<Pair<String, Float>?>(null) }
    var overlayTick by remember { mutableIntStateOf(0) }
    // v1.0.8：提示放侧边——false=左侧（亮度），true=右侧（音量）
    var overlayRight by remember { mutableStateOf(false) }
    // v1.0.15 阶段 3：中央闪示（双击暂停/继续、长按 2x、横向滑动目标时间
    // 共用；双击快进/快退的旧 seekFlash 已删，seek 改走横向滑动）。
    // 每次交互都 +1，让自动隐藏的 4 秒计时重算
    var controlsTick by remember { mutableIntStateOf(0) }
    // 播放错误（地址无效 / 播流失败）：显示错误而不是闪退
    var playerError by remember { mutableStateOf<String?>(null) }
    // v1.0.15 阶段 3：外挂字幕（SRT/VTT/ASS，见 Subtitle.kt）——用户从
    // 本地文件导入，解析失败只报原因、不影响播放；当前 cue 按 pos 实时算。
    // v1.0.43 P2-17：字幕列表的 State 持有者（见 posState 注释），字幕 cue
    // 文本只在 PlayerSubtitleCue 小作用域里读 pos/subtitles。
    val subtitlesState = remember { mutableStateOf<List<SubtitleCue>>(emptyList()) }
    var subtitles by subtitlesState
    var subtitleName by remember { mutableStateOf<String?>(null) }
    var subtitleError by remember { mutableStateOf<String?>(null) }
    // 横向滑动 seek：拖动中的目标时间（null = 不在拖动）
    var dragSeekTarget by remember { mutableStateOf<Long?>(null) }
    // 长按 2 倍速：松手恢复的原倍速。
    // v1.0.44 P2-22a：suppressTap 已删——点按/双击改手写判定后，长按松手
    // 直接跳过点按处理，不再靠这个标志在 onTap 里拦一次。
    var prevSpeed by remember { mutableFloatStateOf(1.0f) }
    // v1.0.43 P1-21：外层长按任务的句柄（拖动与长按是两个 pointerInput
    // 作用域，靠这个共享引用互斥：拖动方向一确定就取消长按任务）。
    val longPressJobRef = remember { AtomicReference<Job?>(null) }
    // v1.0.43 P2-0：wasPlayingBeforeBackground 已删（只写不读，注释自称
    // “只记录、不自动续播”；切后台暂停逻辑不依赖它）。
    // v1.0.27：画中画状态——isInPip 为真时只留画面（全部控件、转圈、
    // 提示都收起，播放/暂停走小窗的系统按钮）。
    // v1.0.44 返回键不进画中画：returnedFromPip 已删——它只为“刚从小窗
    // 回来那一次按返回不再进小窗”服务，返回键不再进画中画后无处再读，
    // poke() 里的清掉与画中画监听里的置位一并清掉（全仓 grep 零残留）。
    var isInPip by remember { mutableStateOf(false) }
    // v1.0.27：投屏（DLNA）状态——设备列表、扫描中、提示、已投设备、
    // 待确认的设备（需要请求头的流先警告，用户点“仍要投”才发）。
    var castDevices by remember { mutableStateOf<List<DlnaDevice>>(emptyList()) }
    var castScanning by remember { mutableStateOf(false) }
    var castStatus by remember { mutableStateOf<String?>(null) }
    var castTarget by remember { mutableStateOf<DlnaDevice?>(null) }
    var castPendingDevice by remember { mutableStateOf<DlnaDevice?>(null) }
    var castJob by remember { mutableStateOf<Job?>(null) }
    // v1.0.43 P2-20：投屏发现代号——每次点“重新搜索”+1，只有最新一次
    // 扫描的结果能写回 castDevices；旧扫描回来时直接丢弃（DlnaCast.kt
    // 的 discover 本身不可取消，见 startCastScan 注释，那部分不在本次
    // 三个文件范围内，需总负责人另排）。
    var castScanGen by remember { mutableIntStateOf(0) }
    // v1.0.15 阶段 3：外挂字幕文件选择器（*/*，按后缀分发解析；上限 2MB）。
    // v1.0.43 P1-25：先用 contentResolver.query(OpenableColumns.SIZE) 查
    // 大小，超限直接拒；SIZE 拿不到时读流仍用 readSubtitleBytes 限长（读满
    // 2MB+1 即停），不大文件先占满内存；读到的字节再按 UTF-8/GBK 解码
    //（v1.0.47 P1-5，见下面 subtitlePicker）。
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val name = runCatching {
                    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getString(0) else null
                    }
                }.getOrNull() ?: "字幕文件"
                val size = runCatching {
                    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                        if (c.moveToFirst()) c.getLong(0) else null
                    }
                }.getOrNull()
                // v1052 part5 P2-18：超限文案按 SUBTITLE_MAX_BYTES 拼
                //（与 Subtitle.kt:127 同款），不再写死上限文案——
                // 上限改了旧文案即撒谎。SIZE 是字节，与常量单位一致。
                if (size != null && size > SUBTITLE_MAX_BYTES) throw IllegalStateException(
                    "字幕文件太大（超过 ${if (SUBTITLE_MAX_BYTES >= 1_000_000) "${SUBTITLE_MAX_BYTES / 1_000_000}MB" else "${SUBTITLE_MAX_BYTES / 1_000}KB"}）",
                )
                // v1.0.47 P1-5：先按字节限长读，再按 UTF-8/GBK 解码
                //（decodeSubtitleBytes：先判 UTF-8 BOM，再严格试 UTF-8，
                // 失败回退 GBK）——以前 bufferedReader() 默认只认 UTF-8，
                // GBK/GB2312 中文字幕全文乱码。
                val text = ctx.contentResolver.openInputStream(uri)?.use { input ->
                    decodeSubtitleBytes(readSubtitleBytes(input, SUBTITLE_MAX_BYTES))
                } ?: throw IllegalStateException("打不开这个文件")
                val cues = parseSubtitle(text, name)
                withContext(Dispatchers.Main) {
                    if (cues.isEmpty()) {
                        subtitleError = "没有解析出字幕：${name}（确认是 SRT/VTT/ASS 文件）"
                    } else {
                        subtitles = cues
                        subtitleName = name
                        subtitleError = null
                        // v1.0.47 P2-4：导入字幕同步写会话持有者，交接后新屏
                        // 进场回填，不用重新导入。
                        PlayerSessionState.subtitles = cues
                        PlayerSessionState.subtitleName = name
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { subtitleError = "字幕导入失败：${e.message ?: "未知错误"}" }
            }
        }
    }

    // v1.0.47 P2-4/P2-13：组合进场时从会话持有者回填字幕/投屏目标——
    // 持有者里有、本地是空的才回填（本地已有以本地为准，不覆盖）；
    // 只做内存级持有，不写盘。用户导入/清除字幕、连接/断开投屏时
    // 同步写持有者（见 subtitlePicker / tryCastTo / stopCastNow /
    // “清除字幕”按钮）。
    LaunchedEffect(Unit) {
        if (subtitles.isEmpty() && PlayerSessionState.subtitles.isNotEmpty()) {
            subtitles = PlayerSessionState.subtitles
            subtitleName = PlayerSessionState.subtitleName
        }
        if (castTarget == null && PlayerSessionState.castTarget != null) {
            castTarget = PlayerSessionState.castTarget
        }
    }

    // v1.0.5：播放地址和 Referer 必须是一个状态（PlayTarget），不要两个
    // mutableState 分两次改——v1.0.4 里 attemptSwitch 先改 playReferer 再改
    // playUrl，中间一次重组会重建播放器（旧的释放）而 playUrl 还是旧值，
    // LaunchedEffect(playUrl) 在已释放的播放器上 setMediaItem/prepare 抛
    // IllegalStateException，被 catch 统一标成地址问题，地址本身明明
    // 是对的（多喜一家人第 14 集直链 JVM 实测 2ms 解析通过、主列表 200）。
    // 现在一次赋值同时换地址和 Referer，播放器重建与播新地址原子发生。
    // v1.0.15 阶段 6：请求头也进同一个原子状态（站点配置 + 解析接口返回
    // 的 header）：直链的 Referer 为空，但 Cookie 可能非空；换源只换
    // 地址不换头，防盗链的站会 403。引擎按整个 PlayTarget 重建（见下）。
    // v1.0.48 修 1：PlayTarget 从局部类提到文件级——onRequestFullscreen
    // 签名要把它传出去（内嵌屏当时的 playTarget 为准，不要页面层旧快照），
    // 局部类不能出现在外围函数的签名里；Screens.kt / MainActivity.kt 同包直接用。
    var playTarget by remember {
        mutableStateOf(
            PlayTarget(
                directUrl.ifEmpty { DemoStreams.urlFor("流畅", ep) },
                initialReferer,
                initialHeaders,
            ),
        )
    }
    // v1.0.72：同名线路（同一台的多条地址）与当前地址是第几条（派生值；
    // 换台/换线路即重算，见 liveLineIndexForUrl；必须放在 playTarget
    // 声明之后，Kotlin 局部 val 不允许先用后声明）。
    val effLive = isLive || detectedLive ||
        LiveStreamDetect.hasLiveHint(playTarget.url, video.title, curSourceName)
    val liveSameNameLines = if (isLive) Repo.liveChannels.filter { it.name == curLiveName } else emptyList()
    val liveLineIdx = liveLineIndexForUrl(liveSameNameLines, playTarget.url)
    // v1.0.72：同名线路条数（“更多”菜单与底部节目行/信息卡的“线路 x/共 y 条”共用）。
    val liveLineCount = liveSameNameLines.size
    // 自动换源提示（按真实原因写，见 switchNoticeFor/switchToSourceNoticeFor，
    // v1.0.72：超时/卡住/反复缓冲/失败各写各的，不许把慢写成超时），切完所有源才报失败
    var switchNotice by remember { mutableStateOf<String?>(null) }
    var switching by remember { mutableStateOf(false) }
    // v1.0.84：自动换线梯子的代次与任务句柄——手动换线/换集/重试必须
    // 立即作废在途的梯子，否则它后到的写回会把手动选的线路盖掉（或盖
    // 一个错误页上去）。代次只在主线程改；梯子写回前先对代次，过期就
    // 整段丢弃（连 switching=false 都不写——新代次的梯子可能已接管）。
    var switchGeneration by remember { mutableIntStateOf(0) }
    var switchJob by remember { mutableStateOf<Job?>(null) }
    // v1.0.85：loadEpisode 代次+任务——快速换集/换线时旧解析后到
    // 写回会覆盖新选择；每次 loadEpisode 代次+1 并取消旧任务，
    // 写回前对代次，手动选择永远优先。
    var loadGeneration by remember { mutableIntStateOf(0) }
    var loadJob by remember { mutableStateOf<Job?>(null) }
    // v1.0.87：下一集预加载任务句柄——手动换集/换线时先取消它，
    // 不让后台预加载占着 WebView 嗅探单许可挡正式解析。
    var preloadJob by remember { mutableStateOf<Job?>(null) }
    // 已试过的地址（去重，避免在几条死链之间来回切）
    val triedUrls = remember { mutableSetOf<String>() }
    // v1.0.100：本轮已嗅探过的失败直链（每址只嗅一次，防循环；
    // 换集/手动换线/重试窗口重置时清，见 attemptSwitch）。
    val sniffedFailedUrls = remember { mutableSetOf<String>() }
    // v1.0.47 R5：直播/点播 Exo 兜底名单已从实例级 remember 提升到
    // SharedEngineHolder 的 App 级集合（noteExoFallback/clearExoFallback/
    // isExoFallback，按地址记）——内嵌切 Exo 后点全屏，新屏不再重建系统
    // 内核重缓冲（bug 2 的 S3）；本文件不再持有这两份名单。
    // v1.0.31 内核选择（见 ExoEngine.needsExoEngine）：直播走探针路由 +
    // 直播兜底名单；点播默认系统内核，只看点播兜底名单（该地址系统内核
    // 已失败过一次）。engineKind 是纯派生值（不另存 state）：换台/
    // 换集改 playTarget 即重算，旧地址的兜底不带到新地址上。
    // v1.0.71 ⑦：解码方式也进派生——点播软解档直接走 Exo（跳过系统
    // 内核），自动/硬解档仍系统先播。decodeMode 用 collectAsState 订阅，
    // 设置页一改这里就重算：只有引擎种类翻转（系统 ⇄ Exo）时
    // remember(playTarget, playerEpoch, engineKind) 才重建引擎；同种
    // 引擎内改档（自动 ⇄ 硬解，或已在 Exo 上改档）不重建，下一次解码器
    // 初始化（换集/换线/重试）时 DecodeModeSelector 按新档选解码器。
    // v1.0.71 ⑧：播放器核心也进派生——useExoEngine 改由
    // resolvePlaybackPlan（核心，解码）定：系统档永远不走 Exo（连兜底
    // 名单里的地址也不翻转），Exo 档起播即 Exo，自动档沿用 ⑦ 的行为。
    // 直播不读它（needsExoEngine 的直播分支只看探针与兜底名单）。
    // v1.0.75：两路决策改走 resolveEngineKind（见 ExoEngine.kt）——
    // 其余档仍按 needsExoEngine 走 Exo/系统两路。
    // engineKind 进 remember key 与 engineKeyFor：改档即重建引擎；
    // 同种引擎内改档（自动 ⇄ 系统档下的系统内核）不重建，下次起播才生效。
    // useExoEngine 是派生布尔，旧调用点（兜底/预加载/报错分流）不动。
    // 注意：必须放在 engineCallbacks.onError 之前声明——onError 的
    // 兜底分支要读它，Kotlin 局部 val 不允许先用后声明。
    val decodeMode by AppSettings.playDecodeMode.collectAsState()
    val engineMode by AppSettings.playEngineMode.collectAsState()
    // v1.0.77：自动换线开关（TVBoxOS HawkConfig.AUTO_SWITCH_LINE 同款，
    // 默认开）——关了自动换线/换源都不走，手动换线不受影响。
    val autoSwitchLine by AppSettings.playAutoSwitchLine.collectAsState()
    val engineKind = resolveEngineKind(
        isLive,
        playTarget.url,
        LiveProbeCache.get(playTarget.url.trim()),
        decodeMode = decodeMode,
        engineMode = engineMode,
    )
    val useExoEngine = engineKind == EngineKind.EXO
    // v1.0.71 ⑧：播放信息里的引擎名按 playbackEngineLabel 写（纯函数，
    // 见 ExoEngine.kt）——点播 Exo 带核心／解码（如 Exo（自动／自动））、
    // 点播系统档带“解码：不适用”、直播只写实际内核（不带两档）。
    val engineLabel = playbackEngineLabel(isLive, useExoEngine, engineMode, decodeMode)
    // v1.0.43 P0-8：直播断流重试状态机（按地址存在持有者层，不随
    // PlayerScreen 重建 / playerEpoch / load effect 重建；清零只在真正
    // 换地址/同名切换成功/手动重试/位置前进时，见 liveStallRetry 与
    // tryNextLiveSameName）。放 tryNext 前面声明——tryNext 成功时要调
    // 它的 reset()，Kotlin 本地函数不能用后面才声明的状态。
    // v1052 part1 P2-05：每轮组合直接从持有者取（同一地址跨屏共用一份
    // 计数，切屏重建不再归零；换地址按新地址重计）。
    val liveStallState = SharedEngineHolder.liveStallStateFor(playTarget.url)
    // v1.0.43 P1-23：onPlayingChanged(true) 重置卡顿检测的门（新地址首播
    // 或用户主动恢复才重置，缓冲翻转不重置）。
    val stallResetGate = remember { StallResetGate() }
    // v1.0.25 直播同名重试：同名频道常有多个地址（如 iptv4.txt 里
    // “电影刘德华”有多个同名条目），一个地址播不了就试下一个同名
    // 地址，试完同名全部才报失败。返回 true 表示已切到下一个地址重试。
    // 纯查表 + 改 playTarget（改它即重建播放器重播），不碰解析链。
    fun tryNextLiveSameName(): Boolean {
        if (!isLive) return false
        // v1.0.72：同名按当前台名算（原地换台后 curLiveName 是新台，
        // 进页参数 liveName 还是旧台；见 curLiveChannel 注释）。
        val name = curLiveName
        if (name.isEmpty()) return false
        val next = Repo.liveChannels.firstOrNull { it.name == name && it.url.trim() !in triedUrls }
            ?: return false
        playerError = null
        buffering = false
        detectedLive = false
        // v1052 part1 P1-04：同名重试带上该频道的请求头（LiveChannel.headers，
        // 订阅行 #EXTVLCOPT 来的 Cookie/UA 等）——以前这里传 emptyMap()，
        // 换到的同名地址没头就 403。referer 仍为空（与入口一致）。
        playTarget = PlayTarget(next.url, "", next.headers)
        // v1.0.48 修 1：换台后立即同步直播恢复快照——全屏内换台再返回，
        // LiveRestore 不再是旧台（旧逻辑只在 MainActivity 入口与上下
        // 切台处记，tryNext 本身不调，见 NOTES §41 真因 1）；内嵌里换台
        // 时也记，直播页切 tab 再回来按它同步到实际在播的台。
        SharedEngineHolder.noteLiveRestore(next.url)
        // v1.0.43 P0-8：真正换了地址，清零重试计数（新地址重新计 3 次）。
        liveStallState.reset()
        return true
    }
    /** 同名频道里已经试过的地址数（失败文案用：“已试 N 个同名地址”）。 */
    fun liveSameNameTriedCount(): Int {
        val name = curLiveName
        if (name.isEmpty()) return 0
        return Repo.liveChannels.count { it.name == name && it.url.trim() in triedUrls }
    }
    /** 还有没试过的同名地址吗（失败屏“换同名地址”按钮显隐用）。 */
    fun hasUntriedLiveSameName(): Boolean {
        val name = curLiveName
        if (name.isEmpty()) return false
        return Repo.liveChannels.any { it.name == name && it.url.trim() !in triedUrls }
    }
    /** 同名地址全试完了的失败文案后缀（只有 1 个同名地址时不写）。 */
    fun liveFailSuffix(): String {
        val n = liveSameNameTriedCount()
        return if (n > 1) "（已试 $n 个同名地址）" else ""
    }
    // v1.0.16 P0-1b：已试过的源名（去重；失败标题判断“是否覆盖全部已启用源”用）
    val triedSourceNames = remember { mutableSetOf<String>() }
    // v1.0.5：换源失败原因跨轮次累积——v1.0.4 每轮 attemptSwitch 都新建
    // failures 列表，最后一轮候选全在 triedUrls 里被跳过、一条新原因都没
    // 加，错误只剩第一行原因，用户根本看不出到底哪个
    // 源为什么不行。现在失败原因一直攒着，最后按源汇总显示。
    val switchFailures = remember { mutableStateListOf<DiagLog.PlayFailure>() }
    // v1.0.43 P2-0：bufferSince 已删（只写不读，45 秒看门狗实际用
    // delay(45000) 计时）。
    // v1.0.16 P0-1a：卡顿改按播放位置判（StallDetector，纯 Kotlin 可单测）。
    // 旧做法（8 秒 buffering 看门狗 + onBuffering 卡顿计数）只看缓冲标志与
    // playing，全程不看位置有没有前进——位置明明在前进、缓冲标志卡住时也
    // 会误触发（用户实测：画面在放，App 却弹“缓冲超过 8 秒”换线）。现在
    // 500ms 轮询里位置一前进就清零；只有位置真正卡住不动才算卡顿。
    val stallDetector = remember { StallDetector() }
    // v1.0.56：反复缓冲计数器（RebufferTracker，纯 Kotlin 可单测）——播中途
    // 反复进缓冲（60 秒内 3 次）就自动换线，见 StallDetector.kt 里的说明。
    val rebufferTracker = remember { RebufferTracker() }
    // v1.0.17 A：上次位置前进的时刻（SystemClock.uptimeMillis，单调时钟，
    // 不受系统时间改动影响）与上次读到的位置——给“位置在走”的二次确认。
    // StallDetector 只看“位置变没变”，这里再看“最近一次前进距现在多久”：
    // onBuffering 标志卡住/晚到时，位置在走也不能算卡顿。lastPos 初始 -1
    // （还没读过位置）；lastAdvanceAt 初始 0（从未前进过）。
    var lastPos by remember { mutableLongStateOf(-1L) }
    var lastAdvanceAt by remember { mutableLongStateOf(0L) }
    // v1.0.101 P2：直播连续前进计时（清退避计数用）。
    var liveAdvanceSinceMs by remember { mutableLongStateOf(0L) }
    var liveLastAdvanceTickMs by remember { mutableLongStateOf(0L) }
    // v1.0.77：重试阶梯状态（TVBoxOS PlayFragment.autoRetry 同款）——
    // sniffedCandidates 是本次解析嗅探到的其它直链（进页时 initialCandidates
    // 给，换源成功时 attemptSwitch 回写当次解析的）；retryWindowStartMs
    // 是本轮重试窗口起点（60 秒一到重置）；hasAutoSwitchedPlayer 是本窗口
    // 内是否已换过播放器（只换一次）。
    var sniffedCandidates by remember { mutableStateOf(initialCandidates) }
    var retryWindowStartMs by remember { mutableLongStateOf(0L) }
    var hasAutoSwitchedPlayer by remember { mutableStateOf(false) }
    // 播放器重建计数：LaunchedEffect 里遇到已释放播放器时 +1 重建一次，
    // 不要把播放器状态问题标成地址问题。
    var playerEpoch by remember { mutableIntStateOf(0) }
    // v1.0.101 播放器 P1-4：手动切内核/软解不被 sameMedia 吞——
    // 档位变化时 invalidate + epoch++ 重建引擎（首次组合不触发）。
    var prevDecodeMode by remember { mutableStateOf<DecodeMode?>(null) }
    var prevEngineMode by remember { mutableStateOf<EngineMode?>(null) }
    LaunchedEffect(decodeMode, engineMode) {
        val rebuild = shouldRebuildOnModeChange(
            prevDecodeMode, prevEngineMode, decodeMode, engineMode,
        )
        prevDecodeMode = decodeMode
        prevEngineMode = engineMode
        if (rebuild) {
            SharedEngineHolder.invalidate(
                SharedEngineHolder.engineKeyFor(
                    playTarget.url, playTarget.referer, playTarget.headers,
                    isLive, engineKind,
                ),
            )
            playerEpoch++
        }
    }
    // v1.0.2：先校验，空串/非法地址不进播放器（见 isPlayableUrl）。
    // v1.0.29 P1：直播单独校验（RTMP/RTSP 与局域网源放行，见 isPlayableUrl）。
    val urlValid = isPlayableUrl(playTarget.url, isLive = isLive)

    // v1.0.7 切集不退页（GSY / 影视仓做法：集数是播放页内部状态，下一集/
    // 上一集/选集/播完连播只换集、重新解析该集地址、重建播放器，不退出播放页）。
    // v1.0.6 的根因在 MainActivity.onEpChange：directUrl 非空时直接回详情页，
    // 所以“点下一集回到上一页”。现在按钮只调 onEpChange 改父级集数，
    // 父级仍在播放页，LaunchedEffect(ep) 在页内解析新集地址（见下）。
    // 解析走 IO 线程，点按当即给“正在加载第 N 集…”反馈，不卡主线程。
    val initialEp = remember { ep }
    var curEp by remember { mutableIntStateOf(ep) }
    // v1.0.47 P0-2：上一次 load 走的是哪一集——load effect 凭它判“同一集
    // 换源”（playTarget 变了但 curEp 没变）；load effect 内用完即更新。
    // v1.0.117：身份必须带影片 id 且首载为空——旧初值等于进页集号，
    // 新影片/新集首载误判同集换源，共享引擎旧位置串成起播点。
    var lastLoadVideoId by remember { mutableStateOf("") }
    var lastLoadEp by remember { mutableIntStateOf(-1) }
    // v1.0.117：进页 startMs 只属于进页那部片那一集；页内换集后不再
    // 把它套到新集（新集只认自己的历史断点，没有就从 0）。
    val entryVideoId = remember(archiveVideoId) { archiveVideoId }
    val entryEp = remember(archiveVideoId) { ep }
    // v1.0.118：同一 PlayerScreen 被复用播另一部片时（组合复用），
    // 上一部的进度/拖动目标/lastLoad 身份全部清零，不许带进新片。
    LaunchedEffect(archiveVideoId) {
        lastLoadVideoId = ""
        lastLoadEp = -1
        pos = 0L
        dur = 0L
        dragSeekTarget = null
    }
    // v1.0.118：旧断点延迟核对只做一次（按影片+集记），见轮询处。
    var legacyResumeAttemptedFor by remember { mutableStateOf("") }
    var curUrl by remember { mutableStateOf(directUrl) }
    var epLoading by remember { mutableStateOf(false) }
    // v1.0.43 P0-8：旧的 liveStallRetries / liveRetryNotBeforeMs 两个
    // remember 状态已删，改由上面声明的 liveStallState 持有（不随重建清零）。

    // v1.0.29 P1：直播断流重试梯子——同地址退避重试 3 次（1s/2s/4s 间隔），
    // 再换同名地址，都不行才报失败。playerEpoch++ 重建播放器重播同一地址。
    // v1.0.43 P0-8：计数活在 liveStallState 里（不随 playerEpoch 重建），
    // load effect 不再清零——否则计数永远是 1，Exhausted 分支不可达。
    fun liveStallRetry(reason: String) {
        // v1052 part7：退避门改单调钟 elapsedRealtime（与 StallDetector P2-06 同款），
        // 两处时钟口径一致；壁钟改时间/NTP 跳变不再撑爆或冻结退避。
        when (liveStallState.onStall(SystemClock.elapsedRealtime())) {
            is LiveStallDecision.Retry -> {
                // v1.0.101 P2：退避真延迟——旧逻辑记了 notBefore
                // 却立刻重建，1s/2s/4s 退避形同虚设。延迟到点再
                // 重建，期间换台/暂停/切后台则放弃这次重试。
                val retryUrl = playTarget.url
                val backoffMs = liveStallState.notBeforeMs -
                    SystemClock.elapsedRealtime()
                lastAdvanceAt = SystemClock.uptimeMillis()
                scope.launch {
                    if (backoffMs > 0) delay(backoffMs)
                    if (playTarget.url != retryUrl || userPaused || backgroundPaused) {
                        return@launch
                    }
                    lastAdvanceAt = SystemClock.uptimeMillis()
                    SharedEngineHolder.invalidate(
                        SharedEngineHolder.engineKeyFor(
                            playTarget.url, playTarget.referer, playTarget.headers,
                            isLive, engineKind,
                        ),
                    )
                    playerEpoch++
                }
            }
            LiveStallDecision.Exhausted -> {
                if (!tryNextLiveSameName()) playerError = "直播流失败：$reason${liveFailSuffix()}"
            }
        }
    }

    // v1.0.29 P0-1：上下换台只改 screen（MainActivity 的 onPrev/NextChannel），
    // PlayerScreen 是同一个实例——playTarget 是无 key 的 remember，不监听
    // directUrl 就会标题变了、播的还是旧台。directUrl 一变就同步换台。
    LaunchedEffect(directUrl) {
        if (isLive && directUrl.isNotEmpty() && directUrl != curUrl) {
            triedUrls.clear()
            // v1.0.47 R5：换台是真正换地址，按旧地址清兜底（新台重新按探针
            // 结论判，不继承旧台的失败记录）；交接时不调这里，不清。
            SharedEngineHolder.clearExoFallback(curUrl, isLive)
            playerError = null
            buffering = false
            playing = false
            firstFrameDone = false
            detectedLive = false
            // v1052 part1 P1-03：真正换台是新内容，暂停意图清零（新台默认自动播）；
            // 同集换源/重试不走这里，暂停意图保留。
            userPaused = false
            liveStallState.reset()
            stallDetector.reset()
            curUrl = directUrl
            // v1.0.72：父级换台（新 Screen.Player）时当前频道也同步到新台
            //（按地址找，找不到按新台名找，再找不到按新参数拼一个；旧台
            // 的 curLiveChannel 不能留，否则标题/分组/线路全错）。
            curLiveChannel = Repo.liveChannels.firstOrNull { it.url == directUrl }
                ?: Repo.liveChannels.firstOrNull { liveName.isNotEmpty() && it.name == liveName }
                ?: LivePlaylist.LiveChannel(liveName.ifEmpty { video.title }, directUrl, liveGroup)
            // v1.0.29 P1：换台也要带上新频道的请求头（initialHeaders 随 screen 一起变）。
            playTarget = PlayTarget(directUrl, "", initialHeaders)
        }
    }
    // TVboxOSC EpisodePreloader 的等价实现：详情（含全部线路）一会话只拉一次，
    // 切集/换线路不再重复请求；下一集的 playerContent 本来就不用联网
    // （地址已在详情里），预加载的收益就体现在这里。
    // v1.0.85：进页即用详情快照种子化——以前恒 null，线路面板在梯子
    // 抓过详情前是空的、手动换线无从选；详情页已拉到的数据直接用。
    var cachedDetail by remember {
        mutableStateOf(DetailSnapshotCache.get(archiveVideoId)?.first)
    }
    // v1.0.15 阶段 3：顶栏显示的当前线路名（详情已拉到才有，否则只显示源名）。
    // v1.0.37：点播顶栏按静态稿只显示片名集数、不再显示副标题，当前线路
    // 名改由“线路”面板里的选中行标示，本值随副标题一并删除。

    // v1.0.13 第 7 点：下一集预加载缓存（集号 → 地址 + Referer + 请求头
    // + 解析时的线路下标）。播着当前集时后台把下一集解析好，切集直接用，
    // 不用再等一次解析；用的时候核对线路下标——用户中途换了线路，缓存的
    // 旧线路地址不能用。
    data class PreloadEntry(
        val url: String,
        val referer: String,
        val headers: Map<String, String>,
        val lineIdx: Int,
        // v1.0.101 P0-4：预加载属于哪个源（跨源清空/键带源）。
        val sourceKey: String = "",
    )
    val preloadCache = remember { mutableMapOf<String, PreloadEntry>() }

    // v1.0.101 P0-4：当前源身份/详情快照——跨源换源成功后更新，
    // 下一集按新源解析（旧逻辑仍按 video.id 的原源解析，播着新源
    // 的集、下一集跳回原源）；预加载键带它、跨源清空。
    data class CurrentSourceIdentity(
        val apiOrKey: String,
        val name: String,
        val vodId: String,
        val isSpider: Boolean,
        val detail: MacCms.VodItem?,
    ) {
        val sourceKey: String get() = "$apiOrKey\u0001$vodId\u0001$isSpider"
    }
    var curSourceIdentity by remember {
        val parts = video.id.split(":")
        val isSpider = parts.size >= 3 && parts[0] == "spider"
        val vodId = when {
            parts.size >= 3 && parts[0] == "mac" ->
                findMacSourceForId(video.id, Repo.sources.toList())?.second ?: ""
            isSpider -> parts.drop(2).joinToString(":")
            else -> ""
        }
        mutableStateOf(
            CurrentSourceIdentity(
                apiOrKey = if (isSpider) parts.getOrNull(1).orEmpty() else sourceApi,
                name = sourceName,
                vodId = vodId,
                isSpider = isSpider,
                detail = null,
            ),
        )
    }
    // v1.0.101 P0-3：手动换线夹集时暂存原线路下标——夹集走
    // onEpChange→LaunchedEffect(ep)，手动标记不能丢，失败要恢复
    // 原线路状态。
    var pendingManualFromLineIdx by remember { mutableStateOf<Int?>(null) }

    /** 解析某一集的可播地址（loadEpisode 与预加载共用）。 */
    data class ResolvedEpisode(
        val url: String?,
        val referer: String,
        val headers: Map<String, String>,
        val reason: String,
        // v1.0.78 C 组：本集是否走了 parse（只作显示用——操作行 Parse 格
        // 仅解析源时出现，FongMi view_control_vod_action.xml parse 默认
        // gone；不参与任何解析/换源决策，预加载调同一函数也不写界面状态，
        // 只经返回值带回，调用方按需取）。
        val usedParse: Boolean = false,
        // v1.0.85：实际播出的线路下标（逐线试成功在哪条就记哪条，
        // 调用方同步 curLineIdx，线路面板选中态与恢复快照才对得上）。
        val lineIdx: Int = -1,
    )

    suspend fun resolveEpisodeUrl(
        n: Int,
        onStep: ((String) -> Unit)? = null,
        // v1.0.97：手动换线只试所选线（见 MacCms.manualLineOrder），
        // 失败由调用方如实提示并保留原线，不静默试回旧线。
        manualLineOnly: Boolean = false,
        // v1.0.101 P1-14：预加载只做直链/缓存命中。
        preloadDirectOnly: Boolean = false,
    ): ResolvedEpisode {
        // 快照 Compose 状态（IO 里只用快照）。
        val lineIdx: Int
        val detailSnapshot: MacCms.VodItem?
        val sourcesSnapshot: List<VideoSource>
        val parsesSnapshot: List<MacCms.ParseEndpoint>
        val allowLineSwitch: Boolean
        val identitySnapshot: CurrentSourceIdentity
        withContext(Dispatchers.Main) {
            lineIdx = curLineIdx
            identitySnapshot = curSourceIdentity
            detailSnapshot = identitySnapshot.detail ?: cachedDetail
            sourcesSnapshot = Repo.sources.toList()
            parsesSnapshot = Repo.parses.toList()
            allowLineSwitch = AppSettings.playAutoSwitchLine.value
        }
        val maxEp = video.episodes.coerceAtLeast(1)
        val target = n.coerceIn(1, maxEp)
        val reasons = mutableListOf<String>()
        try {
            val parts = video.id.split(":")
            // v1.0.101 P0-4：按当前源身份解析——跨源后 identity 已
            // 更新为新源（api/vodId/详情快照），下一集不再跳回原源。
            val hasIdentity = identitySnapshot.vodId.isNotEmpty() &&
                identitySnapshot.apiOrKey.isNotEmpty()
            if (hasIdentity || (parts.size >= 3 && (parts[0] == "mac" || parts[0] == "spider"))) {
                val isMac = if (hasIdentity) !identitySnapshot.isSpider else parts[0] == "mac"
                val macFound = if (isMac && !hasIdentity) {
                    findMacSourceForId(video.id, sourcesSnapshot)
                } else null
                val src = when {
                    hasIdentity && isMac ->
                        sourcesSnapshot.firstOrNull { it.api == identitySnapshot.apiOrKey }
                    hasIdentity ->
                        sourcesSnapshot.firstOrNull { it.key == identitySnapshot.apiOrKey }
                    isMac -> macFound?.first
                    else -> sourcesSnapshot.firstOrNull { it.key == parts[1] }
                }
                if (src == null) {
                    return ResolvedEpisode(null, "", emptyMap(), "源已删除，找不到该影片")
                }
                val vodId = if (hasIdentity) identitySnapshot.vodId
                    else if (isMac) macFound!!.second else parts.drop(2).joinToString(":")
                val item: MacCms.VodItem? = detailSnapshot ?: run {
                    if (preloadDirectOnly) {
                        // 预加载不为拉详情发请求抢带宽。
                        return ResolvedEpisode(null, "", emptyMap(), "预加载跳过（无详情快照）")
                    }
                    val fetched = if (isMac) MacCms.detail(src.api, vodId, macSiteHeaders(src))
                        else Repo.spiderDetail(src, vodId)
                    if (fetched != null) withContext(Dispatchers.Main) {
                        if (curSourceIdentity.sourceKey == identitySnapshot.sourceKey) {
                            cachedDetail = fetched
                            curSourceIdentity = curSourceIdentity.copy(detail = fetched)
                        }
                    }
                    fetched
                }
                if (item == null) {
                    return ResolvedEpisode(null, "", emptyMap(), "详情加载失败")
                }
                val lines = MacCms.lines(item)
                if (lines.isEmpty()) {
                    return ResolvedEpisode(null, "", emptyMap(), "该集没有播放地址")
                }
                // v1.0.85：当前线优先、失败/超时逐线试完（自动换线开关关
                // 时只试当前线）；跨线按集名对集。每线硬超时，超时记原因
                // 换下一条，不卡死在一条线上。
                val ordered = MacCms.manualLineOrder(
                    lineIdx, lines.size,
                    manualLineOnly || !allowLineSwitch || preloadDirectOnly,
                )
                val epName = lines.getOrNull(lineIdx)?.eps?.getOrNull(target - 1)?.name.orEmpty()
                val hardTimeoutMs = MacCms.resolveHardTimeoutMs(
                    MacCms.playTimeoutSeconds(src.timeout),
                )
                for ((pos, idx) in ordered.withIndex()) {
                    val line = lines.getOrNull(idx) ?: continue
                    val lineName = line.from.ifEmpty { "线路${idx + 1}" }
                    val raw = MacCms.episodeForLine(line, target, epName)?.url?.trim().orEmpty()
                    if (raw.isEmpty()) {
                        reasons.add("$lineName：没有播放地址")
                        continue
                    }
                    if (preloadDirectOnly) {
                        // v1.0.101 P1-14：只直链/缓存命中才预解析，
                        // 其余不跑竞速嗅探抢当前集带宽，切集时再解。
                        val normalized = PageParser.normalizePlayUrl(raw, src.api)
                        val cacheHit = isMac && MacCms.resolveCacheGet(
                            normalized,
                            MacCms.mergeHeaders(emptyMap(), src.header),
                            MacCms.resolveCacheContext(
                                src.api, src.playUrl, line.from, "", false, parsesSnapshot,
                            ),
                        ) != null
                        if (!shouldPreloadResolve(MacCms.isVideoFormat(normalized), cacheHit)) {
                            reasons.add("$lineName：预加载跳过（非直链）")
                            continue
                        }
                    }
                    onStep?.invoke("正在解析：$lineName（${pos + 1}/${ordered.size}）…")
                    val outcome = try {
                        SpiderJarLoader.withHardTimeout(hardTimeoutMs) {
                            if (isMac) {
                                MacCms.resolvePlayUrlDetailed(
                                    raw, src.api, parsesSnapshot, src.header, onStep, line.from,
                                    playUrl = src.playUrl,
                                    playTimeoutSec = MacCms.playTimeoutSeconds(src.timeout),
                                )
                            } else {
                                Repo.resolveSpiderLine(src, line.from, raw, parsesSnapshot, onStep)
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: TimeoutException) {
                        MacCms.ResolveOutcome(null, parseHardTimeoutReason(hardTimeoutMs))
                    } catch (e: Exception) {
                        MacCms.ResolveOutcome(null, "解析异常：${e.message}")
                    }
                    val play = outcome.play
                    if (play != null) {
                        return ResolvedEpisode(
                            play.url, play.referer, play.headers, "",
                            usedParse = !MacCms.isVideoFormat(
                                PageParser.normalizePlayUrl(raw, src.api),
                            ),
                            lineIdx = idx,
                        )
                    }
                    reasons.add("$lineName：${outcome.reason}")
                }
                return ResolvedEpisode(
                    null, "", emptyMap(),
                    reasons.take(4).joinToString("；").ifEmpty { "该集没有播放地址" },
                )
            }
            if (video.playPage.isNotEmpty()) {
                val r = PageParser.parseUrl(video.playPage)
                val u = r.sources.firstOrNull { it.verified }?.url
                    ?: r.sources.firstOrNull()?.url
                return if (u != null) ResolvedEpisode(u, "", emptyMap(), "")
                    else ResolvedEpisode(null, "", emptyMap(), "解析没找到可播地址")
            }
            return ResolvedEpisode(DemoStreams.urlFor("流畅", target), "", emptyMap(), "")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return ResolvedEpisode(null, "", emptyMap(), "解析异常：${e.message}")
        }
    }

    /**
     * 后台预解析下一集（只解析、不切集），解析好放进 preloadCache。
     * v1.0.90 对照 FongMi VodPreloader：预加载延迟 15 秒播放后
     * 才启动（PRELOAD_DELAY_MS=15_000），且只预加载直链。以前是
     * 首播瞬间立即全量解析下一集（全部接口竞速+嗅探+验活重试），
     * 与当前集起播缓冲抢带宽——以前能正常播的现在卡死的主因
     * 之一。延迟期内换集/切线由 preloadJob 取消（loadEpisode
     * 已取消）或到点复核 playing/集数挡下；起播后 15 秒内
     * 后台解析请求数为 0。
     */
    fun preloadEpisode(n: Int) {
        val maxEp = video.episodes.coerceAtLeast(1)
        val target = n.coerceIn(1, maxEp)
        // v1.0.101 P0-4：预加载键带源身份+线路。
        val sourceKeyAtSchedule = curSourceIdentity.sourceKey
        val lineAtSchedule = curLineIdx
        val key = preloadCacheKey(archiveVideoId, sourceKeyAtSchedule, target, lineAtSchedule)
        if (target == curEp || preloadCache.containsKey(key)) return
        val epAtSchedule = curEp
        preloadJob?.cancel()
        preloadJob = scope.launch(Dispatchers.IO) {
            delay(PRELOAD_DELAY_MS)
            val stillCurrent = withContext(Dispatchers.Main) {
                playing && curEp == epAtSchedule &&
                    curSourceIdentity.sourceKey == sourceKeyAtSchedule &&
                    curLineIdx == lineAtSchedule && !preloadCache.containsKey(key)
            }
            if (!stillCurrent) return@launch
            // v1.0.101 P1-14：只直链/缓存命中，不跑完整竞速嗅探。
            val ep = resolveEpisodeUrl(target, preloadDirectOnly = true)
            if (ep.url != null) {
                withContext(Dispatchers.Main) {
                    if (curSourceIdentity.sourceKey != sourceKeyAtSchedule) return@withContext
                    val entryLine = if (ep.lineIdx >= 0) ep.lineIdx else curLineIdx
                    preloadCache[preloadCacheKey(archiveVideoId, sourceKeyAtSchedule, target, entryLine)] =
                        PreloadEntry(ep.url, ep.referer, ep.headers, entryLine, sourceKeyAtSchedule)
                    // v1.0.33：Exo 路径再把下一集交给预加载器（目标“已加载
                    // 10 秒”，见 ExoPlayerHolder）——切集时 load() 直接
                    // 消费预加载好的源，不用再等缓冲。只点播、只 Exo 引擎
                    // 时调（系统内核没有预加载入口）；直播不调。holder 是
                    // 单例，之后引擎实例换了预加载仍在。
                    // 注意：这里不走 engine.preloadNext——engine 在本函数
                    // 声明点之后才创建，直接调 holder（同一实现）。
                    if (useExoEngine) {
                        ExoPlayerHolder.preloadNext(
                            buildExoMediaItem(ep.url, ep.referer, ep.headers, false),
                        )
                    }
                }
            }
        }
    }

    /**
     * v1.0.84：用户手动操作（换线/换集/重试）作废在途的自动换线梯子——
     * 主线程调用：代次 +1（梯子写回过期即丢弃）+ 取消梯子任务 +
     * switching/switchNotice 复位（失败页“换线路”钮与看门狗立即解禁）。
     * 梯子任务可能正卡在阻塞的 future.get 里（取消不立即生效），代次
     * 检查是第二道防线，过期写回一定不会落地。手动梯子（失败页“换线路”
     * 钮）起新梯子前也先调它，保证同一时间只有一个梯子在跑。
     * （定义必须在 loadEpisode 之前：Kotlin 本地函数不能前向引用。）
     */
    fun cancelStaleAutoSwitch() {
        switchGeneration++
        switchJob?.cancel()
        switchJob = null
        if (switching) {
            switching = false
            switchNotice = null
        }
    }

    fun loadEpisode(n: Int, force: Boolean = false, manualFromLineIdx: Int? = null) {
        val maxEp = video.episodes.coerceAtLeast(1)
        val target = n.coerceIn(1, maxEp)
        if (!force && target == curEp && curUrl.isNotEmpty()) return
        // v1.0.84：真的要换集/重试时，先作废在途的自动换线梯子——它
        // 是为旧集/旧地址跑的，写回会把新集的播放盖掉（见
        // cancelStaleAutoSwitch）。上面那个 early return 不走这里：
        // 同集已在播时点选集是空操作，梯子继续为本集工作。
        cancelStaleAutoSwitch()
        preloadJob?.cancel()
        preloadJob = null
        loadGeneration++
        val loadGen = loadGeneration
        loadJob?.cancel()
        loadJob = null
        epLoading = false
        // v1.0.47 P1-6：记下换集前正在播的集号——它就是当前引擎绑定的集号
        //（engineEp，remember(engine) 时取的 curEp；engineEp 的声明在
        // 本函数之后，Kotlin 本地函数不能前向引用，见 engineCallbacks
        // 处的同款注释）；解析失败时 curEp 恢复成它。
        val prevEp = curEp
        // v1.0.43 P1-24：换集即新一轮——清掉上集的失败汇总与去重集合，否则
        // 下集失败页会带上集的原因、triedUrls 会把两集共用的地址当“已试过”跳过。
        resetEpisodeAttempts(triedUrls, triedSourceNames, switchFailures, sniffedFailedUrls)
        curEp = target
        detectedLive = false
        failedTargetEp = 0
        endedNotice = false
        bufferedPct = 0
        // v1052 part1 P1-03：真正换集（target != 换集前集号）时暂停意图清零
        //（新集默认自动播）；同集 force 重试不走这里，暂停意图保留。
        if (target != prevEp) {
            userPaused = false
            // v1.0.117：新集进度条从 0 起，不显示上一集拖到的位置。
            pos = 0L
            dur = 0L
            dragSeekTarget = null
        }
        // v1.0.24 网速埋点：新集重新计时（解析段起、首帧标志与缓冲计数清零）
        playStartMs = SystemClock.uptimeMillis()
        resolvedAtMs = playStartMs
        firstFrameDone = false
        bufferingCount = 0
        // v1.0.16 P0-1a：换集了，卡顿检测清零（新集重新计）
        stallDetector.reset()
        // v1.0.56：换集了，反复缓冲也重新计（新集重新计）。
        rebufferTracker.reset()
        // v1.0.21 A：换集了，旧的 seek 标志也清掉（新集重新计）
        seeking = false
        // v1.0.20：换集了，视频尺寸清零，等新尺寸回调再算 transform
        videoSize = 0 to 0
        // 详情页已解析好的首集地址直接用，不重复解析
        if (!force && target == initialEp && directUrl.isNotEmpty()) {
            // v1.0.101 P2：快速路径清 playerError/switchNotice，
            // 不把上一集错误页带到新集。
            playerError = null
            switchNotice = null
            epLoading = false
            curUrl = directUrl
            playTarget = PlayTarget(directUrl, initialReferer, initialHeaders)
            return
        }
        // v1.0.13 第 7 点：预加载命中直接用，不再走解析（线路下标
        // 与源身份必须对得上，用户中途换线/跨源就作废重解）
        preloadCache.remove(
            preloadCacheKey(archiveVideoId, curSourceIdentity.sourceKey, target, curLineIdx),
        )?.let { entry ->
            if (entry.lineIdx == curLineIdx &&
                entry.sourceKey == curSourceIdentity.sourceKey
            ) {
                playerError = null
                switchNotice = null
                epLoading = false
                curUrl = entry.url
                playTarget = PlayTarget(entry.url, entry.referer, entry.headers)
                return
            }
        }
        epLoading = true
        playerError = null
        switchNotice = "正在加载第${target}集…"
        loadJob = scope.launch(Dispatchers.IO) {
            // v1.0.15 阶段 6：解析步骤回调在 IO 线程触发，切回主线程
            // 再更新提示（MacCms.resolveViaParses 的 onStep 约定）。
            val ep = resolveEpisodeUrl(
                target,
                onStep = { step ->
                    scope.launch(Dispatchers.Main) {
                        if (loadGen == loadGeneration) switchNotice = step
                    }
                },
                manualLineOnly = manualFromLineIdx != null,
            )
            withContext(Dispatchers.Main) {
                if (loadGen != loadGeneration) return@withContext
                loadJob = null
                epLoading = false
                if (ep.url != null) {
                    // v1.0.24 网速埋点：解析段到此结束，起播段开始
                    resolvedAtMs = SystemClock.uptimeMillis()
                    // v1.0.78 C 组：本集是否走了 parse 写回界面状态（操作行
                    // Parse 格显示条件，见 usedParse 声明）。
                    usedParse = ep.usedParse
                    // v1.0.47 P1-5：force 重试解析回同一地址时，playTarget
                    // 新值 == 旧值（data class 结构相等），load effect 不重跑、
                    // engine.load() 永远不会再调，是空操作——显式走一次同 key
                    // 重建（先 invalidate 再 playerEpoch++，与直播手动重试/
                    // 断流重试同一写法），旧引擎由 DisposableEffect(engine) 释放。
                    // 注意：engineKey 的声明在本函数之后，不能直接引用（Kotlin
                    // 本地函数不能前向引用），按 liveStallRetry 的写法内联构造。
                    if (force && ep.url.trim() == playTarget.url.trim()) {
                        SharedEngineHolder.invalidate(
                            SharedEngineHolder.engineKeyFor(playTarget.url, playTarget.referer, playTarget.headers, isLive, engineKind),
                        )
                        playerEpoch++
                    }
                    curUrl = ep.url
                    if (ep.lineIdx >= 0) curLineIdx = ep.lineIdx
                    playTarget = PlayTarget(ep.url, ep.referer, ep.headers)
                    switchNotice = null
                } else if (manualFromLineIdx != null) {
                    // v1.0.97：手动换线失败如实闪示、线路下标回原线，
                    // 旧流继续播，不盖错误页、不假装已切换。
                    // v1.0.116：中央闪示已删，失败原因走 switchNotice 如实显示。
                    val failNotice = "所选线路解析失败，未切换：${ep.reason.ifEmpty { "未知原因" }}"
                    switchNotice = failNotice
                    scope.launch { delay(3_000L); if (switchNotice == failNotice) switchNotice = null }
                    curEp = prevEp
                    curLineIdx = manualFromLineIdx
                    // v1.0.101 P0-3：夹集手动换线失败，父级集数也
                    // 同步回原集（否则顶栏/选集停在夹到的集、播的
                    // 是原集）；LaunchedEffect(prevEp) 因同集已播
                    // 直接返回，不重解析。
                    if (target != prevEp) onEpChange(prevEp, manualFromLineIdx)
                } else {
                    switchNotice = null
                    // v1.0.47 P1-6：解析失败即把 curEp 恢复成换集前在播的集号
                    //（prevEp，即当前引擎绑定的集号），不让错误页/顶栏标题
                    // 写着新集、耳朵里却是旧集；错误文案保留“第 N 集播不了”。
                    curEp = prevEp
                    failedTargetEp = target
                    playerError = "第${target}集播不了：${ep.reason.ifEmpty { "未知原因" }}，可点重试或换线路"
                }
            }
        }
    }

    /**
     * v1.0.4 自动换源：播放失败/超时/404/防盗链时按顺序试下一个源的同一部片，
     * 不要只报错停住。顺序：① 同源其他线路同集 ② 其他源同名片同集。
     * 切源时在播放器上按真实原因提示（switchNoticeFor/
     * switchToSourceNoticeFor：超时/卡住/反复缓冲/失败各写各的，v1.0.72），
     * 切成功继续播，全部失败才显示失败原因（每个源失败原因汇总）。
     */
    // v1.0.16 P0-1b：manual=true 是用户点的“手动换线路”——换线本身不是失败，
    // 不记成当前源的一条失败（旧代码把触发原因原样记成失败，所以同一条源在
    // 失败汇总里列了两遍，第二行根本不是失败）。
    // v1.0.17 A：fromStall=true 是卡顿/反复缓冲触发的换线——见
    // shouldSuppressStallSwitch：3 秒内位置还在走只拦反复缓冲触发的
    // （位置刚走过说明在播，换线是误报）；StallDetector 触发的不拦
    // （verdict 本身已含“位置久没动”，再拦会吞掉“60 秒内卡顿 2 次”）。
    // lastAdvanceAt 为 0（从未前进过）时不拦：启动阶段只靠 45 秒看门狗。
    // v1.0.72：cause 是真实触发原因（SwitchCause）——提示文案按它写
    // （switchNoticeFor），不许把卡顿/缓冲/报错写成“超时”；默认 FAILURE。
    fun attemptSwitch(reason: String, manual: Boolean = false, fromStall: Boolean = false, cause: SwitchCause = SwitchCause.FAILURE) {
        if (fromStall && shouldSuppressStallSwitch(cause, lastAdvanceAt > 0L, SystemClock.uptimeMillis() - lastAdvanceAt)) return
        // v1.0.101 播放器 P1-1/2：后台暂停/用户暂停时自动梯子不
        // 启动——后台换线 load 后会出声，用户暂停换线违背意图；
        // 手动换线不受影响。
        if (!manual && (backgroundPaused || userPaused)) return
        if (switching) return
        preloadJob?.cancel()
        preloadJob = null
        switching = true
        playerError = null
        // v1.0.84：本轮梯子领一个代次——中途用户手动操作会把代次 +1，
        // 写回时对不上就整段丢弃（见下面两个写回入口的检查）。
        switchGeneration++
        val gen = switchGeneration
        switchNotice = switchNoticeFor(cause, manual)
        // v1.0.77：60 秒重试窗口（TVBoxOS autoRetry 同款）——手动换线不
        // 动窗口；自动重试先看窗口：过期了重置（换播放器标志清零、已试
        // 地址/源集合清掉，本轮可重走完整阶梯），没过期沿用本轮状态。
        // 注意：清掉的是本屏的 triedUrls/triedSourceNames（跨轮记忆），
        // 本轮内的去重仍靠下面的 localTriedUrls，不会原地打转。
        if (!manual) {
            val nowUp = SystemClock.uptimeMillis()
            if (shouldResetRetryWindow(retryWindowStartMs, nowUp)) {
                retryWindowStartMs = nowUp
                hasAutoSwitchedPlayer = false
                triedUrls.clear()
                triedSourceNames.clear()
                sniffedFailedUrls.clear()
            }
        } else {
            // v1.0.97：手动换线路开新一轮——以前 triedUrls 跨轮保留，
            // 自动梯子试过的候选手动再点全被跳过，瞬间报“没有其他
            // 线路可换”，看着像假换。手动即清 tried/失败汇总重找，
            // 当前线仍由 orderedIdx 排除、解析回同址不算切换。
            triedUrls.clear()
            triedSourceNames.clear()
            switchFailures.clear()
            sniffedFailedUrls.clear()
        }
        // v1.0.43 P1-22：主线程快照（IO 内只读快照，不直接读写 Compose 状态）。
        val triedBefore = triedUrls.toSet()
        val sniffedBefore = sniffedFailedUrls.toSet()
        val failuresBefore = switchFailures.size
        // v1.0.47 P1-10：同款快照补齐——playTarget（url/referer/headers）、
        // cachedDetail、curEp、video id/title 在主线程一次性快照成普通值，
        // IO 块内只用快照；cachedDetail 的回写切回 Main 线程（与
        // resolveEpisodeUrl 同款）。resolveEpisodeUrl 已修，这里是残留。
        val snapTarget = playTarget
        val snapIdentity = curSourceIdentity
        val snapDetail = snapIdentity.detail ?: cachedDetail
        val snapAdvanceAt = lastAdvanceAt
        val snapEp = curEp
        val snapLineIdx = curLineIdx
        val snapVideoId = video.id
        val snapVideoTitle = video.title
        // v1.0.77 审查 P1：同款快照补齐——sniffedCandidates / engineMode /
        // useExoEngine / hasAutoSwitchedPlayer / autoSwitchLine
        // 都是 Compose 状态，IO 块里直接读会拿到过期值（还违反 P1-22
        // “IO 内只读快照”）；一轮重试内用同一份快照做决定（中途改开关
        // 下一轮重试才生效）。
        val snapCandidates = sniffedCandidates
        val snapEngineMode = engineMode
        val snapUseExo = useExoEngine
        val snapHasSwitched = hasAutoSwitchedPlayer
        val snapAllowLineSwitch = manual || autoSwitchLine
        switchJob = scope.launch(Dispatchers.IO) {
            try {
                withTimeout(ATTEMPT_SWITCH_TIMEOUT_MS) {
            // v1.0.43 P1-22：IO 块内只做纯网络/计算——失败原因、试过的
            // 地址/源名先攒进本地集合，最后统一在 withContext(Main) 里
            // 写回 Compose 状态（onStep 回调已是这么做的，照此统一）。
            // v1.0.5：失败原因跨轮次累积（同一条去重），不要每轮新建列表。
            val localFailures = mutableListOf<DiagLog.PlayFailure>()
            val localTriedUrls = mutableSetOf<String>()
            val localSniffedUrls = mutableSetOf<String>()
            val localTriedSources = mutableSetOf<String>()
            // v1052 part5 P2-11：失败原因带 typed kind；同文案去重
            //（kind 不同也只留第一条），与 v1.0.50 Item C 同款。
            fun addFailure(f: DiagLog.PlayFailure) {
                if (f.reason.isNotBlank() && localFailures.none { it.reason == f.reason }) localFailures.add(f)
            }
            if (!manual) {
                // v1.0.72 规则 B：触发原因已知（cause）时直构造 typed kind
                //（见 switchFailureFor）；只有 FAILURE 的 reason 是异构纯
                // 文本、kind 拿不到，才显式走 fromText 回退（旧子串规则，
                // 一个字没动）。
                addFailure(switchFailureFor(cause, "${sourceName.ifEmpty { "当前源" }}：$reason"))
            }
            // v1.0.101 P0-1：分片诊断并行封顶、手动跳过——旧逻辑
            // 串行诊断最长 44 秒拖住手动换线。自动梯子并行跑诊断
            // （6 秒封顶），成功切换不等它；全失败时才等剩余封顶
            // 把诊断并进失败原因（见写回前）。
            val diagDeferred = if (manual) null else async(Dispatchers.IO) {
                try {
                    withTimeoutOrNull(6_000L) {
                        MacCms.diagnoseSegments(
                            snapTarget.url, snapTarget.referer, snapTarget.headers,
                        )
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            // v1.0.15 阶段 6：换源结果带请求头（新地址, 新 Referer, 新 headers）
            var switched: Triple<String, String, Map<String, String>>? = null
            // v1.0.77：胜出那次解析嗅探到的其它直链（下次失败时阶梯第一步用）。
            var switchedCandidates = emptyList<String>()
            var switchedName = ""
            // v1.0.10：切成功后顶栏要显示的资源名（纯源名，不带“换线路”后缀）
            var switchedSourceName = ""
            // v1.0.78 C 组：胜出那条线路/源是否走了 parse（与 switched 同批
            // 写回，主线程里一次赋给 usedParse；嗅探直链恒 false）。
            var switchedUsedParse = false
            var switchedLineIdx = -1
            // v1.0.100：胜出源 api，写回时给它健康分 +1。
            var switchedApi = ""
            // v1.0.101 P0-4/P2：胜出源身份（跨源更新 identity、
            // 清预加载）与快速线路（写回时才记，过期梯子不写）。
            var switchedIdentity: CurrentSourceIdentity? = null
            var switchedFastLine: Pair<String, String>? = null
            var skipped = 0
            // v1.0.77：重试阶梯前两步（TVBoxOS PlayFragment.autoRetry 同款，
            // 在换线/换源之前）——
            // ① 嗅探到的其它直链先试（本次解析带过来的 sniffedCandidates，
            // 未试过的逐条验活，活的直接播；同源，不换线路/不换源）；
            // ② 换播放器一次（自动档 + 系统内核 + 本窗口没换过 + 失败/
            // 超时原因时，切 Exo 重播同一地址）。
            // 换播放器的动作（invalidate + 记兜底 + playerEpoch++）要回
            // 主线程做，这里只记意图（doPlayerSwitch），Main 写回里执行；
            // 本轮不再继续换线（TVBoxOS 换播放器后 return true 同款）。
            // 两步都不受 AUTO_SWITCH_LINE 开关影响（不换线/不换源）。
            var doPlayerSwitch = false
            if (!manual && !isLive) {
                for (cand in snapCandidates) {
                    if (switched != null) break
                    val c = cand.trim()
                    val candKey = triedResolvedKey(snapEp, c)
                    if (c.isEmpty() || candKey in triedBefore || candKey in localTriedUrls) continue
                    localTriedUrls.add(candKey)
                    val candPlay = try {
                        MacCms.trySniffedCandidate(c, snapTarget.headers)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    if (candPlay != null) {
                        switched = Triple(candPlay.url, candPlay.referer, candPlay.headers)
                        // v1.0.78 C 组：嗅探到的直链已验活，直接播，不走 parse。
                        switchedUsedParse = false
                        switchedCandidates = emptyList()
                        switchedName = snapIdentity.name.ifEmpty { sourceName.ifEmpty { "当前源" } }
                        switchedSourceName = snapIdentity.name.ifEmpty { sourceName }
                        switchedApi = if (snapIdentity.isSpider) sourceApi else snapIdentity.apiOrKey
                    }
                }
                if (switched == null && shouldAutoSwitchPlayer(snapEngineMode, snapUseExo, snapHasSwitched, cause)) {
                    doPlayerSwitch = true
                }
                // v1.0.100 阶梯新一步（栖影 v0.8）：直链报错/持续卡死
                // 先嗅探一次该地址，嗅到不同地址且验活通过就播它，
                // 仍失败才走下面换线路/换源。排在嗅探候选与换播放器
                // 之后（那两步更快；换播放器本轮先走，下一轮失败再
                // 嗅），换线之前。每址只嗅一次（sniffedBefore+
                // localSniffedUrls），手动/直播/反复缓冲不嗅，见
                // shouldSniffFailedDirect。本地代理包装地址先还原
                // 原址+会话头再嗅。嗅探 8 秒封顶，手动操作代次作废
                // 时写回丢弃，不抢手动选的线。
                if (switched == null && !doPlayerSwitch) {
                    val session = LocalProxy.sessionFor(snapTarget.url)
                    val sniffUrl = session?.first ?: snapTarget.url
                    val sniffHeaders = if (session != null) {
                        MacCms.mergeHeaders(snapTarget.headers, session.second)
                    } else snapTarget.headers
                    if (shouldSniffFailedDirect(
                            manual, isLive, cause, sniffUrl,
                            sniffUrl in sniffedBefore || sniffUrl in localSniffedUrls,
                        )
                    ) {
                        localSniffedUrls.add(sniffUrl)
                        scope.launch(Dispatchers.Main) {
                            if (gen == switchGeneration) {
                                switchNotice = "直链失败，正在嗅探该地址…"
                            }
                        }
                        val sniffed = try {
                            WebViewSniffer.sniff(
                                sniffUrl, sniffHeaders,
                                FAILED_DIRECT_SNIFF_TIMEOUT_MS,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            null
                        }
                        val candUrl = sniffed?.url?.trim().orEmpty()
                        when {
                            candUrl.isEmpty() -> addFailure(
                                DiagLog.PlayFailure.fromText(
                                    "${sourceName.ifEmpty { "当前源" }}：嗅探该地址未取到可播地址",
                                ),
                            )
                            MacCms.isSamePlayUrl(candUrl, snapTarget.url) ||
                                MacCms.isSamePlayUrl(candUrl, sniffUrl) -> addFailure(
                                DiagLog.PlayFailure.fromText(
                                    "${sourceName.ifEmpty { "当前源" }}：嗅探结果与当前地址相同，未切换",
                                ),
                            )
                            else -> {
                                val candHeaders = MacCms.mergeHeaders(
                                    sniffHeaders, sniffed?.headers ?: emptyMap(),
                                )
                                val candPlay = try {
                                    MacCms.trySniffedCandidate(candUrl, candHeaders, sniffed?.hls == true)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    null
                                }
                                if (candPlay != null) {
                                    switched = Triple(candPlay.url, candPlay.referer, candPlay.headers)
                                    switchedUsedParse = false
                                    switchedCandidates = emptyList()
                                    switchedName = snapIdentity.name.ifEmpty { sourceName.ifEmpty { "当前源" } }
                                    switchedSourceName = snapIdentity.name.ifEmpty { sourceName }
                                    switchedApi = if (snapIdentity.isSpider) sourceApi else snapIdentity.apiOrKey
                                } else {
                                    addFailure(
                                        DiagLog.PlayFailure.fromText(
                                            "${sourceName.ifEmpty { "当前源" }}：嗅探到的地址验活未通过",
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // v1.0.77：自动换线开关（TVBoxOS AUTO_SWITCH_LINE 同款，默认开）——
            // 关了自动换线/换源都不走（只剩上面两步 + 报错）；手动换线不受影响。
            // 快照在主线程取（见上），一轮内决定一致。
            val allowLineSwitch = snapAllowLineSwitch
            try {
                // ① 同源其他线路（v1.0.85：不分源类型——以前只认 MacCMS，
                // 蜘蛛源黑屏后同源多条线一条不试、直接跨源，TVBoxOS
                // tryNextLine 不分源逐条试）。跳过当前线，逐线硬超时，
                // 超时/失败记原因换下一条，试完才跨源。
                // v1.0.101 P0-4：同源判定按当前源身份（跨源后
                // identity 已是新源），不再按进页 video.id/sourceApi。
                val parts = snapVideoId.split(":")
                val hasIdentity = snapIdentity.vodId.isNotEmpty() &&
                    snapIdentity.apiOrKey.isNotEmpty()
                val isSpiderSrc = if (hasIdentity) snapIdentity.isSpider
                    else parts.size >= 3 && parts[0] == "spider"
                val macFound = if (!hasIdentity && parts.size >= 3 && parts[0] == "mac") {
                    findMacSourceForId(snapVideoId, Repo.sources.toList())
                } else null
                val curSource = when {
                    hasIdentity && isSpiderSrc ->
                        Repo.sources.firstOrNull { it.key == snapIdentity.apiOrKey }
                    hasIdentity ->
                        Repo.sources.firstOrNull { it.api == snapIdentity.apiOrKey }
                    macFound != null -> macFound.first
                    isSpiderSrc -> Repo.sources.firstOrNull { it.key == parts[1] }
                    else -> Repo.sources.firstOrNull { it.api == sourceApi }
                }
                val vodId = if (hasIdentity) snapIdentity.vodId
                    else macFound?.second
                        ?: if (isSpiderSrc) parts.drop(2).joinToString(":") else ""
                curSource?.name?.let { localTriedSources.add(it) }
                if (allowLineSwitch && switched == null && !doPlayerSwitch && curSource != null && vodId.isNotEmpty()) {
                    try {
                        val item = snapDetail ?: run {
                            val fetched = if (isSpiderSrc) Repo.spiderDetail(curSource, vodId)
                                else MacCms.detail(curSource.api, vodId, macSiteHeaders(curSource))
                            if (fetched != null) {
                                withContext(Dispatchers.Main) { cachedDetail = fetched }
                            }
                            fetched
                        }
                        if (item != null) {
                            val allLines = MacCms.lines(item)
                            val epName = allLines.getOrNull(snapLineIdx)?.eps
                                ?.getOrNull(snapEp - 1)?.name.orEmpty()
                            val fastFrom = Repo.fastLineFor(curSource.api)
                            val orderedIdx = allLines.indices
                                .filter { it != snapLineIdx }
                                .sortedByDescending { allLines[it].from == fastFrom }
                            for ((pos, idx) in orderedIdx.withIndex()) {
                                if (switched != null) break
                                val line = allLines[idx]
                                val lineName = line.from.ifEmpty { "线路${idx + 1}" }
                                val raw = MacCms.episodeForLine(line, snapEp, epName)
                                    ?.url?.trim().orEmpty()
                                if (raw.isEmpty()) continue
                                val rawKey = triedRawKey(curSource.api, line.from, snapEp, raw)
                                if (rawKey in triedBefore || rawKey in localTriedUrls) {
                                    skipped++
                                    continue
                                }
                                localTriedUrls.add(rawKey)
                                scope.launch(Dispatchers.Main) {
                                    if (gen == switchGeneration) {
                                        switchNotice = "正在切换线路：$lineName（${pos + 1}/${orderedIdx.size}）…"
                                    }
                                }
                                val hardTimeoutMs = MacCms.resolveHardTimeoutMs(
                                    MacCms.playTimeoutSeconds(curSource.timeout),
                                )
                                val outcome = try {
                                    SpiderJarLoader.withHardTimeout(hardTimeoutMs) {
                                        if (isSpiderSrc) {
                                            Repo.resolveSpiderLine(
                                                curSource, line.from, raw, Repo.parses.toList(),
                                            ) { step ->
                                                scope.launch(Dispatchers.Main) {
                                                    if (gen == switchGeneration) switchNotice = step
                                                }
                                            }
                                        } else {
                                            MacCms.resolvePlayUrlDetailed(
                                                raw, curSource.api, Repo.parses.toList(),
                                                curSource.header,
                                                { step ->
                                                    scope.launch(Dispatchers.Main) {
                                                        if (gen == switchGeneration) switchNotice = step
                                                    }
                                                },
                                                line.from,
                                                playUrl = curSource.playUrl,
                                                playTimeoutSec = MacCms.playTimeoutSeconds(curSource.timeout),
                                            )
                                        }
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: TimeoutException) {
                                    MacCms.ResolveOutcome(null, parseHardTimeoutReason(hardTimeoutMs))
                                } catch (e: Exception) {
                                    MacCms.ResolveOutcome(null, "解析异常：${e.message}")
                                }
                                val resolved = outcome.play
                                if (resolved != null) {
                                    localTriedUrls.add(triedResolvedKey(snapEp, resolved.url))
                                }
                                // v1.0.97：解析回与当前相同的地址不算
                                // 切换成功（playTarget 不变、画面不动，
                                // 只闪“已切换”是假换），记原因继续找。
                                if (resolved != null && MacCms.isSamePlayUrl(resolved.url, snapTarget.url)) {
                                    addFailure(
                                        DiagLog.PlayFailure.fromText(
                                            "${curSource.name}·$lineName：解析结果与当前地址相同，未切换",
                                        ),
                                    )
                                } else if (resolved != null) {
                                    switched = Triple(resolved.url, resolved.referer, resolved.headers)
                                    switchedUsedParse = !MacCms.isVideoFormat(
                                        PageParser.normalizePlayUrl(raw, curSource.api),
                                    )
                                    switchedCandidates = outcome.candidates
                                    switchedName = "${curSource.name}（换线路）"
                                    switchedSourceName = curSource.name
                                    switchedApi = curSource.api
                                    switchedLineIdx = idx
                                    switchedIdentity = CurrentSourceIdentity(
                                        if (isSpiderSrc) curSource.key else curSource.api,
                                        curSource.name, vodId, isSpiderSrc, item,
                                    )
                                    // v1.0.101 P2：快速线路写回时才记，
                                    // 过期梯子不写。
                                    switchedFastLine = curSource.api to line.from
                                } else {
                                    addFailure(
                                        DiagLog.PlayFailure.fromText(
                                            "${curSource.name}·$lineName：${outcome.reason}",
                                        ),
                                    )
                                }
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        addFailure(
                            DiagLog.PlayFailure(
                                DiagLog.PlayFailureKind.NO_ADDRESS,
                                "${curSource.name}详情：${e.message}",
                            ),
                        )
                    }
                }
                // ② 其他源同名片：逐源逐线试（v1.0.85：以前每源只试首条
                // 线路，首线死就整源判死）。
                if (allowLineSwitch && switched == null && !doPlayerSwitch) {
                    val cands = try {
                        Repo.findSameTitle(snapVideoTitle, curSource?.api ?: sourceApi)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                    for ((src, item) in cands) {
                        if (switched != null) break
                        localTriedSources.add(src.name)
                        scope.launch(Dispatchers.Main) {
                            if (gen == switchGeneration) {
                                switchNotice = switchToSourceNoticeFor(cause, src.name)
                            }
                        }
                        try {
                            val lines = MacCms.lines(item)
                            val epName = snapDetail?.let { MacCms.lines(it) }
                                ?.getOrNull(snapLineIdx)?.eps?.getOrNull(snapEp - 1)?.name.orEmpty()
                            for ((idx, line) in lines.withIndex()) {
                                if (switched != null) break
                                val raw = MacCms.episodeForLine(line, snapEp, epName)
                                    ?.url?.trim().orEmpty()
                                if (raw.isEmpty()) continue
                                val rawKey = triedRawKey(src.api, line.from, snapEp, raw)
                                if (rawKey in triedBefore || rawKey in localTriedUrls) {
                                    skipped++
                                    continue
                                }
                                localTriedUrls.add(rawKey)
                                val hardTimeoutMs = MacCms.resolveHardTimeoutMs(
                                    MacCms.playTimeoutSeconds(src.timeout),
                                )
                                val outcome = try {
                                    SpiderJarLoader.withHardTimeout(hardTimeoutMs) {
                                        MacCms.resolvePlayUrlDetailed(
                                            raw, src.api, Repo.parses.toList(), src.header,
                                            { step ->
                                                scope.launch(Dispatchers.Main) {
                                                    if (gen == switchGeneration) switchNotice = step
                                                }
                                            },
                                            line.from,
                                            playUrl = src.playUrl,
                                            playTimeoutSec = MacCms.playTimeoutSeconds(src.timeout),
                                                )
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: TimeoutException) {
                                    MacCms.ResolveOutcome(null, parseHardTimeoutReason(hardTimeoutMs))
                                } catch (e: Exception) {
                                    MacCms.ResolveOutcome(null, "解析异常：${e.message}")
                                }
                                val resolved = outcome.play
                                if (resolved != null) {
                                    localTriedUrls.add(triedResolvedKey(snapEp, resolved.url))
                                }
                                if (resolved != null && MacCms.isSamePlayUrl(resolved.url, snapTarget.url)) {
                                    addFailure(
                                        DiagLog.PlayFailure.fromText(
                                            "${src.name}·${line.from}：解析结果与当前地址相同，未切换",
                                        ),
                                    )
                                } else if (resolved != null) {
                                    switched = Triple(resolved.url, resolved.referer, resolved.headers)
                                    switchedUsedParse = !MacCms.isVideoFormat(
                                        PageParser.normalizePlayUrl(raw, src.api),
                                    )
                                    switchedCandidates = outcome.candidates
                                    switchedName = src.name
                                    switchedSourceName = src.name
                                    switchedApi = src.api
                                    switchedLineIdx = idx
                                    switchedIdentity = CurrentSourceIdentity(
                                        src.api, src.name, item.id, false, item,
                                    )
                                } else {
                                    addFailure(
                                        DiagLog.PlayFailure.fromText(
                                            "${src.name}·${line.from}：${outcome.reason}",
                                        ),
                                    )
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            addFailure(
                                DiagLog.PlayFailure(
                                    DiagLog.PlayFailureKind.NO_ADDRESS,
                                    "${src.name}：${e.message}",
                                ),
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // v1052 part5 P2-11（v1.0.51 P2-59 同款）：整轮换源抛错——
                // 包的是换源机器本身的异常，不是某一步的失败，按异常类型
                // 显式定 kind，不再把 e.message 喂给子串分类：超时是
                // NO_ADDRESS，其余是 UNKNOWN（换源流程问题不该显示成解析问题）。
                addFailure(
                    if (e is TimeoutCancellationException) {
                        DiagLog.PlayFailure(
                            DiagLog.PlayFailureKind.NO_ADDRESS,
                            "换源异常：${e.message}",
                        )
                    } else {
                        DiagLog.PlayFailure(
                            DiagLog.PlayFailureKind.UNKNOWN,
                            "换源异常：${e.message}",
                        )
                    },
                )
            }
            // v1.0.101 P0-1：诊断只在全失败时等剩余封顶并入原因；
            // 成功切换直接取消，不拖起播。
            if (switched == null && !doPlayerSwitch && diagDeferred != null) {
                val diag = try {
                    withTimeoutOrNull(3_000L) { diagDeferred.await() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                diag?.let { addFailure(DiagLog.PlayFailure.fromText(it)) }
            } else {
                diagDeferred?.cancel()
            }
            withContext(Dispatchers.Main) {
                // v1.0.84：过期写回整段丢弃——中途用户手动换线/换集/
                // 重试已把代次 +1，这轮梯子是为旧集/旧地址跑的，它的
                // 换地址/报错/清 switching 会把手动选的线路盖掉。
                if (isStaleSwitchWriteback(gen, switchGeneration)) return@withContext
                switchJob = null
                // v1.0.101 P1-3/P1-1：写回前原线路已恢复（位置又
                // 前进）或已切后台/用户暂停——放弃切换，不换走正在
                // 播的线、不在后台出声。手动换线不放弃。
                if (shouldAbandonSwitchWriteback(
                        manual, playing, firstFrameDone,
                        lastAdvanceAt, snapAdvanceAt, SystemClock.uptimeMillis(),
                    ) || (!manual && (backgroundPaused || userPaused))
                ) {
                    switching = false
                    switchNotice = null
                    return@withContext
                }
                // v1.0.43 P1-22：IO 攒的结果在这里一次写回主线程状态。
                localTriedUrls.forEach { triedUrls.add(it) }
                localSniffedUrls.forEach { sniffedFailedUrls.add(it) }
                localTriedSources.forEach { triedSourceNames.add(it) }
                // v1052 part5 P2-11：同文案去重（kind 不同也只留第一条）。
                localFailures.forEach { f ->
                    if (switchFailures.none { it.reason == f.reason }) switchFailures.add(f)
                }
                switching = false
                if (doPlayerSwitch) {
                    // v1.0.77：重试阶梯第二步——换播放器：同一地址切 Exo 重播
                    // 一次（只一次，本窗口内不再换）；playerEpoch++ 让 45 秒
                    // 首帧看门狗重新计时（与 onError 里的 Exo 兜底同款）；
                    // hasAutoSwitchedPlayer 置真，本窗口内不再换播放器。
                    // 注意：本轮不换线（TVBoxOS autoRetry 换播放器后 return
                    // true 同款）——顽固卡死时换线要再等一次 45 秒，最坏
                    // 45+45=90 秒才换线，见 NOTES §71。
                    hasAutoSwitchedPlayer = true
                    SharedEngineHolder.invalidate(
                        SharedEngineHolder.engineKeyFor(snapTarget.url, snapTarget.referer, snapTarget.headers, isLive, engineKind),
                    )
                    SharedEngineHolder.noteExoFallback(snapTarget.url, isLive)
                    playerEpoch++
                    switchNotice = null
                    playerError = null
                } else if (switched != null) {
                    // v1.0.101：胜出源健康分等首帧渲染再 +1，
                    // 解析拿到地址不算播放成功（死地址不加分）。
                    pendingHealthApi = switchedApi
                    pendingHealthGen = gen
                    pendingHealthUrl = switched.first
                    pendingFastLine = switchedFastLine
                    // v1.0.43 P1-20：换源成功不长期留 switchNotice（它会挡住
                    // 首帧看门狗），改成中央短暂闪示（1 秒自动消失）；load
                    // effect 开始时也会清掉它。
                    switchNotice = null
                    // v1.0.77：胜出那次解析的其它直链，下次失败时阶梯第一步用。
                    sniffedCandidates = switchedCandidates
                    // v1.0.16 P0-1a：新地址重新计卡顿
                    stallDetector.reset()
                    // v1.0.56：新地址重新计反复缓冲（旧线路攒的次数不带到新线路）。
                    rebufferTracker.reset()
                    // v1.0.21 A：新地址了，旧的 seek 标志也清掉
                    seeking = false
                    // v1.0.10：顶栏副标题实时更新——切到哪个资源，左上方就
                    // 显示哪个资源名（用户：第 3 点）。手动换线路走详情页
                    // 重进播放页，进页参数就是新线路的源名，已覆盖。
                    if (switchedSourceName.isNotEmpty()) curSourceName = switchedSourceName
                    // v1.0.101 P0-4/P2：更新当前源身份+详情快照，
                    // 跨源清空预加载，快速线路此时才记。
                    switchedIdentity?.let { identity ->
                        if (identity.sourceKey != curSourceIdentity.sourceKey) {
                            preloadCache.clear()
                        }
                        curSourceIdentity = identity
                        identity.detail?.let { cachedDetail = it }
                    }
                    // v1.0.116：快线路等首帧统一消费（见 consumePendingHealth）。
                    // v1.0.5：一次赋值同时换地址和 Referer（见 PlayTarget 注释），
                    // 不要分两步改两个状态，中间重组会释放旧播放器。
                    // v1.0.15 阶段 6：请求头一起换（同上）。
                    detectedLive = false
                    playTarget = PlayTarget(switched.first, switched.second, switched.third)
                    if (switchedLineIdx >= 0) curLineIdx = switchedLineIdx
                    // v1.0.78 C 组：换源成功也同步 Parse 格显示条件。
                    usedParse = switchedUsedParse
                    // v1.0.48 修 1：换源成功立即重写内嵌恢复快照——堵住“全屏
                    // 内换源进行中按返回”的窗口（load effect 的成功后重写只
                    // 在 load 完成后跑，进行中返回会读到旧地址的快照，key
                    // 失配即新建引擎真重缓冲，见 NOTES §41 真因 1）。仅非
                    // 直播；startMs 复用 load-effect 的 computeInlineRestoreStartMs
                    //（InlineHandover 快照优先；引擎位置这里拿不到——
                    // attemptSwitch 在 engine 声明之前，见 NOTES §41）。
                    if (!embedded && !isLive) {
                        val restoreStartMs = computeInlineRestoreStartMs(
                            InlineHandover.positionFor(archiveVideoId, curEp),
                            InlineHandover.durationFor(archiveVideoId, curEp),
                            null,
                            null,
                        )
                        SharedEngineHolder.noteInlineRestore(
                            InlineRestore(archiveVideoId, curEp, switched.first, if (switchedLineIdx >= 0) switchedLineIdx else curLineIdx, switched.second, switched.third, restoreStartMs),
                        )
                    }
                    playerError = null
                } else {
                    // v1.0.100：自动阶梯全失败，当前源健康分 -1
                    // （手动换线失败不扣，手动不是源的错）。
                    val failApi = if (snapIdentity.isSpider) sourceApi else snapIdentity.apiOrKey
                    if (!manual && failApi.isNotEmpty()) Repo.rateSource(failApi, -1)
                    switchNotice = null
                    val tail = if (skipped > 0 && switchFailures.size <= 1) {
                        "\n（其余候选地址之前都已试过，无新源可切）"
                    } else ""
                    // v1.0.16 P0-1b：标题按实际——本轮一条新失败都没有时不是
                    // “全部源都播不了”，而是“没有其他线路可换”；只有试过的源
                    // 覆盖全部已启用源时才写“全部源都播不了”，否则写“以下源
                    // 播不了”。汇总只列真正失败过的源/线路和真实原因，去重保留。
                    // v1.0.21 A：失败页只显示 playerError 的第一行（v1.0.17 D），
                    // 所以第一行绝不能是光秃秃的“以下源播不了：”——用户截图里冒号
                    // 后面什么都没有。第一行直接带上第一条真实失败（源名 + 原因）；
                    // 没有失败可列时用完整的“没有其他线路可换”一句，不留空行。
                    // 注：第一条失败会同时出现在第一行与各源失败汇总里，
                    // 有一行重复（cosmetic，不影响失败页）。
                    val newFailures = switchFailures.size - failuresBefore
                    val enabledNames = Repo.sources.filter { it.enabled }.map { it.name }.toSet()
                    val coversAllEnabled = enabledNames.isNotEmpty() &&
                        enabledNames.all { it in triedSourceNames }
                    val (title, rest) = when {
                        newFailures == 0 || switchFailures.isEmpty() ->
                            "没有其他线路可换（已试过全部候选地址）" to switchFailures.take(8).map { it.reason }
                        coversAllEnabled ->
                            "全部源都播不了：${switchFailures.first().reason}" to switchFailures.drop(1).take(7).map { it.reason }
                        else ->
                            "以下源播不了：${switchFailures.first().reason}" to switchFailures.drop(1).take(7).map { it.reason }
                    }
                    playerError = if (rest.isEmpty()) title
                    else title + "\n" + rest.joinToString("\n") + tail
                }
            }
                } // withTimeout(ATTEMPT_SWITCH_TIMEOUT_MS)
            } catch (e: TimeoutCancellationException) {
                // v1.0.43 P1-22：整体超时——switching=false 并报失败，不让
                // 换源永久卡在“正在切换线路…”；NonCancellable 保证超时后
                // 的状态写回不被取消掉。
                withContext(NonCancellable + Dispatchers.Main) {
                    // v1.0.84：过期写回整段丢弃（见上面主写回同款检查）——
                    // 用户手动操作后，超时的梯子不许再报“换源超时”盖掉
                    // 手动选的线路。
                    if (isStaleSwitchWriteback(gen, switchGeneration)) return@withContext
                    switchJob = null
                    switching = false
                    switchNotice = null
                    if (playerError == null) playerError = "换源超时（${ATTEMPT_SWITCH_TIMEOUT_MS / 60_000} 分钟无响应），可点重试或换线路"
                }
            }
        }
    }

    // v1.0.7：唯一内核是系统播放器（见 Engines.kt），没有切换入口。
    // 注意：attemptSwitch / loadEpisode 定义在上面——Kotlin 本地函数不能先用后定义。
    // v1.0.116：首帧统一消费 pending 健康分/快线路——代次或目标
    // 地址对不上（已换集/换线/新一轮梯子）直接丢弃不记分。
    fun consumePendingHealth() {
        if (pendingHealthApi.isNotEmpty() &&
            pendingHealthGen == switchGeneration &&
            pendingHealthUrl == playTarget.url
        ) {
            Repo.rateSource(pendingHealthApi, 1)
            pendingFastLine?.let { (api, from) -> Repo.rememberFastLine(api, from) }
        }
        pendingHealthApi = ""
        pendingHealthGen = -1
        pendingHealthUrl = ""
        pendingFastLine = null
    }
    fun markFirstFrame() {
        if (!firstFrameDone) {
            firstFrameDone = true
            consumePendingHealth()
        }
    }

    val engineCallbacks = remember { EngineCallbacks() }
    engineCallbacks.onPlayingChanged = { isPlaying ->
        playing = isPlaying
        if (isPlaying) {
            // 切源成功出画面了，把“正在切换”提示清掉
            switchNotice = null
            // v1.0.21 A：出画面了，seek 已完成，标志清掉
            seeking = false
            // v1.0.43 P1-23：只有新地址首播或用户主动从暂停恢复时才重置
            // 卡顿检测与位置基准；Exo 进出缓冲导致的 isPlaying 翻转不重置，
            // 否则慢性卡顿永远攒不够触发条件。
            if (stallResetGate.shouldResetOnPlaying()) {
                // v1.0.16 P0-1a：出画面了——卡顿检测清零（新线路重新计），
                // 并后台预解析下一集（切集时直接用，不用再等解析）。
                // v1.0.17 A：lastPos/lastAdvanceAt 也一起清零（新线路重新计）。
                stallDetector.reset()
                // v1.0.90：起播即取消海报预取，后台不与播放抢带宽。
                Repo.cancelPosterPrefetch()
                // v1.0.56：新地址重新计反复缓冲（与 StallDetector 同款清零点）。
                rebufferTracker.reset()
                lastPos = -1L
                lastAdvanceAt = 0L
                if (!isLive && curEp < video.episodes) preloadEpisode(curEp + 1)
            }
        }
    }
    // v1.0.16 P0-1a：onBuffering 只留 `buffering = b` 给转圈 UI——卡顿改按
    // 播放位置判（StallDetector，见下面的 500ms 轮询）；缓冲标志卡住/晚到时
    // 位置明明在前进也不能算卡顿。旧的“缓冲结束算时长、≥2 秒计一次卡顿”
    // 逻辑已删。
    engineCallbacks.onBuffering = { b ->
        // v1.0.24 网速埋点：false→true 的跳变计一次进缓冲（首帧前那次是起播缓冲）
        if (b && !buffering) {
            bufferingCount++
            // v1.0.56：首帧后的进缓冲计一次反复缓冲（起播缓冲不算）；60 秒内
            // 攒够 3 次由下面的 500ms 轮询走 attemptSwitch 换线（见 RebufferTracker）。
            if (firstFrameDone) rebufferTracker.onRebuffer(SystemClock.uptimeMillis())
        }
        buffering = b
    }
    // v1.0.24 网速埋点：首帧渲染 = 用户看到画面的时刻，每集只记一次
    engineCallbacks.onFirstFrame = {
        if (!firstFrameDone) {
            markFirstFrame()
            val now = SystemClock.uptimeMillis()
            Log.d(
                "PlaySpeed",
                "首帧耗时 ${now - playStartMs}ms（解析 ${resolvedAtMs - playStartMs}ms + 起播 ${now - resolvedAtMs}ms），" +
                    "进缓冲 $bufferingCount 次，位置卡顿 ${stallDetector.stallCount()} 次",
            )
        }
    }
    // v1.0.9：真实缓冲进度（MediaPlayer onBufferingUpdate），进度条已缓冲段用它画
    engineCallbacks.onBufferedPercent = { bufferedPct = it }
    // v1.0.20：视频原始尺寸到了就记下来，transform effect 拿它算矩阵。
    engineCallbacks.onVideoSizeChanged = { w, h -> videoSize = w to h }
    engineCallbacks.onError = { msg ->
        playing = false
        // v1.0.27：崩溃现场记录——播放器报错也记下来（频道/内核/原因），
        // 下次打开在“我的 → 关于”能看到、能导出。
        CrashLog.recordPlayError(ctx, curLiveName, engineLabel, playTarget.url, msg)
        // v1.0.12：直播不自动换源（换源是按片名搜其他源，直播没有片名可搜），
        // 直接报失败；点播才走 attemptSwitch。
        // v1.0.101 P1-1：后台暂停时报错不自动换线/换台出声，
        // 只记错误页，回前台用户手动重试/换线。
        if (backgroundPaused && playerError == null) {
            playerError = msg
        } else if (!switching && playerError == null) {
            // v1.0.25：直播先试下一个同名地址（tryNextLiveSameName），
            // 同名全试完才报失败；点播才走 attemptSwitch。
            if (isLive) {
                if (!useExoEngine && msg.contains("系统播放器失败 what=1")) {
                    // v1.0.26：系统播放器报 MEDIA_ERROR_UNKNOWN（what=1）时
                    // 兜底切直播专用内核重试一次（只限直播）：把地址记进
                    // 持有者的直播兜底名单（v1.0.47 R5，App 级，跨交接），重组
                    // 重建 Exo 引擎重播同一地址；此时不报失败、不试同名地址——
                    // Exo 再失败才走同名重试。只认 "系统播放器失败 what=1" 这一句：
                    // Exo 自己报的错（"Exo 播放失败 …"）与超时/初始化失败不触发
                    // 兜底，防两个内核之间来回横跳。
                    // v1.0.48 修 1b：先 invalidate 再记兜底——sameMedia 复用
                    // 后，光靠 useExo 翻转换 key 不再建新引擎（acquire 会复
                    // 用旧系统内核），兜底等于没切；必须先摘 holder 引用，
                    // 重组时 acquire 才新建 Exo 引擎（engineKey 在 onError
                    // 声明之后，用 engineKeyFor 现算，与 liveStallRetry 同款）。
                    SharedEngineHolder.invalidate(
                        SharedEngineHolder.engineKeyFor(playTarget.url, playTarget.referer, playTarget.headers, isLive, engineKind),
                    )
                    SharedEngineHolder.noteExoFallback(playTarget.url, isLive)
                } else if (!tryNextLiveSameName()) {
                    playerError = "直播流失败：${liveFailureText(msg)}${liveFailSuffix()}"
                }
            } else if (lastAdvanceAt > 0L) {
                // v1.0.77：errorWithRetry 语义（TVBoxOS PlayFragment 同款）——
                // 已开播（位置前进过，点播才记、见轮询循环）时引擎报错不重试、
                // 不换线、不切内核；只报失败，手动换线/重试仍可用。v1.0.72
                // 规则 C 的“硬错才换”只管开播前的硬错（lastAdvanceAt==0
                // 时走下面的 Exo 兜底/attemptSwitch）；直播不走这里（直播有
                // 自己的同名重试梯子）。
                playerError = msg
            } else if (vodShouldFallbackToExo(
                    isLive,
                    useExoEngine,
                    SharedEngineHolder.isExoFallback(playTarget.url, isLive),
                    engineMode = engineMode,
                )) {
                // v1.0.31：点播系统内核报错 → 切 Exo 重播同一地址，只一次
                //（记进持有者的点播兜底名单，v1.0.47 R5，App 级；add 即触发
                // 重组重建引擎；playerEpoch++ 让 45 秒首帧看门狗也重新计时，
                // 见下）；Exo 再失败（useExoEngine 为真）才走 attemptSwitch。
                // v1.0.71 ⑧：只有自动档才进这个分支——系统档失败直接走
                // 下面的 attemptSwitch（换线路/换源，内核不变、不切 Exo）。
                // v1.0.48 修 1b：先 invalidate 再记兜底（同直播 what=1
                // 分支——sameMedia 复用后，光靠 useExo 翻转不再建新引擎）。
                SharedEngineHolder.invalidate(
                    SharedEngineHolder.engineKeyFor(playTarget.url, playTarget.referer, playTarget.headers, isLive, engineKind),
                )
                SharedEngineHolder.noteExoFallback(playTarget.url, isLive)
                playerEpoch++
            } else attemptSwitch(msg)
        }
    }
    engineCallbacks.onEnded = {
        if (effLive) {
            // v1.0.106：直播（含点播详情里的直播流）结束=断流，走重连
            // 梯子，真断流才换线；不按点播播完切源/切集。
            liveStallRetry("直播流结束，重新连接")
        } else if (autoPlay && curEp in 1 until video.episodes) {
            onEpChange(curEp + 1, curLineIdx)
        } else {
            // v1.0.9 第 7 点第 1 条：播到最后一集才停，并弹提示（重播/返回），
            // 不要卡在最后一帧没反应
            playing = false
            endedNotice = true
        }
    }

    // v1.0.46：引擎所有权从 composable 的 remember 抽到 App 级持有者
    // （SharedEngineHolder）——内嵌与整页两个 PlayerScreen 只挂接/脱离
    // 同一个引擎：同一个 EngineKey（地址 + Referer + 请求头 + 直播标志
    // + 内核选择）就复用同一实例，回调重绑到当前 composable；只有真正
    // 换目标（换集/换线路/换台/换源，key 变了）才建新引擎。playerEpoch++
    // 本身不再重建引擎——同 key 重建必须先调 invalidate()（断流重试/
    // 首帧超时那三处已调），否则 acquire 按 key 命中复用旧引擎。
    val engineKey = SharedEngineHolder.engineKeyFor(playTarget.url, playTarget.referer, playTarget.headers, isLive, engineKind)
    // v1052：acquire 的结果留一份——本屏是不是复用进场；复用时跳过 load 不变。
    val acquiredEngine = remember(playTarget, playerEpoch, engineKind) {
        // v1.0.31：直播 FLV 走 Exo，其余直播与点播默认走系统播放器；
        // 点播系统内核失败过的地址走 Exo（持有者的点播兜底名单，isLive=false）。
        // v1.0.71 ⑦：点播软解档直接走 Exo（needsExoEngine 里已算进
        // useExoEngine）；硬解/软解的解码器限制不在这里做——Exo 的
        // DecodeModeSelector 在每次解码器初始化时按当前档过滤候选列表，
        // 回退开关 setEnableDecoderFallback(true) 只在当档列表里走。
        // v1.0.71 ⑧：核心档也在 needsExoEngine 里已算进 useExoEngine——
        // 系统档永远是 SysEngine、Exo 档永远是 ExoEngine；直播的
        // ExoEngine 构造时把 DecodeModeSelector 的过滤关掉（直播解码
        // 不受解码档限制，见 ExoEngine 的 init 块）。
        SharedEngineHolder.acquire(engineKey, engineCallbacks) { _, cb ->
            when (engineKind) {
                EngineKind.EXO -> ExoEngine(ctx, playTarget.referer, cb, playTarget.headers, isLive = isLive)
                EngineKind.SYSTEM -> SysEngine(ctx, playTarget.referer, cb, playTarget.headers)
            }
        }
    }
    val engine: PlayEngine = acquiredEngine.engine
    // v1.0.43 P0-9：引擎创建时绑定的集号——DisposableEffect(engine) 退出
    // 存历史时用它（旧引擎 + 旧集进度同源），不用 rememberUpdatedState 的
    // 最新 curEp；engineEpRef 供 ON_PAUSE 监听读（监听只在 lifecycleOwner
    // 变时重建，闭包里的 curEp 会过期，ref 永远跟当前引擎走）。
    val engineEp = remember(engine) { curEp }
    val engineEpRef by rememberUpdatedState(engineEp)
    // v1.0.117：引擎绑定身份（影片+集）——存历史/轮询快照只认引擎
    // 实际 load 过的身份，共享引擎旧位置不记到新影片名下。
    val engineVideoId = remember(engine) { archiveVideoId }
    val engineVideoIdRef by rememberUpdatedState(engineVideoId)
    // v1.0.27 闪退修：当前引擎引用——load effect 在净化挂起后回来时
    // 校验，净化期间切台/换源重建了引擎，旧 effect 绝不能再往已释放
    // 的旧引擎上 load（原生层 use-after-free，直接闪退）。
    val currentEngine by rememberUpdatedState(engine)

    // v1.0.27：崩溃现场记录——进播放页（换台/换源重建引擎都算）就把
    // 频道名、内核、地址写下来；正常退出时 DisposableEffect(Unit)
    // 清掉。闪退后文件还在，下次打开在“我的 → 关于”能看到、能导出。
    LaunchedEffect(playTarget, engine) {
        CrashLog.markPlayStart(ctx, curLiveName, engineLabel, playTarget.url)
    }

    // v1.0.43 P2-19：transform 应用点（effect 与 AndroidView.update 共用）
    // ——TextureView 重建后新实例的 transform 是单位矩阵，只在 effect 里
    // 设一次会在重建后丢回拉伸铺满，update 里也要重设。
    fun applyVideoTransform(tv: TextureView) {
        val (vw, vh) = videoSize
        if (vw <= 0 || vh <= 0 || viewSize.width <= 0 || viewSize.height <= 0) return
        try { tv.surfaceTexture?.setDefaultBufferSize(vw, vh) } catch (_: Exception) {}
        try { tv.setTransform(computeVideoTransform(aspect, viewSize.width, viewSize.height, vw, vh).toMatrix()) } catch (_: Exception) {}
    }

    // v1.0.20：画面尺寸生效处——视频尺寸、视图尺寸、选项三者齐了才算
    // transform 设到 TextureView 上；同时把缓冲尺寸改成视频原始尺寸，
    // 否则 MediaPlayer 先把画面按视图尺寸 letterbox 一遍，transform 再算
    // 一遍就双重套边。
    LaunchedEffect(aspect, videoSize, viewSize, textureViewRef.value) {
        val tv = textureViewRef.value ?: return@LaunchedEffect
        applyVideoTransform(tv)
    }

    // v1.0.7：父级集数一变（下一集/上一集/选集/播完连播）就在页内换集解析，
    // 不退页、不回详情页；首集没有直链（从历史续播进来）时首进也走一次解析。
    LaunchedEffect(ep) {
        if (ep != curEp) {
            val manualFrom = pendingManualFromLineIdx
            pendingManualFromLineIdx = null
            loadEpisode(ep, manualFromLineIdx = manualFrom)
        }
    }
    LaunchedEffect(Unit) {
        if (curUrl.isEmpty()) loadEpisode(ep)
    }
    // v1052 part7 P2-04：Exo 后台预热——首次建播放器的 SimpleCache 扫盘 +
    // 解码器预热不在播放链路上等（后台线程跑一次，失败静默）；本屏首个
    // 引擎就是 Exo 时仍在主线程建（同一次组合），只暖下一次。
    LaunchedEffect(Unit) {
        ExoPlayerHolder.prewarm(ctx)
    }

    // v1.0.47 P2-1：上一路净化槽位的 token（serve() 返回地址里的那一个）——
    // 换集/换源起播前对旧 token 调 stop(token)，不用等到退出播放页才整清。
    var lastPurifyToken by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(playTarget, engine) {
        if (!urlValid) {
            playerError = "该集没有可播放地址"
            return@LaunchedEffect
        }
        // v1.0.43 P1-20：新地址开始加载即清 switchNotice（换源成功的提示
        // 不带到下一轮，否则首帧看门狗会被它挡住）；P0-8：这里不再清零
        // liveStallState（重试计数不随引擎重建清零）。
        switchNotice = null
        // v1.0.43 P1-23：新地址首播，下一声 onPlayingChanged(true) 要重置
        // 卡顿检测。
        stallResetGate.onNewLoad()
        // v1.0.43 P1-26：新地址了，上次 seek 的累加基数作废。
        // v1.0.29：换地址/重建引擎，首帧与直播断流计时都重算（P1：换线路后
        // 首帧看门狗不重置的老问题也在这里一起修）。
        // v1.0.48 修 4：firstFrameDone = false 不再无条件先置——只在真正
        // 走正常 load 路径时才置（见下面复用分支之后）；复用命中时不碰它，
        // 否则新屏第一帧就显示“正在加载…”（真因 4）。
        // v1.0.40：新集/换台重新计网速，上一集的采样不带到这一集。
        PlaybackSpeedMeter.reset()
        triedUrls.add(playTarget.url.trim())
        // v1.0.46：共享引擎复用——这个引擎已经 load 过同一目标地址
        // （内嵌 ⇄ 全屏交接），直接跳过净化 + load：解码器本来就在播，
        // 再 load 一次等于 mp.reset()/重设 MediaSource，白白重缓冲。
        // 复用时也不置 buffering（没有加载过程，转圈不该出现）；复用命中
        // 时不碰 firstFrameDone（修 4），500ms 轮询读到位置前进就置真，
        // 不误触发。
        if (SharedEngineHolder.isLoadedWith(engine, playTarget.url, archiveVideoId, curEp)) {
            // v1.0.47 P1-2/P1-3：复用时从引擎拉一次真实状态（只在复用分支做，
            // 新建分支走正常回调）——新屏的 playing/videoSize/bufferedPct/
            // buffering 都从 remember 初始值起步，引擎在播也不会再发一次
            // onPlayingChanged/onVideoSizeChanged，不拉就一直错到下一次翻转。
            playing = try { engine.isPlaying() } catch (_: Exception) { false }
            videoSize = try { engine.videoSize() } catch (_: Exception) { 0 to 0 }
            bufferedPct = try { engine.bufferedPercent() } catch (_: Exception) { 0 }
            buffering = try { engine.isBuffering() } catch (_: Exception) { false }
            // v1.0.47 P1-2/P1-3（长按 2x）：复用分支里显式按当前 UI 速度调一次
            // 引擎速度（与 LaunchedEffect(speed, engine) 同款写法）——长按 2x
            // 不持久化，交接时 key 没变、那个 effect 不重跑，引擎会保持 2x 而
            // UI 显示设置值。
            try { engine.setSpeed(if (isLive) 1.0f else speed) } catch (_: Exception) {}
            // v1052 part1 P1-05：复用分支也按设置值同步画面比例——aspect 是
            // 无 key 的 remember，常驻直播内嵌切屏重建后复用引擎、只同步
            // 了速度，比例还停在旧值（全屏里改过比例后回内嵌就丢）；设置里
            // 已持久化，读回来即与面板一致。
            aspect = normalizeAspect(playSettingsAspect)
            // 引擎已经在播这个目标（位置/时长已出）才算“已出画面”：首帧
            // 看门狗与缓冲转圈都停掉；还在起播（位置/时长都是 0）时不动
            // 这两个标志——45 秒看门狗继续盯着，播过的位置 >0 直接把
            // firstFrameDone 置真。
            val reusePos = try { engine.position() } catch (_: Exception) { 0L }
            val reuseDur = try { engine.duration() } catch (_: Exception) { 0L }
            if (reusePos > 0L || reuseDur > 0L) {
                buffering = false
                markFirstFrame()
            }
            // v1.0.48 修 2：isLoadedWith 为真即无条件跳过净化 + load——
            // load() 返回 false 已不 markLoaded（v1.0.47 P1-1），“已标记
            // 但失败”的防护已由 load 返回值覆盖；位置/时长都是 0 只是还
            // 没起播，不是失败证据（直播 duration 恒为 0 更容易命中），
            // 不再经 shouldRetryReuseLoad 落正常 load 路径（真因 2，
            // 该函数已删）。0 且无报错时让引擎继续起播，首帧到了
            // onFirstFrame / 轮询位置前进自然会置真——此时 spinner 显示
            // “正在加载…”是诚实的起播加载，不是 bug。
            // v1.0.48 修 3 曾在这里刷新看门狗计时起点到交接时刻；v1052
            // part1 P2-08：不刷新——markLoaded 会把 loadStartMs 重置，
            // 每次交接都给两路看门狗续 45 秒（长片看一半切屏就永远等不
            // 到超时）。loadStartMs 留在首次加载时刻；交接后看门狗误判
            // 由 P2-01（缓冲预算从缓冲起点算）与 5000ms 下限兜底，
            // loadedTargetUrl 不变，isLoadedWith 仍有效。
            // v1.0.48 修 6：复用时记 key 命中与起播窗口读数（只在交接时记一次）。
            Log.d("PlayerScreen", "复用引擎跳过 load：url=${CrashLog.sanitizeUrlForLog(playTarget.url)} reusePos=$reusePos reuseDur=$reuseDur buffering=$buffering playing=$playing")
            // v1.0.47 P2-5：复用命中且引擎是暂停态的直播，直接 play()——
            // 直播没有暂停概念，划掉画中画后重进不应停在暂停态。
            // v1052 part1 P1-03：用户手动暂停时不自动续播（暂停意图在
            // userPaused 里，同集换源/重试保留）。
            if (isLive && !userPaused) {
                try { if (!engine.isPlaying()) engine.play() } catch (_: Exception) {}
            }
            return@LaunchedEffect
        }
        // v1.0.48 修 4：真正要走正常 load 路径时才把 firstFrameDone 置假
        //（复用分支已在上面 return，没走到这里）。
        firstFrameDone = false
        // v1.0.77 审查 P0：新地址正常 load 时 lastAdvanceAt/lastPos 也清零
        // （与 firstFrameDone 同款清零点）——onError 的“已开播”守卫读
        // lastAdvanceAt 判是否重试；不清零时换线后新目标起播失败前还留
        // 着旧线路的前进时刻，守卫误判“已开播”直接报失败、不重试不换线
        // （重试阶梯在第二条死线起就断了）。复用分支（上面已 return）不
        // 碰它——交接复用的引擎本来就在播，清零会把已开播误判成未开播。
        // lastPos 也一起清（与 onPlayingChanged 的清零对齐；轮询的
        // pos > 0 守卫兜底，-1 初值不会伪造前进）。
        lastAdvanceAt = 0L
        lastPos = -1L
        try {
            // TVboxOSC PlayFragment.playUrl：m3u8 先走净化（主列表→变体→
            // 去广告分片），再喂播放器；非 m3u8 或净化失败都直接播原地址。
            // v1.0.15 阶段 6：净化取主列表也要带头（防盗链的站主列表本身
            // 就要 Referer/Cookie）；合并顺序与 SysEngine 一致：默认 UA
            // → 站点/解析 header（站点 UA 优先）→ 解析返回的 Referer 优先。
            val headers = buildMap {
                put("User-Agent", MacCms.UA)
                putAll(playTarget.headers.filterValues { it.isNotEmpty() })
                if (playTarget.referer.isNotEmpty()) put("Referer", playTarget.referer)
            }
            // v1.0.12 性能 P10：净化是网络请求（先出主列表再定变体），
            // 以前净化期间 buffering 还是 false、画面全黑没任何反馈；
            // 现在净化前先把 buffering 置真，spinner 立刻出现。
            buffering = true
            // v1.0.29 P0-6：直播 HLS 不走点播的去广告净化——净化会把分片按
            // 前缀数、删掉“少数派”（直播的顺序分片名正好长这样），还把清理
            // 出的列表当静态快照经本机服务喂给播放器，滑动窗口永远不更新，
            // 播完最初几秒就卡住。直播直接播原地址。
            // v1.0.47 P2-1：起播前先停掉上一路净化槽位（旧 token），再净化
            // 新地址；新地址走净化服务时把它的 token 记下来，下一轮再停。
            if (!isLive) {
                lastPurifyToken?.let { M3u8Purify.stop(it) }
                lastPurifyToken = null
            }
            val finalUrl = if (isLive) playTarget.url else M3u8Purify.purifyForPlay(playTarget.url, headers)
            if (!isLive) lastPurifyToken = M3u8Purify.tokenOf(finalUrl)
            // v1.0.31：不用再 Java 层预解析 302——Exo 的 OkHttpDataSource
            // 自带跳转跟随，直接播原地址（v1.0.30 的 resolveRedirects 已删）。
            val playUrl = finalUrl
            // v1.0.27 闪退修：净化是挂起的网络请求，期间切台/换源会取消
            // 本 effect 并释放旧引擎；净化若不响应取消，回来后先确认还
            // 活着、引擎还是当前这一个，否则直接停，不调已释放引擎的 load。
            ensureActive()
            if (engine !== currentEngine) return@LaunchedEffect
            // v1.0.47 P0-2：起播位置只在“同一集换源”（playTarget 变了但 curEp
            // 没变，lastLoadEp 判）时用当前位置——引擎实时位置优先（换源时
            // 旧引擎仍在播，位置有效），读不到/为 0 时用 InlineHandover 快照
            //（新引擎刚建、位置还是 0）；换集/首播仍用进页 startMs。注意
            // startMs 也用于 ExoEngine.load 的 setMediaSource，同一处改。
            val sameIdentityAsLastLoad = lastLoadVideoId == archiveVideoId && lastLoadEp == curEp
            val ownHistory = Repo.history[archiveVideoId]
            val loadStartMs = clampLoadStartMs(
                isLive,
                decideIsolatedLoadStartMs(
                    currentVideoId = archiveVideoId,
                    currentEp = curEp,
                    lastLoadVideoId = lastLoadVideoId,
                    lastLoadEp = lastLoadEp,
                    entryVideoId = entryVideoId,
                    entryEp = entryEp,
                    entryStartMs = startMs,
                    ownHistoryStartMs = resumeStartMs(
                        ownHistory?.posMs ?: 0L,
                        ownHistory?.durMs ?: 0L,
                        ownHistory?.ep ?: -1,
                        curEp,
                        playSettingsRemember,
                        ownHistory?.identityVerified == true,
                    ),
                    // v1.0.118：引擎位置只在它实际 load 的就是本片本集
                    // 时才传——load 失败/还没 load 时引擎里是上一部。
                    enginePosMs = if (SharedEngineHolder.wasLoadedAs(engine, archiveVideoId, curEp)) {
                        try { engine.position() } catch (_: Exception) { null }
                    } else null,
                    handoverPosMs = InlineHandover.positionFor(archiveVideoId, curEp),
                ),
                // 同影片同集换源才用引擎时长夹紧（新片/新集时引擎时长还是旧的）。
                if (sameIdentityAsLastLoad) {
                    try { engine.duration() } catch (_: Exception) { 0L }
                } else 0L,
            )
            // v1.0.47 P1-1：load 返回 false（快速失败：Exo 不支持的协议、
            // setDataSource 抛异常等）时不 markLoaded——失败的 load 不许
            // 标成已加载，否则交接复用时跳过 load、播不了还一直转圈。
            // v1.0.118：lastLoad 身份也只在 load 成功后才记——失败时记
            // 上会让重试误判同集换源，把引擎里上一部的位置当起播点。
            if (engine.load(playUrl, loadStartMs)) {
                lastLoadVideoId = archiveVideoId
                lastLoadEp = curEp
                SharedEngineHolder.markLoaded(engine, playTarget.url, archiveVideoId, curEp)
            }
            // v1052 part1 P1-03：用户手动暂停后同集换源/重试起播——load 完
            // 立即暂停，暂停意图不丢（SysEngine 侧记 pendingPlayWhenReady，
            // Exo 侧 playWhenReady=false，起播前就刹住，不会闪播一帧）。
            if (userPaused) {
                try { engine.pause() } catch (_: Exception) {}
            }
            if (!embedded && !isLive) {
                // v1.0.47 P1-11：startMs 是复用失败时的唯一回退值，不许写死 0——
                // 优先用 InlineHandover 快照（轮询每 500ms 写的位置），拿不到
                // 再用引擎实时位置/时长现算，两者都拿不到才写 0L
                //（见 computeInlineRestoreStartMs）。
                val restoreStartMs = computeInlineRestoreStartMs(
                    InlineHandover.positionFor(archiveVideoId, curEp),
                    InlineHandover.durationFor(archiveVideoId, curEp),
                    try { engine.position() } catch (_: Exception) { null },
                    try { engine.duration() } catch (_: Exception) { null },
                )
                SharedEngineHolder.noteInlineRestore(
                    InlineRestore(archiveVideoId, curEp, playTarget.url, curLineIdx, playTarget.referer, playTarget.headers, restoreStartMs),
                )
            }
        } catch (e: CancellationException) {
            // v1.0.29 P0-2：取消（切台/换源时本 effect 被取消）不是播放器
            // 已释放——CancellationException 是 IllegalStateException 的
            // 子类，以前掉进下面那个 catch 执行 playerEpoch++，连锁重建
            // 播放器。取消必须原样抛出，让协程正常结束。
            throw e
        } catch (e: IllegalStateException) {
            // v1.0.5：播放器已释放（换源重建播放器的竞态）——这是播放器状态
            // 问题，不是地址问题。v1.0.4 在这里统一标成地址问题并走换源，
            // 地址明明是对的还越换越错。现在重建一次播放器再播，不标地址问题。
            buffering = false
            // v1.0.46：同 key 重建前先 invalidate（同 liveStallRetry），
            // 否则 acquire 按 key 命中复用已释放/已坏的旧引擎。
            SharedEngineHolder.invalidate(engineKey)
            playerEpoch++
        } catch (e: Exception) {
            buffering = false
            if (!switching) {
                // v1.0.25：直播初始化失败也先试下一个同名地址。
                if (isLive) {
                    if (!tryNextLiveSameName()) playerError = "播放器初始化失败：${e.message ?: "未知错误"}${liveFailSuffix()}"
                } else attemptSwitch("播放器初始化失败：${e.message ?: "未知错误"}")
            }
        }
    }
    // v1.0.5 看门狗：缓冲超过 45 秒还没出画面，按连接超时走自动换源
    // （分片首个 671KB~1.1MB、:65/:9999 端口，弱网下 20 秒根本不够）。
    // v1.0.12：直播不自动换源，超时直接报失败。
    // v1.0.101 P2/P1-1：看门狗键带 playTarget/epoch 与暂停态——
    // 换目标/回前台/恢复播放都重新计时，不拿旧预算立刻开火。
    LaunchedEffect(buffering, playTarget, playerEpoch, backgroundPaused, userPaused) {
        if (buffering && !backgroundPaused && !userPaused) {
            // v1052 part1 P2-01：45 秒预算从缓冲起点算——本 effect 在
            // buffering 翻真时启动，起点即缓冲起点；以前用 loadStartMs()
            //（从 load 起点算），加载慢时缓冲刚起就只剩几秒、直接误判。
            // v1052 part1 P1-03：用户手动暂停时不盯——暂停的缓冲是用户
            // 停住的，不是卡住；暂停后重建引擎（换源/重试）也不自动续播。
            val bufferingSinceMs = System.currentTimeMillis()
            // v1.0.72：缓冲起点的位置快照——到期时位置动过 = 慢但在前进，
            // 不切（见 shouldFireBufferWatchdog）；位置读不到时用
            // lastAdvanceAt 的变化兜底。旧的 !playing 门已删：系统内核中途
            // 缓冲时 playing 仍为真，单次缓冲超 45 秒永远够不着这路看门狗
            // （已知缺口，调研报告 §①-1），现按位置前进判，堵住它。
            val bufferStartPosMs = try { engine.position() } catch (_: Exception) { null }
            val bufferStartAdvanceAtMs = lastAdvanceAt
            delay(watchdogRemainingMs(bufferingSinceMs, System.currentTimeMillis()))
            // v1.0.72：位置前进过 = 缓冲期内内容在前进（seek 跳变也算前进，
            // 它会更新位置快照；小步前进还会更新 lastAdvanceAt）→ 不切。
            // 两者都没动 = 位置全程不动，真卡死 → 切。seek 中途跳变会压住
            // 本次触发（新位置只给了不足 45 秒，不该按旧预算切），死流由
            // StallDetector 在 seek 后约 53 秒兜底（缓冲暂停上限 45 秒 +
            // 再冻 8 秒；seek 跳变本身会置 started=true，不会漏）。
            val bufferEndPosMs = try { engine.position() } catch (_: Exception) { null }
            val positionAdvanced = (bufferStartPosMs != null && bufferEndPosMs != null &&
                bufferEndPosMs != bufferStartPosMs) || lastAdvanceAt != bufferStartAdvanceAtMs
            if (shouldFireBufferWatchdog(
                    buffering, playerError, switching, userPaused, positionAdvanced,
                    backgroundPaused, epLoading,
                )) {
                if (isLive) {
                    // v1.0.29 P1：直播缓冲超时也走断流重试梯子（以前要求
                    // !playing，饿死时 playing 仍是 true，永远不触发）。
                    // v1.0.72：用户暂停已由 shouldFireBufferWatchdog 拦住，
                    // 这里不再重复判 userPaused；位置前进过也不进梯子
                    // （慢但在播的直播不切，卡死才重试）。
                    liveStallRetry("直播缓冲超过 45 秒")
                } else {
                    // v1.0.77：引擎有错误详情时缀上（系统/Exo 返回 null，原因不变）。
                    val engineDetail = try { engine.lastErrorDetail() } catch (_: Exception) { null }
                    attemptSwitch(engineTimeoutReason("连接超时（45 秒无画面）", engineDetail), cause = SwitchCause.TIMEOUT)
                }
            }
        }
    }
    // v1.0.43 P2-17：网速循环已并进下面的 500ms 轮询（同一个节拍），不再
    // 另起一路每 500ms 写 speedText 触发整页重组。采样逻辑不变（计速器
    // 优先、UID 流量兜底，第一拍只记基线、不显示）。
    // v1.0.40：加载时实时网速——转圈显示期间每 500ms 读一次实测速度
    // （PlaybackSpeedMeter，LocalProxy 分片 + Exo 采样）；没采到样
    // （0）就不显示速度，只写“正在加载…”；加载结束清掉。
    // v1.0.41：两路都够不着的直连点播（mp4 / 无鉴权 m3u8 经系统内核
    // 直连）加 UID 流量兜底——计速器没样时读 TrafficStats 的增量；
    // 有样时优先计速器（准），兜底只补没样的那一路。第一拍只记基线、
    // 不显示，避免把之前攒的量算进来。
    // v1.0.27：首帧看门狗——buffering 标志翻回 false、首帧却一直没渲染
    // 时，上面那个缓冲看门狗永远不触发（它只在 buffering 为真时计时），
    // 页面会静默黑屏。playTarget 换后 45 秒还没出首帧，按连接超时走
    // 同一套失败路径（直播先试同名地址，点播走自动换源）。解析/换源
    // 进行中（switchNotice/epLoading/switching）不触发，等解析自己
    // 的超时；位置在走时 firstFrameDone 已在轮询里置真，不误触发。
    // v1.0.31：keys 里加 playerEpoch——引擎重建（点播切 Exo 兜底等）后
    // 看门狗重新计时；否则 load effect 把 firstFrameDone 置 false
    // （false→false 不触发重组），新引擎 45 秒无首帧没人管。
    LaunchedEffect(playTarget, firstFrameDone, playerEpoch, backgroundPaused, userPaused) {
        if (firstFrameDone) return@LaunchedEffect
        // v1.0.47 P2-11：delay 用剩余时间——计时起点随引擎走
        //（SharedEngineHolder.loadStartMs()，markLoaded 时记），交接重挂
        // 不重新计时 45 秒；未记过按 45_000 全额计。
        delay(watchdogRemainingMs(SharedEngineHolder.loadStartMs(), System.currentTimeMillis()))
        // v1.0.43 P1-20：只看解析中状态（epLoading/switching），不再依赖
        // switchNotice（见 shouldFireFirstFrameWatchdog）。
        // v1.0.47 R9/L7：暂停时不触发（传当前 playing）——暂停在 0 位置交接
        // 后 firstFrameDone 恒 false，45 秒后会误报“连接超时”走 attemptSwitch。
        // v1052 part1 P2-02：缓冲中不触发（传当前 buffering）——缓冲看门狗
        // 已在盯同一段卡住，两路同时开火会双倍消耗重试梯子。
        if (shouldFireFirstFrameWatchdog(
                firstFrameDone, playerError, switching, epLoading, playing, buffering,
                backgroundPaused, userPaused,
            )) {
            if (isLive) {
                // v1.0.31：45 秒无首帧（黑屏、无报错那类）直接换同名地址/
                // 报超时——Exo 的硬解/软解回退在 DefaultRenderersFactory
                // 内部自动做，不用播放页重建引擎。
                if (!tryNextLiveSameName()) playerError = "直播连接超时（45 秒无画面）${liveFailSuffix()}"
            } else if (vodShouldFallbackToExo(
                    isLive,
                    useExoEngine,
                    SharedEngineHolder.isExoFallback(playTarget.url, isLive),
                    engineMode = engineMode,
                )) {
                // v1.0.31：点播系统内核 45 秒无首帧（黑屏、无报错那类，
                // onError 抓不到）→ 切 Exo 重播同一地址，只一次；
                // v1.0.71 ⑧：只有自动档才进这个分支——系统档 45 秒无首帧
                // 直接走下面的 attemptSwitch（换线路/换源，内核不变）。
                // playerEpoch++ 重建引擎并让本看门狗重新计时。
                // v1.0.48 修 1b：先 invalidate 再记兜底（同 onError 两
                // 分支——sameMedia 复用后，光靠 useExo 翻转不再建新引擎）。
                SharedEngineHolder.invalidate(engineKey)
                SharedEngineHolder.noteExoFallback(playTarget.url, isLive)
                playerEpoch++
            } else {
                // v1.0.77：引擎有错误详情时缀上（系统/Exo 返回 null，原因不变）。
                val engineDetail = try { engine.lastErrorDetail() } catch (_: Exception) { null }
                attemptSwitch(engineTimeoutReason("连接超时（45 秒无画面）", engineDetail), cause = SwitchCause.TIMEOUT)
            }
        }
    }
    // v1.0.27：播放期间持有 FLAG_KEEP_SCREEN_ON——之前播放页从不持有，
    // 屏幕按系统超时自己灭（用户 PJZ110 实测：点亮几秒后又黑）。暂停/
    // 报错时释放（让系统正常熄屏）；退出播放页时 DisposableEffect 兜底
    // 清掉。画中画模式下系统忽略该标志，无影响。
    LaunchedEffect(playing, playerError) {
        try {
            val w = activity?.window ?: return@LaunchedEffect
            if (playing && playerError == null) {
                w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        } catch (_: Exception) {
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            try { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } catch (_: Exception) {}
        }
    }
    // v1.0.43 P1-16：key 加 engine——换集/换源/切 Exo 兜底重建引擎后 effect
    // 重启，新引擎也按当前 speed 设速，不再丢回 1.0x（旧 key 只有 speed，
    // 引擎重建时 effect 不重启，新引擎 pendingSpeed 是初始 1.0f；顺带修
    // 了“speed 变化时调到已释放旧引擎”的隐患）。
    LaunchedEffect(speed, engine) { engine.setSpeed(if (isLive) 1.0f else speed) }
    // v1.0.6：引擎状态回调（播放/缓冲/失败/播完）已在 engineCallbacks 里接好，
    // 这里只剩进度轮询。v1.0.2：以前是无保护轮询，退出播放页时
    // DisposableEffect 先 release，轮询下一次访问已释放的播放器会抛
    // IllegalStateException，抛在 LaunchedEffect 里无人接住，直接闪退。
    // 修法：isActive 循环 + 接住 IllegalStateException 后退出。
    // 每 500ms 读一次进度
    LaunchedEffect(engine) {
        // v1.0.43 P2-17：网速采样的 UID 基线（与进度轮询同一节拍，第一拍
        // 只记基线、不显示）。
        // v1.0.47 P2-19：UID 兜底的时间一律用 uptimeMillis（单调时钟，
        // 不受系统时间跳变影响；PlaybackSpeedMeter 的采样时间同款改法）。
        var lastUidBytes = TrafficStats.getUidRxBytes(Process.myUid())
        var lastUidMs = SystemClock.uptimeMillis()
        var speedBaselineReady = false
        // v1.0.72 决定②：无进展看门狗的计时起点（单调钟 uptimeMillis，
        // 0 = 还没记过）——位置一动就重记为现在；用户暂停 / 切后台 /
        // 切换中 / 解析加载中 / 已播完时也不攒计时（见下面维护处）。
        // 只活在本 effect 里（引擎一换 effect 重启，起点重记）。
        var noProgressSinceMs = 0L
        // v1.0.47 P2-2：已挂接过的 TextureView——attachTextureView/
        // applyVideoTransform 只在 tryClaim 首次成功（拥有者刚换人）或
        // textureViewRef 变化时调，不要每拍调；认领失败时清掉，下次认领
        // 成功再挂接。
        var attachedTv: TextureView? = null
        while (isActive) {
            // v1.0.46：共享引擎心跳 + 无主认领——全屏退出释放拥有权后，
            // 内嵌靠这拍重新挂接（回调重绑 + TextureView 重接）；有主且
            // 不是自己时 tryClaim 返回 false，不抢全屏的 surface。
            // v1.0.47 P2-2：先 isOwner 再 heartbeat——非拥有者不写心跳，
            // 心跳语义是“拥有者活着的证据”，交接过渡窗口内两个 PlayerScreen
            // 共存时内嵌的轮询不能帮全屏续心跳。
            if (SharedEngineHolder.isOwner(engine, engineCallbacks)) {
                SharedEngineHolder.heartbeat(engine)
            }
            val claimed = SharedEngineHolder.tryClaim(engine, engineCallbacks)
            val pollTv = textureViewRef.value
            if (claimed && pollTv != null && attachedTv !== pollTv) {
                engine.attachTextureView(pollTv)
                applyVideoTransform(pollTv)
                attachedTv = pollTv
            } else if (!claimed) {
                attachedTv = null
            }
            // v1.0.117：共享引擎还没 load 本影片本集时，位置/时长是
            // 上一部的——不写进本页进度条，也不写交接快照。已 load
            // 同身份（同集换线/交接复用）才采用引擎实时位置。
            val engineLoadedAsCurrent =
                SharedEngineHolder.wasLoadedAs(engine, archiveVideoId, curEp)
            try {
                if (engineLoadedAsCurrent) {
                    pos = engine.position()
                    dur = engine.duration()
                }
            } catch (_: IllegalStateException) {
                break
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                break
            }
            // v1.0.118：旧断点延迟核对——未核验的旧记录起播时没用，
            // 真实时长出来后核对：时长+标题相符才 seek 到旧断点并
            // 标已核验；对不上判定旧版串位污染，清掉续播位置。
            // 用户已经拖过/播过一段（pos 较大）就不抢位置。
            if (engineLoadedAsCurrent && !isLive && dur > 0L) {
                val attemptKey = "$archiveVideoId#$curEp"
                if (legacyResumeAttemptedFor != attemptKey) {
                    legacyResumeAttemptedFor = attemptKey
                    val hist = Repo.history[archiveVideoId]
                    if (hist != null && !hist.identityVerified && hist.posMs > 0L &&
                        hist.ep == curEp
                    ) {
                        val seekMs = legacyResumeSeekMs(
                            hist.posMs, hist.durMs, hist.ep, curEp,
                            playSettingsRemember, dur,
                            hist.title.isEmpty() ||
                                MacCms.normalizeTitle(hist.title) ==
                                MacCms.normalizeTitle(video.title),
                        )
                        if (seekMs > 0L && pos < seekMs - 2_000L && pos < 30_000L) {
                            seeking = true
                            try { engine.seekTo(seekMs) } catch (_: Exception) {}
                            saveHistoryIfValid(seekMs, dur, curEp, engine, archiveVideoId)
                        } else if (seekMs <= 0L) {
                            try { Repo.invalidateHistoryResume(archiveVideoId, dur) } catch (_: Exception) {}
                        }
                    }
                }
            }
            // v1.0.106：时长异常识别直播流（假时长几秒跑完）。
            if (!detectedLive && LiveStreamDetect.durationLooksLive(
                    pos, dur, try { engine.isPlaying() } catch (_: Exception) { false },
                )
            ) detectedLive = true
            // v1.0.47 P1-2/P1-3：每拍对一次 playing（只纠图标，不走
            // onPlayingChanged 回调体——不要误触卡顿门重置/预加载；只在
            // 是拥有者时写，非拥有者不抢写）。playing 是 mutableStateOf，
            // 不同才赋值，避免无谓重组。
            if (SharedEngineHolder.isOwner(engine, engineCallbacks)) {
                val livePlaying = try { engine.isPlaying() } catch (_: Exception) { null }
                if (livePlaying != null && livePlaying != playing) playing = livePlaying
            }
            // v1.0.45：内嵌交接快照——每拍把当前位置写进 InlineHandover
            //（普通 volatile 字段，不触发重组）；详情页换线路/点全屏时读它，
            // 从当前位置继续播。只记点播，直播没有时间轴。
            // v1.0.46：全屏里也写——返回时详情页按它恢复内嵌起播位置
            //（复用失败时的回退值；复用成功时位置以引擎实时位置为准）。
            // v1052 part1 P1-01：快照只在位置/时长至少一个非 0 时写——新引擎
            // 首拍 pos=0/dur=0（还没起播），写进去会把同集换源/重试的旧进
            // 度清零（load effect 读快照当起播位置）；真正从头播时 dur>0
            // 已出，写 0 是对的。
            if (engineLoadedAsCurrent && !isLive && !detectedLive && (pos > 0L || dur > 0L)) {
                InlineHandover.note(archiveVideoId, curEp, pos, dur)
            }
            // v1.0.43 P2-17：网速采样并进本轮询——加载中才采样，加载结束清掉。
            // v1.0.47 P2-19：UID 兜底只在计速器长期无采样时用（meterBps==0，
            // 即 3 秒保留期内一个采样都没有），且基线打在加载开始的第一拍、
            // 窗口收紧到本次加载过程（加载结束即清基线，下次加载重打）。
            if (loadingTextFor(playerError, switchNotice, buffering, firstFrameDone) != null) {
                val now = SystemClock.uptimeMillis()
                val curUidBytes = TrafficStats.getUidRxBytes(Process.myUid())
                if (!speedBaselineReady) {
                    lastUidBytes = curUidBytes
                    lastUidMs = now
                    speedBaselineReady = true
                } else {
                    val meterBps = PlaybackSpeedMeter.bytesPerSecond()
                    val bps = if (meterBps > 0) meterBps
                    else PlaybackSpeedMeter.uidBytesPerSecond(lastUidBytes, lastUidMs, curUidBytes, now)
                    lastUidBytes = curUidBytes
                    lastUidMs = now
                    speedText = PlaybackSpeedMeter.formatSpeed(bps)
                }
            } else if (speedText.isNotEmpty()) {
                speedText = ""
                speedBaselineReady = false
            }
            // v1.0.17 A：500ms 轮询里先记“位置前进”——向前走了且增量
            // < 3000ms（正常播放的步进，seek 跳变不算）就更新 lastAdvanceAt，
            // 并把 buffering、playerError、switchNotice 全部清掉：位置在走
            // 就不是卡，哪怕 onBuffering 标志还卡在 true。lastPos 任何变化
            // 都更新（往后 seek 也要跟上，否则前进检测会被旧的高位卡住）。
            // v1.0.72 决定②：本拍位置变没变先记下来（下面无进展看门狗的
            // 计时起点用；seek 跳变也算前进——位置变了就不是僵住）。
            val advancedThisTick = pos != lastPos
            if (pos != lastPos) {
                // v1.0.48 修 5：位置前进加 pos > 0L 守卫——新屏 lastPos 初值
                // -1L，第一拍 pos=0 也算“位置前进”，误清 buffering、误置
                // firstFrameDone，spinner 时有时无（真因 5）；lastPos 初值
                // 与清零语义不动（StallDetector/直播断流判定仍读它）。
                if (pos > 0L && pos > lastPos && pos - lastPos < 3000L) {
                    lastAdvanceAt = SystemClock.uptimeMillis()
                    buffering = false
                    playerError = null
                    switchNotice = null
                    // v1.0.27：位置在走 = 画面在渲染，首帧已出（防个别
                    // 引擎没报 RENDERING_START 时首帧看门狗误触发）。
                    markFirstFrame()
                    // v1.0.101 P2：直播退避清零需连续前进满 3 秒
                    // ——单拍前进（抖一下）不清零，否则死流偶尔动
                    // 一拍就把重试梯子重置、永远到不了换同名地址。
                    if (isLive) {
                        val nowTick = SystemClock.uptimeMillis()
                        if (liveAdvanceSinceMs == 0L ||
                            nowTick - liveLastAdvanceTickMs > 1_500L
                        ) {
                            liveAdvanceSinceMs = nowTick
                        }
                        liveLastAdvanceTickMs = nowTick
                        if (liveAdvanceClearsRetries(nowTick - liveAdvanceSinceMs)) {
                            liveStallState.reset()
                        }
                    }
                    // v1.0.43 P1-26：位置在小步前进 = 上次 seek 已落地，
                }
                // v1.0.21 A：位置动了 = seek 已生效（或正在正常播放），
                // seeking 标志清掉；否则标志一直挂着，每次冻住都会重新
                // 拿 45 秒暂停，真正卡死也要 53 秒才报。
                seeking = false
                lastPos = pos
            }
            // v1.0.72 决定②：无进展看门狗的计时起点维护（点播才记，直播
            // 走自己的重试梯子）——位置一动就重记为现在；用户暂停 / 切后
            // 台 / 切换中 / 解析加载中 / 已播完时也重记（这些态下的不动
            // 不是卡死，不许攒计时；回前台后重新攒满 45 秒才开火）。
            // 首拍（起点为 0）记为现在——引擎已建但位置一次没动过时，
            // 45 秒预算从这一拍起算。playing/buffering 标志不参与：
            // 僵住的引擎可能既不播也不缓冲，位置才是唯一证据。
            // 注意：seek 中不重记——一次 seek 45 秒不落地本身就是僵住，
            // 该开火（StallDetector 的 seek 暂停也有 45 秒上限，同 horizon）。
            if (!isLive && !detectedLive) {
                val nowUp = SystemClock.uptimeMillis()
                if (advancedThisTick || userPaused || backgroundPaused || switching || epLoading || endedNotice) {
                    noProgressSinceMs = nowUp
                } else if (noProgressSinceMs == 0L) {
                    noProgressSinceMs = nowUp
                }
            }
            // v1.0.16 P0-1a：按位置判卡顿——位置一前进就清零，只有真正
            // 卡住不动才触发换线（StallDetector.onTick 的规则）；启动前
            // （位置一次都没前进过）不启用，只靠上面的 45 秒看门狗。
            // v1.0.17 A：两处卡顿原因（“60 秒内卡顿 N 次”“播放位置 8 秒
            // 没有前进”）都走这里，统一传 fromStall = true。
            // v1.0.21 A：seek/缓冲期间暂停看门狗（传 buffering 与 seeking）——
            // 拖动进度后位置暂时不动 + 正在加载是正常的，画面只显示加载转圈，
            // 不许弹“无法播放”；只有真的 onError，或位置长时间不动且不在
            // 缓冲时，才走 attemptSwitch 弹失败页。
            // v1.0.46：看门狗只许拥有者动手——内嵌在全屏底下还活着时
            // （直播 tab 常驻），它的 StallDetector 不能跟全屏抢着
            // attemptSwitch，否则会把全屏正在播的引擎偷换掉。只读的
            // 位置/网速采样上面不设门，两个 composable 同时读没问题。
            // v1.0.101 P1-6：换集解析期/后台/用户暂停不跑卡顿检测。
            if (!isLive && !detectedLive && playerError == null && !switching && !epLoading &&
                !backgroundPaused && !userPaused &&
                SharedEngineHolder.isOwner(engine, engineCallbacks)
            ) {
                // v1052 part1 P2-06：传单调时钟（SystemClock.uptimeMillis）——
                // 壁钟会被用户改时间/NTP 跳变撑爆或清零冻结计时。
                stallDetector.onTick(
                    pos, SystemClock.uptimeMillis(), paused = !playing, isLive = false,
                    buffering = buffering, seeking = seeking,
                )?.let { reason -> attemptSwitch(reason, fromStall = true, cause = SwitchCause.STALLED) }
                // v1.0.99：反复缓冲不再自动换线（超时判断向 QiyingBox
                // 极简壳校准：它没有卡顿/缓冲换线，只有硬错误才兜底，
                // 慢但在播永不切走，与用户规则一致）。60 秒内 3 次进
                // 缓冲但位置在前进之间是慢但能播，换线只会打断观看；
                // 真卡死由 StallDetector 位置冻结 8 秒与 45 秒无进展
                // 看门狗覆盖。计数保留作诊断，攒够只消费清零、不换线。
                rebufferTracker.consumeSwitchRequest()
                // v1.0.72 决定②：无进展看门狗——位置连续 45 秒不动就切，
                // 不看 playing/buffering 标志：系统内核僵住时两标志可能
                // 都是假（不播也不缓冲、无报错），首帧看门狗（要求
                // isPlaying）与缓冲看门狗（要求 buffering）都够不着它；
                // StallDetector 在 !playing 时也直接返回 null（paused
                // 分支）。只看位置前进记录（noProgressSinceMs）。cause
                // 按真实原因写 TIMEOUT（45 秒无进展 = 连接超时）。
                if (shouldFireNoProgressWatchdog(
                        noProgressSinceMs, SystemClock.uptimeMillis(),
                        userPaused, backgroundPaused, switching, epLoading,
                        playerError, endedNotice, isLive,
                    )) {
                    attemptSwitch("播放位置 45 秒没有前进（无响应）", fromStall = true, cause = SwitchCause.TIMEOUT)
                }
            }
            // v1.0.29 P1：直播断流重连——StallDetector 对直播不计数（isLive
            // 直接返回 null），以前直播播着播着卡住就永远定住：45 秒缓冲看
            // 门狗要求 !playing（饿死时 playing 仍是 true），首帧看门狗只管
            // 首帧前。位置冻住 ≥8 秒就走重试梯子（同地址退避 3 次 → 同名地址）。
            // v1.0.46：同上，只许拥有者走重试梯子。
            if ((isLive || detectedLive) && playerError == null && !switching && firstFrameDone &&
                SharedEngineHolder.isOwner(engine, engineCallbacks)
            ) {
                val nowUp = SystemClock.uptimeMillis()
                // v1052 part1 P1-02：用户手动暂停时冻住断流计时——暂停 8 秒
                // 后 lastAdvanceAt 自然过期，以前会走 liveStallRetry 重建
                // 引擎自动续播；冻住办法是把计时起点推到现在（不改 lastPos，
                // 恢复播放后位置前进仍会清零）。真正的 Exo 直播卡顿（缓冲时
                // playing 为假）不受影响——那时 userPaused 为假。
                if (userPaused) {
                    lastAdvanceAt = nowUp
                } else if (lastAdvanceAt != 0L && nowUp - lastAdvanceAt >= 8_000L &&
                    SystemClock.elapsedRealtime() >= liveStallState.notBeforeMs
                ) {
                    liveStallRetry("直播位置 8 秒没有前进")
                }
            }
            delay(500)
        }
    }
    // v1.0.15 阶段 3：4 秒无操作自动隐藏控制层（面板打开时不隐藏）。
    // v1.0.45：内嵌时按预览规格 3 秒自动隐藏（INLINE_CONTROLS_AUTO_HIDE_MS），
    // 整页仍是 4 秒。
    // v1052 part1 P2-04 / D-1：隐藏判定接回 EmbeddedPlayer
    // .shouldAutoHideInlineControls——暂停时不自动隐藏（以前只看 panel，
    // 暂停 4 秒后控制层照样收走，与判定本身矛盾）；playing/locked 进 key，
    // 暂停/锁屏翻转即重计，delay 后再判一次才隐藏。
    // v1.0.72：隐藏判定改走 decideLiveControlsAutoHide——频道列表/信息卡
    // 打开时也一直显示（以前只看 panel，列表打开 4 秒后控制层照样收走，
    // 与判定本身矛盾）；直播全屏按预览规格 3 秒自动隐藏（内嵌仍是
    // INLINE_CONTROLS_AUTO_HIDE_MS 的 3 秒，点播整页仍是 4 秒）。
    LaunchedEffect(controlsVisible, panel, controlsTick, playing, locked, channelListOpen, infoCardOpen) {
        if (controlsVisible && decideLiveControlsAutoHide(playing, panel.isNotEmpty(), channelListOpen, infoCardOpen, locked)) {
            delay(if (embedded) INLINE_CONTROLS_AUTO_HIDE_MS else if (isLive) LIVE_CONTROLS_AUTO_HIDE_MS else 4000)
            if (decideLiveControlsAutoHide(playing, panel.isNotEmpty(), channelListOpen, infoCardOpen, locked)) {
                controlsVisible = false
            }
        }
    }
    // v1.0.74 (1)：拉手跟控制栏走同一套 3 秒自动隐藏——旧条件
    // `!controlsVisible` 让拉手恰好在控制栏隐藏时出现，整个全屏
    // 播放期间一直贴在画面上（用户 2026-12-10 20:06 真机报“别的
    // 图标都可以自动隐藏”）。控制栏由显示变隐藏且列表未开、未锁定
    // 时置提示态真，3 秒（LIVE_CONTROLS_AUTO_HIDE_MS）后置假；
    // 控制栏再显示/开列表/锁定即置假（key 变了 effect 重启，
    // 条件不满足走 else 分支立即置假）。点屏幕呼出控制栏、左缘
    // 右滑开列表仍是隐藏后的开列表入口，不受影响。
    LaunchedEffect(controlsVisible, channelListOpen, locked) {
        if (channelListHandleHintShouldShow(controlsVisible, channelListOpen, locked)) {
            channelListHint = true
            delay(LIVE_CONTROLS_AUTO_HIDE_MS)
            channelListHint = false
        } else {
            channelListHint = false
        }
    }
    // v1.0.72：直播 EPG（频道列表/底部节目行/信息卡共用）——与 Screens.kt
    // LiveScreen 同款口径：地址只从配置里来（Repo.liveEpgUrls），EpgCache
    // 1 小时缓存，拉不到只显示无节目单、不报错；60 秒 ticker 只重算
    // 当前/下个节目，不重拉；只在直播时跑。
    LaunchedEffect(isLive) {
        if (!isLive) return@LaunchedEffect
        val urls = Repo.liveEpgUrls()
        if (urls.isEmpty()) return@LaunchedEffect
        val fetched = coroutineScope {
            val sem = kotlinx.coroutines.sync.Semaphore(8)
            urls.map { url ->
                async { sem.withPermit { EpgCache.get(url) } }
            }.awaitAll().filterNotNull()
        }
        epgFetchedParts = fetched.map { (channels, programmes) -> Epg.indexEpgPart(channels, programmes) }
    }
    LaunchedEffect(isLive) {
        if (!isLive) return@LaunchedEffect
        while (true) {
            delay(60_000)
            epgTick++
        }
    }
    LaunchedEffect(epgFetchedParts, epgTick, curLiveChannel) {
        if (!isLive || epgFetchedParts.isEmpty()) {
            epgByChannel = emptyMap()
            return@LaunchedEffect
        }
        val now = System.currentTimeMillis()
        epgNowMs = now
        val map = mutableMapOf<String, Pair<EpgProgramme?, EpgProgramme?>>()
        Repo.liveChannels.forEach { ch ->
            for (part in epgFetchedParts) {
                val id = part.channels.idFor(ch.name, ch.tvgId) ?: continue
                map[epgChannelKey(ch)] = Epg.nowAndNext(part.programmesByChannel, id, now)
                break
            }
        }
        epgByChannel = map
    }
    // v1.0.72：频道列表 5 秒无操作自动收起——打开时即开始计时（没有
    // “首次交互后才计时”的门控）；面板内的点按/滚动/搜索/换组调
    // pokeChannelList() 重置（channelListTick 一变就重计）。
    // v1.0.72 审查 LCL-2：搜索框聚焦时不计时——只顾打字不点按也会调
    // onValueChange 重置，但聚焦后停住想事/读结果时 5 秒一到面板会
    // 中途收起、焦点也被抢走；失焦后 effect 重跑、重新计 5 秒。
    LaunchedEffect(channelListOpen, channelListTick, liveSearchFocused) {
        if (channelListOpen && !liveSearchFocused) {
            delay(LIVE_CHANNEL_LIST_AUTO_HIDE_MS)
            channelListOpen = false
        }
    }
    // v1.0.72：频道列表关掉后把键盘焦点要回根 Box——进全屏直播时焦点
    // 本来就在根 Box（首次组合即 channelListOpen=false，effect 跑一遍
    // 就要到焦点）；搜索框聚焦时焦点在输入框里，列表一关输入框就没了，
    // 焦点不回来键盘 ↑↓/← 就收不到。
    LaunchedEffect(channelListOpen) {
        if (!channelListOpen && isLive && !embedded) {
            try {
                liveKeyFocus.requestFocus()
            } catch (_: Exception) {
            }
        }
    }
    // v1.0.72：切台 OSD 约 2.3 秒后消失。
    LaunchedEffect(channelOsdTick) {
        if (channelOsd != null) {
            delay(LIVE_CHANNEL_OSD_MS)
            channelOsd = null
        }
    }
    // v1.0.70 (4)：总时长读出后回传给调用方（详情页播放中的片名信息行
    // “年份 · 类型 · 片长”里的片长；每集只报一次，dur 回 0 时复位、
    // 下一集读出再报）。
    var durationReported by remember { mutableStateOf(false) }
    LaunchedEffect(dur) {
        if (dur > 0L) {
            if (!durationReported) {
                durationReported = true
                onDurationKnown?.invoke(dur)
            }
        } else {
            durationReported = false
        }
    }
    // v1.0.12：锁图标短暂显示（2.5 秒）后自动隐藏——点锁确认/点屏幕
    // 解锁提示都走这里。锁定时控制层本来就藏着。
    LaunchedEffect(lockFlashTick) {
        if (locked) {
            lockVisible = true
            delay(2500)
            lockVisible = false
        }
    }
    // v1.0.10：弹幕按钮已删，提示 effect 一并删除。
    // 音量/亮度提示 1.5 秒后自动消失
    LaunchedEffect(overlayTick) {
        if (overlay != null) {
            delay(1500)
            overlay = null
        }
    }
    // v1.0.15 阶段 3：中央闪示 1 秒后自动消失（拖动 seek 时每动一下就
    // 续 1 秒，松手后才消失）。
    // v1.0.44 竖屏进页：点播放进播放页不再强制横屏（v1.0.9 的进场锁横屏 +
    // 隐藏系统栏已删，用户明确要竖屏播；MainActivity 也没在 Manifest 里锁
    // 方向，进场按当前方向播）；横屏只走全屏按钮。enterFullscreen /
    // exitFullscreen 是进/退横屏的唯一两处（全屏按钮与返回键共用；退出
    // 播放页的 onDispose 兜底只调 exitFullscreen，见下）。
    fun enterFullscreen() {
        // v1.0.47 R7：只设 requestedOrientation——设方向与藏系统栏是两次
        // 异步窗口变化，连着调等于排两次 relayout；hide(systemBars()) 移到
        // 下面 LaunchedEffect(isLandscape) 里、待 isLandscape 变 true 后再
        // 执行。需真机验证是否减少一次 relayout，不要当成已证实的优化写。
        try {
            activity?.let {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
        } catch (_: Exception) {
        }
    }
    fun exitFullscreen() {
        // v1.0.114：退横屏立即恢复系统栏并复位 behavior——旧写法只设
        // 方向、等 LaunchedEffect(isLandscape) 回竖屏再 show；直接退出
        // 播放页时 effect 已取消，沉浸状态漏到首页（状态栏被挡、滑
        // 两次才退出）。MainActivity 非播放页竖屏还有一层兜底恢复。
        try {
            activity?.let {
                it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                val controller = WindowInsetsControllerCompat(it.window, it.window.decorView)
                controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        } catch (_: Exception) {
        }
    }
    // v1.0.78 C 组：FongMi 右侧控制条的旋转钮（view_control_right.xml
    // rotate）——内嵌时走全屏交接（与内嵌全屏钮同一回调）；整页横屏时退回
    // 竖屏（只转方向，不退页，FongMi onRotate 同款）；整页竖屏时进横屏。
    // 顶栏“全屏/退出全屏”pill 已随 FongMi 控制层去掉，旋转是唯一的方向入口。
    fun toggleRotate() {
        if (embedded) {
            onRequestFullscreen?.invoke(playTarget, pos, dur)
        } else if (isLandscape) {
            exitFullscreen()
        } else {
            enterFullscreen()
        }
    }
    // v1.0.121：退全屏回竖屏内嵌的统一出口（系统返回/顶栏返回/错误页
    // 返回共用）——绝不 pause、绝不清恢复快照、绝不进画中画，与后台
    // 播放档位无关。退之前先按当前目标刷新恢复快照：快照平时在进全屏/
    // load/换源时写，但自动换源等路径若漏更新，旧快照地址与引擎对不上
    // 会让退出处置看不到 restorePending 而 RELEASE 引擎、内嵌真重载；
    // 这里以当前 playTarget 为准重写，处置必 RETAIN、详情/直播页内嵌
    // 按快照认领同一引擎同位置续播。地址还没解析出来（空）时不覆盖
    // 进全屏时写下的好快照。
    fun exitFullscreenToInline() {
        if (playTarget.url.isNotBlank()) {
            if (isLive) {
                SharedEngineHolder.noteLiveRestore(playTarget.url)
            } else {
                val restoreStartMs = computeInlineRestoreStartMs(
                    InlineHandover.positionFor(archiveVideoId, curEp),
                    InlineHandover.durationFor(archiveVideoId, curEp),
                    try { currentEngine.position() } catch (_: Exception) { null },
                    try { currentEngine.duration() } catch (_: Exception) { null },
                )
                SharedEngineHolder.noteInlineRestore(
                    InlineRestore(archiveVideoId, curEp, playTarget.url, curLineIdx, playTarget.referer, playTarget.headers, restoreStartMs),
                )
            }
        }
        exitFullscreen()
        onBack()
    }
    // v1.0.47 R7：系统栏显隐待方向翻转后再执行——enterFullscreen 只设方向，
    // 这里 isLandscape 变 true 后再 hide；exitFullscreen 只设方向，这里
    // 回竖屏后再 show。首帧进页（竖屏）时跑一次 show，是无操作。
    // 需真机验证是否减少一次 relayout，不要当成已证实的优化写。
    LaunchedEffect(isLandscape) {
        try {
            activity?.let {
                val controller = WindowInsetsControllerCompat(it.window, it.window.decorView)
                // v1.0.116：内嵌不藏系统栏（详情/直播页横屏时系统栏
                // 归页面管，内嵌小窗藏栏会把整页状态栏吞掉）。
                if (isLandscape && !embedded) {
                    controller.systemBarsBehavior =
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                    controller.hide(WindowInsetsCompat.Type.systemBars())
                } else {
                    controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
            }
        } catch (_: Exception) {
        }
        // v1.0.109 横屏返回竖屏黑屏根因：同 view 同纹理 attach 被
        // no-op，surface 不重设。回竖屏内嵌后强制重挂 surface +
        // 重设 transform，再续播；两次间隔覆盖旋转动画未完的窗口。
        delay(350)
        textureViewRef.value?.let { tv ->
            if (!isLandscape && embedded) {
                try { currentEngine.forceReattachSurface(tv) } catch (_: Exception) {}
            }
            applyVideoTransform(tv)
        }
        delay(400)
        textureViewRef.value?.let { applyVideoTransform(it) }
        // v1.0.116：横竖切换不无条件 play——用户暂停/后台/已播完/
        // 报错/解析切换中都不覆盖暂停态续播。
        if (shouldResumeAfterOrientation(
                userPaused, backgroundPaused, endedNotice,
                playerError, epLoading, switching,
            )
        ) {
            try { if (!currentEngine.isPlaying()) currentEngine.play() } catch (_: Exception) {}
        }
    }
    // v1.0.45：从内嵌点全屏进来（initialFullscreen）时进页即转横屏——
    // 竖屏点播放进页仍是竖屏（v1.0.44 的进场不锁方向），本 effect 只在
    // 内嵌全屏交接时跑一次。放 enterFullscreen 定义之后（本地函数不能先用后定义）。
    // v1.0.46：一键直达横屏——LaunchedEffect 是异步的，第一帧竖屏已经
    // 画出来了才转横屏（用户看到的就是“先竖屏播放页、再点一次全屏”）；
    // 改成 SideEffect 在首次组合提交后、绘制前同步转横屏，首帧就是横屏。
    // applied 旗只拦重复进（退出全屏/返回时不再重复进）。
    var initialFullscreenApplied by remember { mutableStateOf(false) }
    SideEffect {
        if (initialFullscreen && !initialFullscreenApplied) {
            initialFullscreenApplied = true
            enterFullscreen()
        }
    }
    // v1.0.15 阶段 3：切后台暂停（Lifecycle ON_PAUSE）。回来后不自动续播，
    // 用户点播放继续；切后台时顺便存一次断点（进程被杀也不丢进度）。
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        // v1.0.47 P2-5：划掉画中画的识别——isInPip 从 true 变 false 后、
        // activity 又正在结束（isFinishing），才是“划掉小窗”；普通切后台
        // isFinishing 为 false。lastInPip/pipExited 只活在这个 observer 里，
        // 每个生命周期事件都跟一次 isInPip 的跳变；回到前台（ON_RESUME）
        // 即清掉——从小窗回来继续播的那次退出不是划掉。
        var lastInPip = false
        var pipExited = false
        val obs = LifecycleEventObserver { _, event ->
            val inPipNow = isInPip
            if (lastInPip && !inPipNow) pipExited = true
            lastInPip = inPipNow
            if (event == Lifecycle.Event.ON_RESUME) {
                pipExited = false
                // v1.0.72 决定②：回前台了，后台暂停解除（无进展看门狗
                // 从回前台起重新攒 45 秒）。
                backgroundPaused = false
            }
            if (event == Lifecycle.Event.ON_PAUSE) {
                // v1.0.107：横竖切换不暂停——配置变化引起的 pause 不是切后台。
                if (activity?.isChangingConfigurations == true) return@LifecycleEventObserver
                // v1.0.29 P0-7：进画中画也会走 ON_PAUSE，小窗里不能停；
                // 进小窗时框架先回调画中画状态变更再 onPause，activity 的
                // 画中画标志此时已是 true。isInPip 是同一状态的 Compose 侧镜像。
                if (isInPip || activity?.isInPictureInPictureMode == true) return@LifecycleEventObserver
                // v1.0.81：后台音频档不自动停（只留声音）——与画中画守卫
                // 同款；引擎继续播，backgroundPaused 不置真（位置还在走，
                // 无进展看门狗正常算）；断点照常存（进程被杀也不丢进度）。
                val keepAudio = AppSettings.backgroundMode.value == BackgroundMode.AUDIO
                if (!keepAudio) {
                    try {
                        // v1.0.29 P0-7：用 currentEngine——本监听只在 lifecycleOwner
                        // 变时重建，换内核后旧的 engine 已释放，调它等于没调，
                        // 新引擎切后台还在出声。
                        currentEngine.pause()
                    } catch (_: Exception) {
                    }
                    // v1.0.72 决定②：真切后台了（非画中画），引擎已停——
                    // 后台 45 秒位置不动是系统停住的，不是卡死，无进展看门狗
                    // 不开火、也不攒计时（见 500ms 轮询里的起点维护）。
                    backgroundPaused = true
                }
                if (!isLive && playSettingsRemember) {
                    // v1.0.43 P0-9：用当前引擎绑定的集号（engineEpRef）+ 当前
                    // 引擎的位置存档，ep 与 pos 同源；解析新集过程中切后台
                    // 也不存错集。P0-2：id 不一致时 saveHistoryIfValid 拒绝写入。
                    saveHistoryIfValid(currentEngine.position(), currentEngine.duration(), engineEpRef, currentEngine, engineVideoIdRef)
                }
            }
            if (event == Lifecycle.Event.ON_STOP) {
                // v1.0.108：横竖切换的 ON_STOP 不是切后台，不暂停（黑屏回归根因）
                if (activity?.isChangingConfigurations == true) return@LifecycleEventObserver
                // v1.0.29 P0-7：小窗关闭（或切后台到停止态）时停掉播放——
                // ON_PAUSE 里已跳过画中画，这里是小窗真正关闭的落点。
                // 画中画期间 activity 不走 ON_STOP，不会误停。
                // v1.0.47 P2-5：划掉画中画（isInPip 刚变 false 且 activity
                // 正在结束）按真正退出处置——清掉恢复快照（点播 InlineRestore/
                // 直播 LiveRestore，直播侧无专用 clear，用 takeLiveRestore
                // 消费丢弃），使重进时按正常路径起播，不停在暂停态；普通切
                // 后台（isFinishing 为 false）不动快照。
                if (pipExited && activity?.isFinishing == true) {
                    if (isLive) SharedEngineHolder.takeLiveRestore()
                    else SharedEngineHolder.clearInlineRestore(archiveVideoId)
                    pipExited = false
                }
                // v1.0.81：后台音频档不自动停（只留声音）——与 ON_PAUSE
                // 守卫同款；画中画期间 activity 不走 ON_STOP，本来就
                // 不会误停；关闭档在这里停是“离开就停”的兜底。
                if (AppSettings.backgroundMode.value != BackgroundMode.AUDIO) {
                    try {
                        currentEngine.pause()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    // v1.0.4 防闪退：释放跟当前 engine 走（换源重建 engine 时旧的立即释放，
    // 新的退出时才释放），不要在 DisposableEffect(Unit) 里访问可能已释放的旧 engine。
    // 方向重置单独放 DisposableEffect(Unit)：换源重建 engine 不应把全屏横屏打回竖屏。
    DisposableEffect(Unit) {
        onDispose {
            // v1.0.27：正常退出播放页，清掉崩溃现场标记（闪退时这行
            // 跑不到，标记留下来，下次打开就知道上次没正常退出）。
            CrashLog.markPlayCleanExit(ctx)
            // v1.0.47 P2-6/R6：M3u8Purify.stop() 不在这里调——内嵌 ⇄ 全屏
            // 交接时旧屏 dispose 也会跑到这里，加载中途交接会被它关掉正
            // 在用的净化服务；只在 DisposableEffect(engine) 的 RELEASE
            // 分支（引擎真释放）里调，RETAIN 交接路径不关服务。
            try {
                // v1.0.44 竖屏进页：退出兜底——方向与系统栏恢复走 exitFullscreen
                //（进场不再锁横屏后这里只是兜底，别删）；亮度恢复照旧。
                // v1.0.45：内嵌退出时不调 exitFullscreen——内嵌本来就是竖屏，
                // 点全屏交接时内嵌先销毁、整页后脚才进横屏，兜底的强制竖屏会
                // 把刚要进的横屏打回去（方向闪一下再转回来）。
                if (!embedded) {
                    // v1.0.116：退出恢复进场方向+系统栏，不强制竖屏。
                    activity?.let {
                        it.requestedOrientation = entryOrientation
                        val controller = WindowInsetsControllerCompat(it.window, it.window.decorView)
                        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
                        controller.show(WindowInsetsCompat.Type.systemBars())
                    }
                }
                activity?.let {
                    // v1.0.16 P0-2：退出播放器时恢复进场前的窗口亮度
                    // （-1 = 跟随系统）；旧代码只恢复方向和系统栏，窗口亮度
                    // 一直留在手势调到的值，直到进程死掉。
                    val w = it.window
                    val a = w.attributes
                    a.screenBrightness = entryBrightness
                    w.attributes = a
                }
            } catch (_: Exception) {
            }
        }
    }
    // v1.0.9：退出时把当前集数一起存进观看历史（断点续播：再进播同一集
    // 时从这个位置继续，不是每次都从 0 开始）。
    // v1.0.12：直播不存断点（没有总时长/集数概念），“继续观看”走
    // Repo.lastLiveChannel（进直播时就存）。
    // v1.0.43 P0-9：用引擎创建时绑定的集号 engineEp（不是 rememberUpdatedState
    // 的最新 curEp）——loadEpisode 先改 curEp、旧引擎后销毁，旧写法会把
    // 旧集进度存到新集号上。P0-2：id 不一致时拒绝写入。
    // v1.0.46：退出处置走共享持有者（decideEngineDisposal）——先存历史
    // 再处置，顺序不能反（保留的引擎还要接着播，释放的引擎 position()
    // 读出来是 0）。保留 = 只放拥有权（新屏 acquire/认领时重绑回调），
    // 解码器不停；释放 = 真释放 + 清 holder 引用 + 清恢复快照。
    // 注意 Compose 先组合新屏、后销毁旧屏：新屏 acquire 先跑，旧屏退出
    // 时引擎仍是 holder 的 active，武装/接管判定才有意义；换目标时旧
    // 引擎已被新引擎替换（isActive=false），直接释放。
    DisposableEffect(engine) {
        onDispose {
            if (!isLive && playSettingsRemember) {
                try {
                    saveHistoryIfValid(engine.position(), engine.duration(), engineEp, engine, engineVideoId)
                } catch (_: Exception) {
                    // 播放器已释放/未就绪时取进度会抛异常，忽略即可，不要因此闪退
                }
            }
            val armed = if (embedded) SharedEngineHolder.takeArmed(engineKey.url, engineKey.isLive) else false
            val restorePending = if (isLive) {
                SharedEngineHolder.hasPendingLiveRestore(engineKey.url)
            } else {
                SharedEngineHolder.hasPendingInlineRestore(archiveVideoId, engineKey.url)
            }
            // v1.0.47 P2-10：先记引擎是否仍是 holder 的 active（真正退出才
            // 是真）——下面的 clearActiveIf 会把它摘掉，之后再问恒为 false。
            val wasActiveEngine = SharedEngineHolder.isActive(engine)
            when (
                decideEngineDisposal(
                    wasActiveEngine,
                    armed,
                    // v1.0.47：isTakeover() 已删（粘性全局标志，bug 3 根因），
                    // 改调 hasOtherOwner(engine, cb)——只有当前拥有者存在且
                    // 不是本次处置方时才算“有别的 composable 在等这个引擎”。
                    SharedEngineHolder.hasOtherOwner(engine, engineCallbacks),
                    restorePending,
                )
            ) {
                EngineDisposal.RETAIN -> {
                    // v1.0.50：单 TextureView——交接时绝不能 detach：新旧屏共用
                    // 同一个 view，detach 会清掉引擎的 surface（v1.0.47 R12
                    // 的显式摘 surface 是 per-screen view 时代的逻辑，那时
                    // 新屏有自己的 view；现在 surface 必须留在共享 view 上，
                    // 新屏挂接是同一 view 的 no-op）。只放拥有权，surface
                    // 不动；纹理留在 SharedVideoSurface，listener 也不摘。
                    SharedEngineHolder.releaseOwnership(engine, engineCallbacks)
                }
                EngineDisposal.RELEASE -> {
                    try {
                        engine.release()
                    } catch (_: Exception) {
                    }
                    SharedEngineHolder.clearActiveIf(engine)
                    // v1.0.50：引擎已放，若已无存活引擎，放掉保留的纹理
                    //（见 SharedVideoSurface；有别的引擎还活着——如刚换核
                    // 重建——守卫会跳过，不误放）。
                    SharedVideoSurface.releaseKeptTextureIfNoLiveEngine()
                    // v1.0.47 P2-6/R6：引擎真释放时才停净化服务。
                    // v1.0.101 P1-13：只停自己的 token，不误杀
                    // 新屏已 serve 的新 slot。
                    lastPurifyToken?.let { M3u8Purify.stop(it) }
                    lastPurifyToken = null
                    // v1.0.47 P2-10：退出时清掉 InlineHandover 位置快照——
                    // 看完退出后快照再留着，下次进同一部同一集会读到旧位置。
                    // 只在引擎仍是 holder 的 active 时清（真正退出，见上面
                    // wasActiveEngine）：同集换源时旧引擎 dispose 也走 RELEASE
                    //（已被新引擎替换），此时快照还是当前集的有效位置——新 load
                    // effect 要用它算起播位置（P0-2），清了会丢进度，绝不能清。
                    if (wasActiveEngine) InlineHandover.clear()
                    if (!isLive) SharedEngineHolder.clearInlineRestore(archiveVideoId)
                }
            }
        }
    }

    val am = remember { ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    fun applyVolume(v: Float) {
        try {
            volume = v.coerceIn(0f, 1f)
            am.setStreamVolume(AudioManager.STREAM_MUSIC, (volume * maxVol).toInt(), 0)
        } catch (_: Exception) {
        }
    }
    // v1052 D-3：亮度写窗口的唯一入口——值由调用方经 BrightnessHelper
    // .applyDelta 算好（夹取口径只在 applyDelta 里，MIN/MAX 0.1f/1f），
    // 这里不再另写一份 coerceIn(0.1f, 1f)，防两处口径漂移；唯一调用方
    // 是下面的亮度手势（已改调 applyDelta）。
    fun applyBrightness(b: Float) {
        try {
            brightness = b
            activity?.window?.let { w ->
                val a = w.attributes
                a.screenBrightness = brightness
                w.attributes = a
            }
        } catch (_: Exception) {
        }
    }
    fun poke() {
        controlsVisible = true
        controlsTick++
    }
    // v1.0.72：频道列表 5 秒计时的重置入口（面板内点按/滚动/搜索/换组调它）。
    fun pokeChannelList() {
        channelListTick++
    }
    // v1.0.72：打开频道列表（5 种入口共用：底栏胶囊按钮、左侧拉手、
    // 左缘右滑、键盘 ←；打开时关掉通用面板与节目信息卡，不叠两层）。
    // v1.0.78 C 组：底栏胶囊按钮与“更多”菜单已随 FongMi 控制层去掉，
    // 入口剩左侧拉手、左缘右滑、键盘 ← 与直播操作行“首页”格。
    fun openChannelList() {
        // v1.0.116：内嵌不画频道列表面板，开了只会吞返回键。
        if (!isLive || embedded) return
        panel = ""
        infoCardOpen = false
        channelListOpen = true
        pokeChannelList()
        poke()
    }
    fun closeChannelList() {
        channelListOpen = false
        poke()
    }
    // v1.0.72：切台 OSD（台号 + 台名 + 当前节目），约 2.3 秒后自动消失。
    fun showLiveChannelOsd(ch: LivePlaylist.LiveChannel) {
        val idx = Repo.liveChannels.indexOfFirst { it.url == ch.url }
        val prog = epgByChannel[epgChannelKey(ch)]?.first
        channelOsd = liveChannelOsdFor(ch, idx.coerceAtLeast(0), prog)
        channelOsdTick++
        poke()
    }
    // v1.0.72：直播切台（面板点选 / 上一台 / 下一台 / 键盘 / 手势共用）。
    // 全屏（!embedded）原地换台：MainActivity 的 onPrev/onNextChannel 按
    // 进页的 Screen.Player id 算上下台，原地换台后它们仍指旧台，不能用；
    // 原地改 playTarget + curLiveChannel，收尾与 LaunchedEffect(directUrl)
    // 的换台分支同款（清 triedUrls/断流计数/暂停意图/兜底记录，记
    // LiveRestore + lastLiveChannel，直播页回 tab 时按 LiveRestore 同步）。
    // 内嵌（embedded）走回调步进：直播页的 inlineChannel 只有经
    // stepInlineChannel 才更新，原地换台会让小窗下方状态行停在旧台上；
    // 同一事件处理里连续调 onPrev/onNext 时，快照语义保证每次都读到
    // 更新后的 inlineChannel，取最短方向、最后一次重组才重挂播放器。
    // showOsd=false 时不弹 OSD（换线路用中央闪示报“线路 x/y”）。
    fun switchLiveChannel(ch: LivePlaylist.LiveChannel, showOsd: Boolean = true) {
        if (!isLive) return
        if (embedded) {
            val all = Repo.liveChannels.toList()
            val curIdx = all.indexOfFirst { it.url == (curLiveChannel?.url ?: playTarget.url) }
            val targetIdx = all.indexOfFirst { it.url == ch.url }
            if (curIdx < 0 || targetIdx < 0 || all.isEmpty()) return
            val steps = liveChannelStepsToTarget(curIdx, targetIdx, all.size)
            if (steps == 0) {
                if (showOsd) showLiveChannelOsd(ch)
                return
            }
            if (steps > 0) repeat(steps) { onNextChannel() } else repeat(-steps) { onPrevChannel() }
            if (showOsd) showLiveChannelOsd(ch)
            return
        }
        if (ch.url == playTarget.url) {
            if (showOsd) showLiveChannelOsd(ch)
            return
        }
        triedUrls.clear()
        SharedEngineHolder.clearExoFallback(curUrl, isLive)
        playerError = null
        buffering = false
        playing = false
        firstFrameDone = false
        detectedLive = false
        userPaused = false
        SharedEngineHolder.liveStallStateFor(ch.url).reset()
        stallDetector.reset()
        curUrl = ch.url
        curLiveChannel = ch
        playTarget = PlayTarget(ch.url, "", ch.headers)
        Repo.saveLastLiveChannel(ch)
        SharedEngineHolder.noteLiveRestore(ch.url)
        if (showOsd) showLiveChannelOsd(ch)
    }
    // v1.0.72：上下切台（底栏上一台/下一台、键盘 ↑↓、上/下滑手势共用）——
    // 在全部频道内循环切换，不限于当前分组（与 MainActivity/LiveScreen
    // 的旧口径一致）；底栏按钮不再直接调 onPrev/onNextChannel，全屏里
    // 它们按旧台算、原地换台后会跳错台。
    fun stepLiveChannel(delta: Int) {
        if (!isLive) return
        val all = Repo.liveChannels.toList()
        if (all.isEmpty()) return
        val curIdx = all.indexOfFirst { it.url == (curLiveChannel?.url ?: playTarget.url) }
            .takeIf { it >= 0 } ?: 0
        switchLiveChannel(all[stepLiveChannelIndex(curIdx, delta, all.size)])
        poke()
    }
    // v1.0.72：直播换线路（“更多”菜单）——同名地址轮换；内嵌时 onNextLine
    // 非空，走调用方那条（直播页的 inlineChannel 同步）；全屏时 onNextLine
    // 为空，走原地换台（同频道换地址，台名不变，不弹 OSD，中央闪示报
    // “线路 x/y”）。只有 1 条线路时只闪提示，不切。
    fun cycleLiveLine() {
        if (!isLive) return
        val cur = curLiveChannel ?: return
        val lines = sameNameLiveLines(Repo.liveChannels.toList(), cur.name)
        if (lines.size <= 1) {
            poke()
            return
        }
        val nextIdx = cycleLineIndex(liveLineIndexForUrl(lines, playTarget.url), lines.size)
        if (onNextLine != null) {
            onNextLine.invoke()
        } else {
            switchLiveChannel(lines[nextIdx], showOsd = false)
        }
        poke()
    }
    // v1.0.21 A：统一 seek 入口——先立 seeking 标志再调 engine.seekTo，
    // 位置跳变后 StallDetector 的位置变化分支把它清掉；seek 失败也照常
    // 立标志（位置不动 + 缓冲时看门狗仍暂停，上限 45 秒兜底）。
    fun doSeek(ms: Long) {
        seeking = true
        try {
            engine.seekTo(ms)
        } catch (_: Exception) {
        }
        poke()
    }
    // v1.0.27：投屏设备发现（SSDP，4 秒超时；失败不抛，面板里写清原因）。
    // 注意：必须放在 togglePanel 之前——Kotlin 本地函数不能先用后定义。
    fun startCastScan() {
        castJob?.cancel()
        castScanning = true
        castStatus = null
        castDevices = emptyList()
        castPendingDevice = null
        // v1.0.43 P2-20：代号 +1——只有最新一次扫描能写回；旧扫描回来时
        // 丢弃，连续点“重新搜索”不重叠写回。注意 discoverDlnaDevices 本身
        // 不响应取消（阻塞在 DatagramSocket.receive 上，DlnaCast.kt 不在
        // 本次三个文件内、改不了）：cancel 只能拦住写回，拦不住底层的
        // 扫描线程，彻底修需在 DlnaCast 侧加 ensureActive()/withTimeout。
        val gen = ++castScanGen
        castJob = scope.launch(Dispatchers.IO) {
            val devices = discoverDlnaDevices()
            withContext(Dispatchers.Main) {
                if (gen != castScanGen) return@withContext
                castScanning = false
                castDevices = devices
                if (devices.isEmpty()) {
                    castStatus = "同一局域网内没找到投屏设备（确认电视与手机在同一 WiFi，且电视已开启投屏/DLNA）"
                }
            }
        }
    }

    fun togglePanel(name: String) {
        panel = if (panel == name) "" else name
        // v1.0.27：打开投屏面板就开始搜设备（4 秒 SSDP），不要等用户再点一次。
        if (panel == "cast") startCastScan()
        poke()
    }

    // v1.0.37：播放器内换线路（静态稿底栏“线路”按钮开的面板）——换线后
    // 若当前集超出新线路集数，先夹到该线路最后一集再切；同集则强制重
    // 解析（force 才能绕过首集直链分支、走新线路取地址）。
    fun switchLine(idx: Int) {
        val lines = cachedDetail?.let { MacCms.lines(it) }.orEmpty()
        if (idx == curLineIdx || idx !in lines.indices) {
            panel = ""
            poke()
            return
        }
        val targetEp = manualLineTargetEp(curEp, lines[idx].eps.size)
        panel = ""
        // v1.0.84：手动换线先作废在途的自动梯子（同集换线走下面的
        // loadEpisode 也会作废一次，幂等；换集走 onEpChange →
        // LaunchedEffect(ep) → loadEpisode，中间只隔一帧，先在这里
        // 作废、不给梯子留写回的窗口）。
        cancelStaleAutoSwitch()
        val prevLineIdx = curLineIdx
        curLineIdx = idx
        // v1.0.97：同集手动换线只解析所选线，失败保留原线如实
        // 闪示（见 loadEpisode manualFromLineIdx），不静默播回旧线。
        if (targetEp != curEp) {
            // v1.0.101 P0-3：夹集手动标记暂存，LaunchedEffect(ep)
            // 消费——失败恢复原线路/原集，不丢手动标记。
            pendingManualFromLineIdx = prevLineIdx
            onEpChange(targetEp, idx)
        } else loadEpisode(curEp, force = true, manualFromLineIdx = prevLineIdx)
        poke()
    }

    // v1.0.27：投到指定设备——先按可行性分流（本机代理直接拒、需要
    // 请求头的先警告等用户点“仍要投”），再发 SOAP；失败写明原因，
    // 不静默失败。
    fun tryCastTo(device: DlnaDevice, force: Boolean = false) {
        val url = playTarget.url.trim()
        if (!force) {
            when (val e = castEligibility(url, playTarget.referer, playTarget.headers)) {
                is CastEligibility.LocalProxy -> {
                    castStatus = e.reason + "，投不了"
                    return
                }
                is CastEligibility.UnsupportedScheme -> {
                    castStatus = e.reason
                    return
                }
                is CastEligibility.NeedsHeaders -> {
                    castPendingDevice = device
                    castStatus = e.reason + "，还要投吗？"
                    return
                }
                CastEligibility.Castable -> {}
            }
        }
        castPendingDevice = null
        castStatus = "正在投到「${device.name}」…"
        scope.launch(Dispatchers.IO) {
            try {
                castToDevice(device, url)
                withContext(Dispatchers.Main) {
                    castTarget = device
                    // v1.0.47 P2-13：连接投屏同步写会话持有者，交接后新屏进场
                    // 回填，投屏面板里仍有“停止投屏”入口。
                    PlayerSessionState.castTarget = device
                    castStatus = "已投送到「${device.name}」（电视上播放中）"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    castStatus = "投屏失败：${e.message ?: e.javaClass.simpleName}"
                }
            }
        }
    }

    // v1.0.27：停掉设备上的投屏播放（发 Stop；电视没响应也不报错）。
    fun stopCastNow() {
        val target = castTarget ?: return
        scope.launch(Dispatchers.IO) {
            try { stopCast(target) } catch (_: Exception) {}
            withContext(Dispatchers.Main) {
                castTarget = null
                // v1.0.47 P2-13：断开投屏同步清会话持有者，否则回填会把
                // 已断开的投屏目标又带回来。
                PlayerSessionState.castTarget = null
                castStatus = "已停止投屏"
            }
        }
    }
    // v1.0.37：详情页投屏按钮点进来（initialPanel == "cast"）时，进页
    // 即开始搜设备——togglePanel 只在点按时搜，初始面板要另起一次。
    LaunchedEffect(initialPanel) {
        if (initialPanel == "cast") startCastScan()
    }
    // v1.0.46：选集面板打开时先定位到当前集所在分组（再远的集也不用手
    // 动翻组找；判定见 episodeGroupIndexFor，EmbeddedPlayer.kt）——只
    // 在面板打开那一刻算一次，面板内手动切组/倒序不受影响。
    LaunchedEffect(panel) {
        if (panel == "episodes") epGroup = episodeGroupIndexFor(curEp, video.episodes, epDesc)
    }
    // v1.0.15 阶段 3：双击切换时不呼出控制层（showControls=false），
    // 只闪一下“已暂停/继续播放”；中央按钮点按时控制层本来就显示着。
    fun togglePlay(showControls: Boolean = true) {
        try {
            // v1.0.101 P1-7：按播放意图判定——Exo 缓冲中
            // isPlaying=false，旧逻辑点暂停反而调 play()，缓冲中
            // 无法暂停。意图为播→暂停，意图为停→播放。
            val intent = try { currentEngine.playIntent() } catch (_: Exception) { playing }
            if (!toggleShouldPause(intent)) stallResetGate.onUserResume()
            userPaused = toggleShouldPause(intent)
            if (toggleShouldPause(intent)) currentEngine.pause() else currentEngine.play()
        } catch (_: Exception) {
        }
        if (showControls) poke()
    }

    // v1.0.9 播放器按参考图重做（横屏全屏，所有功能都在画面上浮层）；
    // v1.0.10 按用户逐条大清理：
    // 顶栏只留返回 + 标题 + 当前资源名，设置齿轮、右上全屏、时钟电量、
    // 顶栏锁全部拿掉；锁移到画面左侧中间常驻，不跟控制层一起隐藏；
    // 弹幕“弹”按钮整个删掉；“竖屏”按钮删掉，全屏切换顶替它放底部
    // 控制行最右边；倍速只调倍速，画面尺寸走单独的“画面”入口；
    // 底部右侧依次是选集、倍速、画面、全屏。
    // 没画的东西（汇报里写明原因）：投屏/小窗——没有 Cast SDK 与投屏
    // 接收端，画了就是死按钮；跑马灯——没有内容源。
    // v1.0.27：小窗里的播放/暂停按钮（RemoteAction，跟当前播放状态走）。
    // 注意：必须放在 enterPip 之前——Kotlin 本地函数不能先用后定义。
    fun pipActions(): List<RemoteAction> {
        val iconId = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val title = if (playing) "暂停" else "播放"
        val intent = PendingIntent.getBroadcast(
            ctx, 0, Intent(PIP_TOGGLE_ACTION),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return try {
            listOf(RemoteAction(Icon.createWithResource(ctx, iconId), title, title, intent))
        } catch (_: Exception) {
            emptyList()
        }
    }

    // v1.0.27：画中画——进小窗继续播（点播/直播都可）。返回 false 表示
    // 设备不支持/进小窗失败（调用方直接退出播放页，不要让返回键失灵）。
    fun enterPip(): Boolean {
        val act = activity ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (!act.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return try {
            val (num, den) = pipAspectRatio(videoSize.first, videoSize.second)
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(num, den))
                .setActions(pipActions())
                .build()
            act.enterPictureInPictureMode(params)
        } catch (_: Exception) {
            false
        }
    }

    // v1.0.27：画中画接线——小窗播放/暂停广播、进出小窗监听、按 Home
    // 进小窗（MainActivity.onUserLeaveHint 转调 PipController）。
    val pipReceiver = remember {
        object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == PIP_TOGGLE_ACTION) togglePlay(showControls = false)
            }
        }
    }
    DisposableEffect(Unit) {
        val filter = IntentFilter(PIP_TOGGLE_ACTION)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(pipReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                ctx.registerReceiver(pipReceiver, filter)
            }
        } catch (_: Exception) {
        }
        // v1.0.27 修：框架 Activity 没有 OnPictureInPictureModeChangedListener
        // 与 add/remove 方法（android.jar 里查无此符号）；androidx.activity
        // 1.13 的 ComponentActivity 走 androidx.core.app.PictureInPictureProvider，
        // 监听是 Consumer<PictureInPictureModeChangedInfo>（不是专用的
        // Listener 接口，那个接口不存在）。MainActivity 就是 ComponentActivity。
        // v1.0.46 统一操作模型：从全屏进画中画、点小窗回来时回到内嵌继续播
        // （不是竖屏播放页）——wasInPip 记上一次状态，只在 true→false 的
        // 跳变上触发；内嵌进的画中画本来就在内嵌页，不触发；Activity 正在
        // 结束（用户划掉小窗）时不触发，划掉就是停播、不回内嵌。
        var wasInPip = false
        val listener = Consumer<PictureInPictureModeChangedInfo> { info ->
            val inPip = info.isInPictureInPictureMode
            val was = wasInPip
            wasInPip = inPip
            isInPip = inPip
            // v1.0.48：同步共享状态（见 PipController）——MainActivity 的
            // showNav 与直播页靠它在 PiP 时只留视频。
            PipController.isInPip = inPip
            // v1.0.44 返回键不进画中画：退出小窗不再置 returnedFromPip（已删）。
            if (was && !inPip && !embedded && initialFullscreen && activity?.isFinishing != true) {
                exitFullscreen()
                onBack()
            }
        }
        val compActivity = ctx as? ComponentActivity
        try { compActivity?.addOnPictureInPictureModeChangedListener(listener) } catch (_: Exception) {}
        // v1.0.47 P1-9：登记带拥有者标记——存一份本 composable 登记的 lambda，
        // onDispose 里只当“当前登记的正是自己”才置 null（与 releaseOwnership
        // “只清自己的”同款规则）；否则 Compose 先组合新屏、后销毁旧屏时，
        // 旧屏的 dispose 会把新屏刚登记的 onLeaveHint 清掉，全屏下按 Home
        // 不进画中画。
        // v1.0.81：按 Home 离开按后台播放档位走（默认后台音频，不再默认
        // 画中画）——画中画进小窗（原行为）、后台音频什么都不做（ON_PAUSE/
        // ON_STOP 守卫放行，声音继续）、关闭立即停。
        val myLeaveHint: () -> Unit = {
            if (playing && playerError == null && !isInPip) {
                when (backgroundLeaveAction(AppSettings.backgroundMode.value)) {
                    BackgroundLeaveAction.ENTER_PIP -> enterPip()
                    BackgroundLeaveAction.KEEP_AUDIO -> Unit
                    BackgroundLeaveAction.STOP -> try { currentEngine.pause() } catch (_: Exception) {}
                }
            }
        }
        PipController.onLeaveHint = myLeaveHint
        onDispose {
            try { ctx.unregisterReceiver(pipReceiver) } catch (_: Exception) {}
            try { compActivity?.removeOnPictureInPictureModeChangedListener(listener) } catch (_: Exception) {}
            if (PipController.onLeaveHint === myLeaveHint) {
                PipController.onLeaveHint = null
                // v1.0.101 P2：dispose 复位共享 isInPip——只清自己
                // 登记的那份，不误清新屏的画中画状态。
                PipController.isInPip = false
                isInPip = false
            }
        }
    }
    // 小窗里播放/暂停状态变了，刷新小窗按钮（图标与文案跟着变）。
    LaunchedEffect(playing, isInPip, videoSize) {
        if (!isInPip) return@LaunchedEffect
        try {
            val (num, den) = pipAspectRatio(videoSize.first, videoSize.second)
            activity?.setPictureInPictureParams(
                PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(num, den))
                    .setActions(pipActions())
                    .build(),
            )
        } catch (_: Exception) {
        }
    }
    // v1.0.44 返回键不进画中画：返回统一入口——面板开着先关面板（P2-18
    // 保留）；其余一律退出播放页。v1.0.121 修正 v1.0.81 的绑架：退全屏
    // 不是切后台，不按后台播放档位走——三档一律退回竖屏内嵌同位置继续
    // 播（decideFullscreenBack）；后台档位只管真正离开 App（Home 的
    // onLeaveHint、ON_PAUSE/ON_STOP 守卫）。系统返回（BackHandler）与
    // 顶栏返回按钮都走这里。
    // v1.0.45：内嵌时不走这套——面板开着先关面板，否则直接 onBack()
    //（详情页退出并停播）；内嵌本身不拦截系统返回，BackHandler 只在
    // 整页时启用（见下），判定见 decideEmbeddedBack（EmbeddedPlayer.kt）。
    // v1.0.46 统一操作模型：竖屏整页播放页退役——横屏返回不再先退回
    // 竖屏（留在播放页），直接 exitFullscreen() 回竖屏方向 + onBack()
    // 回详情页/直播页的内嵌，共享引擎在原位置继续播（见
    // SharedEngineHolder + InlineRestore）。
    fun handleBackPress() {
        // v1.0.72：频道列表/节目信息卡开着时返回先关它们，再走原来的
        // 面板/退出路由（键盘 →/Esc 同款顺序，见根 Box 的按键处理）。
        if (channelListOpen) {
            channelListOpen = false
            return
        }
        if (infoCardOpen) {
            infoCardOpen = false
            return
        }
        if (embedded) {
            when (decideEmbeddedBack(panel.isNotEmpty())) {
                EmbeddedBackAction.CLOSE_PANEL -> panel = ""
                EmbeddedBackAction.EXIT_DETAIL -> {
                    // v1.0.81：内嵌返回也按后台播放档位走——画中画档进
                    // 小窗（不退出详情页）；其余两档走原路退出详情页并
                    // 停播：详情页一走内嵌释放、引擎无处留声音（没有后台
                    // 音频服务），后台音频档在这里也停，想留声音用 Home
                    // 离开——见 NOTES §75。
                    if (playing && playerError == null && !isInPip &&
                        backgroundLeaveAction(AppSettings.backgroundMode.value) == BackgroundLeaveAction.ENTER_PIP
                    ) {
                        if (!enterPip()) onBack()
                    } else {
                        // v1.0.116：关闭档内嵌返回真停（直播清恢复快照）。
                        if (backgroundLeaveAction(AppSettings.backgroundMode.value) == BackgroundLeaveAction.STOP) {
                            try { currentEngine.pause() } catch (_: Exception) {}
                            if (isLive) SharedEngineHolder.takeLiveRestore()
                            SharedEngineHolder.clearInlineRestore(archiveVideoId)
                        }
                        onBack()
                    }
                }
            }
            return
        }
        when (decideFullscreenBack(panel.isNotEmpty(), AppSettings.backgroundMode.value)) {
            FullscreenBackAction.CLOSE_PANEL -> panel = ""
            // v1.0.121：只退全屏回内嵌续播——不 pause、不清快照、不进
            // 画中画，三种后台档位同路（见 decideFullscreenBack）。
            FullscreenBackAction.EXIT_TO_INLINE -> exitFullscreenToInline()
        }
    }

    // v1.0.47 P1-8：内嵌面板开着时系统返回先关面板，不直接退出详情页——
    // 注册在本 PlayerScreen 内部，优先级高于 MainActivity 的 BackHandler；
    // 与 MainActivity 的启用条件互斥（面板空时本 Handler 禁用，交给
    // MainActivity；面板非空时本 Handler 消费，MainActivity 的不触发），
    // 两路不同时消费。panel 是本文件内的 String 状态（"" = 没开面板）。
    BackHandler(enabled = embedded && panel.isNotEmpty()) {
        panel = ""
    }
    // v1.0.45：内嵌时禁用自己的 BackHandler——详情页/直播页的返回由
    // MainActivity 的 popBack 管（详情页返回退出详情页并停播）；内嵌
    // 抢返回会把详情页的返回手势吞掉。
    BackHandler(enabled = !embedded) {
        handleBackPress()
    }

    Box(
        mod.fillMaxSize().then(if (playerCornerRadiusDp(embedded, isInPip) > 0) Modifier.clip(RoundedCornerShape(playerCornerRadiusDp(embedded, isInPip).dp)) else Modifier).background(Color.Black).onGloballyPositioned { viewSize = it.size }
            .focusRequester(liveKeyFocus).focusable()
            .onPreviewKeyEvent { event ->
                // v1.0.72：直播全屏键盘——← 打开频道列表，→/Esc 按“更多”
                // 菜单 → 频道列表 → 节目信息卡的顺序关闭（与返回键同款顺
                // 序，见 handleBackPress），↑ 换上一台、↓ 换下一台（与
                // 上/下滑手势同款方向）；搜索框聚焦时方向键留给输入框移
                // 光标（Esc 除外，仍关列表）；锁定时只响应解锁，不换台；
                // 点播/内嵌/画中画不接。
                // v1.0.78 C 组：“更多”菜单已随 FongMi 控制层去掉，→/Esc
                // 只关频道列表与节目信息卡。
                if (!isLive || embedded || isInPip) return@onPreviewKeyEvent false
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                if (liveSearchFocused && event.key != Key.Escape) return@onPreviewKeyEvent false
                if (locked) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionLeft -> {
                        if (!channelListOpen) {
                            openChannelList()
                            true
                        } else false
                    }
                    Key.DirectionRight, Key.Escape -> when {
                        channelListOpen -> {
                            closeChannelList()
                            true
                        }
                        infoCardOpen -> {
                            infoCardOpen = false
                            poke()
                            true
                        }
                        else -> false
                    }
                    Key.DirectionUp -> {
                        stepLiveChannel(-1)
                        true
                    }
                    Key.DirectionDown -> {
                        stepLiveChannel(1)
                        true
                    }
                    else -> false
                }
            },
    ) {
        // v1.0.46：字幕 cue / 跳过按钮贴在底栏上方的偏移——整页底栏高
        // 122dp 用 118dp，内嵌底栏只有 84dp（EMBEDDED_BOTTOM_BAR_HEIGHT_DP）
        // 用 92dp；旧的内嵌照搬 118dp 会顶到顶栏、被 pill 盖住只剩“跳过”
        // 半截字（用户截图的根因，见 EmbeddedPlayer.kt）。
        val floatBottom = if (embedded) embeddedFloatBottomOffsetDp().dp else 118.dp
        // —— 画面层（铺满全屏）——
        Box(
            Modifier.fillMaxSize()
                .pointerInput(locked, isLive) {
                    // v1.0.44 P2-22a：点按不再等双击判定——detectTapGestures
                    // 要等 doubleTapTimeout（约 300ms）确认不是双击才调
                    // onTap，点按总慢半拍。改成手写点按/双击：第一击抬手
                    // 立即响应单击（呼出/隐藏控制层）；第二击落在双击窗口
                    // 内时按双击处理（暂停/继续），并把第一击的单击效果再
                    // 反转一次（控制层拨回原态），第二击本身不再触发单击。
                    // 长按 2x 与拖动互斥逻辑照旧（长按任务挂 longPressJobRef，
                    // 拖动方向一确定就取消它，见下面 onDrag）；被拖动接管
                    // 的手势不记点按时间。
                    val doubleTapTimeoutMs = viewConfiguration.doubleTapTimeoutMillis
                    var lastTapUpMs = 0L
                    fun toggleControlsOnce() {
                        controlsVisible = !controlsVisible
                        if (controlsVisible) controlsTick++ else panel = ""
                    }
                    awaitEachGesture {
                        awaitFirstDown()
                        var engaged = false
                        val job = scope.launch {
                            delay(500)
                            if (!locked && !isLive) {
                                engaged = true
                                prevSpeed = speed
                                // v1.0.43 P1-17：长按 2x 是临时加速，不持久化（松手即恢复）。
                                speed = 2.0f
                            }
                        }
                        // v1.0.43 P1-21：把长按任务挂到共享句柄上，拖动
                        // 作用域方向一确定就取消它（见下面 onDrag）。
                        longPressJobRef.set(job)
                        val up = waitForUpOrCancellation()
                        job.cancel()
                        longPressJobRef.compareAndSet(job, null)
                        if (engaged) {
                            // v1.0.15 阶段 3：长按 2 倍速——按住 500ms 切 2.0x，
                            // 松手恢复原倍速；长按松手不触发点按（直接跳过）。
                            speed = prevSpeed
                            lastTapUpMs = 0L
                            return@awaitEachGesture
                        }
                        if (up == null) {
                            // 被拖动接管/取消：不是点按，不记时间。
                            lastTapUpMs = 0L
                            return@awaitEachGesture
                        }
                        val now = SystemClock.uptimeMillis()
                        if (locked) {
                            // 单击：锁定时只把锁图标短暂亮出来；双击不响应。
                            lockFlashTick++
                            lastTapUpMs = 0L
                        } else if (classifyTap(lastTapUpMs, now, doubleTapTimeoutMs) == TapKind.DOUBLE) {
                            // 第二击：先反转第一击的单击效果，再按双击处理。
                            lastTapUpMs = 0L
                            toggleControlsOnce()
                            // v1.0.15 阶段 3：双击 = 暂停/继续（以前双击
                            // 是 ±10 秒快进快退，seek 改走横向滑动）。
                            val wasPlaying = playing
                            togglePlay(showControls = false)
                        } else {
                            // 第一击：抬手立即响应单击，不等双击窗口。
                            lastTapUpMs = now
                            toggleControlsOnce()
                        }
                    }
                },
        ) {
            // 画面手势：上下滑调亮度/音量、左右滑快进快退（方向锁定后二选一；
            // 横向从屏幕左右边缘 32dp 内起手的不算——那是系统边缘返回手势；
            // v1.0.121：纵向从上下边缘 SYSTEM_GESTURE_EDGE_DP 内起手的不算
            // ——底部上滑是系统回桌面手势、顶部下拉是通知栏手势，旧逻辑
            // 全屏纵向一律判亮度/音量把上滑切后台吃掉。只整页全屏排除，
            // 内嵌小窗上下边不是屏幕边缘、照常调亮度/音量）。
            // v1.0.27：直播也放开纵向手势（亮度/音量）；直播没有时间轴，
            // 横向不 seek。直播上/下滑快滑换台走 dir==2，边缘起手 dir=3
            // 同样不会误触发换台。
            Box(
                Modifier.fillMaxSize()
                    .pointerInput(locked, isLive, embedded) {
                        val edgePx = with(density) { 32.dp.toPx() }
                        val systemEdgePx = with(density) { SYSTEM_GESTURE_EDGE_DP.dp.toPx() }
                        var dir = 0 // 0 未定，1 横向 seek，2 纵向亮度/音量，3 忽略（边缘起手）
                        var startX = 0f
                        var startY = 0f
                        var startPos = 0L
                        var startValue = 0f
                        var isLeft = false
                        var accX = 0f
                        var accY = 0f
                        // v1.0.72：直播上/下滑换台的快滑计时起点（onDragStart 记，
                        // onDragEnd 按 400ms/80px 判定，见 LIVE_VERTICAL_FLING_*）。
                        var dragStartMs = 0L
                        detectDragGestures(
                            onDragStart = { offset ->
                                dir = 0
                                accX = 0f
                                accY = 0f
                                startX = offset.x
                                startY = offset.y
                                startPos = pos
                                isLeft = offset.x < size.width / 2
                                startValue = if (isLeft) brightness else volume
                                dragStartMs = SystemClock.uptimeMillis()
                            },
                            onDragEnd = {
                                if (dir == 1) {
                                    dragSeekTarget?.let { target ->
                                        doSeek(target)
                                        dragSeekTarget = null
                                    }
                                }
                                // v1.0.72：直播上/下滑换台——400ms 内纵向快滑
                                // ≥ 80px 才算换台（上滑 = 下一台，下滑 = 上一台，
                                // 与键盘 ↓/↑ 同款方向）；慢速拖动仍是亮度/音量，
                                // 拖动中改过的值在判定为换台时恢复原值；列表
                                // 开着时不换（手势归面板）。
                                if (isLive && dir == 2 && !channelListOpen &&
                                    shouldSwitchChannelOnVerticalFling(SystemClock.uptimeMillis() - dragStartMs, accY)
                                ) {
                                    if (isLeft) applyBrightness(startValue) else applyVolume(startValue)
                                    overlay = null
                                    stepLiveChannel(if (accY < 0f) 1 else -1)
                                }
                                dir = 0
                            },
                            onDragCancel = { dragSeekTarget = null; dir = 0 },
                            onDrag = { _, dragAmount ->
                                if (locked) return@detectDragGestures
                                accX += dragAmount.x
                                accY += dragAmount.y
                                if (dir == 0) {
                                    if (abs(accX) < 12f && abs(accY) < 12f) return@detectDragGestures
                                    // v1.0.72：直播左边缘起手向右滑开频道列表——先于
                                    // 系统边缘手势的 32dp 排除判定（左缘起手本来就
                                    // 在系统边缘区内，起手即判“忽略”就永远滑不开）：
                                    // 起手在左缘（x < 60px）且横移占优时先不等方向
                                    // 锁死，横移攒够 70px 就开列表；不够 70px 就继
                                    // 续等下一动（不锁方向、不当 seek 处理）；往左
                                    // 或纵向占优时条件不成立，按正常规则定方向。
                                    if (isLive && !channelListOpen &&
                                        startX < LIVE_EDGE_SWIPE_START_X_PX && accX > 0f && abs(accX) >= abs(accY)
                                    ) {
                                        if (shouldOpenChannelListOnEdgeSwipe(startX, accX)) {
                                            openChannelList()
                                            longPressJobRef.getAndSet(null)?.cancel()
                                            dir = 3
                                            return@detectDragGestures
                                        }
                                        return@detectDragGestures
                                    }
                                    dir = if (abs(accX) > abs(accY)) {
                                        if (startX < edgePx || startX > size.width - edgePx) 3 else 1
                                    } else if (!embedded && isInSystemGestureEdge(startY, size.height, systemEdgePx)) {
                                        // v1.0.121：上下系统手势区起手——不判
                                        // 亮度/音量（也不触发直播换台），把
                                        // 这次滑动留给系统回桌面/通知栏。
                                        3
                                    } else {
                                        2
                                    }
                                    // v1.0.43 P1-21：拖动方向一旦确定就取消
                                    // 外层长按任务——慢速拖进度/亮度/音量超过
                                    // 500ms 不再误触发 2 倍速。
                                    longPressJobRef.getAndSet(null)?.cancel()
                                    if (dir == 3) return@detectDragGestures
                                }
                                if (dir == 1) {
                                    // v1.0.27：直播没有时间轴，横向滑动不 seek
                                    // （点播照旧；直播只放开纵向亮度/音量）。
                                    if (!isLive) {
                                        // 整屏宽拖满 = 120 秒，拖动中只显示目标时间，松手才 seek。
                                        val target = (startPos + accX / size.width * 120_000).toLong()
                                            .coerceIn(0L, dur.coerceAtLeast(0L))
                                        dragSeekTarget = target
                                    }
                                } else if (dir == 2) {
                                    if (isLeft) {
                                        // v1052 D-3：亮度手势改调 BrightnessHelper
                                        // .applyDelta——夹取口径唯一收敛到它
                                        //（MIN/MAX 0.1f/1f），applyBrightness
                                        // 不再另写一份 coerceIn。
                                        applyBrightness(BrightnessHelper.applyDelta(startValue, -accY / 400f))
                                        overlay = "亮度" to brightness
                                    } else {
                                        applyVolume(startValue - accY / 400f)
                                        overlay = "音量" to volume
                                    }
                                    overlayRight = !isLeft
                                    overlayTick++
                                }
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                // v1.0.50：单 TextureView（movableContentOf，见 SharedVideoSurface）——
                // 三个 PlayerScreen 共用同一个 TextureView 实例，切屏只挪容器：
                // factory 只在第一次挂载时跑，挪动时不重建、不重设 surface。
                // 挂接不走 factory：新屏的 500ms 轮询首拍（LaunchedEffect(engine)
                // 重启时 attachedTv 清零）tryClaim 成功即 attach；旧屏 factory 里
                // 直接 attach 的逻辑已失效（factory 只在首挂跑，挪动后不重跑）。
                // 视图尺寸改在外层根 Box 上量（onGloballyPositioned，见上），
                // 与原来量 AndroidView 自身同值（两层都是 fillMaxSize）。
                SharedVideoSurface.surfaceContent()
            }

            // v1.0.27：loading 状态机——同一时刻只画一个圈 + 一行阶段文字。
            // 文案优先级：报错（不画圈，错误屏接管）> 换源/解析提示原文 >
            // 缓冲/未出首帧（“正在加载…”）。seek/缓冲/解析各阶段用文字区分，
            // 不要两个圈。
            // v1.0.27：画中画里只留画面——loading、报错、提示、字幕、控制层
            // 全部收起（播放/暂停走小窗的系统按钮）。
            if (!isInPip) loadingTextFor(playerError, switchNotice, buffering, firstFrameDone)?.let { text ->
                // v1.0.106：单一加载动画、固定布局不抖——网速槽位恒定
                // 预留高度，没采到样也占位，转圈与文案位置不跳变。
                Box(
                    Modifier.fillMaxSize()
                        .padding(top = loadingZoneTopDp(embedded).dp, bottom = loadingZoneBottomDp(embedded).dp),
                    contentAlignment = Alignment.Center,
                ) {
                Column(
                    Modifier.padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(
                        color = Color.White,
                        modifier = Modifier.size(32.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(2.dp))
                    Box(Modifier.height(18.dp), contentAlignment = Alignment.Center) {
                        Text(
                            speedText.ifEmpty { " " },
                            color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp,
                            maxLines = 1,
                        )
                    }
                }
                }
            }

            // 播放失败/无地址：居中显示明确错误 + 返回，不黑屏转圈、不闪退
            // （画中画里不画，小窗只留画面）。
            if (!isInPip) playerError?.let { err ->
                Column(
                    Modifier.align(Alignment.Center).padding(horizontal = 32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // v1.0.23：标题不再是笼统的“无法播放”——按第一条真实失败
                    // 分三类（解析没拿到地址 / 拿到的地址已失效 / 播放器报错），
                    // 标题直接写分类；原因行照旧显示第一条真实失败（播放器
                    // 报错那类自带 MediaPlayer 的 what/extra 码）。
                    // v1052 part5 P2-11：分类读第一条失败的 typed kind，
                    // 不再拿文案猜；没有失败记录时才对错误首行走显式
                    // fromText 回退（旧子串规则，一个字没动）。
                    val kind = switchFailures.firstOrNull()?.let {
                        DiagLog.classifyPlayFailure(it)
                    } ?: DiagLog.classifyPlayFailure(
                        DiagLog.PlayFailure.fromText(DiagLog.firstLine(err)),
                    )
                    Text(kind.title, color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    // v1.0.17 D：失败提示默认只显示一句中文原因（第一行）——
                    // 分类见标题行；完整的多行汇总不再另存（v1.0.33：
                    // 导出日志已移除）。
                    Text(
                        DiagLog.firstLine(err), color = Color.White.copy(alpha = 0.85f), fontSize = 14.sp,
                        lineHeight = 20.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    // v1.0.7：失败时不用退出就能试——重试本集（重新解析该集地址）、
                    // 返回。只剩系统播放器一种，没有内核可切。
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChipBtn(if (epLoading) "加载中…" else "重试本集") {
                            if (!epLoading) {
                                // v1.0.25：直播重试先换没试过的同名地址，没有了
                                // 才重播当前地址；点播照旧重解析该集。
                                if (isLive) {
                                    // v1.0.29 P1：直播重试直接重建播放器重播同一地址——
                                    // 以前走 loadEpisode(force=true) 会把流地址当
                                    // 网页解析（resolveEpisodeUrl），同地址还不重建。
                                    if (!tryNextLiveSameName()) {
                                        // v1.0.43 P0-8：用户手动重试同一地址，清零
                                        // 重试计数（新一轮 3 次退避）。
                                        liveStallState.reset()
                                        // v1.0.46：同 key 重建前先 invalidate（同
                                        // liveStallRetry），否则 acquire 复用旧引擎。
                                        SharedEngineHolder.invalidate(engineKey)
                                        playerEpoch++
                                    }
                                } else loadEpisode(if (failedTargetEp > 0) failedTargetEp else curEp, force = true)
                                poke()
                            }
                        }
                        // v1.0.15 阶段 3：出错时给“换线路”——走自动换源（同源
                        // 其他线路 → 其他源同名片），不要只让用户重试同一条
                        // 死链或退出。直播没有换源，直接报失败。
                        if (!isLive) {
                            ChipBtn("换线路") {
                                // v1.0.84：手动换线路任何时候都可点——在途
                                // 的自动梯子先作废，再起一轮手动梯子；以前
                                // switching 时整个按钮是死的，用户看着
                                // “正在切换线路…”转、点什么都没用。
                                // v1.0.16 P0-1b：手动换线不是失败，不记进失败汇总。
                                cancelStaleAutoSwitch()
                                attemptSwitch("手动换线路", manual = true)
                            }
                        }
                        // v1.0.25：直播失败屏给“换同名地址”——还有没试过
                        // 的同名地址才显示（自动重试已试过一轮时一般没有了；
                        // 流结束/无地址这类没走自动重试的失败才有）。
                        if (isLive && hasUntriedLiveSameName()) {
                            ChipBtn("换同名地址") {
                                tryNextLiveSameName()
                                poke()
                            }
                        }
                        // v1.0.101 P2：错误页返回走 handleBackPress
                        //（面板/后台档位/方向恢复统一路由）。
                        ChipBtn("返回") { handleBackPress() }
                    }
                }
            }

            // v1.0.8 音量/亮度提示改到画面侧边竖条（左=亮度，右=音量），
            // 不再居中盖住暂停钮（v1.0.7 截图里亮度弹窗正好盖住暂停钮）
            // v1.0.11 挖孔避让：PJZ110 前置挖孔在屏幕一侧，横屏全屏时正好压在
            // 左/右侧边上。亮度/音量竖条贴边放会压在挖孔上——v1.0.17 B 改
            // 按统一边距 side（左右较大值）留边，两个横屏方向都避让。
            if (!isInPip) overlay?.let { (label, value) ->
                Column(
                    Modifier.align(if (overlayRight) Alignment.CenterEnd else Alignment.CenterStart)
                        .padding(horizontal = side + 10.dp)
                        .clip(RoundedCornerShape(12.dp))
                        // v1.0.82 玻璃：亮度/音量竖条改视频玻璃（预览 .widget-pill.vglass），
                        // 不用黑 80% 实底；竖条填充仍纯白。
                        .background(VideoGlassFill)
                        .border(1.dp, VideoGlassBorder, RoundedCornerShape(12.dp))
                        .padding(horizontal = 10.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Box(
                        Modifier.width(6.dp).height(110.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color.White.copy(alpha = 0.35f)),
                    ) {
                        Box(
                            Modifier.align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .fillMaxHeight(value.coerceIn(0f, 1f))
                                // v1.0.18：primary 已改中性深色，竖条填充改纯白。
                                .background(Color.White),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    // v1052 D-3：百分比文案改调 BrightnessHelper.percentText——
                    // 与亮度夹取同口径，不再手写 "${(value * 100).toInt()}%"。
                    Text(BrightnessHelper.percentText(value), color = Color.White, fontSize = 12.sp)
                }
            }

            // v1.0.78 C 组：旧中央钮（68dp 蓝圆 + ±10 秒 pill）已删，中央
            // 上一集/播放/下一集（FongMi view_control_*.xml center）改画在
            // 下面控制层之后（控制层整层黑 20% 底先铺，中央钮画在它上面，
            // 不被底遮住；条件与旧版同一口径）。

            // 中央闪示（双击暂停/继续、长按 2x、横向滑动目标时间）
            // v1.0.44 P2-22a：闪示与加载圈重叠——加载圈居中（48dp 圈 + 文
            // 字约 112dp 高），闪示以前也居中，两者同框就叠在一起。闪示
            // 改放中心下方 96dp（加载圈下沿留约 20dp 空隙；中间播放钮下
            // 沿留约 40dp；底栏上沿基本不碰），横竖屏同一位置。
            // v1.0.108：中央浮层提示全去掉，不显示

            // v1.0.78 C 组：旧左侧 44dp 圆形锁按钮已删，锁改到 FongMi 右侧
            // 中部竖排条（view_control_right.xml）里，与旋转钮同列，画在
            // 下面控制层之后（不被黑 20% 底遮住）；显示条件不变（未锁定时
            // 随控制层显示，锁定后只亮 2.5 秒，lockFlashTick 计时）。
            // v1.0.12 的“锁不常驻”与 v1.0.11/17 的挖孔避让（side + 12dp）
            // 规则原样保留在新条里；内嵌小窗里仍不画锁（v1.0.45）。

            // v1.0.43 P2-17：字幕 cue 下沉到 PlayerSubtitleCue 小作用域读
            // subtitles/pos，不再触发整页重组。
            // v1.0.46：控制层显示时 cue 贴在底栏上方（floatBottom：整页
            // 118dp，内嵌 92dp——内嵌底栏更矮，118dp 会顶到顶栏）。
            if (!isInPip) {
                PlayerSubtitleCue(
                    subtitlesState, posState,
                    Modifier.align(Alignment.BottomCenter)
                        .padding(horizontal = 32.dp)
                        .padding(bottom = if (controlsVisible) floatBottom else 28.dp),
                )
            }

            // v1.0.10：弹幕按钮已删，提示框一并删除。

            // v1.0.43 P2-17：跳过片头/片尾下沉到 PlayerSkipButtons 小作用域
            // 读 pos/dur，不再触发整页重组。
            // v1.0.46：贴在底栏上方（floatBottom：整页 118dp，内嵌 92dp）——
            // 内嵌照搬 118dp 时按钮顶到顶栏、被 pill 盖住只剩“跳过”半截字；
            // 出现判定本身见 skipAction（EmbeddedPlayer.kt）。
            // v1.0.81：内嵌时跳过药丸改放左下角——右侧中部条（锁 + 旋转）
            // 按 FongMi 是垂直居中贴右沿（view_control_right.xml），竖屏
            // 内嵌只有约 219dp 高、中部正好落在药丸的高度带（底栏上方
            // 92dp）上，旋转钮压在药丸上（用户截图实证）；旋转钮不动
            // （它就在控制层该待的位置），药丸挪到左下角——弹幕钮本版
            // 刚删，左中部空出来了；用户手机宽 411dp+，药丸（约 80dp）
            // 与中央行上一集钮（x≈102dp 起）留空隙，互不遮挡、都能点到。
            // 全屏横屏够高（中部与药丸高度带不重合），保持右下角不动。
            if (!isInPip) {
                PlayerSkipButtons(
                    posState, durState,
                    skipMs = playSettingsSkip * 1000L,
                    visible = controlsVisible && panel.isEmpty() && !effLive,
                    modifier = if (embedded) {
                        Modifier.align(Alignment.BottomStart)
                            .padding(start = side + 12.dp, bottom = floatBottom)
                    } else {
                        Modifier.align(Alignment.BottomEnd)
                            .padding(end = side + 12.dp, bottom = floatBottom)
                    },
                    onSkip = { ms -> doSeek(ms) },
                )
            }

            // v1.0.78 C 组：直播全屏“更多”菜单及其空白 scrim 已随 FongMi
            // 控制层一并去掉（菜单的 4 项各有新归宿，见下面控制层；频道
            // 列表入口走左缘右滑/拉手/操作行“首页”格）。

            // —— 控制层（全展开态：顶栏 + 面板 + 底部；简洁态：只留底部进度条）——
            // v1.0.17 B：外层 Column 不再挂 displayCutoutPadding（只在挖孔
            // 所在一边留边，另一边贴边、遮罩盖不到，留一条没变暗的竖条），
            // 遮罩铺满全宽；顶栏/面板/底部各按统一边距 side 自己留边，两个
            // 横屏方向左右完全一致。
            if (controlsVisible && !isInPip) {
                // v1.0.78 C 组：FongMi 控制层整层底——黑 20% 平铺
                // （view_control_*.xml 根 RelativeLayout background
                // black_20，无渐变；旧顶栏/底栏渐变罩已随新版式去掉）。
                // 中央行与左右中部条画在控制层之后（不被底遮住，见下面）。
                Column(Modifier.fillMaxSize().background(FongMiScrim20)) {
                    // v1.0.78 C 组：FongMi 顶栏（view_control_vod.xml /
                    // view_control_live.xml 顶栏，内嵌与整页共用同一套）：
                    // 返回 48dp + 标题 16sp 白 + 副标题 14sp white_80（空时
                    // gone）+ 右侧 48dp 图标组。内嵌时不加 statusBarsPadding
                    // （小窗在页面中间，系统栏 insets 不适用，v1.0.46 旧注）；
                    // 整页加 statusBarsPadding + 挖孔边距 side（v1.0.17 B
                    // 规则：顶栏自己留边，遮罩铺满全宽）；左右内边距 4dp
                    // （FongMi 顶栏 padding 4dp，图标 48dp 热区）。
                    // 点播右侧：投屏/信息/收藏/设置；直播右侧：投屏/信息。
                    // 旧顶栏的“小窗/全屏”pill 已退役（PiP 走按 Home；
                    // 全屏/旋转走右侧中部条的旋转钮 toggleRotate）。
                    // 标题用 embeddedTopTitle（电影只剩片名，连续剧“片名
                    // 第 X 集”，与 v1.0.47 P2-8 的 curEp 口径一致）；副标题：
                    // 点播连续剧“第 X 集”，电影不画；直播为当前 EPG 节目
                    // “HH:mm ~ HH:mm 节目名”，无节目不画（旧直播副标题
                    // “直播 · 分组”已按 FongMi 改掉，分组名改由频道列表的
                    // 分组列与操作行“首页”格显示）。
                    Row(
                        Modifier.fillMaxWidth()
                            .then(if (embedded) Modifier else Modifier.statusBarsPadding())
                            // v1.0.83：顶栏去玻璃条（用户 2026-12-11：播放器里加
                            // 轮廓太丑）——以前是 18dp 圆角玻璃条（深色玻璃底 +
                            // 白 22% 描边）；现在回到透明行直接压在画面上，可读性
                            // 靠控制层整层 20% 黑遮罩（FongMiScrim20，本来就有）；
                            // 内边距不动（挖孔边距 side 仍在行内）。
                            .padding(start = 10.dp, end = 10.dp, top = 10.dp)
                            .padding(horizontal = if (embedded) 4.dp else side + 4.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // v1.0.47 P2-3：直播小窗顶栏不画返回键——直播小窗无处可退，
                        // Screens.kt 侧传的是空 onBack = {}，点了什么都不发生，是死
                        // 按钮；详情页内嵌（isLive=false）与整页保留。规则见
                        // shouldShowEmbeddedBackButton（EmbeddedPlayer.kt，已单测）。
                        if (!embedded || shouldShowEmbeddedBackButton(isLive)) {
                            FongMiControlIconBtn(FongMiBackIcon, "返回") { handleBackPress() }
                        }
                        Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                            Text(
                                // v1.0.47 P2-8：顶栏标题用内部 curEp（与 onEnded 自动
                                // 连播、“下一集”按钮同一口径），不用父级参数 ep——换集
                                // 解析窗口里标题会先跳新集、画面还是旧集。
                                embeddedTopTitle(video.title, curEp, isLive, curLiveName, isMovieEpisodeCount(video.episodes)),
                                color = FongMiTextWhite, fontSize = 16.sp,
                                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                            val topSubtitle: String? = when {
                                isLive -> curLiveChannel?.let { epgByChannel[epgChannelKey(it)]?.first }
                                    ?.let { prog -> "${fmtClock(prog.startMs)} ~ ${fmtClock(prog.stopMs)} ${prog.title}" }
                                isMovieEpisodeCount(video.episodes) -> null
                                else -> "第${curEp}集"
                            }
                            if (topSubtitle != null) {
                                Text(
                                    topSubtitle,
                                    color = FongMiTextWhite80, fontSize = 14.sp,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (!isLive) {
                            FongMiControlIconBtn(AppIcons.Cast, "投屏") { togglePanel("cast") }
                            FongMiControlIconBtn(FongMiInfoIcon, "信息") { togglePanel("info") }
                            FongMiControlIconBtn(if (isKept) FongMiKeepOnIcon else FongMiKeepOffIcon, if (isKept) "已收藏" else "收藏") {
                                Repo.toggleFav(archiveVideoId, video.title, video.pic)
                                poke()
                            }
                            FongMiControlIconBtn(Icons.Outlined.Settings, "设置") { togglePanel("settings") }
                        } else {
                            FongMiControlIconBtn(AppIcons.Cast, "投屏") { togglePanel("cast") }
                            // v1.0.116：内嵌不画信息钮（信息卡只在全屏画）。
                            if (!embedded) FongMiControlIconBtn(FongMiInfoIcon, "信息") { infoCardOpen = true; poke() }
                        }
                    }
                    Spacer(Modifier.weight(1f))

                    // v1.0.78 C 组：“更多”菜单（LiveMoreMenuCard）已删——
                    // 频道列表→左缘右滑/拉手/操作行“首页”格，换线路→操作行
                    // “来源”格，画面显示→操作行比例格，节目信息→顶栏信息钮。

                    // v1.0.78 C 组：FongMi 底部（view_control_*.xml 底部）：
                    // 进度条 + 黄色操作行。进度条左右 16dp（FongMiSeekPaddingHorizontal）、
                    // 底部 8dp（FongMiControlBottomPadding）；整页另加 side 挖孔边距
                    // 与 navigationBarsPadding（内嵌不加，v1.0.46 旧注）。
                    // 直播也画进度条（只展示，onSeek 空实现，防 doSeek(0) 重启
                    // 直播流；dur=0 时滑块本来就不画，只剩细轨——FongMi 直播底
                    // 同样有进度条，见 view_control_live.xml）。
                    // 旧直播“直播”徽章行与节目行已删（节目信息改到顶栏副标题 +
                    // 信息卡）；旧点播/内嵌底栏 pill 行已删，改操作行。
                    Column(
                        Modifier
                            .fillMaxWidth()
                            // v1.0.83：底部去玻璃条（用户 2026-12-11：播放器里加
                            // 轮廓太丑）——以前是 18dp 圆角玻璃条（深色玻璃底 +
                            // 白 22% 描边），进度条 + 黄色操作行都在条里；现在回到
                            // 透明列直接压在画面上，可读性靠控制层整层 20% 黑遮罩
                            // （FongMiScrim20，本来就有）；外边距与条内边距不动，
                            // 内容离视频边仍是原来的 16dp（+ side）。
                            .padding(horizontal = 10.dp)
                            .padding(bottom = FongMiControlBottomPadding)
                            .then(if (embedded) Modifier else Modifier.navigationBarsPadding())
                            .padding(
                                start = if (embedded) 6.dp else side + 6.dp,
                                end = if (embedded) 6.dp else side + 6.dp,
                                top = 8.dp, bottom = 4.dp,
                            ),
                    ) {
                        // v1.0.46 旧注：内嵌进度条改细（3dp 轨、28dp 触控、10dp
                        // 滑块，见 PlayerSeekBarSection thin）；整页用正常粗细。
                        if (embedded) {
                            PlayerSeekBarSection(
                                posState, durState, bufferedPctState,
                                thin = true, isLive = effLive,
                                onSeek = { ms -> if (!effLive) doSeek(ms) },
                            )
                        } else {
                            PlayerSeekBarSection(
                                posState, durState, bufferedPctState,
                                isLive = effLive,
                                onSeek = { ms -> if (!effLive) doSeek(ms) },
                            )
                        }
                        // v1.0.78 C 组：FongMi 黄色操作行（view_control_*_action.xml）：
                        // HorizontalScrollView，内外边距 8dp；格子 14sp、8dp
                        // 内边距，未选白、选中/开关开时黄（yellow.xml 选择器
                        // 实读——默认白字，只有激活的开关变黄；任务说的“黄色
                        // 操作行”是简称，见 UI_SPEC_FONGMI.md §4.3）。
                        // v1.0.79：只留真正有用的核心项（点播 7 项：选集/解析/
                        // 倍速/比例/解码/播放器/字幕；直播 7 项：换台/来源/
                        // 倍速/比例/解码/播放器/字幕），其余全删，不留死代码
                        // 或假按钮；全部中文，行尾值随真实状态变。“线路”格
                        // FongMi 没有，咱们的线路切换入口改到“播放设置”面板
                        // 里一行（见下面 settings 分支），不在操作行另加格子。
                        Row(
                            Modifier.fillMaxWidth()
                                .horizontalScroll(bottomRowScrollState),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!isLive) {
                                // 选集：电影时隐藏（shouldShowEpisodesButton 已单测）。
                                if (shouldShowEpisodesButton(video.episodes)) {
                                    FongMiControlCell("选集") { togglePanel("episodes") }
                                }
                                // 解析：仅本集真走了 parse 时显示（FongMi 默认
                                // gone）；点按提示当前地址已由解析接口返回。
                                if (usedParse) {
                                    FongMiControlCell("解析") {
                                        poke()
                                    }
                                }
                                // 倍速：显示当前倍速值，点按开倍速面板。
                                FongMiControlCell("倍速 ${speed}x") { togglePanel("speed") }
                                // 比例：格文案即当前画面比例名（FongMi scale 格
                                // 同款），点按开画面面板。
                                FongMiControlCell(aspect) { togglePanel("aspect") }
                                // v1.0.119：操作行去掉解码/内核（设置里保留），只留常用项。
                                // 字幕：点按开字幕面板。
                                FongMiControlCell("字幕") { togglePanel("subtitle") }
                            } else {
                                // 换台：点按打开频道列表（原分组名格改名——
                                // 用户要的是“换台”这个动作，不是分组名）。
                                // v1.0.116：内嵌直播不画“换台”（频道列表面板只在全屏画，内嵌点了是死按钮还吞返回）。
                                if (!embedded) FongMiControlCell("换台") { openChannelList() }
                                // 来源：仅多线路时显示，文案“来源 N”（FongMi
                                // 运行时填“来源 N”，单线路时隐藏），点按换下一条线路。
                                if (liveLineCount > 1) {
                                    FongMiControlCell("来源 ${liveLineIdx + 1}") { cycleLiveLine() }
                                }
                                // 倍速：直播引擎强制 1.0x（engine.setSpeed(if (isLive)
                                // 1.0f else speed)），倍速改不了——格文案即真实
                                // 倍速值“1.0x”，点按诚实提示。
                                FongMiControlCell("倍速 1.0x") {
                                    poke()
                                }
                                // 比例：格文案即当前画面比例名，点按开画面面板。
                                FongMiControlCell(aspect) { togglePanel("aspect") }
                                // v1.0.119：操作行去掉解码/内核（设置里保留），只留常用项。
                                // 字幕：直播暂无字幕切换，诚实提示。
                                FongMiControlCell("字幕") {
                                    poke()
                                }
                            }
                        }
                    }
                }
            }
            // v1.0.9：播到最后一集的提示（重播本集 / 返回），不要卡在最后一帧没反应
            // （画中画里不画，小窗只留画面）。
            // v1.0.78 全量审查 P1：这块必须画在控制层之后——控制层整层铺黑 20%
            // 底（FongMiScrim20），画在前面会被底罩暗；中央行/左右中部条同款处理。
            if (!isInPip && endedNotice) {
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("已播完最后一集", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ChipBtn("重播本集") { endedNotice = false; loadEpisode(curEp, force = true); poke() }
                        ChipBtn("返回") { onBack() }
                    }
                }
            }

            // v1.0.78 C 组：FongMi 中央行（view_control_*.xml center）与
            // 左右中部条——画在控制层之后，盖在黑 20% 底之上（控制层先铺
            // 底，中央钮/侧条后画，不被底遮住；面板画在更后，盖过中央行）。
            // 中央：上一集/台 40dp + 播放 48dp（左右各 40dp 间距）+ 下一集/台
            // 40dp，黑 30% 圆底；点播 prev 仅 curEp>1、next 仅 curEp<总集数
            // 时显示（FongMi 无上下集时 gone；隐藏处留同尺寸 Spacer，播放钮
            // 仍居中——FongMi RelativeLayout 里播放钮本身居中，prev/next
            // gone 也不带偏它）；直播 prev/next 常显；播放键 togglePlay()。
            // 显示条件与旧中央钮同一口径（v1.0.43 P1-19：直播 dur 恒为 0
            // 也不挡路；内嵌也画——FongMi 内嵌 220dp 同样有中央钮）。
            if (!isInPip && controlsVisible && !buffering && (dur > 0L || isLive) && playerError == null && !endedNotice) {
                Row(
                    Modifier.align(Alignment.Center),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!isLive) {
                        if (curEp > 1) {
                            FongMiRoundBtn(AppIcons.SkipPrevious, "上一集", FongMiPrevNextIconSize) { onEpChange(curEp - 1, curLineIdx); poke() }
                        } else {
                            Spacer(Modifier.size(FongMiPrevNextIconSize))
                        }
                    } else {
                        FongMiRoundBtn(AppIcons.SkipPrevious, "上一个频道", FongMiPrevNextIconSize) {
                            if (embedded) { onPrevChannel(); poke() } else { stepLiveChannel(-1) }
                        }
                    }
                    Spacer(Modifier.width(FongMiPlayGap))
                    FongMiRoundBtn(if (playing) AppIcons.Pause else Icons.Filled.PlayArrow, if (playing) "暂停" else "播放", FongMiPlayIconSize) { togglePlay() }
                    Spacer(Modifier.width(FongMiPlayGap))
                    if (!isLive) {
                        if (curEp < video.episodes) {
                            FongMiRoundBtn(AppIcons.SkipNext, "下一集", FongMiPrevNextIconSize) { onEpChange(curEp + 1, curLineIdx); poke() }
                        } else {
                            Spacer(Modifier.size(FongMiPrevNextIconSize))
                        }
                    } else {
                        FongMiRoundBtn(AppIcons.SkipNext, "下一个频道", FongMiPrevNextIconSize) {
                            if (embedded) { onNextChannel(); poke() } else { stepLiveChannel(1) }
                        }
                    }
                }
            }

            // v1.0.81：左侧中部弹幕图标整个删掉（用户 2026-12-11：App
            // 根本没有弹幕功能，v1.0.10 已删、播放器设置行 v1.0.80 已删，
            // v1.0.78 照 FongMi 画回来的这个图标点了只给一句提示，是死
            // 按钮；删掉不留位置，左中部空出来给跳过药丸——见下面
            // PlayerSkipButtons 的内嵌左下角位置）。

            // v1.0.78 C 组：右侧中部竖排条（view_control_right.xml：
            // 锁定 48dp + 旋转 48dp，marginEnd 4dp，无底色；锁定时旋转
            // 隐藏）。显示条件沿用旧左侧锁钮（v1.0.12：未锁定时随控制层
            // 显示，锁定后只亮 2.5 秒；v1.0.11/17 挖孔避让 side + 12dp；
            // 内嵌不画锁，v1.0.45）。锁行为不变：未锁→锁定 + 藏控制层 +
            // lockFlashTick++；已锁→解锁 + poke()。
            // v1.0.79：旋转（全屏）键内嵌也要画——以前 !embedded 整列不画，
            // 内嵌播放器（详情页内嵌/直播小窗）没有全屏入口，用户报“连全屏
            // 功能都没有了”；锁仍只在全屏画（内嵌不画锁）。toggleRotate
            // 本来就处理内嵌（onRequestFullscreen），竖屏内嵌 ↔ 横屏全屏
            // 来回切走同一条路。
            if (!isInPip && ((!locked && controlsVisible) || (locked && lockVisible))) {
                Column(
                    Modifier.align(Alignment.CenterEnd).padding(end = side + 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (!embedded) {
                        FongMiControlIconBtn(if (locked) Icons.Filled.Lock else AppIcons.LockOpen, if (locked) "解锁" else "锁定") {
                            if (!locked) {
                                locked = true
                                controlsVisible = false
                                panel = ""
                                lockFlashTick++
                            } else {
                                locked = false
                                poke()
                            }
                        }
                    }
                    if (!locked) {
                        FongMiControlIconBtn(FongMiRotateIcon, "全屏") { toggleRotate(); poke() }
                    }
                }
            }

            // v1.0.19：三个面板再改小（用户嫌 1.0.18 的卡太大、几乎盖满）：
            // 尺寸/倍速卡最宽 280dp、选集卡 300dp；卡片最高不超 65% 视口高
            // （列表区内部滚动）；行高 44dp；内边距 12/10dp；标题 12sp；
            // 关闭键已是 28dp。仍是居中悬浮玻璃小卡。
            // v1.0.46：只改大小样式，不动功能与打开/关闭逻辑——卡片再收小
            // （选集 280dp、其余 260dp）、圆角 28→20dp、内边距 12/10→10/8dp；
            // 内嵌时卡片总高不超小窗高的 88%（列表区上限见
            // embeddedPanelListMaxHeightDp），不溢出小窗、不挡太多画面。
            if (panel.isNotEmpty()) {
                BoxWithConstraints(
                    Modifier.fillMaxSize()
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() },
                        ) { panel = "" },
                    contentAlignment = Alignment.Center,
                ) {
                    // BoxWithConstraintsScope 直接给 Dp 单位的 maxHeight（播放器高）。
                    val playerHeightDp = maxHeight.value.toInt()
                    // 列表区上限 = 卡片上限 − 标题行与内边距（约 72dp），
                    // 整页保底 140dp，内嵌保底 72dp。
                    val listMaxH = if (embedded) {
                        embeddedPanelListMaxHeightDp(playerHeightDp).dp
                    } else {
                        val panelMaxH = (LocalConfiguration.current.screenHeightDp * 0.65f).dp
                        (panelMaxH - 72.dp).coerceAtLeast(140.dp)
                    }
                    Box(
                        Modifier
                            .fillMaxWidth(if (panel == "episodes") 0.86f else 0.76f)
                            .widthIn(max = inlinePanelMaxWidthDp(panel).dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(PlayerGlassBackground)
                            // v1.0.82 玻璃：面板描边改 VideoGlassBorder（与
                            // VideoGlassFill 同一套 vglass 材质）。
                            .border(1.dp, VideoGlassBorder, RoundedCornerShape(20.dp))
                            .clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                            ) {}
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Column {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    when (panel) {
                                        "speed" -> "倍速"
                                        "aspect" -> "画面尺寸"
                                        "episodes" -> "选集（共${video.episodes}集）"
                                        "subtitle" -> "字幕"
                                        "cast" -> "投屏"
                                        "line" -> "线路"
                                        // v1.0.78 C 组：新增 info（影片信息，只读）
                                        // 与 settings（播放设置）；旧 "more"（更多
                                        // 小卡）已随 FongMi 控制层退役，见下面分支。
                                        "info" -> "影片信息"
                                        "settings" -> "播放设置"
                                        else -> ""
                                    },
                                    color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f),
                                )
                                if (panel == "episodes") {
                                    // v1.0.43 P1-17：连播开关点选即持久化回设置。
                                    ChipBtn(if (autoPlay) "连播开" else "连播关", selected = autoPlay) {
                                        val next = !autoPlay
                                        autoPlay = next
                                        AppSettings.setPlayAutoNext(next)
                                    }
                                    Spacer(Modifier.width(8.dp))
                                }
                                IconButton(onClick = { panel = "" }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Filled.Close, "关闭", tint = Color.White)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            when (panel) {
                                // v1.0.10：倍速面板只调倍速，不许再掺画面尺寸、连播、清晰度
                                "speed" -> Column(Modifier.heightIn(max = listMaxH).verticalScroll(rememberScrollState())) {
                                    SPEEDS.forEach { s ->
                                        PanelRow(
                                            label = if (s == 1.0f) "1.0x" else "${s}x",
                                            desc = if (s == 1.0f) "正常速度" else "",
                                            selected = s == speed,
                                            // v1.0.43 P1-17：倍速点选即持久化回设置。
                                        ) { speed = s; AppSettings.setPlaySpeed(s); panel = ""; poke() }
                                    }
                                }
                                // v1.0.20：画面尺寸两组（显示方式 / 强制比例），
                                // 与“我的 → 播放设置 → 默认画面比例”同一套 6 个选项、
                                // 同一套名字（ASPECT_GROUPS）。
                                "aspect" -> Column(Modifier.heightIn(max = listMaxH).verticalScroll(rememberScrollState())) {
                                    ASPECT_GROUPS.forEach { (group, options) ->
                                        PanelGroupLabel(group)
                                        options.forEach { a ->
                                            PanelRow(
                                                label = a,
                                                desc = aspectDesc(a),
                                                selected = a == aspect,
                                                // v1.0.43 P1-17：画面尺寸点选即持久化回设置。
                                            ) { aspect = a; AppSettings.setPlayAspect(a); panel = ""; poke() }
                                        }
                                    }
                                }
                                "episodes" -> Column {
                                    // 沿用详情页逻辑：超过 50 集才分组（每 50 集一档）
                                    // + 正序/倒序；当前集白色填充 + 深色字，不用彩色。
                                    // 分组/顺序与详情页共用纯函数（见 Screens.kt）。
                                    val orderedEps = orderedEpisodeNumbers(video.episodes, epDesc).map { it to "$it" }
                                    val epGroups = episodeGroupRanges(video.episodes).let { ranges ->
                                        val rs = if (epDesc) ranges.reversed() else ranges
                                        rs.map { range -> orderedEps.filter { it.first in range } }
                                    }
                                    val groupIdx = epGroup.coerceIn(0, (epGroups.size - 1).coerceAtLeast(0))
                                    val shownEps = epGroups.getOrNull(groupIdx).orEmpty()
                                    if (video.episodes > 50) {
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            epGroups.forEachIndexed { gi, g ->
                                                val lo = g.minOf { it.first }
                                                val hi = g.maxOf { it.first }
                                                PanelGroupChip("$lo–$hi 集", selected = gi == groupIdx) { epGroup = gi }
                                            }
                                            PanelGroupChip(if (epDesc) "倒序" else "正序", selected = epDesc) { epDesc = !epDesc }
                                        }
                                    }
                                    Column(Modifier.heightIn(max = listMaxH).verticalScroll(rememberScrollState())) {
                                        // v1.0.46：网格密度 6→7 列、格高 42→36dp、
                                        // 字 15→13sp、圆角 14→10dp；当前集仍是白填充
                                        // + 深色字高亮，选集逻辑与正序/倒序不动。
                                        shownEps.chunked(7).forEach { row ->
                                            Row(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                modifier = Modifier.padding(vertical = 3.dp),
                                            ) {
                                                row.forEach { (n, name) ->
                                                    val sel = n == curEp
                                                    Box(
                                                        Modifier.weight(1f).height(36.dp)
                                                            .clip(RoundedCornerShape(10.dp))
                                                            .background(if (sel) Color.White else Color.Transparent)
                                                            .border(1.dp, if (sel) Color.White else VideoGlassBorder, RoundedCornerShape(10.dp))
                                                            .clickable { onEpChange(n, curLineIdx); panel = "" },
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        Text(
                                                            name, fontSize = 13.sp,
                                                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                                            color = if (sel) Color.Black else Color.White,
                                                            maxLines = 1, softWrap = false,
                                                        )
                                                    }
                                                }
                                                repeat(7 - row.size) { Spacer(Modifier.weight(1f)) }
                                            }
                                        }
                                    }
                                }
                                // v1.0.15 阶段 3：外挂字幕面板——本地文件导入
                                // SRT/VTT/ASS；解析失败只报原因，不影响播放。
                                "subtitle" -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        ChipBtn("导入字幕文件") { subtitlePicker.launch("*/*"); poke() }
                                        if (subtitles.isNotEmpty()) {
                                            ChipBtn("清除字幕") {
                                                subtitles = emptyList()
                                                subtitleName = null
                                                // v1.0.47 P2-4：清除字幕同步清会话持有者，
                                                // 否则进场回填会把已清除的字幕又带回来。
                                                PlayerSessionState.subtitles = emptyList()
                                                PlayerSessionState.subtitleName = null
                                                poke()
                                            }
                                        }
                                    }
                                    Text(
                                        subtitleError
                                            ?: if (subtitleName != null) "已加载「$subtitleName」，共 ${subtitles.size} 条"
                                            else "未加载外挂字幕（支持 SRT / VTT / ASS）",
                                        color = if (subtitleError != null) PlayerErrorText
                                        else Color.White.copy(alpha = 0.7f),
                                        fontSize = 12.sp,
                                    )
                                }
                                // v1.0.27：投屏面板（DLNA）——同一局域网的电视/
                                // 投屏设备列表，点设备即投当前播的直链；本机代理
                                // 地址直接拒、需要请求头的先警告等用户确认。
                                "cast" -> Column(
                                    Modifier.heightIn(max = listMaxH).verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (castTarget != null) {
                                        Text(
                                            "正在投到「${castTarget!!.name}」（电视上播放中）",
                                            color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                        )
                                        ChipBtn("停止投屏") { stopCastNow(); poke() }
                                    }
                                    if (castScanning) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(
                                                color = Color.White, modifier = Modifier.size(18.dp),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                "正在搜索投屏设备…",
                                                color = Color.White.copy(alpha = 0.8f), fontSize = 13.sp,
                                            )
                                        }
                                    } else {
                                        if (castDevices.isNotEmpty()) {
                                            Text(
                                                "同一局域网内的投屏设备：",
                                                color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp,
                                            )
                                            castDevices.forEach { d ->
                                                PanelRow(
                                                    label = d.name,
                                                    desc = "DLNA 投屏",
                                                    selected = castTarget == d,
                                                ) { tryCastTo(d); poke() }
                                            }
                                        }
                                        ChipBtn("重新搜索") { startCastScan(); poke() }
                                    }
                                    castPendingDevice?.let { d ->
                                        Text(
                                            "该流需要请求头/代理才能播，电视可能播不了，还要投到「${d.name}」吗？",
                                            color = PlayerErrorText, fontSize = 13.sp,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            ChipBtn("仍要投") { tryCastTo(d, force = true); poke() }
                                            ChipBtn("取消") {
                                                castPendingDevice = null
                                                castStatus = null
                                                poke()
                                            }
                                        }
                                    }
                                    castStatus?.let { st ->
                                        Text(
                                            st,
                                            color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp,
                                        )
                                    }
                                }
                                // v1.0.37：线路面板（静态稿底栏“线路”按钮）——
                                // 详情的全部线路，点行即换线（同集强制重解析，
                                // 集数不够先夹到该线路最后一集，见 switchLine）。
                                "line" -> Column(Modifier.heightIn(max = listMaxH).verticalScroll(rememberScrollState())) {
                                    val lines = cachedDetail?.let { MacCms.lines(it) }.orEmpty()
                                    if (lines.isEmpty()) {
                                        Text(
                                            "线路信息尚未加载",
                                            color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp,
                                        )
                                    } else {
                                        lines.forEachIndexed { idx, l ->
                                            PanelRow(
                                                label = displayLineName(l.from, idx, curSourceName),
                                                desc = "共 ${l.eps.size} 集",
                                                selected = idx == curLineIdx,
                                            ) { switchLine(idx) }
                                        }
                                    }
                                }
                                // v1.0.78 C 组：影片信息面板（顶栏信息钮打开，
                                // FongMi VideoActivity info 弹窗的平替——只读行，
                                // 不另起弹窗画法，复用面板容器 + PanelRow）。
                                // 进度行由 FongMiInfoPanel 自己读 pos/dur（小作用
                                // 域下沉，不触发整页重组）；其余行是静态值。
                                // 直播不走这个面板（顶栏信息钮直接开节目信息卡）。
                                "info" -> FongMiInfoPanel(
                                    posState, durState, listMaxH,
                                    buildList {
                                        add("片名" to video.title)
                                        add(
                                            "集数" to if (isMovieEpisodeCount(video.episodes)) "电影" else "第 $curEp 集 / 共 ${video.episodes} 集",
                                        )
                                        if (curSourceName.isNotEmpty()) add("来源" to curSourceName)
                                        add("线路" to "第 ${curLineIdx + 1} 条")
                                        add("播放器核心" to engineLabel)
                                    },
                                )
                                // v1.0.78 C 组：播放设置面板（顶栏设置钮打开，
                                // FongMi ControlDialog 播放设置的平替——四行 +
                                // 线路一行）。核心/解码行点按循环档（与操作行
                                // EXO/解码格同一函数 nextEngineMode/nextDecodeMode，
                                // 接真实设置，点后面板不关、值就地更新，可连点
                                // 循环）；倍速/画面/线路行切到对应面板。
                                "settings" -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    PanelRow(label = "播放器核心", desc = engineModeLabel(engineMode), selected = false) {
                                        val next = nextEngineMode(engineMode)
                                        AppSettings.setPlayEngineMode(next)
                                        poke()
                                    }
                                    PanelRow(label = "解码方式", desc = decodeModeLabel(decodeMode), selected = false) {
                                        val next = nextDecodeMode(decodeMode)
                                        AppSettings.setPlayDecodeMode(next)
                                        poke()
                                    }
                                    PanelRow(label = "倍速", desc = "${speed}x", selected = false) { togglePanel("speed") }
                                    PanelRow(label = "画面比例", desc = aspect, selected = false) { togglePanel("aspect") }
                                    PanelRow(label = "线路", desc = "第 ${curLineIdx + 1} 条", selected = false) { togglePanel("line") }
                                }
                            }
                        }
                    }
                }
            }

            // v1.0.72：直播全屏叠加层——切台 OSD（左上）、节目信息卡
            // （右上）、频道列表面板（左侧滑出 + 全屏 scrim，点空白关）
            // 与左侧边缘拉手；只在全屏直播时画（内嵌走直播页自己的
            // 列表入口，不叠两层）。
            if (isLive && !embedded && !isInPip) {
                channelOsd?.let { osd ->
                    LiveChannelOsdCard(
                        osd = osd,
                        modifier = Modifier.align(Alignment.TopStart)
                            .padding(start = side + 12.dp, top = 96.dp),
                    )
                }
                if (infoCardOpen) {
                    curLiveChannel?.let { ch ->
                        val (curProg, nextProg) = epgByChannel[epgChannelKey(ch)] ?: (null to null)
                        LiveProgramInfoCard(
                            channel = ch,
                            current = curProg,
                            next = nextProg,
                            nowMs = epgNowMs,
                            lineLabel = liveLineFullLabel(liveLineIdx, liveLineCount),
                            format = LivePlaylist.formatOf(ch.url),
                            onClose = { infoCardOpen = false; poke() },
                            modifier = Modifier.align(Alignment.TopEnd)
                                .padding(end = side + 12.dp, top = 96.dp),
                        )
                    }
                }
                if (channelListOpen) {
                    // 全屏 scrim（点空白关列表；面板本身在它上面）。
                    Box(
                        Modifier.fillMaxSize()
                            .background(Color.Black.copy(alpha = 0.45f))
                            .clickable(
                                indication = null,
                                interactionSource = remember { MutableInteractionSource() },
                            ) { closeChannelList() },
                    )
                    LiveChannelListPanel(
                        channels = Repo.liveChannels,
                        currentChannel = curLiveChannel,
                        epgByChannel = epgByChannel,
                        onSelectChannel = { ch ->
                            // 点频道立即切台，约 160ms 后收起列表（先切台、
                            // 再收起，不等收起才播）。
                            switchLiveChannel(ch)
                            scope.launch {
                                delay(LIVE_CHANNEL_SWITCH_CLOSE_DELAY_MS)
                                channelListOpen = false
                            }
                        },
                        onClose = { closeChannelList() },
                        onInteract = { pokeChannelList() },
                        onSearchFocusChanged = { liveSearchFocused = it },
                    )
                }
                // v1.0.72：左侧边缘竖排拉手（预览：左缘居中、30dp 宽、
                // 最小 118dp 高、竖排“频道列表”+ 右箭头、深色玻璃底）——
                // 控制栏隐藏时的开列表入口；控制栏显示时底栏已有宽胶囊
                // 按钮，且拉手会与居中左侧的锁按钮重叠（锁起于 side+12dp，
                // 打孔屏横屏时 side 常为 0），故只在控制栏隐藏时显示；
                // 列表打开时隐藏，锁定时不显示。
                // v1.0.73 (2)：横屏挖孔避让——PJZ110 挖孔竖屏在顶部中间，
                // 横屏后落在侧边中间，竖排拉手居中贴左正压在挖孔上（用户
                // 2026-12-10 19:01 真机报）。横屏时拉手挪到左下角
                // （channelListHandleAlignment），底部留出导航栏安全区
                // （navBarBottom + 12dp）；挖孔竖直居中、拉手贴底，两个
                // 横屏旋转方向（挖孔在左缘或右缘）都不压挖孔，几何校核见
                // channelListHandleClearsCutout 的单测。竖屏保持
                // CenterStart 不动；拉手样子/大小/文案/打开逻辑不动；
                // 锁按钮、底栏胶囊按钮、“更多”菜单、左缘右滑不动。
                // v1.0.74 (1)：拉手自动隐藏——旧条件 `!controlsVisible`
                // 让拉手恰好在控制栏隐藏时出现，整个全屏播放期间一直贴
                // 在画面上，别的图标（控制栏、锁）3 秒就藏起来（用户
                // 2026-12-10 20:06 真机报）。现改走提示态 channelListHint：
                // 控制栏隐藏后拉手只留 3 秒（LIVE_CONTROLS_AUTO_HIDE_MS，
                // 见控制栏自动隐藏 effect 后的 LaunchedEffect），然后藏
                // 起来；控制栏再显示/开列表/锁定即藏。位置/大小/样子/
                // 文案/打开逻辑不动；左缘右滑与点屏幕呼出控制栏仍是隐藏
                // 后的开列表入口。
                if (channelListHandleVisible(channelListOpen, locked, channelListHint)) {
                    Box(
                        Modifier.align(channelListHandleAlignment(isLandscape))
                            .then(if (isLandscape) Modifier.padding(bottom = navBarBottom + 12.dp) else Modifier)
                            .width(30.dp).heightIn(min = 118.dp)
                            .clip(RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
                            // v1.0.82 玻璃：频道拉手改深色玻璃（预览 .channel-panel
                            // 同款 vglass 材质），不再用 #0D1219 62% 实底。
                            .background(VideoGlassFill)
                            .border(1.dp, VideoGlassBorder, RoundedCornerShape(topEnd = 10.dp, bottomEnd = 10.dp))
                            .clickable { openChannelList() }
                            .semantics { contentDescription = "频道列表"; role = Role.Button }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            "频道列表".forEach { c ->
                                Text(
                                    c.toString(), color = Color.White, fontSize = 12.sp,
                                    maxLines = 1, softWrap = false,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Icon(Icons.Filled.KeyboardArrowRight, null, tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }
    }
}


/** v1.0.19：播放器玻璃小卡里的竖排列表行：44dp 高（1.0.18 是 48dp），
 * 名称 + 小字说明，选中行淡底 + 右边打勾，点行即选即关。
 * v1.0.46：行高再收紧 44→38dp、字号 15→14sp（说明 12→11sp）、
 * 打勾 20→18dp、圆角 14→10dp；只改样式，点选逻辑不动。 */
@Composable
private fun PanelRow(label: String, desc: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(38.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color.White.copy(alpha = 0.12f) else Color.Transparent)
            .clickable { onClick() }
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label, color = Color.White, fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
        )
        if (desc.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                desc, color = Color.White.copy(alpha = 0.6f), fontSize = 11.sp,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        if (selected) {
            Icon(Icons.Filled.Check, "已选", tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

/** v1.0.18：播放器选集面板里的分组小 chip（白填充 + 深色字 = 当前组）。
 * v1.0.46：高 36→32dp、字 13→12sp、圆角 14→10dp；只改样式。 */
@Composable
private fun PanelGroupChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) Color.White else Color.Transparent)
            .border(1.dp, if (selected) Color.White else VideoGlassBorder, RoundedCornerShape(10.dp))
            .clickable { onClick() }
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) Color.Black else Color.White,
            maxLines = 1, softWrap = false,
        )
    }
}

/** 画面尺寸每行的小字说明（v1.0.20：按预览的准确写法，不再是
 * “宽屏比例/传统比例/竖屏比例”这种含糊词）。 */
internal fun aspectDesc(a: String): String = when (a) {
    "原始尺寸" -> "按视频原始比例完整显示，不裁剪、不变形，有黑边也不动"
    "铺满屏幕" -> "按原始比例放大填满，超出部分裁掉，不变形"
    "拉伸铺满" -> "变形拉伸填满整个屏幕，没有黑边，画面会变胖或变瘦"
    "16:9" -> "强制按 16:9 显示，原片不是 16:9 时画面会被拉伸"
    "4:3" -> "强制按 4:3 显示，原片不是 4:3 时画面会被拉伸"
    "21:9" -> "强制按 21:9 显示，原片不是 21:9 时画面会被拉伸"
    else -> ""
}

/** 画面尺寸面板里的分组小标题（显示方式 / 强制比例）。 */
@Composable
private fun PanelGroupLabel(title: String) {
    Text(
        title, color = Color.White.copy(alpha = 0.6f), fontSize = 12.sp,
        modifier = Modifier.padding(top = 6.dp, bottom = 2.dp),
    )
}

/**
 * v1.0.9 可拖动进度条（参考图 2 底部）：已播段橙色，已缓冲段半透明白
 * （真实 MediaPlayer onBufferingUpdate 进度），白圆点滑块；点按和
 * 横向拖动都能 seek。替代 v1.0.8 的 Material Slider（无缓冲段）。
 */
@Composable
fun SeekBar(
    posMs: Long,
    durMs: Long,
    bufferedPct: Int,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    // v1.0.46：细条参数（默认 = 整页现有尺寸；内嵌 thin 时走 3dp 轨 /
    // 28dp 触控 / 10dp 滑块，见 PlayerSeekBarSection）。
    trackHeight: Dp = 4.dp,
    touchHeight: Dp = 40.dp,
    knobSize: Dp = 14.dp,
    // v1.0.119：拖动中把拖到的位置报给同行时间标签（null=没在拖）。
    onDragPos: ((Long?) -> Unit)? = null,
) {
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableLongStateOf(0L) }
    val shown = if (dragging) dragPos else posMs
    val frac = if (durMs > 0) (shown.toFloat() / durMs).coerceIn(0f, 1f) else 0f
    // v1.0.12（第 7 点）：滑块圆点在 0%/100% 时会向轨道外各伸半个滑块，
    // 正好盖住旁边的时间文字（截图“00:0”）。轨道左右各留 8dp，
    // 圆点永远落在 SeekBar 框内；手势坐标用留边后的内宽算。
    BoxWithConstraints(
        modifier
            .height(touchHeight)
            .padding(horizontal = 8.dp)
            .pointerInput(durMs) {
                detectTapGestures { offset ->
                    onSeek(((offset.x / size.width).coerceIn(0f, 1f) * durMs).toLong())
                }
            }
            .pointerInput(durMs) {
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true; dragPos = posMs; onDragPos?.invoke(dragPos) },
                    onDragEnd = { dragging = false; onDragPos?.invoke(null); onSeek(dragPos) },
                    onDragCancel = { dragging = false; onDragPos?.invoke(null) },
                    onHorizontalDrag = { _, dragAmount ->
                        val f = (dragPos.toFloat() / durMs.coerceAtLeast(1).toFloat()
                            + dragAmount / size.width).coerceIn(0f, 1f)
                        dragPos = (f * durMs).toLong()
                        onDragPos?.invoke(dragPos)
                    },
                )
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        val w = maxWidth
        // 底轨
        Box(
            Modifier.fillMaxWidth().height(trackHeight)
                .clip(RoundedCornerShape(2.dp))
                .background(Color.White.copy(alpha = 0.35f)),
        )
        // 已缓冲段（真实缓冲进度）
        if (durMs > 0 && bufferedPct > 0) {
            Box(
                Modifier.fillMaxWidth(bufferedPct / 100f).height(trackHeight)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White.copy(alpha = 0.55f)),
            )
        }
        // 已播段（v1.0.18：primary 已改中性深色，在播放器黑底上看不见，
        // 改纯白；已缓冲段半透明白、底轨更淡，三段靠明度区分）
        if (durMs > 0) {
            Box(
                Modifier.fillMaxWidth(frac).height(trackHeight)
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color.White),
            )
        }
        // 白圆点滑块
        if (durMs > 0) {
            Box(
                Modifier.offset(x = (frac * w.value - knobSize.value / 2).dp)
                    .size(knobSize)
                    .background(Color.White, CircleShape),
            )
        }
    }
}

/** v1.0.43 P2-17：进度条小作用域——直接读 pos/dur/bufferedPct 的 State，
 * 500ms 轮询只重组这里，不触发整页重组。
 * v1.0.46：thin = 内嵌细条（3dp 轨 / 28dp 触控 / 10dp 滑块）；默认
 * false，走整页现有尺寸。modifier 透传（内嵌进度条与时间同行时占 weight）。 */
@Composable
private fun PlayerSeekBarSection(
    posState: State<Long>,
    durState: State<Long>,
    bufferedPctState: State<Int>,
    onSeek: (Long) -> Unit,
    thin: Boolean = false,
    isLive: Boolean = false,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    val pos by posState
    val dur by durState
    val bufferedPct by bufferedPctState
    // v1.0.119 B 同行时间：当前时间 + 进度条 + 总时长一行（竖屏内嵌与
    // 横屏全屏共用本节，两处都加）；拖动时左时间跟拖到的位置走。
    // 直播左为已播时长、右标“直播”（seekTimeLabels）。
    var dragPos by remember { mutableStateOf<Long?>(null) }
    val (curLabel, totalLabel) = seekTimeLabels(dragPos ?: pos, dur, isLive)
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            curLabel, color = Color.White, fontSize = 12.sp, maxLines = 1,
            fontFamily = FontFamily.Monospace,
        )
        SeekBar(
            posMs = pos, durMs = dur, bufferedPct = bufferedPct,
            onSeek = onSeek,
            modifier = Modifier.weight(1f),
            trackHeight = if (thin) 3.dp else 4.dp,
            touchHeight = if (thin) 28.dp else 40.dp,
            knobSize = if (thin) 10.dp else 14.dp,
            onDragPos = { dragPos = it },
        )
        Text(
            totalLabel, color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp, maxLines = 1,
            fontFamily = FontFamily.Monospace,
        )
    }
}


/** v1.0.43 P2-17：外挂字幕当前 cue 小作用域（控制层显示时抬高到底栏上方，
 * 隐藏时贴底；白字 + 黑阴影，任何画面都看得清）——cue 按 pos 实时算，
 * 只重组这里。 */
@Composable
private fun PlayerSubtitleCue(
    subtitlesState: State<List<SubtitleCue>>,
    posState: State<Long>,
    modifier: Modifier = Modifier,
) {
    val subtitles by subtitlesState
    val pos by posState
    val curCue = remember(subtitles, pos) { cueAt(subtitles, pos) }
    curCue?.let { cue ->
        Text(
            cue.text, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            style = TextStyle(shadow = Shadow(color = Color.Black, offset = Offset(1f, 1f), blurRadius = 4f)),
            modifier = modifier,
        )
    }
}

/** v1.0.43 P2-17：跳过片头/片尾浮动按钮小作用域——只在片头前 / 片尾后
 * skipMs 内出现，点一下就跳；只读 pos/dur 的 State。
 * v1.0.46：出现判定抽成纯函数 skipAction（EmbeddedPlayer.kt，可单测）。 */
@Composable
private fun PlayerSkipButtons(
    posState: State<Long>,
    durState: State<Long>,
    skipMs: Long,
    visible: Boolean,
    modifier: Modifier = Modifier,
    onSkip: (Long) -> Unit,
) {
    if (!visible || skipMs <= 0L) return
    val pos by posState
    val dur by durState
    if (dur <= 0L) return
    when (skipAction(pos, dur, skipMs)) {
        SkipAction.SKIP_INTRO -> ChipBtn("跳过片头", modifier = modifier) { onSkip(skipMs) }
        SkipAction.SKIP_OUTRO -> ChipBtn("跳过片尾", modifier = modifier) { onSkip(dur) }
        null -> Unit
    }
}

@Composable
fun ChipBtn(label: String, modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    // v1.0.17 C：外层 48dp 点击区 + 内层胶囊（视觉胶囊比点击区小，文字
    // 居中）；selected 时胶囊更亮——面板打开时对应按钮高亮，一眼看出
    // 当前开的是哪个面板。触控目标不小于 48dp（任务 §18）。
    // 无障碍描述：纯 Text clickable 本来读不出来，语义放外层 Box 上。
    Box(
        modifier
            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .clickable { onClick() }
            .semantics { contentDescription = label; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label, color = Color.White, fontSize = 12.sp, maxLines = 1, softWrap = false,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .clip(RoundedCornerShape(14.dp))
                // v1.0.82 玻璃：ChipBtn 改深色玻璃（vglass 深色底 + 白 22% 描边，
                // 不再用白 33%/55% 半透明底）；选中仍是白 22% 加亮。
                .background(
                    if (selected) Color.White.copy(alpha = 0.22f)
                    else VideoGlassFill,
                )
                .border(1.dp, VideoGlassBorder, RoundedCornerShape(14.dp))
                .padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}
