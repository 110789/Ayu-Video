package com.ayu.video

/** v1.0.122 KSU 轮廓：排版与操作不变，只换表面语言——浅色 #F7F7F7 灰底 + 纯白卡、无卡片描边、黑标题/灰副字、蓝色强调与原蓝色胶囊底栏；深色纯黑底 + #1F1F22 卡、无描边、白标题/灰副字。播放器与压在视频上的浮层不变。 */

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * v1.0.82 液态玻璃（用户 2026-12-11 10:39“整个 UI 全是一种风格，不许
 * 几种风格缝合”、10:52 批准玻璃预览；v1.0.20 的冷灰板 #F2F3F7 + 白卡 +
 * 强调 #007AFF 已下线，v1.0.19 淡雅板更早下线）：
 * 整页蓝紫纵向渐变底 + 三团光晕；卡片/顶栏/底栏/弹窗/选集面板全部半透明
 * 磨砂玻璃（浅色白 52% / 深色白 10%，1px 细边框，阴影一律 0）；强调色
 * 浅 #2F6BFF / 深 #8AB4F8；选中态是强调色实心 pill + 白字（chips）或
 * 强调色 14%/16% 底 + 强调色字（列表选中）；“我的”页 iOS 式淡彩图标块
 * 已随关于页玻璃化删除；底部导航是悬浮玻璃胶囊。
 * 不要动态取色（v1.0.18 已删）。
 *
 * 全 App 颜色只在这里定义（固定色板是唯一的十六进制颜色出处；其余文件
 * 一律走 MaterialTheme.colorScheme / LocalAppColors / LocalGlass，
 * 不许再写 Color(0x…)）。
 *
 * 色板（对比度见 ThemeContrastTest；半透明层按实际叠放顺序合成到不透明
 * 底上再算，见测试文件头注释）：
 * - 浅色：整页底纯白（v1.0.83：用户不要彩色背景；以前是蓝紫渐变
 *   #CFE1FF→#DDD2FF→#EEDCFF→#F7E9FF，LightGradientStops 随之删除）；
 *   卡片白 52% #85FFFFFF；描边改浅灰 rgba(60,60,67,0.12)——白底上白
 *   65% 描边看不见，卡片没轮廓；文字 #1C2440、次要文字
 *   #4D5878；强调色 #2F6BFF；选中态强调色 14% 底 + 强调色字（按 3:1 验收，
 *   见下）。
 * - 深色（跟系统）：整页底中性深色 #121212（v1.0.84：用户说暗色模式
 *   不对——不要彩色渐变、不要紫蓝光晕；以前是蓝紫渐变
 *   #0D1440→#1A1250→#2A1160→#33135F + 三团光晕，DarkBackground
 *   取 #121212 作合成底，DarkGradientStops 只留给海报占位用）；
 *   卡片白 10% #1AFFFFFF（深色磨砂）；文字 #EEF1FF、次要文字
 *   #A9B2D8；强调色 #8AB4F8；选中态强调色 16% 底 + 强调色字。
 * - 视频玻璃（压在视频/海报上的浮层）：底 rgba(14,16,34,.42) + 白 22%
 *   描边 + 白字（VideoGlassFill，预览 .vglass）。
 * - 海报角标：视频玻璃底 + 白 22% 描边 + 白字
 *   （PosterBadgeBackground = VideoGlassFill，预览 .poster .remark）。
 *   不用实心蓝。
 * - 语义色成功/警告/错误沿用现有值（小范围提示用；浅色成功已加深到
 *   #0F6239，保证在新渐变底上过 4.5:1）。
 * M3 槽位映射：background=渐变底合成基准、surface=玻璃卡（半透明）、
 * surfaceVariant=弱玻璃、onBackground/onSurface=文字、
 * onSurfaceVariant=次要文字、primary=强调色、
 * secondaryContainer=选中态浅底（带 alpha，合成到卡片上再算对比度）、
 * onSecondaryContainer=选中态强调色字、outline=玻璃描边。
 *
 * 诚实说明（对比度）：选中态“强调色字 / 强调色浅底”只按 WCAG 大字/
 * 非文字 3:1 验收（浅色实测约 3.2:1，深色约 4.5:1），不假装 4.5:1；
 * 正文/次要文字仍按 4.5:1（实测均 ≥5.0，见 ThemeContrastTest）。
 */

