package com.ayu.video

import android.content.Context
import com.github.catvod.net.Net
import com.github.catvod.utils.Local
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.InputStream

/**
 * v1.0.61：Python 蜘蛛开关门控测试（纯 JVM，不用真解释器）。
 * 覆盖：① AppSettings 开关往返（默认开）、② PyGate 纯函数（关时点名
 * 设置项、开时放行）、③ 开关关时 spiderFor 拦下 py 站且解释器一次都没
 * 启动（FakePyEngine 计数作证）、④ 开关开时门控放行（JVM 无 Context，
 * 拦在 NotConfigured 即证明门已开；真机整链仍待 PJZ110 验）、⑤ 开关开时
 * PySpider 经 Fake 引擎正常委托（分类/详情/搜索/播放/直播/代理全链路）、
 * ⑥ 方法失败包成 PySpiderException（步骤名 + 诊断链）。
 */
class PyGateTest {

    /** 不碰真解释器的假引擎：记启动次数，各方法回固定值。 */
    private class FakePyEngine : PyEngine {
        var startCount = 0
        var destroyCount = 0
        var failMethod: String? = null
        var failError: Throwable = RuntimeException("fake boom")
        var lastNetErrorText = ""
        val handle = Any()

        override fun ensureStarted(context: Context) {
            startCount++
        }

        override fun isStarted(): Boolean = startCount > 0

        override fun load(source: String, siteKey: String, proxyBaseUrl: String): Any = handle

        override fun bindNet(handle: Any, javaNet: Net, javaLocal: Local) {
        }

        override fun initSpider(handle: Any, extend: String) {
        }

        override fun invokeJson(handle: Any, method: String, argsJson: String): String {
            if (method == failMethod) throw failError
            return when (method) {
                "homeContent" -> """{"class":[{"type_id":"1","type_name":"电影"}]}"""
                "categoryContent" -> """{"page":1,"pagecount":1,"list":[{"vod_id":"a","vod_name":"A"}]}"""
                "detailContent" -> """{"list":[{"vod_id":"a","vod_name":"A"}]}"""
                "searchContent" -> """{"list":[{"vod_id":"a","vod_name":"A"}]}"""
                "playerContent" -> """{"parse":0,"url":"http://x/a.mp4"}"""
                "action" -> """{"ok":true}"""
                else -> throw IllegalArgumentException("unexpected method $method")
            }
        }

        override fun invokeBool(handle: Any, method: String, argsJson: String): Boolean {
            if (method == failMethod) throw failError
            return when (method) {
                "isVideoFormat" -> true
                "manualVideoCheck" -> false
                else -> throw IllegalArgumentException("unexpected method $method")
            }
        }

        override fun invokeStr(handle: Any, method: String, argsJson: String): String {
            if (method == failMethod) throw failError
            return when (method) {
                "liveContent" -> "http://x/live"
                else -> throw IllegalArgumentException("unexpected method $method")
            }
        }

        override fun invokeProxy(handle: Any, paramsJson: String): List<Any?> {
            if ("proxy" == failMethod) throw failError
            return listOf(200, "text/plain", "hello", mapOf("X-A" to "b"))
        }

        override fun destroy(handle: Any) {
            destroyCount++
        }

        override fun lastNetError(handle: Any): String = lastNetErrorText
    }

    private lateinit var fake: FakePyEngine

    @Before
    fun setUp() {
        fake = FakePyEngine()
        PySpiderCache.engine = fake
    }

    @After
    fun tearDown() {
        PySpiderCache.engine = ChaquopyPyEngine
        // 别把开关状态留给别的测试：默认开。
        runCatching { AppSettings.setPyEnabled(true) }
    }

    @Test
    fun pySwitch_roundTrip() {
        AppSettings.setPyEnabled(true)
        assertTrue(AppSettings.pyEnabled.value)
        AppSettings.setPyEnabled(false)
        assertFalse(AppSettings.pyEnabled.value)
        AppSettings.setPyEnabled(true)
        assertTrue(AppSettings.pyEnabled.value)
    }

    @Test
    fun pyGate_pureFunction() {
        val blocked = PyGate.disabledStatus(false)
        assertTrue("开关关时应拦下", blocked is SpiderJarLoader.JarStatus.UnsupportedEngine)
        val reason = (blocked as SpiderJarLoader.JarStatus.UnsupportedEngine).reason
        assertTrue("拦下时要点名 Python 蜘蛛，实际：$reason", reason.contains("Python 蜘蛛"))
        assertTrue("拦下时要点名设置项，实际：$reason", reason.contains("我的 → 扩展"))
        assertNull("开关开时应放行", PyGate.disabledStatus(true))
    }

    @Test
    fun spiderFor_blockedWhenPyDisabled_interpreterNeverStarts() = runBlocking {
        AppSettings.setPyEnabled(false)
        val src = VideoSource("本地py", "py_demo", "爬虫", emptyList(), key = "py_demo")
        try {
            Repo.spiderFor(src)
            fail("Python 蜘蛛关着时 py 站应被拦下")
        } catch (e: SpiderLoadException) {
            val st = e.status as? SpiderJarLoader.JarStatus.UnsupportedEngine
                ?: error("应为 UnsupportedEngine，实际是 ${e.status}")
            assertTrue("拦下时要点名设置项，实际：${st.reason}", st.reason.contains("我的 → 扩展"))
        }
        assertEquals("开关关时解释器一次都不能启动", 0, fake.startCount)
    }

