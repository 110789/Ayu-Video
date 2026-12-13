package com.ayu.video

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.0.83 回归单测（2026-12-11 用户报《想你了》独播·影视：详情已加载、
 * 线路已出，点详情页播放钮，按钮变灰后什么都不发生、不进播放器、也不报错）。
 *
 * 根因（与 v1.0.82 修掉的 spiderPlayUrl 纸超时同款洞，但不在同一条路）：
 * - v1.0.82 的硬超时只盖住了 Store.spiderPlayUrl 的 playerContent 调用；
 *   它后面的 MacCms.resolvePlayUrlDetailed（解析 race + WebView 嗅探 +
 *   静态嗅探）内部只有协程纸超时（resolveViaParses 总超时 20 秒 + 静态
 *   嗅探 15 秒）。coroutineScope 等一个不可取消的子任务（如 WebView 嗅探：
 *   单许可信号量 + 主线程 WebView，回调不来就一直等）时会一直等下去，
 *   withTimeout 永远不结算；调用方 resolveAndPlay 的 resolving 永远不复位，
 *   播放钮一直灰、再点也直接 return、不进播放器也不报错。
 * - 修法是通用机制（与 v1.0.82 的 callWithHardTimeout 同款语义、挂起形态）：
 *   SpiderJarLoader.withHardTimeout 把挂起的解析块放独立 IO 子任务跑，
 *   CompletableFuture.get 卡真超时，到时取消子任务、抛 TimeoutException，
 *   调用方按“解析超时（N 秒）”记原因、自动试下一条线路；预算按源超时算
 *   （默认 45 秒），只掐本线路、不掐全局（慢但能播的线路不被切）。
 *   spiderDetail 同款纸超时洞（withTimeoutOrNull 包阻塞 detailContent）
 *   一起改成 callWithHardTimeout（超时返 null，旧失败路径不变）。
 * - 演员字段原始 JSON：源站 vod_actor 以 JSON 数组字符串返回时三路解析
 *   都只解实体、不展平；通用纯函数 flattenJsonArrayText 展平成顿号分隔。
 *
 * 本文件只测可测的机制与纯函数（纯 JVM，不走真实网络、不碰蜘蛛加载）：
 * 挂起的解析块必须在预算内抛 TimeoutException（旧 withTimeoutOrNull 写法
 * 对同一阻塞形态会无限挂住）；演员 JSON 数组必须展平成干净人名。
 */
class Fix83Test {

    // ---------- 挂起版硬超时：卡住的解析块必须在预算内抛错 ----------

    @Test
    fun withHardTimeout_blocksForever_throwsTimeoutWithinBudget() {
        val start = System.currentTimeMillis()
        runBlocking {
            try {
                SpiderJarLoader.withHardTimeout(300L) {
                    // 模拟卡住的解析：阻塞等待永不返回（WebView 嗅探同款形态——
                    // 阻塞调用不响应协程取消，coroutineScope 会一直等它）。
                    CountDownLatch(1).await()
                    "never"
                }
                fail("卡住的解析块应在预算内抛 TimeoutException")
            } catch (e: TimeoutException) {
                val elapsed = System.currentTimeMillis() - start
                // 300ms 预算 + 调度余量：必须在 10 秒内返回（旧写法会等到天荒地老）。
                assertTrue("硬超时应在预算附近返回，实际 ${elapsed}ms", elapsed < 10_000L)
            }
        }
    }

    @Test
    fun withHardTimeout_fastBlock_returnsValue() {
        val result = runBlocking {
            SpiderJarLoader.withHardTimeout(5_000L) { "ok" }
        }
        assertEquals("ok", result)
    }

    @Test
    fun withHardTimeout_failingBlock_propagatesOriginal() {
        runBlocking {
            try {
                SpiderJarLoader.withHardTimeout(5_000L) {
                    throw IllegalStateException("boom")
                }
                fail("失败的块应原样抛错")
            } catch (e: IllegalStateException) {
                assertEquals("boom", e.message)
            }
        }
    }

