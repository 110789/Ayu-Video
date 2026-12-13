package com.ayu.video

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.GZIPInputStream

/**
 * v1.0.107 模块跟上游更新：每插件检查更新直接查上游官方发布，
 * 不依赖我们打包发布清单，用户不用填地址。
 *
 * 上游口径（内置默认地址）：
 * - QuickJS：Maven Central app.cash.quickjs:quickjs-android 元数据；
 * - Python：Maven Central Chaquopy 插件元数据（引擎随 Chaquopy）；
 * - Node：npm @comapeo/nodejs-mobile-react-native（nodejs-mobile
 *   社区 16KB 页构建，与内置 libnode 同源）；
 * - JAR 宿主：无独立上游引擎，蜘蛛 jar 按源自动下载；
 * - Thunder 磁力：FrostWire Maven jlibtorrent-android 元数据（BSD）。
 *
 * 原生 .so 热替换核实结论：
 * - Node：libnode.so 可从上游 npm 包抽出暂存，:node 进程启动时
 *   先 System.load 暂存版再 loadLibrary 桥（SONAME 命中已加载库），
 *   加载失败删暂存回滚内置版。ABI 固定 arm64-v8a 路径抽取，
 *   16KB 页由上游构建保证，符号不兼容会在加载期失败并回滚。
 * - QuickJS/Python：引擎与 App 代码同包链接（AAR/Chaquopy 资源），
 *   热替换 .so 有符号/资源不一致风险，不能安全热替换；上游有新版
 *   时真下载官方包验哈希暂存，并如实提示需随 App 更新生效，
 *   不放假按钮假装已生效。自定义模块源的模块 APK 路径仍保留。
 */
object UpstreamUpdate {

    data class Upstream(
        val id: String,
        val current: String,
        val latest: String,
        val downloadUrl: String,
        val integritySha512: String = "",
    ) {
        val hasUpdate: Boolean get() = compareVersions(latest, current) > 0
    }

    /** 版本比对（纯函数）：按数字段比，18.20.4-2 后缀按修订号。 */
    fun compareVersions(a: String, b: String): Int {
        fun parts(v: String): List<Int> =
            v.trim().split(Regex("[^0-9]+")).filter { it.isNotEmpty() }
                .map { it.toIntOrNull() ?: 0 }
        val pa = parts(a); val pb = parts(b)
        for (i in 0 until maxOf(pa.size, pb.size)) {
            val x = pa.getOrElse(i) { 0 }; val y = pb.getOrElse(i) { 0 }
            if (x != y) return x.compareTo(y)
        }
        return 0
    }

    /** Maven 元数据解析（纯函数）：取 release，退 latest。 */
    fun parseMavenLatest(xml: String): String {
        fun tag(name: String): String =
            Regex("<$name>([^<]+)</$name>").find(xml)?.groupValues?.get(1)?.trim().orEmpty()
        return tag("release").ifEmpty { tag("latest") }
    }

    /** npm latest 解析（纯函数）。 */
    fun parseNpmLatest(json: String): Triple<String, String, String> {
        val root = JSONObject(json)
        val dist = root.optJSONObject("dist")
        return Triple(
            root.optString("version").trim(),
            dist?.optString("tarball")?.trim().orEmpty(),
            dist?.optString("integrity")?.trim().orEmpty(),
        )
    }

    private const val MAVEN = "https://repo1.maven.org/maven2"

    /** 内置默认上游（元数据地址）；用户可在卡片里改，改坏恢复默认。 */
    fun defaultUpstreamUrl(id: String): String = when (id) {
        "quickjs" -> "$MAVEN/app/cash/quickjs/quickjs-android/maven-metadata.xml"
        "python" -> "$MAVEN/com/chaquo/python/com.chaquo.python.gradle.plugin/maven-metadata.xml"
        "node" -> "https://registry.npmjs.org/@comapeo%2Fnodejs-mobile-react-native/latest"
        "thunder" -> "https://dl.frostwire.com/maven/com/frostwire/jlibtorrent-android/maven-metadata.xml"
        else -> ""
    }

    /** 查上游最新版；无上游的模块返回 null 并由 UI 如实说明。 */
    fun fetchUpstream(def: ModuleUpdate.ModuleDef, customUrl: String = ""): Upstream? = when (def.id) {
        "quickjs" -> {
            val xml = AppHttp.getText(
                customUrl.ifBlank { defaultUpstreamUrl(def.id) }, timeoutMs = 20_000,
            )
            val latest = parseMavenLatest(xml)
            if (latest.isEmpty()) throw RuntimeException("QuickJS 上游元数据无版本")
            Upstream(
                def.id, def.builtinVersion, latest,
                "$MAVEN/app/cash/quickjs/quickjs-android/$latest/quickjs-android-$latest.aar",
            )
        }
        "python" -> {
            val xml = AppHttp.getText(
                customUrl.ifBlank { defaultUpstreamUrl(def.id) }, timeoutMs = 20_000,
            )
            val latest = parseMavenLatest(xml)
            if (latest.isEmpty()) throw RuntimeException("Chaquopy 上游元数据无版本")
            // 当前 Chaquopy 版写死在构建配置，模块卡内置版显示 Python 3.12；
            // 比对用 Chaquopy 当前版 17.2.0。
            Upstream(
                def.id, "17.2.0", latest,
                "$MAVEN/com/chaquo/python/gradle/$latest/gradle-$latest.jar",
            )
        }
        "node" -> {
            val json = AppHttp.getText(
                customUrl.ifBlank { defaultUpstreamUrl(def.id) }, timeoutMs = 20_000,
            )
            val (latest, tarball, integrity) = parseNpmLatest(json)
            if (latest.isEmpty() || tarball.isEmpty()) {
                throw RuntimeException("Node 上游元数据无版本")
            }
            Upstream(def.id, "${NodeRuntime.RUNTIME_VERSION}-2", latest, tarball, integrity)
        }
        "thunder" -> {
            val xml = AppHttp.getText(
                customUrl.ifBlank { defaultUpstreamUrl(def.id) }, timeoutMs = 20_000,
            )
            val latest = parseMavenLatest(xml)
            if (latest.isEmpty()) throw RuntimeException("jlibtorrent 上游元数据无版本")
            Upstream(
                def.id, "2.1.3.3", latest,
                "https://dl.frostwire.com/maven/com/frostwire/jlibtorrent-android/$latest/jlibtorrent-android-$latest.aar",
            )
        }
        else -> null
    }

