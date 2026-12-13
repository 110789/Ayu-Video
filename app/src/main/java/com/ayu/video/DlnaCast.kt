package com.ayu.video

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * v1.0.27：投屏（DLNA / UPnP AVTransport）——轻量手写，不拉 Cling
 * 这类重库（Cling 要几 MB + 一堆依赖，只为发几个 SOAP 请求不值）。
 *
 * 流程：SSDP M-SEARCH 发现同一局域网的 MediaRenderer → 拉设备描述
 * 取 friendlyName 与 AVTransport 的 controlURL → SOAP SetAVTransportURI
 *（投直链地址）→ SOAP Play。SSDP 回包是单播，不用组播锁；
 * 只用 INTERNET 权限，不用额外权限。
 *
 * 投的是直链地址：本机 localhost 代理地址（LocalProxy 生成的
 * http://127.0.0.1:…）电视连不上，直接拒掉并明说；需要 Referer /
 * Cookie 等请求头的流，电视没有这些头、可能播不了，先警告、用户
 * 点“仍要投”才发；SOAP 报错（faultstring）原样显示，不静默失败。
 */

/** 发现到的投屏设备（controlUrl 已是绝对地址）。 */
data class DlnaDevice(
    val name: String,
    val location: String,
    val controlUrl: String,
    val serviceType: String = "urn:schemas-upnp-org:service:AVTransport:1",
)

/** 投屏可行性（纯函数，可单测）。 */
sealed class CastEligibility {
    /** 能直接投。 */
    data object Castable : CastEligibility()
    /** 需要请求头/代理：电视没有这些头，可能播不了（需用户确认再投）。 */
    data class NeedsHeaders(val reason: String) : CastEligibility()
    /** 本机代理地址：电视连不上本机 localhost，直接拒掉。 */
    data class LocalProxy(val reason: String) : CastEligibility()
    /** 不是 http(s) 地址，投不了。 */
    data class UnsupportedScheme(val reason: String) : CastEligibility()
}

/**
 * v1052 part5 P2-21：本机回环主机判定（纯函数，可单测）——localhost /
 * localhost. / 127.0.0.1 / IPv6 回环（::1 与全写 0:0:0:0:0:0:0:1，
 * URL.getHost() 带括号的 "[::1]" 形也认）。入参须已小写。
 */
fun isLoopbackHost(host: String): Boolean =
    host == "localhost" || host == "localhost." || host == "127.0.0.1" ||
        host == "::1" || host == "[::1]" ||
        host == "0:0:0:0:0:0:0:1" || host == "[0:0:0:0:0:0:0:1]"

/**
 * 投屏可行性判断（纯函数，可单测）：
 * - 不是 http(s) → UnsupportedScheme；
 * - 地址是本机回环（见 isLoopbackHost）→ LocalProxy（电视连不上本机代理）；
 * - 有 Referer 或除 UA 外的请求头 → NeedsHeaders（电视没有这些头）；
 * - 否则 Castable。headers 里只有 User-Agent 不算（电视自带 UA 即可）。
 */
fun castEligibility(url: String, referer: String, headers: Map<String, String>): CastEligibility {
    val u = url.trim()
    if (!u.startsWith("http://") && !u.startsWith("https://")) {
        return CastEligibility.UnsupportedScheme("不是 http(s) 直链地址，投不了")
    }
    val host = runCatching { URL(u).host.lowercase() }.getOrNull() ?: ""
    // v1052 part5 P2-21：回环判定见 isLoopbackHost——URL.getHost() 对 IPv6
    // 回环返回带括号的 "[::1]"，v1.0.43 P2-22 的注释写反了（::1 那项才是
    // 死分支）；全写 IPv6 回环与尾点域名 localhost. 一并认。
    if (isLoopbackHost(host)) {
        return CastEligibility.LocalProxy("该流走本机代理（$host），电视连不上本机地址")
    }
    if (referer.isNotEmpty()) {
        return CastEligibility.NeedsHeaders("该流需要 Referer 才能播，电视没有这个头，可能播不了")
    }
    val extraHeaders = headers.filterKeys { !it.equals("User-Agent", ignoreCase = true) }
        .filterValues { it.isNotEmpty() }
    if (extraHeaders.isNotEmpty()) {
        return CastEligibility.NeedsHeaders("该流需要请求头（${extraHeaders.keys.joinToString("、")}）才能播，电视没有这些头，可能播不了")
    }
    return CastEligibility.Castable
}

