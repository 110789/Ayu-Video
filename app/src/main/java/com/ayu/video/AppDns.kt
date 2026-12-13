package com.ayu.video

import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import org.json.JSONObject
import java.net.Inet4Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * v1.0.38 直连提速第 2 件：自定义 DNS——内存缓存 + 系统 DNS 慢/失败时回退 DoH + IPv4 优先。
 *
 * 背景（调研报告 research_notes/video-app-direct-slow-20261208-1834/report.md）：
 * 全 App 原来没有任何自定义 DNS，首页一屏碰几十个不同域名，每个新域名都要走
 * 系统解析器；开代理时核心替 App 做了 DoH + 缓存 + IPv4 优先，所以代理一开就快。
 * 做法照 TVBox 系标准答案（takagen99 OkGoHelper 默认阿里 DoH、FongMi OkDns 的
 * DoH + host 映射），只在 App 可控的 OkHttp 栈里做，MediaPlayer / WebView 的
 * 平台栈改不了，不假装全覆盖。
 *
 * - 成功解析缓存 120 秒（失败不缓存；10 秒内不重复查，照 Android 负缓存 10 秒）。
 * - 未命中先走 Dns.SYSTEM；单次系统查询超过竞速阈值（默认 400ms，见
 *   DNS_RACE_THRESHOLD_MS）仍未返回时，并行发起 DoH 查询，先回者胜，
 *   本次返回胜者结果并写缓存（v1.0.71 S4，改掉旧行为“慢了只异步预热、
 *   本次照付慢查询”）；系统 DNS 抛 UnknownHostException 时同步回退
 *   DoH（阿里 https://dns.alidns.com/dns-query，备选 doh.pub），
 *   DoH 用 dns-json（Accept: application/dns-json），问 A 与 AAAA 记录。
 *   开关在设置里（AppSettings.dohRaceEnabled，默认开；关了回到旧行为：
 *   系统 DNS 慢（>800ms）只异步预热、本次直接返回系统结果）。
 * - 返回地址 IPv4 在前：坏 IPv6 路由先试一下再回落的代价，在 App 可控栈里
 *   等效于 sing-box 对 AAAA 答 NOERROR 的思路。
 * - DoH 客户端是独立的 plain OkHttpClient（Dns.SYSTEM），不走 AppDns 本身，
 *   避免递归；超时 5 秒，失败就原样抛系统 DNS 的错，不静默换错。
 */
object AppDns : Dns {
    internal const val SUCCESS_TTL_MS = 120_000L
    internal const val NEGATIVE_TTL_MS = 10_000L
    internal const val SLOW_SYSTEM_DNS_MS = 800L
    /** v1.0.71 S4：慢 DNS 竞速阈值——系统 DNS 超过该时间未返回即并行发起
     * DoH（300–500ms 可配，默认 400ms）。 */
    internal const val DNS_RACE_THRESHOLD_MS = 400L
    /** v1.0.71 S4：竞速总开关（设置里默认开；AppSettings.setDohRaceEnabled
     * 与 init 同步改这里，lookup 只读这个值，不直接读 AppSettings——
     * DNS 线程上不碰 DataStore/StateFlow 的收集，单测也能直接拨）。 */
    @Volatile
    var dohRaceEnabled: Boolean = true
    /** v1.0.71 S4：竞速阈值运行时值（默认 DNS_RACE_THRESHOLD_MS；单测可改）。 */
    @Volatile
    var raceThresholdMs: Long = DNS_RACE_THRESHOLD_MS
    /** v1052 part5 P2-22：DoH 回退总预算（入口记 deadline，每次请求只给剩余时间）。 */
    internal const val DOH_TOTAL_BUDGET_MS = 6_000L
    /** v1052 part5 P2-03：DoH 响应体上限（按 AppHttp.readCapped 同款限长读）。 */
    internal const val DOH_MAX_BODY_BYTES = 64 * 1024
    /** v1052 part5 P2-03：dns-json Answer 数组上限，超了截断。 */
    internal const val MAX_DNS_ANSWERS = 64
    /** v1052 part5 P2-22（同根 part7 P2-07 补面）：负缓存条数上限。 */
    internal const val NEGATIVE_MAX_ENTRIES = 128
    const val DOH_URL = "https://dns.alidns.com/dns-query"
    const val DOH_FALLBACK_URL = "https://doh.pub/dns-query"

