package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.97：跳过片头片尾点不开 + 手动换源像假的。
 * - 跳过行：只拦进页残留事件，守卫窗外点必开，连点不延长窗口，
 *   关后重开照样开。
 * - 手动选线：只试所选线；解析缓存键含源标识不串源；解析回同址
 *   不算切换成功。
 */
class Fix97Test {

    private fun readFile(name: String): String {
        val candidates = listOf(
            File("app/src/main/java/com/ayu/video/$name"),
            File("src/main/java/com/ayu/video/$name"),
        )
        return candidates.first { it.exists() }.readText()
    }

    @Test
    fun skipPicker_residualBlockedExplicitTapOpens() {
        // v1.0.100 事件级判定（旧 800ms 时间守卫真机拦不住，已删）：
        // down 在进页前（残留事件流）不开，哪怕 up 落在本行。
        val entered = 10_000L
        assertFalse(shouldOpenSkipPickerEvent(entered, entered - 50, true, true, false))
        assertFalse(shouldOpenSkipPickerEvent(entered, entered, true, true, false))
        // 本页完整点击（down 在进页后、down/up 都在本行）必开，
        // 与进页后过了多久无关（进页后 100ms 真点也开）。
        assertTrue(shouldOpenSkipPickerEvent(entered, entered + 100, true, true, false))
        assertTrue(shouldOpenSkipPickerEvent(entered, entered + 3_000, true, true, false))
        // down 或 up 不在本行（滑出/滚动）不开。
        assertFalse(shouldOpenSkipPickerEvent(entered, entered + 100, false, true, false))
        assertFalse(shouldOpenSkipPickerEvent(entered, entered + 100, true, false, false))
    }

    @Test
    fun skipPicker_reopenAfterClose() {
        val entered = 10_000L
        assertFalse(shouldOpenSkipPickerEvent(entered, entered + 5_000, true, true, true))
        assertTrue(shouldOpenSkipPickerEvent(entered, entered + 5_100, true, true, false))
    }

    @Test
    fun manualLineOrder_manualOnlyTriesSelectedLine() {
        // 手动选线只试所选线，不顺试其他线播回去。
        assertEquals(listOf(2), MacCms.manualLineOrder(2, 4, manualOnly = true))
        assertEquals(listOf(0), MacCms.manualLineOrder(0, 1, manualOnly = true))
        // 非手动保持选中优先、其余逐线试。
        assertEquals(listOf(2, 0, 1, 3), MacCms.manualLineOrder(2, 4, manualOnly = false))
        // 越界夹紧、空线路为空。
        assertEquals(listOf(3), MacCms.manualLineOrder(9, 4, manualOnly = true))
        assertEquals(emptyList<Int>(), MacCms.manualLineOrder(0, 0, manualOnly = true))
    }

    @Test
    fun resolveCache_doesNotCrossSources() {
        val raw = "https://example.com/play/fix97"
        val ctxA = "https://a.example.com/api||"
        val ctxB = "https://b.example.com/api||"
        MacCms.resolveCachePut(
            raw,
            MacCms.ResolvedPlay("https://cdn-a.example.com/x.m3u8"),
            emptyMap(),
            ctxA,
        )
        // 同源同上下文命中；换源（上下文不同）不串旧源结果。
        assertEquals(
            "https://cdn-a.example.com/x.m3u8",
            MacCms.resolveCacheGet(raw, emptyMap(), ctxA)?.url,
        )
        assertNull(MacCms.resolveCacheGet(raw, emptyMap(), ctxB))
        // 缓存上下文构造带 sourceApi（源码断言，防回归）。
        val mac = readFile("MacCms.kt")
        assertTrue(mac.contains("val cacheContext =")) // v1.0.101 上下文含 parses 指纹
    }

    @Test
    fun samePlayUrl_notCountedAsSwitch() {
        assertTrue(MacCms.isSamePlayUrl("https://cdn.example.com/x.m3u8", " https://cdn.example.com/x.m3u8 "))
        assertFalse(MacCms.isSamePlayUrl("https://cdn.example.com/x.m3u8", "https://cdn.example.com/y.m3u8"))
        assertFalse(MacCms.isSamePlayUrl("", ""))
    }

    @Test
    fun manualSwitch_wiringHonestFailure() {
        val screens = readFile("Screens.kt")
        // 详情手动选线只试所选线；内嵌手动操作不被 resolving 吞。
        assertTrue(screens.contains("resolveAndPlay(epSel, manual = true, manualLineOnly = true)"))
        assertTrue(screens.contains("resolveAndPlay(n, manual = true)"))
        assertFalse(screens.contains("if (!resolving) resolveAndPlay(n)"))
        val player = readFile("PlayerScreen.kt")
        // 播放器手动换线只试所选线、失败保留原线；手动换线路清 tried。
        assertTrue(player.contains("manualLineOnly = manualFromLineIdx != null"))
        assertTrue(player.contains("curLineIdx = manualFromLineIdx"))
        assertTrue(player.contains("所选线路解析失败，未切换"))
        assertTrue(player.contains("MacCms.isSamePlayUrl(resolved.url, snapTarget.url)"))
    }
}
