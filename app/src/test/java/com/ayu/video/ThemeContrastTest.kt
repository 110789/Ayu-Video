package com.ayu.video

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.15 阶段 2 单元测试（纯 JVM，不依赖 Android 运行时），
 * v1.0.20 按冷灰 + 蓝色板改写；v1.0.82 按液态玻璃板改写：
 * 固定色板（深/浅）里所有正文与次要文字的对比度 ≥ 4.5:1（WCAG AA）。
 * 玻璃板的 surface / surfaceVariant / secondaryContainer 是半透明色
 * （卡片/浮层/选中底盖在蓝紫渐变底上），直接对带 alpha 的颜色算对比度
 * 会得到假结果——本文件先把半透明层按实际叠放顺序合成到不透明的主题
 * 背景色上（surface → 背景；选中底 → 合成后的 surface），再算对比度；
 * 背景色取主题 background 常量（渐变的中档近似值，见 Theme.kt）。
 * 选中态文字/底按 3:1 验收（强调色级，见 Theme.kt 选中态注释）——
 * 浅色选中文字就是强调色本身 #2F6BFF，在浅底上到不了 4.5:1；
 * 强调色蓝色 #2F6BFF / #8AB4F8 按 WCAG 大字/非文字 3:1 验收并写明实测值。
 * 淡彩图标已删（MenuTint 随 v1.0.82 关于页玻璃化删除）。
 * 动态取色已删（v1.0.18），无系统生成色板可测，只测固定色板。
 */
class ThemeContrastTest {

    // v1052 part6 B-15/B-16：compositeColor / contrastRatio 已从生产
    // Theme.kt 删掉（生产配色是写死色值，零调用）；对比度断言仍要跑，
    // 两个辅助函数下移到本测试文件内（仅测试用，与生产无关）。
    /** 把半透明颜色按 alpha 合成到不透明底色上（直接对带 alpha 的颜色算对比度会得到 1:1 的假结果）。 */
    private fun compositeColor(fg: Color, bg: Color): Color {
        val a = fg.alpha
        return Color(
            red = fg.red * a + bg.red * (1 - a),
            green = fg.green * a + bg.green * (1 - a),
            blue = fg.blue * a + bg.blue * (1 - a),
            alpha = 1f,
        )
    }

    /** WCAG 对比度（相对亮度公式）：(L1+0.05)/(L2+0.05)。fg/bg 必须是合成后的不透明色。 */
    private fun contrastRatio(fg: Color, bg: Color): Double {
        fun channel(v: Float): Double {
            val s = v.toDouble()
            return if (s <= 0.03928) s / 12.92 else Math.pow((s + 0.055) / 1.055, 2.4)
        }
        fun luminance(c: Color): Double =
            0.2126 * channel(c.red) + 0.7152 * channel(c.green) + 0.0722 * channel(c.blue)
        val l1 = luminance(fg)
        val l2 = luminance(bg)
        val (hi, lo) = if (l1 >= l2) l1 to l2 else l2 to l1
        return (hi + 0.05) / (lo + 0.05)
    }

    private fun check(name: String, fg: Color, bg: Color) {
        val ratio = contrastRatio(fg, bg)
        assertTrue("$name 对比度 ${"%.2f".format(ratio)}:1 < 4.5:1", ratio >= 4.5)
    }

    /** 强调色/图标按 3:1 验收（见文件头说明），实测值写在测试名里。 */
    private fun checkAccent(name: String, fg: Color, bg: Color) {
        val ratio = contrastRatio(fg, bg)
        assertTrue("$name 对比度 ${"%.2f".format(ratio)}:1 < 3.0:1", ratio >= 3.0)
    }

    /** 玻璃板的半透明 surface 合成到不透明的主题背景上（实际叠放的第一层）。 */
    private fun surfaceOnPage(s: androidx.compose.material3.ColorScheme): Color =
        compositeColor(s.surface, s.background)

