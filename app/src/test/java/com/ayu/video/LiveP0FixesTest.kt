package com.ayu.video

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.29 P0/P1 纯函数补测（之前修了没单测的几处）：
 * - filterLiveGroupsByBadUrls：只过滤坏地址，地址全空才删频道；
 * - vlcOptToHeader / substringAfterCommaOutsideQuotes：M3U 属性解析；
 * - sniffLiveJob：脚本地址按内容识别（列表/流/看不出）；
 * - TXT url1#url2 多线路拆分。
 */
class LiveP0FixesTest {

    private fun ch(name: String, vararg urls: String) = BoxLiveChannel(
        name = name,
        tvgId = "",
        tvgName = "",
        epg = "",
        urls = urls.toList(),
        sourceNames = urls.map { "线路" },
    )

    @Test
    fun filterBadUrls_keepsGoodAddress() {
        val groups = listOf(
            BoxLiveGroup("央视", "", listOf(ch("CCTV1", "https://a.example.com/1.m3u8", "https://b.example.com/2.m3u8"))),
        )
        val out = filterLiveGroupsByBadUrls(groups, setOf("https://a.example.com/1.m3u8"))
        assertEquals(1, out.size)
        assertEquals(1, out[0].channels.size)
        assertEquals(listOf("https://b.example.com/2.m3u8"), out[0].channels[0].urls)
        assertEquals(listOf("线路"), out[0].channels[0].sourceNames)
    }

    @Test
    fun filterBadUrls_removesChannelOnlyWhenAllAddressesBad() {
        val groups = listOf(
            BoxLiveGroup(
                "央视", "",
                listOf(
                    ch("CCTV1", "https://a.example.com/1.m3u8"),
                    ch("CCTV2", "https://b.example.com/2.m3u8"),
                ),
            ),
        )
        val out = filterLiveGroupsByBadUrls(groups, setOf("https://a.example.com/1.m3u8"))
        assertEquals(1, out.size)
        assertEquals(1, out[0].channels.size)
        assertEquals("CCTV2", out[0].channels[0].name)
    }

    @Test
    fun filterBadUrls_dropsEmptyGroup() {
        val groups = listOf(
            BoxLiveGroup("央视", "", listOf(ch("CCTV1", "https://a.example.com/1.m3u8"))),
            BoxLiveGroup("卫视", "", listOf(ch("湖南", "https://b.example.com/2.m3u8"))),
        )
        val out = filterLiveGroupsByBadUrls(groups, setOf("https://a.example.com/1.m3u8"))
        assertEquals(1, out.size)
        assertEquals("卫视", out[0].name)
    }

    @Test
    fun vlcOpt_mapsUserAgentRefererCookie() {
        assertEquals("User-Agent" to "Mozilla/5.0", LivePlaylist.vlcOptToHeader("http-user-agent=Mozilla/5.0"))
        assertEquals("Referer" to "https://site.example/", LivePlaylist.vlcOptToHeader("http-referrer=https://site.example/"))
        assertEquals("Cookie" to "k=v", LivePlaylist.vlcOptToHeader("http-cookie=k=v"))
    }

    @Test
    fun vlcOpt_ignoresUnrelated() {
        assertNull(LivePlaylist.vlcOptToHeader("network-caching=1000"))
        assertNull(LivePlaylist.vlcOptToHeader("http-user-agent="))
        assertNull(LivePlaylist.vlcOptToHeader("noequals"))
    }

    @Test
    fun commaOutsideQuotes_quotedCommaKept() {
        val line = "#EXTINF:-1 tvg-name=\"a,b\" group-title=\"央视\",CCTV-1"
        assertEquals("CCTV-1", LivePlaylist.substringAfterCommaOutsideQuotes(line))
    }

    @Test
    fun commaOutsideQuotes_plainComma() {
        assertEquals("CCTV-1", LivePlaylist.substringAfterCommaOutsideQuotes("#EXTINF:-1,CCTV-1"))
    }

    @Test
    fun commaOutsideQuotes_noComma_empty() {
        assertEquals("", LivePlaylist.substringAfterCommaOutsideQuotes("#EXTINF:-1"))
    }

    @Test
    fun sniffLiveJob_flvBytes_isStream() = runBlocking {
        val flv = byteArrayOf(0x46, 0x4C, 0x56, 0x01)
        assertEquals(Repo.SniffKind.STREAM, Repo.sniffLiveJob("http://example.com/live.php", fetchHead = { flv }))
    }

    @Test
    fun sniffLiveJob_m3uText_isList() = runBlocking {
        val list = "#EXTM3U\n#EXTINF:-1,CCTV\nhttp://example.com/a.m3u8\n".toByteArray(Charsets.UTF_8)
        assertEquals(Repo.SniffKind.LIST, Repo.sniffLiveJob("http://example.com/live.php", fetchHead = { list }))
    }

    @Test
    fun sniffLiveJob_empty_isUnknown() = runBlocking {
        assertEquals(Repo.SniffKind.UNKNOWN, Repo.sniffLiveJob("http://example.com/live.php", fetchHead = { null }))
        assertEquals(Repo.SniffKind.UNKNOWN, Repo.sniffLiveJob("http://example.com/live.php", fetchHead = { ByteArray(0) }))
    }

    @Test
    fun txt_multiUrlSplitByHash() {
        val txt = """
            央视组,#genre#
            CCTV1,https://a.example.com/1.m3u8#https://b.example.com/2.m3u8
        """.trimIndent()
        val channels = LivePlaylist.parse(txt, "默认组")
        assertEquals(2, channels.size)
        assertEquals("CCTV1", channels[0].name)
        assertEquals("CCTV1", channels[1].name)
        assertEquals("https://a.example.com/1.m3u8", channels[0].url)
        assertEquals("https://b.example.com/2.m3u8", channels[1].url)
    }
}
