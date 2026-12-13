package com.ayu.video

import com.github.catvod.crawler.Spider
import org.json.JSONObject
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
 * v1.0.15 阶段 5：用 javax.tools.JavaCompiler 在测试里现编测试 jar，
 * 验 DexClassLoader 之外的加载路径（JVM 上是 URLClassLoader，但走的
 * 是同一段 createSpiderInstance + guardSpiderCall 逻辑）。
 * 测试 jar 只含测试里写的类，不含任何真实站点的代码或地址。
 */
class SpiderJarTest {

    private val cp = System.getProperty("java.class.path")

    /** 把源码写进 srcDir、javac 编到 classesDir、只把 spider 类打进 jar。
     * extraClasses：还要打进 jar 的其他类文件（相对 classesDir 的路径，
     * 如 v1.0.17 的 com/github/catvod/spider/Init.class）。 */
    private fun buildTestJar(
        spiderSimpleName: String,
        sources: Map<String, String>,
        extraClasses: List<String> = emptyList(),
    ): File {
        val compiler = ToolProvider.getSystemJavaCompiler()
            ?: error("测试需要 JDK（javax.tools.JavaCompiler），当前运行在 JRE 上")
        val work = File.createTempFile("spider-jar-test", "").apply { delete(); mkdirs() }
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
            val entries = listOf("com/github/catvod/spider/$spiderSimpleName.class") + extraClasses
            entries.forEach { entry ->
                val classFile = File(classesDir, entry)
                assertTrue("编译产物缺失：$entry", classFile.exists())
                out.putNextEntry(JarEntry(entry))
                classFile.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        return jar
    }

    private fun loaderFor(jar: File): URLClassLoader =
        URLClassLoader(arrayOf(jar.toURI().toURL()), Spider::class.java.classLoader)

    private fun loadAndCallHome(jar: File, className: String, api: String): String {
        val spider = SpiderJarLoader.createSpiderInstance(loaderFor(jar), className, api)
        spider.prepare("test")
        return SpiderJarLoader.guardSpiderCall { spider.homeContent(true) }
    }

    // ---------- 正向：测试 jar 能加载并返回结果 ----------

    @Test
    fun testSpider_loads_and_runs() {
        val source = """
            package com.github.catvod.spider;
            import com.github.catvod.crawler.Spider;
            import com.github.catvod.utils.Crypto;
            import com.github.catvod.utils.Js;
            import com.github.catvod.utils.Json;
            import com.github.catvod.utils.Trans;
            import com.github.catvod.utils.Util;
            import java.util.HashMap;
            import java.util.List;
            public class TestSpider extends Spider {
                @Override public String homeContent(boolean filter) throws Exception {
                    String name = Trans.s2t(false, "电影");
                    String hash = Crypto.md5("abc");
                    String js = new Js().eval("1+1");
                    String parsed = Json.parse("{\"a\":1}").getAsJsonObject().get("a").getAsString();
                    byte[] b = Util.hex2byte("00ff");
                    return "{\"class\":[{\"type_id\":\"1\",\"type_name\":\"" + name + "\"}],"
                        + "\"probe\":{\"md5\":\"" + hash + "\",\"js\":\"" + js + "\",\"json\":\"" + parsed
                        + "\",\"hex0\":" + b[0] + ",\"hex1\":" + b[1] + "}}";
                }
                @Override public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
                    return "{\"list\":[{\"vod_id\":\"101\",\"vod_name\":\"影片甲\",\"vod_pic\":\"http://127.0.0.1/p.jpg\",\"vod_remarks\":\"完结\"}],\"page\":1,\"pagecount\":1}";
                }
                @Override public String detailContent(List<String> ids) throws Exception {
                    return "{\"list\":[{\"vod_id\":\"101\",\"vod_name\":\"影片甲\",\"vod_pic\":\"\",\"vod_remarks\":\"\",\"vod_play_from\":\"线路一\",\"vod_play_url\":\"第1集${'$'}http://127.0.0.1/play.m3u8\",\"vod_year\":\"\",\"vod_area\":\"\",\"vod_actor\":\"\",\"vod_director\":\"\",\"vod_content\":\"简介\",\"type_name\":\"\",\"vod_class\":\"\",\"vod_score\":\"\"}]}";
                }
                @Override public String searchContent(String key, boolean quick, String pg) throws Exception {
                    return "{\"list\":[{\"vod_id\":\"101\",\"vod_name\":\"影片甲\",\"vod_pic\":\"\",\"vod_remarks\":\"\"}],\"page\":1,\"pagecount\":1}";
                }
                @Override public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
                    return "{\"parse\":0,\"url\":\"http://127.0.0.1/play.m3u8\",\"header\":{},\"playUrl\":\"\"}";
                }
            }
        """.trimIndent()
        val jar = buildTestJar(
            "TestSpider",
            mapOf("com/github/catvod/spider/TestSpider.java" to source),
        )
        val loader = loaderFor(jar)
        val spider = SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.TestSpider", "csp_TestSpider")
        spider.prepare("test")

        // homeContent：Trans/Crypto/Js/Json/Util 五个接口类都真跑了。
        val home = SpiderJarLoader.guardSpiderCall { spider.homeContent(true) }
        val probe = JSONObject(home).getJSONObject("probe")
        assertEquals("電影", JSONObject(home).getJSONArray("class").getJSONObject(0).getString("type_name"))
        assertEquals("900150983cd24fb0d6963f7d28e17f72", probe.getString("md5"))
        assertEquals("2", probe.getString("js"))
        assertEquals("1", probe.getString("json"))
        assertEquals(0, probe.getInt("hex0"))
        assertEquals(-1, probe.getInt("hex1"))

        // 其余四个环节：category 走 SpiderJson.parseList 断言结构。
        val page = SpiderJson.parseList(
            SpiderJarLoader.guardSpiderCall { spider.categoryContent("1", "1", true, HashMap()) },
            "test",
        )
        assertEquals(1, page.videos.size)
        assertEquals("影片甲", page.videos[0].title)
        val detail = SpiderJarLoader.guardSpiderCall { spider.detailContent(listOf("101")) }
        assertTrue(detail.contains("线路一"))
        assertTrue(detail.contains("http://127.0.0.1/play.m3u8"))
        val search = SpiderJarLoader.guardSpiderCall { spider.searchContent("影片", true) }
        assertTrue(search.contains("影片甲"))
        val play = SpiderJarLoader.guardSpiderCall { spider.playerContent("线路一", "http://127.0.0.1/play.m3u8", emptyList()) }
        assertTrue(play.contains("http://127.0.0.1/play.m3u8"))
    }

    // ---------- 反向 A：jar 引用了 App 里没有的类 ----------

    @Test
    fun missingClass_reportsReadableError() {
        val spiderSrc = """
            package com.github.catvod.spider;
            import com.github.catvod.crawler.Spider;
            public class MissingClassSpider extends Spider {
                @Override public String homeContent(boolean filter) throws Exception {
                    return com.github.catvod.utils.FakeMissing.hello();
                }
            }
        """.trimIndent()
        // FakeMissing 只在编译期存在（桩），不打进 jar。
        val stubSrc = """
            package com.github.catvod.utils;
            public final class FakeMissing {
                public static String hello() { return "hi"; }
            }
        """.trimIndent()
        val jar = buildTestJar(
            "MissingClassSpider",
            mapOf(
                "com/github/catvod/spider/MissingClassSpider.java" to spiderSrc,
                "com/github/catvod/utils/FakeMissing.java" to stubSrc,
            ),
        )
        try {
            loadAndCallHome(jar, "com.github.catvod.spider.MissingClassSpider", "csp_MissingClassSpider")
            fail("缺类的 jar 应报 MissingDependency")
        } catch (e: SpiderLoadException) {
            val status = e.status as? SpiderJarLoader.JarStatus.MissingDependency
                ?: error("应为 MissingDependency，实际是 ${e.status}")
            assertTrue("报错应点名缺的类，实际：${status.reason}", status.reason.contains("FakeMissing"))
            assertTrue(status.reason.contains("没有这个类"))
        }
    }

    // ---------- 反向 B：jar 调用了 App 里没有的方法 ----------

    @Test
    fun missingMethod_reportsReadableError() {
        val spiderSrc = """
            package com.github.catvod.spider;
            import com.github.catvod.crawler.Spider;
            import com.github.catvod.utils.Util;
            public class MissingMethodSpider extends Spider {
                @Override public String homeContent(boolean filter) throws Exception {
                    return Util.nonExistentMethod("x");
                }
            }
        """.trimIndent()
        // Util 桩只在编译期提供 nonExistentMethod，不打进 jar；运行时
        // 用的是 App 真正的 Util，没有这个方法。
        val stubSrc = """
            package com.github.catvod.utils;
            public final class Util {
                public static String nonExistentMethod(String s) { return s; }
            }
        """.trimIndent()
        val jar = buildTestJar(
            "MissingMethodSpider",
            mapOf(
                "com/github/catvod/spider/MissingMethodSpider.java" to spiderSrc,
                "com/github/catvod/utils/Util.java" to stubSrc,
            ),
        )
        try {
            loadAndCallHome(jar, "com.github.catvod.spider.MissingMethodSpider", "csp_MissingMethodSpider")
            fail("调缺失方法的 jar 应报 MissingDependency")
        } catch (e: SpiderLoadException) {
            val status = e.status as? SpiderJarLoader.JarStatus.MissingDependency
                ?: error("应为 MissingDependency，实际是 ${e.status}")
            assertTrue("报错应点名缺的方法，实际：${status.reason}", status.reason.contains("nonExistentMethod"))
            assertTrue(status.reason.contains("Util"))
        }
    }

    // ---------- describeLinkageError 直接测试 ----------

    @Test
    fun describeLinkageError_parsesMessages() {
        val missingClass = SpiderJarLoader.describeLinkageError(
            NoClassDefFoundError("com/github/catvod/utils/FakeMissing"),
        )
        assertTrue(missingClass.contains("FakeMissing"))
        assertTrue(missingClass.contains("没有这个类"))

        val missingMethod = SpiderJarLoader.describeLinkageError(
            NoSuchMethodError("com.github.catvod.utils.Util.nonExistentMethod()Ljava/lang/String;"),
        )
        assertTrue(missingMethod.contains("nonExistentMethod"))
        assertTrue(missingMethod.contains("com.github.catvod.utils.Util"))

        val generic = SpiderJarLoader.describeLinkageError(
            UnsatisfiedLinkError("no native in java.library.path"),
        )
        assertTrue(generic.contains("UnsatisfiedLinkError"))
    }

    // ---------- v1.0.17：先 Init.init 再实例化 ----------

    /** 模拟 jar 自带的 Init：context() 只有调过 init 之后才有值（与真实
     * Guard 壳的行为一致；DexNative 一加载就调 context().getCacheDir()）。 */
    private val guardInitSrc = """
        package com.github.catvod.spider;
        import android.content.Context;
        public class Init {
            private static Context ctx;
            public static void init(Context app) { ctx = app; }
            public static Context context() { return ctx; }
        }
    """.trimIndent()

    /** 模拟 Guard 壳蜘蛛：构造方法里调 Init.context()，为空就抛错
     * （对应真实壳里 DexNative 静态初始化时的空指针）。 */
    private val guardSpiderSrc = """
        package com.github.catvod.spider;
        import com.github.catvod.crawler.Spider;
        public class GuardSpider extends Spider {
            public GuardSpider() {
                if (com.github.catvod.spider.Init.context() == null) {
                    throw new NullPointerException("Init.context() is null (call Init.init first)");
                }
            }
            @Override public String homeContent(boolean filter) throws Exception {
                return "{\"class\":[]}";
            }
        }
    """.trimIndent()

    private val plainSpiderSrc = """
        package com.github.catvod.spider;
        import com.github.catvod.crawler.Spider;
        public class PlainSpider extends Spider {
            @Override public String homeContent(boolean filter) throws Exception {
                return "{\"class\":[]}";
            }
        }
    """.trimIndent()

    private fun guardJar(): File = buildTestJar(
        "GuardSpider",
        mapOf(
            "com/github/catvod/spider/GuardSpider.java" to guardSpiderSrc,
            "com/github/catvod/spider/Init.java" to guardInitSrc,
        ),
        extraClasses = listOf("com/github/catvod/spider/Init.class"),
    )

    @Test
    fun initFirst_thenInstantiate_succeeds() {
        val loader = loaderFor(guardJar())
        // 先调 Init.init 再实例化：通，homeContent 正常返回。
        // ContextWrapper 是 android stub 里的具体类，构造方法不抛错，
        // 传 null 当 base 也能实例化（只要非空即可）。
        SpiderJarLoader.initJarRuntime(loader, android.content.ContextWrapper(null))
        val spider = SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.GuardSpider", "csp_GuardSpider")
        val home = SpiderJarLoader.guardSpiderCall { spider.homeContent(true) }
        assertEquals("{\"class\":[]}", home)
    }

    @Test
    fun instantiateWithoutInit_failsWithRootCause() {
        val loader = loaderFor(guardJar())
        // 不调 Init.init 就实例化：构造方法里的空指针应报出来，且拆壳到根因。
        try {
            SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.GuardSpider", "csp_GuardSpider")
            fail("没调 Init.init 就实例化应抛错")
        } catch (e: SpiderLoadException) {
            val status = e.status as? SpiderJarLoader.JarStatus.InitFailed
                ?: error("应为 InitFailed，实际是 ${e.status}")
            assertTrue("报错应点名根因 NullPointerException，实际：${status.reason}", status.reason.contains("NullPointerException"))
            assertTrue("报错应保留根因信息，实际：${status.reason}", status.reason.contains("Init.context()"))
            // v1.0.59：诊断链会完整列出 cause 链（含中间的 InvocationTargetException
            // 反射壳），所以“不只剩壳”只查可读首行（--- 诊断 --- 之前），不查整条 reason。
            assertTrue("报错不应只剩反射壳，实际：${status.reason}", !status.reason.substringBefore("--- 诊断 ---").contains("InvocationTargetException"))
        }
    }

    @Test
    fun noInitClass_stillWorks() {
        val jar = buildTestJar(
            "PlainSpider",
            mapOf("com/github/catvod/spider/PlainSpider.java" to plainSpiderSrc),
        )
        val loader = loaderFor(jar)
        // 没有 Init 类的 jar：initJarRuntime 静默跳过，蜘蛛照旧能跑。
        SpiderJarLoader.initJarRuntime(loader, null)
        val spider = SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.PlainSpider", "csp_PlainSpider")
        assertEquals("{\"class\":[]}", SpiderJarLoader.guardSpiderCall { spider.homeContent(true) })
    }

    @Test
    fun noInitMethod_stillWorks() {
        val initNoMethodSrc = """
            package com.github.catvod.spider;
            public class Init {
                public static Object context() { return null; }
            }
        """.trimIndent()
        val jar = buildTestJar(
            "PlainSpider",
            mapOf(
                "com/github/catvod/spider/PlainSpider.java" to plainSpiderSrc,
                "com/github/catvod/spider/Init.java" to initNoMethodSrc,
            ),
            extraClasses = listOf("com/github/catvod/spider/Init.class"),
        )
        val loader = loaderFor(jar)
        // 有 Init 类、没有 init 方法：initJarRuntime 静默跳过，蜘蛛照旧能跑。
        SpiderJarLoader.initJarRuntime(loader, android.content.ContextWrapper(null))
        val spider = SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.PlainSpider", "csp_PlainSpider")
        assertEquals("{\"class\":[]}", SpiderJarLoader.guardSpiderCall { spider.homeContent(true) })
    }

    @Test
    fun initThrows_reportsRootCause() {
        val throwingInitSrc = """
            package com.github.catvod.spider;
            import android.content.Context;
            public class Init {
                public static void init(Context app) { throw new IllegalStateException("init boom"); }
            }
        """.trimIndent()
        val jar = buildTestJar(
            "PlainSpider",
            mapOf(
                "com/github/catvod/spider/PlainSpider.java" to plainSpiderSrc,
                "com/github/catvod/spider/Init.java" to throwingInitSrc,
            ),
            extraClasses = listOf("com/github/catvod/spider/Init.class"),
        )
        val loader = loaderFor(jar)
        try {
            SpiderJarLoader.initJarRuntime(loader, android.content.ContextWrapper(null))
            fail("Init.init 里抛错应报 InitFailed")
        } catch (e: SpiderLoadException) {
            val status = e.status as? SpiderJarLoader.JarStatus.InitFailed
                ?: error("应为 InitFailed，实际是 ${e.status}")
            assertTrue("应说明是 jar 初始化失败，实际：${status.reason}", status.reason.contains("jar 初始化失败"))
            assertTrue("报错应点名根因，实际：${status.reason}", status.reason.contains("IllegalStateException"))
            assertTrue("报错应保留根因信息，实际：${status.reason}", status.reason.contains("init boom"))
            // v1.0.59：同 instantiateWithoutInit_failsWithRootCause，“不只剩壳”只查可读首行。
            assertTrue("报错不应只剩反射壳，实际：${status.reason}", !status.reason.substringBefore("--- 诊断 ---").contains("InvocationTargetException"))
        }
    }

    @Test
    fun statusText_missingDependency_isReadable() {
        val text = SpiderJarLoader.statusText(
            SpiderJarLoader.JarStatus.MissingDependency("jar 需要类 X，但 App 里没有这个类"),
        )
        assertTrue(text.contains("缺依赖"))
        assertTrue(text.contains("X"))
    }
}
