package com.ayu.video

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.44 旧直播缓存清理（Repo.cleanupLegacyLiveCacheFiles）。
 * 覆盖：旧 hashCode 十进制名全删（含负数、0、Int 上下界）、新
 * stableHash16 名全留（含 16 位纯数字这种最容易被不限长正则误伤的）、
 * 其它文件（probe_cache.json、11 位数字名、非数字名）全留、目录不存在不抛。
 */
class Audit44StoreTest {

    @Test
    fun cleanupLegacyLiveCacheFiles_deletesOnlyOldNames() {
        val dir = Files.createTempDirectory("live-cleanup").toFile()
        try {
            // 旧名：32 位 Int 十进制（最多 10 位数字 + 可选负号），应全删。
            val oldNames = listOf("123.txt", "-123456.txt", "0.txt", "2147483647.txt", "-2147483648.txt")
            // 新名：固定 16 位 hex，应全留——尤其 16 位纯数字（不限长的
            // ^-?\d+\.txt$ 会误伤它）与全 0。
            val newNames = listOf(
                "abcdef0123456789.txt",
                "1234567890123456.txt",
                "0000000000000000.txt",
                "ffffffffffffffff.txt",
            )
            // 其它文件：全留。
            val otherNames = listOf(
                "probe_cache.json",
                "12345678901.txt", // 11 位数字：不可能是 32 位 Int，放过
                "abc.txt",
                "12a.txt",
                "123.txt.bak",
            )
            (oldNames + newNames + otherNames).forEach { File(dir, it).writeText("#EXTM3U\n") }
            val deleted = Repo.cleanupLegacyLiveCacheFiles(dir)
            assertEquals(oldNames.size, deleted)
            oldNames.forEach { assertFalse(File(dir, it).exists()) }
            (newNames + otherNames).forEach { assertTrue(File(dir, it).exists()) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cleanupLegacyLiveCacheFiles_missingDir_returnsZero() {
        val dir = Files.createTempDirectory("live-cleanup-missing").toFile().also { it.deleteRecursively() }
        assertEquals(0, Repo.cleanupLegacyLiveCacheFiles(dir))
    }
}
