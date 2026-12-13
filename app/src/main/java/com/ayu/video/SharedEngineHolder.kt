package com.ayu.video

import android.util.Log
import java.util.Collections
import java.util.WeakHashMap

/**
 * v1.0.46：共享引擎持有者——内嵌（详情页/直播页小窗）与整页全屏播放器
 * 共用同一个解码器实例，竖屏内嵌 ⇄ 横屏全屏来回切都不重建引擎、不重新
 * 解析、不重新缓冲，位置精确到毫秒。
 *
 * 为什么要抽到 App 级（v1.0.45 没做、v1.0.46 必须做）：
 * - v1.0.45 的全屏交接是“同一地址 + 精确位置 + 同一套断点存档”，只重建
 *   解码器实例（约 1 秒重缓冲）；用户真机反馈切全屏重新加载，要求零重缓冲。
 * - 引擎所有权原来在 PlayerScreen 的 remember(playTarget, playerEpoch,
 *   useExoEngine) 里；内嵌销毁（进全屏）时 DisposableEffect(engine) 释放
 *   引擎，全屏只能新建。持有者把引擎实例的生命交给 key 决定：同一个
 *   EngineKey（地址 + Referer + 请求头 + 直播标志 + 内核选择）就复用同一
 *   个引擎；只有真正换目标（换集/换线路/换台/换源）才建新引擎。
 *
 * 互斥挂接（同一时间只有一个 PlayerScreen 拥有引擎）：
 * - acquire() 是唯一的取引擎入口：key 命中就复用并把回调重绑到当前
 *   composable（旧 composable 的 EngineCallbacks 指向已销毁的闭包，不能
 *   再收 onPlayingChanged）；key 不命中就新建。ownerCb 记当前拥有者，
 *   tryClaim() 只让拥有者（或无主时）挂接 TextureView / 收回调。
 * - 交接时序（Compose 先组合新屏、后销毁旧屏的 effect）：新屏 acquire
 *   先跑、旧屏 DisposableEffect 后跑，所以旧屏退出时不能无条件释放——
 *   decideEngineDisposal 只在引擎仍是 holder 的 active 时才按交接规则
 *   留；已被替换的引擎（换目标）直接释放。
 * - 全屏返回时 DetailScreen 的 remember(id) 已丢（内嵌状态不跨详情页
 *   卸载存活），所以 goFullscreen 时把 InlineRestore 写进持有者，详情页
 *   重挂时按它恢复内嵌（同一目标、同一引擎、原位置继续播）；直播页
 *   tab 常驻，inlineChannel 状态还在，只用 LiveRestore 同步全屏里换过的台。
 *
 * 释放时机（v1.0.27 use-after-free 的教训只许在真正离开播放时释放）：
 * - 内嵌退出（返回详情页/切 tab）且没武装交接 → 释放；
 * - 全屏退出且不是接管来的引擎、也没有待恢复的内嵌 → 释放；
 * - 换目标 key 时旧引擎由旧 composable 自己的 DisposableEffect 释放
 *   （holder 只摘引用、不抢释放，避免与存历史的顺序打架）；
 * - 断流重试 / 首帧超时重建（playerEpoch++ 但 key 不变）必须先调
 *   invalidate()，否则 acquire 会按 key 命中复用旧引擎、重试等于没做。
 *   v1.0.48 修 1b：仅 engineKind 翻转的重建（Exo 兜底三处）同样必须先调
 *   invalidate()——sameMedia 匹配后光靠 key 变化不再建新引擎。
 *
 * Surface（v1.0.27 闪退温床）：
 * - v1.0.51 B-01：detachTextureView() 已删（v1.0.50 起生产零调用；
 *   单视图 movableContentOf 挪动时纹理归 SharedVideoSurface 管，不再
 *   经引擎 detach）。attach 时先清掉旧视图上自己装的 listener
 *   （只清 === installedListener 的那一个，v1.0.29 的规则），旧视图
 *   销毁时的回调不再把新 surface 误清掉。
 * - 引擎回调重绑（rebindCallbacks）只换 EngineCallbacks 引用；
 *   SysEngine/ExoEngine 的监听器读的是 cb 字段本身，换引用即生效，
 *   不用重建监听器。
 *
 * 线程：调用方都在主线程（Compose + 500ms 轮询）；方法全部同步，
 * @Synchronized 防 IO 线程的 attemptSwitch 等路径并发进 acquire。
 */