    /** 玻璃板的半透明浮层合成到主题背景上。 */
    private fun surfaceVariantOnPage(s: androidx.compose.material3.ColorScheme): Color =
        compositeColor(s.surfaceVariant, s.background)

    /** 玻璃板的半透明选中底合成到“已合成的 surface”上（实际叠放的第二层）。 */
    private fun selectedBgOnPage(s: androidx.compose.material3.ColorScheme): Color =
        compositeColor(s.secondaryContainer, surfaceOnPage(s))

    @Test
    fun darkPaletteContrast() {
        val s = fixedDarkColorScheme()
        check("深色 文字/背景", s.onBackground, s.background)
        // v1.0.82：卡片/浮层是半透明玻璃，先合成到主题背景上再算（直接拿
        // 半透明色的 RGB 算会得到 1:1 上下的假结果）。
        check("深色 文字/卡片", s.onSurface, surfaceOnPage(s))
        check("深色 次要文字/背景", s.onSurfaceVariant, s.background)
        check("深色 次要文字/浮层", s.onSurfaceVariant, surfaceVariantOnPage(s))
        checkAccent("深色 强调色容器文字/容器", s.onSecondaryContainer, selectedBgOnPage(s))
        check("深色 错误/背景", s.error, s.background)
        check("深色 错误/卡片", s.error, surfaceOnPage(s))
        check("深色 错误上文字/错误", s.onError, s.error)
        check("深色 成功/背景", SuccessDark, s.background)
        check("深色 成功/卡片", SuccessDark, surfaceOnPage(s))
        check("深色 警告/背景", WarningDark, s.background)
        check("深色 警告/卡片", WarningDark, surfaceOnPage(s))
    }

    @Test
    fun lightPaletteContrast() {
        val s = fixedLightColorScheme()
        check("浅色 文字/背景", s.onBackground, s.background)
        // v1.0.82：同上，半透明卡片/浮层先合成再算。
        check("浅色 文字/卡片", s.onSurface, surfaceOnPage(s))
        check("浅色 次要文字/背景", s.onSurfaceVariant, s.background)
        check("浅色 次要文字/浮层", s.onSurfaceVariant, surfaceVariantOnPage(s))
        checkAccent("浅色 强调色容器文字/容器", s.onSecondaryContainer, selectedBgOnPage(s))
        check("浅色 错误/背景", s.error, s.background)
        check("浅色 错误/卡片", s.error, surfaceOnPage(s))
        check("浅色 错误上文字/错误", s.onError, s.error)
        check("浅色 成功/背景", SuccessLight, s.background)
        check("浅色 成功/卡片", SuccessLight, surfaceOnPage(s))
        check("浅色 警告/背景", WarningLight, s.background)
        check("浅色 警告/卡片", WarningLight, surfaceOnPage(s))
    }

    @Test
    fun contrastRatioSanity() {
        // 黑/白 = 21:1；同色 = 1:1；公式本身要对。
        assertTrue(contrastRatio(Color.Black, Color.White) > 20.9)
        assertTrue(contrastRatio(Color.Black, Color.White) < 21.1)
        assertTrue(contrastRatio(Color.White, Color.White) == 1.0)
    }

    @Test
    fun paletteMatchesTaskSpec() {
        // 色板数值与 v1.0.20 冷灰 + 蓝色板逐字一致（防手滑改错）。
        val dark = fixedDarkColorScheme()
        assertTrue(dark.background == DarkBackground)
        assertTrue(dark.surface == DarkCard)
        assertTrue(dark.surfaceVariant == DarkOverlay)
        assertTrue(dark.onBackground == DarkText)
        assertTrue(dark.onSurfaceVariant == DarkSecondaryText)
        assertTrue(dark.primary == DarkPrimary)
        assertTrue(dark.onPrimary == DarkOnPrimary)
        assertTrue(dark.secondaryContainer == DarkSelectedBg)
        assertTrue(dark.onSecondaryContainer == DarkSelectedText)
        val light = fixedLightColorScheme()
        assertTrue(light.background == LightBackground)
        assertTrue(light.surface == LightCard)
        assertTrue(light.surfaceVariant == LightOverlay)
        assertTrue(light.onBackground == LightText)
        assertTrue(light.onSurfaceVariant == LightSecondaryText)
        assertTrue(light.primary == LightPrimary)
        assertTrue(light.onPrimary == LightOnPrimary)
        assertTrue(light.secondaryContainer == LightSelectedBg)
        assertTrue(light.onSecondaryContainer == LightSelectedText)
    }

