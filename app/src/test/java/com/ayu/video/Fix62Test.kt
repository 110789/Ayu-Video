package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.62 固定回归测试（纯 JVM）：
 * pybridge.py 的 load() 接受裸 class Spider（鸭子类型），init/destroy
 * 缺失时跳过，getDependence 非空走多文件加载（v1.0.72 起支持，不再报
 * “多文件蜘蛛暂不支持”）；原 TypeError 文案不变；版本号钉死 1.0.62/vc63。
 * Python 行为本身由构建机系统 Python 冒烟（/tmp/pybridge_smoke62.py，
 * 30 项）验——JVM 测不到 Chaquopy，这里的断言只锁住源码约定。
 * 工作目录可能是 app/ 也可能是工程根目录，文件查找双候选（Fix61Test 同款）。
 */
class Fix62Test {

    private fun readFile(vararg candidates: String): String {
        val f = candidates.map { File(it) }.firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到文件（工作目录=${File(".").absolutePath}）：${candidates.joinToString()}")
        return f.readText()
    }

    private fun bridge(): String =
        readFile("src/main/python/pybridge.py", "app/src/main/python/pybridge.py")

    @Test
    fun pybridge_load_duckTyping_priority() {
        val b = bridge()
        // (a) BaseSpider 子类优先。
        assertTrue(b.contains("issubclass(obj, BaseSpider)"))
        // (b) 字面名 Spider，不论继承。
        assertTrue(b.contains("namespace.get(\"Spider\")"))
        assertTrue(b.contains("candidate is not BaseSpider"))
        // (c) 定义顺序里第一个带蜘蛛方法的类。
        assertTrue(b.contains("getattr(obj, \"homeContent\", None)"))
        assertTrue(b.contains("getattr(obj, \"categoryContent\", None)"))
        // 三种都找不到才报原来的 TypeError，文案不变。
        assertTrue(b.contains("raise TypeError(\"Python source must export a Spider subclass\")"))
    }

    // v1.0.72：多文件蜘蛛已支持——旧的“非空依赖即抛”分支取消，load()
    // 走 _PyModuleRuntime（见 Fix72PyTest）；本断言随之改成“已支持”。
    @Test
    fun pybridge_load_multiFileSpiderSupported() {
        val b = bridge()
        assertTrue(b.contains("class _PyModuleRuntime"))
        assertFalse(b.contains("多文件蜘蛛暂不支持"))
    }

    @Test
    fun pybridge_initDestroy_missingIsNoop() {
        val b = bridge()
        // init/destroy 不存在时跳过，不直接调方法名。
        assertTrue(b.contains("getattr(spider, \"init\", None)"))
        assertTrue(b.contains("getattr(spider, \"destroy\", None)"))
        assertTrue(b.contains("if callable(init):"))
        assertTrue(b.contains("if callable(destroy):"))
    }

    // 注：本文件 v1.0.62 时曾钉版本号（version_1_0_62），v1.0.63 起版
    // 本钉子只留最新版 Fix64Test 一处，旧钉已删——否则每次升版旧钉必炸。
}