/**
 * v1.0.82 液态玻璃（用户 2026-12-11 10:39“整个 UI 全是一种风格，不许
 * 几种风格缝合”、10:52 批准玻璃预览）：全 App 换成唯一一套玻璃语言，
 * 视觉稿 artifact 液态玻璃预览 quan-neng-ying-shi-ye-tai-bo-li-ui-yu-lan。
 * - 整页蓝紫纵向渐变底（浅 #CFE1FF→#DDD2FF→#EEDCFF→#F7E9FF、
 *   深 #0D1440→#1A1250→#2A1160→#33135F）+ 三团光晕（蓝/紫/粉径向渐变，
 *   静态画一次，不逐帧采样）。
 * - 卡片/顶栏/底栏/弹窗/选集面板全部半透明磨砂玻璃：浅色白 52%、
 *   深色白 10%，1px 细边框（浅白 65% / 深白 18%），阴影一律 0。
 *   Compose 没有 backdrop-filter，磨砂质感就是这层半透明填充 +
 *   细描边 + 底下的渐变与光晕透出来（Glass.kt 的 glassSurface()，
 *   上亮 68%→下透 34% 的纵向渐变，平均透明度与预览的 52% 平齐，
 *   保留 v1.0.25 的液态高光做法；弹窗窗口另有 DialogBlurEffect
 *   真模糊，Android 12+ 合成器做）。
 * - 强调色：浅 #2F6BFF、深 #8AB4F8（白字其上浅色实测 4.50:1，
 *   沿旧例按 3:1 验收并写明实测值，见 ThemeContrastTest）。
 * - 播放器与直播压在视频上的深色玻璃：rgba(14,16,34,0.42)，
 *   两套主题同一值；黄色操作行只出现在播放器操作行（浅 #F5C400 /
 *   深 #FFE14D）；直播红色 LIVE 标记是状态标识，实心 #D32F2F，例外保留。
 * - 旧 v1.0.20 冷灰板（底 #F2F3F7、卡片纯白、强调 #007AFF）与
 *   FongMi 扁平（纯白卡、4dp 圆角、#FFEB3B 黄）全部下线；
 *   “我的”页淡彩图标块（MenuTint）随 v1.0.82 关于页玻璃化一并删除
 *   （常量与对比度测试同步删；路由不动，见 MainActivity 注释）。
 * - 固定色板仍是唯一的十六进制出处；其余文件一律走
 *   MaterialTheme.colorScheme / LocalAppColors / LocalGlass /
 *   LocalFongMi，不许再写 Color(0x…)。
 */

// ---------- 固定色板（唯一的十六进制出处） ----------
/** 光晕三团（预览 orb，径向渐变至透明，静态画一次）：蓝/紫/粉。 */
val DarkBackground = Color(0xFF000000)
val DarkCard = Color(0xFF1F1F22)
val DarkOverlay = Color(0xFF2A2A2E)
val DarkText = Color(0xFFFFFFFF)
val DarkSecondaryText = Color(0xFFA7A7AD)
val DarkPrimary = Color(0xFF8AB4F8)
val DarkOnPrimary = Color(0xFF0D1440)

val LightBackground = Color(0xFFF7F7F7)
val LightCard = Color(0xFFFFFFFF)
val LightOverlay = Color(0xFFEFEFF2)
val LightText = Color(0xFF111111)
val LightSecondaryText = Color(0xFF66666C)
val LightPrimary = Color(0xFF2F6BFF)
val LightOnPrimary = Color(0xFFFFFFFF)

/** 选中态文字：浅色强调色 #2F6BFF（在强调色浅底上按 3:1 验收，
 * 见 ThemeContrastTest）；深色浅蓝 #8AB4F8。 */
val LightSelectedText = Color(0xFF2F6BFF)
val DarkSelectedText = Color(0xFF8AB4F8)
/** 选中态底：强调色浅底（浅 rgba(47,107,255,0.14) / 深 rgba(138,180,248,0.16)）。 */
val LightSelectedBg = Color(0xFFE3ECFF)
val DarkSelectedBg = Color(0xFF26344D)