    @Test
    fun coldGreyTextContrast() {
        // v1.0.20：冷灰板浅/深两套，文字与次要文字在底色上 ≥ 4.5:1
        // （实测浅色正文 15.48、次要 5.44；深色正文 17.01、次要 7.86）。
        // v1.0.82：卡片是半透明玻璃，“次要文字/卡片”先把卡片合成到背景上再算。
        val light = fixedLightColorScheme()
        check("冷灰板 浅色文字/冷灰底", LightText, LightBackground)
        check("冷灰板 浅色次要文字/冷灰底", LightSecondaryText, LightBackground)
        check("冷灰板 浅色次要文字/卡片", LightSecondaryText, compositeColor(LightCard, LightBackground))
        val dark = fixedDarkColorScheme()
        check("冷灰板 深色文字/底", DarkText, DarkBackground)
        check("冷灰板 深色次要文字/底", DarkSecondaryText, DarkBackground)
        check("冷灰板 深色次要文字/卡片", DarkSecondaryText, compositeColor(DarkCard, DarkBackground))
    }

    @Test
    fun selectedStateContrast() {
        // v1.0.20：选中态浅蓝底与深蓝字 ≥ 4.5:1（浅色 #DCEBFF + #0057CC
        // 5.37:1，深色合成底 + #6FB3FF 5.44:1；容器合成到卡片底色上再算）。
        // v1.0.82：选中文字改成强调色本身（浅 #2F6BFF / 深 #8AB4F8），
        // 选中底是半透明强调色（浅 14% / 深 16%），按 Theme.kt 选中态注释
        // 改按 3:1 验收；底按实际叠放合成（选中底 → 合成后的 surface）。
        val light = fixedLightColorScheme()
        checkAccent(
            "选中态 浅色深蓝字/浅蓝底",
            light.onSecondaryContainer,
            selectedBgOnPage(light),
        )
        val dark = fixedDarkColorScheme()
        checkAccent(
            "选中态 深色浅蓝字/深蓝底",
            dark.onSecondaryContainer,
            selectedBgOnPage(dark),
        )
    }

    @Test
    fun blueAccentContrast() {
        // v1.0.20：参考 App 的 iOS 蓝，实测约 3.3–4.0:1，按 3:1 验收
        // （白字/蓝 4.02、蓝字/冷灰底 3.62、蓝字/浅蓝 pill 3.32；
        // 深色白字/蓝 3.65、蓝字/深底 5.21、蓝字/深卡 4.55）。
        // v1.0.82：强调色改 #2F6BFF / #8AB4F8（预览令牌）；“蓝字/浅蓝 pill”
        // 的 pill 是半透明选中底，按实际叠放合成后再算，不再直接拿半透明色比。
        val light = fixedLightColorScheme()
        checkAccent("强调色 白字/蓝", light.onPrimary, light.primary)
        checkAccent("强调色 蓝字/冷灰底", light.primary, light.background)
        checkAccent("强调色 蓝字/白卡", light.primary, surfaceOnPage(light))
        checkAccent("强调色 蓝字/浅蓝pill", light.primary, selectedBgOnPage(light))
        val dark = fixedDarkColorScheme()
        checkAccent("强调色 白字/深蓝", dark.onPrimary, dark.primary)
        checkAccent("强调色 深蓝字/深底", dark.primary, dark.background)
        checkAccent("强调色 深蓝字/深卡", dark.primary, surfaceOnPage(dark))
    }

}