    private fun sha512Base64(bytes: ByteArray): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-512").digest(bytes))

    private fun sha1Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-1").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /**
     * 检查并（有新版时）下载校验暂存。返回人话结果。
     * Node 暂存 libnode.so 下次 :node 启动生效，失败回滚内置；
     * QuickJS/Python 暂存官方包并如实提示随 App 更新生效。
     */
    fun checkAndStage(ctx: Context, def: ModuleUpdate.ModuleDef, customUrl: String = "", download: Boolean = true): String {
        val up = fetchUpstream(def, customUrl)
            ?: return when (def.id) {
                "jar" -> "JAR 宿主无独立上游引擎，蜘蛛 jar 按源自动下载更新"
                else -> "${def.name} 无上游更新渠道"
            }
        if (!up.hasUpdate) {
            return "${def.name} 已是上游最新（当前 ${up.current}，上游 ${up.latest}）"
        }
        if (!up.latest.matches(Regex("[0-9A-Za-z._+\\-]+"))) {
            throw RuntimeException("${def.name} 上游版本号异常，已拒绝")
        }
        // v1.0.110 自动检查只查不下载；非 Node 引擎不能热替换，
        // 只报新版不下载无用暂存包占盘。
        if (!download || def.id != "node") {
            return "${def.name} 上游有新版 ${up.latest}（当前 ${up.current}）" +
                if (def.id == "node") "，点检查更新下载生效" else "，随下次 App 更新生效"
        }
        val bytes = AppHttp.getBytesOrThrow(
            up.downloadUrl, timeoutMs = 180_000, limitBytes = 300 * 1024 * 1024,
        )
        // 官方校验：npm integrity sha512 / Maven .sha1 旁文件。
        if (up.integritySha512.startsWith("sha512-")) {
            val expect = up.integritySha512.removePrefix("sha512-")
            if (sha512Base64(bytes) != expect) {
                throw RuntimeException("${def.name} 上游包校验失败（sha512 不符），已丢弃")
            }
        } else {
            val sha1 = AppHttp.getText(up.downloadUrl + ".sha1", timeoutMs = 20_000)
                .trim().split(Regex("\\s+")).firstOrNull().orEmpty()
            if (sha1.isEmpty() || !sha1Hex(bytes).equals(sha1, ignoreCase = true)) {
                throw RuntimeException("${def.name} 上游包校验失败（sha1 不符），已丢弃")
            }
        }
        val dir = File(ctx.filesDir, "modules/${def.id}").apply { mkdirs() }
        return when (def.id) {
            "node" -> {
                val so = extractLibnode(bytes)
                    ?: throw RuntimeException("Node 上游包里没找到 arm64 libnode.so，已丢弃")
                File(dir, "libnode.so").writeBytes(so)
                File(dir, "version.txt").writeText(up.latest)
                NodeRuntime.stop(ctx)
                "Node 已下载上游 ${up.latest} 并校验通过，下次用 Node 站时新运行时生效（加载失败自动回滚内置 ${up.current}）"
            }
            else -> "${def.name} 上游有新版 ${up.latest}（当前 ${up.current}），随下次 App 更新生效"
        }
    }

    /** 从 npm tgz 抽 arm64 libnode.so（纯 tar 解析，可单测）。 */
    fun extractLibnode(tgz: ByteArray): ByteArray? {
        val tar = GZIPInputStream(tgz.inputStream()).use { gz ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = gz.read(buf)
                if (n < 0) break
                if (out.size() + n > 256 * 1024 * 1024) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        var off = 0
        while (off + 512 <= tar.size) {
            val header = tar.copyOfRange(off, off + 512)
            if (header.all { it == 0.toByte() }) break
            val name = String(header, 0, 100, Charsets.UTF_8).trim('\u0000', ' ')
            val prefix = String(header, 345, 155, Charsets.UTF_8).trim('\u0000', ' ')
            val full = if (prefix.isEmpty()) name else "$prefix/$name"
            val sizeText = String(header, 124, 12, Charsets.UTF_8).trim('\u0000', ' ')
            val size = sizeText.toLongOrNull(8)?.toInt() ?: 0
            val dataOff = off + 512
            if (size < 0 || dataOff + size > tar.size) return null
            if (full.endsWith("arm64-v8a/libnode.so") && size > 0) {
                return tar.copyOfRange(dataOff, dataOff + size)
            }
            off = dataOff + ((size + 511) / 512) * 512
        }
        return null
    }

    /** 已暂存的上游版（模块卡显示用）。 */
    fun stagedVersion(ctx: Context, id: String): String? = try {
        File(ctx.filesDir, "modules/$id/version.txt").takeIf { it.exists() }
            ?.readText()?.trim()?.lines()?.firstOrNull()?.ifEmpty { null }
    } catch (_: Exception) {
        null
    }
}
