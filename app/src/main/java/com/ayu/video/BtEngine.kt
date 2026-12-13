package com.ayu.video

import android.content.Context
import com.frostwire.jlibtorrent.Priority
import com.frostwire.jlibtorrent.SessionManager
import com.frostwire.jlibtorrent.TorrentHandle
import com.frostwire.jlibtorrent.TorrentInfo
import java.io.File
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * v1.0.108 磁力 BT 引擎：开源 jlibtorrent（FrostWire，libtorrent
 * 绑定，BSD 许可）真做边下边播。magnet 先 fetchMagnet 拿元数据，
 * 选最大视频文件、其余文件 IGNORE、顺序 piece deadline 拉流，
 * 本机 HTTP Range 服务喂播放器（等 piece 到齐再吐字节）。
 * 开关关时不启动 SessionManager、不占内存；缓存目录可清。
 */
object BtEngine {
    @Volatile var appContext: Context? = null
    @Volatile private var session: SessionManager? = null
    @Volatile private var handle: TorrentHandle? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var streamFile: File? = null
    @Volatile private var streamSize: Long = 0
    @Volatile private var pieceLength: Int = 0
    @Volatile private var fileOffset: Long = 0
    private val pool = Executors.newCachedThreadPool { r -> Thread(r).apply { isDaemon = true } }

    private val VIDEO_EXT = listOf(".mp4", ".mkv", ".avi", ".mov", ".ts", ".flv", ".webm", ".m4v", ".wmv")

    /** 选最大视频文件下标（纯函数，可单测）；无视频取最大文件。 */
    internal fun pickVideoFile(names: List<String>, sizes: List<Long>): Int {
        if (names.isEmpty()) return -1
        val videoIdx = names.indices.filter { i -> VIDEO_EXT.any { names[i].lowercase().endsWith(it) } }
        val poolIdx = videoIdx.ifEmpty { names.indices.toList() }
        return poolIdx.maxByOrNull { sizes.getOrElse(it) { 0L } } ?: -1
    }

    @Synchronized
    private fun ensureSession(): SessionManager {
        session?.let { if (it.isRunning) return it }
        val s = SessionManager()
        s.start()
        session = s
        return s
    }

    fun cacheDir(ctx: Context): File = File(ctx.cacheDir, "bt").apply { mkdirs() }

    fun clearCache(ctx: Context) {
        stop()
        cacheDir(ctx).deleteRecursively()
    }

    @Synchronized
    fun stop() {
        try { server?.close() } catch (_: Exception) {}
        server = null
        try { session?.stop() } catch (_: Exception) {}
        session = null
        handle = null
    }

