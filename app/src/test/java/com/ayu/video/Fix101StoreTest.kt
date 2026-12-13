package com.ayu.video

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Fix101StoreTest {

    private fun source(
        name: String = "站",
        api: String = "https://example.com/api",
        type: String = "json",
        key: String = "k",
        ext: String = "",
        jar: String = "",
        enabled: Boolean = true,
        timeout: Int = 0,
    ) = VideoSource(
        name = name,
        api = api,
        type = type,
        cats = emptyList(),
        key = key,
        ext = ext,
        jar = jar,
        enabled = enabled,
        timeout = timeout,
    )

    private fun video(title: String, year: Int = 2024, type: String = "电影") = Video(
        id = "id-$title-$year-$type",
        title = title,
        category = type,
        type = type,
        year = year,
        region = "",
        genre = "",
        rating = 0f,
        status = "",
        badge = "",
        episodes = 0,
        desc = "",
        hot = 0,
        c1 = 0,
        c2 = 0,
    )

    @Test
    fun sourceIdentityAndMerge() {
        assertNull(sourceIdentityKey(source(api = "")))
        assertNotEquals(
            sourceIdentityKey(source(ext = "a")),
            sourceIdentityKey(source(ext = "b")),
        )
        assertNotEquals(
            sourceIdentityKey(source(jar = "a.jar")),
            sourceIdentityKey(source(jar = "b.jar")),
        )

        val existing = source(name = "我的名字", enabled = false, timeout = 33, ext = "old")
        val incoming = source(name = "配置名", enabled = true, timeout = 9, ext = "new")
        val merged = mergeReimportedSource(existing, incoming)
        assertEquals("我的名字", merged.name)
        assertFalse(merged.enabled)
        assertEquals(33, merged.timeout)
        assertEquals("new", merged.ext)

        val plan = planSourceDedupe(listOf(existing), listOf(incoming))
        assertEquals(1, plan.mergedExisting)
        assertEquals(1, plan.result.size)
        assertEquals("new", plan.result.single().ext)

        val emptyApiPlan = planSourceDedupe(
            listOf(source(name = "空一", api = "")),
            listOf(source(name = "空二", api = "")),
        )
        assertEquals(2, emptyApiPlan.result.size)
    }

    @Test
    fun rulesMergeNewFirstAndKinds() {
        val oldSniff = BoxRule("example.com", listOf("old"), emptyList(), BoxRule.KIND_SNIFF)
        val newSniff = BoxRule("*.Example.com", listOf("new"), emptyList(), BoxRule.KIND_SNIFF)
        val purify = BoxRule("example.com", listOf("ad"), emptyList(), BoxRule.KIND_PURIFY)
        val (merged, dropped) = mergeBoxRules(listOf(oldSniff), listOf(newSniff, purify))
        assertEquals(0, dropped)
        assertEquals(2, merged.size)
        assertEquals(listOf("new"), merged.first { it.kind == BoxRule.KIND_SNIFF }.rules)
        assertTrue(merged.any { it.kind == BoxRule.KIND_PURIFY })

        val many = (1..5).map {
            BoxRule("h$it.example.com", listOf("r$it"), emptyList(), BoxRule.KIND_SNIFF)
        }
        val (limited, limitedDropped) = mergeBoxRules(emptyList(), many, limit = 3)
        assertEquals(3, limited.size)
        assertEquals(2, limitedDropped)
        assertEquals("h1.example.com", limited.first().host)
    }

    @Test
    fun titleAndSearchKeys() {
        assertTrue(sameTitleMatch("庆余年第二季", "庆余年 第2季"))
        assertFalse(sameTitleMatch("庆余年第一季", "庆余年第二季"))
        assertFalse(sameTitleMatch("庆", "庆余年"))
        assertFalse(sameTitleMatch("", "庆余年"))
        assertTrue(sameTitleMatch("长安的荔枝", "长安的荔枝电影版"))

        assertNotEquals(
            searchDedupeKey(video("同名", 2023)),
            searchDedupeKey(video("同名", 2024)),
        )
        assertNotEquals(
            searchDedupeKey(video("同名", 2024, "电影")),
            searchDedupeKey(video("同名", 2024, "剧集")),
        )
    }

    @Test
    fun browseCacheCarriesSourceIdentity() {
        val json = browseCacheToJson(listOf(video("片名")), "https://example.com/api")
        val (api, videos) = parseBrowseCacheWithSource(json)
        assertEquals("https://example.com/api", api)
        assertEquals(listOf("片名"), videos.map { it.title })
    }

    @Test
    fun importBaseUrlUserInfoRules() {
        assertEquals(
            "https://user:pass@example.com/new/config.json",
            importBaseUrl(
                "https://user:pass@example.com/old/config.json",
                "https://example.com/new/config.json",
            ),
        )
        assertEquals(
            "https://other.example.net/new/config.json",
            importBaseUrl(
                "https://user:pass@example.com/old/config.json",
                "https://other.example.net/new/config.json",
            ),
        )
    }

    @Test
    fun importFormatDetectionAndLimits() {
        val config = """{"sites":[{"key":"a","name":"A","type":1,"api":"https://example.com/api"}]}"""
        val encoded = Base64.getEncoder().encodeToString(config.toByteArray(Charsets.UTF_8))
        assertEquals(ImportKind.JSON, ImportFormat.detectText(encoded))
        assertEquals(
            ImportKind.M3U,
            ImportFormat.detectText("#EXTINF:-1,频道\nhttps://example.com/live.m3u8"),
        )

        val gbk = "中文直播".toByteArray(charset("GBK"))
        assertEquals("中文直播", ImportFormat.decodeImportText(gbk))
        assertNull(ImportFormat.readLimitedBytes(ByteArrayInputStream(ByteArray(5)), 4))
        assertEquals(4, ImportFormat.readLimitedBytes(ByteArrayInputStream(ByteArray(4)), 4)?.size)
    }

    @Test
    fun backupPreviewStrictAndRoundTrip() {
        val data = Backup.BackupData(
            sourcesJson = """[{"name":"本地","api":"drpy://foo","type":"爬虫","key":"foo"}]""",
            parsesJson = "[]",
            favorites = listOf("fav", "fav"),
            historyJson = "{}",
            displaySourceApi = "drpy://foo",
            livesJson = """{"lives":[{"group":"组","channels":[]}]}""",
            spiderField = "https://example.com/spider.jar",
            spiderBaseUrl = "https://example.com/",
            appSettingsJson = """{"play_speed":1.5}""",
        )
        val text = Backup.build(data)
        assertNotNull(text)
        val parsed = Backup.parse(text!!)
        assertNotNull(parsed)
        assertEquals(data.spiderField, parsed!!.spiderField)
        assertEquals(data.spiderBaseUrl, parsed.spiderBaseUrl)
        assertEquals(data.appSettingsJson, parsed.appSettingsJson)
        assertEquals(listOf("fav"), parsed.favorites)

        val preview = Backup.preview(text)
        assertNotNull(preview)
        assertEquals(1, preview!!.sources)
        assertEquals(1, preview.liveGroups)
        assertTrue(preview.hasSpider)
        assertTrue(preview.hasAppSettings)
        assertEquals(1, preview.localFileSources)

        assertNull(
            Backup.parse(
                """{"version":"1","sources":[],"parses":[],"favs":[],"history":{},"display":""}""",
            ),
        )
        assertNull(
            Backup.parse(
                """{"sources":[{"api":123}],"parses":[],"favs":[],"history":{},"display":""}""",
            ),
        )
    }

    @Test
    fun emptyUsernameStillBuildsBasicAuth() {
        val headers = AppHttp.withUserInfoAuth(emptyMap(), "https://:pass@example.com/api")
        assertEquals(
            "Basic " + Base64.getEncoder().encodeToString(":pass".toByteArray(Charsets.UTF_8)),
            headers["Authorization"],
        )
    }

    @Test
    fun epgFreshnessFutureAndTemplateDay() {
        val today = LocalDate.of(2026, 12, 12)
        assertFalse(EpgCache.isEntryFresh(2_000, 1_000, today, today, false))
        assertTrue(EpgCache.isEntryFresh(1_000, 2_000, today, today, false))
        assertFalse(EpgCache.isEntryFresh(1_000, 2_000, today.minusDays(1), today, true))
        assertTrue(EpgCache.isEntryFresh(1_000, 2_000, today.minusDays(1), today, false))
    }

    @Test
    fun boxConfigFieldShapesLivesAndRules() {
        val cfg = BoxConfigParser.parse(
            """
            {
              "sites": [{
                "key": "a", "name": "A", "type": "1",
                "api": "//example.com/api",
                "class": ["电影", "剧集"],
                "hide": "1", "indexs": true,
                "filters": "{\"电影\":[]}",
                "timeout": "25"
              }],
              "lives": [{
                "group": "直播组",
                "epg": "https://example.com/epg.xml",
                "ua": "GroupUA",
                "header": {"Referer": "https://example.com/"},
                "logo": "https://example.com/group.png",
                "channels": [{
                  "name": "频道", "tvgId": "id1", "tvgName": "频道名",
                  "urls": "https://example.com/live.m3u8",
                  "logo": "https://example.com/channel.png"
                }]
              }],
              "rules": [
                {"host": "*.Example.com", "rule": "include", "filter": "exclude"},
                {"hosts": "*.ads.example.com", "regex": "ad.*"}
              ]
            }
            """.trimIndent(),
            "https://base.example.com/config.json",
        )
        assertNull(cfg.error)
        val site = cfg.sites.single()
        assertEquals("https://example.com/api", site.api)
        assertEquals(listOf("电影", "剧集"), site.categories)
        assertEquals(1, site.hide)
        assertEquals(1, site.indexs)
        assertEquals(25, site.timeout)
        assertTrue(site.filtersJson.contains("电影"))

        val group = cfg.lives.single()
        assertEquals("https://example.com/epg.xml", group.epg)
        assertEquals("GroupUA", group.ua)
        assertEquals("https://example.com/group.png", group.logo)
        val channel = group.channels.single()
        assertEquals("id1", channel.tvgId)
        assertEquals("频道名", channel.tvgName)
        assertEquals(group.epg, channel.epg)
        assertEquals("https://example.com/channel.png", channel.logo)
        assertEquals("GroupUA", channel.headers["User-Agent"])
        assertEquals("https://example.com/", channel.headers["Referer"])

        assertEquals(BoxRule.KIND_SNIFF, cfg.rules[0].kind)
        assertEquals("example.com", cfg.rules[0].host)
        assertEquals(BoxRule.KIND_PURIFY, cfg.rules[1].kind)
        assertEquals("ads.example.com", cfg.rules[1].host)
    }

    @Test
    fun liveExactRemovalDoesNotCrossGroups() {
        fun channel(group: String, headers: Map<String, String> = emptyMap()) = BoxLiveChannel(
            name = "频道",
            tvgId = "",
            tvgName = "",
            epg = "",
            urls = listOf("https://example.com/live.m3u8"),
            sourceNames = listOf("源1"),
            headers = headers,
        )
        val groups = listOf(
            BoxLiveGroup("组一", "", listOf(channel("组一"))),
            BoxLiveGroup("组二", "", listOf(channel("组二"))),
        )
        val bad = LivePlaylist.LiveChannel(
            name = "频道",
            url = "https://example.com/live.m3u8",
            group = "组一",
        )
        val out = filterLiveGroupsByBadChannels(groups, listOf(bad))
        assertEquals(listOf("组二"), out.map { it.name })
        assertEquals(1, out.single().channels.single().urls.size)
    }

    @Test
    fun liveCacheKeyIncludesHeadersAndFutureExpires() {
        val plain = Repo.LivePlaylistJob("https://example.com/list.m3u", "组")
        val headed = plain.copy(headers = mapOf("Referer" to "https://example.com/"))
        assertNotEquals(Repo.livePlaylistCacheName(plain), Repo.livePlaylistCacheName(headed))
        assertFalse(Repo.isLiveCacheFresh(2_000, 1_000))
        assertTrue(Repo.isLiveCacheFresh(1_000, 2_000))
    }

    private fun zipBytes(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun fakeJarBytes(marker: String): ByteArray = zipBytes(
        mapOf("classes.dex" to marker.toByteArray(Charsets.UTF_8)),
    )

    private fun ready(result: LocalPackageImport.Attempt): LocalPackageImport.PreparedPackage {
        assertTrue("expected Ready, got $result", result is LocalPackageImport.Attempt.Ready)
        return (result as LocalPackageImport.Attempt.Ready).pkg
    }

    @Test
    fun localPackageMultiConfigReferencedFileAndHashLength() {
        val filesDir = Files.createTempDirectory("fix101-files").toFile()
        val configA = """
            {"spider":"./jar/a.jar","sites":[
              {"key":"a","name":"A","type":3,"api":"csp_A","ext":"./data/a.txt"}
            ]}
        """.trimIndent()
        val configB = """
            {"spider":"./jar/b.jar","sites":[
              {"key":"b","name":"B","type":3,"api":"csp_B"}
            ]}
        """.trimIndent()
        val zip = zipBytes(
            mapOf(
                "config-a.json" to configA.toByteArray(Charsets.UTF_8),
                "config-b.json" to configB.toByteArray(Charsets.UTF_8),
                "jar/a.jar" to fakeJarBytes("a"),
                "jar/b.jar" to fakeJarBytes("b"),
                "data/a.txt" to "referenced".toByteArray(Charsets.UTF_8),
                "unreferenced.bin" to byteArrayOf(1, 2, 3),
            ),
        )
        val pkg = ready(LocalPackageImport.attemptImport(zip, filesDir, "multi.zip"))
        assertEquals(2, pkg.configTexts.size)
        assertTrue(pkg.dirName.substringAfterLast('-').length >= 16)
        val pkgDir = File(File(filesDir, "local-packages"), pkg.dirName)
        assertTrue(File(pkgDir, "data/a.txt").isFile)
        assertFalse(File(pkgDir, "unreferenced.bin").exists())
    }

    @Test
    fun localPackageFailedReimportKeepsOldPackage() {
        val filesDir = Files.createTempDirectory("fix101-files").toFile()
        val goodConfig = """
            {"spider":"./jar/a.jar","sites":[
              {"key":"a","name":"A","type":3,"api":"csp_A"}
            ]}
        """.trimIndent()
        val goodZip = zipBytes(
            mapOf(
                "config.json" to goodConfig.toByteArray(Charsets.UTF_8),
                "jar/a.jar" to fakeJarBytes("good"),
            ),
        )
        val first = ready(LocalPackageImport.attemptImport(goodZip, filesDir, "same.zip"))
        val pkgDir = File(File(filesDir, "local-packages"), first.dirName)
        val oldConfig = File(pkgDir, "config.json").readText()

        val badConfig = """
            {"spider":"./jar/missing.jar","sites":[
              {"key":"a","name":"A","type":3,"api":"csp_A"}
            ]}
        """.trimIndent()
        val badZip = zipBytes(
            mapOf("config.json" to badConfig.toByteArray(Charsets.UTF_8)),
        )
        val second = LocalPackageImport.attemptImport(badZip, filesDir, "same.zip")
        assertTrue(second is LocalPackageImport.Attempt.Failed)
        assertTrue(pkgDir.isDirectory)
        assertEquals(oldConfig, File(pkgDir, "config.json").readText())
        assertTrue(File(pkgDir, "jar/a.jar").isFile)
    }
}
