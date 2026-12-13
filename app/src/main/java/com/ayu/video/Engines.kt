package com.ayu.video

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView

/**
 * 播放内核（v1.0.7）：点播与 m3u8/mp4 直播只剩系统播放器一种
 * （android.media.MediaPlayer，TVBox 的 type 0，Stagefright 管线）。
 * v1.0.6 的双内核已整个移除：真机确认另一内核播不了这批 m3u8、系统内核
 * 能播，用户要求只留系统内核，不要再留切换入口。
 * v1.0.31：直播 FLV 另走 ExoPlayer（见 ExoEngine.kt，Media3 1.7.1）——
 * IjkPlayer 已整包移除（原生层 av_application_on_http_event+24 在所有
 * HTTP 打开都死）。点播永远 SysEngine，不动。
 *
 * 没有 FFmpeg / IJK 视频软解那档（诚实说明，不装作有）：
 * - 官方 FFmpeg 解码器扩展在 Maven Central 与 Google Maven 上任何版本
 *   都不存在，Google 只发源码，须用 NDK 自己编再组 AAR；本沙箱没有 NDK。
 * - 唯一预编译的等价物（Jellyfin 版）实测只有 12 个音频解码器，没有
 *   h264/hevc 等视频解码器，只能修“没声音”，修不了“黑屏/播不了画面”。
 * 真要视频软解，得另起 NDK 任务按官方 README 编解码器；那之前，
 * 系统播放器就是唯一解码管线（直播 FLV 除外，走 Exo 的 MediaCodec）。
 */

/** 引擎回给播放页的状态回调（播放页每轮重组都会重新赋值，保证拿到最新闭包） */
class EngineCallbacks {
    var onPlayingChanged: (Boolean) -> Unit = {}
    var onBuffering: (Boolean) -> Unit = {}
    var onError: (String) -> Unit = {}
    var onEnded: () -> Unit = {}
    // v1.0.9：MediaPlayer 原生缓冲进度（0..100），进度条的已缓冲段用它画，
    // 是真实数据，不是估算。
    var onBufferedPercent: (Int) -> Unit = {}
    // v1.0.20：视频原始尺寸（宽、高像素；0 表示未知）。播放页拿它算
    // TextureView 的 transform 矩阵（画面尺寸：原始尺寸/铺满/拉伸/强制比例）。
    var onVideoSizeChanged: (Int, Int) -> Unit = { _, _ -> }
    // v1.0.24 网速：首帧已渲染（MEDIA_INFO_VIDEO_RENDERING_START）——
    // 播放页拿它记“点播→首帧”耗时。只在每轮 load 后第一次触发时有意义，
    // 播放页自己按集清零去重。
    var onFirstFrame: () -> Unit = {}
}

