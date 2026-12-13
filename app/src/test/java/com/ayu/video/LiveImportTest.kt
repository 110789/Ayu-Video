package com.ayu.video

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * v1.0.23：直播源导入端到端（本地 HttpServer + Repo 真实导入管线）。
 * 覆盖：① 带 #genre# 的标准 TXT（iptv4.txt 形态）三种方式都能进直播页
 * （粘贴内容 / 选择本地文件 / 填网址）、② M3U 同样三种方式、
 * ③ 内容框粘贴单个网址自动按地址拉取（用户把网址贴错框的场景）、
 * ④ 导入结果说清频道数与分组、⑤ 垃圾内容与“文件里只有一个网址”的报错。
 */
class LiveImportTest {

    private lateinit var server: HttpServer
    private var port: Int = 0
    private var executor: java.util.concurrent.ExecutorService? = null

    private val txtList = """
        央视频道,#genre#
        CCTV1,https://example.com/cctv1.m3u8
        CCTV2,https://example.com/cctv2.m3u8
        卫视频道,#genre#
        湖南卫视,https://example.com/hunan.m3u8
        浙江卫视,https://example.com/zhejiang.m3u8
        电影频道,#genre#
        CCTV6,https://example.com/cctv6.m3u8
    """.trimIndent()

    private val m3uList = """
        #EXTM3U
        #EXTINF:-1 tvg-name="CCTV1" group-title="央视",CCTV1
        https://example.com/cctv1.m3u8
        #EXTINF:-1 tvg-name="湖南卫视" group-title="卫视",湖南卫视
        https://example.com/hunan.m3u8
    """.trimIndent()

