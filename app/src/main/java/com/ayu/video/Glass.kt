package com.ayu.video

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider

/**
 * v1.0.25 液态玻璃统一语言（用户：全界面一种玻璃、效果加重、不要几种
 * UI 混着用）。玻璃只有这一种画法，其余地方不许再手写
 * clip + background(LocalGlass.card) + border 三件套。
 *
 * - glassSurface：静态磨砂（纵向渐变上亮下透 + 细描边），导航/卡片/
 *   搜索栏/下拉/历史 chip 都走它。真模糊不用在滚动页与整屏上。
 * - GlassAlertDialog：M3 AlertDialog + 轻透弹窗（v1.0.85：底改
 *   90% 不透明，透一点但字清晰；播放器弹窗不走它）+
 *   弹窗窗口真模糊（Android 12+ 才有 setBackgroundBlurRadius，低版本
 *   静默退回静态磨砂，不崩）；签名与 AlertDialog 的常用五参一致，
 *   直接替换调用点。
 *
 * v1.0.37（用户 2026-12-08 17:48 纠正）：玻璃和模糊按 v1.0.34 的
 * 做法——静态磨砂，不用 Haze。v1.0.35 加的 Haze 液态玻璃（HazeState、
 * GlassSurface/GlassButton/GlassNavBar、GlassPolicy、演示页、开关、
 * Haze 依赖）已全部删掉，本文件恢复到 v1.0.34 的版本；导航填充值
 * 仍按清单 §1 对表（浅色 85% 白 / 深色 88% #222228，见 Theme.kt），
 * 那是 1.0.35 颜色对表的成果、与 Haze 无关，保留。
 *
 * v1.0.82（用户 2026-12-11 10:39 全 App 一种风格、10:52 批准玻璃
 * 预览；WIP 在 v1.0.81 期间起草、本版落地）：色值按液态玻璃预览重定——玻璃浅色上亮 68%→下透 34%、
 * 深色上亮 16%→下透 7%，边框浅白 65% / 深白 18%，阴影一律 0；
 * 导航与卡片同款玻璃，不再另给实底。新增 liquidGlassPageBackground：
 * 整页蓝紫纵向渐变底 + 三团光晕（蓝/紫/粉径向渐变），静态画一次，
 * 不逐帧采样；根布局用它，内容区的 colorScheme.background 只当
 * 兜底纯色。弹窗圆角改预览的 24dp。
 */

/** 液态玻璃面：clip + 纵向渐变（上亮下透）+ 细描边。
 * @Composable 才能读 LocalGlass.current（CompositionLocal）。 */
@Composable
fun Modifier.glassSurface(shape: Shape): Modifier {
    val g = LocalGlass.current
    return this
        .clip(shape)
        .background(Brush.verticalGradient(listOf(g.top, g.bottom)))
        .border(1.dp, g.border, shape)
}

/**
 * v1.0.33：底部导航专用玻璃面——预览（图二）的导航是磨砂半透明，
 * 不是 glassSurface 那套上亮（浅色 91% 白）下透的渐变；以前导航走
 * glassSurface，浅色下看着就是不透明白底胶囊（用户 2026-12-08
 * 14:42 截图对比）。这里用调色板里的 nav 色（清单 §1：浅色 85% 白 /
 * 深色 88% #222228，只给导航用），描边也按预览走更淡的半透明
 * （浅色 rgba(60,60,67,.08)、深色 rgba(255,255,255,.09)）。
 * 诚实说明：Compose 的底部栏做不到 CSS backdrop-filter 那种对滚动
 * 内容的实时背景模糊（整屏实时采样是本 App 玻璃语言明确不做的，
 * 见文件头注释）；这里是静态半透明——下面内容透出来、有磨砂感，
 * 但没有逐像素模糊。
 * v1.0.82：导航与卡片同款玻璃（预览 .bottomnav 用 --glass），nav 色
 * 与描边已在 Theme.kt 改成玻璃值；实现不动，仍读调色板。
 */
@Composable
fun Modifier.navGlassSurface(shape: Shape): Modifier {
    val g = LocalGlass.current
    // v1.0.100：底部导航胶囊去掉外圈描边/轮廓（用户截图指出
    // 悬浮 pill 外一圈细灰边不要显示）；保留玻璃底色，选中
    // 蓝色 pill 与图标不变，深浅模式都无轮廓。
    return this
        .clip(shape)
        .background(g.nav)
}

/**
 * 弱玻璃面（v1.0.82，预览 .chip / .sic / .searchbar）：平铺弱玻璃
 * （浅白 34% / 深白 7%，即调色板 bottom）+ 1px 细描边，不用
 * glassSurface 的纵向渐变——小 chip / 小圆钮上渐变太亮，预览里
 * chip 就是平铺弱玻璃。选中态不走它（选中是强调色实心，见 FongMiChip）。
 */
