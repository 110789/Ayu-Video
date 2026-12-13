package com.ayu.video

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * v1.0.26 直播内核选择（纯 JVM，不碰网络、不碰播放器）：
 * ① liveNeedsExoEngine：FLV 探针结论或地址本身 .flv 结尾 → Exo；
 *    其余（m3u8/mp4/探不出/网页死链）→ 系统播放器。
 * ② LiveProbeCache v2 迁移：v1.0.25 的旧缓存文件（FLV 记 UNPLAYABLE）
 *    在 init 时作废删除，旧结论不沿用；v2 文件正常读写回。
 */
class LiveEngineSelectTest {

    // ---------- liveNeedsExoEngine ----------

    @Test
    fun flvVerdict_usesExo() {
        assertTrue(
            liveNeedsExoEngine(
                "http://live.metshop.top/huya/11342424?cdn=alicdn",
                ProbeResult(ProbeVerdict.FLV, "FLV 格式，走直播专用内核"),
            ),
        )
    }

    @Test
    fun flvSuffixWithQuery_usesExo() {
        // 地址本身 .flv 结尾（带查询串）→ Exo，不用等探针结论。
        assertTrue(liveNeedsExoEngine("http://example.com/live/a.flv?token=x", null))
        assertTrue(liveNeedsExoEngine("http://example.com/live/a.FLV", null))
    }

    @Test
    fun m3u8AndMp4_useSystemPlayer() {
        assertFalse(
            liveNeedsExoEngine(
                "http://example.com/cctv1.m3u8",
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
            ),
        )
        assertFalse(
            liveNeedsExoEngine(
                "http://example.com/v.mp4",
                ProbeResult(ProbeVerdict.PLAYABLE, "mp4"),
            ),
        )
    }

    @Test
    fun unknownAndHtml_useSystemPlayer() {
        // 探不出的保留走系统播放器（播不了再由 MEDIA_ERROR_UNKNOWN 兜底切 Exo）；
        // 网页死链也不走 Exo（Exo 同样播不了网页）。
        assertFalse(
            liveNeedsExoEngine(
                "http://example.com/timeout.m3u8",
                ProbeResult(ProbeVerdict.UNKNOWN, "超时"),
            ),
        )
        assertFalse(
            liveNeedsExoEngine(
                "http://example.com/404.html",
                ProbeResult(ProbeVerdict.UNPLAYABLE, "返回了网页，不是视频流"),
            ),
        )
        assertFalse(liveNeedsExoEngine("http://example.com/no-verdict.m3u8", null))
    }

    // ---------- LiveProbeCache v2 迁移（v1.0.27：旧缓存迁移不整删） ----------

