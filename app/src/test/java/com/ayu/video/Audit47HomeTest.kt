package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.47 主页 / 搜索 / 详情（非播放器）/ 我的片区单测。
 * 只测抽出来的纯函数，不碰 Compose、Repo 与 Store：
 * - P0-1 首页列表状态判定（homeListMode）：远程列表 / 骨架 /
 *   错误态 / 空态的出场条件（v1.0.66 起无源也走空态，不再出演示片）；
 * - P1-3 选集分组跟随选中集（episodeGroupIndexFor）；
 * - P1-6 详情未加载成功时点播放的拦截判定（shouldBlockPlayForMissingDetail）；
 * - P2-2 收藏实际显示列表（resolveFavVideos）：真视频 / 快照 / 历史
 *   兜底 / 丢掉的优先级与计数口径。
 * 测不了的部分（JVM 无 Compose）：HomeScreen 的骨架/错误态/演示标题
 * 渲染、remoteNotice 3 秒自动清除、LaunchedEffect(epSel) 的接线、
 * resolveAndPlay 开头的守卫调用点、搜索页失败源汇总行的渲染、
 * histFilter 文件级持有的跨页保持——见各函数注释，靠代码核对 + 真机验收。
 */
class Audit47HomeTest {

    // ---- P0-1：homeListMode ----

    @Test
    fun homeMode_remoteListWins_overLoadingErrorAndNoSources() {
        // 有远程列表就用它，哪怕正在加载、有错误、甚至没加源。
        assertEquals(HomeListMode.REMOTE, homeListMode(remoteEmpty = false, loading = true, hasSources = false, remoteError = "拉取失败"))
        assertEquals(HomeListMode.REMOTE, homeListMode(remoteEmpty = false, loading = false, hasSources = true, remoteError = ""))
    }

    @Test
    fun homeMode_loadingEmptyList_showsSkeletonOnly() {
        // 加载中且列表为空：只显示骨架，不渲染演示网格（冷启动闪现修法）。
        assertEquals(HomeListMode.LOADING, homeListMode(remoteEmpty = true, loading = true, hasSources = true, remoteError = ""))
        assertEquals(HomeListMode.LOADING, homeListMode(remoteEmpty = true, loading = true, hasSources = false, remoteError = ""))
    }

    @Test
    fun homeMode_noSources_showsEmpty() {
        // v1.0.66：一个源都没加也走空态（“还没有视频源”+ 导入引导），
        // 演示片不再在首屏出场。
        assertEquals(HomeListMode.EMPTY, homeListMode(remoteEmpty = true, loading = false, hasSources = false, remoteError = ""))
        // 无源时即使有旧错误也不显示错误态——没有源可重试。
        assertEquals(HomeListMode.EMPTY, homeListMode(remoteEmpty = true, loading = false, hasSources = false, remoteError = "拉取失败"))
    }

    @Test
    fun homeMode_loadedEmptyWithError_showsError() {
        // 加载结束仍为空且有错误：显示错误态（文案 + 重试），不再回退演示片。
        assertEquals(HomeListMode.ERROR, homeListMode(remoteEmpty = true, loading = false, hasSources = true, remoteError = "拉取失败：超时"))
        assertEquals(HomeListMode.ERROR, homeListMode(remoteEmpty = true, loading = false, hasSources = true, remoteError = "已打开页面，但没识别到影片列表"))
    }

    @Test
    fun homeMode_loadedEmptyWithoutError_showsEmpty() {
        // 加载结束仍为空、无错误：源站分类本身就是空的，显示空态。
        assertEquals(HomeListMode.EMPTY, homeListMode(remoteEmpty = true, loading = false, hasSources = true, remoteError = ""))
    }

    // ---- P1-3：episodeGroupIndexFor ----

    private fun groupsOf(total: Int, desc: Boolean = false): List<List<Pair<Int, String>>> {
        val ranges = episodeGroupRanges(total).let { if (desc) it.reversed() else it }
        return ranges.map { range -> range.map { it to "第$it 集" } }
    }

    @Test
    fun epGroup_firstGroup() {
        assertEquals(0, episodeGroupIndexFor(1, groupsOf(120)))
        assertEquals(0, episodeGroupIndexFor(50, groupsOf(120)))
    }

    @Test
    fun epGroup_breakpointInSecondGroup() {
        // 断点第 75 集：分组应跟到第 2 组（下标 1），而不是停在第 0 组。
        assertEquals(1, episodeGroupIndexFor(75, groupsOf(120)))
        assertEquals(2, episodeGroupIndexFor(110, groupsOf(120)))
    }

    @Test
    fun epGroup_notFound_keepsOld() {
        // 找不到时返回 -1，调用方保持原值（不夹到第 0 组）。
        assertEquals(-1, episodeGroupIndexFor(200, groupsOf(120)))
        assertEquals(-1, episodeGroupIndexFor(0, groupsOf(120)))
        assertEquals(-1, episodeGroupIndexFor(1, emptyList()))
    }

    @Test
    fun epGroup_descGroups() {
        // 倒序时分组列表本身已反转（[101..120, 51..100, 1..50]）：第 75 集
        // 在下标 1 的组，第 10 集在下标 2 的组。
        assertEquals(1, episodeGroupIndexFor(75, groupsOf(120, desc = true)))
        assertEquals(2, episodeGroupIndexFor(10, groupsOf(120, desc = true)))
    }

