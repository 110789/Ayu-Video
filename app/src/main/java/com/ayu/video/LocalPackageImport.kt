package com.ayu.video

import com.github.catvod.utils.Crypto
import java.io.File
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

/**
 * v1.0.72：TVBox 本地包（zip）导入——通用机制，不针对任何单个站/包。
 *
 * 背景：用户发的本地包 zip（配置 JSON + 相对路径的 jar/py/js，如
 * spider "./jar/xxx.jar"、某站 api "./py/xxx.py"）以前导不进来——
 * App 只按配置来源 URL 解析相对路径（SpiderJarSpec.resolveUrl），
 * 粘贴/本地导入没有基准 URL，jar 根本下不到，全部站都用不了。
 *
 * 做法（全部在导入时完成，不另起一套蜘蛛加载器、不改 spiderFor /
 * prepareJar / PySpider / JsSpider）：
 * 1) 解包到 filesDir/local-packages/<包名-hash8>/（只写配置 JSON 与
 *    .jar/.py/.js，logo 等无关文件忽略；写盘时再做一次规范化校验，
 *    防 zip slip）。
 * 2) 配置里的相对路径按解包目录解析成 file:// 绝对地址：
 *    - spider 与站级 jar：改写进配置文本（保留 ";md5;..." 后缀），
 *      csp 站 jar 为空时补成本配置级 spider 的地址（本站 jar 优先于
 *      全局 spider 字段——换配置后本站仍能找到自己的 jar）；
 *    - py api / py ext：parseBoxJson 时按解包目录 file:// 基址补全
 *      （normalizeApi），存下来的 api 就是绝对地址，不依赖全局
 *      spiderBaseUrl 下次导入是否被覆盖；
 *    - js api：相对 .js 改写成 drpy://<名>，脚本文件装进
 *      filesDir/imported-drpy/，走现有的本地 drpy 脚本路径
 *      （JsSpider.resolveScript 的 drpy:// 分支）。
 * 3) 预种加载器本来就读的本地缓存，让现有链路“以为”文件早就在那：
 *    - jar：把本地 jar 拷进 filesDir/spider/<prepareJar 的缓存文件名>
 *      并置只读——prepareJar 先查缓存，命中直接 Ok，不走 AppHttp
 *      下载（缓存文件名公式与 SpiderJarLoader.prepareJar 同款，
 *      见 jarCacheFileName；prepareJar 改公式时这里要同步改）；
 *    - py：把本地 .py 拷进 filesDir/imported-py/
 *      <PySource.scriptFileNameFor(解析后地址, api)>——
 *      PySpider.resolveScript 先读缓存，命中直接用，不下载；
 *    - js：见第 2) 条的 drpy 安装。
 * 4) 导入失败各报各的原因：zip 损坏、包里无可用配置、spider/py/js
 *    文件不在包里、路径穿越、drpy 同名内容冲突（警告，不覆盖）。
 *
 * 适用范围：zip 里含 TVBox 配置 JSON，且配置引用了包内相对文件
 * （spider / .py / .js api / 站级 jar 任一）。不满足的 zip 一律
 * 走原有 ImportFormat.plan() 路径（M3U/drpy/py 单文件、在线配置
 * 等行为不变）。在线配置（http/https 绝对路径）的原有流程一律不动。
 *
 * 已知限制：
 * - 加密/ Base64 包裹的配置无法改写文本（不是明文 JSON）：走回退
 *   路径——原文 + 解包目录作 parseBaseUrl，spider 仍是相对字段、
 *   站级 jar 不补、js 不转 drpy；能用，但下次导入别的配置覆盖
 *   spiderBaseUrl 后相对路径会失效（明文配置无此问题）。
 * - 多文件 py 蜘蛛（getDependence 非空）仍不支持（v1.0.61 的既有限制）。
 * - 本地包的 jar/py 缓存预种依赖 prepareJar / resolveScript 的
 *   缓存文件名公式（见 jarCacheFileName 注释）；公式变了要同步改。
 */
object LocalPackageImport {

    const val PACKAGES_DIR_NAME = "local-packages"
    const val SPIDER_CACHE_DIR_NAME = "spider"
    const val IMPORTED_PY_DIR_NAME = "imported-py"
    const val IMPORTED_DRPY_DIR_NAME = "imported-drpy"

    /** 预种一个 jar 到 spider 缓存（prepareJar 查缓存的那个位置）。
     * v1.0.101：缓存已有且内容不同时不覆盖原 jar（同名缓存可能正被
     * 别的配置用），返回警告；写入走临时文件+rename，不先删原文件。
     * fsDir 是实际解包目录（临时目录），urlDir 是 file:// 地址里的
     * 最终目录（原子替换前两者不同）。 */
    private fun seedOneJar(
        field: String,
        fsDir: File,
        urlDir: File,
        spiderDir: File,
        isSpider: Boolean,
        origRef: String,
    ): String? {
        val spec = SpiderJarSpec.split(field) ?: return null
        if (!spec.url.startsWith("file://")) return null
        val inUrl = fileFromFileUrl(spec.url, urlDir)
        val local = inUrl?.let { File(fsDir, it.relativeTo(urlDir.canonicalFile).path) }
        if (local == null || !local.isFile) {
            if (isSpider) throw LocalPackageError(
                "配置的 spider 指向的文件不在包里：$origRef" +
                    notFoundDetail(urlDir.name, fileUrlRelForMessage(spec.url, urlDir)),
            )
            return null
        }
        val cacheFile = File(spiderDir, jarCacheFileName(field))
        val bytes = local.readBytes()
        if (cacheFile.isFile) {
            if (cacheFile.readBytes().contentEquals(bytes)) {
                if (!cacheFile.canWrite()) return null
                // 内容相同但可写：置只读即可，不重写。
                cacheFile.setReadOnly()
                return null
            }
            return "jar 缓存 ${cacheFile.name} 已存在且内容不同，未覆盖原 jar（${local.name} 未预种）"
        }
        val tmp = File(spiderDir, cacheFile.name + "." + java.util.UUID.randomUUID() + ".tmp")
        try {
            tmp.writeBytes(bytes)
            if (!tmp.setReadOnly()) {
                throw LocalPackageError("无法把 jar 置为只读：${local.name}（prepareJar 要求 jar 只读，ART 才肯加载）")
            }
            if (!tmp.renameTo(cacheFile)) {
                // 并发下别人先写了：内容相同就算成功，不同不覆盖。
                if (cacheFile.isFile && cacheFile.readBytes().contentEquals(bytes)) return null
                return "jar 缓存 ${cacheFile.name} 已存在，未覆盖原 jar（${local.name} 未预种）"
            }
        } finally {
            try { tmp.delete() } catch (_: Exception) {}
        }
        return null
    }

