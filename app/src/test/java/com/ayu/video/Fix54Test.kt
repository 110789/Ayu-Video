package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.54：详情页一项回归（纯函数，不用 Compose 运行时）。
 * A：画中画显示模式——非 PiP 全量，PiP + 在播只留视频，PiP + 未在播只留黑底。
 * B（选集网格列数）已随 v1.0.55 的收起横滑 + 展开一起删掉，测试见 Fix55Test。
 */
class Fix54Test {

    @Test
    fun detailPipMode_notPip_full() {
        assertEquals(DetailPipMode.FULL, detailPipMode(false, false))
        assertEquals(DetailPipMode.FULL, detailPipMode(false, true))
    }

    @Test
    fun detailPipMode_pipPlaying_playerOnly() {
        assertEquals(DetailPipMode.PLAYER_ONLY, detailPipMode(true, true))
    }

    @Test
    fun detailPipMode_pipNotPlaying_black() {
        assertEquals(DetailPipMode.BLACK, detailPipMode(true, false))
    }
}
