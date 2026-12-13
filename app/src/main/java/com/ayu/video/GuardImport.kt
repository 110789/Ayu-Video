package com.ayu.video

import android.content.Context
import android.net.Uri
import android.util.Log
import dalvik.system.DexClassLoader
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipInputStream

/**
 * v1.0.22：App 内导入 Guard 解密包（“我的 → 扩展”页）。
 *
 * 背景：以前解密包只能手动拷进 filesDir/guard/（root 文件管理器或 adb），
 * 现在 App 里直接导入。导入即拷进同一个目录、走的仍是
 * GuardDecryptHook.findPackage 认的目录与文件名（decryptor.json +
 * decryptor.jar，+ 可选 lib/<abi>/ 下的 .so），手动放置那条路不动。
 *
 * 两种导入：① 选一个 zip（decryptor.json + decryptor.jar 在根目录或
 * 单层文件夹下均可，另可含 lib/<abi>/ 下的 .so）；② 分别选 decryptor.json
 * 与 decryptor.jar 两个文件。都用 SAF（OpenDocument），不用存取权限。
 *
 * 导入前校验，失败不覆盖旧包：json 能解析且 class 非空；jar 非空、ZIP
 * 魔数、含 classes.dex；再用现有加载代码试加载该类（DexClassLoader +
 * Class.forName，确认它实现了 GuardDecryptor，只加载不调 decrypt()、
 * 不加载 .so）。校验在写任何文件之前做完。
 *
 * 安装是目录整体换新（guard-new 写好后与 guard 对调），不是逐个文件
 * 覆盖；移除删 filesDir/guard/ 下的包文件。
 */

/** zip 里一个要带进来的 native .so（abi 目录 + 文件名 + 内容）。 */
data class GuardSoFile(val abi: String, val name: String, val bytes: ByteArray)

/** zip 解包结果。 */
sealed class GuardZipResult {
    data class Ok(val json: ByteArray, val jar: ByteArray, val soFiles: List<GuardSoFile>) : GuardZipResult()
    data class Fail(val reason: String) : GuardZipResult()
}

/** 校验结果（Ok 带类全名）。 */
sealed class GuardValidation {
    data class Ok(val className: String) : GuardValidation()
    data class Fail(val reason: String) : GuardValidation()
}

/** 单个 zip 条目最多 16MB，解包总量最多 32MB（解密包本身很小，超了就是错包）。 */
private const val GUARD_ZIP_ENTRY_MAX = 16L * 1024 * 1024
private const val GUARD_ZIP_TOTAL_MAX = 32L * 1024 * 1024

// v1.0.43 P2-22：.so 的 ABI 目录名只允许字母数字/下划线/连字符
// （abi=".." 时 File(File(newDir,"lib"), "..") 等于 newDir 本身，
// 能把 .so 写出预定目录）；文件名拒绝含 ".." 的段。
private val ABI_NAME_REGEX = Regex("[A-Za-z0-9_-]+")

/** .so 条目是否合法（abi 与文件名都校验；非法时调用方报 Fail，不静默收）。 */
internal fun isValidGuardSo(abi: String, name: String): Boolean {
    if (!ABI_NAME_REGEX.matches(abi)) return false
    if (name.isEmpty()) return false
    if (name.split("/").any { it == ".." || it.isEmpty() }) return false
    return true
}

/**
 * 从 zip 里挑出解密包文件：decryptor.json + decryptor.jar 在根目录或
 * 单层文件夹下均可；lib/<abi>/ 下的 .so 也一并带出（根目录或单层文件夹下）。
 * 根目录与单层文件夹同时出现时优先取根目录的。
 */