/** 成功 / 警告语义色（M3 没有这两个槽位，深浅两套，对比度见 ThemeContrastTest，均 ≥4.5:1）。
 * v1.0.82：浅色成功色加深到 #0F6239——旧 #157347 在新蓝紫渐变底上
 * 只有约 4.1:1，过不了 4.5:1。 */
val SuccessLight = Color(0xFF0F6239)
val SuccessDark = Color(0xFF4ADE80)
val WarningLight = Color(0xFF7A4A00)
val WarningDark = Color(0xFFF5B544)

/** 错误色：M3 默认 error（浅 #B3261E / 深 #F2B8B5），对比度 ≥4.5:1。 */
val ErrorLight = Color(0xFFB3261E)
val ErrorDark = Color(0xFFF2B8B5)

/** 海报角标：中性半透明底 rgba(30,30,34,.62) + 白字，不用实心蓝。 */
/** 海报角标底（v1.0.82：改视频玻璃，预览 .poster .remark；getter 形式——
 * VideoGlassFill 在文件后面定义，普通 val 初始化顺序会取到空值）。 */
val PosterBadgeBackground: Color get() = VideoGlassFill

// v1.0.82 玻璃：淡彩图标块（MenuTint / TintColors / menuTintColors）已删——
// 关于页的 MenuRow 不再画彩色图标块（那是“我的”页冷灰底彩色图标块残留的
// 另一种风格）；ThemeContrastTest 里的 menuTintContrast 同步删除。

/**
 * 玻璃（液态玻璃唯一一套，预览 --glass / --glass-strong / --glass-weak /
 * --glass-border；静态磨砂，不是实时采样）：卡片/导航/控制层一律半透明
 * 填充盖在渐变底上、细描边、圆角 20dp（弹窗 24dp、小 chip/按钮 pill）、
 * elevation 0 无阴影；不要在滚动页面或整屏上挂实时模糊（Compose 里不要加
 * RenderEffect 大面积模糊）。Compose 没有背景模糊 API，磨砂质感就
 * 是这层半透明填充 + 细描边 + 底下的渐变与光晕透出来，不做实时采样。
 * v1.0.82 按预览重定值：玻璃不再是旧的 91%→75% 白（那是 v1.0.25
 * 的值，盖在新渐变底上太实、光晕透不出来）；glassSurface() 纵向渐变
 * 上亮 68%（strong）→下透 34%（weak），平均与预览的 52% 平齐，
 * 保留液态高光做法；导航与卡片同款玻璃，不再另给导航 85%/88% 的实底。
 * 真模糊只在弹窗窗口上（GlassAlertDialog 里 DialogBlurEffect，
 * Android 12+ 系统窗口背景模糊，合成器做，不占主线程）。
 * 玻璃色只在这里定义，其余文件不许再写十六进制。
 * v1.0.82 玻璃色值（预览令牌）：浅色 glass 白 52% / strong 68% /
 * weak 34% / 边框白 65%；深色 glass 白 10% / strong 16% /
 * weak 7% / 边框白 18%。
 */
val LightGlassCard = Color(0xFFFFFFFF)
val DarkGlassCard = Color(0xFF1F1F22)
/** 导航玻璃填充：与卡片同款玻璃（预览 .bottomnav 用 --glass；旧的
 * 浅色 85% 白 / 深色 88% #222228 实底已删）。 */
val LightGlassNav = Color(0xFFFFFFFF)
val DarkGlassNav = Color(0xFF1F1F22)
/** 导航描边：与玻璃边框同款（浅灰 rgba(60,60,67,0.12) / 深白 18%；
 * v1.0.83：浅色改浅灰——白底上白 65% 描边看不见，卡片没轮廓）。 */
val LightNavBorder = Color.Transparent
val DarkNavBorder = Color.Transparent
/** 玻璃渐变：浅色上亮 68% → 下透 34%；深色上亮 16% → 下透 7%。 */
val LightGlassTop = Color(0xFFFFFFFF)
val LightGlassBottom = Color(0xFFFFFFFF)
val DarkGlassTop = Color(0xFF1F1F22)
val DarkGlassBottom = Color(0xFF1F1F22)
/** 玻璃边框（v1.0.83：浅色改浅灰 rgba(60,60,67,0.12)，与 LightNavBorder
 * 同款——白底上白 65% 描边看不见；深色仍白 18%）。 */
