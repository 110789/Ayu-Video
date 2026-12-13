package com.ayu.video

import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.47 审计修复单测（H2 片区：解析/蜘蛛/EPG/直播探针）。
 * 只测纯 JVM 部分（不发网络、不用 Android Context）：
 * P1-5 drpy 脚本名、P0-4 prepareJar per-file 锁、P1-3 解析缓存键分 headers、
 * P1-10 EPG 北京时间、P2-3 TS 双同步字节、P2-11 TXT 行清 pending、
 * P2-16 JSON 自身 date 字段、P2-9 JsStore 64KB 上限、P2-1 diskWrite 原子写盘。
 * 需网络/Context 的项（P0-3 缓存实例、P1-1/P1-2 重定向复检、P1-4 缓存重下、
 * P1-11/P1-12 总预算、P1-13 空节目单不缓存）不在此测，见汇报。
 */
class Audit47SourcesTest {

    // ---------- P1-5：嵌套 ZIP 里的 drpy 脚本名（读侧与写侧一致） ----------

    @Test
    fun scriptFileNameFor_drpyNestedFolderTakesLastSegment() {
        // 写侧 saveDrpyScript("folder/player.js") 存成 player.js，
        // 读侧以前算成 folderplayer.js，站加了永远找不到脚本。
        assertEquals("player.js", JsSpider.scriptFileNameFor("drpy://folder/player"))
        assertEquals("player.js", JsSpider.scriptFileNameFor("drpy://folder/sub/player.js"))
        assertEquals("player.js", JsSpider.scriptFileNameFor("drpy://player.js"))
        assertEquals("mysite.js", JsSpider.scriptFileNameFor("drpy://folder/mysite"))
    }

    // ---------- P0-4：prepareJar per-file 锁 ----------

    @Test
    fun prepareJarLockFor_sameFileNameSameLock() {
        val a1 = SpiderJarLoader.prepareJarLockFor("abc123.jar")
        val a2 = SpiderJarLoader.prepareJarLockFor("abc123.jar")
        assertSame(a1, a2)
        assertNotSame(a1, SpiderJarLoader.prepareJarLockFor("def456.jar"))
    }

