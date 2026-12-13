package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.32 多选删除（视频源按 api、直播源按组名）——纯函数单测。
 * Repo.removeSources / removeLiveGroups 本身要 SharedPreferences，不进
 * JVM 单测（见 SourceRenameTest 的惯例）；删的逻辑在 filterOutSources /
 * filterOutLiveGroups / pickDisplaySource / multiDeleteConfirmText 这
 * 四个纯函数里测，真机只验 UI（勾选、弹窗、写盘）。
 * “取消”也覆盖：取消 = 不调删除（空选择集等于没删），数据原样不动。
 */
class MultiSelectDeleteTest {

    private fun src(name: String, api: String, enabled: Boolean = true) =
        VideoSource(name, api, "maccms", emptyList(), enabled = enabled)

    private fun group(name: String) = BoxLiveGroup(name, "", emptyList())

    @Test
    fun filterOutSources_removesExactlySelected() {
        val all = listOf(src("A", "a"), src("B", "b"), src("C", "c"), src("D", "d"))
        val kept = Repo.filterOutSources(all, setOf("b", "d"))
        assertEquals(listOf("a", "c"), kept.map { it.api })
        // 其余原样、顺序不变
        assertEquals(listOf("A", "C"), kept.map { it.name })
    }

    @Test
    fun filterOutSources_emptySelectionIsNoop() {
        val all = listOf(src("A", "a"), src("B", "b"))
        assertEquals(all, Repo.filterOutSources(all, emptySet()))
    }

    @Test
    fun filterOutSources_unknownApiIsIgnored() {
        val all = listOf(src("A", "a"), src("B", "b"))
        assertEquals(all, Repo.filterOutSources(all, setOf("no-such-api")))
    }

    @Test
    fun filterOutLiveGroups_removesExactlySelected() {
        val all = listOf(group("央视"), group("卫视"), group("地方"))
        val kept = Repo.filterOutLiveGroups(all, setOf("卫视", "地方"))
        assertEquals(listOf("央视"), kept.map { it.name })
    }

    @Test
    fun filterOutLiveGroups_emptySelectionIsNoop() {
        val all = listOf(group("央视"), group("卫视"))
        assertEquals(all, Repo.filterOutLiveGroups(all, emptySet()))
    }

    @Test
    fun pickDisplaySource_prefersSavedApi() {
        val all = listOf(src("A", "a"), src("B", "b"))
        assertEquals("b", Repo.pickDisplaySource(all, "b")?.api)
    }

    @Test
    fun pickDisplaySource_fallsBackWhenSavedDeleted() {
        // 显示源被多选删掉后，已存 api 找不到，回退到第一个已启用的源。
        val all = listOf(src("A", "a"), src("B", "b"), src("C", "c", enabled = false))
        assertEquals("a", Repo.pickDisplaySource(all, "deleted-api")?.api)
    }

    @Test
    fun pickDisplaySource_noEnabledFallsBackToFirst() {
        val all = listOf(src("A", "a", enabled = false), src("B", "b", enabled = false))
        assertEquals("a", Repo.pickDisplaySource(all, "")?.api)
    }

    @Test
    fun pickDisplaySource_emptyReturnsNull() {
        assertEquals(null, Repo.pickDisplaySource(emptyList(), "a"))
    }

    @Test
    fun multiDeleteConfirmText_listsNames() {
        val text = Repo.multiDeleteConfirmText("视频源", listOf("站A", "站B", "站C"))
        assertTrue(text.contains("3 个视频源"))
        assertTrue(text.contains("· 站A") && text.contains("· 站B") && text.contains("· 站C"))
    }

    @Test
    fun multiDeleteConfirmText_truncatesAfterTen() {
        val names = (1..12).map { "站$it" }
        val text = Repo.multiDeleteConfirmText("直播源", names)
        assertTrue(text.contains("12 个直播源"))
        assertTrue(text.contains("· 站10"))
        assertTrue("第 11 个不应列出", !text.contains("· 站11"))
        assertTrue(text.contains("等 12 个"))
    }

    @Test
    fun multiDeleteConfirmText_emptyReturnsEmpty() {
        assertEquals("", Repo.multiDeleteConfirmText("视频源", emptyList()))
    }

    @Test
    fun cancelSelection_leavesDataUntouched() {
        // 取消流程：用户勾了 A、B，点“取消”——不调删除，只清空勾选；
        // 数据原样不动（空选择集过滤等于没删）。
        val all = listOf(src("A", "a"), src("B", "b"), src("C", "c"))
        val selected = mutableSetOf("a", "b")
        selected.clear() // 取消 = 清空勾选，不删
        assertEquals(all, Repo.filterOutSources(all, selected))
        assertTrue(selected.isEmpty())
    }
}
