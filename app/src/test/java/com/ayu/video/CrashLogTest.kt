package com.ayu.video

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.27 单元测试（纯 JVM）：崩溃现场记录 CrashLog。
 * 用临时目录当 filesDir，不碰 Android Context。
 */
class CrashLogTest {

    private fun tmpDir(): File =
        File(System.getProperty("java.io.tmpdir"), "crashlog-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun playMarkerRoundTrip() {
        val dir = tmpDir()
        assertNull(CrashLog.readPlayMarker(dir))
        CrashLog.markPlayStart(dir, "CCTV-1", "Ijk", "http://example.com/cctv1.flv")
        val m = CrashLog.readPlayMarker(dir)!!
        assertEquals("CCTV-1", m.title)
        assertEquals("Ijk", m.engine)
        assertEquals("http://example.com/cctv1.flv", m.url)
        assertTrue(m.atMs > 0)
        assertEquals("", m.lastError)
    }

    @Test
    fun playErrorKeepsMarkerFields() {
        val dir = tmpDir()
        CrashLog.markPlayStart(dir, "CCTV-1", "系统", "http://example.com/cctv1.m3u8")
        CrashLog.recordPlayError(dir, "CCTV-1", "系统", "http://example.com/cctv1.m3u8", "系统播放器失败 what=1 extra=0")
        val m = CrashLog.readPlayMarker(dir)!!
        assertEquals("CCTV-1", m.title)
        assertEquals("系统", m.engine)
        assertEquals("系统播放器失败 what=1 extra=0", m.lastError)
    }

    @Test
    fun cleanExitClearsMarker() {
        val dir = tmpDir()
        CrashLog.markPlayStart(dir, "CCTV-1", "Ijk", "http://example.com/cctv1.flv")
        CrashLog.markPlayCleanExit(dir)
        assertNull(CrashLog.readPlayMarker(dir))
    }

    @Test
    fun crashReportContainsStackAndPlayInfo() {
        val dir = tmpDir()
        CrashLog.markPlayStart(dir, "卫视", "Ijk", "http://example.com/ws.flv")
        val boom = IllegalArgumentException("Key \"http://x\" was already used")
        // 堆栈里要有本测试的调用点（stackTraceToString 含测试方法名）。
        CrashLog.writeCrashReport(dir, "main", boom, CrashLog.readPlayMarker(dir))
        val text = CrashLog.readLastCrash(dir)!!
        assertTrue(text.contains("IllegalArgumentException"))
        assertTrue(text.contains("was already used"))
        assertTrue(text.contains("CrashLogTest"))
        assertTrue(text.contains("卫视"))
        assertTrue(text.contains("Ijk"))
        assertTrue(text.contains("线程：main"))
    }

    @Test
    fun badMarkerFileReadsNull() {
        val dir = tmpDir()
        File(dir, "last_play.txt").writeText("not key=value lines at all\n@@@\n")
        assertNull(CrashLog.readPlayMarker(dir))
    }

    @Test
    fun clearCrashRemovesReport() {
        val dir = tmpDir()
        CrashLog.writeCrashReport(dir, "main", RuntimeException("boom"), null)
        assertTrue(CrashLog.readLastCrash(dir) != null)
        CrashLog.clearCrash(dir)
        assertNull(CrashLog.readLastCrash(dir))
        assertFalse(File(dir, "crash_last.txt").exists())
    }

    // ---------- v1.0.29：原生崩溃证据 ----------

}
