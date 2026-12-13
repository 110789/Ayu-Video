package com.ayu.video

/**
 * v1.0.40：播放器实时网速表（加载时画在转圈下面）。
 *
 * 测的是真正流进播放器的字节，不是估算：
 * - 点播（系统内核 / Exo 经 LocalProxy）：LocalProxy 转发分片时按块记；
 * - 直播与 Exo 直连：ExoPlayerHolder 自建的 DefaultBandwidthMeter 每次
 *   采样（onBandwidthSample）把实测字节数喂进来。
 * 直播不走磁盘缓存，点播 Exo 的缓存命中读盘也会进采样——加载时缓存
 * 命中本来就瞬间出画面，转圈几乎不出现，误读可忽略。
 * 0 不显示：直连 mp4 不走代理、Exo 还没采到样时，界面只写“正在加载…”。
 * v1.0.41：上面两路都够不着的直连点播（mp4 / 无鉴权 m3u8 经系统内核
 * 直播）加 UID 流量兜底——加载时读 TrafficStats.getUidRxBytes 的
 * 增量（整 App 收到的字节，加载期间基本就是视频流），没采到样才用它；
 * 不改播放链路（全走 LocalProxy 会让每片都重建连接、更慢）。
 */
object PlaybackSpeedMeter {
    private const val WINDOW_MS = 2000L
    private const val KEEP_MS = 3000L

    private val lock = Any()
    private val samples = ArrayDeque<Pair<Long, Long>>()

    /**
     * v1.0.47 P2-19：采样时间改 SystemClock.uptimeMillis()（单调时钟，
     * 不受系统时间跳变影响）——以前用壁钟，网络对时拨动会拉偏速率。
     * JVM 单元测试里 SystemClock 是 android stub（调了抛异常），这里
     * 兜底回壁钟，保证纯 JVM 测试仍能跑；真机上永远走 uptimeMillis。
     */
    internal fun nowMs(): Long = try {
        android.os.SystemClock.uptimeMillis()
    } catch (_: Exception) {
        System.currentTimeMillis()
    }

    fun addBytes(n: Long) {
        if (n <= 0) return
        val now = nowMs()
        synchronized(lock) {
            samples.addLast(now to n)
            dropOlderLocked(now)
        }
    }

    fun reset() {
        synchronized(lock) { samples.clear() }
    }

    fun bytesPerSecond(nowMs: Long = nowMs()): Long {
        val cutoff: Long
        val total: Long
        val oldest: Long
        synchronized(lock) {
            dropOlderLocked(nowMs)
            cutoff = nowMs - WINDOW_MS
            val inWindow = samples.filter { it.first >= cutoff }
            total = inWindow.sumOf { it.second }
            oldest = inWindow.firstOrNull()?.first ?: nowMs
        }
        if (total <= 0) return 0
        // v1.0.43 P2-22：分母按实际采样跨度算——以前固定除 2000ms，
        // 采样不足 2 秒时低估（如 0.5 秒进了 4096 字节只报 2048 B/s，
        // 实际是 8192 B/s）。跨度 < 100ms 视为无有效跨度（单笔采样或
        // 同毫秒多笔，瞬时率无意义且会抖动），按满窗口算——既防除零，
        // 也保住单笔采样的旧行为（4096 字节 → 2048 B/s）。
        val span = (nowMs - oldest).coerceAtMost(WINDOW_MS)
        val denom = if (span < 100L) WINDOW_MS else span
        return total * 1000 / denom
    }

    private fun dropOlderLocked(nowMs: Long) {
        val cutoff = nowMs - KEEP_MS
        while (samples.isNotEmpty() && samples.first().first < cutoff) {
            samples.removeFirst()
        }
    }

    /** UID 流量兜底：两次 TrafficStats 采样之间的平均速率（B/s）。
     * 采样无效（不支持返回 -1、时间没前进、字节回落）返回 0。纯函数，可测。
     * v1.0.47 P2-19：prevMs/curMs 一律用 uptimeMillis（调用方同步改，
     * 见 PlayerScreen 的 UID 循环）——壁钟跳变会拉偏速率；另注意它统计
     * 的是全 App 流量（海报/EPG/解析都算在内），只在计速器长期无采样时
     * 才用，加载一开始就要打基线、窗口收紧到加载过程。 */
    fun uidBytesPerSecond(prevBytes: Long, prevMs: Long, curBytes: Long, curMs: Long): Long {
        if (prevBytes < 0 || curBytes < 0 || curMs <= prevMs) return 0
        val delta = curBytes - prevBytes
        if (delta < 0) return 0
        return delta * 1000 / (curMs - prevMs)
    }

    /** 0 → ""（调用方不显示速度）；其余按 B/s、KB/s、MB/s 一位小数。 */
    fun formatSpeed(bps: Long): String = when {
        bps <= 0 -> ""
        bps < 1024 -> "$bps B/s"
        bps < 1024 * 1024 -> "%.1f KB/s".format(java.util.Locale.US, bps / 1024.0)
        else -> "%.1f MB/s".format(java.util.Locale.US, bps / (1024.0 * 1024.0))
    }
}
