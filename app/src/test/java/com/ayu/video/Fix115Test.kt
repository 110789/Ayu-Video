package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.0.115 软件内更新：GitHub Release 解析纯函数。 */
class Fix115Test {

    @Test
    fun parseRelease_picksApkAsset() {
        val json = """
        {"tag_name":"v1.0.117","name":"Ayu-Video v1.0.117","body":"notes",
         "assets":[
           {"name":"source.zip","browser_download_url":"https://example.com/s.zip","size":10},
           {"name":"Ayu-Video-v1.0.117.apk","browser_download_url":"https://github.com/110789/Ayu-Video/releases/download/v1.0.117/Ayu-Video-v1.0.117.apk","size":43287736,"digest":"sha256:ABCDEF"}
         ]}
        """.trimIndent()
        val rel = AppUpdate.parseRelease(json)
        assertEquals("1.0.117", rel.version)
        assertEquals("Ayu-Video-v1.0.117.apk", rel.apkName)
        assertEquals(43287736L, rel.apkSize)
        assertEquals("abcdef", rel.apkSha256)
        assertTrue(rel.hasUpdate)
    }

    @Test
    fun parseRelease_noApkThrows() {
        var threw = false
        try {
            AppUpdate.parseRelease("""{"tag_name":"v9.9.9","assets":[]}""")
        } catch (e: Exception) { threw = true }
        assertTrue(threw)
    }

    @Test
    fun parseRelease_sameVersionNoUpdate() {
        val json = """
        {"tag_name":"v${BuildConfig.VERSION_NAME}","assets":[
          {"name":"a.apk","browser_download_url":"https://example.com/a.apk","size":1}]}
        """.trimIndent()
        assertTrue(!AppUpdate.parseRelease(json).hasUpdate)
    }
}
