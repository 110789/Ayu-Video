package com.ayu.video

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * v1.0.72：直播全屏频道列表（用户已确认的预览落成真功能）。
 *
 * 面板是左侧滑出的独立浮层（不走通用居中面板容器），v1.0.78 C 组改成
 * FongMi 三列（activity_live.xml 左侧抽屉）：分组列 / 频道列 / EPG 列，
 * 底为横向渐变黑 80% → 40% → 5%，文字一律白，选中行次容器色 × 0.7 底。
 * 搜索框、标题、分组计数、“共N个频道”、“播放中”徽章已删（FongMi 均无）。
 * 数据一律接真实直播源（Repo.liveChannels）与 EPG（EpgCache），预览里
 * 的写死示意数据不进正式代码；没有 EPG 数据的频道不显示节目行，不编造。
 *
 * 两处诚实缺口（数据模型里根本没有这两项，不编造）：
 * - “可回看”：LiveChannel / BoxLiveChannel 与 LivePlaylist.parse 都没有
 *   回看字段（M3U 的 catchup-source 没解析、也没地方存），
 *   liveChannelHasCatchup 目前恒为 false，徽章位留着、数据到了才显示；
 *   要真做回看标记须另排 Spider.kt 解析 catchup-source 并进模型。
 * - “清晰度”：直播流没有分辨率元数据（LiveProbe 只验通断、不读分辨率），
 *   底部节目行与信息卡显示的是真实格式（LivePlaylist.formatOf：m3u8 /
 *   flv / mp4 / 其他），标签写作“格式”，不把格式冒充成清晰度。
 */

/** v1.0.72：频道列表面板 5 秒无操作自动收起（打开时即开始计时，面板内
 * 的点按/滚动/搜索/换组都重置计时；预览里“首次交互后才计时”的门控不要，
 * 这里直接去掉）。 */
const val LIVE_CHANNEL_LIST_AUTO_HIDE_MS = 5_000L

/** v1.0.72：点频道切台后约 160ms 收起列表（先切台、再收起，不等收起才播）。 */
const val LIVE_CHANNEL_SWITCH_CLOSE_DELAY_MS = 160L

/** v1.0.72：切台 OSD（台号 + 台名 + 当前节目）在画面左上角停留约 2.3 秒。 */
const val LIVE_CHANNEL_OSD_MS = 2_300L

/** v1.0.72：直播全屏控制栏自动隐藏 3 秒（面板/信息卡均未打开、
 * 正在播时才计时；内嵌仍走 INLINE_CONTROLS_AUTO_HIDE_MS 的 3 秒，
 * 点播整页仍是 4 秒，见 PlayerScreen 的自动隐藏 effect）。 */
const val LIVE_CONTROLS_AUTO_HIDE_MS = 3_000L

/** v1.0.72：左边缘起手向右滑开列表——起手 x < 60px（原始 px，预览口径）
 * 且横移 > 70px（原始 px）才算。 */
const val LIVE_EDGE_SWIPE_START_X_PX = 60f
const val LIVE_EDGE_SWIPE_DX_PX = 70f

/** v1.0.72：上/下滑换台的快滑判定——400ms 内纵向位移 ≥ 80px 才算换台；
 * 慢速拖动仍是亮度/音量（拖动中改过的值在判定为换台时恢复原值）。 */
const val LIVE_VERTICAL_FLING_MAX_DURATION_MS = 400L
const val LIVE_VERTICAL_FLING_MIN_DY_PX = 80f

/** v1.0.72：频道列表/节目信息卡的配色。v1.0.82 玻璃：信息卡浮在视频上，
 * 用恒深色玻璃（预览 .channel-panel.vglass 同款材质），不再跟随系统
 * 明暗；selectedBackground / pillBackground 两字段无任何读方，已删。 */
data class LivePanelColors(
    val backgroundTop: Color,
    val backgroundBottom: Color,
    val text: Color,
    val secondaryText: Color,
    val accent: Color,
    val border: Color,
    val divider: Color,
)

