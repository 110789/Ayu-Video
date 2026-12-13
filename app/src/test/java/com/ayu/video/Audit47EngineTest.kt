package com.ayu.video

import android.view.TextureView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.47 引擎/持有者层单测（SharedEngineHolder.kt、Engines.kt、ExoEngine.kt）。
 * 只测 JVM 能跑的部分：持有者的纯逻辑 + 新 API 的行为契约。
 * MediaPlayer/ExoPlayer 的真行为在 JVM 上测不了（无 Android 运行时），
 * 所以第 6 项的状态拉取只测到“持有者重绑时新 cb 收到回放”的接线（用
 * 与真实引擎同款回放逻辑的 FakeEngine），第 7 项的 RTMP 分支只测到
 * isUnsupportedLiveScheme 这一纯逻辑判据；真机验收点见汇报。
 */
class Audit47EngineTest {

    /** 与真实引擎同款回放逻辑的测试替身（见 SysEngine/ExoEngine.rebindCallbacks）。 */
    private class FakeEngine(
        private var cb: EngineCallbacks,
        var playing: Boolean = false,
        var size: Pair<Int, Int> = 0 to 0,
        var buffered: Int = 0,
        var buffering: Boolean = false,
        var loadResult: Boolean = true,
    ) : PlayEngine {
        var releasedFlag = false
        var loadCalls = 0
        var lastLoadUrl = ""

        override fun load(url: String, startMs: Long): Boolean {
            if (releasedFlag) return false
            loadCalls++
            lastLoadUrl = url
            return loadResult
        }

        override fun play() { if (!releasedFlag) playing = true }
        override fun pause() { if (!releasedFlag) playing = false }
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun position(): Long = 0L
        override fun duration(): Long = 0L
        override fun isPlaying(): Boolean = if (releasedFlag) false else playing
        override fun videoSize(): Pair<Int, Int> = if (releasedFlag) 0 to 0 else size
        override fun bufferedPercent(): Int = if (releasedFlag) 0 else buffered
        override fun isBuffering(): Boolean = if (releasedFlag) false else buffering
        override fun attachTextureView(view: TextureView) {}
        override fun release() { releasedFlag = true }
        override fun rebindCallbacks(cb: EngineCallbacks) {
            if (releasedFlag) return
            this.cb = cb
            try { cb.onPlayingChanged(isPlaying()) } catch (_: Exception) {}
            try { cb.onBuffering(isBuffering()) } catch (_: Exception) {}
            try {
                val (w, h) = videoSize()
                cb.onVideoSizeChanged(w, h)
            } catch (_: Exception) {}
        }

        override fun isReleased(): Boolean = releasedFlag
    }

    private val vodUrl = "http://example.com/a47-v.mp4"
    private val liveUrl = "http://example.com/a47-live.m3u8"

    @After
    fun cleanup() {
        // 持有者是 App 级单例：每测收尾清掉本测留下的 active 引擎与兜底记录，
        // 不污染别的测试（Audit46 同文件外的测试也一样）。
        try { SharedEngineHolder.releaseActiveEngine() } catch (_: Exception) {}
        try { SharedEngineHolder.clearExoFallback(vodUrl, isLive = false) } catch (_: Exception) {}
        try { SharedEngineHolder.clearExoFallback(liveUrl, isLive = true) } catch (_: Exception) {}
        try { SharedEngineHolder.clearLiveRestore() } catch (_: Exception) {}
    }

    private fun key(url: String, isLive: Boolean = false) =
        SharedEngineHolder.engineKeyFor(url, "", emptyMap(), isLive, EngineKind.SYSTEM)

    private fun acquireFake(url: String, cb: EngineCallbacks, fake: FakeEngine): FakeEngine {
        val r = SharedEngineHolder.acquire(key(url), cb) { _, _ -> fake }
        return r.engine as FakeEngine
    }

    // ---- 第 1 项：粘性接管标志已删，hasOtherOwner 是即时判据 ----