    @Test
    fun epGroup_singleGroup() {
        assertEquals(0, episodeGroupIndexFor(30, groupsOf(30)))
    }

    // ---- P1-6：shouldBlockPlayForMissingDetail ----

    @Test
    fun blockPlay_macDetailFailed_blocks() {
        assertTrue(shouldBlockPlayForMissingDetail(isMac = true, isSpider = false, remoteLinesEmpty = true, detailLoading = false))
    }

    @Test
    fun blockPlay_spiderDetailFailed_blocks() {
        assertTrue(shouldBlockPlayForMissingDetail(isMac = false, isSpider = true, remoteLinesEmpty = true, detailLoading = false))
    }

    @Test
    fun blockPlay_stillLoading_doesNotBlock() {
        // 详情还在拉：不拦截（详情可能马上回来），由正常解析路径处理。
        assertFalse(shouldBlockPlayForMissingDetail(isMac = true, isSpider = false, remoteLinesEmpty = true, detailLoading = true))
    }

    @Test
    fun blockPlay_linesLoaded_doesNotBlock() {
        assertFalse(shouldBlockPlayForMissingDetail(isMac = true, isSpider = false, remoteLinesEmpty = false, detailLoading = false))
    }

    @Test
    fun blockPlay_nonOnlineSource_doesNotBlock() {
        // 演示片 / 非在线源本来就没有 remoteLines，不拦截。
        assertFalse(shouldBlockPlayForMissingDetail(isMac = false, isSpider = false, remoteLinesEmpty = true, detailLoading = false))
    }

    // ---- P2-2：resolveFavVideos ----

    private fun video(id: String, title: String) = Video(
        id = id, title = title, category = "", type = "",
        year = 0, region = "", genre = "", rating = 0f, status = "",
        badge = "", episodes = 1, desc = "", hot = 0, c1 = 0L, c2 = 0L,
    )

    @Test
    fun favVideos_foundVideo_usedAsIs() {
        val real = video("mac:s:1", "真片")
        val out = resolveFavVideos(listOf("mac:s:1"), { if (it == "mac:s:1") real else null }, emptyMap(), emptyMap())
        assertEquals(listOf(real), out)
    }

    @Test
    fun favVideos_missingVideo_fallsBackToFavMeta() {
        val out = resolveFavVideos(
            listOf("mac:s:2"),
            { null },
            mapOf("mac:s:2" to FavMeta("快照标题", "http://pic/x.jpg")),
            emptyMap(),
        )
        assertEquals(1, out.size)
        assertEquals("快照标题", out[0].title)
        assertEquals("http://pic/x.jpg", out[0].pic)
        assertEquals("mac:s:2", out[0].id)
    }

    @Test
    fun favVideos_noMeta_fallsBackToHistory() {
        val out = resolveFavVideos(
            listOf("mac:s:3"),
            { null },
            emptyMap(),
            mapOf("mac:s:3" to HistoryEntry("mac:s:3", posMs = 1000L, durMs = 2000L, ep = 5, title = "历史标题", pic = "http://pic/y.jpg")),
        )
        assertEquals(1, out.size)
        assertEquals("历史标题", out[0].title)
        assertEquals(5, out[0].episodes)
    }

    @Test
    fun favVideos_noMetaNoHistory_dropped() {
        // v1.0.43 之前收藏的、无快照又无历史存档的旧收藏：网格不显示，
        // 计数也不再按它算（与显示一致）。
        val out = resolveFavVideos(listOf("mac:s:4"), { null }, emptyMap(), emptyMap())
        assertTrue(out.isEmpty())
    }

    @Test
    fun favVideos_emptyMetaTitle_fallsThroughToHistory() {
        // 快照标题为空时不算有效快照，继续兜底历史；历史也没有就丢掉。
        val out = resolveFavVideos(
            listOf("mac:s:5"),
            { null },
            mapOf("mac:s:5" to FavMeta("", "http://pic/z.jpg")),
            mapOf("mac:s:5" to HistoryEntry("mac:s:5", posMs = 0L, durMs = 0L, ep = 2, title = "历史标题", pic = "")),
        )
        assertEquals(1, out.size)
        assertEquals("历史标题", out[0].title)
        assertEquals(2, out[0].episodes)
    }

    @Test
    fun favVideos_metaBeatsHistory() {
        val out = resolveFavVideos(
            listOf("mac:s:6"),
            { null },
            mapOf("mac:s:6" to FavMeta("快照标题", "")),
            mapOf("mac:s:6" to HistoryEntry("mac:s:6", posMs = 0L, durMs = 0L, ep = 1, title = "历史标题", pic = "")),
        )
        assertEquals(1, out.size)
        assertEquals("快照标题", out[0].title)
    }

    @Test
    fun favVideos_mixedList_keepsOrderAndCount() {
        val real = video("a", "真片")
        val out = resolveFavVideos(
            listOf("a", "b", "c"),
            { if (it == "a") real else null },
            mapOf("b" to FavMeta("快照", "")),
            emptyMap(),
        )
        // c 无快照无历史被丢掉：显示 2 部，计数也是 2（不再是 favList 的 3）。
        assertEquals(listOf("a", "b"), out.map { it.id })
    }
}
