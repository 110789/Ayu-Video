package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.45 内嵌播放器单测（EmbeddedPlayer.kt）。
 * 只测抽出来的纯函数 / 交接快照，不碰 Compose、手势与 Android 框架层：
 * - 全屏交接位置、断点续播起播位置是纯函数；
 * - 内嵌返回路由、控制层自动隐藏、直播状态行 / 线路轮换是纯函数；
 * - InlineHandover 快照只认同一影片同一集。
 * 手势接线（点画面呼出/隐藏、双击暂停/继续）与整页播放器一样 JVM
 * 测不了（无指针事件源），只测纯函数，写清真机验收点（见 NOTES.md §38）。
 */
class Audit45EmbeddedTest {

    // ---- 全屏交接位置（computeHandoverStartMs）----

    @Test
    fun handover_midPosition_keptExactly() {
        assertEquals(112_000L, computeHandoverStartMs(112_000L, 6424_000L))
    }

    @Test
    fun handover_zeroPosition_restarts() {
        assertEquals(0L, computeHandoverStartMs(0L, 6424_000L))
    }

    @Test
    fun handover_noDuration_restarts() {
        assertEquals(0L, computeHandoverStartMs(112_000L, 0L))
    }

    @Test
    fun handover_nearEnd_restarts() {
        // 剩不到 10 秒算看完，从头播（与 MainActivity onPlay 同规则）。
        assertEquals(0L, computeHandoverStartMs(6419_000L, 6424_000L))
        assertEquals(0L, computeHandoverStartMs(6414_000L, 6424_000L))
    }

    @Test
    fun handover_justOutsideTail_kept() {
        // 剩 10 秒整（pos == dur - 10_000）不算“剩不到 10 秒”，保留位置。
        assertEquals(6414_000L, computeHandoverStartMs(6414_000L, 6424_001L))
    }

    // ---- 断点续播起播位置（resumeStartMs）----

    @Test
    fun resume_sameEpisode_usesBreakpoint() {
        assertEquals(112_000L, resumeStartMs(112_000L, 6424_000L, 1, 1, true))
    }

    @Test
    fun resume_otherEpisode_restarts() {
        assertEquals(0L, resumeStartMs(112_000L, 6424_000L, 1, 2, true))
    }

    @Test
    fun resume_rememberOff_restarts() {
        assertEquals(0L, resumeStartMs(112_000L, 6424_000L, 1, 1, false))
    }

    @Test
    fun resume_nearEnd_restarts() {
        assertEquals(0L, resumeStartMs(6419_000L, 6424_000L, 1, 1, true))
    }

    // ---- 内嵌返回路由（decideEmbeddedBack）----

    @Test
    fun embeddedBack_panelOpen_closesPanelFirst() {
        assertEquals(EmbeddedBackAction.CLOSE_PANEL, decideEmbeddedBack(panelOpen = true))
    }

    @Test
    fun embeddedBack_noPanel_exitsDetail() {
        assertEquals(EmbeddedBackAction.EXIT_DETAIL, decideEmbeddedBack(panelOpen = false))
    }

    // ---- 内嵌控制层自动隐藏（shouldAutoHideInlineControls）----

    @Test
    fun autoHide_playingNoPanel_autoHides() {
        assertTrue(shouldAutoHideInlineControls(playing = true, panelOpen = false, locked = false))
    }

    @Test
    fun autoHide_paused_staysVisible() {
        assertFalse(shouldAutoHideInlineControls(playing = false, panelOpen = false, locked = false))
    }

    @Test
    fun autoHide_panelOpen_staysVisible() {
        assertFalse(shouldAutoHideInlineControls(playing = true, panelOpen = true, locked = false))
    }

    @Test
    fun autoHide_locked_staysVisible() {
        assertFalse(shouldAutoHideInlineControls(playing = true, panelOpen = false, locked = true))
    }

    // ---- 直播状态行与线路轮换 ----

    @Test
    fun liveStatusLine_format() {
        assertEquals("直播中 · 新闻频道 · 线路 1/3", liveStatusLine("新闻频道", 0, 3))
        assertEquals("直播中 · 新闻频道 · 线路 3/3", liveStatusLine("新闻频道", 2, 3))
    }

    @Test
    fun liveStatusLine_singleLine_showsOneOfOne() {
        assertEquals("直播中 · 新闻频道 · 线路 1/1", liveStatusLine("新闻频道", 0, 1))
    }

    @Test
    fun liveStatusLine_outOfRange_clamped() {
        assertEquals("直播中 · 新闻频道 · 线路 3/3", liveStatusLine("新闻频道", 9, 3))
    }

    @Test
    fun cycleLine_wrapsAround() {
        assertEquals(1, cycleLineIndex(0, 3))
        assertEquals(2, cycleLineIndex(1, 3))
        assertEquals(0, cycleLineIndex(2, 3))
    }

    @Test
    fun cycleLine_empty_isZero() {
        assertEquals(0, cycleLineIndex(0, 0))
    }

    @Test
    fun sameNameLineIndex_foundAndMissing() {
        val urls = listOf("http://a.m3u8", "http://b.m3u8", "http://c.m3u8")
        assertEquals(1, sameNameLineIndex(urls, "http://b.m3u8"))
        assertEquals(0, sameNameLineIndex(urls, "http://missing.m3u8"))
    }

    // ---- 交接快照（InlineHandover）----

    @Test
    fun handover_sameVideoSameEpisode_returnsPosition() {
        InlineHandover.clear()
        InlineHandover.note("mac:abc:123", 2, 45_000L, 3_600_000L)
        assertEquals(45_000L, InlineHandover.positionFor("mac:abc:123", 2))
    }

    @Test
    fun handover_otherEpisode_returnsNull() {
        InlineHandover.clear()
        InlineHandover.note("mac:abc:123", 2, 45_000L, 3_600_000L)
        assertNull(InlineHandover.positionFor("mac:abc:123", 3))
    }

    @Test
    fun handover_otherVideo_returnsNull() {
        InlineHandover.clear()
        InlineHandover.note("mac:abc:123", 2, 45_000L, 3_600_000L)
        assertNull(InlineHandover.positionFor("mac:abc:999", 2))
    }

    @Test
    fun handover_clear_empties() {
        InlineHandover.note("mac:abc:123", 2, 45_000L, 3_600_000L)
        InlineHandover.clear()
        assertNull(InlineHandover.positionFor("mac:abc:123", 2))
    }
}
