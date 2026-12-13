package com.ayu.video

import com.github.catvod.net.OkHttp
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address

/**
 * v1.0.71 S6：蜘蛛栈并入共享 DNS。
 *
 * 覆盖（纯 JVM，不用真解释器、不联网——localhost 解析走本机系统 DNS）：
 * ① catvod 共享单例的 DNS 是 AppDns（jar 蜘蛛经此单例发请求，吃到
 *    AppDns 的缓存 + 系统 DNS 失败回退 DoH + IPv4 优先）；
 * ② 由 client() 派生的 player()/client(timeout)/noRedirect() 一并继承
 *    该 DNS（newBuilder 拷贝）；
 * ③ OkHttp.dns() 仍返回系统 DNS（safeDns() 语义不动，本版只换 client
 *    的解析路径——有意保留的残留，见 OkHttp.java 注释）；
 * ④ Python 侧 getaddrinfo 补丁调的静态入口 AppDns.lookupForSpider
 *    确实经 AppDns 解析（localhost 含 127.0.0.1、IPv4 排在前、大小写
 *    归一化后同样解析）。
 * Python 补丁本身（socket.getaddrinfo 的替换逻辑、requests 走补丁取
 * 地址、UnknownHostException → gaierror、fail-open 回退）JVM 单测跑
 * 不起来（无 Chaquopy），由构建机系统 Python 冒烟脚本覆盖（/tmp，
 * 假 java 模块 + 本地 HTTP 服务器实测 requests 走补丁建连）。
 */
class Fix71SpiderNetTest {

    @Test
    fun catvodClientUsesAppDns() {
        // 注意：OkHttpClient.dns() 函数调用在 Kotlin 侧已废弃（ERROR 级，
        // 须用 dns 属性）；OkHttp.dns() 是本 App 自己的静态方法，不受影响。
        assertSame(AppDns, OkHttp.client().dns)
    }

    @Test
    fun derivedClientsInheritAppDns() {
        assertSame(AppDns, OkHttp.player().dns)
        assertSame(AppDns, OkHttp.client(5_000L).dns)
        assertSame(AppDns, OkHttp.noRedirect().dns)
        assertSame(AppDns, OkHttp.client(false, 5_000L).dns)
    }

    @Test
    fun dnsMethodStillReturnsSystemDns() {
        assertSame(Dns.SYSTEM, OkHttp.dns())
    }

    @Test
    fun lookupForSpiderResolvesLocalhostIpv4First() {
        val addrs = AppDns.lookupForSpider("localhost")
        assertTrue(addrs.any { it.hostAddress == "127.0.0.1" })
        assertTrue("IPv4 须排在前：$addrs", addrs.first() is Inet4Address)
    }

    @Test
    fun lookupForSpiderNormalizesCase() {
        val lower = AppDns.lookupForSpider("localhost")
        val upper = AppDns.lookupForSpider("LOCALHOST")
        assertEquals(
            lower.map { it.hostAddress }.toSet(),
            upper.map { it.hostAddress }.toSet(),
        )
    }
}