    /** 本地包导入的一次尝试结果（Store.importBytes 据此分流）。 */
    sealed interface Attempt {
        /** 不是本地包（zip 里没有引用包内相对文件的 TVBox 配置）——走原有 plan() 路径。 */
        data object NotLocalPackage : Attempt
        /** 是本地包，但导入失败——原因已写明，调用方直接报，不再走 plan()。 */
        data class Failed(val reason: String) : Attempt
        /** 已解包 + 改写 + 预种缓存完毕，调用方再调 parseBoxJson 落库。 */
        data class Ready(val pkg: PreparedPackage) : Attempt
    }

    /** 已备好的本地包（调用方只剩 parseBoxJson 落库 + 报 note）。 */
    data class PreparedPackage(
        /** 解包目录名（local-packages/ 下）。 */
        val dirName: String,
        /** 改写后（回退路径为原文）的配置文本。 */
        val configText: String,
        /** 传给 parseBoxJson 的 baseUrl：解包目录的 file:// 地址。 */
        val parseBaseUrl: String,
        /** 写入解包目录的文件数（配置 + jar/py/js）。 */
        val filesWritten: Int,
        /** 忽略的无关文件数（logo 等）。 */
        val ignoredCount: Int,
        /** 非致命警告（drpy 同名内容冲突等），进导入报告的 errors。 */
        val warnings: List<String>,
        // v1.0.101：包内多个配置逐个处理——全部配置文本（configText
        // 是第一份，兼容旧调用）；Store 逐份 parseBoxJson 落库。
        val configTexts: List<String> = emptyList(),
    )

    private class LocalPackageError(message: String) : Exception(message)

    private data class DrpyInstall(val name: String, val file: File)

