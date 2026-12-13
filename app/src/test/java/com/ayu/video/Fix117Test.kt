package com.ayu.video

import android.view.TextureView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v1.0.117：播放进度按影片+集隔离，上一部拖动位置不串到下一部/下一集。 */
class Fix117Test {

    private class FakeEngine : PlayEngine {
        private var releasedFlag = false
        override fun load(url: String, startMs: Long): Boolean = !releasedFlag
        override fun play() {}
        override fun pause() {}
        override fun seekTo(ms: Long) {}
        override fun setSpeed(speed: Float) {}
        override fun position(): Long = 2_400_000L
        override fun duration(): Long = 3_600_000L
        override fun isPlaying(): Boolean = false
        override fun videoSize(): Pair<Int, Int> = 0 to 0
        override fun bufferedPercent(): Int = 0
        override fun isBuffering(): Boolean = false
        override fun attachTextureView(view: TextureView) {}
        override fun release() { releasedFlag = true }
        override fun rebindCallbacks(cb: EngineCallbacks) {}
        override fun isReleased(): Boolean = releasedFlag
    }

    @After
    fun cleanup() {
        try { SharedEngineHolder.releaseActiveEngine() } catch (_: Exception) {}
        InlineHandover.clear()
    }

    @Test
    fun newMovieFirstLoad_ignoresPreviousEnginePosition() {
        // 上一部拖到 40 分钟，共享引擎位置还在；新片无历史必须从 0。
        assertEquals(
            0L,
            decideIsolatedLoadStartMs(
                currentVideoId = "movie-b", currentEp = 1,
                lastLoadVideoId = "", lastLoadEp = -1,
                entryVideoId = "movie-b", entryEp = 1, entryStartMs = 0L,
                ownHistoryStartMs = 0L,
                enginePosMs = 2_400_000L, handoverPosMs = null,
            ),
        )
    }

    @Test
    fun newMovieWithOwnHistory_resumesOnlyOwnPosition() {
        assertEquals(
            600_000L,
            decideIsolatedLoadStartMs(
                currentVideoId = "movie-b", currentEp = 3,
                lastLoadVideoId = "", lastLoadEp = -1,
                entryVideoId = "movie-b", entryEp = 3, entryStartMs = 600_000L,
                ownHistoryStartMs = 600_000L,
                enginePosMs = 2_400_000L, handoverPosMs = 2_300_000L,
            ),
        )
    }

    @Test
    fun newEpisode_ignoresEntryAndPreviousEpisodePosition() {
        // 进页在第 5 集断点 30 分钟，页内换到第 6 集：无本集历史从 0。
        assertEquals(
            0L,
            decideIsolatedLoadStartMs(
                currentVideoId = "show-a", currentEp = 6,
                lastLoadVideoId = "show-a", lastLoadEp = 5,
                entryVideoId = "show-a", entryEp = 5, entryStartMs = 1_800_000L,
                ownHistoryStartMs = resumeStartMs(1_800_000L, 3_600_000L, 5, 6, true),
                enginePosMs = 1_800_000L, handoverPosMs = null,
            ),
        )
        // 切回历史集则续自己的断点。
        assertEquals(
            1_800_000L,
            decideIsolatedLoadStartMs(
                currentVideoId = "show-a", currentEp = 5,
                lastLoadVideoId = "show-a", lastLoadEp = 6,
                entryVideoId = "show-a", entryEp = 5, entryStartMs = 1_800_000L,
                ownHistoryStartMs = resumeStartMs(1_800_000L, 3_600_000L, 5, 5, true),
                enginePosMs = 120_000L, handoverPosMs = null,
            ),
        )
    }

    @Test
    fun sameMovieSameEpisodeLineSwitch_keepsCurrentPosition() {
        assertEquals(
            2_400_000L,
            decideIsolatedLoadStartMs(
                currentVideoId = "show-a", currentEp = 5,
                lastLoadVideoId = "show-a", lastLoadEp = 5,
                entryVideoId = "show-a", entryEp = 5, entryStartMs = 600_000L,
                ownHistoryStartMs = 600_000L,
                enginePosMs = 2_400_000L, handoverPosMs = 2_300_000L,
            ),
        )
        // 新引擎位置还没出时用同身份交接快照。
        assertEquals(
            2_300_000L,
            decideIsolatedLoadStartMs(
                currentVideoId = "show-a", currentEp = 5,
                lastLoadVideoId = "show-a", lastLoadEp = 5,
                entryVideoId = "show-a", entryEp = 5, entryStartMs = 600_000L,
                ownHistoryStartMs = 600_000L,
                enginePosMs = 0L, handoverPosMs = 2_300_000L,
            ),
        )
    }

    @Test
    fun liveAlwaysStartsAtZero() {
        assertEquals(0L, clampLoadStartMs(isLive = true, startMs = 2_400_000L, durationMs = 0L))
    }

    @Test
    fun sharedEngineReuse_requiresSameMovieAndEpisode() {
        val cb = EngineCallbacks()
        val url = "http://example.com/fix117.mp4"
        val key = SharedEngineHolder.engineKeyFor(url, "", emptyMap(), false, EngineKind.SYSTEM)
        val engine = SharedEngineHolder.acquire(key, cb) { _, _ -> FakeEngine() }.engine
        SharedEngineHolder.markLoaded(engine, url, "movie-a", 1)
        assertTrue(SharedEngineHolder.isLoadedWith(engine, url, "movie-a", 1))
        assertTrue(SharedEngineHolder.wasLoadedAs(engine, "movie-a", 1))
        // 同一地址换一部片/换一集都不能跳过 load 复用旧位置。
        assertFalse(SharedEngineHolder.isLoadedWith(engine, url, "movie-b", 1))
        assertFalse(SharedEngineHolder.isLoadedWith(engine, url, "movie-a", 2))
        assertFalse(SharedEngineHolder.wasLoadedAs(engine, "movie-b", 1))
    }

    @Test
    fun sourceGuards_identityWiring() {
        val player = listOf(
            File("app/src/main/java/com/ayu/video/PlayerScreen.kt"),
            File("src/main/java/com/ayu/video/PlayerScreen.kt"),
        ).first { it.exists() }.readText()
        assertTrue(player.contains("var lastLoadEp by remember { mutableIntStateOf(-1) }"))
        assertTrue(player.contains("decideIsolatedLoadStartMs("))
        assertTrue(player.contains("isLoadedWith(engine, playTarget.url, archiveVideoId, curEp)"))
        assertTrue(player.contains("markLoaded(engine, playTarget.url, archiveVideoId, curEp)"))
        assertTrue(player.contains("wasLoadedAs(engine, archiveVideoId, curEp)"))
        assertTrue(player.contains("wasLoadedAs(historyEngine, historyVideoId, epNo)"))
    }
}
