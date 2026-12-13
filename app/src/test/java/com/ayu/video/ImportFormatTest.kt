package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.0.15 阶段 1 单元测试（纯 JVM）：
 * - 按内容识别格式（不看后缀）：JSON / M3U / TXT / ZIP / drpy / PY / 未知；
 * - ZIP 安全解压：zip slip 拒绝、文件数上限、空包；
 * - 分发计划：ZIP 递归分发、嵌套 ZIP、无法识别。
 * 测试夹具全是本地手写内容，不用任何真实站点地址。
 */
class ImportFormatTest {

    private fun zipBytes(entries: Map<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            entries.forEach { (name, content) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(content.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private val jsonConfig = """{"spider": "", "sites": [{"key": "a", "name": "A站", "type": 1, "api": "https://example.com/api.php/provide/vod/"}], "parses": [], "lives": []}"""
    private val m3uList = "#EXTM3U\n#EXTINF:-1,央视一套\nhttps://example.com/cctv1.m3u8\n"
    private val txtList = "央视,#genre#\n央视一套,https://example.com/cctv1.m3u8\n"
    private val drpyScript = "var rule = {title: '测试', home: () => {}};"
    private val pyScript = "from base.spider import Spider\nclass MySpider(Spider):\n    pass\n"

    @Test
    fun detectByContentNotSuffix() {
        assertEquals(ImportKind.JSON, ImportFormat.detect(jsonConfig.toByteArray(Charsets.UTF_8)))
        // JSONC 注释开头也认 JSON
        assertEquals(ImportKind.JSON, ImportFormat.detectText("// 注释\n$jsonConfig"))
        // BOM 开头也认
        assertEquals(ImportKind.JSON, ImportFormat.detectText("\uFEFF$jsonConfig"))
        assertEquals(ImportKind.M3U, ImportFormat.detectText(m3uList))
        assertEquals(ImportKind.TXT, ImportFormat.detectText(txtList))
        // TXT 的“频道名,http 地址”行也认
        assertEquals(ImportKind.TXT, ImportFormat.detectText("央视一套,https://example.com/cctv1.m3u8\n"))
        assertEquals(ImportKind.DRPY, ImportFormat.detectText(drpyScript))
        assertEquals(ImportKind.PYTHON, ImportFormat.detectText(pyScript))
        assertEquals(ImportKind.PYTHON, ImportFormat.detectText("from base.spider import Spider"))
        assertEquals(ImportKind.ZIP, ImportFormat.detect(zipBytes(mapOf("a.json" to jsonConfig))))
        assertEquals(ImportKind.UNKNOWN, ImportFormat.detectText("这是一段看不懂的文字"))
        assertEquals(ImportKind.UNKNOWN, ImportFormat.detectText(""))
    }

    @Test
    fun extractZipRejectsZipSlip() {
        val evil = zipBytes(mapOf("../evil.txt" to "x", "ok.json" to jsonConfig))
        try {
            ImportFormat.extractZip(evil)
            throw AssertionError("含 .. 路径的 ZIP 应该被拒绝")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("非法路径"))
        }
        val abs = zipBytes(mapOf("/tmp/evil.txt" to "x"))
        try {
            ImportFormat.extractZip(abs)
            throw AssertionError("绝对路径的 ZIP 应该被拒绝")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("非法路径"))
        }
    }

    @Test
    fun extractZipRejectsTooManyFiles() {
        val many = (1..101).associate { "f$it.txt" to "x" }
        try {
            ImportFormat.extractZip(zipBytes(many))
            throw AssertionError("超过 100 个文件的 ZIP 应该被拒绝")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("100"))
        }
    }

