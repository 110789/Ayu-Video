package com.ayu.video

import com.github.catvod.crawler.Spider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/**
 * v1.0.59：诊断版——蜘蛛加载失败时输出完整诊断链（步骤 + 异常 + 完整 cause 链 + 栈顶帧）。
 *
 * 背景：v1.0.58 修好报错解析、补了 WasmRuntime 桩后，用户真机上 Demo 仍不通，
 * 新报错点名 Demo 本身（“jar 需要类 com.github.catvod.spider.Demo”），但 Demo
 * 明明在 jar 里（GitHub 上的 jar 当场重下，md5 与核查用的同一文件一致）。真正原因
 * 藏在加载链下面，静态查不出来；logcat 也抓不到（App 的蜘蛛路径里没有 Log.e，
 * 报错只显示在界面上）。这版只加诊断、不改加载逻辑：先看清原因，再一次性修好。
 */
class Fix59Test {

    private val cp = System.getProperty("java.class.path")

    /** 人造异常链：InvocationTargetException 包 NoClassDefFoundError 再包 ClassNotFoundException。 */
    private fun syntheticChain(): Throwable {
        val inner = ClassNotFoundException("com.fongmi.quickjs.WasmRuntime")
        val middle = NoClassDefFoundError("Failed resolution of: Lcom/github/catvod/spider/Demo;")
        middle.initCause(inner)
        return InvocationTargetException(middle)
    }

    // ---------- diagSuffix：完整 cause 链 + 步骤名 ----------

    @Test
    fun diagSuffix_containsFullCauseChainAndStep() {
        val e = syntheticChain()
        val out = SpiderJarLoader.diagSuffix("Class.forName(com.github.catvod.spider.Demo)", e)
        assertTrue("应有诊断分隔行，实际：$out", out.contains("--- 诊断 ---"))
        assertTrue("应写步骤名，实际：$out", out.contains("步骤：Class.forName(com.github.catvod.spider.Demo)"))
        assertTrue("应写外层异常类名，实际：$out", out.contains("java.lang.reflect.InvocationTargetException"))
        assertTrue("原因链应有 NoClassDefFoundError，实际：$out", out.contains("原因[1]：java.lang.NoClassDefFoundError：Failed resolution of: Lcom/github/catvod/spider/Demo;"))
        assertTrue("原因链应有 ClassNotFoundException 与真类名，实际：$out", out.contains("原因[2]：java.lang.ClassNotFoundException：com.fongmi.quickjs.WasmRuntime"))
    }

    @Test
    fun diag_firstLineUnchanged() {
        val e = NoClassDefFoundError("Failed resolution of: Lcom/github/catvod/spider/Demo;")
        val firstLine = SpiderJarLoader.describeLinkageError(e)
        assertTrue("首行应报真类名，实际：$firstLine", firstLine.contains("com.github.catvod.spider.Demo"))
        val out = SpiderJarLoader.diag("Class.forName(com.github.catvod.spider.Demo)", firstLine, e)
        assertTrue("diag 输出应以首行开头，实际：$out", out.startsWith(firstLine))
        assertTrue("首行后应接诊断链，实际：$out", out.contains("--- 诊断 ---"))
        assertFalse("首行文案本身不能被改动，实际：$out", out.startsWith("--- 诊断 ---"))
    }

    // ---------- diagSuffix：栈帧只留相关包、20 行封顶 ----------

    @Test
    fun diagSuffix_framesFilteredAndCappedAt20() {
        val frames = ArrayList<StackTraceElement>()
        repeat(30) { i -> frames.add(StackTraceElement("com.ayu.video.SpiderJarLoader", "createSpiderInstance", "Spider.kt", 100 + i)) }
        repeat(10) { i -> frames.add(StackTraceElement("com.example.Other", "other", "Other.java", i)) }
        repeat(10) { i -> frames.add(StackTraceElement("java.lang.Class", "forName", "Class.java", i)) }
        val e = NoClassDefFoundError("Failed resolution of: Lcom/github/catvod/spider/Demo;")
        e.stackTrace = frames.toTypedArray()
        val out = SpiderJarLoader.diagSuffix("Class.forName(com.github.catvod.spider.Demo)", e)
        val atLines = out.lines().count { it.trimStart().startsWith("at ") }
        assertEquals("栈帧应封顶 20 行，实际 $atLines 行：$out", 20, atLines)
        assertFalse("无关包的帧不应出现，实际：$out", out.contains("com.example.Other"))
        assertTrue("应留 com.ayu.video 的帧，实际：$out", out.contains("com.ayu.video.SpiderJarLoader.createSpiderInstance"))
    }

    @Test
    fun diagSuffix_noFrames_noStackSection() {
        val e = NoClassDefFoundError("Failed resolution of: Lcom/github/catvod/spider/Demo;")
        e.stackTrace = emptyArray()
        val out = SpiderJarLoader.diagSuffix("Class.forName(com.github.catvod.spider.Demo)", e)
        assertFalse("无栈帧时不应出现“栈顶”一段，实际：$out", out.contains("栈顶："))
        assertTrue("无栈帧时 cause 链与步骤仍应有，实际：$out", out.contains("步骤：Class.forName(com.github.catvod.spider.Demo)"))
    }

    // ---------- diag() 在 JVM 上调 Log.e 不炸（存根会抛，由 logDiag 内部吞掉） ----------

