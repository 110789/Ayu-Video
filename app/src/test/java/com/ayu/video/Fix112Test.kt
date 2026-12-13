package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class Fix112Test {
    @Test fun wildcardMatchCaseAndAlias() {
        val d = listOf(
            "Lcom/github/catvod/spider/KAN_360;",
            "Lcom/github/catvod/spider/Other;",
            "Lcom/example/Kan360;",
        )
        val hits = JarAutoSearch.matchClassNames(d, "csp_Kan360")
        assertEquals("com.github.catvod.spider.KAN_360", hits.first())
        assertTrue(hits.contains("com.example.Kan360"))
        assertTrue(JarAutoSearch.matchClassNames(d, "csp_NoSuch").isEmpty())
    }

    @Test fun candidatePoolExpanded() {
        val urls = JarAutoSearch.BUILTIN_JARS.map { it.url }
        assertTrue(urls.any { it.endsWith("/jar/xc.jar") })
        assertTrue(urls.any { it.endsWith("/pg.jar") })
        assertEquals(urls.size, urls.toSet().size)
    }

    @Test fun notFoundConciseAndManualRecheck() {
        val msg = JarAutoSearch.notFoundMessage(13)
        assertTrue(msg.contains("13"))
        assertFalse(msg.contains("http"))
        val store = File("src/main/java/com/ayu/video/Store.kt").readText()
        assertTrue(store.contains("invalidateJarNegativeCache"))
        assertFalse(store.contains("24 小时内已查过、候选未变，未重查；试过"))
    }

    @Test fun cacheCategoriesEssentialRetained() {
        val store = File("src/main/java/com/ayu/video/Store.kt").readText()
        for (id in listOf("module", "poster", "parse", "bt")) {
            assertTrue(store.contains("\"$id\""))
        }
        val settings = File("src/main/java/com/ayu/video/SettingsScreens.kt").readText()
        assertTrue(settings.contains("一键清理非必要"))
        assertFalse(settings.contains("setCacheEnabled"))
    }

    @Test fun toolbarBOneLineSmall() {
        val src = File("src/main/java/com/ayu/video/SettingsScreens.kt").readText()
        assertTrue(src.contains("删未通过"))
        assertTrue(src.contains("通/"))
        assertTrue(src.contains("height(36.dp)"))
    }
}
