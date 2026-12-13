package com.ayu.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.71 ⑦：解码方式三档（AppSettings.playDecodeMode）的纯函数——
 * 选项→引擎选择的映射、默认自动、非法存值回落自动、解码器列表按档
 * 过滤。纯 JVM，不碰播放器、不碰 DataStore（setPlayDecodeMode 的
 * 持久化不在这里测）；DecodeModeSelector 本体是 MediaCodecSelector
 * 的薄委托（DEFAULT 列表 + filterDecodersForMode），真机上按
 * logcat “decoder initialized”核对实际解码器名。
 */
class Fix71DecodeTest {

    // 兜底名单是 App 级共享状态——本文件记进去的地址，@After 里清掉，
    // 不污染其它测试（写法同 ExoEngineTest）。
    private val vodUrl = "http://example.com/v.mp4"

    @After
    fun cleanupExoFallback() {
        try { SharedEngineHolder.clearExoFallback(vodUrl, isLive = false) } catch (_: Exception) {}
    }

    // ---------- decodeModeLabel ----------

    @Test
    fun label_threeModes() {
        assertEquals("自动", decodeModeLabel(DecodeMode.AUTO))
        assertEquals("硬解", decodeModeLabel(DecodeMode.HARDWARE))
        assertEquals("软解", decodeModeLabel(DecodeMode.SOFTWARE))
    }

    // ---------- normalizeDecodeMode ----------

    @Test
    fun normalize_validNamesPassThrough() {
        assertEquals(DecodeMode.AUTO, AppSettings.normalizeDecodeMode("AUTO"))
        assertEquals(DecodeMode.HARDWARE, AppSettings.normalizeDecodeMode("HARDWARE"))
        assertEquals(DecodeMode.SOFTWARE, AppSettings.normalizeDecodeMode("SOFTWARE"))
    }

    @Test
    fun normalize_illegalValuesFallBackToAuto() {
        // null、空串、空白、非法名字、大小写不对一律回自动——老用户
        // 的存量/脏值不会把播放器带进未知档。
        assertEquals(DecodeMode.AUTO, AppSettings.normalizeDecodeMode(null))
        assertEquals(DecodeMode.AUTO, AppSettings.normalizeDecodeMode(""))
        assertEquals(DecodeMode.AUTO, AppSettings.normalizeDecodeMode("   "))
        assertEquals(DecodeMode.AUTO, AppSettings.normalizeDecodeMode("HARD"))
        assertEquals(DecodeMode.AUTO, AppSettings.normalizeDecodeMode("auto"))
        assertEquals(DecodeMode.AUTO, AppSettings.normalizeDecodeMode("1"))
    }

    @Test
    fun default_isAuto() {
        // 默认自动：_playDecodeMode 的初始值就是 AUTO（DataStore 还没
        // 回读、或盘上没有该键时都按自动走，与改前行为一致）。
        assertEquals(DecodeMode.AUTO, AppSettings.playDecodeMode.value)
    }

    // ---------- filterDecodersForMode ----------

    private val mixedDecoders = listOf(
        DecoderEntry("OMX.qcom.video.decoder.avc", hardwareAccelerated = true),
        DecoderEntry("OMX.google.h264.decoder", hardwareAccelerated = false),
        DecoderEntry("OMX.qcom.video.decoder.hevc", hardwareAccelerated = true),
        DecoderEntry("OMX.google.hevc.decoder", hardwareAccelerated = false),
    )

    @Test
    fun filter_autoKeepsOrder() {
        // 自动档原样：硬解在前、软解在后，配回退开关时硬解初始化失败
        // 才试软解；顺序不动。
        assertEquals(mixedDecoders, filterDecodersForMode(mixedDecoders, DecodeMode.AUTO))
    }

