package com.ayu.video

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.84 回归单测（2026-12-11 用户在 v1.0.83 上报的一批问题）。
 *
 * - (1) 暗色模式不对：暗色整页底还是蓝紫渐变（DarkBackground 0xFF1A1250）。
 *   改成中性深色 0xFF121212（近黑，无彩色渐变、无紫蓝光晕）；浅色仍纯白。
 *   测：DarkBackground 是中性色（R==G==B）且足够深（各通道 ≤ 0x20）。
 * - (2) 搜索栏错位：M3 TextField（固有高约 56dp）塞进 44dp 的圆角
 *   pill 里被裁，占位文案“Keywords…”上下错位。改成 BasicTextField +
 *   decorationBox 渲染占位文案（纯界面改动，无新纯函数，待真机验）。
 * - (3) 横屏切竖屏黑屏重载：不是 Activity 重建（manifest 已声明
 *   configChanges），也不是 surface 重建（竖屏内嵌与横屏全屏共用同一
 *   TextureView + 共享引擎）；根因是全屏返回时详情页整页重挂——
 *   remember(id) 状态全丢、LaunchedEffect(id) 重拉详情，重拉期间
 *   epNames 只能按缓存集数回退，正在播的那集被 coerceIn 夹到 1，内嵌
 *   挂载条件（inlineEpPlayed == epSel）对不上、播放器先不挂，视频区
 *   只剩海报/黑底，看起来就是黑屏重载。修法两件套：(a) 详情快照缓存
 *   DetailSnapshotCache（重挂先用缓存渲染，后台重拉刷新）；(b) 详情
 *   未拉完时选集按恢复快照的集号走（restoreAwareEpSel，不夹）。
 * - (4) 有些线路播放还是灰色：v1.0.83 只盖住了详情页 resolveAndPlay；
 *   PlayerScreen 里 4 处 resolvePlayUrlDetailed（resolveEpisodeUrl 的
 *   mac/蜘蛛两路 + 重试阶梯同源换线/跨源换源）仍无硬超时——同款纸超时
 *   洞、不同症状（播中加载态卡住，不是详情页按钮灰）。同款修法：每处
 *   包 SpiderJarLoader.withHardTimeout（预算默认 45 秒，随源超时延长，
 *   只掐本集）；超时按“解析超时（N 秒）”记原因；取消原样上抛。
 *   蜘蛛列表三处（homeContent/categoryContent/searchContent）以前
 *   完全没超时，加 30 秒硬超时（与 spiderDetail 同款），超时报
 *   “蜘蛛请求超时（30 秒）”。
 * - (5) 设置不要轮廓：主设置页只去顶栏“设置”标题框（glassTopBar →
 *   plainTopBar），三张卡不动；设置子页面（播放器设置等）顶栏圆角框
 *   + 分组卡框都去掉（FramelessSettingsGroup / plainTopBar，纯界面
 *   改动，无新纯函数，待真机验）。
 * - (6) 确认框太透：GlassAlertDialog 默认底改实底（solidDialogColor：
 *   浅色纯白、深色 0xFF1C1C1E），清空观看历史、备份/还原等所有共用
 *   该组件的确认框一起改实；DialogHost 提示框与 ChallengeVerifyDialog
 *   的 Surface 同款改实。
 * - (7) 系统性 UI 审查：逐屏查透底/框线/错位/死按钮/风格不统一，
 *   见 NOTES §78（本版修 6 处、留 2 处待用户定）。
 * - (8) 手动换线不生效（用户 2026-12-11 15:38 报，《猎毒风暴2》，
 *   骚火·影视，线路1/线路2）：播放失败后顶上一直转“播放失败，正在
 *   切换线路…”，手动点线路选了也不生效。根因是手动与自动两路互相打架：
 *   自动梯子 attemptSwitch 在 Dispatchers.IO 上跑、写回在主线程无代次
 *   检查，手动 switchLine → loadEpisode 播了用户选的线之后，梯子后到
 *   的写回仍会把 playTarget 盖回自己挑的地址（或盖一个错误页上去）；
 *   失败页“换线路”钮在 switching 时整个是死的（if (!switching) 才调
 *   attemptSwitch），用户看着转圈、点什么都没用。“一直转”本身是
 *   v1.0.83 的单步无硬超时（梯子卡在解析/嗅探里出不来），本版每步已包
 *   45 秒硬超时、梯子一定收敛并报明确错误（看门狗与 onError 在
 *   playerError != null / switching 时不重触发，无重触发循环）。
 *   修法是通用机制：梯子领代次（switchGeneration）+ 任务句柄
 *   （switchJob），手动换线/换集/重试先 cancelStaleAutoSwitch（代次
 *   +1、取消梯子任务、switching/switchNotice 复位），梯子两个写回
 *   入口与三处中途提示先对代次、过期整段丢弃；失败页“换线路”钮任何
 *   时候都可点（先作废在途梯子、再起一轮手动梯子）。
 */
