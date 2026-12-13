package com.ayu.video

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * v1.0.115 软件内更新：查 GitHub 仓库最新 Release，有新版下载 APK
 * 校验（大小/SHA-256/包名/版本/签名）后交系统安装器。CI 每次 push
 * 自动发 Release 带 APK（见 .github/workflows/build.yml）。
 */
object AppUpdate {

    const val REPO = "110789/Ayu-Video"
    const val LATEST_URL = "https://api.github.com/repos/$REPO/releases/latest"

    data class Release(
        val version: String,
        val name: String,
        val notes: String,
        val apkName: String,
        val apkUrl: String,
        val apkSize: Long,
        val apkSha256: String,
    ) {
        val hasUpdate: Boolean
            get() = UpstreamUpdate.compareVersions(version, BuildConfig.VERSION_NAME) > 0
    }

    /** 解析 GitHub latest release JSON（纯函数）；无 APK 资产抛错如实说。 */
    fun parseRelease(json: String): Release {
        val root = JSONObject(json)
        val tag = root.optString("tag_name").trim().removePrefix("v").removePrefix("V")
        if (tag.isEmpty()) throw RuntimeException("Release 无版本号")
        val assets = root.optJSONArray("assets")
        var best: JSONObject? = null
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val n = a.optString("name")
                if (!n.endsWith(".apk", ignoreCase = true)) continue
                if (best == null || n.contains("release", ignoreCase = true)) best = a
            }
        }
        val asset = best ?: throw RuntimeException("最新 Release 没有 APK 附件")
        val url = asset.optString("browser_download_url").trim()
        if (!url.startsWith("https://")) throw RuntimeException("APK 下载地址异常")
        return Release(
            version = tag,
            name = root.optString("name").ifBlank { "v$tag" },
            notes = root.optString("body").trim(),
            apkName = asset.optString("name"),
            apkUrl = url,
            apkSize = asset.optLong("size", 0L),
            apkSha256 = asset.optString("digest").trim()
                .removePrefix("sha256:").lowercase(),
        )
    }

    /** 查最新 Release（阻塞，调用方放 IO 线程）。404=还没发过 Release。 */
    fun checkLatest(): Release {
        val text = try {
            AppHttp.getText(
                LATEST_URL,
                headers = mapOf(
                    "Accept" to "application/vnd.github+json",
                    "User-Agent" to "Ayu-Video/${BuildConfig.VERSION_NAME}",
                ),
                timeoutMs = 20_000,
            )
        } catch (e: Exception) {
            if (e.message?.contains("404") == true)
                throw RuntimeException("仓库还没有 Release，暂无更新包")
            throw e
        }
        return parseRelease(text)
    }

    /**
     * 下载 APK 到 cache/update/（阻塞，IO 线程），progress 回 0..100。
     * 验大小与 SHA-256（Release digest 有才验），验包名与版本不低于当前，
     * 返回文件与签名是否与当前 App 一致（不一致覆盖装会被系统拒，如实告知）。
     */
    /** v1.0.116：APK 文件名只取 basename（纯函数）——Release 资产名
     * 带 ../ 不许写出 update 目录。 */
    internal fun safeApkFileName(name: String, version: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\').trim()
        return if (base.endsWith(".apk", ignoreCase = true) && base.length > 4) base
        else "Ayu-Video-$version.apk"
    }

    /** v1.0.116：下载流式上限（纯函数）——有声明大小按大小+余量，
     * 无声明封顶 256MB，超了立即停不写满磁盘。 */
    internal fun downloadCapBytes(declaredSize: Long): Long =
        if (declaredSize > 0) declaredSize + 1024 * 1024 else 256L * 1024 * 1024

    fun download(ctx: Context, rel: Release, progress: (Int) -> Unit): Pair<File, Boolean> {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        val out = File(dir, safeApkFileName(rel.apkName, rel.version))
        val tmp = File(dir, out.name + ".part")
        try {
            return downloadInner(ctx, rel, dir, out, tmp, progress)
        } catch (e: Exception) {
            // v1.0.116：失败清临时文件，不留 .part 占空间/被误装。
            try { tmp.delete() } catch (_: Exception) {}
            throw e
        }
    }

    private fun downloadInner(
        ctx: Context, rel: Release, dir: File, out: File, tmp: File,
        progress: (Int) -> Unit,
    ): Pair<File, Boolean> {
        val req = Request.Builder().url(rel.apkUrl)
            .header("User-Agent", "Ayu-Video/${BuildConfig.VERSION_NAME}")
            .build()
        AppHttp.client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw RuntimeException("下载失败 HTTP ${resp.code}")
            val body = resp.body ?: throw RuntimeException("下载失败：空响应")
            val total = if (rel.apkSize > 0) rel.apkSize else body.contentLength()
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            body.byteStream().use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        done += n
                        if (done > downloadCapBytes(rel.apkSize)) {
                            throw RuntimeException("下载超过大小上限，已丢弃")
                        }
                        output.write(buf, 0, n)
                        digest.update(buf, 0, n)
                        if (total > 0) progress((done * 100 / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            if (rel.apkSize > 0 && done != rel.apkSize)
                throw RuntimeException("下载不完整（$done/${rel.apkSize} 字节）")
            if (rel.apkSha256.isNotEmpty()) {
                val sha = digest.digest().joinToString("") { "%02x".format(it) }
                if (sha != rel.apkSha256) throw RuntimeException("APK 校验失败，已丢弃")
            }
        }
        // 包名/版本校验：不是本 App 或版本不新，不交安装器。
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(tmp.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)
            ?: throw RuntimeException("下载的不是有效 APK")
        if (info.packageName != ctx.packageName)
            throw RuntimeException("APK 包名不对（${info.packageName}），已丢弃")
        val newCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
        if (newCode <= BuildConfig.VERSION_CODE)
            throw RuntimeException("Release 包版本不比当前新")
        val sameSigner = signerSha256(info) == currentSignerSha256(ctx)
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
        progress(100)
        return out to sameSigner
    }

    private fun signerSha256(info: android.content.pm.PackageInfo): String {
        val certs = if (Build.VERSION.SDK_INT >= 28)
            info.signingInfo?.apkContentsSigners else @Suppress("DEPRECATION") info.signatures
        val first = certs?.firstOrNull() ?: return ""
        return MessageDigest.getInstance("SHA-256").digest(first.toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    private fun currentSignerSha256(ctx: Context): String = try {
        val info = ctx.packageManager.getPackageInfo(
            ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES,
        )
        signerSha256(info)
    } catch (e: Exception) { "" }

    /** 交系统安装器（用户确认，系统验签）。 */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }
}
