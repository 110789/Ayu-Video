package com.ayu.video

import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.71 S4 + S5：慢 DNS 竞速 DoH 与分类/换源并行 race（只测可单测的
 * 纯逻辑与本地可控的竞速行为，不用真实站点、不硬写假测试）。
 * 覆盖：① 阈值分支（shouldRaceDoh）；② 竞速胜者选择（selectRaceWinner）；
 * ③ DoH dns-json 解析路（lookupViaDoh + 假 OkHttpClient）与零预算短路；
 * ④ 开关往返（AppSettings.setDohRaceEnabled 同步 AppDns.dohRaceEnabled）；
 * ⑤ 通用 race（MacCms.raceFirst：先回者胜、全败 null、总超时、输的路被取消）；
 * ⑥ 分类 race 收尾（categoryRaceOutcome）；⑦ 换源 race 取前 3 个候选
 * （raceBrowseGroup）。
 */
class Fix71RaceTest {

    @After
    fun tearDown() {
        // 别把开关状态留给别的测试：默认开。
        runCatching { AppSettings.setDohRaceEnabled(true) }
        AppDns.dohRaceEnabled = true
        AppDns.raceThresholdMs = AppDns.DNS_RACE_THRESHOLD_MS
        AppDns.clearCache()
    }

    // ---------- S4：阈值分支 ----------

    @Test
    fun shouldRaceDoh_thresholdBranch() {
        assertFalse(AppDns.shouldRaceDoh(0L))
        assertFalse(AppDns.shouldRaceDoh(399L))
        assertTrue(AppDns.shouldRaceDoh(400L))
        assertTrue(AppDns.shouldRaceDoh(1_000L))
        // 显式传阈值：300ms 档与 500ms 档各算各的。
        assertTrue(AppDns.shouldRaceDoh(300L, 300L))
        assertFalse(AppDns.shouldRaceDoh(300L, 500L))
        assertTrue(AppDns.shouldRaceDoh(500L, 500L))
    }

    // ---------- S4：胜者选择 ----------

    @Test
    fun selectRaceWinner_systemFirst() {
        val sys = listOf(InetAddress.getByName("1.1.1.1"))
        val doh = listOf(InetAddress.getByName("8.8.8.8"))
        assertEquals(sys, AppDns.selectRaceWinner(sys, doh))
        assertEquals(sys, AppDns.selectRaceWinner(sys, null))
        assertEquals(doh, AppDns.selectRaceWinner(null, doh))
        assertEquals(doh, AppDns.selectRaceWinner(emptyList(), doh))
        assertNull(AppDns.selectRaceWinner(null, null))
        assertNull(AppDns.selectRaceWinner(emptyList(), emptyList()))
    }

    // ---------- S4：DoH 查询路（假 client，不走真实网络） ----------