class Fix84Test {

    // ---------- (1) 暗色底中性深色 ----------

    @Test
    fun darkBackgroundIsNeutralDark() {
        assertEquals(DarkBackground.red, DarkBackground.green, 0.0001f)
        assertEquals(DarkBackground.green, DarkBackground.blue, 0.0001f)
        assertTrue(DarkBackground.red <= 0x20 / 255f)
        assertEquals(Color(0xFF121212), DarkBackground)
    }

    // ---------- (6) 确认框实底 ----------

    @Test
    fun solidDialogColor() {
        // v1.0.85：全实底太实，改轻透 90%（见 Fix85Test）。
        assertEquals(Color(0xE6FFFFFF), dialogContainerColor(false))
        assertEquals(Color(0xE61C1C1E), dialogContainerColor(true))
    }

    // ---------- (3) 恢复感知选集 ----------

    @Test
    fun restoreAwareEpSel_notLoaded_usesRestoreEpisode() {
        // 详情未拉完、恢复快照第 5 集、epNames 只能按缓存回退到 1 集：
        // 以前夹到 1（内嵌挂不上）；现在按恢复的 5 走。
        assertEquals(5, restoreAwareEpSel(ep = 5, epNamesSize = 1, restoreEpisode = 5, detailLoaded = false))
        // epNames 很多时也一样（不夹到别的集）。
        assertEquals(5, restoreAwareEpSel(ep = 5, epNamesSize = 24, restoreEpisode = 5, detailLoaded = false))
        // 恢复快照第 12 集、ep 也是 12：按 12。
        assertEquals(12, restoreAwareEpSel(ep = 12, epNamesSize = 3, restoreEpisode = 12, detailLoaded = false))
    }

    @Test
    fun restoreAwareEpSel_loaded_clampsNormally() {
        // 详情拉完后按真实线路集数正常夹：5 集在 24 集内 → 5。
        assertEquals(5, restoreAwareEpSel(ep = 5, epNamesSize = 24, restoreEpisode = 5, detailLoaded = true))
        // 5 集超出当前线路 3 集 → 夹到 3（v1.0.13 越界保护不变）。
        assertEquals(3, restoreAwareEpSel(ep = 5, epNamesSize = 3, restoreEpisode = 5, detailLoaded = true))
        // ep 0 → 1。
        assertEquals(1, restoreAwareEpSel(ep = 0, epNamesSize = 24, restoreEpisode = null, detailLoaded = true))
        // 没有恢复快照时与旧行为一致。
        assertEquals(5, restoreAwareEpSel(ep = 5, epNamesSize = 24, restoreEpisode = null, detailLoaded = false))
    }

    // ---------- (4) 解析硬超时原因文案 ----------

    @Test
    fun parseHardTimeoutReason() {
        assertEquals("解析超时（45 秒）", parseHardTimeoutReason(45_000L))
        assertEquals("解析超时（60 秒）", parseHardTimeoutReason(60_000L))
        assertEquals("解析超时（30 秒）", parseHardTimeoutReason(30_000L))
    }

    // ---------- (8) 手动换线作废在途自动梯子 ----------

    @Test
    fun staleSwitchWriteback_discardsOldGeneration() {
        // 梯子代次 5、手动操作后当前代次 6：梯子写回过期，丢弃。
        assertTrue(isStaleSwitchWriteback(writebackGeneration = 5, currentGeneration = 6))
        // 代次差得更多也一样过期。
        assertTrue(isStaleSwitchWriteback(writebackGeneration = 5, currentGeneration = 9))
    }

    @Test
    fun staleSwitchWriteback_acceptsCurrentGeneration() {
        // 梯子代次与当前代次一致：本轮梯子，没被手动操作作废，写回有效。
        assertTrue(!isStaleSwitchWriteback(writebackGeneration = 6, currentGeneration = 6))
    }

    // ---------- (3) 详情快照缓存 ----------