fun extractGuardPackageZip(zipBytes: ByteArray): GuardZipResult {
    var rootJson: ByteArray? = null
    var wrappedJson: ByteArray? = null
    var rootJar: ByteArray? = null
    var wrappedJar: ByteArray? = null
    val soFiles = ArrayList<GuardSoFile>()
    var total = 0L
    try {
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val name = entry.name.trim().trimStart('/').trimStart('.')
                    val bytes = readZipEntryCapped(zin, GUARD_ZIP_ENTRY_MAX)
                        ?: return GuardZipResult.Fail("zip 里有单个文件超过 16MB：$name")
                    total += bytes.size
                    if (total > GUARD_ZIP_TOTAL_MAX) {
                        return GuardZipResult.Fail("zip 解包后超过 32MB")
                    }
                    val parts = name.split("/").filter { it.isNotEmpty() }
                    when {
                        // decryptor.json / decryptor.jar：根目录或单层文件夹
                        parts.size == 1 && parts[0] == "decryptor.json" -> rootJson = bytes
                        parts.size == 2 && parts[1] == "decryptor.json" -> wrappedJson = bytes
                        parts.size == 1 && parts[0] == "decryptor.jar" -> rootJar = bytes
                        parts.size == 2 && parts[1] == "decryptor.jar" -> wrappedJar = bytes
                        // lib/<abi>/*.so：根目录或单层文件夹
                        // v1.0.43 P2-22：abi 与文件名先校验再收（见 isValidGuardSo）。
                        parts.size == 3 && parts[0] == "lib" && parts[2].endsWith(".so") -> {
                            if (!isValidGuardSo(parts[1], parts[2])) {
                                return GuardZipResult.Fail("zip 里 .so 的 ABI 目录名或文件名非法：lib/${parts[1]}/${parts[2]}")
                            }
                            soFiles.add(GuardSoFile(parts[1], parts[2], bytes))
                        }
                        parts.size == 4 && parts[1] == "lib" && parts[3].endsWith(".so") -> {
                            if (!isValidGuardSo(parts[2], parts[3])) {
                                return GuardZipResult.Fail("zip 里 .so 的 ABI 目录名或文件名非法：lib/${parts[2]}/${parts[3]}")
                            }
                            soFiles.add(GuardSoFile(parts[2], parts[3], bytes))
                        }
                        else -> { /* 其余文件忽略 */ }
                    }
                }
                entry = zin.nextEntry
            }
        }
    } catch (e: Exception) {
        return GuardZipResult.Fail("zip 解不开：${e.message}")
    }
    val json = rootJson ?: wrappedJson ?: return GuardZipResult.Fail("zip 里没有 decryptor.json")
    val jar = rootJar ?: wrappedJar ?: return GuardZipResult.Fail("zip 里没有 decryptor.jar")
    return GuardZipResult.Ok(json, jar, soFiles)
}