val LightGlassBorder = Color.Transparent
val DarkGlassBorder = Color.Transparent
/** 非播放器弹窗轻透底（v1.0.85：用户要求可以透一点、不要太透）——
 * 浅白 90% / 深 #1C1C1E 90%，带一点磨砂感但字仍清晰；播放器内
 * 弹窗/面板不走这组色，保持原样。 */
val TranslucentDialogLight = Color(0xFFFFFFFF)
val TranslucentDialogDark = Color(0xFF1F1F22)
/** 玻璃内次要文字（预览 --glass-sub）：浅 rgba(28,36,64,0.62) /
 * 深 rgba(226,232,255,0.66)。 */
val LightGlassSub = Color(0xFF66666C)
val DarkGlassSub = Color(0xFFA7A7AD)
/** 播放器与直播压在视频上的深色玻璃（预览 --vglass，两套主题同一值）：
 * rgba(14,16,34,0.42)，边框白 22%，文字白，次要白 78%。 */
val VideoGlassFill = Color(0x6B0E1022)
val VideoGlassBorder = Color(0x38FFFFFF)
val VideoGlassSub = Color(0xC7FFFFFF)
/** 直播红色 LIVE 标记（状态标识，实心 #D32F2F，唯一非玻璃元素，保留）。 */
val LiveBadgeRed = Color(0xFFD32F2F)
/** 液态玻璃圆角（预览 --radius-card 20px / --radius-sheet 24px）。 */
val GlassCardRadius: Dp = 20.dp
val GlassSheetRadius: Dp = 24.dp

data class GlassPalette(val card: Color, val nav: Color, val border: Color, val top: Color, val bottom: Color, val navBorder: Color, val sub: Color)

val LocalGlass = staticCompositionLocalOf { GlassPalette(LightGlassCard, LightGlassNav, LightGlassBorder, LightGlassTop, LightGlassBottom, LightNavBorder, LightGlassSub) }

fun appGlassPalette(dark: Boolean): GlassPalette =
    if (dark) GlassPalette(DarkGlassCard, DarkGlassNav, DarkGlassBorder, DarkGlassTop, DarkGlassBottom, DarkNavBorder, DarkGlassSub)
    else GlassPalette(LightGlassCard, LightGlassNav, LightGlassBorder, LightGlassTop, LightGlassBottom, LightNavBorder, LightGlassSub)

/**
 * 播放器控制层恒深色半透明 + 白图标（任务 §18），与主题无关：
 * 面板底固定用这个深色（不是 colorScheme.surface），图标/文字固定白。
 * PlayerErrorText 是面板里的错误文字——面板恒深色，所以错误文字也用
 * 固定浅红，不能走 colorScheme.error（浅色主题的 error #B3261E 在深底
 * 上只有 1.6:1，看不清）。
 * PlayerGlassBackground 是播放器悬浮玻璃小卡的底：v1.0.82 按预览
 * --vglass 改成 rgba(14,16,34,0.42)（旧 80% #1A1A1E 太实，盖住了视频）。
 */
val PlayerGlassBackground = VideoGlassFill
val PlayerErrorText = Color(0xFFF2B8B5)

/** 语义色 CompositionLocal（成功/警告），由 App() 按深浅提供。 */
data class AppSemanticColors(val success: Color, val warning: Color)

val LocalAppColors = staticCompositionLocalOf { AppSemanticColors(SuccessLight, WarningLight) }

