package com.ayu.video

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.22：历史 JSON 编解码、海报副标题（posterSubtitle 纯函数）。
 *
 * v1.0.44 P2-0：resolveResumeDisplay 与 ResumeDisplay 已删（“继续观看”卡
 * 在 v1.0.43 P0-6 已删，生产代码零调用），测它的 7 个测试与 entry() /
 * lookupVideo() 辅助一并删除；历史 JSON 与海报副标题的测试保留。
 */
class ResumeDisplayTest {

    @Test
    fun historyJson_roundTripKeepsTitleAndPic() {
        val e = HistoryEntry("mac:x:1", 567_000L, 3_027_000L, 3, "存档标题", "https://cdn/pic.jpg")
        val back = historyEntryFromJson("mac:x:1", historyEntryToJson(e))
        assertEquals(e, back)
    }

    @Test
    fun historyJson_oldEntryWithoutTitlePic_loadsEmpty() {
        // 老记录只有 pos/dur/ep 三个字段，缺 title/pic 默认空（由详情回填补）
        val back = historyEntryFromJson(
            "mac:x:1",
            JSONObject().put("pos", 1000L).put("dur", 2000L).put("ep", 2),
        )
        assertEquals(HistoryEntry("mac:x:1", 1000L, 2000L, 2, "", ""), back)
    }

    @Test
    fun posterSubtitle_yearAndGenre() {
        assertEquals("2026 · 奇幻/古装", posterSubtitle(2026, "奇幻/古装"))
    }

    @Test
    fun posterSubtitle_yearOnly() {
        assertEquals("2026", posterSubtitle(2026, ""))
    }

    @Test
    fun posterSubtitle_genreOnly() {
        assertEquals("动作", posterSubtitle(0, "动作"))
    }

    @Test
    fun posterSubtitle_neither_empty() {
        assertEquals("", posterSubtitle(0, "  "))
    }
}