    @Test
    fun prepareJarLockFor_lockSerializesConcurrentUse() {
        // 10 路并行在同一 fileName 的锁内各 +1：锁有效时计数必为 10，
        // 锁失效（每次返回不同对象）时仍为 10 但靠的不是锁——这里只验
        // “锁对象同一 + synchronized 串行不丢数”的基本盘；真正的 10 路
        // 并行 prepareJar（同 spiderField 全返回同一 Ok 且 md5 正确）
        // 需 Context + 网络，在真机/集成环境验。
        val lock = SpiderJarLoader.prepareJarLockFor("concurrent-test.jar")
        var count = 0
        val threads = (1..10).map {
            Thread {
                synchronized(lock) {
                    val cur = count
                    Thread.sleep(2)
                    count = cur + 1
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(5000) }
        assertEquals(10, count)
    }

    // ---------- P1-3：解析缓存键分 headers ----------

    @Test
    fun resolveCacheKey_emptyHeadersKeepsOldKey() {
        val raw = "https://example.com/play/a47-1"
        assertEquals(raw, MacCms.resolveCacheKey(raw))
        assertEquals(raw, MacCms.resolveCacheKey(raw, emptyMap()))
    }

    @Test
    fun resolveCacheKey_differentHeadersDifferentKeys() {
        val raw = "https://example.com/play/a47-2"
        val r1 = mapOf("Referer" to "https://a.example.com/")
        val r2 = mapOf("Referer" to "https://b.example.com/")
        assertTrue(MacCms.resolveCacheKey(raw, r1) != MacCms.resolveCacheKey(raw, r2))
        // 同一份 headers 换顺序，key 不变。
        val h1 = mapOf("Referer" to "https://a.example.com/", "Cookie" to "x=1")
        val h2 = mapOf("Cookie" to "x=1", "Referer" to "https://a.example.com/")
        assertEquals(MacCms.resolveCacheKey(raw, h1), MacCms.resolveCacheKey(raw, h2))
    }

    @Test
    fun resolveCache_headersIsolated() {
        val raw = "https://example.com/play/a47-3"
        val r1 = mapOf("Referer" to "https://a.example.com/")
        val r2 = mapOf("Referer" to "https://b.example.com/")
        val play1 = MacCms.ResolvedPlay("https://cdn.example.com/a47-r1.m3u8", "", "R1", r1)
        MacCms.resolveCachePut(raw, play1, r1)
        assertTrue(MacCms.resolveCacheGet(raw, r1)?.url?.contains("127.0.0.1") == true)
        // 另一套 headers 命中不了 R1 的缓存（以前会带错 Referer 被 403）。
        assertNull(MacCms.resolveCacheGet(raw, r2))
        assertNull(MacCms.resolveCacheGet(raw))
    }

    // ---------- P1-10：EPG 时间默认按北京时间 ----------

    @Test
    fun parseJsonTime_hhmmDefaultsToBeijingEvenOnUtcDevice() {
        val prev = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val day = LocalDate.of(2026, 12, 8)
            val got = Epg.parseJsonTime("08:30", day)
            val expected = ZonedDateTime.of(2026, 12, 8, 8, 30, 0, 0, ZoneId.of("Asia/Shanghai"))
                .toInstant().toEpochMilli()
            assertEquals(expected, got)
            // 显式传 UTC 时按 UTC 算（参数透传本身没断）。
            val utc = Epg.parseJsonTime("08:30", day, ZoneId.of("UTC"))
            val expectedUtc = ZonedDateTime.of(2026, 12, 8, 8, 30, 0, 0, ZoneId.of("UTC"))
                .toInstant().toEpochMilli()
            assertEquals(expectedUtc, utc)
            // 无时区的完整时间戳同样按传入时区（默认北京时间）。
            val full = Epg.parseJsonTime("2026-12-08 08:30:00", day)
            assertEquals(expected, full)
        } finally {
            TimeZone.setDefault(prev)
        }
    }

    // ---------- P2-3：TS 流要双同步字节 ----------

    @Test
    fun classifyPlayableBytes_tsNeedsTwoSyncBytes() {
        val ts = ByteArray(256) { 0 }
        ts[0] = 0x47
        ts[188] = 0x47
        assertEquals(ProbeVerdict.PLAYABLE, classifyPlayableBytes(ts, null).verdict)
        // 只有首字节是 0x47（G 开头的纯文本，如 GET 回显）不再判 TS。
        val text = "GET /index.m3u8 HTTP/1.1\r\nHost: example.com\r\n\r\n"
            .toByteArray(Charsets.US_ASCII)
        assertFalse(classifyPlayableBytes(text, null).verdict == ProbeVerdict.PLAYABLE)
        // 短于 189 字节、只有首字节同步也不判 TS。
        val short = ByteArray(100) { 0 }
        short[0] = 0x47
        assertFalse(classifyPlayableBytes(short, null).verdict == ProbeVerdict.PLAYABLE)
        // 第二同步字节不对也不判 TS。
        val badSecond = ByteArray(256) { 0 }
        badSecond[0] = 0x47
        assertFalse(classifyPlayableBytes(badSecond, null).verdict == ProbeVerdict.PLAYABLE)
    }

    // ---------- P2-11：TXT 行不清理 pendingName/pendingTvgId 会串台标 ----------

    @Test
    fun livePlaylist_mixedM3uTxtDoesNotLeakPendingName() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视",CCTV-1
            CCTV-1,http://example.com/a.m3u8
            http://example.com/b.m3u8
        """.trimIndent()
        val channels = LivePlaylist.parse(text, "默认")
        assertEquals(2, channels.size)
        assertEquals("CCTV-1", channels[0].name)
        assertEquals("http://example.com/a.m3u8", channels[0].url)
        // 裸地址行不再沿用上一个 #EXTINF 的名字与 tvg-id。
        assertEquals("http://example.com/b.m3u8", channels[1].url)
        assertTrue(channels[1].name != "CCTV-1")
        assertEquals("", channels[1].tvgId)
        assertEquals("默认", channels[1].group)
    }

    @Test
    fun livePlaylist_garbageLineClearsPending() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-id="cctv1" tvg-name="CCTV-1" group-title="央视",CCTV-1
            这是一行垃圾
            http://example.com/c.m3u8
        """.trimIndent()
        val channels = LivePlaylist.parse(text, "默认")
        assertEquals(1, channels.size)
        assertTrue(channels[0].name != "CCTV-1")
        assertEquals("", channels[0].tvgId)
    }

