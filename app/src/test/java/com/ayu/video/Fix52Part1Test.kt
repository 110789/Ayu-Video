package com.ayu.video

import android.view.TextureView
import java.io.ByteArrayInputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.52 part1 修复单测——只测抽出来的纯函数/持有者状态机，不碰
 * Compose 与播放器原生层。JVM 上测不了的项（P1-06 预加载重建、P2-20
 * 拉取 deadline、P2-07 真机 Stop、P1-01/P2-04 effect、P2-03 系统音量、
 * surface 交接时序）只靠真机验，见各修法注释。
 */
class Fix52Part1Test {

    // ---- P2-02：首帧看门狗缓冲中不触发 ----

    @Test
    fun firstFrameWatchdog_buffering_doesNotFire() {
        assertFalse(
            shouldFireFirstFrameWatchdog(
                firstFrameDone = false, playerError = null, switching = false,
                epLoading = false, isPlaying = true, isBuffering = true,
            ),
        )
    }

    @Test
    fun firstFrameWatchdog_notBuffering_firesAsBefore() {
        assertTrue(
            shouldFireFirstFrameWatchdog(
                firstFrameDone = false, playerError = null, switching = false,
                epLoading = false, isPlaying = true, isBuffering = false,
            ),
        )
        // 旧调用点不传 isBuffering（默认 false），行为不变。
        assertTrue(
            shouldFireFirstFrameWatchdog(
                firstFrameDone = false, playerError = null, switching = false,
                epLoading = false, isPlaying = true,
            ),
        )
    }

    // ---- part5 P2-21：回环主机判定 ----

    @Test
    fun loopbackHost_allForms_recognized() {
        listOf(
            "localhost", "localhost.", "127.0.0.1",
            "::1", "[::1]", "0:0:0:0:0:0:0:1", "[0:0:0:0:0:0:0:1]",
        ).forEach { assertTrue("应认回环：$it", isLoopbackHost(it)) }
    }

    @Test
    fun loopbackHost_normalHosts_notLoopback() {
        listOf("example.com", "192.168.1.10", "10.0.0.5", "2001:db8::1", "").forEach {
            assertFalse("不应认回环：$it", isLoopbackHost(it))
        }
    }

    @Test
    fun castEligibility_ipv6Loopback_isLocalProxy() {
        // URL.getHost() 对 IPv6 回环返回带括号的 "[::1]"——以前只比 "::1"，
        // 这个分支是死的，带括号的地址一路放行到 Castable。
        val e = castEligibility("http://[::1]:8080/stream.m3u8", "", emptyMap())
        assertTrue(e is CastEligibility.LocalProxy)
        val e2 = castEligibility("http://[0:0:0:0:0:0:0:1]:8080/stream.m3u8", "", emptyMap())
        assertTrue(e2 is CastEligibility.LocalProxy)
        val e3 = castEligibility("http://localhost./stream.m3u8", "", emptyMap())
        assertTrue(e3 is CastEligibility.LocalProxy)
    }

    @Test
    fun castEligibility_normalUrl_isCastable() {
        assertTrue(castEligibility("https://cdn.example.com/a.m3u8", "", emptyMap()) is CastEligibility.Castable)
    }

    // ---- P2-05：直播断流重试状态按地址活在持有者层 ----

    @Test
    fun liveStallStateFor_sameUrl_sameInstance() {
        val url = "http://example.com/fix52-live-a.m3u8"
        assertSame(SharedEngineHolder.liveStallStateFor(url), SharedEngineHolder.liveStallStateFor(url))
    }

    @Test
    fun liveStallStateFor_differentUrls_differentInstances() {
        val a = SharedEngineHolder.liveStallStateFor("http://example.com/fix52-live-b.m3u8")
        val b = SharedEngineHolder.liveStallStateFor("http://example.com/fix52-live-c.m3u8")
        assertNotSame(a, b)
        a.onStall(1000L)
        assertEquals(1, a.retries)
        assertEquals(0, b.retries)
        a.reset()
        assertEquals(0, a.retries)
        assertEquals(0, b.retries)
    }

    @After
    fun cleanup() {
        try { SharedEngineHolder.releaseActiveEngine() } catch (_: Exception) {}
        try { SharedEngineHolder.clearInlineRestore("fix52:ho1") } catch (_: Exception) {}
        try { SharedEngineHolder.clearLiveRestore() } catch (_: Exception) {}
    }

    // ---- P2-06：StallDetector 用单调时钟（调用方传 uptimeMillis）----

    @Test
    fun stallDetector_frozenEightSeconds_triggers() {
        val d = StallDetector()
        assertNull(d.onTick(0L, 1000L, paused = false, isLive = false))
        assertNull(d.onTick(1000L, 1500L, paused = false, isLive = false))
        assertNull(d.onTick(1000L, 2000L, paused = false, isLive = false))
        assertEquals(
            "播放位置 8 秒没有前进（线路太慢）",
            d.onTick(1000L, 10000L, paused = false, isLive = false),
        )
    }

    @Test
    fun stallDetector_clockJumpsBack_doesNotTrigger() {
        // 单调时钟只进不退；这里 pin 住算术：nowMs 回跳时 frozenMs 为负，
        // 不触发（壁钟回跳曾会把冻结计时清零/撑爆）。
        val d = StallDetector()
        assertNull(d.onTick(0L, 1000L, paused = false, isLive = false))
        assertNull(d.onTick(1000L, 1500L, paused = false, isLive = false))
        assertNull(d.onTick(1000L, 2000L, paused = false, isLive = false))
        assertNull(d.onTick(1000L, 1500L, paused = false, isLive = false))
    }

    // ---- part5 P2-18：字幕上限按字节（SUBTITLE_MAX_BYTES）----

    @Test
    fun subtitleMaxBytes_isTwoMillionBytes() {
        assertEquals(2_000_000, SUBTITLE_MAX_BYTES)
    }

    @Test
    fun readSubtitleBytes_overLimit_messageUsesMaxBytes() {
        // 与 Subtitle.kt:127 同款公式：上限 2MB 报 2MB，500KB 报 500KB。
        try {
            readSubtitleBytes(ByteArrayInputStream(ByteArray(2_000_001)), 2_000_000)
            throw AssertionError("超限应抛错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("超过 2MB"))
        }
        try {
            readSubtitleBytes(ByteArrayInputStream(ByteArray(500_001)), 500_000)
            throw AssertionError("超限应抛错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("超过 500KB"))
        }
    }
}
