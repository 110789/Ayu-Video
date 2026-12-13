package com.ayu.video

import android.view.TextureView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.48 引擎/持有者层单测（SharedEngineHolder.kt、Engines.kt）。
 * 修 1b（useExo 翻转不逼重建）+ 修 3（看门狗下限，见 Audit48PlayerTest）
 * + detach view 身份守卫（可选小项）。
 */
class Audit48EngineTest {

    /** 最小测试替身（与 Audit47EngineTest.FakeEngine 同款契约，只留本文件要用的部分）。 */
    private class FakeEngine(
        private var cb: EngineCallbacks,
    ) : PlayEngine {
        var releasedFlag = false
        var loadCalls = 0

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
        override fun isPlaying(): Boolean = false
        override fun videoSize(): Pair<Int, Int> = 0 to 0
        override fun bufferedPercent(): Int = 0
        override fun isBuffering(): Boolean = false
        override fun attachTextureView(view: TextureView) {}
        override fun release() { releasedFlag = true }
        override fun rebindCallbacks(cb: EngineCallbacks) {
            if (releasedFlag) return
            this.cb = cb
        }

        override fun isReleased(): Boolean = releasedFlag
    }

    private val vodUrl = "http://example.com/a48-v.mp4"
    private val liveUrl = "http://example.com/a48-live.m3u8"

    @After
    fun cleanup() {
        // 持有者是 App 级单例：每测收尾清掉本测留下的 active 引擎与兜底记录，
        // 不污染别的测试。
        try { SharedEngineHolder.releaseActiveEngine() } catch (_: Exception) {}
        try { SharedEngineHolder.clearExoFallback(vodUrl, isLive = false) } catch (_: Exception) {}
        try { SharedEngineHolder.clearExoFallback(liveUrl, isLive = true) } catch (_: Exception) {}
        try { SharedEngineHolder.clearLiveRestore() } catch (_: Exception) {}
    }

    private fun key(
        url: String,
        referer: String = "",
        headers: Map<String, String> = emptyMap(),
        isLive: Boolean = false,
        engineKind: EngineKind = EngineKind.SYSTEM,
    ) = SharedEngineHolder.engineKeyFor(url, referer, headers, isLive, engineKind)

    // ---- 修 1b：EngineKey.sameMedia（只认媒体四项，忽略 useExo）----

    @Test
    fun sameMedia_useExoFlip_true() {
        // 直播探针落地使 useExo 翻转（默认 Exo → PLAYABLE 后系统内核）：
        // 媒体没变，仍是同一路。
        val a = EngineKey(vodUrl, "http://example.com/", mapOf("X" to "1"), isLive = true, engineKind = EngineKind.EXO)
        val b = EngineKey(vodUrl, "http://example.com/", mapOf("X" to "1"), isLive = true, engineKind = EngineKind.SYSTEM)
        assertTrue(a.sameMedia(b))
        assertTrue(b.sameMedia(a))
    }

    @Test
    fun sameMedia_identical_true() {
        val a = key(vodUrl, engineKind = EngineKind.SYSTEM)
        assertTrue(a.sameMedia(key(vodUrl, engineKind = EngineKind.SYSTEM)))
    }

    @Test
    fun sameMedia_urlDiff_false() {
        assertFalse(key(vodUrl).sameMedia(key("http://example.com/other.mp4")))
    }

    @Test
    fun sameMedia_refererDiff_false() {
        assertFalse(key(vodUrl, referer = "http://a.example/").sameMedia(key(vodUrl, referer = "http://b.example/")))
    }

    @Test
    fun sameMedia_headersDiff_false() {
        assertFalse(
            key(vodUrl, headers = mapOf("Cookie" to "a=1")).sameMedia(key(vodUrl, headers = emptyMap())),
        )
    }

    @Test
    fun sameMedia_isLiveDiff_false() {
        assertFalse(key(vodUrl, isLive = false).sameMedia(key(vodUrl, isLive = true)))
    }

    // ---- 修 1b：acquire 按 sameMedia 复用（useExo 翻转不新建）----

