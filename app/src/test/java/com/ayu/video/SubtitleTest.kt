package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.15 阶段 3：外挂字幕解析测试（SRT / VTT / ASS + cueAt 二分查找）。
 * 只用本地写死的样例文本，不碰任何真实站点与文件。
 */
class SubtitleTest {

    @Test fun srtBasic() {
        val text = """
            1
            00:00:01,000 --> 00:00:04,000
            第一行字幕

            2
            00:00:05,500 --> 00:00:08,000
            第二行
            第三行

            3
            00:01:10,250 --> 00:01:12,000
            <i>带标签的</i>字幕
        """.trimIndent()
        val cues = parseSrt(text)
        assertEquals(3, cues.size)
        assertEquals(SubtitleCue(1000, 4000, "第一行字幕"), cues[0])
        assertEquals(SubtitleCue(5500, 8000, "第二行\n第三行"), cues[1])
        assertEquals("带标签的字幕", cues[2].text)
        assertEquals(70250L, cues[2].startMs)
    }

    @Test fun srtBadBlockSkipped() {
        val text = """
            1
            不是时间行
            这块丢掉

            2
            00:00:02,000 --> 00:00:01,000
            结束比开始早，丢掉

            3
            00:00:03,000 --> 00:00:05,000
            只剩这条
        """.trimIndent()
        val cues = parseSrt(text)
        assertEquals(1, cues.size)
        assertEquals(3000L, cues[0].startMs)
    }

    @Test fun vttBasic() {
        val text = """
            WEBVTT

            NOTE 这是注释块，跳过

            00:00:01.000 --> 00:00:04.000
            Hello <b>world</b>

            00:01:02.500 --> 00:01:05.000 align:start
            第二条
        """.trimIndent()
        val cues = parseVtt(text)
        assertEquals(2, cues.size)
        assertEquals(SubtitleCue(1000, 4000, "Hello world"), cues[0])
        assertEquals(62500L, cues[1].startMs)
    }

    @Test fun assBasic() {
        val text = """
            [Script Info]
            Title: test

            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:04.00,Default,,0,0,0,,第一行{\pos(100,200)}字幕
            Dialogue: 0,0:00:05.50,0:00:08.00,Default,,0,0,0,,第二行\N换行了
            Dialogue: 0,0:01:10.25,0:01:12.00,Default,,0,0,0,,带，逗号的文本
        """.trimIndent()
        val cues = parseAss(text)
        assertEquals(3, cues.size)
        assertEquals(SubtitleCue(1000, 4000, "第一行字幕"), cues[0])
        assertEquals(SubtitleCue(5500, 8000, "第二行\n换行了"), cues[1])
        assertEquals("带，逗号的文本", cues[2].text)
    }

    @Test fun dispatchByExtension() {
        val srt = "1\n00:00:01,000 --> 00:00:02,000\n你好\n"
        assertEquals(1, parseSubtitle(srt, "a.srt").size)
        assertEquals(1, parseSubtitle(srt, "a.SRT").size)
        assertEquals(1, parseSubtitle(srt, "noext").size)
        assertTrue(parseSubtitle("不是字幕", "a.srt").isEmpty())
        assertTrue(parseSubtitle("", "a.vtt").isEmpty())
    }

    @Test fun cueAtBinarySearch() {
        val cues = listOf(
            SubtitleCue(1000, 4000, "A"),
            SubtitleCue(5000, 8000, "B"),
            SubtitleCue(9000, 12000, "C"),
        )
        assertNull(cueAt(cues, 0))
        assertNull(cueAt(cues, 999))
        assertEquals("A", cueAt(cues, 1000)?.text)
        assertEquals("A", cueAt(cues, 3999)?.text)
        assertNull(cueAt(cues, 4000))
        assertNull(cueAt(cues, 4500))
        assertEquals("B", cueAt(cues, 5000)?.text)
        assertEquals("C", cueAt(cues, 11000)?.text)
        assertNull(cueAt(cues, 12000))
        assertNull(cueAt(emptyList(), 1000))
    }

    @Test fun cueAtOverlapTakesLatestStart() {
        val cues = listOf(
            SubtitleCue(1000, 9000, "长"),
            SubtitleCue(3000, 5000, "短"),
        )
        assertEquals("长", cueAt(cues, 2000)?.text)
        assertEquals("短", cueAt(cues, 4000)?.text)
        assertEquals("长", cueAt(cues, 6000)?.text)
    }

    @Test fun timeFormats() {
        assertEquals(3723456L, parseSubtitleTime("01:02:03,456"))
        assertEquals(3723000L, parseSubtitleTime("01:02:03.000"))
        assertEquals(62500L, parseSubtitleTime("01:02.500"))
        assertEquals(1500L, parseSubtitleTime("0:00:01.50"))
        assertNull(parseSubtitleTime(""))
        assertNull(parseSubtitleTime("abc"))
        assertNull(parseSubtitleTime("99:99:99,999"))
        assertNull(parseSubtitleTime("00:00:01"))
    }
}
