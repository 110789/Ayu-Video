package com.ayu.video

/**
 * v1.0.16 P0-1a：播放卡顿改按播放位置判（纯 Kotlin，不依赖 Android，可 JVM 单测）。
 *
 * 取代旧做法（PlayerScreen 的 8 秒 buffering 看门狗 + onBuffering 卡顿计数）：
 * 旧做法只看 MediaPlayer 的 BUFFERING_START/END 标志与 playing 标志，全程不看
 * 播放位置有没有前进——位置明明在前进、缓冲标志卡住/晚到时也会误触发（用户
 * 2026-12-07 在 PJZ110 上实测：画面在放，App 却弹“缓冲超过 8 秒”换线）。
 *
 * 规则（调用方每 500ms 调一次 onTick，传当前播放位置与当前时间）：
 * - 位置一前进（seek 跳变也算变化）就清零冻结计时；位置在前进时绝不触发。
 * - 只有位置真正卡住不动才算卡顿；单次冻住 >= 8 秒触发一次（且同一冻住只触发一次）。
 * - 冻住 >= 4 秒计一次卡顿（一次恢复的卡顿只计一次、不直接换线）；60 秒内
 *   攒够 3 次才触发（v1.0.101：旧 2 秒×2 次与“慢但能播”冲突——缓冲两秒
 *   恢复、再缓冲两秒是弱网常态，不该切走；单次冻满 8 秒仍触发真卡死）。
 * - 启动前（位置一次都没前进过）不启用——只靠已有的 45 秒看门狗。
 * - 暂停、直播不计数（暂停时长不清零卡顿次数，但冻结计时重算，不把暂停算成卡住）。
 * - v1.0.21：seek 期间与播放器报 buffering 期间一律暂停——seek 是异步的，
 *   seekTo 发出后位置在旧值上冻住、同时重新缓冲，这是正常加载，不是卡死；
 *   暂停期间只显示加载转圈，不触发换线、不弹失败页。暂停有上限（PAUSE_CAP_MS，
 *   与 45 秒连接超时看门狗同 horizon）：一次暂停连续超过上限仍不动，说明
 *   不是正常加载，恢复正常判卡顿（再冻 8 秒触发），防真正死流无限转圈。
 *   位置一前进、暂停/直播、reset() 都清掉暂停计时。
 * - 换集/换线时调用方调 reset() 重新计。
 */
class StallDetector {

    companion object {
        /** 单次冻住这么久就触发换线 */
        const val SINGLE_FREEZE_TRIGGER_MS = 8_000L
        /** 单次冻住达到这么久才计一次卡顿（闪一下不算） */
        const val STALL_COUNT_THRESHOLD_MS = 4_000L
        /** 卡顿计数窗口：窗口内攒够次数才触发 */
        const val STALL_WINDOW_MS = 60_000L
        /** 窗口内卡顿这么多次就触发换线 */
        const val STALL_COUNT_TRIGGER = 3
        /** seek/缓冲暂停的上限（毫秒）：一次暂停连续超过这么久仍不动，
         * 恢复正常判卡顿（与 45 秒连接超时看门狗同 horizon）。 */
        const val PAUSE_CAP_MS = 45_000L
    }

    private var firstPosition: Long = -1L
    private var lastPosition: Long = -1L
    private var started: Boolean = false
    private var freezeSinceMs: Long? = null
    private var countedForFreeze: Boolean = false
    private var triggeredForFreeze: Boolean = false
    private var stallCount: Int = 0
    private var windowStartMs: Long = 0L
    // v1.0.17 A：上次“真实前进”的时刻（小步向前走，seek 跳变不算）——
    // 8 秒单冻触发的二次确认：距上次前进不到 7 秒不触发，哪怕冻结计时
    // 到了 8 秒（防位置刚走过、冻结计时算错时误触发）。
    private var lastAdvanceAtMs: Long = 0L
    // v1.0.21：seek/缓冲暂停开始的时刻（首次进入暂停的那次 tick）。
    // 位置一前进、暂停/直播、reset() 都清零；上限用完后不再重新起算
    // （pauseSinceMs 保留，条件恒为假，直接落到正常判卡顿），防死流无限转圈。
    private var pauseSinceMs: Long = 0L

