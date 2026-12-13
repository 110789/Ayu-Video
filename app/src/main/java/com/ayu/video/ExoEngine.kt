package com.ayu.video

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import android.util.Log
import android.view.Surface
import android.view.TextureView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.Timeline
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.DefaultAllocator
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.io.File

/**
 * v1.0.31 直播 FLV 内核：ExoPlayer（Media3 1.7.1），抄 FongMi/TV 的做法
 * （research_live_tv.md §1.1 已核实：FongMi 没有 Ijk、没有按后缀选内核；
 * Exo 侧是 OkHttpDataSource.Factory（同一套 OkHttp 客户端）+
 * DefaultMediaSourceFactory + 默认 DefaultExtractorsFactory，自带
 * FlvExtractor；直播 MediaItem 另有 live 配置）。
 *
 * 为什么换掉 Ijk（用户 2026-12-08 明确要求“不要再自己修这个 ijk 构建，
 * 直接抄成熟项目”）：
 * - jdpxiaoming 0.0.26 的 libijkwdzffmpeg.so 在 av_application_on_http_event+24
 *   死（ff_read 线程，跳到悬空的 func_on_app_event 指针）；1.0.30 的导出记录
 *   证实直接地址（live.php）也死，302 预解析修不了——回调在所有 HTTP 打开都死。
 * - 1.0.30 已证实的 App 侧缺陷（load() 每次 reset 销毁重建播放器）也修过，
 *   仍闪退。Ijk 依赖整包移除（9MB 的 libijkwdzffmpeg.so 不再进 APK）。
 * - 点播与 m3u8/mp4 直播默认仍走 SysEngine（系统 MediaPlayer）——用户
 *   2026-12-06 实测 Exo 点播在他手机上没用；v1.0.31 追加：点播系统内核
 *   失败（报错、或 45 秒无首帧）时自动切本引擎重播同一地址，只一次
 *   （isLive=false 时不设 LiveConfiguration；见 PlayerScreen 的
 *   vodExoFallbackUrls）。默认行为不变，能播的还是系统内核先播。
 *
 * 与 SysEngine 的对照关系：实现同一个 PlayEngine 接口，回调语义一一对应
 * （onPrepared/onError/onCompletion/onInfo/onBufferingUpdate/onVideoSizeChanged/
 * onFirstFrame），播放页不用分两套逻辑；位置型卡顿检测（StallDetector）与
 * 45 秒看门狗都在播放页同一套轮询里，不在这里另搞一套。
 *
 * 注意点：
 * - research_live_tv.md 写 FongMi 的直播 MediaItem 有 setProgressiveLiveEnabled(true)，
 *   但 Media3 1.7.1 的 MediaItem.Builder 里没有这个方法（javap 核实：只有
 *   setLiveConfiguration / setLiveTargetOffsetMs / setLiveMaxOffsetMs 等）——
 *   这里用 LiveConfiguration（target 5 秒、max 10 秒）把渐进式流标成直播，
 *   是 Media3 官方做法，不要再找 setProgressiveLiveEnabled。
 * - OkHttpDataSource 自带 302 跟随（OkHttp 默认跟 20 跳），播放前不用再
 *   Java 层预解析跳转（v1.0.30 的 resolveRedirects 已删）。
 * - 硬解/软解按设置走（v1.0.71 ⑦，见 DecodeModeSelector）：解码方式三档
 *   读 AppSettings.playDecodeMode；旧注释说“DefaultRenderersFactory
 *   默认开 decoder fallback”是错的——javap 核实 Media3 1.7.1 的
 *   enableDecoderFallback 字段构造时不初始化、默认 false（只试列表
 *   第一个解码器），所以本版在工厂上显式 setEnableDecoderFallback(true)，
 *   再由 DecodeModeSelector 按档过滤候选列表：自动档全列表（硬解初始化
 *   失败才回软解），硬解档只留硬件解码器、软解档只留软件解码器，回退
 *   永远走不出当档的列表，不会静默跨档。
 * - RTMP/RTSP：Exo 原生不支持（没有 rtsp/rtmp 扩展模块），load() 里直接报
 *   “该直播协议暂不支持”，诚实失败走同名重试；不要留 Ijk 当备胎。
 * - 证书：不信任全部证书（FongMi 列表拉取那套做法不搬到播放器上）；域名不符
 *   的站走探针的 http 回退，不在播放层降级。
 * - 回调线程：ExoPlayer 在创建线程（主线程）的 Looper 上回调，与 MediaPlayer
 *   一致，回调里直接改 Compose 状态是安全的。
 *
 * v1.0.33：播放器单例化（ExoPlayerHolder）——以前每 engine 一个新
 * ExoPlayer（播放页按 playTarget 重建），换台/换集就丢一次解码器
 * 预热与缓冲；现在进程级唯一播放器 + 预加载器 + 磁盘缓存，换集只换
 * MediaSource。ExoEngine 改成 holder 外壳（构造签名不变，播放页不用改），
 * release() 只清自己的 surface/监听，不释放播放器/预加载器/缓存。
 * 新增（抄 FongMi/TV §3 做法，javap 核实过 1.7.1 API 才写）：
 * - 下一集预加载：DefaultPreloadManager，目标状态“已加载 10 秒”
 *   （STAGE_LOADED_FOR_DURATION_MS, 10_000），只点播、只预加载一集；
 * - 解码器预热：DefaultRenderersFactory.experimentalSetEnableMediaCodecVideoRendererPrewarming(true)；
 * - 磁盘缓存：SimpleCache（cacheDir/exo_cache，40MB LRU；与 http_cache 10MB 合计解析缓存上限 50MB，超限自动删旧），只点播
 *   VOD 走缓存——直播不走（直播 m3u8 列表缓存了会拿旧节目单，断流）；
 * - HLS 请求头直注：每集请求头随 MediaItem 的 RequestMetadata extras
 *   走（referer + headers JSON），工厂在 createMediaSource(item) 里读
 *   extras 现建 OkHttpDataSource，不再经本地代理绕一圈；LocalProxy
 *   的 /s/<id> 地址由工厂在同一处解回原始地址 + 会话头（见
 *   HeaderAwareMediaSourceFactory），播放与预加载走同一条路；
 * - 缓冲参数：v1.0.72 S8 起按直播/点播分流（SplitLoadControl，见下）——
 *   直播档 2s/8s/1s/2s（降起播延迟）、点播档 15s/50s/1s/5s。旧注释
 *   称旧值“50000/50000/1000/5000 即 Media3 默认值 ×1.0”是错的：
 *   javap 核实 Media3 1.7.1 的实际默认值是 50000/50000/1000/2000
 *   （DEFAULT_MIN/MAX_BUFFER_MS=50000、DEFAULT_BUFFER_FOR_PLAYBACK_MS
 *   =1000、DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS=2000）——
 *   旧值只有前三项等于默认，afterRebuffer 5000 是默认值的 2.5 倍；
 *   调研报告里“默认 min 15 秒”的说法也不对（那是更老 ExoPlayer 的
 *   数，1.7.1 的 min 就是 50 秒），点播档 min 15 秒是主动降、不是
 *   “降回默认”。另：1.7.1 的 DefaultLoadControl.Builder 只有
 *   setBufferDurationsMs，没有 1.8+ 的
 *   setBufferDurationsMsForStreaming/ForLocalPlayback（javap 核实），
 *   分流不走那两个方法，走 SplitLoadControl 的委托（见下）。
 * 不做的两项（javap 核实 1.7.1 无公开入口）：setEnableSurfaceControlFrameRetention、
 * MatroskaExtractor flag。
 */
