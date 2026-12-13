package com.ayu.video

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * v1.0.82 玻璃回归：液态玻璃令牌值（与预览
 * quan-neng-ying-shi-ye-tai-bo-li-ui-yu-lan 对表）+ 直播信息卡明暗同值。
 * 令牌改了这里先败——玻璃色只在 Theme.kt 定义，改一处就要同步改预览与本单测。
 */
class Fix82Test {

    @Test
    fun glassTokens_light() {
        // 预览 --glass 浅色：白 52%（卡）、上亮 68% / 下透 34%、描边浅灰。
        // v1.0.83：浅色整页底改纯白，白 65% 描边在白底上看不见，描边改浅灰
        // rgba(60,60,67,0.12)；卡/渐变填充与次要文字不动。
        assertEquals(Color(0x85FFFFFF), LightGlassCard)
        assertEquals(Color(0xADFFFFFF), LightGlassTop)
        assertEquals(Color(0x57FFFFFF), LightGlassBottom)
        assertEquals(Color(0x1F3C3C43), LightGlassBorder)
        assertEquals(Color(0x9E1C2440), LightGlassSub)
    }

    @Test
    fun glassTokens_dark() {
        // 预览 --glass 深色：白 10%（卡）、上亮 16% / 下透 7%、描边白 18%。
        assertEquals(Color(0x1AFFFFFF), DarkGlassCard)
        assertEquals(Color(0x29FFFFFF), DarkGlassTop)
        assertEquals(Color(0x12FFFFFF), DarkGlassBottom)
        assertEquals(Color(0x2EFFFFFF), DarkGlassBorder)
        assertEquals(Color(0xA8E2E8FF), DarkGlassSub)
    }

    @Test
    fun glassTokens_videoGlass() {
        // 预览 .vglass（压在视频上的深色玻璃）：rgba(14,16,34,0.42) + 白 22% 描边。
        assertEquals(Color(0x6B0E1022), VideoGlassFill)
        assertEquals(Color(0x38FFFFFF), VideoGlassBorder)
        assertEquals(VideoGlassFill, PlayerGlassBackground)
    }

    @Test
    fun glassTokens_pageGradientAndRadius() {
        // 深色仍是深蓝紫四档渐变底；卡圆角 20dp、弹窗 24dp。
        // v1.0.83：浅色整页底改纯白，不再有蓝紫渐变，LightGradientStops 已删除。
        assertEquals(Color.White, LightBackground)
        assertEquals(
            listOf(Color(0xFF0D1440), Color(0xFF1A1250), Color(0xFF2A1160), Color(0xFF33135F)),
            DarkGradientStops,
        )
        assertEquals(20.dp, GlassCardRadius)
        assertEquals(24.dp, GlassSheetRadius)
    }

    @Test
    fun glassPalettes_lightAndDarkDiffer() {
        // 两套主题仍是两套调色板（只直播信息卡不跟主题，见下）。
        val light = appGlassPalette(false)
        val dark = appGlassPalette(true)
        assertNotEquals(light, dark)
        assertEquals(LightGlassTop, light.top)
        assertEquals(DarkGlassTop, dark.top)
        assertEquals(LightGlassSub, light.sub)
        assertEquals(DarkGlassSub, dark.sub)
    }

    @Test
    fun livePanelColors_lightEqualsDark() {
        // v1.0.82：节目信息卡浮在视频上，两套主题都返回同一套深色玻璃值。
        val light = livePanelColors(false)
        val dark = livePanelColors(true)
        assertEquals(light, dark)
        assertEquals(VideoGlassFill, light.backgroundTop)
        assertEquals(VideoGlassFill, light.backgroundBottom)
        assertEquals(Color.White, light.text)
        assertEquals(DarkPrimary, light.accent)
        assertEquals(VideoGlassBorder, light.border)
        assertEquals(VideoGlassBorder, light.divider)
    }
}
