package com.ayu.video

/**
 * v1.0.45：竖屏内嵌播放器共享核心——内嵌（详情页/直播页）与整页播放器
 * 共用的纯函数与交接状态，两套界面只负责画 UI，不各自复制一套播放逻辑。
 *
 * v1.0.46：共享引擎已落地（见 SharedEngineHolder.kt）——内嵌与整页
 * 两个 PlayerScreen 只挂接/脱离同一个引擎实例，竖屏内嵌 ⇄ 横屏全屏
 * 来回切不重建解码器、不重新解析、不重新缓冲，位置精确到毫秒。下面
 * v1.0.45 的“没有共享引擎持有者”一段是旧方案说明，已被 v1.0.46 取代，
 * 只保留历史记录：v1.0.45 的全屏交接走“同一地址 + 精确位置 + 同一套
 * 断点存档”，只重建解码器实例（约 1 秒重缓冲），是因为当时把约 2000
 * 行状态机整个搬家的风险看得比收益大；v1.0.46 改成只抽引擎所有权
 * （持有者 + 互斥挂接 + 回调重绑），状态机（看门狗、断流重试、断点
 * 存档、画中画）仍留在 PlayerScreen 里，不搬家。
 */

/** v1.0.45：内嵌控制层自动隐藏时长（毫秒）——预览规格 3 秒；整页仍是 4 秒。 */
const val INLINE_CONTROLS_AUTO_HIDE_MS = 3_000L

/** v1.0.45：断点“剩不到 10 秒算看完”的尾巴（与 MainActivity onPlay 同值）。 */
const val RESUME_TAIL_MS = 10_000L

/**
 * v1.0.45：全屏交接位置计算（纯函数，可单测）——内嵌点全屏 / 换线路时
 * 从当前位置继续播的位置：位置有效（>0、有总时长、没看到结尾）才用，
 * 否则从头播（0）。与 MainActivity onPlay 的断点起播规则同一口径。
 */
fun computeHandoverStartMs(posMs: Long, durMs: Long): Long =
    if (posMs > 0L && durMs > 0L && posMs < durMs - RESUME_TAIL_MS) posMs else 0L

/**
 * v1.0.45：断点续播起播位置（纯函数，可单测）——MainActivity onPlay
 * 那条规则的纯函数版（详情页内嵌开播也按它算）：记住进度开着、历史是
 * 同一集、位置有效且没看到结尾时才从断点起，否则从头播。
 */
fun resumeStartMs(
    histPosMs: Long,
    histDurMs: Long,
    histEp: Int,
    ep: Int,
    rememberProgress: Boolean,
    identityVerified: Boolean = true,
): Long =
    // v1.0.118：未核验的旧断点不直接续播——旧版串位写入的污染断点
    // 与合法旧断点在存储上无法区分，只能等真实时长核对（下条）。
    if (rememberProgress && identityVerified && histEp == ep) {
        computeHandoverStartMs(histPosMs, histDurMs)
    } else 0L

/**
 * v1.0.118：旧断点（未核验）延迟核对（纯函数，可单测）——起播先从
 * 头播，真实总时长出来后才判：同集、记住进度开、标题相符（或旧记录
 * 无标题）、旧记录总时长与真实时长相差不超过 max(3 秒, 1%) 时，
 * 才返回旧断点位置供 seek；否则 0（调用方清掉这条污染断点）。
 * 旧版串位把上一部的位置+时长写进这一部，时长对不上即被拦下；
 * 合法旧断点时长相符，照常续播，不一刀切清掉用户断点。
 */
fun legacyResumeSeekMs(
    histPosMs: Long,
    histDurMs: Long,
    histEp: Int,
    ep: Int,
    rememberProgress: Boolean,
    actualDurMs: Long,
    titleMatches: Boolean,
): Long {
    if (!rememberProgress || histEp != ep || !titleMatches) return 0L
    if (actualDurMs <= 0L || histDurMs <= 0L) return 0L
    val tolerance = maxOf(3_000L, actualDurMs / 100L)
    if (kotlin.math.abs(histDurMs - actualDurMs) > tolerance) return 0L
    return computeHandoverStartMs(histPosMs, actualDurMs)
}

/** v1.0.45：内嵌播放器的返回路由（纯函数，可单测）——面板开着先关面板， 否则返回键交给详情页（退出详情页并停播），内嵌本身不拦截返回。 */
enum class EmbeddedBackAction { CLOSE_PANEL, EXIT_DETAIL }

fun decideEmbeddedBack(panelOpen: Boolean): EmbeddedBackAction =
    if (panelOpen) EmbeddedBackAction.CLOSE_PANEL else EmbeddedBackAction.EXIT_DETAIL