/** v1.0.72：浅色面板浅灰白渐变底 + 深色字、深色面板近黑渐变底 + 白字。
 * v1.0.82 玻璃：信息卡浮在视频上，两套主题都返回同一套深色玻璃值
 * （VideoGlassFill 底 + 白字 + 深色强调色 + 白 22% 描边）；dark 参数
 * 只留签名兼容（调用方仍传 isSystemInDarkTheme()，返回值不再随它变；
 * 频道列表面板本身见 LiveChannelListPanel，也已改深色玻璃）。 */
fun livePanelColors(dark: Boolean): LivePanelColors =
    LivePanelColors(
        backgroundTop = VideoGlassFill,
        backgroundBottom = VideoGlassFill,
        text = Color.White,
        secondaryText = Color.White.copy(alpha = 0.65f),
        accent = DarkPrimary,
        border = VideoGlassBorder,
        divider = VideoGlassBorder,
    )

/** v1.0.72：频道编号——全部频道里的全局序号（1 起），补零到 4 位（如 0002）。 */
fun formatLiveChannelNumber(globalIndex: Int): String =
    (globalIndex + 1).toString().padStart(4, '0')

/** v1.0.72：分组 + 计数（按频道首次出现顺序，不写死分组名）。 */
data class LiveGroupCount(val name: String, val count: Int)

fun liveGroupCounts(channels: List<LivePlaylist.LiveChannel>): List<LiveGroupCount> {
    val order = LinkedHashMap<String, Int>()
    for (ch in channels) order[ch.group] = (order[ch.group] ?: 0) + 1
    return order.map { (name, count) -> LiveGroupCount(name, count) }
}

/** v1.0.72：分组显示名——空分组名显示“未分组”，不留空白行。 */
fun liveGroupDisplayName(name: String): String = name.ifEmpty { "未分组" }

/** v1.0.72：打开列表时的初始分组——当前频道所在分组；该分组不在列表里
 * （如源刚换过）时回退到第一个分组；没有分组时返回 null（右栏显示全部）。
 * v1.0.72 审查 LCL-1：返回 String? 而不用 ""——"" 是“未分组”组的真名，
 * 不能同时表示“没有分组”。 */
fun resolveInitialLiveGroup(groups: List<String>, currentGroup: String): String? =
    if (currentGroup.isNotEmpty() && groups.contains(currentGroup)) currentGroup
    else groups.firstOrNull()

/**
 * v1.0.72：频道是否有回看——数据模型里没有回看字段（见文件头诚实缺口），
 * 目前恒为 false；面板只在返回 true 时画“可回看”，不编造。
 */
fun liveChannelHasCatchup(channel: LivePlaylist.LiveChannel): Boolean = false

/** v1.0.72：频道行节目行——只显示当前节目名 + 开始时间；没有 EPG 数据
 * 返回 null，调用方不画这一行，不编造。 */
fun liveProgramLine(program: EpgProgramme?): String? =
    program?.let { "正在播放 · ${fmtClock(it.startMs)} ${it.title}" }

/** v1.0.72：频道行模型（纯函数，可单测）——编号/是否当前台/节目行/回看。 */
data class LiveChannelRowModel(
    val number: String,
    val channel: LivePlaylist.LiveChannel,
    val isCurrent: Boolean,
    val programLine: String?,
    val hasCatchup: Boolean,
)

fun buildLiveChannelRowModel(
    globalIndex: Int,
    channel: LivePlaylist.LiveChannel,
    isCurrent: Boolean,
    program: EpgProgramme?,
): LiveChannelRowModel =
    LiveChannelRowModel(
        number = formatLiveChannelNumber(globalIndex),
        channel = channel,
        isCurrent = isCurrent,
        programLine = liveProgramLine(program),
        hasCatchup = liveChannelHasCatchup(channel),
    )

/**
 * v1.0.72：频道过滤（纯函数，可单测）——先按分组（null = 不过滤；
 * 空串 "" 是“未分组”组的真名，只留 group 为 "" 的频道），
 * 再按搜索词过滤：台名或当前节目名含搜索词（不区分大小写）即命中；
 * 搜索词为空时不过滤。返回（全局下标，频道），编号按全局下标算。
 * v1.0.72 审查 LCL-1：group 原先是 String、"" 表示不过滤，导致点
 * 左栏“未分组”却显示全部频道（计数 pill 与右栏条数也对不上）；改成
 * String?，null 才是不过滤。
 */
