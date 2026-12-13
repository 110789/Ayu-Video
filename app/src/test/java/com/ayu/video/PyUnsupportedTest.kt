package com.ayu.video

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.0.15 阶段 8 单元测试（纯 JVM）：PY 全链路——
 * - 识别：粘贴的 Python 蜘蛛脚本按内容认成 PYTHON；
 * - 导入：粘贴 / 文件 / ZIP 里的 PY 脚本都只报“不支持”，不落库
 *   （v1.0.61 仍不支持粘贴导入——只支持配置里的 py 站）；
 * - 配置：配置里的 py 站（py_ 前缀 / .py 后缀）按“Python 蜘蛛”开关算
 *   可用/不可用（v1.0.61 起支持，开关默认开）；
 * - 运行时：开关关时 spiderFor 拦下 PY 站，报 UnsupportedEngine，
 *   不启动解释器；开关开时放行（JVM 无 Context，拦在 NotConfigured）。
 * 测试夹具全是本地手写内容，不用任何真实站点地址。
 */
class PyUnsupportedTest {

    private val pyScript = "from base.spider import Spider\nclass MySpider(Spider):\n    def homeContent(self, filter):\n        return {}\n"

    private val pyConfig = """{"spider": "", "sites": [
        {"key": "py1", "name": "PY测试站", "type": 3, "api": "py_MySpider"},
        {"key": "ok1", "name": "正常站", "type": 1, "api": "https://example.com/api.php/provide/vod/"}
    ], "parses": [], "lives": []}"""

    @Test
    fun detectPythonScriptByContent() {
        assertEquals(ImportKind.PYTHON, ImportFormat.detectText(pyScript))
        assertEquals(ImportKind.PYTHON, ImportFormat.detectText("from base.spider import Spider"))
        assertEquals(ImportKind.PYTHON, ImportFormat.detectText("import base.spider"))
        // 只有“python”这个词、没有 base.spider 导入的不算 PY 蜘蛛
        assertEquals(ImportKind.UNKNOWN, ImportFormat.detectText("print('hello python')"))
        val actions = ImportFormat.planText(pyScript)
        assertEquals(1, actions.size)
        assertTrue(actions[0] is ImportAction.PythonScript)
    }

    @Test
    fun pastePythonScriptReportsUnsupportedAndWritesNothing() = runBlocking {
        val before = Repo.sources.size
        val report = Repo.importText(pyScript)
        assertTrue("PY 脚本导入必须报错", report.errors.isNotEmpty())
        assertTrue("报错要说清是 Python 且不支持", report.errors.any { it.contains("Python") && it.contains("不支持") })
        assertTrue("PY 脚本不能产生站点报告", report.sites.isEmpty())
        assertEquals("PY 脚本不能写进源列表", before, Repo.sources.size)
    }

    @Test
    fun zipContainingPythonScriptReportsUnsupported() = runBlocking {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("spider.py"))
            zos.write(pyScript.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val before = Repo.sources.size
        val report = Repo.importBytes(out.toByteArray(), "test.zip")
        assertTrue("ZIP 里的 PY 脚本必须报错", report.errors.isNotEmpty())
        assertTrue(report.errors.any { it.contains("Python") && it.contains("不支持") })
        assertEquals(before, Repo.sources.size)
    }

    @Test
    fun configPySiteUsableWhenPyEnabled() {
        // v1.0.61：开关默认开，py 站算可用（AVAILABLE），原因空。
        AppSettings.setPyEnabled(true)
        try {
            val cfg = BoxConfigParser.parse(pyConfig)
            assertEquals("配置解析本身不应报错", null, cfg.error)
            val pySite = cfg.sites.first { it.key == "py1" }
            assertEquals("py", pySite.kind)
            assertTrue("开关开时 PY 站可用", pySite.usable)
            assertEquals("开关开时 PY 站原因应为空", "", pySite.reason)
            assertEquals(ImportSiteState.AVAILABLE, ImportFormat.stateForSite(pySite.kind, pySite.usable, pySite.reason, ""))
            assertEquals("", ImportFormat.reasonForSite(pySite.kind, pySite.usable, pySite.reason, ""))
            // 同一配置里的正常站不受影响
            val okSite = cfg.sites.first { it.key == "ok1" }
            assertEquals("json", okSite.kind)
            assertTrue(okSite.usable)
        } finally {
            AppSettings.setPyEnabled(true)
        }
    }

