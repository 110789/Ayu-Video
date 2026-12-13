package com.ayu.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Fix114Test {
    @Test fun restoreBarsOnNonPlayerPortrait() {
        assertTrue(shouldRestoreSystemBars(screenIsPlayer = false, isLandscape = false))
    }
    @Test fun noRestoreOnPlayerOrLandscape() {
        assertFalse(shouldRestoreSystemBars(screenIsPlayer = true, isLandscape = false))
        assertFalse(shouldRestoreSystemBars(screenIsPlayer = false, isLandscape = true))
        assertFalse(shouldRestoreSystemBars(screenIsPlayer = true, isLandscape = true))
    }
    @Test fun exitFullscreenShowsBarsAndResetsBehavior() {
        val src = File("src/main/java/com/ayu/video/PlayerScreen.kt").readText()
        assertTrue(src.contains("BEHAVIOR_DEFAULT"))
        assertTrue(src.contains("BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE"))
    }
    @Test fun moduleCardSwitchRestored() {
        val src = File("src/main/java/com/ayu/video/SettingsScreens.kt").readText()
        assertTrue(src.contains("Switch(checked = checked, onCheckedChange = onCheckedChange)"))
    }
    @Test fun rootBackNotIntercepted() {
        assertTrue(resolveBackAction(false, "main", true) == BackAction.NONE)
    }
}
