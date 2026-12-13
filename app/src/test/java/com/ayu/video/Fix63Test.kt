package com.ayu.video

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.63 固定回归测试（纯 JVM）：
 * ① base/spider.py 补 getProxyUrl（两种写法都认）；② pybridge.load() 给
 * 裸类补挂基类 helper；③ PyNetAdapter 记最近一次网络失败，Kotlin 侧
 * callPy/py.init 失败时把网络段追加进诊断（首行不动）。
 * Python 行为本身由构建机系统 Python 冒烟（/tmp/pybridge_smoke63.py）
 * 验——JVM 测不到 Chaquopy，这里的断言只锁住源码约定。
 * 工作目录可能是 app/ 也可能是工程根目录，文件查找双候选（Fix62Test 同款）。
 */
class Fix63Test {

    private fun readFile(vararg candidates: String): String {
        val f = candidates.map { File(it) }.firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到文件（工作目录=${File(".").absolutePath}）：${candidates.joinToString()}")
        return f.readText()
    }

    private fun baseSpider(): String =
        readFile("src/main/python/base/spider.py", "app/src/main/python/base/spider.py")

    private fun bridge(): String =
        readFile("src/main/python/pybridge.py", "app/src/main/python/pybridge.py")

    private fun pySpiderKt(): String =
        readFile("src/main/java/com/ayu/video/PySpider.kt", "app/src/main/java/com/ayu/video/PySpider.kt")

    @Test
    fun baseSpider_hasGetProxyUrl() {
        val b = baseSpider()
        assertTrue(b.contains("def getProxyUrl(self, url=None, local=True):"))
        // 无参返回代理根地址（含 do=py 与 siteKey，走 proxyUrl 同一条通路）。
        assertTrue(b.contains("\"do\": \"py\", \"siteKey\": self.siteKey"))
        // 传 URL 字符串时直接返回该地址走代理的完整地址。
        assertTrue(b.contains("\"&type=media&url=\""))
        // 未绑代理基地址时明确报错，不静默拼出坏地址。
        assertTrue(b.contains("Proxy base URL is not bound"))
    }

    @Test
    fun pybridge_attachesBaseHelpersToBareSpiders() {
        val b = bridge()
        assertTrue(b.contains("_attach_base_helpers(spider)"))
        assertTrue(b.contains("\"getProxyUrl\""))
        assertTrue(b.contains("\"proxyUrl\""))
        // 自带的同名方法不动：只有缺失时才挂。
        assertTrue(b.contains("if callable(getattr(spider, name, None)):"))
        assertTrue(b.contains("types.MethodType(getattr(BaseSpider, name), spider)"))
        // @staticmethod 的两个直接挂函数，不绑 self。
        assertTrue(b.contains("_BASE_STATICS"))
    }

    @Test
    fun pybridge_recordsLastNetError() {
        val b = bridge()
        assertTrue(b.contains("def last_net_error(spider):"))
        assertTrue(b.contains("_NET_ERRORS"))
        // req 的 Java 异常与 HTTP >= 400 都记，记完原样抛/原样回。
        assertTrue(b.contains("net.req %s 失败"))
        assertTrue(b.contains("net.req %s 返回 HTTP %s"))
        assertTrue(b.contains("net.json %s 失败"))
        assertTrue(b.contains("net.download %s 失败"))
        // session() 派生的适配器与原适配器共用同一条记录槽（_spider_id；
        // v1.0.72 审查：C 的 net.session 补了 _user_agent/_streams 两个
        // 参数，断言按现行 4 参形式写，槽位本身没变）。
        assertTrue(b.contains("PyNetAdapter(self._native.session(), self._spider_id, self._user_agent, self._streams)"))
    }

    @Test
    fun pySpiderKt_appendsNetErrorToDiag() {
        val k = pySpiderKt()
        assertTrue(k.contains("fun lastNetError(handle: Any): String"))
        assertTrue(k.contains("callAttr(\"last_net_error\", handle)"))
        assertTrue(k.contains("withNetError(handle, SpiderJarLoader.diag(step,"))
        assertTrue(k.contains("--- 网络 ---"))
        assertTrue(k.contains("上次网络失败："))
    }

    // 注：本文件 v1.0.63 时曾钉版本号（version_1_0_63），v1.0.64 起版
    // 本钉子只留最新版 Fix64Test 一处，旧钉已删——否则每次升版旧钉必炸。
}