data class EngineKey(
    val url: String,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
    val isLive: Boolean = false,
    // v1.0.75：内核选择从 useExo: Boolean 扩展成 EngineKind 两档
    //（SYSTEM/EXO）；sameMedia 仍只认媒体四项、忽略本字段。
    val engineKind: EngineKind = EngineKind.SYSTEM,
) {
    /**
     * v1.0.48 修 1b：同媒体判定——url/referer/headers/isLive 全等即同一路
     * 媒体，忽略 engineKind：直播探针落地会使内核翻转（无后缀地址探针未
     * 出结论时默认 Exo，PLAYABLE 后变系统内核），正在播的引擎内核就是
     * 真值，翻转不许逼重建；点播系统内核报错后 noteExoFallback +
     * playerEpoch++ 的窄窗口同理（见 NOTES §41 真因 1）。
     */
    fun sameMedia(other: EngineKey): Boolean =
        url == other.url && referer == other.referer && headers == other.headers && isLive == other.isLive
}

/**
 * v1.0.46：全屏返回时详情页恢复内嵌用的快照（goFullscreen 写、
 * DetailScreen 重挂时 takeInlineRestore 消费）。startMs 只是回退值——
 * 共享引擎复用成功时根本不走 load，位置以引擎实时位置为准；复用失败
 * （key 对不上）时才按它起播。
 */
data class InlineRestore(
    val videoId: String,
    val episode: Int,
    val url: String,
    val lineIdx: Int,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
    val startMs: Long = 0L,
)

/** v1.0.46：引擎退出时的处置（纯函数，可单测）。 */
enum class EngineDisposal { RETAIN, RELEASE }

/**
 * v1.0.47：引擎退出处置判定（纯函数，可单测）——只有引擎仍是持有者
 * 的 active 时才谈保留：已被替换的引擎（换目标 key）直接释放，不归
 * 交接管；active 时武装了交接 / 还有别的活 composable 在等这个引擎
 * / 有待恢复的内嵌快照对得上，三者任一成立就保留（不释放、不停解码器），
 * 否则释放。hasWaitingOwner 是即时判据（见 hasOtherOwner），不是粘性
 * 标志：处置方一旦是最后的拥有者，它就是 false，不会把一次复用永久
 * 记成“有人在等”（v1.0.46 的 currentTakeover 粘性 bug，bug 3 根因）。
 */
fun decideEngineDisposal(
    isActiveEngine: Boolean,
    handoverArmed: Boolean,
    hasWaitingOwner: Boolean,
    restorePending: Boolean,
): EngineDisposal =
    if (!isActiveEngine) EngineDisposal.RELEASE
    else if (handoverArmed || hasWaitingOwner || restorePending) EngineDisposal.RETAIN
    else EngineDisposal.RELEASE

/**
 * v1.0.101 播放器 P1-4：手动改内核/解码档是否要重建引擎（纯
 * 函数）——sameMedia 复用忽略 engineKind，改档翻转不 invalidate
 * 就被吞掉（切了 Exo/软解画面还是旧引擎）。任一档位变化即重建；
 * 首次组合（prev 为 null）不重建。
 */
internal fun shouldRebuildOnModeChange(
    prevDecodeMode: DecodeMode?,
    prevEngineMode: EngineMode?,
    decodeMode: DecodeMode,
    engineMode: EngineMode,
): Boolean = prevDecodeMode != null && prevEngineMode != null &&
    (prevDecodeMode != decodeMode || prevEngineMode != engineMode)

/** v1.0.46：心跳过期判定（纯函数，可单测）——拥有者没了的心跳才会过期。 */
fun isStaleHeartbeat(lastHeartbeatMs: Long, nowMs: Long, maxAgeMs: Long = 30_000L): Boolean =
    lastHeartbeatMs <= 0L || nowMs - lastHeartbeatMs > maxAgeMs

/** v1.0.46：交接武装是否对得上（纯函数，可单测）——只按地址 + 直播标志认。 */
fun handoverArmMatches(armedUrl: String, armedIsLive: Boolean, url: String, isLive: Boolean): Boolean =
    armedUrl.isNotEmpty() && armedUrl == url.trim() && armedIsLive == isLive

/** v1.0.46：共享引擎 acquire 的结果——engine 是复用还是新建，调用方按它决定是否跳过 load。 */
data class AcquireResult(val engine: PlayEngine, val reused: Boolean)

