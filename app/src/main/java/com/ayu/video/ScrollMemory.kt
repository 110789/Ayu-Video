package com.ayu.video

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.dp

/**
 * v1.0.9 滚动位置记忆（App 级持有，不随组合销毁）：
 * 根因：MainActivity 只有一个 screen 状态，Home/Live/Detail 离开组合
 * 就销毁；HomeScreen 的 cat/visibleCount 也是内部 remember。v1.0.8 的返回栈只修
 * 了“回哪一页”，没修“回那一页的哪个位置”——片库刷到中间点进详情，
 * 返回就回到第一屏。
 * 修法：滚动状态（LazyListState / LazyGridState / ScrollState）+ 决定
 * 列表内容的 UI 状态（分类、筛选、已显示批数、搜索词）全部提到这个单例
 * 里，导航离开时不销毁、回来时同一个 state 对象继续用，位置自然恢复。
 * LazyGridState / LazyListState 都有公开构造（LazyLayoutCacheWindow,
 * firstVisibleItemIndex, firstVisibleItemScrollOffset），缓存窗口沿用
 * v1.0.6 的 ahead 150dp / behind 50dp（只预取下一屏）。
 */
@OptIn(ExperimentalFoundationApi::class)
object ScrollMemory {
    // —— 首页（v1.0.9 改成单 LazyColumn 整页滚动，见 Screens.kt）——
    val homeListState = LazyListState(
        LazyLayoutCacheWindow(ahead = 150.dp, behind = 50.dp), 0, 0,
    )
    // v1.0.11：首页分类不再是本地 homeCat（"推荐/电影/剧集"），而是与片库共用的
    // Repo.remoteTypeId（源站真实分类），首页换分类 = 片库换分类。
    // v1.0.17：首页搜索框已删，homeQuery 随之删除（搜索走首页顶部搜索栏
    // 进压栈搜索页，搜索词在 ScrollMemory.searchQuery 里）。
    val homeVisibleCount = mutableIntStateOf(18)

    // —— 直播（v1.0.12：发现/片库改成直播页，见 Screens.kt 的 LiveScreen）——
    val liveListState = LazyListState(
        LazyLayoutCacheWindow(ahead = 150.dp, behind = 50.dp), 0, 0,
    )
    val liveGroup = mutableStateOf("全部")

    // —— 详情页滚动位置：按影片 id 存，换片重开回顶部，同片回来恢复 ——
    private val detailScrolls = linkedMapOf<String, ScrollState>()
    fun detailScroll(id: String): ScrollState {
        detailScrolls[id]?.let { return it }
        if (detailScrolls.size >= 20) {
            detailScrolls.keys.firstOrNull()?.let { detailScrolls.remove(it) }
        }
        return ScrollState(0).also { detailScrolls[id] = it }
    }

    // —— 搜索页（v1.0.15 阶段 7 建，v1.0.18 改成压栈子页；搜索词与列表
    // 状态 App 级持有，进搜索页保留上次搜的内容）——
    val searchQuery = mutableStateOf("")
    val searchListState = LazyListState(
        LazyLayoutCacheWindow(ahead = 150.dp, behind = 50.dp), 0, 0,
    )

    // —— 我的页（阶段 7：历史/收藏列表状态，点当前 tab 回顶部用它）——
    val myListState = LazyListState(
        LazyLayoutCacheWindow(ahead = 150.dp, behind = 50.dp), 0, 0,
    )
}
