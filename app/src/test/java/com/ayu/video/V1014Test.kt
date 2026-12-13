package com.ayu.video

import java.io.File
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.14 单元测试（纯 JVM）：
 * - P0-1 只读加载：markReadOnly / isWritable / ensureLoadable（文件级，
 *   POSIX 权限位核对——root 下 canWrite() 不可靠）；状态文案不再把
 *   “jar 已就绪”说成“已加载”（Loaded 才是真加载成功）。
 * - P0-2 图片配置：真实的饭太硬 /tv 响应（app/src/test/resources/
 *   fty_tv.bin，2026-12-06 从 http://www.饭太硬.net/tv 拉的 JPEG +
 *   Base64 尾巴）端到端解析；合成 JPEG 取尾；AES-CBC 按公开方案
 *   （FanchangWang/tvbox_config decrypt.py :: try_aes_cbc）加解密
 *   往返；拉到 HTML 给明确报错。
 *
 * 沙箱没有 Android 运行时，DexClassLoader 真加载那一步 JVM 测不了——
 * 见汇报：只读置位与 codeCacheDir 优化目录是代码级保证 + 本文件
 * 的文件级单测，真加载链（下载→置只读→加载→实例化→homeContent）
 * 列进 PJZ110 确认清单。
 */
class V1014Test {

    private fun resourceBytes(name: String): ByteArray =
        javaClass.classLoader!!.getResource(name)!!.readBytes()

    // ---------- P0-2：饭太硬 /tv 图片配置端到端 ----------

    @Test
    fun ftyJpegConfigParsesEndToEnd() {
        val bytes = resourceBytes("fty_tv.bin")
        // 文件本身就是 JPEG（FFD8 开头），18399 字节
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
        val tail = BoxConfigParser.extractJpegTail(bytes)
        assertNotNull(tail)
        // v1.0.43 P2-0：parseBytes 已删（生产零调用），JPEG 尾巴 + parse
        // 两步组合就是它原来做的事。
        val cfg = BoxConfigParser.parse(tail!!)
        assertNull(cfg.error)
        // 50 个站，全是 type 3 爬虫源；其中 47 个 csp_ 蜘蛛 + 3 个 drpy JS
        // （虎牙/斗鱼/兔小贝，api 是 drpy2.min.js——JS 蜘蛛本 App 暂不支持，
        // 见 unusableReasonFor；之前写“全是 csp_”是错的，实测纠正）
        assertEquals(50, cfg.sites.size)
        assertTrue(cfg.sites.all { it.type == 3 })
        assertEquals(47, cfg.sites.count { it.api.startsWith("csp_") })
        assertEquals(3, cfg.sites.count { it.api.endsWith(".js") })
        assertEquals("csp_DouDouGuard", cfg.sites[0].api)
        assertEquals("片单┃ <Fix AI>", cfg.sites[0].name)
        // spider 字段指向 jpg + md5（不是 .jar 链接）
        assertTrue(cfg.spider.startsWith("https://xiuxiu-pro-new.meitudata.com/posters/"))
        assertTrue(cfg.spider.contains(";md5;"))
        assertEquals("a9d8ba6bf7504911dd5f7ad01f4efad8", SpiderJarSpec.split(cfg.spider)!!.md5)
        assertEquals(5, cfg.lives.size)
        assertEquals(0, cfg.parses.size)
    }

