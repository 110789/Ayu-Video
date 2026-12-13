package com.ayu.video

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.71 ⑧：播放器核心三档（AppSettings.playEngineMode）与解码方式的
 * 组合——（核心，解码）→ 点播播放方案的纯函数、默认自动、非法存值
 * 回落自动、直播路由不受两档影响、直播解码恒按自动选。纯 JVM，不碰
 * 播放器、不碰 DataStore（setPlayEngineMode 的持久化不在这里测）；
 * 核心档翻转时引擎是否重建、直播解码实际用的解码器名，真机上核对
 * （引擎名见关于页/闪退报告的 playbackEngineLabel，解码器名见
 * logcat “decoder initialized”）。
 */
class Fix71EngineTest {

    // 兜底名单是 App 级共享状态——本文件记进去的地址，@After 里清掉，
    // 不污染其它测试（写法同 ExoEngineTest / Fix71DecodeTest）。
    private val vodUrl = "http://example.com/v.mp4"

    @After
    fun cleanupExoFallback() {
        try { SharedEngineHolder.clearExoFallback(vodUrl, isLive = false) } catch (_: Exception) {}
    }

    // ---------- engineModeLabel ----------

    @Test
    fun label_threeModes() {
        assertEquals("自动", engineModeLabel(EngineMode.AUTO))
        assertEquals("系统", engineModeLabel(EngineMode.SYSTEM))
        assertEquals("Exo", engineModeLabel(EngineMode.EXO))
    }

    // ---------- normalizeEngineMode ----------

    @Test
    fun normalize_validNamesPassThrough() {
        assertEquals(EngineMode.AUTO, AppSettings.normalizeEngineMode("AUTO"))
        assertEquals(EngineMode.SYSTEM, AppSettings.normalizeEngineMode("SYSTEM"))
        assertEquals(EngineMode.EXO, AppSettings.normalizeEngineMode("EXO"))
    }

    @Test
    fun normalize_illegalValuesFallBackToAuto() {
        // null、空串、空白、非法名字、大小写不对一律回自动——老用户
        // 的存量/脏值不会把播放器带进未知档。
        assertEquals(EngineMode.AUTO, AppSettings.normalizeEngineMode(null))
        assertEquals(EngineMode.AUTO, AppSettings.normalizeEngineMode(""))
        assertEquals(EngineMode.AUTO, AppSettings.normalizeEngineMode("   "))
        assertEquals(EngineMode.AUTO, AppSettings.normalizeEngineMode("SYS"))
        assertEquals(EngineMode.AUTO, AppSettings.normalizeEngineMode("auto"))
        assertEquals(EngineMode.AUTO, AppSettings.normalizeEngineMode("1"))
    }

    @Test
    fun default_isAuto() {
        // 默认自动：_playEngineMode 的初始值就是 AUTO（DataStore 还没
        // 回读、或盘上没有该键时都按自动走，与改前行为一致）。
        assertEquals(EngineMode.AUTO, AppSettings.playEngineMode.value)
    }

    // ---------- resolvePlaybackPlan：核心 × 解码 3×3 矩阵 ----------

    @Test
    fun plan_autoAuto_isLegacyBehavior() {
        // （自动，自动）= 改前行为：系统先播，失败切一次 Exo，解码档适用。
        val plan = resolvePlaybackPlan(EngineMode.AUTO, DecodeMode.AUTO)
        assertFalse(plan.startWithExo)
        assertTrue(plan.fallbackToExoOnSystemError)
        assertTrue(plan.decodeApplies)
        assertEquals(DecodeMode.AUTO, plan.effectiveDecodeMode)
    }

    @Test
    fun plan_autoHardware_systemFirstThenExoHardwareOnly() {
        // （自动，硬解）= 系统先播，失败切 Exo 且 Exo 内只用硬件解码器。
        val plan = resolvePlaybackPlan(EngineMode.AUTO, DecodeMode.HARDWARE)
        assertFalse(plan.startWithExo)
        assertTrue(plan.fallbackToExoOnSystemError)
        assertTrue(plan.decodeApplies)
        assertEquals(DecodeMode.HARDWARE, plan.effectiveDecodeMode)
    }