    @Before
    fun setUp() {
        // v1.0.27：导入管线回主线程写快照状态（Repo.uiDispatcher，默认
        // Dispatchers.Main）；JVM 单测没有 Main Looper，换成 Unconfined。
        Repo.uiDispatcher = Dispatchers.Unconfined
        Repo.liveGroups.clear()
        Repo.liveChannels.clear()
        Repo.liveGroupNames.clear()
        Repo.liveGroupErrors.clear()
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        port = server.address.port
        server.createContext("/iptv.txt") { ex ->
            val bytes = txtList.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.set("Content-Type", "text/plain; charset=utf-8")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/list.m3u") { ex ->
            val bytes = m3uList.toByteArray(Charsets.UTF_8)
            ex.responseHeaders.set("Content-Type", "application/vnd.apple.mpegurl")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        executor = Executors.newCachedThreadPool()
        server.executor = executor
        server.start()
    }

    @After
    fun tearDown() {
        Repo.uiDispatcher = Dispatchers.Main
        server.stop(0)
        executor?.shutdownNow()
        executor = null
        Repo.liveGroups.clear()
        Repo.liveChannels.clear()
        Repo.liveGroupNames.clear()
        Repo.liveGroupErrors.clear()
    }

    private fun base(): String = "http://127.0.0.1:$port"

    @Test
    fun pasteTxt_goesToLiveGroups() = runBlocking {
        val report = Repo.importText(txtList)
        assertEquals(1, report.lives)
        assertEquals(5, report.liveChannels)
        assertEquals(listOf("央视频道", "卫视频道", "电影频道"), report.liveGroupNames)
        assertEquals(3, Repo.liveGroups.size)
        assertTrue(Repo.liveGroups.any { it.name == "央视频道" && it.channels.size == 2 })
        assertTrue(Repo.liveGroups.any { it.name == "卫视频道" && it.channels.size == 2 })
    }

    @Test
    fun pasteM3u_goesToLiveGroups() = runBlocking {
        val report = Repo.importText(m3uList)
        assertEquals(1, report.lives)
        assertEquals(2, report.liveChannels)
        assertEquals(listOf("央视", "卫视"), report.liveGroupNames)
        assertEquals(2, Repo.liveGroups.size)
    }

    @Test
    fun fileBytesTxt_goesToLiveGroups() = runBlocking {
        val report = Repo.importBytes(txtList.toByteArray(Charsets.UTF_8), "iptv4.txt")
        assertEquals(1, report.lives)
        assertEquals(5, report.liveChannels)
        assertEquals(3, Repo.liveGroups.size)
    }

    @Test
    fun urlImportTxt_goesToLiveGroups() = runBlocking {
        val report = Repo.importFromUrl("${base()}/iptv.txt")
        assertEquals(1, report.lives)
        assertEquals(5, report.liveChannels)
        assertEquals(3, Repo.liveGroups.size)
        assertTrue(report.errors.isEmpty())
    }

    @Test
    fun urlImportM3u_goesToLiveGroups() = runBlocking {
        val report = Repo.importFromUrl("${base()}/list.m3u")
        assertEquals(1, report.lives)
        assertEquals(2, report.liveChannels)
    }

    @Test
    fun pasteSingleUrl_autoFetchesInsteadOfUnknownFormat() = runBlocking {
        // 用户把网址贴进内容框（前后带空白）：不报“无法识别的文件格式”，
        // 直接按地址拉取识别，导入结果与“导入地址”一路相同。
        val report = Repo.importText("  ${base()}/iptv.txt\n")
        assertEquals(1, report.lives)
        assertEquals(5, report.liveChannels)
        assertEquals(3, Repo.liveGroups.size)
        assertTrue(report.errors.isEmpty())
    }

    @Test
    fun pasteGarbage_stillUnknownWithGenericReason() = runBlocking {
        val report = Repo.importText("just some garbage")
        assertEquals(0, report.lives)
        assertEquals(0, report.liveChannels)
        assertTrue(report.errors.isNotEmpty())
        assertTrue(report.errors.first().contains("无法识别的文件格式"))
    }

    @Test
    fun fileWithOnlyUrl_reportsHintNotUnknownFormat() = runBlocking {
        val report = Repo.importBytes(
            "https://live.zbds.top/tv/iptv4.txt".toByteArray(Charsets.UTF_8),
            "url.txt",
        )
        assertEquals(0, report.lives)
        assertTrue(report.errors.isNotEmpty())
        assertTrue("errors=${report.errors}", report.errors.first().contains("检测到网址"))
        assertTrue("errors=${report.errors}", report.errors.first().contains("导入地址"))
    }

    // ---------- v1.0.31：导入覆盖式（同名分组整组替换） ----------

    private fun lg(name: String, vararg chNames: String) =
        BoxLiveGroup(
            name,
            "",
            chNames.map { BoxLiveChannel(it, "", "", "", listOf("https://example.com/$it.m3u8"), listOf("源1")) },
        )

    @Test
    fun replaceLiveGroups_sameNameReplacesWholeGroup() {
        val existing = listOf(lg("央视", "CCTV1", "CCTV2"), lg("卫视", "湖南"))
        val out = Repo.replaceLiveGroups(existing, listOf(lg("央视", "CCTV17")))
        // 同名组整组替换：旧 CCTV1/CCTV2 全没了，只剩新导入的 CCTV17；
        // 不同名组原样保留，同名组位置不动。
        assertEquals(listOf("央视", "卫视"), out.map { it.name })
        assertEquals(listOf("CCTV17"), out[0].channels.map { it.name })
        assertEquals(listOf("湖南"), out[1].channels.map { it.name })
    }

    @Test
    fun replaceLiveGroups_newGroupAppended() {
        val existing = listOf(lg("央视", "CCTV1"))
        val out = Repo.replaceLiveGroups(existing, listOf(lg("体育", "ESPN")))
        assertEquals(listOf("央视", "体育"), out.map { it.name })
        assertEquals(listOf("CCTV1"), out[0].channels.map { it.name })
        assertEquals(listOf("ESPN"), out[1].channels.map { it.name })
    }

    @Test
    fun replaceLiveGroups_emptyIncomingKeepsExisting() {
        // 无 lives 的配置不动旧数据（addConfig 的 cfg.lives.isNotEmpty() 守卫同款语义）。
        val existing = listOf(lg("央视", "CCTV1"))
        assertEquals(existing, Repo.replaceLiveGroups(existing, emptyList()))
    }
}
