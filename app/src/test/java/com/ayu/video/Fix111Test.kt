package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Fix111Test {
    @Test fun verifyErrorConcise() {
        val e = VerifyError("Verifier rejected class com.github.catvod.spider.Init: long detail")
        val text = SpiderJarLoader.describeLinkageError(e)
        assertTrue(text.contains("类校验失败"))
        assertFalse(text.contains("Verifier rejected"))
        assertEquals(text, SpiderJarLoader.diag("Init.init", text, e))
    }

    @Test fun initVerifyErrorDoesNotBlock() {
        val loader = object : ClassLoader() {
            override fun loadClass(name: String): Class<*> = throw VerifyError("bad Init")
        }
        // 不抛即通过：Init 校验失败跳过 init，蜘蛛加载继续
        SpiderJarLoader.initJarRuntime(loader, null)
    }

    @Test fun deleteButtonLayoutNotSqueezed() {
        val src = File("src/main/java/com/ayu/video/SettingsScreens.kt").readText()
        assertTrue(src.contains("wrapContentWidth()"))
        assertTrue(src.contains("通/"))
    }
}
