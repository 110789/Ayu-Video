package com.ayu.video

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.12 单元测试（纯 JVM）：蜘蛛 JSON 映射 + jar 规格/魔数。
 * 对照 TVboxOSC 的返回格式（见 Spider.kt 文件头）：
 * homeContent {"class":[{"type_id","type_name"}]}、
 * categoryContent/searchContent {"list":[...],"page":1,"pagecount":N}、
 * detailContent {"list":[{vod_*...}]}、
 * playerContent {"parse":0/1,"url":...,"header":{...},"playUrl":...}。
 */
class SpiderTest {

    private val homeJson = """
        {"class":[
          {"type_id":"1","type_name":"电影"},
          {"type_id":"2","type_name":"电视剧"},
          {"type_id":"3","type_name":"综艺"}
        ]}
    """.trimIndent()

    private val listJson = """
        {"list":[
          {"vod_id":"1001","vod_name":"测试片","vod_pic":"https://example.com/a.jpg",
           "vod_remarks":"更新至10集","vod_year":"2025","vod_area":"大陆",
           "vod_type":"电影","vod_score":"8.5"},
          {"vod_id":"1002","vod_name":"第二部","vod_pic":"",
           "vod_remarks":"已完结","vod_year":"2024","vod_area":"香港",
           "vod_type":"剧集","vod_score":""}
        ],"page":1,"pagecount":12,"limit":20,"total":240}
    """.trimIndent()

    private val detailJson = """
        {"list":[{
          "vod_id":"1001","vod_name":"测试片","vod_pic":"https://example.com/a.jpg",
          "vod_remarks":"更新至10集","vod_play_from":"线路一${'$'}${'$'}${'$'}线路二",
          "vod_play_url":"第1集${'$'}https://cdn.example.com/1.m3u8#第2集${'$'}https://cdn.example.com/2.m3u8${'$'}${'$'}${'$'}第1集${'$'}https://cdn2.example.com/1.m3u8",
          "vod_year":"2025","vod_area":"大陆","vod_actor":"张三",
          "vod_director":"李四","vod_content":"<p>剧情简介</p>",
          "type_name":"电影","vod_class":"剧情,科幻","vod_score":"8.5"
        }]}
    """.trimIndent()

    @Test
    fun homeParsesCategories() {
        val cats = SpiderJson.parseHome(homeJson)
        assertEquals(3, cats.size)
        assertEquals("1", cats[0].id)
        assertEquals("电影", cats[0].name)
        assertEquals("3", cats[2].id)
        assertEquals("综艺", cats[2].name)
    }

    @Test
    fun listParsesVideosAndPagination() {
        val page = SpiderJson.parseList(listJson, "jisuzy")
        assertEquals(2, page.videos.size)
        assertEquals(1, page.page)
        assertEquals(12, page.pageCount)
        val first = page.videos[0]
        assertEquals("spider:jisuzy:1001", first.id)
        assertEquals("测试片", first.title)
        assertEquals("https://example.com/a.jpg", first.pic)
        assertEquals("更新至10集", first.status)
        assertEquals(2025, first.year)
        assertEquals("大陆", first.region)
        assertEquals(8.5f, first.rating, 0.001f)
        assertEquals("电影", first.type)
        // 评分空串 → 0，不抛异常
        assertEquals(0f, page.videos[1].rating, 0.001f)
    }

    @Test
    fun detailMapsToVodItemWithLines() {
        val item = SpiderJson.parseDetail(detailJson, "jisuzy")
        assertNotNull(item)
        item!!
        assertEquals("1001", item.id)
        assertEquals("测试片", item.name)
        assertEquals("线路一\$\$\$线路二", item.playFrom)
        assertEquals("剧情简介", item.content)
        assertEquals("张三", item.actor)
        assertEquals("李四", item.director)
        // 详情直接复用 MacCms.lines() 解析线路/集数
        val lines = MacCms.lines(item)
        assertEquals(2, lines.size)
        assertEquals("线路一", lines[0].from)
        assertEquals(2, lines[0].eps.size)
        assertEquals("第1集", lines[0].eps[0].name)
        assertEquals("https://cdn.example.com/1.m3u8", lines[0].eps[0].url)
        assertEquals("线路二", lines[1].from)
        assertEquals(1, lines[1].eps.size)
    }

    @Test
    fun detailToVideoKeepsSpiderId() {
        val item = SpiderJson.parseDetail(detailJson, "jisuzy")!!
        val video = SpiderJson.detailToVideo("jisuzy", item)
        assertEquals("spider:jisuzy:1001", video.id)
        assertEquals("测试片", video.title)
        assertEquals(2, video.episodes)
        assertEquals("https://example.com/a.jpg", video.pic)
    }

