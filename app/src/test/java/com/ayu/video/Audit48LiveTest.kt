package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.48 手动验活分流单测（Store.kt shouldProbeLiveAfterLoad）。
 * 用户拍板：验活只跑在两处——第一次导入直播源时、直播页点“刷新”时；
 * 平时进页不再验活。
 */
class Audit48LiveTest {

    @Test
    fun liveProbeRouting_entry_noProbe() {
        // 首次进页（Screens.kt:1212，默认 probe=false）：只拉列表、不探。
        assertFalse(Repo.shouldProbeLiveAfterLoad(false))
    }

    @Test
    fun liveProbeRouting_manualRefresh_probes() {
        // 点“刷新”（Screens.kt:1304，probe=true）：验。
        assertTrue(Repo.shouldProbeLiveAfterLoad(true))
    }

    @Test
    fun liveProbeRouting_importReload_noProbe() {
        // 导入后重载（Screens.kt:1659，默认 probe=false）：不跑——导入时
        // 已在 import 里探过一次（Store.kt:2108，persistRemoval=true），
        // 重载再探就是一次导入探两次。
        assertFalse(Repo.shouldProbeLiveAfterLoad(false))
    }

    // ---- v1.0.48：直播小窗挂载判定（shouldMountInlinePlayer）----

    @Test
    fun mountInlinePlayer_armed_mounts() {
        // 点过频道卡/“继续观看”卡/播放按钮，或全屏返回/PiP 展开恢复：
        // 有频道、可见、已武装 → 挂载。
        assertTrue(shouldMountInlinePlayer(true, true, true))
    }

    @Test
    fun mountInlinePlayer_returnTabNotArmed_noMount() {
        // 普通回 tab：有频道、可见、但武装已撤（切走 tab 时清掉）→ 不挂载、
        // 不自动播；小窗只显示占位 + 播放按钮。
        assertFalse(shouldMountInlinePlayer(true, true, false))
    }

    @Test
    fun mountInlinePlayer_noChannel_noMount() {
        // 还没点过频道：无频道 → 不挂载（武装与否都一样）。
        assertFalse(shouldMountInlinePlayer(false, true, true))
        assertFalse(shouldMountInlinePlayer(false, true, false))
    }

    @Test
    fun mountInlinePlayer_notVisible_noMount() {
        // 切走 tab：不可见 → 不挂载（播放器卸载、引擎释放，逻辑不动）。
        assertFalse(shouldMountInlinePlayer(true, false, true))
        assertFalse(shouldMountInlinePlayer(true, false, false))
    }
}
