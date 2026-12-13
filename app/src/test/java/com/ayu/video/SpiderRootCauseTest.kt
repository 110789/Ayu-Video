package com.ayu.video

import com.github.catvod.crawler.Spider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.URLClassLoader
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * v1.0.16 P1：蜘蛛初始化失败要见根因（本地现编测试 jar，不用真实站点/jar）。
 * 覆盖：① 构造方法抛 NoClassDefFoundError → 报错点名缺的类、② 构造方法抛
 * UnsatisfiedLinkError（message 带 libxxx.so）→ 报错点名 .so、③ 构造方法抛
 * 普通 RuntimeException → 报错含根因类名与 message，不再只剩
 * "InvocationTargetException"、④ JarStatus.Ok 的文案含“未验证加载”。
 * 编 jar 的 helper 与 SpiderJarTest 同款（测试内现编，不含真实站点代码）。
 */
class SpiderRootCauseTest {

    private val cp = System.getProperty("java.class.path")

    private fun buildTestJar(spiderSimpleName: String, sources: Map<String, String>): File {
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("测试需要 JDK（javax.tools.JavaCompiler），当前运行在 JRE 上")
        val work = File.createTempFile("spider-root-cause-test", "").apply { delete(); mkdirs() }
        val srcDir = File(work, "src").apply { mkdirs() }
        val classesDir = File(work, "classes").apply { mkdirs() }
        val sourceFiles = sources.map { (path, text) ->
            File(srcDir, path).apply { parentFile.mkdirs(); writeText(text) }
        }
        val task = compiler.getTask(
            null, null, null,
            listOf("-cp", cp, "-d", classesDir.absolutePath),
            null,
            compiler.getStandardFileManager(null, null, null)
                .getJavaFileObjectsFromFiles(sourceFiles),
        )
        assertTrue("测试 jar 编译失败：$spiderSimpleName", task.call())
        val jar = File(work, "$spiderSimpleName.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            val spiderClass = File(classesDir, "com/github/catvod/spider/$spiderSimpleName.class")
            assertTrue("编译产物缺失：$spiderSimpleName.class", spiderClass.exists())
            out.putNextEntry(JarEntry("com/github/catvod/spider/$spiderSimpleName.class"))
            spiderClass.inputStream().use { it.copyTo(out) }
            out.closeEntry()
        }
        return jar
    }

    private fun loaderFor(jar: File): URLClassLoader =
        URLClassLoader(arrayOf(jar.toURI().toURL()), Spider::class.java.classLoader)

    /** 构造方法按给定语句抛错的测试蜘蛛，调 createSpiderInstance 拿失败原因。 */
    private fun instantiateFailingSpider(simpleName: String, throwStmt: String): String {
        val source = """
            package com.github.catvod.spider;
            import com.github.catvod.crawler.Spider;
            public class $simpleName extends Spider {
                public $simpleName() {
                    $throwStmt
                }
            }
        """.trimIndent()
        val jar = buildTestJar(simpleName, mapOf("com/github/catvod/spider/$simpleName.java" to source))
        return try {
            SpiderJarLoader.createSpiderInstance(
                loaderFor(jar), "com.github.catvod.spider.$simpleName", "csp_$simpleName",
            )
            fail("构造抛错的蜘蛛应报 InitFailed")
            ""
        } catch (e: SpiderLoadException) {
            val status = e.status as? SpiderJarLoader.JarStatus.InitFailed
                ?: error("应为 InitFailed，实际是 ${e.status}")
            status.reason
        }
    }

    @Test
    fun ctorThrowsNoClassDefFound_namesMissingClass() {
        val reason = instantiateFailingSpider(
            "CtorMissingClassSpider",
            """throw new NoClassDefFoundError("com/foo/GuardNative");""",
        )
        assertTrue("报错应点名缺的类，实际：$reason", reason.contains("GuardNative"))
        assertTrue("报错应说明类缺失，实际：$reason", reason.contains("没有这个类"))
    }

    @Test
    fun ctorThrowsUnsatisfiedLink_namesSoFile() {
        val reason = instantiateFailingSpider(
            "CtorMissingSoSpider",
            """throw new UnsatisfiedLinkError("dlopen failed: library \"libguard_decrypt.so\" not found");""",
        )
        assertTrue("报错应点名缺的 .so，实际：$reason", reason.contains("libguard_decrypt.so"))
        assertTrue("报错应写清很可能是 Guard 壳在构造时加载解密用的 .so，实际：$reason", reason.contains("Guard"))
    }

    @Test
    fun ctorThrowsRuntimeException_reportsRootCauseNotShell() {
        val reason = instantiateFailingSpider(
            "CtorBoomSpider",
            """throw new RuntimeException("解密壳初始化炸了");""",
        )
        assertTrue("报错应含根因类名，实际：$reason", reason.contains("RuntimeException"))
        assertTrue("报错应含根因 message，实际：$reason", reason.contains("解密壳初始化炸了"))
        // v1.0.59：诊断链会完整列出 cause 链（含中间的 InvocationTargetException
        // 反射壳），所以“不能只剩壳”只查可读首行（--- 诊断 --- 之前），不查整条 reason。
        assertTrue("报错不能只剩 InvocationTargetException 这个壳，实际：$reason", !reason.substringBefore("--- 诊断 ---").contains("InvocationTargetException"))
    }

    @Test
    fun unwrapRootCause_peelsInvocationTarget() {
        val root = RuntimeException("根因")
        val wrapped = java.lang.reflect.InvocationTargetException(root)
        assertEquals(root, SpiderJarLoader.unwrapRootCause(wrapped))
        assertEquals(root, SpiderJarLoader.unwrapRootCause(root))
    }

    @Test
    fun jarStatusOk_saysUnverified() {
        val text = SpiderJarLoader.statusText(
            SpiderJarLoader.JarStatus.Ok(File("/tmp/x.jar"), null),
        )
        assertTrue("Ok 文案须写明未验证加载，实际：$text", text.contains("未验证加载"))
        assertTrue("Ok 文案须点名点“测试”验证，实际：$text", text.contains("测试"))
    }
}