fun filterLiveChannels(
    channels: List<LivePlaylist.LiveChannel>,
    group: String?,
    query: String,
    programTitleByChannel: (LivePlaylist.LiveChannel) -> String?,
): List<Pair<Int, LivePlaylist.LiveChannel>> {
    val q = query.trim()
    return channels.mapIndexedNotNull { index, ch ->
        if (group != null && ch.group != group) null
        else if (q.isEmpty()) index to ch
        else if (ch.name.contains(q, ignoreCase = true)) index to ch
        else {
            val title = programTitleByChannel(ch)
            if (title?.contains(q, ignoreCase = true) == true) index to ch else null
        }
    }
}

/** v1.0.72：上下切台（纯函数，可单测）——在全部频道内循环切换，不限于
 * 当前分组；空列表回 0。 */
fun stepLiveChannelIndex(cur: Int, delta: Int, size: Int): Int {
    if (size <= 0) return 0
    return ((cur + delta) % size + size) % size
}

/**
 * v1.0.72：从当前下标到目标下标的最短步数（纯函数，可单测）——正数 =
 * 向后（下一台方向）走几步，负数 = 向前（上一台方向）走几步；前后
 * 一样远时向前（取正）。内嵌里点选频道靠它换算成连续的 onPrev/onNext
 * 回调步进（直播页的 inlineChannel 只有经回调才同步）。
 */
fun liveChannelStepsToTarget(cur: Int, target: Int, size: Int): Int {
    if (size <= 0 || cur == target) return 0
    val forward = (target - cur + size) % size
    val backward = (cur - target + size) % size
    return if (forward <= backward) forward else -backward
}

/** v1.0.72：左边缘起手向右滑开列表的判定（纯函数，可单测）。 */
fun shouldOpenChannelListOnEdgeSwipe(startXPx: Float, dxPx: Float): Boolean =
    startXPx < LIVE_EDGE_SWIPE_START_X_PX && dxPx > LIVE_EDGE_SWIPE_DX_PX

/** v1.0.72：上/下滑换台的快滑判定（纯函数，可单测）——400ms 内纵向
 * 位移 ≥ 80px 才算；慢速拖动不是换台。 */
fun shouldSwitchChannelOnVerticalFling(durationMs: Long, dyPx: Float, minDyPx: Float = LIVE_VERTICAL_FLING_MIN_DY_PX): Boolean =
    durationMs in 0..LIVE_VERTICAL_FLING_MAX_DURATION_MS && abs(dyPx) >= minDyPx

/** v1.0.72：EPG 进度条比例（纯函数，可单测）——当前节目已播比例，夹取 0..1。 */
fun epgProgressFraction(startMs: Long, stopMs: Long, nowMs: Long): Float {
    if (stopMs <= startMs) return 0f
    return ((nowMs - startMs).toFloat() / (stopMs - startMs)).coerceIn(0f, 1f)
}

/** v1.0.72：直播控制栏是否自动隐藏（纯函数，可单测）——正在播、且面板/
 * 频道列表/信息卡均未打开、没锁定时才隐藏；任一浮层打开都一直显示。 */
fun decideLiveControlsAutoHide(
    playing: Boolean,
    panelOpen: Boolean,
    listOpen: Boolean,
    infoOpen: Boolean,
    locked: Boolean,
): Boolean = playing && !panelOpen && !listOpen && !infoOpen && !locked

/** v1.0.72：同名频道（同一台的多条地址 = 多条线路）。 */
fun sameNameLiveLines(channels: List<LivePlaylist.LiveChannel>, name: String): List<LivePlaylist.LiveChannel> =
    channels.filter { it.name == name }

/** v1.0.72：当前地址在同名线路里的下标（纯函数，可单测）——找不到回 0。 */
fun liveLineIndexForUrl(lines: List<LivePlaylist.LiveChannel>, url: String): Int {
    val idx = lines.indexOfFirst { it.url == url.trim() }
    return if (idx >= 0) idx else 0
}

