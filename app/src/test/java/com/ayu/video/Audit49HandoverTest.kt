package com.ayu.video

import android.view.TextureView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.49 切屏真重载复现测试（SharedEngineHolder 层）。
 *
 * 用户原话（2026-12-09 13:54）：“竖屏切横屏，横屏切竖屏的时候，它会
 * 加载后再自动播放”；另：进度条会有变化、切过去没声音。结论：两个方向
 * 都是真重载（加载→自动续播），复用在真机上没生效；v1.0.48 §41 真因
 * 1–6 已发版仍复现。
 *
 * 本文件把点播切换的完整时序在持有者层跑一遍。FakeEngine 只模拟
 * PlayEngine 契约（load 成功返回 true、position/duration 可控），
 * 不碰 MediaPlayer/ExoPlayer——真机解码器行为仍只能真机验。
 */
class Audit49HandoverTest {

    private class FakeEngine(
        private var cb: EngineCallbacks,
    ) : PlayEngine {
        var releasedFlag = false
        var loadCalls = 0
        var posMs = 0L
        var durMs = 0L

        override fun load(url: String, startMs: Long): Boolean {
            if (releasedFlag) return false
            loadCalls++
            return true
        }

        override fun play() {}
        override fun pause() {}
        override fun seekTo(ms: Long) { posMs = ms }
        override fun setSpeed(speed: Float) {}
        override fun position(): Long = posMs
        override fun duration(): Long = durMs
        override fun isPlaying(): Boolean = !releasedFlag
        override fun videoSize(): Pair<Int, Int> = 1920 to 1080
        override fun bufferedPercent(): Int = 100
        override fun isBuffering(): Boolean = false
        override fun attachTextureView(view: TextureView) {}
        override fun release() { releasedFlag = true }
        override fun rebindCallbacks(cb: EngineCallbacks) {
            if (releasedFlag) return
            this.cb = cb
        }

        override fun isReleased(): Boolean = releasedFlag
    }

    private val videoId = "mac:abc123"
    private val vodUrl = "http://example.com/a49-v.mp4"
    private val referer = "http://example.com/"
    private val headers = mapOf("Cookie" to "a=1")
    private val episode = 5
    private val lineIdx = 0

    @After
    fun cleanup() {
        try { SharedEngineHolder.releaseActiveEngine() } catch (_: Exception) {}
        try { SharedEngineHolder.clearInlineRestore(videoId) } catch (_: Exception) {}
        try { SharedEngineHolder.clearLiveRestore() } catch (_: Exception) {}
    }

    private fun inlineKey(engineKind: EngineKind = EngineKind.SYSTEM) =
        SharedEngineHolder.engineKeyFor(vodUrl, referer, headers, isLive = false, engineKind)

    /** 内嵌起播：acquire + load 成功 + markLoaded（PlayerScreen.kt:1918 同款）。返回（引擎， acquiring 回调）——退出处置的 hasOtherOwner 按回调引用比对，必须用同一个实例。 */
    private fun startInlinePlaying(): Pair<FakeEngine, EngineCallbacks> {
        val cb = EngineCallbacks()
        val engine = FakeEngine(cb)
        val acquired = SharedEngineHolder.acquire(inlineKey(), cb) { _, _ -> engine }
        assertTrue(acquired.reused.not())
        assertSame(engine, acquired.engine)
        assertTrue(engine.load(vodUrl, 0L))
        engine.posMs = 120_000L
        engine.durMs = 2_700_000L
        SharedEngineHolder.markLoaded(engine, vodUrl)
        assertTrue(SharedEngineHolder.isLoadedWith(engine, vodUrl))
        return engine to cb
    }

    /** goFullscreenFromInline 同款（Screens.kt:2369）：武装 + 写恢复快照。 */
    private fun goFullscreenFromInline() {
        SharedEngineHolder.noteInlineRestore(
            InlineRestore(videoId, episode, vodUrl, lineIdx, referer, headers, 120_000L),
        )
        SharedEngineHolder.armHandover(vodUrl, isLive = false)
    }

    // ---- 去程：内嵌 → 全屏 ----

