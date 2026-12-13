package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.12 单元测试（纯 JVM）：直播播放列表解析。
 * 样本来自用户 gitee 配置里第 1 个 lives（稳定央卫，m3u 形态，实测 120 个频道）
 * 与第 2 个（江苏移动，txt 形态，实测 190 个频道）的真实拉取结果——
 * 测试资源是这两个文件的原样拷贝（app/src/test/resources/）。
 */
class LivePlaylistTest {

    private fun resource(name: String): String =
        javaClass.classLoader!!.getResource(name)!!.readText()

    @Test
    fun realM3uPlaylistParses() {
        val text = resource("playlist-cctv.txt")
        val channels = LivePlaylist.parse(text, "稳定央卫")
        // 实测：120 个频道（curl + 解析脚本数过）
        assertEquals(120, channels.size)
        val groups = channels.map { it.group }.distinct()
        assertEquals(4, groups.size)
        assertTrue(groups.contains("央视IPV4"))
        assertTrue(groups.contains("卫视IPV4"))
        assertTrue(groups.contains("4K8K频道"))
        assertTrue(groups.contains("历年春晚"))
        // 央视 1 套在里面；真实列表里它的地址是 live.php?id=CCTV1
        //（无后缀，formatOf 标“其他”只是展示标签，播放器仍按流地址播）
        val cctv1 = channels.firstOrNull { it.name.contains("CCTV1") || it.name.contains("CCTV-1") }
        assertTrue(cctv1 != null)
        assertEquals("其他", LivePlaylist.formatOf(cctv1!!.url))
        // 真 .m3u8 后缀的频道确实存在（列表里 18 条，如 CGTN）
        val m3u8one = channels.firstOrNull { LivePlaylist.formatOf(it.url) == "m3u8" }
        assertTrue(m3u8one != null)
        // 没有垃圾行（日期名/提示语）混进来
        assertTrue(channels.none { it.name.contains("列表更新") || it.name.contains("温馨提示") })
        assertTrue(channels.none { it.name.matches(Regex("^\\d{4}-\\d{2}-\\d{2}.*")) })
    }

