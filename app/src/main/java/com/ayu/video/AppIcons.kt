package com.ayu.video

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/**
 * 内联的 Material 图标（22 个）：material-icons-extended 一万多个类
 * 太重（1.0.11 的 dex 里 androidx/compose/material 有 11,443 个类），
 * App 实际只用这 21 个。前 11 个的 path 数据从 material-icons-extended
 * 1.7.8 的编译产物（javap 反汇编 PathBuilder 调用序列）还原，Apache 2.0，
 * 与官方图标逐像素一致；第 12 个（LiveTvOutlined，v1.0.33）与第 13 个
 * （FavoriteOutlined，v1.0.37）是手写还原的官方 outlined path，未走
 * javap 核对；第 14 个（Cast，v1.0.37）是 Google Material baseline cast
 * 官方 path（屏幕框 + 左下三道弧线），未走 javap 核对；第 15–21 个
 * （v1.0.46 内嵌控制层小图标：Fullscreen/FullscreenExit/
 * PictureInPictureAlt/Crop/ClosedCaption/GridView/SwapHoriz）与前 11 个
 * 同款做法（javap 反汇编 extended 1.7.8 的 PathBuilder 调用序列还原，
 * 见 /tmp/extract_icons.py）；第 22 个（MoreVert，v1.0.70）与 Cast 同款
 * 做法（官方 path 手写还原）；不再依赖 extended 库。
 */