    /** 当前 60 秒窗口内的卡顿计数（v1.0.24 网速埋点：播放页记缓冲次数用）。 */
    fun stallCount(): Int = stallCount

    /** 换集/换线/切到新地址时清零（新地址重新计）。 */
    fun reset() {
        firstPosition = -1L
        lastPosition = -1L
        started = false
        freezeSinceMs = null
        countedForFreeze = false
        triggeredForFreeze = false
        stallCount = 0
        windowStartMs = 0L
        lastAdvanceAtMs = 0L
        pauseSinceMs = 0L
    }

    /**
     * 每 500ms 调一次。返回触发换线的真实原因，null = 不触发。
     * @param positionMs 当前播放位置（毫秒）
     * @param nowMs 当前时间（毫秒，调用方传 SystemClock.uptimeMillis()——
     * v1052 part1 P2-06：单调时钟，系统改时间/夏令时跳变不把冻结计时
     * 撑爆或清零；内部只算差值，壁钟与单调钟的量纲一致）
     * @param buffering 播放器正在缓冲（MEDIA_INFO_BUFFERING_START 未结束）
     * @param seeking 刚发出 seekTo、位置还没跳变（调用方维护的标志）
     */
    fun onTick(
        positionMs: Long, nowMs: Long, paused: Boolean, isLive: Boolean,
        buffering: Boolean = false, seeking: Boolean = false,
    ): String? {
        if (paused || isLive) {
            // 暂停/直播不计数：冻结计时清零，暂停的时长不算卡住。
            freezeSinceMs = null
            countedForFreeze = false
            triggeredForFreeze = false
            pauseSinceMs = 0L
            return null
        }
        if (firstPosition < 0L) {
            firstPosition = positionMs
            lastPosition = positionMs
            return null
        }
        if (positionMs != lastPosition) {
            // 位置前进（seek 跳变也算一次变化）：冻结清零，绝不触发。
            // v1.0.17 A：只有小步向前走（< 3000ms，正常播放步进）才记
            // 一次“前进”；seek 跳变只清冻结计时，不更新 lastAdvanceAt。
            if (positionMs > lastPosition && positionMs - lastPosition < 3000L) {
                lastAdvanceAtMs = nowMs
                // v1.0.101：只有小步真实前进才启用——seek 跳变单独不启用，
                // 否则从未播起来、seek 后冻住也会被当卡死换线（起播靠
                // 45 秒看门狗）。已启用后 seek 不清 started。
                started = true
            }
            lastPosition = positionMs
            freezeSinceMs = null
            countedForFreeze = false
            triggeredForFreeze = false
            pauseSinceMs = 0L
            return null
        }
        // v1.0.21：seek/缓冲期间暂停看门狗——位置冻住是正常加载，不是卡死。
        // 冻结计时清零（不累积），60 秒窗口计数保留；暂停超过上限仍不动时
        // 落到下面正常判卡顿（pauseSinceMs 不清，条件恒为假，不再重新起算）。
        if (buffering || seeking) {
            if (pauseSinceMs == 0L) pauseSinceMs = nowMs
            if (nowMs - pauseSinceMs < PAUSE_CAP_MS) {
                freezeSinceMs = null
                countedForFreeze = false
                triggeredForFreeze = false
                return null
            }
        }
        // 位置没动，但启动前（位置一次都没前进过）不启用。
        if (!started) return null
        val since = freezeSinceMs ?: run {
            freezeSinceMs = nowMs
            return null
        }
        val frozenMs = nowMs - since
        if (frozenMs >= STALL_COUNT_THRESHOLD_MS && !countedForFreeze) {
            countedForFreeze = true
            if (windowStartMs == 0L || nowMs - windowStartMs > STALL_WINDOW_MS) {
                stallCount = 1
                windowStartMs = nowMs
            } else {
                stallCount++
            }
            if (stallCount >= STALL_COUNT_TRIGGER) {
                triggeredForFreeze = true
                return "60 秒内卡顿 $stallCount 次（线路太慢）"
            }
        }
        // v1.0.17 A：8 秒单冻触发加二次确认——距上次真实前进不少于 7 秒
        // 才触发（lastAdvanceAtMs 为 0 = 从未前进过，不拦；启动前有 started
        // 把关）。冻结 8 秒时上次前进至少也是 8 秒前，一般恒成立；这里是
        // 防冻结计时与前进记录不一致时的误触发。
        if (frozenMs >= SINGLE_FREEZE_TRIGGER_MS && !triggeredForFreeze
            && (lastAdvanceAtMs == 0L || nowMs - lastAdvanceAtMs >= 7_000L)
        ) {
            triggeredForFreeze = true
            return "播放位置 8 秒没有前进（线路太慢）"
        }
        return null
    }
}

