package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.55：详情页两项回归（纯函数，不用 Compose 运行时）。
 * A：海报格子高度跟图片实际比例走——竖图 2:3，横图高 = 宽 / 宽高比，
 * 拿不到比例回退 2:3；简介行距 1.8 倍是排版常量，JVM 测不到，见预览。
 * B：选集收起横滑 + 展开——横滑行滚动目标是选中集的下标；展开态是
 * FlowRow 流式排布（JVM 测不到排版），长集名完整显示靠 pill 按内容宽，
 * 见预览；分组逻辑（episodeGroupRanges）本身未动。
 */
class Fix55Test {

    @Test
    fun detailHeaderPosterSize_defaultIs2to3() {
        val (w, h) = detailHeaderPosterSize()
        assertEquals(115f, w, 0.001f)
        assertEquals(172.5f, h, 0.001f)
    }

    @Test
    fun detailHeaderPosterSize_portraitKeeps2to3() {
        // 竖图 2:3——120 宽对应 180 高，和现在一样。
        val (w, h) = detailHeaderPosterSize(120f, 2f / 3f)
        assertEquals(120f, w, 0.001f)
        assertEquals(180f, h, 0.001f)
    }

    @Test
    fun detailHeaderPosterSize_landscapeFollowsAspect() {
        // 横图 1.84:1（预览里的宽海报本体 390×212）——120 / 1.84 ≈ 65.2，
        // 格子恰好包住图片，里面不再有灰底空白带。
        val (w, h) = detailHeaderPosterSize(120f, 1.84f)
        assertEquals(120f, w, 0.001f)
        assertEquals(120f / 1.84f, h, 0.01f)
    }

    @Test
    fun detailHeaderPosterSize_ultraWide() {
        // 超宽 2.4:1——120 / 2.4 = 50。
        val (w, h) = detailHeaderPosterSize(120f, 2.4f)
        assertEquals(120f, w, 0.001f)
        assertEquals(50f, h, 0.001f)
    }

    @Test
    fun detailHeaderPosterSize_nullAspectFallsBackTo2to3() {
        val (w, h) = detailHeaderPosterSize(120f, null)
        assertEquals(120f, w, 0.001f)
        assertEquals(180f, h, 0.001f)
    }

    @Test
    fun detailHeaderPosterSize_invalidAspectFallsBackTo2to3() {
        // 宽高比 0、负数、NaN、无穷大都非法，回退 2:3，不让格子算出 0/负数/无限高。
        listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY).forEach { bad ->
            val (w, h) = detailHeaderPosterSize(120f, bad)
            assertEquals(120f, w, 0.001f)
            assertEquals(180f, h, 0.001f)
        }
    }

    @Test
    fun episodeScrollIndex_foundInMiddle() {
        val shown = (1..25).map { it to "第${it}集" }
        assertEquals(12, episodeScrollIndex(shown, 13))
    }

    @Test
    fun episodeScrollIndex_firstAndLast() {
        val shown = (1..25).map { it to "第${it}集" }
        assertEquals(0, episodeScrollIndex(shown, 1))
        assertEquals(24, episodeScrollIndex(shown, 25))
    }

    @Test
    fun episodeScrollIndex_notFoundReturnsMinusOne() {
        val shown = (1..25).map { it to "第${it}集" }
        assertEquals(-1, episodeScrollIndex(shown, 26))
        assertEquals(-1, episodeScrollIndex(emptyList(), 1))
    }

    @Test
    fun episodeScrollIndex_reversedListStillMatches() {
        // 倒序显示时列表已倒过，下标照样对得上（第 25 集在倒序列表的第 0 位）。
        val shown = (25 downTo 1).map { it to "第${it}集" }
        assertEquals(0, episodeScrollIndex(shown, 25))
        assertEquals(24, episodeScrollIndex(shown, 1))
    }
}