    /** v1.0.80：DoH 服务商——只收 dns-json（Accept: application/dns-json，
     * GET ?name=&type=）的服务商；114DNS 不支持 DoH/DoT（只走 UDP/TCP 53），
     * 不进名单。默认阿里（v1.0.79 之前的实际行为就是阿里主 + doh.pub 备，
     * 设置行尾写 Google 是错的）。 */
    enum class DohProvider(val id: String, val displayName: String, val url: String) {
        GOOGLE("google", "Google", "https://dns.google/dns-query"),
        CLOUDFLARE("cloudflare", "Cloudflare", "https://cloudflare-dns.com/dns-query"),
        ALIDNS("alidns", "阿里", DOH_URL),
        DNSPOD("dnspod", "腾讯", DOH_FALLBACK_URL);

        companion object {
            /** 未知/空 id 归一化到默认阿里（纯函数，可单测）。 */
            fun fromId(id: String?): DohProvider =
                entries.firstOrNull { it.id == id } ?: ALIDNS

            /** v1.0.80：竞速顺序（纯函数）——选中的服务商打头，其余按固定
             * 顺序作备选，去重；lookupViaDoh 在 6 秒总预算内依次试。 */
            fun orderedUrls(selected: DohProvider): List<String> =
                (listOf(selected) + entries.filter { it != selected }).map { it.url }
        }
    }

    /** v1.0.80：当前选中的 DoH 服务商（AppSettings.setDohProvider 与 init
     * 同步改这里；lookupViaDoh 只读这个值）。默认阿里，保住 v1.0.79 之前
     * 的实际行为。 */
    @Volatile
    var dohProvider: DohProvider = DohProvider.ALIDNS

    private data class Entry(val atMs: Long, val addrs: List<InetAddress>)

    private val cache = ConcurrentHashMap<String, Entry>()
    private val negativeUntil = ConcurrentHashMap<String, Long>()

    /** v1.0.43 P2-22：缓存上限 512 条——以前只增不减（过期项只在命中时才删）。 */
    internal const val MAX_CACHE_ENTRIES = 512

    /** 慢查询 DoH 预热用的单线程池（守护线程，不阻塞 lookup 返回）。 */
    private val dohWarmupPool = Executors.newSingleThreadExecutor { r ->
        Thread(r).apply { isDaemon = true; name = "appdns-doh-warmup" }
    }

    /** v1.0.71 S4：竞速用的线程池（守护线程）：系统 DNS 与 DoH 各占一条，
     * 先回者胜；输的那路 cancel(true) 中断——系统 DNS 的 native 查询未必
     * 响应中断，线程可能等到系统返回才收尾（守护线程，不阻塞 lookup）。 */
    private val racePool = Executors.newCachedThreadPool { r ->
        Thread(r).apply { isDaemon = true; name = "appdns-race" }
    }