fun fixedDarkColorScheme(): ColorScheme = darkColorScheme(
    primary = DarkPrimary,
    onPrimary = DarkOnPrimary,
    primaryContainer = DarkSelectedBg,
    onPrimaryContainer = DarkPrimary,
    inversePrimary = LightPrimary,
    secondary = DarkPrimary,
    onSecondary = DarkOnPrimary,
    secondaryContainer = DarkSelectedBg,
    onSecondaryContainer = DarkSelectedText,
    tertiary = DarkPrimary,
    onTertiary = DarkOnPrimary,
    tertiaryContainer = DarkOverlay,
    onTertiaryContainer = DarkText,
    background = DarkBackground,
    onBackground = DarkText,
    surface = DarkCard,
    onSurface = DarkText,
    surfaceVariant = DarkOverlay,
    onSurfaceVariant = DarkSecondaryText,
    surfaceTint = Color.Transparent,
    inverseSurface = Color.White,
    inverseOnSurface = Color.Black,
    error = ErrorDark,
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF3A1D1D),
    onErrorContainer = ErrorDark,
    outline = Color(0xFF3A3A3F),
    outlineVariant = Color(0xFF3A3A3F),
    scrim = Color.Black,
    surfaceBright = DarkCard,
    surfaceDim = DarkBackground,
    surfaceContainer = DarkCard,
    surfaceContainerHigh = DarkCard,
    surfaceContainerHighest = DarkOverlay,
    surfaceContainerLow = DarkBackground,
    surfaceContainerLowest = DarkBackground,
)

fun fixedLightColorScheme(): ColorScheme = lightColorScheme(
    primary = LightPrimary,
    onPrimary = LightOnPrimary,
    primaryContainer = LightSelectedBg,
    onPrimaryContainer = LightPrimary,
    inversePrimary = DarkPrimary,
    secondary = LightPrimary,
    onSecondary = LightOnPrimary,
    secondaryContainer = LightSelectedBg,
    onSecondaryContainer = LightSelectedText,
    tertiary = LightPrimary,
    onTertiary = LightOnPrimary,
    tertiaryContainer = LightOverlay,
    onTertiaryContainer = LightText,
    background = LightBackground,
    onBackground = LightText,
    surface = LightCard,
    onSurface = LightText,
    surfaceVariant = LightOverlay,
    onSurfaceVariant = LightSecondaryText,
    surfaceTint = Color.Transparent,
    inverseSurface = LightText,
    inverseOnSurface = Color.White,
    error = ErrorLight,
    onError = Color.White,
    errorContainer = Color(0xFFFDECEA),
    onErrorContainer = Color(0xFF7A1F1A),
    outline = Color(0xFFD8D8DE),
    outlineVariant = Color(0xFFD8D8DE),
    scrim = Color.Black,
    surfaceBright = LightCard,
    surfaceDim = LightBackground,
    surfaceContainer = LightCard,
    surfaceContainerHigh = LightCard,
    surfaceContainerHighest = LightOverlay,
    surfaceContainerLow = LightBackground,
    surfaceContainerLowest = LightCard,
)

/** 当前是否深色：主题设置（跟随系统/浅色/深色）+ 系统深浅，实时生效。 */
@Composable
fun resolveIsDark(): Boolean {
    val mode by AppSettings.themeMode.collectAsState()
    val systemDark = isSystemInDarkTheme()
    return when (mode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }
}

/** 主题色板：固定色板（动态取色 v1.0.18 已删）。 */
@Composable
fun videoColorScheme(): ColorScheme {
    val dark = resolveIsDark()
    return if (dark) fixedDarkColorScheme() else fixedLightColorScheme()
}

@Composable
fun appSemanticColors(dark: Boolean): AppSemanticColors =
    if (dark) AppSemanticColors(SuccessDark, WarningDark)
    else AppSemanticColors(SuccessLight, WarningLight)


// ---------- FongMi TV 5.9.3 主题 token（v1.0.78 第一阶段：地基） ----------
// 来源：~/workspace/fongmi-tv-ref（只读，GPL-3.0；NOTES 由后阶段注明来源）。
// FongMi 自身几乎没有固定色值：Theme.Base = Theme.Material3.DynamicColors.
// DayNight.NoActionBar（mobile/res/values/styles.xml），主色 / 次容器色 /
// 描边色全取系统动态取色（?attr/colorPrimary、colorSecondaryContainer、
// colorOutline…）；文字一律白、遮罩一律黑。咱们 App 按用户铁规不用动态
// 取色，所以主色沿用本文件固定蓝（浅 #007AFF / 深 #0A84FF），其余 token
// 按下面映射表取 FongMi 的固定值。第二阶段各屏只许用这些 token 与
// MaterialTheme.colorScheme，不许再写新十六进制。
//
// 每个 token 的注释都写明 FongMi 原值出处。数值的“原值”指 FongMi 移动端
// （app/src/mobile/）layout / styles / colors / drawable 里写死的值；
// 取自动态取色的槽位注明 attr 名与咱们的固定映射。

