package com.ayu.video

import coil.network.HttpException
import java.io.File
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.29 海报回归测试（纯 JVM）：
 * - 海报地址规范化（bfzyapi 绝对 https 原样返回）；
 * - 失败原因写成人话（HTTP 状态码优先）；
 * - 失败记录只留最近 50 条，并进“导出闪退记录”。
 */
class PosterTest {

    private fun tmpDir(): File =
        File(System.getProperty("java.io.tmpdir"), "poster-${System.nanoTime()}").apply { mkdirs() }

    @Test
    fun normalizePicUrl_absoluteHttps_passthrough() {
        val url = "https://p.bfp261112.com/upload/vod/20261208-1/abc.jpg"
        assertEquals(url, normalizePicUrl(url))
    }

    @Test
    fun normalizePicUrl_absoluteWebp_passthrough() {
        val url = "https://p.bfp261112.com/upload/vod/20261006-1/abc.webp"
        assertEquals(url, normalizePicUrl(url))
    }

    @Test
    fun normalizePicUrl_protocolRelative_getsHttps() {
        assertEquals("https://p.example.com/a.jpg", normalizePicUrl("//p.example.com/a.jpg"))
    }

    @Test
    fun normalizePicUrl_space_encoded() {
        assertEquals("https://p.example.com/a%20b.jpg", normalizePicUrl("https://p.example.com/a b.jpg"))
    }

    @Test
    fun normalizePicUrl_dataUri_empty() {
        assertEquals("", normalizePicUrl("data:image/png;base64,xxx"))
    }

    @Test
    fun normalizePicUrl_relative_noBase_empty() {
        assertEquals("", normalizePicUrl("/upload/a.jpg"))
    }

    @Test
    fun normalizePicUrl_relative_withBase_resolved() {
        assertEquals(
            "https://app.bfzyapi.com/upload/a.jpg",
            normalizePicUrl("/upload/a.jpg", "https://app.bfzyapi.com/api.php/provide/vod/"),
        )
    }

    @Test
    fun posterErrorText_httpException_hasStatus() {
        val resp = Response.Builder()
            .request(Request.Builder().url("https://p.example.com/a.jpg").build())
            .protocol(Protocol.HTTP_1_1).code(403).message("Forbidden").build()
        assertEquals("HTTP 403", CrashLog.posterErrorText(HttpException(resp)))
    }

    @Test
    fun posterErrorText_generic_hasClassAndMessage() {
        val t = java.net.UnknownHostException("p.example.com")
        assertEquals("UnknownHostException: p.example.com", CrashLog.posterErrorText(t))
    }

    // ---------- v1.0.31：海报 Referer（防盗链 403） ----------

    @Test
    fun originOf_schemeHostAndPort() {
        assertEquals("https://api.example.com", originOf("https://api.example.com/api.php?a=1"))
        assertEquals("http://101.35.240.114:88", originOf("http://101.35.240.114:88/live.php?id=CCTV3"))
        assertEquals("", originOf("not a url"))
        assertEquals("", originOf(""))
    }

    @Test
    fun posterReferer_siteOriginWins() {
        // 有源站信息时用源站 origin（图床自己的 origin 反而会被拦）。
        assertEquals(
            "https://api.example.com",
            posterReferer("https://picmeta2025.sbs/pic.jpg", "https://api.example.com"),
        )
        // 没有源站信息时退回图自己的 origin。
        assertEquals(
            "https://avre06.com",
            posterReferer("https://avre06.com/pic.jpg", ""),
        )
        assertEquals("", posterReferer("", ""))
    }
}
