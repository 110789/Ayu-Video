package com.ayu.video

import java.util.Base64

/**
 * v1.0.106 Thunder 链接层（合法边界内真做）：
 * - thunder:// 本质是 Base64 包裹的 AA<真实地址>ZZ，自写解码零成本，
 *   解出 http(s) 直链直接进播放链路，解出 magnet/ed2k 再分流。
 * - magnet:/.torrent：磁力边下边播走 Thunder 模块包（模块管理里
 *   检查更新/安装）；模块未装时如实提示，不假装能播。
 * - ed2k://：无成熟宽松许可 Android 库，暂不支持并如实说明。
 *
 * 迅雷闭源 SDK（libxl_thunder_sdk.so 等）无再分发授权、appKey 为
 * 他人凭据，不打包进本 App（与 Guard 边界一致）；磁力引擎以独立
 * 模块包形态接入，签名与本 App 一致才安装（见 ModuleUpdate）。
 */
object ThunderLink {

    enum class Kind { HTTP, MAGNET, TORRENT, ED2K, OTHER }

    fun classify(url: String): Kind {
        val u = url.trim().lowercase()
        return when {
            u.startsWith("magnet:") -> Kind.MAGNET
            u.startsWith("ed2k:") -> Kind.ED2K
            u.endsWith(".torrent") || u.contains(".torrent?") -> Kind.TORRENT
            u.startsWith("http://") || u.startsWith("https://") -> Kind.HTTP
            else -> Kind.OTHER
        }
    }

    fun isThunderUrl(url: String): Boolean =
        url.trim().lowercase().startsWith("thunder://")

    /** thunder:// 解码：Base64(AA<真实地址>ZZ)；解不出回 null。 */
    fun decodeThunder(url: String): String? {
        val body = url.trim().substringAfter("://", "").substringBefore("?")
        if (body.isEmpty()) return null
        val decoded = try {
            String(Base64.getDecoder().decode(body), Charsets.UTF_8)
        } catch (_: Exception) {
            try {
                String(Base64.getUrlDecoder().decode(body), Charsets.UTF_8)
            } catch (_: Exception) {
                return null
            }
        }
        val inner = decoded.removePrefix("AA").removeSuffix("ZZ").trim()
        return inner.ifEmpty { null }
    }

    /**
     * 播放地址规范化：thunder:// 解出真实地址；其余原样。
     * 返回 (地址, 提示)——磁力/ed2k 且模块未装时提示如实说明。
     */
    fun normalize(url: String, thunderModuleInstalled: Boolean): Pair<String, String?> {
        val real = if (isThunderUrl(url)) decodeThunder(url) ?: url else url
        return when (classify(real)) {
            Kind.MAGNET, Kind.TORRENT ->
                if (thunderModuleInstalled) real to null
                else real to "磁力链接需 Thunder 模块：到设置/模块管理安装后可边下边播"
            Kind.ED2K -> real to "ed2k 链接暂不支持，可走网盘离线后播放"
            else -> real to null
        }
    }
}
