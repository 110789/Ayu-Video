package com.ayu.video

import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.72 P0 回归（v1.0.71 S5 并行 race 引入）：首页手动换源到慢源时，
 * 列表明明已加载出来，App 却报“加载超时，已自动切换到…”并把用户切走。
 * 根因：请求源只是 race 的 3 个候选之一，别的源回得快就赢走它，随后
 * okSource != source 便无条件写“加载超时”。两处错：① 手动切源被 race
 * 覆盖（“失败才 fallback”被改成“谁快谁赢”）；② 落败 ≠ 超时，文案说谎。
 * 修法：请求源先单独试（自己的 12 秒预算），真失败/真超时才对剩下候选
 * race 做 fallback；文案按请求源的真实失败原因分超时/失败两档。
 * 只测纯决策逻辑（不走真实站点、不碰 Store 实例）：
 * ① 慢源仍胜出时不切走；② 慢源真失败/真超时才 fallback；③ 文案与原因一致。
 */
class Fix72RaceManualTest {

    private fun src(name: String) = VideoSource(name, "https://$name.test/api", "maccms", emptyList())

    private fun resp() = MacCms.VodResp(1, "ok", 1, 1, 1, emptyList())

    // ---------- ① 慢源仍胜出时不切走 ----------

    @Test
    fun pickBrowseWinner_slowRequestedOkKeepsRequested() {
        val requested = src("slow")
        val fastOther = src("fast")
        // 请求源 Ok（哪怕它回得慢），fallback 再快也忽略，不切走。
        val picked = pickBrowseWinner(
            requested,
            BrowseLegOutcome.Ok(resp()),
            fallbackWinner = fastOther to resp(),
        )
        assertEquals(requested, picked?.first)
    }

    @Test
    fun pickBrowseWinner_requestedOkWithoutFallback() {
        val requested = src("slow")
        val picked = pickBrowseWinner(requested, BrowseLegOutcome.Ok(resp()), null)
        assertEquals(requested, picked?.first)
    }

    // ---------- ② 慢源真失败/真超时才 fallback ----------

    @Test
    fun pickBrowseWinner_requestedFailedFallsBack() {
        val requested = src("slow")
        val other = src("fast")
        val picked = pickBrowseWinner(
            requested,
            BrowseLegOutcome.Failed(RuntimeException("HTTP 500")),
            fallbackWinner = other to resp(),
        )
        assertEquals(other, picked?.first)
    }

    @Test
    fun pickBrowseWinner_requestedTimedOutFallsBack() {
        val requested = src("slow")
        val other = src("fast")
        val picked = pickBrowseWinner(
            requested,
            BrowseLegOutcome.TimedOut,
            fallbackWinner = other to resp(),
        )
        assertEquals(other, picked?.first)
    }

    @Test
    fun pickBrowseWinner_requestedFailedAndNoFallbackReturnsNull() {
        val requested = src("slow")
        assertNull(
            pickBrowseWinner(
                requested,
                BrowseLegOutcome.Failed(RuntimeException("HTTP 500")),
                fallbackWinner = null,
            ),
        )
        assertNull(
            pickBrowseWinner(requested, BrowseLegOutcome.TimedOut, fallbackWinner = null),
        )
    }

    // ---------- 请求源失败原因（browseLegError） ----------

    @Test
    fun browseLegError_okIsNull_failedKeepsError_timedOutSynthesizesTimeout() {
        assertNull(browseLegError(BrowseLegOutcome.Ok(resp()), 12_000L))
        val err = RuntimeException("HTTP 500")
        assertEquals(err, browseLegError(BrowseLegOutcome.Failed(err), 12_000L))
        val timeoutErr = browseLegError(BrowseLegOutcome.TimedOut, 12_000L)
        assertTrue(timeoutErr is SocketTimeoutException)
        assertTrue(timeoutErr?.message?.contains("12") == true)
    }

    // ---------- ③ 文案与原因一致 ----------

