package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** v1.0.109：JAR 卡删除、Thunder 上游、横屏返回强制重挂 surface。 */
class Fix109Test {

    @Test fun modules_noJarCard_thunderPresent() {
        val ids = ModuleUpdate.MODULES.map { it.id }
        assertEquals(listOf("quickjs", "python", "node", "thunder"), ids)
    }

    @Test fun thunderUpstream_frostwireMaven() {
        val url = UpstreamUpdate.defaultUpstreamUrl("thunder")
        assertTrue(url.contains("dl.frostwire.com/maven/com/frostwire/jlibtorrent-android"))
        assertTrue(url.endsWith("maven-metadata.xml"))
        // 上游最新与内置一致时不报更新
        assertEquals(
            0,
            UpstreamUpdate.compareVersions("2.1.3.3", "2.1.3.3"),
        )
        assertTrue(UpstreamUpdate.compareVersions("2.1.4.0", "2.1.3.3") > 0)
    }

    @Test fun forceReattach_wiredInEnginesAndPlayer() {
        val engines = File("src/main/java/com/ayu/video/Engines.kt").readText()
        val exo = File("src/main/java/com/ayu/video/ExoEngine.kt").readText()
        val player = File("src/main/java/com/ayu/video/PlayerScreen.kt").readText()
        assertTrue(engines.contains("override fun forceReattachSurface"))
        assertTrue(exo.contains("override fun forceReattachSurface"))
        assertTrue(player.contains("currentEngine.forceReattachSurface(tv)"))
        assertTrue(player.contains("if (!isLandscape && embedded)"))
    }

    @Test fun loadingSpeed_offsetAboveProgress() {
        // v1.0.110：整体上移 hack 已撤，改顶/中/底分区（见 Fix110Test）
        val player = File("src/main/java/com/ayu/video/PlayerScreen.kt").readText()
        assertTrue(player.contains("loadingZoneTopDp(embedded)"))
        assertTrue(!player.contains("(-36).dp"))
    }
}
