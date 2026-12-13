package com.ayu.video

import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.0.27：拉取/探针的整次总时限测试。
 *
 * 根因（用户 WiFi 下导入也卡死，不是网慢）：connectTimeout/readTimeout
 * 都是“每次调用”的超时，读循环没有整次总时限——滴答式回包（每 100ms
 * 1 字节）能把单次调用拖到读满为止（探针 2048 字节 ≈ 205 秒，导入
 * 16MB 上限 ≈ 无限）；withTimeout 拦不住阻塞的 socket read（不是
 * 挂起点），只能在循环里自己看墙钟。下面两个测试用本地滴答服务器
 * （只发响应头、然后每 100ms 发 1 字节、永不关流）验证总时限生效。
 */
class ProbeTimeoutTest {

    /** 只滴答不结束的本地服务器：先发 200 响应头，再每 100ms 发 1 字节。 */
    private fun startDripServer(): Pair<ServerSocket, Thread> {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val thread = Thread {
            var client: Socket? = null
            try {
                client = server.accept()
                val out: OutputStream = client.getOutputStream()
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray(Charsets.US_ASCII))
                out.flush()
                while (!Thread.currentThread().isInterrupted) {
                    out.write('x'.code)
                    out.flush()
                    Thread.sleep(100)
                }
            } catch (_: Exception) {
                // 客户端关了 / 服务器关了，正常退出。
            } finally {
                try { client?.close() } catch (_: Exception) {}
            }
        }
        thread.isDaemon = true
        thread.start()
        return server to thread
    }

    private fun dripUrl(server: ServerSocket): String =
        "http://127.0.0.1:${server.localPort}/drip.m3u8"

    @Test
    fun probePlayable_dripServer_returnsWithinTotalTimeout() = runBlocking {
        val (server, thread) = startDripServer()
        try {
            val start = System.currentTimeMillis()
            // 没修法时：2048 字节 × 每字节 100ms ≈ 205 秒才读满。
            val r = probePlayable(dripUrl(server), totalTimeoutMs = 1_000)
            val elapsed = System.currentTimeMillis() - start
            assertEquals(ProbeVerdict.UNKNOWN, r.verdict)
            assertTrue("elapsed=${elapsed}ms，应在 10 秒内返回", elapsed < 10_000)
        } finally {
            try { server.close() } catch (_: Exception) {}
            thread.interrupt()
            thread.join(2000)
        }
    }

    @Test
    fun fetchImportBytes_dripServer_throwsWithinTotalTimeout() {
        val (server, thread) = startDripServer()
        try {
            val start = System.currentTimeMillis()
            try {
                // 没修法时：16MB 上限 × 滴答 = 无限等。
                MacCms.fetchImportBytes(dripUrl(server), MacCms.UA, totalTimeoutMs = 1_000)
                fail("滴答服务器应抛拉取超时")
            } catch (e: RuntimeException) {
                assertTrue("msg=${e.message}", e.message?.contains("超时") == true)
            }
            val elapsed = System.currentTimeMillis() - start
            assertTrue("elapsed=${elapsed}ms，应在 10 秒内抛超时", elapsed < 10_000)
        } finally {
            try { server.close() } catch (_: Exception) {}
            thread.interrupt()
            thread.join(2000)
        }
    }
}