    @Test
    fun playerDirectUrlWinsOverEmptyPlayUrl() {
        val play = SpiderJson.parsePlayer(
            """{"parse":0,"url":"https://cdn.example.com/1.m3u8","header":{"User-Agent":"test"},"playUrl":""}""",
        )
        assertEquals(0, play.parse)
        assertEquals("https://cdn.example.com/1.m3u8", play.url)
        assertEquals("test", play.header["User-Agent"])
        assertEquals("", play.playUrl)
    }

    @Test
    fun playerParseOneNeedsResolver() {
        val play = SpiderJson.parsePlayer(
            """{"parse":1,"url":"https://www.example.com/play/1001","header":{},"playUrl":""}""",
        )
        assertEquals(1, play.parse)
        assertEquals("https://www.example.com/play/1001", play.url)
    }

    @Test
    fun spiderVideoIdRoundTrip() {
        val id = SpiderJson.spiderVideoId("jisuzy", "1001")
        assertEquals("spider:jisuzy:1001", id)
        val parsed = SpiderJson.parseSpiderVideoId(id)
        assertEquals("jisuzy" to "1001", parsed)
        assertNull(SpiderJson.parseSpiderVideoId("mac:影子资源:71014"))
        assertNull(SpiderJson.parseSpiderVideoId("spider:"))
    }

    @Test
    fun jarSpecSplitMd5() {
        val spec = SpiderJarSpec.split("https://example.com/spider.jar;md5;94311f244ca340a7ee8a8d319eebd548")
        assertNotNull(spec)
        assertEquals("https://example.com/spider.jar", spec!!.url)
        assertEquals("94311f244ca340a7ee8a8d319eebd548", spec.md5)
        val plain = SpiderJarSpec.split("https://example.com/spider.jar")
        assertEquals("https://example.com/spider.jar", plain!!.url)
        assertNull(plain.md5)
        assertNull(SpiderJarSpec.split("  "))
    }

    @Test
    fun jarSpecResolveRelativeUrl() {
        // 相对地址按配置地址补全（TVboxOSC 做法）
        assertEquals(
            "https://gitee.com/gongchuang666/newtvbox/raw/master/spider.jar",
            SpiderJarSpec.resolveUrl("./spider.jar", "https://gitee.com/gongchuang666/newtvbox/raw/master/tv.json"),
        )
        assertEquals(
            "https://example.com/abs.jar",
            SpiderJarSpec.resolveUrl("https://example.com/abs.jar", "https://gitee.com/x/tv.json"),
        )
    }

    @Test
    fun jarMagicDetection() {
        // CSJ1 加密壳（饭太硬 Guard 单文件形态）
        assertTrue(SpiderJarSpec.isCsj1(byteArrayOf(0x43, 0x53, 0x4A, 0x31, 0x00, 0x11, 0x22, 0x33)))
        assertFalse(SpiderJarSpec.isCsj1(byteArrayOf(0x50, 0x4B, 0x03, 0x04)))
        assertFalse(SpiderJarSpec.isCsj1(byteArrayOf(0x43, 0x53)))
        // 正常 dex jar：ZIP 魔数 PK\x03\x04
        assertTrue(SpiderJarSpec.isZip(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x06, 0x00)))
        assertFalse(SpiderJarSpec.isZip(byteArrayOf(0x43, 0x53, 0x4A, 0x31)))
    }

    @Test
    fun spiderClassNameMapping() {
        // TVboxOSC JarLoader.getSpider：类名 = com.github.catvod.spider. + 去掉 csp_ 前缀
        assertEquals("com.github.catvod.spider.Jisuzy", SpiderJarSpec.classNameFor("csp_Jisuzy"))
        assertEquals("com.github.catvod.spider.Xianyu8", SpiderJarSpec.classNameFor("csp_Xianyu8"))
    }

    @Test
    fun playlistUrlDetection() {
        assertTrue(isPlaylistUrl("https://example.com/iptv.m3u"))
        assertTrue(isPlaylistUrl("https://example.com/list.txt"))
        assertTrue(isPlaylistUrl("https://example.com/a.m3u8?x=1"))
        // 注意：.m3u8 按后缀分不清“播放列表文件”与“频道直链”
        // （频道直链也是 .m3u8）；区分靠 lives 的结构——{name,url} 形态
        // 的才按列表拉，group/channels 形态的直接当频道，见 Repo.loadLivePlaylists。
        assertTrue(isPlaylistUrl("https://example.com/cctv1.m3u8?msisdn=123"))
        assertFalse(isPlaylistUrl("https://example.com/live/cctv1.flv"))
        assertFalse(isPlaylistUrl("https://example.com/live/cctv1.mp4"))
    }
}