    @Test
    fun filter_hardwareOnly() {
        assertEquals(
            listOf(
                DecoderEntry("OMX.qcom.video.decoder.avc", hardwareAccelerated = true),
                DecoderEntry("OMX.qcom.video.decoder.hevc", hardwareAccelerated = true),
            ),
            filterDecodersForMode(mixedDecoders, DecodeMode.HARDWARE),
        )
    }

    @Test
    fun filter_softwareOnly() {
        assertEquals(
            listOf(
                DecoderEntry("OMX.google.h264.decoder", hardwareAccelerated = false),
                DecoderEntry("OMX.google.hevc.decoder", hardwareAccelerated = false),
            ),
            filterDecodersForMode(mixedDecoders, DecodeMode.SOFTWARE),
        )
    }

    @Test
    fun filter_emptyWhenNoDecoderForMode() {
        // 该档一个解码器都没有 → 空列表，MediaCodecRenderer 诚实抛
        // “无可用解码器”，不静默换档。
        val hardwareOnly = listOf(DecoderEntry("OMX.qcom.video.decoder.avc", true))
        assertTrue(filterDecodersForMode(hardwareOnly, DecodeMode.SOFTWARE).isEmpty())
        val softwareOnly = listOf(DecoderEntry("OMX.google.h264.decoder", false))
        assertTrue(filterDecodersForMode(softwareOnly, DecodeMode.HARDWARE).isEmpty())
        assertTrue(filterDecodersForMode(emptyList(), DecodeMode.AUTO).isEmpty())
    }

    // ---------- needsExoEngine × decodeMode ----------

    @Test
    fun needsExo_vodSoftwareSkipsSystem() {
        // 软解档点播直接走 Exo：兜底名单里没有也走 Exo（跳过系统内核）。
        assertTrue(needsExoEngine(false, vodUrl, null, DecodeMode.SOFTWARE))
        assertTrue(
            needsExoEngine(
                false,
                vodUrl,
                ProbeResult(ProbeVerdict.PLAYABLE, "mp4"),
                DecodeMode.SOFTWARE,
            ),
        )
    }

    @Test
    fun needsExo_vodAutoAndHardwareDefaultToSystem() {
        // 自动/硬解档点播默认系统内核：兜底名单里没有就是系统（与改前一致）。
        assertFalse(needsExoEngine(false, vodUrl, null, DecodeMode.AUTO))
        assertFalse(needsExoEngine(false, vodUrl, null, DecodeMode.HARDWARE))
        // 不传 decodeMode 的老调用默认自动，行为不变。
        assertFalse(needsExoEngine(false, vodUrl, null))
    }

    @Test
    fun needsExo_vodFallbackListStillWinsForAutoAndHardware() {
        // 系统内核已失败过一次的地址，自动/硬解档照旧走 Exo（硬解档的
        // Exo 只用硬件解码器，由 DecodeModeSelector 保证）。
        SharedEngineHolder.noteExoFallback(vodUrl, isLive = false)
        assertTrue(needsExoEngine(false, vodUrl, null, DecodeMode.AUTO))
        assertTrue(needsExoEngine(false, vodUrl, null, DecodeMode.HARDWARE))
    }

    @Test
    fun needsExo_liveIgnoresDecodeMode() {
        // 直播路由不动：解码方式不改直播走哪个内核（m3u8 可播结论仍走
        // 系统，FLV 仍走 Exo）；直播的 Exo 解码器选择也不受解码档限制
        // （v1.0.71 ⑧：ExoEngine 构造时把 DecodeModeSelector 的过滤
        // 关掉，直播按自动档的全列表选解码器，见 effectiveDecodeMode）。
        assertFalse(
            needsExoEngine(
                true,
                "http://example.com/cctv1.m3u8",
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
                DecodeMode.SOFTWARE,
            ),
        )
        assertTrue(
            needsExoEngine(
                true,
                "http://example.com/cctv1.flv",
                ProbeResult(ProbeVerdict.FLV, "FLV"),
                DecodeMode.SOFTWARE,
            ),
        )
    }
}
