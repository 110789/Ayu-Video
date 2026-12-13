package com.ayu.video

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.25 直播诊断与验活过滤（纯 JVM，不碰网络；探针本身用 fake 注入）。
 * 覆盖：
 * ① classifyPlayableBytes：m3u8/mp4/ts 能播、FLV 走直播专用内核
 *    （FLV 结论）、网页不能播、空响应与无法识别的保留（UNKNOWN 不删）、
 *    #EXTM3U 开头的频道列表不当流；
 * ② LivePlaylist.isChannelList：频道列表 vs HLS 媒体列表的文本判据；
 * ③ resolveFetchedPlaylist：.m3u8 拉回来是 HLS 流时，任务 URL 自己就是
 *    一个直链频道（P0 误判的修法），不是列表时解析，HTML 时为空；
 * ④ probeFilterChannels：同地址只探一次、不可播剔除、探不出的保留。
 */
class LiveProbeTest {

    // ---------- classifyPlayableBytes ----------

    @Test
    fun classify_m3u8Stream_isPlayable() {
        val bytes = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:8.000,\nseg1.ts\n".toByteArray(Charsets.UTF_8)
        val r = classifyPlayableBytes(bytes, "application/vnd.apple.mpegurl")
        assertEquals(ProbeVerdict.PLAYABLE, r.verdict)
    }

    @Test
    fun classify_mp4_isPlayable() {
        val bytes = byteArrayOf(0, 0, 0, 24, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())
        assertEquals(ProbeVerdict.PLAYABLE, classifyPlayableBytes(bytes, "video/mp4").verdict)
    }

    @Test
    fun classify_ts_isPlayable() {
        // v1.0.47 P2-3：只凭首字节 0x47 会把 G 开头的纯文本误判成 TS——
        // 188 字节包长下两个位置都同步才算 TS；探针读满 2048 字节，真 TS
        // 流一定够长，短输入按 UNKNOWN 落到文本分支。
        val bytes = ByteArray(189)
        bytes[0] = 0x47
        bytes[188] = 0x47
        assertEquals(ProbeVerdict.PLAYABLE, classifyPlayableBytes(bytes, "video/mp2t").verdict)
    }

    @Test
    fun classify_ts_shortInput_isUnknown() {
        // 8 字节旧用例：首字节是 0x47 但够不着第二个同步位，不能确认为 TS。
        val bytes = byteArrayOf(0x47, 0x40, 0x00, 0x10, 0x47, 0x40, 0x00, 0x10)
        assertEquals(ProbeVerdict.UNKNOWN, classifyPlayableBytes(bytes, "video/mp2t").verdict)
        // G 开头的纯文本同样不是 TS。
        val text = "GET /index HTTP/1.1".toByteArray(Charsets.UTF_8)
        assertEquals(ProbeVerdict.UNKNOWN, classifyPlayableBytes(text, "text/plain").verdict)
    }

    @Test
    fun classify_flv_isFlvVerdict() {
        // “电影刘德华”的真因：live.metshop.top → huya flv，
        // 系统 MediaPlayer 没有 FLV 解封装器；v1.0.26 起 FLV 走
        // Exo 直播内核，结论是 FLV（不是 UNPLAYABLE）。
        val bytes = "FLV\u0001\u0005\u0000\u0000\u0000\u0009\u0000\u0000\u0000\u0000".toByteArray(Charsets.UTF_8)
        val r = classifyPlayableBytes(bytes, "video/x-flv")
        assertEquals(ProbeVerdict.FLV, r.verdict)
        assertTrue(r.reason.contains("FLV"))
    }

    @Test
    fun classify_html_isUnplayable() {
        val bytes = "<!DOCTYPE html><html><head></head></html>".toByteArray(Charsets.UTF_8)
        val r = classifyPlayableBytes(bytes, "text/html")
        assertEquals(ProbeVerdict.UNPLAYABLE, r.verdict)
    }

    @Test
    fun classify_emptyAndUnknown_areKept() {
        assertEquals(ProbeVerdict.UNKNOWN, classifyPlayableBytes(byteArrayOf(), null).verdict)
        assertEquals(
            ProbeVerdict.UNKNOWN,
            classifyPlayableBytes("garbage-no-magic".toByteArray(Charsets.UTF_8), null).verdict,
        )
    }

