package com.ayu.video

import java.net.InetAddress
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.81 单测（纯函数与本地可控链路，不走真实网络）。
 *
 * - (1) 多线路播放回归：DoH 预算饿死（v1.0.80 引入）——lookupViaDoh
 *   里一家挂住的服务商（Google 在国内常慢/不通）能把整个 6 秒预算吃
 *   光，后面的 doh.pub 再也没机会试；播放地址的 DNS 在竞速路（系统 DNS
 *   超 400ms 即并行 DoH）被饿死后全部线路验活失败、多线路无法播放。
 *   修法是每家只拿剩余预算的公平份额（剩余 / 剩下的家数），挂住也只
 *   烧自己那份；假客户端复现“阿里快失败 + Google 挂 4 秒 + 腾讯有答
 *   案”，旧行为返回空、新行为必须拿到腾讯的答案。
 *   另锁死多线路详情在去重后的完整性：单条详情（vod_play_from /
 *   vod_play_url 里 $$$ 分线路）过 parseResp + dedupe 后两条线路与
 *   各集地址一个不少（去重只去整条重复条目，不动线路内字段）。
 */
class Fix81Test {

    @After
    fun tearDown() {
        // 别把服务商选择留给别的测试：默认阿里。
        AppDns.dohProvider = AppDns.DohProvider.ALIDNS
    }

    // ---------- (1) DoH：挂住的一家不许饿死后面的 ----------

    /** 假 DoH 客户端：阿里快 500、Google 挂 4 秒才 500、Cloudflare 快 500、
     * 腾讯（doh.pub）立即给 A 记录 1.2.3.4。 */
    private fun starvingClient(): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        val req = chain.request()
        val host = req.url.host
        when (host) {
            "dns.google" -> {
                // 挂住的服务商：旧行为里这次请求的超时是整个剩余预算
                // （约 5.9 秒），4 秒睡完回 500，AAAA 再烧掉剩下的，
                // doh.pub 永无机会；新行为里它最多烧自己那份（约 1.5 秒，
                // call.timeout 到时 OkHttp 中断这次睡眠）。
                Thread.sleep(4_000L)
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(500).message("Error").body("".toResponseBody()).build()
            }
            "doh.pub" -> {
                val body = if (req.url.queryParameter("type") == "A") {
                    """{"Answer":[{"name":"example.test","type":1,"data":"1.2.3.4"}]}"""
                } else {
                    """{"Answer":[]}"""
                }
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(body.toResponseBody()).build()
            }
            else -> {
                // 阿里 / Cloudflare：快失败。
                Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                    .code(500).message("Error").body("".toResponseBody()).build()
            }
        }
    }.build()

    @Test
    fun lookupViaDoh_slowGoogleMustNotStarveDohPub() {
        AppDns.dohProvider = AppDns.DohProvider.ALIDNS
        val start = System.currentTimeMillis()
        val addrs = AppDns.lookupViaDoh("example.test", starvingClient(), budgetMs = 6_000L)
        val elapsed = System.currentTimeMillis() - start
        // 腾讯的答案必须拿到（旧行为：Google 烧光预算，返回空）。
        assertEquals(listOf(InetAddress.getByName("1.2.3.4")), addrs)
        // 不能把 6 秒预算烧光才回（新行为约 1.5 秒烧在 Google 那份上）。
        assertTrue("elapsed=$elapsed", elapsed < 5_500L)
    }

    @Test
    fun lookupViaDoh_slowSelectedProviderMustNotStarveRest() {
        // 选中的服务商本身挂住时也一样：其余三家照样轮到。
        AppDns.dohProvider = AppDns.DohProvider.GOOGLE
        val addrs = AppDns.lookupViaDoh("example.test", starvingClient(), budgetMs = 6_000L)
        assertEquals(listOf(InetAddress.getByName("1.2.3.4")), addrs)
    }

    // ---------- (3) 后台播放三档 ----------

    @Test
    fun backgroundMode_defaultIsAudio_notPip() {
        // 默认不是画中画（用户 2026-12-11：不要默认就是画中画）。
        assertEquals(BackgroundMode.AUDIO, AppSettings.normalizeBackgroundMode(null))
        assertEquals(BackgroundMode.AUDIO, AppSettings.normalizeBackgroundMode(""))
        assertEquals(BackgroundMode.AUDIO, AppSettings.normalizeBackgroundMode("bogus"))
        assertEquals(BackgroundMode.PIP, AppSettings.normalizeBackgroundMode("PIP"))
        assertEquals(BackgroundMode.OFF, AppSettings.normalizeBackgroundMode("OFF"))
    }

    @Test
    fun backgroundLeaveAction_modeMapsToBehaviour() {
        assertEquals(BackgroundLeaveAction.ENTER_PIP, backgroundLeaveAction(BackgroundMode.PIP))
        assertEquals(BackgroundLeaveAction.KEEP_AUDIO, backgroundLeaveAction(BackgroundMode.AUDIO))
        assertEquals(BackgroundLeaveAction.STOP, backgroundLeaveAction(BackgroundMode.OFF))
    }

    @Test
    fun backgroundModeLabel_chinese() {
        assertEquals("画中画", backgroundModeLabel(BackgroundMode.PIP))
        assertEquals("后台音频", backgroundModeLabel(BackgroundMode.AUDIO))
        assertEquals("关闭", backgroundModeLabel(BackgroundMode.OFF))
    }

    // ---------- (1) 多线路详情：去重后线路与集地址完整 ----------

    @Test
    fun multiLineDetail_survivesDedupeInParseResp() {
        // 豪华源形态：单条详情，vod_play_from / vod_play_url 里 $$$ 分线路，
        // 线路内 # 分集、$ 分集名与地址。Kotlin raw 字符串里 $ 是插值起手，
        // 用 ${S} 拼一个美元符号（S = "$"），否则 $hhm3u8 会被当成变量。
        val S = "$"
        val json = """{"code":1,"list":[{
            "vod_id":"123","vod_name":"三角洲日常","vod_pic":"http://p/a.jpg",
            "vod_play_from":"hhyun${S}${S}${S}hhm3u8",
            "vod_play_url":"第1集${S}https://cdn-a.example.com/1.m3u8#第2集${S}https://cdn-a.example.com/2.m3u8${S}${S}${S}第1集${S}https://cdn-b.example.com/1.m3u8#第2集${S}https://cdn-b.example.com/2.m3u8",
            "vod_year":"2026"
        }],"page":1,"pagecount":1,"total":1}"""
        val resp = MacCms.parseResp(json)
        assertEquals(1, resp.list.size)
        val lines = MacCms.lines(resp.list[0])
        assertEquals(listOf("hhyun", "hhm3u8"), lines.map { it.from })
        assertEquals(
            listOf("https://cdn-a.example.com/1.m3u8", "https://cdn-a.example.com/2.m3u8"),
            lines[0].eps.map { it.url },
        )
        assertEquals(
            listOf("https://cdn-b.example.com/1.m3u8", "https://cdn-b.example.com/2.m3u8"),
            lines[1].eps.map { it.url },
        )
        assertEquals(listOf("第1集", "第2集"), lines[0].eps.map { it.name })
    }
}