/**
 * v1.0.72 S8：Exo 缓冲按直播/点播分流。
 *
 * 为什么不用 setBufferDurationsMsForStreaming/ForLocalPlayback：
 * 本工程 Media3 1.7.1 的 DefaultLoadControl.Builder 只有
 * setBufferDurationsMs（javap 核实），那两个分开设的方法是 1.8+
 * 才有的；升 Media3 不在本版范围（全量回归太大）。且播放器是进程
 * 单例、LoadControl 建后不能换，重建播放器分流又会丢解码器预热与
 * 预加载——所以不走“换 LoadControl”，走一个委托 LoadControl。
 *
 * 做法：包两份 DefaultLoadControl（直播档 / 点播档），每次决策按
 * LoadControl.Parameters.targetLiveOffsetUs 是否设置分流——直播已
 * 设（Media3 给直播算 target live offset）、点播是 C.TIME_UNSET。
 * 两份共用一个 DefaultAllocator（setAllocator 同一个实例），渲染器
 * 只在建播放器时取一次分配器，两档共用才不会各算各的账；两档的
 * shouldContinueLoading 读同一份已分配字节数，目标字节数由各自
 * onTracksSelected 按同一批轨算出、值相同，不打架。
 * onPrepared/onTracksSelected/onStopped/onReleased 两档都调（各自
 * 记目标字节与加载状态）；shouldContinuePreloading 只走点播档
 * （预加载只点播，直播不预加载）；back buffer 两档都是默认 0，
 * 取点播档的值。getAllocator() 恒返回共用分配器。
 * 与 v1.0.56 RebufferTracker 的联动：Tracker 只数 onBuffering
 * false→true 的跳变（PlayerScreen 轮询消费），LoadControl 只改
 * “缓冲到多少才起播/继续加载”的阈值，不改 onBuffering 事件本身
 * 的语义——60 秒内 3 次缓冲换线的门一分不少，阈值变了只会让事件
 * 来得更早或更晚，不会丢事件。见 Fix72NetworkTest 的分流断言。
 */
internal data class ExoBufferProfile(
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
)

/** v1.0.72 S8 直播档：小缓冲降起播延迟与直播延迟（调研报告 §②-4 S8 的数）。 */
internal val LIVE_BUFFER_PROFILE = ExoBufferProfile(2_000, 8_000, 1_000, 2_000)

/**
 * v1.0.72 S8 点播档：minBuffer 由旧 50 秒降到 15 秒（旧值要求先攒
 * 50 秒缓冲才算“健康”，弱网下与 1 秒起播门槛打架），max 50 秒、
 * 起播 1 秒、重缓冲后 5 秒不变。
 */
internal val VOD_BUFFER_PROFILE = ExoBufferProfile(15_000, 50_000, 1_000, 5_000)

/** v1.0.72 S8：按直播/点播取缓冲档（纯函数，可单测）。 */
internal fun exoBufferProfile(isLive: Boolean): ExoBufferProfile =
    if (isLive) LIVE_BUFFER_PROFILE else VOD_BUFFER_PROFILE

/** v1.0.72 S8：这次决策是不是直播（纯函数，可单测）。 */
internal fun isLiveTargetOffset(targetLiveOffsetUs: Long): Boolean =
    targetLiveOffsetUs != C.TIME_UNSET

/** v1.0.72 S8：按直播/点播分流的 LoadControl（见上）。 */
internal class SplitLoadControl(
    private val live: DefaultLoadControl,
    private val vod: DefaultLoadControl,
    private val sharedAllocator: Allocator,
) : LoadControl {
    private fun controlFor(params: LoadControl.Parameters): DefaultLoadControl =
        if (isLiveTargetOffset(params.targetLiveOffsetUs)) live else vod

    override fun getAllocator(): Allocator = sharedAllocator

    override fun shouldContinueLoading(params: LoadControl.Parameters): Boolean =
        controlFor(params).shouldContinueLoading(params)

    override fun shouldStartPlayback(params: LoadControl.Parameters): Boolean =
        controlFor(params).shouldStartPlayback(params)

    override fun shouldContinuePreloading(
        timeline: Timeline,
        periodId: MediaPeriodId,
        bufferedDurationUs: Long,
    ): Boolean = vod.shouldContinuePreloading(timeline, periodId, bufferedDurationUs)

    override fun onPrepared(playerId: PlayerId) {
        live.onPrepared(playerId)
        vod.onPrepared(playerId)
    }

    override fun onTracksSelected(
        params: LoadControl.Parameters,
        trackGroupArray: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>,
    ) {
        live.onTracksSelected(params, trackGroupArray, trackSelections)
        vod.onTracksSelected(params, trackGroupArray, trackSelections)
    }

    override fun onStopped(playerId: PlayerId) {
        live.onStopped(playerId)
        vod.onStopped(playerId)
    }

    override fun onReleased(playerId: PlayerId) {
        live.onReleased(playerId)
        vod.onReleased(playerId)
    }

    override fun getBackBufferDurationUs(playerId: PlayerId): Long =
        vod.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean =
        vod.retainBackBufferFromKeyframe(playerId)
}

object ExoPlayerHolder {
    private const val PRELOAD_DURATION_MS = 10_000L
    // v1.0.119：解析缓存上限 50MB = exo_cache 40MB + http_cache 10MB
    // （AppHttp.HTTP_CACHE_MAX_BYTES），两边都 LRU 超限自动删旧。
    internal const val CACHE_MAX_BYTES = 40L * 1024 * 1024

    @Volatile
    private var player: ExoPlayer? = null

    @Volatile
    private var preloadManager: DefaultPreloadManager? = null

    private var mediaSourceFactory: MediaSource.Factory? = null
    private var cache: Cache? = null

    /** 当前持有播放器的引擎（同一时间只有一个；换台/换集时换人）。 */
    @Volatile
    private var currentEngine: ExoEngine? = null

    /**
     * v1.0.71 ⑦：最近一次初始化的视频解码器名（AnalyticsListener 记，
     * 如 OMX.qcom.video.decoder.avc 是硬解、OMX.google.h264.decoder
     * 是软解）——三档可区分、可验证的诊断；系统内核（MediaPlayer）
     * 不暴露解码器名，这里只记 Exo 的。未初始化过时 null。
     */
    @Volatile
    var lastVideoDecoderName: String? = null
        private set

    /**
     * v1.0.71 ⑦：解码器渲染工厂（播放器与预加载器共用同一份参数，
     * 两处不再各写一份，防漂移）——
     * - 解码器选择走 DecodeModeSelector（每次解码器初始化时现读
     *   AppSettings.playDecodeMode，见下）；
     * - 回退开关显式开：Media3 1.7.1 的 enableDecoderFallback 默认
     *   false（javap 核实：构造不初始化该字段），不开则 Exo 只试列表
     *   第一个解码器、自动档硬解失败也不会回软解；开了回退也只能在
     *   DecodeModeSelector 过滤后的当档列表里走，不会静默跨档。
     */
    private fun newRenderersFactory(appCtx: Context): DefaultRenderersFactory =
        DefaultRenderersFactory(appCtx)
            .setMediaCodecSelector(DecodeModeSelector)
            .setEnableDecoderFallback(true)
            .experimentalSetEnableMediaCodecVideoRendererPrewarming(true)

    /**
     * v1052 part7 P2-11：Exo 磁盘缓存记账大小——Cache.cacheSpace 是 SimpleCache
     * 自身维护的已用字节数，不走目录 walk；缓存未建时 0。磁盘限额 40MB（v1.0.119 解析合计 50MB）。
     */
    @Synchronized
    fun cacheSizeBytes(): Long = try { cache?.cacheSpace ?: 0L } catch (_: Exception) { 0L }

    /**
     * v1.0.72 S8：建分流 LoadControl（见文件头的 SplitLoadControl 注释）。
     * 两份 DefaultLoadControl 共用一个 DefaultAllocator（与 Builder
     * 默认的 new DefaultAllocator(true, 64*1024) 同参数）；直播档
     * 2s/8s/1s/2s、点播档 15s/50s/1s/5s。播放器与预加载器在 ensure()
     * 里共用同一个实例（与旧的单 DefaultLoadControl 同结构）；
     * newPreloadManager() 重建时另建一份（与旧结构一致）。
     */
    internal fun newSplitLoadControl(): LoadControl {
        val allocator = DefaultAllocator(true, 64 * 1024)
        fun build(profile: ExoBufferProfile): DefaultLoadControl =
            DefaultLoadControl.Builder()
                .setAllocator(allocator)
                .setBufferDurationsMs(
                    profile.minBufferMs,
                    profile.maxBufferMs,
                    profile.bufferForPlaybackMs,
                    profile.bufferForPlaybackAfterRebufferMs,
                )
                .build()
        return SplitLoadControl(build(LIVE_BUFFER_PROFILE), build(VOD_BUFFER_PROFILE), allocator)
    }