/** v1.0.72：“更多”菜单换线路行的右侧值——“线路1”（只写当前第几条）。 */
fun liveLineValue(curIdx: Int, total: Int): String =
    "线路${curIdx.coerceIn(0, (total - 1).coerceAtLeast(0)) + 1}"

/** v1.0.72：底部节目行/信息卡的线路值——“线路x/共y条”。 */
fun liveLineFullLabel(curIdx: Int, total: Int): String =
    "线路${curIdx.coerceIn(0, (total - 1).coerceAtLeast(0)) + 1}/共${total.coerceAtLeast(1)}条"

/** v1.0.72：切台 OSD（台号 + 台名 + 当前节目名，无节目时节目名留空）。 */
data class LiveChannelOsd(val number: String, val name: String, val programTitle: String)

fun liveChannelOsdFor(
    channel: LivePlaylist.LiveChannel,
    globalIndex: Int,
    program: EpgProgramme?,
): LiveChannelOsd =
    LiveChannelOsd(
        number = formatLiveChannelNumber(globalIndex.coerceAtLeast(0)),
        name = channel.name,
        programTitle = program?.title ?: "",
    )

/** v1.0.72：EPG 进度细条（自定义 Box 画法，不依赖 LinearProgressIndicator
 * 的版本口径；底部节目行与信息卡共用）。 */
@Composable
private fun LiveEpgProgressBar(fraction: Float, color: Color, trackColor: Color, modifier: Modifier = Modifier) {
    Box(
        modifier.fillMaxWidth().height(3.dp)
            .clip(RoundedCornerShape(2.dp))
            .background(trackColor),
    ) {
        Box(
            Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight()
                .background(color),
        )
    }
}

/**
 * v1.0.72：右上角节目信息卡（宽约 272px）——频道名 + × 关闭、当前节目 +
 * 进度条 + 播出时间、接下来、分组 · 格式、当前线路。跟随系统明暗（与
 * 频道列表面板同一套配色），不是播放器恒深色玻璃。
 */
@Composable
fun LiveProgramInfoCard(
    channel: LivePlaylist.LiveChannel,
    current: EpgProgramme?,
    next: EpgProgramme?,
    nowMs: Long,
    lineLabel: String,
    format: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = livePanelColors(isSystemInDarkTheme())
    Column(
        modifier.width(272.dp)
            .clip(RoundedCornerShape(16.dp))
            // v1.0.82：两档底色已是同一值（VideoGlassFill），渐变即平铺。
            .background(colors.backgroundTop)
            .border(1.dp, colors.border, RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                channel.name,
                color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                Icon(Icons.Filled.Close, "关闭", tint = colors.secondaryText, modifier = Modifier.size(18.dp))
            }
        }
        if (current != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                current.title,
                color = colors.text, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                maxLines = 2,
            )
            Spacer(Modifier.height(6.dp))
            LiveEpgProgressBar(
                epgProgressFraction(current.startMs, current.stopMs, nowMs),
                colors.accent, colors.divider,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "${fmtClock(current.startMs)}–${fmtClock(current.stopMs)}",
                color = colors.secondaryText, fontSize = 12.sp,
            )
        }
        if (next != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                "接下来：${next.title} ${fmtClock(next.startMs)}",
                color = colors.secondaryText, fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.divider))
        Spacer(Modifier.height(8.dp))
        Text(
            "${liveGroupDisplayName(channel.group)} · 格式 $format",
            color = colors.secondaryText, fontSize = 12.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(2.dp))
        Text(lineLabel, color = colors.secondaryText, fontSize = 12.sp)
    }
}

