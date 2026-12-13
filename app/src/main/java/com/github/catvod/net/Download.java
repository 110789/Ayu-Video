/**
 * v1.0.57 新增：下载器宿主类（最小实现，非上游逐字移植）。
 * 上游 Download.java（FongMi CatVodSpider 的 catvod-api，AGPL-3.0）是
 * 多线程断点续传下载器（约 50KB 字节码）；本 App 以前没有这个类，
 * jar 蜘蛛一调 Download.create(...) 就报 NoClassDefFoundError
 * （custom_spider.jar 的 AList/WebDAV 用它下文件；Demo 的 download()
 * 动作调 net.download，见 Net.java）。
 * 公开签名逐项对照 catvod-api.jar 的 javap 钉死：
 * - create(String, File)、构造方法 (String, File)/(Request, File)；
 * - 链式 tag/directory/previousDirectory/maxBytes/size/threads/
 *   resume/allowEmpty/strictStatus（均返回 Download）；
 * - get()、get(CancellationSignal, ProgressListener)、start(Callback)、
 *   cancel()/pause()（返回 Download）、getSpeed()、request()、close()。
 * - Callback：默认 progress(long,long,long)/paused()/progress(int)，
 *   抽象 error(String)/success(File)。
 * - ProgressListener.onProgress(long, long, float)。
 * 实现取舍（诚实写清）：本版是单线程 + Range 断点续传，不做上游的
 * 多线程分片（threads(n) 只记值、不分片——单线程照样能下完，只是
 * 大文件慢一些；蜘蛛只关心文件最终落盘，不关心分片数）。size(n)
 * 是期望总大小（用于进度分母，-1 表示未知）；maxBytes 是上限，
 * 超了抛错；strictStatus=true 时非 2xx 抛错（默认 false 时 404
 * 也会按错误报——与上游默认行为一致：非成功状态一律失败）。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../net/Download.java
 * 与 FongMi CatVodSpider 的 catvod-api；本文件沿用 AGPL-3.0。
 */
package com.github.catvod.net;

import android.os.CancellationSignal;

import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;

public final class Download implements AutoCloseable {

    public interface Callback {
        default void progress(long total, long downloaded, long speed) {
        }

        default void paused() {
        }

        default void progress(int percent) {
        }

        void error(String message);

        void success(File file);
    }

    public interface ProgressListener {
        void onProgress(long total, long downloaded, float speed);
    }

    private final String url;
    private final File file;
    private final Request request;
    private String tag;
    private String directory;
    private boolean previousDirectory;
    private long maxBytes = Long.MAX_VALUE;
    private long size = -1;
    private int threads;
    private boolean resume = true;
    private boolean allowEmpty;
    private boolean strictStatus;

    // cancel/pause 按代次生效：只作用于当时正在跑的那一轮，
    // 上一轮的 cancel 不会误杀下一轮 get()（以前靠 get() 开头
    // 复位布尔，竞态下会串）。
    private final java.util.concurrent.atomic.AtomicLong generation =
            new java.util.concurrent.atomic.AtomicLong(0);
    private final java.util.concurrent.atomic.AtomicLong cancelledGeneration =
            new java.util.concurrent.atomic.AtomicLong(-1);
    private final java.util.concurrent.atomic.AtomicLong pausedGeneration =
            new java.util.concurrent.atomic.AtomicLong(-1);
    private final AtomicLong downloaded = new AtomicLong(0);
    private final AtomicLong startedAt = new AtomicLong(0);
    private volatile okhttp3.Call call;
    private static final ExecutorService BACKGROUND =
            new java.util.concurrent.ThreadPoolExecutor(0, 8, 60L,
                    java.util.concurrent.TimeUnit.SECONDS,
                    new java.util.concurrent.LinkedBlockingQueue<>(64),
                    runnable -> {
                        Thread thread = new Thread(runnable, "catvod-download");
                        thread.setDaemon(true);
                        return thread;
                    });

    public Download(String url, File file) {
        this.url = url;
        this.file = file;
        this.request = new Request.Builder().url(url).build();
    }

    public Download(Request request, File file) {
        this.url = request.url().toString();
        this.file = file;
        this.request = request;
    }