/** 播放器操作行文字色：v1.0.82 按玻璃预览分深浅——浅 #F5C400 /
 * 深 #FFE14D（旧 #FFEB3B 两套同一值已删）；只出现在播放器操作行。 */
val FongMiControlYellow = Color(0xFFF5C400)
val FongMiControlYellowDark = Color(0xFFFFE14D)
/** FongMi 文字白：全部 layout 里写死的 @color/white（标题/正文/行文字）。 */
val FongMiTextWhite = Color(0xFFFFFFFF)
/** FongMi 次级白：view_control_* 副标题 white_80（main/res/values/colors.xml #CCFFFFFF）。 */
val FongMiTextWhite80 = Color(0xCCFFFFFF)
/** FongMi 弱白：white_60 #99FFFFFF（control ripple 等处）。 */
val FongMiTextWhite60 = Color(0x99FFFFFF)
/** 播放器控制层底：view_control_*.xml background @color/black_20 #33000000。
 * v1.0.82 玻璃：保留——控制层整层底是 FongMi 的功能性暗角（压在视频上、
 * 衬托玻璃控制条），不是卡片/按钮样式；Scrim30/50 已随玻璃化删掉（零引用）。 */
val FongMiScrim20 = Color(0x33000000)
/** 海报站源角标底：mobile/res/color/bg_site.xml colorErrorContainer 80%；
 * 备注角标底 bg_remark.xml colorSecondaryContainer 80%；
 * 年份角标底 bg_year.xml colorSurfaceVariant 80%——三处都是“容器色 80%”，
 * 实现时取对应 colorScheme 槽位再 copy(alpha = 0.8f)，不要写死。 */
val FongMiBadgeAlpha = 0.8f

// v1.0.101：以下含暂未被引用的设计令牌（VideoGlassSub/LiveBadgeRed/
// FongMiTextWhite60/FongMiBadgeAlpha/FongMiNavHeight/FongMiCornerAccent/
// FongMiCornerPosterTop/FongMiContentLineSpacing）——是 FongMi/玻璃预览
// 的对表值，留作后续 UI 对齐取用，不按死代码删。
// ---------- FongMi 尺寸 token（dp / sp，全部取自移动端 layout / styles） ----------
/** 底部导航高：activity_home.xml BottomNavigationView 56dp。 */
val FongMiNavHeight: Dp = 56.dp
/** 工具栏高：各 layout 里 "?attr/actionBarSize"，Material 默认 56dp。 */
val FongMiToolbarHeight: Dp = 56.dp
/** 工具栏标题：main/res/values/styles.xml ToolbarTextAppearance，20sp（TitleLarge）。 */
val FongMiToolbarTitleSize: TextUnit = 20.sp
/** 详情片名：activity_video.xml name，20sp。 */
val FongMiDetailNameSize: TextUnit = 20.sp
/** 分组标题/行标题：详情 section 标题、设置行文字，16sp。 */
val FongMiSectionSize: TextUnit = 16.sp
/** 正文：详情备注/站点/导演/演员、操作行，14sp。 */
val FongMiBodySize: TextUnit = 14.sp
/** 播放器操作行：styles.xml Control style，14sp。 */
val FongMiControlSize: TextUnit = 14.sp
/** 角标：adapter_vod.xml site/remark，12sp。 */
val FongMiBadgeSize: TextUnit = 12.sp
/** 搜索分组标题：fragment_search.xml record/word，18sp。 */
val FongMiSearchSectionSize: TextUnit = 18.sp
/** 强调按钮圆角：mobile/res/drawable/shape_accent.xml corners 8dp。 */
val FongMiCornerAccent: Dp = 8.dp
/** 海报上圆角：main/res/values/styles.xml Vod.Grid，顶部两角 8dp。 */
val FongMiCornerPosterTop: Dp = 8.dp
/** 页面边距：fragment_setting*.xml paddingStart/End 16dp、Bottom 16dp；
 * 详情页内容边距 16dp。 */
