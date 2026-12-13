package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * v1.0.22：Guard 解密包导入的纯函数（zip 解包 + 校验）。
 * zip 解包：根目录 / 单层文件夹两种布局；校验：json 能解析且 class 非空、
 * jar 非空、ZIP 魔数、含 classes.dex。
 * 类加载检查（DexClassLoader）是 Android 才有的，不进 JVM 测试，真机验。
 */
class GuardImportTest {

    private val json = """{"class": "com.example.guard.MyDecryptor"}""".toByteArray(Charsets.UTF_8)

    private fun makeZip(entries: Map<String, ByteArray>): ByteArray {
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

    /** 一个最小 jar：ZIP 里含 classes.dex（内容随便填，校验只看有没有这个条目）。 */
    private fun makeJar(withDex: Boolean = true): ByteArray {
        val entries = LinkedHashMap<String, ByteArray>()
        if (withDex) entries["classes.dex"] = byteArrayOf(0x64, 0x65, 0x78, 0x0A)
        entries["META-INF/MANIFEST.MF"] = "Manifest-Version: 1.0\n".toByteArray(Charsets.UTF_8)
        return makeZip(entries)
    }

    @Test
    fun zipFlat_happyPath() {
        val zip = makeZip(
            mapOf(
                "decryptor.json" to json,
                "decryptor.jar" to makeJar(),
                "lib/arm64-v8a/libguard.so" to byteArrayOf(0x7F, 0x45, 0x4C, 0x46),
            ),
        )
        val r = extractGuardPackageZip(zip)
        assertTrue(r is GuardZipResult.Ok)
        val ok = r as GuardZipResult.Ok
        assertEquals("""{"class": "com.example.guard.MyDecryptor"}""", String(ok.json, Charsets.UTF_8))
        assertTrue(ok.jar.isNotEmpty())
        assertEquals(1, ok.soFiles.size)
        assertEquals("arm64-v8a", ok.soFiles[0].abi)
        assertEquals("libguard.so", ok.soFiles[0].name)
        val v = validateGuardPackage(ok.json, ok.jar)
        assertTrue(v is GuardValidation.Ok)
        assertEquals("com.example.guard.MyDecryptor", (v as GuardValidation.Ok).className)
    }

    @Test
    fun zipSingleFolderWrap_happyPath() {
        val zip = makeZip(
            mapOf(
                "guard-pkg/decryptor.json" to json,
                "guard-pkg/decryptor.jar" to makeJar(),
                "guard-pkg/lib/armeabi-v7a/libguard.so" to byteArrayOf(1, 2, 3),
            ),
        )
        val r = extractGuardPackageZip(zip)
        assertTrue(r is GuardZipResult.Ok)
        val ok = r as GuardZipResult.Ok
        assertEquals(1, ok.soFiles.size)
        assertEquals("armeabi-v7a", ok.soFiles[0].abi)
        assertTrue(validateGuardPackage(ok.json, ok.jar) is GuardValidation.Ok)
    }

    @Test
    fun zipMixedRootJsonWrappedJar_ok() {
        val zip = makeZip(
            mapOf(
                "decryptor.json" to json,
                "pkg/decryptor.jar" to makeJar(),
            ),
        )
        assertTrue(extractGuardPackageZip(zip) is GuardZipResult.Ok)
    }

    @Test
    fun zipMissingJson_fails() {
        val zip = makeZip(mapOf("decryptor.jar" to makeJar()))
        val r = extractGuardPackageZip(zip)
        assertTrue(r is GuardZipResult.Fail)
        assertTrue((r as GuardZipResult.Fail).reason.contains("decryptor.json"))
    }

    @Test
    fun zipMissingJar_fails() {
        val zip = makeZip(mapOf("decryptor.json" to json))
        val r = extractGuardPackageZip(zip)
        assertTrue(r is GuardZipResult.Fail)
        assertTrue((r as GuardZipResult.Fail).reason.contains("decryptor.jar"))
    }

    @Test
    fun zipNotAZip_fails() {
        val r = extractGuardPackageZip("这不是 zip".toByteArray(Charsets.UTF_8))
        assertTrue(r is GuardZipResult.Fail)
    }

    @Test
    fun validate_badJson_fails() {
        val v = validateGuardPackage("不是 JSON{".toByteArray(Charsets.UTF_8), makeJar())
        assertTrue(v is GuardValidation.Fail)
    }

    @Test
    fun validate_jsonWithoutClass_fails() {
        val v = validateGuardPackage("""{"foo": 1}""".toByteArray(Charsets.UTF_8), makeJar())
        assertTrue(v is GuardValidation.Fail)
        assertTrue((v as GuardValidation.Fail).reason.contains("class"))
    }

    @Test
    fun validate_emptyJar_fails() {
        val v = validateGuardPackage(json, ByteArray(0))
        assertTrue(v is GuardValidation.Fail)
    }

    @Test
    fun validate_jarBadMagic_fails() {
        val v = validateGuardPackage(json, "MZ不是jar".toByteArray(Charsets.UTF_8))
        assertTrue(v is GuardValidation.Fail)
        assertTrue((v as GuardValidation.Fail).reason.contains("魔数"))
    }

    @Test
    fun validate_jarWithoutDex_fails() {
        val v = validateGuardPackage(json, makeJar(withDex = false))
        assertTrue(v is GuardValidation.Fail)
        assertTrue((v as GuardValidation.Fail).reason.contains("classes.dex"))
    }

    @Test
    fun validate_happyPath_returnsClassName() {
        val v = validateGuardPackage(json, makeJar())
        assertTrue(v is GuardValidation.Ok)
        assertEquals("com.example.guard.MyDecryptor", (v as GuardValidation.Ok).className)
    }

    @Test
    fun parseDecryptorClass_trimsWhitespace() {
        assertEquals(
            "com.example.guard.MyDecryptor",
            parseDecryptorClass("""{"class": "  com.example.guard.MyDecryptor  "}""".toByteArray(Charsets.UTF_8)),
        )
    }

    @Test
    fun parseDecryptorClass_invalidOrEmpty_returnsNull() {
        assertNull(parseDecryptorClass("不是 JSON".toByteArray(Charsets.UTF_8)))
        assertNull(parseDecryptorClass("""{"class": "  "}""".toByteArray(Charsets.UTF_8)))
        assertNull(parseDecryptorClass("""{}""".toByteArray(Charsets.UTF_8)))
    }
}
