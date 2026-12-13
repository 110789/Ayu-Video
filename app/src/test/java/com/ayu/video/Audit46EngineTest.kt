package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.46 共享引擎单测（SharedEngineHolder.kt）。
 * 只测抽出来的纯函数 / 持有者的纯数据部分，不碰 Compose、手势、
 * MediaPlayer/ExoPlayer 与 TextureView：
 * - 引擎 key：同一目标复用、任一分量不同就新建；
 * - 退出处置：被替换的直接释放，武装/接管/待恢复三者任一成立就保留；
 * - Surface 交接状态机：摘画面不杀解码器，释放后挂接是空操作；
 * - 心跳过期、交接武装、内嵌恢复快照的匹配口径；
 * - 返回路由新语义：横屏返回直接退出播放页回内嵌。
 * TextureView 跨 composable 换父、引擎复用后零重缓冲、画中画展开回
 * 内嵌这些接线本身 JVM 测不了（无 TextureView/无 Activity），只测
 * 纯函数，写清真机验收点（见汇报）。
 */
class Audit46EngineTest {

    // ---- 引擎 key（EngineKey）----

    @Test
    fun engineKey_sameTarget_equal() {
        val a = EngineKey("http://a.m3u8", "http://ref", mapOf("Cookie" to "x=1"), false, EngineKind.SYSTEM)
        val b = EngineKey("http://a.m3u8", "http://ref", mapOf("Cookie" to "x=1"), false, EngineKind.SYSTEM)
        assertEquals(a, b)
    }

    @Test
    fun engineKey_differentUrl_notEqual() {
        val a = EngineKey("http://a.m3u8", "", emptyMap(), false, EngineKind.SYSTEM)
        val b = EngineKey("http://b.m3u8", "", emptyMap(), false, EngineKind.SYSTEM)
        assertFalse(a == b)
    }

    @Test
    fun engineKey_differentHeaders_notEqual() {
        // 只换 Cookie 不换地址也是新引擎（防盗链的站会 403）。
        val a = EngineKey("http://a.m3u8", "", mapOf("Cookie" to "x=1"), false, EngineKind.SYSTEM)
        val b = EngineKey("http://a.m3u8", "", mapOf("Cookie" to "x=2"), false, EngineKind.SYSTEM)
        assertFalse(a == b)
    }

    @Test
    fun engineKey_differentReferer_notEqual() {
        val a = EngineKey("http://a.m3u8", "http://r1", emptyMap(), false, EngineKind.SYSTEM)
        val b = EngineKey("http://a.m3u8", "http://r2", emptyMap(), false, EngineKind.SYSTEM)
        assertFalse(a == b)
    }

    @Test
    fun engineKey_liveVsVod_notEqual() {
        val a = EngineKey("http://a.m3u8", "", emptyMap(), isLive = true, engineKind = EngineKind.SYSTEM)
        val b = EngineKey("http://a.m3u8", "", emptyMap(), isLive = false, engineKind = EngineKind.SYSTEM)
        assertFalse(a == b)
    }

    @Test
    fun engineKey_sysVsExo_notEqual() {
        // 点播切 Exo 兜底时 key 变了，acquire 自然建新引擎。
        val a = EngineKey("http://a.m3u8", "", emptyMap(), false, engineKind = EngineKind.SYSTEM)
        val b = EngineKey("http://a.m3u8", "", emptyMap(), false, engineKind = EngineKind.EXO)
        assertFalse(a == b)
    }

    @Test
    fun engineKey_urlTrimmed() {
        // 前后空格不该另建引擎。
        val key = SharedEngineHolder.engineKeyFor("  http://a.m3u8  ", "", emptyMap(), false, EngineKind.SYSTEM)
        assertEquals("http://a.m3u8", key.url)
    }

    // ---- 退出处置（decideEngineDisposal）----

    @Test
    fun disposal_replacedEngine_releases() {
        // 换目标时旧引擎已被新引擎替换，处置只问这一句，直接释放。
        assertEquals(
            EngineDisposal.RELEASE,
            decideEngineDisposal(isActiveEngine = false, handoverArmed = true, hasWaitingOwner = true, restorePending = true),
        )
    }