/**
 * v1.0.45：内嵌控制层是否自动隐藏（纯函数，可单测）——正在播、面板没开、
 * 没锁定时才 3 秒自动隐藏；暂停/面板开着/锁定时一直显示。
 */
fun shouldAutoHideInlineControls(playing: Boolean, panelOpen: Boolean, locked: Boolean): Boolean =
    playing && !panelOpen && !locked

/**
 * v1.0.45：直播小窗下方状态行（纯函数，可单测）——“直播中 · 频道名 · 线路 x/y”。
 * 只有一条线路时也写 1/1，不省略。
 */
fun liveStatusLine(channelName: String, lineIdx: Int, lineCount: Int): String {
    val total = lineCount.coerceAtLeast(1)
    val cur = lineIdx.coerceIn(0, total - 1) + 1
    return "直播中 · $channelName · 线路 $cur/$total"
}

/** v1.0.45：直播线路 pill 轮换（纯函数，可单测）——点一次切下一条，到头回第一条。 */
fun cycleLineIndex(cur: Int, count: Int): Int =
    if (count <= 0) 0 else (cur.coerceIn(0, count - 1) + 1) % count

/**
 * v1.0.45：同名频道里当前地址是第几条线路（纯函数，可单测）——按 url
 * 找下标，找不到回 0（新频道默认第一条线路）。
 */
fun sameNameLineIndex(urls: List<String>, url: String): Int {
    val idx = urls.indexOf(url.trim())
    return if (idx >= 0) idx else 0
}

/**
 * v1.0.45：内嵌 → 全屏 / 换线路交接用的最近位置快照。
 * 内嵌 PlayerScreen 的 500ms 轮询每拍写一次（普通 volatile 字段，不触发
 * 重组）；详情页换线路、点全屏时读它，不用等下一拍。只认同一影片同一集
 * 的快照，集号/影片变了就当没有（从头播 / 按断点规则播）。
 */
object InlineHandover {
    @Volatile var videoId: String = ""
        private set
    @Volatile var episode: Int = 0
        private set
    @Volatile var positionMs: Long = 0L
        private set
    @Volatile var durationMs: Long = 0L
        private set

    fun note(videoId: String, episode: Int, posMs: Long, durMs: Long) {
        this.videoId = videoId
        this.episode = episode
        this.positionMs = posMs
        this.durationMs = durMs
    }

    /** 同一片同集的位置（毫秒），对不上返回 null（调用方按断点规则/从头播）。 */
    fun positionFor(videoId: String, episode: Int): Long? =
        if (this.videoId == videoId && this.episode == episode) positionMs else null

    /** v1.0.118：同片同集的总时长，对不上返回 0——时长也必须认身份，
     * 不能拿上一部的 durationMs 去算这一部的交接位置。 */
    fun durationFor(videoId: String, episode: Int): Long =
        if (this.videoId == videoId && this.episode == episode) durationMs else 0L

    fun clear() {
        videoId = ""
        episode = 0
        positionMs = 0L
        durationMs = 0L
    }
}

/**
 * v1.0.46：跳过片头/片尾按钮的出现判定（纯函数，可单测）——PlayerScreen
 * 里 PlayerSkipButtons 原来内联的逻辑抽出来：只在片头前 / 片尾后 skipMs
 * 内出现，skipMs<=0 或总时长未知时不出现；边界上（pos==skipMs、
 * dur-pos==skipMs）不出现。内嵌与整页共用同一判定。
 */
enum class SkipAction { SKIP_INTRO, SKIP_OUTRO }

fun skipAction(posMs: Long, durMs: Long, skipMs: Long): SkipAction? {
    if (skipMs <= 0L || durMs <= 0L) return null
    return when {
        posMs < skipMs -> SkipAction.SKIP_INTRO
        durMs - posMs < skipMs -> SkipAction.SKIP_OUTRO
        else -> null
    }
}

/**
 * v1.0.46：当前集所在的选集分组下标（纯函数，可单测）——选集面板打开时
 * 先定位到这一组（再远的集也不用手动翻组找）；每组 perGroup 集（默认
 * 50，与 episodeGroupRanges 同口径）；desc 时分组列表是反过来的，下标
 * 跟着镜像；集号越界时夹到最近的一组，总集数非法时回 0。
 */
fun episodeGroupIndexFor(ep: Int, total: Int, desc: Boolean, perGroup: Int = 50): Int {
    if (total <= 0 || perGroup <= 0) return 0
    val groupCount = (total + perGroup - 1) / perGroup
    val normal = (ep.coerceIn(1, total) - 1) / perGroup
    return if (desc) groupCount - 1 - normal else normal
}

