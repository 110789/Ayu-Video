package com.ayu.video

import com.github.catvod.utils.Crypto
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.73：本地 zip 包导入在真机上失败的复现 + 回归（LPI-2）。
 *
 * 根因：安卓 filesDir 在 /data/data/<pkg> 下，而 /data/data 是指向
 * /data/user/0 的软链接——filesDir.absolutePath 与 canonicalFile
 * 不一致。tryRewriteConfig 拼 spider 的 file:// 地址用的是
 * resolveLocalFile 返回的 canonicalFile，seedOneJar 里 fileFromFileUrl
 * 的 base 却是 fileUrlFor(pkgDir) 的 absolutePath（未规范化），
 * startsWith 比对失败，jar 明明已解包却报“不在包里”。
 * 构建机 /tmp 没有软链接成分，旧单测全过，真机才炸；本文件用软链接
 * filesDir 复现手机环境。
 */
class Fix73LocalPackageSymlinkTest {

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

    /**
     * 手机式 filesDir：真实目录 + 指向它的软链接，复现
     * /data/data（软链接）→ /data/user/0（真实目录）。
     * 返回软链接那一侧的 File（即 App 拿到的 filesDir 形态）。
     */
    private fun symlinkedFilesDir(): File {
        val realRoot = Files.createTempDirectory("fix73-real").toFile()
        val linkParent = Files.createTempDirectory("fix73-link-parent").toFile()
        val linked = File(linkParent, "files")
        Files.createSymbolicLink(linked.toPath(), realRoot.toPath())
        // 复现前提：软链接侧的 absolutePath 与 canonical 确实不一致，
        // 否则这个测试测了个寂寞。
        assertNotEquals(linked.absolutePath, linked.canonicalFile.absolutePath)
        return linked
    }

    private fun readyOrFail(result: LocalPackageImport.Attempt): LocalPackageImport.PreparedPackage {
        if (result is LocalPackageImport.Attempt.Failed) {
            throw AssertionError("本应 Ready，却 Failed：${result.reason}")
        }
        assertTrue("本应 Ready，却是 $result", result is LocalPackageImport.Attempt.Ready)
        return (result as LocalPackageImport.Attempt.Ready).pkg
    }

    @Test
    fun symlinkedFilesDir_endToEnd() {
        val filesDir = symlinkedFilesDir()
        val realRoot = filesDir.canonicalFile
        val pkg = readyOrFail(LocalPackageImport.attemptImport(qihaoStyleZip(), filesDir, "testpkg.zip"))
        // 解包目录与预种缓存都应落在真实目录（canonical 路径）下。
        val pkgDir = File(File(realRoot, "local-packages"), pkg.dirName)
        assertTrue(File(pkgDir, "config.json").isFile)
        assertTrue(File(pkgDir, "jar/test.jar").isFile)
        assertTrue(File(pkgDir, "py/sp.py").isFile)
        val cfg = BoxConfigParser.parse(pkg.configText, pkg.parseBaseUrl)
        assertEquals(null, cfg.error)
        // 改写后的 spider 与 parseBaseUrl 必须是 canonical 地址（两边同一份写法）。
        val canonicalPrefix = "file://localhost" + realRoot.absolutePath
        assertTrue("parseBaseUrl 应是 canonical 地址：${pkg.parseBaseUrl}", pkg.parseBaseUrl.startsWith(canonicalPrefix))
        assertTrue("spider 应是 canonical 地址：${cfg.spider}", cfg.spider.startsWith(canonicalPrefix))
        assertTrue(cfg.spider.endsWith("/jar/test.jar"))
        // jar 缓存已预种进真实目录。
        val cacheFile = File(File(realRoot, "spider"), Crypto.sha256(cfg.spider) + ".jar")
        assertTrue(cacheFile.isFile)
        assertTrue(cacheFile.readBytes().contentEquals(fakeJarBytes()))
        // py 缓存已预种进真实目录。
        val py = cfg.sites.first { it.kind == "py" }
        val pyCache = File(File(realRoot, "imported-py"), PySource.scriptFileNameFor(py.api, py.api))
        assertTrue(pyCache.isFile)
        assertEquals(pyScript, pyCache.readText())
    }

    @Test
    fun symlinkedFilesDir_missingJarReasonNamesRelPath() {
        // 缺失文件的报错要写明包内查找路径与包目录，不只写原始引用。
        val filesDir = symlinkedFilesDir()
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
        assertTrue(reason.contains("包内查找路径：jar/missing.jar"))
        assertTrue(reason.contains("包目录："))
    }
}