@Composable
fun Modifier.glassWeakSurface(shape: Shape): Modifier {
    val g = LocalGlass.current
    return this
        .clip(shape)
        .background(g.bottom)
        .border(1.dp, g.border, shape)
}

/**
 * 无框顶栏（v1.0.94：所有页面顶栏统一走这里——上边 8dp、左右 12dp、
 * 高 56dp、横向内边距 12dp；返回箭头、标题与图标直接放在页面背景上，
 * 不画圆角容器、玻璃底或描边。几何与原玻璃顶栏完全相同，点击区域不变。 */
@Composable
fun Modifier.plainTopBar(): Modifier {
    return this
        .fillMaxWidth()
        .padding(horizontal = 12.dp)
        .padding(top = 8.dp)
        .height(FongMiToolbarHeight)
        .padding(horizontal = 12.dp)
}

/**
 * 整页液态玻璃底（v1.0.82，预览 --app-bg + 三团光晕）：深色纵向渐变底
 * + 蓝/紫/粉三团径向光晕，静态画一次（drawBehind，不逐帧采样）。
 * 光晕位置与预览的 .orb 一致：蓝右上、紫左中、粉右下，半径按屏宽
 * 取相对值；光晕中心可出屏外（与预览 right:-70px / left:-90px
 * 同款）。根布局用它；内容区不再另铺纯色底。
 * v1.0.83：浅色整页底改纯白（用户 2026-12-11：不要彩色背景）——
 * 不再画蓝紫渐变 + 三团光晕；玻璃卡仍半透明白底（见 Theme.kt 令牌），
 * 卡片轮廓靠浅色玻璃描边（已改浅灰，见 LightGlassBorder）。深色不动。
 * v1.0.84：深色整页底改中性深色（用户 2026-12-11：暗色模式不对）——
 * 不再画蓝紫渐变 + 三团光晕，整页纯色 DarkBackground（#121212）；
 * 暗色玻璃卡仍半透明深底（见 Theme.kt 令牌），深色磨砂。浅色仍纯白。
 * DarkGradientStops 只留给海报占位用（Screens.kt / MyScreen.kt）。
 */
fun Modifier.liquidGlassPageBackground(dark: Boolean): Modifier {
    if (!dark) return background(Color.White)
    return background(DarkBackground)
}

/** 弹窗窗口背景真模糊（Android 12+ 系统合成器做，不占主线程）。
 * 必须在弹窗窗口的 composition 里调（Dialog 的内容就是）；低版本或
 * 拿不到窗口时静默跳过。 */
@Composable
fun DialogBlurEffect(radius: Int = 20) {
    val view = LocalView.current
    SideEffect {
        try {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.setBackgroundBlurRadius(radius)
                window.setDimAmount(0.3f)
            }
        } catch (_: Exception) {
        }
    }
}

/**
 * 非播放器弹窗底色（纯函数，可单测）——v1.0.85：用户要求所有弹出式
 * 界面可以透一点、不要太透，播放器的弹出式别改。浅白 90% / 深
 * #1C1C1E 90%（见 TranslucentDialogLight / TranslucentDialogDark）：
 * 后面隐约透一点、带磨砂感，字仍清晰；v1.0.84 的全实底太实，
 * v1.0.82 的玻璃卡色（浅白 52% / 深白 10%）又太透。
 * containerColor 参数仍可单独覆盖。
 */
fun dialogContainerColor(dark: Boolean): Color =
    if (dark) TranslucentDialogDark else TranslucentDialogLight

/**
 * 玻璃弹窗：与 AlertDialog 常用五参同签，直接替换调用点。
 * containerColor 用玻璃扁平色（弹窗内容是纯色底，渐变只上在外框层会
 * 被 M3 的 surface 盖掉）；窗口真模糊由 DialogBlurEffect 做。
 * v1.0.85：默认底改轻透（dialogContainerColor，90% 不透明）——
 * 共用这个组件的非播放器确认框（切源/清空观看历史/清空收藏/备份/
 * 还原/DoH 选择/JS 确认/解密包移除/导入直播源等）一起透一点但
 * 不太透；只改底的透明度，窗口真模糊、圆角、描边、按钮一律不动。
 * 播放器内弹窗/面板不走这个组件，不受影响。
 */
@Composable
fun GlassAlertDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable (() -> Unit)? = null,
    containerColor: Color? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        dismissButton = dismissButton,
        title = {
            DialogBlurEffect()
            title()
        },
        text = text,
        shape = RoundedCornerShape(GlassSheetRadius),
        containerColor = containerColor ?: dialogContainerColor(resolveIsDark()),
    )
}
