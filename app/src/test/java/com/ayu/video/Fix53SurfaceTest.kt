package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.53 共享画面（movableContentOf）回归单测：P0-1 链路本体。
 *
 * 从 v1.0.51 的 Audit51PlayerTest 移植 P0-1 部分（只测 JVM 能跑的部分）：
 * 驱动真实 handleSurfaceTextureAvailable（不是只断言纯函数返回值）——
 * 新引擎首次挂载 + kept 非空时，视图 set 回 kept 后引擎必须补
 * setSurfaceFrom(kept)，否则新流只有音频、画面冻在旧流最后一帧
 * （v1.0.50 的原 bug，直播换台 / 详情内嵌换集最高频触发）。
 * 切屏时序本身（movableContentOf 真挪动 View）JVM 测不到，真机验。
 */
class Fix53SurfaceTest {


    // ================= P0-1：handleSurfaceTextureAvailable =================

    /** 记录式替身：setViewTexture / setEngineSurfaceFrom 各记一次调用参数。 */
    private class RecordingSurface(var throwOnSetView: Boolean = false) {
        val viewSets = mutableListOf<Any>()
        val engineSets = mutableListOf<Any?>()
    }

    private fun runHandler(
        kept: Any?,
        fresh: Any?,
        engineTex: Any?,
        viewPresent: Boolean = true,
        throwOnSetView: Boolean = false,
    ): RecordingSurface {
        val rec = RecordingSurface(throwOnSetView)
        handleSurfaceTextureAvailable(
            view = if (viewPresent) Any() else null,
            keptTexture = kept,
            freshTexture = fresh,
            engineSurfaceTexture = engineTex,
            setViewTexture = { t ->
                if (rec.throwOnSetView) throw IllegalStateException("kept texture released")
                rec.viewSets.add(t)
            },
            setEngineSurfaceFrom = { t -> rec.engineSets.add(t) },
        )
        return rec
    }

    @Test
    fun p0_freshEngine_keptNonEmpty_setsEngineToKeptAndRestoresView() {
        // 新引擎首次挂载（surface 还是空）+ kept 非空：视图 set 回 kept，
        // 引擎必须补 setSurfaceFrom(kept)，否则新流只有音频、画面冻在旧流
        // 最后一帧（v1.0.50 的原 bug）。
        val kept = Any()
        val fresh = Any()
        val rec = runHandler(kept = kept, fresh = fresh, engineTex = null)
        assertEquals(listOf(kept), rec.viewSets)
        assertEquals(listOf<Any?>(kept), rec.engineSets)
    }

    @Test
    fun p0_engineOnOtherTexture_keptNonEmpty_retargetsEngineToKept() {
        // 引擎 surface 包着别的纹理（轮询先 attach 了 fresh）+ kept 非空：
        // 同样要补 setSurfaceFrom(kept)，把引擎拉回 kept。
        val kept = Any()
        val fresh = Any()
        val other = Any()
        val rec = runHandler(kept = kept, fresh = fresh, engineTex = other)
        assertEquals(listOf(kept), rec.viewSets)
        assertEquals(listOf<Any?>(kept), rec.engineSets)
    }

    @Test
    fun p0_sameEngineReattach_noEngineSet_viewStillRestored() {
        // 同引擎交接（surface 本来就包着 kept）：不补 setSurfaceFrom
        //（setSurfaceFrom 同纹理本来也是 no-op），视图仍 set 回 kept。
        val kept = Any()
        val fresh = Any()
        val rec = runHandler(kept = kept, fresh = fresh, engineTex = kept)
        assertEquals(listOf(kept), rec.viewSets)
        assertTrue(rec.engineSets.isEmpty())
    }

    @Test
    fun p0_keptNull_freshToEngine() {
        // 首次挂载 kept 为空：直接用新纹理，不碰视图。
        val fresh = Any()
        val rec = runHandler(kept = null, fresh = fresh, engineTex = null)
        assertTrue(rec.viewSets.isEmpty())
        assertEquals(listOf<Any?>(fresh), rec.engineSets)
    }

    @Test
    fun p0_setViewThrows_engineFallsBackToFresh() {
        // set 回视图失败（旧纹理已被放）：回退用新纹理，与旧行为一致。
        val kept = Any()
        val fresh = Any()
        val rec = runHandler(kept = kept, fresh = fresh, engineTex = null, throwOnSetView = true)
        assertTrue(rec.viewSets.isEmpty())
        assertEquals(listOf<Any?>(fresh), rec.engineSets)
    }

    @Test
    fun p0_keptIsFresh_freshPath() {
        // kept 就是 fresh（没经过 detach）：不换纹理，直接走新纹理。
        val fresh = Any()
        val rec = runHandler(kept = fresh, fresh = fresh, engineTex = null)
        assertTrue(rec.viewSets.isEmpty())
        assertEquals(listOf<Any?>(fresh), rec.engineSets)
    }

    @Test
    fun p0_viewNull_freshToEngine() {
        // 视图引用已空：不尝试 set 回去，直接用新纹理。
        val kept = Any()
        val fresh = Any()
        val rec = runHandler(kept = kept, fresh = fresh, engineTex = null, viewPresent = false)
        assertTrue(rec.viewSets.isEmpty())
        assertEquals(listOf<Any?>(fresh), rec.engineSets)
    }

    @Test
    fun p0_shouldSetSurfaceFromKept_matrix() {
        assertFalse(shouldSetSurfaceFromKept(null, null))
        assertFalse(shouldSetSurfaceFromKept(null, Any()))
        val kept = Any()
        assertFalse(shouldSetSurfaceFromKept(kept, kept))
        assertTrue(shouldSetSurfaceFromKept(kept, null))
        assertTrue(shouldSetSurfaceFromKept(kept, Any()))
    }

}