    /** 进程级唯一播放器（第一次建，之后复用；失败抛给调用方，不静默吞）。
     * v1.0.47：releaseIfIdle() 关过缓存后，player 还在、cache 已空，
     * 这里把缓存与工厂重建回来，磁盘缓存只停一轮。
     * v1052 part1 P1-06：releaseIfIdle() 同时把 preloadManager 置空，
     * 这里一并重建回来——否则下一集预加载永久静默失效（preloadNext 里
     * preloadManager 为空直接 return），直到进程重启。 */
    @Synchronized
    fun ensure(ctx: Context): ExoPlayer {
        val appCtx = ctx.applicationContext
        player?.let { existing ->
            if (cache == null) {
                cache = try {
                    SimpleCache(
                        File(ctx.applicationContext.cacheDir, "exo_cache"),
                        LeastRecentlyUsedCacheEvictor(CACHE_MAX_BYTES),
                    )
                } catch (_: Exception) {
                    null
                }
                mediaSourceFactory = HeaderAwareMediaSourceFactory(cache)
            }
            // v1052 part1 P1-06：releaseIfIdle() 关过缓存后 preloadManager
            // 已置空，这里重建回来（新建分支的共享 loadControl / renderersFactory
            // 不动；重建分支各建一份，参数与新建分支一致）。
            if (preloadManager == null) preloadManager = newPreloadManager(appCtx, mediaSourceFactory())
            return existing
        }
        cache = try {
            SimpleCache(
                File(appCtx.cacheDir, "exo_cache"),
                LeastRecentlyUsedCacheEvictor(CACHE_MAX_BYTES),
            )
        } catch (e: Exception) {
            // 缓存建不出来（目录被锁/损坏）就不要缓存——播放照常，
            // 只是下一集预加载与断点续播不再走磁盘。
            try { Log.d("ExoPlayerHolder", "cache unavailable, no disk cache: ${e.message}") } catch (_: Exception) {}
            null
        }
        val factory = HeaderAwareMediaSourceFactory(cache)
        mediaSourceFactory = factory
        // v1.0.72 S8：缓冲按直播/点播分流（SplitLoadControl，直播档
        // 2s/8s/1s/2s、点播档 15s/50s/1s/5s）；旧的固定
        // setBufferDurationsMs(50000, 50000, 1000, 5000) 已删。
        val loadControl = newSplitLoadControl()
        val renderersFactory = newRenderersFactory(appCtx)
        // v1.0.40：实测网速——自建 DefaultBandwidthMeter（默认参数，与
        // Builder 内置的默认表行为一致，不影响自适应选轨），每次采样把
        // 实测字节数喂进 PlaybackSpeedMeter；不用 bitrateEstimate——
        // 没采到样之前它返回的是初始估计值（约 1Mbps），没下载也显示
        // 有速度，会误导。
        val bandwidthMeter = DefaultBandwidthMeter.Builder(appCtx).build()
        bandwidthMeter.addEventListener(
            Handler(Looper.getMainLooper()),
            object : BandwidthMeter.EventListener {
                override fun onBandwidthSample(
                    elapsedMs: Int,
                    bytesTransferred: Long,
                    bitrateEstimate: Long,
                ) {
                    if (bytesTransferred > 0) PlaybackSpeedMeter.addBytes(bytesTransferred)
                }
            },
        )
        val p = ExoPlayer.Builder(appCtx)
            .setMediaSourceFactory(factory)
            .setLoadControl(loadControl)
            .setRenderersFactory(renderersFactory)
            .setBandwidthMeter(bandwidthMeter)
            .build()
        // v1.0.71 ⑦：实际解码器诊断——播放器是进程单例，监听只在这里
        // 装一次：每次解码器初始化都记一条 logcat（视频/音频各记名，
        // 名里能分出硬解还是软解）并记到 lastVideoDecoderName。只重写
        // 3 参数的 on*DecoderInitialized：DefaultAnalyticsCollector
        // 的分发会同时调 3 参数与 4 参数两个重载（javap 核实），两个
        // 都重写会记两遍。
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializationDurationMs: Long,
            ) {
                lastVideoDecoderName = decoderName
                try { Log.d("ExoEngine", "video decoder initialized: $decoderName") } catch (_: Exception) {}
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializationDurationMs: Long,
            ) {
                try { Log.d("ExoEngine", "audio decoder initialized: $decoderName") } catch (_: Exception) {}
            }
        })
        val pm = DefaultPreloadManager.Builder(
            appCtx,
            TargetPreloadStatusControl<Int> {
                DefaultPreloadManager.Status(
                    DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                    PRELOAD_DURATION_MS,
                )
            },
        )
            .setMediaSourceFactory(factory)
            .setLoadControl(loadControl)
            .setRenderersFactory(renderersFactory)
            .build()
        player = p
        preloadManager = pm
        try { Log.d("ExoPlayerHolder", "created (cache=${cache != null})") } catch (_: Exception) {}
        return p
    }

    fun mediaSourceFactory(): MediaSource.Factory =
        mediaSourceFactory ?: DefaultMediaSourceFactory(OkHttpDataSource.Factory(LiveHttpClient))

    /**
     * v1052 part1 P1-06：建预加载器——releaseIfIdle() 后重建分支用；与播放器
     * 共用同一个 mediaSourceFactory，loadControl 与 renderersFactory 各建
     * 一份（参数与新建分支一致，预加载器独立预载，不与播放器共享缓冲状态）。
     * 新建分支继续沿用原来的共享实例，不动。
     */
    private fun newPreloadManager(appCtx: Context, factory: MediaSource.Factory): DefaultPreloadManager =
        DefaultPreloadManager.Builder(
            appCtx,
            TargetPreloadStatusControl<Int> {
                DefaultPreloadManager.Status(
                    DefaultPreloadManager.Status.STAGE_LOADED_FOR_DURATION_MS,
                    PRELOAD_DURATION_MS,
                )
            },
        )
            .setMediaSourceFactory(factory)
            // v1.0.72 S8：预加载器也走分流 LoadControl（与播放器各建一份，
            // 与旧结构一致；预加载只点播，shouldContinuePreloading 走点播档）。
            .setLoadControl(newSplitLoadControl())
            .setRenderersFactory(newRenderersFactory(appCtx))
            .build()

    /** v1052 part7 P2-04：后台预热——首次建播放器的 SimpleCache 扫盘 +
     * 解码器预热不要堵在播放链路上。PlayerScreen 组合时在 LaunchedEffect
     * 里调一次；进程内只跑一次，失败静默（ensure 主线程调仍兜底）。
     * 后台线程调 ensure：Media3 内部无 Looper 时回退主线程 Handler，
     * 失败（极少数机型）也不影响后续主线程 ensure。 */
    @Volatile
    private var prewarmStarted = false

    @Synchronized
    fun prewarm(ctx: Context) {
        if (prewarmStarted) return
        prewarmStarted = true
        val appCtx = ctx.applicationContext
        Thread({ try { ensure(appCtx) } catch (_: Exception) {} }, "exo-prewarm").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * v1.0.47：空闲时释放（P2-12/L10）——只有当前没有引擎持有播放器
     * （currentEngine == null，即全部 PlayerScreen 都退出了）时才动手，
     * 否则返回 false：停播 + 清预加载 + 关磁盘缓存；播放器单例本身不
     * 释放（ExoEngine 仍持有它的引用，下次开播直接复用）。
     * 清理入口经 javap 核实（Media3 1.7.1）：
     * BasePreloadManager.reset()/release()、SimpleCache.release() 均为
     * 公开方法。关掉缓存后 mediaSourceFactory 重建成无缓存版；下次
     * ensure() 会重建缓存与工厂（见 ensure），磁盘缓存只停一轮。
     */
    @Synchronized
    fun releaseIfIdle(): Boolean {
        if (currentEngine != null) return false
        val p = player ?: return false
        try { p.playWhenReady = false } catch (_: Exception) {}
        try { p.stop() } catch (_: Exception) {}
        // v1052 part1 P1-06：reset 掉的 manager 绝不能再用——置空，
        // 下次 ensure() 重建回来（不置空时 preloadNext/preloadedSource
        // 拿着已 reset 的 manager 静默失败，下一集预加载永久失效）。
        try { preloadManager?.reset() } catch (_: Exception) {}
        preloadManager = null
        try { cache?.release() } catch (_: Exception) {}
        cache = null
        mediaSourceFactory = HeaderAwareMediaSourceFactory(null)
        return true
    }
    @Synchronized
    fun register(engine: ExoEngine) {
        val prev = currentEngine
        if (prev != null && prev !== engine) prev.detachListener()
        currentEngine = engine
    }

    @Synchronized
    fun unregister(engine: ExoEngine) {
        if (currentEngine === engine) currentEngine = null
    }

    fun isCurrent(engine: ExoEngine): Boolean = currentEngine === engine

    /**
     * 下一集预加载（只点播调）：把 item 交给预加载器 + invalidate，
     * 目标是“已加载 10 秒”；只留一集——manager 按 ranking 只续载最新
     * 一集，旧的自然停。
     * v1.0.43 P2-0：lastPreloadedMediaId / clearPreloaded 已删（只写
     * tracker、从不真正清理 manager 里的旧源，留着是假清理）。
     * 静默失败（播放器还没建好时直接返回，不挡播放）。
     */
    fun preloadNext(item: MediaItem) {
        val pm = preloadManager ?: return
        try {
            pm.add(item, 0)
            pm.invalidate()
        } catch (_: Exception) {
        }
    }

    /** 播放时消费预加载：有预加载好的源就用它，没有返回 null（调用方现建）。 */
    fun preloadedSource(item: MediaItem): MediaSource? {
        return try {
            preloadManager?.getMediaSource(item)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * v1.0.33：每集请求头随 MediaItem 走的 MediaSource.Factory——
 * createMediaSource(item) 里读 item.requestMetadata.extras（referer +
 * headers JSON + is_live），现建 OkHttpDataSource +（VOD 时）磁盘缓存，
 * 再交给 DefaultMediaSourceFactory 建源；播放器与预加载器共用同一个
 * 工厂，两条路的请求头与缓存行为一致。
 *
 * LocalProxy 解包也在这一处（唯一一处）：item 的 uri 是 /s/<id> 形时
 * 解回原始地址 + 会话头（只认严格形；M3u8Purify 自己的本机服务地址
 * 解不开、也不许解，返回 null 就走原地址）。解包后建源用的 item 是
 * 改写了 uri 的同一 item（mediaId 不变，预加载的命中判定不受影响）。
 */
/**
 * v1.0.101：Exo 请求头按 host 作用域过滤（纯函数，可单测）——
 * 请求 host 与清单 host 相同：保留全部头，缺 Authorization 时补
 * 清单 userinfo 的 Basic；跨 host：剥 Cookie/Authorization，
 * Referer/Origin/UA 保留（防盗链分片靠它们）。
 */
internal fun exoHeadersForHost(
    headers: Map<String, String>,
    manifestUrl: String,
    requestUrl: String,
): Map<String, String> {
    val manifestHost = LocalProxy.hostOf(manifestUrl)
    val requestHost = LocalProxy.hostOf(requestUrl)
    return if (manifestHost != null && requestHost != null &&
        manifestHost.equals(requestHost, ignoreCase = true)
    ) {
        AppHttp.withUserInfoAuth(headers, manifestUrl)
    } else {
        headers.filterKeys {
            !it.equals("Cookie", ignoreCase = true) &&
                !it.equals("Authorization", ignoreCase = true)
        }
    }
}

/** 按清单 host 动态加/剥凭据头的客户端（派生共享单例，连接池共用）。 */
private fun hostScopedClient(manifestUrl: String): OkHttpClient =
    LiveHttpClient.newBuilder()
        .addInterceptor { chain ->
            val req = chain.request()
            val current = req.headers.toMultimap().mapValues { it.value.joinToString(", ") }
            val scoped = exoHeadersForHost(current, manifestUrl, req.url.toString())
            val builder = req.newBuilder()
            // 先摘掉可能泄漏的凭据头，再按作用域结果补回。
            builder.removeHeader("Cookie")
            builder.removeHeader("Authorization")
            MacCms.headerOf(scoped, "Cookie")?.let { builder.header("Cookie", it) }
            MacCms.headerOf(scoped, "Authorization")?.let {
                builder.header("Authorization", it)
            }
            chain.proceed(builder.build())
        }
        .build()

private class HeaderAwareMediaSourceFactory(
    private val cache: Cache?,
) : MediaSource.Factory {
    private val delegate = DefaultMediaSourceFactory(OkHttpDataSource.Factory(LiveHttpClient))

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val extras = mediaItem.requestMetadata.extras
        val uri = mediaItem.localConfiguration?.uri?.toString().orEmpty()
        // LocalProxy /s/<id> 解包（只认严格形；解不开走原地址）。
        val unpacked = if (uri.isNotEmpty()) LocalProxy.sessionFor(uri) else null
        val realUrl = unpacked?.first ?: uri
        val headers = if (unpacked != null) {
            val sessionHeaders = unpacked.second
            exoRequestHeaders(
                sessionHeaders["Referer"] ?: "",
                sessionHeaders.filterKeys { it != "Referer" },
            )
        } else {
            exoRequestHeaders(
                extras?.getString("referer", "") ?: "",
                headersFromExtrasJson(extras?.getString("headers_json", "") ?: ""),
            )
        }
        val isLive = extras?.getBoolean("is_live", false) ?: false
        // v1.0.47 P1-1：重定向守卫标记随默认请求头走——起始地址是本机/
        // 内网（净化服务地址）时 "local"，公网时 "remote"；网络拦截器
        // 按它决定跟随跳是否允许本机/内网目标。标记头会发到源站，无害
        // （源站忽略未知头），跟随跳要靠它继承，不能在拦截器里去掉。
        // v1.0.89：播放地址带账号密码（userinfo）时把 Basic 种进默认
        // 请求头——清单与分片都带（分片相对地址不带 userinfo，靠拦截器
        // 逐请求生成覆盖不到）；已有 Authorization 时不覆盖。
        // v1.0.101：userinfo Basic 不再种进默认请求头——默认头会
        // 发给全部 host，跨 CDN 分片就把账密泄漏过去。改拦截器按
        // host 动态加：同 host 加 Basic，跨 host 剥
        // Cookie/Authorization（Referer/Origin/UA 保留）。
        val guardedHeaders = headers + (
            AppHttp.REDIRECT_GUARD_HEADER to
                if (!PageParser.validRemoteUrl(realUrl)) "local" else "remote"
            )
        val upstream = OkHttpDataSource.Factory(hostScopedClient(realUrl))
            .setDefaultRequestProperties(guardedHeaders)
        val dsFactory: DataSource.Factory = if (!isLive && cache != null) {
            // VOD 才走磁盘缓存：直播 m3u8 列表缓存了会拿旧节目单。
            CacheDataSource.Factory()
                .setCache(cache)
                .setUpstreamDataSourceFactory(upstream)
                .setCacheReadDataSourceFactory(FileDataSource.Factory())
                .setCacheWriteDataSinkFactory(CacheDataSink.Factory().setCache(cache))
        } else {
            upstream
        }
        val realItem = if (realUrl.isNotEmpty() && realUrl != uri) {
            mediaItem.buildUpon().setUri(realUrl).build()
        } else {
            mediaItem
        }
        val hinted = if (MacCms.HlsHints.has(realUrl) || MacCms.HlsHints.has(uri)) {
            realItem.buildUpon().setMimeType(MimeTypes.APPLICATION_M3U8).build()
        } else {
            realItem
        }
        return DefaultMediaSourceFactory(dsFactory).createMediaSource(hinted)
    }

    override fun getSupportedTypes(): IntArray = delegate.supportedTypes

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory {
        delegate.setDrmSessionManagerProvider(provider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory {
        delegate.setLoadErrorHandlingPolicy(policy)
        return this
    }
}

/** extras 里的 headers JSON 解回 map（纯函数，可单测；坏 JSON 返回空 map）。 */
fun headersFromExtrasJson(json: String): Map<String, String> {
    if (json.isBlank()) return emptyMap()
    return try {
        val obj = JSONObject(json)
        buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k, "")
                if (v.isNotEmpty()) put(k, v)
            }
        }
    } catch (_: Exception) {
        emptyMap()
    }
}

/**
 * v1.0.33：按（地址，Referer，请求头，是否直播）建 MediaItem（纯函数，
 * 可单测）——mediaId 恒等于地址（预加载命中靠它）；请求头随
 * RequestMetadata extras 走（工厂在 createMediaSource 里读）；直播
 * 才设 LiveConfiguration（target 5 秒、max 10 秒），点播不设。
 */
fun buildExoMediaItem(url: String, referer: String, headers: Map<String, String>, isLive: Boolean): MediaItem {
    val extras = Bundle().apply {
        putString("referer", referer)
        putString("headers_json", JSONObject(headers).toString())
        putBoolean("is_live", isLive)
    }
    // v1.0.43 P2-22：mediaId 混入 Referer/headers 摘要——同一地址换
    // Referer/Cookie 时不再被当成同一条目复用旧的缓存/配置。
    val mediaId = "$url#${stableHash16(referer + "\n" + JSONObject(headers).toString())}"
    val builder = MediaItem.Builder()
        .setUri(url)
        .setMediaId(mediaId)
        .setRequestMetadata(MediaItem.RequestMetadata.Builder().setExtras(extras).build())
    if (isLive) {
        builder.setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(5_000)
                .setMaxOffsetMs(10_000)
                .build(),
        )
    }
    return builder.build()
}