object AppIcons {
    // v1.0.33：描边空心版 LiveTv（底部导航按预览改，实心版已不够用）——
    // 官方 outlined live_tv 的 path（圆角矩形环 + 实心播放三角），手写
    // 还原，未走 javap 核对（extended AAR 当时下不到，只验了 PathParser
    // 能解析、真机目视再核对）；与 material-icons-core 里已有的
    // Outlined Home/Person 同一套描边画法，core 本身没有 LiveTv。
    val LiveTvOutlined: ImageVector by lazy { icon("LiveTvOutlined", "M 20 4 H 4 c -1.1 0 -2 0.9 -2 2 v 12 c 0 1.1 0.9 2 2 2 h 16 c 1.1 0 2 -0.9 2 -2 V 6 c 0 -1.1 -0.9 -2 -2 -2 Z M 20 6 v 12 H 4 V 6 h 16 Z M 16 13 l -8 -4 v 8 Z") }
    // v1.0.37：描边空心版心形（详情页收藏按钮按静态稿改心形）——官方
    // outlined favorite 的 path，手写还原，未走 javap 核对；与
    // LiveTvOutlined 同一套做法，真机目视再核对。
    val FavoriteOutlined: ImageVector by lazy { icon("FavoriteOutlined", "M 16.5 3 c -1.74 0 -3.41 0.81 -4.5 2.09 C 10.91 3.81 9.24 3 7.5 3 C 4.42 3 2 5.42 2 8.5 c 0 3.78 3.4 6.86 8.55 11.54 L 12 21.35 l 1.45 -1.32 C 18.6 15.36 22 12.28 22 8.5 C 22 5.42 19.58 3 16.5 3 Z M 12.1 18.55 l -0.1 0.1 l -0.1 -0.1 C 7.14 14.24 4 11.39 4 8.5 C 4 6.5 5.5 5 7.5 5 c 1.54 0 3.04 0.99 3.57 2.36 h 1.87 C 13.46 5.99 14.96 5 16.5 5 c 2 0 3.5 1.5 3.5 3.5 c 0 2.89 -3.14 5.74 -7.9 10.05 Z") }
    // v1.0.37：投屏（Google Material baseline cast，官方 path：屏幕框 + 左下三道弧线）。
    val Cast: ImageVector by lazy { icon("Cast", "M 21 3 H 3 c -1.1 0 -2 0.9 -2 2 v 3 h 2 V 5 h 18 v 14 h -7 v 2 h 7 c 1.1 0 2 -0.9 2 -2 V 5 c 0 -1.1 -0.9 -2 -2 -2 z M 1 18 v 3 h 3 c 0 -1.66 -1.34 -3 -3 -3 z M 1 14 v 2 c 2.76 0 5 2.24 5 5 h 2 c 0 -3.87 -3.13 -7 -7 -7 z M 1 10 v 2 c 4.97 0 9 4.03 9 9 h 2 c 0 -6.08 -4.93 -11 -11 -11 z") }
    val LockOpen: ImageVector by lazy { icon("LockOpen", "M 12 17 c 1.1 0 2 -0.9 2 -2 s -0.9 -2 -2 -2 s -2 0.9 -2 2 s 0.9 2 2 2 Z M 18 8 h -1 L 17 6 c 0 -2.76 -2.24 -5 -5 -5 S 7 3.24 7 6 h 1.9 c 0 -1.71 1.39 -3.1 3.1 -3.1 c 1.71 0 3.1 1.39 3.1 3.1 v 2 L 6 8 c -1.1 0 -2 0.9 -2 2 v 10 c 0 1.1 0.9 2 2 2 h 12 c 1.1 0 2 -0.9 2 -2 L 20 10 c 0 -1.1 -0.9 -2 -2 -2 Z M 18 20 L 6 20 L 6 10 h 12 v 10 Z") }
    val Pause: ImageVector by lazy { icon("Pause", "M 6 19 h 4 L 10 5 L 6 5 v 14 Z M 14 5 v 14 h 4 L 18 5 h -4 Z") }
    val SkipNext: ImageVector by lazy { icon("SkipNext", "M 6 18 l 8.5 -6 L 6 6 v 12 Z M 16 6 v 12 h 2 V 6 h -2 Z") }
    val SkipPrevious: ImageVector by lazy { icon("SkipPrevious", "M 6 6 h 2 v 12 L 6 18 Z M 9.5 12 l 8.5 6 L 18 6 Z") }
    // v1.0.46：内嵌控制层小图标（24dp 图标 + 40dp 热区，见 PlayerScreen
    // EmbeddedIconBtn）——javap 反汇编 extended 1.7.8 还原，与前 11 个同款。
    val Fullscreen: ImageVector by lazy { icon("Fullscreen", "M 7 14 L 5 14 v 5 h 5 v -2 L 7 17 v -3 Z M 5 10 h 2 L 7 7 h 3 L 10 5 L 5 5 v 5 Z M 17 17 h -3 v 2 h 5 v -5 h -2 v 3 Z M 14 5 v 2 h 3 v 3 h 2 L 19 5 h -5 Z") }
    val FullscreenExit: ImageVector by lazy { icon("FullscreenExit", "M 5 16 h 3 v 3 h 2 v -5 L 5 14 v 2 Z M 8 8 L 5 8 v 2 h 5 L 10 5 L 8 5 v 3 Z M 14 19 h 2 v -3 h 3 v -2 h -5 v 5 Z M 16 8 L 16 5 h -2 v 5 h 5 L 19 8 h -3 Z") }
    val PictureInPictureAlt: ImageVector by lazy { icon("PictureInPictureAlt", "M 19 11 h -8 v 6 h 8 v -6 Z M 23 19 L 23 4.98 C 23 3.88 22.1 3 21 3 L 3 3 c -1.1 0 -2 0.88 -2 1.98 L 1 19 c 0 1.1 0.9 2 2 2 h 18 c 1.1 0 2 -0.9 2 -2 Z M 21 19.02 L 3 19.02 L 3 4.97 h 18 v 14.05 Z") }
    val Crop: ImageVector by lazy { icon("Crop", "M 17 15 h 2 V 7 c 0 -1.1 -0.9 -2 -2 -2 H 9 v 2 h 8 v 8 Z M 7 17 V 1 H 5 v 4 H 1 v 2 h 4 v 10 c 0 1.1 0.9 2 2 2 h 10 v 4 h 2 v -4 h 4 v -2 H 7 Z") }
    val ClosedCaption: ImageVector by lazy { icon("ClosedCaption", "M 19 4 L 5 4 c -1.11 0 -2 0.9 -2 2 v 12 c 0 1.1 0.89 2 2 2 h 14 c 1.1 0 2 -0.9 2 -2 L 21 6 c 0 -1.1 -0.9 -2 -2 -2 Z M 11 11 L 9.5 11 v -0.5 h -2 v 3 h 2 L 9.5 13 L 11 13 v 1 c 0 0.55 -0.45 1 -1 1 L 7 15 c -0.55 0 -1 -0.45 -1 -1 v -4 c 0 -0.55 0.45 -1 1 -1 h 3 c 0.55 0 1 0.45 1 1 v 1 Z M 18 11 h -1.5 v -0.5 h -2 v 3 h 2 L 16.5 13 L 18 13 v 1 c 0 0.55 -0.45 1 -1 1 h -3 c -0.55 0 -1 -0.45 -1 -1 v -4 c 0 -0.55 0.45 -1 1 -1 h 3 c 0.55 0 1 0.45 1 1 v 1 Z") }
    val GridView: ImageVector by lazy { icon("GridView", "M 3 3 v 8 h 8 L 11 3 L 3 3 Z M 9 9 L 5 9 L 5 5 h 4 v 4 Z M 3 13 v 8 h 8 v -8 L 3 13 Z M 9 19 L 5 19 v -4 h 4 v 4 Z M 13 3 v 8 h 8 L 21 3 h -8 Z M 19 9 h -4 L 15 5 h 4 v 4 Z M 13 13 v 8 h 8 v -8 h -8 Z M 19 19 h -4 v -4 h 4 v 4 Z") }
    val SwapHoriz: ImageVector by lazy { icon("SwapHoriz", "M 6.99 11 L 3 15 l 3.99 4 v -3 H 14 v -2 H 6.99 v -3 Z M 21 9 l -3.99 -4 v 3 H 10 v 2 h 7.01 v 3 L 21 9 Z") }
    // v1.0.70 (4)：“更多”三点竖排（Google Material baseline more_vert
    // 官方 path：三个纵向圆点；与 Cast 同款做法，手写还原、未走 javap
    // 核对，真机目视再核对）。内嵌底行“更多”钮用它。
    val MoreVert: ImageVector by lazy { icon("MoreVert", "M 12 8 c 1.1 0 2 -0.9 2 -2 s -0.9 -2 -2 -2 s -2 0.9 -2 2 s 0.9 2 2 2 Z M 12 10 c -1.1 0 -2 0.9 -2 2 s 0.9 2 2 2 s 2 -0.9 2 -2 s -0.9 -2 -2 -2 Z M 12 16 c -1.1 0 -2 0.9 -2 2 s 0.9 2 2 2 s 2 -0.9 2 -2 s -0.9 -2 -2 -2 Z") }

    private fun icon(name: String, pathData: String): ImageVector =
        ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
            .addPath(
                pathData = PathParser().parsePathString(pathData).toNodes(),
                pathFillType = PathFillType.NonZero,
                fill = SolidColor(Color.Black),
            )
            .build()
}
