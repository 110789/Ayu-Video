package com.ayu.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * v1.0.15 阶段 7：搜索页（跨站搜索，结果按源分组）。
 * v1.0.18：不再是底部 tab，改成压栈子页——首页顶部搜索栏点进，
 * 带返回（回首页）、不显示底部导航。搜索词与结果状态仍用
 * ScrollMemory.searchQuery / Repo.searchGroups，进页保留上次搜的内容。
 *
 * 与首页搜索框共用同一套搜索（Repo.searchAll + searchGroups，结果按源
 * 分组），搜索词是独立的 ScrollMemory.searchQuery。
 * v1.0.25：输入完成才触发——按键盘搜索键 / 点搜索按钮 / 点历史词条
 * 才搜，不再每敲一字就搜（1.0.24 输个“至”就“正在搜全部源…”）。
 * 三态：没搜过是提示、搜到一半是加载、搜完没结果是空态（每组写明
 * 超时/无结果，不留空白）。
 *
 * v1.0.78 B 组（FongMi fragment_search.xml + menu_search.xml）：输入框
 * 直接嵌在工具栏里（无背景、无边框），提示原样“Keywords…”（FongMi
 * values/strings.xml search_keyword 的英文原串，照 spec 文案规则不翻译），
 * 20sp、imeOptions=actionSearch、最长 255；工具栏菜单只留重置（仅有结果
 * 时可见 = 清关键词 + 清结果）；下方 History / Hot 各 18sp + chips；
 * 搜后结果为海报网格（与点播页同一套 PosterCard）。
 * “站点”菜单未画：FongMi 的站点切搜索站，咱们的搜索是全源搜索
 * （Repo.searchAll），没有“当前搜索站”可切；SearchScreen 签名也没有
 * 通往源管理页的回调，不编一个假菜单（见汇报）。
 * Hot 热词：FongMi 的热搜词来自站方热搜接口，咱们没有这个接口——热词
 * 取当前片库显示源的最近更新片名（前 9 个去重），点词即搜（见汇报）。
 */

// v1.0.43 P1-8：上次提交搜索的词（文件级持有，搜索页压栈销毁也不丢）——
// “有没有搜过”只认它：输入框的词与它不一致时，显示历史/热门，不显示
// 上次的旧结果；一致时才显示旧结果/加载/空态。
private val lastSearchedQueryState = mutableStateOf("")

