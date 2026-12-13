package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v1.0.116 全量审查整合：安全可回归项纯函数 + 源码守卫。 */
class Fix116Test {

    private fun src(name: String): String = listOf(
        File("app/src/main/java/com/ayu/video/$name"),
        File("src/main/java/com/ayu/video/$name"),
    ).firstOrNull { it.exists() }?.readText() ?: throw IllegalStateException("找不到 $name")

    @Test
    fun jsonHttpTimeoutFloor() {
        // 第一级 4 秒预算不再被压到 1.5 秒。
        assertEquals(3_000L, MacCms.jsonParseHttpTimeoutMs(4_000L))
        assertEquals(5_500L, MacCms.jsonParseHttpTimeoutMs(8_000L))
        assertEquals(2_000L, MacCms.jsonParseHttpTimeoutMs(2_000L))
    }

    @Test
    fun verifyHtmlNotAlive() {
        val html = MacCms.classifyVerifyResponse(200, false, "text/html", "<html>login</html>")
        assertEquals(MacCms.VerifyVerdict.UNCERTAIN, html.verdict)
        val mp4 = MacCms.classifyVerifyResponse(200, false, "video/mp4", "")
        assertEquals(MacCms.VerifyVerdict.ALIVE, mp4.verdict)
        val dead = MacCms.classifyVerifyResponse(404, false, "text/html", "<html>")
        assertEquals(MacCms.VerifyVerdict.DEAD, dead.verdict)
    }

    @Test
    fun nodeOriginOnly() {
        assertTrue(isNodeOriginUrl("http://127.0.0.1:9988/play/x", "http://127.0.0.1:9988"))
        assertFalse(isNodeOriginUrl("http://127.0.0.1:8080/play/x", "http://127.0.0.1:9988"))
        assertFalse(isNodeOriginUrl("http://127.0.0.1:9988.evil.com/x", "http://127.0.0.1:9988"))
        assertFalse(isNodeOriginUrl("https://example.com/x", "http://127.0.0.1:9988"))
    }

    @Test
    fun liveDetectNarrowed() {
        assertFalse(LiveStreamDetect.durationLooksLive(15_000, 0, true))
        assertTrue(LiveStreamDetect.durationLooksLive(35_000, 0, true))
        assertFalse(LiveStreamDetect.durationLooksLive(19_000, 20_000, true))
        assertFalse(LiveStreamDetect.hasLiveHint("https://x/movie.mp4", "Alive"))
        assertTrue(LiveStreamDetect.hasLiveHint("https://x/movie.mp4", "虎牙_live"))
    }

    @Test
    fun orientationResumeGuard() {
        assertTrue(shouldResumeAfterOrientation(false, false, false, null, false, false))
        assertFalse(shouldResumeAfterOrientation(true, false, false, null, false, false))
        assertFalse(shouldResumeAfterOrientation(false, false, true, null, false, false))
        assertFalse(shouldResumeAfterOrientation(false, false, false, "err", false, false))
        assertFalse(shouldResumeAfterOrientation(false, true, false, null, false, false))
    }

    @Test
    fun appUpdateSafeNameAndCap() {
        assertEquals("a.apk", AppUpdate.safeApkFileName("../../a.apk", "1.0.116"))
        assertEquals("Ayu-Video-1.0.116.apk", AppUpdate.safeApkFileName("../evil", "1.0.116"))
        assertTrue(AppUpdate.downloadCapBytes(0) in 1..(256L * 1024 * 1024))
        assertEquals(2_000_000L + 1024 * 1024, AppUpdate.downloadCapBytes(2_000_000L))
    }

    @Test
    fun liveProbeAuthNotDead() {
        assertEquals(ProbeVerdict.UNKNOWN, probeHttpVerdict(401).verdict)
        assertEquals(ProbeVerdict.UNKNOWN, probeHttpVerdict(403).verdict)
        assertEquals(ProbeVerdict.UNKNOWN, probeHttpVerdict(429).verdict)
        assertEquals(ProbeVerdict.UNPLAYABLE, probeHttpVerdict(404).verdict)
        assertEquals(ProbeVerdict.UNKNOWN, probeHttpVerdict(503).verdict)
    }

    @Test
    fun backupRejectsNaN() {
        assertNull(Backup.parse("""{"sources":[],"parses":[],"favs":[],"history":{"a":{"pos":NaN}},"display":""}"""))
        assertTrue(Backup.hasNonFiniteNumber(Double.NaN))
        assertTrue(Backup.hasNonFiniteNumber(Double.POSITIVE_INFINITY))
        assertFalse(Backup.hasNonFiniteNumber(org.json.JSONObject("""{"x":1.5}""")))
    }

    @Test
    fun upstreamValidation() {
        assertTrue(AppSettings.validUpstream("node", "https://example.com/x.js"))
        assertTrue(AppSettings.validUpstream("node", ""))
        assertFalse(AppSettings.validUpstream("node", "file:///etc/passwd"))
        assertFalse(AppSettings.validUpstream("bad id!", "https://example.com/x"))
        assertFalse(AppSettings.validUpstream("node", "http://127.0.0.1:8080/x"))
    }

    @Test
    fun localProxyHeaderCleaning() {
        val cleaned = LocalProxy.cleanProxyHeaders(
            mapOf(
                "Referer" to "https://example.com/\r\nInjected: 1",
                "Host" to "evil",
                "Content-Length" to "999",
                "Bad Name" to "x",
                "Cookie" to "a=b",
            ),
        )
        assertEquals(setOf("Referer", "Cookie"), cleaned.keys)
        assertFalse(cleaned.getValue("Referer").contains("\r"))
        assertFalse(cleaned.getValue("Referer").contains("\n"))
    }

    @Test
    fun cacheWhitelist() {
        assertEquals(listOf("coil", "http_cache", "exo_cache", "bt"), Repo.clearableCacheDirNames())
    }

    @Test
    fun sourceGuards() {
        val store = src("Store.kt")
        // JS 蜘蛛补 ensureSpiderResolver、vipFlags 真传、删源补 Py、限并发
        assertTrue(store.contains("return@withContext jsSpider"))
        assertTrue(store.indexOf("ensureSpiderResolver()", store.indexOf("JsSpiderCache.spiderFor")) <
            store.indexOf("return@withContext jsSpider"))
        assertTrue(store.contains("spider.playerContent(flag, epUrl, vipFlags)"))
        assertTrue(store.contains("PySpiderCache.release(s.key)"))
        assertTrue(store.contains("Semaphore(FIND_SAME_TITLE_CONCURRENCY)"))
        val mac = src("MacCms.kt")
        assertTrue(mac.contains("if (acquired) gate.release()"))
        val player = src("PlayerScreen.kt")
        assertFalse(player.contains("centerFlash"))
        assertFalse(player.contains("fun seekBy"))
        assertFalse(player.contains("PlayerTimeLabel("))
        assertTrue(player.contains("consumePendingHealth()"))
        assertTrue(player.contains("pendingHealthGen == switchGeneration"))
        assertTrue(player.contains("failedTargetEp"))
        assertTrue(player.contains("entryOrientation"))
        val my = src("MyScreen.kt")
        assertFalse(my.contains("fun MyMainPage"))
        assertFalse(my.contains("fun MyScreen("))
    }
}