    @Test
    fun forward_newAcquireFirst_reusesAndSkipsLoad() {
        // Compose 先组合新屏、后销毁旧屏：全屏 acquire 先跑。
        val (engine, inlineCb) = startInlinePlaying()
        goFullscreenFromInline()
        val fsCb = EngineCallbacks()
        val acquired = SharedEngineHolder.acquire(inlineKey(), fsCb) { _, _ -> FakeEngine(fsCb) }
        assertTrue(acquired.reused)
        assertSame(engine, acquired.engine)
        // 内嵌退出处置：武装已取 + 新屏已是拥有者 + 恢复快照待定 → RETAIN。
        val wasActive = SharedEngineHolder.isActive(engine)
        val armed = SharedEngineHolder.takeArmed(vodUrl, isLive = false)
        val hasOther = SharedEngineHolder.hasOtherOwner(engine, inlineCb)
        val restorePending = SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl)
        assertTrue(wasActive)
        assertTrue(armed)
        assertTrue(hasOther)
        assertTrue(restorePending)
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(wasActive, armed, hasOther, restorePending),
        )
        // 全屏 load effect：isLoadedWith 为真即跳过 load（load 只调过 1 次）。
        assertTrue(SharedEngineHolder.isLoadedWith(engine, vodUrl))
        assertEquals(1, engine.loadCalls)
    }

    @Test
    fun forward_disposeFirst_reusesAndSkipsLoad() {
        // 另一时序：旧屏 dispose 先跑（武装 + 恢复快照兜底，仍 RETAIN）。
        val (engine, inlineCb) = startInlinePlaying()
        goFullscreenFromInline()
        val wasActive = SharedEngineHolder.isActive(engine)
        val armed = SharedEngineHolder.takeArmed(vodUrl, isLive = false)
        val hasOther = SharedEngineHolder.hasOtherOwner(engine, inlineCb)
        val restorePending = SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl)
        assertTrue(armed)
        assertFalse(hasOther)
        assertTrue(restorePending)
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(wasActive, armed, hasOther, restorePending),
        )
        val fsCb = EngineCallbacks()
        val acquired = SharedEngineHolder.acquire(inlineKey(), fsCb) { _, _ -> FakeEngine(fsCb) }
        assertTrue(acquired.reused)
        assertSame(engine, acquired.engine)
        assertTrue(SharedEngineHolder.isLoadedWith(engine, vodUrl))
        assertEquals(1, engine.loadCalls)
    }

    // ---- 回程：全屏 → 竖屏（详情重挂）----

    @Test
    fun return_realOrdering_retainsEngine() {
        // 回程真实时序（v1.0.49 修后：详情重挂只 peek、不消费；内嵌挂载时才消费）。
        // 修复前这里是 remember(id) { takeInlineRestore(id) }——消费后处置四输入
        // 全假 → RELEASE → 详情拉完后内嵌建新引擎真重载（用户回程症状）。
        val (engine, _) = startInlinePlaying()
        goFullscreenFromInline()
        val fsCb = EngineCallbacks()
        assertTrue(SharedEngineHolder.acquire(inlineKey(), fsCb) { _, _ -> FakeEngine(fsCb) }.reused)
        // 详情重挂：只 peek，不消费——快照仍在持有者里。
        val peeked = SharedEngineHolder.peekInlineRestore(videoId)
        assertTrue(peeked != null)
        assertEquals(episode, peeked!!.episode)
        assertTrue(SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl))
        // 全屏退出处置（内嵌尚未挂载：详情未拉完、epSel 被夹到 1）：
        // armed=false（全屏不是内嵌）、hasOther=false（拥有者仍是全屏自己的 cb）、
        // restorePending=true（peek 未消费）→ 必须 RETAIN。
        val wasActive = SharedEngineHolder.isActive(engine)
        val armed = false
        val hasOther = SharedEngineHolder.hasOtherOwner(engine, fsCb)
        val restorePending = SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl)
        assertTrue(wasActive)
        assertFalse(hasOther)
        assertTrue(restorePending)
        assertEquals(
            "全屏退出处置：内嵌尚未挂载、恢复快照仍在时必须 RETAIN，否则详情拉完后内嵌" +
                "只能建新引擎真重载（进度回跳、无声、加载后自动播）",
            EngineDisposal.RETAIN,
            decideEngineDisposal(wasActive, armed, hasOther, restorePending),
        )
        // RETAIN 分支只摘拥有权，不释放引擎（PlayerScreen.kt 处置同款）。
        SharedEngineHolder.releaseOwnership(engine, fsCb)
        assertFalse(engine.releasedFlag)
        assertTrue(SharedEngineHolder.isActive(engine))
        // 详情拉完、epSel 回到恢复集，内嵌挂载：挂载 effect 消费快照，再 acquire。
        val consumed = SharedEngineHolder.takeInlineRestore(videoId)
        assertSame(peeked, consumed)
        assertFalse(SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl))
        val inlineCb = EngineCallbacks()
        val acquired = SharedEngineHolder.acquire(inlineKey(), inlineCb) { _, _ -> FakeEngine(inlineCb) }
        assertTrue(acquired.reused)
        assertSame(engine, acquired.engine)
        assertTrue(SharedEngineHolder.isLoadedWith(engine, vodUrl))
        assertEquals(1, engine.loadCalls)
        // 挂载后快照已消费；若此时再去全屏，处置靠 hasOtherOwner（内嵌是拥有者）仍 RETAIN。
        assertTrue(SharedEngineHolder.hasOtherOwner(engine, fsCb))
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(
                SharedEngineHolder.isActive(engine),
                false,
                SharedEngineHolder.hasOtherOwner(engine, fsCb),
                SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl),
            ),
        )
    }

    @Test
    fun return_abandonUnclaimed_releasesOwnerlessEngine() {
        // 详情 peek 后内嵌一直没挂、用户直接离开详情页：abandon 清掉快照，
        // 并把已无主的引擎释放——否则它在后台继续出声、快照粘到下次进详情页。
        val (engine, _) = startInlinePlaying()
        goFullscreenFromInline()
        val fsCb = EngineCallbacks()
        assertTrue(SharedEngineHolder.acquire(inlineKey(), fsCb) { _, _ -> FakeEngine(fsCb) }.reused)
        val peeked = SharedEngineHolder.peekInlineRestore(videoId)
        assertTrue(peeked != null)
        // 全屏退出处置 RETAIN（同 return_realOrdering），只摘拥有权。
        SharedEngineHolder.releaseOwnership(engine, fsCb)
        assertFalse(engine.releasedFlag)
        // 用户离开详情页、内嵌从未挂载：abandon 认领 peeked 的同一对象。
        assertTrue(SharedEngineHolder.abandonInlineRestoreIfUnclaimed(peeked))
        assertFalse(SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl))
        assertTrue(SharedEngineHolder.peekInlineRestore(videoId) == null)
        assertTrue(engine.releasedFlag)
        assertFalse(SharedEngineHolder.isActive(engine))
        // 再 abandon 同一对象是 no-op（快照已不在）。
        assertFalse(SharedEngineHolder.abandonInlineRestoreIfUnclaimed(peeked))
    }

    @Test
    fun return_abandonKeepsFreshRestore() {
        // Detail→全屏刚写下的新快照绝不能被旧 peek 的 abandon 误清：
        // abandon 按对象引用比对，只清 peek 到的同一对象。
        val (engine, _) = startInlinePlaying()
        goFullscreenFromInline()
        val peekedOld = SharedEngineHolder.peekInlineRestore(videoId)
        assertTrue(peekedOld != null)
        // 用户又从内嵌点全屏（或全屏里换集后回写）：持有者里换成新对象。
        goFullscreenFromInline()
        val peekedNew = SharedEngineHolder.peekInlineRestore(videoId)
        assertTrue(peekedNew != null)
        assertTrue(peekedNew !== peekedOld)
        assertFalse(SharedEngineHolder.abandonInlineRestoreIfUnclaimed(peekedOld))
        assertTrue(SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl))
        assertSame(peekedNew, SharedEngineHolder.peekInlineRestore(videoId))
        assertFalse(engine.releasedFlag)
    }

    @Test
    fun return_inlineMountsImmediately_retainsAndReuses() {
        // 对照：epSel 对得上、内嵌在同一重组里挂载（acquire 先跑）。
        val (engine, _) = startInlinePlaying()
        goFullscreenFromInline()
        val fsCb = EngineCallbacks()
        assertTrue(SharedEngineHolder.acquire(inlineKey(), fsCb) { _, _ -> FakeEngine(fsCb) }.reused)
        val consumed = SharedEngineHolder.takeInlineRestore(videoId)
        assertEquals(episode, consumed?.episode)
        val inlineCb = EngineCallbacks()
        val reacquired = SharedEngineHolder.acquire(inlineKey(), inlineCb) { _, _ -> FakeEngine(inlineCb) }
        assertTrue(reacquired.reused)
        assertSame(engine, reacquired.engine)
        val wasActive = SharedEngineHolder.isActive(engine)
        val hasOther = SharedEngineHolder.hasOtherOwner(engine, fsCb)
        val restorePending = SharedEngineHolder.hasPendingInlineRestore(videoId, vodUrl)
        assertTrue(hasOther)
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(wasActive, false, hasOther, restorePending),
        )
        assertTrue(SharedEngineHolder.isLoadedWith(engine, vodUrl))
        assertEquals(1, engine.loadCalls)
    }

    // ---- 去程 key 一致性：Screen.Player 传参与内嵌 PlayTarget 同值 ----

    @Test
    fun forward_fullscreenKey_matchesInlineKey() {
        // goFullscreenFromInline(target.url/referer/headers) → onPlay →
        // Screen.Player(directUrl/url, referer, headers) → PlayerScreen
        // PlayTarget(directUrl, initialReferer, initialHeaders)：三段
        // 都是原样透传，不做归一化；两端 EngineKey 必须精确相等。
        val inline = inlineKey()
        val viaPlayer = SharedEngineHolder.engineKeyFor(vodUrl, referer, headers, isLive = false, EngineKind.SYSTEM)
        assertEquals(inline, viaPlayer)
        assertTrue(inline.sameMedia(viaPlayer))
    }
}
