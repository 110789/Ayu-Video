package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v1.0.61 固定回归测试（纯 JVM）：
 * ① PySource 解析形态与错误（py_ / .py / py_url / 相对地址 / 命名防投毒 /
 *    非脚本内容拒绝）；② Chaquopy 配置钉死（Python 3.12 单版本、5 个 pip
 *    包、排除清单、arm64-v8a 单 ABI、proguard keep、Chaquopy 17.2.0）；
 * ③ Python 桥文件存在且有约定的入口；④ PY 开关默认开（源码钉死）。
 * 工作目录可能是 app/ 也可能是工程根目录，文件查找双候选（JsGateTest 同款）。
 */
class Fix61Test {

    private fun readFile(vararg candidates: String): String {
        val f = candidates.map { File(it) }.firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到文件（工作目录=${File(".").absolutePath}）：${candidates.joinToString()}")
        return f.readText()
    }

    // ---------- ① PySource ----------

    @Test
    fun pySource_pyApiWithUrlExt() {
        val r = PySource.resolve("py_demo", "https://example.com/spider.py", "")
        assertEquals("https://example.com/spider.py", r.url)
        assertEquals("", r.initExtend)
    }

    @Test
    fun pySource_pyApiWithJsonExtPyUrl() {
        val r = PySource.resolve("py_demo", """{"py_url": "https://example.com/s.py", "a": 1}""", "")
        assertEquals("https://example.com/s.py", r.url)
        // ext 原文透传给 init（蜘蛛自己解析 JSON；py_url 也在里面，不丢配置）。
        assertEquals("""{"py_url": "https://example.com/s.py", "a": 1}""", r.initExtend)
    }