interface PlayEngine {
    /**
     * v1.0.47：起播。返回值 true = 已提交起播（SysEngine 调了
     * prepareAsync、ExoEngine 设了 MediaSource）；false = 快速失败
     * （Exo 不支持的协议、setDataSource 抛异常等），调用方按它决定
     * 是否 markLoaded——失败的 load 不许标已加载（P1-1）。
     */
    fun load(url: String, startMs: Long): Boolean
    fun play()
    fun pause()
    fun seekTo(ms: Long)
    fun setSpeed(speed: Float)
    fun position(): Long
    fun duration(): Long
    /**
     * v1.0.47：状态拉取（P1-2/P1-3 的根因修法）——交接复用时新屏从
     * 引擎拉一次真实状态，不再只靠回调推。全部带 try/catch 保护，
     * 释放后返回安全默认值。
     */
    /** 是不是正在播（SysEngine 读 mp.isPlaying，ExoEngine 读 player.isPlaying）。 */
    fun isPlaying(): Boolean
    /** 最后一次已知的视频尺寸（宽、高像素）；未知返回 0 to 0。 */
    fun videoSize(): Pair<Int, Int>
    /** 最后一次已知的缓冲进度 0..100。 */
    fun bufferedPercent(): Int
    /** 是不是正在缓冲。 */
    fun isBuffering(): Boolean
    // v1.0.20：画面改走 TextureView（SurfaceView + MediaPlayer 只有
    // fit/crop 两种缩放，变形式拉伸做不到；拉伸铺满与强制比例的“拉伸”
    // 都要 TextureView.setTransform 矩阵）。TextureView 的
    // SurfaceTextureListener 在这里接（surface 可用时 setSurface，
    // 销毁时 setSurface(null)）。
    fun attachTextureView(view: TextureView)
    /**
     * v1.0.109：强制重挂 surface——横屏返回竖屏内嵌时同 view 同纹理
     * attach 被 shouldResetSurfaceOnAttach no-op，解码器 surface 不重设
     * 画面黑。强制清掉旧 Surface 包装重设（纹理本身不放）。
     */
    fun forceReattachSurface(view: TextureView) { attachTextureView(view) }
    fun release()
    /**
     * v1.0.46：回调重绑——共享引擎换了拥有者（内嵌 ⇄ 全屏）时把
     * EngineCallbacks 换成新 composable 的那一份；旧 composable 的
     * 闭包指向已销毁的状态，不能再收 onPlayingChanged。监听器读的
     * 是 cb 字段本身，换引用即生效，不用重建监听器。
     */
    fun rebindCallbacks(cb: EngineCallbacks)
    /** v1.0.46：引擎是不是已释放（持有者复用前先问，释放过的绝不复用）。 */
    fun isReleased(): Boolean
    /**
     * v1.0.77：最后一次引擎级错误详情（供 45 秒超时原因缀上）——
     * 默认 null（系统/Exo 不提供）。
     */
    fun lastErrorDetail(): String? = null
    /**
     * v1.0.101 播放器 P1-7：播放意图（playWhenReady 口径）——
     * Exo 缓冲中 isPlaying=false，但意图仍是播；toggle 按意图判，
     * 缓冲中点暂停才真暂停。默认退回 isPlaying。
     */
    fun playIntent(): Boolean = isPlaying()
}

/**
 * v1.0.101：系统内核首请求头（纯函数）——userinfo Basic 只加给
 * 该 URL 本站首请求（MediaPlayer 分片不带自定义头，跨站分片靠
 * LocalProxy 过滤）；已有 Authorization 不覆盖。
 */
internal fun sysEngineHeaders(
    headers: Map<String, String>,
    referer: String,
    url: String,
): Map<String, String> {
    val out = mutableMapOf("User-Agent" to MacCms.UA)
    out.putAll(headers.filterValues { it.isNotEmpty() })
    if (referer.isNotEmpty()) {
        out.keys.removeAll { it.equals("Referer", ignoreCase = true) }
        out["Referer"] = referer
    }
    return AppHttp.withUserInfoAuth(out, url)
}

/** v1.0.101：toggle 判定（纯函数）——按播放意图，不按 isPlaying。 */
internal fun toggleShouldPause(playIntent: Boolean): Boolean = playIntent

/**
 * v1.0.50：单视图 attach 是否重设 surface（纯函数，可单测）——只有
 * view 换了、或 surface 曾被清掉时才重设；movableContentOf 切屏时
 * attach 同一个 view 且 surface 还在，直接 no-op（重设一次就是一次
 * 黑窗）。参数用 Any?（JVM 单测不用构造 TextureView）。
 */
internal fun shouldResetSurfaceOnAttach(attachedView: Any?, newView: Any?, surfaceSet: Boolean): Boolean =
    attachedView !== newView || !surfaceSet