    @Test
    fun disposal_reuseSequence_notSticky() {
        // 新建 → 复用 → 旧 cb 处置 RETAIN → 新 cb 处置 RELEASE；
        // 再复用一次 → 旧 cb 处置 RETAIN → 新 cb 处置 RELEASE。
        // v1.0.46 的 currentTakeover 在第二次复用后仍为 true，第二轮的
        // 新 cb 处置会误判 RETAIN；即时判据下两轮都正确。
        val cb1 = EngineCallbacks()
        val cb2 = EngineCallbacks()
        val cb3 = EngineCallbacks()
        val fake = FakeEngine(cb1)
        val engine = acquireFake(vodUrl, cb1, fake)
        assertFalse(SharedEngineHolder.hasOtherOwner(engine, cb1))

        // 第一轮复用：拥有者换成 cb2。
        SharedEngineHolder.acquire(key(vodUrl), cb2) { _, _ -> FakeEngine(cb2) }
        assertTrue(SharedEngineHolder.hasOtherOwner(engine, cb1))
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(true, false, SharedEngineHolder.hasOtherOwner(engine, cb1), false),
        )
        assertFalse(SharedEngineHolder.hasOtherOwner(engine, cb2))
        assertEquals(
            EngineDisposal.RELEASE,
            decideEngineDisposal(true, false, SharedEngineHolder.hasOtherOwner(engine, cb2), false),
        )

