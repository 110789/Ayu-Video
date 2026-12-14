package com.ayu.video

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest

/**
 * v1.0.15 阶段 7：我的页（底部导航第四项）。
 *
 * v1.0.37：排版按静态稿定版（用户 2026-12-08 16:57 截图 + 17:37
 * 拍板，B 方案只保留到第 5 阶段为止）——顶部 2 张数字快捷卡
 * （观看历史/我的收藏，真实计数；v1.0.43 P0-6 删掉了与观看历史
 * 重复的“继续观看”卡，未看完筛选改由历史页内承担）+ 三张分组白卡：
 * 卡 1 视频源（行尾值“当前：源名”）、直播源（N 个）、解析接口
 * （N 个）、扩展（已关闭/已开启）；卡 2 播放设置（行尾值“倍速、
 * 解码”，不显示尺寸值）、外观（跟随系统/浅色/深色）；卡 3 备份与
 * 还原（合成一行，点行弹选择）、清除缓存（实测大小）、关于
 * （版本号）。行下不要注释（只有行尾值）；“清除全部”行按静态稿
 * 删掉（Repo.clearAllData 已随 v1.0.43 P2-0 删除，不再保留备用）。
 * 各子页功能不变，只改布局。
 * 关键：所有行下面的灰色副标题注释全删掉（只有清除缓存那行右边保留
 * 实测缓存大小）；细分页里也一样，说明文字只留真正必要的（如扩展
 * 的风险说明），不要每项都挂一句注释。
 *
 * 子页状态（App 级 mySub 持有）：main / sources-list（视频源导入与管理）/
 * sources-list-live（视频源页，直播源一节展开）/
 * sources-list-parses（视频源页，解析接口 tab）/
 * history / favs / playback / appearance / extensions / about。
 * v1.0.32：“片源与配置”中间页已删——视频源与数据组直接上移到一级，
 * 我的 → 视频源只要一跳；旧的 sub="sources" 不再有页面接，统一走
 * sources-list（首页/直播深链同理）。
 */

/** v1.0.33：观看历史进度百分比（纯函数）——pos 超过 dur 按 100% 算，dur 未知按 0%。 */
fun historyProgressPercent(posMs: Long, durMs: Long): Int =
    if (durMs <= 0) 0 else (posMs * 100 / durMs).toInt().coerceIn(0, 100)

// v1.0.44 P2-0：historyRemainMinutes 已删——生产代码零调用（剩余分钟
// 由下面的 historyProgressText 内联计算），只剩 MyPageTest 在测它。

/**
 * v1.0.33：观看历史进度文案（纯函数）——“已看 65% · 剩 15 分钟”；
 * dur 未知只写已看时长（“已看 03:13”）；剩不到 1 分钟写“剩不到 1 分钟”。
 */
fun historyProgressText(posMs: Long, durMs: Long): String {
    if (durMs <= 0) return "已看 ${fmt(posMs)}"
    val pct = historyProgressPercent(posMs, durMs)
    val remainMs = (durMs - posMs).coerceAtLeast(0L)
    val remain = when {
        remainMs <= 0L -> "剩 0 分钟"
        remainMs < 60_000L -> "剩不到 1 分钟"
        else -> "剩 ${remainMs / 60_000L} 分钟"
    }
    return "已看 $pct% · $remain"
}

/** v1.0.33：外观行右侧数值（纯函数）。 */
fun themeModeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色"
    ThemeMode.DARK -> "深色"
}

/** v1.0.43 P0-6：未看完判定（未看完 = 有进度且没看完，剩不到 10 秒算看完，
 * 与断点续播的判定一致）；历史页“未看完”筛选与继续观看计数都用它。
 * v1052 part4 D-4：计数只留 resumeWatchCount 这一处（它内部调本函数），
 * 生产不再另写 count { isUnfinishedHistory(it) } 与之并存。纯函数，可单测。 */
internal fun isUnfinishedHistory(h: HistoryEntry): Boolean =
    h.posMs > 0 && (h.durMs <= 0 || h.posMs < h.durMs - 10_000)

/** v1.0.37：继续观看计数（纯函数）——有进度且没看完的历史条数
 * （剩不到 10 秒算看完，与断点续播的判定一致）。 */
fun resumeWatchCount(history: Collection<HistoryEntry>): Int =
    history.count { isUnfinishedHistory(it) }

// v1.0.43 P2-1：历史/收藏各持一个独立的 LazyListState——ScrollMemory.kt
// 不在本次可改文件里，且三页共用一个 state 会互相串位；这里用文件级单例
// 各持一个（主页仍用 ScrollMemory.myListState），进子页恢复滚动位置、
// 互不干扰。
private val historyListState = LazyListState()
private val favsListState = LazyListState()