/** XML 转义（SOAP 体里的地址与元数据用）。 */
internal fun xmlEscape(s: String): String = s
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
    .replace("\"", "&quot;")
    .replace("'", "&apos;")

/** 解析一条 SSDP 回包：取 LOCATION（设备描述地址），没有返回 null。 */
fun parseSsdpResponse(text: String): String? {
    for (raw in text.lines()) {
        val line = raw.trim()
        if (line.startsWith("LOCATION:", ignoreCase = true)) {
            val loc = line.substringAfter(":", "").trim()
            if (loc.startsWith("http://") || loc.startsWith("https://")) return loc
        }
    }
    return null
}

/** 相对地址按 base 补全（纯函数，可单测）。 */
fun resolveDlnaUrl(base: String, rel: String): String {
    val r = rel.trim()
    if (r.isEmpty()) return ""
    if (r.startsWith("http://") || r.startsWith("https://")) return r
    return runCatching { URL(URL(base), r).toString() }.getOrNull() ?: r
}

/**
 * 解析设备描述 XML：取 friendlyName 与 AVTransport 服务的 controlURL
 *（controlURL 是相对地址时按描述地址补全）。没有 AVTransport 服务
 * 返回 null（不是投屏设备）。正则提取（不引 XmlPullParser：它是
 * android.jar 里的 stub，JVM 测试调不了）。纯函数，可单测。
 */
fun parseDeviceDescription(xml: String, baseUrl: String): DlnaDevice? {
    val friendlyName = Regex("<friendlyName>(.*?)</friendlyName>", RegexOption.DOT_MATCHES_ALL)
        .find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    val serviceBlocks = Regex("<service>(.*?)</service>", RegexOption.DOT_MATCHES_ALL).findAll(xml)
    for (m in serviceBlocks) {
        val block = m.groupValues[1]
        val serviceType = Regex("<serviceType>(.*?)</serviceType>", RegexOption.DOT_MATCHES_ALL)
            .find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        if (!serviceType.contains("AVTransport")) continue
        val controlUrl = Regex("<controlURL>(.*?)</controlURL>", RegexOption.DOT_MATCHES_ALL)
            .find(block)?.groupValues?.getOrNull(1)?.trim().orEmpty()
        // v1.0.43 P2-22：controlURL 为空的块继续找下一个 service，
        // 以前直接 return null——第一个块空就错过后面的有效块。
        val resolved = resolveDlnaUrl(baseUrl, controlUrl)
        if (resolved.isEmpty()) continue
        return DlnaDevice(
            // v1.0.47 P2-7：设备名里的 XML 实体（如 &amp;）解出来再显示。
            name = PageParser.htmlUnescape(friendlyName).ifEmpty { baseUrl },
            location = baseUrl,
            controlUrl = resolved,
            serviceType = serviceType,
        )
    }
    return null
}

/** SetAVTransportURI 的 SOAP 体（CurrentURIMetaData 带最小 DIDL-Lite）。 */
fun buildSetAvTransportUriSoap(uri: String): String {
    val escaped = xmlEscape(uri)
    val protocolInfo = when {
        uri.substringBefore('?').lowercase().endsWith(".m3u8") ->
            "http-get:*:application/vnd.apple.mpegurl:*"
        uri.substringBefore('?').lowercase().endsWith(".mp4") ->
            "http-get:*:video/mp4:*"
        else -> "http-get:*:video/*:*"
    }
    val didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" " +
        "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
        "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">" +
        "<item id=\"0\" parentID=\"0\" restricted=\"1\">" +
        "<dc:title>视频</dc:title><upnp:class>object.item.videoItem</upnp:class>" +
        "<res protocolInfo=\"$protocolInfo\">$escaped</res>" +
        "</item></DIDL-Lite>"
    return "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
        "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
        "<s:Body>" +
        "<u:SetAVTransportURI xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
        "<InstanceID>0</InstanceID>" +
        "<CurrentURI>$escaped</CurrentURI>" +
        "<CurrentURIMetaData>${xmlEscape(didl)}</CurrentURIMetaData>" +
        "</u:SetAVTransportURI>" +
        "</s:Body></s:Envelope>"
}

