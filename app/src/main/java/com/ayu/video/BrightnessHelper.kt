package com.ayu.video

/**
 * v1.0.16 P0-2：播放器亮度基线/增量换算（纯 Kotlin，不依赖 Android，可 JVM 单测）。
 *
 * 根因（用户 2026-12-07 反馈“打开软件时屏幕会变得很亮”）：亮度手势的基线
 * 是写死的 0.6f——用户系统亮度如果是 0.15（晚上），左半屏随便一滑就把窗口
 * 亮度抬到 0.6 附近，屏幕突然变亮；退出播放器时又从不恢复亮度，窗口亮度
 * 一直留在 0.6，直到进程死掉。
 *
 * 修法：进播放器不许擅自抬高亮度——进场时只读当前亮度作基线（窗口值优先，
 * -1 表示跟随系统时读系统亮度 /255），不写窗口；只有用户上下滑手势才改
 * 亮度（相对基线/当前值增减）；退出时恢复进场前的亮度值（-1 就恢复 -1）。
 * 本文件只做纯换算（无写副作用）：读/写 window 的事在 PlayerScreen 接线。
 */
object BrightnessHelper {

    /** 手势能调到的最暗（与旧 applyBrightness 的下限一致：低于 0.1 几乎看不见） */
    const val MIN_BRIGHTNESS = 0.1f
    const val MAX_BRIGHTNESS = 1f

    /**
     * 进场基线：窗口已设定亮度（>= 0）优先；-1 表示跟随系统时取系统亮度 /255。
     * 系统亮度非法时按 128（约一半）兜底。只读不写。
     */
    fun resolveBaseline(windowBrightness: Float, systemBrightness: Int): Float {
        // v1.0.43 P2-22：下限与 MIN_BRIGHTNESS 统一为 0.1f——以前这里
        // 用 0.01f，基线 0.01 的亮度一滑手势就被 applyDelta 夹回 0.1，
        // 首次拖动会跳变。
        if (windowBrightness >= 0f) return windowBrightness.coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
        val sys = systemBrightness.coerceIn(0, 255)
        return (sys / 255f).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)
    }

    /** 手势增量：相对当前值增减（不跳变），夹到手势允许范围。只做换算，不写 window。 */
    fun applyDelta(current: Float, delta: Float): Float =
        (current + delta).coerceIn(MIN_BRIGHTNESS, MAX_BRIGHTNESS)

    fun percentText(brightness: Float): String =
        "${(brightness.coerceIn(0f, 1f) * 100).toInt()}%"
}