    @Test
    fun spiderFor_gatePassesWhenPyEnabled() = runBlocking {
        AppSettings.setPyEnabled(true)
        val src = VideoSource("本地py", "py_demo", "爬虫", emptyList(), key = "py_demo")
        try {
            Repo.spiderFor(src)
            fail("JVM 测试里没有 Android Context，py 站应在门控之后因缺 Context 失败")
        } catch (e: SpiderLoadException) {
            // 门已开：不再是“需开启 Python 蜘蛛”的拦路，而是缺 Context（NotConfigured）。
            assertTrue(
                "开关开时门控应放行、不再报未开启，实际是 ${e.status}",
                e.status is SpiderJarLoader.JarStatus.NotConfigured,
            )
        }
        assertEquals("门控放行也不应启动解释器（缺 Context，还没到加载）", 0, fake.startCount)
    }

    @Test
    fun pySpider_delegatesToEngine_whenEnabled() {
        AppSettings.setPyEnabled(true)
        val spider = PySpider("py_demo", "", "", fake)
        spider.attachForTest(fake.handle)
        val home = org.json.JSONObject(spider.homeContent(true))
        assertEquals("电影", home.getJSONArray("class").getJSONObject(0).optString("type_name"))
        val page = org.json.JSONObject(spider.categoryContent("1", "1", true, HashMap()))
        assertEquals("A", page.getJSONArray("list").getJSONObject(0).optString("vod_name"))
        val detail = org.json.JSONObject(spider.detailContent(listOf("a"))).getJSONArray("list").getJSONObject(0)
        assertEquals("a", detail.optString("vod_id"))
        val search = org.json.JSONObject(spider.searchContent("key", false, "1")).getJSONArray("list").getJSONObject(0)
        assertEquals("a", search.optString("vod_id"))
        val play = org.json.JSONObject(spider.playerContent("线", "a", emptyList()))
        assertEquals("http://x/a.mp4", play.optString("url"))
        assertEquals("http://x/live", spider.liveContent("http://x/live"))
        assertTrue(spider.isVideoFormat("http://x/a.mp4"))
        assertFalse(spider.manualVideoCheck())
        val action = org.json.JSONObject(spider.action("ping"))
        assertTrue(action.optBoolean("ok"))
        val proxy = spider.proxy(mapOf("do" to "py"))
        assertEquals(4, proxy.size)
        assertEquals(200, proxy[0])
        assertEquals("text/plain", proxy[1])
        assertEquals("hello", (proxy[2] as InputStream).readBytes().toString(Charsets.UTF_8))
        assertEquals(mapOf("X-A" to "b"), proxy[3])
        spider.close()
        assertEquals("close 应调引擎 destroy", 1, fake.destroyCount)
    }

    @Test
    fun pySpider_methodError_carriesStepName() {
        val spider = PySpider("py_demo", "", "", fake)
        spider.attachForTest(fake.handle)
        fake.failMethod = "categoryContent"
        try {
            spider.categoryContent("1", "1", true, HashMap())
            fail("引擎抛错时应包成 PySpiderException")
        } catch (e: PySpiderException) {
            assertEquals("py.categoryContent", e.step)
            assertTrue("文案要含原始错误，实际：${e.message}", e.message?.contains("fake boom") == true)
            assertTrue("文案要含 v1.0.59 诊断链，实际：${e.message}", e.message?.contains("--- 诊断 ---") == true)
        }
    }

    @Test
    fun pySpider_methodError_appendsLastNetError_whenPresent() {
        val spider = PySpider("py_demo", "", "", fake)
        spider.attachForTest(fake.handle)
        fake.failMethod = "categoryContent"
        fake.lastNetErrorText = "net.req http://x/a 失败：ConnectException: refused"
        try {
            spider.categoryContent("1", "1", true, HashMap())
            fail("引擎抛错时应包成 PySpiderException")
        } catch (e: PySpiderException) {
            assertTrue("有网络失败记录时文案要带网络段，实际：${e.message}", e.message?.contains("--- 网络 ---") == true)
            assertTrue("网络段要含原始失败，实际：${e.message}", e.message?.contains("net.req http://x/a 失败") == true)
            // 首行可读文案不动：第一行仍是原始错误。
            assertTrue("首行仍是原始错误，实际：${e.message}", e.message?.lines()?.firstOrNull()?.contains("fake boom") == true)
        }
    }

    @Test
    fun pySpider_methodError_noNetSection_whenNoNetError() {
        val spider = PySpider("py_demo", "", "", fake)
        spider.attachForTest(fake.handle)
        fake.failMethod = "categoryContent"
        fake.lastNetErrorText = ""
        try {
            spider.categoryContent("1", "1", true, HashMap())
            fail("引擎抛错时应包成 PySpiderException")
        } catch (e: PySpiderException) {
            assertTrue("无网络失败记录时不应有网络段，实际：${e.message}", e.message?.contains("--- 网络 ---") == false)
        }
    }
}