/** 系统播放器档：android.media.MediaPlayer（TVBox type 0），走 Stagefright 管线 */
class SysEngine(
    private val ctx: Context,
    private val referer: String,
    // v1.0.46：cb 改 var——共享引擎换拥有者时 rebindCallbacks 换引用；
    // 监听器里读的都是这个字段，换引用即生效，不用重建监听器。
    private var cb: EngineCallbacks,
    /**
     * v1.0.15 阶段 6：站点配置的请求头（User-Agent / Cookie / Origin 等，
     * 见 MacCms.ResolvedPlay.headers），随播放请求一起发。Referer 单独
     * 传（解析接口返回的 Referer 优先于站点配置的）；User-Agent 站点配置
     * 的优先于默认 UA。注意：这些头只作用于首请求，HLS 分片不带——需要
     * 验证头的 HLS 由 MacCms.wrapForPlayer 改走 LocalProxy 转发。
     */
    private val extraHeaders: Map<String, String> = emptyMap(),
) : PlayEngine {
    private val mp = MediaPlayer()
    private var prepared = false
    private var pendingStartMs = 0L
    // v1.0.15 阶段 3：倍速可能在 prepare 完成前就设了（LaunchedEffect 在页
    // 一进来就跑），没就绪时先记下来，就绪后再应用，不要丢掉。
    private var pendingSpeed = 1.0f
    // v1.0.43 P1-18：未就绪时 pause() 的意图（仿 pendingSpeed）——加载中点
    // 暂停先记下来，onPrepared 按它决定 start() 还是保持暂停；play() 未就
    // 绪时同样记下来。初始 true（新地址默认自动播）；load() 不重置它，
    // 否则净化期间点的暂停会被 load 盖掉。
    private var pendingPlayWhenReady = true
    private var attachedTextureView: TextureView? = null
    // v1.0.29：本次装的 listener——release 时只清自己装的（见 release）。
    private var installedListener: TextureView.SurfaceTextureListener? = null
    // v1.0.27 闪退修：释放守卫——换台/退出重建引擎后，陈旧的 effect
    // （LaunchedEffect(speed)、ON_PAUSE 监听）仍可能拿着旧引擎调方法；
    // 释放后所有方法一律 no-op，release 幂等，绝不再碰已释放的原生
    // MediaPlayer（Java try/catch 拦不住原生层 use-after-free）。
    @Volatile
    private var released = false
    private var surface: Surface? = null
    // v1.0.50：当前 Surface 包着的纹理（与 surface 同生同灭）——
    // setSurfaceFrom 同一纹理时 no-op（单视图切屏重挂同一 view 时
    // surface 不重设，见 shouldResetSurfaceOnAttach）。
    private var surfaceTexture: SurfaceTexture? = null
    // v1.0.47：状态缓存（rebindCallbacks 回放 / isPlaying 等拉取用）——
    // MediaPlayer 没有尺寸/缓冲进度的拉取接口，只能由引擎自己在回调里记
    // 最后一次值；未就绪/未知时返回安全默认值。
    @Volatile
    private var lastVideoWidth: Int = 0
    @Volatile
    private var lastVideoHeight: Int = 0
    @Volatile
    private var lastBufferedPercent: Int = 0
    @Volatile
    private var lastBuffering: Boolean = false

    init {
        // v1.0.20：缩放模式显式写死 SCALE_TO_FIT——画面尺寸的 fit/crop/
        // 拉伸/强制比例全由 TextureView 的 transform 矩阵做，MediaPlayer
        // 自己不要再裁剪或拉伸（buffer 按视频原始尺寸走，见播放页）。
        try { mp.setVideoScalingMode(MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT) } catch (_: Exception) {}
        mp.setOnVideoSizeChangedListener { _, w, h ->
            lastVideoWidth = w
            lastVideoHeight = h
            cb.onVideoSizeChanged(w, h)
            // v1.0.29（与 ExoEngine 同款）：尺寸已知时 surface 还是空的
            // 就地重接；有 surface 时什么都不做。
            if (surface == null) {
                val tv = attachedTextureView
                if (tv != null && tv.isAvailable) {
                    setSurfaceFrom(tv.surfaceTexture)
                }
            }
        }
        mp.setOnPreparedListener {
            prepared = true
            // v1.0.17 A：已就绪 = 能出画面了，缓冲标志清掉一次——
            // 否则 BUFFERING_END 晚到/不到时转圈一直转。
            lastBuffering = false
            cb.onBuffering(false)
            // v1.0.118：起播 seek 用完即清，不残留给下一次 load/重连。
            val startAt = pendingStartMs
            pendingStartMs = 0L
            if (startAt > 0) {
                try { mp.seekTo(startAt.toInt()) } catch (_: Exception) {}
            }
            try { mp.playbackParams = mp.playbackParams.setSpeed(pendingSpeed) } catch (_: Exception) {}
            // v1.0.43 P1-18：按 pendingPlayWhenReady 决定播还是停——加载中
            // 点过暂停就保持暂停，不无条件 start()；停着时也回调一次
            // onPlayingChanged(false)，与播放页 playing 初始 false 一致。
            if (pendingPlayWhenReady) {
                try {
                    mp.start()
                    cb.onPlayingChanged(true)
                } catch (_: Exception) {
                }
            } else {
                cb.onPlayingChanged(false)
            }
        }
        mp.setOnErrorListener { _, what, extra ->
            cb.onPlayingChanged(false)
            cb.onError("系统播放器失败 what=$what extra=$extra")
            true
        }
        mp.setOnCompletionListener { cb.onEnded() }
        // v1.0.9：系统播放器原生缓冲进度回调，进度条已缓冲段的真实来源
        mp.setOnBufferingUpdateListener { _, percent ->
            lastBufferedPercent = percent.coerceIn(0, 100)
            cb.onBufferedPercent(percent.coerceIn(0, 100))
        }
        mp.setOnInfoListener { _, what, _ ->
            when (what) {
                MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                    lastBuffering = true
                    cb.onBuffering(true)
                }
                MediaPlayer.MEDIA_INFO_BUFFERING_END -> {
                    lastBuffering = false
                    cb.onBuffering(false)
                }
                // v1.0.17 A：开始渲染视频帧 = 真正出画面了，缓冲标志清掉——
                // 有的流 BUFFERING_END 晚到甚至不到，只靠它转圈会一直转、
                // 45 秒看门狗也会误判“还在缓冲”。
                MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                    lastBuffering = false
                    cb.onBuffering(false)
                    cb.onFirstFrame()
                }
            }
            false
        }
    }

    override fun load(url: String, startMs: Long): Boolean {
        if (released) return false
        try {
            prepared = false
            pendingStartMs = startMs
            mp.reset()
            // v1.0.89/1.0.101：userinfo Basic 只给本站首请求
            // （见 sysEngineHeaders）；HLS 分片带头靠
            // MacCms.shouldWrapHls 的本地代理，mp4 单请求靠这里。
            val sendHeaders = sysEngineHeaders(extraHeaders, referer, url)
            mp.setDataSource(ctx, android.net.Uri.parse(AppHttp.stripUserInfo(url)), sendHeaders)
            mp.prepareAsync()
            return true
        } catch (e: IllegalArgumentException) {
            pendingStartMs = 0L
            cb.onError("该集没有可播放地址")
            return false
        } catch (e: Exception) {
            pendingStartMs = 0L
            cb.onError("系统播放器初始化失败：${e.message ?: "未知错误"}")
            return false
        }
    }

    /** v1.0.47：状态拉取（见 PlayEngine）——释放后返回安全默认值。 */
    override fun isPlaying(): Boolean =
        if (released) false else try { prepared && mp.isPlaying } catch (_: Exception) { false }

    override fun playIntent(): Boolean = !released && pendingPlayWhenReady

    override fun videoSize(): Pair<Int, Int> =
        if (released) 0 to 0 else lastVideoWidth to lastVideoHeight

    override fun bufferedPercent(): Int =
        if (released) 0 else lastBufferedPercent

    override fun isBuffering(): Boolean =
        if (released) false else lastBuffering

    override fun play() {
        if (released) return
        // v1.0.43 P1-18：未就绪的 play() 也记下来（与 pause() 对称）。
        pendingPlayWhenReady = true
        try {
            if (prepared) {
                mp.start()
                cb.onPlayingChanged(true)
            }
        } catch (_: Exception) {}
    }

    override fun pause() {
        if (released) return
        // v1.0.43 P1-18：未就绪时只记意图，不丢掉这次暂停。
        pendingPlayWhenReady = false
        try {
            if (prepared) {
                mp.pause()
                cb.onPlayingChanged(false)
            }
        } catch (_: Exception) {}
    }

    override fun seekTo(ms: Long) {
        if (released) return
        try {
            if (prepared) mp.seekTo(ms.toInt()) else pendingStartMs = ms
        } catch (_: Exception) {}
    }

    override fun setSpeed(speed: Float) {
        if (released) return
        pendingSpeed = speed
        try {
            if (prepared) mp.playbackParams = mp.playbackParams.setSpeed(speed)
        } catch (_: Exception) {}
    }

    override fun position(): Long = if (released) 0L else try { if (prepared) mp.currentPosition.toLong() else 0L } catch (_: Exception) { 0L }

    override fun duration(): Long = if (released) 0L else try { if (prepared) mp.duration.coerceAtLeast(0).toLong() else 0L } catch (_: Exception) { 0L }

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
        // v1.0.50：同一 view 且 surface 还在 → no-op（movableContentOf
        // 切屏重挂同一 view，见 shouldResetSurfaceOnAttach；detach 后
        // 再挂同一 view 时 surface 已空，照常重设）。
        if (!shouldResetSurfaceOnAttach(attachedTextureView, view, surface != null)) return
        // v1.0.46：先清掉旧视图上自己装的 listener（只清 === installedListener
        // 的那一个，v1.0.29 的规则）——旧视图销毁时的 onSurfaceTextureDestroyed
        // 回调否则会把新视图刚接上的 surface 又清掉（交接后黑屏的根因）。
        val prev = attachedTextureView
        if (prev != null && prev !== view && prev.surfaceTextureListener === installedListener) {
            try { prev.surfaceTextureListener = null } catch (_: Exception) {}
        }
        attachedTextureView = view
        // v1.0.29：listener 存一份——release 时只清自己装的（见 release）。
        val listener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) {
                // v1.0.50：重挂时 TextureView 造了个全新的空纹理——有保留
                // 的旧纹理就把它 set 回去（同一趟 getHardwareLayer 装进
                // 图层，上一帧还在队列里，画面直接回来，不等下一帧解码）。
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
                // v1.0.50：detach 时留纹理、不摘 surface——返回 false，
                // TextureView 才不释放它（AOSP destroySurface：返回 true
                // 即当场 release）；重挂时 onSurfaceTextureAvailable
                // 再把它 set 回去。切屏挪动也走这条路，surface 永不摘。
                // 纹理归 SharedVideoSurface（视图级），不在这里放；
                // 真正退出时 release()/onRelease 按守卫放（见该文件）。
                SharedVideoSurface.keepTexture(t)
                return false
            }

            override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
        }
        installedListener = listener
        view.surfaceTextureListener = listener
        // listener 挂上时 surface 可能已经可用（重组复用），不会再回调
        // onSurfaceTextureAvailable，这里直接接上。
        if (view.isAvailable) {
            try { setSurfaceFrom(view.surfaceTexture) } catch (_: Exception) {}
        }
    }

    /**
     * v1.0.27 闪退修：Surface 是原生资源，每次新建必须释放旧的——
     * 之前每次 attach 都 new Surface(t) 不释放，切台越切漏越多；
     * 释放后（released）不再接 surface，防已释放引擎上调原生方法。
     * v1.0.50：同一纹理 no-op——单视图切屏重挂同一 view 时 surface
     * 还包着这个纹理，重设等于白白黑一窗；surface 与 surfaceTexture
     * 同生同灭（清掉时两个一起空，见下）。
     */
    private fun setSurfaceFrom(texture: SurfaceTexture?) {
        if (released) return
        if (texture != null && texture === surfaceTexture) return
        try { surface?.release() } catch (_: Exception) {}
        surface = null
        surfaceTexture = null
        if (texture == null) {
            try { mp.setSurface(null) } catch (_: Exception) {}
            return
        }
        try {
            val s = Surface(texture)
            mp.setSurface(s)
            surface = s
            surfaceTexture = texture
        } catch (_: Exception) {}
    }

    /** v1.0.46：回调重绑（见 PlayEngine.rebindCallbacks）。
     * v1.0.47：换引用后立即向新 cb 回放一次当前状态（playing/缓冲/
     * 尺寸）——引擎一直在播也不会再发一次 onPlayingChanged，新屏
     * 否则从 false 起步与实际脱节（P1-2/P1-3 根因）。 */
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
        // 先断 listener（防 surface 销毁回调进已释放的引擎），再断
        // surface、放 Surface、最后放 MediaPlayer。
        // v1.0.29：只清自己装的 listener（与 ExoEngine 同款修法）——
        // TextureView 是播放页共用的，换台/换源重建引擎时旧引擎
        // release 跑在新引擎 attach 之后，无条件清 listener 会把新
        // 引擎刚装上的 listener 一并清掉，之后 surface 重建新引擎
        // 再也收不到回调，画面一直黑。
        val tv = attachedTextureView
        if (tv != null && tv.surfaceTextureListener === installedListener) {
            try { tv.surfaceTextureListener = null } catch (_: Exception) {}
        }
        installedListener = null
        attachedTextureView = null
        try { mp.setSurface(null) } catch (_: Exception) {}
        try { surface?.release() } catch (_: Exception) {}
        surface = null
        surfaceTexture = null
        try { mp.release() } catch (_: Exception) {}
    }
}