// v1.0.78 D 组：histFilterState 已删——历史页“全部/未看完”筛选随 FongMi
// 版式去掉（FongMi 没有筛选）；未看完口径函数 isUnfinishedHistory /
// resumeWatchCount 仍在，供单测与别处用。

/**
 * v1.0.47 P2-2：收藏的实际显示列表（纯函数，可单测）——收藏只存 id，
 * 能查到真视频的进网格；查不到的按快照显示（favMeta 优先，历史存档
 * 兜底）；两者都没有的丢掉（与 v1.0.43 快照修法同口径）。计数一律按
 * 这个列表的 size，与网格显示一致，不再按 favList.size。
 */
internal fun resolveFavVideos(
    favIds: List<String>,
    videoById: (String) -> Video?,
    favMeta: Map<String, FavMeta>,
    history: Map<String, HistoryEntry>,
): List<Video> = favIds.mapNotNull { id ->
    videoById(id)
        ?: favMeta[id]?.takeIf { it.title.isNotEmpty() }?.let { meta ->
            Video(
                id = id, title = meta.title, category = "", type = "",
                year = 0, region = "", genre = "", rating = 0f, status = "",
                badge = "", episodes = 1, desc = "", hot = 0,
                c1 = 0xFF2B4C7E, c2 = 0xFF6A8FC2, pic = meta.pic,
            )
        }
        ?: history[id]?.takeIf { it.title.isNotEmpty() }?.let { h ->
            Video(
                id = id, title = h.title, category = "", type = "",
                year = 0, region = "", genre = "", rating = 0f, status = "",
                badge = "", episodes = h.ep.coerceAtLeast(1), desc = "", hot = 0,
                c1 = 0xFF2B4C7E, c2 = 0xFF6A8FC2, pic = h.pic,
            )
        }
}
@Composable
fun SubPageShell(
    mod: Modifier,
    title: String,
    onSubChange: (String) -> Unit,
    backTo: String = "main",
    content: @Composable () -> Unit,
) {
    // v1.0.78 D 组：外壳改成 FongMi 式工具栏（固定 56dp，返回 + 20sp 标题，
    // 图标与标题着色走 onBackground），内容在下面滚动；签名与行为不变。
    // v1.0.94：工具栏走共享无框顶栏（plainTopBar），内容不动。
    Column(mod.fillMaxSize()) {
        Row(
            Modifier.plainTopBar(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onSubChange(backTo) }) {
                Icon(Icons.Filled.ArrowBack, "返回", tint = MaterialTheme.colorScheme.onBackground)
            }
            Text(
                title, fontSize = FongMiToolbarTitleSize,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = FongMiPagePadding).padding(bottom = FongMiPagePadding),
        ) {
            content()
        }
    }
}

// v1.0.116：MyScreen/MyMainPage/MyStatCard/MyGroupCard/MyRow 死代码已删（我的页已下线，子页保留）。
/** 视频源导入与管理（原 settingsSub 的 sources 子页整体搬过来）。
 * openLive = 直播源行点进来：直播源一节初始展开；
 * initialTab = 解析接口行点进来：打开时直接落在“解析接口”tab。
 * v1.0.39：三板分开——标题与板块跟着入口走：视频源 / 直播源 /
 * 解析接口各进各的板，不再同页混着显示。 */
@Composable
fun SourcesListPage(
    mod: Modifier,
    onSubChange: (String) -> Unit,
    onPlayUrl: (String, String) -> Unit,
    openLive: Boolean = false,
    initialTab: String = "json",
) {
    val section = if (openLive) "live" else if (initialTab == "parses") "parses" else "video"
    val title = when (section) {
        "live" -> "直播源"
        "parses" -> "解析接口"
        else -> "视频源"
    }
    SubPageShell(mod, title, onSubChange) {
        SourcesView(onPlayUrl, initialTab = initialTab, openLive = openLive, section = section)
    }
}

