package com.ayu.video

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateSetOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** v1.0.17：设置细分页（“我的”页收纳版）。原 SettingsGroups（六个分组全摊开
 * 平铺在一页，chip 行 + 开关堆满屏）已删——每组各成一个细分页，由 MyScreen
 * 按 mySub 分发。细分页里也一样：行下面不挂灰色副标题注释，说明文字只留
 * 真正必要的（JS 扩展的风险说明、软解不支持的警告）；其余项只有标题 + 控件。
 */

/** v1.0.20：输入框白底（M3 TextField 默认容器色是 surfaceContainerHighest，
 * 旧色板下是淡紫灰，截图里输入框发紫就是它；这里显式改成卡片白 + 描边）。 */
@Composable
/** 输入框配色（v1.0.23：去掉 private，直播页“导入直播源”弹窗共用同一套输入框样式）。 */
internal fun videoTextFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surface,
    unfocusedContainerColor = MaterialTheme.colorScheme.surface,
    disabledContainerColor = MaterialTheme.colorScheme.surface,
    focusedIndicatorColor = MaterialTheme.colorScheme.primary,
    unfocusedIndicatorColor = MaterialTheme.colorScheme.outline,
)

/** 设置里的开关行（标题 + Switch）。
 * onCheckedChange 必须放最后——调用方都用尾随 lambda 传它。
 * v1.0.32：desc 参数已删——全 App 去提示注释，开关行不再带说明小字；
 * JS 扩展的风险说明只留在开启确认弹窗里（那是确认文案，不是注释）。
 * v1.0.84：去框——以前整行是一张 20dp 玻璃卡（细描边 + 玻璃底），
 * 设置子页面（模块）不要轮廓，只留文字 + 开关、行间分隔线（见
 * ExtensionsSettings）；只改这一处，调用方只有模块页三行。 */
@Composable
fun SwitchRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
        }
        // v1.0.39：关闭态必须看得出来——M3 默认关闭轨道是 surfaceVariant，
        // 在浅色玻璃卡上跟底色几乎一样、拇指也是浅灰，截图里“自动下一集”
        // 关了就像没有开关。关闭轨道改成 outline 中灰、拇指纯白，浅色深色
        // 都看得见；开启态保持蓝轨道 + 白拇指。全 App 的开关都走 SwitchRow。
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = MaterialTheme.colorScheme.primary,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = Color.White,
                uncheckedTrackColor = MaterialTheme.colorScheme.outline,
                uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

/** v1.0.82 玻璃：设置分组标签（预览 .glabel）——12.5sp 加粗、玻璃次要字色、
 * 字距 0.12em；分组卡上面一行。 */
@Composable
fun GlassSettingsGroupLabel(title: String) {
    Text(
        title, fontSize = 12.5.sp, fontWeight = FontWeight.Bold,
        color = LocalGlass.current.sub,
        letterSpacing = 0.12.em,
        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp),
    )
}

/** v1.0.82 玻璃：设置分组卡——一整块玻璃 20dp，横 16dp、纵 4dp 内边距；
 * 行与行之间用 1px 玻璃描边分隔（GlassSettingsDivider）。卡里的行用
 * FongMiFlatRow（透明底、纵 12dp 内边距），玻璃只由卡提供，不双层玻璃。
 * v1.0.84：主设置页三张卡仍走它（用户只让去“设置”标题框，卡不动）；
 * 设置子页面（播放器设置）改走下面的 FramelessSettingsGroup。 */
@Composable
private fun GlassSettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .glassSurface(RoundedCornerShape(GlassCardRadius))
            .padding(horizontal = 16.dp, vertical = 4.dp),
        content = content,
    )
}

/** v1.0.84：设置子页面用的无框分组——与 GlassSettingsCard 同内边距
 * （横 16dp、纵 4dp），只是不画玻璃底与描边；行与行之间仍用
 * GlassSettingsDivider 分隔，页面只留文字、分隔线和留白。只给设置
 * 子页面用（播放器设置的核心/行为两组）；主设置页三张卡不动。 */
@Composable
private fun FramelessSettingsGroup(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        content = content,
    )
}

/** v1.0.82 玻璃：分组卡内的行间分隔线（1px 玻璃描边色）。 */
@Composable
private fun GlassSettingsDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(LocalGlass.current.border))
}

/** 细分页里的小标题（组内分段用，如“默认倍速”）。
 * v1.0.82 玻璃：改成与 GlassSettingsGroupLabel 同款分组标签。 */
@Composable
fun SubSectionTitle(title: String) {
    GlassSettingsGroupLabel(title)
}

/** v1.0.32：SourcesSettingsPage（“片源与配置”中间页）已删——层级太深：
 * 我的 → 片源与配置 → 视频源要两跳，备份/还原/清除全部也藏在第二级。
 * 视频源与数据组直接上移到我的页（见 MyScreen.MyMainPage），本页的
 * 备份/还原启动器与清除全部确认弹窗随行搬过去，功能不变。 */

/** v1.0.32：GroupLabel / GroupCard / GroupRow / GroupDivider 已删——
 * 只有 SourcesSettingsPage 用它们，随那页一起删（我的页用 MenuRow）。 */

// ---------- v1.0.78 D 组：FongMi 式设置页内容（fragment_setting.xml） ----------
// 设置页内容实现 FongMiSettingsContent（MainActivity.kt 的设置 tab 直接调它；
// 第一阶段 MainActivity.kt 里的旧版 private 实现已删，这里是唯一一份）。
// 内容按任务要求做成扁平行：无卡片底，标题
// 与行尾值 16sp，左右 16dp，行间距 16dp；行标题用中文（v1.0.79：用户不要
// 全英文，FongMi 的英文行名 Vod / Live / Player setting / Modules /
// Image size / Theme color / Backup / Restore / Cache / Version 全改中文，
// DoH 与 User-Agent 是技术术语、保留原文）。
// 行尾值：点播行是当前源 api（URL，中间省略；FongMi vodUrl 同款）；
// Image size / Theme color / DoH 三行按任务写 FongMi 显示值
// （"Medium" / "跟随系统" / "Google"，见汇报缺口表——咱们没有海报尺寸档，
// DoH 也没有供应商选择）；缓存与版本走真实值。

/** v1.0.78 D 组：FongMi 扁平行（fragment_setting*.xml shape_item 行的扁平版）——
 * v1.0.82 玻璃：行本身透明底（玻璃由外面的 GlassSettingsCard 提供，不双层
 * 玻璃），最小高 48dp、纵 12dp 内边距；标题 16sp，行尾值 16sp 玻璃次要字色；
 * 标题不占 weight（wrap_content），行尾值占剩余宽度、右对齐、URL 类中间省略
 * （FongMi ellipsize=middle）。行不可选、平时无填充，按下是默认 ripple。
 * 横向内边距由卡提供（卡横 16dp），行自身不再另加。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FongMiFlatRow(
    title: String,
    trail: String?,
    // v1.0.78 全量审查 P0：onClick 必须放最后——它是尾 lambda 的绑定目标；
    // 原顺序 onClick 在 onLongClick 之前，尾 lambda 被绑到 onLongClick，
    // onClick 无值，全仓 25 处尾 lambda 调用全编不过。具名调用不受顺序影响。
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = FongMiSectionSize)
        if (!trail.isNullOrEmpty()) {
            Spacer(Modifier.width(16.dp))
            Text(
                trail, fontSize = FongMiSectionSize,
                color = LocalGlass.current.sub,
                textAlign = TextAlign.End,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

/** v1.0.78 D 组：设置页行尾小钮（FongMi vod/live 行的 vodHome / vodHistory，
 * ic_setting_home / ic_setting_history）——v1.0.82 玻璃：弱玻璃 38dp 圆钮
 * （预览 .sic 同款弱玻璃 + 细描边），图标 18dp；钮在行外（与行并排），
 * 不在行的 clickable 区域里，不会双重触发。 */
@Composable
private fun FongMiSettingMiniButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(
        // v1.0.93：小钮不画圆底/描边，只留图标（点播/直播配置行
        // 不要显示轮廓，弱玻璃圆底在真机上仍是一圈可见轮廓）。
        Modifier.size(38.dp)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = MaterialTheme.colorScheme.onBackground, modifier = Modifier.size(18.dp))
    }
}

/** v1.0.78 D 组：操作提示 toast（短提示，与 MainActivity.kt 的用法同款）。 */
private fun showInfoToast(ctx: Context, msg: String) {
    // v1.0.108：全软件不显示浮层提示
}

/** FongMi 历史图标 pathData（mobile/res/drawable/ic_action_history.xml，GPL-3.0；
 * MainActivity.kt 的 FongMiActionHistory 是同一份 path，private 不可跨文件用，
 * 这里只给设置页小钮用）。 */
private val FongMiSettingHistoryIcon: ImageVector by lazy {
    ImageVector.Builder("FongMiSettingHistoryIcon", 24.dp, 24.dp, 24f, 24f)
        .addPath(
            pathData = PathParser().parsePathString(
                "M13,3c-4.97,0 -9,4.03 -9,9L1,12l3.89,3.89 0.07,0.14L9,12L6,12c0,-3.87 3.13,-7 7,-7s7,3.13 7,7 -3.13,7 -7,7c-1.93,0 -3.68,-0.79 -4.94,-2.06l-1.42,1.42C8.27,19.99 10.51,21 13,21c4.97,0 9,-4.03 9,-9s-4.03,-9 -9,-9zM12,8v5l4.28,2.54 0.72,-1.21 -3.5,-2.08L13.5,8L12,8z",
            ).toNodes(),
            pathFillType = PathFillType.NonZero,
            fill = SolidColor(Color.Black),
        )
        .build()
}

/** v1.0.78 D 组：主题色彩行尾值（纯函数）——跟随系统时显示“跟随系统”；
 * 浅色/深色用中文色名（与外观页“跟随系统/浅色/深色”同款）。 */
internal fun fongMiThemeColorTrail(mode: ThemeMode): String = when (mode) {
    ThemeMode.SYSTEM -> "跟随系统"
    ThemeMode.LIGHT -> "浅色"
    ThemeMode.DARK -> "深色"
}

/** v1.0.78 D 组：FongMi 式设置页内容（fragment_setting.xml + menu_setting.xml）。
 * 工具栏标题“设置”+ 菜单（只有“连接”一项）；纵向扁平行，行间距 16dp、
 * 页边距 16dp。行映射（见 UI_SPEC_FONGMI.md §6）：
 * - Vod / Live → 源管理页（FongMi 的 vod / live 行；点播行尾是当前配置 URL，
 *   直播没有单条配置 URL，行尾写组数与频道数）；小钮：首页（点播行设当前源为
 *   首页源；直播没有首页源概念，给一句实话提示）、历史（进源管理页，咱们的
 *   配置列表就是配置历史的等价物）；长按行与点按一样进源管理页（FongMi 长按
 *   是编辑配置，咱们的编辑就在源管理页里做）。
 * - 播放器设置 → Screen.PlayerSettings；模块 → Screen.Extensions；
 * - 界面尺寸 / 主题颜色 → Screen.Appearance（咱们外观页只有主题与界面
 *   缩放，没有 FongMi 的海报尺寸档；行尾 "Medium" 是任务定的 FongMi 显示值）；
 * - DoH → 本行就是开关（v1.0.79：点一下翻转，与扩展页“慢 DNS 并行查 DoH”
 *   同一开关；行尾 "Google" 是 FongMi 默认供应商名，开关关时行尾写“关”；
 *   v1.0.80：行尾的供应商名是错的，实际跑的是阿里 + doh.pub，本版改成
 *   点行开服务商选择，选中的服务商真正用进竞速）；
 * - Backup / Restore：v1.0.80 前是同一行左右两半，各自直接触发 SAF（备份走
 *   CreateDocument，恢复走 GetContent，16MB 上限），不再弹选择窗；v1.0.80
 *   起整合成一个“备份/还原”入口，点行弹选择（备份/还原/取消），两边都接通；
 * - Cache：行尾 Repo.cacheSizeText 实测值，点按 Repo.clearCache()；
 * - Version：行尾 v${BuildConfig.VERSION_NAME}，点按进关于页。
 * - 壁纸行与无痕模式行没有对应功能，不画（见 UI_SPEC_FONGMI.md §6）。
 * 操作提示 3 秒自动消失。 */