object SharedEngineHolder {
    /** v1.0.48 修 6：诊断日志 tag（acquire 复用/新建、复用分支判定处）。 */
    private const val TAG = "SharedEngineHolder"

    /**
     * v1.0.48 修 6：诊断日志统一走这里——JVM 单测里 android.util.Log
     * 未 mock，Log.d 调用即抛 RuntimeException（见 Audit47/48EngineTest
     * 失败），吞掉；真机上 Log.d 本身不抛，日志照常出。
     */
    private fun logd(msg: String) {
        try { Log.d(TAG, msg) } catch (_: Exception) {}
    }

    /** v1.0.46：心跳过期上限（毫秒）——拥有者没了超过这么久才算失联。 */
    const val STALE_HEARTBEAT_MS = 30_000L

    @Volatile
    private var activeEngine: PlayEngine? = null

    @Volatile
    private var activeKey: EngineKey? = null

    /** v1.0.46：当前拥有者（最后一次 acquire / tryClaim 成功的 composable 的回调）。 */
    @Volatile
    private var ownerCb: EngineCallbacks? = null

    /** v1.0.47：Exo 兜底名单（App 级，按地址记）——v1.0.46 是每个
     * PlayerScreen 实例的 remember，交接即丢，全屏重建系统内核全量重缓冲
     * （bug 2 的 S3）。口径与 EngineKey.url.trim() 一致。 */
    private val exoFallbackVodUrls: MutableSet<String> = mutableSetOf()
    private val exoFallbackLiveUrls: MutableSet<String> = mutableSetOf()

    /** v1.0.47：武装交接的记时——armHandover 的时刻，takeArmed 凭它过期。 */
    @Volatile
    private var armedAtMs: Long = 0L

    /** v1.0.47：看门狗计时起点——markLoaded 时记，随引擎走不随 composable 走。 */
    @Volatile
    private var loadStartMsValue: Long = 0L

    /** v1.0.46：拥有者上一次心跳的时刻（毫秒）——失联判定用它。 */
    @Volatile
    private var lastHeartbeatMs: Long = 0L

    /** v1.0.46：当前 active 引擎已 load 的目标地址（playTarget.url，净化前）。 */
    @Volatile
    private var loadedTargetUrl: String? = null

    /**
     * v1.0.117：每个引擎实际 load 过的影片+集身份。共享引擎位置只属于
     * 这个身份：新影片即使拿到同一引擎/同一地址，也不能复用旧位置，
     * 必须按自己的起播位置重新 load。WeakHashMap 让已释放引擎随 GC
     * 清掉；旧集引擎 dispose 存历史时仍能核对它自己的身份。
     */
    private val loadedIdentityByEngine: MutableMap<PlayEngine, Pair<String, Int>> =
        Collections.synchronizedMap(WeakHashMap())

    @Volatile
    private var armedUrl: String = ""

    @Volatile
    private var armedIsLive: Boolean = false

    @Volatile
    private var inlineRestore: InlineRestore? = null

    /** v1.0.46：直播恢复——全屏里换过台时记新频道地址，直播页可见时消费。 */
    @Volatile
    private var liveRestoreUrl: String = ""

    /**
     * v1052 part1 P2-05：直播断流重试状态按地址存在持有者层（App 级）——
     * 切屏重建 PlayerScreen 不再归零计数（退避梯子多跑一轮）；同一地址
     * 跨屏共用一份计数，换地址按新地址重计。条目上限 64，超了整表清掉
     * （计数是尽力而为的重试状态，丢了只多跑一轮退避）。
     */
    private val liveStallStates: MutableMap<String, LiveStallRetryState> = mutableMapOf()

    fun engineKeyFor(
        url: String,
        referer: String,
        headers: Map<String, String>,
        isLive: Boolean,
        engineKind: EngineKind,
    ): EngineKey = EngineKey(url.trim(), referer, headers, isLive, engineKind)

    /**
     * v1.0.48 修 6：新建引擎时新旧 key 的差异字段名（只记字段名，不记
     * 地址全文）——旧 key 为空即“无旧key”；字段全等但旧引擎已释放时
     * 写明原因（精确复用分支只认未释放的引擎）。
     */
    private fun keyDiffFields(old: EngineKey?, new: EngineKey): String {
        if (old == null) return "无旧key"
        val diffs = buildList {
            if (old.url != new.url) add("url")
            if (old.referer != new.referer) add("referer")
            if (old.headers != new.headers) add("headers")
            if (old.isLive != new.isLive) add("isLive")
            if (old.engineKind != new.engineKind) add("engineKind")
        }
        return if (diffs.isEmpty()) "相同key（旧引擎已释放）" else diffs.joinToString(",")
    }