/** v1.0.72：切台 OSD（画面左上角，约 2.3 秒）——台号 + 台名 + 当前节目。 */
@Composable
fun LiveChannelOsdCard(osd: LiveChannelOsd, modifier: Modifier = Modifier) {
    Column(
        modifier.clip(RoundedCornerShape(10.dp))
            // v1.0.82 玻璃：切台 OSD 改深色玻璃（与播放器控制条同款 vglass）。
            .background(VideoGlassFill)
            .border(1.dp, VideoGlassBorder, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Text(
            "${osd.number} ${osd.name}",
            color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        if (osd.programTitle.isNotEmpty()) {
            Spacer(Modifier.height(2.dp))
            Text(
                osd.programTitle,
                color = Color.White.copy(alpha = 0.85f), fontSize = 13.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * v1.0.72：直播频道列表面板（左侧滑出，满高）。
 *
 * - 移动端（可用宽 < 600dp）：面板满宽、分组栏 100px 且计数 pill 隐藏、
 *   长节目名允许换行（不省略号截断）；否则分组栏 158px、面板宽 72%。
 * - 打开时自动定位到当前频道所在分组并滚动到可见位置；点分组切换右侧
 *   列表并清空搜索；搜索按台名或节目名过滤，无匹配显示“没有匹配的频道”。
 * - 面板内的点按/滚动/搜索/换组都调 onInteract（调用方重置 5 秒计时）。
 */
@Composable
fun LiveChannelListPanel(
    channels: List<LivePlaylist.LiveChannel>,
    currentChannel: LivePlaylist.LiveChannel?,
    epgByChannel: Map<String, Pair<EpgProgramme?, EpgProgramme?>>,
    onSelectChannel: (LivePlaylist.LiveChannel) -> Unit,
    onClose: () -> Unit,
    onInteract: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    // v1.0.78 C 组：FongMi 三列频道列表（activity_live.xml 左侧抽屉）——
    // 分组列 / 频道列 / EPG 列；v1.0.82 玻璃：底改深色玻璃整面
    // （VideoGlassFill + 右侧 20dp 圆角 + 白 22% 描边），不再用横向
    // 渐变黑 80% → 40% → 5%；满高贴左的 FongMi 版式保留（预览的浮动
    // 位置是示意简写，见 NOTES §76 偏差说明）。文字一律白（面板盖在
    // 黑视频上，不跟主题）；行选中态为白 18% 底（预览 .ch-row.on），
    // 10dp 圆角；内边距 12dp 横 / 8dp 纵；行上下 margin 各 4dp；列 padding 8dp。
    // 搜索框、标题“频道列表”、分组计数 pill、“共N个频道”、“播放中”
    // 徽章已删（FongMi 均无）；onSearchFocusChanged 参数保留在签名里
    // （调用方仍传），内部不再调用——搜索框没了，liveSearchFocused 恒
    // 为 false，不影响键盘换台。onClose 亦保留在签名里，关闭走
    // PlayerScreen 的全屏 scrim（点空白关），面板内不再画关闭钮。
    val groups = remember(channels) { liveGroupCounts(channels) }
    var selectedGroup by remember {
        mutableStateOf(resolveInitialLiveGroup(groups.map { it.name }, currentChannel?.group ?: ""))
    }
    // v1.0.78 C 组：EPG 列展示的频道——初始为当前频道，点频道行时更新
    // （面板随即关闭，实际主要展示当前台的节目）；面板每次打开都随
    // composition 重建，初值取打开那一刻的 currentChannel。
    var selectedChannel by remember { mutableStateOf(currentChannel) }
    val groupListState = rememberLazyListState()
    val channelListState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val programTitleByChannel: (LivePlaylist.LiveChannel) -> String? =
        remember(epgByChannel) { { ch -> epgByChannel[epgChannelKey(ch)]?.first?.title } }
    // v1.0.78 C 组：搜索已删，query 恒 ""（filterLiveChannels 搜索词
    // 为空时不过滤，只按分组筛；编号仍按全局下标算，4 位不变）。
    val filtered = remember(channels, selectedGroup, epgByChannel) {
        filterLiveChannels(channels, selectedGroup, "", programTitleByChannel)
    }
    // 打开时定位到当前频道所在分组并滚动到可见位置。
    LaunchedEffect(Unit) {
        val gi = groups.indexOfFirst { it.name == selectedGroup }.coerceAtLeast(0)
        if (groups.isNotEmpty()) groupListState.scrollToItem(gi)
        val pos = filtered.indexOfFirst { it.second.url == currentChannel?.url }.coerceAtLeast(0)
        if (filtered.isNotEmpty()) channelListState.scrollToItem(pos)
    }
    // 滚动即交互（重置 5 秒计时）；滚动到顶/初始值不额外触发重组外的副作用。
    LaunchedEffect(channelListState) {
        snapshotFlow { channelListState.firstVisibleItemIndex to channelListState.firstVisibleItemScrollOffset }
            .collect { onInteract() }
    }
    LaunchedEffect(groupListState) {
        snapshotFlow { groupListState.firstVisibleItemIndex to groupListState.firstVisibleItemScrollOffset }
            .collect { onInteract() }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val compact = maxWidth < 600.dp
        // FongMi 三列宽度是代码动态按内容算的（LiveActivity.java:298–330：
        // 分组 ≤ 屏宽 1/4、频道 ≤ 1/2、EPG ≤ 1/2）；这里固定：紧凑时面板宽
        // 92%、分组列 96dp、频道与 EPG 各 weight(1f)；宽屏时面板宽 72%、
        // 分组列 140dp、频道 weight(1.2f)、EPG weight(1f)。不复现 FongMi
        // 频道列 translationX="-16dp"（会与分组列重叠裁字，见汇报偏差）。
        Row(
            Modifier.fillMaxHeight()
                .fillMaxWidth(if (compact) 0.92f else 0.72f)
                .clip(RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp))
                .background(VideoGlassFill)
                .border(1.dp, VideoGlassBorder, RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)),
        ) {
            // 分组列：组名 14sp，白；选中行次容器色 × 0.7 底。
            LazyColumn(
                state = groupListState,
                modifier = Modifier.width(if (compact) 96.dp else 140.dp).fillMaxHeight()
                    .padding(8.dp),
            ) {
                items(groups, key = { it.name }) { g ->
                    val sel = g.name == selectedGroup
                    Text(
                        liveGroupDisplayName(g.name),
                        color = FongMiTextWhite, fontSize = 14.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (sel) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                            .clickable {
                                selectedGroup = g.name
                                onInteract()
                                scope.launch { channelListState.scrollToItem(0) }
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }
            // 频道列：编号 14sp（4 位，等宽数字）+ 台名 14sp；点行立即切台
            // （onSelectChannel，调用方 160ms 后收起）；选中行次容器色底。
            LazyColumn(
                state = channelListState,
                modifier = Modifier.weight(if (compact) 1f else 1.2f).fillMaxHeight()
                    .padding(8.dp),
            ) {
                itemsIndexed(filtered, key = { _, (gi, ch) -> LivePlaylist.liveItemKey(ch, gi) }) { _, (gi, ch) ->
                    val isCurrent = currentChannel?.url == ch.url
                    Row(
                        Modifier.fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (isCurrent) Color.White.copy(alpha = 0.18f) else Color.Transparent)
                            .clickable {
                                selectedChannel = ch
                                onInteract()
                                onSelectChannel(ch)
                            }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            formatLiveChannelNumber(gi),
                            color = FongMiTextWhite, fontSize = 14.sp,
                            maxLines = 1, softWrap = false,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                        Text(
                            ch.name,
                            color = FongMiTextWhite, fontSize = 14.sp,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
            // EPG 列：选中频道的当前节目 + 下个节目（各一行：节目名 14sp +
            // “HH:mm ~ HH:mm”12sp）；纯展示，不可点；没有 EPG 数据时该列
            // 留空，不编造。数据模型只有当前+下个节目，不是 FongMi 的全天
            // 节目单（见汇报偏差）。
            Column(
                Modifier.weight(1f).fillMaxHeight().padding(8.dp),
            ) {
                val (curProg, nextProg) = selectedChannel?.let { epgByChannel[epgChannelKey(it)] } ?: (null to null)
                listOfNotNull(curProg, nextProg).forEach { prog ->
                    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
                        Text(
                            prog.title,
                            color = FongMiTextWhite, fontSize = 14.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "${fmtClock(prog.startMs)} ~ ${fmtClock(prog.stopMs)}",
                            color = FongMiTextWhite, fontSize = 12.sp,
                            maxLines = 1, softWrap = false,
                        )
                    }
                }
            }
        }
    }
}