/** Play / Stop 的 SOAP 体。 */
fun buildPlaySoap(): String = soapActionBody("Play", "<Speed>1</Speed>")
fun buildStopSoap(): String = soapActionBody("Stop", "")

private fun soapActionBody(action: String, extra: String): String =
    "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
        "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" " +
        "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
        "<s:Body>" +
        "<u:$action xmlns:u=\"urn:schemas-upnp-org:service:AVTransport:1\">" +
        "<InstanceID>0</InstanceID>$extra" +
        "</u:$action>" +
        "</s:Body></s:Envelope>"

/** SOAP 回包里的 faultstring（有错时返回它，没有返回 null）。 */
fun parseSoapFault(xml: String): String? {
    val m = Regex("<faultstring>(.*?)</faultstring>", RegexOption.DOT_MATCHES_ALL).find(xml)
    return m?.groupValues?.getOrNull(1)?.trim()?.ifEmpty { null }
}

private const val SSDP_ADDRESS = "239.255.255.250"
private const val SSDP_PORT = 1900

/**
 * SSDP 发现同一局域网的 MediaRenderer（timeoutMs 内收回包；默认 4 秒）。
 * 每个回包的 LOCATION 拉一次设备描述（单台最多 3 秒），取到 friendlyName 与
 * AVTransport controlURL 的才算设备。描述拉失败的跳过，不让一个坏设备
 * 拖住整个发现。
 * v1.0.47 P1-3：描述拉取改 async 并行 + 与接收共用一个墙钟 deadline
 *（接收 timeoutMs + 描述预算 3 秒）——以前串行每台 5 秒，10 台设备要
 * 4 + 10×5 = 54 秒才返回，4 秒发现超时名不副实。
 * v1.0.47 P2-7：M-SEARCH 在窗口内发 3 次（间隔 1 秒，UDP 丢包一次即
 * 搜不到），回包缓冲 4096 → 8192 字节。
 * v1.0.43 P2-20（彻底修）：发现可取消——以前 castJob?.cancel() 取消不掉
 * 阻塞在 DatagramSocket.receive() 上的协程（receive 是阻塞调用，取消
 * 本身中断不了它；外层 catch (_: Exception) 还把 CancellationException
 * 也吞了，取消后协程照常跑完、多个扫描重叠写回）。现在：① 取消时立即
 * 关 socket（invokeOnCompletion），receive 抛 SocketException 退出；
 * ② 接收循环与描述拉取循环每轮都 ensureActive()，取消信号一到就停；
 * ③ 外层 catch 不再吞 CancellationException。W2 在 PlayerScreen 侧
 * 的代号守卫（只有最新扫描能写回 castDevices）仍保留，两道防线。
 */
private const val DLNA_DESCRIPTION_BUDGET_MS = 3000L
private const val DLNA_SINGLE_FETCH_TIMEOUT_MS = 3000