@Composable
fun FongMiSettingsContent(mod: Modifier, navigateTo: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val themeMode by AppSettings.themeMode.collectAsState()
    val uiScale by AppSettings.uiScale.collectAsState()
    val dohRaceEnabled by AppSettings.dohRaceEnabled.collectAsState()
    // v1.0.80：DoH 服务商选择（默认阿里；行尾显示当前服务商名或“关”）。
    val dohProvider by AppSettings.dohProvider.collectAsState()
    var showDohPicker by remember { mutableStateOf(false) }
    var showCacheDetail by remember { mutableStateOf(false) }
    val cacheText = Repo.cacheSizeText.value
    val infoText = Repo.importedInfo.value
    LaunchedEffect(infoText) {
        if (infoText.isNotEmpty()) {
            delay(3000)
            if (Repo.importedInfo.value == infoText) Repo.importedInfo.value = ""
        }
    }
    // 备份 / 恢复：FongMi 是同一行左右两半，各自直接触发（fragment_setting.xml
    // backup + restore 两个 TextView）；启动器逻辑从 MainActivity.kt 的
    // FongMiSettingsScreen 原样搬过来（MainActivity.kt 的旧版已删，这里是唯一一份）。
    // v1.0.80：用户只看到还原、找不到备份——两半式一行改成一个“备份/还原”
    // 入口，点行弹选择（备份/还原/取消），两边都用下面这两个启动器接通。
    var showBackupRestore by remember { mutableStateOf(false) }
    // v1.0.101：还原先解析预览、确认后才覆盖。
    var pendingRestore by remember { mutableStateOf<Pair<String, Backup.BackupPreview>?>(null) }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val text = Repo.exportBackup() ?: throw RuntimeException("备份数据损坏，无法生成备份")
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    ?: throw RuntimeException("打不开这个位置")
                val note = Repo.backupLocalFileNote()
                withContext(Dispatchers.Main) { Repo.importedInfo.value = "备份已保存（源 ${Repo.sources.size} 个、解析接口 ${Repo.parses.size} 个、收藏 ${Repo.favorites.size} 条、历史 ${Repo.history.size} 条）。" + (note?.let { " $it" } ?: "") }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { Repo.importedInfo.value = "备份失败：${e.message}" }
            }
        }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            try {
                val declaredLen = try {
                    ctx.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
                } catch (_: Exception) {
                    -1L
                }
                if (declaredLen > 16 * 1024 * 1024) throw RuntimeException("文件太大（超过 16MB）")
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
                    ImportFormat.readLimitedBytes(input, 16L * 1024 * 1024)
                        ?: throw RuntimeException("文件太大（超过 16MB）")
                } ?: throw RuntimeException("打不开这个文件")
                val text = String(bytes, Charsets.UTF_8)
                val preview = Repo.backupPreview(text)
                    ?: throw RuntimeException("备份文件格式不对（不是本 App 的备份，或内容已损坏）")
                withContext(Dispatchers.Main) { pendingRestore = text to preview }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) { Repo.importedInfo.value = "还原失败：${e.message}" }
            }
        }
    }
    // 工具栏固定在顶（共享 plainTopBar，与 SubPageShell 同款结构——
    // 工具栏在无边距外层列里，内容在下面滚动），行按配置 / 播放与界面 /
    // 数据三组装进玻璃分组卡，行间 1px 分隔。
    // v1.0.94：顶栏无框，“设置”只留文字；下面分组内容不动。
    Column(mod.fillMaxSize()) {
        // v1.0.80：工具栏只剩标题“设置”——⋮ 菜单里只有“连接”一项，没有独立页、
        // 点按只给一句提示，用户要求没有实际用途的功能全部移除，本版整个菜单删掉。
        Row(
            Modifier.plainTopBar(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "设置",
                fontSize = FongMiToolbarTitleSize,
                color = MaterialTheme.colorScheme.onBackground,
            )
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(horizontal = FongMiPagePadding).padding(bottom = FongMiPagePadding),
        ) {
        GlassSettingsGroupLabel("配置")
        // v1.0.100：配置组加回轮廓（用户截图：这里可以加个轮廓）——
        // 整组一圈玻璃卡细边框，与下面各组同款，深浅模式适配；
        // 行内容与点击不变。底部导航去轮廓与此不冲突。
        GlassSettingsCard {
            // v1.0.108：配置组只显示两行文字，网址/未添加/图标全不显示
            FongMiFlatRow("点播配置", null, onClick = { navigateTo(Screen.Sources()) }, onLongClick = { navigateTo(Screen.Sources()) })
            GlassSettingsDivider()
            FongMiFlatRow("直播配置", null, onClick = { navigateTo(Screen.Sources(openLive = true)) }, onLongClick = { navigateTo(Screen.Sources(openLive = true)) })
        }
        GlassSettingsGroupLabel("播放与界面")
        GlassSettingsCard {
            FongMiFlatRow("播放器设置", null) { navigateTo(Screen.PlayerSettings) }
            GlassSettingsDivider()
            FongMiFlatRow("模块", null) { navigateTo(Screen.Extensions) }
            GlassSettingsDivider()
            FongMiFlatRow("界面尺寸", "${(uiScale * 100).toInt()}%") { navigateTo(Screen.Appearance) }
            GlassSettingsDivider()
            FongMiFlatRow("主题颜色", fongMiThemeColorTrail(themeMode)) { navigateTo(Screen.Appearance) }
            GlassSettingsDivider()
            // v1.0.80：DoH 行点按开服务商选择（关 + Google / Cloudflare / 阿里 /
            // 腾讯；114DNS 不支持 DoH，不进名单）。选服务商即开竞速并真正用进
            // DoH 竞速（AppDns.dohProvider 打头、其余作备选）；行尾显示当前服务商
            // 名或“关”。以前行尾一直写 Google 是错的，实际跑的是阿里 + doh.pub。
            // 与扩展页“慢 DNS 并行查 DoH”是同一开关，行尾值同步变。
            FongMiFlatRow("DoH", if (dohRaceEnabled) dohProvider.displayName else "关") { showDohPicker = true }
        }
        if (showDohPicker) {
            GlassAlertDialog(
                onDismissRequest = { showDohPicker = false },
                title = { Text("DoH 服务商") },
                text = {
                    Column {
                        // 当前项前打勾；“关”= 竞速关掉（服务商留着，下次开还用它）。
                        val options: List<Pair<String, AppDns.DohProvider?>> =
                            listOf("关" to null) + AppDns.DohProvider.entries.map { it.displayName to it }
                        for ((label, provider) in options) {
                            val selected = if (provider == null) !dohRaceEnabled
                            else dohRaceEnabled && dohProvider == provider
                            TextButton(
                                onClick = {
                                    showDohPicker = false
                                    if (provider == null) AppSettings.setDohRaceEnabled(false)
                                    else AppSettings.setDohProvider(provider)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = if (selected) "✓ $label" else label,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                },
                confirmButton = { },
                dismissButton = {
                    TextButton(onClick = { showDohPicker = false }) { Text("取消") }
                },
            )
        }
        GlassSettingsGroupLabel("数据")
        GlassSettingsCard {
            // v1.0.80：备份/还原整合成一个入口（MyScreen 同款选择弹窗）——
            // 以前同一行左右两半（备份在左、还原在右），用户只看到还原；
            // 现在点行弹选择，备份与还原都能做，启动器与原来一样。
            FongMiFlatRow("备份/还原", null) { showBackupRestore = true }
            GlassSettingsDivider()
            // v1.0.113：缓存行无开关，点开分类占用/清理，缓存默认开。
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable { showCacheDetail = true }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("缓存", fontSize = FongMiSectionSize)
                Spacer(Modifier.width(16.dp))
                Text(
                    cacheText.removePrefix("缓存大小："),
                    fontSize = FongMiSectionSize, color = LocalGlass.current.sub,
                    textAlign = TextAlign.End, modifier = Modifier.weight(1f),
                )
            }
            GlassSettingsDivider()
            FongMiFlatRow("版本", "v${BuildConfig.VERSION_NAME}") { navigateTo(Screen.About) }
        }
        if (showCacheDetail) {
            var breakdown by remember { mutableStateOf<List<Repo.CacheCategory>>(emptyList()) }
            // v1.0.116：模块缓存（必要）清理先确认——删了 jar/Node
            // 源包要重新下载，不能一键误清。
            var confirmModuleClear by remember { mutableStateOf(false) }
            LaunchedEffect(showCacheDetail) {
                breakdown = withContext(Dispatchers.IO) { Repo.cacheBreakdown() }
            }
            GlassAlertDialog(
                onDismissRequest = { showCacheDetail = false },
                title = { Text("缓存") },
                text = {
                    Column {
                        Text("必要缓存默认保留，不用每次重加载。",
                            fontSize = 13.sp, color = LocalGlass.current.sub)
                        breakdown.forEach { c ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(c.label + if (c.essential) "（必要）" else "", fontSize = 14.sp,
                                    modifier = Modifier.weight(1f))
                                Text(Repo.formatBytes(c.bytes), fontSize = 13.sp, color = LocalGlass.current.sub)
                                TextButton(onClick = {
                                    if (c.essential) {
                                        confirmModuleClear = true
                                    } else {
                                        Repo.clearCacheCategory(c.id)
                                        breakdown = breakdown.map { if (it.id == c.id) it.copy(bytes = 0) else it }
                                    }
                                }) { Text("清理", fontSize = 13.sp) }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { Repo.clearCache(); showCacheDetail = false }) { Text("一键清理非必要") }
                },
                dismissButton = {
                    TextButton(onClick = { showCacheDetail = false }) { Text("关闭") }
                },
            )
            if (confirmModuleClear) {
                GlassAlertDialog(
                    onDismissRequest = { confirmModuleClear = false },
                    title = { Text("清理模块缓存？") },
                    text = { Text("蜘蛛 jar、Node 源包和脚本会被删除，下次用时重新下载。") },
                    confirmButton = {
                        TextButton(onClick = {
                            Repo.clearCacheCategory("module")
                            breakdown = breakdown.map { if (it.id == "module") it.copy(bytes = 0) else it }
                            confirmModuleClear = false
                        }) { Text("清理") }
                    },
                    dismissButton = {
                        TextButton(onClick = { confirmModuleClear = false }) { Text("取消") }
                    },
                )
            }
        }
        if (showBackupRestore) {
            GlassAlertDialog(
                onDismissRequest = { showBackupRestore = false },
                title = { Text("备份/还原") },
                text = {
                    Text("备份把源、解析接口、直播、历史、收藏存成一个文件；还原从备份文件恢复。")
                },
                confirmButton = {
                    Row {
                        TextButton(onClick = {
                            showBackupRestore = false
                            backupLauncher.launch("Ayu影院-备份-${java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.getDefault()).format(java.util.Date())}.json")
                        }) { Text("备份") }
                        TextButton(onClick = {
                            showBackupRestore = false
                            restoreLauncher.launch("application/json")
                        }) { Text("还原") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showBackupRestore = false }) { Text("取消") }
                },
            )
        }
        pendingRestore?.let { (restoreText, preview) ->
            GlassAlertDialog(
                onDismissRequest = { pendingRestore = null },
                title = { Text("确认还原备份？") },
                text = {
                    Text(
                        "将覆盖当前数据：${preview.sources} 个源、${preview.parses} 个解析接口、" +
                            "${preview.favorites} 条收藏、${preview.history} 条历史、${preview.liveGroups} 个直播组" +
                            (if (preview.hasSpider) "，含蜘蛛配置" else "") +
                            (if (preview.hasAppSettings) "，含应用设置" else "") + "。" +
                            if (preview.localFileSources > 0) {
                                "\n注意：${preview.localFileSources} 个源引用本地脚本/本地包文件，文件本体不在备份内，还原后需重新导入本地包。"
                            } else "",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        pendingRestore = null
                        scope.launch(Dispatchers.IO) {
                            val (_, msg) = Repo.importBackup(restoreText)
                            withContext(Dispatchers.Main) { Repo.importedInfo.value = msg }
                        }
                    }) { Text("确认还原") }
                },
                dismissButton = {
                    TextButton(onClick = { pendingRestore = null }) { Text("取消") }
                },
            )
        }
        if (infoText.isNotEmpty()) {
            Text(
                infoText, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp,
                modifier = Modifier.padding(top = 12.dp),
            )
        }
        }
    }
}

/** v1.0.78 D 组：循环取下一项（纯函数）——点按循环切档用（FongMi 引擎行
 * 点按循环切引擎同款，SettingPlayerFragment.setEngine）。 */
internal fun <T> nextCyclic(options: List<T>, current: T): T {
    if (options.isEmpty()) return current
    val idx = options.indexOf(current)
    return options[(idx + 1).mod(options.size)]
}

/** v1.0.78 D 组：倍速行尾文案（纯函数）——1x / 1.5x（旧 FilterChip 文案同款）。 */
private fun playSpeedLabel(speed: Float): String =
    if (speed == speed.toInt().toFloat()) "${speed.toInt()}x" else "${speed}x"

/** 播放器设置页（FongMi SettingPlayerFragment，fragment_setting_player.xml，
 * v1.0.78 D 组重排）：v1.0.82 玻璃——两组玻璃卡：核心（播放器核心 / 解码 /
 * 默认倍速 / 默认画面比例 / 跳过片头片尾）+ 行为（自动下一集 / 自动换线路 /
 * 记住进度 / 去广告 / 后台播放）；mpv.conf 行已随 MPV 核心删除，不画。
 * 去广告/后台播放移到记住进度之后（各行独立，顺序只影响版面）。
 * v1.0.80：输出/预载/弹幕/字幕/翻译/缓冲倍数/User-Agent 七行没有对应功能、
 * 点按只给一句提示，用户要求没有实际用途的功能全部移除，本版整行删掉不留
 * 死代码。播放器核心只给自动/系统/Exo（接真实 EngineMode），点按循环切档
 * （FongMi 点按循环切引擎同款）；解码行接真实解码档位（自动/硬解/软解），
 * 点按循环。默认倍速/默认画面比例/跳过片头片尾/自动下一集/自动换线路/
 * 记住进度开关同样排成扁平行（点按循环或开关，行尾值实时读设置）。
 * 去广告（内置分片净化始终开）与后台播放（三档可选，默认后台音频；
 * v1.0.81 之前固定画中画）是真实状态，留着；点按只给一句状态说明，
 * 不编假开关。行标题用中文（v1.0.79）。 */
/**
 * v1.0.93：设置子页面进页点击守卫（纯函数，可单测）。从设置页点
 * “播放器设置”进页时，同一次点按的抬起事件会落到新页面同坐标的
 * 行上（跳过片头片尾行正对齐），没点它也弹窗/改值。进页 450ms
 * 内的行点击一律不接受；之后只有用户真点那一行才触发。
 */
internal fun shouldAcceptSettingsTap(
    enteredAtMs: Long,
    nowMs: Long,
    guardMs: Long = 450L,
): Boolean = nowMs - enteredAtMs >= guardMs

/**
 * v1.0.100：跳过片头片尾弹窗改事件级判定（纯函数，可单测）。
 * v1.0.97 的 800ms 时间守卫真机仍拦不住：进页动画/迟到事件让
 * 残留点按落在守卫窗外，靠调窗口大小治不了（调大又点不开，
 * v1.0.94 静默期教训）。现在不看「进页后过了多久」，只认一次
 * 完整点击的事件本身：按下事件发生在进页之后、且 down/up 都
 * 落在本行，才开弹窗。进页前开始的残留事件流（入口行那次点按
 * 的 down 在上一页、up 落到本行）down 时间戳 <= 进页时刻，
 * 一律不开；down/up 任一不在本行（滑出、滚动）也不开。本页
 * 真点该行 down 必在进页后且 down/up 都在本行，必开；关后
 * 再点同理重开。选项 400ms 启用延迟保留，防事件串改值。
 */
internal fun shouldOpenSkipPickerEvent(
    enteredAtMs: Long,
    downAtMs: Long,
    downInRow: Boolean,
    upInRow: Boolean,
    alreadyShowing: Boolean,
): Boolean = !alreadyShowing && downAtMs > enteredAtMs && downInRow && upInRow

/**
 * v1.0.100：跳过行（事件级点击，见 shouldOpenSkipPickerEvent）。
 * 用 pointerInput 原始事件流记录 down 时间戳与位置，up 时判定；
 * 不用 clickable（它只给合成点击、拿不到 down 是何时何地，
 * 残留事件流和真点击分不开）。移动超 touchSlop 视为滚动取消。
 */
@Composable
private fun EventLevelFlatRow(
    title: String,
    trail: String,
    enteredAtMs: Long,
    alreadyShowing: Boolean = false,
    onClick: () -> Unit,
) {
    val currentOnClick by rememberUpdatedState(onClick)
    val currentShowing by rememberUpdatedState(alreadyShowing)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            // v1.0.101：补语义点击（无障碍/键盘可达），与触摸事件级
            // 判定并存；语义触发是明确意图，不受进页残留事件影响。
            .semantics(mergeDescendants = true) {
                contentDescription = if (trail.isEmpty()) title else "$title，$trail"
                role = Role.Button
                onClick(label = title) {
                    if (!currentShowing) currentOnClick()
                    true
                }
            }
            .pointerInput(enteredAtMs) {
                awaitPointerEventScope {
                    var downAtMs = -1L
                    var downId: androidx.compose.ui.input.pointer.PointerId? = null
                    var downX = 0f
                    var downY = 0f
                    // v1.0.101：多指按下作废本次点击，直到全部抬起。
                    val activeIds = mutableSetOf<androidx.compose.ui.input.pointer.PointerId>()
                    var invalidMultiTouch = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        for (change in event.changes) {
                            when {
                                change.changedToDown() -> {
                                    activeIds.add(change.id)
                                    if (activeIds.size > 1 || downId != null) {
                                        invalidMultiTouch = true
                                        downId = null
                                        downAtMs = -1L
                                    } else if (!invalidMultiTouch) {
                                        downAtMs = change.uptimeMillis
                                        downId = change.id
                                        downX = change.position.x
                                        downY = change.position.y
                                    }
                                }
                                change.changedToUp() -> {
                                    val wasDown = change.id == downId
                                    activeIds.remove(change.id)
                                    if (wasDown && !invalidMultiTouch) {
                                        val downInRow = downX in 0f..size.width.toFloat() &&
                                            downY in 0f..size.height.toFloat()
                                        val upInRow = change.position.x in 0f..size.width.toFloat() &&
                                            change.position.y in 0f..size.height.toFloat()
                                        if (shouldOpenSkipPickerEvent(
                                                enteredAtMs, downAtMs,
                                                downInRow, upInRow, currentShowing,
                                            )
                                        ) currentOnClick()
                                    }
                                    if (wasDown) {
                                        downId = null
                                        downAtMs = -1L
                                    }
                                    if (activeIds.isEmpty()) invalidMultiTouch = false
                                }
                                downId == change.id && change.pressed -> {
                                    val dx = change.position.x - downX
                                    val dy = change.position.y - downY
                                    if (dx * dx + dy * dy >
                                        viewConfiguration.touchSlop * viewConfiguration.touchSlop
                                    ) {
                                        downId = null
                                        downAtMs = -1L
                                    }
                                }
                                !change.pressed -> {
                                    activeIds.remove(change.id)
                                    if (change.id == downId) {
                                        downId = null
                                        downAtMs = -1L
                                    }
                                    if (activeIds.isEmpty()) invalidMultiTouch = false
                                }
                            }
                        }
                    }
                }
            }
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, fontSize = FongMiSectionSize)
        Spacer(Modifier.width(16.dp))
        Text(
            trail, fontSize = FongMiSectionSize,
            color = LocalGlass.current.sub,
            textAlign = TextAlign.End,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun SkipPickerRow(
    trail: String,
    enteredAtMs: Long,
    alreadyShowing: Boolean,
    onOpen: () -> Unit,
) {
    EventLevelFlatRow("跳过片头片尾", trail, enteredAtMs, alreadyShowing, onOpen)
}

@Composable
fun PlaybackSettings() {
    val ctx = LocalContext.current
    val playSpeed by AppSettings.playSpeed.collectAsState()
    val playAspect by AppSettings.playAspect.collectAsState()
    val playDecodeMode by AppSettings.playDecodeMode.collectAsState()
    val playEngineMode by AppSettings.playEngineMode.collectAsState()
    val playAutoNext by AppSettings.playAutoNext.collectAsState()
    val playAutoSwitchLine by AppSettings.playAutoSwitchLine.collectAsState()
    val playRememberProgress by AppSettings.playRememberProgress.collectAsState()
    val playSkipSeconds by AppSettings.playSkipSeconds.collectAsState()
    // v1.0.81：后台播放三档（画中画 / 后台音频 / 关闭，默认后台音频）——
    // 点按循环切档（与播放器核心/解码行同款）；行尾显示当前档位。
    val backgroundMode by AppSettings.backgroundMode.collectAsState()
    // v1.0.85：跳过片头片尾改点开选值（见下面行与弹窗）——以前整行
    // 点按即循环改值，误触/点开看看就改了，用户感觉值自己在变。
    var showSkipPicker by remember { mutableStateOf(false) }
    // v1.0.93：进页时刻 + 点击守卫（见 shouldAcceptSettingsTap）——
    // 本页所有行点击都过守卫，进页/滚动/返回不误触发弹窗与改值。
    val enteredAtMs = remember { SystemClock.uptimeMillis() }
    // v1.0.101：本页行全部改事件级判定（EventLevelFlatRow），
    // 不再靠 450ms 时间守卫。
    // v1.0.100：跳过弹窗事件级判定（见 shouldOpenSkipPickerEvent），
    // 不再时间守卫——只认 down 在进页后、down/up 都在本行的完整点击。
    // 弹窗选项另有 400ms 启用延迟，防进页事件串落到选项行改值。
    var skipOptionsArmed by remember { mutableStateOf(false) }
    LaunchedEffect(showSkipPicker) {
        skipOptionsArmed = false
        if (showSkipPicker) {
            delay(400L)
            skipOptionsArmed = true
        }
    }
    fun dismissSkipPicker() {
        showSkipPicker = false
    }

    // v1.0.82 玻璃：两组玻璃卡——核心 + 行为；去广告/后台播放移到
    // 记住进度之后（各行独立，顺序只影响版面）。
    // v1.0.84：设置子页面去框（用户 2026-12-11：播放器设置子页面不要
    // 轮廓）——两组改走 FramelessSettingsGroup（无框分组，只留文字、
    // 分隔线和留白），分组标签不动；主设置页三张卡不受影响。
    Column {
        GlassSettingsGroupLabel("核心")
        FramelessSettingsGroup {
            EventLevelFlatRow("播放器核心", engineModeLabel(playEngineMode), enteredAtMs) {
                AppSettings.setPlayEngineMode(nextCyclic(EngineMode.entries, playEngineMode))
            }
            GlassSettingsDivider()
            EventLevelFlatRow("解码", decodeModeLabel(playDecodeMode), enteredAtMs) {
                AppSettings.setPlayDecodeMode(nextCyclic(DecodeMode.entries, playDecodeMode))
            }
            GlassSettingsDivider()
            // v1.0.80：缓冲时间与 User-Agent 两行没有对应功能、点按只给一句提示，
            // 用户要求没有实际用途的功能全部移除，本版整行删掉，不留死代码。
            EventLevelFlatRow("默认倍速", playSpeedLabel(playSpeed), enteredAtMs) {
                AppSettings.setPlaySpeed(nextCyclic(SPEEDS, playSpeed))
            }
            GlassSettingsDivider()
            EventLevelFlatRow("默认画面比例", playAspect, enteredAtMs) {
                AppSettings.setPlayAspect(nextCyclic(ASPECTS, playAspect))
            }
            GlassSettingsDivider()
            // v1.0.85：点行只打开选择框，不直接改值；选了哪档才写哪档，
            // 取消/点外面不改。当前档打勾。
            SkipPickerRow(
                trail = if (playSkipSeconds == 0) "不跳过" else "${playSkipSeconds}秒",
                enteredAtMs = enteredAtMs,
                alreadyShowing = showSkipPicker,
            ) { showSkipPicker = true }
        }
        GlassSettingsGroupLabel("行为")
        FramelessSettingsGroup {
            EventLevelFlatRow("自动下一集", if (playAutoNext) "开" else "关", enteredAtMs) { AppSettings.setPlayAutoNext(!playAutoNext) }
            GlassSettingsDivider()
            // v1.0.77：自动换线路/换源开关（TVBoxOS AUTO_SWITCH_LINE 同款，默认开）——
            // 关了自动换线/换源都不走，手动换线不受影响。
            EventLevelFlatRow("自动换线路", if (playAutoSwitchLine) "开" else "关", enteredAtMs) { AppSettings.setPlayAutoSwitchLine(!playAutoSwitchLine) }
            GlassSettingsDivider()
            EventLevelFlatRow("记住进度", if (playRememberProgress) "开" else "关", enteredAtMs) { AppSettings.setPlayRememberProgress(!playRememberProgress) }
            GlassSettingsDivider()
            // v1.0.80：输出/预载/弹幕/字幕/翻译五行没有对应功能、点按只给一句提示，
            // 用户要求没有实际用途的功能全部移除，本版整行删掉，不留死代码。
            // 智能去广：咱们没有开关，去广告是 m3u8 分片净化（M3u8Purify），内置始终开启；
            // 行尾“开”是实话（FongMi 的 adblockText 也是开/关两态）。
            EventLevelFlatRow("去广告", "开", enteredAtMs) { showInfoToast(ctx, "去广告为内置分片净化，始终开启") }
            GlassSettingsDivider()
            // v1.0.81：后台播放三档可选（默认后台音频，不再默认画中画）——
            // 画中画：离开进小窗；后台音频：只留声音、不弹悬浮窗；关闭：离开
            // 就停。点按循环切档，PlayerScreen 的离开路径按选中档走。
            EventLevelFlatRow("后台播放", backgroundModeLabel(backgroundMode), enteredAtMs) {
                AppSettings.setBackgroundMode(nextCyclic(BackgroundMode.entries, backgroundMode))
            }
        }
    }
    if (showSkipPicker) {
        GlassAlertDialog(
            onDismissRequest = { dismissSkipPicker() },
            title = { Text("跳过片头片尾") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    listOf(0, 30, 60, 90, 120, 180, 300).forEach { sec ->
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = skipOptionsArmed) {
                                    AppSettings.setPlaySkipSeconds(sec)
                                    dismissSkipPicker()
                                }
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (sec == playSkipSeconds) "✓" else "",
                                modifier = Modifier.width(24.dp),
                            )
                            Text(if (sec == 0) "不跳过" else "${sec}秒")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { dismissSkipPicker() }) { Text("取消") }
            },
        )
    }
}