    @Test
    fun diag_doesNotCrashOnJvmLogStub() {
        val out = SpiderJarLoader.diag("homeContent", "首行", syntheticChain())
        assertTrue("diag 应正常返回，实际：$out", out.startsWith("首行"))
        assertTrue("diag 应带诊断链，实际：$out", out.contains("--- 诊断 ---"))
    }

    @Test
    fun diag_firstLineHasNoShell_chainListsIt() {
        // 约定：可读首行是拆壳后的根因（不含 InvocationTargetException 这个壳），
        // 诊断链则完整列出每一级（含中间的壳）。三处旧测试的“不只剩壳”断言
        // 按这个约定只查首行（见 SpiderJarTest / SpiderRootCauseTest）。
        val e = syntheticChain()
        val firstLine = "实例化 com.github.catvod.spider.Demo 失败：" + SpiderJarLoader.describeRootCause(e)
        assertFalse("首行应拆壳到根因、不含反射壳，实际：$firstLine", firstLine.contains("InvocationTargetException"))
        assertTrue("首行应点名根因类，实际：$firstLine", firstLine.contains("com.fongmi.quickjs.WasmRuntime"))
        val out = SpiderJarLoader.diag("newInstance(com.github.catvod.spider.Demo)", firstLine, e)
        assertTrue("诊断链应如实列出中间的壳，实际：$out", out.contains("原因[1]：java.lang.NoClassDefFoundError"))
        assertTrue("诊断链应列出根因，实际：$out", out.contains("原因[2]：java.lang.ClassNotFoundException：com.fongmi.quickjs.WasmRuntime"))
    }

    // ---------- 真实 catch 路径：guardSpiderCall（homeContent 缺类） ----------

    @Test
    fun guardSpiderCall_missingClass_carriesDiag() {
        val spiderSrc = """
            package com.github.catvod.spider;
            import com.github.catvod.crawler.Spider;
            public class DiagMissingSpider extends Spider {
                @Override public String homeContent(boolean filter) throws Exception {
                    return com.github.catvod.utils.FakeMissing.hello();
                }
            }
        """.trimIndent()
        val stubSrc = """
            package com.github.catvod.utils;
            public final class FakeMissing {
                public static String hello() { return "hi"; }
            }
        """.trimIndent()
        val jar = buildDiagTestJar(
            "DiagMissingSpider",
            mapOf(
                "com/github/catvod/spider/DiagMissingSpider.java" to spiderSrc,
                "com/github/catvod/utils/FakeMissing.java" to stubSrc,
            ),
        )
        val loader = URLClassLoader(arrayOf(jar.toURI().toURL()), Spider::class.java.classLoader)
        val spider = SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.DiagMissingSpider", "csp_DiagMissingSpider")
        spider.prepare("test")
        try {
            SpiderJarLoader.guardSpiderCall("homeContent") { spider.homeContent(true) }
            fail("缺类的蜘蛛应报 MissingDependency")
        } catch (e: SpiderLoadException) {
            val status = e.status as? SpiderJarLoader.JarStatus.MissingDependency
                ?: error("应为 MissingDependency，实际是 ${e.status}")
            assertTrue("首行应点名缺的类，实际：${status.reason}", status.reason.contains("FakeMissing"))
            assertTrue("首行应写明没有这个类，实际：${status.reason}", status.reason.contains("没有这个类"))
            assertTrue("应带诊断链，实际：${status.reason}", status.reason.contains("--- 诊断 ---"))
            assertTrue("诊断应写步骤 homeContent，实际：${status.reason}", status.reason.contains("步骤：homeContent"))
            assertTrue("诊断应写异常类名，实际：${status.reason}", status.reason.contains("NoClassDefFoundError"))
        }
    }

    // ---------- 真实 catch 路径：Class.forName 类找不到 ----------

    @Test
    fun createSpiderInstance_classNotFound_carriesDiag() {
        val loader = URLClassLoader(emptyArray(), Spider::class.java.classLoader)
        try {
            SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.NoSuch", "csp_NoSuch")
            fail("不存在的蜘蛛类应报 ClassNotFound")
        } catch (e: SpiderLoadException) {
            val status = e.status as? SpiderJarLoader.JarStatus.ClassNotFound
                ?: error("应为 ClassNotFound，实际是 ${e.status}")
            assertTrue("首行应写明 jar 里没有这个类，实际：${status.reason}", status.reason.contains("jar 里没有 com.github.catvod.spider.NoSuch"))
            assertTrue("应带诊断链，实际：${status.reason}", status.reason.contains("--- 诊断 ---"))
            assertTrue("诊断应写步骤 Class.forName，实际：${status.reason}", status.reason.contains("步骤：Class.forName(com.github.catvod.spider.NoSuch)"))
        }
    }

    // ---------- 小工具：现编测试 jar（与 SpiderJarTest 同款做法） ----------

    private fun buildDiagTestJar(spiderSimpleName: String, sources: Map<String, String>): File {
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("测试需要 JDK（javax.tools.JavaCompiler），当前运行在 JRE 上")
        val work = File.createTempFile("spider-diag-test", "").apply { delete(); mkdirs() }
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
            val entry = "com/github/catvod/spider/$spiderSimpleName.class"
            val classFile = File(classesDir, entry)
            assertTrue("编译产物缺失：$entry", classFile.exists())
            out.putNextEntry(JarEntry(entry))
            classFile.inputStream().use { it.copyTo(out) }
            out.closeEntry()
        }
        return jar
    }
}
