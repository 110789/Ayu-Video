package com.ayu.video

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.85 回归：核心解析链对齐 TVBoxOS/FongMi + 用户六项反馈。 */
class Fix85Test {

    @Test
    fun dialogLightTranslucent() {
        assertEquals(Color.White, dialogContainerColor(false))
        assertEquals(Color(0xFF1F1F22), dialogContainerColor(true))
        assertTrue(dialogContainerColor(false).alpha == 1f && dialogContainerColor(true).alpha == 1f)
    }

    @Test
    fun episodeForLine_matchesNameAndNumber() {
        val line = MacCms.MacLine(
            "4k",
            listOf(
                MacCms.Ep("预告", "https://cdn.test/p.m3u8"),
                MacCms.Ep("第2集", "https://cdn.test/e2.m3u8"),
                MacCms.Ep("正片", "https://cdn.test/main.m3u8"),
            ),
        )
        assertEquals("https://cdn.test/e2.m3u8", MacCms.episodeForLine(line, 2, "")?.url)
        assertEquals("https://cdn.test/main.m3u8", MacCms.episodeForLine(line, 1, "正片")?.url)
        val single = MacCms.MacLine("4k", listOf(MacCms.Ep("正片", "https://cdn.test/m.m3u8")))
        assertEquals("https://cdn.test/m.m3u8", MacCms.episodeForLine(single, 1, "")?.url)
    }

    @Test
    fun parsePlayer_headersMsgJxArray() {
        val p = SpiderJson.parsePlayer(
            """{"parse":"0","jx":1,"url":"[\"1080\",\"https://cdn.test/a.m3u8\"]","headers":{"Referer":"https://site.test/"},"msg":""}""",
        )
        assertEquals(0, p.parse)
        assertEquals(1, p.jx)
        assertEquals("https://cdn.test/a.m3u8", p.url)
        assertEquals("https://site.test/", p.header["Referer"])
        val q = SpiderJson.parsePlayer("""{"url":"","msg":"需要登录","header":"{\"Cookie\":\"a=b\"}"}""")
        assertEquals("需要登录", q.msg)
        assertEquals("a=b", q.header["Cookie"])
    }

    @Test
    fun liveChannelsCache_roundTrip() {
        val channels = listOf(
            LivePlaylist.LiveChannel(
                "CCTV1", "https://cdn.test/live.m3u8", "央视", "cctv1",
                mapOf("User-Agent" to "UA"),
            ),
        )
        val back = Repo.liveChannelsCacheFromJson(Repo.liveChannelsCacheToJson(channels))
        assertEquals(channels, back)
        assertTrue(Repo.liveChannelsCacheFromJson("not json").isEmpty())
        assertTrue(Repo.liveChannelsCacheFromJson(null).isEmpty())
    }

    @Test
    fun attemptSwitchTimeout_notTruncatingLines() {
        // 每线硬超时默认 45 秒，梯子总上限必须容得下多条线逐条试。
        assertTrue(ATTEMPT_SWITCH_TIMEOUT_MS >= 600_000L)
    }
}