    public static Download create(String url, File file) {
        return new Download(url, file);
    }

    public Download tag(String tag) {
        this.tag = tag;
        return this;
    }

    public Download directory(String directory) {
        this.directory = directory;
        return this;
    }

    public Download previousDirectory() {
        this.previousDirectory = true;
        return this;
    }

    public Download maxBytes(long maxBytes) {
        this.maxBytes = maxBytes;
        return this;
    }

    public Download size(long size) {
        this.size = size;
        return this;
    }

    public Download threads(int threads) {
        this.threads = Math.max(1, Math.min(threads, 16));
        return this;
    }

    public Download resume(boolean resume) {
        this.resume = resume;
        return this;
    }

    public Download allowEmpty(boolean allowEmpty) {
        this.allowEmpty = allowEmpty;
        return this;
    }

    public Download strictStatus(boolean strictStatus) {
        this.strictStatus = strictStatus;
        return this;
    }

    /** 当前下载速度（字节/秒；未开始返回 0）。 */
    public float getSpeed() {
        long start = startedAt.get();
        if (start == 0) return 0;
        long elapsedMs = System.currentTimeMillis() - start;
        if (elapsedMs <= 0) return 0;
        return downloaded.get() * 1000f / elapsedMs;
    }

    public Request request() {
        return request;
    }

    public File get() throws IOException {
        return get(null, null);
    }

    public File get(CancellationSignal signal, ProgressListener listener) throws IOException {
        return run(generation.incrementAndGet(), signal, listener);
    }

    private boolean stopped(long gen, CancellationSignal signal) {
        return cancelledGeneration.get() == gen || pausedGeneration.get() == gen
                || (signal != null && signal.isCanceled());
    }

    private File run(long gen, CancellationSignal signal, ProgressListener listener) throws IOException {
        startedAt.set(System.currentTimeMillis());
        File target = resolveTarget();
        if (target.getParentFile() != null) target.getParentFile().mkdirs();
        // 写 .part 临时文件，完成才原子替换 target：暂停/失败不毁
        // 已有完整文件，断点续传的半成品留在 .part。
        File part = new File(target.getAbsolutePath() + ".part");
        if (resume && !part.exists() && target.exists()
                && (size < 0 || target.length() < size)) {
            // 旧版半成品直接写在 target 里：挪到 .part 继续续传。
            target.renameTo(part);
        }
        if (size > 0 && target.exists() && target.length() == size && !part.exists()) {
            downloaded.set(size);
            return target;
        }
        long existing = resume && part.exists() ? part.length() : 0;
        if (size > 0 && existing == size) {
            moveAtomically(part, target);
            downloaded.set(size);
            return target;
        }
        if (size > 0 && existing > size) existing = 0;
        if (existing > maxBytes) throw new IOException("Download exceeds maxBytes");
        for (int attempt = 0; attempt < 2; attempt++) {
            Request.Builder builder = request.newBuilder();
            if (existing > 0) builder.header("Range", "bytes=" + existing + "-");
            else builder.removeHeader("Range");
            downloaded.set(existing);
            call = OkHttp.client().newCall(builder.build());
            try (Response response = call.execute()) {
                if (response.code() == 416 && existing > 0) {
                    // 416 完成判定：服务器总长 == 已有长度即已下完。
                    long total = parseRangeTotal(response.header("Content-Range"));
                    if (total == existing || (size > 0 && size == existing)) {
                        moveAtomically(part, target);
                        downloaded.set(existing);
                        return target;
                    }
                    if (attempt == 0) {
                        existing = 0;
                        continue;
                    }
                    throw new IOException("Download failed: HTTP 416 (existing=" + existing
                            + ", total=" + total + ")");
                }
                if (!response.isSuccessful()) {
                    throw new IOException("Download failed: HTTP " + response.code());
                }
                ResponseBody body = response.body();
                if (body == null) throw new IOException("Download failed: empty body");
                boolean append = response.code() == 206 && existing > 0;
                long total = size;
                if (response.code() == 206) {
                    // Content-Range 校验：start 必须等于已有长度，
                    // 否则续传会拼出错位文件——从头重下一次。
                    long[] range = parseContentRange(response.header("Content-Range"));
                    if (range == null || range[0] != existing) {
                        if (attempt == 0 && existing > 0) {
                            existing = 0;
                            continue;
                        }
                        throw new IOException("Download failed: bad Content-Range "
                                + response.header("Content-Range"));
                    }
                    if (total < 0 && range[2] > 0) total = range[2];
                }
                if (total < 0) {
                    long contentLength = body.contentLength();
                    total = contentLength < 0 ? -1
                            : (append ? contentLength + existing : contentLength);
                }
                try (InputStream input = body.byteStream();
                     RandomAccessFile output = new RandomAccessFile(part, "rw")) {
                    if (append) output.seek(existing);
                    else output.setLength(0);
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    long lastReport = System.currentTimeMillis();
                    while ((count = input.read(buffer)) != -1) {
                        if (stopped(gen, signal)) break;
                        if (downloaded.get() + count > maxBytes) {
                            throw new IOException("Download exceeds maxBytes");
                        }
                        downloaded.addAndGet(count);
                        output.write(buffer, 0, count);
                        long now = System.currentTimeMillis();
                        if (listener != null && now - lastReport >= 200) {
                            lastReport = now;
                            listener.onProgress(total, downloaded.get(), getSpeed());
                        }
                    }
                }
                if (stopped(gen, signal)) return target;
                if (!allowEmpty && part.length() == 0) {
                    throw new IOException("Download failed: empty file");
                }
                if (total > 0 && part.length() != total) {
                    throw new IOException("Download incomplete: " + part.length() + "/" + total);
                }
                moveAtomically(part, target);
                return target;
            } finally {
                call = null;
            }
        }
        throw new IOException("Download failed: range retry exhausted");
    }