/** v1.0.78 D 组：最近观看海报卡（FongMi adapter_vod.xml）——海报（与首页同款
 * 2:3 竖版、16dp 圆角）+ 海报下方白色细进度条（已看进度，白指示、黑 20% 底）
 * + 居中片名（单行省略）。删除模式下整卡盖黑 50% 遮罩 + 居中删除图标，
 * 点按即删（二次确认）；长按切换删除模式（FongMi onLongClick 同款）。
 * 海报加载沿用旧缩略图的 Referer 三档重试（见 Data.kt posterRefererAttempt）
 * 与 @-后缀处理（v1.0.77），只改尺寸。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryPosterCard(
    h: HistoryEntry,
    deleteMode: Boolean,
    onOpenDetail: (String) -> Unit,
    onDeleteRequest: (HistoryEntry) -> Unit,
    onToggleDeleteMode: () -> Unit,
) {
    val v = Repo.videoByIdOrNull(h.videoId)
    // v1.0.22：标题优先用历史存档，其次内存里的真视频，查不到就显示原始 id
    // （老实）——绝不回退演示片。
    val title = h.title.ifEmpty { v?.title ?: h.videoId }
    val pic = normalizePicUrl(h.pic.ifEmpty { v?.pic ?: "" })
    // v1.0.69 审计：历史海报与海报卡同款 Referer 三档自动重试；三档都失败才
    // 画无海报 tile，不再留空白方块。v1.0.77：TVBox @-后缀——干净地址 + 显式头。
    val (cleanPic, thumbHeaders) = remember(pic) { stripPicUrlSuffixes(pic) }
    val thumbExplicitReferer = thumbHeaders["Referer"].orEmpty()
    var thumbAttempt by remember(cleanPic) { mutableStateOf(0) }
    var thumbFailed by remember(cleanPic) { mutableStateOf(false) }
    Box(
        Modifier.combinedClickable(
            onClick = { if (deleteMode) onDeleteRequest(h) else onOpenDetail(h.videoId) },
            onLongClick = { onToggleDeleteMode() },
        ),
    ) {
        Column {
            Box(
                Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(RoundedCornerShape(16.dp))
                    // v1.0.82 玻璃：海报 1px 玻璃描边（与 PosterCard 同款）；
                    // 无海报垫底改深蓝紫渐变（与 PosterFallback 同款），
                    // 不再用 surfaceVariant 实底。
                    .border(1.dp, LocalGlass.current.border, RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            ) {
                if (cleanPic.isNotEmpty() && !thumbFailed) {
                    val req = ImageRequest.Builder(LocalContext.current).data(cleanPic)
                    for ((k, hv) in thumbHeaders) {
                        if (k.equals("Referer", ignoreCase = true)) continue
                        if (hv.isNotEmpty()) req.addHeader(k, hv)
                    }
                    val r = if (thumbExplicitReferer.isNotEmpty()) thumbExplicitReferer
                        else posterRefererAttempt(cleanPic, "", thumbAttempt)
                    if (!r.isNullOrEmpty()) req.addHeader("Referer", r)
                    key(cleanPic, thumbAttempt) {
                        AsyncImage(
                            model = req.build(),
                            contentDescription = title,
                            contentScale = ContentScale.Crop,
                            onError = {
                                val hasNext = thumbExplicitReferer.isEmpty() &&
                                    posterRefererAttempt(cleanPic, "", thumbAttempt + 1) != null
                                Repo.recordPosterError(cleanPic, it.result.throwable, thumbAttempt, !hasNext)
                                if (hasNext) thumbAttempt++ else thumbFailed = true
                            },
                            onSuccess = { thumbFailed = false },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else {
                    // 无海报：中性播放图标 tile（旧缩略图同款，不画灰色单字占位）。
                    // v1.0.82 玻璃：占位是深色渐变（与 PosterFallback 同款），
                    // 图标用白 60%（浅色 onSurfaceVariant 在深底上看不见）。
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Filled.PlayArrow, "无海报",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                }
            }
            // v1.0.82 玻璃：进度条改预览 .histbar——强调色填充 + 弱玻璃轨道，
            // 不再用白指示 + 黑 20% 底（FongMi adapter_vod 旧画法）。
            LinearProgressIndicator(
                progress = { historyProgressPercent(h.posMs, h.durMs) / 100f },
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth().height(4.dp),
            )
            Text(
                title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            )
        }
        if (deleteMode) {
            // FongMi adapter_vod 的 delete 层：黑 50% 遮罩 + 居中删除图标。
            // v1.0.82 玻璃：遮罩改视频玻璃（与详情/播放页压在图上的玻璃同款），
            // 不留纯黑 scrim。
            Box(
                Modifier.matchParentSize().background(VideoGlassFill),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Delete, "删除", tint = Color.White, modifier = Modifier.size(28.dp))
            }
        }
    }
}

/** 最近观看（FongMi HistoryActivity，activity_history.xml + menu_history.xml，
 * v1.0.78 D 组重做）：工具栏返回 + 标题“最近观看”+ 删除菜单；海报网格与首页
 * 同款 3 列竖版，每张海报下方一条白色细进度条 + 片名。点卡进详情页断点续播
 * （v1.0.43 P0-3：点行不再直达播放页，先走详情页，复用详情页的三重续播守卫）。
 * 删除交互（FongMi onDelete / onLongClick 同款）：工具栏删除钮进删除模式，
 * 再点删除钮弹清空确认；删除模式下点卡弹单条删除确认；长按卡切换删除模式；
 * 返回先退出删除模式。FongMi 菜单里的“同步”是云同步（SyncDialog），咱们没有
 * 同步机制，不画假按钮，见汇报。旧的“全部/未看完”筛选随 FongMi 版式去掉
 * （FongMi 没有筛选；未看完口径函数 isUnfinishedHistory / resumeWatchCount
 * 仍在，供单测与别处用）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun HistorySubPage(
    mod: Modifier,
    onSubChange: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    var confirmClearHistory by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<HistoryEntry?>(null) }
    var deleteMode by remember { mutableStateOf(false) }
    // v1.0.43 P0-4：按 watchedAtMs 倒序（不是 values.toList().reversed()）。
    val historyList = Repo.history.values.sortedByDescending { it.watchedAtMs }
    // FongMi HistoryActivity.onBackInvoked：删除模式下返回先退出删除模式。
    BackHandler(enabled = deleteMode) { deleteMode = false }
    Column(mod.fillMaxSize()) {
        // v1.0.94：工具栏走共享无框顶栏（plainTopBar），内容不动。
        Row(
            Modifier.plainTopBar(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { if (deleteMode) deleteMode = false else onSubChange("main") }) {
                Icon(Icons.Filled.ArrowBack, "返回", tint = MaterialTheme.colorScheme.onBackground)
            }
            Text(
                "最近观看", fontSize = FongMiToolbarTitleSize,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
            if (historyList.isNotEmpty()) {
                IconButton(onClick = { if (deleteMode) confirmClearHistory = true else deleteMode = true }) {
                    Icon(Icons.Filled.Delete, "删除", tint = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
        if (historyList.isEmpty()) {
            Text(
                "暂无观看记录。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            // v1.0.43 P2-1：历史页用自己独立的 LazyListState（不与主页/
            // 收藏页共用一个，互不串位）。网格与首页同款：横向 14dp 边距、
            // 行间距 10dp、行上下 7dp。
            LazyColumn(state = historyListState, modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp)) {
                itemsIndexed(historyList.chunked(3), key = { index, row -> "${row.first().videoId}#$index" }) { _, row3 ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        row3.forEach { h ->
                            Box(Modifier.weight(1f)) {
                                HistoryPosterCard(
                                    h = h,
                                    deleteMode = deleteMode,
                                    onOpenDetail = onOpenDetail,
                                    onDeleteRequest = { deleteTarget = it },
                                    onToggleDeleteMode = { deleteMode = !deleteMode },
                                )
                            }
                        }
                        repeat(3 - row3.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    if (confirmClearHistory) {
        GlassAlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            title = { Text("清空观看历史") },
            text = { Text("确定清空全部 ${historyList.size} 条观看记录吗？") },
            confirmButton = {
                TextButton(onClick = {
                    Repo.clearHistory()
                    deleteMode = false
                    confirmClearHistory = false
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) { Text("取消") }
            },
        )
    }
    // v1.0.43 P2-0：单条删除 UI（删除模式下点卡弹确认框）——删的正好是最后
    // 看的那部时，lastWatchedId 的派生值由 W1 的重算覆盖（removeHistory
    // 本身也清 lastWatchedId，见 Store.kt）。
    deleteTarget?.let { h ->
        val delTitle = h.title.ifEmpty { Repo.videoByIdOrNull(h.videoId)?.title ?: h.videoId }
        GlassAlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("删除观看记录") },
            text = { Text("确定删除「$delTitle · 第${h.ep}集」的观看记录吗？") },
            confirmButton = {
                TextButton(onClick = {
                    Repo.removeHistory(h.videoId)
                    if (historyList.size <= 1) deleteMode = false
                    deleteTarget = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}

/** 我的收藏（FongMi KeepActivity，activity_keep.xml + menu_keep.xml，
 * v1.0.78 D 组重做）：工具栏返回 + 标题“我的收藏”+ 删除菜单；海报三列网格
 * 与首页同款（PosterCard，角标 + 标题在海报下方），点海报进详情。
 * 删除交互（FongMi onDelete / onLongClick 同款）：工具栏删除钮进删除模式，
 * 再点删除钮弹清空确认；删除模式下点卡弹单条取消收藏确认（卡上盖黑 50%
 * 遮罩 + 删除图标）；长按卡切换删除模式；返回先退出删除模式。旧的每卡右上
 * 角小叉随删除模式去掉（FongMi 没有小叉）。FongMi 菜单里的“同步”是云同步
 * （SyncDialog），咱们没有同步机制，不画假按钮，见汇报。
 * v1.0.43 跨组契约（收藏快照）：查不到真视频的收藏按 W1 的 Repo.favMeta
 * 快照（标题/海报）显示；快照也没有时退回历史存档的标题/海报，再没有才不
 * 显示——不回退演示片冒充。顶部计数按实际显示列表 favVideos.size，与网格
 * 一致（v1.0.47 P2-2）。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FavsSubPage(
    mod: Modifier,
    onSubChange: (String) -> Unit,
    onOpenDetail: (String) -> Unit,
) {
    var confirmClearFavs by remember { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<Video?>(null) }
    var deleteMode by remember { mutableStateOf(false) }
    val favList = Repo.favorites.toList()
    // 收藏只存 id：能查到真视频的进网格（海报/角标/标题都从真视频来）；
    // 查不到的按快照显示（favMeta 优先，历史存档兜底）。
    val favVideos = resolveFavVideos(favList, Repo::videoByIdOrNull, Repo.favMeta, Repo.history)
    // FongMi KeepActivity.onBackInvoked：删除模式下返回先退出删除模式。
    BackHandler(enabled = deleteMode) { deleteMode = false }
    Column(mod.fillMaxSize()) {
        // v1.0.94：工具栏走共享无框顶栏（plainTopBar），内容不动。
        Row(
            Modifier.plainTopBar(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { if (deleteMode) deleteMode = false else onSubChange("main") }) {
                Icon(Icons.Filled.ArrowBack, "返回", tint = MaterialTheme.colorScheme.onBackground)
            }
            Text(
                "我的收藏", fontSize = FongMiToolbarTitleSize,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.weight(1f).padding(start = 12.dp),
            )
            if (favList.isNotEmpty()) {
                IconButton(onClick = { if (deleteMode) confirmClearFavs = true else deleteMode = true }) {
                    Icon(Icons.Filled.Delete, "删除", tint = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
        if (favList.isEmpty()) {
            Text(
                "还没有收藏。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else if (favVideos.isEmpty()) {
            Text(
                "收藏的影片暂时查不到（源已删除或网络未恢复），稍后再来看看。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            // v1.0.43 P2-1：收藏页用自己独立的 LazyListState。
            // v1.0.43 P1-9：行 key 加下标后缀，防重复 id 闪退。
            LazyColumn(state = favsListState, modifier = Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 8.dp)) {
                itemsIndexed(favVideos.chunked(3), key = { index, row -> "${row.first().id}#$index" }) { _, row3 ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 7.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        row3.forEach { v ->
                            // 长按切换删除模式：PosterCard 内部已有 clickable
                            // 点按（内层先消费点按），外层 combinedClickable
                            // 只挂 onLongClick，不抢点按。
                            Box(
                                Modifier.weight(1f).combinedClickable(
                                    onClick = {},
                                    onLongClick = { deleteMode = !deleteMode },
                                ),
                            ) {
                                PosterCard(v, onClick = { if (deleteMode) deleteTarget = v else onOpenDetail(v.id) })
                                if (deleteMode) {
                                    // FongMi adapter_vod 的 delete 层：黑 50% 遮罩
                                    // + 居中删除图标（只画样子，不挡点按）。
                                    // v1.0.82 玻璃：遮罩改视频玻璃（见上）。
                                    Box(
                                        Modifier.matchParentSize().background(VideoGlassFill),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Filled.Delete, "删除", tint = Color.White, modifier = Modifier.size(28.dp))
                                    }
                                }
                            }
                        }
                        repeat(3 - row3.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }
        }
    }
    if (confirmClearFavs) {
        GlassAlertDialog(
            onDismissRequest = { confirmClearFavs = false },
            title = { Text("清空我的收藏") },
            text = { Text("确定清空全部 ${favVideos.size} 条收藏吗？") },
            confirmButton = {
                TextButton(onClick = {
                    Repo.clearFavs()
                    deleteMode = false
                    confirmClearFavs = false
                }) { Text("清空", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearFavs = false }) { Text("取消") }
            },
        )
    }
    deleteTarget?.let { v ->
        GlassAlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("取消收藏") },
            text = { Text("确定取消收藏「${v.title}」吗？") },
            confirmButton = {
                TextButton(onClick = {
                    Repo.removeFav(v.id)
                    if (favVideos.size <= 1) deleteMode = false
                    deleteTarget = null
                }) { Text("取消收藏", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) { Text("取消") }
            },
        )
    }
}
