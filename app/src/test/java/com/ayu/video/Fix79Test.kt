package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.79：七项修复的纯函数单测。
 * 只测纯函数：LocalProxy.isProxyUrlShape、isPlayableUrl（纯路径）、
 * MacCms.decodeHtmlEntities、fongMiThemeColorTrail。
 * isPlayableUrl 的正常 https 正向路径在 JVM 单测里走 android.net.Uri
 * （桩方法会抛 Stub 异常被 catch 成 false），不在这里测——真机上
 * Uri.parse 正常工作；这里只测不依赖 Uri 的纯路径。
 */
class Fix79Test {

    // ---------- Item 1：LocalProxy.isProxyUrlShape ----------

    @Test
    fun proxyShape_valid_accepted() {
        assertTrue(LocalProxy.isProxyUrlShape("http://127.0.0.1:45678/s/0123456789abcdef"))
        assertTrue(LocalProxy.isProxyUrlShape("http://127.0.0.1:1/s/abcdef0123456789"))
    }

    @Test
    fun proxyShape_wrongHost_rejected() {
        assertFalse(LocalProxy.isProxyUrlShape("http://localhost:45678/s/0123456789abcdef"))
        assertFalse(LocalProxy.isProxyUrlShape("http://192.168.1.1:45678/s/0123456789abcdef"))
        assertFalse(LocalProxy.isProxyUrlShape("http://10.0.0.1/s/0123456789abcdef"))
    }

    @Test
    fun proxyShape_wrongPath_rejected() {
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:45678/x/0123456789abcdef"))
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:45678/s/0123456789abcde"))
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:45678/s/0123456789abcdef0"))
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:45678/s/0123456789abcdeg"))
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:45678/s/0123456789abcdef/extra"))
    }

    @Test
    fun proxyShape_queryOrGarbage_rejected() {
        assertFalse(LocalProxy.isProxyUrlShape("http://127.0.0.1:45678/s/0123456789abcdef?x=1"))
        assertFalse(LocalProxy.isProxyUrlShape("not a url"))
        assertFalse(LocalProxy.isProxyUrlShape(""))
        assertFalse(LocalProxy.isProxyUrlShape("   "))
    }

    // ---------- Item 1：isPlayableUrl（纯路径） ----------

    @Test
    fun playableUrl_proxyUrl_acceptedForVod() {
        // v1.0.79 根因：解析成功的 HLS（带验证头时 wrapForPlayer 改写成
        // 本机代理地址）以前被 validRemoteUrl 当内网地址拒掉，点播放后
        // 直接报“该集没有可播放地址”。
        assertTrue(isPlayableUrl("http://127.0.0.1:45678/s/0123456789abcdef", isLive = false))
        assertTrue(isPlayableUrl("http://127.0.0.1:45678/s/0123456789abcdef", isLive = true))
    }

    @Test
    fun playableUrl_otherLoopback_stillRejectedForVod() {
        assertFalse(isPlayableUrl("http://127.0.0.1:8080/video.m3u8", isLive = false))
        assertFalse(isPlayableUrl("http://127.0.0.1/video.m3u8", isLive = false))
    }

    @Test
    fun playableUrl_emptyOrWhitespace_rejected() {
        assertFalse(isPlayableUrl("", isLive = false))
        assertFalse(isPlayableUrl("   ", isLive = false))
        // 内部空格才判 false（首尾空格会被 trim 掉，变成合法代理地址）。
        assertFalse(isPlayableUrl("http://127.0.0.1:45678/s/0123 456789abcdef", isLive = false))
    }

    @Test
    fun playableUrl_rtmpLive_accepted() {
        assertTrue(isPlayableUrl("rtmp://example.com/live/stream", isLive = true))
    }

    // ---------- Item 4：decodeHtmlEntities ----------

    @Test
    fun decodeHtmlEntities_named() {
        assertEquals(" 大漠之上", MacCms.decodeHtmlEntities("&nbsp;大漠之上"))
        assertEquals("A&B", MacCms.decodeHtmlEntities("A&amp;B"))
        assertEquals("<tag>", MacCms.decodeHtmlEntities("&lt;tag&gt;"))
        assertEquals("\"hi\"", MacCms.decodeHtmlEntities("&quot;hi&quot;"))
        assertEquals("'x'", MacCms.decodeHtmlEntities("&apos;x&apos;"))
        assertEquals("a b", MacCms.decodeHtmlEntities("a&nbsp;b"))
    }

    @Test
    fun decodeHtmlEntities_numeric() {
        assertEquals(" X", MacCms.decodeHtmlEntities("&#160;X"))
        assertEquals(" X", MacCms.decodeHtmlEntities("&#xA0;X"))
        assertEquals(" X", MacCms.decodeHtmlEntities("&#xa0;X"))
        assertEquals("'X", MacCms.decodeHtmlEntities("&#39;X"))
        assertEquals("A", MacCms.decodeHtmlEntities("&#65;"))
    }

    @Test
    fun decodeHtmlEntities_noDoubleDecode() {
        // 单次替换：源站写的 "&amp;nbsp;" 意思是字面 "&nbsp;"，只解一层。
        assertEquals("&nbsp;", MacCms.decodeHtmlEntities("&amp;nbsp;"))
        assertEquals("&lt;", MacCms.decodeHtmlEntities("&amp;lt;"))
    }

    @Test
    fun decodeHtmlEntities_unknownOrPlain_unchanged() {
        assertEquals("&unknown;X", MacCms.decodeHtmlEntities("&unknown;X"))
        assertEquals("plain text", MacCms.decodeHtmlEntities("plain text"))
        assertEquals("", MacCms.decodeHtmlEntities(""))
        assertEquals("no amp here", MacCms.decodeHtmlEntities("no amp here"))
        // 非法数字实体原样保留，不抛错。
        assertEquals("&#xZZ;", MacCms.decodeHtmlEntities("&#xZZ;"))
        assertEquals("&#;", MacCms.decodeHtmlEntities("&#;"))
    }

    // ---------- Item 3：fongMiThemeColorTrail ----------

    @Test
    fun themeColorTrail_chinese() {
        assertEquals("跟随系统", fongMiThemeColorTrail(ThemeMode.SYSTEM))
        assertEquals("浅色", fongMiThemeColorTrail(ThemeMode.LIGHT))
        assertEquals("深色", fongMiThemeColorTrail(ThemeMode.DARK))
    }
}