val FongMiPagePadding: Dp = 16.dp
/** 操作行内边距：styles.xml Control style padding 8dp。 */
val FongMiControlPadding: Dp = 8.dp
/** 点播视频区高：activity_video.xml video 220dp（竖屏）。 */
val FongMiVideoHeight: Dp = 220.dp
/** 控制层图标：view_control_*.xml back/cast/info/keep/setting/danmaku，48dp。 */
val FongMiControlIconSize: Dp = 48.dp
/** 播放键：view_control_*.xml play，48dp；上一集/下一集 40dp，间距 40dp。 */
val FongMiPlayIconSize: Dp = 48.dp
val FongMiPrevNextIconSize: Dp = 40.dp
val FongMiPlayGap: Dp = 40.dp
/** 悬浮按钮边距：fragment_vod.xml filter/link/top，margin 16dp。 */
val FongMiFabMargin: Dp = 16.dp
/** 分类行下边距：fragment_vod.xml type，paddingBottom 12dp。 */
val FongMiTypeRowPaddingBottom: Dp = 12.dp
/** 简介行距：activity_video.xml content，lineSpacingExtra 4dp。 */
val FongMiContentLineSpacing: Dp = 4.dp
/** 搜索进度条区：view_control_*.xml seek，paddingStart/End 16dp，底部 8dp。 */
val FongMiSeekPaddingHorizontal: Dp = 16.dp
val FongMiControlBottomPadding: Dp = 8.dp

/**
 * FongMi 调色板（CompositionLocal，由 App() 按深浅提供）。
 * - primary：FongMi 是 ?attr/colorPrimary（动态取色）；咱们按用户铁规
 *   用固定蓝（浅 LightPrimary / 深 DarkPrimary）。
 * - secondaryContainer / onSecondaryContainer：FongMi 是
 *   ?attr/colorSecondaryContainer / colorOnSecondaryContainer（FAB 底、
 *   选中行底、角标底）；咱们映射到本文件固定选中态色（浅 #DCEBFF /
 *   深蓝 26%、文字浅 #0057CC / 深 #6FB3FF）。
 * - text / textSecondary：FongMi 文字一律白（深色底）；咱们浅色主题下
 *   改走 LightText / LightSecondaryText（白字在浅底上看不见），深色
 *   主题下与 FongMi 一致用白。这是跟 FongMi 一模一样验收下的已知偏差，
 *   原因写在 UI_SPEC_FONGMI.md §8。
 * - navIconUnselected：FongMi selector_nav 未选态是白；浅色主题下改走
 *   LightText 60%（同上原因），深色主题下与 FongMi 一致用白。
 */
data class FongMiPalette(
    val primary: Color,
    val secondaryContainer: Color,
    val onSecondaryContainer: Color,
    val text: Color,
    val textSecondary: Color,
    val navIconUnselected: Color,
    val controlYellow: Color,
)

val LocalFongMi = staticCompositionLocalOf {
    FongMiPalette(
        primary = LightPrimary,
        secondaryContainer = LightSelectedBg,
        onSecondaryContainer = LightSelectedText,
        text = LightText,
        textSecondary = LightSecondaryText,
        navIconUnselected = LightText.copy(alpha = 0.6f),
        controlYellow = FongMiControlYellow,
    )
}

fun fongMiPalette(dark: Boolean): FongMiPalette =
    if (dark) FongMiPalette(
        primary = DarkPrimary,
        secondaryContainer = DarkSelectedBg,
        onSecondaryContainer = DarkSelectedText,
        text = FongMiTextWhite,
        textSecondary = FongMiTextWhite80,
        navIconUnselected = FongMiTextWhite,
        controlYellow = FongMiControlYellowDark,
    ) else FongMiPalette(
        primary = LightPrimary,
        secondaryContainer = LightSelectedBg,
        onSecondaryContainer = LightSelectedText,
        text = LightText,
        textSecondary = LightSecondaryText,
        navIconUnselected = LightText.copy(alpha = 0.6f),
        controlYellow = FongMiControlYellow,
    )
