package com.ayu.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.27：投屏（DLNA）纯函数测试。不发网络，只测解析与判定：
 * SSDP 回包、设备描述、SOAP 体、可行性判定。
 */
class DlnaCastTest {

    private val descXml = """<?xml version="1.0"?>
<root xmlns="urn:schemas-upnp-org:device-1-0">
  <device>
    <friendlyName>客厅电视</friendlyName>
    <serviceList>
      <service>
        <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
        <controlURL>/rc/control</controlURL>
      </service>
      <service>
        <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
        <controlURL>/avt/control</controlURL>
      </service>
    </serviceList>
  </device>
</root>"""

    @Test
    fun parseSsdpResponse_extractsLocation() {
        val resp = "HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\n" +
            "LOCATION: http://192.168.1.10:8080/desc.xml\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
        assertEquals("http://192.168.1.10:8080/desc.xml", parseSsdpResponse(resp))
        assertNull(parseSsdpResponse("HTTP/1.1 200 OK\r\nST: x\r\n\r\n"))
        // 大小写不敏感
        assertEquals(
            "http://192.168.1.10:8080/desc.xml",
            parseSsdpResponse("HTTP/1.1 200 OK\r\nlocation: http://192.168.1.10:8080/desc.xml\r\n\r\n"),
        )
    }

    @Test
    fun parseDeviceDescription_resolvesControlUrl() {
        val d = parseDeviceDescription(descXml, "http://192.168.1.10:8080/desc.xml")
        assertEquals("客厅电视", d?.name)
        assertEquals("http://192.168.1.10:8080/avt/control", d?.controlUrl)
        assertTrue(d?.serviceType?.contains("AVTransport") == true)
    }

    @Test
    fun parseDeviceDescription_noAvTransport_returnsNull() {
        val xml = descXml.replace("AVTransport", "SomethingElse")
        assertNull(parseDeviceDescription(xml, "http://192.168.1.10:8080/desc.xml"))
        assertNull(parseDeviceDescription("not xml", "http://192.168.1.10:8080/desc.xml"))
    }

    @Test
    fun resolveDlnaUrl_absoluteAndRelative() {
        assertEquals(
            "http://192.168.1.10:8080/avt/control",
            resolveDlnaUrl("http://192.168.1.10:8080/desc.xml", "/avt/control"),
        )
        assertEquals(
            "http://example.com/abs/control",
            resolveDlnaUrl("http://192.168.1.10:8080/desc.xml", "http://example.com/abs/control"),
        )
        assertEquals("", resolveDlnaUrl("http://192.168.1.10:8080/desc.xml", ""))
    }

    @Test
    fun soapBodies_containActionAndEscapedUri() {
        val uri = "http://example.com/v.m3u8?a=1&b=2"
        val set = buildSetAvTransportUriSoap(uri)
        assertTrue(set.contains("SetAVTransportURI"))
        assertTrue(set.contains("<InstanceID>0</InstanceID>"))
        assertTrue(set.contains("http://example.com/v.m3u8?a=1&amp;b=2"))
        assertTrue(set.contains("DIDL-Lite"))
        assertTrue(buildPlaySoap().contains("<u:Play"))
        assertTrue(buildPlaySoap().contains("<Speed>1</Speed>"))
        assertTrue(buildStopSoap().contains("<u:Stop"))
    }

    @Test
    fun parseSoapFault_extractsFaultstring() {
        val fault = """<?xml version="1.0"?><s:Envelope><s:Body><s:Fault>
            <faultcode>s:Client</faultcode>
            <faultstring>UPnPError: 714 No such object</faultstring>
            </s:Fault></s:Body></s:Envelope>"""
        assertEquals("UPnPError: 714 No such object", parseSoapFault(fault))
        assertNull(parseSoapFault("<s:Envelope><s:Body><u:PlayResponse/></s:Body></s:Envelope>"))
    }

    @Test
    fun castEligibility_cases() {
        // 直链能投
        assertEquals(
            CastEligibility.Castable,
            castEligibility("https://example.com/v.m3u8", "", mapOf("User-Agent" to "x")),
        )
        // 本机代理地址直接拒（电视连不上本机 localhost）
        assertTrue(
            castEligibility("http://127.0.0.1:8080/proxy/v.m3u8", "", emptyMap())
                is CastEligibility.LocalProxy,
        )
        assertTrue(
            castEligibility("http://localhost:8080/proxy/v.m3u8", "", emptyMap())
                is CastEligibility.LocalProxy,
        )
        // 需要 Referer 先警告
        assertTrue(
            castEligibility(
                "https://example.com/v.m3u8", "https://example.com/",
                emptyMap(),
            ) is CastEligibility.NeedsHeaders,
        )
        // 需要 Cookie 等头先警告；只有 UA 不算
        assertTrue(
            castEligibility(
                "https://example.com/v.m3u8", "",
                mapOf("Cookie" to "a=b"),
            ) is CastEligibility.NeedsHeaders,
        )
        assertEquals(
            CastEligibility.Castable,
            castEligibility("https://example.com/v.m3u8", "", mapOf("User-Agent" to "x")),
        )
        // 非 http(s) 投不了
        assertTrue(
            castEligibility("rtmp://example.com/live", "", emptyMap())
                is CastEligibility.UnsupportedScheme,
        )
    }
}
