package com.ayu.video

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Test

/** v1.0.122 KSU 轮廓：只换表面语言，排版/播放/解析不动。 */
class Fix122Test {
    @Test fun ksuLightSurface() {
        assertEquals(Color(0xFFF7F7F7), LightBackground)
        assertEquals(Color.White, LightCard)
        assertEquals(Color.White, LightGlassCard)
        assertEquals(Color.White, LightGlassNav)
        assertEquals(Color.Transparent, LightGlassBorder)
        assertEquals(Color.Transparent, LightNavBorder)
        assertEquals(Color(0xFF111111), LightText)
        assertEquals(Color(0xFF66666C), LightSecondaryText)
        assertEquals(Color(0xFF2F6BFF), LightPrimary)
    }
    @Test fun ksuDarkSurface() {
        assertEquals(Color.Black, DarkBackground)
        assertEquals(Color(0xFF1F1F22), DarkCard)
        assertEquals(Color(0xFF1F1F22), DarkGlassCard)
        assertEquals(Color(0xFF1F1F22), DarkGlassNav)
        assertEquals(Color.Transparent, DarkGlassBorder)
        assertEquals(Color.Transparent, DarkNavBorder)
        assertEquals(Color.White, DarkText)
        assertEquals(Color(0xFFA7A7AD), DarkSecondaryText)
    }
    @Test fun dialogsOpaque() {
        assertEquals(Color.White, dialogContainerColor(false))
        assertEquals(Color(0xFF1F1F22), dialogContainerColor(true))
        assertEquals(1f, dialogContainerColor(false).alpha)
        assertEquals(1f, dialogContainerColor(true).alpha)
    }
    @Test fun unifiedSchemeSlotsOpaque() {
        val light = fixedLightColorScheme(); val dark = fixedDarkColorScheme()
        assertEquals(Color.White, light.surfaceContainerHigh)
        assertEquals(Color(0xFFEFEFF2), light.surfaceContainerHighest)
        assertEquals(Color(0xFF1F1F22), dark.surfaceContainerHigh)
        assertEquals(Color(0xFF2A2A2E), dark.surfaceContainerHighest)
        assertEquals(Color.Transparent, light.surfaceTint)
        assertEquals(Color.Transparent, dark.surfaceTint)
        assertEquals(1f, LightSelectedBg.alpha)
        assertEquals(1f, DarkSelectedBg.alpha)
    }
    @Test fun playerOverlayUnchanged() {
        assertEquals(Color(0x6B0E1022), VideoGlassFill)
        assertEquals(Color(0x38FFFFFF), VideoGlassBorder)
    }
}