/** 外观细分页：主题 / 界面缩放（v1.0.18：动态取色已删）。
 * v1.0.37：液态玻璃开关已删（用户 2026-12-08 17:48 纠正：玻璃按
 * v1.0.34 静态磨砂，Haze 与开关一并去掉）。 */
@Composable
fun AppearanceSettings() {
    val themeMode by AppSettings.themeMode.collectAsState()
    val uiScale by AppSettings.uiScale.collectAsState()

    SubSectionTitle("主题")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
        listOf(ThemeMode.SYSTEM to "跟随系统", ThemeMode.LIGHT to "浅色", ThemeMode.DARK to "深色").forEach { (mode, label) ->
            // v1.0.82 玻璃：外观选项改玻璃 chip（FongMiChip），不再用 M3 FilterChip。
            FongMiChip(label, selected = themeMode == mode) { AppSettings.setThemeMode(mode) }
        }
    }
    SubSectionTitle("界面缩放")
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("100%" to 1f, "110%" to 1.1f, "120%" to 1.2f).forEach { (label, scale) ->
            // v1.0.82 玻璃：同上，M3 FilterChip → FongMiChip。
            FongMiChip(label, selected = uiScale == scale) { AppSettings.setUiScale(scale) }
        }
    }
}

/**
 * v1.0.106 模块管理（照 TVboxOSC/FongMi）：每插件一张卡——
 * 图标/名称/版本/状态/开关/检查更新，排版整洁、深浅统一。
 * 每插件单独检测、单独更新、单独生效：
 * - Node 卡：bundle md5 检查更新真做（下载校验重启生效）；
 * - 其余卡：按可配置模块源清单单独检查，模块 APK 下载后验
 *   SHA-256+包名+同签名再交系统安装器，脚本包落盘重启生效；
 * - 未配置模块源时如实提示，不做假按钮。
 */
@Composable
private fun ModuleCard(
    glyph: String,
    glyphColor: Color,
    name: String,
    versionText: String,
    statusText: String,
    checked: Boolean?,
    onCheckedChange: ((Boolean) -> Unit)?,
    checking: Boolean,
    onCheckUpdate: () -> Unit,
    onEditUpstream: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp)
            .glassSurface(RoundedCornerShape(GlassCardRadius))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp)
                    .background(glyphColor, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(glyph, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(
                    versionText,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                )
            }
            if (checked != null && onCheckedChange != null) {
                // v1.0.114：恢复每卡开关（此前空块把开关删没了）；
                // 关则真停用（JS/Py/Node/Thunder 各自 gate 已接）。
                Switch(checked = checked, onCheckedChange = onCheckedChange)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                statusText,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                modifier = Modifier.weight(1f),
            )
            if (onEditUpstream != null) {
                TextButton(onClick = onEditUpstream) { Text("编辑上游") }
            }
            TextButton(enabled = !checking, onClick = onCheckUpdate) {
                Text(if (checking) "检查中…" else "检查更新")
            }
        }
    }
}

@Composable
private fun ModuleManageCards(
    ctx: android.content.Context,
    scope: kotlinx.coroutines.CoroutineScope,
    jsEnabled: Boolean,
    onJsToggle: (Boolean) -> Unit,
) {
    val pyEnabled by AppSettings.pyEnabled.collectAsState()
    val nodeEnabled by AppSettings.nodeEnabled.collectAsState()
    val thunderEnabled by AppSettings.thunderEnabled.collectAsState()
    val upstreamUrls by AppSettings.upstreamUrls.collectAsState()
    var editingUpstream by remember { mutableStateOf<ModuleUpdate.ModuleDef?>(null) }
    var upstreamDraft by remember { mutableStateOf("") }
    val statusMap = remember { mutableStateMapOf<String, String>() }
    val checkingMap = remember { mutableStateMapOf<String, Boolean>() }
    var refreshTick by remember { mutableStateOf(0) }
    val bundleUrls = remember(refreshTick) {
        Repo.sources.mapNotNull { NodeConfig.decodeExt(it.ext)?.configUrl }.distinct()
    }

    fun runCheck(id: String, block: () -> String) {
        checkingMap[id] = true
        statusMap[id] = "检查更新中…"
        scope.launch(Dispatchers.IO) {
            val msg = try {
                block()
            } catch (e: Exception) {
                "检查更新失败：${e.message}"
            }
            withContext(Dispatchers.Main) {
                statusMap[id] = msg
                checkingMap[id] = false
                refreshTick++
            }
        }
    }

    val autoCheckOnEnter by AppSettings.moduleAutoCheck.collectAsState()
    LaunchedEffect(Unit) {
        if (autoCheckOnEnter) {
            ModuleUpdate.MODULES.filter { it.id != "jar" }.forEach { def ->
                if (def.id in listOf("quickjs", "python", "node", "thunder")) {
                    runCheck(def.id) { UpstreamUpdate.checkAndStage(ctx, def, AppSettings.upstreamUrls.value[def.id].orEmpty(), download = false) }
                }
            }
        }
    }
    SubSectionTitle("模块管理")
    val autoCheck by AppSettings.moduleAutoCheck.collectAsState()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("进入模块页自动检查上游", fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = autoCheck, onCheckedChange = { AppSettings.setModuleAutoCheck(it) })
    }

    val glyphs = mapOf(
        "quickjs" to ("JS" to Color(0xFFD9A400)),
        "python" to ("Py" to Color(0xFF3776AB)),
        "node" to ("N" to Color(0xFF3C873A)),
        "thunder" to ("TH" to Color(0xFF6C4BD8)),
    )
    ModuleUpdate.MODULES.forEach { def ->
        val installed = remember(def.id, refreshTick) {
            ModuleUpdate.installedVersion(ctx, def.packageName)
        }
        val staged = remember(def.id, refreshTick) { UpstreamUpdate.stagedVersion(ctx, def.id) }
        val versionText = when {
            staged != null -> "上游暂存 $staged · 内置 ${def.builtinVersion}"
            installed != null -> "模块版 ${installed.first} · 内置 ${def.builtinVersion}"
            def.id == "thunder" -> "内置 · 磁力边下边播"
            else -> "内置 ${def.builtinVersion}"
        }
        val defaultStatus = when (def.id) {
            "node" -> if (bundleUrls.isEmpty()) {
                "尚未导入猫爪 md5 源"
            } else {
                val info = NodeRuntime.bundleInfo(ctx, bundleUrls.first())
                "bundle ${info.md5.take(8).ifEmpty { "未下载" }}"
            }
            "thunder" -> "内置磁力引擎，边下边播"
            else -> "蜘蛛脚本随源自动更新"
        }
        val (glyph, color) = glyphs[def.id] ?: (def.id.take(2).uppercase() to Color.Gray)
        val (checked, onToggle) = when (def.id) {
            "quickjs" -> jsEnabled to onJsToggle
            "python" -> pyEnabled to { v: Boolean -> AppSettings.setPyEnabled(v) }
            "node" -> nodeEnabled to { v: Boolean ->
                AppSettings.setNodeEnabled(v)
                if (!v) NodeRuntime.stop(ctx)
            }
            "thunder" -> thunderEnabled to { v: Boolean -> AppSettings.setThunderEnabled(v) }
            else -> null to null
        }
        ModuleCard(
            glyph = glyph,
            glyphColor = color,
            name = def.name,
            versionText = versionText,
            statusText = statusMap[def.id] ?: defaultStatus,
            checked = checked,
            onCheckedChange = onToggle,
            checking = checkingMap[def.id] == true,
            onEditUpstream = if (UpstreamUpdate.defaultUpstreamUrl(def.id).isNotEmpty()) {
                {
                    editingUpstream = def
                    upstreamDraft = upstreamUrls[def.id]
                        ?: UpstreamUpdate.defaultUpstreamUrl(def.id)
                }
            } else null,
            onCheckUpdate = {
                runCheck(def.id) {
                    val parts = mutableListOf<String>()
                    if (def.id == "node" && bundleUrls.isNotEmpty()) {
                        parts += bundleUrls.map { url ->
                            when (NodeRuntime.checkUpdate(ctx, url)) {
                                NodeConfig.UpdateDecision.UP_TO_DATE -> "bundle 已是最新"
                                NodeConfig.UpdateDecision.UPDATE_AVAILABLE -> "bundle 已更新并重启生效"
                                NodeConfig.UpdateDecision.NO_LOCAL -> "bundle 已下载并生效"
                            }
                        }.distinct()
                    }
                    parts += UpstreamUpdate.checkAndStage(ctx, def, AppSettings.upstreamUrls.value[def.id].orEmpty())
                    parts.joinToString("；")
                }
            },
        )
    }
    editingUpstream?.let { def ->
        GlassAlertDialog(
            onDismissRequest = { editingUpstream = null },
            title = { Text("${def.name} 上游地址") },
            text = {
                Column {
                    TextField(
                        value = upstreamDraft,
                        onValueChange = { upstreamDraft = it },
                        singleLine = false,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                        ),
                    )
                    TextButton(onClick = {
                        AppSettings.setUpstreamUrl(def.id, "")
                        editingUpstream = null
                        statusMap[def.id] = "已恢复内置默认上游"
                    }) { Text("恢复默认") }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    AppSettings.setUpstreamUrl(def.id, upstreamDraft)
                    editingUpstream = null
                    runCheck(def.id) {
                        UpstreamUpdate.checkAndStage(
                            ctx, def, AppSettings.upstreamUrls.value[def.id].orEmpty(),
                        )
                    }
                }) { Text("保存并检查") }
            },
            dismissButton = {
                TextButton(onClick = { editingUpstream = null }) { Text("取消") }
            },
        )
    }
}

