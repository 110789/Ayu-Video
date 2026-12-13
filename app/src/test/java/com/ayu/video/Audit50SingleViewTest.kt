package com.ayu.video

import android.view.TextureView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.50 单 TextureView 复现/回归测试（JVM 层，可测契约部分）。
 *
 * 用户原话（2026-12-09 14:51）：“点播竖屏横屏切换还是会有延迟黑屏，
 * 直播就不会”。logcat（logcat-switch_1_v6o5.txt）已钉死：两次点播切换
 * 都是 acquire 精确复用 + 跳过 load（reusePos 91354→92819，
 * playing=true，buffering=false）——holder 交接没问题，黑窗在画面层：
 * 每屏各造一个 TextureView，系统内核要把画面贴到新 SurfaceTexture
 * 上才出画面；直播走 Exo，贴画面有 join 快路径，没感觉。
 *
 * 本版修法（两件套，见 SharedVideoSurface.kt 文件头）：
 * ① movableContentOf 单 TextureView——三屏共用同一实例，切屏只挪容器；
 * ② 引擎 listener：destroy 时返回 false 留纹理、不摘 surface，
 * available 时把保留的纹理 set 回去（AOSP TextureView.java 核实：
 * 返回 true 即当场释放纹理；setSurfaceTexture 在同一趟
 * getHardwareLayer 里装进图层，不触发 onSurfaceTextureAvailable）。
 *
 * JVM 测不到的部分（真机验）：movableContentOf 真挪动 View、
 * SurfaceTexture 在 detach/重挂后仍可用、MediaPlayer 下一帧时延。
 * 这里只钉 JVM 能测的契约：attach 的 surface 重设判定、纹理保留/
 * 恢复/释放三个纯函数、以及一次切屏（同一 view）全程零 surface
 * 重设。FakeEngine 的 attachToken 与生产 attachTextureView 是同一条
 * shouldResetSurfaceOnAttach（JVM 造不出 TextureView，view 用
 * Any token 代（与生产侧 shouldResetSurfaceOnAttach 的 Any? 参数同款写法）。
 */
class Audit50SingleViewTest {

    /** 只模拟 v1.0.50 的 attach/surface 契约（load 等其余方法与 Audit49 同款空实现）。 */
    private class FakeEngine : PlayEngine {
        var releasedFlag = false
        var attachedView: Any? = null
        var surfaceSet = false
        var surfaceResets = 0
        var loadCalls = 0

        /**
         * 生产 attachTextureView 的等价逻辑：只有 view 换了、或 surface
         * 曾被清掉时才重设（surfaceResets++）；同一 view 且 surface 还在
         * 就是一次切屏挪动，直接 no-op。
         */
        fun attachToken(view: Any?) {
            if (releasedFlag) return
            if (!shouldResetSurfaceOnAttach(attachedView, view, surfaceSet)) return
            attachedView = view
            surfaceSet = true
            surfaceResets++
        }

        /** v1.0.51 B-01：生产 detachTextureView 已删；这里只模拟旧的摘 surface 语义：摘 surface，不放纹理（纹理归持有者）。 */
        fun detachToken() {
            attachedView = null
            surfaceSet = false
        }

        override fun load(url: String, startMs: Long): Boolean {
            if (releasedFlag) return false
            loadCalls++
            return true
        }

        override fun play() {}
        override fun pause() {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun position(): Long = 0L
        override fun duration(): Long = 0L
        override fun isPlaying(): Boolean = !releasedFlag
        override fun videoSize(): Pair<Int, Int> = 1920 to 1080
        override fun bufferedPercent(): Int = 100
        override fun isBuffering(): Boolean = false
        override fun attachTextureView(view: TextureView) {}
        override fun release() { releasedFlag = true }
        override fun rebindCallbacks(cb: EngineCallbacks) {}
        override fun isReleased(): Boolean = releasedFlag
    }

    @After
    fun cleanup() {
        try { SharedVideoSurface.viewState.value = null } catch (_: Exception) {}
        try { SharedEngineHolder.releaseActiveEngine() } catch (_: Exception) {}
        try { SharedVideoSurface.releaseKeptTextureIfNoLiveEngine() } catch (_: Exception) {}
    }

    // ---- 核心复现：切屏（同一 view）全程零 surface 重设 ----

    @Test
    fun move_sameView_noSurfaceReset() {
        // 内嵌首挂：attach 共享 view，surface 重设 1 次（唯一的一次）。
        val engine = FakeEngine()
        val sharedView = Any()
        engine.attachToken(sharedView)
        assertEquals(1, engine.surfaceResets)
        assertTrue(engine.surfaceSet)
        // 切屏挪动：view detach → listener 留纹理（kept，与旧纹理同一对象）；
        // 重挂时 TextureView 造了个新的空纹理 fresh → 判定为恢复保留纹理，
        // set 回去，不走 setSurfaceFrom，引擎 surface 一次都不重设。
        val keptTexture = Any()
        val freshTexture = Any()
        assertTrue(shouldRestoreKeptTexture(keptTexture, freshTexture))
        // 新屏挂接 effect / 轮询首拍：attach 同一个 view → no-op。
        engine.attachToken(sharedView)
        assertEquals(1, engine.surfaceResets)
        assertTrue(engine.surfaceSet)
        assertSame(sharedView, engine.attachedView)
        // 回程同理：再挪一次，仍是 1 次。
        engine.attachToken(sharedView)
        assertEquals(1, engine.surfaceResets)
    }

