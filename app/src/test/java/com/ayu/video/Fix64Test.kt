package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.0.64 单测。
 * - 任务一：MacCms XML 采集源解析。固件是 2026-12-10 构建机从真实站拉回的
 *   原样响应（app/src/test/resources/xml_*.xml）：白嫖 kxgav 与大地 dadiapi
 *   的列表（各 20 条）与详情（各 1 条）。JSON 路径不动，另有容错用例。
 * - 任务二：远端 .py/.js 下载重试（AppHttp.downloadWithRetry）+ 超时常量。
 * - 任务三：testSourceOnce 的 0 条文案（纯函数 formatMacTestResult /
 *   formatSpiderTestResult）。
 */
class Fix64Test {

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResource(name)!!.readText(Charsets.UTF_8)

    // ---------- 任务一：XML 解析 ----------

    @Test
    fun xmlList_baipiao_parses20Items() {
        val r = MacCms.parseResp(fixture("xml_baipiao_list.xml"))
        assertEquals(20, r.list.size)
        assertEquals(24550, r.total)
        assertEquals(1228, r.pageCount)
        assertEquals(1, r.page)
        val first = r.list[0]
        assertEquals("257649", first.id)
        assertEquals("21", first.typeId)
        assertTrue(first.name.startsWith("《硬核"))
        assertEquals("", first.typeName)
        assertEquals("", first.remarks)
        assertEquals("", first.pic)
        assertEquals("", first.playFrom)
        assertEquals("", first.playUrl)
        // 白嫖的 <class></class> 是空的：分类 0 个（源站本身没给分类名），
        // 列表照常用，不因此抛错。
        assertTrue(r.classes.isEmpty())
    }

    @Test
    fun xmlList_dadi_parses20ItemsAndClasses() {
        val r = MacCms.parseResp(fixture("xml_dadi_list.xml"))
        assertEquals(20, r.list.size)
        assertEquals(282291, r.total)
        assertEquals(14115, r.pageCount)
        val first = r.list[0]
        assertEquals("295438", first.id)
        assertEquals("28", first.typeId)
        assertEquals("AV明星", first.typeName)
        assertEquals("HD", first.remarks)
        assertEquals(29, r.classes.size)
        assertEquals("1", r.classes[0].id)
        assertEquals("日韩无码", r.classes[0].name)
    }

    @Test
    fun xmlDetail_baipiao_mapsPicAndPlayUrl() {
        val r = MacCms.parseResp(fixture("xml_baipiao_detail.xml"))
        assertEquals(1, r.list.size)
        val v = r.list[0]
        assertEquals("257649", v.id)
        assertEquals(
            "https://pic24.anzise.com/pic/20220501/eb4d8d23ff89076c334d59620233c167/1.jpg",
            v.pic,
        )
        assertEquals("2026", v.year)
        assertEquals("ckplayer", v.playFrom)
        assertTrue(v.playUrl.contains("video24.bpzy1.com"))
        assertTrue(v.playUrl.endsWith("index.m3u8"))
    }

    @Test
    fun xmlDetail_dadi_mapsFlagAndNamedEpisode() {
        val r = MacCms.parseResp(fixture("xml_dadi_detail.xml"))
        assertEquals(1, r.list.size)
        val v = r.list[0]
        assertEquals("295438", v.id)
        assertEquals("dadim3u8", v.playFrom)
        assertTrue(v.playUrl.startsWith("HD\$https://2612.dadi2026.com/"))
        assertTrue(v.content.isNotEmpty())
        assertEquals("0", v.year)
    }

    @Test
    fun xmlEmptyList_returnsEmptyWithoutThrowing() {
        val r = MacCms.parseResp(
            """<?xml version="1.0" encoding="utf-8"?><rss version="5.1">""" +
                """<list page="1" pagecount="0" pagesize="20" recordcount="0"></list></rss>""",
        )
        assertTrue(r.list.isEmpty())
        assertEquals(0, r.total)
        assertTrue(r.classes.isEmpty())
    }

    @Test
    fun xmlWithoutDeclaration_parses() {
        val r = MacCms.parseResp(
            """<rss version="5.1"><list page="1" pagecount="1" recordcount="1">""" +
                """<video><id>7</id><tid>3</tid><name><![CDATA[片名]]></name>""" +
                """<type>电影</type><note>完结</note></video></list></rss>""",
        )
        assertEquals(1, r.list.size)
        assertEquals("7", r.list[0].id)
        assertEquals("电影", r.list[0].typeName)
        assertEquals("完结", r.list[0].remarks)
    }