    /**
     * 尝试按本地包导入。filesDir 是 App 的 filesDir（测试传临时目录）。
     * 纯阻塞调用（含磁盘写），调用方放 IO 线程。绝不抛异常——失败
     * 一律以 Attempt.Failed（带原因）返回。
     */
    fun attemptImport(bytes: ByteArray, filesDir: File, zipName: String): Attempt {
        if (bytes.size > ImportFormat.MAX_IMPORT_BYTES) return Attempt.NotLocalPackage
        if (ImportFormat.detect(bytes) != ImportKind.ZIP) return Attempt.NotLocalPackage
        return try {
            attemptImportOrThrow(bytes, filesDir, zipName)
        } catch (e: LocalPackageError) {
            Attempt.Failed(e.message ?: "本地包导入失败")
        } catch (e: Exception) {
            Attempt.Failed("本地包处理失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    private data class ConfigCandidate(
        val entry: ImportFormat.ZipEntry,
        val cfg: BoxConfig,
        val refs: List<String>,
    )

    private fun attemptImportOrThrow(bytes: ByteArray, filesDir: File, zipName: String): Attempt {
        // extractZip 已防 zip slip（拒绝绝对路径与含 .. 的路径）并限
        // 文件数/大小；非法 zip 在这里就报明原因，不再往下走。
        val entries = ImportFormat.extractZip(bytes)
        // ---------- 找配置：含站点的 TVBox JSON（v1.0.101：多个配置
        // 逐个处理，不再只取路径最浅的一份、其余静默丢弃） ----------
        val jsonEntries = entries
            .filter { it.path.substringAfterLast('/').lowercase().endsWith(".json") }
            .sortedWith(compareBy({ it.path.count { c -> c == '/' } }, { it.path }))
        val candidates = ArrayList<ConfigCandidate>()
        for (e in jsonEntries) {
            val text = String(e.bytes, Charsets.UTF_8)
            val cfg = BoxConfigParser.parse(text, "")
            if (cfg.error == null && cfg.sites.isNotEmpty()) {
                candidates.add(ConfigCandidate(e, cfg, collectLocalRefs(cfg)))
            }
        }
        if (candidates.isEmpty() || candidates.all { it.refs.isEmpty() }) {
            return Attempt.NotLocalPackage
        }
        val prefix = commonDirPrefix(entries.map { it.path })
        val prefixSegments = prefix.count { it == '/' }
        val strippedPaths = entries.map { it.path.removePrefix(prefix) }.toSet()
        val fullPaths = entries.map { it.path }.toSet()
        val dirName = packageDirName(zipName, bytes)
        val warnings = ArrayList<String>()
        // 引用的文件必须在包里。单配置缺文件整包失败（旧口径）；
        // 多配置时缺文件的那份跳过并警告，其余照常处理。
        val valid = ArrayList<ConfigCandidate>()
        val withRefs = candidates.count { it.refs.isNotEmpty() }
        for (cand in candidates) {
            val configDirRel = cand.entry.path.substringBeforeLast('/', "")
            var missing: String? = null
            for (ref in cand.refs) {
                val stripped = resolveZipPath(configDirRel, ref, prefixSegments)
                val full = resolveZipPathFull(configDirRel, ref)
                val found = (stripped != null && stripped in strippedPaths) ||
                    (full != null && full in fullPaths)
                if (!found) {
                    missing = if (stripped == null && full == null) {
                        "相对路径逃出包外：$ref（配置：${cand.entry.path}）"
                    } else {
                        "配置引用的文件不在包里：$ref（配置：${cand.entry.path}；" +
                            "包内查找路径：${stripped ?: full ?: "无法解析"}；包目录：$dirName）"
                    }
                    break
                }
            }
            if (missing == null) {
                valid.add(cand)
            } else if (withRefs <= 1 && candidates.size <= 1) {
                throw LocalPackageError(missing)
            } else {
                warnings.add("配置 ${cand.entry.path} 已跳过：$missing")
            }
        }
        if (valid.isEmpty() || valid.all { it.refs.isEmpty() }) {
            return Attempt.NotLocalPackage
        }
        // ---------- 解包到临时目录，全部校验成功后原子替换 ----------
        // v1.0.101 P0：以前先 deleteRecursively 旧包再解包，解包/
        // 改写/预种任一步失败，旧包已被删、源指向不存在的目录。
        // 现在写同级临时目录，成功后 rename 换名（旧目录先改名
        // 备份、换名失败恢复），失败只删临时目录、旧包原样保留。
        val packagesDir = File(filesDir, PACKAGES_DIR_NAME).apply { mkdirs() }
        val finalDir = File(packagesDir, dirName).canonicalFile
        val tmpDir = File(
            packagesDir,
            ".tmp-$dirName-" + java.util.UUID.randomUUID().toString(),
        ).canonicalFile
        val stripped = entries.associate { it.path to it.path.removePrefix(prefix) }
        // 保留：全部配置 + jar/py/js + 配置文本引用到的相对文件
        // （数据 json/txt/m3u/logo 等，v1.0.101 以前只留 jar/py/js，
        // 蜘蛛运行时读的相对数据文件被丢掉）。
        val referenced = HashSet<String>()
        for (cand in valid) {
            referenced.addAll(
                collectReferencedRelPaths(
                    String(cand.entry.bytes, Charsets.UTF_8),
                    cand.entry.path.substringBeforeLast('/', ""),
                    prefixSegments, strippedPaths, fullPaths,
                ),
            )
        }
        val configPaths = valid.map { it.entry.path }.toSet()
        try {
            tmpDir.mkdirs()
            var written = 0
            var ignored = 0
            for (e in entries) {
                val rel = stripped.getValue(e.path)
                val lower = rel.substringAfterLast('/').lowercase()
                val keep = e.path in configPaths || rel in referenced ||
                    lower.endsWith(".jar") || lower.endsWith(".py") || lower.endsWith(".js")
                if (!keep) {
                    ignored++
                    continue
                }
                val target = File(tmpDir, rel).canonicalFile
                if (!isWithinDir(tmpDir, target)) {
                    throw LocalPackageError("ZIP 里有非法路径：${e.path}（已拒绝，防止解压到包外）")
                }
                target.parentFile?.mkdirs()
                target.writeBytes(e.bytes)
                written++
            }
            // ---------- 逐个配置改写 + 校验 + 预种 ----------
            val parseBaseUrl = fileUrlFor(finalDir) + "/"
            val configTexts = ArrayList<String>()
            val sharedDrpy = HashMap<String, String>()
            val allDrpyInstalls = ArrayList<DrpyInstall>()
            for (cand in valid) {
                val configDirRel = cand.entry.path.substringBeforeLast('/', "")
                val rawText = String(cand.entry.bytes, Charsets.UTF_8)
                val rewriteOutcome = tryRewriteConfig(
                    rawText, tmpDir, configDirRel, filesDir, prefixSegments,
                    urlDir = finalDir, sharedDrpy = sharedDrpy,
                )
                warnings.addAll(rewriteOutcome?.extraWarnings ?: emptyList())
                val configText = rewriteOutcome?.text ?: rawText
                val cfg2 = BoxConfigParser.parse(configText, parseBaseUrl)
                if (cfg2.error != null) {
                    if (valid.size <= 1) throw LocalPackageError(cfg2.error)
                    warnings.add("配置 ${cand.entry.path} 已跳过：${cfg2.error}")
                    continue
                }
                configTexts.add(configText)
                warnings.addAll(
                    seedCaches(cfg2, cand.cfg, tmpDir, finalDir, parseBaseUrl, filesDir),
                )
                rewriteOutcome?.let { allDrpyInstalls.addAll(it.drpyInstalls) }
            }
            if (configTexts.isEmpty()) {
                throw LocalPackageError("本地包里没有可用的配置")
            }
            warnings.addAll(installDrpyScripts(allDrpyInstalls, filesDir))
            // ---------- 原子替换旧包 ----------
            var backupDir: File? = null
            if (finalDir.exists()) {
                backupDir = File(
                    packagesDir,
                    ".old-$dirName-" + java.util.UUID.randomUUID().toString(),
                )
                if (!finalDir.renameTo(backupDir)) {
                    throw LocalPackageError("无法替换旧的本地包目录：$dirName")
                }
            }
            if (!tmpDir.renameTo(finalDir)) {
                // 换名失败：恢复旧包，不留半吊子。
                backupDir?.renameTo(finalDir)
                throw LocalPackageError("无法写入本地包目录：$dirName")
            }
            backupDir?.deleteRecursively()
            return Attempt.Ready(
                PreparedPackage(
                    dirName = dirName,
                    configText = configTexts.first(),
                    parseBaseUrl = parseBaseUrl,
                    filesWritten = written,
                    ignoredCount = ignored,
                    warnings = warnings.toList(),
                    configTexts = configTexts.toList(),
                ),
            )
        } catch (e: Exception) {
            // 失败只删临时目录，旧包原样保留。
            try {
                tmpDir.deleteRecursively()
            } catch (_: Exception) {
            }
            throw e
        }
    }

    /** 配置文本里引用到的包内相对文件（任意扩展名，纯扫描）：
     * 递归走 JSON 字符串值（含嵌套 JSON 字符串），相对路径能解析
     * 到包内条目的都保留。 */
    internal fun collectReferencedRelPaths(
        configText: String,
        configDirRel: String,
        prefixSegments: Int,
        strippedPaths: Set<String>,
        fullPaths: Set<String>,
    ): Set<String> {
        val out = HashSet<String>()
        fun consider(raw: String) {
            val r = raw.trim()
            if (!isRelativeFileRef(r)) return
            val stripped = resolveZipPath(configDirRel, r, prefixSegments)
            if (stripped != null && stripped in strippedPaths) {
                out.add(stripped)
                return
            }
            val full = resolveZipPathFull(configDirRel, r)
            if (full != null && full in fullPaths) out.add(full)
        }
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> value.keys().forEach { walk(value.opt(it)) }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i))
                is String -> {
                    consider(value)
                    val t = value.trim()
                    if (t.startsWith("{") || t.startsWith("[")) {
                        try {
                            walk(if (t.startsWith("{")) JSONObject(t) else JSONArray(t))
                        } catch (_: Exception) {
                        }
                    }
                }
                else -> Unit
            }
        }
        try {
            walk(JSONObject(BoxConfigParser.stripJsonComments(configText)))
        } catch (_: Exception) {
        }
        return out
    }

    /** drpy 安装清单存在改写结果里——改写时已决定名字与冲突，这里只落盘。
     * v1.0.101：已有同名不同内容绝不覆盖（冲突在改写时已改名，
     * 这里再兜一道），返回警告。 */
    private fun installDrpyScripts(
        installs: List<DrpyInstall>,
        filesDir: File,
    ): List<String> {
        val warnings = ArrayList<String>()
        val dir = File(filesDir, IMPORTED_DRPY_DIR_NAME).apply { mkdirs() }
        for (install in installs) {
            val target = File(dir, "${install.name}.js")
            val bytes = install.file.readBytes()
            if (target.exists()) {
                if (target.readBytes().contentEquals(bytes)) continue
                warnings.add("drpy 脚本 ${install.name} 已存在且内容不同，未覆盖")
                continue
            }
            val tmp = File(dir, install.name + "." + java.util.UUID.randomUUID() + ".tmp")
            try {
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(target) && !target.exists()) {
                    warnings.add("drpy 脚本 ${install.name} 安装失败")
                }
            } finally {
                try { tmp.delete() } catch (_: Exception) {}
            }
        }
        return warnings
    }

    /** 临时解包目录里的文件 → 最终目录的 file:// 地址。 */
    private fun urlForLocal(local: File, fsDir: File, urlDir: File): String {
        val rel = local.canonicalFile.relativeTo(fsDir.canonicalFile).path
        return fileUrlFor(File(urlDir, rel))
    }

    private data class RewriteOutcome(
        val text: String,
        val drpyInstalls: List<DrpyInstall>,
        val extraWarnings: List<String>,
    )

    /**
     * 明文 JSON 配置改写：spider / 站级 jar / py ext 绝对化、csp 站
     * 补站级 jar、相对 .js 转 drpy://。不是明文 JSON（Base64/AES
     * 包裹）返回 null——调用方用原文 + 解包目录作 parseBaseUrl 回退。
     */
    private fun tryRewriteConfig(
        rawText: String,
        pkgDir: File,
        configDirRel: String,
        filesDir: File,
        prefixSegments: Int = 1,
        urlDir: File = pkgDir,
        sharedDrpy: MutableMap<String, String> = HashMap(),
    ): RewriteOutcome? {
        val stripped = BoxConfigParser.stripJsonComments(rawText)
        if (!stripped.startsWith("{")) return null
        val root = try {
            JSONObject(stripped)
        } catch (_: Exception) {
            return null
        }
        val drpyInstalls = mutableListOf<DrpyInstall>()
        val extraWarnings = mutableListOf<String>()
        // spider：相对路径 → 解包目录里的 jar 绝对地址（保留 ;md5; 后缀）。
        var spiderFileUrl: String? = null
        val spiderRaw = root.optString("spider", "").trim()
        if (spiderRaw.isNotEmpty()) {
            val spec = SpiderJarSpec.split(spiderRaw)
            if (spec != null && isRelativeFileRef(spec.url)) {
                val local = resolveLocalFile(pkgDir, configDirRel, spec.url, prefixSegments)
                    ?: throw LocalPackageError(
                        "配置的 spider 指向的文件不在包里：$spiderRaw" +
                            notFoundDetail(pkgDir.name, resolveRelForMessage(configDirRel, spec.url, prefixSegments)),
                    )
                spiderFileUrl = urlForLocal(local, pkgDir, urlDir) +
                    (spec.md5?.let { ";md5;$it" } ?: "")
                root.put("spider", spiderFileUrl)
            }
        }
        // sites：站级 jar 绝对化、csp 站补 jar、相对 .js 转 drpy、py ext 绝对化。
        val sitesArr = root.optJSONArray("sites") ?: JSONArray()
        for (i in 0 until sitesArr.length()) {
            val site = sitesArr.optJSONObject(i) ?: continue
            val name = site.optString("name", "").trim().ifEmpty { site.optString("key", "") }
            val apiRaw = site.optString("api", "").trim()
            val apiPath = apiRaw.substringBefore('?').substringBefore('#')
            // 站级 jar：相对 .jar → 绝对地址（文件不在包里时不动它，
            // 自动找 jar 还能去别的 jar 里找，不在这里判死刑）。
            val jarRaw = site.optString("jar", "").trim()
            var siteJarSet = false
            if (jarRaw.isNotEmpty()) {
                val spec = SpiderJarSpec.split(jarRaw)
                if (spec != null && isRelativeFileRef(spec.url)) {
                    resolveLocalFile(pkgDir, configDirRel, spec.url, prefixSegments)?.let { local ->
                        site.put(
                            "jar",
                            urlForLocal(local, pkgDir, urlDir) +
                                (spec.md5?.let { ";md5;$it" } ?: ""),
                        )
                        siteJarSet = true
                    }
                }
            }
            // csp 站：jar 为空时补成本配置级 spider 的地址——本站 jar
            // 优先于全局 spider 字段，下次导别的配置也不丢自己的 jar。
            if (!siteJarSet && apiRaw.startsWith("csp_") && spiderFileUrl != null) {
                site.put("jar", spiderFileUrl)
            }
            // 相对 .js api → drpy://<名> + 装脚本进 imported-drpy。
            if (BoxConfigParser.isJsApi(apiRaw) && isRelativeFileRef(apiPath)) {
                val local = resolveLocalFile(pkgDir, configDirRel, apiPath, prefixSegments)
                    ?: throw LocalPackageError(
                        "JS 蜘蛛文件不在包里：$apiRaw（站：$name）" +
                            notFoundDetail(pkgDir.name, resolveRelForMessage(configDirRel, apiPath, prefixSegments)),
                    )
                val base = normalizeDrpyScriptName(apiPath).removeSuffix(".js").ifEmpty { "drpy" }
                // v1.0.101：drpy 同名不同内容改名共存（base-<内容哈希>），
                // 不再跳过该站、也不覆盖先导入的脚本；同内容复用同名。
                val contentHash = sha256Hex(local.readBytes())
                fun nameTaken(candidate: String): Boolean {
                    val shared = sharedDrpy[candidate]
                    if (shared != null) return shared != contentHash
                    val target = File(File(filesDir, IMPORTED_DRPY_DIR_NAME), "$candidate.js")
                    return target.exists() &&
                        sha256Hex(target.readBytes()) != contentHash
                }
                var drpyName = base
                if (nameTaken(drpyName)) {
                    drpyName = base + "-" + contentHash.take(8)
                    if (nameTaken(drpyName)) drpyName = base + "-" + contentHash.take(16)
                }
                if (drpyName != base) {
                    extraWarnings.add(
                        "drpy 脚本 $base 已存在且内容不同，本包脚本改名为 $drpyName 共存",
                    )
                }
                sharedDrpy[drpyName] = contentHash
                site.put("api", "drpy://$drpyName")
                drpyInstalls.add(DrpyInstall(drpyName, local))
            }
            // py_xxx 的 ext：相对 .py 路径 / 含相对 py_url 的 JSON → 绝对化。
            if (apiRaw.startsWith("py_")) {
                absolutizePyExt(site, pkgDir, configDirRel, name, prefixSegments, urlDir)
            }
        }
        return RewriteOutcome(root.toString(), drpyInstalls, extraWarnings)
    }

    /** py_xxx 站的 ext 绝对化（字符串 .py 路径，或含 py_url 的 JSON 对象/字符串）。 */
    private fun absolutizePyExt(
        site: JSONObject,
        pkgDir: File,
        configDirRel: String,
        siteName: String,
        prefixSegments: Int = 1,
        urlDir: File = pkgDir,
    ) {
        when (val ext = site.opt("ext")) {
            is String -> {
                val e = ext.trim()
                if (e.isEmpty()) return
                if (e.startsWith("{")) {
                    try {
                        val obj = JSONObject(e)
                        val pyUrl = obj.optString("py_url", "").trim()
                        if (pyUrl.isNotEmpty() && isRelativeFileRef(pyUrl)) {
                            val local = resolveLocalFile(pkgDir, configDirRel, pyUrl, prefixSegments)
                                ?: throw LocalPackageError(
                                    "py 蜘蛛文件不在包里：$pyUrl（站：$siteName）" +
                                        notFoundDetail(pkgDir.name, resolveRelForMessage(configDirRel, pyUrl, prefixSegments)),
                                )
                            obj.put("py_url", urlForLocal(local, pkgDir, urlDir))
                            site.put("ext", obj.toString())
                        }
                    } catch (e2: LocalPackageError) {
                        throw e2
                    } catch (_: Exception) {
                    }
                    return
                }
                val path = e.substringBefore('?').substringBefore('#')
                if (isRelativeFileRef(path) && path.lowercase().endsWith(".py")) {
                    val local = resolveLocalFile(pkgDir, configDirRel, path, prefixSegments)
                        ?: throw LocalPackageError(
                            "py 蜘蛛文件不在包里：$e（站：$siteName）" +
                                notFoundDetail(pkgDir.name, resolveRelForMessage(configDirRel, path, prefixSegments)),
                        )
                    site.put("ext", urlForLocal(local, pkgDir, urlDir))
                }
            }
            is JSONObject -> {
                val pyUrl = ext.optString("py_url", "").trim()
                if (pyUrl.isNotEmpty() && isRelativeFileRef(pyUrl)) {
                    val local = resolveLocalFile(pkgDir, configDirRel, pyUrl, prefixSegments)
                        ?: throw LocalPackageError(
                            "py 蜘蛛文件不在包里：$pyUrl（站：$siteName）" +
                                notFoundDetail(pkgDir.name, resolveRelForMessage(configDirRel, pyUrl, prefixSegments)),
                        )
                    ext.put("py_url", urlForLocal(local, pkgDir, urlDir))
                }
            }
            else -> Unit
        }
    }

    /**
     * 按加载器自己的解析函数校验引用、预种缓存。cfg2 是改写后（或回退
     * 原文）按 parseBaseUrl 解析出的配置；cfg 是原始解析（只取原始
     * 引用文本写报错）。
     */
    private fun seedCaches(
        cfg2: BoxConfig,
        cfg: BoxConfig,
        fsDir: File,
        urlDir: File,
        parseBaseUrl: String,
        filesDir: File,
    ): List<String> {
        val warnings = ArrayList<String>()
        // ---- jar：spider + 各站 jar，解析成绝对地址后预种 spider 缓存 ----
        val spiderDir = File(filesDir, SPIDER_CACHE_DIR_NAME).apply { mkdirs() }
        val spiderField = if (cfg2.spider.isNotEmpty()) resolveJarField(cfg2.spider, parseBaseUrl) else null
        val siteFields = cfg2.sites.mapNotNull { s ->
            if (s.jar.isNotEmpty()) resolveJarField(s.jar, parseBaseUrl) else null
        }
        if (spiderField != null) {
            seedOneJar(spiderField, fsDir, urlDir, spiderDir, isSpider = true, origRef = cfg.spider)
                ?.let { warnings.add(it) }
        }
        for (field in siteFields.distinct()) {
            if (field == spiderField) continue
            seedOneJar(field, fsDir, urlDir, spiderDir, isSpider = false, origRef = field)
                ?.let { warnings.add(it) }
        }
        // ---- py：解析后地址是 file:// 的站，预种 imported-py 缓存 ----
        val pyDir = File(filesDir, IMPORTED_PY_DIR_NAME).apply { mkdirs() }
        for (site in cfg2.sites) {
            if (site.kind != "py") continue
            val resolved = try {
                PySource.resolve(site.api, site.ext, parseBaseUrl)
            } catch (e: Exception) {
                throw LocalPackageError("py 站「${site.name}」解析失败：${e.message ?: e.javaClass.simpleName}")
            }
            if (!resolved.url.startsWith("file://")) continue
            val inUrl = fileFromFileUrl(resolved.url, urlDir)
            val local = inUrl?.let {
                File(fsDir, it.relativeTo(urlDir.canonicalFile).path)
            }
            if (local == null || !local.isFile) {
                throw LocalPackageError(
                    "py 蜘蛛文件不在包里：${site.api}（站：${site.name}）" +
                        notFoundDetail(urlDir.name, fileUrlRelForMessage(resolved.url, urlDir)),
                )
            }
            if (local.length() > PySource.MAX_PY_BYTES) {
                throw LocalPackageError("py 蜘蛛文件超过 2MB 上限：${site.api}（站：${site.name}）")
            }
            val cacheFile = File(pyDir, PySource.scriptFileNameFor(resolved.url, site.api))
            val bytes = local.readBytes()
            // v1.0.101：已有同名不同内容不覆盖（同 jar 口径）。
            if (cacheFile.isFile && !cacheFile.readBytes().contentEquals(bytes)) {
                warnings.add("py 缓存 ${cacheFile.name} 已存在且内容不同，未覆盖")
                continue
            }
            if (!cacheFile.isFile) {
                val tmp = File(pyDir, cacheFile.name + "." + java.util.UUID.randomUUID() + ".tmp")
                try {
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(cacheFile) && !cacheFile.exists()) {
                        warnings.add("py 缓存 ${cacheFile.name} 预种失败")
                    }
                } finally {
                    try { tmp.delete() } catch (_: Exception) {}
                }
            }
        }
        return warnings
    }

    /**
     * 配置引用的包内相对文件（只认“文件型”引用，不认相对 HTTP api，
     * 如 "api/vod.php"——那是相对接口地址，不是包内文件）：
     * - spider：相对 .jar（去 ";md5;" 后缀后判）；
     * - 站 api：相对 .py / .js；
     * - 站 jar：相对 .jar；
     * - py_xxx 的 ext：相对 .py 路径，或 JSON 里的相对 py_url。
     * 返回原始引用文本（报错时原样写出来）。
     */
    internal fun collectLocalRefs(cfg: BoxConfig): List<String> {
        val refs = mutableListOf<String>()
        val spiderSpec = SpiderJarSpec.split(cfg.spider)
        if (spiderSpec != null && isRelativeFileRef(spiderSpec.url) &&
            spiderSpec.url.substringBefore('?').substringBefore('#').lowercase().endsWith(".jar")
        ) {
            refs.add(cfg.spider)
        }
        for (site in cfg.sites) {
            val apiPath = site.api.trim().substringBefore('?').substringBefore('#')
            if (isRelativeFileRef(apiPath) &&
                (apiPath.lowercase().endsWith(".py") || apiPath.lowercase().endsWith(".js"))
            ) {
                refs.add(site.api.trim())
            }
            val jarSpec = SpiderJarSpec.split(site.jar)
            if (jarSpec != null && isRelativeFileRef(jarSpec.url) &&
                jarSpec.url.substringBefore('?').substringBefore('#').lowercase().endsWith(".jar")
            ) {
                refs.add(site.jar.trim())
            }
            if (site.api.trim().startsWith("py_")) {
                refs.addAll(collectPyExtRefs(site.ext))
            }
        }
        return refs.distinct()
    }

    private fun collectPyExtRefs(ext: String): List<String> {
        val e = ext.trim()
        if (e.isEmpty()) return emptyList()
        if (e.startsWith("{")) {
            return try {
                val pyUrl = JSONObject(e).optString("py_url", "").trim()
                if (pyUrl.isNotEmpty() && isRelativeFileRef(pyUrl)) listOf(pyUrl) else emptyList()
            } catch (_: Exception) {
                emptyList()
            }
        }
        val path = e.substringBefore('?').substringBefore('#')
        return if (isRelativeFileRef(path) && path.lowercase().endsWith(".py")) listOf(e) else emptyList()
    }

    /**
     * 是不是相对文件引用（不是 http(s)/drpy/file 绝对地址，不是
     * csp_/py_ 蜘蛛名；不含 "/" 的裸名只有带 .jar/.py/.js 后缀才算）。
     */
    internal fun isRelativeFileRef(ref: String): Boolean {
        val r = ref.trim()
        if (r.isEmpty()) return false
        if (r.startsWith("http://") || r.startsWith("https://") || r.startsWith("//") ||
            r.startsWith("drpy://") || r.startsWith("file://") ||
            r.startsWith("py_") || r.startsWith("csp_")
        ) {
            return false
        }
        if (!r.contains("/")) {
            val p = r.substringBefore('?').substringBefore('#').lowercase()
            return p.endsWith(".jar") || p.endsWith(".py") || p.endsWith(".js")
        }
        return true
    }

    /**
     * 相对引用按配置所在目录解析成 zip 内路径（词法归一化 "." 与 ".."，
     * ".." 逃出 zip 根返回 null）。ref 可能带 ";md5;..." 后缀（spider/
     * jar 字段）或 "?v=" 查询串，先剥掉再解析。
     *
     * 注意：先丢掉配置目录的前 prefixSegments 段——那是包的公共前缀
     * （commonDirPrefix），解包时已被剥掉，文件是按剥掉后的坐标写盘的；
     * 引用也必须按同一坐标解析，否则顶层文件夹包（如柒豪布局）的
     * spider/py/js 全都“不在包里”。默认 1 段（单层顶层文件夹的老口径，
     * 旧单测钉死）；多段前缀由调用方按 commonDirPrefix 传段数（LPI-1）。
     * 没有公共前缀的混合布局（配置在子目录、另有顶层文件）不在此列，
     * 那种布局走 resolveZipPathFull 兜底。
     */
    internal fun resolveZipPath(configDirRel: String, ref: String, prefixSegments: Int = 1): String? {
        val dir = configDirRel.split("/").filter { it.isNotEmpty() }.drop(prefixSegments).joinToString("/")
        return resolveZipPathIn(dir, ref)
    }

    /**
     * 不丢首段的版本：只给没有公共前缀的混合布局兜底用（见 refs 检查与
     * resolveLocalFile）。顶层文件夹被剥掉的包不会走到这里。
     */
    internal fun resolveZipPathFull(configDirRel: String, ref: String): String? {
        return resolveZipPathIn(configDirRel, ref)
    }

    private fun resolveZipPathIn(dir: String, ref: String): String? {
        var r = SpiderJarSpec.split(ref)?.url ?: ref
        r = r.substringBefore('?').substringBefore('#').trim()
        if (r.startsWith("/")) r = r.removePrefix("/")
        val parts = mutableListOf<String>()
        if (dir.isNotEmpty()) parts.addAll(dir.split("/").filter { it.isNotEmpty() })
        for (seg in r.split("/")) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isEmpty()) return null else parts.removeAt(parts.lastIndex)
                else -> parts.add(seg)
            }
        }
        return parts.joinToString("/").takeIf { it.isNotEmpty() }
    }

    /**
     * 相对引用按配置所在目录解析成本地文件（不存在返回 null）。先按剥掉
     * 顶层文件夹后的坐标找（解包就是这么写的盘）；混合布局（无公共前缀、
     * 配置在子目录）再按全路径兜底一次——那种布局解包时没剥前缀，全路径
     * 才是写盘坐标。
     */
    internal fun resolveLocalFile(pkgDir: File, configDirRel: String, ref: String, prefixSegments: Int = 1): File? {
        val rel = resolveZipPath(configDirRel, ref, prefixSegments)
        if (rel != null) {
            val f = File(pkgDir, rel).canonicalFile
            if (isWithinDir(pkgDir.canonicalFile, f) && f.isFile) return f
        }
        val full = resolveZipPathFull(configDirRel, ref) ?: return null
        val f2 = File(pkgDir, full).canonicalFile
        if (!isWithinDir(pkgDir.canonicalFile, f2)) return null
        return f2.takeIf { it.isFile }
    }

    /**
     * 查找失败报错的诊断后缀：包内查找路径 + 包目录名（只写相对路径与包
     * 目录名，不写 filesDir 绝对路径）。修前手机上的失败只写原始引用，
     * 定位不到是哪一步、按什么坐标找的（LPI-2）。
     */
    private fun notFoundDetail(pkgDirName: String, resolvedRel: String?): String =
        "（包内查找路径：${resolvedRel ?: "无法解析"}；包目录：$pkgDirName）"

    /** 相对引用按解包坐标解析（与 resolveLocalFile 同款顺序，只取路径、不查盘）。 */
    private fun resolveRelForMessage(configDirRel: String, ref: String, prefixSegments: Int): String? =
        resolveZipPath(configDirRel, ref, prefixSegments) ?: resolveZipPathFull(configDirRel, ref)

    /** file:// 地址还原成包内相对路径（只写相对路径，不写绝对路径）。 */
    private fun fileUrlRelForMessage(url: String, pkgDir: File): String {
        val base = fileUrlFor(pkgDir) + "/"
        if (url.startsWith(base)) return url.removePrefix(base)
        return "无法解析"
    }

    /**
     * file:// URL（"file://localhost" + 绝对路径，不做百分号编码）。
     * host 必须写 localhost，不能省——java.net.URL 会把空 host 的
     * "file:///..." 压成 "file:/..."（单斜杠）：下游的 startsWith("file://")
     * 守卫（seedOneJar、PySource.resolve 的断言）会静默跳过预种，缓存文件
     * 名也与测试/prepareJar 各自算出的对不上。带 localhost 的 host 时
     * URL(URL(base), rel).toString() 原样保留，resolveUrl / normalizeApi
     * 对这类地址是幂等的，缓存文件名才能对上。
     * 注意：这类地址从不经 File(URI) 还原（URI 会因 authority 抛错）——
     * 只走 fileFromFileUrl 的字符串前缀比对与缓存文件名哈希，prepareJar /
     * PySpider / JsSpider 消费时也只按缓存文件名查盘，不直接打开该 URL。
     * v1.0.73 LPI-2：这里统一用 canonicalFile——本文件产出的 file://
     * 地址一律是规范化写法，fileFromFileUrl 的 base 与之比对才不会因
     * filesDir 里的软链接成分对不上（/data/data → /data/user/0）。
     */
    internal fun fileUrlFor(file: File): String = "file://localhost" + file.canonicalFile.absolutePath

    /** file:// URL 还原成本地文件（不在包目录内返回 null）。 */
    internal fun fileFromFileUrl(url: String, pkgDir: File): File? {
        val base = fileUrlFor(pkgDir) + "/"
        if (!url.startsWith(base)) return null
        val rel = url.removePrefix(base)
        if (rel.isEmpty()) return null
        val f = File(pkgDir, rel).canonicalFile
        return if (isWithinDir(pkgDir.canonicalFile, f)) f else null
    }

    /** jar 字段（可能带 ";md5;..."）按 baseUrl 解析成绝对地址（保留 md5 后缀）。 */
    internal fun resolveJarField(field: String, baseUrl: String): String {
        val spec = SpiderJarSpec.split(field) ?: return field
        val url = SpiderJarSpec.resolveUrl(spec.url, baseUrl)
        return if (spec.md5 != null) "$url;md5;${spec.md5}" else url
    }

    /**
     * prepareJar 的缓存文件名（与 SpiderJarLoader.prepareJar 同款公式，
     * 必须同步改）："md5 字段是合法 32 位 hex 就用它，否则用解析后
     * 地址的 sha256"，再加 ".jar"。预种时按这个名字写，prepareJar
     * 查缓存才能命中。
     */
    internal fun jarCacheFileName(field: String): String {
        val spec = SpiderJarSpec.split(field) ?: return Crypto.sha256(field) + ".jar"
        val safeMd5 = spec.md5?.takeIf { it.matches(Regex("^[0-9a-fA-F]{32}$")) }
        return (safeMd5 ?: Crypto.sha256(spec.url)) + ".jar"
    }

    /** 解包目录名：zip 文件名净化（只留 ASCII 字母数字/_/-/.，非 ASCII
     * 一律变 '_'，如中文名）+ 内容 sha256 前 16 位（v1.0.101 加长，防不同包撞目录）。 */
    internal fun packageDirName(zipName: String, bytes: ByteArray): String {
        val base = zipName.substringAfterLast('/').substringBeforeLast('.')
        val safe = base.map { c ->
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-' || c == '.') c else '_'
        }.joinToString("").trim('_', '.').ifEmpty { "pkg" }
        return "$safe-${sha256Hex(bytes).take(16)}"
    }

    internal fun sha256Hex(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** 所有条目共有的顶层目录前缀（如 "柒豪/"），没有返回 ""。 */
    internal fun commonDirPrefix(paths: List<String>): String {
        if (paths.size < 2) return ""
        val segments = paths.map { it.split("/") }
        if (segments.any { it.size < 2 }) return ""
        val minSize = segments.minOf { it.size }
        var i = 0
        while (i < minSize - 1) {
            val seg = segments[0][i]
            if (segments.any { it[i] != seg }) break
            i++
        }
        if (i == 0) return ""
        return segments[0].take(i).joinToString("/") + "/"
    }

    private fun isWithinDir(dir: File, file: File): Boolean {
        // v1.0.73 LPI-2：两边都规范化后再比——调用方传进来的可能是
        // absolutePath（带软链接成分）也可能是 canonicalFile，混着比
        // 会把包内文件误判成包外。
        val d = dir.canonicalFile.absolutePath
        val f = file.canonicalFile.absolutePath
        return f == d || f.startsWith(d + File.separator)
    }
}