    @Test
    fun classify_m3u8ChannelList_isNotAStream() {
        // #EXTM3U 开头也可能是频道列表（不是流）——判 UNKNOWN 保留不删，
        // 别把列表当流判成能播。
        val bytes = "#EXTM3U\n#EXTINF:-1,CCTV1\nhttp://example.com/cctv1.m3u8\n".toByteArray(Charsets.UTF_8)
        assertEquals(ProbeVerdict.UNKNOWN, classifyPlayableBytes(bytes, null).verdict)
    }

    // ---------- isChannelList ----------

    @Test
    fun isChannelList_m3uChannelList_true() {
        val text = "#EXTM3U\n#EXTINF:-1 tvg-name=\"CCTV1\" group-title=\"央视\",CCTV1\n" +
            "http://example.com/cctv1.m3u8\n"
        assertTrue(LivePlaylist.isChannelList(text))
    }

    @Test
    fun isChannelList_hlsMediaPlaylist_false() {
        val text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:8\n" +
            "#EXTINF:8.000,\nseg1.ts\n#EXTINF:8.000,\nseg2.ts\n"
        assertFalse(LivePlaylist.isChannelList(text))
    }

    @Test
    fun isChannelList_hlsWithAbsoluteTsUrls_false() {
        // HLS 分片是绝对地址时也不能误判：#EXTINF 逗号后无标题、下一行是 .ts。
        val text = "#EXTM3U\n#EXTINF:8.000,\nhttps://cdn.example.com/seg1.ts\n"
        assertFalse(LivePlaylist.isChannelList(text))
    }

    @Test
    fun isChannelList_txt_true() {
        val text = "CCTV1,http://example.com/cctv1.m3u8\nCCTV2,http://example.com/cctv2.m3u8\n"
        assertTrue(LivePlaylist.isChannelList(text))
    }

    @Test
    fun isChannelList_htmlAndEmpty_false() {
        assertFalse(LivePlaylist.isChannelList("<html><body>not found</body></html>"))
        assertFalse(LivePlaylist.isChannelList(""))
    }

    // ---------- resolveFetchedPlaylist ----------

    @Test
    fun resolveFetchedPlaylist_hlsStream_becomesOneDirectChannel() {
        // P0 误判的修法：.m3u8 任务拉回来是 HLS 流时，任务 URL 自己就是
        // 一个直链频道（用原频道名），不再进 parse() 出 0 个频道静默丢弃。
        val job = Repo.LivePlaylistJob(
            "http://live.metshop.top/huya/11342424?cdn=alicdn", "电影频道", "电影刘德华",
        )
        val hls = "#EXTM3U\n#EXT-X-VERSION:3\n#EXTINF:8.000,\nseg1.ts\n"
        val out = Repo.resolveFetchedPlaylist(job, hls)
        assertEquals(1, out.size)
        assertEquals("电影刘德华", out[0].name)
        assertEquals("http://live.metshop.top/huya/11342424?cdn=alicdn", out[0].url)
        assertEquals("电影频道", out[0].group)
    }

    @Test
    fun resolveFetchedPlaylist_hlsStream_noChannelNameFallsBackToGroup() {
        val job = Repo.LivePlaylistJob("http://example.com/s.m3u8", "卫视")
        val hls = "#EXTM3U\n#EXTINF:8.000,\nseg1.ts\n"
        val out = Repo.resolveFetchedPlaylist(job, hls)
        assertEquals(1, out.size)
        assertEquals("卫视", out[0].name)
    }

    @Test
    fun resolveFetchedPlaylist_channelList_parsed() {
        val job = Repo.LivePlaylistJob("http://example.com/list.m3u", "央视")
        val list = "#EXTM3U\n#EXTINF:-1,CCTV1\nhttp://example.com/cctv1.m3u8\n" +
            "#EXTINF:-1,CCTV2\nhttp://example.com/cctv2.m3u8\n"
        val out = Repo.resolveFetchedPlaylist(job, list)
        assertEquals(2, out.size)
        assertEquals("CCTV1", out[0].name)
    }