    /**
     * v1.0.46：取引擎——key 命中且引擎没释放就复用（回调重绑到当前
     * composable，拥有者换人）；否则新建。新建前先清掉失联的旧 active
     * （心跳过期 30 秒、拥有者早没了的孤儿引擎，不让它一直占着解码器
     * 出声）。factory 只在新建时调一次。
     * v1.0.48 修 1b：精确 key 不中、但 sameMedia 命中（只 engineKind 翻转）
     * 时同样复用正在播的引擎并重绑回调，activeKey 记成新 key（内核以
     * 引擎实际为准，探针落地不许逼重建）。
     */
    @Synchronized
    fun acquire(key: EngineKey, cb: EngineCallbacks, factory: (EngineKey, EngineCallbacks) -> PlayEngine): AcquireResult {
        val cur = activeEngine
        val oldKey = activeKey
        if (cur != null && oldKey == key && !cur.isReleased()) {
            ownerCb = cb
            lastHeartbeatMs = System.currentTimeMillis()
            try { cur.rebindCallbacks(cb) } catch (_: Exception) {}
            // v1.0.48 修 6：复用时记 key 是否命中（精确命中）。
            logd("acquire 精确复用：${CrashLog.sanitizeUrlForLog(key.url)} engineKind=${key.engineKind}")
            return AcquireResult(cur, reused = true)
        }
        // v1.0.48 修 1b：同媒体复用——精确 key 不中、但媒体四项全等
        //（只 engineKind 翻转）时同样复用正在播的引擎，不新建、不重缓冲。
        if (cur != null && oldKey != null && oldKey.sameMedia(key) && !cur.isReleased()) {
            val oldKind = oldKey.engineKind
            activeKey = key
            ownerCb = cb
            lastHeartbeatMs = System.currentTimeMillis()
            try { cur.rebindCallbacks(cb) } catch (_: Exception) {}
            logd("acquire 同媒体复用（engineKind $oldKind→${key.engineKind}）：${CrashLog.sanitizeUrlForLog(key.url)}")
            return AcquireResult(cur, reused = true)
        }
        if (cur != null && oldKey != key && isStaleHeartbeat(lastHeartbeatMs, System.currentTimeMillis(), STALE_HEARTBEAT_MS)) {
            // 失联孤儿：拥有者早没了（既没人认领、也没心跳），在这里释放，
            // 不等它自己的 DisposableEffect（那个 effect 早就跑过了）。
            try { cur.release() } catch (_: Exception) {}
            if (activeEngine === cur) {
                activeEngine = null
                activeKey = null
                loadedTargetUrl = null
                // v1.0.47：旧引擎清掉时看门狗起点一并清零，否则新 load 的看门狗会按旧起点算剩余时间。
                loadStartMsValue = 0L
            }
        }
        // v1.0.48 修 6：新建时记新旧 key 哪一项不同（只记字段名）。
        logd("acquire 新建引擎：key 差异=[${keyDiffFields(oldKey, key)}] url=${CrashLog.sanitizeUrlForLog(key.url)}")
        val fresh = factory(key, cb)
        activeEngine = fresh
        activeKey = key
        ownerCb = cb
        lastHeartbeatMs = System.currentTimeMillis()
        loadedTargetUrl = null
        // v1.0.47：新建引擎尚未 load，看门狗起点清零（未记过按全额 45 秒计）。
        loadStartMsValue = 0L
        return AcquireResult(fresh, reused = false)
    }

    /** v1.0.46：当前 active 引擎是不是这一个（退出处置先问这一句）。 */
    fun isActive(engine: PlayEngine): Boolean = activeEngine === engine

    /**
     * v1.0.50：有没有未释放的 active 引擎——SharedVideoSurface 放掉保留
     * 的 SurfaceTexture 前问一句：有引擎还活着时绝不能放（它可能正往
     * 这个纹理上画，或马上要 set 回去）。
     */
    fun hasLiveActiveEngine(): Boolean {
        val cur = activeEngine
        return cur != null && !cur.isReleased()
    }

