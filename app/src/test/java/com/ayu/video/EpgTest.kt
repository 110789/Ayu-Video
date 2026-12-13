package com.ayu.video

import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.time.LocalDate
import java.util.zip.GZIPOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.15 阶段 7：EPG（XMLTV）纯函数测试。不发网络，用本地样例 XML。
 * 时间用 2026-12-07（+0800）：A 11:00–12:00、B 12:00–13:00、C 13:00–14:00。
 */
class EpgTest {
    private val sampleXml = """<?xml version="1.0" encoding="UTF-8"?>
<tv>
  <channel id="cctv1"><display-name>CCTV-1 综合</display-name><display-name>CCTV1</display-name></channel>
  <channel id="hunan"><display-name>湖南卫视</display-name></channel>
  <programme start="20261207110000 +0800" stop="20261207120000 +0800" channel="cctv1"><title>午间新闻</title></programme>
  <programme start="20261207120000 +0800" stop="20261207130000 +0800" channel="cctv1"><title>新闻联播</title><desc>当日要闻</desc></programme>
  <programme start="20261207130000 +0800" stop="20261207140000 +0800" channel="cctv1"><title>天气预报</title></programme>
  <programme start="20261207120000 +0800" stop="20261207133000 +0800" channel="hunan"><title>快乐大本营</title></programme>
</tv>"""

    @Test
    fun parseXmltvReadsChannelsAndProgrammes() {
        val (channels, programmes) = Epg.parseXmltv(sampleXml)
        assertEquals(2, channels.size)
        assertEquals("cctv1", channels[0].id)
        assertEquals(listOf("CCTV-1 综合", "CCTV1"), channels[0].names)
        assertEquals(4, programmes.size)
        assertEquals("新闻联播", programmes[1].title)
        assertEquals("当日要闻", programmes[1].desc)
        // 按开始时间排过序
        assertTrue(programmes[0].startMs < programmes[1].startMs)
    }

    @Test
    fun parseXmltvTimeHandlesOffset() {
        val t11 = Epg.parseXmltvTime("20261207110000 +0800")
        val t12 = Epg.parseXmltvTime("20261207120000 +0800")
        assertTrue(t11 > 0)
        assertEquals(3600_000L, t12 - t11)
        assertEquals(0L, Epg.parseXmltvTime("not a time"))
        assertEquals(0L, Epg.parseXmltvTime(""))
    }

    @Test
    fun nowAndNextPicksCurrentAndNext() {
        val (_, programmes) = Epg.parseXmltv(sampleXml)
        val noon = Epg.parseXmltvTime("20261207123000 +0800")
        val (cur, next) = Epg.nowAndNext(programmes, "cctv1", noon)
        assertEquals("新闻联播", cur?.title)
        assertEquals("天气预报", next?.title)
        // 整点边界：12:00 整属于 B（start <= now < stop）
        val at12 = Epg.parseXmltvTime("20261207120000 +0800")
        val (cur2, next2) = Epg.nowAndNext(programmes, "cctv1", at12)
        assertEquals("新闻联播", cur2?.title)
        assertEquals("天气预报", next2?.title)
        // 节目单之后：都没有
        val after = Epg.parseXmltvTime("20261207150000 +0800")
        val (cur3, next3) = Epg.nowAndNext(programmes, "cctv1", after)
        assertNull(cur3)
        assertNull(next3)
        // 别的频道互不干扰
        val (cur4, _) = Epg.nowAndNext(programmes, "hunan", noon)
        assertEquals("快乐大本营", cur4?.title)
    }

    @Test
    fun channelIdForMatchesDisplayName() {
        val (channels, _) = Epg.parseXmltv(sampleXml)
        assertEquals("cctv1", Epg.channelIdFor(channels, "CCTV-1 综合"))
        assertEquals("cctv1", Epg.channelIdFor(channels, "cctv1"))
        assertEquals("cctv1", Epg.channelIdFor(channels, "  cctv1  "))
        assertEquals("hunan", Epg.channelIdFor(channels, "湖南卫视"))
        assertNull(Epg.channelIdFor(channels, "不存在的台"))
        assertNull(Epg.channelIdFor(channels, ""))
    }

