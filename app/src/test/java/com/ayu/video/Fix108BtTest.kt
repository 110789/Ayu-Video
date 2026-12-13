package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Test

/** v1.0.108 磁力文件选择。 */
class Fix108BtTest {
    @Test fun pickLargestVideo() {
        assertEquals(1, BtEngine.pickVideoFile(listOf("a.txt","b.mkv","c.mp4"), listOf(10L,900L,500L)))
    }
    @Test fun pickLargestWhenNoVideo() {
        assertEquals(0, BtEngine.pickVideoFile(listOf("a.bin","b.bin"), listOf(900L,10L)))
    }
    @Test fun empty() { assertEquals(-1, BtEngine.pickVideoFile(emptyList(), emptyList())) }
}
