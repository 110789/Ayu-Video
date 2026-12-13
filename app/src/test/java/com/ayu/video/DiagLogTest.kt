package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.17 D：诊断日志纯函数测试（不碰 Android、不碰文件）。 */
class DiagLogTest {

    @Test
    fun firstLine_takesFirstNonEmptyLine() {
        assertEquals(
            "全部源都播不了：",
            DiagLog.firstLine("全部源都播不了：\n暴风资源：连接超时\n影子资源：404"),
        )
        // 首行空白时跳到第一行非空行（整行返回，括号里的补充也算同一行）。
        assertEquals(
            "没有其他线路可换（已试过全部候选地址）",
            DiagLog.firstLine("\n  \n没有其他线路可换（已试过全部候选地址）"),
        )
        // 单行原样返回。
        assertEquals("直播流失败：连接超时", DiagLog.firstLine("直播流失败：连接超时"))
        // 空串给默认文案，不返回空。
        assertEquals("播放失败", DiagLog.firstLine(""))
        assertEquals("播放失败", DiagLog.firstLine("  \n  "))
    }

}
