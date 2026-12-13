package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v1.0.33：我的页手势返回纯函数（不用 Compose 运行时）。
 * 根因（用户 2026-12-08 截图反馈）：mySub 是 App 级状态、进子页不压栈，
 * 子页里 backStack 是空的，BackHandler 不启用，手势落到 Activity 默认
 * 行为直接退出。修法见 resolveBackAction（手势先回 mySub，再弹栈）。
 */
class MyBackTest {

    @Test
    fun mySubParent_allKnownSubsReturnToMain() {
        listOf("sources-list", "sources-list-live", "sources-list-parses", "history", "favs", "playback", "appearance", "extensions", "about").forEach {
            assertEquals("main", mySubParent(it))
        }
    }

    @Test
    fun mySubParent_mainReturnsMain() {
        assertEquals("main", mySubParent("main"))
    }

    @Test
    fun mySubParent_unknownReturnsMain() {
        assertEquals("main", mySubParent("something-new"))
        assertEquals("main", mySubParent(""))
    }

    @Test
    fun resolveBackAction_mySubFirst() {
        // 在 My 子页里：先回 mySub，哪怕 backStack 非空也不先弹栈。
        assertEquals(BackAction.POP_MY_SUB, resolveBackAction(true, "about", false))
        assertEquals(BackAction.POP_MY_SUB, resolveBackAction(true, "history", true))
    }

    @Test
    fun resolveBackAction_mainFallsBackToStack() {
        // mySub 已是 main：栈非空弹栈，栈空不处理（手势落到 Activity 默认行为）。
        assertEquals(BackAction.POP_STACK, resolveBackAction(true, "main", false))
        assertEquals(BackAction.NONE, resolveBackAction(true, "main", true))
    }

    @Test
    fun resolveBackAction_nonMyPagesUseStackOnly() {
        // 不在 My 页时 mySub 的值不影响判定（mySub 只在 My 页有意义）。
        assertEquals(BackAction.POP_STACK, resolveBackAction(false, "about", false))
        assertEquals(BackAction.NONE, resolveBackAction(false, "about", true))
        assertEquals(BackAction.POP_STACK, resolveBackAction(false, "main", false))
        assertEquals(BackAction.NONE, resolveBackAction(false, "main", true))
    }
}
