package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.12：11 个内联图标（AppIcons）的 pathData 是从
 * material-icons-extended 1.7.8 编译产物反汇编还原的——
 * 在 JVM 上真走一遍 PathParser，数据错了这里就炸，
 * 不要等到真机上图标画不出来才发现。
 * v1.0.33：第 12 个是描边空心版 LiveTv（底部导航按预览改）——
 * 官方 outlined live_tv 的 path，手写还原（未走 javap 核对），
 * 同样走一遍 PathParser，只验解析不炸；像素是否与官方一致
 * 待真机目视核对。
 */
class AppIconsTest {
    @Test
    fun allIconsParse() {
        val icons = listOf(
            AppIcons.LiveTvOutlined, AppIcons.FavoriteOutlined, AppIcons.Cast,
            AppIcons.LockOpen, AppIcons.Pause,
            AppIcons.SkipNext, AppIcons.SkipPrevious,
        )
        assertEquals(7, icons.size)
        for (icon in icons) {
            assertEquals(24f, icon.viewportWidth, 0.001f)
            assertEquals(24f, icon.viewportHeight, 0.001f)
            assertTrue(icon.name.isNotEmpty())
        }
    }
}
