package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.18：视频源改名——MacCMS 视频 id 里嵌源名的重写 + 详情页线路名回退，
 * 都是纯函数，跑 JVM 单测。Repo.renameSource 本身要 SharedPreferences，
 * 不进 JVM 单测（真机上走列表“改名”验证）。
 */
class SourceRenameTest {

    @Test
    fun renameMacVideoId_rewritesPrefixOnly() {
        assertEquals(
            "mac:新名字:abc123",
            renameMacVideoId("mac:旧名字:abc123", "旧名字", "新名字"),
        )
    }

    @Test
    fun renameMacVideoId_keepsColonsInVodId() {
        assertEquals(
            "mac:新名字:a:b:c",
            renameMacVideoId("mac:旧名字:a:b:c", "旧名字", "新名字"),
        )
    }

    @Test
    fun renameMacVideoId_otherSourceUntouched() {
        assertEquals(
            "mac:别的源:abc123",
            renameMacVideoId("mac:别的源:abc123", "旧名字", "新名字"),
        )
    }

    @Test
    fun renameMacVideoId_nonMacUntouched() {
        assertEquals(
            "spider:abc:xyz",
            renameMacVideoId("spider:abc:xyz", "旧名字", "新名字"),
        )
        assertEquals("v01", renameMacVideoId("v01", "旧名字", "新名字"))
    }

    @Test
    fun displayLineName_prefersApiFrom() {
        assertEquals("线路A", displayLineName("线路A", 0, "源名"))
        assertEquals("线路A", displayLineName("线路A", 2, ""))
    }

    @Test
    fun displayLineName_fallsBackToSourceName() {
        assertEquals("源名", displayLineName("", 0, "源名"))
        assertEquals("源名", displayLineName("  ", 1, "源名"))
    }

    @Test
    fun displayLineName_fallsBackToLineNumber() {
        assertEquals("线路1", displayLineName("", 0, ""))
        assertEquals("线路3", displayLineName("", 2, ""))
    }
}
