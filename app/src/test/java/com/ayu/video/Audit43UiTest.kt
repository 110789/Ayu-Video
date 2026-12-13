package com.ayu.video

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.43 界面层（W3）回归单测：只测纯函数与可确定的行为，不启动
 * Compose、不碰 Repo 单例的可变状态（除非只读）。
 *
 * 覆盖：
 * - P0-5/P1-6：stableHash16（SHA-256 hex 前 16 字符）与新形态 id 的
 *   生成/识别（isLegacyUnplayableId、stableLiveVideoId、stableParseVideoId）；
 * - P0-5：findMacSourceForId（新形态按 api 哈希、旧形态按源名反查源）；
 * - P0-7：lastLiveChannelSurvives（频道是否还在当前直播分组里）；
 * - P0-6/P2-2：isUnfinishedHistory（未看完口径）与 resumeWatchCount、
 *   epgChannelKey（同 URL 不同名不再共享节目单）；
 * - P0-6/P0-4：deriveLastWatchedId（从 history 派生最后看的）与
 *   watchedAtMs 倒序；
 * - P0-7/P1-6：liveIdMatchesChannel（新 stableHash16 与旧 hashCode
 *   两种直播 id 形态都认）；
 * - P2-20：discoverDlnaDevices 取消后迅速结束（不拖到 deadline）。
 */
class Audit43UiTest {

    // ---------- stableHash16 / 新形态 id ----------

    @Test
    fun stableHash16_emptyIsSha256Prefix() {
        // SHA-256("") = e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855
        assertEquals("e3b0c44298fc1c14", stableHash16(""))
    }

    @Test
    fun stableHash16_is16HexAndDeterministic() {
        val a = stableHash16("https://example.com/api")
        val b = stableHash16("https://example.com/api")
        assertEquals(16, a.length)
        assertTrue(a.all { it in '0'..'9' || it in 'a'..'f' })
        assertEquals(a, b)
        assertNotEquals(a, stableHash16("https://example.com/other"))
    }

    @Test
    fun stableIds_haveNewShape() {
        val url = "http://192.168.1.2:8080/list.m3u"
        assertEquals("live:${stableHash16(url)}", stableLiveVideoId(url))
        assertEquals("parse-${stableHash16(url)}", stableParseVideoId(url))
        assertTrue(stableLiveVideoId(url).matches(Regex("^live:[0-9a-f]{16}$")))
        assertTrue(stableParseVideoId(url).matches(Regex("^parse-[0-9a-f]{16}$")))
    }

