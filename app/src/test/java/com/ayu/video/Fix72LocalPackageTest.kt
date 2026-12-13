package com.ayu.video

import com.github.catvod.utils.Crypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URL
import java.nio.file.Files
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.72 本地 zip 包导入（LocalPackageImport）单元测试，纯 JVM。
 * 测试夹具全是代码现场合成的小 zip，不用任何真实站点地址/真实包：
 * - 柒豪式布局（顶层文件夹 + 配置 + jar/py + logo）端到端；
 * - 相对路径解析（spider/py/js → 解包目录 file:// 地址 + 缓存预种）；
 * - zip slip 拦截、缺失文件报错、logo 等无关文件忽略；
 * - 非本地包（在线配置 / 无配置 zip）原样放行，不劫持原有导入路径。
 *
 * 真机才验的部分不在此列：DexClassLoader 真加载 jar、Chaquopy
 * 真跑 py 蜘蛛、parseBoxJson 落库后的浏览/测试（见汇报的待真机验）。
 */
class Fix72LocalPackageTest {

    private fun zipBytes(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            entries.forEach { (name, bytes) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    /** 最小假 jar：ZIP 魔数 + classes.dex 条目（prepareJar 的 checkFile 只验魔数）。 */
    private fun fakeJarBytes(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A, 0x30, 0x33, 0x35, 0x00))
            zos.closeEntry()
        }
        return out.toByteArray()
    }

    private val pyScript = "from base.spider import Spider\nclass MySpider(Spider):\n    pass\n"
    private val jsScript = "var rule = {title: 'test'};"

    /** 柒豪式配置：spider 相对 jar、一个 csp 站、一个相对 .py 站。 */
    private fun qihaoStyleConfig(): String = """
        {"spider": "./jar/test.jar", "sites": [
          {"key": "a", "name": "A站", "type": 3, "api": "csp_Test"},
          {"key": "p", "name": "P站", "type": 3, "api": "./py/sp.py"}
        ], "parses": [], "lives": []}
    """.trimIndent()

    private fun qihaoStyleZip(): ByteArray = zipBytes(
        mapOf(
            "pkg/config.json" to qihaoStyleConfig().toByteArray(Charsets.UTF_8),
            "pkg/jar/test.jar" to fakeJarBytes(),
            "pkg/py/sp.py" to pyScript.toByteArray(Charsets.UTF_8),
            "pkg/logo/123.png" to byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
        ),
    )

    private fun tempFilesDir(): File = Files.createTempDirectory("fix72-files").toFile()

    private fun readyOrFail(result: LocalPackageImport.Attempt): LocalPackageImport.PreparedPackage {
        if (result is LocalPackageImport.Attempt.Failed) {
            throw AssertionError("本应 Ready，却 Failed：${result.reason}")
        }
        assertTrue("本应 Ready，却是 $result", result is LocalPackageImport.Attempt.Ready)
        return (result as LocalPackageImport.Attempt.Ready).pkg
    }

    @Test
    fun qihaoLayout_endToEnd() {
        val filesDir = tempFilesDir()
        val pkg = readyOrFail(LocalPackageImport.attemptImport(qihaoStyleZip(), filesDir, "testpkg.zip"))
        // 解包目录：配置 + jar + py 写进去了，logo 被忽略。
        val pkgDir = File(File(filesDir, "local-packages"), pkg.dirName)
        assertTrue(File(pkgDir, "config.json").isFile)
        assertTrue(File(pkgDir, "jar/test.jar").isFile)
        assertTrue(File(pkgDir, "py/sp.py").isFile)
        assertFalse(File(pkgDir, "logo/123.png").exists())
        assertEquals(3, pkg.filesWritten)
        assertEquals(1, pkg.ignoredCount)
        assertTrue(pkg.warnings.isEmpty())
        // 改写后的配置：spider 是解包目录的 file:// 绝对地址。
        val cfg = BoxConfigParser.parse(pkg.configText, pkg.parseBaseUrl)
        assertEquals(null, cfg.error)
        assertTrue(cfg.spider.startsWith("file://"))
        assertTrue(cfg.spider.endsWith("/jar/test.jar"))
        // csp 站补了站级 jar（与 spider 同地址）；py 站 api 被补全成 file:// 地址。
        val csp = cfg.sites.first { it.api.startsWith("csp_") }
        assertEquals(cfg.spider, csp.jar)
        val py = cfg.sites.first { it.kind == "py" }
        assertTrue(py.api.startsWith("file://"))
        assertTrue(py.api.endsWith("/py/sp.py"))
        // jar 缓存已预种：文件名 = prepareJar 同款公式（sha256(解析后地址) + .jar），
        // 内容与包内 jar 一致，且已置只读（prepareJar 要求只读才肯给 DexClassLoader）。
        val resolvedJarUrl = URL(URL(pkg.parseBaseUrl), "./jar/test.jar").toString()
        assertEquals(resolvedJarUrl, cfg.spider)
        val cacheFile = File(File(filesDir, "spider"), Crypto.sha256(resolvedJarUrl) + ".jar")
        assertTrue(cacheFile.isFile)
        assertTrue(cacheFile.readBytes().contentEquals(fakeJarBytes()))
        assertTrue(cacheFile.setReadOnly())
        // py 缓存已预种：文件名 = PySource.scriptFileNameFor(解析后地址, api)，内容一致。
        val resolvedPyUrl = URL(URL(pkg.parseBaseUrl), "./py/sp.py").toString()
        assertEquals(resolvedPyUrl, py.api)
        val pyCache = File(File(filesDir, "imported-py"), PySource.scriptFileNameFor(resolvedPyUrl, py.api))
        assertTrue(pyCache.isFile)
        assertEquals(pyScript, pyCache.readText())
    }

    @Test
    fun zipSlip_rejected() {
        val filesDir = tempFilesDir()
        val evil = zipBytes(
            mapOf(
                "../evil.txt" to "x".toByteArray(Charsets.UTF_8),
                "config.json" to qihaoStyleConfig().toByteArray(Charsets.UTF_8),
                "jar/test.jar" to fakeJarBytes(),
                "py/sp.py" to pyScript.toByteArray(Charsets.UTF_8),
            ),
        )
        val result = LocalPackageImport.attemptImport(evil, filesDir, "evil.zip")
        assertTrue(result is LocalPackageImport.Attempt.Failed)
        val reason = (result as LocalPackageImport.Attempt.Failed).reason
        assertTrue(reason.contains("非法路径"))
        // 没有任何文件逃出 filesDir。
        assertFalse(File(filesDir.parentFile, "evil.txt").exists())
        assertFalse(File(filesDir, "evil.txt").exists())
    }

    @Test
    fun missingJar_failsWithReason() {
        val filesDir = tempFilesDir()
        val config = """
            {"spider": "./jar/missing.jar", "sites": [
              {"key": "a", "name": "A站", "type": 3, "api": "csp_Test"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(mapOf("config.json" to config.toByteArray(Charsets.UTF_8)))
        val result = LocalPackageImport.attemptImport(zip, filesDir, "nojars.zip")
        assertTrue(result is LocalPackageImport.Attempt.Failed)
        val reason = (result as LocalPackageImport.Attempt.Failed).reason
        assertTrue(reason.contains("./jar/missing.jar"))
        assertTrue(reason.contains("不在包里"))
        // 失败不留半吊子包目录。
        assertFalse(File(filesDir, "local-packages").exists())
    }

    @Test
    fun missingPy_failsWithReason() {
        val filesDir = tempFilesDir()
        val config = """
            {"spider": "./jar/test.jar", "sites": [
              {"key": "a", "name": "A站", "type": 3, "api": "csp_Test"},
              {"key": "p", "name": "P站", "type": 3, "api": "./py/nope.py"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(
            mapOf(
                "config.json" to config.toByteArray(Charsets.UTF_8),
                "jar/test.jar" to fakeJarBytes(),
            ),
        )
        val result = LocalPackageImport.attemptImport(zip, filesDir, "nopy.zip")
        assertTrue(result is LocalPackageImport.Attempt.Failed)
        val reason = (result as LocalPackageImport.Attempt.Failed).reason
        assertTrue(reason.contains("./py/nope.py"))
        assertTrue(reason.contains("不在包里"))
    }

    @Test
    fun missingJs_failsWithReason() {
        val filesDir = tempFilesDir()
        val config = """
            {"spider": "./jar/test.jar", "sites": [
              {"key": "j", "name": "J站", "type": 3, "api": "./js/nope.js"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(
            mapOf(
                "config.json" to config.toByteArray(Charsets.UTF_8),
                "jar/test.jar" to fakeJarBytes(),
            ),
        )
        val result = LocalPackageImport.attemptImport(zip, filesDir, "nojs.zip")
        assertTrue(result is LocalPackageImport.Attempt.Failed)
        val reason = (result as LocalPackageImport.Attempt.Failed).reason
        assertTrue(reason.contains("./js/nope.js"))
        assertTrue(reason.contains("不在包里"))
    }

    @Test
    fun relativeJs_becomesDrpy() {
        val filesDir = tempFilesDir()
        val config = """
            {"spider": "./jar/test.jar", "sites": [
              {"key": "a", "name": "A站", "type": 3, "api": "csp_Test"},
              {"key": "j", "name": "J站", "type": 3, "api": "./js/foo.js"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(
            mapOf(
                "config.json" to config.toByteArray(Charsets.UTF_8),
                "jar/test.jar" to fakeJarBytes(),
                "js/foo.js" to jsScript.toByteArray(Charsets.UTF_8),
            ),
        )
        val pkg = readyOrFail(LocalPackageImport.attemptImport(zip, filesDir, "js.zip"))
        val cfg = BoxConfigParser.parse(pkg.configText, pkg.parseBaseUrl)
        val jsSite = cfg.sites.first { it.name == "J站" }
        assertEquals("drpy://foo", jsSite.api)
        // 脚本已装进 imported-drpy，内容与包内一致（走现有本地 drpy 路径）。
        val installed = File(File(filesDir, "imported-drpy"), "foo.js")
        assertTrue(installed.isFile)
        assertEquals(jsScript, installed.readText())
        assertTrue(pkg.warnings.isEmpty())
    }

    @Test
    fun drpyConflict_warnsAndKeepsOldScript() {
        val filesDir = tempFilesDir()
        val dir = File(filesDir, "imported-drpy").apply { mkdirs() }
        File(dir, "foo.js").writeText("var rule = {title: 'old'};")
        val config = """
            {"spider": "./jar/test.jar", "sites": [
              {"key": "j", "name": "J站", "type": 3, "api": "./js/foo.js"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(
            mapOf(
                "config.json" to config.toByteArray(Charsets.UTF_8),
                "jar/test.jar" to fakeJarBytes(),
                "js/foo.js" to jsScript.toByteArray(Charsets.UTF_8),
            ),
        )
        val pkg = readyOrFail(LocalPackageImport.attemptImport(zip, filesDir, "conflict.zip"))
        assertTrue(pkg.warnings.any { it.contains("已存在且内容不同") && it.contains("foo") })
        // v1.0.101：冲突时不覆盖旧脚本，新脚本改名共存、api 改写到新脚本。
        assertEquals("var rule = {title: 'old'};", File(dir, "foo.js").readText())
        val cfg = BoxConfigParser.parse(pkg.configText, pkg.parseBaseUrl)
        val jsSite = cfg.sites.first { it.name == "J站" }
        assertTrue(jsSite.api.startsWith("drpy://foo-"))
    }

    @Test
    fun pyExtRelativePath_absolutized() {
        val filesDir = tempFilesDir()
        val config = """
            {"spider": "./jar/test.jar", "sites": [
              {"key": "p", "name": "P站", "type": 3, "api": "py_demo", "ext": "./py/sp.py"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(
            mapOf(
                "config.json" to config.toByteArray(Charsets.UTF_8),
                "jar/test.jar" to fakeJarBytes(),
                "py/sp.py" to pyScript.toByteArray(Charsets.UTF_8),
            ),
        )
        val pkg = readyOrFail(LocalPackageImport.attemptImport(zip, filesDir, "pyext.zip"))
        val cfg = BoxConfigParser.parse(pkg.configText, pkg.parseBaseUrl)
        val site = cfg.sites.first { it.name == "P站" }
        // ext 里的相对 .py 已改成 file:// 绝对地址，运行时不再依赖 spiderBaseUrl。
        assertTrue(site.ext.startsWith("file://"))
        assertTrue(site.ext.endsWith("/py/sp.py"))
        // py 缓存按 PySource.resolve(api, ext, baseUrl) 的解析结果预种。
        val resolved = PySource.resolve(site.api, site.ext, pkg.parseBaseUrl)
        assertTrue(resolved.url.startsWith("file://"))
        val cache = File(File(filesDir, "imported-py"), PySource.scriptFileNameFor(resolved.url, site.api))
        assertTrue(cache.isFile)
        assertEquals(pyScript, cache.readText())
    }

    @Test
    fun onlineConfig_notHijacked() {
        val filesDir = tempFilesDir()
        val config = """
            {"spider": "https://example.com/spider.jar", "sites": [
              {"key": "a", "name": "A站", "type": 1, "api": "https://example.com/api.php/provide/vod/"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(mapOf("config.json" to config.toByteArray(Charsets.UTF_8)))
        val result = LocalPackageImport.attemptImport(zip, filesDir, "online.zip")
        assertTrue(result is LocalPackageImport.Attempt.NotLocalPackage)
        assertFalse(File(filesDir, "local-packages").exists())
    }

    @Test
    fun zipWithoutConfig_notHijacked() {
        val filesDir = tempFilesDir()
        val zip = zipBytes(
            mapOf(
                "list.m3u" to "#EXTM3U\n#EXTINF:-1,央视一套\nhttps://example.com/cctv1.m3u8\n".toByteArray(Charsets.UTF_8),
                "player.js" to jsScript.toByteArray(Charsets.UTF_8),
            ),
        )
        val result = LocalPackageImport.attemptImport(zip, filesDir, "lists.zip")
        assertTrue(result is LocalPackageImport.Attempt.NotLocalPackage)
        assertFalse(File(filesDir, "local-packages").exists())
    }

    @Test
    fun relativeHttpApi_notHijacked() {
        // 相对接口地址（api/vod.php）不是包内文件引用，不触发本地包路径。
        val filesDir = tempFilesDir()
        val config = """
            {"spider": "", "sites": [
              {"key": "a", "name": "A站", "type": 1, "api": "api/vod.php"}
            ], "parses": [], "lives": []}
        """.trimIndent()
        val zip = zipBytes(mapOf("config.json" to config.toByteArray(Charsets.UTF_8)))
        val result = LocalPackageImport.attemptImport(zip, filesDir, "relapi.zip")
        assertTrue(result is LocalPackageImport.Attempt.NotLocalPackage)
    }

    @Test
    fun wrappedConfig_fallsBackToBaseUrl() {
        // Base64 包裹的配置无法改写文本：走回退路径（原文 + 解包目录作 baseUrl），
        // jar/py 缓存仍按解析后地址预种。
        val filesDir = tempFilesDir()
        val inner = qihaoStyleConfig()
        val b64 = Base64.getEncoder().encodeToString(inner.toByteArray(Charsets.UTF_8))
        val wrapped = "12345678**$b64"
        val zip = zipBytes(
            mapOf(
                "config.json" to wrapped.toByteArray(Charsets.UTF_8),
                "jar/test.jar" to fakeJarBytes(),
                "py/sp.py" to pyScript.toByteArray(Charsets.UTF_8),
            ),
        )
        val pkg = readyOrFail(LocalPackageImport.attemptImport(zip, filesDir, "wrapped.zip"))
        assertEquals(wrapped, pkg.configText)
        val cfg = BoxConfigParser.parse(pkg.configText, pkg.parseBaseUrl)
        assertEquals(null, cfg.error)
        assertEquals(2, cfg.sites.size)
        val resolvedJarUrl = URL(URL(pkg.parseBaseUrl), "./jar/test.jar").toString()
        val cacheFile = File(File(filesDir, "spider"), Crypto.sha256(resolvedJarUrl) + ".jar")
        assertTrue(cacheFile.isFile)
    }

    @Test
    fun reimport_samePackageIdempotent() {
        val filesDir = tempFilesDir()
        val zip = qihaoStyleZip()
        val first = readyOrFail(LocalPackageImport.attemptImport(zip, filesDir, "testpkg.zip"))
        val second = readyOrFail(LocalPackageImport.attemptImport(zip, filesDir, "testpkg.zip"))
        assertEquals(first.dirName, second.dirName)
        assertEquals(first.configText, second.configText)
        val pkgDir = File(File(filesDir, "local-packages"), first.dirName)
        assertTrue(File(pkgDir, "jar/test.jar").isFile)
        assertTrue(File(pkgDir, "py/sp.py").isFile)
    }

    @Test
    fun jarCacheFileName_matchesPrepareJarFormula() {
        // 与 SpiderJarLoader.prepareJar 同款公式：合法 32 位 hex md5 作文件名，
        // 否则 sha256(解析后地址)；非法 md5 不作文件名（防目录穿越）。
        val url = "file:///data/data/com.ayu.video/files/local-packages/pkg-abcdef01/jar/test.jar"
        assertEquals(Crypto.sha256(url) + ".jar", LocalPackageImport.jarCacheFileName(url))
        val md5 = "0123456789abcdef0123456789abcdef"
        assertEquals("$md5.jar", LocalPackageImport.jarCacheFileName("$url;md5;$md5"))
        assertEquals(
            Crypto.sha256(url) + ".jar",
            LocalPackageImport.jarCacheFileName("$url;md5;../../evil"),
        )
        // 同一地址在不同包目录下文件名不同（不会串包）。
        val other = "file:///data/data/com.ayu.video/files/local-packages/other-12345678/jar/test.jar"
        assertNotEquals(
            LocalPackageImport.jarCacheFileName(url),
            LocalPackageImport.jarCacheFileName(other),
        )
    }

    // v1.0.72 审查 LPI-1：公共前缀是多段（"pkg/sub/"）时，引用坐标必须
    // 剥掉整段前缀——只丢首段会把 "sub/jar/test.jar" 当坐标，落盘查找
    // 找不到（refs 检查靠全路径兜底通过，报错却是“文件不在包里”）。
    @Test
    fun multiSegmentPrefix_endToEnd() {
        val filesDir = tempFilesDir()
        val zip = zipBytes(
            mapOf(
                "pkg/sub/config.json" to qihaoStyleConfig().toByteArray(Charsets.UTF_8),
                "pkg/sub/jar/test.jar" to fakeJarBytes(),
                "pkg/sub/py/sp.py" to pyScript.toByteArray(Charsets.UTF_8),
            ),
        )
        val pkg = readyOrFail(LocalPackageImport.attemptImport(zip, filesDir, "nested.zip"))
        val pkgDir = File(File(filesDir, "local-packages"), pkg.dirName)
        assertTrue(File(pkgDir, "config.json").isFile)
        assertTrue(File(pkgDir, "jar/test.jar").isFile)
        assertTrue(File(pkgDir, "py/sp.py").isFile)
        val cfg = BoxConfigParser.parse(pkg.configText, pkg.parseBaseUrl)
        assertEquals(null, cfg.error)
        assertTrue(cfg.spider.endsWith("/jar/test.jar"))
        val cacheFile = File(File(filesDir, "spider"), Crypto.sha256(cfg.spider) + ".jar")
        assertTrue(cacheFile.isFile)
    }

    @Test
    fun resolveZipPath_normalizesDotSegments() {
        assertEquals("jar/test.jar", LocalPackageImport.resolveZipPath("", "./jar/test.jar"))
        assertEquals("jar/test.jar", LocalPackageImport.resolveZipPath("pkg", "./jar/test.jar"))
        assertEquals("other/x.py", LocalPackageImport.resolveZipPath("pkg/sub", "../other/x.py"))
        assertEquals(null, LocalPackageImport.resolveZipPath("", "../escape.jar"))
        assertEquals(null, LocalPackageImport.resolveZipPath("pkg", "../../escape.jar"))
        assertEquals("jar/test.jar", LocalPackageImport.resolveZipPath("", "/jar/test.jar"))
        // LPI-1：多段前缀按段数剥（默认 1 段的老口径不动）。
        assertEquals("jar/test.jar", LocalPackageImport.resolveZipPath("pkg/sub", "./jar/test.jar", 2))
        assertEquals(null, LocalPackageImport.resolveZipPath("pkg/sub", "../other/x.py", 2))
        assertEquals("jar/test.jar", LocalPackageImport.resolveZipPath("a/b/c", "./jar/test.jar", 3))
    }

    @Test
    fun packageDirName_isStableAndSafe() {
        val bytes = "fake-zip-bytes".toByteArray(Charsets.UTF_8)
        val a = LocalPackageImport.packageDirName("柒豪包.zip", bytes)
        val b = LocalPackageImport.packageDirName("柒豪包.zip", bytes)
        assertEquals(a, b)
        assertTrue(a.matches(Regex("[A-Za-z0-9._-]+")))
        assertTrue(a.contains("-"))
        assertNotEquals(a, LocalPackageImport.packageDirName("柒豪包.zip", "other-bytes".toByteArray(Charsets.UTF_8)))
        // 空名回退到 pkg- 前缀。
        assertTrue(LocalPackageImport.packageDirName("", bytes).startsWith("pkg-"))
    }
}