    @Test
    fun resolveFetchedPlaylist_html_empty() {
        val job = Repo.LivePlaylistJob("http://example.com/list.txt", "组")
        assertTrue(Repo.resolveFetchedPlaylist(job, "<html>404</html>").isEmpty())
    }

    // ---------- probeFilterChannels ----------

    @Test
    fun probeFilterChannels_removesUnplayableKeepsUnknown() = runBlocking {
        val channels = listOf(
            LivePlaylist.LiveChannel("好台", "https://example.com/probe-good-a.m3u8", "组"),
            LivePlaylist.LiveChannel("FLV台", "https://example.com/probe-flv-a.flv", "组"),
            LivePlaylist.LiveChannel("超时台", "https://example.com/probe-timeout-a.m3u8", "组"),
            LivePlaylist.LiveChannel("好台同址", "https://example.com/probe-good-a.m3u8", "组"),
            LivePlaylist.LiveChannel("死链台", "https://example.com/probe-dead-a.m3u8", "组"),
        )
        // v1.0.30：计数器必须是原子的——4 个 async 在 Dispatchers.IO 上
        // 并发跑，普通 var 的 probeCalls++ 会丢增量（3 而不是 4），
        // 测试随机失败；生产代码的 LiveProbeCache.get/put 本来就有锁。
        val probeCalls = java.util.concurrent.atomic.AtomicInteger(0)
        val result = Repo.probeFilterChannels(channels, probe = { ch ->
            probeCalls.incrementAndGet()
            val url = ch.url
            when {
                url.contains("good") -> ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流")
                url.contains("flv") -> ProbeResult(ProbeVerdict.FLV, "FLV 格式，走直播专用内核")
                url.contains("dead") -> ProbeResult(ProbeVerdict.UNPLAYABLE, "HTTP 404")
                else -> ProbeResult(ProbeVerdict.UNKNOWN, "超时")
            }
        })
        // 同地址只探一次（5 个频道、4 个不同地址）
        assertEquals(4, probeCalls.get())
        // v1.0.26：FLV 不再剔除（走直播专用内核能播），只剔真不能播的
        assertEquals(4, result.kept.size)
        assertEquals(1, result.removed.size)
        assertEquals("死链台", result.removed[0].name)
        assertTrue(result.kept.any { it.name == "FLV台" })
        // 探不出的保留（UNKNOWN 不删）
        assertTrue(result.kept.any { it.name == "超时台" })
    }

    // v1.0.27：验活进度回调——每批报一次（已探数/总数），从 0 开始、
    // 最后一次是（总数/总数），直播页据此显示“正在验活 x/N…”。
    @Test
    fun probeFilterChannels_reportsProgress() = runBlocking {
        val channels = (1..20).map {
            LivePlaylist.LiveChannel("台$it", "https://example.com/prog-$it.m3u8", "组")
        }
        val events = ArrayList<Pair<Int, Int>>()
        val result = Repo.probeFilterChannels(
            channels,
            probe = { ProbeResult(ProbeVerdict.PLAYABLE, "m3u8 流") },
            onProgress = { done, total -> events.add(done to total) },
        )
        assertEquals(20, result.kept.size)
        assertTrue(events.isNotEmpty())
        assertEquals(0 to 20, events.first())
        assertEquals(20 to 20, events.last())
        // 16 路一批：20 个地址分两批，进度单调不减
        assertTrue(events.zipWithNext().all { (a, b) -> b.first >= a.first })
    }

    // v1.0.27：验活硬上限——超过 deadlineMs 的地址不再探、直接保留
    // （宁可多留一个播不了的，也不无限等下去）；已探出的 UNPLAYABLE
    // 仍剔除。
    @Test
    fun probeFilterChannels_deadlineKeepsUnprobed() = runBlocking {
        val channels = (1..40).map {
            LivePlaylist.LiveChannel("台$it", "https://example.com/deadline-$it.m3u8", "组")
        }
        val result = Repo.probeFilterChannels(
            channels,
            probe = { _: LivePlaylist.LiveChannel ->
                kotlinx.coroutines.delay(200)
                ProbeResult(ProbeVerdict.UNPLAYABLE, "HTTP 404")
            },
            deadlineMs = 100L,
        )
        // v1.0.38：第 7 件把探针从 16 路改成 8 路——第一批 8 个探完
        // （并行，约 200ms），第二批开始前已超时 → 停住：剩下的
        // 32 个没探、直接保留。
        assertEquals(8, result.removed.size)
        assertEquals(32, result.kept.size)
    }