class ExoEngine(
    private val ctx: Context,
    private val referer: String,
    // v1.0.46：cb 改 var——共享引擎换拥有者时 rebindCallbacks 换引用
    //（同 SysEngine，监听器读的是这个字段本身）。
    private var cb: EngineCallbacks,
    private val extraHeaders: Map<String, String> = emptyMap(),
    // v1.0.31：点播兜底也用本引擎时传 false——点播不设 LiveConfiguration
    //（直播窗口才用的 target/max offset，点播设了无意义）；默认 true。
    private val isLive: Boolean = true,
) : PlayEngine {
    // v1.0.71 ⑧：直播的解码器选择不受解码档限制——选择器是单例、读不到
    // isLive，构造时按本引擎的 isLive 写标志（直播关过滤、点播开过滤）；
    // 解码器初始化总是在构造之后（load() 时），标志一定先写好。同一时间
    // 只有一个引擎在播，标志不会被另一个引擎抢写；点播预加载只在点播
    // 播放时发生，那时标志是点播值。见 effectiveDecodeMode 与
    // DecodeModeSelector.decodeFilterEnabled。
    init {
        DecodeModeSelector.decodeFilterEnabled = !isLive
    }

    private val player: ExoPlayer = ExoPlayerHolder.ensure(ctx)
    // v1.0.43 P2-0：ExoEngine.prepared 已删（只赋值不读取；SysEngine 的
    // 同名字段是真的在用，别删错）。就绪只用 readyLogged 去重。
    private var readyLogged = false
    private var pendingSpeed = 1.0f
    private var currentUrl = ""
    private var attachedTextureView: TextureView? = null
    // v1.0.29：本次装的 listener——release 时只清自己装的（见 release）。
    private var installedListener: TextureView.SurfaceTextureListener? = null
    // v1.0.27 闪退修：释放守卫（同 SysEngine）——陈旧 effect 拿着旧引擎
    // 调方法时一律 no-op，release 幂等。
    @Volatile
    private var released = false
    private var surface: Surface? = null
    // v1.0.50：当前 Surface 包着的纹理（与 surface 同生同灭，同 SysEngine）。
    private var surfaceTexture: SurfaceTexture? = null

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            when (state) {
                Player.STATE_BUFFERING -> cb.onBuffering(true)
                Player.STATE_READY -> {
                    cb.onBuffering(false)
                    if (!readyLogged) {
                        readyLogged = true
                        try { player.setPlaybackSpeed(pendingSpeed) } catch (_: Exception) {}
                    }
                }
                Player.STATE_ENDED -> cb.onEnded()
                else -> Unit
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            cb.onPlayingChanged(isPlaying)
        }

        override fun onPlayerError(error: PlaybackException) {
            cb.onPlayingChanged(false)
            val msg = exoErrorText(error.errorCode, error.errorCodeName, error.message)
            // v1052 part7 T-01：onError 文案进 logcat——currentUrl 是含签名 query 的完整
            // 播放地址（take(80) 也截不断 ?token=），error.message 里也可能嵌 URL；
            // 两处都按 CrashLog.sanitizeUrlForLog 脱敏，只脱敏、不改行为与回调文案。
            try { Log.d("ExoEngine", "onError ${sanitizeUrlsInLogText(msg)} url=${CrashLog.sanitizeUrlForLog(currentUrl).take(80)}") } catch (_: Exception) {}
            cb.onError(msg)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            cb.onVideoSizeChanged(videoSize.width, videoSize.height)
            // v1.0.29（与 SysEngine 同款）：尺寸已知时 surface 还是空的
            // 就地重接；有 surface 时什么都不做。
            if (surface == null) {
                val tv = attachedTextureView
                if (tv != null && tv.isAvailable) {
                    setSurfaceFrom(tv.surfaceTexture)
                }
            }
        }

        override fun onRenderedFirstFrame() {
            cb.onBuffering(false)
            cb.onFirstFrame()
        }

        override fun onEvents(player: Player, events: Player.Events) {
            cb.onBufferedPercent(player.bufferedPercentage.coerceIn(0, 100))
        }
    }

    init {
        // v1.0.33：向 holder 登记——旧引擎的监听由 holder 撤下来，
        // 本引擎的监听装上去；播放器本身是进程单例，不重建。
        ExoPlayerHolder.register(this)
        player.addListener(playerListener)
    }

    /** holder 换人时调：把本引擎的监听从共享播放器上撤下来。 */
    internal fun detachListener() {
        try { player.removeListener(playerListener) } catch (_: Exception) {}
    }

    override fun load(url: String, startMs: Long): Boolean {
        if (released) return false
        // RTMP/RTSP：Exo 原生不支持（无扩展模块），诚实报不支持——
        // 播放页 onError 会走同名重试；不要静默兜底、不要留 Ijk。
        // 先解包再判：进来的可能是 LocalProxy /s/<id> 地址，判它
        // 的 scheme 没意义，要判解包后的真地址。
        val realUrlForCheck = LocalProxy.sessionFor(url)?.first ?: url
        if (isUnsupportedLiveScheme(realUrlForCheck)) {
            cb.onError("该直播协议暂不支持（RTMP/RTSP），请换其他线路")
            return false
        }
        try {
            currentUrl = url
            val item = buildExoMediaItem(url, referer, extraHeaders, isLive)
            // 预加载命中直接用预加载好的源（同一 item：mediaId = 地址，
            // extras 一致）；没命中现建——工厂在 createMediaSource 里
            // 解 LocalProxy、注请求头、决定走不走磁盘缓存。
            val source = ExoPlayerHolder.preloadedSource(item)
                ?: ExoPlayerHolder.mediaSourceFactory().createMediaSource(item)
            // v1.0.101 P1-5：直播恒从直播边缘起播，不串旧位置；
            // 点播 startMs 夹到非负（duration 夹紧在 PlayerScreen）。
            player.setMediaSource(source, if (isLive) 0L else startMs.coerceAtLeast(0L))
            player.prepare()
            player.playWhenReady = true
            return true
        } catch (e: IllegalArgumentException) {
            cb.onError("该集没有可播放地址")
            return false
        } catch (e: Exception) {
            cb.onError("Exo 播放器初始化失败：${e.message ?: "未知错误"}")
            return false
        }
    }

    // v1.0.43 P2-0：PlayEngine.preloadNext + 本重写已删——全仓没有任何
    // 调用方调它（PlayerScreen.preloadEpisode 直接调
    // ExoPlayerHolder.preloadNext，别删错）；接口的默认空实现一并删了。
    // v1.0.47：play/pause 只设 playWhenReady，不再乐观回调
    // onPlayingChanged——未就绪就谎报“正在播”与 SysEngine 行为不一致
    // （P2-1）；Player.Listener.onIsPlayingChanged 是唯一事实来源。
    override fun play() {
        if (released) return
        try {
            player.playWhenReady = true
        } catch (_: Exception) {}
    }

    override fun pause() {
        if (released) return
        try {
            player.playWhenReady = false
        } catch (_: Exception) {}
    }

    override fun seekTo(ms: Long) {
        if (released) return
        try {
            // 直播基本不可 seek（live 窗口外）；可 seek 才动，不可 seek 忽略。
            if (player.isCurrentMediaItemSeekable) player.seekTo(ms)
        } catch (_: Exception) {}
    }

    override fun setSpeed(speed: Float) {
        if (released) return
        pendingSpeed = speed
        try {
            player.setPlaybackSpeed(speed)
        } catch (_: Exception) {}
    }

    override fun position(): Long = if (released) 0L else try {
        player.currentPosition.coerceAtLeast(0L)
    } catch (_: Exception) {
        0L
    }

    override fun duration(): Long = if (released) 0L else try {
        val d = player.duration
        if (d == C.TIME_UNSET || d < 0) 0L else d
    } catch (_: Exception) {
        0L
    }

    /** v1.0.47：状态拉取（见 PlayEngine）——释放后返回安全默认值。 */
    override fun isPlaying(): Boolean =
        if (released) false else try { player.isPlaying } catch (_: Exception) { false }

    /** v1.0.101 P1-7：缓冲中 isPlaying=false 但意图仍是播。 */
    override fun playIntent(): Boolean =
        if (released) false else try { player.playWhenReady } catch (_: Exception) { false }

    override fun videoSize(): Pair<Int, Int> =
        if (released) 0 to 0 else try {
            val s = player.videoSize
            s.width to s.height
        } catch (_: Exception) { 0 to 0 }

    override fun bufferedPercent(): Int =
        if (released) 0 else try { player.bufferedPercentage.coerceIn(0, 100) } catch (_: Exception) { 0 }

    override fun isBuffering(): Boolean =
        if (released) false else try { player.playbackState == Player.STATE_BUFFERING } catch (_: Exception) { false }

    override fun forceReattachSurface(view: TextureView) {
        if (released) return
        try { surface?.release() } catch (_: Exception) {}
        surface = null
        surfaceTexture = null
        attachedTextureView = null
        attachTextureView(view)
    }

    override fun attachTextureView(view: TextureView) {
        if (released) return
        // v1.0.50：同一 view 且 surface 还在 → no-op（同 SysEngine，见
        // shouldResetSurfaceOnAttach；detach 后再挂同一 view 时重设）。
        if (!shouldResetSurfaceOnAttach(attachedTextureView, view, surface != null)) return
        // v1.0.46：先清掉旧视图上自己装的 listener（只清 === installedListener
        // 的那一个，同 SysEngine）——旧视图销毁回调不再误清新 surface。
        val prev = attachedTextureView
        if (prev != null && prev !== view && prev.surfaceTextureListener === installedListener) {
            try { prev.surfaceTextureListener = null } catch (_: Exception) {}
        }
        attachedTextureView = view
        val listener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
                // v1.0.50：重挂时把保留的旧纹理 set 回去（同 SysEngine）；
                // v1.0.51 P0-1：链路本体见 handleSurfaceTextureAvailable
                //（SharedVideoSurface.kt，两引擎共用）——set 回视图后
                // 引擎 surface 未包 kept 时补 setSurfaceFrom(kept)，新引擎
                // 首次挂载不再永久无 surface；set 失败回退用新纹理。
                val view = attachedTextureView
                handleSurfaceTextureAvailable(
                    view = view,
                    keptTexture = SharedVideoSurface.keptTexture(),
                    freshTexture = t,
                    engineSurfaceTexture = surfaceTexture,
                    setViewTexture = { kept -> view?.setSurfaceTexture(kept as SurfaceTexture) },
                    setEngineSurfaceFrom = { tex -> setSurfaceFrom(tex as? SurfaceTexture) },
                )
            }

            override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
            override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean {
                // v1.0.50：detach 时留纹理、不摘 surface（同 SysEngine，
                // 返回 false 才不释放；纹理归 SharedVideoSurface）。
                SharedVideoSurface.keepTexture(t)
                return false
            }

            override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
        }
        installedListener = listener
        view.surfaceTextureListener = listener
        if (view.isAvailable) {
            try { setSurfaceFrom(view.surfaceTexture) } catch (_: Exception) {}
        }
    }

    /** v1.0.27 闪退修：Surface 原生资源新建必放旧的（同 SysEngine）。
     * v1.0.50：同一纹理 no-op（同 SysEngine，surface 与 surfaceTexture 同生同灭）。 */
    private fun setSurfaceFrom(texture: SurfaceTexture?) {
        if (released) return
        if (texture != null && texture === surfaceTexture) return
        try { surface?.release() } catch (_: Exception) {}
        surface = null
        surfaceTexture = null
        if (texture == null) {
            try { player.setVideoSurface(null) } catch (_: Exception) {}
            return
        }
        try {
            val s = Surface(texture)
            surface = s
            surfaceTexture = texture
            player.setVideoSurface(s)
        } catch (_: Exception) {}
    }

    /** v1.0.46：回调重绑（见 PlayEngine.rebindCallbacks）。
     * v1.0.47：换引用后立即向新 cb 回放一次当前状态（playing/缓冲/
     * 尺寸），与 SysEngine 同款（P1-2/P1-3 根因）。 */
    override fun rebindCallbacks(cb: EngineCallbacks) {
        if (released) return
        this.cb = cb
        try { cb.onPlayingChanged(isPlaying()) } catch (_: Exception) {}
        try { cb.onBuffering(isBuffering()) } catch (_: Exception) {}
        try {
            val (w, h) = videoSize()
            cb.onVideoSizeChanged(w, h)
        } catch (_: Exception) {}
    }

    /** v1.0.46：是否已释放（持有者复用前先问）。 */
    override fun isReleased(): Boolean = released

    override fun release() {
        if (released) return
        released = true
        val tv = attachedTextureView
        if (tv != null && tv.surfaceTextureListener === installedListener) {
            try { tv.surfaceTextureListener = null } catch (_: Exception) {}
        }
        installedListener = null
        attachedTextureView = null
        // v1.0.34 P0：真正退出播放页时停播——1.0.33 起 release() 只摘
        // surface/监听，共享单例播放器还处在 playWhenReady=true，退出后
        // 音频继续在后台播（用户 2026-12-08 真机反馈）。换台/换源时旧引擎
        // release 跑在新引擎登记之后（旧引擎已不是 current），不停，
        // 不会打断新引擎刚准备好的源；退出时没有新引擎，本引擎仍是
        // current，才停。SysEngine 不用改：mp.release() 本来就真停。
        // 先摘监听再停播：stop() 会触发状态回调，摘掉后不写进已退出的页面。
        detachListener()
        if (shouldStopSharedPlayerOnRelease(ExoPlayerHolder.isCurrent(this))) {
            try { player.setVideoSurface(null) } catch (_: Exception) {}
            try { player.playWhenReady = false } catch (_: Exception) {}
            try { player.stop() } catch (_: Exception) {}
        }
        try { surface?.release() } catch (_: Exception) {}
        surface = null
        surfaceTexture = null
        ExoPlayerHolder.unregister(this)
    }
}