    @Test
    fun plan_autoSoftware_skipsSystem() {
        // （自动，软解）= 跳过系统内核，直接走 Exo 强制软件解码器。
        val plan = resolvePlaybackPlan(EngineMode.AUTO, DecodeMode.SOFTWARE)
        assertTrue(plan.startWithExo)
        assertFalse(plan.fallbackToExoOnSystemError)
        assertTrue(plan.decodeApplies)
        assertEquals(DecodeMode.SOFTWARE, plan.effectiveDecodeMode)
    }

    @Test
    fun plan_systemAny_decodeNotApplicable() {
        // （系统，任意解码档）= 只走系统内核，失败不切 Exo；解码档不适用。
        for (decode in DecodeMode.entries) {
            val plan = resolvePlaybackPlan(EngineMode.SYSTEM, decode)
            assertFalse(plan.startWithExo)
            assertFalse(plan.fallbackToExoOnSystemError)
            assertFalse(plan.decodeApplies)
            assertNull(plan.effectiveDecodeMode)
        }
    }

    @Test
    fun plan_exoAny_startsWithExo() {
        // （Exo，任意解码档）= 从头走 Exo，解码三档在 Exo 内生效。
        for (decode in DecodeMode.entries) {
            val plan = resolvePlaybackPlan(EngineMode.EXO, decode)
            assertTrue(plan.startWithExo)
            assertFalse(plan.fallbackToExoOnSystemError)
            assertTrue(plan.decodeApplies)
            assertEquals(decode, plan.effectiveDecodeMode)
        }
    }

    // ---------- needsExoEngine × engineMode（点播） ----------

    @Test
    fun needsExo_vodSystemNeverExoEvenWithFallbackListed() {
        // 系统档：连兜底名单里的地址也不翻转——那是旧自动档下记的失败，
        // 不代表系统档用户想切内核；三个解码档一律系统。
        SharedEngineHolder.noteExoFallback(vodUrl, isLive = false)
        for (decode in DecodeMode.entries) {
            assertFalse(
                needsExoEngine(
                    false,
                    vodUrl,
                    null,
                    decodeMode = decode,
                    engineMode = EngineMode.SYSTEM,
                ),
            )
        }
    }

    @Test
    fun needsExo_vodExoAlwaysExo() {
        // Exo 档：兜底名单里没有也起播即 Exo；三个解码档一律 Exo。
        for (decode in DecodeMode.entries) {
            assertTrue(
                needsExoEngine(
                    false,
                    vodUrl,
                    null,
                    decodeMode = decode,
                    engineMode = EngineMode.EXO,
                ),
            )
        }
    }

    @Test
    fun needsExo_vodAutoKeepsLegacyBehavior() {
        // 自动档沿用改前行为：无兜底记录走系统，有记录走 Exo。
        assertFalse(
            needsExoEngine(
                false,
                vodUrl,
                null,
                decodeMode = DecodeMode.AUTO,
                engineMode = EngineMode.AUTO,
            ),
        )
        SharedEngineHolder.noteExoFallback(vodUrl, isLive = false)
        assertTrue(
            needsExoEngine(
                false,
                vodUrl,
                null,
                decodeMode = DecodeMode.AUTO,
                engineMode = EngineMode.AUTO,
            ),
        )
    }

    // ---------- needsExoEngine × engineMode（直播路由不动） ----------

    @Test
    fun needsExo_liveIgnoresEngineMode() {
        // 直播路由不动：核心档不改直播走哪个内核（m3u8 可播结论仍走
        // 系统，FLV 仍走 Exo），与解码档一样不读。
        assertFalse(
            needsExoEngine(
                true,
                "http://example.com/cctv1.m3u8",
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
                decodeMode = DecodeMode.AUTO,
                engineMode = EngineMode.EXO,
            ),
        )
        assertTrue(
            needsExoEngine(
                true,
                "http://example.com/cctv1.flv",
                ProbeResult(ProbeVerdict.FLV, "FLV"),
                decodeMode = DecodeMode.AUTO,
                engineMode = EngineMode.SYSTEM,
            ),
        )
    }

    // ---------- vodShouldFallbackToExo × engineMode ----------

