package com.ayu.video

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** v1.0.110：模块定义与已装版本；更新走 UpstreamUpdate 上游直查，清单死链已删。 */
object ModuleUpdate {

    data class ModuleDef(
        val id: String,
        val name: String,
        val builtinVersion: String,
        val packageName: String,
    )

    val MODULES = listOf(
        ModuleDef("quickjs", "QuickJS", "0.9.2", "com.ayu.video.module.quickjs"),
        ModuleDef("python", "Python", "3.12", "com.ayu.video.module.python"),
        ModuleDef("node", "Node.js", NodeRuntime.RUNTIME_VERSION, "com.ayu.video.module.node"),
        ModuleDef("thunder", "Thunder 磁力", "jlibtorrent 2.1.3.3", "com.ayu.video.module.thunder"),
    )

    /** 已装模块包版本（没装回 null）。 */
    fun installedVersion(ctx: Context, packageName: String): Pair<String, Long>? = try {
        val pm = ctx.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION") pm.getPackageInfo(packageName, 0)
        }
        (info.versionName ?: "") to info.longVersionCode
    } catch (_: Exception) {
        null
    }

}
