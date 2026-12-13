package com.ayu.video

import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView

/**
 * v1.0.50：单 TextureView（movableContentOf）——竖屏内嵌与全屏共用同一
 * 个 TextureView 实例，切屏只挪容器，不重建视图、不重建 Surface。
 *
 * 为什么光 movableContentOf 不够（AOSP TextureView.java，2026-12-09 核实）：
 * - View 在新旧容器之间挪动时要经过 removeView/addView，照样走
 *   onDetachedFromWindowInternal → destroySurface()；listener 的
 *   onSurfaceTextureDestroyed 返回 true 时 SurfaceTexture 当场释放，
 *   重挂时又造一个全新的空纹理——黑窗原样回来，只是换了个 View。
 * - destroySurface 里 `shouldRelease = mListener.onSurfaceTextureDestroyed(mSurface)`，
 *   返回 false 才不释放（之后由调用方自己 release）；setSurfaceTexture(kept)
 *   会把当前纹理释放、换上 kept 的那一个，并在同一趟 getHardwareLayer() 里
 *   装进新图层（不触发 onSurfaceTextureAvailable），kept 纹理队列里还留着
 *   上一帧，画面直接回来，不等下一帧解码。这是 CameraX
 *   TextureViewImplementation 同款做法（detach 时留纹理、重挂时 set 回去）。
 * 所以本版是两件套：① 本文件管单视图 + 纹理保留（keptTexture）；
 * ② 两引擎的 listener 改成 destroy 时返回 false（留纹理、不摘 surface）、
 * available 时把 kept 纹理 set 回去（见 Engines.kt / ExoEngine.kt）。
 * 引擎只 attach 一次：切屏时 attachTextureView(同一 view) 因
 * shouldResetSurfaceOnAttach 为假直接 no-op，surface 不重设。
 *
 * 纹理归属：keptTexture 归本持有者（视图级），不归引擎——引擎重建
 * （Exo 兜底换核）时旧引擎 release 绝不能把它放了，新引擎还在往同一
 * 个纹理上画。释放只在两处：被另一个纹理替换时（keepTexture）、
 * 确认已无存活引擎时（releaseKeptTextureIfNoLiveEngine，由 movable
 * 内容 onRelease 与 PlayerScreen 退出 RELEASE 分支调）。
 * 最多留一个过期纹理：退出时 onRelease 与 dispose 的执行顺序不保证，
 * 若 onRelease 先跑（引擎还没释放）会跳过释放，等下次 keepTexture
 * 替换时再放；单个 SurfaceTexture 只占一帧缓冲，有界。
 *
 * 调用点：三个 PlayerScreen（详情内嵌、直播内嵌、全屏）都在原
 * AndroidView 位置调 surfaceContent()；同一时间只有一个 PlayerScreen
 * 挂载（内嵌只在 tab 可见/详情在栈顶时挂，见 shouldMountInlinePlayer
 * 与覆盖层），切屏那一拍新旧屏短暂共存时内容挪到后组合的那一个
 * （全屏，后于 tab 组合）。无 PlayerScreen 时内容卸载、视图销毁。
 */
object SharedVideoSurface {

    /** 单个共享 TextureView 的引用（PlayerScreen 的 textureViewRef 直接 alias 它）。 */
    val viewState: MutableState<TextureView?> = mutableStateOf(null)

    /** detach 时留下的 SurfaceTexture（视图级保留，见文件头）。 */
    @Volatile
    private var keptTexture: SurfaceTexture? = null

    fun keptTexture(): SurfaceTexture? = keptTexture

    /**
     * 留下一个 detach 时的纹理（引擎 listener 的 onSurfaceTextureDestroyed 调）——
     * 与已留的不同才替换，旧的那个当场放掉（同一时间最多留一个）。
     */
    @Synchronized
    fun keepTexture(t: SurfaceTexture?) {
        if (t == null) return
        val old = keptTexture
        keptTexture = t
        if (shouldReleaseOldTexture(old, t)) {
            try { old?.release() } catch (_: Exception) {}
        }
    }

    /**
     * 确认已无存活引擎时放掉保留的纹理（内容卸载 / 退出播放时调）——
     * 有引擎还活着时绝不能放（它可能正往这个纹理上画，或马上要 set 回去）。
     */
    @Synchronized
    fun releaseKeptTextureIfNoLiveEngine() {
        if (SharedEngineHolder.hasLiveActiveEngine()) return
        val t = keptTexture
        keptTexture = null
        try { t?.release() } catch (_: Exception) {}
    }