    @Test
    fun pySource_pyApiWithJsonExtWithoutPyUrl_fails() {
        try {
            PySource.resolve("py_demo", """{"a": 1}""", "")
            fail("ext 是 JSON 但没有 py_url 时应报错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("py_url") == true)
        }
    }

    @Test
    fun pySource_pyApiWithEmptyExt_fails() {
        try {
            PySource.resolve("py_demo", "", "")
            fail("ext 为空时应报错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("ext") == true)
        }
    }

    @Test
    fun pySource_pyUrlApi() {
        val r = PySource.resolve("https://example.com/spider.py", "", "")
        assertEquals("https://example.com/spider.py", r.url)
        assertEquals("", r.initExtend)
    }

    @Test
    fun pySource_pyUrlApiWithExtPassesExtendThrough() {
        val r = PySource.resolve("https://example.com/spider.py", """{"a": 1}""", "")
        assertEquals("https://example.com/spider.py", r.url)
        assertEquals("""{"a": 1}""", r.initExtend)
    }

    @Test
    fun pySource_relativePyUrlResolvedAgainstBase() {
        val r = PySource.resolve("py/spider.py", "", "https://example.com/tv.json")
        assertEquals("https://example.com/py/spider.py", r.url)
    }

    @Test
    fun pySource_relativePyUrlWithoutBase_staysAsIs() {
        // 与 BoxConfig.normalizeApi 同款：没有 baseUrl 时相对地址原样返回，
        // 到下载那步再报“地址不是 http(s)”（PySpider.resolveScript）。
        val r = PySource.resolve("py/spider.py", "", "")
        assertEquals("py/spider.py", r.url)
    }

    @Test
    fun pySource_nonPyApi_fails() {
        try {
            PySource.resolve("csp_Demo", "", "")
            fail("非 py 的 api 应报错")
        } catch (e: IllegalStateException) {
            assertTrue(e.message?.contains("不是 py 蜘蛛地址") == true)
        }
    }

    @Test
    fun pySource_scriptFileName_isStableAndDistinct() {
        val a = PySource.scriptFileNameFor("https://example.com/spider.py", "py_demo")
        val b = PySource.scriptFileNameFor("https://example.com/spider.py", "py_demo")
        assertEquals("同一地址命名应稳定", a, b)
        assertTrue("命名应带 sha256 摘要", a.matches(Regex("[0-9a-f]{64}_.*\\.py")))
        val c = PySource.scriptFileNameFor("https://example.com/other.py", "py_demo")
        assertNotEquals("不同地址命名应不同（防投毒）", a, c)
    }

    @Test
    fun pySource_plausibility_rejectsHtmlAndEmpty() {
        assertTrue(PySource.isPlausiblePyScript("from base.spider import Spider\nclass Spider(Spider):\n    pass\n"))
        assertFalse("HTML 错误页不是 Python", PySource.isPlausiblePyScript("<html><body>404</body></html>"))
        assertFalse("空内容不是 Python", PySource.isPlausiblePyScript(""))
        assertFalse("纯空白不是 Python", PySource.isPlausiblePyScript("   \n  "))
    }

    // ---------- ② Chaquopy 配置钉死 ----------

    @Test
    fun chaquopy_versionPinned() {
        val toml = readFile("gradle/libs.versions.toml", "../gradle/libs.versions.toml")
        assertTrue("Chaquopy 应钉在 17.2.0", toml.contains("chaquopy = \"17.2.0\""))
        assertTrue("chaquo-python 插件应走 version catalog", toml.contains("chaquo-python"))
    }

    @Test
    fun chaquopy_gradleBlock_minimal() {
        val gradle = readFile("build.gradle.kts", "app/build.gradle.kts")
        // Python 只选一个版本（本机只有 3.12.3；3.13 在本机构不了）。
        assertTrue(gradle.contains("version = \"3.12\""))
        assertTrue(gradle.contains("buildPython(\"python3.12\")"))
        // pip 只装 py 蜘蛛真正要用的 5 个包（钉死版本）。
        for (pkg in listOf(
            "install(\"requests==2.32.3\")",
            "install(\"beautifulsoup4==4.12.3\")",
            "install(\"soupsieve==2.5\")",
            "install(\"lxml==5.3.0\")",
            "install(\"pycryptodome==3.21.0\")",
        )) {
            assertTrue("应安装 $pkg", gradle.contains(pkg))
        }
        // 排除清单：这些包一个都不装（只查 install( 行，注释里提名字不算）。
        // v1.0.68：pyquery 已进 pip 清单（install("pyquery==2.1.0")，与
        // cssselect 一起补，见 Fix68PyTest），不再是排除项，从清单里去掉；
        // cssselect 从未进过排除清单，无需同步。
        for (pkg in listOf("numpy", "cryptography", "ujson", "cachetools", "cffi", "pywasm", "yapf")) {
            assertFalse("不应安装 $pkg", gradle.contains("install(\"$pkg"))
        }
        // ABI 只留 arm64-v8a（整个文件只有一处 abiFilters）。
        assertEquals(1, gradle.split("abiFilters").size - 1)
        assertTrue(gradle.contains("abiFilters += \"arm64-v8a\""))
        assertFalse("不应留 armeabi-v7a", gradle.contains("armeabi-v7a\""))
        assertFalse("不应留 x86 ABI", gradle.contains("\"x86\""))
        // pip 走出口代理的 TLS 中间人证书（文件在就传 --cert）。
        assertTrue(gradle.contains("--cert"))
    }

    @Test
    fun chaquopy_proguardKeepsRuntime() {
        // proguard-rules.pro 在 app 模块根目录，不在 src/main 下。
        val proguard = readFile("proguard-rules.pro", "app/proguard-rules.pro")
        assertTrue(proguard.contains("-keep class com.chaquo.python.**"))
    }

    // ---------- ③ Python 桥文件 ----------

    @Test
    fun pythonBridgeFiles_existWithRequiredEntryPoints() {
        val bridge = readFile("src/main/python/pybridge.py", "app/src/main/python/pybridge.py")
        for (fn in listOf(
            "def load(", "def bind_net(", "def init_spider(",
            "def invoke_json(", "def invoke_bool(", "def invoke_str(",
            "def invoke_proxy(", "def destroy_spider(",
            "class PyNetAdapter", "class PyLocalAdapter",
        )) {
            assertTrue("pybridge.py 应有 $fn", bridge.contains(fn))
        }
        val base = readFile("src/main/python/base/spider.py", "app/src/main/python/base/spider.py")
        for (fn in listOf(
            "class Spider", "def homeContent", "def categoryContent",
            "def detailContent", "def searchContent", "def playerContent",
            "def proxyUrl", "def init(",
        )) {
            assertTrue("base/spider.py 应有 $fn", base.contains(fn))
        }
        assertTrue("proxyUrl 应走 do=py", base.contains("\"do\": \"py\""))
    }

    // ---------- ④ PY 开关默认开 ----------

    @Test
    fun pySwitch_defaultOn_pinnedInSource() {
        val settings = readFile(
            "src/main/java/com/ayu/video/AppSettings.kt",
            "app/src/main/java/com/ayu/video/AppSettings.kt",
        )
        assertTrue("PY 开关默认应为开", settings.contains("_pyEnabled = MutableStateFlow(true)"))
        assertTrue("PY 开关应有 setter", settings.contains("fun setPyEnabled("))
    }
}