    // ---------- v1.0.28：上游错误短片 ----------
    //
    // 264788.xyz 全批 26 个共用一个失效 livekey，302 后全是
    // static.tv.darwinchow.com/status/error_account_pirated.mp4——
    // 内容是合法 mp4，不加这一条探针会误判 PLAYABLE，播放器就放一段
    // “账号异常”短片。判 UNPLAYABLE 后过滤隐藏（源活了 24 小时后重探恢复）。

    @Test
    fun errorClip_piratedMp4_isErrorClip() {
        assertTrue(
            isUpstreamErrorClipUrl(
                "https://static.tv.darwinchow.com/status/error_account_pirated.mp4",
            ),
        )
    }

    @Test
    fun errorClip_unauthorizedMp4_isErrorClip() {
        assertTrue(
            isUpstreamErrorClipUrl(
                "https://static.tv.darwinchow.com/status/error_unauthorized.mp4?x=1",
            ),
        )
    }

    @Test
    fun errorClip_normalStream_isNotErrorClip() {
        assertFalse(isUpstreamErrorClipUrl("https://live.metshop.top/huya/11342424"))
        assertFalse(isUpstreamErrorClipUrl("http://example.com/cctv1.m3u8"))
        assertFalse(isUpstreamErrorClipUrl("http://example.com/live.flv"))
        assertFalse(isUpstreamErrorClipUrl("http://example.com/error_page.html"))
    }

    // ---------- v1.0.28：探针失败映射（死链判 UNPLAYABLE） ----------

    // v1.0.29 P0-3：网络异常改判 UNKNOWN（保留不删）——以前这里断言
    // UNPLAYABLE，是修完没同步的过期期望；断网开直播页会永久删频道
    // 的根因就在这。
    @Test
    fun probeFailure_refused_isUnknown() {
        val r = probeFailureVerdict(java.net.ConnectException("Connection refused"))
        assertEquals(ProbeVerdict.UNKNOWN, r.verdict)
    }

    @Test
    fun probeFailure_unknownHost_isUnknown() {
        val r = probeFailureVerdict(java.net.UnknownHostException("video.epaper.pybtv.cn"))
        assertEquals(ProbeVerdict.UNKNOWN, r.verdict)
    }

    @Test
    fun probeFailure_timeout_isKeptUnknown() {
        // 超时分不清死链还是慢网，仍判 UNKNOWN 保留（番禺综合那条沙箱
        // 就是超时，仍走这条；点播时失败页 + 同名重试兜底）。
        val r = probeFailureVerdict(java.net.SocketTimeoutException("Read timed out"))
        assertEquals(ProbeVerdict.UNKNOWN, r.verdict)
    }

    @Test
    fun probeFailure_generic_isKeptUnknown() {
        val r = probeFailureVerdict(java.io.IOException("reset by peer"))
        assertEquals(ProbeVerdict.UNKNOWN, r.verdict)
    }

    // ---------- v1.0.29 P0-3：网络失败原因识别（旧缓存迁移用） ----------

    @Test
    fun networkFailureReason_matchesNetworkCauses() {
        assertTrue(LiveProbeCache.isNetworkFailureReason("域名无法解析"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("连接被拒绝"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("空响应"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("探针超时"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("UnknownHostException: x"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("ConnectException: refused"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("SocketTimeoutException"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("HTTP 503"))
        assertTrue(LiveProbeCache.isNetworkFailureReason("HTTP 500"))
    }

    @Test
    fun networkFailureReason_rejectsRealDeadLinks() {
        assertFalse(LiveProbeCache.isNetworkFailureReason("HTTP 404"))
        assertFalse(LiveProbeCache.isNetworkFailureReason("HTTP 403"))
        assertFalse(LiveProbeCache.isNetworkFailureReason("文件头不匹配"))
    }
}