    // ---------- P2-16：数组/map 形态读 JSON 自身的 date 字段 ----------

    @Test
    fun parseJson_mapShapeUsesRootDate() {
        val day = LocalDate.of(2026, 12, 8)
        val json = """{"date": "2026-12-09", "cctv1": [{"title": "A", "start": "01:00", "end": "02:00"}]}"""
        val (_, programmes) = Epg.parseJson(json, "", null, day)
        assertEquals(1, programmes.size)
        val zoned = java.time.Instant.ofEpochMilli(programmes[0].startMs)
            .atZone(ZoneId.of("Asia/Shanghai"))
        assertEquals(9, zoned.dayOfMonth)
        assertEquals(1, zoned.hour)
    }

    @Test
    fun parseJson_dataWrappedArrayUsesRootDate() {
        val day = LocalDate.of(2026, 12, 8)
        val json = """{"date": "2026-12-09", "data": [{"channel": "cctv1", "title": "A", "start": "01:00", "end": "02:00"}]}"""
        val (_, programmes) = Epg.parseJson(json, "", null, day)
        assertEquals(1, programmes.size)
        val zoned = java.time.Instant.ofEpochMilli(programmes[0].startMs)
            .atZone(ZoneId.of("Asia/Shanghai"))
        assertEquals(9, zoned.dayOfMonth)
    }

    @Test
    fun parseJson_urlDayStillWinsOverRootDate() {
        val day = LocalDate.of(2026, 12, 8)
        val urlDay = LocalDate.of(2026, 12, 10)
        val json = """{"date": "2026-12-09", "cctv1": [{"title": "A", "start": "01:00", "end": "02:00"}]}"""
        val (_, programmes) = Epg.parseJson(json, "", urlDay, day)
        assertEquals(1, programmes.size)
        val zoned = java.time.Instant.ofEpochMilli(programmes[0].startMs)
            .atZone(ZoneId.of("Asia/Shanghai"))
        assertEquals(10, zoned.dayOfMonth)
    }

    // ---------- P2-9：JsStore 单条 value 64KB 上限 ----------

    @Test
    fun memoryJsStore_rejectsOversizeValue() {
        val store = MemoryJsStore()
        store.set("k", "v")
        assertEquals("v", store.get("k"))
        store.set("big", "x".repeat(65 * 1024))
        assertNull(store.get("big"))
        // 拒写后旧值不受影响。
        assertEquals("v", store.get("k"))
    }

    @Test
    fun fileJsStore_rejectsOversizeValueAndSkipsUnchangedWrite() {
        val dir = Files.createTempDirectory("js-store-a47").toFile()
        try {
            val store = FileJsStore(dir)
            store.set("k", "v")
            assertEquals("v", store.get("k"))
            store.set("big", "x".repeat(65 * 1024))
            assertNull(store.get("big"))
            assertEquals("v", store.get("k"))
            // 值没变不重写文件（mtime 不动）。
            val f = java.io.File(dir, "store.json")
            val before = f.lastModified()
            Thread.sleep(1100)
            store.set("k", "v")
            assertEquals(before, f.lastModified())
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- P2-1：diskWrite 原子写盘 ----------

    @Test
    fun epgDiskWrite_atomicNoTmpLeft() {
        val dir = Files.createTempDirectory("epg-cache-a47").toFile()
        try {
            EpgCache.init(dir)
            val url = "https://example.com/epg-a47.xml"
            val text = "<tv><channel id=\"cctv1\"/></tv>"
            EpgCache.diskWrite(url, text)
            assertEquals(text, EpgCache.diskRead(url))
            // 临时文件不残留。
            assertTrue(dir.listFiles()!!.none { it.name.endsWith(".tmp") })
            // 删磁盘缓存后读不到。
            EpgCache.deleteDisk(url)
            assertNull(EpgCache.diskRead(url))
        } finally {
            EpgCache.init(null)
            dir.deleteRecursively()
        }
    }
}
