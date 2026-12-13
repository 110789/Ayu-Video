package com.ayu.video

/**
 * v1.0.47 P2-4/P2-13：播放器会话状态（App 级持有者，内存级，不写盘）——
 * 外挂字幕与投屏目标不随 PlayerScreen 组合重建而丢失：内嵌 ⇄ 全屏交接
 * 时新屏进场从这里回填（本地是空的才回填），用户导入/清除字幕、连接/
 * 断开投屏时同步写回这里。
 *
 * 类型说明：subtitles 与 PlayerScreen 内的 subtitles 同型
 * （List<SubtitleCue>，见 Subtitle.kt）；castTarget 与 PlayerScreen
 * 内的 castTarget 同型（DlnaDevice，见 DlnaCast.kt）——DlnaDevice
 * 只是四个 String 字段（name/location/controlUrl/serviceType）的
 * data class，不带 socket/连接，App 级持有无资源泄漏问题。
 */
object PlayerSessionState {
    @Volatile
    var subtitles: List<SubtitleCue> = emptyList()

    @Volatile
    var subtitleName: String? = null

    @Volatile
    var castTarget: DlnaDevice? = null
}
