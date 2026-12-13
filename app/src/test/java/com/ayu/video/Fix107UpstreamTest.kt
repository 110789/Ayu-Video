package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream

/** v1.0.107 模块跟上游：版本比对与上游元数据解析。 */
class Fix107UpstreamTest {

    @Test fun compareVersions_basic() {
        assertTrue(UpstreamUpdate.compareVersions("0.10.0", "0.9.2") > 0)
        assertEquals(0, UpstreamUpdate.compareVersions("18.20.4-2", "18.20.4-2"))
        assertTrue(UpstreamUpdate.compareVersions("18.20.5-1", "18.20.4-2") > 0)
        assertTrue(UpstreamUpdate.compareVersions("17.2.0", "17.10.0") < 0)
    }

    @Test fun parseMavenLatest_releaseFirst() {
        val xml = "<metadata><versioning><latest>1.0</latest><release>0.9.2</release></versioning></metadata>"
        assertEquals("0.9.2", UpstreamUpdate.parseMavenLatest(xml))
        assertEquals("1.0", UpstreamUpdate.parseMavenLatest("<latest>1.0</latest>"))
        assertEquals("", UpstreamUpdate.parseMavenLatest("<x/>"))
    }

    @Test fun parseNpmLatest_fields() {
        val json = """{"version":"18.20.4-2","dist":{"tarball":"https://x/y.tgz","integrity":"sha512-abc"}}"""
        val (v, url, integrity) = UpstreamUpdate.parseNpmLatest(json)
        assertEquals("18.20.4-2", v)
        assertEquals("https://x/y.tgz", url)
        assertEquals("sha512-abc", integrity)
    }

    @Test fun extractLibnode_arm64Only() {
        fun tarEntry(name: String, data: ByteArray): ByteArray {
            val header = ByteArray(512)
            name.toByteArray().copyInto(header)
            val sizeOctal = data.size.toString(8).padStart(11, '0')
            sizeOctal.toByteArray().copyInto(header, 124)
            val padded = ByteArray(((data.size + 511) / 512) * 512)
            data.copyInto(padded)
            return header + padded
        }
        val tar = tarEntry("package/android/lib/arm64-v8a/libnode.so", byteArrayOf(1, 2, 3)) +
            ByteArray(1024)
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(tar) }
        val so = UpstreamUpdate.extractLibnode(out.toByteArray())
        assertTrue(so != null && so.contentEquals(byteArrayOf(1, 2, 3)))
        val empty = ByteArrayOutputStream()
        GZIPOutputStream(empty).use { it.write(ByteArray(1024)) }
        assertNull(UpstreamUpdate.extractLibnode(empty.toByteArray()))
    }

    @Test fun upstream_hasUpdate() {
        val up = UpstreamUpdate.Upstream("quickjs", "0.9.2", "0.10.0", "https://x")
        assertTrue(up.hasUpdate)
        val same = UpstreamUpdate.Upstream("node", "18.20.4-2", "18.20.4-2", "https://x")
        assertTrue(!same.hasUpdate)
    }
}