    /**
     * magnet/.torrent 地址 → 本机流地址。阻塞调用（IO 线程）：
     * 元数据最长等 90 秒，拿不到如实抛错。开关关直接抛错不启动。
     */
    fun streamUrlFor(url: String): String {
        if (!AppSettings.thunderEnabled.value) throw IllegalStateException("磁力模块已关闭，到设置/模块管理开启")
        val ctx = appContext ?: throw IllegalStateException("磁力引擎未初始化")
        val dir = cacheDir(ctx)
        val s = ensureSession()
        val ti: TorrentInfo = if (url.trim().lowercase().startsWith("magnet:")) {
            val bytes = s.fetchMagnet(url.trim(), 90, dir)
                ?: throw IllegalStateException("磁力元数据获取超时（种子无人做种或网络不通）")
            TorrentInfo(bytes)
        } else {
            // .torrent 链接先下载种子文件再解析
            val f = File(dir, "meta.torrent")
            val req = okhttp3.Request.Builder().url(url.trim()).build()
            AppHttp.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IllegalStateException("种子文件下载失败 HTTP ${resp.code}")
                f.writeBytes(resp.body?.bytes() ?: throw IllegalStateException("种子文件为空"))
            }
            TorrentInfo(f)
        }
        val fs = ti.files()
        val names = (0 until fs.numFiles()).map { fs.filePath(it) }
        val sizes = (0 until fs.numFiles()).map { fs.fileSize(it) }
        val idx = pickVideoFile(names, sizes)
        if (idx < 0) throw IllegalStateException("种子里没有可播文件")
        val priorities = Array(fs.numFiles()) { if (it == idx) Priority.SEVEN else Priority.IGNORE }
        s.download(ti, dir, null, priorities, null, null)
        var h: TorrentHandle? = null
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            h = s.find(ti)
            if (h != null && h.isValid) break
            Thread.sleep(300)
        }
        val th = h ?: throw IllegalStateException("磁力任务启动失败")
        handle = th
        // 顺序拉流：从文件头 piece 起设递增 deadline
        pieceLength = ti.pieceLength()
        fileOffset = fs.fileOffset(idx)
        val firstPiece = (fileOffset / pieceLength).toInt()
        val lastPiece = ((fileOffset + sizes[idx] - 1) / pieceLength).toInt()
        for (p in firstPiece..minOf(lastPiece, firstPiece + 64)) {
            try { th.setPieceDeadline(p, (p - firstPiece) * 1000) } catch (_: Exception) {}
        }
        streamFile = File(dir, names[idx])
        streamSize = sizes[idx]
        val port = ensureServer()
        val ext = names[idx].substringAfterLast('.', "mp4")
        return "http://127.0.0.1:$port/bt/stream.$ext"
    }

    @Synchronized
    private fun ensureServer(): Int {
        server?.let { if (!it.isClosed) return it.localPort }
        val ss = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        server = ss
        pool.execute {
            while (!ss.isClosed) {
                try {
                    val sock = ss.accept()
                    pool.execute { serve(sock) }
                } catch (_: Exception) { break }
            }
        }
        return ss.localPort
    }

    private fun serve(sock: Socket) {
        try {
            sock.soTimeout = 120_000
            val reader = sock.getInputStream().bufferedReader()
            val line = reader.readLine() ?: return
            var rangeStart = 0L
            var rangeEnd = streamSize - 1
            while (true) {
                val h = reader.readLine() ?: break
                if (h.isEmpty()) break
                if (h.lowercase().startsWith("range:")) {
                    val m = Regex("""bytes=(\d*)-(\d*)""").find(h)
                    if (m != null) {
                        rangeStart = m.groupValues[1].toLongOrNull() ?: 0L
                        rangeEnd = m.groupValues[2].toLongOrNull() ?: (streamSize - 1)
                    }
                }
            }
            if (rangeEnd >= streamSize) rangeEnd = streamSize - 1
            val out = sock.getOutputStream()
            val isHead = line.startsWith("HEAD")
            val partial = rangeStart > 0 || rangeEnd < streamSize - 1
            val head = buildString {
                append(if (partial) "HTTP/1.1 206 Partial Content\r\n" else "HTTP/1.1 200 OK\r\n")
                append("Content-Type: video/mp4\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Content-Length: ${rangeEnd - rangeStart + 1}\r\n")
                if (partial) append("Content-Range: bytes $rangeStart-$rangeEnd/$streamSize\r\n")
                append("\r\n")
            }
            out.write(head.toByteArray())
            if (isHead) { out.flush(); return }
            val f = streamFile ?: return
            // 等文件出现
            var waited = 0
            while (!f.exists() && waited < 120_000) { Thread.sleep(500); waited += 500 }
            RandomAccessFile(f, "r").use { raf ->
                var pos = rangeStart
                val buf = ByteArray(64 * 1024)
                while (pos <= rangeEnd) {
                    waitPiece(pos)
                    raf.seek(pos)
                    val want = minOf(buf.size.toLong(), rangeEnd - pos + 1).toInt()
                    val n = raf.read(buf, 0, want)
                    if (n <= 0) { Thread.sleep(300); continue }
                    out.write(buf, 0, n)
                    out.flush()
                    pos += n
                    // 顺序 deadline 跟着播放位置走
                    val p = ((fileOffset + pos) / pieceLength).toInt()
                    try { handle?.setPieceDeadline(p + 8, 0) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    /** 等目标位置所在 piece 下载到齐（最长 120 秒，超时也继续读已有字节）。 */
    private fun waitPiece(pos: Long) {
        val h = handle ?: return
        if (pieceLength <= 0) return
        val piece = ((fileOffset + pos) / pieceLength).toInt()
        var waited = 0
        while (waited < 120_000) {
            try { if (h.havePiece(piece)) return } catch (_: Exception) { return }
            Thread.sleep(300); waited += 300
        }
    }
}
