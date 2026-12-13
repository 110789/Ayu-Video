package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.105：Node 500 上游分类与重试口径。
 * 桌面实跑公开 bundle 对照：太奇 timeout、伊影证书过期、黄人慢但通——
 * 500 是站上游连不上，不是协议错。
 */
class Fix105NodeUpstreamTest {

    @Test
    fun upstreamErrorsClassified() {
        assertTrue(NodeConfig.isUpstreamNetworkError(500, "socket hang up"))
        assertTrue(NodeConfig.isUpstreamNetworkError(500, "read ECONNRESET"))
        assertTrue(NodeConfig.isUpstreamNetworkError(500, "timeout of 20000ms exceeded"))
        assertTrue(NodeConfig.isUpstreamNetworkError(500, "certificate has expired"))
        assertFalse(NodeConfig.isUpstreamNetworkError(404, "socket hang up"))
        assertFalse(NodeConfig.isUpstreamNetworkError(500, "Cannot read properties of undefined"))
    }

    @Test
    fun retryOnlyFastReset() {
        assertTrue(NodeConfig.shouldRetryNodeCall(500, "socket hang up", 800))
        assertTrue(NodeConfig.shouldRetryNodeCall(500, "read ECONNRESET", 3_000))
        // 等满 bundle 内部 20 秒超时的不重试，避免双倍等待。
        assertFalse(NodeConfig.shouldRetryNodeCall(500, "timeout of 20000ms exceeded", 20_000))
        assertFalse(NodeConfig.shouldRetryNodeCall(500, "socket hang up", 20_000))
        // 证书过期重试没用。
        assertFalse(NodeConfig.shouldRetryNodeCall(500, "certificate has expired", 1_000))
    }

    @Test
    fun updateDecisionLogic() {
        assertEquals(
            NodeConfig.UpdateDecision.UP_TO_DATE,
            NodeConfig.updateDecision("abc123", "ABC123"),
        )
        assertEquals(
            NodeConfig.UpdateDecision.UPDATE_AVAILABLE,
            NodeConfig.updateDecision("abc123", "def456"),
        )
        assertEquals(
            NodeConfig.UpdateDecision.NO_LOCAL,
            NodeConfig.updateDecision("", "def456"),
        )
    }

    @Test
    fun errorMessageHonest() {
        assertEquals(
            "站上游连不上（socket hang up），稍后重试或换站",
            NodeConfig.nodeErrorMessage(500, "/spider/x/3/home", "socket hang up"),
        )
        assertEquals(
            "Node 源接口 HTTP 404：/spider/x/3/home（Not Found）",
            NodeConfig.nodeErrorMessage(404, "/spider/x/3/home", "Not Found"),
        )
    }
}
