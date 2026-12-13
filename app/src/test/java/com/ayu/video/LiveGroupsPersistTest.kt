package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.27：直播分组持久化（liveGroupsToJson / liveGroupsFromJson）纯函数测试。
 * 根因：liveGroups 之前只存在内存里，init() 从不读回——进程一重启
 * （装新版、系统杀后台）导入的直播就全没了，直播页只剩“还没有直播数据”
 * （用户 1.0.26 实测）。现在每次改动写 prefs "lives"，启动时读回。
 */
class LiveGroupsPersistTest {

    private fun sampleGroups() = listOf(
        BoxLiveGroup(
            "央视", "",
            listOf(
                BoxLiveChannel("CCTV1", "cctv1", "CCTV1", "", listOf("https://example.com/cctv1.m3u8"), listOf("源1")),
                BoxLiveChannel("CCTV2", "", "", "https://example.com/epg.xml", listOf("https://example.com/cctv2.m3u8", "https://example.com/cctv2b.m3u8"), listOf("源1", "源2")),
            ),
        ),
        BoxLiveGroup(
            "卫视", "1234",
            listOf(
                BoxLiveChannel("湖南卫视", "hunan", "湖南卫视", "", listOf("https://example.com/hunan.m3u8"), listOf("源1")),
            ),
        ),
    )

    @Test
    fun roundTripKeepsEverything() {
        val groups = sampleGroups()
        val restored = liveGroupsFromJson(liveGroupsToJson(groups))
        assertEquals(groups, restored)
        // tvgId、epg、多地址、分组密码都在
        assertEquals("cctv1", restored[0].channels[0].tvgId)
        assertEquals("https://example.com/epg.xml", restored[0].channels[1].epg)
        assertEquals(2, restored[0].channels[1].urls.size)
        assertEquals("1234", restored[1].password)
    }

    @Test
    fun malformedJsonReturnsEmpty() {
        assertTrue(liveGroupsFromJson("").isEmpty())
        assertTrue(liveGroupsFromJson("not json").isEmpty())
        assertTrue(liveGroupsFromJson("{}").isEmpty())
        assertTrue(liveGroupsFromJson("{\"lives\": []}").isEmpty())
    }

    @Test
    fun channelsWithoutUrlsAreDropped() {
        val json = "{\"lives\": [{\"group\": \"空组\", \"password\": \"\", \"channels\": [" +
            "{\"name\": \"无地址台\", \"tvg-id\": \"\", \"tvg-name\": \"\", \"epg\": \"\", \"urls\": [], \"sourceNames\": []}," +
            "{\"name\": \"有地址台\", \"tvg-id\": \"x\", \"tvg-name\": \"\", \"epg\": \"\", \"urls\": [\"https://example.com/a.m3u8\"], \"sourceNames\": [\"源1\"]}" +
            "]}]}"
        val restored = liveGroupsFromJson(json)
        assertEquals(1, restored.size)
        assertEquals(1, restored[0].channels.size)
        assertEquals("有地址台", restored[0].channels[0].name)
        assertEquals("x", restored[0].channels[0].tvgId)
    }
}
