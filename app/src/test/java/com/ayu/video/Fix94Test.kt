package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v1.0.94：子页面顶部栏不要圆角轮廓。用户截图是“视频源”页返回箭头
 * 与标题被圆角矩形框住；所有共享顶栏统一走 plainTopBar，同几何、
 * 无玻璃底、无描边。源码级断言防 glassTopBar 被重新接回任一顶栏。
 *
 * 同版追加：播放器设置跳过片头片尾自动弹窗（v1.0.93 的 450ms 进页
 * 守卫真机仍弹，弹窗选项行还有按压高亮）——改静默期武装，未武装
 * 不弹窗，选项延迟启用，关弹窗后重新静默计时。
 */
class Fix94Test {

    private fun readFile(name: String): String {
        val f = listOf(
            File("src/main/java/com/ayu/video/$name"),
            File("app/src/main/java/com/ayu/video/$name"),
        ).firstOrNull { it.exists() }
            ?: throw IllegalStateException("找不到 $name")
        return f.readText()
    }

    @Test
    fun topBars_noGlassTopBarAnywhere() {
        val files = listOf(
            "Glass.kt",
            "MainActivity.kt",
            "MyScreen.kt",
            "SettingsScreens.kt",
            "SearchScreen.kt",
        )
        for (name in files) {
            assertFalse("$name 不应再引用 glassTopBar", readFile(name).contains("glassTopBar"))
        }
    }

    @Test
    fun topBars_allSharedCallSitesUsePlainTopBar() {
        // 点播首页 1 处；细分页外壳（视频源/直播源/解析接口/设置子页面）
        // + 最近观看 + 收藏共 3 处；设置主页 1 处。
        assertEquals(1, Regex("""Modifier\.plainTopBar\(\)""").findAll(readFile("MainActivity.kt")).count())
        assertEquals(3, Regex("""Modifier\.plainTopBar\(\)""").findAll(readFile("MyScreen.kt")).count())
        assertEquals(1, Regex("""Modifier\.plainTopBar\(\)""").findAll(readFile("SettingsScreens.kt")).count())
        // 细分页外壳不再有“有的页带框、有的页不带”的开关。
        assertFalse(readFile("MyScreen.kt").contains("framelessTopBar"))
        assertFalse(readFile("MainActivity.kt").contains("framelessTopBar"))
    }

    @Test
    fun plainTopBar_sameGeometryWithoutSurfaceOrBorder() {
        val glass = readFile("Glass.kt")
        val start = glass.indexOf("fun Modifier.plainTopBar()")
        assertTrue("应有 plainTopBar 定义", start >= 0)
        val body = glass.substring(start, glass.indexOf("\n/**", start))
        // 尺寸/间距/点击区域保持原顶栏几何。
        assertTrue(body.contains(".fillMaxWidth()"))
        assertTrue(body.contains(".padding(horizontal = 12.dp)"))
        assertTrue(body.contains(".padding(top = 8.dp)"))
        assertTrue(body.contains(".height(FongMiToolbarHeight)"))
        // 只去轮廓/底：不画玻璃面、背景、描边或圆角裁剪。
        assertFalse(body.contains("glassSurface"))
        assertFalse(body.contains(".background("))
        assertFalse(body.contains(".border("))
        assertFalse(body.contains(".clip("))
        assertFalse(body.contains("RoundedCornerShape"))
    }

    @Test
    fun skipPicker_eventLevelOnly() {
        // v1.0.100：800ms 时间守卫已删，改事件级判定——down 在
        // 进页前不开，本页完整点击必开，已显示不重复开。
        assertFalse(shouldOpenSkipPickerEvent(1_000L, 999L, true, true, false))
        assertTrue(shouldOpenSkipPickerEvent(1_000L, 1_001L, true, true, false))
        assertFalse(shouldOpenSkipPickerEvent(1_000L, 5_000L, true, true, true))
    }

    @Test
    fun skipPicker_initiallyHiddenAndOnlyEventTapOpens() {
        val settings = readFile("SettingsScreens.kt")
        assertTrue(settings.contains("var showSkipPicker by remember { mutableStateOf(false) }"))
        assertFalse(settings.contains("rememberSaveable"))
        assertEquals(1, Regex("""showSkipPicker = true""").findAll(settings).count())
        // 只经事件级判定打开；旧时间守卫整套已删。
        assertTrue(settings.contains("shouldOpenSkipPickerEvent("))
        assertFalse(settings.contains("SKIP_PICKER_ENTRY_GUARD_MS"))
        assertFalse(settings.contains("skipPickerArmed"))
        assertTrue(settings.contains(".clickable(enabled = skipOptionsArmed)"))
        assertTrue(settings.contains("fun dismissSkipPicker()"))
    }
}
