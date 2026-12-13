package com.ayu.video

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * v1.0.60：R8 keep 规则补 Gson——外部蜘蛛 jar 按原名链接 App 自带的第三方库。
 *
 * 根因（用户真机 v1.0.59 诊断版证实）：Demo 测试报
 * NoClassDefFoundError（Failed resolution of: Lcom/google/gson/GsonBuilder;），
 * 原因[1] ClassNotFoundException（com.google.gson.GsonBuilder），栈顶 Demo.<clinit>。
 * Demo 的 <clinit> 第一件事就是 new GsonBuilder()（custom_spider.jar 反汇编已确认）。
 * 查 v1.0.59 APK 的 dex：com/google/gson 类是 0 个——R8 把 Gson 全改名了
 * （App 自己用的 Gson 代码被重写成混淆名，App 内部没事；外部 jar 按原名找就找不到）。
 * proguard-rules.pro 里 keep 了 catvod / fongmi / okhttp3 / okio，唯独漏了 Gson。
 * 修法：加 `-keep class com.google.gson.** { *; }`。
 *
 * 注意：JVM 单测测不到 R8 行为——这里只断言 keep 规则写进了 proguard-rules.pro；
 * 真凭据是编出的 APK 解 dex 核查 GsonBuilder 以原名存在（见 NOTES.md §53）。
 */
class Fix60Test {

    /** 从 user.dir 向上找 app/proguard-rules.pro（Gradle 单测的工作目录通常是模块目录）。 */
    private fun proguardFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val direct = File(dir, "proguard-rules.pro")
            if (direct.isFile) return direct
            val nested = File(dir, "app/proguard-rules.pro")
            if (nested.isFile) return nested
            dir = dir.parentFile
        }
        fail("找不到 proguard-rules.pro（从 user.dir 向上找）")
        throw IllegalStateException("unreachable")
    }

    @Test
    fun proguard_keepsGsonForExternalSpiderJars() {
        val text = proguardFile().readText()
        assertTrue(
            "proguard-rules.pro 必须 keep Gson（外部 jar 按原名链接 com.google.gson.GsonBuilder，" +
                "R8 改名后 Demo.<clinit> 即炸，见 v1.0.59 真机诊断链）",
            text.contains("-keep class com.google.gson.**"),
        )
    }

    @Test
    fun proguard_keepsOtherSpiderRuntimePackages() {
        // keep 清单是底线：删一条，真机上就炸一个蜘蛛。锁住已有的几组，别被顺手删掉。
        val text = proguardFile().readText()
        for (rule in listOf(
            "-keep class com.github.catvod.**",
            "-keep class com.fongmi.quickjs.**",
            "-keep class okhttp3.**",
            "-keep class okio.**",
        )) {
            assertTrue("proguard-rules.pro 缺失 keep 规则：$rule", text.contains(rule))
        }
    }

    @Test
    fun gsonBuilderIsOnTestClasspath() {
        // 只是 sanity：Gson 依赖本身在工程里（libs.gson），keep 才有东西可保。
        // R8 是否真保住了原名，只能看编出的 APK 的 dex（见类注释）。
        val clazz = Class.forName("com.google.gson.GsonBuilder")
        assertTrue(clazz.name == "com.google.gson.GsonBuilder")
    }
}
