package com.ayu.video

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/**
 * v1.0.65 回顶部按钮（用户 2026-12-10 08:54 批了预览，按预览原样落 App）：
 * 主页 + 搜索页共用这一个组件/样式，不各写一套。
 * - 按钮 48×48dp 正圆；玻璃底走 App 现有静态磨砂画法（Glass.kt 的
 *   LocalGlass 纵向渐变 g.top/g.bottom，clip 成圆）+ 1px 玻璃描边；
 *   v1.0.82 玻璃：静态阴影已删（玻璃阴影一律 0，预览 .fab.glass 无阴影），
 *   火箭改主题强调色（预览 .fab 图标色是 accent）；不要实时模糊、不要 Haze。
 * - 图标 27dp 实心填充蓝色小火箭，朝上，带白色圆形舷窗与半透明尾焰；
 *   Canvas/Path 手绘，不引入图片资源。
 * - 行为：滚动超过约 0.9 倍可视高度才出现（预览阈值 scrollTop >
 *   clientHeight*0.9），到顶自动隐藏；隐藏时不拦截触摸、不可见
 *   （AnimatedVisibility，fade + scale 0.88↔1，约 0.28s，隐藏后不占触摸）。
 * - 点按平滑回顶：LazyListState.scrollToTopSmooth()（见 Screens.kt，
 *   scrollToTopSafe 的安全模式 + animateScrollToItem(0)）。
 * - 预览里点按后有“已回到顶部”提示 1600ms，那是预览文案，本版 App 不加。
 */

/**
 * 回顶部显隐判定（纯函数，可单测）：
 * - 首个可见项 index > 0：已滚过至少一项，显示。
 * - index == 0：看首项滚出的偏移是否超过 0.9 倍视口高（预览阈值）。
 */
internal fun shouldShowBackToTop(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
    viewportHeightPx: Int,
): Boolean {
    if (firstVisibleItemIndex > 0) return true
    if (viewportHeightPx <= 0) return false
    return firstVisibleItemScrollOffset > viewportHeightPx * 0.9f
}

@Composable
fun BackToTopButton(
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    // 显隐判定用 derivedStateOf 读 LazyListState：firstVisibleItemIndex /
    // firstVisibleItemScrollOffset / layoutInfo.viewportSize.height。
    val show by remember {
        derivedStateOf {
            shouldShowBackToTop(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.layoutInfo.viewportSize.height,
            )
        }
    }
    AnimatedVisibility(
        visible = show,
        modifier = modifier,
        enter = fadeIn(animationSpec = tween(280)) +
            scaleIn(initialScale = 0.88f, animationSpec = tween(280)),
        exit = fadeOut(animationSpec = tween(280)) +
            scaleOut(targetScale = 0.88f, animationSpec = tween(280)),
    ) {
        val g = LocalGlass.current
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(Brush.verticalGradient(listOf(g.top, g.bottom)))
                .border(1.dp, g.border, CircleShape)
                .clickable { scope.launch { listState.scrollToTopSmooth() } },
        ) {
            // v1.0.82 玻璃：火箭用主题强调色（预览 .fab 的图标色是 accent）；
            // 静态阴影已删（玻璃阴影一律 0，预览 .fab.glass 无阴影、有 1px 描边）。
            RocketIcon(MaterialTheme.colorScheme.primary)
        }
    }
}

/** 27dp 实心蓝色小火箭（朝上）：白色圆形舷窗 + 半透明尾焰，Path 手绘。 */
@Composable
private fun RocketIcon(blue: Color) {
    Canvas(Modifier.size(27.dp)) {
        val w = size.width
        val h = size.height
        // 坐标按 27×27 的虚拟格画，再缩放到实际 Canvas 尺寸。
        fun x(v: Float) = v / 27f * w
        fun y(v: Float) = v / 27f * h
        // 尾焰：底端小水滴，半透明（先画，垫在箭体下面）。
        val flame = Path().apply {
            moveTo(x(11.2f), y(20.5f))
            quadraticTo(x(13.5f), y(26.5f), x(15.8f), y(20.5f))
            close()
        }
        drawPath(flame, blue.copy(alpha = 0.45f))
        // 左右尾翼。
        val finLeft = Path().apply {
            moveTo(x(9.2f), y(15.5f))
            lineTo(x(5.6f), y(22.0f))
            lineTo(x(9.8f), y(20.0f))
            close()
        }
        val finRight = Path().apply {
            moveTo(x(17.8f), y(15.5f))
            lineTo(x(21.4f), y(22.0f))
            lineTo(x(17.2f), y(20.0f))
            close()
        }
        drawPath(finLeft, blue)
        drawPath(finRight, blue)
        // 箭体：尖顶朝上、两侧圆弧收到底边。
        val body = Path().apply {
            moveTo(x(13.5f), y(1.5f))
            quadraticTo(x(17.5f), y(6.0f), x(19.0f), y(13.0f))
            quadraticTo(x(19.6f), y(16.5f), x(18.4f), y(20.0f))
            quadraticTo(x(13.5f), y(21.2f), x(8.6f), y(20.0f))
            quadraticTo(x(7.4f), y(16.5f), x(8.0f), y(13.0f))
            quadraticTo(x(9.5f), y(6.0f), x(13.5f), y(1.5f))
            close()
        }
        drawPath(body, blue)
        // 舷窗：白色圆。
        drawCircle(Color.White, radius = w * 3.2f / 27f, center = Offset(x(13.5f), y(10.5f)))
    }
}