/**
 * v1.0.31：直播共用的 OkHttp 客户端（抄 FongMi：30 秒超时、跟随跳转）。
 * v1.0.38 第 4 件：改走 AppHttp 共享单例——Exo 播放复用解析时已建好
 * 的连接；信任全部证书与 AppHttp 一致（原先这里是默认校验，直播站
 * 证书与域名对不上时会在 Exo 侧握手失败，改成与主路径一致的放行，
 * 见 MacCms v1.0.32）。各次播放的头（UA/Referer/Cookie）走
 * OkHttpDataSource.Factory 的 setDefaultRequestProperties，不进 client。
 * v1.0.47 P1-1：改走 AppHttp.guardedClient（跟随开 + 网络层重定向守卫，
 * 每跳复检地址）——Media3 1.7.1 的 OkHttpDataSource.Factory 没有逐跳
 * 回调、也没有 setFollowRedirects（javap 核实），跟随只能走 OkHttp
 * 内置，复检只能放在网络拦截器里；各路请求在 setDefaultRequestProperties
 * 里打守卫标记（见 HeaderAwareMediaSourceFactory），无标记的请求只放行
 * 本机净化服务形地址（AppHttp.isLocalServiceUrl）。
 */
private val LiveHttpClient: OkHttpClient get() = AppHttp.guardedClient