    @Test
    fun browseFallbackReasonOf_timeoutVsFailed() {
        assertEquals(
            BrowseFallbackReason.TIMEOUT,
            browseFallbackReasonOf(SocketTimeoutException("Read timed out")),
        )
        assertEquals(
            BrowseFallbackReason.TIMEOUT,
            browseFallbackReasonOf(RuntimeException("connect timeout")),
        )
        assertEquals(
            BrowseFallbackReason.TIMEOUT,
            browseFallbackReasonOf(RuntimeException("请求源加载超时（12 秒）")),
        )
        assertEquals(
            BrowseFallbackReason.FAILED,
            browseFallbackReasonOf(RuntimeException("HTTP 500")),
        )
        // 无据可依时绝不写“超时”。
        assertEquals(BrowseFallbackReason.FAILED, browseFallbackReasonOf(null))
    }

    @Test
    fun fallbackNoticeText_timeoutKeepsOldText_failedUsesFailureText() {
        // 上报原话：超时仍是这句，一字不动。
        assertEquals(
            "美少女加载超时，已自动切换到qlys.cc",
            fallbackNoticeText("美少女", "qlys.cc", BrowseFallbackReason.TIMEOUT),
        )
        // 非超时失败不再谎称超时。
        assertEquals(
            "美少女加载失败，已自动切换到qlys.cc",
            fallbackNoticeText("美少女", "qlys.cc", BrowseFallbackReason.FAILED),
        )
    }

    // ---------- fallback 候选不含请求源（请求源不进 race） ----------

    @Test
    fun fallbackRaceGroup_excludesRequestedSource() {
        val five = (1..5).map { src("s$it") }
        val rest = five.drop(1)
        assertEquals(listOf("s2", "s3", "s4"), raceBrowseGroup(rest).map { it.name })
        assertTrue(raceBrowseGroup(five.drop(1).take(1)).map { it.name } == listOf("s2"))
        assertTrue(raceBrowseGroup(emptyList()).isEmpty())
    }

    // ---------- H-1：请求源失败且无 fallback 候选时，报错须是请求源的
    // 真实原因，不能丢成笼统的“拉取失败” ----------
    //
    // 该分支在 Store.loadBrowse 的调用点（无 Store 实例测不到）：请求源
    // 失败后 rest 为空时 race/串行都不跑，lastErr 若没先以 firstErr 兜底，
    // 最后 throw 的就是 RuntimeException("拉取失败")。这里锁住源码约定：
    // firstErr 算出后立即给 lastErr 兜底（有 fallback 时后面的失败仍会
    // 覆盖它，“最后试的赢”不变）；并锁住 browseLegError 本身对失败原因
    // 的保留（Failed 原样回、TimedOut 合成带预算秒数的超时错）。
    @Test
    fun noFallbackCandidate_errorIsFirstErrorNotGeneric() {
        val err = RuntimeException("HTTP 500")
        assertEquals(err, browseLegError(BrowseLegOutcome.Failed(err), 12_000L))
        val timeoutErr = browseLegError(BrowseLegOutcome.TimedOut, 12_000L)
        assertTrue(timeoutErr is SocketTimeoutException)
        val store = readStoreSource()
        val seedIdx = store.indexOf("if (firstErr != null) lastErr = firstErr")
        assertTrue("Store.kt 应以 firstErr 给 lastErr 兜底（H-1）", seedIdx >= 0)
        val throwIdx = store.indexOf("throw (lastErr ?: RuntimeException(\"拉取失败\"))", seedIdx)
        assertTrue("兜底须在最终 throw 之前", throwIdx > seedIdx)
    }

    private fun readStoreSource(): String {
        val candidates = listOf(
            "src/main/java/com/ayu/video/Store.kt",
            "app/src/main/java/com/ayu/video/Store.kt",
        )
        val f = candidates.map { java.io.File(it) }.firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到 Store.kt（工作目录=${java.io.File(".").absolutePath}）")
        return f.readText()
    }
}