    @Test
    fun acquire_sameMediaUseExoFlip_reusesEngine() {
        val cb1 = EngineCallbacks()
        val cb2 = EngineCallbacks()
        val fake1 = FakeEngine(cb1)
        val fake2 = FakeEngine(cb2)
        var factoryCalls = 0
        val first = SharedEngineHolder.acquire(key(liveUrl, engineKind = EngineKind.EXO), cb1) { _, _ ->
            factoryCalls++
            fake1
        }
        assertFalse(first.reused)
        assertEquals(1, factoryCalls)
        // 探针落地：同一地址、同一媒体，只 useExo 翻成 false——必须复用同一引擎，
        // factory 不再调（旧行为：精确 key 不中即新建，真重缓冲）。
        val second = SharedEngineHolder.acquire(key(liveUrl, engineKind = EngineKind.SYSTEM), cb2) { _, _ ->
            factoryCalls++
            fake2
        }
        assertTrue(second.reused)
        assertSame(fake1, second.engine)
        assertEquals(1, factoryCalls)
        // 拥有者已换成新 composable。
        assertTrue(SharedEngineHolder.hasOtherOwner(fake1, cb1))
        assertFalse(SharedEngineHolder.hasOtherOwner(fake1, cb2))
    }

    @Test
    fun acquire_sameMediaReleasedEngine_notReused() {
        // 同媒体但旧引擎已释放：不复用，新建。
        val cb1 = EngineCallbacks()
        val cb2 = EngineCallbacks()
        val fake1 = FakeEngine(cb1)
        SharedEngineHolder.acquire(key(vodUrl, engineKind = EngineKind.SYSTEM), cb1) { _, _ -> fake1 }
        fake1.release()
        val fake2 = FakeEngine(cb2)
        val second = SharedEngineHolder.acquire(key(vodUrl, engineKind = EngineKind.EXO), cb2) { _, _ -> fake2 }
        assertFalse(second.reused)
        assertSame(fake2, second.engine)
    }

    @Test
    fun acquire_differentMedia_notReused() {
        // 媒体真变了（换台/换源）：useExo 相同也不复用。
        val cb1 = EngineCallbacks()
        val cb2 = EngineCallbacks()
        val fake1 = FakeEngine(cb1)
        SharedEngineHolder.acquire(key(vodUrl, engineKind = EngineKind.SYSTEM), cb1) { _, _ -> fake1 }
        val fake2 = FakeEngine(cb2)
        val second = SharedEngineHolder.acquire(
            key("http://example.com/a48-other.mp4", engineKind = EngineKind.SYSTEM),
            cb2,
        ) { _, _ -> fake2 }
        assertFalse(second.reused)
        assertSame(fake2, second.engine)
    }

    // ---- 修 1b：invalidate 按 sameMedia 清引用 ----

    @Test
    fun invalidate_sameMediaKey_clearsActive() {
        val cb1 = EngineCallbacks()
        val fake1 = FakeEngine(cb1)
        SharedEngineHolder.acquire(key(vodUrl, engineKind = EngineKind.SYSTEM), cb1) { _, _ -> fake1 }
        // 翻转后的 key 也能清掉旧引用（旧行为：精确 key 不等，清不掉，
        // acquire 会复用已失效的旧引擎）。
        SharedEngineHolder.invalidate(key(vodUrl, engineKind = EngineKind.EXO))
        val cb2 = EngineCallbacks()
        val fake2 = FakeEngine(cb2)
        val second = SharedEngineHolder.acquire(key(vodUrl, engineKind = EngineKind.EXO), cb2) { _, _ -> fake2 }
        assertFalse(second.reused)
        assertSame(fake2, second.engine)
    }

    // ---- 修 2 的前置条件：isLoadedWith（复用分支的判定）----

    @Test
    fun isLoadedWith_markLoadedRoundTrip() {
        // load() 返回 true 才 markLoaded（v1.0.47 P1-1）；标过即复用判定为真，
        // 复用分支据此无条件跳过净化 + load（修 2，不再看位置/时长是否为 0）。
        val cb = EngineCallbacks()
        val engine = SharedEngineHolder.acquire(key(vodUrl), cb) { _, _ -> FakeEngine(cb) }.engine
        assertFalse(SharedEngineHolder.isLoadedWith(engine, vodUrl))
        SharedEngineHolder.markLoaded(engine, vodUrl)
        assertTrue(SharedEngineHolder.isLoadedWith(engine, vodUrl))
        assertFalse(SharedEngineHolder.isLoadedWith(engine, "http://example.com/other.mp4"))
    }

}
