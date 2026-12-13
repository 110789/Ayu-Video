package com.ayu.video

/**
 * v1.0.106：点播详情里播直播流的通用识别（虎牙|直播经点播详情、
 * 线路虎牙_阿里_flv、选集蓝光8M：能播但进度条几秒跑完就切源）。
 * 直播流被当点播时时长是假的（几秒/未知），按点播结束判定必然
 * 误切。识别后按直播处理：不拖进度、不跳过片头、进度跑完不切源、
 * 看门狗不按点播结束判定、慢但在播不切走，真断流才换线。
 */
object LiveStreamDetect {

    /** 地址/线路/标题形态提示：flv 直播流、live 路径、直播字样。 */
    fun hasLiveHint(url: String, vararg labels: String): Boolean {
        val u = url.trim().lowercase()
        if (u.startsWith("rtmp://") || u.startsWith("rtsp://")) return true
        val path = u.substringBefore('?').substringBefore('#')
        if (path.endsWith(".flv")) return true
        if (path.contains("/live/") || path.contains("_live") ||
            path.contains("live_") || u.contains("is_live=1") ||
            u.contains("islive=1")
        ) return true
        return labels.any {
            val l = it.lowercase()
            l.contains("直播") || l.contains("flv") || l.contains("live")
        }
    }

    /**
     * 时长异常判定（已起播、位置在前进时调用）：
     * - 无时长（dur<=0）且已播过 10 秒；
     * - 位置已超过总时长 5 秒还在播（假时长）；
     * - 总时长短得不像点播（<30 秒）且位置逼近/超过时长。
     * 正常点播（含短视频有真时长且位置未超时长）不误判：
     * 短视频 dur=20s、pos=10s 不触发第三条（pos<dur-2s）。
     */
    fun durationLooksLive(posMs: Long, durMs: Long, playing: Boolean): Boolean {
        if (!playing || posMs <= 0L) return false
        if (durMs <= 0L) return posMs > 10_000L
        if (posMs > durMs + 5_000L) return true
        if (durMs < 30_000L && posMs >= durMs - 2_000L) return true
        return false
    }

    fun isLiveLike(
        isLiveFlag: Boolean,
        url: String,
        labels: List<String>,
        posMs: Long,
        durMs: Long,
        playing: Boolean,
    ): Boolean = isLiveFlag || hasLiveHint(url, *labels.toTypedArray()) ||
        durationLooksLive(posMs, durMs, playing)
}