/** 扩展细分页：JS 扩展开关（开启前二次确认，风险说明保留）+ Guard 解密包导入。 */
@Composable
fun ExtensionsSettings() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val jsEnabled by AppSettings.jsEnabled.collectAsState()
    var jsConfirm by remember { mutableStateOf(false) }
    // v1.0.16 P0-3：JS 扩展确认弹窗——以前 jsConfirm 只置位、从不渲染弹窗，
    // 点开关等于什么都没发生，开关永远开不了。
    if (jsConfirm) {
        GlassAlertDialog(
            onDismissRequest = { jsConfirm = false },
            title = { Text("开启 JS 扩展？") },
            text = {
                Text("开启后，配置自带的 drpy 脚本会在 App 内运行、可联网，只开信任来源的配置；来源不可靠的配置请勿开启。")
            },
            confirmButton = {
                TextButton(onClick = {
                    AppSettings.setJsEnabled(true)
                    jsConfirm = false
                }) { Text("开启") }
            },
            dismissButton = {
                TextButton(onClick = { jsConfirm = false }) { Text("取消") }
            },
        )
    }

    // v1.0.106：每插件一张卡（图标/名称/版本/状态/开关/检查更新），
    // 单独检测、单独更新、单独生效。JS 开启仍走确认弹窗。
    ModuleManageCards(ctx, scope, jsEnabled) {
        if (it) jsConfirm = true else AppSettings.setJsEnabled(false)
    }

    // v1.0.71 S4：慢 DNS 竞速 DoH 开关（默认开；关了系统 DNS 慢时本次照付
    // 慢查询、只异步预热下一次，失败时才同步回退 DoH）。
    SubSectionTitle("网络")
    val dohRaceEnabled by AppSettings.dohRaceEnabled.collectAsState()
    SwitchRow("慢 DNS 并行查 DoH", dohRaceEnabled) { AppSettings.setDohRaceEnabled(it) }

    // v1.0.67：验证 Cookie 说明——某站撞上验证页时，App 用内置浏览器过
    // 验证、把 Cookie 只存本机（不上传、不分享），之后蜘蛛自动带上它重试。
    Text(
        "验证 Cookie：某站要求验证时，App 用内置浏览器过验证，Cookie 只存本机、不上传；Cookie 相当于凭证，不要分享给别人。",
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )

    // v1.0.22：Guard 解密包 App 内导入（以前只能手动拷进 filesDir/guard/）。
    // 导入即拷进 GuardDecryptHook.findPackage 认的那个目录与文件名，手动
    // 放置那条路不动。校验失败不覆盖旧包（见 GuardImport.install）。
    SubSectionTitle("Guard 解密包")
    var guardStatus by remember { mutableStateOf(GuardImport.status(ctx)) }
    var guardMsg by remember { mutableStateOf<String?>(null) }
    var guardMsgError by remember { mutableStateOf(false) }
    // v1.0.39：Guard 导入的操作提示同样 3 秒自动消失。
    LaunchedEffect(guardMsg) {
        if (guardMsg != null) {
            val msg = guardMsg
            delay(3000)
            if (guardMsg == msg) guardMsg = null
        }
    }
    var stagedJson by remember { mutableStateOf<ByteArray?>(null) }
    var stagedJar by remember { mutableStateOf<ByteArray?>(null) }
    var stagedJsonClass by remember { mutableStateOf<String?>(null) }
    var removeConfirm by remember { mutableStateOf(false) }

    fun refreshGuardStatus() {
        guardStatus = GuardImport.status(ctx)
    }

    /** 两个文件都选齐了就试导入（失败不覆盖旧包，暂存的文件留着、可只重选坏的那个）。 */
    fun tryInstallStaged() {
        val j = stagedJson ?: return
        val k = stagedJar ?: return
        scope.launch(Dispatchers.IO) {
            val (ok, msg) = GuardImport.install(ctx, j, k, emptyList())
            withContext(Dispatchers.Main) {
                guardMsg = msg
                guardMsgError = !ok
                if (ok) {
                    stagedJson = null
                    stagedJar = null
                    stagedJsonClass = null
                }
                refreshGuardStatus()
            }
        }
    }

    val zipPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val bytes = readUriBytesCapped(ctx, uri, 32L * 1024 * 1024)
            val (ok, msg) = if (bytes == null) {
                false to "打不开这个文件，或文件超过 32MB"
            } else {
                GuardImport.installZip(ctx, bytes)
            }
            withContext(Dispatchers.Main) {
                guardMsg = msg
                guardMsgError = !ok
                if (ok) {
                    stagedJson = null
                    stagedJar = null
                    stagedJsonClass = null
                }
                refreshGuardStatus()
            }
        }
    }
    val jsonPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val bytes = readUriBytesCapped(ctx, uri, 1L * 1024 * 1024)
            withContext(Dispatchers.Main) {
                if (bytes == null) {
                    guardMsg = "打不开这个文件，或文件超过 1MB"
                    guardMsgError = true
                } else {
                    val cls = parseDecryptorClass(bytes)
                    if (cls == null) {
                        guardMsg = "decryptor.json 解析失败，或里面没有 class"
                        guardMsgError = true
                    } else {
                        stagedJson = bytes
                        stagedJsonClass = cls
                        guardMsg = null
                        tryInstallStaged()
                    }
                }
            }
        }
    }
    val jarPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch(Dispatchers.IO) {
            val bytes = readUriBytesCapped(ctx, uri, 32L * 1024 * 1024)
            withContext(Dispatchers.Main) {
                if (bytes == null) {
                    guardMsg = "打不开这个文件，或文件超过 32MB"
                    guardMsgError = true
                } else {
                    stagedJar = bytes
                    guardMsg = null
                    tryInstallStaged()
                }
            }
        }
    }

    Text(
        if (guardStatus != null) "已导入：$guardStatus" else "未导入",
        fontSize = 14.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.padding(top = 4.dp),
    )
    Row(
        Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = { zipPicker.launch(arrayOf("application/zip")) }) {
            Text("导入解密包（zip）", fontSize = 14.sp)
        }
        if (guardStatus != null) {
            // v1.0.82 玻璃：描边钮改玻璃（弱玻璃底 + 玻璃描边），主按钮仍是强调色实心。
            OutlinedButton(
                onClick = { removeConfirm = true },
                colors = ButtonDefaults.outlinedButtonColors(containerColor = LocalGlass.current.bottom),
                border = BorderStroke(1.dp, LocalGlass.current.border),
            ) {
                Text("移除解密包", fontSize = 14.sp, color = MaterialTheme.colorScheme.error)
            }
        }
    }
    Row(
        Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = { jsonPicker.launch(arrayOf("application/json")) },
            colors = ButtonDefaults.outlinedButtonColors(containerColor = LocalGlass.current.bottom),
            border = BorderStroke(1.dp, LocalGlass.current.border),
        ) {
            Text("选 decryptor.json", fontSize = 13.sp)
        }
        OutlinedButton(
            onClick = { jarPicker.launch(arrayOf("application/java-archive", "application/zip")) },
            colors = ButtonDefaults.outlinedButtonColors(containerColor = LocalGlass.current.bottom),
            border = BorderStroke(1.dp, LocalGlass.current.border),
        ) {
            Text("选 decryptor.jar", fontSize = 13.sp)
        }
    }
    if (stagedJsonClass != null && stagedJar == null) {
        Text(
            "已选 decryptor.json（$stagedJsonClass）。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    if (stagedJar != null && stagedJson == null) {
        Text(
            "已选 decryptor.jar。",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    if (guardMsg != null) {
        Text(
            guardMsg!!, fontSize = 13.sp,
            color = if (guardMsgError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 6.dp),
        )
    }
    if (removeConfirm) {
        GlassAlertDialog(
            onDismissRequest = { removeConfirm = false },
            title = { Text("移除解密包？") },
            text = { Text("删除已导入的解密包，之后遇到 Guard 加密壳会恢复报“无法解密”。") },
            confirmButton = {
                TextButton(onClick = {
                    removeConfirm = false
                    scope.launch(Dispatchers.IO) {
                        val ok = GuardImport.remove(ctx)
                        withContext(Dispatchers.Main) {
                            guardMsg = if (ok) "已移除解密包" else "移除失败"
                            guardMsgError = !ok
                            refreshGuardStatus()
                        }
                    }
                }) { Text("移除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { removeConfirm = false }) { Text("取消") }
            },
        )
    }
}

/** 关于细分页：软件版本 / 闪退记录（摘要 + 清除）/ 使用声明（版本号从 BuildConfig 取，跟包走）。
 * v1.0.33：导出入口已移除——“导出日志”与“导出闪退记录”两个 MenuRow 及共用的
 * CreateDocument 启动器一起删除（用户 2026-12-08：“这个导出日志应该没用了吧”）；
 * 闪退记录的摘要显示与“清除闪退记录”保留（不依赖导出）。 */
@Composable
fun AboutSettings() {
    val ctx = LocalContext.current
    // v1.0.34：“暂无更新服务”的提示只留在这个页面的本地状态——以前
    // 点“软件版本”把它写进共享的 Repo.importedInfo，我的页底下也跟着
    // 冒出一行蓝字（用户 2026-12-08 真机反馈：“下方的暂无更新服务
    // 注释不要”）。现在点行只改本地 updateNote，关于页内显示，我的页
    // 不受影响；importedInfo 仍留给备份/还原/清除闪退记录的操作反馈。
    var updateNote by remember { mutableStateOf("") }
    // v1.0.39：本页的操作提示（importedInfo、点软件版本的 updateNote）
    // 3 秒自动消失，与我的页同款；只清当时那条，3 秒内换了新提示不误删。
    val aboutInfo = Repo.importedInfo.value
    LaunchedEffect(aboutInfo) {
        if (aboutInfo.isNotEmpty()) {
            delay(3000)
            if (Repo.importedInfo.value == aboutInfo) Repo.importedInfo.value = ""
        }
    }
    // v1.0.115 软件内更新：点版本行查 GitHub 最新 Release，有新版
    // 显示下载安装行；提示不再 3 秒消失（下载进度要看得见）。
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var pendingUpdate by remember { mutableStateOf<AppUpdate.Release?>(null) }
    var downloading by remember { mutableStateOf(false) }
    // v1.0.116：签名不一致不立即交安装器，先确认（需备份卸载）。
    var signerMismatchApk by remember { mutableStateOf<java.io.File?>(null) }
    MenuRow(
        "软件版本", null,
        trail = if (checking) "检查中…" else "v${BuildConfig.VERSION_NAME}",
    ) {
        if (checking || downloading) return@MenuRow
        checking = true
        updateNote = "正在检查更新…"
        scope.launch(Dispatchers.IO) {
            try {
                val rel = AppUpdate.checkLatest()
                withContext(Dispatchers.Main) {
                    checking = false
                    if (rel.hasUpdate) {
                        pendingUpdate = rel
                        updateNote = "发现新版 v${rel.version}（当前 v${BuildConfig.VERSION_NAME}）"
                    } else {
                        pendingUpdate = null
                        updateNote = "已是最新版本 v${BuildConfig.VERSION_NAME}"
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    checking = false
                    updateNote = "检查更新失败：${e.message ?: "网络异常"}"
                }
            }
        }
    }
    pendingUpdate?.let { rel ->
        MenuRow(
            if (downloading) "下载中…" else "下载并安装 v${rel.version}", null,
            trail = if (rel.apkSize > 0) "%.1f MB".format(rel.apkSize / 1048576.0) else null,
        ) {
            if (downloading) return@MenuRow
            downloading = true
            scope.launch(Dispatchers.IO) {
                try {
                    val (apk, sameSigner) = AppUpdate.download(ctx, rel) { pct ->
                        scope.launch(Dispatchers.Main) { updateNote = "下载中 $pct%" }
                    }
                    withContext(Dispatchers.Main) {
                        downloading = false
                        if (sameSigner) {
                            updateNote = "下载完成，打开安装器…"
                            AppUpdate.install(ctx, apk)
                        } else {
                            updateNote = "下载完成。注意：此包签名与当前不同，覆盖安装会被拒，需先备份源与收藏、卸载旧版再装。"
                            signerMismatchApk = apk
                        }
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        downloading = false
                        updateNote = "下载失败：${e.message ?: "网络异常"}"
                    }
                }
            }
        }
    }
    signerMismatchApk?.let { apk ->
        GlassAlertDialog(
            onDismissRequest = { signerMismatchApk = null },
            title = { Text("签名不一致") },
            text = { Text("此包签名与当前不同，覆盖安装会被系统拒绝。建议先备份源与收藏、卸载旧版后再装。仍要打开安装器吗？") },
            confirmButton = {
                TextButton(onClick = { signerMismatchApk = null; AppUpdate.install(ctx, apk) }) { Text("仍要安装") }
            },
            dismissButton = {
                TextButton(onClick = { signerMismatchApk = null }) { Text("取消") }
            },
        )
    }
    // v1.0.37：玻璃效果演示入口已删（用户 2026-12-08 17:48 纠正：
    // 玻璃按 v1.0.34 静态磨砂，演示页与 Haze 一并去掉）。
    // v1.0.27：上次闪退 / 播放异常退出的现场记录（CrashLog 存的
    // filesDir 文件）。有记录才显示：摘要 + 清除；没有记录
    // 不显示，不打扰。v1.0.33：导出入口已移除（见页头注释）。
    var crashRefresh by remember { mutableIntStateOf(0) }
    val crashText = remember(crashRefresh) { CrashLog.readLastCrash(ctx.filesDir) }
    val playMarker = remember(crashRefresh) { CrashLog.readPlayMarker(ctx.filesDir) }
    if (crashText != null || playMarker != null) {
        SubSectionTitle("闪退记录")
        playMarker?.let { m ->
            Text(
                "上次播放未正常退出：${m.title}（内核 ${m.engine}，${CrashLog.timeText(m.atMs)}）" +
                    (if (m.lastError.isNotEmpty()) "\n最后报错：${m.lastError}" else ""),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (crashText != null) {
            Text(
                "已记录上次闪退堆栈（${crashText.lineSequence().firstOrNull { it.startsWith("异常：") } ?: "见导出文件"}）。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.8f),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        MenuRow("清除闪退记录", null) {
            CrashLog.clearCrash(ctx.filesDir)
            CrashLog.markPlayCleanExit(ctx.filesDir)
            crashRefresh++
            Repo.importedInfo.value = "已清除闪退记录。"
        }
    }
    SubSectionTitle("使用声明")
    Text(
        "本 App 是开源空壳播放器，不内置任何影视资源、站点地址、订阅地址或账号；影片与直播均来自你自行导入的配置。请从合法渠道获取配置，遵守当地法律法规，勿用于侵权用途。",
        fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
        modifier = Modifier.padding(top = 4.dp),
    )
    if (Repo.importedInfo.value.isNotEmpty()) {
        Text(Repo.importedInfo.value, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
    }
    // v1.0.34：点“软件版本”的提示只显示在关于页内（本地状态，不进
    // 共享 importedInfo，见本页顶注释）。
    if (updateNote.isNotEmpty()) {
        Text(updateNote, color = MaterialTheme.colorScheme.primary, fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
    }
}


/** v1.0.82 玻璃：关于页的设置行（软件版本 / 清除闪退记录）——普通玻璃行：
 * 标题（+ 副标题）+ 行尾值 + ›，20dp 玻璃卡圆角；彩色图标块已删（那是
 * “我的”页冷灰底彩色图标块残留的另一种风格，MenuTint 随之一并删除，
 * 见 Theme.kt）；图标与 tint 参数随之去掉，调用点只剩标题/副标题/行尾值。
 * v1.0.84：去框——关于页是设置子页面，不要轮廓；行改无框（只留文字 +
 * 行尾值 + ›），调用点只有关于页两行。 */
@Composable
fun MenuRow(title: String, sub: String?, trail: String? = null, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            // v1.0.17：sub 只在极少数行保留（如旧版清除缓存的副标题已改走
            // 右侧 trail）；新收纳版的行一律不挂副标题注释，sub 传 null。
            if (!sub.isNullOrEmpty()) {
                Text(sub, fontSize = 12.sp, color = LocalGlass.current.sub)
            }
        }
        // v1.0.17：右侧数值（如实测缓存大小、历史/收藏条数），不占副标题行。
        if (!trail.isNullOrEmpty()) {
            Text(trail, fontSize = 13.sp, color = LocalGlass.current.sub)
            Spacer(Modifier.width(8.dp))
        }
        Text("›", fontSize = 22.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f))
    }
}

/** 导入汇总的一行人话（粘贴与地址两路共用）：按逐站状态计数，失败原因只列第一条，
 * 详情见导入结果页。v1.0.23：提到顶层，直播页“导入直播源”弹窗共用。 */
fun importReportText(report: ImportReport): String {
    val ok = report.sites.count { it.state == ImportSiteState.AVAILABLE }
    val js = report.sites.count { it.state == ImportSiteState.NEEDS_JS }
    val jar = report.sites.count { it.state == ImportSiteState.NEEDS_JAR }
    val no = report.sites.count { it.state == ImportSiteState.UNSUPPORTED }
    val groupsText = report.liveGroupNames.filter { it.isNotEmpty() }.distinct()
        .take(6).joinToString("、").let { if (it.isEmpty()) "" else "（$it）" }
    val head = when {
        report.sites.isNotEmpty() ->
            "已导入 ${report.sites.size} 个站点（可用 $ok 个 / 需要 JS $js 个 / 需要 jar $jar 个 / 不支持 $no 个）"
        // 直播列表直接解析出了频道数：说清进了多少频道、哪些分组；
        // v1.0.25：验活过滤跳过的不可播频道也说清，不让用户以为丢了。
        report.liveChannels > 0 -> "已导入 ${report.liveChannels} 个直播频道$groupsText" +
            if (report.liveSkipped > 0) "（已跳过 ${report.liveSkipped} 个不可播频道）" else ""
        report.lives > 0 -> "已导入 ${report.lives} 个直播组$groupsText"
        report.errors.isNotEmpty() -> "导入失败"
        else -> "没有导入任何内容"
    }
    val tail = buildString {
        // v1.0.89：去重结果说清——跳过几个重复、几个重名已保留。
        if (report.skippedDuplicates > 0) append("；跳过 ${report.skippedDuplicates} 个重复源")
        if (report.sameNameKept > 0) append("；${report.sameNameKept} 个重名源已保留")
        if (report.liveSkippedDuplicates > 0) append("；跳过 ${report.liveSkippedDuplicates} 个重复直播组")
        if (report.parses > 0) append(" · ${report.parses} 个解析接口")
        if (report.lives > 0 && report.sites.isNotEmpty()) append(" · ${report.lives} 个直播组$groupsText")
        if (report.errors.isNotEmpty()) append("；${report.errors.size} 个问题：${report.errors.first()}")
    }
    return head + tail
}

@OptIn(ExperimentalFoundationApi::class)
/** v1.0.31：可收纳分组的标题行——名字 + 个数 + 展开/收起箭头；个数与
 * 名字同行加粗，一眼看清；整行可点（上下 12dp 内边距保触摸高度）。 */
@Composable
private fun CollapsibleSectionHeader(
    title: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    trailing: (@Composable RowScope.() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().clickable { onToggle() }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "$title（$count 个）",
            fontWeight = FontWeight.Bold, fontSize = 16.sp,
            modifier = Modifier.weight(1f),
        )
        trailing?.invoke(this)
        Icon(
            if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
            if (expanded) "收起" else "展开",
            tint = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
        )
    }
}

/**
 * v1.0.64：源“测试”的 0 条文案（纯函数，可单测）。以前只看有没有抛错：
 * py 站分类是蜘蛛文件里写死的静态列表，列表拉回来 0 条也报“✓ 通”，误导人。
 * 现在列表 0 条不再报“✓ 通”——分类有、列表空报 ⚠（站可能没回数据）；
 * 分类与列表双空保持 ✗ 不通（与一键筛选的“✓ 通过 / ✗ 不通过”计数一致：
 * ⚠ 两边都不占，不会被误删）。
 */
internal fun formatMacTestResult(listSize: Int, total: Int): String {
    return if (listSize > 0) {
        "✓ 通：拉到 $listSize 条（共 $total 条）"
    } else {
        "⚠ 通但列表 0 条：第一页没有影片，站可能没回数据"
    }
}

internal fun formatSpiderTestResult(catCount: Int, listSize: Int): String {
    return when {
        listSize > 0 -> "✓ 通：蜘蛛出 $catCount 个分类、列表 $listSize 条"
        catCount > 0 -> "⚠ 通但列表 0 条：蜘蛛出 $catCount 个分类、列表 0 条，站可能没回数据"
        // v1.0.106：空分类空列表统一站暂不可用归类（保留 ✗ 不通计数口径）。
        else -> "✗ 不通：站暂不可用（蜘蛛没出分类、列表也是空的），稍后重试或换站"
    }
}

/**
 * v1.0.68 (3)：蜘蛛站“测试”用的分类 id（纯函数，可单测）——有分类就用
 * 第一个真实分类的 id（取第一个非空 id）；没有分类才回退空 tid。
 * 空 tid 有些蜘蛛拼不出合法地址（女优色库真机报 404，诊断显示请求了
 * http://tmx.nysk6.yachts/vodtype/.html）。MacCMS 与其他类型测试路径不动。
 */
internal fun firstTestTypeId(cats: List<MacCms.MacCategory>): String =
    cats.firstOrNull { it.id.isNotBlank() }?.id?.trim().orEmpty()

@Composable
/** 视频源导入与管理页。initialTab = 打开时落在哪个 tab（默认 JSON 配置；
 * 我的页“解析接口”行点进来传 "parses"）；openLive = 直播源行点进来，
 * “已添加的直播源”一节初始展开。
 * v1.0.39：section 把视频/直播/解析接口分成三板——video 只显示视频源
 * 一节，live 只显示直播源一节，parses 只显示解析接口一节，三板不再
 * 堆在同一页重合。 */
fun SourcesView(onPlayUrl: (String, String) -> Unit, initialTab: String = "json", openLive: Boolean = false, section: String = "video") {
    var tab by remember(initialTab) { mutableStateOf(initialTab) }
    var cfgUrl by remember { mutableStateOf("") }
    var cfgText by remember { mutableStateOf("") }
    var siteUrl by remember { mutableStateOf("") }
    // v1.0.18：名字输入框——填了就用它当源名，留空用识别到的名字
    // （检测在添加时才跑，所以填框时还不知道识别到的名字，没法预填）。
    var siteName by remember { mutableStateOf("") }
    var parseInput by remember { mutableStateOf("") }
    // v1.0.18：导入配置入口的同款名字输入框（单个添加时能改名）。
    var parseName by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }
    var resultError by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var parseBusy by remember { mutableStateOf(false) }
    var parseResult by remember { mutableStateOf<PageParser.ParseResult?>(null) }
    var confirmDelete by remember { mutableStateOf<VideoSource?>(null) }
    // v1.0.32 多选删除：视频源按 api、直播源按组名勾选；进入方式二选一——
    // 长按某行（复用现有长按删的手势，进多选并勾上该行）或标题行旁“多选”。
    // 多选时行点按 = 勾选/取消勾，不再进单行操作；收起分组即退出多选。
    var videoMultiSelect by remember { mutableStateOf(false) }
    val videoSelected = remember { mutableStateSetOf<String>() }
    var confirmDeleteVideoMulti by remember { mutableStateOf(false) }
    var liveMultiSelect by remember { mutableStateOf(false) }
    val liveSelected = remember { mutableStateSetOf<String>() }
    var confirmDeleteLiveMulti by remember { mutableStateOf(false) }
    // v1.0.31：两节可收纳——默认都收起（用户嫌全部展开太杂乱）；展开状态
    // 记 prefs，下次打开保持上次的样子。
    var videoSourcesExpanded by remember { mutableStateOf(Repo.isSourcesSectionExpanded("sources_video_expanded", false)) }
    var liveSourcesExpanded by remember { mutableStateOf(openLive || Repo.isSourcesSectionExpanded("sources_live_expanded", false)) }
    // v1.0.29 P2：删除单个直播源的二次确认（组名）。
    var confirmDeleteLiveGroup by remember { mutableStateOf<String?>(null) }
    // v1.0.18：改名对话框状态（列表行“改名”按钮打开）。
    var renameTarget by remember { mutableStateOf<VideoSource?>(null) }
    // v1.0.100：单源超时设置弹窗目标（源列表「超时」入口）。
    var timeoutTarget by remember { mutableStateOf<VideoSource?>(null) }
    var renameText by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf("") }
    val testStatus = remember { mutableStateMapOf<String, String>() }
    val scope = rememberCoroutineScope()


    fun setResult(msg: String, isError: Boolean = false) {
        result = msg
        resultError = isError
    }

    // v1.0.39：导入/添加的操作提示 3 秒自动消失——进行中的“正在…”
    // 不清（busy/parseBusy 时不启动计时），只清已完成的结果行；3 秒
    // 内换了新提示就以新提示为准。
    LaunchedEffect(result, busy, parseBusy) {
        if (result.isNotEmpty() && !busy && !parseBusy) {
            val msg = result
            delay(3000)
            if (result == msg && !busy && !parseBusy) setResult("")
        }
    }

    // v1.0.15 阶段 1：本地文件导入（GetContent 选文件，按内容识别格式）。
    val ctx = LocalContext.current
    // v1.0.42：粘贴不显示修（用户 2026-12-08 21:51 反馈：视频源页粘贴
    // JSON 只剩一个空白）——长按粘贴走输入法/系统粘贴菜单，在悬浮窗、
    // 分屏、部分输入法下可能贴不上还不报错；单行框贴进多行内容、尾巴
    // 是空白时看着也是空的。加“粘贴”按钮直接读剪贴板
    // （ClipboardManager.primaryClip），贴上就显示字数，空剪贴板明说；
    // 前后空白去掉（URL 与 JSON 前后空白都没意义）。
    val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    fun pasteInto(setText: (String) -> Unit) {
        val clip = clipboard?.primaryClip
        val text = if (clip != null && clip.itemCount > 0) {
            clip.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim().orEmpty()
        } else ""
        if (text.isEmpty()) setResult("剪贴板是空的，先复制内容再点粘贴", true)
        else {
            setText(text)
            setResult("已粘贴 ${text.length} 字", false)
        }
    }
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        setResult("正在读取文件…")
        scope.launch(Dispatchers.IO) {
            try {
                val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
                    ImportFormat.readLimitedBytes(input)
                        ?: throw RuntimeException("文件超过 16 MB 上限")
                } ?: throw RuntimeException("打不开这个文件")
                val name = uri.lastPathSegment?.substringAfterLast('/') ?: "导入文件"
                val report = Repo.importBytes(bytes, name)
                withContext(Dispatchers.Main) {
                    busy = false
                    setResult(importReportText(report), report.errors.isNotEmpty() && report.sites.isEmpty() && report.lives == 0)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    busy = false
                    setResult("读取失败：${friendlyFetchError(e)}", true)
                }
            }
        }
    }

    /** 逐条测源：MacCMS 拉一页列表，网站跑一次万能解析（不探测），
     * 蜘蛛站真调一次蜘蛛（出分类/出列表才算通）。v1.0.24：测试体抽成
     * testSourceOnce（单个“测试”与一键“筛选”共用同一套逻辑，不另写）。 */
    suspend fun testSourceOnce(s: VideoSource): String {
        return try {
            when (s.type) {
                "maccms", "json", "xml" -> {
                    val resp = MacCms.browse(s.api, "", 1, siteHeaders = macSiteHeaders(s))
                    formatMacTestResult(resp.list.size, resp.total)
                }
                "爬虫" -> {
                    // v1.0.12：蜘蛛站测试——真调一次蜘蛛（homeContent +
                    // categoryContent 第一页），出分类/出列表才算通；
                    // jar 加密壳/类找不到/init 报错直接报原因，不再走
                    // PageParser（csp_Xxx 不是网址，必失败）。
                    try {
                        val cats = Repo.spiderCategories(s)
                        // v1.0.68 (3)：用第一个真实分类的 id 调浏览，不再用空
                        // tid（空 tid 有些蜘蛛拼不出合法地址）；没有分类才
                        // 回退空 tid。
                        val page = Repo.spiderBrowse(s, firstTestTypeId(cats), 1)
                        val base = formatSpiderTestResult(cats.size, page.videos.size)
                        // v1.0.66：列表 0 条时把 py 蜘蛛最近一次取数记录附在后面
                        // （沿用 v1.0.63 的“--- 网络 ---”段格式），否则用户只看到
                        // 0 条、不知道蜘蛛实际拿回了什么。
                        if (page.videos.isEmpty()) {
                            val info = Repo.spiderFetchInfo.value
                            if (info.isNotBlank()) "$base\n--- 网络 ---\n$info" else base
                        } else {
                            base
                        }
                    } catch (e: Exception) {
                        "✗ 不通：${e.message}"
                    }
                }
                "网站" -> {
                    val pr = PageParser.parseUrl(s.api, doProbe = false)
                    if (pr.sources.isNotEmpty()) "✓ 通：页面里找到 ${pr.sources.size} 条播放地址"
                    else "✗ 不通：${pr.error.ifEmpty { "没找到可播放地址" }}"
                }
                else -> "该类型不支持测试"
            }
        } catch (e: Exception) {
            "✗ 不通：${friendlyFetchError(e)}"
        }
    }

    fun testSource(s: VideoSource) {
        // v1.0.112：手动测试强制重查 jar（清负缓存）。
        Repo.invalidateJarNegativeCache(s)
        testStatus[s.api] = "测试中…"
        scope.launch(Dispatchers.IO) {
            val msg = testSourceOnce(s)
            withContext(Dispatchers.Main) { testStatus[s.api] = msg }
        }
    }

    // v1.0.24 一键筛选：对全部视频源逐条跑同一套单个“测试”，列出通过/
    // 不通过；再给“删除未通过”按钮，二次确认后只删不通过的。逐条顺序跑
    // （不并行）：蜘蛛测试共用蜘蛛加载器状态，并行可能互相干扰；进度
    // 按条更新，跑完显示“通过 X 个，不通过 Y 个”。
    var filterRunning by remember { mutableStateOf(false) }
    var filterProgress by remember { mutableStateOf(0 to 0) }
    var confirmDeleteFailed by remember { mutableStateOf(false) }
    // v1.0.89：一键去重确认（点播 + 直播存量重复清理）。
    var confirmDedupe by remember { mutableStateOf(false) }
    fun runFilter() {
        val all = Repo.sources.toList()
        if (all.isEmpty() || filterRunning) return
        filterRunning = true
        filterProgress = 0 to all.size
        // 旧的单测结果先清掉，避免新旧混在一起。
        all.forEach { testStatus.remove(it.api) }
        scope.launch(Dispatchers.IO) {
            all.forEach { s ->
                val msg = testSourceOnce(s)
                withContext(Dispatchers.Main) {
                    testStatus[s.api] = msg
                    filterProgress = filterProgress.first + 1 to all.size
                }
            }
            withContext(Dispatchers.Main) { filterRunning = false }
        }
    }

    // v1.0.20：四个 tab 等宽排布，全部露出（旧的横滑 FilterChip 行在窄屏上
    // 第四个会被右边缘切掉一半）。
    // v1.0.39：三板分开——本板只露本板的入口。视频板：JSON 配置/视频
    // 网站/链接解析；直播板：只有 JSON 配置（直播列表就是从配置里导
    // 入的 M3U/TXT）；解析接口板：只有解析接口。
    val visibleTabs = when (section) {
        "live" -> listOf("json" to "JSON 配置")
        "parses" -> listOf("parses" to "解析接口")
        else -> listOf("json" to "JSON 配置", "site" to "视频网站", "parse" to "链接解析")
    }
    // v1.0.43 P2-11：tab 与 section 一致性校验——tab 是 remember(initialTab)，
    // 同 tab 下切 section 时不会重置；一旦传出 section="parses" +
    // initialTab="json" 这类错配，tab 会落在 visibleTabs 之外、内容分支
    // 显示错板甚至空白。safeTab 不在可见 tab 里就取本板首个 tab。
    val safeTab = tab.takeIf { t -> visibleTabs.any { it.first == t } } ?: visibleTabs.first().first
    Row(
        Modifier.fillMaxWidth().padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        visibleTabs.forEach { (key, label) ->
            val sel = safeTab == key
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                    // v1.0.82 玻璃：tab 选中态改强调色实心 + onPrimary 字（不再用
                    // 次容器色），未选中改弱玻璃底 + 玻璃描边（不再用透明底 + outline）。
                    .background(if (sel) MaterialTheme.colorScheme.primary else LocalGlass.current.bottom)
                    .border(1.dp, if (sel) Color.Transparent else LocalGlass.current.border, RoundedCornerShape(14.dp))
                    .clickable { tab = key }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label, fontSize = 13.sp,
                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1, softWrap = false,
                )
            }
        }
    }
    if (safeTab == "json") {
        TextField(
            value = cfgUrl, onValueChange = { cfgUrl = it },
            placeholder = { Text("配置/列表/压缩包地址 https://…") },
            singleLine = true, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        TextField(
            value = cfgText, onValueChange = { cfgText = it },
            placeholder = { Text("或直接粘贴内容：TVBox 配置 JSON / M3U / TXT 直播列表 / drpy 脚本") },
            minLines = 5, maxLines = 8, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (cfgText.isNotEmpty()) {
                Text("已输入 ${cfgText.length} 字", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { pasteInto { cfgText = it } }) { Text("粘贴") }
            TextButton(onClick = { cfgText = "" }) { Text("清空") }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    val t = cfgText.trim()
                    if (t.isEmpty()) {
                        setResult("请先粘贴配置或列表内容", true)
                        return@Button
                    }
                    busy = true
                    setResult("正在识别并导入…")
                    scope.launch(Dispatchers.IO) {
                        val report = Repo.importText(t)
                        withContext(Dispatchers.Main) {
                            busy = false
                            // v1.0.42：导成功就清空输入框，下次再贴不会跟旧内容混在一起。
                            if (report.errors.isEmpty() && (report.sites.isNotEmpty() || report.lives > 0)) cfgText = ""
                            setResult(importReportText(report), report.errors.isNotEmpty() && report.sites.isEmpty() && report.lives == 0)
                        }
                    }
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
            ) { Text("解析并导入") }
            OutlinedButton(
                enabled = !busy,
                // v1.0.82 玻璃：描边钮改玻璃（弱玻璃底 + 玻璃描边，与 Guard 页同款）。
                colors = ButtonDefaults.outlinedButtonColors(containerColor = LocalGlass.current.bottom),
                border = BorderStroke(1.dp, LocalGlass.current.border),
                onClick = {
                    val u = cfgUrl.trim()
                    if (u.isEmpty()) {
                        setResult("请先填写配置地址", true)
                        return@OutlinedButton
                    }
                    if (!u.startsWith("http://") && !u.startsWith("https://")) {
                        setResult("配置地址无效，请粘贴 http(s) 开头的网址", true)
                        return@OutlinedButton
                    }
                    // v1.0.15 阶段 1：拉取 + 按内容识别（JSON / M3U / TXT /
                    // ZIP / drpy），饭太硬这类地址对浏览器 UA 返回首页 HTML
                    // 时用 TVBox UA 重试、JPEG 图片配置取 FFD9 后的尾巴，
                    // 见 Repo.importFromUrl。
                    busy = true
                    setResult("正在拉取…")
                    scope.launch(Dispatchers.IO) {
                        val report = Repo.importFromUrl(u)
                        withContext(Dispatchers.Main) {
                            busy = false
                            // v1.0.42：导成功就清空地址框，下次再贴不会跟旧内容混在一起。
                            if (report.errors.isEmpty() && (report.sites.isNotEmpty() || report.lives > 0)) cfgUrl = ""
                            setResult(importReportText(report), report.errors.isNotEmpty() && report.sites.isEmpty() && report.lives == 0)
                        }
                    }
                },
            ) { Text(if (busy) "拉取中…" else "导入地址") }
            OutlinedButton(
                enabled = !busy,
                // v1.0.82 玻璃：描边钮改玻璃（弱玻璃底 + 玻璃描边，与 Guard 页同款）。
                colors = ButtonDefaults.outlinedButtonColors(containerColor = LocalGlass.current.bottom),
                border = BorderStroke(1.dp, LocalGlass.current.border),
                onClick = { filePicker.launch("*/*") },
            ) { Text("选择本地文件") }
        }
    } else if (safeTab == "site") {
        TextField(
            value = siteUrl, onValueChange = { siteUrl = it },
            placeholder = { Text("粘贴视频网站地址 https://…") },
            singleLine = true, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (siteUrl.isNotEmpty()) {
                Text("已输入 ${siteUrl.length} 字", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { pasteInto { siteUrl = it } }) { Text("粘贴") }
            TextButton(onClick = { siteUrl = "" }) { Text("清空") }
        }
        Spacer(Modifier.height(8.dp))
        TextField(
            value = siteName, onValueChange = { siteName = it },
            placeholder = { Text("名字（可选，留空用识别到的名字）") },
            singleLine = true, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !busy,
            onClick = {
                val u = siteUrl.trim()
                if (u.isEmpty()) {
                    setResult("请先粘贴视频网站地址", true)
                    return@Button
                }
                // 真抓页面 + 万能解析，不再是 v1.0.0 的只校验前缀就存
                busy = true
                parseResult = null
                setResult("正在抓取页面…")
                scope.launch(Dispatchers.IO) {
                    val probe = Repo.probeAndAddSiteUrl(u, siteName)
                    if (probe.kind == "maccms" || probe.kind == "json") {
                        // v1.0.11：采集站 / TVBox 配置已经加完了——api 基地址是
                        // 接口不是网页，不用再跑万能解析。以前这里照跑，JSON 地址
                        // 解析失败会多一行红字报错，明明站已加成功。
                        withContext(Dispatchers.Main) {
                            busy = false
                            setResult(probe.message, probe.kind == "none")
                        }
                        return@launch
                    }
                    val pr = try {
                        PageParser.parseUrl(u)
                    } catch (e: Exception) {
                        PageParser.ParseResult(false, error = "解析失败：${friendlyFetchError(e)}")
                    }
                    withContext(Dispatchers.Main) {
                        busy = false
                        parseResult = pr
                        if (pr.sources.isNotEmpty()) {
                            val prefix = if (probe.kind == "none") "加站失败（${probe.message}），但该页解析到"
                            else "${probe.message}；找到"
                            setResult("$prefix ${pr.sources.size} 条播放地址（已验证 ${pr.sources.count { it.verified }} 条），点下面可直接播放")
                        } else if (probe.kind == "网站") {
                            setResult("${probe.message}；首页没找到可直接播的地址（片库浏览仍可用）")
                        } else {
                            setResult(probe.message, true)
                        }
                    }
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
        ) { Text(if (busy) "抓取中…" else "添加视频网站") }
        parseResult?.let { ParseResultView(it, onPlayUrl) }
    } else if (safeTab == "parse") {
        TextField(
            value = parseInput, onValueChange = { parseInput = it },
            placeholder = { Text("粘贴视频站地址 / 视频页 / 播放器页 / m3u8 / mp4 直链") },
            singleLine = true, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (parseInput.isNotEmpty()) {
                Text("已输入 ${parseInput.length} 字", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f))
            }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { pasteInto { parseInput = it } }) { Text("粘贴") }
            TextButton(onClick = { parseInput = "" }) { Text("清空") }
        }
        Spacer(Modifier.height(8.dp))
        TextField(
            value = parseName, onValueChange = { parseName = it },
            placeholder = { Text("名字（可选，留空用识别到的名字；只对单个网站链接生效）") },
            singleLine = true, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
        Button(
            enabled = !parseBusy,
            onClick = {
                val u = parseInput.trim()
                if (u.isEmpty()) {
                    setResult("请先粘贴网址", true)
                    return@Button
                }
                parseBusy = true
                parseResult = null
                setResult("正在识别…")
                scope.launch(Dispatchers.IO) {
                    // v1.0.11：第 6 点——这个入口以前只解析单个视频，粘贴站地址
                    // 没用。现在先识别整个站（SiteDetect），是站就加站（带分类、
                    // 可在片库浏览）；不是站（直链/普通视频页）才回落单视频解析，
                    // 那条能力保留，不砍。
                    val detected = SiteDetect.detect(u)
                    when (detected) {
                        is SiteDetectOutcome.MacCmsSite,
                        is SiteDetectOutcome.GenericSite,
                        is SiteDetectOutcome.NodeConfigUrl,
                        is SiteDetectOutcome.ConfigJson -> {
                            // v1.0.27 闪退修：addDetectedSite 改 sources/
                            // liveGroups 快照状态，回主线程跑（本协程在 IO）。
                            val probe = withContext(Repo.uiDispatcher) { Repo.addDetectedSite(detected, parseName) }
                            withContext(Dispatchers.Main) {
                                parseBusy = false
                                setResult(probe.message, probe.kind == "none")
                            }
                        }
                        else -> {
                            val pr = try {
                                PageParser.parseUrl(u)
                            } catch (e: Exception) {
                                PageParser.ParseResult(false, error = "解析失败：${friendlyFetchError(e)}")
                            }
                            withContext(Dispatchers.Main) {
                                parseBusy = false
                                parseResult = pr
                                if (pr.sources.isNotEmpty()) {
                                    setResult("找到 ${pr.sources.size} 条播放地址（已验证 ${pr.sources.count { it.verified }} 条），点下面可直接播放")
                                } else {
                                    val reason = (detected as? SiteDetectOutcome.NotASite)?.reason
                                    val err = pr.error.ifEmpty { "没找到可播放地址" }
                                    setResult(if (reason != null) "$reason；单视频解析：$err" else err, true)
                                }
                            }
                        }
                    }
                }
            },
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
        ) { Text(if (parseBusy) "识别中…" else "识别并添加") }
        parseResult?.let { ParseResultView(it, onPlayUrl) }
    } else if (safeTab == "parses") {
        ParsesView()
    }
    if (result.isNotEmpty()) {
        Text(
            result,
            color = if (resultError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            fontSize = 13.sp, modifier = Modifier.padding(vertical = 8.dp),
        )
    }
    // v1.0.15 阶段 1：导入结果页（逐站状态 + 启用/停用/删除）。
    Repo.lastImportReport.value?.let { report ->
        ImportResultView(report) { src -> confirmDelete = src }
    }
    Spacer(Modifier.height(10.dp))
    // v1.0.39：三板分开——视频板只显示视频源一节（直播板/解析接口板不显示它）。
    if (section != "live" && section != "parses") {
    CollapsibleSectionHeader(
        "已添加的视频源", Repo.sources.size, videoSourcesExpanded,
        onToggle = {
            videoSourcesExpanded = !videoSourcesExpanded
            Repo.setSourcesSectionExpanded("sources_video_expanded", videoSourcesExpanded)
            if (!videoSourcesExpanded) {
                videoMultiSelect = false
                videoSelected.clear()
            }
        },
        trailing = {
            // v1.0.32 多选入口（标题行旁）——与长按行进入是同一模式的
            // 两个入口；多选时这里变“取消”，点按退出并清空勾选。
            TextButton(onClick = {
                if (videoMultiSelect) {
                    videoMultiSelect = false
                    videoSelected.clear()
                } else {
                    videoSourcesExpanded = true
                    Repo.setSourcesSectionExpanded("sources_video_expanded", true)
                    videoMultiSelect = true
                }
            }) {
                Text(if (videoMultiSelect) "取消" else "多选", fontSize = 13.sp)
            }
        },
    )
    if (videoSourcesExpanded) {
        // v1.0.32 多选操作栏：已选数 + 删除（二次确认）+ 取消（只退
        // 出多选、不删任何东西）。
        if (videoMultiSelect) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "已选 ${videoSelected.size} 个",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { if (videoSelected.isNotEmpty()) confirmDeleteVideoMulti = true },
                    enabled = videoSelected.isNotEmpty(),
                ) { Text("删除", fontSize = 13.sp, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = {
                    videoMultiSelect = false
                    videoSelected.clear()
                }) { Text("取消", fontSize = 13.sp) }
            }
        }
        // v1.0.9 第 6 点：片库显示源并进视频源——点每行左侧圆圈单选，选中态
        // 橙色对勾 + “片库显示源”角标；选完立即生效并持久化，重启不丢。
        // v1.0.24 一键筛选：对全部视频源跑一遍单个“测试”，列出通过/不通过；
        // 跑完给“删除未通过”按钮，二次确认后只删不通过的，通过的保留。
        val filterDone = !filterRunning && filterProgress.second > 0 && filterProgress.first >= filterProgress.second
        val failedSources = Repo.sources.filter { testStatus[it.api]?.startsWith("✗") == true }
        val passedCount = Repo.sources.count { testStatus[it.api]?.startsWith("✓") == true }
        Row(
            Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // v1.0.112 工具栏 B：一行小按钮，无残字挤压。
            Button(
                onClick = { runFilter() },
                enabled = !filterRunning && Repo.sources.isNotEmpty(),
                modifier = Modifier.height(36.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            ) {
                Text(if (filterRunning) "筛选中…" else "筛选", fontSize = 12.sp, maxLines = 1, softWrap = false)
            }
            // v1.0.89：一键去重——清理同址重复源（点播 + 直播），
            // 重名不同址不删；点开先看预览计数再确认。
            Button(
                onClick = { confirmDedupe = true },
                enabled = Repo.sources.isNotEmpty() || Repo.liveGroups.isNotEmpty(),
                modifier = Modifier.height(36.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            ) {
                Text("去重", fontSize = 12.sp, maxLines = 1, softWrap = false)
            }
            if (filterRunning) {
                Text(
                    "${filterProgress.first}/${filterProgress.second}",
                    fontSize = 12.sp, maxLines = 1, softWrap = false,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                )
            } else if (filterDone) {
                Text(
                    "${passedCount}通/${failedSources.size}不通",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (failedSources.isNotEmpty()) {
                    Button(
                        onClick = { confirmDeleteFailed = true },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.height(36.dp).wrapContentWidth(),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                    ) {
                        Icon(Icons.Filled.Delete, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        // v1.0.32：与“筛选”同高 40dp、文字单行不换行——红按钮
                        // 之前因“删除未通过（58）”换行变高，两按钮对不齐。
                        // v1.0.74 (2)：括号里的数字与旁边文案“通过 X 个，
                        // 不通过 N 个”重复，且 80 个源时整行超宽、按钮被截
                        // 成“删除未通过（”，悬空一个左括号（用户 2026-12-10
                        // 20:06 真机报，通过 45 个、不通过 28 个）；文案
                        // 只留“删除未通过”，数字仍在旁边文案里。
                        Text("删未通过", fontSize = 12.sp, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
        if (Repo.sources.isEmpty()) {
            Text(
                "暂无视频源。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        Repo.sources.forEach { s ->
            val isVideoChecked = videoMultiSelect && s.api in videoSelected
            Column(
                Modifier.fillMaxWidth().padding(vertical = 8.dp)
                    .combinedClickable(
                        onClick = {
                            // v1.0.32 多选时行点按 = 勾选/取消勾；平时点按
                            // 本来就没有动作（选片库显示源只走左侧圆圈）。
                            if (videoMultiSelect) {
                                if (s.api in videoSelected) videoSelected.remove(s.api) else videoSelected.add(s.api)
                            }
                        },
                        onLongClick = {
                            // v1.0.32：长按进入多选并勾上这一行（以前长按
                            // 直接弹单删确认；单删改走行内垃圾桶，不丢入口）。
                            if (!videoMultiSelect) {
                                videoMultiSelect = true
                                videoSelected.add(s.api)
                            }
                        },
                    ),
            ) {
                // v1.0.20：三行布局——第一行圆圈 + 源名（横排、超长省略），
                // 第二行地址，第三行操作左对齐单行（v1.0.21：固定间距、
                // 全部项目同一行，删除不许单独掉行）。
                // 旧布局把圆圈、源名、徽标、类型、停用/测试/改名/删除全挤在
                // 同一行，源名只剩窄缝、逐字竖排（用户截图“暴风影音”竖着排）。
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val isDisplay = s.api == Repo.displaySource()?.api
                    // v1.0.32：多选时圆圈改勾选态（勾上 = 选中删除），点圆圈
                    // 不再切显示源（整行点按就是勾选）；平时圆圈仍是单选
                    // 片库显示源（橙色对勾 + “片库显示源”角标）。
                    val circleFilled = if (videoMultiSelect) isVideoChecked else isDisplay
                    // v1.0.12 性能 P8：单选圆圈点击区 20dp → 48dp（触摸目标），
                    // 外面 48dp 可点，里面 20dp 只画圆圈。
                    Box(
                        Modifier.size(48.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .clickable(enabled = !videoMultiSelect) { Repo.setDisplaySource(s.api) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.size(20.dp).clip(RoundedCornerShape(10.dp))
                                .background(if (circleFilled) MaterialTheme.colorScheme.primary else Color.Transparent)
                                .border(
                                    width = 1.dp,
                                    color = if (circleFilled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f),
                                    shape = RoundedCornerShape(10.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (circleFilled) Text("✓", color = MaterialTheme.colorScheme.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        s.name + if (s.enabled) "" else "（已停用）",
                        fontSize = 16.sp,
                        fontWeight = if (isDisplay) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                Text(
                    // v1.0.89：源地址显示脱敏，带账密时不把密码亮在列表上。
                    CrashLog.sanitizeUrlForLog(s.api), fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 58.dp),
                )
                // v1.0.21：meta 行改左对齐单行（固定 8dp 间距），全部项目
                // （片库显示源 / 类型 / 停用·启用 / 测试 / 改名 / 删除）
                // 排在同一行内，删除图标不许单独掉行。旧的 FlowRow +
                // TextButton：按钮自带 12dp 横向内边距、每项都很宽，行一满
                // 就把删除挤到下一行，各项还像两端拉开一样散（用户追加点：
                // “爬虫”和“停用”隔得那么远，根本不在一条线上对齐）。
                // 现在用紧凑的可点文字（纵向 10dp 内边距保触摸高度）代替
                // TextButton，不换行、不拉开。
                // v1.0.32：多选时藏起单行操作（停用/测试/改名/删除）——
                // 它们都是针对单个源的，多选只留勾选 + 顶部批量删除。
                if (!videoMultiSelect) Row(
                    Modifier.fillMaxWidth().padding(start = 58.dp, top = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val isDisplay = s.api == Repo.displaySource()?.api
                    if (isDisplay) {
                        Text("片库显示源", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    }
                    Text(s.type, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    Text(
                        if (s.enabled) "停用" else "启用", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { Repo.setSourceEnabled(s.api, !s.enabled) }.padding(vertical = 10.dp),
                    )
                    Text(
                        "测试", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable { testSource(s) }.padding(vertical = 10.dp),
                    )
                    Text(
                        "改名", fontSize = 12.sp, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clickable {
                            renameTarget = s
                            renameText = s.name
                            renameError = ""
                        }.padding(vertical = 10.dp),
                    )
                    // v1.0.100：单源超时可改（默认 15 秒、5–60 秒，
                    // 见 Repo.setSourceTimeout）；显示当前生效秒数。
                    Text(
                        "超时${MacCms.playTimeoutSeconds(s.timeout)}秒",
                        fontSize = 12.sp, color = MaterialTheme.colorScheme.primary, maxLines = 1,
                        modifier = Modifier.clickable { timeoutTarget = s }
                            .padding(vertical = 10.dp),
                    )
                    IconButton(onClick = { confirmDelete = s }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Filled.Delete, "删除视频源", tint = MaterialTheme.colorScheme.error)
                    }
                }
                // v1.0.18：列表不再 dump 全部分类（看着乱）；只显示一行解析状态。
                // 解析成功就是“解析成功”四个字；失败照旧红字 + 原因（比如蜘蛛
                // jar 下载 404）。分类数据本身保留（s.cats 不动，首页分类、片库
                // 照常用），只不展开显示。
                if (s.type == "爬虫") {
                    val st = Repo.spiderStatus[s.key]
                    Text(
                        when {
                            st == null -> "蜘蛛：尚未检测（点“测试”或打开首页会检测）"
                            st is SpiderJarLoader.JarStatus.Loaded || st is SpiderJarLoader.JarStatus.Ok -> "解析成功"
                            else -> "蜘蛛：${SpiderJarLoader.statusText(st)}"
                        },
                        fontSize = 12.sp,
                        color = when {
                            st == null -> LocalAppColors.current.warning
                            st is SpiderJarLoader.JarStatus.Loaded || st is SpiderJarLoader.JarStatus.Ok -> LocalAppColors.current.success
                            else -> MaterialTheme.colorScheme.error
                        },
                    )
                } else {
                    Text("解析成功", fontSize = 12.sp, color = LocalAppColors.current.success)
                }
                testStatus[s.api]?.let {
                    Text(it, fontSize = 12.sp, color = if (it.startsWith("✓")) LocalAppColors.current.success else MaterialTheme.colorScheme.error)
                }
                Box(
                    Modifier.fillMaxWidth().padding(top = 8.dp).height(0.5.dp)
                        .background(LocalGlass.current.border),
                )
            }
        }
    }
    }
    // v1.0.39：三板分开——直播板只显示直播源一节（视频板/解析接口板不显示它）。
    if (section != "video" && section != "parses") {
    // v1.0.29 P2：直播源列表（以前没有单独删某个直播源的入口，只能“清除全部”）。
    Spacer(Modifier.height(16.dp))
    CollapsibleSectionHeader(
        "已添加的直播源", Repo.liveGroups.size, liveSourcesExpanded,
        onToggle = {
            liveSourcesExpanded = !liveSourcesExpanded
            Repo.setSourcesSectionExpanded("sources_live_expanded", liveSourcesExpanded)
            if (!liveSourcesExpanded) {
                liveMultiSelect = false
                liveSelected.clear()
            }
        },
        trailing = {
            // v1.0.32 多选入口（标题行旁，与视频源节同款）。
            TextButton(onClick = {
                if (liveMultiSelect) {
                    liveMultiSelect = false
                    liveSelected.clear()
                } else {
                    liveSourcesExpanded = true
                    Repo.setSourcesSectionExpanded("sources_live_expanded", true)
                    liveMultiSelect = true
                }
            }) {
                Text(if (liveMultiSelect) "取消" else "多选", fontSize = 13.sp)
            }
        },
    )
    if (liveSourcesExpanded) {
        // v1.0.32 多选操作栏（与视频源节同款）。
        if (liveMultiSelect) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "已选 ${liveSelected.size} 个",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = { if (liveSelected.isNotEmpty()) confirmDeleteLiveMulti = true },
                    enabled = liveSelected.isNotEmpty(),
                ) { Text("删除", fontSize = 13.sp, color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = {
                    liveMultiSelect = false
                    liveSelected.clear()
                }) { Text("取消", fontSize = 13.sp) }
            }
        }
        // v1.0.89：直播板同样给一键去重入口（清理同址重复直播组，
        // 与视频源共用同一确认框与逻辑）。
        if (Repo.liveGroups.isNotEmpty()) {
            Button(
                onClick = { confirmDedupe = true },
                modifier = Modifier.height(40.dp).padding(top = 4.dp),
            ) {
                Text("一键去重", fontSize = 14.sp, maxLines = 1)
            }
        }
        if (Repo.liveGroups.isEmpty()) {
            Text(
                "暂无直播源。",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            Repo.liveGroups.forEach { g ->
                val isLiveChecked = liveMultiSelect && g.name in liveSelected
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp)
                        .combinedClickable(
                            onClick = {
                                // v1.0.32 多选时行点按 = 勾选/取消勾（按组删）。
                                if (liveMultiSelect) {
                                    if (g.name in liveSelected) liveSelected.remove(g.name) else liveSelected.add(g.name)
                                }
                            },
                            onLongClick = {
                                // v1.0.32：长按进入多选并勾上该组（与视频源节同款）。
                                if (!liveMultiSelect) {
                                    liveMultiSelect = true
                                    liveSelected.add(g.name)
                                }
                            },
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (liveMultiSelect) {
                        Box(
                            Modifier.size(48.dp).clip(RoundedCornerShape(24.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                Modifier.size(20.dp).clip(RoundedCornerShape(10.dp))
                                    .background(if (isLiveChecked) MaterialTheme.colorScheme.primary else Color.Transparent)
                                    .border(
                                        width = 1.dp,
                                        color = if (isLiveChecked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground.copy(alpha = 0.4f),
                                        shape = RoundedCornerShape(10.dp),
                                    ),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (isLiveChecked) Text("✓", color = MaterialTheme.colorScheme.onPrimary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(g.name, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "${g.channels.size} 个频道",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                        )
                    }
                    if (!liveMultiSelect) {
                        IconButton(onClick = { confirmDeleteLiveGroup = g.name }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Filled.Delete, "删除直播源", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                Box(
                    Modifier.fillMaxWidth().padding(top = 8.dp).height(0.5.dp)
                        .background(LocalGlass.current.border),
                )
            }
    }
    }
    }
    renameTarget?.let { s ->
        GlassAlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("给视频源改名") },
            text = {
                Column {
                    TextField(
                        value = renameText,
                        onValueChange = { renameText = it; renameError = "" },
                        singleLine = true,
                        placeholder = { Text("名字") },
                        colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (renameError.isNotEmpty()) {
                        Text(renameError, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = renameText.trim()
                    when {
                        name.isEmpty() -> renameError = "名字不能为空"
                        Repo.sources.any { it.api != s.api && it.name == name } -> renameError = "已有同名视频源，换个名字"
                        Repo.renameSource(s.api, name) -> {
                            setResult("已改名「$name」")
                            renameTarget = null
                        }
                        else -> renameError = "改名失败，请重试"
                    }
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text("取消") }
            },
        )
    }
    // v1.0.100：单源超时选择（默认/5/10/15/20/30/45/60 秒）。
    timeoutTarget?.let { s ->
        val current = MacCms.playTimeoutSeconds(s.timeout)
        GlassAlertDialog(
            onDismissRequest = { timeoutTarget = null },
            title = { Text("源超时") },
            text = {
                Column {
                    Text(
                        "「${s.name}」取播放地址与解析的超时，默认 15 秒，可改 5–60 秒。慢源可调大，死源想快点换线可调小。",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f),
                    )
                    listOf(0, 5, 10, 15, 20, 30, 45, 60).forEach { sec ->
                        val label = if (sec == 0) "默认（15秒）" else "${sec}秒"
                        val selected = if (sec == 0) s.timeout <= 0 else current == sec && s.timeout > 0
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable {
                                    val eff = Repo.setSourceTimeout(s.api, sec)
                                    if (eff > 0) setResult("「${s.name}」超时已设为 ${eff} 秒")
                                    timeoutTarget = null
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label, fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f),
                            )
                            if (selected) Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { timeoutTarget = null }) { Text("取消") }
            },
        )
    }
    confirmDelete?.let { s ->
        GlassAlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("删除视频源") },
            text = { Text("确定删除「${s.name}」吗？删除后需要重新添加。") },
            confirmButton = {
                TextButton(onClick = {
                    Repo.removeSource(s)
                    // v1.0.43 P1-15：单删同样清掉旧的筛选测试结果——以前只有
                    // 批量删除与删除未通过清 testStatus，单删不清除；删掉一个
                    // 测出“✗ 不通”的源、再加回同地址的源，行内直接显示上次
                    // 的旧失败文案，直到手动再点“测试”。
                    testStatus.remove(s.api)
                    setResult("已删除「${s.name}」")
                    confirmDelete = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text("取消") }
            },
        )
    }
    // v1.0.29 P2：删除单个直播源（二次确认）。
    confirmDeleteLiveGroup?.let { name ->
        GlassAlertDialog(
            onDismissRequest = { confirmDeleteLiveGroup = null },
            title = { Text("删除直播源") },
            text = { Text("确定删除直播源「$name」吗？该组全部频道一起删除，删除后需要重新导入。") },
            confirmButton = {
                TextButton(onClick = {
                    Repo.removeLiveGroup(name)
                    setResult("已删除直播源「$name」")
                    confirmDeleteLiveGroup = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteLiveGroup = null }) { Text("取消") }
            },
        )
    }
    // v1.0.32：多选删除视频源——二次确认，确认后批量删、一次写盘；
    // 删完清空筛选进度（汇总行消失）与勾选、退出多选；取消只关弹窗。
    if (confirmDeleteVideoMulti) {
        val targets = Repo.sources.filter { it.api in videoSelected }
        GlassAlertDialog(
            onDismissRequest = { confirmDeleteVideoMulti = false },
            title = { Text("删除视频源") },
            text = { Text(Repo.multiDeleteConfirmText("视频源", targets.map { it.name })) },
            confirmButton = {
                TextButton(onClick = {
                    val count = targets.size
                    Repo.removeSources(targets)
                    targets.forEach { testStatus.remove(it.api) }
                    filterProgress = 0 to 0
                    videoSelected.clear()
                    videoMultiSelect = false
                    confirmDeleteVideoMulti = false
                    setResult("已删除 $count 个视频源")
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteVideoMulti = false }) { Text("取消") }
            },
        )
    }
    // v1.0.32：多选删除直播源——二次确认，按组删（组内频道一起删），
    // 确认后批量删、一次写盘；取消只关弹窗。
    if (confirmDeleteLiveMulti) {
        val names = liveSelected.toList().sorted()
        GlassAlertDialog(
            onDismissRequest = { confirmDeleteLiveMulti = false },
            title = { Text("删除直播源") },
            text = { Text(Repo.multiDeleteConfirmText("直播源", names)) },
            confirmButton = {
                TextButton(onClick = {
                    val count = names.size
                    Repo.removeLiveGroups(names)
                    liveSelected.clear()
                    liveMultiSelect = false
                    confirmDeleteLiveMulti = false
                    setResult("已删除 $count 个直播源")
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteLiveMulti = false }) { Text("取消") }
            },
        )
    }
    // v1.0.24：删除未通过——二次确认，只删筛选不通过的，通过的保留；
    // 删完清空筛选进度（汇总行消失），删掉的源若是片库显示源，
    // displaySource() 会自动回退到第一个已启用的源。
    // v1.0.89：一键去重确认——先报预览计数，同名不同址明说不删。
    if (confirmDedupe) {
        val preview = Repo.previewDedupe()
        val total = preview.videoDuplicates + preview.liveDuplicates
        GlassAlertDialog(
            onDismissRequest = { confirmDedupe = false },
            title = { Text("一键去重") },
            text = {
                Text(
                    if (total == 0) {
                        "没有同址重复的源，不用清理。" +
                            if (preview.sameNameKept > 0) {
                                "\n有 ${preview.sameNameKept} 个源重名但地址不同，已保留（不自动删）。"
                            } else ""
                    } else {
                        "将清理 ${preview.videoDuplicates} 个重复视频源、${preview.liveDuplicates} 个重复直播组" +
                            "（地址相同只留一个，优先保留启用的）。" +
                            if (preview.sameNameKept > 0) {
                                "\n有 ${preview.sameNameKept} 个源重名但地址不同，不会自动删。"
                            } else ""
                    },
                )
            },
            confirmButton = {
                if (total > 0) {
                    TextButton(onClick = {
                        val r = Repo.dedupeExistingSources()
                        confirmDedupe = false
                        setResult(
                            "去重完成：清理 ${r.videoRemoved} 个重复视频源、${r.liveRemoved} 个重复直播组" +
                                if (r.sameNameKept > 0) "；${r.sameNameKept} 个重名源已保留" else "",
                        )
                    }) { Text("清理") }
                } else {
                    TextButton(onClick = { confirmDedupe = false }) { Text("知道了") }
                }
            },
            dismissButton = {
                if (total > 0) {
                    TextButton(onClick = { confirmDedupe = false }) { Text("取消") }
                }
            },
        )
    }
    if (confirmDeleteFailed) {
        val failed = Repo.sources.filter { testStatus[it.api]?.startsWith("✗") == true }
        GlassAlertDialog(
            onDismissRequest = { confirmDeleteFailed = false },
            title = { Text("删除未通过的视频源") },
            text = {
                Text(
                    "确定删除以下 ${failed.size} 个未通过筛选的视频源吗？通过的保留，不会误删。\n\n" +
                        failed.take(10).joinToString("\n") { "· ${it.name}" } +
                        if (failed.size > 10) "\n等 ${failed.size} 个" else "",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val count = failed.size
                    Repo.removeSources(failed)
                    failed.forEach { testStatus.remove(it.api) }
                    filterProgress = 0 to 0
                    confirmDeleteFailed = false
                    setResult("已删除 $count 个未通过的视频源")
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteFailed = false }) { Text("取消") }
            },
        )
    }
}

/** v1.0.15 阶段 1：导入结果页——逐站状态（可用 / 需要 JS / 需要 jar / 不支持）
 * + 原因，每站可启用/停用/删除（删除走调用方的确认框）。 */
@Composable
fun ImportResultView(report: ImportReport, onDelete: (VideoSource) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("导入结果", fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { Repo.lastImportReport.value = null }) { Text("关闭", fontSize = 12.sp) }
        }
        report.errors.forEach { e ->
            Text(e, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        }
        report.sites.forEach { r ->
            val src = Repo.sources.firstOrNull { it.api == r.api }
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(r.name, fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    val (label, color) = when (r.state) {
                        ImportSiteState.AVAILABLE -> "可用" to LocalAppColors.current.success
                        ImportSiteState.NEEDS_JS -> "需要 JS" to LocalAppColors.current.warning
                        ImportSiteState.NEEDS_JAR -> "需要 jar" to LocalAppColors.current.warning
                        ImportSiteState.UNSUPPORTED -> "不支持" to MaterialTheme.colorScheme.error
                    }
                    Text(label, fontSize = 12.sp, color = color, fontWeight = FontWeight.Bold)
                }
                Text(CrashLog.sanitizeUrlForLog(r.api), fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                if (r.reason.isNotEmpty()) {
                    Text(r.reason, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f))
                }
                if (src != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { Repo.setSourceEnabled(src.api, !src.enabled) }) {
                            Text(if (src.enabled) "停用" else "启用", fontSize = 12.sp)
                        }
                        TextButton(onClick = { onDelete(src) }) {
                            Text("删除", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
        if (report.sites.isEmpty() && report.errors.isEmpty()) {
            Text("没有导入任何站点", fontSize = 13.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
        }
    }
}

/** 把网络异常翻译成人话（超时 / 404 / 域名解析失败 / 连接失败）
 * v1.0.24：证书类与重定向类也翻译——不再把证书 sha1/DN/subjectAltNames
 * 原样 dump 给用户；“已试过 http”只在报错里真写了这句时才说（配置导入
 * 那路默认不降级 http，不能谎称试过）。
 * v1.0.31：超时文案的秒数按调用方传的真实超时写（timeoutSeconds）——
 * 以前写死“10秒”，直播拉取实际是 30 秒（fetchConfigBytes 单次连接/
 * 读取 30 秒、总时限 30 秒，v1.0.28 已放宽），截图里的超时行就是这么
 * 错报的；不传时沿用旧的“10秒”（配置导入 fetchImportBytes 单次超时
 * 本来就是 10 秒，那路是对的）。 */
fun friendlyFetchError(e: Exception, timeoutSeconds: Int? = null): String {
    val msg = e.message ?: ""
    return when {
        e is SocketTimeoutException || msg.contains("timeout", ignoreCase = true) ->
            if (timeoutSeconds != null) "网络超时（${timeoutSeconds}秒），请检查网络"
            else "网络超时（10秒），请检查网络"
        e is UnknownHostException -> "域名解析失败，请检查网络/DNS"
        e is ConnectException -> "连接失败，请检查网络"
        MacCms.isHostnameMismatch(e) || msg.contains("证书与域名不符") ->
            if (msg.contains("已试过 http")) "证书与域名不符（服务器证书不是这个域名的），已试过 http 仍失败"
            else "证书与域名不符（服务器证书不是这个域名的）"
        msg.contains("重定向超过") -> "重定向次数过多，地址可能有问题"
        msg.contains("重定向无地址") -> "重定向失败（服务器没给新地址）"
        msg.contains("HTTP 404") -> "HTTP 404，地址不存在"
        msg.startsWith("HTTP ") -> "请求失败：$msg"
        msg.contains("Unable to resolve host") -> "域名解析失败，请检查网络/DNS"
        else -> msg.ifEmpty { e.toString() }
    }
}

/** 万能解析结果列表：每条可点开直接播 */
@Composable
fun ParseResultView(pr: PageParser.ParseResult, onPlayUrl: (String, String) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Text(
            "解析结果：${pr.title.ifEmpty { "未知标题" }}",
            fontWeight = FontWeight.Bold, fontSize = 15.sp,
        )
        if (pr.error.isNotEmpty()) {
            Text(pr.error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (pr.hint.isNotEmpty()) {
            Text(pr.hint, fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
        }
        pr.sources.forEach { s ->
            Row(
                Modifier.fillMaxWidth().clickable { onPlayUrl(pr.title.ifEmpty { "解析视频" }, s.url) }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (s.verified) "✓ " else "○ ",
                    color = if (s.verified) LocalAppColors.current.success else MaterialTheme.colorScheme.primary,
                    fontSize = 14.sp,
                )
                Column(Modifier.weight(1f)) {
                    Text(maskUrlForDisplay(s.url), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val label = buildString {
                        append(s.via)
                        append(" · ")
                        append(s.type.uppercase())
                        s.variants.firstOrNull()?.let { append(" · 最高 ").append(it.label) }
                        if (s.note.isNotEmpty()) append(" · ").append(s.note)
                    }
                    Text(label, fontSize = 11.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
                }
                Text("播放 ›", color = MaterialTheme.colorScheme.primary, fontSize = 13.sp)
            }
        }
        if (pr.episodes.isNotEmpty()) {
            Text("选集 ${pr.episodes.size} 集", fontSize = 12.sp, color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f))
        }
    }
}

/**
 * v1.0.6 解析接口管理（TVBox parses 兜底）：
 * 非直链播不了时，App 按顺序把“接口地址 + 待解析 URL”拼出来请求，
 * 接口返回直链后再验主列表再播；接口不可用也要报出是哪一个、为什么。
 * 默认是空的——公开解析接口存活按周算，内置写死的就是写死链，不编造
 * 具体接口域名。用户自己加可用地址，或用“JSON 配置”导入 TVBox 配置
 * （parses 数组会存进来）。
 */
@Composable
fun ParsesView() {
    var parseName by remember { mutableStateOf("") }
    var parseUrl by remember { mutableStateOf("") }
    var parseMsg by remember { mutableStateOf("") }
    var parseMsgError by remember { mutableStateOf(false) }
    // v1.0.43 P2-15：parseMsg 与视频源 result / 扩展 guardMsg 同款 3 秒
    // 自动清除——以前添加成功后提示一直挂在页上，旧提示与新状态混在一起。
    LaunchedEffect(parseMsg) {
        if (parseMsg.isNotEmpty()) {
            val msg = parseMsg
            delay(3000)
            if (parseMsg == msg) parseMsg = ""
        }
    }
    Spacer(Modifier.height(10.dp))
    TextField(
        value = parseName, onValueChange = { parseName = it },
        placeholder = { Text("接口名字（可空，如“解析1”）") },
        singleLine = true, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    TextField(
        value = parseUrl, onValueChange = { parseUrl = it },
        placeholder = { Text("解析接口地址 https://…/?url=") },
        singleLine = true, colors = videoTextFieldColors(),
                        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(8.dp))
    Button(
        onClick = {
            if (Repo.addParse(parseName, parseUrl)) {
                parseMsg = "已添加解析接口「${parseName.trim().ifEmpty { maskUrlForDisplay(parseUrl.trim()) }}」"
                parseMsgError = false
                parseName = ""
                parseUrl = ""
            } else {
                parseMsg = "地址无效（须为 http(s) 开头）或已存在"
                parseMsgError = true
            }
        },
        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
    ) { Text("添加解析接口") }
    if (parseMsg.isNotEmpty()) {
        Text(
            parseMsg,
            color = if (parseMsgError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
        )
    }
    Spacer(Modifier.height(10.dp))
    Text(
        "已添加的解析接口（${Repo.parses.size} 个）",
        fontWeight = FontWeight.Bold, fontSize = 16.sp,
    )
    if (Repo.parses.isEmpty()) {
        Text(
            "暂无解析接口。",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
            modifier = Modifier.padding(top = 8.dp),
        )
    }
    Repo.parses.forEach { ep ->
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(ep.name, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(
                    maskUrlForDisplay(ep.url), fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.6f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { Repo.removeParse(ep) }, modifier = Modifier.size(36.dp)) {
                Icon(Icons.Filled.Delete, "删除解析接口", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}