/** v1.0.31：Exo 播放的请求头（纯函数，可单测）——默认 Chrome UA → 站点/解析
 * header（站点 UA 优先）→ 解析返回的 Referer 优先；与 SysEngine / 净化
 * 的合并顺序一致。 */
fun exoRequestHeaders(referer: String, extraHeaders: Map<String, String> = emptyMap()): Map<String, String> {
    val headers = mutableMapOf("User-Agent" to MacCms.UA)
    headers.putAll(extraHeaders.filterValues { it.isNotEmpty() })
    if (referer.isNotEmpty()) headers["Referer"] = referer
    return headers
}

/** v1.0.31：Exo 原生不支持的直播协议（纯函数，可单测）——RTMP/RTSP 没有
 * 扩展模块，进 Exo 只会报打不开；load() 里先拦下来诚实报不支持。 */
fun isUnsupportedLiveScheme(url: String): Boolean {
    val scheme = url.substringBefore("://", "").lowercase()
    return scheme == "rtmp" || scheme == "rtsp"
}

/**
 * v1.0.31：Exo 报错文案（纯函数，可单测）——按 PlaybackException 的错误码
 * 分三类，不把原始英文堆给用户；detail（原始 message，如 HTTP 状态码）
 * 有就附在后面，方便取证。errorCodeName 直接传进来（测试不用加载
 * PlaybackException 类）。
 */