    /** v1.0.46：当前拥有者是不是这个 composable（看门狗/断流重试只许拥有者动手）。 */
    fun isOwner(engine: PlayEngine, cb: EngineCallbacks): Boolean =
        activeEngine === engine && ownerCb === cb

    /**
     * v1.0.47：还有别的活 composable 在等这个引擎吗——处置判据的即时
     * 版，替代 v1.0.46 粘性的 currentTakeover/isTakeover()：只有 active
     * 仍是这个引擎、且当前拥有者存在且不是本次处置方时才为真；处置方
     * 一旦是最后的拥有者即为 false，复用一次不会永久粘住（bug 3 根因）。
     */
    fun hasOtherOwner(engine: PlayEngine, cb: EngineCallbacks): Boolean =
        activeEngine === engine && ownerCb != null && ownerCb !== cb

    /**
     * v1.0.46：无主时认领——全屏退出释放拥有权后，内嵌的 500ms 轮询靠
     * 它重新挂接（回调重绑 + 拥有者换回内嵌）；有主且不是自己时返回
     * false，绝不从全屏手里抢 surface。
     */
    @Synchronized
    fun tryClaim(engine: PlayEngine, cb: EngineCallbacks): Boolean {
        if (activeEngine !== engine) return false
        val owner = ownerCb
        if (owner != null && owner !== cb) return false
        ownerCb = cb
        lastHeartbeatMs = System.currentTimeMillis()
        try { engine.rebindCallbacks(cb) } catch (_: Exception) {}
        return true
    }

    /** v1.0.46：交接退出时放拥有权——只清自己的，不清后来者的。
     * v1.0.47：同时把心跳置 0，让下一次 acquire 的失联清理立即生效
     * （孤儿兜底 R3 的一半；另一半见 releaseIfOrphaned）。 */
    @Synchronized
    fun releaseOwnership(engine: PlayEngine, cb: EngineCallbacks) {
        if (activeEngine === engine && ownerCb === cb) {
            ownerCb = null
            lastHeartbeatMs = 0L
        }
    }

    /**
     * v1.0.47：孤儿兜底（R3）——仅当 active 引擎还在、已无拥有者、
     * 且心跳已过期时释放它并清引用，返回 true；否则什么都不做返回
     * false。MainActivity 在 onStop 里调（带画中画守卫）。
     */
    @Synchronized
    fun releaseIfOrphaned(): Boolean {
        val cur = activeEngine ?: return false
        if (ownerCb != null) return false
        if (!isStaleHeartbeat(lastHeartbeatMs, System.currentTimeMillis(), STALE_HEARTBEAT_MS)) return false
        activeEngine = null
        activeKey = null
        ownerCb = null
        loadedTargetUrl = null
        try { cur.release() } catch (_: Exception) {}
        return true
    }

    /**
     * v1.0.47：Exo 兜底名单（App 级，bug 2 的 S3）——系统内核播失败过
     * 的地址记下来，交接后新 PlayerScreen 仍按它选 Exo 内核，不再
     * 重建系统内核全量重缓冲。按地址记，口径与 EngineKey.url.trim() 一致。
     */
    @Synchronized
    fun noteExoFallback(url: String, isLive: Boolean) {
        if (isLive) exoFallbackLiveUrls.add(url.trim()) else exoFallbackVodUrls.add(url.trim())
    }

    /** v1.0.47：只清这一个地址的 Exo 兜底记录（真正换地址时按地址清，不在交接时清）。 */
    @Synchronized
    fun clearExoFallback(url: String, isLive: Boolean) {
        if (isLive) exoFallbackLiveUrls.remove(url.trim()) else exoFallbackVodUrls.remove(url.trim())
    }

    /** v1.0.47：这个地址是不是已在 Exo 兜底名单里（needsExoEngine 读它）。 */
    @Synchronized
    fun isExoFallback(url: String, isLive: Boolean): Boolean =
        if (isLive) url.trim() in exoFallbackLiveUrls else url.trim() in exoFallbackVodUrls

    /** v1.0.46：500ms 轮询的心跳——拥有者活着的证据，失联判定用它。 */
    fun heartbeat(engine: PlayEngine) {
        if (activeEngine === engine) lastHeartbeatMs = System.currentTimeMillis()
    }