    @Test
    fun detailSnapshotCache_roundTrip() {
        val item = MacCms.VodItem(
            id = "fix84", name = "测试片", typeName = "电影", pic = "", remarks = "",
            playFrom = "线路A", playUrl = "第1集\$https://x/1#第2集\$https://x/2",
            year = "2026", area = "", actor = "", director = "", content = "",
            vodClass = "", score = "",
        )
        val lines = MacCms.lines(item)
        DetailSnapshotCache.put("fix84", item, lines)
        val got = DetailSnapshotCache.get("fix84")
        assertTrue(got != null)
        assertEquals("测试片", got!!.first.name)
        assertEquals(lines, got.second)
        assertNull(DetailSnapshotCache.get("fix84-unknown-id"))
    }

    // ---------- (10) TVBoxOS 差距：分类 id/name 备用键 ----------

    @Test
    fun parseHome_acceptsIdNameAlternates() {
        // TVBoxOS AbsSortJson：type_id 备用键 "id"、type_name 备用键 "name"。
        // 只认 type_id/type_name 时，返 {"id":…,"name":…} 的蜘蛛一个分类
        // 都解析不出来。
        val cats = SpiderJson.parseHome(
            """{"class":[{"id":"1","name":"电影"},{"type_id":"2","type_name":"电视剧"},{"id":"3","type_name":"综艺"}]}""",
        )
        assertEquals(3, cats.size)
        assertEquals("1", cats[0].id)
        assertEquals("电影", cats[0].name)
        assertEquals("2", cats[1].id)
        assertEquals("3", cats[2].id)
        assertEquals("综艺", cats[2].name)
    }

    // ---------- (10) TVBoxOS 差距：filters 单对象形态 ----------

    @Test
    fun parseDrpyFilters_acceptsSingleObjectForm() {
        // TVBoxOS sortJson：每 tid 的 filters 值可以是一个对象，也可以是
        // 数组；以前只认数组，单对象形态的站整组筛选直接丢了。
        val filters = parseDrpyFilters(
            """{"1":{"key":"class","name":"类型","value":[{"n":"全部","v":""},{"n":"动作","v":"动作"}]},"2":[{"key":"year","name":"年份","value":[{"n":"2026","v":"2026"}]}]}""",
        )
        assertEquals(2, filters.size)
        assertEquals(1, filters["1"]!!.size)
        assertEquals("class", filters["1"]!![0].key)
        assertEquals(2, filters["1"]!![0].values.size)
        assertEquals("year", filters["2"]!![0].key)
    }

    // ---------- (10) TVBoxOS 差距：homeContent 的 list 当首页推荐 ----------

    @Test
    fun parseHomeList_readsHomeContentList() {
        val videos = SpiderJson.parseHomeList(
            """{"class":[{"type_id":"1","type_name":"电影"}],"list":[{"vod_id":"1001","vod_name":"测试片","vod_pic":"https://x/a.jpg","vod_year":"2026"}]}""",
            "test",
        )
        assertEquals(1, videos.size)
        assertEquals("测试片", videos[0].title)
        assertEquals("spider:test:1001", videos[0].id)
        // 没有 list 返回空表，不抛错。
        assertTrue(SpiderJson.parseHomeList("""{"class":[]}""", "test").isEmpty())
        assertTrue(SpiderJson.parseHomeList("""not json""", "test").isEmpty())
    }

    // ---------- (10) TVBoxOS 差距：parse 缺省默认值 ----------

    @Test
    fun parsePlayer_defaultParseFollowsTvboxos() {
        // v1.0.88 恢复 v1.0.83：parse 缺省恒为 0，不推断；
        // 非视频地址仍由 MacCms 全部接口竞速兜底。
        val direct = SpiderJson.parsePlayer(
            """{"url":"https://cdn.example.com/1.m3u8","header":{},"playUrl":""}""",
        )
        assertEquals(0, direct.parse)
        val page = SpiderJson.parsePlayer(
            """{"url":"https://www.example.com/play/1001","header":{},"playUrl":""}""",
        )
        assertEquals(0, page.parse)
        val explicitZero = SpiderJson.parsePlayer(
            """{"parse":0,"url":"https://www.example.com/play/1001","header":{},"playUrl":""}""",
        )
        assertEquals(0, explicitZero.parse)
        val jx = SpiderJson.parsePlayer(
            """{"jx":1,"url":"https://cdn.example.com/1.m3u8","header":{},"playUrl":""}""",
        )
        assertEquals(0, jx.parse)
        val withPlayUrl = SpiderJson.parsePlayer(
            """{"url":"https://cdn.example.com/1.m3u8","header":{},"playUrl":"json:https://jx.example.com/?url="}""",
        )
        assertEquals(0, withPlayUrl.parse)
    }
}
