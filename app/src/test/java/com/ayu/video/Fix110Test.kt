package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Fix110Test {
    @Test fun loadingZonesReserveTopAndBottom() {
        assertEquals(52, loadingZoneTopDp(embedded = true))
        assertEquals(72, loadingZoneBottomDp(embedded = true))
        assertEquals(56, loadingZoneTopDp(embedded = false))
        assertEquals(96, loadingZoneBottomDp(embedded = false))
        // 内嵌 16:9 约 202dp 高：中间区至少容下紧凑加载列 78dp
        assertTrue(202 - loadingZoneTopDp(true) - loadingZoneBottomDp(true) >= 78)
    }

    @Test fun searchGraceScalesWithBatches() {
        assertEquals(5000L, Repo.searchGraceMs(8, 4))
        assertEquals(20000L, Repo.searchGraceMs(30, 0))
        assertEquals(30000L, Repo.searchGraceMs(100, 100))
    }

    @Test fun nodeRunnerProvidesCatHostGlobals() {
        val src = java.io.File("src/main/java/com/ayu/video/NodeRuntime.kt").readText()
        assertTrue(src.contains("globalThis.catServerFactory"))
        assertTrue(src.contains("globalThis.catDartServerPort"))
        assertTrue(src.contains("start(hostConfig)"))
    }

    @Test fun embeddedPlayerRoundedFullscreenAndPipNotClipped() {
        assertEquals(24, playerCornerRadiusDp(embedded = true, isInPip = false))
        assertEquals(0, playerCornerRadiusDp(embedded = false, isInPip = false))
        assertEquals(0, playerCornerRadiusDp(embedded = true, isInPip = true))
    }
}
