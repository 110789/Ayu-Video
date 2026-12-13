package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.80 单测（纯函数；Compose 界面与真机链路只静态改、待真机验）。
 *
 * - (5) DoH 服务商：DohProvider.fromId 归一化、orderedUrls 选中打头
 *   其余备选；lookupViaDoh 的顺序走 AppDns.dohProvider（见 Fix71RaceTest
 *   的假客户端用例，顺序变化不影响它：首个上游有答案即回）。
 * - (7) 筛选标签中文映射：filterGroupDisplayName 只改显示、不改键。
 * - (8) 列表去重：dedupeVodList（MacCMS）与 dedupeVideoList（蜘蛛）
 *   三层/两层去重、保序留首条、异常条目丢弃；parseList 端到端一例。
 */
class Fix80Test {

    // ---------- (8) MacCMS 列表去重 ----------

    private fun vod(
        id: String,
        name: String,
        pic: String = "",
        playUrl: String = "",
        year: String = "",
    ) = MacCms.VodItem(
        id = id, name = name, typeName = "", pic = pic, remarks = "",
        playFrom = "", playUrl = playUrl, year = year, area = "",
        actor = "", director = "", content = "", vodClass = "", score = "",
    )

    @Test
    fun dedupeVodList_sameIdKeepsFirst() {
        val out = MacCms.dedupeVodList(
            listOf(
                vod("1", "笑探太平镇", "http://p/a.jpg", "http://v/1.m3u8", "2026"),
                vod("1", "笑探太平镇", "http://p/a.jpg", "http://v/1.m3u8", "2026"),
                vod("2", "镖人", "http://p/b.jpg", "http://v/2.m3u8", "2026"),
            ),
        )
        assertEquals(listOf("1", "2"), out.map { it.id })
    }

    @Test
    fun dedupeVodList_sameAdDifferentIdCollapsedByNamePicYear() {
        // 瓜子广告形态：同一条广告换 id 重发，片名+海报+年份全一样。
        val out = MacCms.dedupeVodList(
            listOf(
                vod("a1", "视频广告", "http://p/ad.jpg", "http://v/ad1.mp4", "2026"),
                vod("a2", "视频广告", "http://p/ad.jpg", "http://v/ad2.mp4", "2026"),
                vod("a3", "视频广告", "http://p/ad.jpg", "http://v/ad3.mp4", "2026"),
                vod("b1", "正片", "http://p/b.jpg", "http://v/b.mp4", "2026"),
            ),
        )
        assertEquals(listOf("a1", "b1"), out.map { it.id })
    }

    @Test
    fun dedupeVodList_samePlayUrlCollapsed() {
        val out = MacCms.dedupeVodList(
            listOf(
                vod("1", "甲", "http://p/a.jpg", "http://v/same.m3u8", "2026"),
                vod("2", "乙", "http://p/b.jpg", "http://v/same.m3u8", "2026"),
            ),
        )
        assertEquals(listOf("1"), out.map { it.id })
    }

    @Test
    fun dedupeVodList_emptyIdAndNameDropped_sameNameDifferentYearKept() {
        val out = MacCms.dedupeVodList(
            listOf(
                vod("", "", "http://p/x.jpg", "http://v/x.m3u8", "2026"),
                vod("1", "同名片", "http://p/s.jpg", "http://v/1.m3u8", "2025"),
                vod("2", "同名片", "http://p/s.jpg", "http://v/2.m3u8", "2026"),
            ),
        )
        // 空 id 又空名的异常条目丢掉；同名同海报但年份不同是两部片，都留着。
        assertEquals(listOf("1", "2"), out.map { it.id })
    }

    @Test
    fun dedupeVodList_orderPreserved_emptyPlayUrlNotMerged() {
        val out = MacCms.dedupeVodList(
            listOf(
                vod("3", "丙"),
                vod("1", "甲"),
                vod("2", "乙"),
            ),
        )
        assertEquals(listOf("3", "1", "2"), out.map { it.id })
    }

    // ---------- (8) 蜘蛛列表去重 ----------

    private fun vid(
        id: String,
        title: String,
        pic: String = "",
        year: Int = 0,
    ) = Video(
        id = id, title = title, category = "", type = "", year = year,
        region = "", genre = "", rating = 0f, status = "", badge = "",
        episodes = 0, desc = "", hot = 0, c1 = 0L, c2 = 0L, pic = pic,
    )

