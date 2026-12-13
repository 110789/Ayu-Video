package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.93：以 v1.0.89 为基线修复完善视频解析。新增偏差修复：
 * 竞速限并发 8 时按 orderRaceEndpoints 排队，显式 flag 点名与
 * 通用 type 1 JSON 接口先跑，不被慢 type 0 嗅探接口堵在队尾；
 * flag 只排顺序不作准入门，不匹配接口仍在队内兜底。
 */
class Fix93Test {

    private fun ep(name: String, type: Int, flags: List<String> = emptyList()) =
        MacCms.ParseEndpoint(name = name, url = "https://example.com/$name", type = type, flags = flags)

    @Test
    fun order_explicitFlagAndJsonFirst_mismatchedLast() {
        val eps = listOf(
            ep("web0", 0),
            ep("mismatch", 1, listOf("youku")),
            ep("json1", 1),
            ep("named", 0, listOf("jjm3u8")),
            ep("agg2", 2),
            ep("json2", 1),
        )
        val ordered = MacCms.orderRaceEndpoints(eps, "jjm3u8").map { it.name }
        assertEquals(
            listOf("named", "json1", "json2", "agg2", "web0", "mismatch"),
            ordered,
        )
    }

    @Test
    fun order_noFlagKeepsUniversalByType() {
        val eps = listOf(ep("web", 0), ep("json", 1), ep("named", 1, listOf("qq")))
        val ordered = MacCms.orderRaceEndpoints(eps, "").map { it.name }
        // 无线路 flag 时点名接口排最后兜底，不被排除。
        assertEquals(listOf("json", "web", "named"), ordered)
    }

    @Test
    fun verify_only404And410Dead() {
        assertEquals(
            MacCms.VerifyVerdict.DEAD,
            MacCms.classifyVerifyResponse(404, true, null, "").verdict,
        )
        assertEquals(
            MacCms.VerifyVerdict.DEAD,
            MacCms.classifyVerifyResponse(410, true, null, "").verdict,
        )
        for (code in listOf(401, 403, 416, 500, 503)) {
            assertEquals(
                "HTTP $code 应为不确定 fail-open",
                MacCms.VerifyVerdict.UNCERTAIN,
                MacCms.classifyVerifyResponse(code, true, null, "").verdict,
            )
        }
    }

    @Test
    fun settingsTap_entryGuardBlocksNavigationTapLeak() {
        // 进页同一次点按的抬起事件（0~数十 ms）不接受，不弹窗不改值。
        assertFalse(shouldAcceptSettingsTap(1_000L, 1_000L))
        assertFalse(shouldAcceptSettingsTap(1_000L, 1_200L))
        assertFalse(shouldAcceptSettingsTap(1_000L, 1_449L))
        // 守卫期后用户真点那一行才接受。
        assertTrue(shouldAcceptSettingsTap(1_000L, 1_450L))
        assertTrue(shouldAcceptSettingsTap(1_000L, 5_000L))
    }
}
