package com.ayu.video

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * v1.0.70 (4)：内嵌播放器共享玻璃控件——点播竖屏内嵌与直播小窗共用
 * 同一套实现（同一文件、同一画法、同一尺寸），不再各写一套。
 *
 * 画法：静态磨砂玻璃（Glass.kt 的 glassSurface：纵向渐变上亮下透 +
 * 细描边，elevation 保持 0，不用 Haze、不用实时模糊）+ 深色图标/
 * 文字（MaterialTheme.colorScheme.onSurface，与详情页头图三个小玻璃
 * 圆钮同一口径）。顶栏/底栏的黑渐变罩（scrim）照旧，按钮与进度条都
 * 坐在渐变上；自动隐藏仍走 EmbeddedPlayer.kt 的
 * shouldAutoHideInlineControls（播放中 3 秒无操作隐藏，暂停/面板
 * 打开/锁定时一直显示），两处不另写计时逻辑。
 *
 * 底行布局（预览）：点播——下一集、倍速、选集、“更多”靠左，全屏靠右；
 * 直播——上一台、下一台、“更多”靠左，全屏靠右；其余入口（画面比例/
 * 字幕/投屏/线路/画中画）收进“更多”的磨砂玻璃竖排小卡（复用
 * PlayerScreen.kt 已有的选项面板容器，不另起卡片画法）；播放/暂停
 * 只留中央一个大玻璃钮，不再进底行。
 */

/** v1.0.70 (4)：内嵌控制层小玻璃圆钮（取代 v1.0.46 的 EmbeddedIconBtn
 * 深色半透明圆底）——40dp 热区、24dp 图标，玻璃底 + 深色图标；面板
 * 打开时对应按钮加亮（selected）。点播与直播内嵌顶栏/底栏共用。 */
@Composable
fun GlassIconBtn(icon: ImageVector, desc: String, selected: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp)
            .glassSurface(CircleShape)
            .clickable { onClick() }
            .semantics { contentDescription = desc; role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, desc, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
    }
}

/** v1.0.70 (4)：内嵌顶栏标题（纯函数，可单测）——直播用频道名（空时回退
 * 片名）；电影（集数 ≤ 1）只剩片名；连续剧照旧“片名 第 X 集”。 */
fun embeddedTopTitle(title: String, curEp: Int, isLive: Boolean, liveName: String, isMovie: Boolean): String =
    when {
        isLive -> liveName.ifEmpty { title }
        isMovie -> title
        else -> "$title 第${curEp}集"
    }

/** v1.0.70 (4)：是否按“电影”处理（纯函数，可单测）——集数 ≤ 1 即电影，
 * 与 v1.0.69 单集不画选集卡同一口径（Screens.kt 选集卡守卫 epNames.size > 1）。 */
fun isMovieEpisodeCount(epCount: Int): Boolean = epCount <= 1

/** v1.0.70 (4)：底行“下一集”钮是否显示（纯函数，可单测）——连续剧才有，
 * 电影一并隐藏（与选集钮同规则；最后一集仍显示，点按是旧的空操作守卫）。 */
fun shouldShowNextEpisodeButton(episodes: Int): Boolean = episodes > 1

/** v1.0.70 (4)：底行“选集”钮是否显示（纯函数，可单测）——连续剧才有，
 * 电影一并隐藏。 */
fun shouldShowEpisodesButton(episodes: Int): Boolean = episodes > 1

/**
 * v1.0.70 (4)：播放器下方片名信息行（纯函数，可单测）——只在内嵌播放中
 * 显示（未播放的详情页头图已有标题/副标题，不重复）。
 * 电影：“年份 · 类型 · 片长”，缺项省略（年份 ≤ 0 不写；片长在播放器
 * 读出总时长前未知时不写，读出后由 onDurationKnown 回填再显示）；
 * 连续剧：“正在播第 X 集 · 更新状态”（状态为空时只剩前半句）。
 * 全部缺项时返回空串，调用方不画这一行。
 */
fun playingTitleInfoLine(v: Video, epCount: Int, curEp: Int, durMs: Long): String {
    if (!isMovieEpisodeCount(epCount)) {
        val parts = mutableListOf("正在播第${curEp}集")
        if (v.status.isNotBlank()) parts += v.status
        return parts.joinToString(" · ")
    }
    val parts = mutableListOf<String>()
    if (v.year > 0) parts += v.year.toString()
    if (v.type.isNotBlank()) parts += v.type
    if (durMs > 0L) parts += fmt(durMs)
    return parts.joinToString(" · ")
}