    @Test
    fun isLegacyUnplayableId_oldFormsAreUnplayable() {
        // 旧 web id 嵌源名+下标、旧 live/parse id 是 32 位 hashCode：无法从
        // key 还原地址，只能显示、不能播。
        assertTrue(isLegacyUnplayableId("web:某站:3:123456789"))
        assertTrue(isLegacyUnplayableId("live:123456789"))
        assertTrue(isLegacyUnplayableId("parse-123456789"))
        // 新形态可播（能反查）；mac id 不在此列（仍可按源名解析）。
        assertFalse(isLegacyUnplayableId("web:${stableHash16("http://x/y")}"))
        assertFalse(isLegacyUnplayableId("live:${stableHash16("http://x/y")}"))
        assertFalse(isLegacyUnplayableId("parse-${stableHash16("http://x/y")}"))
        assertFalse(isLegacyUnplayableId("mac:某站:123"))
        assertFalse(isLegacyUnplayableId("mac:${stableHash16("http://x/api")}:123"))
    }

    // ---------- findMacSourceForId ----------

    private fun sources() = listOf(
        VideoSource("A站", "https://a.example/api", "maccms", emptyList()),
        VideoSource("B站", "https://b.example/api", "maccms", emptyList()),
    )

    @Test
    fun findMacSourceForId_oldFormLooksUpByName() {
        val (src, vodId) = findMacSourceForId("mac:A站:123", sources())!!
        assertEquals("A站", src.name)
        assertEquals("123", vodId)
    }

    @Test
    fun findMacSourceForId_newFormLooksUpByApiHash() {
        val hash = stableHash16("https://b.example/api")
        val (src, vodId) = findMacSourceForId("mac:$hash:456", sources())!!
        assertEquals("B站", src.name)
        assertEquals("456", vodId)
    }

    @Test
    fun findMacSourceForId_vodIdMayContainColon() {
        val (_, vodId) = findMacSourceForId("mac:A站:12:34", sources())!!
        assertEquals("12:34", vodId)
    }

    @Test
    fun findMacSourceForId_unknownSourceReturnsNull() {
        assertNull(findMacSourceForId("mac:不存在:123", sources()))
        assertNull(findMacSourceForId("mac:${stableHash16("https://nope.example/")}:123", sources()))
        assertNull(findMacSourceForId("web:${stableHash16("http://x/")}", sources()))
        assertNull(findMacSourceForId("mac:", sources()))
    }

    // ---------- lastLiveChannelSurvives ----------

    private fun liveGroups() = listOf(
        BoxLiveGroup(
            "央视", "",
            listOf(
                BoxLiveChannel("CCTV1", "", "", "", listOf("http://a.example/cctv1.m3u8"), listOf("源1")),
                BoxLiveChannel("CCTV2", "", "", "", listOf("http://a.example/cctv2.m3u8"), listOf("源1")),
            ),
        ),
    )

    @Test
    fun lastLiveChannelSurvives_inGroupIsTrue() {
        val ch = LivePlaylist.LiveChannel("CCTV1", "http://a.example/cctv1.m3u8", "央视")
        assertTrue(lastLiveChannelSurvives(ch, liveGroups()))
    }

    @Test
    fun lastLiveChannelSurvives_deletedChannelIsFalse() {
        val ch = LivePlaylist.LiveChannel("已删频道", "http://a.example/gone.m3u8", "央视")
        assertFalse(lastLiveChannelSurvives(ch, liveGroups()))
    }

    @Test
    fun lastLiveChannelSurvives_nullIsTrue_emptyUrlIsFalse() {
        assertTrue(lastLiveChannelSurvives(null, liveGroups()))
        val ch = LivePlaylist.LiveChannel("无地址", "", "央视")
        assertFalse(lastLiveChannelSurvives(ch, liveGroups()))
    }

    // ---------- 未看完口径 / 派生 lastWatchedId / 排序 ----------

    private fun entry(id: String, posMs: Long, durMs: Long, watchedAtMs: Long = 0) =
        HistoryEntry(id, posMs, durMs, ep = 1, watchedAtMs = watchedAtMs)

    @Test
    fun isUnfinishedHistory_matchesResumeWatchCount() {
        assertTrue(isUnfinishedHistory(entry("a", 1000, 0))) // 总时长未知但有进度
        assertTrue(isUnfinishedHistory(entry("a", 1000, 60_000)))
        assertFalse(isUnfinishedHistory(entry("a", 55_000, 60_000))) // 剩不到 10 秒算看完
        assertFalse(isUnfinishedHistory(entry("a", 60_000, 60_000)))
        assertFalse(isUnfinishedHistory(entry("a", 0, 60_000))) // 没看过
        val list = listOf(
            entry("a", 1000, 60_000),
            entry("b", 55_000, 60_000),
            entry("c", 0, 60_000),
        )
        assertEquals(1, resumeWatchCount(list))
    }

    @Test
    fun deriveLastWatchedId_picksMaxWatchedAtMs() {
        val history = mapOf(
            "old" to entry("old", 1000, 60_000, watchedAtMs = 1000),
            "new" to entry("new", 1000, 60_000, watchedAtMs = 3000),
            "mid" to entry("mid", 1000, 60_000, watchedAtMs = 2000),
        )
        assertEquals("new", deriveLastWatchedId(history))
        assertEquals("", deriveLastWatchedId(emptyMap()))
        // 全部是老记录（watchedAtMs=0）时返回空，不指一个假的“最后看的”。
        val legacy = mapOf("x" to entry("x", 1000, 60_000, watchedAtMs = 0))
        assertEquals("", deriveLastWatchedId(legacy))
    }

    @Test
    fun historySortedByWatchedAtMs_descending() {
        val list = listOf(
            entry("a", 1000, 60_000, watchedAtMs = 1000),
            entry("b", 1000, 60_000, watchedAtMs = 3000),
            entry("c", 1000, 60_000, watchedAtMs = 0),
        ).sortedByDescending { it.watchedAtMs }
        assertEquals(listOf("b", "a", "c"), list.map { it.videoId })
    }

    // ---------- EPG key / 直播 id 双形态 ----------

    @Test
    fun epgChannelKey_sameUrlDifferentNameIsDifferent() {
        val a = LivePlaylist.LiveChannel("CCTV-1", "http://x/stream", "央视")
        val b = LivePlaylist.LiveChannel("央视 1", "http://x/stream", "央视")
        assertNotEquals(epgChannelKey(a), epgChannelKey(b))
        assertEquals(epgChannelKey(a), epgChannelKey(a.copy()))
    }

    @Test
    fun liveIdMatchesChannel_acceptsBothIdForms() {
        val ch = LivePlaylist.LiveChannel("CCTV1", "http://a.example/cctv1.m3u8", "央视")
        assertTrue(liveIdMatchesChannel(ch, stableLiveVideoId(ch.url)))
        assertTrue(liveIdMatchesChannel(ch, "live:${ch.url.hashCode()}"))
        assertFalse(liveIdMatchesChannel(ch, stableLiveVideoId("http://a.example/other.m3u8")))
        assertFalse(liveIdMatchesChannel(ch, "live:0000000000000000"))
    }

    // ---------- P2-20：投屏发现可取消 ----------

    @Test(timeout = 60_000)
    fun discoverDlnaDevices_cancelStopsQuickly() = runBlocking {
        // 120 秒超时的发现：500ms 后取消，应在数秒内结束（旧实现会把
        // CancellationException 吞掉、拖到 deadline 才返回）。
        // 注：沙箱里组播发送若直接失败，发现会提前正常返回，测试同样通过
        // （断言只要求“取消后不拖延”，不要求“一定收到过回包”）。
        val job = launch(Dispatchers.IO) { discoverDlnaDevices(timeoutMs = 120_000) }
        delay(500)
        val start = System.currentTimeMillis()
        job.cancel()
        job.join()
        val elapsed = System.currentTimeMillis() - start
        assertTrue("取消后应在 20 秒内结束，实际 ${elapsed}ms", elapsed < 20_000)
        assertTrue(job.isCompleted)
    }
}
