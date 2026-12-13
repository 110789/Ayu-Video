package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** v1.0.106：Node 500 通用归类 + 模块清单解析/校验 + Thunder 链接层。 */
class Fix106ModuleThunderTest {

    @Test
    fun abortedAndInitFailedClassifiedUpstream() {
        assertTrue(NodeConfig.isUpstreamNetworkError(500, "aborted"))
        assertTrue(NodeConfig.isUpstreamNetworkError(500, "稀饭|动漫地址初始化失败"))
        assertEquals(
            "站上游连不上（aborted），稍后重试或换站",
            NodeConfig.nodeErrorMessage(500, "/spider/x/3/category", "aborted"),
        )
        // 协议错不误归类。
        assertFalse(NodeConfig.isUpstreamNetworkError(500, "Cannot read properties of undefined"))
        assertFalse(NodeConfig.isUpstreamNetworkError(404, "aborted"))
    }

    @Test
    fun emptySiteMessageHonest() {
        assertTrue(NodeConfig.emptySiteMessage().contains("站暂不可用"))
        assertTrue(formatSpiderTestResult(0, 0).contains("站暂不可用"))
    }

    @Test
    fun thunderDecodeAndClassify() {
        val real = "https://example.com/movie.mp4"
        val encoded = Base64.getEncoder().encodeToString("AA${real}ZZ".toByteArray())
        assertEquals(real, ThunderLink.decodeThunder("thunder://$encoded"))
        assertEquals(real, PageParser.normalizePlayUrl("thunder://$encoded", null))
        assertNull(ThunderLink.decodeThunder("thunder://!!!"))
        assertEquals(ThunderLink.Kind.MAGNET, ThunderLink.classify("magnet:?xt=urn:btih:abc"))
        assertEquals(ThunderLink.Kind.ED2K, ThunderLink.classify("ed2k://|file|x|1|h|/"))
        assertEquals(ThunderLink.Kind.TORRENT, ThunderLink.classify("https://x.com/a.torrent"))
        // 磁力未装模块如实提示，装了不提示。
        assertTrue(ThunderLink.normalize("magnet:?xt=urn:btih:abc", false).second!!.contains("Thunder"))
        assertNull(ThunderLink.normalize("magnet:?xt=urn:btih:abc", true).second)
    }

    @Test
    fun liveStreamDetectHintsAndDuration() {
        // 虎牙|直播经点播详情：线路 flv / 标题直播字样即识别。
        assertTrue(LiveStreamDetect.hasLiveHint("https://cdn.example.com/live/abc.flv?token=1"))
        assertTrue(LiveStreamDetect.hasLiveHint("https://cdn.example.com/x.m3u8", "虎牙|直播"))
        assertTrue(LiveStreamDetect.hasLiveHint("https://cdn.example.com/x", "虎牙_阿里_flv"))
        assertFalse(LiveStreamDetect.hasLiveHint("https://cdn.example.com/movie.mp4", "电影"))
        // 假时长几秒跑完 / 无时长 / 位置超时长还在播。
        assertTrue(LiveStreamDetect.durationLooksLive(11_000, 8_000, true))
        assertTrue(LiveStreamDetect.durationLooksLive(35_000, 0, true))
        assertTrue(LiveStreamDetect.durationLooksLive(40_000, 30_000, true))
        // 正常点播与短视频不误判。
        assertFalse(LiveStreamDetect.durationLooksLive(600_000, 3_600_000, true))
        assertFalse(LiveStreamDetect.durationLooksLive(10_000, 20_000, true))
        assertFalse(LiveStreamDetect.durationLooksLive(15_000, 0, false))
    }

    @Test
    fun ownLocalProxyShapePassesExternalLanBlocked() {
        // 哔哩 B站线路真机形态：9978/s/<16hex> 自家代理放行。
        assertTrue(PageParser.validRemoteUrl("http://127.0.0.1:9978/s/72d04eab12bb4822"))
        assertTrue(PageParser.validRemoteUrl("http://127.0.0.1:54321/proxy?do=ck"))
        assertTrue(LocalProxy.isProxyUrlShape("http://127.0.0.1:9978/s/72d04eab12bb4822"))
        // 外部内网仍拦。
        assertFalse(PageParser.validRemoteUrl("http://127.0.0.1:9978/admin"))
        assertFalse(PageParser.validRemoteUrl("http://192.168.1.1/s/72d04eab12bb4822"))
        assertFalse(PageParser.validRemoteUrl("http://10.0.0.1/movie.mp4"))
    }

    @Test
    fun modulesEachHasOwnDef() {
        val ids = ModuleUpdate.MODULES.map { it.id }
        assertEquals(listOf("quickjs", "python", "node", "thunder"), ids)
        assertTrue(ModuleUpdate.MODULES.all { it.packageName.startsWith("com.ayu.video.module.") })
    }
}
