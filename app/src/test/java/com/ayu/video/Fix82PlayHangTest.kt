package com.ayu.video

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v1.0.82 播放挂死回归单测（2026-12-11 用户报《斗罗大陆2》热播·APP
 * 线路二第 1 集：点详情页播放钮，按钮变灰后什么都不发生、不进播放器、
 * 也不报错）。
 *
 * 根因（与 v1.0.81 的 DoH 饿死不是同一条路——DoH 失败 6 秒内即抛错，
 * 调用方会显示“该集播不了”，不会静默灰住）：
 * - Store.spiderPlayUrl 用 withTimeoutOrNull 直接包阻塞型蜘蛛调用
 *   playerContent，只是纸超时：协程取消掐不断正在跑的阻塞调用（py
 *   无超时请求、jar 非 OkHttp 阻塞时无限挂住），withTimeoutOrNull 要
 *   等调用返回才结算；调用方 resolveAndPlay 的 resolving 永远不复位，
 *   播放钮一直灰、再点也直接 return、不进播放器也不报错。代码自己都
 *   在注释里承认了这一局限（“与仓库里其它 withTimeoutOrNull 包阻塞
 *   调用同款局限”）。
 * - 修法是通用机制（v1.0.31 搜索路同款语义、JsEngine.runJs 同款
 *   Future.get）：SpiderJarLoader.callWithHardTimeout 把阻塞调用放
 *   独立守护线程跑，Future.get 卡真超时，到时即抛 TimeoutException，
 *   调用方按“取播放地址超时（N 秒）”报给详情页换线路/显示原因；
 *   孤儿任务尽力取消、结果丢弃。
 * - 同款安全网：resolveAndPlay 逐行 catch (e: Exception) 以前把取消
 *   也吞成一条线路失败继续循环，循环结束 withContext(Main) 再抛取消，
 *   resolving 同样永远不复位；现在取消直接上传，且整个解析体包在
 *   try/finally 里、resolving 在 NonCancellable 下一定复位。
 *
 * 本文件只测可测的硬超时机制（纯 JVM，不走真实网络、不碰蜘蛛加载）：
 * 卡住的阻塞调用必须在预算内抛 TimeoutException，而不是无限等下去。
 * （旧 withTimeoutOrNull 写法对同一阻塞调用会无限挂住——本测试若用
 * 旧写法跑会超时失败，这就是先败验证的对应关系；新 helper 在修法前
 * 不存在，测试编译即失败。）
 */
class Fix82PlayHangTest {

    // ---------- 硬超时：卡住的调用必须在预算内抛错 ----------

    @Test
    fun hardTimeout_blocksForever_throwsTimeoutWithinBudget() {
        val start = System.currentTimeMillis()
        try {
            SpiderJarLoader.callWithHardTimeout(300L) {
                // 模拟卡住的蜘蛛调用：无超时的网络等待（py requests.get
                // 无 timeout / jar HttpURLConnection 无超时同款形态）。
                CountDownLatch(1).await()
                "never"
            }
            fail("卡住的调用应在预算内抛 TimeoutException")
        } catch (e: TimeoutException) {
            val elapsed = System.currentTimeMillis() - start
            // 300ms 预算 + 调度余量：必须在 10 秒内返回（旧写法会等到天荒地老）。
            assertTrue("硬超时应在预算附近返回，实际 ${elapsed}ms", elapsed < 10_000L)
        }
    }

    @Test
    fun hardTimeout_sleepingCall_throwsTimeoutWithinBudget() {
        val start = System.currentTimeMillis()
        try {
            SpiderJarLoader.callWithHardTimeout(300L) {
                Thread.sleep(60_000L)
                "never"
            }
            fail("睡眠中的调用应在预算内抛 TimeoutException")
        } catch (_: TimeoutException) {
            val elapsed = System.currentTimeMillis() - start
            assertTrue("硬超时应在预算附近返回，实际 ${elapsed}ms", elapsed < 10_000L)
        }
    }

    // ---------- 快路与异常透传不受影响 ----------

    @Test
    fun hardTimeout_fastCall_returnsValue() {
        val out = SpiderJarLoader.callWithHardTimeout(5_000L) { "ok" }
        assertEquals("ok", out)
    }

    @Test
    fun hardTimeout_failingCall_propagatesCauseNotTimeout() {
        try {
            SpiderJarLoader.callWithHardTimeout(5_000L) {
                throw IllegalStateException("蜘蛛炸了")
            }
            fail("应原样抛出来源异常")
        } catch (e: IllegalStateException) {
            assertEquals("蜘蛛炸了", e.message)
        }
    }

    @Test
    fun hardTimeout_zeroOrNegativeTimeout_clampsToAtLeast1ms() {
        // 超时 <= 0 时按至少 1ms 算，不抛参数错、不无限等。
        try {
            SpiderJarLoader.callWithHardTimeout(0L) {
                CountDownLatch(1).await()
                "never"
            }
            fail("0 超时也应立即抛 TimeoutException")
        } catch (_: TimeoutException) {
            // 预期
        }
    }
}