        // 第二轮复用：拥有者换成 cb3，上一轮的新 cb（cb2）现在是“旧 cb”。
        SharedEngineHolder.acquire(key(vodUrl), cb3) { _, _ -> FakeEngine(cb3) }
        assertTrue(SharedEngineHolder.hasOtherOwner(engine, cb2))
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(true, false, SharedEngineHolder.hasOtherOwner(engine, cb2), false),
        )
        assertFalse(SharedEngineHolder.hasOtherOwner(engine, cb3))
        assertEquals(
            EngineDisposal.RELEASE,
            decideEngineDisposal(true, false, SharedEngineHolder.hasOtherOwner(engine, cb3), false),
        )
    }

    @Test
    fun hasOtherOwner_noOwnerOrNotActive_false() {
        val cb1 = EngineCallbacks()
        val cb2 = EngineCallbacks()
        val engine = acquireFake(vodUrl, cb1, FakeEngine(cb1))
        // 拥有者放权后（无主），谁处置都不是“还有别人在等”。
        SharedEngineHolder.releaseOwnership(engine, cb1)
        assertFalse(SharedEngineHolder.hasOtherOwner(engine, cb1))
        assertFalse(SharedEngineHolder.hasOtherOwner(engine, cb2))
        // 引擎不再是 active 后同样为 false。
        SharedEngineHolder.releaseActiveEngine()
        assertFalse(SharedEngineHolder.hasOtherOwner(engine, cb1))
    }

    // ---- 第 2 项：孤儿兜底 ----

    @Test
    fun releaseOwnership_clearsHeartbeat_releaseIfOrphanedFreesImmediately() {
        val cb = EngineCallbacks()
        val engine = acquireFake(vodUrl, cb, FakeEngine(cb))
        // 有主时不是孤儿，不释放。
        assertFalse(SharedEngineHolder.releaseIfOrphaned())
        assertFalse(engine.isReleased())
        // 放拥有权后心跳被置 0（v1.0.47），失联清理立即生效，不用等 30 秒。
        SharedEngineHolder.releaseOwnership(engine, cb)
        assertTrue(SharedEngineHolder.releaseIfOrphaned())
        assertTrue(engine.isReleased())
        // 已清掉，再调返回 false。
        assertFalse(SharedEngineHolder.releaseIfOrphaned())
    }

    // ---- 第 3 项：直播恢复标志可清 ----

    @Test
    fun clearLiveRestore_dropsPendingRestore() {
        SharedEngineHolder.noteLiveRestore(liveUrl)
        assertTrue(SharedEngineHolder.hasPendingLiveRestore(liveUrl))
        SharedEngineHolder.clearLiveRestore()
        assertFalse(SharedEngineHolder.hasPendingLiveRestore(liveUrl))
        assertNull(SharedEngineHolder.takeLiveRestore())
    }

    // ---- 第 5 项：Exo 兜底名单在持有者层 ----

    @Test
    fun exoFallback_vodNoteClearIsExo() {
        assertFalse(SharedEngineHolder.isExoFallback(vodUrl, isLive = false))
        assertFalse(needsExoEngine(false, vodUrl, null))
        SharedEngineHolder.noteExoFallback("  $vodUrl  ", isLive = false)
        assertTrue(SharedEngineHolder.isExoFallback(vodUrl, isLive = false))
        assertTrue(needsExoEngine(false, vodUrl, null))
        // 别的地址不受影响；点播名单不影响直播判定。
        assertFalse(needsExoEngine(false, "http://example.com/other.mp4", null))
        assertFalse(SharedEngineHolder.isExoFallback(vodUrl, isLive = true))
        // 只清这一个地址。
        SharedEngineHolder.clearExoFallback(vodUrl, isLive = false)
        assertFalse(SharedEngineHolder.isExoFallback(vodUrl, isLive = false))
        assertFalse(needsExoEngine(false, vodUrl, null))
    }

    @Test
    fun exoFallback_liveProbeAndFallback() {
        // 点播 FLV 探针结论也不改点播默认（仍系统内核，见 ExoEngineTest 同款）。
        assertFalse(
            needsExoEngine(
                false,
                "http://example.com/v.flv",
                ProbeResult(ProbeVerdict.FLV, "FLV"),
            ),
        )
        // 直播：FLV 探针结论走 Exo；PLAYABLE 结论不走；兜底名单可补。
        assertTrue(
            needsExoEngine(
                true,
                liveUrl,
                ProbeResult(ProbeVerdict.FLV, "FLV"),
            ),
        )
        assertFalse(
            needsExoEngine(
                true,
                liveUrl,
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
            ),
        )
        SharedEngineHolder.noteExoFallback(liveUrl, isLive = true)
        assertTrue(
            needsExoEngine(
                true,
                liveUrl,
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
            ),
        )
        SharedEngineHolder.clearExoFallback(liveUrl, isLive = true)
        assertFalse(
            needsExoEngine(
                true,
                liveUrl,
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
            ),
        )
    }

    // ---- 第 6 项：引擎状态可拉取 + 重绑回放（FakeEngine 侧的契约） ----

    @Test
    fun engineState_fakeReportsCurrentValues() {
        val fake = FakeEngine(EngineCallbacks(), playing = true, size = 1280 to 720, buffered = 80, buffering = true)
        assertTrue(fake.isPlaying())
        assertEquals(1280 to 720, fake.videoSize())
        assertEquals(80, fake.bufferedPercent())
        assertTrue(fake.isBuffering())
        // 释放后返回安全默认值。
        fake.release()
        assertFalse(fake.isPlaying())
        assertEquals(0 to 0, fake.videoSize())
        assertEquals(0, fake.bufferedPercent())
        assertFalse(fake.isBuffering())
    }

    @Test
    fun rebind_replaysCurrentStateToNewCallbacks() {
        // 复用 acquire 时新 cb 应立即收到一次当前状态回放（playing/
        // 缓冲/尺寸），而不是等下一次状态翻转——这就是 P1-2/P1-3 的修法。
        val cb1 = EngineCallbacks()
        val fake = FakeEngine(cb1, playing = true, size = 1920 to 1080, buffered = 100, buffering = false)
        acquireFake(vodUrl, cb1, fake)
        var replayedPlaying: Boolean? = null
        var replayedBuffering: Boolean? = null
        var replayedSize: Pair<Int, Int>? = null
        val cb2 = EngineCallbacks().apply {
            onPlayingChanged = { replayedPlaying = it }
            onBuffering = { replayedBuffering = it }
            onVideoSizeChanged = { w, h -> replayedSize = w to h }
        }
        SharedEngineHolder.acquire(key(vodUrl), cb2) { _, _ -> FakeEngine(cb2) }
        assertEquals(true, replayedPlaying)
        assertEquals(false, replayedBuffering)
        assertEquals(1920 to 1080, replayedSize)
    }

    // ---- 第 7 项：load() 返回 Boolean ----

    @Test
    fun load_returnsBoolean() {
        val ok = FakeEngine(EngineCallbacks(), loadResult = true)
        assertTrue(ok.load(vodUrl, 0L))
        assertEquals(1, ok.loadCalls)
        val bad = FakeEngine(EngineCallbacks(), loadResult = false)
        assertFalse(bad.load(vodUrl, 0L))
        assertEquals(vodUrl, bad.lastLoadUrl)
    }

    @Test
    fun load_rtmpScheme_unsupportedPureLogic() {
        // ExoEngine.load() 的 RTMP/RTSP 分支返回 false（P1-1）：真播放器
        // 在 JVM 上建不出来，这里只测分支的纯逻辑判据——协议本身不支持。
        assertTrue(isUnsupportedLiveScheme("rtmp://example.com/live"))
        assertTrue(isUnsupportedLiveScheme("RTSP://example.com/live"))
        assertFalse(isUnsupportedLiveScheme("http://example.com/live.flv"))
        assertFalse(isUnsupportedLiveScheme("https://example.com/live.m3u8"))
    }

    // ---- 第 10 项：看门狗计时起点随引擎走 ----

    @Test
    fun loadStartMs_markLoadedRecordsStart() {
        val cb = EngineCallbacks()
        val engine = acquireFake(vodUrl, cb, FakeEngine(cb))
        val before = System.currentTimeMillis()
        SharedEngineHolder.markLoaded(engine, vodUrl)
        val start = SharedEngineHolder.loadStartMs()
        assertTrue(start >= before)
        assertTrue(start <= System.currentTimeMillis())
    }
}