    @Test
    fun configPySiteUnsupportedWhenPyDisabled() {
        // v1.0.61：开关关时 py 站算不可用，原因点名设置项里的开关。
        AppSettings.setPyEnabled(false)
        try {
            val cfg = BoxConfigParser.parse(pyConfig)
            val pySite = cfg.sites.first { it.key == "py1" }
            assertEquals("py", pySite.kind)
            assertTrue("开关关时 PY 站不可用", !pySite.usable)
            assertTrue("PY 站原因要点名设置项", pySite.reason.contains("我的 → 扩展"))
            assertTrue("PY 站原因要点名 Python 蜘蛛", pySite.reason.contains("Python 蜘蛛"))
            assertEquals(ImportSiteState.UNSUPPORTED, ImportFormat.stateForSite(pySite.kind, pySite.usable, pySite.reason, ""))
            assertTrue(
                ImportFormat.reasonForSite(pySite.kind, pySite.usable, pySite.reason, "").contains("Python 蜘蛛"),
            )
        } finally {
            AppSettings.setPyEnabled(true)
        }
    }

    @Test
    fun pySuffixSiteIsAlsoPyKind() {
        AppSettings.setPyEnabled(true)
        try {
            val cfg = BoxConfigParser.parse(
                """{"sites": [{"key": "p2", "name": "PY后缀站", "type": 3, "api": "https://example.com/spider.py"}], "parses": [], "lives": []}""",
            )
            val site = cfg.sites.first()
            assertEquals("py", site.kind)
            // v1.0.61：开关开时 .py 后缀站也算可用。
            assertEquals(ImportSiteState.AVAILABLE, ImportFormat.stateForSite(site.kind, site.usable, site.reason, ""))
        } finally {
            AppSettings.setPyEnabled(true)
        }
    }

    @Test
    fun spiderForBlocksPySiteWhenDisabled() = runBlocking {
        // v1.0.61：开关关时 spiderFor 拦下 PY 站（不启动解释器，见 PyGateTest），
        // 原因点名设置项。
        AppSettings.setPyEnabled(false)
        try {
            val source = VideoSource("PY测试站", "py_MySpider", "爬虫", emptyList(), key = "py_test")
            try {
                Repo.spiderFor(source)
                fail("开关关时 PY 站必须被 spiderFor 拦下")
            } catch (e: SpiderLoadException) {
                val st = e.status
                assertTrue("状态必须是 UnsupportedEngine", st is SpiderJarLoader.JarStatus.UnsupportedEngine)
                val reason = (st as SpiderJarLoader.JarStatus.UnsupportedEngine).reason
                assertTrue("原因要点名 Python 蜘蛛，实际：$reason", reason.contains("Python 蜘蛛"))
                assertTrue("原因要点名设置项，实际：$reason", reason.contains("我的 → 扩展"))
            }
            // .py 后缀的 api 同样拦下
            val suffixSource = VideoSource("PY后缀站", "https://example.com/spider.py", "爬虫", emptyList(), key = "py_test2")
            try {
                Repo.spiderFor(suffixSource)
                fail("开关关时 .py 后缀的站也必须被拦下")
            } catch (e: SpiderLoadException) {
                assertTrue(e.status is SpiderJarLoader.JarStatus.UnsupportedEngine)
            }
        } finally {
            AppSettings.setPyEnabled(true)
        }
    }

    @Test
    fun spiderForGatePassesWhenPyEnabled() = runBlocking {
        // v1.0.61：开关开时门控放行——JVM 测试里没有 Android Context，
        // 拦在 NotConfigured 即证明门已开（真机整链仍待 PJZ110 验）。
        AppSettings.setPyEnabled(true)
        try {
            val source = VideoSource("PY测试站", "py_MySpider", "爬虫", emptyList(), key = "py_test")
            try {
                Repo.spiderFor(source)
                fail("JVM 测试里没有 Android Context，py 站应在门控之后因缺 Context 失败")
            } catch (e: SpiderLoadException) {
                assertTrue(
                    "开关开时门控应放行、不再报未开启，实际是 ${e.status}",
                    e.status is SpiderJarLoader.JarStatus.NotConfigured,
                )
            }
        } finally {
            AppSettings.setPyEnabled(true)
        }
    }
}