    @Test
    fun fallback_onlyAutoFallsBackToExo() {
        // 点播系统内核失败：只有自动档切 Exo；系统档与 Exo 档都不切
        // （Exo 档起播已是 Exo，本来也不会走到这里）。
        assertTrue(
            vodShouldFallbackToExo(
                isLive = false,
                useExoEngine = false,
                triedExo = false,
                engineMode = EngineMode.AUTO,
            ),
        )
        assertFalse(
            vodShouldFallbackToExo(
                isLive = false,
                useExoEngine = false,
                triedExo = false,
                engineMode = EngineMode.SYSTEM,
            ),
        )
        assertFalse(
            vodShouldFallbackToExo(
                isLive = false,
                useExoEngine = false,
                triedExo = false,
                engineMode = EngineMode.EXO,
            ),
        )
        // 直播本来就不走这条（onError 的直播分支另有 what=1 兜底）。
        assertFalse(
            vodShouldFallbackToExo(
                isLive = true,
                useExoEngine = false,
                triedExo = false,
                engineMode = EngineMode.AUTO,
            ),
        )
    }

    // ---------- effectiveDecodeMode：直播恒自动 ----------

    @Test
    fun effectiveDecode_liveAlwaysAuto() {
        // 直播的解码器选择不受解码档限制（ExoEngine 构造时把
        // DecodeModeSelector.decodeFilterEnabled 写成 false，选择器
        // 按自动档的全列表走）。
        for (decode in DecodeMode.entries) {
            assertEquals(DecodeMode.AUTO, effectiveDecodeMode(isLive = true, decode))
        }
    }

    @Test
    fun effectiveDecode_vodPassesThrough() {
        for (decode in DecodeMode.entries) {
            assertEquals(decode, effectiveDecodeMode(isLive = false, decode))
        }
    }

    @Test
    fun filter_liveEffectiveModeKeepsFullList() {
        // 上面两条的推论：直播生效档是自动，自动档不过滤列表（硬解
        // 在前、软解在后，配回退开关硬解失败才试软解）。
        val mixed = listOf(
            DecoderEntry("OMX.qcom.video.decoder.avc", hardwareAccelerated = true),
            DecoderEntry("OMX.google.h264.decoder", hardwareAccelerated = false),
        )
        assertEquals(
            mixed,
            filterDecodersForMode(mixed, effectiveDecodeMode(isLive = true, DecodeMode.SOFTWARE)),
        )
    }

    // ---------- playbackEngineLabel ----------

    @Test
    fun label_vodExoShowsCoreAndDecode() {
        assertEquals(
            "Exo（自动／自动）",
            playbackEngineLabel(false, true, EngineMode.AUTO, DecodeMode.AUTO),
        )
        assertEquals(
            "Exo（Exo／软解）",
            playbackEngineLabel(false, true, EngineMode.EXO, DecodeMode.SOFTWARE),
        )
        assertEquals(
            "Exo（自动／硬解）",
            playbackEngineLabel(false, true, EngineMode.AUTO, DecodeMode.HARDWARE),
        )
    }

    @Test
    fun label_vodSystemShowsDecodeNotApplicable() {
        // 系统档起播系统内核：解码档不适用，标签里明说。
        for (decode in DecodeMode.entries) {
            assertEquals(
                "系统（解码：不适用）",
                playbackEngineLabel(false, false, EngineMode.SYSTEM, decode),
            )
        }
        // 自动档系统先播：解码档在切 Exo 后才生效，起播标签只写“系统”。
        assertEquals(
            "系统",
            playbackEngineLabel(false, false, EngineMode.AUTO, DecodeMode.AUTO),
        )
    }

    @Test
    fun label_liveShowsEngineOnly() {
        // 直播不读核心/解码两档：标签只写实际内核，不带两档（D2 的
        // “Exo（自动）”写法对直播是误导，本版起不再带）。
        assertEquals("Exo", playbackEngineLabel(true, true, EngineMode.EXO, DecodeMode.SOFTWARE))
        assertEquals("系统", playbackEngineLabel(true, false, EngineMode.SYSTEM, DecodeMode.HARDWARE))
    }
}
