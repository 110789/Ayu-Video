package com.ayu.video

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * v1.0.30 直播拉取完整性（纯 JVM，本地 HttpServer，不碰真实站点）。
 * 覆盖：
 * ① 拉取汇总的总数（summarizeLiveFetch；v1052 part6 B-14：失败分组
 *    字段已删，失败原因只进 liveGroupErrors / 日志，不再进汇总）；
 * ② 重试合并去重（filterNewFetchedChannels：同地址同组去重、同地址
 *    不同组保留、保序）；
 * ③ 嗅探窗口 2KB → 8KB（fetchFirstBytes：首条频道行落在 2KB 外的
 *    列表头也能读到，不再误判成直链频道）。
 * v1.0.33：④ 已删——分组拉取失败进日志文件（CrashLog.appendLiveFetchError）
 *    只被“导出闪退记录”消费，导出功能移除后文件与用例一起删除；失败原因
 *    仍进 Logcat 与直播页失败行（见 Store.handleLiveJobResult）。
 * v1.0.31：播放前 302 解析（resolveRedirects）已删——Exo 的
 * OkHttpDataSource 自带跳转跟随，本文件的 302 相关用例与上下文已删。
 */
class LiveFetchCompleteTest {
    private lateinit var server: HttpServer
    private var port: Int = 0

    private fun respond(ex: HttpExchange, code: Int, body: ByteArray, contentType: String = "text/plain") {
        ex.responseHeaders.set("Content-Type", contentType)
        ex.sendResponseHeaders(code, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        // v1.0.31：慢源嗅探——7 秒才回包，旧 5 秒超时会当 UNKNOWN。
        server.createContext("/slow") { ex ->
            Thread.sleep(7000)
            respond(ex, 200, "FLV\u0001\u0005".toByteArray(Charsets.US_ASCII), "video/x-flv")
        }
        // 列表头很长：前 4KB 是 #EXTGRP/#EXTVLCOPT 行，首条频道行在 2KB 外。
        server.createContext("/longhead.txt") { ex ->
            val head = buildString {
                append("#EXTM3U\n")
                repeat(80) { append("#EXTGRP:这是一个很长的分组说明行，用来把列表头撑过 2KB 窗口\n") }
                append("#EXTINF:-1,CCTV-1\nhttps://example.com/cctv1.flv\n")
            }
            respond(ex, 200, head.toByteArray(Charsets.UTF_8))
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.stop(0)
    }

    private fun ch(name: String, url: String, group: String) =
        LivePlaylist.LiveChannel(name, url, group)

    @Test
    fun summarize_partialFailure_totals() {
        // 两组成功（5 个频道）：总数只计成功的。
        val s = Repo.summarizeLiveFetch(
            5,
            listOf("央视", "卫视"),
        )
        assertEquals(5, s.channelCount)
        assertEquals(2, s.groupCount)
    }

    @Test
    fun summarize_allOk_noFailedGroups() {
        val s = Repo.summarizeLiveFetch(10, listOf("央视", "卫视", "电影"))
        assertEquals(10, s.channelCount)
        assertEquals(3, s.groupCount)
    }

    @Test
    fun filterNew_dedupsSameUrlSameGroup() {
        val existing = listOf(ch("CCTV-1", "https://example.com/c1.flv", "央视"))
        val incoming = listOf(
            ch("CCTV-1", "https://example.com/c1.flv", "央视"),
            ch("CCTV-2", "https://example.com/c2.flv", "央视"),
        )
        val fresh = Repo.filterNewFetchedChannels(existing, incoming)
        assertEquals(listOf(ch("CCTV-2", "https://example.com/c2.flv", "央视")), fresh)
    }

    @Test
    fun filterNew_keepsSameUrlDifferentGroup() {
        // 同一地址在不同组里是两条频道（各组过滤用 group 区分），不去重。
        val existing = listOf(ch("电影", "https://example.com/m.flv", "央视"))
        val incoming = listOf(ch("电影", "https://example.com/m.flv", "卫视"))
        assertEquals(incoming, Repo.filterNewFetchedChannels(existing, incoming))
    }

    @Test
    fun filterNew_preservesOrder() {
        val fresh = Repo.filterNewFetchedChannels(
            emptyList(),
            listOf(
                ch("A", "https://example.com/a", "组"),
                ch("B", "https://example.com/b", "组"),
                ch("A", "https://example.com/a", "组"),
            ),
        )
        assertEquals(
            listOf(ch("A", "https://example.com/a", "组"), ch("B", "https://example.com/b", "组")),
            fresh,
        )
    }

    @Test
    fun fetchFirstBytes_slowSourceWithin15s() = runBlocking {
        // v1.0.31：嗅探从 5 秒放宽到 15 秒——7 秒才回包的慢源，旧 5 秒会
        // 超时当 UNKNOWN（列表源误判成直链），现在能读到头。
        val bytes = Repo.fetchFirstBytes("http://127.0.0.1:$port/slow")
        assertTrue(bytes != null && bytes.isNotEmpty())
        assertEquals('F'.code.toByte(), bytes!![0])
    }

    @Test
    fun fetchFirstBytes_wideWindowSeesLateChannelLine() = runBlocking {
        // 旧 2KB 窗口：前 2048 字节里没有频道行，列表会被误判成直链；
        // 新 8KB 窗口：首条频道行（在 ~4KB 处）能读到。
        val bytes = Repo.fetchFirstBytes("http://127.0.0.1:$port/longhead.txt")!!
        assertTrue("窗口应超过 2KB，实际 ${bytes.size}", bytes.size > 2048)
        // M3U 里标题行与地址行是两行（#EXTINF:-1,CCTV-1 / https://…），
        // 不能按 TXT 的“名,地址”同一行来断言；分别查标题与地址。
        val text = String(bytes, Charsets.UTF_8)
        assertTrue(text.contains("CCTV-1"))
        assertTrue(text.contains("https://example.com/cctv1.flv"))
        assertEquals(Repo.SniffKind.LIST, Repo.sniffLiveJob("http://127.0.0.1:$port/longhead.txt"))
    }

}