    @Test
    fun extractZipRejectsEmptyZip() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { }
        try {
            ImportFormat.extractZip(out.toByteArray())
            throw AssertionError("空 ZIP 应该报错")
        } catch (e: RuntimeException) {
            assertTrue(e.message!!.contains("没有文件"))
        }
    }

    @Test
    fun planDispatchesEachKind() {
        val json = ImportFormat.planText(jsonConfig)
        assertEquals(1, json.size)
        assertTrue(json[0] is ImportAction.JsonConfig)

        val m3u = ImportFormat.planText(m3uList)
        assertTrue(m3u[0] is ImportAction.LiveList)
        assertEquals(ImportKind.M3U, (m3u[0] as ImportAction.LiveList).kind)

        val txt = ImportFormat.planText(txtList)
        assertTrue(txt[0] is ImportAction.LiveList)
        assertEquals(ImportKind.TXT, (txt[0] as ImportAction.LiveList).kind)

        val drpy = ImportFormat.planText(drpyScript, "test.js")
        assertTrue(drpy[0] is ImportAction.DrpyScript)
        assertEquals("test.js", (drpy[0] as ImportAction.DrpyScript).fileName)

        val py = ImportFormat.planText(pyScript, "spider.py")
        assertTrue(py[0] is ImportAction.PythonScript)

        val unknown = ImportFormat.planText("看不懂")
        assertTrue(unknown[0] is ImportAction.Unsupported)
        assertTrue((unknown[0] as ImportAction.Unsupported).reason.contains("无法识别"))
    }

    @Test
    fun planRecursesIntoZip() {
        val zip = zipBytes(
            mapOf(
                "config.json" to jsonConfig,
                "lists/cctv.m3u" to m3uList,
                "drpy/test.js" to drpyScript,
                "spider.py" to pyScript,
                "readme.txt" to "看不懂",
            ),
        )
        val actions = ImportFormat.plan(zip, "pack.zip")
        assertEquals(5, actions.size)
        assertTrue(actions[0] is ImportAction.JsonConfig)
        assertTrue(actions[1] is ImportAction.LiveList)
        assertTrue(actions[2] is ImportAction.DrpyScript)
        assertTrue(actions[3] is ImportAction.PythonScript)
        assertTrue(actions[4] is ImportAction.Unsupported)
    }

    @Test
    fun planRecursesIntoNestedZip() {
        val inner = zipBytes(mapOf("inner.json" to jsonConfig))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("inner.zip"))
            zos.write(inner)
            zos.closeEntry()
        }
        val actions = ImportFormat.plan(out.toByteArray(), "outer.zip")
        assertEquals(1, actions.size)
        assertTrue(actions[0] is ImportAction.JsonConfig)
    }

    @Test
    fun planRejectsZipSlipAsUnsupported() {
        val evil = zipBytes(mapOf("../evil.txt" to "x"))
        val actions = ImportFormat.plan(evil, "evil.zip")
        assertEquals(1, actions.size)
        assertTrue(actions[0] is ImportAction.Unsupported)
        assertTrue((actions[0] as ImportAction.Unsupported).reason.contains("非法路径"))
    }

    // ---------- v1.0.23：内容框粘贴单个网址 ----------

    @Test
    fun isSingleUrl_onlyBareHttpUrl() {
        assertTrue(ImportFormat.isSingleUrl("https://live.zbds.top/tv/iptv4.txt"))
        assertTrue(ImportFormat.isSingleUrl("  http://127.0.0.1:8080/list.m3u  \n"))
        assertTrue(!ImportFormat.isSingleUrl("https://example.com/a.txt\nhttps://example.com/b.txt"))
        assertTrue(!ImportFormat.isSingleUrl("https://example.com/a.txt 央视一套"))
        assertTrue(!ImportFormat.isSingleUrl("央视一套,https://example.com/cctv1.m3u8"))
        assertTrue(!ImportFormat.isSingleUrl("just some garbage"))
        assertTrue(!ImportFormat.isSingleUrl(""))
        assertTrue(!ImportFormat.isSingleUrl("ftp://example.com/x.txt"))
        // v1052 part5 P2-26：localhost 也认——以前只认 host 里有点，
        // http://localhost:8080/… 得不到“检测到网址”的指引。
        assertTrue(ImportFormat.isSingleUrl("https://localhost/x.txt"))
    }

    @Test
    fun planBareUrl_reportsHelpfulHint() {
        val actions = ImportFormat.planText("https://live.zbds.top/tv/iptv4.txt", "粘贴内容")
        assertEquals(1, actions.size)
        assertTrue(actions[0] is ImportAction.Unsupported)
        val reason = (actions[0] as ImportAction.Unsupported).reason
        assertTrue("reason=$reason", reason.contains("检测到网址"))
        assertTrue("reason=$reason", reason.contains("导入地址"))
        assertTrue("reason=$reason", !reason.contains("无法识别的文件格式"))
    }

    @Test
    fun planUnknownNonUrl_stillGenericReason() {
        val actions = ImportFormat.planText("just some garbage", "粘贴内容")
        assertEquals(1, actions.size)
        assertTrue(actions[0] is ImportAction.Unsupported)
        assertTrue((actions[0] as ImportAction.Unsupported).reason.contains("无法识别的文件格式"))
    }
}
