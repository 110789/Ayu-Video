package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.21：首页重拉触发逻辑（shouldReloadHome 纯函数）——加源后首页
 * 不刷新的根因是触发缺失，条件本身按这个函数走。
 */
class HomeReloadTest {

    @Test
    fun emptyList_reloadsEvenWithSameSource() {
        assertTrue(shouldReloadHome("api-a", "api-a", videosEmpty = true, loading = false))
    }

    @Test
    fun sourceChanged_reloads() {
        assertTrue(shouldReloadHome("api-b", "api-a", videosEmpty = false, loading = false))
    }

    @Test
    fun firstSourceAdded_reloads() {
        assertTrue(shouldReloadHome("api-new", null, videosEmpty = true, loading = false))
    }

    @Test
    fun sameSourceWithList_doesNotReload() {
        assertFalse(shouldReloadHome("api-a", "api-a", videosEmpty = false, loading = false))
    }

    @Test
    fun loading_doesNotDoubleTrigger() {
        assertFalse(shouldReloadHome("api-b", "api-a", videosEmpty = true, loading = true))
    }

    @Test
    fun noDisplaySource_doesNotReload() {
        assertFalse(shouldReloadHome(null, null, videosEmpty = true, loading = false))
    }
}