    @Test
    fun withHardTimeout_timeout_cancelsChild() {
        val cancelled = AtomicBoolean(false)
        runBlocking {
            try {
                SpiderJarLoader.withHardTimeout(200L) {
                    try {
                        delay(Long.MAX_VALUE)
                        "never"
                    } finally {
                        cancelled.set(true)
                    }
                }
                fail("卡住的块应在预算内抛 TimeoutException")
            } catch (e: TimeoutException) {
                // 预期：超时即抛。
            }
        }
        // 子任务取消是异步的，等一小会儿再断言。
        val deadline = System.currentTimeMillis() + 5_000L
        while (!cancelled.get() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50)
        }
        assertTrue("超时后子任务应被取消", cancelled.get())
    }

    // ---------- 解析硬超时预算：随源超时走，默认 45 秒 ----------

    @Test
    fun resolveHardTimeoutMs_budgetScalesWithSourceTimeout() {
        // 默认源超时 15 秒：解析总超时 20 秒 + 静态嗅探 15 秒 + 余量 10 秒。
        assertEquals(45_000L, MacCms.resolveHardTimeoutMs(15))
        // 未配置源超时（0）同款默认。
        assertEquals(45_000L, MacCms.resolveHardTimeoutMs(0))
        // 源超时 30 秒：解析总超时 max(20, 31) = 31 秒 + 25 秒 = 56 秒。
        assertEquals(56_000L, MacCms.resolveHardTimeoutMs(30))
        // 源超时 60 秒：解析总超时 61 秒 + 25 秒 = 86 秒。
        assertEquals(86_000L, MacCms.resolveHardTimeoutMs(60))
    }

    // ---------- JSON 数组串展平：演员/导演/类型/地区 ----------

    @Test
    fun flattenJsonArrayText_array_joinsWithChineseComma() {
        assertEquals(
            "章若楠、金靖、任彬、李孝谦、仁科",
            MacCms.flattenJsonArrayText("[\"章若楠\",\"金靖\",\"任彬\",\"李孝谦\",\"仁科\"]"),
        )
        assertEquals("麻赢心", MacCms.flattenJsonArrayText("[\"麻赢心\"]"))
        assertEquals("剧情、爱情", MacCms.flattenJsonArrayText("[\"剧情\",\"爱情\"]"))
    }

    @Test
    fun flattenJsonArrayText_nonArray_returnsOriginal() {
        assertEquals("章若楠,金靖", MacCms.flattenJsonArrayText("章若楠,金靖"))
        assertEquals("章若楠", MacCms.flattenJsonArrayText("章若楠"))
        assertEquals("", MacCms.flattenJsonArrayText(""))
        assertEquals("  ", MacCms.flattenJsonArrayText("  "))
    }

    @Test
    fun flattenJsonArrayText_malformedOrNonString_returnsOriginal() {
        // 解析失败：原样返回，不丢数据。
        assertEquals("[\"章若楠\",", MacCms.flattenJsonArrayText("[\"章若楠\","))
        // org.json 对无引号元素是宽容的（[abc] 读成一个字符串元素 "abc"），
        // 展平成 "abc" 是合理结果，不是解析失败。
        assertEquals("abc", MacCms.flattenJsonArrayText("[abc]"))
        // 含非字符串元素：原样返回。
        assertEquals("[\"章若楠\",123]", MacCms.flattenJsonArrayText("[\"章若楠\",123]"))
        // 含空元素：原样返回。
        assertEquals("[\"章若楠\",\"\"]", MacCms.flattenJsonArrayText("[\"章若楠\",\"\"]"))
        // 空数组：原样返回。
        assertEquals("[]", MacCms.flattenJsonArrayText("[]"))
    }

    @Test
    fun parseResp_actorJsonArray_flattenedInRealPath() {
        // 用户截图原样：vod_actor 是 JSON 数组字符串。
        val body = """{"code":1,"list":[{"vod_id":"1","vod_name":"想你了","vod_actor":"[\"章若楠\",\"金靖\",\"任彬\",\"李孝谦\",\"仁科\"]","vod_director":"[\"麻赢心\"]","vod_class":"[\"剧情\",\"爱情\"]"}]}"""
        val item = MacCms.parseResp(body).list.first()
        assertEquals("章若楠、金靖、任彬、李孝谦、仁科", item.actor)
        assertEquals("麻赢心", item.director)
        assertEquals("剧情、爱情", item.vodClass)
    }

    @Test
    fun parseDetail_actorJsonArray_flattenedInRealPath() {
        val json = """{"list":[{"vod_id":"1","vod_name":"想你了","vod_actor":"[\"章若楠\",\"金靖\"]","vod_director":"麻赢心"}]}"""
        val item = SpiderJson.parseDetail(json, "test", base = "")
        assertNotNull(item)
        assertEquals("章若楠、金靖", item!!.actor)
        assertEquals("麻赢心", item.director)
    }
}