suspend fun discoverDlnaDevices(timeoutMs: Long = 4000): List<DlnaDevice> = withContext(Dispatchers.IO) {
    val out = ArrayList<DlnaDevice>()
    val socket = DatagramSocket()
    // v1.0.43 P2-20：取消时立即关 socket，顶出阻塞的 receive()——光靠
    // ensureActive() 不够：协程取消中断不了正在 receive() 的阻塞线程，
    // 不关 socket 就要等到下一个 500ms 超时才查得到取消。
    currentCoroutineContext()[Job]?.invokeOnCompletion {
        try { socket.close() } catch (_: Exception) {}
    }
    try {
        socket.soTimeout = 500
        val request = (
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: $SSDP_ADDRESS:$SSDP_PORT\r\n" +
                "MAN: \"ns=01\"\r\n" +
                "MX: 3\r\n" +
                "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n" +
                "USER-AGENT: AyuVideo/1.0 UPnP/1.0\r\n\r\n"
            ).toByteArray(Charsets.US_ASCII)
        val packet = DatagramPacket(
            request, request.size,
            InetAddress.getByName(SSDP_ADDRESS), SSDP_PORT,
        )
        socket.send(packet)
        val startMs = System.currentTimeMillis()
        // v1.0.47 P1-3：接收与描述拉取共用一个墙钟 deadline——接收占
        // timeoutMs，描述拉取最多再占描述预算，整趟发现有总预算。
        val overallDeadline = startMs + timeoutMs + DLNA_DESCRIPTION_BUDGET_MS
        val receiveDeadline = startMs + timeoutMs
        var sends = 1
        var nextResendAt = startMs + 1000
        val locations = LinkedHashSet<String>()
        while (System.currentTimeMillis() < receiveDeadline) {
            // v1.0.43 P2-20：每轮都查取消——取消信号一到立即停，不再等 deadline。
            ensureActive()
            try {
                val buf = ByteArray(8192)
                val resp = DatagramPacket(buf, buf.size)
                socket.receive(resp)
                val text = String(resp.data, 0, resp.length, Charsets.UTF_8)
                parseSsdpResponse(text)?.let { locations.add(it) }
            } catch (_: java.net.SocketTimeoutException) {
                // 500ms 内没回包：窗口内到点就重发一次 M-SEARCH（最多 3 次，
                // 间隔 1 秒），继续等到 deadline。
                val now = System.currentTimeMillis()
                if (sends < 3 && now >= nextResendAt && now < receiveDeadline) {
                    try { socket.send(packet) } catch (_: Exception) {}
                    sends++
                    nextResendAt += 1000
                }
            } catch (_: java.net.SocketException) {
                // 取消关 socket 会让 receive 抛 SocketException：已取消就
                // 抛 CancellationException 出去（外层不再吞），否则当成
                // 普通 socket 故障、跳出接收循环。
                ensureActive()
                break
            }
        }
        // v1.0.47 P1-3：描述并行拉取——每台的 OkHttp 超时取“单台 3 秒”
        // 与“墙钟 deadline 剩余时间”里小的那一个，超了这台跳过；
        // withTimeoutOrNull 只卡等待，不中断已在跑的阻塞取流（OkHttp
        // 自身的超时会把它顶掉）。
        ensureActive()
        val remaining = overallDeadline - System.currentTimeMillis()
        if (remaining > 0 && locations.isNotEmpty()) {
            val fetched = coroutineScope {
                locations.map { loc ->
                    async(Dispatchers.IO) {
                        ensureActive()
                        val perCall = minOf(DLNA_SINGLE_FETCH_TIMEOUT_MS.toLong(), remaining).toInt()
                        val xml = withTimeoutOrNull(perCall.toLong()) {
                            runCatching { fetchText(loc, perCall) }.getOrNull()
                        } ?: return@async null
                        runCatching { parseDeviceDescription(xml, loc) }.getOrNull()
                    }
                }.awaitAll()
            }
            fetched.filterNotNull().forEach { out.add(it) }
        }
    } catch (e: CancellationException) {
        // v1.0.43 P2-20：取消异常必须原样抛出去——以前外层 catch (_: Exception)
        // 把它也吞了，取消后协程照常返回结果、调用方以为扫描正常跑完了。
        throw e
    } catch (_: Exception) {
        // socket 建不起来/发不出去：返回已发现的（可能是空），不抛。
    } finally {
        try { socket.close() } catch (_: Exception) {}
    }
    out
}

/**
 * v1.0.47 P2-6：设备描述改走 AppHttp.getNoFollow() + 手动跟随（全 App
 * 一套 OkHttp：连接池/AppDns/信任配置共用）——以前自建 HttpURLConnection，
 * 默认跟随重定向、controlURL 被 302 带走时无复检。每跳按
 * PageParser.redirectTargetAllowed() 复检（局域网设备描述本身就是
 * 本机/内网地址，allowLocal = true），跨站跳转时按 AppHttp
 * .buildRedirectHeaders() 剥离敏感头。512KB 上限不变（超了按旧行为截断）。
 * 非 2xx 仍抛 RuntimeException("HTTP <码>")，调用方按旧行为跳过该设备。
 */