    private static void moveAtomically(File from, File to) throws IOException {
        try {
            java.nio.file.Files.move(from.toPath(), to.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailed) {
            java.nio.file.Files.move(from.toPath(), to.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** "bytes start-end/total" → {start,end,total}，total 未知为 -1；解析不了返回 null。 */
    private static long[] parseContentRange(String header) {
        if (header == null) return null;
        try {
            String value = header.trim();
            if (!value.startsWith("bytes ")) return null;
            String rest = value.substring(6).trim();
            int slash = rest.lastIndexOf('/');
            if (slash < 0) return null;
            String range = rest.substring(0, slash).trim();
            String totalText = rest.substring(slash + 1).trim();
            long total = "*".equals(totalText) ? -1 : Long.parseLong(totalText);
            int dash = range.indexOf('-');
            if (dash < 0) return null;
            long start = Long.parseLong(range.substring(0, dash).trim());
            long end = Long.parseLong(range.substring(dash + 1).trim());
            if (start < 0 || end < start) return null;
            return new long[]{start, end, total};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 416 的 Content-Range 总长 → total；解析不了返回 -1。 */
    private static long parseRangeTotal(String header) {
        if (header == null) return -1;
        try {
            int slash = header.lastIndexOf('/');
            if (slash < 0) return -1;
            String total = header.substring(slash + 1).trim();
            return "*".equals(total) ? -1 : Long.parseLong(total);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    /** 异步下载：成功调 success，暂停调 paused，其余失败调 error。 */
    public void start(Callback callback) {
        long gen = generation.incrementAndGet();
        BACKGROUND.execute(() -> {
            try {
                File result = run(gen, null, null);
                if (callback == null) return;
                if (pausedGeneration.get() == gen) callback.paused();
                else if (cancelledGeneration.get() == gen) callback.error("Download cancelled");
                else callback.success(result);
            } catch (Throwable e) {
                if (callback != null) callback.error(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        });
    }

    public Download cancel() {
        cancelledGeneration.set(generation.get());
        okhttp3.Call c = call;
        if (c != null) c.cancel();
        return this;
    }

    public Download pause() {
        pausedGeneration.set(generation.get());
        okhttp3.Call c = call;
        if (c != null) c.cancel();
        return this;
    }

    @Override
    public void close() {
        cancel();
    }

    private File resolveTarget() {
        if (directory == null || directory.isEmpty()) return file;
        File dir = new File(directory);
        if (previousDirectory) dir = dir.getParentFile() == null ? dir : dir.getParentFile();
        return new File(dir, file.getName());
    }
}
