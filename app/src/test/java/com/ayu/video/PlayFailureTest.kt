package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.23：播放失败分三类（DiagLog.classifyPlayFailure，纯函数）。
 * 用例取自代码里真实产出的原因写法（MacCms / Engines / PlayerScreen），
 * 不是编造的文案；分类错了会直接误导用户看错失败原因。
 */
class PlayFailureTest {

    @Test
    fun `player error carries mediaplayer code`() {
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.classifyPlayFailure("暴风影音：系统播放器失败 what=1 extra=-1004"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.classifyPlayFailure("系统播放器初始化失败：setDataSource failed"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.classifyPlayFailure("直播流失败：系统播放器失败 what=1 extra=-110"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.classifyPlayFailure("直播连接超时（45 秒无画面）"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.classifyPlayFailure("直播流已结束"),
        )
    }

    @Test
    fun `dead address verification failed or expired`() {
        assertEquals(
            DiagLog.PlayFailureKind.DEAD_ADDRESS,
            DiagLog.classifyPlayFailure("暴风影音：直链已失效：HTTP 404"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.DEAD_ADDRESS,
            DiagLog.classifyPlayFailure("解析接口「XX」返回的地址已失效：HTTP 403"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.DEAD_ADDRESS,
            DiagLog.classifyPlayFailure("页面解析找到的地址验活失败：连接超时"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.DEAD_ADDRESS,
            DiagLog.classifyPlayFailure("主列表 200，但首分片 HTTP 404：分片可能被拦截，换源试试"),
        )
    }

    @Test
    fun `no address from parse`() {
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("第3集播不了：解析没找到可播地址，可点重试或换线路"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("蜘蛛没有返回可播地址"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("解析接口「XX」返回的地址不是视频格式（播不了）：https://example.com/play/1"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("解析接口「XX」超时（8 秒）"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("解析接口「XX」HTTP 500"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("解析接口「XX」返回里没有可播地址"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("该集没有播放地址"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("详情加载失败"),
        )
        assertEquals(
            DiagLog.PlayFailureKind.NO_ADDRESS,
            DiagLog.classifyPlayFailure("源已删除，找不到该影片"),
        )
    }

    @Test
    fun `player marker wins over dead marker in one string`() {
        // 同一条原因里既有“已失效”又有播放器码：播放器码最明确，先判播放器。
        assertEquals(
            DiagLog.PlayFailureKind.PLAYER_ERROR,
            DiagLog.classifyPlayFailure("系统播放器失败 what=1 extra=-1004（上一直链已失效）"),
        )
    }

    @Test
    fun `unknown stays unknown`() {
        assertEquals(DiagLog.PlayFailureKind.UNKNOWN, DiagLog.classifyPlayFailure(""))
        assertEquals(DiagLog.PlayFailureKind.UNKNOWN, DiagLog.classifyPlayFailure("没有其他线路可换（已试过全部候选地址）"))
        assertEquals(DiagLog.PlayFailureKind.UNKNOWN, DiagLog.classifyPlayFailure("播放失败"))
        assertEquals("无法播放", DiagLog.PlayFailureKind.UNKNOWN.title)
        assertEquals("解析没有拿到可播地址", DiagLog.PlayFailureKind.NO_ADDRESS.title)
        assertEquals("拿到的地址已失效", DiagLog.PlayFailureKind.DEAD_ADDRESS.title)
        assertEquals("播放器报错", DiagLog.PlayFailureKind.PLAYER_ERROR.title)
    }
}
