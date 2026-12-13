package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v1.0.12 性能（线路加载快）：解析结果缓存——解析过的地址 5 分钟内
 * 不再重走解析链。只测缓存本身的存取（不发网络）：命中返回可播地址、
 * 未命中返回 null、同一地址后写覆盖先写。
 */
class ResolveCacheTest {
    @Test
    fun putAndGetHit() {
        val raw = "https://example.com/play/abc"
        assertNull(MacCms.resolveCacheGet(raw))
        MacCms.resolveCachePut(raw, MacCms.ResolvedPlay("https://cdn.example.com/abc.m3u8", "", "测试"))
        val hit = MacCms.resolveCacheGet(raw)
        assertEquals("https://cdn.example.com/abc.m3u8", hit?.url)
        assertEquals("", hit?.referer)
    }

    @Test
    fun overwriteKeepsLatest() {
        val raw = "https://example.com/play/xyz"
        MacCms.resolveCachePut(raw, MacCms.ResolvedPlay("https://cdn.example.com/old.m3u8"))
        MacCms.resolveCachePut(raw, MacCms.ResolvedPlay("https://cdn.example.com/new.m3u8", "https://ref.example.com/"))
        val hit = MacCms.resolveCacheGet(raw)
        assertTrue(hit?.url?.contains("127.0.0.1") == true)
        assertEquals("https://ref.example.com/", hit?.referer)
    }

    @Test
    fun missReturnsNull() {
        assertNull(MacCms.resolveCacheGet("https://example.com/play/never-cached"))
    }
}