    @Test
    fun m3uGroupAndUrlCleanup() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-name="CCTV1" group-title="央视IPV4",CCTV1
            https://example.com/cctv1/index.m3u8
            #EXTINF:-1 tvg-name="轮播1" group-title="轮播频道,,DE=3",轮播1
            https://example.com/lunbo/index.m3u8${'$'}1M
            #EXTINF:-1 tvg-name="" group-title="卫视IPV4",湖南卫视
            https://example.com/hunan.flv
        """.trimIndent()
        val channels = LivePlaylist.parse(text, "默认组")
        assertEquals(3, channels.size)
        assertEquals("央视IPV4", channels[0].group)
        assertEquals("https://example.com/cctv1/index.m3u8", channels[0].url)
        // 分组名去掉 ",,DE=3" 尾巴；地址去掉末尾 "$1M" 后缀
        assertEquals("轮播频道", channels[1].group)
        assertEquals("https://example.com/lunbo/index.m3u8", channels[1].url)
        assertEquals("湖南卫视", channels[2].name)
        assertEquals("flv", LivePlaylist.formatOf(channels[2].url))
    }

    // v1.0.27：M3U 的 tvg-id 解析时留下来（之前解析时就丢了）；TXT
    // 频道没有 tvg-id，留空、EPG 按频道名回退。
    @Test
    fun m3uKeepsTvgId_txtHasNoTvgId() {
        val m3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV1" group-title="央视",CCTV-1 综合
            https://example.com/cctv1.m3u8
            #EXTINF:-1 tvg-name="湖南卫视" group-title="卫视",湖南卫视
            https://example.com/hunan.m3u8
        """.trimIndent()
        val m3uChannels = LivePlaylist.parse(m3u, "默认组")
        assertEquals(2, m3uChannels.size)
        assertEquals("cctv1", m3uChannels[0].tvgId)
        assertEquals("", m3uChannels[1].tvgId)
        val txt = """
            央视组,#genre#
            CCTV1,https://example.com/cctv1.m3u8
        """.trimIndent()
        val txtChannels = LivePlaylist.parse(txt, "默认组")
        assertEquals(1, txtChannels.size)
        assertEquals("", txtChannels[0].tvgId)
    }

    @Test
    fun txtGenreGroupsAndJunkFilter() {
        val text = """
            央视组,#genre#
            CCTV1,https://example.com/cctv1.m3u8
            CCTV2,https://example.com/cctv2.m3u8
            卫视组,#genre#
            湖南卫视,https://example.com/hunan.m3u8
            2026-12-06 10:24:24,https://example.com/time.mp4
            列表更新时间：2026-12-06,https://example.com/x.m3u8
            温馨提示：请勿相信广告,https://example.com/y.m3u8
        """.trimIndent()
        val channels = LivePlaylist.parse(text, "默认组")
        assertEquals(3, channels.size)
        assertEquals("央视组", channels[0].group)
        assertEquals("CCTV1", channels[0].name)
        assertEquals("卫视组", channels[2].group)
        assertEquals("湖南卫视", channels[2].name)
    }

    @Test
    fun formatDetection() {
        assertEquals("m3u8", LivePlaylist.formatOf("https://a.com/x/index.m3u8"))
        assertEquals("m3u8", LivePlaylist.formatOf("https://a.com/x.m3u8?token=abc"))
        assertEquals("flv", LivePlaylist.formatOf("http://cfss.cc/cdn/huya/abc.flv"))
        assertEquals("mp4", LivePlaylist.formatOf("https://a.com/x.mp4"))
        assertEquals("其他", LivePlaylist.formatOf("https://a.com/live"))
    }

    /**
     * v1.0.27 闪退回归：同 URL 以不同名字出现两次（TXT 列表常见，
     * 如 CCTV-1 / 央视 1 同流），解析会原样保留两条；直播页 LazyColumn
     * 的 key 只用 url 就会重复 key 抛 IllegalArgumentException 闪退，
     * liveItemKey（url#下标）必须把它们区分开。
     */
    // ---------- v1.0.31：同组同名同地址去重（源文件本身重复列出） ----------

    @Test
    fun parse_dedupsSameNameSameUrlSameGroup() {
        val text = """
            央视组,#genre#
            CCTV17,https://example.com/cctv17.flv
            CCTV17,https://example.com/cctv17.flv
            CCTV第一剧场,https://example.com/theater.flv
            CCTV第一剧场,https://example.com/theater.flv
            CCTV17,https://example.com/cctv17-other.flv
            CCTV18,https://example.com/cctv17.flv
        """.trimIndent()
        val channels = LivePlaylist.parse(text, "默认组")
        // 同组同名同地址各只留一条；同名不同地址（多线路）与同地址不同名都保留。
        assertEquals(4, channels.size)
        assertEquals(
            listOf("CCTV17", "CCTV第一剧场", "CCTV17", "CCTV18"),
            channels.map { it.name },
        )
    }

    @Test
    fun parseM3u_dedupsSameNameSameUrlSameGroupKeepsOtherGroups() {
        val text = """
            #EXTM3U
            #EXTINF:-1 group-title="央视",CCTV17
            https://example.com/cctv17.flv
            #EXTINF:-1 group-title="央视",CCTV17
            https://example.com/cctv17.flv
            #EXTINF:-1 group-title="卫视",CCTV17
            https://example.com/cctv17.flv
        """.trimIndent()
        val channels = LivePlaylist.parse(text, "默认组")
        // 同组重复只留一条；同名同地址在不同组里是两条，保留。
        assertEquals(2, channels.size)
        assertEquals("央视", channels[0].group)
        assertEquals("卫视", channels[1].group)
    }

    @Test
    fun duplicateUrlChannelsGetDistinctKeys() {
        val text = """
            CCTV-1,https://example.com/same.m3u8
            央视 1,https://example.com/same.m3u8
            CCTV-2,https://example.com/cctv2.m3u8
        """.trimIndent()
        val channels = LivePlaylist.parse(text, "默认组")
        assertEquals(3, channels.size)
        val keys = channels.mapIndexed { i, ch -> LivePlaylist.liveItemKey(ch, i) }
        assertEquals(3, keys.distinct().size)
        assertTrue(keys[0] != keys[1])
        assertTrue(keys[0].startsWith("https://example.com/same.m3u8#"))
    }
}