    /**
     * 单个共享视频画面（movableContentOf）——三个 PlayerScreen 在原
     * AndroidView 位置调它。factory 只在第一次挂载时跑（内容挪动时不重跑）；
     * update 只记引用（PlayerScreen 的 500ms 轮询与挂接 effect 读它）；
     * onRelease 只在内容彻底卸载时跑（挪动不跑），清引用并按守卫放纹理。
     */
    val surfaceContent = movableContentOf {
        AndroidView(
            factory = { c ->
                TextureView(c).also { viewState.value = it }
            },
            update = { tv ->
                viewState.value = tv
            },
            onRelease = { view ->
                if (viewState.value === view) viewState.value = null
                releaseKeptTextureIfNoLiveEngine()
            },
            modifier = Modifier.fillMaxSize(),
        )
    }
}

/**
 * v1.0.50：重挂时是否把保留的纹理 set 回去（纯函数，可单测）——kept
 * 非空且与刚造出来的 fresh 不是同一个才换；kept 为空（首次挂载）或
 * 已经是同一个（没经过 detach）都不换。参数用 Any?（JVM 单测不用构造 TextureView）。
 */
internal fun shouldRestoreKeptTexture(keptTexture: Any?, freshTexture: Any?): Boolean =
    keptTexture != null && keptTexture !== freshTexture

/**
 * v1.0.51 P0-1：restore-kept 后是否还要补 setSurfaceFrom(kept)（纯函数，
 * 可单测）——kept 非空、且引擎当前 surface 包的不是 kept 时补；同引擎
 * 交接（surface 本来就包着 kept）不补，setSurfaceFrom 同纹理本来也是 no-op。
 */
internal fun shouldSetSurfaceFromKept(keptTexture: Any?, engineSurfaceTexture: Any?): Boolean =
    keptTexture != null && keptTexture !== engineSurfaceTexture

/**
 * v1.0.51 P0-1：onSurfaceTextureAvailable 的挂接链路本体（两引擎共用）——
 * restore-kept → 引擎 surface 未包 kept 时补 setSurfaceFrom(kept) → set
 * 回视图失败时回退用新纹理。两引擎的 listener 只剩一行委托（见各自
 * attachTextureView），链路逻辑只此一份，不再两处复制、不会再改漏一边。
 *
 * v1.0.50 的 bug：restore 分支把 kept 纹理 set 回视图后直接 return、不调
 * setSurfaceFrom——同引擎交接时引擎 surface 本来就包着 kept，没事；新引擎
 * 首次挂载时 surface 还是空的，return 后引擎永久无 surface，新流只有音频、
 * 画面冻在旧流最后一帧（直播换台 / 详情内嵌换集最高频触发）。修法：restore
 * 后 surface 未包 kept 就补一次 setSurfaceFrom(kept)。
 *
 * 纹理用 Any?（与 shouldRestoreKeptTexture 同款写法，JVM 单测用普通对象
 * 当纹理替身，不用构造 Android 的 SurfaceTexture）；setViewTexture /
 * setEngineSurfaceFrom 是视图/引擎的副作用入口，生产传真实调用、测试传
 * 记录式替身——链路本体由测试直接驱动（见 Audit51PlayerTest），不断言
 * 纯函数返回值了事。
 */
internal fun handleSurfaceTextureAvailable(
    view: Any?,
    keptTexture: Any?,
    freshTexture: Any?,
    engineSurfaceTexture: Any?,
    setViewTexture: (Any) -> Unit,
    setEngineSurfaceFrom: (Any?) -> Unit,
) {
    if (view != null && shouldRestoreKeptTexture(keptTexture, freshTexture)) {
        try {
            setViewTexture(keptTexture!!)
            // v1.0.51 P0-1：set 回视图只换视图的纹理，不代表引擎 surface
            // 已包着它——新引擎首次挂载时 surface 还是空的，必须补挂一次，
            // 否则新流只有音频、画面冻在旧流最后一帧。
            if (shouldSetSurfaceFromKept(keptTexture, engineSurfaceTexture)) {
                setEngineSurfaceFrom(keptTexture)
            }
            return
        } catch (_: Exception) {
            // set 回视图失败（旧纹理已被放），回退用新纹理，与旧行为一致。
        }
    }
    setEngineSurfaceFrom(freshTexture)
}

/**
 * v1.0.50：保留的纹理被另一个替换时，旧的是否放掉（纯函数，可单测）——
 * 旧的非空且与新的不是同一个才放。
 */
internal fun shouldReleaseOldTexture(oldTexture: Any?, newTexture: Any?): Boolean =
    oldTexture != null && oldTexture !== newTexture