    @Test
    fun disposal_activeArmed_retains() {
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(isActiveEngine = true, handoverArmed = true, hasWaitingOwner = false, restorePending = false),
        )
    }

    @Test
    fun disposal_activeTakeover_retains() {
        // v1.0.47：hasWaitingOwner 是即时判据——还有别的活 composable
        // 在等这个引擎，退出时保留。
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(isActiveEngine = true, handoverArmed = false, hasWaitingOwner = true, restorePending = false),
        )
    }

    @Test
    fun disposal_activeRestorePending_retains() {
        // 全屏里换过集，快照已刷新到新集，退出时详情页要按它恢复。
        assertEquals(
            EngineDisposal.RETAIN,
            decideEngineDisposal(isActiveEngine = true, handoverArmed = false, hasWaitingOwner = false, restorePending = true),
        )
    }

    @Test
    fun disposal_activeNothing_releases() {
        // 真正离开播放（返回详情页/切 tab/直接进的全屏退出），释放。
        assertEquals(
            EngineDisposal.RELEASE,
            decideEngineDisposal(isActiveEngine = true, handoverArmed = false, hasWaitingOwner = false, restorePending = false),
        )
    }

    // ---- 心跳过期（isStaleHeartbeat）----

    @Test
    fun heartbeat_fresh_notStale() {
        assertFalse(isStaleHeartbeat(lastHeartbeatMs = 100_000L, nowMs = 105_000L))
    }

    @Test
    fun heartbeat_exactlyAtLimit_notStale() {
        assertFalse(isStaleHeartbeat(lastHeartbeatMs = 100_000L, nowMs = 130_000L, maxAgeMs = 30_000L))
    }

    @Test
    fun heartbeat_overLimit_stale() {
        assertTrue(isStaleHeartbeat(lastHeartbeatMs = 100_000L, nowMs = 130_001L, maxAgeMs = 30_000L))
    }

    @Test
    fun heartbeat_never_stale() {
        assertTrue(isStaleHeartbeat(lastHeartbeatMs = 0L, nowMs = 100_000L))
    }

    // ---- 交接武装匹配（handoverArmMatches）----

    @Test
    fun arm_sameUrlSameLive_matches() {
        assertTrue(handoverArmMatches("http://a.m3u8", false, "http://a.m3u8", false))
    }

    @Test
    fun arm_otherUrl_noMatch() {
        assertFalse(handoverArmMatches("http://a.m3u8", false, "http://b.m3u8", false))
    }

    @Test
    fun arm_liveMismatch_noMatch() {
        // 同一地址，点播与直播的武装不能串。
        assertFalse(handoverArmMatches("http://a.m3u8", true, "http://a.m3u8", false))
    }

    @Test
    fun arm_empty_noMatch() {
        assertFalse(handoverArmMatches("", false, "http://a.m3u8", false))
    }

    // v1052 D-2：inlineRestoreMatches 已删（无生产调用），4 个 restore_* 用例
    // 一并删；restore() helper 留着——下面持有者恢复快照的存取测试还在用它。
    private fun restore() = InlineRestore("mac:abc:123", 3, "http://a.m3u8", 1, "", emptyMap(), 45_000L)

    // ---- 持有者恢复快照的存取（纯数据部分，不碰引擎）----

    @Test
    fun holder_inlineRestore_takeConsumes() {
        SharedEngineHolder.noteInlineRestore(restore())
        assertEquals(restore(), SharedEngineHolder.takeInlineRestore("mac:abc:123"))
        // 消费一次就没了，不会二次自动播。
        assertNull(SharedEngineHolder.takeInlineRestore("mac:abc:123"))
    }

    @Test
    fun holder_inlineRestore_wrongVideo_notConsumed() {
        SharedEngineHolder.noteInlineRestore(restore())
        assertNull(SharedEngineHolder.takeInlineRestore("mac:abc:999"))
        // 没消费掉，原片还能取回来。
        assertEquals(restore(), SharedEngineHolder.takeInlineRestore("mac:abc:123"))
    }

    @Test
    fun holder_inlineRestore_clearByVideo() {
        SharedEngineHolder.noteInlineRestore(restore())
        SharedEngineHolder.clearInlineRestore("mac:abc:999")
        assertEquals(restore(), SharedEngineHolder.takeInlineRestore("mac:abc:123"))
        SharedEngineHolder.noteInlineRestore(restore())
        SharedEngineHolder.clearInlineRestore("mac:abc:123")
        assertNull(SharedEngineHolder.takeInlineRestore("mac:abc:123"))
    }

    @Test
    fun holder_inlineRestore_pendingCheck() {
        SharedEngineHolder.noteInlineRestore(restore())
        assertTrue(SharedEngineHolder.hasPendingInlineRestore("mac:abc:123", "http://a.m3u8"))
        assertFalse(SharedEngineHolder.hasPendingInlineRestore("mac:abc:123", "http://b.m3u8"))
        assertFalse(SharedEngineHolder.hasPendingInlineRestore("mac:abc:999", "http://a.m3u8"))
        SharedEngineHolder.clearInlineRestore("mac:abc:123")
    }

    @Test
    fun holder_liveRestore_takeConsumes() {
        SharedEngineHolder.noteLiveRestore("http://live1.m3u8")
        assertEquals("http://live1.m3u8", SharedEngineHolder.takeLiveRestore())
        assertNull(SharedEngineHolder.takeLiveRestore())
    }

    @Test
    fun holder_liveRestore_pendingCheck() {
        SharedEngineHolder.noteLiveRestore("http://live1.m3u8")
        assertTrue(SharedEngineHolder.hasPendingLiveRestore("http://live1.m3u8"))
        assertFalse(SharedEngineHolder.hasPendingLiveRestore("http://live2.m3u8"))
        SharedEngineHolder.takeLiveRestore()
    }

    @Test
    fun holder_arm_takeConsumesOnlyOnMatch() {
        SharedEngineHolder.armHandover("http://a.m3u8", isLive = false)
        assertFalse(SharedEngineHolder.takeArmed("http://b.m3u8", isLive = false))
        assertTrue(SharedEngineHolder.takeArmed("http://a.m3u8", isLive = false))
        assertFalse(SharedEngineHolder.takeArmed("http://a.m3u8", isLive = false))
    }

    // ---- 返回路由新语义（decideBackAction，v1.0.46）----

    @Test
    fun back46_landscape_returnsToInline() {
        assertEquals(
            PlayerBackAction.EXIT_PLAYER,
            // v1.0.47：decideBackAction 只剩 panelOpen 一个参数。
            decideBackAction(panelOpen = false),
        )
    }

    @Test
    fun back46_portrait_returnsToInline() {
        assertEquals(
            PlayerBackAction.EXIT_PLAYER,
            decideBackAction(panelOpen = false),
        )
    }

    @Test
    fun back46_panelOpen_closesPanelFirst() {
        assertEquals(
            PlayerBackAction.CLOSE_PANEL,
            decideBackAction(panelOpen = true),
        )
    }
}