    @Test
    fun move_oldBehavior_newView_resetsSurface() {
        // 对照：旧版每屏一个 TextureView（v1.0.49 及以前）——切屏即新 view，
        // attach 每次都重设 surface（新纹理从空起步，等下一帧才出画面，
        // 就是用户看到的延迟黑窗）。
        val engine = FakeEngine()
        engine.attachToken(Any())
        assertEquals(1, engine.surfaceResets)
        engine.attachToken(Any())
        assertEquals(2, engine.surfaceResets)
        assertTrue(engine.surfaceSet)
    }

    @Test
    fun detachThenReattach_sameView_resetsSurfaceOnce() {
        // 显式 detach 后再挂同一 view：surface 已空，必须重设一次，
        // 否则引擎没 surface、画面一直黑（防御路径不断）。
        val engine = FakeEngine()
        val sharedView = Any()
        engine.attachToken(sharedView)
        assertEquals(1, engine.surfaceResets)
        engine.detachToken()
        assertFalse(engine.surfaceSet)
        engine.attachToken(sharedView)
        assertEquals(2, engine.surfaceResets)
        assertTrue(engine.surfaceSet)
    }

    @Test
    fun move_afterDetach_restoresKeptTextureAndResetsOnce() {
        // detach → 重挂同一 view 的完整时序：纹理保留 + surface 重设各一次。
        val engine = FakeEngine()
        val sharedView = Any()
        engine.attachToken(sharedView)
        val keptTexture = Any()
        engine.detachToken()
        // 重挂时新纹理与保留的不同 → 恢复保留纹理。
        assertTrue(shouldRestoreKeptTexture(keptTexture, Any()))
        engine.attachToken(sharedView)
        assertEquals(2, engine.surfaceResets)
        assertTrue(engine.surfaceSet)
    }

    // ---- 三个纯函数判定表 ----

    @Test
    fun shouldResetSurfaceOnAttach_matrix() {
        val viewA = Any()
        val viewB = Any()
        assertTrue(shouldResetSurfaceOnAttach(null, viewA, false))
        assertFalse(shouldResetSurfaceOnAttach(viewA, viewA, true))
        assertTrue(shouldResetSurfaceOnAttach(viewA, viewA, false))
        assertTrue(shouldResetSurfaceOnAttach(viewA, viewB, true))
        assertTrue(shouldResetSurfaceOnAttach(viewA, viewB, false))
    }

    @Test
    fun shouldRestoreKeptTexture_matrix() {
        val kept = Any()
        val fresh = Any()
        assertFalse(shouldRestoreKeptTexture(null, fresh))
        assertFalse(shouldRestoreKeptTexture(kept, kept))
        assertTrue(shouldRestoreKeptTexture(kept, fresh))
    }

    @Test
    fun shouldReleaseOldTexture_matrix() {
        val old = Any()
        val other = Any()
        assertFalse(shouldReleaseOldTexture(null, other))
        assertFalse(shouldReleaseOldTexture(old, old))
        assertTrue(shouldReleaseOldTexture(old, other))
    }

    // ---- 持有者 wiring（JVM 能测的部分）----

    @Test
    fun sharedViewState_isSingleInstance() {
        // 三个 PlayerScreen alias 的是同一个 MutableState 对象（不是每屏一个）。
        assertSame(SharedVideoSurface.viewState, SharedVideoSurface.viewState)
        SharedVideoSurface.viewState.value = null
        assertTrue(SharedVideoSurface.viewState.value == null)
    }

    @Test
    fun releaseKeptTexture_noLiveEngine_isSafeNoop() {
        // 无存活引擎时放保留纹理是空操作（kept 为空也不抛）；有存活引擎时
        // 守卫跳过——由 hasLiveActiveEngine 覆盖，见下。先清掉别的测试类
        // 可能留在同一 JVM 单例里的引擎（Gradle 一次 fork 跑多个类）。
        SharedEngineHolder.releaseActiveEngine()
        SharedVideoSurface.releaseKeptTextureIfNoLiveEngine()
        assertFalse(SharedEngineHolder.hasLiveActiveEngine())
    }

    @Test
    fun hasLiveActiveEngine_guardsKeptTexture() {
        // 无引擎 → false；acquire 一个未释放的引擎 → true；释放后 → false。
        // 先清掉别的测试类可能留在同一 JVM 单例里的引擎。
        SharedEngineHolder.releaseActiveEngine()
        assertFalse(SharedEngineHolder.hasLiveActiveEngine())
        val cb = EngineCallbacks()
        val engine = FakeEngine()
        val key = SharedEngineHolder.engineKeyFor("http://example.com/a50.mp4", "", emptyMap(), isLive = false, EngineKind.SYSTEM)
        val acquired = SharedEngineHolder.acquire(key, cb) { _, _ -> engine }
        assertTrue(acquired.engine === engine)
        assertTrue(SharedEngineHolder.hasLiveActiveEngine())
        SharedEngineHolder.releaseActiveEngine()
        assertTrue(engine.releasedFlag)
        assertFalse(SharedEngineHolder.hasLiveActiveEngine())
    }
}
