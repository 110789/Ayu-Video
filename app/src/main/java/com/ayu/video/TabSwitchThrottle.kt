package com.ayu.video

import android.os.SystemClock

/**
 * v1.0.18：底部 tab 切换节流（纯 Kotlin，可单测）。
 *
 * 150ms 内重复点按只执行第一次；150ms 后的一次点按（连点中的最后
 * 一次）正常执行。nowMs 可注入假时钟，供测试。
 * v1.0.43 P2-10 附带：默认时钟从壁钟 System.currentTimeMillis 改为
 * SystemClock.uptimeMillis——用户改系统时间不应影响节流（壁钟往回拨
 * 会把节流窗口拉长、往前拨会让连点全放行）。
 */
class TabSwitchThrottle(
    private val minIntervalMs: Long = 150L,
    private val nowMs: () -> Long = SystemClock::uptimeMillis,
) {
    private var lastAcceptedAtMs: Long? = null

    /** 本次点按是否放行（放行时更新上次放行时刻）。 */
    fun trySwitch(): Boolean {
        val now = nowMs()
        val last = lastAcceptedAtMs
        if (last != null && now - last < minIntervalMs) return false
        lastAcceptedAtMs = now
        return true
    }
}