fun exoErrorText(errorCode: Int, errorCodeName: String, message: String?): String {
    val detail = message?.takeIf { it.isNotBlank() }?.take(120)?.let { "（$it）" } ?: ""
    return when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        -> "网络不通，拉不到直播流$detail"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "直播源拒绝访问$detail"
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        -> "解码失败$detail"
        else -> "Exo 播放失败：$errorCodeName$detail"
    }
}

/**
 * v1.0.31：直播走 Exo 内核的判定（纯函数，可单测；由 v1.0.26 的
 * liveNeedsIjkEngine 改名，路由规则不变）。
 * - 探针结论是 FLV → Exo（系统播放器无 FLV 解封装器）；
 * - 地址本身 .flv 结尾（去查询串后）→ Exo；
 * - RTMP/RTSP → Exo（load 里诚实报不支持，不走系统播放器）；
 * - v1.0.28：无后缀（或后缀认不出）的地址，探针还没结论（null /
 *   UNKNOWN）时默认走 Exo——Exo/FFmpeg 嗅探什么都能解，系统播放器却没有
 *   FLV 解封装器；已知是 m3u8/mp4（后缀认得出，或探针结论 PLAYABLE）
 *   才走系统播放器。
 * - 其余（m3u8/mp4/ts/探针 PLAYABLE/网页死链）→ 系统播放器。
 * 注意：频道列表里的地址常是重定向前的短链（如 live.metshop.top/…），
 * 没有 .flv 后缀——主路径是探针结论，后缀只是兜底。
 */
fun liveNeedsExoEngine(url: String, verdict: ProbeResult?): Boolean {
    if (verdict?.verdict == ProbeVerdict.FLV) return true
    // RTMP/RTSP 只有 Exo 侧能接（系统播放器没有解封装器）；Exo 原生不
    // 支持这两个协议，load() 里会诚实报不支持，不静默兜底。
    val scheme = url.substringBefore("://", "").lowercase()
    if (scheme == "rtmp" || scheme == "rtsp") return true
    val path = url.substringBefore('?').substringBefore('#')
    if (path.endsWith(".flv", ignoreCase = true)) return true
    // 探针还没结论时，有后缀的按后缀走（m3u8/mp4 已验证能播），
    // 无后缀/后缀认不出的默认 Exo（见上）。
    if (verdict == null || verdict.verdict == ProbeVerdict.UNKNOWN) {
        val lower = path.lowercase()
        if (!lower.endsWith(".m3u8") && !lower.endsWith(".mp4")) return true
    }
    return false
}

/**
 * v1.0.71 ⑦：解码器条目（纯数据，只为 filterDecodersForMode 的单测
 * 服务——MediaCodecInfo 的构造要 android MediaCodecInfo$CodecCapabilities，
 * JVM 单测里建不出来；选择器里现取 MediaCodecInfo.hardwareAccelerated
 * 再映射成它）。
 */
data class DecoderEntry(val name: String, val hardwareAccelerated: Boolean)

/**
 * v1.0.71 ⑦：按解码方式过滤解码器列表（纯函数，可单测）——自动档原样
 * （DEFAULT 列表硬解在前、软解在后，配 setEnableDecoderFallback(true)
 * 时硬解初始化失败自动试软解）；硬解档只留硬件解码器；软解档只留软件
 * 解码器。过滤后空列表 = 该档无解码器，MediaCodecRenderer 会诚实抛
 * DecoderInitializationException（“无可用解码器”），不静默换档。
 */
fun filterDecodersForMode(
    decoders: List<DecoderEntry>,
    mode: DecodeMode,
): List<DecoderEntry> = when (mode) {
    DecodeMode.AUTO -> decoders
    DecodeMode.HARDWARE -> decoders.filter { it.hardwareAccelerated }
    DecodeMode.SOFTWARE -> decoders.filter { !it.hardwareAccelerated }
}

/**
 * v1.0.71 ⑦：按当前解码方式选解码器的 MediaCodecSelector——每次解码器
 * 初始化时（MediaCodecRenderer.maybeInitCodecWithFallback 调
 * getDecoderInfos）现读 AppSettings.playDecodeMode，不在播放器创建时
 * 拍死：播放器是进程单例、工厂只建一次，改选项后下一次解码器初始化
 * （换集/换线/重试/重建引擎）即按新档选解码器，不用重建播放器。自动档
 * 直接委托 MediaCodecSelector.DEFAULT；硬解/软解档在 DEFAULT 的列表上
 * 按 hardwareAccelerated 过滤（见 filterDecodersForMode）；读不到设置
 * （init 前）按自动处理。
 * v1.0.71 ⑧：直播不过滤——播放器是进程单例、选择器本体读不到 isLive，
 * 所以用一个 volatile 标志传“当前引擎是不是直播”：ExoEngine 构造时
 * 按 isLive 写它（直播 false、点播 true）；标志关时一律按自动档
 * （DEFAULT 全列表 + 回退开关），解码档只约束点播的 Exo 解码器选择。
 * 同一时间只有一个引擎在播（见 ExoPlayerHolder.currentEngine），
 * 标志总是在解码器初始化之前由当前引擎的构造写好；点播下一集预加载
 * 只在点播播放时发生（PlayerScreen.resolveEpisodeUrl），那时标志
 * 是点播值，不会误关。默认值 true（点播）。
 */
object DecodeModeSelector : MediaCodecSelector {
    @Volatile
    var decodeFilterEnabled: Boolean = true

    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> {
        val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
            mimeType,
            requiresSecureDecoder,
            requiresTunnelingDecoder,
        )
        val mode = if (!decodeFilterEnabled) {
            DecodeMode.AUTO
        } else {
            try { AppSettings.playDecodeMode.value } catch (_: Exception) { DecodeMode.AUTO }
        }
        return when (mode) {
            DecodeMode.AUTO -> all
            DecodeMode.HARDWARE -> all.filter { it.hardwareAccelerated }
            DecodeMode.SOFTWARE -> all.filter { !it.hardwareAccelerated }
        }
    }
}

/**
 * v1.0.75：引擎种类两档（决策层统一口径）——EngineKey / PlayerScreen
 * 的 remember key / 工厂分支都按它走；needsExoEngine 只返回 Boolean
 * 表达不了两路，见 resolveEngineKind。
 */
enum class EngineKind { SYSTEM, EXO }

/**
 * v1.0.71 ⑧：点播播放方案（纯数据）——（核心，解码）→ 起播内核 +
 * 系统失败后是否切 Exo + 解码档是否适用（见 resolvePlaybackPlan）。
 * 只描述点播；直播不走它（直播路由见 needsExoEngine 的直播分支，
 * 核心/解码两档一律不读）。
 */
data class PlaybackPlan(
    /** 起播就走 Exo（false = 系统内核先播）。 */
    val startWithExo: Boolean,
    /** 系统内核失败（报错/45 秒无首帧）后是否切 Exo 重播同一地址，只一次。 */
    val fallbackToExoOnSystemError: Boolean,
    /** 解码档是否适用（false = 该组合下解码档对播放无影响，诊断里写“不适用”）。 */
    val decodeApplies: Boolean,
    /** 生效的解码档（decodeApplies 为 false 时 null）。 */
    val effectiveDecodeMode: DecodeMode?,
)