    // v1.0.27：tvg-id 优先匹配——名字对不上时 tvg-id 能对上；tvg-id
    // 对不上时回退按名；tvg-id 为空时行为与之前一致。
    @Test
    fun channelIdForPrefersTvgIdOverName() {
        val (channels, _) = Epg.parseXmltv(sampleXml)
        // 名字 “CCTV-1 综合” 本来按名也能对上；换一个按名对不上的名字，
        // 只要 tvg-id 是 cctv1 就能对上。
        assertEquals("cctv1", Epg.channelIdFor(channels, "完全不对的名字", "cctv1"))
        assertEquals("cctv1", Epg.channelIdFor(channels, "完全不对的名字", "  CCTV1  "))
        // tvg-id 对不上 → 回退按名（名字对得上仍能返回）。
        assertEquals("hunan", Epg.channelIdFor(channels, "湖南卫视", "no-such-id"))
        // tvg-id 对不上、名字也对不上 → null。
        assertNull(Epg.channelIdFor(channels, "不存在的台", "no-such-id"))
        // tvg-id 为空 → 与之前一致（按名）。
        assertEquals("hunan", Epg.channelIdFor(channels, "湖南卫视", ""))
        assertNull(Epg.channelIdFor(channels, "不存在的台", ""))
    }

    @Test
    fun malformedXmlReturnsEmptyWithoutThrowing() {
        val (channels, programmes) = Epg.parseXmltv("this is not xml <broken")
        assertTrue(channels.isEmpty())
        assertTrue(programmes.isEmpty())
        val (c2, p2) = Epg.parseXmltv("")
        assertTrue(c2.isEmpty())
        assertTrue(p2.isEmpty())
    }

    @Test
    fun badProgrammesAreSkipped() {
        val xml = """<tv>
          <channel id="x"><display-name>X 台</display-name></channel>
          <programme start="bad" stop="20261207120000 +0800" channel="x"><title>坏时间</title></programme>
          <programme start="20261207130000 +0800" stop="20261207120000 +0800" channel="x"><title>倒置</title></programme>
          <programme start="20261207120000 +0800" stop="20261207130000 +0800" channel="x"><title>好的</title></programme>
        </tv>"""
        val (_, programmes) = Epg.parseXmltv(xml)
        assertEquals(1, programmes.size)
        assertEquals("好的", programmes[0].title)
    }

    // ---- v1.0.28：EPG 落盘缓存 + gzip 嗅探 + {date} 三天模板 ----

    @Test
    fun expandEpgTemplateExpandsThreeDays() {
        val today = LocalDate.of(2026, 12, 8)
        val urls = EpgCache.expandEpgTemplate("https://example.com/epg/{date}.xml", today)
        assertEquals(
            listOf(
                "https://example.com/epg/2026-12-07.xml",
                "https://example.com/epg/2026-12-08.xml",
                "https://example.com/epg/2026-12-09.xml",
            ),
            urls,
        )
    }

    @Test
    fun expandEpgTemplateWithoutPlaceholderReturnsSingleUrl() {
        assertEquals(
            listOf("https://example.com/epg.xml"),
            EpgCache.expandEpgTemplate("https://example.com/epg.xml"),
        )
    }