    @Test
    fun xmlMalformed_throwsReadableError() {
        try {
            MacCms.parseResp("""<?xml version="1.0"?><rss><list><video><id>1""")
            fail("应抛 XML 解析错")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("XML"))
        }
    }

    @Test
    fun nonJsonNonXml_stillReportsSnippet() {
        try {
            MacCms.parseResp("hello world")
            fail("应抛错")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("该源返回"))
        }
    }

    @Test
    fun jsonPath_unchanged() {
        val r = MacCms.parseResp(
            """{"code":1,"msg":"ok","page":1,"pagecount":2,"total":3,"list":[""" +
                """{"vod_id":"9","vod_name":"片X","type_id":"2","type_name":"剧集","vod_pic":"p","vod_remarks":"r","vod_play_from":"f","vod_play_url":"u","vod_year":"2024","vod_area":"内地","vod_actor":"a","vod_director":"d","vod_content":"c","vod_class":"","vod_score":"8.1"}]}""",
        )
        assertEquals(1, r.list.size)
        assertEquals("9", r.list[0].id)
        assertEquals("f", r.list[0].playFrom)
        assertEquals(3, r.total)
    }

    // ---------- 任务二：下载重试 ----------

    @Test
    fun downloadTimeoutConstants_relaxedTo25s() {
        assertEquals(25_000, PySource.REMOTE_PY_TIMEOUT_MS)
        assertEquals(25_000L, JsSpider.REMOTE_JS_TIMEOUT_MS)
        assertEquals(2, AppHttp.REMOTE_DOWNLOAD_ATTEMPTS)
    }

    @Test
    fun downloadWithRetry_retriesOnceOnTimeoutThenSucceeds() {
        var calls = 0
        val out = AppHttp.downloadWithRetry({
            calls++
            if (calls == 1) throw java.io.InterruptedIOException("timeout")
            "ok".toByteArray(Charsets.UTF_8)
        })
        assertEquals("ok", String(out, Charsets.UTF_8))
        assertEquals(2, calls)
    }

    @Test
    fun downloadWithRetry_bothFailThrowsAfterTwoAttempts() {
        var calls = 0
        try {
            AppHttp.downloadWithRetry({
                calls++
                throw java.io.InterruptedIOException("timeout")
            })
            fail("应抛错")
        } catch (e: java.io.InterruptedIOException) {
            assertEquals(2, calls)
        }
    }

    @Test
    fun downloadWithRetry_firstSuccessNoSecondCall() {
        var calls = 0
        val out = AppHttp.downloadWithRetry({
            calls++
            "ok".toByteArray(Charsets.UTF_8)
        })
        assertEquals("ok", String(out, Charsets.UTF_8))
        assertEquals(1, calls)
    }

    @Test
    fun downloadWithRetry_http404NotRetried() {
        var calls = 0
        try {
            AppHttp.downloadWithRetry({
                calls++
                throw RuntimeException("HTTP 404")
            })
            fail("应抛错")
        } catch (e: RuntimeException) {
            assertEquals("HTTP 404", e.message)
            assertEquals(1, calls)
        }
    }

    @Test
    fun downloadWithRetry_http500RetriedOnce() {
        var calls = 0
        try {
            AppHttp.downloadWithRetry({
                calls++
                throw RuntimeException("HTTP 500")
            })
            fail("应抛错")
        } catch (e: RuntimeException) {
            assertEquals(2, calls)
        }
    }

    // ---------- 任务三：测试 0 条文案 ----------

    @Test
    fun formatMacTestResult_zeroItemsWarns() {
        val s = formatMacTestResult(0, 0)
        assertTrue(s.startsWith("⚠"))
        assertTrue(s.contains("0 条"))
    }

    @Test
    fun formatMacTestResult_withItemsPasses() {
        val s = formatMacTestResult(5, 100)
        assertTrue(s.startsWith("✓"))
        assertTrue(s.contains("5 条"))
    }

    @Test
    fun formatSpiderTestResult_zeroListWarns() {
        val s = formatSpiderTestResult(29, 0)
        assertTrue(s.startsWith("⚠"))
        assertTrue(s.contains("29 个分类"))
        assertTrue(s.contains("0 条"))
    }

    @Test
    fun formatSpiderTestResult_withListPasses() {
        val s = formatSpiderTestResult(29, 5)
        assertTrue(s.startsWith("✓"))
    }

    @Test
    fun formatSpiderTestResult_noCatsNoListFails() {
        val s = formatSpiderTestResult(0, 0)
        assertTrue(s.startsWith("✗"))
    }

    // 注：本文件 v1.0.64 时曾钉版本号（version_1_0_64），v1.0.65 起版
    // 本钉子只留最新版 Fix65Test 一处，旧钉已删——否则每次升版旧钉必炸。
}