/**
 * v1.0.71 ⑧：（播放器核心，解码方式）→ 点播播放方案（纯函数，可单测）——
 * - （自动，自动）= 改前行为：系统先播，失败切一次 Exo，Exo 内硬解→
 *   软解自动回退（setEnableDecoderFallback(true) + 自动档全列表）。
 * - （自动，硬解）= 系统先播，失败切 Exo 且 Exo 内只用硬件解码器。
 * - （自动，软解）= 跳过系统内核，直接走 Exo 强制软件解码器。
 * - （系统，任意解码档）= 只走系统内核，失败不切 Exo（改走换线路/
 *   换源的 attemptSwitch）；解码档不适用。
 * - （Exo，任意解码档）= 从头走 Exo，解码三档在 Exo 内生效。
 * 默认双自动时 startWithExo=false、fallback=true，与改前一致，
 * 已装老用户不受影响。
 */
fun resolvePlaybackPlan(engineMode: EngineMode, decodeMode: DecodeMode): PlaybackPlan =
    when (engineMode) {
        EngineMode.SYSTEM -> PlaybackPlan(
            startWithExo = false,
            fallbackToExoOnSystemError = false,
            decodeApplies = false,
            effectiveDecodeMode = null,
        )
        EngineMode.EXO -> PlaybackPlan(
            startWithExo = true,
            fallbackToExoOnSystemError = false,
            decodeApplies = true,
            effectiveDecodeMode = decodeMode,
        )
        EngineMode.AUTO -> if (decodeMode == DecodeMode.SOFTWARE) {
            PlaybackPlan(
                startWithExo = true,
                fallbackToExoOnSystemError = false,
                decodeApplies = true,
                effectiveDecodeMode = DecodeMode.SOFTWARE,
            )
        } else {
            PlaybackPlan(
                startWithExo = false,
                fallbackToExoOnSystemError = true,
                decodeApplies = true,
                effectiveDecodeMode = decodeMode,
            )
        }
    }

/**
 * v1.0.71 ⑧：直播的解码器选择不受解码档限制（纯函数，可单测）——
 * 直播一律按自动档选解码器（DecodeModeSelector 的全列表 + 回退开关），
 * 点播按设置档走。选择器本体读不到 isLive（播放器是进程单例、工厂
 * 只建一次），所以 ExoEngine 构造时把这个结果写进
 * DecodeModeSelector.decodeFilterEnabled（直播 false、点播 true），
 * 见 ExoEngine 的 init 块与 DecodeModeSelector。
 */
fun effectiveDecodeMode(isLive: Boolean, mode: DecodeMode): DecodeMode =
    if (isLive) DecodeMode.AUTO else mode

/**
 * v1.0.71 ⑧：播放信息/诊断里的引擎名（纯函数，可单测）——关于页摘要
 * 与闪退报告的播放标记按它写（CrashLog.recordPlayError/markPlayStart）。
 * 点播 Exo 写“Exo（核心／解码）”（如 Exo（自动／自动）、Exo（Exo／软解））；
 * 点播系统档写“系统（解码：不适用）”；点播自动档系统先播写“系统”
 * （解码档在切 Exo 后才生效，见 resolvePlaybackPlan）；直播不读
 * 核心/解码两档，只写实际内核“Exo”或“系统”（D2 的“Exo（自动）”写法
 * 对直播是误导——直播解码恒按自动选，见 effectiveDecodeMode——
 * 本版起直播标签不再带解码档）。
 */
fun playbackEngineLabel(
    isLive: Boolean,
    useExoEngine: Boolean,
    engineMode: EngineMode,
    decodeMode: DecodeMode,
): String {
    if (isLive) {
        return if (useExoEngine) "Exo" else "系统"
    }
    if (useExoEngine) return "Exo（${engineModeLabel(engineMode)}／${decodeModeLabel(decodeMode)}）"
    if (engineMode == EngineMode.SYSTEM) return "系统（解码：不适用）"
    return "系统"
}

/**
 * v1.0.75：两路引擎决策（纯函数，可单测）——needsExoEngine 只返回
 * Boolean，表达不了两路，PlayerScreen 的派生改走这里；其余档按
 * needsExoEngine 走 Exo/系统两路（自动档矩阵一行不动）。
 */
fun resolveEngineKind(
    isLive: Boolean,
    url: String,
    probe: ProbeResult?,
    decodeMode: DecodeMode = DecodeMode.AUTO,
    engineMode: EngineMode = EngineMode.AUTO,
): EngineKind {
    return if (needsExoEngine(isLive, url, probe, decodeMode, engineMode)) EngineKind.EXO else EngineKind.SYSTEM
}

/**
 * v1.0.47：播放页走 Exo 内核的统一判定（纯函数，可单测）——直播走
 * liveNeedsExoEngine + 直播兜底名单；点播只看兜底名单（该地址系统内核
 * 已失败过一次），默认系统内核先播，不动点播默认行为。
 * 兜底名单改读 SharedEngineHolder 的 App 级集合（v1.0.46 是每个
 * PlayerScreen 实例的 remember，交接即丢，bug 2 的 S3）；probe 与
 * LiveProbeCache.get(url) 返回的同一类型（ProbeResult?）。
 * v1.0.71 ⑦：多一个 decodeMode（默认自动，老调用与老单测不动）——
 * 点播软解档跳过系统内核直接走 Exo（Exo 内再由 DecodeModeSelector
 * 只留软件解码器）；自动/硬解档仍系统先播，系统失败过的地址才走 Exo
 * （硬解档的 Exo 只用硬件解码器）。直播不读它（直播路由不动）。
 * v1.0.71 ⑧：再多一个 engineMode（默认自动，老调用与老单测不动）——
 * 点播按 resolvePlaybackPlan 走：Exo 档起播即 Exo；系统档永远不走
 * Exo（连兜底名单里的地址也不翻转——那是旧自动档下记的失败，不代表
 * 系统档用户想切内核）；自动档沿用 ⑦ 的行为。直播不读它（直播路由
 * 不动：m3u8 可播仍走系统、FLV 仍走 Exo、what=1 兜底仍在）。
 */
fun needsExoEngine(
    isLive: Boolean,
    url: String,
    probe: ProbeResult?,
    decodeMode: DecodeMode = DecodeMode.AUTO,
    engineMode: EngineMode = EngineMode.AUTO,
): Boolean {
    val u = url.trim()
    if (!isLive) {
        val plan = resolvePlaybackPlan(engineMode, decodeMode)
        if (plan.startWithExo) return true
        if (!plan.fallbackToExoOnSystemError) return false
        return SharedEngineHolder.isExoFallback(u, isLive = false)
    }
    return liveNeedsExoEngine(url, probe) || SharedEngineHolder.isExoFallback(u, isLive = true)
}

/**
 * v1.0.31：点播报错/无首帧后是否切 Exo（纯函数，可单测）——只点播、
 * 只当前是系统内核、只该地址还没试过 Exo；三个条件缺一就走现有换源逻辑。
 * v1.0.71 ⑧：多一个 engineMode（默认自动，老调用与老单测不动）——
 * 只有自动档才切 Exo：系统档失败走换线路/换源（attemptSwitch，内核
 * 不变）；Exo 档起播已是 Exo（useExoEngine 为真，本来也不会进这里）。
 */
fun vodShouldFallbackToExo(
    isLive: Boolean,
    useExoEngine: Boolean,
    triedExo: Boolean,
    engineMode: EngineMode = EngineMode.AUTO,
): Boolean =
    engineMode == EngineMode.AUTO && !isLive && !useExoEngine && !triedExo

/**
 * v1.0.34 P0：退出播放页时共享单例播放器是否停播（纯函数，可单测）——
 * 只有 holder 登记的当前引擎退出时才停（真正离开播放页，没有新引擎
 * 接手）；换台/换源时旧引擎 release 跑在新引擎登记之后，旧引擎已不是
 * current，不停——停了会把新引擎刚准备好的源也停掉。画中画不走这条
 * 路：进小窗时播放页不退场，release() 根本不跑，小窗里继续播。
 */
fun shouldStopSharedPlayerOnRelease(isCurrentEngine: Boolean): Boolean = isCurrentEngine
