package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v1.0.119：播放器进度时间 B 同行（当前时间+进度条+总时长）。 */
class Fix119Test {

    @Test
    fun vod_showsCurrentAndTotal() {
        // 截图例：26:05 / 1:24:29
        assertEquals("26:05" to "1:24:29", seekTimeLabels(26 * 60_000L + 5_000L, 84 * 60_000L + 29_000L, false))
        assertEquals("00:00" to "45:00", seekTimeLabels(0L, 45 * 60_000L, false))
    }

    @Test
    fun live_showsElapsedAndLiveLabel() {
        assertEquals("12:34" to "直播", seekTimeLabels(12 * 60_000L + 34_000L, 0L, true))
        // 直播就算引擎报了假时长也不当总时长显示
        assertEquals("1:00:00" to "直播", seekTimeLabels(3_600_000L, 7_200_000L, true))
    }

    @Test
    fun vod_unknownDuration_showsPlaceholder() {
        assertEquals("00:07" to "--:--", seekTimeLabels(7_000L, 0L, false))
        assertEquals("00:00" to "--:--", seekTimeLabels(-5L, -1L, false))
    }

    @Test
    fun wiring_bothEmbeddedAndFullscreenPassLive() {
        val src = listOf(
            File("src/main/java/com/ayu/video/PlayerScreen.kt"),
            File("app/src/main/java/com/ayu/video/PlayerScreen.kt"),
        ).first { it.exists() }.readText()
        // 内嵌 thin 与整页两处都传 effLive，时间同行在共用节里画
        assertEquals(2, Regex("isLive = effLive").findAll(src).count())
        assertTrue(src.contains("seekTimeLabels(dragPos ?: pos, dur, isLive)"))
    }

    @Test
    fun actionRow_noDecodeKernel_settingsRetain() {
        fun read(rel: String) = listOf(File(rel), File("app/$rel")).first { it.exists() }.readText()
        val player = read("src/main/java/com/ayu/video/PlayerScreen.kt")
        assertTrue(!player.contains("FongMiControlCell(\"解码"))
        assertTrue(!player.contains("FongMiControlCell(\"内核"))
        val settings = read("src/main/java/com/ayu/video/SettingsScreens.kt")
        assertTrue(settings.contains("setPlayDecodeMode"))
        assertTrue(settings.contains("setPlayEngineMode"))
    }

    @Test
    fun cacheCaps_poster100_parse50_lruEvict() {
        assertEquals(100L * 1024 * 1024, POSTER_CACHE_MAX_BYTES)
        // 解析 = exo_cache + http_cache 合计 50MB
        assertEquals(50L * 1024 * 1024, ExoPlayerHolder.CACHE_MAX_BYTES + AppHttp.HTTP_CACHE_MAX_BYTES)
        fun read(rel: String) = listOf(File(rel), File("app/$rel")).first { it.exists() }.readText()
        assertTrue(read("src/main/java/com/ayu/video/MainActivity.kt")
            .contains("maxSizeBytes(POSTER_CACHE_MAX_BYTES)"))
        // Exo 两处建缓存都走 LRU 淘汰器（超限自动删旧）
        assertEquals(2, Regex("LeastRecentlyUsedCacheEvictor\\(CACHE_MAX_BYTES\\)")
            .findAll(read("src/main/java/com/ayu/video/ExoEngine.kt")).count())
    }
}
