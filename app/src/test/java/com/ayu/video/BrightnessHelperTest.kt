package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.16 P0-2：BrightnessHelper（亮度基线/增量换算）测试。
 * helper 是纯函数、无 Android 依赖、无写副作用：进场不改亮度就靠这一点
 * （读 window 在 PlayerScreen 接线处，进场不调 applyBrightness，见接线注释）。
 */
class BrightnessHelperTest {

    @Test
    fun baseline_prefersWindowValue() {
        // 窗口已设定亮度时以它为准（比如用户上次手势调到了 0.3）。
        assertEquals(0.3f, BrightnessHelper.resolveBaseline(0.3f, 38), 0.001f)
        assertEquals(0.9f, BrightnessHelper.resolveBaseline(0.9f, 255), 0.001f)
    }

    @Test
    fun baseline_followsSystemWhenWindowIsMinusOne() {
        // 窗口 -1 = 跟随系统：系统 38/255（晚上很暗）时基线就是 0.149，不是 0.6。
        assertEquals(38f / 255f, BrightnessHelper.resolveBaseline(-1f, 38), 0.001f)
        assertEquals(128f / 255f, BrightnessHelper.resolveBaseline(-1f, 128), 0.001f)
        assertEquals(1f, BrightnessHelper.resolveBaseline(-1f, 255), 0.001f)
    }

    @Test
    fun baseline_doesNotJumpToPointSix() {
        // 回归：晚上系统亮度 0.15 时，进场基线必须是 0.15 附近，绝不能跳到 0.6。
        val base = BrightnessHelper.resolveBaseline(-1f, 38)
        assertTrue("基线应接近系统亮度 0.15，实际 $base", base < 0.2f)
        assertTrue(base > 0.1f)
    }

    @Test
    fun delta_isRelativeToBaseline_noJump() {
        // 手势增量按基线算：从 0.15 上滑 +0.1 → 0.25，不是跳到 0.6/0.7。
        assertEquals(0.25f, BrightnessHelper.applyDelta(0.15f, 0.1f), 0.001f)
        assertEquals(0.1f, BrightnessHelper.applyDelta(0.15f, -0.2f), 0.001f)
        assertEquals(1f, BrightnessHelper.applyDelta(0.9f, 0.5f), 0.001f)
    }

    @Test
    fun resolveBaseline_isPure_noSideEffect() {
        // 纯函数：同样输入反复调结果一致、没有内部状态（进场调它不会改任何亮度）。
        val a = BrightnessHelper.resolveBaseline(-1f, 38)
        val b = BrightnessHelper.resolveBaseline(-1f, 38)
        val c = BrightnessHelper.resolveBaseline(0.3f, 38)
        assertEquals(a, b, 0f)
        assertEquals(0.3f, c, 0.001f)
        // 再调一次 -1 仍是系统值，不受之前窗口值调用的影响。
        assertEquals(a, BrightnessHelper.resolveBaseline(-1f, 38), 0f)
    }

    @Test
    fun percentText() {
        assertEquals("15%", BrightnessHelper.percentText(0.15f))
        assertEquals("100%", BrightnessHelper.percentText(1f))
    }
}