    @Test
    fun dedupeVideoList_sameIdAndSameTitlePicCollapsed_emptyVodIdCollapsed() {
        val out = SpiderJson.dedupeVideoList(
            listOf(
                vid("spider:gua:1", "笑探太平镇", "http://p/a.jpg", 2026),
                vid("spider:gua:1", "笑探太平镇", "http://p/a.jpg", 2026),
                vid("spider:gua:2", "视频广告", "http://p/ad.jpg", 2026),
                vid("spider:gua:3", "视频广告", "http://p/ad.jpg", 2026),
                // 空 vod_id 的条目 id 全是 "spider:gua:"，压成一条。
                vid("spider:gua:", "无名", "http://p/u1.jpg", 2026),
                vid("spider:gua:", "无名二", "http://p/u2.jpg", 2026),
            ),
        )
        assertEquals(
            listOf("spider:gua:1", "spider:gua:2"), // v1.0.101 空 vod_id 丢弃
            out.map { it.id },
        )
    }

    @Test
    fun dedupeVideoList_parseListEndToEnd() {
        val json = """{"list":[
            {"vod_id":"1","vod_name":"笑探太平镇","vod_pic":"http://p/a.jpg","vod_year":"2026"},
            {"vod_id":"1","vod_name":"笑探太平镇","vod_pic":"http://p/a.jpg","vod_year":"2026"},
            {"vod_id":"2","vod_name":"镖人","vod_pic":"http://p/b.jpg","vod_year":"2026"}
        ],"page":1,"pagecount":1}"""
        val page = SpiderJson.parseList(json, "gua")
        assertEquals(listOf("spider:gua:1", "spider:gua:2"), page.videos.map { it.id })
    }

    // ---------- (7) 筛选标签中文映射 ----------

    @Test
    fun filterGroupDisplayName_mapsEnglishKeys_sourceChineseNameKept() {
        assertEquals("类型", filterGroupDisplayName("class", "class"))
        assertEquals("类型", filterGroupDisplayName("class", ""))
        assertEquals("语言", filterGroupDisplayName("lang", "lang"))
        assertEquals("地区", filterGroupDisplayName("area", "area"))
        assertEquals("年份", filterGroupDisplayName("year", "year"))
        assertEquals("排序", filterGroupDisplayName("extend_sort", "extend_sort"))
        assertEquals("排序", filterGroupDisplayName("sort", "sort"))
        // 源站给了真中文名就用源站的。
        assertEquals("地区", filterGroupDisplayName("area", "地区"))
        assertEquals("年份", filterGroupDisplayName("year", "年份"))
        // 不在映射表里的原样显示。
        assertEquals("导演", filterGroupDisplayName("director", "导演"))
        assertEquals("foo", filterGroupDisplayName("foo", "foo"))
    }

    // ---------- (5) DoH 服务商 ----------

    @Test
    fun dohProvider_fromIdNormalizes() {
        assertEquals(AppDns.DohProvider.GOOGLE, AppDns.DohProvider.fromId("google"))
        assertEquals(AppDns.DohProvider.CLOUDFLARE, AppDns.DohProvider.fromId("cloudflare"))
        assertEquals(AppDns.DohProvider.ALIDNS, AppDns.DohProvider.fromId("alidns"))
        assertEquals(AppDns.DohProvider.DNSPOD, AppDns.DohProvider.fromId("dnspod"))
        assertEquals(AppDns.DohProvider.ALIDNS, AppDns.DohProvider.fromId("114dns"))
        assertEquals(AppDns.DohProvider.ALIDNS, AppDns.DohProvider.fromId(null))
        assertEquals(AppDns.DohProvider.ALIDNS, AppDns.DohProvider.fromId(""))
    }

    @Test
    fun dohProvider_orderedUrlsSelectedFirstNoDup() {
        val google = AppDns.DohProvider.orderedUrls(AppDns.DohProvider.GOOGLE)
        assertEquals(4, google.size)
        assertEquals("https://dns.google/dns-query", google[0])
        assertEquals(4, google.toSet().size)
        assertTrue(google.contains("https://dns.alidns.com/dns-query"))
        assertTrue(google.contains("https://cloudflare-dns.com/dns-query"))
        assertTrue(google.contains("https://doh.pub/dns-query"))
        // 默认阿里打头（保住 v1.0.79 之前的实际行为）。
        val ali = AppDns.DohProvider.orderedUrls(AppDns.DohProvider.ALIDNS)
        assertEquals("https://dns.alidns.com/dns-query", ali[0])
        assertEquals(4, ali.toSet().size)
    }
}