/**
 * v1.0.56：播放中反复缓冲改自动换线（纯 Kotlin，不依赖 Android，可 JVM 单测）。
 *
 * 背景（用户 2026-12-09 23:54 真机报“播放中时不时转圈加载”）：转圈就是
 * 引擎报 buffering（分片供不上，位置冻住）。但三路已有的自动换线都够不着
 * 这种“反复缓冲”：
 * - 45 秒缓冲看门狗（PlayerScreen LaunchedEffect(buffering)）要求点播
 *   !playing 才换源；系统内核播中途缓冲时 playing 仍为真（BUFFERING_START/
 *   END 不改 playing 标志），中途缓冲永远够不着它——它只管起播缓冲。
 * - StallDetector 在 buffering 为真时暂停冻结计时（上限 45 秒）、位置一
 *   前进就清零；“缓冲→走几秒→再缓冲”永远攒不够 8 秒单冻 / 60 秒内 2 次。
 * - bufferingCount 只是日志计数（PlaySpeed 一行），从不参与换线判定。
 * 结果就是弱网下转圈一次次出现，却从不自动换线，只能等分片慢慢到。
 *
 * 规则（调用方在 onBuffering 的 false→true 跳变、且已出首帧时调一次）：
 * - 只计首帧后的缓冲，起播缓冲不算；
 * - 60 秒窗口内攒够 3 次进缓冲，consumeSwitchRequest() 返回一次 true，
 *   调用方（500ms 轮询，与 StallDetector 同条件）走 attemptSwitch 换线；
 * - 换集/换线/新地址时调用方调 reset() 重新计。
 */
class RebufferTracker(
    private val windowMs: Long = 60_000L,
    private val triggerCount: Int = 3,
) {
    private var count: Int = 0
    private var windowStarted: Boolean = false
    private var windowStartMs: Long = 0L
    private var switchPending: Boolean = false

    /** 换集/换线/新地址时清零（新地址重新计）。 */
    fun reset() {
        count = 0
        windowStarted = false
        windowStartMs = 0L
        switchPending = false
    }

    /** 一次进缓冲调一次（调用方只传首帧后的跳变）。 */
    fun onRebuffer(nowMs: Long) {
        // 注意：不能拿 windowStartMs == 0L 当“窗口未开”哨兵——nowMs 是
        // 单调时钟，0 是合法时间戳（单测第一拍就是 0），哨兵会撞时间戳、
        // 计数永远攒不够；窗口状态用单独的 boolean 记。
        if (!windowStarted || nowMs - windowStartMs > windowMs) {
            count = 1
            windowStarted = true
            windowStartMs = nowMs
        } else {
            count++
        }
        if (count >= triggerCount) switchPending = true
    }

    /** 轮询里消费一次换线请求（只返回一次；调用方换线后调 reset() 也行）。 */
    fun consumeSwitchRequest(): Boolean {
        if (!switchPending) return false
        switchPending = false
        return true
    }
}
