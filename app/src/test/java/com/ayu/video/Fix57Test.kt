package com.ayu.video

import com.github.catvod.crawler.Spider
import com.github.catvod.net.Download
import com.github.catvod.net.Net
import com.github.catvod.net.NetOptions
import com.github.catvod.net.NetSocket
import com.github.catvod.utils.Path
import com.github.catvod.utils.Task
import com.github.catvod.utils.UriUtil
import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.lang.reflect.Modifier
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * v1.0.57：真 jar 蜘蛛 + Web 嗅探的修复测试。
 *
 * 背景（2026-12-10 实测审计）：custom_spider.jar（FongMi）在 dex 层调
 * 用的宿主 API 里，本 App 缺类（NetSocket/Download/Path/Task/UriUtil
 * 全无）或签名对不上（req 返回 Result 而非 String、download 返回
 * File 而非 void、sleep 是 static 而 dex 里是 invoke-virtual、
 * cached/clearCache/refresh/map/connect/requestStreamAsync 缺重载）。
 * JVM 上方法名对上不等于签名对上——这里先用反射按“名 + 参数 + 返回
 * 类型”逐项钉死，再用本地 HttpServer/WS 回显/现编测试 jar 真跑。
 * 全部本地（127.0.0.1），不用真实站点；DexClassLoader 真加载与蜘蛛
 * 真调仍只能在真机上验（见 NOTES §50 待验清单）。
 */
class Fix57Test {

    private var server: HttpServer? = null
    private var base: String = ""

    private val fileBytes = ByteArray(4096) { (it % 251).toByte() }