    /**
     * v1.0.46：同 key 重建前先摘 holder 引用——断流重试 / 首帧超时重建
     * （playerEpoch++ 但 key 不变）必须先调它，否则 acquire 按 key 命中
     * 复用旧引擎、重试等于没做。只摘引用、不释放引擎本体（本体由旧
     * composable 自己的 DisposableEffect 释放，那里先存历史再释放）。
     * v1.0.48 修 1b：仅 engineKind 翻转的重建（Exo 兜底三处）同样必须先调它——
     * sameMedia 匹配后光靠 key 变化不再建新引擎；匹配按 sameMedia（见下）。
     */
    @Synchronized
    fun invalidate(key: EngineKey) {
        // v1.0.48 修 1b：按 sameMedia 匹配清引用——engineKind 翻转后的 key
        // 否则清不掉旧引用，acquire 会复用已失效的旧引擎。
        if (activeKey == key || activeKey?.sameMedia(key) == true) {
            activeEngine = null
            activeKey = null
            ownerCb = null
            loadedTargetUrl = null
            // v1.0.47：旧 load 丢弃时看门狗起点清零，重建后按全额 45 秒计。
            loadStartMsValue = 0L
        }
    }

    /** v1.0.46：load 成功后记下目标地址——复用时靠它跳过净化 + load。
     * v1.0.47：同时记看门狗计时起点 loadStartMs（随引擎走，不随 composable 走）。 */
    fun markLoaded(
        engine: PlayEngine,
        targetUrl: String,
        videoId: String = "",
        episode: Int = 0,
    ) {
        if (activeEngine === engine) {
            loadedTargetUrl = targetUrl.trim()
            if (videoId.isNotEmpty()) loadedIdentityByEngine[engine] = videoId to episode
            loadStartMsValue = System.currentTimeMillis()
        }
    }

    /** v1.0.117：这个引擎实际 load 过的身份是不是这部片这一集。 */
    fun wasLoadedAs(engine: PlayEngine, videoId: String, episode: Int): Boolean =
        videoId.isNotEmpty() && loadedIdentityByEngine[engine] == (videoId to episode)

    /** v1.0.47：看门狗计时起点（markLoaded 的时刻毫秒）；未记过返回 0。 */
    fun loadStartMs(): Long = loadStartMsValue

    /** v1.0.46：这个引擎是不是已经 load 过这个目标地址（复用时跳过 load 的判定）。 */
    fun isLoadedWith(
        engine: PlayEngine,
        targetUrl: String,
        videoId: String = "",
        episode: Int = 0,
    ): Boolean =
        activeEngine === engine && loadedTargetUrl != null &&
            loadedTargetUrl == targetUrl.trim() &&
            (videoId.isEmpty() || wasLoadedAs(engine, videoId, episode))

    /** v1.0.46：武装交接——内嵌点全屏前调，内嵌退出时凭它保留引擎。
     * v1.0.47：同时记武装时刻，takeArmed 凭它过期。 */
    fun armHandover(url: String, isLive: Boolean) {
        armedUrl = url.trim()
        armedIsLive = isLive
        armedAtMs = System.currentTimeMillis()
    }

    /** v1.0.46：取武装并消费——对得上才返回 true，对不上不消费（不是自己的武装不动它）。
     * v1.0.47：武装超过 30 秒未消费视为过期，返回 false 且不消费。 */
    @Synchronized
    fun takeArmed(url: String, isLive: Boolean): Boolean {
        if (!handoverArmMatches(armedUrl, armedIsLive, url, isLive)) return false
        if (System.currentTimeMillis() - armedAtMs > 30_000L) return false
        armedUrl = ""
        return true
    }

    /**
     * v1052 part1 P2-05：直播断流重试状态按地址取——同一地址跨屏共用
     * 一份计数（切屏重建 PlayerScreen 不归零），换地址按新地址重计。
     */
    @Synchronized
    internal fun liveStallStateFor(url: String): LiveStallRetryState {
        if (liveStallStates.size > 64) liveStallStates.clear()
        return liveStallStates.getOrPut(url.trim()) { LiveStallRetryState() }
    }

    /** v1.0.46：全屏里换集/换线后刷新内嵌恢复快照（只写，不消费）。 */
    fun noteInlineRestore(restore: InlineRestore) {
        inlineRestore = restore
    }

    /** v1.0.46：详情页重挂时消费恢复快照——只认同一影片，不同片不认、不消费。 */
    @Synchronized
    fun takeInlineRestore(videoId: String): InlineRestore? {
        val r = inlineRestore
        if (r == null || r.videoId != videoId) return null
        inlineRestore = null
        return r
    }

