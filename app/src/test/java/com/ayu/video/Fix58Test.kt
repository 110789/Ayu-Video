package com.ayu.video

import com.fongmi.quickjs.WasmRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.0.58：describeLinkageError 解析 bug + WasmRuntime 最小兼容桩。
 *
 * 背景：用户在 v1.0.57 真机上测 Demo 站，报错 “jar 需要类 Failed”——"Failed"
 * 根本不是类名，是安卓 NoClassDefFoundError 的 message
 * "Failed resolution of: L<类名>;" 被旧解析截了第一个词（同型旧例：
 * "Could not initialize …" 被报成 "jar 需要类 Could"）。
 */
class Fix58Test {

    // ---------- describeLinkageError：安卓 "Failed resolution of:" 格式 ----------

    @Test
    fun failedResolution_reportsRealClassName_notFailed() {
        val text = SpiderJarLoader.describeLinkageError(
            NoClassDefFoundError("Failed resolution of: Lcom/fongmi/quickjs/WasmRuntime;"),
        )
        assertTrue("应报出真类名，实际：$text", text.contains("com.fongmi.quickjs.WasmRuntime"))
        assertTrue("应写明没有这个类，实际：$text", text.contains("没有这个类"))
        assertFalse("绝不能再把 Failed 当成类名，实际：$text", text.contains("需要类 Failed"))
    }

    @Test
    fun failedResolution_innerClassAndMergePackage() {
        val inner = SpiderJarLoader.describeLinkageError(
            NoClassDefFoundError("Failed resolution of: Lcom/fongmi/quickjs/WasmRuntime\$Instance;"),
        )
        assertTrue("内部类应报全名，实际：$inner", inner.contains("com.fongmi.quickjs.WasmRuntime\$Instance"))

        val merge = SpiderJarLoader.describeLinkageError(
            NoClassDefFoundError("Failed resolution of: Lmerge/aQ/X;"),
        )
        assertTrue("merge 包类名应转点形态，实际：$merge", merge.contains("merge.aQ.X"))
    }

    @Test
    fun couldNotInitializeClass_reportsClassName() {
        val text = SpiderJarLoader.describeLinkageError(
            NoClassDefFoundError("Could not initialize class com.github.catvod.utils.Js"),
        )
        assertTrue("应报出真类名，实际：$text", text.contains("com.github.catvod.utils.Js"))
        assertFalse("绝不能再把 Could 当成类名，实际：$text", text.contains("需要类 Could"))
    }

    @Test
    fun bareSlashClassName_stillWorks() {
        val text = SpiderJarLoader.describeLinkageError(
            NoClassDefFoundError("com/github/catvod/utils/Js"),
        )
        assertTrue("JVM 裸类名应转点形态，实际：$text", text.contains("com.github.catvod.utils.Js"))
        assertTrue(text.contains("没有这个类"))
    }

    @Test
    fun emptyMessage_reportsMissingWithoutFakeName() {
        val text = SpiderJarLoader.describeLinkageError(NoClassDefFoundError(""))
        assertTrue("空 message 应报缺失，实际：$text", text.contains("类缺失"))
        assertFalse(text.contains("需要类 "))
    }

    @Test
    fun nonClassMessage_reportsFullRawText() {
        val raw = "Could not initialize the QuickJS runtime"
        val text = SpiderJarLoader.describeLinkageError(NoClassDefFoundError(raw))
        assertTrue("非类名格式应报完整原文，实际：$text", text.contains(raw))
        assertFalse("绝不能截词冒充类名，实际：$text", text.contains("需要类 Could"))
    }

    // ---------- describeLinkageError：NoSuchMethodError ----------

    @Test
    fun noSuchMethod_androidFormat() {
        val text = SpiderJarLoader.describeLinkageError(
            NoSuchMethodError(
                "No virtual method connect(Ljava/lang/String;)Ljava/lang/String; " +
                    "in class Lcom/github/catvod/net/Net; or its super classes",
            ),
        )
        assertTrue("应点名类与方法，实际：$text", text.contains("com.github.catvod.net.Net.connect()"))
        assertFalse("类名尾巴不应带 ';'，实际：$text", text.contains("Net;.connect"))
    }

    @Test
    fun noSuchMethod_jvmFormat() {
        val text = SpiderJarLoader.describeLinkageError(
            NoSuchMethodError("com.github.catvod.utils.Util.nonExistentMethod()Ljava/lang/String;"),
        )
        assertTrue("应点名方法，实际：$text", text.contains("nonExistentMethod"))
        assertTrue("应点名类，实际：$text", text.contains("com.github.catvod.utils.Util"))
    }

    @Test
    fun noSuchMethod_unparsable_reportsRaw() {
        val raw = "method not found somehow"
        val text = SpiderJarLoader.describeLinkageError(NoSuchMethodError(raw))
        assertTrue("解析不出时应报原文，实际：$text", text.contains(raw))
    }

    // ---------- WasmRuntime 桩：签名与反汇编钉死的一致 ----------

    @Test
    fun wasmRuntime_signaturesMatchDemoCalls() {
        // Demo.action 反汇编里调的方法（/tmp/cscheck/dump.txt，行 6065-6126）：
        // <init>()V、compile([B)Module、instantiate(Module)Instance、
        // Instance.call(String, Object[])Object[]、三处 close()V。
        val runtimeClass = Class.forName("com.fongmi.quickjs.WasmRuntime")
        val moduleClass = Class.forName("com.fongmi.quickjs.WasmRuntime\$Module")
        val instanceClass = Class.forName("com.fongmi.quickjs.WasmRuntime\$Instance")

        val compile = runtimeClass.getMethod("compile", ByteArray::class.java)
        assertEquals(moduleClass, compile.returnType)
        val instantiate = runtimeClass.getMethod("instantiate", moduleClass)
        assertEquals(instanceClass, instantiate.returnType)
        runtimeClass.getMethod("close")
        moduleClass.getMethod("close")
        val call = instanceClass.getMethod("call", String::class.java, Array<Any>::class.java)
        assertEquals(Array<Any>::class.java, call.returnType)
        instanceClass.getMethod("close")
    }

    @Test
    fun wasmRuntime_compileAndInstantiate_failHonestly() {
        val runtime = WasmRuntime()
        try {
            runtime.compile(ByteArray(0))
            fail("compile 应诚实报不支持 WASM，不应伪造成功")
        } catch (e: UnsupportedOperationException) {
            assertTrue(e.message!!.contains("WASM"))
        }
        try {
            runtime.instantiate(WasmRuntime.Module())
            fail("instantiate 应诚实报不支持 WASM，不应伪造成功")
        } catch (e: UnsupportedOperationException) {
            assertTrue(e.message!!.contains("WASM"))
        }
        try {
            WasmRuntime.Instance().call("add", arrayOf<Any>(20, 22))
            fail("call 应诚实报不支持 WASM，不应伪造成功")
        } catch (e: UnsupportedOperationException) {
            assertTrue(e.message!!.contains("WASM"))
        }
    }

    @Test
    fun wasmRuntime_closeIsNoop() {
        WasmRuntime().close()
        WasmRuntime.Module().close()
        WasmRuntime.Instance().close()
    }
}