    @Test
    fun decompressIfGzipHandlesGzipAndPlain() {
        val raw = sampleXml.toByteArray(Charsets.UTF_8)
        val gzipped = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(raw) }
        }.toByteArray()
        // 魔数 1f 8b
        assertEquals(0x1f.toByte(), gzipped[0])
        assertEquals(0x8b.toByte(), gzipped[1])
        assertEquals(sampleXml, EpgCache.decompressIfGzip(gzipped))
        assertEquals(sampleXml, EpgCache.decompressIfGzip(raw))
    }

    @Test
    fun mergeEpgPartsDedupsChannelsAndProgrammes() {
        val a = listOf(EpgChannel("cctv1", listOf("CCTV-1"))) to listOf(
            EpgProgramme("cctv1", 1000L, 2000L, "午间新闻"),
        )
        val b = listOf(EpgChannel("cctv1", listOf("CCTV-1")), EpgChannel("hunan", listOf("湖南卫视"))) to listOf(
            EpgProgramme("cctv1", 1000L, 2000L, "午间新闻"),
            EpgProgramme("hunan", 2000L, 3000L, "快乐大本营"),
        )
        val (channels, programmes) = EpgCache.mergeEpgParts(listOf(a, b))
        assertEquals(listOf("cctv1", "hunan"), channels.map { it.id })
        assertEquals(2, programmes.size)
    }

    @Test
    fun diskCacheRoundTripAndTtlExpiry() {
        val dir = Files.createTempDirectory("epg-cache").toFile()
        try {
            EpgCache.init(dir)
            val url = "https://example.com/epg.xml"
            assertNull(EpgCache.diskRead(url))
            EpgCache.diskWrite(url, sampleXml)
            assertEquals(sampleXml, EpgCache.diskRead(url))
            // 文件名 md5(地址) + .xml
            val name = EpgCache.diskName(url)
            assertTrue(name.endsWith(".xml"))
            val hex = name.removeSuffix(".xml")
            assertEquals(32, hex.length)
            assertTrue(hex.all { it.isDigit() || it in 'a'..'f' })
            // 1 小时后过期
            val file = java.io.File(dir, name)
            file.setLastModified(System.currentTimeMillis() - EpgCache.TTL_MS - 1000)
            assertNull(EpgCache.diskRead(url))
        } finally {
            EpgCache.init(null)
            dir.deleteRecursively()
        }
    }

    // ---------- v1.0.29 P1：流式限量读 + gzip 解压限量 ----------

    @Test
    fun readLimited_capsAtLimit() {
        val data = ByteArray(100) { it.toByte() }
        val out = EpgCache.readLimited(java.io.ByteArrayInputStream(data), 10)
        assertEquals(10, out.size)
        assertEquals(0.toByte(), out[0])
        assertEquals(9.toByte(), out[9])
    }

    @Test
    fun readLimited_shortInput_returnsAll() {
        val data = "abc".toByteArray(Charsets.UTF_8)
        val out = EpgCache.readLimited(java.io.ByteArrayInputStream(data), 1000)
        assertEquals("abc", out.toString(Charsets.UTF_8))
    }

    @Test
    fun decompressIfGzip_capsDecompressedOutput() {
        // gzip 炸弹：20MB 的 0 压成几 KB，解压必须在 16MB 截断，不 OOM。
        val big = ByteArray(20 * 1024 * 1024)
        val gz = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.GZIPOutputStream(out).use { it.write(big) }
        }.toByteArray()
        assertTrue(gz.size < 100 * 1024)
        val text = EpgCache.decompressIfGzip(gz)
        assertEquals(16 * 1024 * 1024, text.toByteArray(Charsets.UTF_8).size)
    }

    // ---------- v1.0.33：JSON 格式 EPG（实测格式，51zmt） ----------

    private val day = LocalDate.of(2026, 12, 8)
    private val sample51zmt = """{"channel_name": "CCTV-1综合", "date": "2026-12-08", "epg_data": [{"start": "01:16", "end": "02:00", "title": "生活早参考-特别节目（生活圈）2026-336 --免费使用"}, {"start": "02:00", "end": "02:30", "title": "精彩节目-暂未提供节目预告信息"}, {"start": "02:30", "end": "03:00", "title": "新闻联播"}]}"""

    @Test
    fun parseJsonTime_hhmmMapsToRequestedDay() {
        // 01:16 → 02:00 差 44 分钟；日期取请求的那天（不是今天）。
        val start = Epg.parseJsonTime("01:16", day)
        val end = Epg.parseJsonTime("02:00", day)
        assertTrue(start > 0)
        assertEquals(44 * 60_000L, end - start)
        // v1.0.47：JSON EPG 默认按北京时间解析，断言也按 Asia/Shanghai 取时区
        //（以前按 systemDefault，UTC 跑测机上日期会差一天）。
        val zoned = java.time.Instant.ofEpochMilli(start).atZone(java.time.ZoneId.of("Asia/Shanghai"))
        assertEquals(2026, zoned.year)
        assertEquals(12, zoned.monthValue)
        assertEquals(8, zoned.dayOfMonth)
        assertEquals(1, zoned.hour)
        assertEquals(16, zoned.minute)
    }

    @Test
    fun parseJsonTime_epochAndFullTimestamps() {
        // epoch 秒（10 位）与毫秒（13 位）都认；完整时间戳也认。
        assertEquals(1_765_123_456_000L, Epg.parseJsonTime("1765123456", day))
        assertEquals(1_765_123_456_000L, Epg.parseJsonTime("1765123456000", day))
        assertTrue(Epg.parseJsonTime("2026-12-08 01:16:00", day) > 0)
        assertTrue(Epg.parseJsonTime("2026-12-08T01:16:00Z", day) > 0)
        assertEquals(0L, Epg.parseJsonTime("not a time", day))
        assertEquals(0L, Epg.parseJsonTime("", day))
    }

    @Test
    fun parseJson_51zmtShape() {
        // 51zmt 实测形：水印后缀去掉、占位条目跳过、频道 id 取 ch= 参数
        // （不拿 channel_name 对——CCTV1 返回的是“CCTV-1综合”）。
        val (channels, programmes) = Epg.parseJson(sample51zmt, "CCTV1", day, day)
        assertEquals(1, channels.size)
        assertEquals("CCTV1", channels[0].id)
        assertTrue(channels[0].names.contains("CCTV-1综合"))
        // 3 条里 1 条是占位（?channel= 返回的那种），跳过，只剩 2 条。
        assertEquals(2, programmes.size)
        assertEquals("生活早参考-特别节目（生活圈）2026-336", programmes[0].title)
        assertEquals("新闻联播", programmes[1].title)
        assertEquals(44 * 60_000L, programmes[0].stopMs - programmes[0].startMs)
        assertTrue(programmes[0].channelId == "CCTV1")
    }

    @Test
    fun parseJson_51zmtUsesRootDateWhenNoUrlDay() {
        // URL 没带 date= 时用 JSON 自己的 date 字段（不是今天）。
        val (channels, programmes) = Epg.parseJson(sample51zmt, "CCTV1", null, LocalDate.of(2026, 12, 9))
        assertEquals(1, channels.size)
        assertEquals(2, programmes.size)
        // v1.0.47：同上，JSON EPG 按 Asia/Shanghai 断言日期。
        val zoned = java.time.Instant.ofEpochMilli(programmes[0].startMs).atZone(java.time.ZoneId.of("Asia/Shanghai"))
        assertEquals(8, zoned.dayOfMonth)
    }

    @Test
    fun parseJson_crossMidnight() {
        // 跨午夜防御：HH:mm 的 end ≤ start 按次日算（这次实测没见到，先防着）。
        val json = """{"epg_data": [{"start": "23:30", "end": "00:30", "title": "午夜剧场"}]}"""
        val (_, programmes) = Epg.parseJson(json, "cctv1", day, day)
        assertEquals(1, programmes.size)
        assertEquals(60 * 60_000L, programmes[0].stopMs - programmes[0].startMs)
    }

    @Test
    fun parseJson_badInputReturnsEmpty() {
        assertEquals(0, Epg.parseJson("", "cctv1", day, day).second.size)
        assertEquals(0, Epg.parseJson("not json", "cctv1", day, day).second.size)
        assertEquals(0, Epg.parseJson("{broken", "cctv1", day, day).second.size)
        // 缺字段跳过那条（时间解析失败跳过；完整时间戳结束 ≤ 开始跳过——
        // HH:mm 的 end ≤ start 是跨午夜，不跳过，见 parseJson_crossMidnight）。
        val json = """{"epg_data": [{"start": "xx", "end": "02:00", "title": "坏时间"}, {"start": "2026-12-08 03:00:00", "end": "2026-12-08 02:00:00", "title": "倒挂"}]}"""
        assertEquals(0, Epg.parseJson(json, "cctv1", day, day).second.size)
    }

    @Test
    fun parseJson_genericShapes() {
        // {"data": …} 包裹 + epoch 时间。
        val wrapped = """{"data": {"epg_data": [{"start": 1765152000, "end": 1765155600, "title": "整点新闻"}]}}"""
        val (_, p1) = Epg.parseJson(wrapped, "cctv1", day, day)
        assertEquals(1, p1.size)
        assertEquals("整点新闻", p1[0].title)
        // 数组形：每条自带 channel。
        val arr = """[{"channel": "cctv1", "title": "A", "start": "01:00", "end": "02:00"}, {"channel": "hunan", "title": "B", "start": "01:00", "end": "02:00"}]"""
        val (c2, p2) = Epg.parseJson(arr, "", day, day)
        assertEquals(2, c2.size)
        assertEquals(2, p2.size)
        // map 形：key 是频道 id。
        val map = """{"cctv1": [{"title": "A", "start": "01:00", "end": "02:00"}]}"""
        val (c3, p3) = Epg.parseJson(map, "", day, day)
        assertEquals(1, c3.size)
        assertEquals("cctv1", c3[0].id)
        assertEquals(1, p3.size)
    }

    @Test
    fun parseAuto_dispatchesByContent() {
        // 首字符 { 走 JSON；XML 文本走 XMLTV；JSON 空结果回退 XML。
        val url = "http://epg.51zmt.top:8000/api/diyp/?ch=CCTV1&date=2026-12-08"
        val (c1, p1) = Epg.parseAuto(sample51zmt, url, "application/json", day)
        assertEquals(1, c1.size)
        assertEquals(2, p1.size)
        val (c2, p2) = Epg.parseAuto(sampleXml, "", null, day)
        assertEquals(2, c2.size)
        assertEquals(4, p2.size)
        // URL 的 ch= 当频道 id、date= 当请求的那天。
        val (c3, _) = Epg.parseAuto(sample51zmt, url, null, LocalDate.of(2026, 12, 9))
        assertEquals("CCTV1", c3[0].id)
        assertEquals(0, Epg.parseAuto("", url, null, day).second.size)
    }

    @Test
    fun urlQueryParam_extractsChAndDate() {
        val url = "http://epg.51zmt.top:8000/api/diyp/?ch=CCTV1&date=2026-12-08"
        assertEquals("CCTV1", Epg.urlQueryParam(url, "ch"))
        assertEquals("2026-12-08", Epg.urlQueryParam(url, "date"))
        assertNull(Epg.urlQueryParam(url, "channel"))
        assertNull(Epg.urlQueryParam("http://x/y", "ch"))
    }

    @Test
    fun cleanEpgTitle_stripsWatermarkAndPlaceholder() {
        assertEquals("生活早参考", Epg.cleanEpgTitle("生活早参考 --免费使用"))
        assertEquals("新闻联播", Epg.cleanEpgTitle("新闻联播"))
        assertEquals("", Epg.cleanEpgTitle("精彩节目-暂未提供节目预告信息"))
        assertEquals("", Epg.cleanEpgTitle("精彩节目-暂未提供节目预告信息 --免费使用"))
    }

    @Test
    fun expandNameTemplate_encodesName() {
        assertEquals(
            "http://epg.51zmt.top:8000/api/diyp/?ch=CCTV1&date={date}",
            Epg.expandNameTemplate("http://epg.51zmt.top:8000/api/diyp/?ch={name}&date={date}", "CCTV1"),
        )
        // 中文频道名 URL 编码后拼入；没有 {name} 原样返回。
        val encoded = Epg.expandNameTemplate("http://x/?ch={name}", "湖南卫视")
        assertTrue(encoded.startsWith("http://x/?ch="))
        assertTrue(!encoded.contains("湖南卫视"))
        assertTrue(encoded.contains("%E6%B9%96"))
        assertEquals("http://x/?ch=CCTV1", Epg.expandNameTemplate("http://x/?ch=CCTV1", "湖南卫视"))
    }

    @Test
    fun expandEpgNameTemplates_batch() {
        val urls = listOf(
            "http://a/epg.xml",
            "http://a/epg.xml",
            "http://epg.51zmt.top:8000/api/diyp/?ch={name}&date={date}",
        )
        // 不含 {name} 的原样只加一次；含 {name} 的按名逐个展开。
        val out = Epg.expandEpgNameTemplates(urls, listOf("CCTV1", "CCTV2"))
        assertEquals(3, out.size)
        assertEquals("http://a/epg.xml", out[0])
        assertTrue(out[1].contains("ch=CCTV1"))
        assertTrue(out[2].contains("ch=CCTV2"))
        // 没有频道名可展时模板直接丢掉。
        assertEquals(
            listOf("http://a/epg.xml"),
            Epg.expandEpgNameTemplates(urls, emptyList()),
        )
    }
}