/**
 * v1.0.46：内嵌底栏高度（dp）——顶部留白 8 + 进度条触控高 28 + 间距 4 +
 * 控制行 40 + 底部留白 4 = 84。整页底栏是 122dp（顶部留白 24 + 进度条
 * 40 + 间距 10 + 控制行 40 + 底部留白 8），内嵌照搬整页的 118dp 浮动
 * 偏移会顶到顶栏、被 pill 盖住只剩“跳过”半截字（用户截图的根因）。
 */
const val EMBEDDED_BOTTOM_BAR_HEIGHT_DP = 84

/** v1.0.46：内嵌时跳过按钮/字幕 cue 的底部偏移（dp）——贴在底栏上方 8dp。 */
fun embeddedFloatBottomOffsetDp(): Int = EMBEDDED_BOTTOM_BAR_HEIGHT_DP + 8

/**
 * v1.0.46：内嵌时选项面板列表区的最大高度（dp，纯函数，可单测）——
 * 面板浮在 16:9 小窗里，卡片总高（列表区 + 标题行与内边距约 72dp）
 * 不超过小窗高的 88%，列表区保底 72dp（再矮也得放得下两行选项）；
 * 整页仍走屏幕高 65% 的老口径，不动。
 */
fun embeddedPanelListMaxHeightDp(playerHeightDp: Int): Int =
    ((playerHeightDp * 0.88f) - 72).toInt().coerceAtLeast(72)

/** v1.0.46：选项面板卡片最大宽度（dp，纯函数）——选集卡 280dp、其余 260dp（旧 300/280dp 收小，内嵌小窗里不挡画面）。 */
fun inlinePanelMaxWidthDp(panel: String): Int = if (panel == "episodes") 280 else 260


/**
 * v1.0.47 P0-3：断点纠正 effect 是否应用（纯函数，可单测）——已在播或用户已选集
 * 时一律不纠正；只有“没播、用户也没选”时才按回填历史纠正集号。
 * 接线：Screens.kt DetailScreen 的 LaunchedEffect(resumeHist)。
 */
fun shouldApplyResumeCorrection(inlinePlaying: Boolean, userPickedEp: Boolean): Boolean =
    !inlinePlaying && !userPickedEp

/**
 * v1.0.47 R4：切 tab 时是否丢弃直播恢复标志（纯函数，可单测）——只有“从直播 tab
 * 切走”时清；进直播 tab、直播内切换、其他 tab 之间切换都不清。
 * 接线：MainActivity.kt App() 的 goTab()（screen 是 Screen.Live 时调
 * SharedEngineHolder.clearLiveRestore()）。
 */
fun shouldClearLiveRestoreOnTabLeave(fromIsLiveTab: Boolean, toIsLiveTab: Boolean): Boolean =
    fromIsLiveTab && !toIsLiveTab

/**
 * v1.0.47 R3：onStop 里是否跑孤儿清理（纯函数，可单测）——画中画期间绝不跑；
 * 非 PiP 时跑，是否真释放由 SharedEngineHolder.releaseIfOrphaned() 再判
 * （无主 + 心跳过期才释放）。
 * 接线：MainActivity.onStop()（isInPictureInPictureMode 守卫）。
 */
fun shouldRunOrphanCleanupOnStop(isInPictureInPictureMode: Boolean): Boolean =
    !isInPictureInPictureMode

/**
 * v1.0.47 P2-3：内嵌顶栏是否画返回键（纯函数，可单测）——直播小窗无处可退，
 * 不画；详情页内嵌保留返回键。
 * 注意：接线在 PlayerScreen.kt 内嵌顶栏（GlassIconBtn ArrowBack 处），
 * 本次分工不许动 PlayerScreen.kt，UI 接线待该文件负责的工人按此规则改；
 * 这里只定规则、不断言已接线。
 */
fun shouldShowEmbeddedBackButton(isLive: Boolean): Boolean = !isLive

/**
 * v1.0.48：直播小窗是否挂载播放器（纯函数，可单测）——手动续播：
 * 有上次频道 + tab 可见 + 已武装才挂载。武装只由用户明确的播放意图
 * 恢复：点频道卡/“继续观看”卡/小窗播放按钮、全屏返回（LiveRestore
 * 消费）、画中画展开（播放器本来就没卸载）。普通回 tab 时武装已撤
 * （切走 tab 时清掉），不挂载、不自动播——回 tab 一次就重建解码器 +
 * 重拉一路直播流，只是想看一眼频道列表也要付这笔开销（见 NOTES §41）。
 */
internal fun shouldMountInlinePlayer(hasChannel: Boolean, visible: Boolean, playArmed: Boolean): Boolean =
    hasChannel && visible && playArmed