    private val dohClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .dns(Dns.SYSTEM)
            .build()
    }

    /** IPv4 在前、IPv6 在后（纯函数，可单测）。 */
    fun sortIpv4First(addrs: List<InetAddress>): List<InetAddress> =
        addrs.sortedWith(compareByDescending { it is Inet4Address })

    /** 只做缓存查/写与排序的纯逻辑拆分，供单测：命中且未过期返回地址，否则 null。 */
    internal fun cachedLookup(hostname: String): List<InetAddress>? {
        val e = cache[hostname] ?: return null
        if (System.currentTimeMillis() - e.atMs > SUCCESS_TTL_MS) {
            cache.remove(hostname)
            return null
        }
        return e.addrs
    }

    internal fun putCache(hostname: String, addrs: List<InetAddress>) {
        // v1.0.43 P2-22：容量上限 512 条——满了先清过期项，不够再淘汰最旧一条。
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val now = System.currentTimeMillis()
            cache.entries.removeIf { now - it.value.atMs > SUCCESS_TTL_MS }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.entries.minByOrNull { it.value.atMs }?.key?.let { cache.remove(it) }
            }
        }
        cache[hostname] = Entry(System.currentTimeMillis(), sortIpv4First(addrs))
    }

    /** 测试用：清缓存。 */
    internal fun clearCache() {
        cache.clear()
        negativeUntil.clear()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        // v1.0.47 P2-2：DNS 大小写不敏感——入口先归一化，缓存/负缓存
        // 共用小写键，Example.COM 与 example.com 不再各占一条。
        val host = hostname.lowercase()
        cachedLookup(host)?.let { return it }
        val now = System.currentTimeMillis()
        // v1052 part5 P2-22（同根 part7 P2-07 补面）：负缓存以前每次
        // lookup 全表 removeIf 扫描；改为表超 128 条时才扫（先清过期、
        // 不够再淘汰最旧一条），平时只按 key 判过期——过期项本身由
        // `now < neg` 拦住，不影响正确性。
        if (negativeUntil.size > NEGATIVE_MAX_ENTRIES) {
            negativeUntil.entries.removeIf { it.value < now }
            if (negativeUntil.size > NEGATIVE_MAX_ENTRIES) {
                negativeUntil.entries.minByOrNull { it.value }?.key?.let { negativeUntil.remove(it) }
            }
        }
        val neg = negativeUntil[host] ?: 0L
        if (now < neg) throw UnknownHostException(hostname)
        // v1.0.71 S4：开关开时走竞速路（慢系统 DNS 并行 DoH、先回者胜），
        // 关时走旧路（系统 DNS 直查、慢了只异步预热、失败才同步回退 DoH）。
        return if (dohRaceEnabled) lookupWithRace(host, hostname)
        else lookupSystemThenFallback(host, hostname)
    }

    /** v1.0.71 S4：竞速胜者选择（纯函数，可单测）——系统结果非空即胜，
     * 否则 DoH 非空结果胜；两边都空/未回返回 null（调用方继续等另一路）。 */
    internal fun selectRaceWinner(
        systemAddrs: List<InetAddress>?,
        dohAddrs: List<InetAddress>?,
    ): List<InetAddress>? {
        if (!systemAddrs.isNullOrEmpty()) return systemAddrs
        if (!dohAddrs.isNullOrEmpty()) return dohAddrs
        return null
    }

    /** v1.0.71 S4：是否该启动 DoH 竞速（纯函数，可单测）——系统 DNS
     * 耗时达到阈值仍未返回即启动。 */
    internal fun shouldRaceDoh(elapsedMs: Long, thresholdMs: Long = raceThresholdMs): Boolean =
        elapsedMs >= thresholdMs

    /** 旧路（v1.0.43 P1-31 的行为，开关关时保留）：系统 DNS 直查；慢
     * （>800ms）本次直接返回系统结果、只异步发一次 DoH 预热；失败时
     * 同步回退 DoH，DoH 也失败才抛系统 DNS 的原始错误。 */
    private fun lookupSystemThenFallback(host: String, hostname: String): List<InetAddress> {
        val start = System.currentTimeMillis()
        try {
            val addrs = Dns.SYSTEM.lookup(host)
            val elapsed = System.currentTimeMillis() - start
            putCache(host, addrs)
            // v1.0.43 P1-31：系统 DNS 回来了但慢（>800ms）——本次直接
            // 返回系统 DNS 的结果，不拖本次 lookup；同时异步发一次
            // DoH 预热并更新缓存，下次命中缓存就不用再付这次慢查询。
            if (elapsed > SLOW_SYSTEM_DNS_MS) prewarmDohAsync(host)
            return sortIpv4First(addrs)
        } catch (e: UnknownHostException) {
            // 系统 DNS 失败：回退 DoH；DoH 也失败就抛系统 DNS 的原始错误。
            val doh = runCatching { lookupViaDoh(host) }.getOrNull()
            if (doh != null && doh.isNotEmpty()) {
                putCache(host, doh)
                return sortIpv4First(doh)
            }
            negativeUntil[host] = System.currentTimeMillis() + NEGATIVE_TTL_MS
            throw e
        }
    }

    /** v1.0.71 S4：竞速路。系统 DNS 先跑，阈值内回来直接用（不发 DoH，
     * 快时零额外成本）；超阈值未回即并行发起 DoH，先回者胜，本次返回
     * 胜者结果并写缓存。整次 lookup 不超过 DOH_TOTAL_BUDGET_MS（6 秒，
     * 含系统 DNS 已耗的时间）；两路都失败/超时按系统 DNS 的错处理
     * （有系统错抛系统错，否则抛超时 UnknownHostException）。
     * 注意：lookup 在 OkHttp 的 IO 线程调，本函数只在该线程上等结果，
     * 不做聚合 IO；胜者写缓存是内存操作。输的那路 cancel(true) 中断，
     * 系统 DNS 的 native 查询未必响应中断（见 racePool 注释）。 */
    private fun lookupWithRace(host: String, hostname: String): List<InetAddress> {
        val startMs = System.currentTimeMillis()
        val deadlineMs = startMs + DOH_TOTAL_BUDGET_MS
        fun remainingMs(): Long = deadlineMs - System.currentTimeMillis()
        val ecs = ExecutorCompletionService<List<InetAddress>?>(racePool)
        val sysFuture: java.util.concurrent.Future<List<InetAddress>?> =
            ecs.submit { Dns.SYSTEM.lookup(host) }
        // 阈值内只等系统 DNS：回来了直接用，不发 DoH。
        try {
            val first = ecs.poll(raceThresholdMs, TimeUnit.MILLISECONDS)
            if (first != null) {
                val addrs = first.get()
                if (!addrs.isNullOrEmpty()) {
                    putCache(host, addrs)
                    return sortIpv4First(addrs)
                }
                // 系统 DNS 回了空结果（极少见）：当失败处理，走 DoH 回退。
                return lookupViaDohOrThrow(host, hostname, deadlineMs, null)
            }
        } catch (e: ExecutionException) {
            val cause = e.cause
            if (cause is UnknownHostException) {
                return lookupViaDohOrThrow(host, hostname, deadlineMs, cause)
            }
            throw (cause as? RuntimeException ?: RuntimeException(cause))
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            sysFuture.cancel(true)
            throw UnknownHostException(hostname)
        }
        // 超阈值：并行发起 DoH，先回者胜。
        val dohFuture: java.util.concurrent.Future<List<InetAddress>?> = ecs.submit {
            runCatching {
                lookupViaDoh(host, budgetMs = remainingMs().coerceAtLeast(1L))
            }.getOrNull()
        }
        var sysError: UnknownHostException? = null
        var dohEmpty = false
        while (true) {
            val remaining = remainingMs()
            if (remaining <= 0) break
            val done = try {
                ecs.poll(remaining, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            } ?: break
            val isSys = done === sysFuture
            val result = try {
                done.get()
            } catch (e: ExecutionException) {
                val cause = e.cause
                if (isSys && cause is UnknownHostException) {
                    sysError = cause
                    if (dohEmpty) break else continue
                }
                if (isSys) throw (cause as? RuntimeException ?: RuntimeException(cause))
                dohEmpty = true
                if (sysError != null) break else continue
            }
            val winner = selectRaceWinner(
                systemAddrs = if (isSys) result else null,
                dohAddrs = if (isSys) null else result,
            )
            if (winner != null) {
                sysFuture.cancel(true)
                dohFuture.cancel(true)
                putCache(host, winner)
                return sortIpv4First(winner)
            }
            // 该路回空：记下，继续等另一路；两路都空/失败才收尾。
            if (isSys) {
                sysError = UnknownHostException(hostname)
                if (dohEmpty) break
            } else {
                dohEmpty = true
                if (sysError != null) break
            }
        }
        sysFuture.cancel(true)
        dohFuture.cancel(true)
        if (sysError != null) {
            negativeUntil[host] = System.currentTimeMillis() + NEGATIVE_TTL_MS
            throw sysError
        }
        throw UnknownHostException("DNS 查询超时（${DOH_TOTAL_BUDGET_MS / 1000} 秒）：$hostname")
    }

    /** DoH 同步回退（失败/超时路共用）：DoH 拿到地址就写缓存返回；
     * 拿不到写负缓存并抛系统 DNS 的原始错误（没有时抛超时错）。 */
    private fun lookupViaDohOrThrow(
        host: String,
        hostname: String,
        deadlineMs: Long,
        sysError: UnknownHostException?,
    ): List<InetAddress> {
        val doh = runCatching {
            lookupViaDoh(host, budgetMs = (deadlineMs - System.currentTimeMillis()).coerceAtLeast(1L))
        }.getOrNull()
        if (!doh.isNullOrEmpty()) {
            putCache(host, doh)
            return sortIpv4First(doh)
        }
        negativeUntil[host] = System.currentTimeMillis() + NEGATIVE_TTL_MS
        throw sysError ?: UnknownHostException(hostname)
    }

    /**
     * v1.0.71 S6：给 Python 侧 socket.getaddrinfo 补丁用的静态入口
     * （Chaquopy 经 jclass 调静态方法，与 VerifiedCookieStore 同款模式；
     * 语义与 lookup() 完全一致：缓存 + 系统 DNS 失败回退 DoH + IPv4 优先）。
     * Java UnknownHostException 原样抛给调用方（Python 侧认它转 gaierror）。
     */
    @JvmStatic
    fun lookupForSpider(hostname: String): List<InetAddress> = lookup(hostname)

    /**
     * v1.0.43 P1-31：慢查询的 DoH 预热（异步，不阻塞本次 lookup）——
     * DoH 拿到地址就更新缓存；DoH 失败静默（系统 DNS 的结果本次已返回）。
     */
    private fun prewarmDohAsync(hostname: String) {
        try {
            dohWarmupPool.execute {
                val doh = runCatching { lookupViaDoh(hostname) }.getOrNull()
                if (!doh.isNullOrEmpty()) putCache(hostname, doh)
            }
        } catch (_: Exception) {
        }
    }

    /**
     * DoH 查询（dns-json）：问 A 与 AAAA 记录（v1.0.43 P1-31：以前只问
     * A，纯 IPv6 站在系统 DNS 失败时无回退）。选中的服务商先、其余按固定
     * 顺序作备选（v1.0.80）。返回空表示该上游无答案（继续试下一个），抛异常表示
     * 该上游不可用。同一上游内 A/AAAA 各问一次，任一失败不影响另一条。
     * v1.0.81：每家只拿剩余预算的公平份额（剩余 / 剩下的家数）——以前
     * 单次请求拿整个剩余预算，一家挂住（如 Google 在国内常慢/不通）
     * 就把 6 秒全吃光，后面的 doh.pub 再也没机会试；v1.0.80 把 Google
     * 插到阿里与 doh.pub 之间后这条路被走通，播放地址的 DNS 在竞速路
     * （系统 DNS 超 400ms 即并行 DoH）被饿死，全部线路验活失败、多线路
     * 无法播放（v1.0.79 只有阿里 + doh.pub 两家，饿不死）。现在挂住的
     * 家最多烧自己那份，快失败的家不耗预算、剩下的自动多分（每轮按当前
     * 剩余重算）；总预算 6 秒不变，每家都保证被试到。
     */
    internal fun lookupViaDoh(
        hostname: String,
        client: OkHttpClient = dohClient,
        // v1.0.71 S4：总预算可由调用方收紧（竞速路传本次 lookup 的剩余
        // 预算）；默认 DOH_TOTAL_BUDGET_MS，旧调用方行为不变。
        budgetMs: Long = DOH_TOTAL_BUDGET_MS,
    ): List<InetAddress> {
        // v1052 part5 P2-22：DoH 回退总预算 6 秒——以前 2 上游 × 2 记录
        // 类型 × 5 秒，最坏 20 秒堵在 DNS 线程上；入口记 deadline，
        // 每次请求只给剩余时间，到时即停并返回已拿到的地址。
        val deadlineMs = System.currentTimeMillis() + budgetMs
        // v1.0.80：按选中的服务商打头、其余作备选的顺序依次试（以前固定
        // 阿里先、doh.pub 后，行尾却写 Google）。
        val providers = DohProvider.orderedUrls(dohProvider)
        for ((pi, base) in providers.withIndex()) {
            // v1.0.81：本家份额 = 当前剩余 / 剩下的家数（含本家）；份额
            // 耗尽即换下一家，不再让一家独占整个剩余预算。
            val remainingTotal = deadlineMs - System.currentTimeMillis()
            if (remainingTotal <= 0) return emptyList()
            val providerDeadlineMs = minOf(
                deadlineMs,
                System.currentTimeMillis() + remainingTotal / (providers.size - pi),
            )
            val addrs = mutableListOf<InetAddress>()
            for (type in listOf("A", "AAAA")) {
                val remainingMs = providerDeadlineMs - System.currentTimeMillis()
                if (remainingMs <= 0) break
                val url = "$base?name=$hostname&type=$type"
                try {
                    // v1052 part5 P2-23：Request 构造移进 try 内——非法
                    // hostname 让 url() 抛错时只跳过这一次（continue），
                    // 不再中断整轮 DoH（两个上游都不再试）。
                    val req = Request.Builder().url(url)
                        .header("Accept", "application/dns-json").build()
                    val call = client.newCall(req)
                    call.timeout().timeout(remainingMs, TimeUnit.MILLISECONDS)
                    call.execute().use { resp ->
                        if (!resp.isSuccessful) return@use
                        // v1052 part5 P2-03：DoH 响应按 readCapped 同款限长读
                        //（超 64KB 当该上游无答案，试下一个）；parseDnsJson
                        // 的 Answer 数组另设 64 条上限，超了截断。
                        val body = resp.body?.let { readCappedDohBody(it) } ?: return@use
                        addrs += parseDnsJson(body, setOf(1, 28))
                    }
                } catch (_: Exception) {
                    continue
                }
            }
            if (addrs.isNotEmpty()) return addrs
        }
        return emptyList()
    }

    /**
     * v1052 part5 P2-03：DoH 响应限长读（AppHttp.readCapped 同款）——
     * 最多读 limit 字节，读满后流里还有字节即超限，返回 null（调用方
     * 当该上游无答案）；恰好读完不算超限。
     */
    internal fun readCappedDohBody(body: ResponseBody, limit: Int = DOH_MAX_BODY_BYTES): String? {
        body.byteStream().use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(8192)
            var total = 0
            while (total < limit) {
                val n = input.read(buf, 0, minOf(buf.size, limit - total))
                if (n < 0) break
                total += n
                out.write(buf, 0, n)
            }
            // 读满上限后若流里还有字节，说明 body 超限（不是恰好读完）。
            if (total >= limit && input.read() >= 0) return null
            return String(out.toByteArray(), Charsets.UTF_8)
        }
    }

    /**
     * dns-json 解析（纯函数，可单测）：取 Answer 里 type 在 types 中的
     * data。默认只取 type=1（A 记录）；DoH 回退时传 setOf(1, 28) 同时
     * 取 AAAA。类型不在白名单内的（如 CNAME=5）不取。
     * v1.0.47 P2-16：data 先做 IP 字面量校验，通过才转 InetAddress——
     * 以前直接 InetAddress.getByName(ip)，畸形 DoH 响应里 data 是主机名
     * 时会再走一次系统 DNS（发生在 OkHttp 的 DNS 线程上）。校验不过的
     * 条目直接丢掉，不解析、不抛错。
     */
    fun parseDnsJson(body: String, types: Set<Int> = setOf(1)): List<InetAddress> {
        val out = mutableListOf<InetAddress>()
        try {
            val root = JSONObject(body)
            val ans = root.optJSONArray("Answer") ?: return out
            // v1052 part5 P2-03：Answer 数组设 64 条上限，超了截断——
            // 以前全量遍历，畸形超大 Answer 会在 DNS 线程上全转地址。
            for (i in 0 until minOf(ans.length(), MAX_DNS_ANSWERS)) {
                val o = ans.optJSONObject(i) ?: continue
                val type = o.optInt("type")
                if (type !in types) continue
                val ip = o.optString("data")
                if (ip.isEmpty()) continue
                val addr = when (type) {
                    1 -> parseIpv4Address(ip)
                    28 -> parseIpv6Address(ip)
                    else -> null
                }
                if (addr != null) out.add(addr)
            }
        } catch (_: Exception) {
        }
        return out
    }

    /** A 记录：PageParser 的手工 IPv4 字面量解析 → 拼字节，不走 DNS。 */
    private fun parseIpv4Address(ip: String): InetAddress? {
        val n = PageParser.parseIpv4Literal(ip) ?: return null
        val bytes = byteArrayOf(
            ((n ushr 24) and 0xFF).toByte(),
            ((n ushr 16) and 0xFF).toByte(),
            ((n ushr 8) and 0xFF).toByte(),
            (n and 0xFF).toByte(),
        )
        return runCatching { InetAddress.getByAddress(bytes) }.getOrNull()
    }

    /**
     * v1.0.47 P2-16：AAAA 记录的手工 IPv6 字面量解析（纯函数，可单测）——
     * 8 组 16 位十六进制，允许一处 "::" 压缩、末尾允许内嵌 IPv4（如
     * ::ffff:192.0.2.1）；拼字节后 InetAddress.getByAddress()，不走
     * InetAddress.getByName()（主机名会触发二次 DNS）。非法返回 null。
     */
    internal fun parseIpv6Address(ip: String): InetAddress? {
        val bytes = parseIpv6Bytes(ip) ?: return null
        return runCatching { InetAddress.getByAddress(bytes) }.getOrNull()
    }

    internal fun parseIpv6Bytes(s: String): ByteArray? {
        if (s.isEmpty() || s.contains(":::")) return null
        // 内嵌 IPv4：先把末尾的 a.b.c.d 换成两组十六进制。
        var text = s
        val lastColon = s.lastIndexOf(':')
        if (lastColon >= 0 && s.substring(lastColon + 1).contains('.')) {
            val v4 = PageParser.parseIpv4Literal(s.substring(lastColon + 1)) ?: return null
            val hi = ((v4 ushr 16) and 0xFFFF).toString(16)
            val lo = (v4 and 0xFFFF).toString(16)
            text = s.substring(0, lastColon + 1) + hi + ":" + lo
        }
        val doubleColon = text.indexOf("::")
        if (doubleColon >= 0 && text.indexOf("::", doubleColon + 2) >= 0) return null
        val head = if (doubleColon >= 0) text.substring(0, doubleColon) else text
        val tail = if (doubleColon >= 0) text.substring(doubleColon + 2) else ""
        fun groups(part: String): List<Int>? {
            if (part.isEmpty()) return emptyList()
            val out = ArrayList<Int>()
            for (g in part.split(":")) {
                if (g.isEmpty() || g.length > 4) return null
                if (g.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
                out.add(g.toInt(16))
            }
            return out
        }
        val headGroups = groups(head) ?: return null
        val tailGroups = groups(tail) ?: return null
        val total = headGroups.size + tailGroups.size
        if (doubleColon < 0) {
            if (total != 8) return null
        } else {
            if (total >= 8) return null
        }
        val all = ArrayList<Int>()
        all.addAll(headGroups)
        repeat(8 - total) { all.add(0) }
        all.addAll(tailGroups)
        if (all.size != 8) return null
        val out = ByteArray(16)
        for (i in 0 until 8) {
            out[i * 2] = ((all[i] ushr 8) and 0xFF).toByte()
            out[i * 2 + 1] = (all[i] and 0xFF).toByte()
        }
        return out
    }

    /** DNS 预热：只 lookup、不建连接；失败静默。首页/分类切换前调一次。 */
    fun prewarm(hostnames: Collection<String>) {
        for (h in hostnames) {
            val host = h.trim()
            if (host.isEmpty()) continue
            try {
                lookup(host)
            } catch (_: Exception) {
            }
        }
    }

    /** 从一批 URL 里抽 host（纯函数，可单测）。 */
    fun hostsOf(urls: Collection<String>): List<String> {
        val out = LinkedHashSet<String>()
        for (u in urls) {
            try {
                val host = java.net.URL(u).host
                if (host.isNotEmpty()) out.add(host)
            } catch (_: Exception) {
            }
        }
        return out.toList()
    }
}