/** 读一个 zip 条目，超上限返回 null（防 zip 炸弹）。 */
private fun readZipEntryCapped(zin: ZipInputStream, maxBytes: Long): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0L
    while (true) {
        val n = zin.read(buf)
        if (n < 0) break
        total += n
        if (total > maxBytes) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** 从 decryptor.json 取类全名（解析失败或 class 为空返回 null）。 */
fun parseDecryptorClass(jsonBytes: ByteArray): String? {
    return try {
        JSONObject(String(jsonBytes, Charsets.UTF_8)).optString("class", "").trim().ifEmpty { null }
    } catch (_: Exception) {
        null
    }
}

/**
 * 校验一对 decryptor.json + decryptor.jar：json 能解析且 class 非空；
 * jar 非空、ZIP 魔数、含 classes.dex。返回 Ok（带类全名）或 Fail（人话原因）。
 */
fun validateGuardPackage(jsonBytes: ByteArray, jarBytes: ByteArray): GuardValidation {
    val className = try {
        JSONObject(String(jsonBytes, Charsets.UTF_8)).optString("class", "").trim()
    } catch (_: Exception) {
        return GuardValidation.Fail("decryptor.json 不是有效的 JSON")
    }
    if (className.isEmpty()) return GuardValidation.Fail("decryptor.json 里没有 class（类全名为空）")
    if (jarBytes.isEmpty()) return GuardValidation.Fail("decryptor.jar 是空文件")
    // v1.0.43 P2-22：空 zip（只有 EOCD 记录 PK\x05\x06）报“空 jar”而非
    // “不是有效的 jar”——后者会让人去查魔数，前者直接说明文件是空的。
    if (jarBytes.size >= 4 && jarBytes[0] == 0x50.toByte() && jarBytes[1] == 0x4B.toByte() &&
        jarBytes[2] == 0x05.toByte() && jarBytes[3] == 0x06.toByte()
    ) {
        return GuardValidation.Fail("decryptor.jar 是空 jar（没有文件）")
    }
    if (jarBytes.size < 4 || jarBytes[0] != 0x50.toByte() || jarBytes[1] != 0x4B.toByte()
        || jarBytes[2] != 0x03.toByte() || jarBytes[3] != 0x04.toByte()
    ) {
        return GuardValidation.Fail("decryptor.jar 不是有效的 jar（ZIP 魔数不对）")
    }
    var hasDex = false
    try {
        ZipInputStream(ByteArrayInputStream(jarBytes)).use { zin ->
            var entry = zin.nextEntry
            while (entry != null) {
                if (entry.name == "classes.dex") {
                    hasDex = true
                    break
                }
                entry = zin.nextEntry
            }
        }
    } catch (_: Exception) {
        return GuardValidation.Fail("decryptor.jar 解不开")
    }
    if (!hasDex) return GuardValidation.Fail("decryptor.jar 里没有 classes.dex")
    return GuardValidation.Ok(className)
}

/** 读 SAF 选来的文件字节，超上限或打不开返回 null。 */
fun readUriBytesCapped(context: Context, uri: Uri, maxBytes: Long): ByteArray? {
    return try {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    } catch (_: Exception) {
        null
    }
}

object GuardImport {

    /** zip 导入：解包 → 校验 → 试加载 → 安装。返回（是否成功，人话结果）。 */
    fun installZip(context: Context, zipBytes: ByteArray): Pair<Boolean, String> {
        return when (val r = extractGuardPackageZip(zipBytes)) {
            is GuardZipResult.Fail -> false to r.reason
            is GuardZipResult.Ok -> install(context, r.json, r.jar, r.soFiles)
        }
    }

    /**
     * 安装一对 decryptor.json + decryptor.jar（+ 可选 .so）：先纯校验，
     * 再用现有加载代码试加载该类（只加载不调 decrypt()），都通过才写进
     * filesDir/guard/（目录整体换新）。失败不覆盖旧包。
     * 返回（是否成功，人话结果）。
     */
    fun install(context: Context, jsonBytes: ByteArray, jarBytes: ByteArray, soFiles: List<GuardSoFile>): Pair<Boolean, String> {
        val className = when (val v = validateGuardPackage(jsonBytes, jarBytes)) {
            is GuardValidation.Fail -> return false to v.reason
            is GuardValidation.Ok -> v.className
        }
        // 试加载该类：确认它实现了 GuardDecryptor（只加载，不调 decrypt()、
        // 不加载 .so）。加载失败说明类名不对或 jar 里的类不对。
        val checkDir = File(context.cacheDir, "guard-import-check").apply { mkdirs() }
        try {
            val tmpJar = File(checkDir, "decryptor.jar")
            tmpJar.writeBytes(jarBytes)
            SpiderJarLoader.ensureLoadable(tmpJar)
            val loader = DexClassLoader(
                tmpJar.absolutePath,
                SpiderJarLoader.dexCacheDir(context).absolutePath,
                null,
                GuardDecryptor::class.java.classLoader,
            )
            val clazz = Class.forName(className, false, loader)
            if (!GuardDecryptor::class.java.isAssignableFrom(clazz)) {
                return false to "类 $className 没有实现 GuardDecryptor 接口"
            }
        } catch (e: Throwable) {
            // v1.0.43 P1-42：试加载只接 Exception 时，类初始化抛出的
            // Error（如 UnsatisfiedLinkError / LinkageError）会穿出——
            // 改接 Throwable，并按 describeRootCause 写明缺哪个类/方法/.so。
            return false to "解密器类加载失败：${SpiderJarLoader.describeRootCause(e)}"
        } finally {
            checkDir.deleteRecursively()
        }
        // 写进 guard-new，再与 guard 对调（目录整体换新，失败不留半截包）。
        val filesDir = context.filesDir
        val guardDir = File(filesDir, "guard")
        val newDir = File(filesDir, "guard-new")
        val oldDir = File(filesDir, "guard-old")
        try {
            oldDir.deleteRecursively()
            newDir.deleteRecursively()
            // v1.0.43 P2-22：直接调 install() 传进来的 .so 先校验 abi
            // 与文件名再写文件（zip 路径已在解包时校验，这里防直接调用）。
            for (so in soFiles) {
                if (!isValidGuardSo(so.abi, so.name)) {
                    return false to "安装失败：.so 的 ABI 目录名或文件名非法：lib/${so.abi}/${so.name}"
                }
            }
            newDir.mkdirs()
            File(newDir, "decryptor.json").writeBytes(jsonBytes)
            val newJar = File(newDir, "decryptor.jar")
            newJar.writeBytes(jarBytes)
            SpiderJarLoader.ensureLoadable(newJar)
            soFiles.forEach { so ->
                val soDir = File(File(newDir, "lib"), so.abi).apply { mkdirs() }
                File(soDir, so.name).writeBytes(so.bytes)
            }
            if (guardDir.exists()) {
                if (!guardDir.renameTo(oldDir)) return false to "安装失败：旧包移不开"
            }
            if (!newDir.renameTo(guardDir)) {
                // 新目录没换过去，把旧包换回来，别留空目录。
                // v1.0.43 P2-22：回滚结果要校验——回滚失败时旧包已丢，
                // 必须明说“旧包无法恢复，请重新导入”，不能只报“换不进去”。
                val restored = if (oldDir.exists()) oldDir.renameTo(guardDir) else true
                if (!restored) {
                    Log.e("GuardImport", "安装失败且旧包无法恢复：oldDir=$oldDir guardDir=$guardDir")
                    return false to "安装失败：旧包无法恢复，请重新导入"
                }
                return false to "安装失败：新包换不进去"
            }
            oldDir.deleteRecursively()
        } catch (e: Exception) {
            try {
                newDir.deleteRecursively()
                if (!guardDir.exists() && oldDir.exists() && !oldDir.renameTo(guardDir)) {
                    // v1.0.43 P2-22：异常路径的回滚同样校验结果。
                    Log.e("GuardImport", "安装异常且旧包无法恢复：${e.message} oldDir=$oldDir guardDir=$guardDir")
                    return false to "安装失败：旧包无法恢复，请重新导入"
                }
            } catch (_: Exception) {
            }
            return false to "安装失败：${e.message}"
        }
        return true to "已导入：$className"
    }

    /** 当前包的状态（扩展页状态行用）：已导入返回类全名，未导入返回 null。 */
    fun status(context: Context): String? = GuardDecryptHook.findPackage(context)?.className

    /** 移除解密包：删 filesDir/guard/ 下的包文件（含 lib/ 与残留的换新目录）。 */
    fun remove(context: Context): Boolean {
        var ok = true
        val filesDir = context.filesDir
        val dir = File(filesDir, "guard")
        if (dir.exists() && !dir.deleteRecursively()) ok = false
        File(filesDir, "guard-old").deleteRecursively()
        File(filesDir, "guard-new").deleteRecursively()
        return ok
    }
}