    @Test
    fun lookupViaDoh_fakeClientReturnsA() {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            val url = chain.request().url
            val body = if (url.queryParameter("type") == "A") {
                """{"Answer":[{"name":"example.test","type":1,"data":"1.2.3.4"}]}"""
            } else {
                """{"Answer":[]}"""
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body.toResponseBody())
                .build()
        }.build()
        val addrs = AppDns.lookupViaDoh("example.test", client)
        assertEquals(listOf(InetAddress.getByName("1.2.3.4")), addrs)
        // A 问一次、AAAA 问一次（同一上游内两类型各问一次）。
        assertEquals(2, calls)
    }

    @Test
    fun lookupViaDoh_zeroBudgetShortCircuits() {
        var calls = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            calls++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"Answer":[]}""".toResponseBody())
                .build()
        }.build()
        assertTrue(AppDns.lookupViaDoh("example.test", client, budgetMs = 0L).isEmpty())
        assertEquals(0, calls)
    }

    // ---------- S4：开关往返 ----------

    @Test
    fun dohRaceSwitch_roundTrip() {
        assertTrue(AppSettings.dohRaceEnabled.value)
        assertTrue(AppDns.dohRaceEnabled)
        AppSettings.setDohRaceEnabled(false)
        assertFalse(AppSettings.dohRaceEnabled.value)
        assertFalse(AppDns.dohRaceEnabled)
        AppSettings.setDohRaceEnabled(true)
        assertTrue(AppSettings.dohRaceEnabled.value)
        assertTrue(AppDns.dohRaceEnabled)
    }

    // ---------- S5：通用 race ----------

    @Test
    fun raceFirst_fastestWins() = runBlocking {
        val start = System.currentTimeMillis()
        val winner = MacCms.raceFirst(
            listOf(
                suspend { delay(300L); "slow" },
                suspend { delay(10L); "fast" },
                suspend { delay(200L); null },
            ),
            5_000L,
        )
        assertEquals("fast", winner)
        // 300ms 的慢路不应拖住返回（留足 CI 裕量，只断言远小于慢路耗时）。
        assertTrue(System.currentTimeMillis() - start < 250L)
    }

    @Test
    fun raceFirst_allNullReturnsNull() = runBlocking {
        val winner = MacCms.raceFirst(
            listOf<suspend () -> String?>(
                { delay(10L); null },
                { delay(20L); null },
            ),
            5_000L,
        )
        assertNull(winner)
    }

    @Test
    fun raceFirst_totalTimeoutReturnsNull() = runBlocking {
        val start = System.currentTimeMillis()
        val winner = MacCms.raceFirst(
            listOf<suspend () -> String?>(
                { delay(5_000L); "too-late" },
            ),
            200L,
        )
        assertNull(winner)
        assertTrue(System.currentTimeMillis() - start < 2_000L)
    }

    @Test
    fun raceFirst_loserIsCancelled() = runBlocking {
        val loserCancelled = AtomicBoolean(false)
        val winner = MacCms.raceFirst(
            listOf(
                suspend {
                    try {
                        delay(5_000L)
                        "slow"
                    } finally {
                        loserCancelled.set(true)
                    }
                },
                suspend { delay(10L); "fast" },
            ),
            5_000L,
        )
        assertEquals("fast", winner)
        // raceFirst 返回时输的路已被取消（finally 已跑）。
        assertTrue(loserCancelled.get())
    }

    // ---------- S5：分类 race 收尾 ----------

    @Test
    fun categoryRaceOutcome_winnerOrLastReason() {
        val ok = MacCms.CategoriesOutcome.Ok(
            listOf(MacCms.MacCategory("1", "电影", "0")),
            false,
        )
        assertEquals(
            ok,
            MacCms.categoryRaceOutcome(ok, listOf("先败的原因"), 15_000L),
        )
        val err = MacCms.categoryRaceOutcome(
            null,
            listOf("第一路失败", "最后一路失败"),
            15_000L,
        )
        assertEquals(MacCms.CategoriesOutcome.Err("最后一路失败"), err)
        val timeout = MacCms.categoryRaceOutcome(null, emptyList(), 15_000L)
        assertEquals(MacCms.CategoriesOutcome.Err("分类拉取超时（15 秒）"), timeout)
    }

    // ---------- S5：换源 race 取前 3 个候选 ----------

    private fun src(name: String) = VideoSource(name, "https://$name.test/api", "maccms", emptyList())

    @Test
    fun raceBrowseGroup_takesFirstThree() {
        val five = (1..5).map { src("s$it") }
        assertEquals(listOf("s1", "s2", "s3"), raceBrowseGroup(five).map { it.name })
        assertEquals(listOf("s1", "s2"), raceBrowseGroup(five.take(2)).map { it.name })
        assertTrue(raceBrowseGroup(emptyList()).isEmpty())
        assertEquals(listOf("s1", "s2"), raceBrowseGroup(five, maxRacers = 2).map { it.name })
    }
}