@Composable
fun SearchScreen(mod: Modifier, onOpen: (String) -> Unit) {
    var query by ScrollMemory.searchQuery
    val listState = ScrollMemory.searchListState
    val scope = rememberCoroutineScope()
    var lastSearchedQuery by lastSearchedQueryState
    val pal = LocalFongMi.current
    // v1.0.25 提交触发：只有这里调 Repo.searchAll（空词由 searchAll
    // 内部清结果、不搜）。敲键只改 query，不搜。
    fun submitSearch(q: String = query) {
        val effective = if (SearchSubmitGate.canSubmit(q)) q else ""
        lastSearchedQuery = effective
        Repo.searchAll(effective)
        // v1.0.43 P2-13：提交后列表回顶部（旧结果底部提交新搜索时，
        // 新结果出来还停在底部附近）；列表非空时才调，避免越界。
        scope.launch { listState.scrollToTopSafe() }
    }
    // v1.0.78 B 组：重置（FongMi menu_search action_reset）——清关键词 +
    // 清结果（searchAll("") 只清不搜）；列表回顶。
    fun resetSearch() {
        query = ""
        lastSearchedQuery = ""
        Repo.searchAll("")
        scope.launch { listState.scrollToTopSafe() }
    }
    // 从详情返回搜索页时搜索词还在、但 searchGroups 可能已被清空
    // （如清数据）：这时补搜一次，不让搜索页只剩一个词、没有结果。
    LaunchedEffect(Unit) {
        if (query.isNotBlank() && Repo.searchGroups.isEmpty() &&
            !Repo.searchLoading.value && !Repo.searchDone.value
        ) {
            // v1.0.43 P1-8：补搜也要记 lastSearchedQuery，否则补搜出的
            // 结果会被“词不一致”判成旧结果而隐藏。
            lastSearchedQuery = query
            Repo.searchAll(query)
        }
    }
    // v1.0.25：结果区按“有没有搜过”显示（有结果 / 正在搜 / 已搜完），
    // 不是按“输入框有没有字”——输了词没按搜索键时仍显示提示/历史/热门，
    // 不弹“正在搜全部源…”。
    // v1.0.43 P1-8：光“搜过”不够，还要“输入框的词 == 上次搜的词”——
    // 以前搜过一次后 searchDone 一直为真，输入框改敲新词（未提交）仍
    // 显示上次的结果/空态，看不到历史与热门；现在词不一致就显示历史/热门。
    val searching = Repo.searchLoading.value ||
        (query == lastSearchedQuery && (Repo.searchGroups.isNotEmpty() || Repo.searchDone.value))
    // v1.0.78 B 组：重置只在有结果时可见（FongMi action_reset 初始不可见）。
    val showReset = query == lastSearchedQuery &&
        (Repo.searchGroups.isNotEmpty() || Repo.searchDone.value)
    // v1052 part7 P2-02：热门词与每组分行用 derivedStateOf 缓存——以前每次
    // 重组都在 LazyColumn 里 take/chunked/toList 重算；只在源列表本身变化时
    // 重算。remember 不能写在 LazyColumn 的 DSL 块里，故提到组合函数顶层。
    // v1.0.78 B 组：Hot 不再是海报网格（旧“当下热门”），改热词 chips——
    // 词取当前显示源最近更新的片名（见文件头注释）。
    val hotWords by remember { derivedStateOf { Repo.remoteVideos.take(9).map { it.title }.distinct().filter { it.isNotBlank() } } }
    val searchGroupRows by remember {
        derivedStateOf { Repo.searchGroups.toList().map { g -> g to g.videos.chunked(3) } }
    }
    // v1.0.65 回顶部按钮：列表包进 Box 做叠加层；搜索页无底部导航，按钮
    // bottom 16dp + navigationBarsPadding() 避开系统手势条。
    Box(mod.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        // v1.0.78 B 组：搜索工具栏（FongMi fragment_search.xml）——高 56dp，
        // 返回 48dp + 输入框直接嵌在工具栏里（无背景、无边框），提示
        // “Keywords…”原样，20sp（ToolbarTextAppearance），单行、
        // actionSearch、最长 255；右侧重置仅有结果时出现。
        // v1.0.85：搜索页去套娃（用户：外面一层里面还套一层）——外层
        // 工具栏不再画玻璃框（无框顶栏同几何、无底无描边），只剩
        // 重置图标 + 一个搜索 pill；提示仍是 FongMi 原串。
        // v1.0.86：用户明确不要搜索页左上角返回箭头——整颗按钮删掉，
        // 搜索 pill 随 weight 左移并拉宽；退出搜索页仍由 MainActivity
        // 的 BackHandler 处理系统返回键/手势。直播页“继续观看”行
        // 右侧 > 与此无关，不动。
        Row(
            // 与下方列表同为 FongMiPagePadding，搜索 pill 左沿与
            // History/Hot/结果网格对齐，不再被已删箭头占位顶偏。
            Modifier.fillMaxWidth()
                .padding(horizontal = FongMiPagePadding)
                .padding(top = 8.dp)
                .height(FongMiToolbarHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.weight(1f).height(44.dp).glassWeakSurface(CircleShape)
                    .padding(horizontal = 15.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.Search, "搜索",
                        tint = pal.text.copy(alpha = 0.6f), modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    // v1.0.84：M3 TextField 自带约 56dp 固有高，塞进 44dp
                    // 玻璃 pill 会被 CircleShape 裁掉上下两截，占位文案
                    // “Keywords…”只剩一半（用户 2026-12-11 截图）；改
                    // BasicTextField（无固有最小高，高度由文字定）+
                    // decorationBox 画占位文案，垂直居中由外层 Row 管；
                    // 字号/单行/搜索键/255 上限/光标色一律不动。
                    BasicTextField(
                        value = query,
                        onValueChange = { if (it.length <= 255) query = it },
                        singleLine = true,
                        textStyle = TextStyle(fontSize = FongMiToolbarTitleSize, color = pal.text),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                        cursorBrush = SolidColor(pal.text),
                        decorationBox = { innerTextField ->
                            Box(contentAlignment = Alignment.CenterStart) {
                                if (query.isEmpty()) {
                                    Text(
                                        "Keywords…",
                                        fontSize = FongMiToolbarTitleSize,
                                        color = pal.text.copy(alpha = 0.6f),
                                    )
                                }
                                innerTextField()
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            if (showReset) {
                IconButton(onClick = { resetSearch() }, modifier = Modifier.size(FongMiControlIconSize)) {
                    Icon(Icons.Filled.Close, "重置", tint = pal.text)
                }
            }
        }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().padding(horizontal = FongMiPagePadding),
    ) {
        if (!searching) {
            // v1.0.27：搜索框下的注释已删（用户要求不显示）
            // v1.0.24：搜索历史（有记录才显示）+ 一键清空按钮；点词条重新搜。
            // v1.0.78 B 组：标题改 FongMi 原文“History”18sp（values/
            // strings.xml search_record 的英文原串），历史词条改流式 chips
            // （adapter_search_record.xml：shape_item_round 28dp 圆角、
            // 14sp）；清空按钮保留（FongMi 原版没有，咱们既有功能）。
            if (Repo.searchHistory.isNotEmpty()) {
                // v1.0.85：搜索历史不再套玻璃卡框，只留标题与词条。
                item(key = "history-card") {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 16.dp),
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("History", fontSize = FongMiSearchSectionSize, color = pal.text)
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { Repo.clearSearchHistory() }) {
                                Text("清空", fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                            }
                        }
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        ) {
                            Repo.searchHistory.forEach { term ->
                                FongMiChip(term, selected = false) {
                                    query = term; submitSearch(term)
                                }
                            }
                        }
                    }
                }
            }
            // v1.0.78 B 组：Hot 热词 chips（FongMi search_hot 的英文原串，
            // 18sp；词条样式与历史同款 adapter_search_word.xml）。
            if (hotWords.isNotEmpty()) {
                // v1.0.85：Hot 不再套玻璃卡框，只留标题与词条。
                item(key = "hot-card") {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 16.dp),
                    ) {
                        Text(
                            "Hot", fontSize = FongMiSearchSectionSize, color = pal.text,
                            modifier = Modifier.padding(bottom = 12.dp),
                        )
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
                        ) {
                            hotWords.forEach { word ->
                                FongMiChip(word, selected = false) {
                                    query = word; submitSearch(word)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            if (Repo.searchLoading.value) {
                item(key = "search-loading") {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(8.dp))
                        Text("正在搜全部源…", fontSize = 13.sp)
                    }
                }
            }
            if (Repo.searchDone.value) {
                // v1052 part7 P2-02：分组列表取顶层的派生快照，不再每次重组 toList()。
                val groups = searchGroupRows.map { it.first }
                val totalFound = groups.sumOf { it.videos.size }
                if (totalFound == 0 && !Repo.searchLoading.value) {
                    item(key = "search-empty") {
                        Column(Modifier.padding(top = 16.dp)) {
                            // v1.0.70：只留一行中性空态，不列逐源失败原因
                            // （失败信息只进日志/诊断，不在搜索页显示）。
                            Text("没有搜到相关影片", fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    // v1.0.24：只显示有结果的源，0 部的整行不显示。
                    // v1.0.101：分组 key 用稳定 sourceId（同名源不再
                    // LazyColumn key 重复闪退）；同 sourceId 极端重复
                    // 时加出现序号；行数据直接迭代派生快照，不再按
                    // data class 相等回查（相等分组会串行）。
                    val shownRows = searchGroupRows.filter { it.first.videos.isNotEmpty() }
                    val idCounts = mutableMapOf<String, Int>()
                    shownRows.forEach { (g, groupRows) ->
                        val baseId = g.sourceId.ifEmpty { "none" }
                        val occurrence = idCounts.getOrDefault(baseId, 0)
                        idCounts[baseId] = occurrence + 1
                        val groupKey = "gh-$baseId#$occurrence"
                        item(key = groupKey) {
                            Row(
                                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(g.sourceName, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(8.dp))
                                // v1.0.70：只渲染有结果的组（见 shownSearchGroups），
                                // 组头只显示部数，不再显示失败文案。
                                Text(
                                    "${g.videos.size}部",
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                                )
                            }
                        }
                        // v1.0.43 P1-9：行 key 加下标后缀，防重复 id 闪退。
                        // v1.0.101：行 key 带分组身份，不同源同 id 不撞。
                        itemsIndexed(
                            groupRows,
                            key = { index, row -> "$groupKey/${row.first().id}#$index" },
                        ) { _, row3 ->
                            // v1.0.33：搜索跨源同名聚合——同一部片多源只列一次，
                            // 另有几个源就画“另有 N 个源”（Repo.searchMerged，
                            // 见 Store.dedupeSearchGroup）；热门区不传。
                            PosterRow(
                                row3, onOpen,
                                mergedCountFor = { v ->
                                    Repo.searchMerged[searchDedupeKey(v)] ?: 0
                                },
                            )
                        }
                    }
                    // v1.0.70：失败的源一律不显示（无汇总、无原因、无计数、
                    // 不占位）；失败信息只进日志/诊断，不在搜索页显示。
                }
            }
        }
    }
    }
        BackToTopButton(
            listState = listState,
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = 16.dp)
                .navigationBarsPadding(),
        )
    }
}
