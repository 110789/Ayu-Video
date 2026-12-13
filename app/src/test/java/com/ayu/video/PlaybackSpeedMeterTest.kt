package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.40 播放器实时网速表（纯 JVM）。
 * - formatSpeed：单位与一位小数；
 * - 窗口算术：2 秒窗口内的采样按 total*1000/2000 折算，reset 后归零。
 */
class PlaybackSpeedMeterTest {

    @Test
    fun formatSpeed_units() {
        assertEquals("", PlaybackSpeedMeter.formatSpeed(0))
        assertEquals("", PlaybackSpeedMeter.formatSpeed(-5))
        assertEquals("512 B/s", PlaybackSpeedMeter.formatSpeed(512))
        assertEquals("1.5 KB/s", PlaybackSpeedMeter.formatSpeed(1536))
        assertEquals("850.0 KB/s", PlaybackSpeedMeter.formatSpeed(850 * 1024))
        assertEquals("2.5 MB/s", PlaybackSpeedMeter.formatSpeed((2.5 * 1024 * 1024).toLong()))
    }

    @Test
    fun bytesPerSecond_twoSecondWindow() {
        PlaybackSpeedMeter.reset()
        assertEquals(0, PlaybackSpeedMeter.bytesPerSecond())
        PlaybackSpeedMeter.addBytes(4096)
        // 2 秒窗口：4096 字节 → 4096*1000/2000 = 2048 B/s。
        assertEquals(2048, PlaybackSpeedMeter.bytesPerSecond())
        PlaybackSpeedMeter.reset()
        assertEquals(0, PlaybackSpeedMeter.bytesPerSecond())
    }

    @Test
    fun bytesPerSecond_expiredSamplesDropOut() {
        PlaybackSpeedMeter.reset()
        PlaybackSpeedMeter.addBytes(4096)
        // 3 秒保留期之外：采样已过期，速度归零。
        assertEquals(0, PlaybackSpeedMeter.bytesPerSecond(nowMs = System.currentTimeMillis() + 4000))
        PlaybackSpeedMeter.reset()
    }

    @Test
    fun uidBytesPerSecond_delta() {
        // v1.0.41 UID 兜底：1000 字节 / 500ms → 2000 B/s；1MB / 1s → 1MB/s。
        assertEquals(2000, PlaybackSpeedMeter.uidBytesPerSecond(1000, 0, 2000, 500))
        assertEquals(1024 * 1024, PlaybackSpeedMeter.uidBytesPerSecond(0, 1000, 1024 * 1024, 2000))
        assertEquals(0, PlaybackSpeedMeter.uidBytesPerSecond(5000, 0, 5000, 500))
    }

    @Test
    fun uidBytesPerSecond_invalidSamples() {
        // 不支持（-1）、时间没前进、字节回落，都返回 0，不显示假速度。
        assertEquals(0, PlaybackSpeedMeter.uidBytesPerSecond(-1, 0, 1000, 500))
        assertEquals(0, PlaybackSpeedMeter.uidBytesPerSecond(1000, 500, 2000, 500))
        assertEquals(0, PlaybackSpeedMeter.uidBytesPerSecond(2000, 0, 1000, 500))
        assertEquals(0, PlaybackSpeedMeter.uidBytesPerSecond(1000, 0, 2000, -100))
    }
}