    @Test
    fun jpegTailExtractionSynthetic() {
        val innerJson = "{\"spider\":\"\",\"sites\":[{\"key\":\"s1\",\"name\":\"合成站\",\"type\":1,\"api\":\"https://example.com/api/\"}],\"parses\":[],\"lives\":[]}"
        val b64 = java.util.Base64.getEncoder().encodeToString(innerJson.toByteArray(Charsets.UTF_8))
        val tail = "abcd1234**$b64"
        // 合成 JPEG：FFD8 + 10 字节图片数据 + FFD9 + 尾巴
        val fake = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) +
            ByteArray(10) { 0x11 } +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte()) +
            tail.toByteArray(Charsets.UTF_8)
        assertEquals(tail, BoxConfigParser.extractJpegTail(fake))
        // v1.0.43 P2-0：parseBytes 已删（生产零调用），此处直接测
        // extractJpegTail + parse 两步组合。
        val cfg = BoxConfigParser.parse(tail)
        assertNull(cfg.error)
        assertEquals(1, cfg.sites.size)
        assertEquals("合成站", cfg.sites[0].name)
    }

    @Test
    fun jpegTailReturnsNullForNonJpeg() {
        assertNull(BoxConfigParser.extractJpegTail("{\"sites\":[]}".toByteArray(Charsets.UTF_8)))
        // JPEG 但 FFD9 后没有内容
        val noTail = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0xFF.toByte(), 0xD9.toByte())
        assertNull(BoxConfigParser.extractJpegTail(noTail))
    }

    // ---------- P0-2：AES-CBC（公开方案往返） ----------

    /** 按 FanchangWang decrypt.py 的 try_aes_cbc 方案反向加密：外层是
     * "$#" + key + "#$" + 密文 hex + 13 字符 IV 的整段 hex。 */
    /** 按公开方案（FanchangWang/tvbox_config decrypt.py::try_aes_cbc）拼一个
     *  AES-CBC 配置做往返测试。注意载荷是“混合 hex”，不是把整段 inner 再 hex
     *  编码一次：外层 = hex("$#") + hex(key) + hex("#$") + ctHex + hex(iv)，
     *  其中 ctHex 是密文本身的 hex；解密时直接取外层 hex 里 "#$"(2324) 之后、
     *  末尾 26 字符（iv 的 hex）之前的子串做 bytes.fromhex。旧版测试把
     *  inner（含 ctHex 字符串）整体 hex 编码，等于把 ctHex 双重编码，
     *  切出来的根本不是密文，解密报 BadPadding——这是测试的错，不是解密代码的错。 */
    private fun aesPayloadHex(plainJson: String, keyStr: String, ivStr: String): String {
        val key = (keyStr.toByteArray(Charsets.UTF_8) + ByteArray(16 - keyStr.length) { '0'.code.toByte() })
        val iv = (ivStr.toByteArray(Charsets.UTF_8) + ByteArray(16 - ivStr.length) { '0'.code.toByte() })
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        val ct = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        val ctHex = ct.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        // 注意："%02x".format(字节) 在字节 >= 0x80 时会按有符号 long 展开成
        // "ffffffff…"（Java Formatter 对 Byte 做符号扩展），必须先 & 0xFF。
        val keyHex = keyStr.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val ivHex = ivStr.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "2423" + keyHex + "2324" + ctHex + ivHex // 2423="$#", 2324="#$"
    }

    private val smallConfigJson =
        "{\"spider\":\"\",\"sites\":[{\"key\":\"a\",\"name\":\"AES站\",\"type\":1,\"api\":\"https://example.com/api/\"}],\"parses\":[],\"lives\":[]}"

    @Test
    fun aesCbcRoundTrip() {
        val hex = aesPayloadHex(smallConfigJson, "testkey123", "iv12345678901")
        assertTrue(hex.startsWith("2423"))
        val cfg = BoxConfigParser.parse(hex)
        assertNull(cfg.error)
        assertEquals(1, cfg.sites.size)
        assertEquals("AES站", cfg.sites[0].name)
        assertEquals("https://example.com/api/", cfg.sites[0].api)
    }

    @Test
    fun aesCbcCorruptedGivesErrorNotCrash() {
        val hex = aesPayloadHex(smallConfigJson, "testkey123", "iv12345678901")
        // 改密文中间一位 hex：解密出乱码 / 填充错，不应抛异常，只报错
        val mid = hex.length / 2
        val corrupted = hex.substring(0, mid) + (if (hex[mid] == '0') '1' else '0') + hex.substring(mid + 1)
        val cfg = BoxConfigParser.parse(corrupted)
        assertNotNull(cfg.error)
        assertEquals(0, cfg.sites.size)
    }

    @Test
    fun htmlConfigGivesSpecificError() {
        val cfg = BoxConfigParser.parse("<html><head><title>301 Moved Permanently</title></head></html>")
        assertNotNull(cfg.error)
        assertTrue(cfg.error!!.contains("网页"))
    }

    // ---------- P0-1：只读加载（文件级） ----------

    @Test
    fun markReadOnlyMakesFileNotWritable() {
        val tmp = File.createTempFile("spider-test-", ".jar")
        try {
            tmp.writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x01))
            assertTrue(SpiderJarLoader.isWritable(tmp))
            assertTrue(SpiderJarLoader.markReadOnly(tmp))
            assertFalse(SpiderJarLoader.isWritable(tmp))
            // 置只读后 ensureLoadable 不抛错
            SpiderJarLoader.ensureLoadable(tmp)
        } finally {
            tmp.setWritable(true)
            tmp.delete()
        }
    }

    @Test
    fun statusTextDoesNotClaimLoadedForOk() {
        val ok = SpiderJarLoader.JarStatus.Ok(File("/tmp/x.jar"), null)
        val okText = SpiderJarLoader.statusText(ok)
        // Ok 只是 jar 文件已下载、未验证加载，绝不能再写“已加载”、
        // 也不能写成读起来像可用的“已就绪（待加载验证）”（v1.0.16 P1 改文案）。
        assertFalse(okText.contains("已加载"))
        assertTrue(okText.contains("未验证加载"))
        assertEquals("已加载可用", SpiderJarLoader.statusText(SpiderJarLoader.JarStatus.Loaded))
    }
}