    @Before
    fun setUp() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/hello") { ex ->
                val bytes = "hello".toByteArray(Charsets.UTF_8)
                ex.responseHeaders.set("Content-Type", "text/plain")
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
            createContext("/file") { ex ->
                // 支持 Range（Download 断点续传用）。
                val range = ex.requestHeaders.getFirst("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val start = range.removePrefix("bytes=").substringBefore('-').toLongOrNull() ?: 0L
                    val slice = fileBytes.copyOfRange(start.toInt(), fileBytes.size)
                    ex.responseHeaders.set("Content-Type", "application/octet-stream")
                    ex.responseHeaders.set("Content-Range", "bytes $start-${fileBytes.size - 1}/${fileBytes.size}")
                    ex.sendResponseHeaders(206, slice.size.toLong())
                    ex.responseBody.use { it.write(slice) }
                } else {
                    ex.responseHeaders.set("Content-Type", "application/octet-stream")
                    ex.sendResponseHeaders(200, fileBytes.size.toLong())
                    ex.responseBody.use { it.write(fileBytes) }
                }
            }
            executor = null
            start()
        }
        base = "http://127.0.0.1:${server!!.address.port}"
    }

    @After
    fun tearDown() {
        server?.stop(0)
        server = null
    }

    // ---------- 1. 反射：签名（含返回类型）与上游一致 ----------

    private fun method(cls: Class<*>, name: String, vararg params: Class<*>): java.lang.reflect.Method {
        return try {
            cls.getMethod(name, *params)
        } catch (e: NoSuchMethodException) {
            fail("缺方法：${cls.simpleName}.$name(${params.joinToString { it.simpleName }})")
            throw e
        }
    }

    @Test
    fun descriptors_matchUpstream() {
        val net = Net::class.java
        assertEquals(String::class.java, method(net, "req", String::class.java, String::class.java).returnType)
        assertEquals(String::class.java, method(net, "req", String::class.java, NetOptions::class.java).returnType)
        assertEquals(java.lang.Void.TYPE, method(net, "download", String::class.java, String::class.java, File::class.java).returnType)
        val sleep = method(net, "sleep", java.lang.Long.TYPE)
        assertFalse("sleep 必须是实例方法（jar 里是 invoke-virtual），static 会报 IncompatibleClassChangeError", Modifier.isStatic(sleep.modifiers))
        assertEquals(java.lang.Void.TYPE, sleep.returnType)
        method(net, "sleep", java.lang.Long.TYPE, java.lang.Integer.TYPE)
        assertEquals(String::class.java, method(net, "cached", String::class.java, String::class.java, Callable::class.java).returnType)
        assertEquals(java.lang.Void.TYPE, method(net, "clearCache", String::class.java).returnType)
        assertEquals(java.lang.Void.TYPE, method(net, "refresh", String::class.java, String::class.java, Callable::class.java).returnType)
        assertEquals(List::class.java, method(net, "map", List::class.java, Net.Mapper::class.java).returnType)
        assertEquals(List::class.java, method(net, "map", List::class.java, Net.Mapper::class.java, java.lang.Integer.TYPE).returnType)
        assertEquals(NetSocket::class.java, method(net, "connect", String::class.java, String::class.java, NetSocket.Listener::class.java).returnType)
        assertEquals(CompletableFuture::class.java, method(net, "requestStreamAsync", String::class.java, NetOptions::class.java).returnType)
        assertEquals(String::class.java, method(net, "ws", String::class.java, String::class.java).returnType)

        // StreamResult：InputStream + 字段 code(int)/headers/contentType。
        val sr = Net.StreamResult::class.java
        assertTrue(InputStream::class.java.isAssignableFrom(sr))
        assertEquals(java.lang.Integer.TYPE, sr.getField("code").type)
        assertEquals(Map::class.java, sr.getField("headers").type)
        assertEquals(String::class.java, sr.getField("contentType").type)
        method(sr, "readAsync", ByteBuffer::class.java)

        // NetSocket：send/close/cancel + Event 字段 + Listener。
        val sock = NetSocket::class.java
        assertEquals(java.lang.Boolean.TYPE, method(sock, "send", String::class.java).returnType)
        assertEquals(java.lang.Boolean.TYPE, method(sock, "send", ByteArray::class.java).returnType)
        method(sock, "close")
        method(sock, "cancel")
        val event = NetSocket.Event::class.java
        assertEquals(String::class.java, event.getField("type").type)
        assertEquals(java.lang.Boolean.TYPE, event.getField("binary").type)
        assertEquals(java.lang.Integer.TYPE, event.getField("code").type)
        assertEquals(String::class.java, event.getField("error").type)
        method(event, "parts")
        method(NetSocket.Listener::class.java, "accept", NetSocket::class.java, NetSocket.Event::class.java)

        // Download：create/start/pause/cancel + 链式方法。
        val dl = Download::class.java
        assertEquals(Download::class.java, method(dl, "create", String::class.java, File::class.java).returnType)
        assertEquals(java.lang.Void.TYPE, method(dl, "start", Download.Callback::class.java).returnType)
        assertEquals(Download::class.java, method(dl, "pause").returnType)
        assertEquals(Download::class.java, method(dl, "cancel").returnType)
        assertEquals(File::class.java, method(dl, "get").returnType)
        method(dl, "get", android.os.CancellationSignal::class.java, Download.ProgressListener::class.java)
        assertEquals(java.lang.Float.TYPE, method(dl, "getSpeed").returnType)
        for (chain in listOf("tag", "directory", "previousDirectory", "maxBytes", "size", "threads", "resume", "allowEmpty", "strictStatus")) {
            val m = dl.methods.firstOrNull { it.name == chain }
                ?: error("Download 缺链式方法：$chain")
            assertEquals("Download.$chain 应返回 Download", Download::class.java, m.returnType)
        }

        // Path / Task / UriUtil：jar 实际调用的那几个。
        assertEquals(List::class.java, method(Path::class.java, "list", File::class.java).returnType)
        assertEquals(java.lang.Void.TYPE, method(Path::class.java, "move", File::class.java, File::class.java).returnType)
        assertEquals(Future::class.java, method(Task::class.java, "submit", Runnable::class.java).returnType)
        assertEquals(String::class.java, method(UriUtil::class.java, "resolve", String::class.java, String::class.java).returnType)
    }

    // ---------- 2. Net：req / cached / map / 流式 / 下载 ----------

    @Test
    fun req_returnsMetadataJson() {
        val net = Net()
        val json = JSONObject(net.req("$base/hello", "{}"))
        assertEquals(200, json.getInt("code"))
        assertEquals("hello", json.getString("content"))
        // 失败时带 error 键（Demo 的 checkResponse 靠 has("error") 分流）。
        val failed = JSONObject(net.req("http://127.0.0.1:9/nope", "{}"))
        assertTrue("失败的 req 应带 error 键，实际：$failed", failed.has("error"))
        net.close()
    }

    @Test
    fun cached_threeArg_ttlRefreshClear() {
        val net = Net()
        var calls = 0
        val loader = Callable<String> { calls++; "v$calls" }
        assertEquals("v1", net.cached("k1", "{\"ttl\":60000}", loader))
        assertEquals("v1", net.cached("k1", "{\"ttl\":60000}", loader))
        assertEquals(1, calls)
        assertEquals("v1", net.peek("k1"))
        net.clearCache("k1")
        assertNull(net.peek("k1"))
        assertEquals("v2", net.cached("k1", "{\"ttl\":60000}", loader))
        // 后台刷新：refresh 不阻塞，值随后更新。
        net.refresh("k1", "{\"ttl\":60000}", Callable { "v3" })
        var seen: String? = null
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            seen = net.peek("k1")
            if (seen == "v3") break
            Thread.sleep(50)
        }
        assertEquals("v3", seen)
        net.clearCache()
        assertNull(net.peek("k1"))
        net.close()
    }

    @Test
    fun map_list_parallel() {
        val net = Net()
        val mapper = object : Net.Mapper<String, String> {
            override fun apply(item: String, index: Int): String = "$item$index"
        }
        assertEquals(listOf("a0", "b1", "c2"), net.map(listOf("a", "b", "c"), mapper, 2))
        assertEquals(listOf("a0", "b1"), net.map(listOf("a", "b"), mapper))
        net.close()
    }

    @Test
    fun requestStreamAsync_readsBody() {
        val net = Net()
        val future = net.requestStreamAsync("$base/file", NetOptions.from("{\"timeout\":5000}"))
        val stream = future.get(10, TimeUnit.SECONDS)
        assertEquals(200, stream.code)
        assertTrue(stream.contentType.contains("octet-stream"))
        val out = ByteArrayOutputStream()
        stream.use { it.copyTo(out) }
        assertEquals(fileBytes.size, out.size())
        assertTrue(fileBytes.contentEquals(out.toByteArray()))
        net.close()
    }

    @Test
    fun download_void_writesFile() {
        val net = Net()
        val tmp = File.createTempFile("fix57-netdl-", ".bin")
        try {
            // 返回 void（编译期即证明；以前返回 File 会与 jar 的调用签名冲突）。
            net.download("$base/file", "{}", tmp)
            assertEquals(fileBytes.size, tmp.length().toInt())
            assertTrue(fileBytes.contentEquals(tmp.readBytes()))
        } finally {
            tmp.delete()
            net.close()
        }
    }

    @Test
    fun downloadClass_resumeAndStart() {
        val tmp = File.createTempFile("fix57-dl-", ".bin")
        try {
            // 断点续传：先写一半，resume 后补齐。
            tmp.writeBytes(fileBytes.copyOfRange(0, 1024))
            val resumed = Download.create("$base/file", tmp).resume(true).get()
            assertEquals(fileBytes.size, resumed.length().toInt())
            assertTrue(fileBytes.contentEquals(tmp.readBytes()))
            // 异步 start：success 回调带回文件。
            tmp.delete()
            val latch = CountDownLatch(1)
            val result = AtomicReference<File>()
            Download.create("$base/file", tmp).start(object : Download.Callback {
                override fun success(file: File) {
                    result.set(file)
                    latch.countDown()
                }

                override fun error(message: String) {
                    latch.countDown()
                }
            })
            assertTrue(latch.await(10, TimeUnit.SECONDS))
            assertNotNull(result.get())
            assertTrue(fileBytes.contentEquals(tmp.readBytes()))
        } finally {
            tmp.delete()
        }
    }

    // ---------- 3. Path / Task / UriUtil ----------

    @Test
    fun path_listMoveReadWrite() {
        val dir = File.createTempFile("fix57-path-", "").apply { delete(); mkdirs() }
        try {
            val a = File(dir, "b.txt").apply { writeText("B") }
            val b = File(dir, "a.txt").apply { writeText("A") }
            val listed = Path.list(dir).map { it.name }
            assertEquals(listOf("a.txt", "b.txt"), listed)
            assertTrue(Path.exists(a))
            assertEquals("A", Path.read(b))
            val moved = File(dir, "c.txt")
            Path.move(b, moved)
            assertFalse(b.exists())
            assertEquals("A", Path.read(moved))
            assertEquals(2, Path.list(dir).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun task_submit_runs() {
        val latch = CountDownLatch(1)
        val future = Task.submit(Runnable { latch.countDown() })
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        future.get(5, TimeUnit.SECONDS)
        val delayed = Task.submit(Callable<String> { "done" }, 50)
        assertEquals("done", delayed.get(5, TimeUnit.SECONDS))
    }

    @Test
    fun uriUtil_resolve() {
        assertEquals("http://a/b/d", UriUtil.resolve("http://a/b/c", "d"))
        assertEquals("http://a/b/d/e", UriUtil.resolve("http://a/b/c", "d/e"))
        assertEquals("https://x/y", UriUtil.resolve("http://a/b/c", "https://x/y"))
        assertEquals("http://a/b/file", UriUtil.resolve("http://a/b/c", "file"))
        assertEquals("d", UriUtil.getName("http://a/b/c/d?x=1"))
        assertEquals("http://a/b/c", UriUtil.stripQueryAndFragment("http://a/b/c?x=1#f"))
    }

    // ---------- 4. WebSocket：ws() 一次性 + connect() 长连 ----------

    /** 最小 WebSocket 回显服务（原始 ServerSocket + 握手 + 帧解析；closeAfterEcho=true 时回显一条就关）。 */
    private class WsEchoServer(val closeAfterEcho: Boolean) {
        private val serverSocket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val url: String get() = "ws://127.0.0.1:${serverSocket.localPort}/echo"
        @Volatile var stopped = false
        private val acceptThread = Thread({
            try {
                while (!stopped) {
                    val sock = serverSocket.accept()
                    Thread({ handle(sock) }, "ws-echo-conn").apply { isDaemon = true }.start()
                }
            } catch (_: Exception) {
            }
        }, "ws-echo-accept").apply { isDaemon = true }

        fun start() = acceptThread.start()
        fun stop() {
            stopped = true
            try { serverSocket.close() } catch (_: Exception) { }
        }

        private fun readExact(input: InputStream, n: Int): ByteArray? {
            val buf = ByteArray(n)
            var read = 0
            while (read < n) {
                val c = input.read(buf, read, n - read)
                if (c < 0) return null
                read += c
            }
            return buf
        }

        private fun handle(sock: Socket) {
            try {
                sock.soTimeout = 15000
                val input = sock.getInputStream()
                val output = sock.getOutputStream()
                val head = ByteArrayOutputStream()
                val one = ByteArray(1)
                while (true) {
                    if (input.read(one) < 0) return
                    head.write(one[0].toInt())
                    val bytes = head.toByteArray()
                    if (bytes.size >= 4 && bytes[bytes.size - 4] == '\r'.code.toByte() && bytes[bytes.size - 3] == '\n'.code.toByte() && bytes[bytes.size - 2] == '\r'.code.toByte() && bytes[bytes.size - 1] == '\n'.code.toByte()) break
                }
                val headerText = head.toString(Charsets.US_ASCII)
                val key = Regex("Sec-WebSocket-Key: (\\S+)").find(headerText)?.groupValues?.getOrNull(1) ?: return
                val accept = Base64.getEncoder().encodeToString(
                    MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.US_ASCII)),
                )
                output.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n").toByteArray(Charsets.US_ASCII))
                output.flush()
                while (true) {
                    val b0 = readExact(input, 1) ?: return
                    val b1 = readExact(input, 1) ?: return
                    val opcode = b0[0].toInt() and 0x0F
                    val masked = (b1[0].toInt() and 0x80) != 0
                    var len = b1[0].toInt() and 0x7F
                    if (len == 126) {
                        val ext = readExact(input, 2) ?: return
                        len = ((ext[0].toInt() and 0xFF) shl 8) or (ext[1].toInt() and 0xFF)
                    } else if (len == 127) {
                        val ext = readExact(input, 8) ?: return
                        len = 0
                        for (i in 2..7) len = (len shl 8) or (ext[i].toInt() and 0xFF)
                    }
                    val mask = if (masked) readExact(input, 4) ?: return else null
                    val payload = readExact(input, len) ?: return
                    if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                    when (opcode) {
                        0x8 -> {
                            output.write(byteArrayOf(0x88.toByte(), 0x00))
                            output.flush()
                            return
                        }
                        0x9 -> {
                            output.write(byteArrayOf(0x8A.toByte(), payload.size.toByte()))
                            output.write(payload)
                            output.flush()
                        }
                        0x1 -> {
                            // 回显文本帧（服务端不掩码）。
                            val frame = ByteArrayOutputStream()
                            frame.write(0x81)
                            if (payload.size < 126) frame.write(payload.size)
                            else {
                                frame.write(126)
                                frame.write(payload.size shr 8)
                                frame.write(payload.size and 0xFF)
                            }
                            frame.write(payload)
                            output.write(frame.toByteArray())
                            output.flush()
                            if (closeAfterEcho) return
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { sock.close() } catch (_: Exception) { }
            }
        }
    }

    @Test
    fun ws_returnsCollectedMessages() {
        val ws = WsEchoServer(closeAfterEcho = true).apply { start() }
        try {
            val net = Net()
            // data 发出去、服务端回显后关连接，ws() 随即返回。
            val json = JSONObject(net.ws(ws.url, "{\"timeout\":10000,\"data\":\"hello\"}"))
            assertEquals(200, json.getInt("code"))
            assertTrue("content 应含回显，实际：$json", json.getString("content").contains("hello"))
            net.close()
        } finally {
            ws.stop()
        }
    }

    @Test
    fun connect_echoAndCancel() {
        val ws = WsEchoServer(closeAfterEcho = false).apply { start() }
        try {
            val net = Net()
            val opened = CountDownLatch(1)
            val messages = mutableListOf<String>()
            val msgLatch = CountDownLatch(1)
            val socket = net.connect(ws.url, "{\"timeout\":10000}", NetSocket.Listener { _, event ->
                when (event.type) {
                    "open" -> opened.countDown()
                    "message" -> {
                        synchronized(messages) { messages.add(event.content as? String ?: "") }
                        msgLatch.countDown()
                    }
                }
            })
            assertTrue("10 秒内应连上", opened.await(10, TimeUnit.SECONDS))
            assertTrue(socket.send("ping"))
            assertTrue("10 秒内应收到回显", msgLatch.await(10, TimeUnit.SECONDS))
            assertTrue(messages.contains("ping"))
            socket.cancel()
            net.close()
        } finally {
            ws.stop()
        }
    }

    // ---------- 5. 现编测试 jar：蜘蛛真调新宿主 API ----------

    private fun buildProbeJar(): File {
        val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
            ?: error("测试需要 JDK（javax.tools.JavaCompiler）")
        val cp = System.getProperty("java.class.path")
        val work = File.createTempFile("fix57-probe-", "").apply { delete(); mkdirs() }
        val srcDir = File(work, "src").apply { mkdirs() }
        val classesDir = File(work, "classes").apply { mkdirs() }
        val source = """
            package com.github.catvod.spider;
            import com.github.catvod.crawler.Spider;
            import com.github.catvod.net.Download;
            import com.github.catvod.net.Net;
            import com.github.catvod.utils.Path;
            import com.github.catvod.utils.Task;
            import com.github.catvod.utils.UriUtil;
            import android.content.Context;
            import java.io.File;
            import java.util.Arrays;
            import java.util.List;
            import java.util.concurrent.Callable;
            import java.util.concurrent.CountDownLatch;
            import java.util.concurrent.TimeUnit;
            import java.util.concurrent.atomic.AtomicReference;
            import org.json.JSONObject;
            public class ApiProbeSpider extends Spider {
                private String base = "";
                @Override public void init(Context context, String extend) throws Exception { base = extend; }
                @Override public String homeContent(boolean filter) throws Exception {
                    net.sleep(50);
                    String cached = net.cached("probe", "{\"ttl\":60000}", new Callable<String>() {
                        public String call() { return "cached-ok"; }
                    });
                    net.clearCache("probe");
                    String content = new JSONObject(net.req(base + "/hello", "{}")).getString("content");
                    List<String> mapped = net.map(Arrays.asList("x", "y"), new Net.Mapper<String, String>() {
                        public String apply(String item, int index) { return item + index; }
                    }, 2);
                    File tmp = File.createTempFile("probe-dl-", ".bin");
                    final CountDownLatch latch = new CountDownLatch(1);
                    final AtomicReference<String> dlResult = new AtomicReference<String>("none");
                    Download.create(base + "/file", tmp).start(new Download.Callback() {
                        public void success(File file) { dlResult.set("ok:" + file.length()); latch.countDown(); }
                        public void error(String message) { dlResult.set("err:" + message); latch.countDown(); }
                    });
                    latch.await(10, TimeUnit.SECONDS);
                    tmp.delete();
                    File dir = new File(System.getProperty("java.io.tmpdir"), "probe-path-" + System.nanoTime());
                    dir.mkdirs();
                    File f = new File(dir, "a.txt");
                    f.createNewFile();
                    int listed = Path.list(dir).size();
                    Path.move(f, new File(dir, "b.txt"));
                    final CountDownLatch tLatch = new CountDownLatch(1);
                    Task.submit(new Runnable() { public void run() { tLatch.countDown(); } });
                    tLatch.await(5, TimeUnit.SECONDS);
                    String resolved = UriUtil.resolve("http://a/b/c", "d");
                    JSONObject probe = new JSONObject();
                    probe.put("cached", cached);
                    probe.put("req", content);
                    probe.put("mapped", String.join(",", mapped));
                    probe.put("download", dlResult.get());
                    probe.put("listed", listed);
                    probe.put("resolved", resolved);
                    return "{\"class\":[],\"probe\":" + probe.toString() + "}";
                }
            }
        """.trimIndent()
        val sourceFile = File(srcDir, "com/github/catvod/spider/ApiProbeSpider.java").apply {
            parentFile.mkdirs()
            writeText(source)
        }
        val task = compiler.getTask(
            null, null, null,
            listOf("-cp", cp, "-d", classesDir.absolutePath),
            null,
            compiler.getStandardFileManager(null, null, null).getJavaFileObjectsFromFiles(listOf(sourceFile)),
        )
        assertTrue("测试 jar 编译失败", task.call())
        val jar = File(work, "ApiProbeSpider.jar")
        java.util.jar.JarOutputStream(jar.outputStream()).use { out ->
            // 蜘蛛源码里的匿名类（Callable/Mapper/Callback/Runnable）会编
            // 成 ApiProbeSpider$1..$N，必须一起打进 jar——只打主类的话，
            // homeContent 一调就报 NoClassDefFoundError（$1 缺类）。
            val classFiles = classesDir.walkTopDown()
                .filter { it.isFile && it.extension == "class" }
                .sortedBy { it.absolutePath }
                .toList()
            assertTrue("编译产物缺失", classFiles.isNotEmpty())
            for (classFile in classFiles) {
                val entry = classFile.relativeTo(classesDir).path.replace(File.separatorChar, '/')
                out.putNextEntry(java.util.jar.JarEntry(entry))
                classFile.inputStream().use { it.copyTo(out) }
                out.closeEntry()
            }
        }
        return jar
    }

    @Test
    fun spiderJar_callsNewHostApi() {
        val jar = buildProbeJar()
        val loader = java.net.URLClassLoader(arrayOf(jar.toURI().toURL()), Spider::class.java.classLoader)
        val spider = SpiderJarLoader.createSpiderInstance(loader, "com.github.catvod.spider.ApiProbeSpider", "csp_ApiProbeSpider")
        spider.prepare("test")
        spider.init(null, base)
        val home = SpiderJarLoader.guardSpiderCall { spider.homeContent(true) }
        val probe = JSONObject(home).getJSONObject("probe")
        assertEquals("cached-ok", probe.getString("cached"))
        assertEquals("hello", probe.getString("req"))
        assertEquals("x0,y1", probe.getString("mapped"))
        assertTrue("下载应成功，实际：${probe.getString("download")}", probe.getString("download").startsWith("ok:4096"))
        assertEquals(1, probe.getInt("listed"))
        assertEquals("http://a/b/d", probe.getString("resolved"))
        spider.close()
    }

    // ---------- 6. 嗅探纯函数 ----------

    @Test
    fun pickBestCandidate_scoresAndTies() {
        assertNull(WebViewSniffer.pickBestCandidate(emptyList()))
        val mp4 = PageParser.MediaSource("http://x/a.mp4", "mp4", "WebView嗅探")
        val adM3u8 = PageParser.MediaSource("http://x/preview.m3u8", "hls", "WebView嗅探")
        val goodM3u8 = PageParser.MediaSource("http://x/index.m3u8", "hls", "WebView嗅探")
        // hls 100 分 > mp4 50 分；带 preview 的 hls 扣 70 只剩 30。
        assertEquals("http://x/index.m3u8", WebViewSniffer.pickBestCandidate(listOf(mp4, adM3u8, goodM3u8)))
        // 分相同取先嗅到的。
        val first = PageParser.MediaSource("http://x/1.m3u8", "hls", "WebView嗅探")
        val second = PageParser.MediaSource("http://x/2.m3u8", "hls", "WebView嗅探")
        assertEquals("http://x/1.m3u8", WebViewSniffer.pickBestCandidate(listOf(first, second)))
    }

    @Test
    fun buildClickJs_firstMatchOnly() {
        assertEquals("", WebViewSniffer.buildClickJs(emptyList()))
        val js = WebViewSniffer.buildClickJs(listOf("video", ".vjs-big-play-button"))
        assertTrue("只取第一个匹配元素", js.contains("querySelector("))
        assertFalse("不许 querySelectorAll 全点", js.contains("querySelectorAll"))
        assertTrue("video 元素调 play()", js.contains("play()"))
        assertTrue("其它元素调 click()", js.contains("click()"))
        val single = WebViewSniffer.buildClickJs(listOf("video"))
        assertTrue(single.contains("document.querySelector"))
    }

    @Test
    fun cookie_parentDomainFallbackAndEviction() {
        WebViewSniffer.clearCookies()
        try {
            // 父域回退是“向上查”：a.b.example.com 的请求先找自己的精确
            // host，再逐级试 b.example.com、example.com；反过来不行——
            // 存在子域的 cookie 不会给父域或兄弟子域的请求用。
            WebViewSniffer.rememberCookie("http://example.com/", "c=root")
            assertEquals("c=root", WebViewSniffer.cookieFor("http://a.b.example.com/x"))
            WebViewSniffer.rememberCookie("http://b.example.com/", "c=b")
            assertEquals("c=b", WebViewSniffer.cookieFor("http://a.b.example.com/x"))
            assertEquals("c=root", WebViewSniffer.cookieFor("http://example.com/"))
            assertEquals("", WebViewSniffer.cookieFor("http://other.com/"))
            // 64 条上限：插满后最旧一条被淘汰。
            WebViewSniffer.clearCookies()
            for (i in 0 until 65) WebViewSniffer.rememberCookie("http://h$i.example.net/", "v=$i")
            assertEquals("", WebViewSniffer.cookieFor("http://h0.example.net/"))
            assertEquals("v=64", WebViewSniffer.cookieFor("http://h64.example.net/"))
        } finally {
            WebViewSniffer.clearCookies()
        }
    }

    // ---------- 7. 本机代理：/proxy?do=jar 接蜘蛛 proxy() ----------

    private class StubProxySpider : Spider() {
        override fun proxy(params: Map<String, String>): Array<Any?> {
            val body = "#EXTM3U\n#EXTINF:10,\nhttp://127.0.0.1/seg.ts\n".toByteArray(Charsets.UTF_8)
            return arrayOf<Any?>(200, "application/vnd.apple.mpegurl", ByteArrayInputStream(body), mapOf("X-Test" to "1"))
        }
    }

    @Test
    fun localProxy_servesJarSpider() {
        val port = LocalProxy.ensureRunning()
        val previous = LocalProxy.spiderResolver
        LocalProxy.spiderResolver = { siteKey -> if (siteKey == "test") StubProxySpider() else null }
        try {
            val ok = java.net.URL("http://127.0.0.1:$port/proxy?do=jar&siteKey=test&demo=playlist").openConnection() as java.net.HttpURLConnection
            ok.connectTimeout = 5000
            ok.readTimeout = 5000
            try {
                assertEquals(200, ok.responseCode)
                assertEquals("1", ok.getHeaderField("X-Test"))
                val body = ok.inputStream.readBytes().toString(Charsets.UTF_8)
                assertTrue(body.contains("#EXTM3U"))
                assertTrue(body.contains("seg.ts"))
            } finally {
                ok.disconnect()
            }
            // 没加载的站照实 404。
            val missing = java.net.URL("http://127.0.0.1:$port/proxy?do=jar&siteKey=nope").openConnection() as java.net.HttpURLConnection
            missing.connectTimeout = 5000
            missing.readTimeout = 5000
            try {
                assertEquals(404, missing.responseCode)
            } finally {
                missing.disconnect()
            }
            // parseQuery：URL 解码 + 重复键取最后一个。
            assertEquals(mapOf("do" to "jar", "siteKey" to "a b", "x" to "2"), LocalProxy.parseQuery("do=jar&siteKey=a%20b&x=1&x=2"))
        } finally {
            LocalProxy.spiderResolver = previous
        }
    }
}