    @Test
    fun cacheV2_oldFileMigratedNotDeleted() {
        val dir = Files.createTempDirectory("probe-v2-test").toFile()
        try {
            // 模拟 v1.0.25 的旧缓存：FLV 地址记 UNPLAYABLE、一个能播、
            // 一个已过期（25 小时前）。
            val now = System.currentTimeMillis()
            val old = JSONObject()
                .put(
                    "http://example.com/old-flv",
                    JSONObject().put("v", "UNPLAYABLE").put("r", "FLV 格式，系统播放器不支持")
                        .put("t", now),
                )
                .put(
                    "http://example.com/old-ok",
                    JSONObject().put("v", "PLAYABLE").put("r", "m3u8 流").put("t", now),
                )
                .put(
                    "http://example.com/old-expired",
                    JSONObject().put("v", "PLAYABLE").put("r", "m3u8 流")
                        .put("t", now - 25 * 3600 * 1000L),
                )
            File(dir, "probe_cache.json").writeText(old.toString())
            LiveProbeCache.init(dir)
            // 旧文件已删（迁移完只删这一次），但结论迁移了：
            // FLV 改判 FLV、能播的沿用、过期的丢弃。
            assertFalse(File(dir, "probe_cache.json").exists())
            assertEquals(ProbeVerdict.FLV, LiveProbeCache.get("http://example.com/old-flv")?.verdict)
            assertEquals(ProbeVerdict.PLAYABLE, LiveProbeCache.get("http://example.com/old-ok")?.verdict)
            assertNull(LiveProbeCache.get("http://example.com/old-expired"))
            // 迁移结果已写进 v2 文件（下次打开不再重探）。
            assertTrue(File(dir, "probe_cache_v2.json").exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cacheV2_migrateVerdictOnlyFlvChanges() {
        assertEquals(
            ProbeVerdict.FLV,
            LiveProbeCache.migrateVerdict(ProbeVerdict.UNPLAYABLE, "FLV 格式，系统播放器不支持"),
        )
        assertEquals(
            ProbeVerdict.UNPLAYABLE,
            LiveProbeCache.migrateVerdict(ProbeVerdict.UNPLAYABLE, "HTTP 404"),
        )
        assertEquals(
            ProbeVerdict.PLAYABLE,
            LiveProbeCache.migrateVerdict(ProbeVerdict.PLAYABLE, "m3u8 流"),
        )
        assertEquals(
            ProbeVerdict.UNKNOWN,
            LiveProbeCache.migrateVerdict(ProbeVerdict.UNKNOWN, "超时"),
        )
    }

    @Test
    fun cacheV2_roundTrip() {
        val dir = Files.createTempDirectory("probe-v2-rt").toFile()
        try {
            LiveProbeCache.init(dir)
            LiveProbeCache.put(
                "http://example.com/flv-a",
                ProbeResult(ProbeVerdict.FLV, "FLV 格式，走直播专用内核"),
            )
            LiveProbeCache.save()
            assertTrue(File(dir, "probe_cache_v2.json").exists())
            // 换一个 init（模拟重启）读回。
            LiveProbeCache.init(dir)
            assertEquals(
                ProbeVerdict.FLV,
                LiveProbeCache.get("http://example.com/flv-a")?.verdict,
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- v1.0.28：刘德华电影 FLV 真实流头回归 ----------
    //
    // 夹具 app/src/test/resources/huya_liudehua_head.flv 是这条流的前
    // 32KB（2026-12-08 07:28 在 PJZ110 上原生层闪退的那条，
    // https://live.metshop.top/huya/11342424，302 后虎牙 flv）：
    // FLV v1 + onMetaData + H.264 High 1280x714 + AAC LC。流本身标准
    // （桌面 ffmpeg 解 2 秒 exit 0），只验探针结论与选路，不整条流进仓。

    private fun resourceBytes(name: String): ByteArray =
        javaClass.classLoader!!.getResource(name)!!.readBytes()

    @Test
    fun huyaHead_fixtureIsFlv() {
        val bytes = resourceBytes("huya_liudehua_head.flv")
        assertEquals(32 * 1024, bytes.size)
        assertEquals('F'.code.toByte(), bytes[0])
        assertEquals('L'.code.toByte(), bytes[1])
        assertEquals('V'.code.toByte(), bytes[2])
    }

    @Test
    fun huyaHead_probeVerdictFlv() {
        val bytes = resourceBytes("huya_liudehua_head.flv")
        assertEquals(ProbeVerdict.FLV, classifyPlayableBytes(bytes, null).verdict)
    }

    @Test
    fun huyaHead_liveChannelUsesExo() {
        val bytes = resourceBytes("huya_liudehua_head.flv")
        val verdict = classifyPlayableBytes(bytes, null)
        assertTrue(liveNeedsExoEngine("https://live.metshop.top/huya/11342424", verdict))
    }

    // ---------- v1.0.28：无后缀地址探针无结论时默认 Exo ----------
    //
    // 用户 07:38 确认：m3u8 和 mp4 能播，播不了的只有“其他”（无后缀）：
    // metshop 虎牙/YY（302 后全是 FLV）与 264788.xyz。之前探针没结论
    // （null/UNKNOWN）时默认系统播放器，FLV 送进去就是黑屏/报错。

    @Test
    fun noSuffix_noVerdict_usesExo() {
        assertTrue(liveNeedsExoEngine("https://live.metshop.top/huya/11342424", null))
        assertTrue(
            liveNeedsExoEngine(
                "https://live.264788.xyz/channel/cctv17?streamid=x&livekey=y",
                null,
            ),
        )
    }

    @Test
    fun noSuffix_unknownVerdict_usesExo() {
        assertTrue(
            liveNeedsExoEngine(
                "https://live.metshop.top/huya/11342424",
                ProbeResult(ProbeVerdict.UNKNOWN, "探针超时"),
            ),
        )
    }

    @Test
    fun noSuffix_playableVerdict_usesSystemPlayer() {
        // 探针已确认是能播的流（m3u8/mp4/ts 嗅探）→ 系统播放器。
        assertFalse(
            liveNeedsExoEngine(
                "https://live.metshop.top/huya/11342424",
                ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流"),
            ),
        )
    }

    @Test
    fun knownSuffix_noVerdict_usesSystemPlayer() {
        // 有 .m3u8/.mp4 后缀的按后缀走（用户已验证能播）。
        assertFalse(liveNeedsExoEngine("http://example.com/a.m3u8", null))
        assertFalse(liveNeedsExoEngine("http://example.com/a.mp4", null))
    }

    @Test
    fun m3u8TypoSuffix_noVerdict_usesExo() {
        // .m3u8zzhed：后缀认不出，按无后缀处理 → Exo（FFmpeg 照样能播 m3u8）。
        assertTrue(
            liveNeedsExoEngine(
                "http://l.cztvcloud.com/channels/lantian/SXkaihua2/720p.m3u8zzhed",
                null,
            ),
        )
    }

    // ---------- v1.0.29 P1：RTMP/RTSP 走 Exo + 夹具软解 options ----------

    @Test
    fun rtmpAndRtsp_useExo() {
        assertTrue(liveNeedsExoEngine("rtmp://live.example.com/app/stream", null))
        assertTrue(liveNeedsExoEngine("rtsp://192.168.1.10:554/live", null))
        assertTrue(
            liveNeedsExoEngine(
                "RTMP://live.example.com/app/stream",
                ProbeResult(ProbeVerdict.UNKNOWN, "超时"),
            ),
        )
    }

    @Test
    fun huyaHead_exoRouteAndSupportedScheme() {
        // v1.0.31：夹具流（刘德华电影，虎牙 FLV）走 Exo；http(s) 是 Exo
        // 支持的协议（不是 RTMP/RTSP），load 里不会被拦。硬解/软解不
        // 再由播放页手动选（DefaultRenderersFactory 自动回退）。
        val bytes = resourceBytes("huya_liudehua_head.flv")
        val verdict = classifyPlayableBytes(bytes, null)
        assertTrue(liveNeedsExoEngine("https://live.metshop.top/huya/11342424", verdict))
        assertFalse(isUnsupportedLiveScheme("https://live.metshop.top/huya/11342424"))
    }
}