    /** v1.0.49：详情页重挂时只看恢复快照、不消费——回程时内嵌未必立刻挂载
     * （详情未拉完时 epSel 被夹到 1），先消费会让全屏退出处置看不到待恢复
     * 快照而 RELEASE 引擎，详情拉完后内嵌只能建新引擎真重载（NOTES §42
     * 真因）。消费改到内嵌真正挂载时（挂载 effect 里 takeInlineRestore）。 */
    @Synchronized
    fun peekInlineRestore(videoId: String): InlineRestore? {
        val r = inlineRestore
        return if (r != null && r.videoId == videoId) r else null
    }

    /** v1.0.49：详情页离开时，若其 peek 到的恢复快照从未被内嵌认领（仍是
     * 同一对象），清掉它；引擎已无主且就是这部片的引擎时一并释放，避免无
     * 人认领的引擎在后台继续出声。已认领（挂载时消费过）或之后又写了新快照
     * （Detail→全屏）时持有者里的已不是同一对象，直接 no-op。返回 true
     * 表示清掉了快照。 */
    @Synchronized
    fun abandonInlineRestoreIfUnclaimed(peeked: InlineRestore?): Boolean {
        val cur = inlineRestore
        if (peeked == null || cur !== peeked) return false
        inlineRestore = null
        if (ownerCb == null) {
            val engine = activeEngine
            val urlOk = loadedTargetUrl == null || loadedTargetUrl == peeked.url.trim()
            if (engine != null && urlOk) {
                activeEngine = null
                activeKey = null
                ownerCb = null
                loadedTargetUrl = null
                loadStartMsValue = 0L
                try { engine.release() } catch (_: Exception) {}
            }
        }
        return true
    }

    /** v1.0.46：退出时清掉这部片的恢复快照（引擎都释放了，快照再留着就是自动播的祸根）。 */
    @Synchronized
    fun clearInlineRestore(videoId: String) {
        if (inlineRestore?.videoId == videoId) inlineRestore = null
    }

    /** v1.0.46：全屏退出时有没有待恢复的点播内嵌对得上这个引擎（保留判定用）。 */
    fun hasPendingInlineRestore(videoId: String, url: String): Boolean {
        val r = inlineRestore
        return r != null && r.videoId == videoId && r.url == url.trim()
    }

    /** v1.0.46：全屏里换台后记新频道地址（只写，不消费）。 */
    fun noteLiveRestore(url: String) {
        liveRestoreUrl = url.trim()
    }

    /** v1.0.46：直播页可见时消费换台恢复——没有返回 null。 */
    @Synchronized
    fun takeLiveRestore(): String? {
        val u = liveRestoreUrl
        if (u.isEmpty()) return null
        liveRestoreUrl = ""
        return u
    }

    /** v1.0.47：切走直播 tab 时丢弃待恢复的直播换台（与 clearInlineRestore 同款写法，
     * 只清 liveRestoreUrl；修 L4 粘滞——全屏返回后立刻切 tab 时 takeLiveRestore
     * 永远不跑，标志会永久粘住）。 */
    @Synchronized
    fun clearLiveRestore() {
        liveRestoreUrl = ""
    }

    /** v1.0.46：全屏退出时有没有待恢复的直播换台对得上这个地址（保留判定用）。 */
    fun hasPendingLiveRestore(url: String): Boolean =
        liveRestoreUrl.isNotEmpty() && liveRestoreUrl == url.trim()

    /**
     * v1.0.46：释放当前 active 引擎（详情页恢复快照失效时的兜底）——
     * 只动 holder 记的这一个，不动别的；释放后引用清掉。
     */
    @Synchronized
    fun releaseActiveEngine() {
        val cur = activeEngine
        activeEngine = null
        activeKey = null
        ownerCb = null
        loadedTargetUrl = null
        // v1.0.47：引擎释放时看门狗起点清零。
        loadStartMsValue = 0L
        if (cur != null) {
            try { cur.release() } catch (_: Exception) {}
        }
    }

    /** v1.0.46：引擎彻底退出时清掉 holder 引用（释放动作本身由调用方做）。 */
    @Synchronized
    fun clearActiveIf(engine: PlayEngine) {
        if (activeEngine === engine) {
            activeEngine = null
            activeKey = null
            ownerCb = null
            loadedTargetUrl = null
            // v1.0.47：引用清掉时看门狗起点一并清零。
            loadStartMsValue = 0L
        }
    }
}