private fun fetchText(urlStr: String, timeoutMs: Int): String {
    // v1052 part5 P2-20：总预算是墙钟 deadline——withTimeoutOrNull 拦不住
    // 已在跑的阻塞取流（AppHttp 自身的每跳超时是整跳上限），5 跳 × 每跳
    // timeoutMs 本可跑到 15 秒，超过调用方的总预算。每跳前算剩余时间，
    // 余量不足直接抛（调用方按跳过该设备处理）。
    val deadlineMs = System.currentTimeMillis() + timeoutMs
    var currentUrl = urlStr
    var headers: Map<String, String> = mapOf("User-Agent" to "AyuVideo/1.0 UPnP/1.0")
    var redirects = 0
    while (true) {
        val remainingMs = (deadlineMs - System.currentTimeMillis()).toInt()
        if (remainingMs <= 0) throw RuntimeException("HTTP timeout")
        val r = AppHttp.getNoFollow(currentUrl, headers, remainingMs, 512 * 1024)
        if (r.code in 300..399 && r.location != null && redirects < 5) {
            val next = runCatching { URL(URL(currentUrl), r.location).toString() }.getOrNull()
            if (next != null && PageParser.redirectTargetAllowed(currentUrl, next, allowLocal = true)) {
                redirects++
                headers = AppHttp.buildRedirectHeaders(currentUrl, next, headers)
                currentUrl = next
                continue
            }
            throw RuntimeException("HTTP ${r.code}")
        }
        if (r.code !in 200..299) throw RuntimeException("HTTP ${r.code}")
        return String(r.bytes, Charsets.UTF_8)
    }
}

/** 限长读流（纯函数，供 soapPost 用）：最多读 cap 字节，超了截断。 */
private fun readCapped(input: InputStream, cap: Int): String {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    while (total < cap) {
        val n = input.read(buf, 0, minOf(buf.size, cap - total))
        if (n < 0) break
        total += n
        out.write(buf, 0, n)
    }
    return out.toString(Charsets.UTF_8.name())
}

/** 发一个 SOAP 动作到设备的 controlURL（10 秒超时），fault 时抛异常写明原因。 */
private fun soapPost(device: DlnaDevice, action: String, body: String) {
    var conn: HttpURLConnection? = null
    try {
        conn = URL(device.controlUrl).openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 10000
        conn.readTimeout = 10000
        // v1.0.47 P2-6：关掉 HttpURLConnection 的默认跟随（controlURL
        // 被 302 带走时无复检）——SOAP 控制地址不该跳转，跟随的 3xx 按
        // 非 2xx 走 fault 分支。POST 体改走 AppHttp 的迁移暂不做（AppHttp
        // 只有 GET 入口），限长 + 关跟随已把本项的两个风险点堵住。
        conn.instanceFollowRedirects = false
        // v1.0.89：controlURL 带账号密码（userinfo）时补 Basic 头
        // （HttpURLConnection 同样不自动发）。
        AppHttp.basicAuthHeaderValue(device.controlUrl)?.let {
            conn.setRequestProperty("Authorization", it)
        }
        conn.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
        conn.setRequestProperty("SOAPACTION", "\"${device.serviceType}#$action\"")
        val bytes = body.toByteArray(Charsets.UTF_8)
        conn.setRequestProperty("Content-Length", bytes.size.toString())
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        // v1.0.47 P2-6：响应读限长 64KB——以前 errorStream.readBytes()
        // 无上限，故障电视/恶意设备回超大 SOAP fault 会全读进内存。
        val resp = try {
            (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.use { readCapped(it, 64 * 1024) }.orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (code !in 200..299) {
            throw RuntimeException(parseSoapFault(resp) ?: "电视返回 HTTP $code")
        }
        parseSoapFault(resp)?.let { throw RuntimeException(it) }
    } finally {
        conn?.disconnect()
    }
}

/** 把直链投到设备：SetAVTransportURI 再 Play。成功返回 Unit，失败抛异常写明原因。
 * v1052 part1 P2-07：Play 失败时发 Stop 清理——否则电视上留一个已加载
 * 却不播的条目（用户再按播放会播旧条目）；Stop 本身失败只吞掉（原错误
 * 优先），取消（CancellationException）原样抛、不发 Stop。SetAVTransportURI
 * 失败时地址还没上电视，不用清。 */
suspend fun castToDevice(device: DlnaDevice, uri: String): Unit = withContext(Dispatchers.IO) {
    soapPost(device, "SetAVTransportURI", buildSetAvTransportUriSoap(uri))
    try {
        soapPost(device, "Play", buildPlaySoap())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        runCatching { stopCast(device) }
        throw e
    }
}

/** 停掉设备上的投屏播放。 */
suspend fun stopCast(device: DlnaDevice): Unit = withContext(Dispatchers.IO) {
    soapPost(device, "Stop", buildStopSoap())
}
