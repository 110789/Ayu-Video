package com.github.catvod.net;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import okhttp3.Headers;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * v1.0.12 最小实现（非上游逐字移植）：上游 Net.java 1246 行，带 NetStore/
 * NetCache/NetTrace/多路下载/WebSocket 等一整套，本 App 只保留蜘蛛运行时
 * 真正调用的同步请求方法（get/post/req/json/download/request/map/batch/
 * cached），用 OkHttp 直连 + 内存缓存实现。
 * - v1.0.57：补齐 jar 实测调用的剩余签名——ws()/requestStreamAsync()/
 *   connect()（WebSocket，见 NetSocket）、req() 返回元数据 JSON 串
 *   （与上游一致）、cached(key, optionsJson, Callable)/clearCache(key)/
 *   refresh(key, optionsJson, Callable)、map(List, Mapper, int)、
 *   download() 返回 void、sleep() 改实例方法。cached 的 persist=true
 *   写磁盘（cacheDir/netcache），其余仍是内存缓存。
 * - 默认请求头带浏览器 UA（很多站拒空 UA），超时默认 10 秒（与上游一致）。
 * - 响应体读入内存，上限 16MB（防大文件撑爆内存；下大文件走 download()）。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../net/Net.java。
 */
public final class Net implements AutoCloseable {

    private static final int TEXT_TIMEOUT = 15000;
    private static final int MAX_BODY_BYTES = 16 * 1024 * 1024;
    private static final long CACHE_TTL_MS = 10 * 60 * 1000;
    private static final String BROWSER_UA = "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36";

    public interface Cookies {
        String getCookie(String url);

        boolean setCookie(String url, String cookie);
    }

    public interface Mapper<T, R> {
        R apply(T item, int index) throws Exception;
    }

    public Net() {
        this(null, null);
    }

    public Net(Cookies cookies) {
        this(cookies, null);
    }

    public Net(Cookies cookies, String siteKey) {
        this.cookies = cookies;
        this.siteKey = siteKey == null ? "" : siteKey;
        this.cache = new ConcurrentHashMap<>();
    }

    private final Cookies cookies;
    private final String siteKey;
    private final Map<String, CacheEntry> cache;
    private volatile boolean closed;
    private final ExecutorService pool = Executors.newCachedThreadPool();

    /**
     * v1.0.72 JAR-1：webSocket/socketAsync 的截止期调度（FongMi Net.DEADLINES
     * 同款作用；单线程守护线程，只发超时回调、不跑业务）。
     */
    private static final ScheduledExecutorService DEADLINES = Executors.newScheduledThreadPool(1, r -> {
        Thread t = new Thread(r, "catvod-net-deadline");
        t.setDaemon(true);
        return t;
    });

    public String getSiteKey() {
        return siteKey;
    }

    public Net session() {
        return new Net(new SessionCookies(), siteKey);
    }

    public String getCookie(String url) {
        return cookies == null ? null : cookies.getCookie(url);
    }

    public boolean setCookie(String url, String cookie) {
        return cookies != null && cookies.setCookie(url, cookie);
    }

    /**
     * v1.0.57：改实例方法（与上游一致）。以前是 static，jar 里
     * net.sleep(250) 编出来是 invoke-virtual，调 static 方法会在
     * 运行时报 IncompatibleClassChangeError（custom_spider.jar 的
     * Demo 已证实：onDialog/showQRCode 里都调它）。
     */
    public void sleep(long millis) throws InterruptedIOException {
        sleep(millis, 0);
    }

    public void sleep(long millis, int nanos) throws InterruptedIOException {
        try {
            Thread.sleep(millis, nanos);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("sleep interrupted");
        }
    }

    // ---------- 缓存（内存 + 可选磁盘持久化；上游是 NetCache） ----------

    public String cached(String key, Supplier<String> loader) {
        return cached(key, loader, CACHE_TTL_MS);
    }

    public String cached(String key, Supplier<String> loader, long ttlMs) {
        checkOpen();
        CacheEntry entry = cache.get(key);
        if (entry != null && System.currentTimeMillis() - entry.at < ttlMs) return entry.value;
        String value = loader.get();
        if (value != null) cache.put(key, new CacheEntry(System.currentTimeMillis(), value));
        return value;
    }

    /**
     * v1.0.57：上游签名的 cached(key, optionsJson, Callable)——
     * custom_spider.jar 的 Demo 的 ttl_cache/ttl_persist 动作调它
     * （options: {"ttl":60000,"stale":false,"persist":true}）。
     * stale=true 且已过期时先回旧值、后台刷新；persist=true 时同时
     * 写磁盘（cacheDir/netcache/<key 的 sha256>），App 重启后仍能读到。
     */
    public String cached(String key, String options, Callable<String> loader) throws Exception {
        checkOpen();
        NetOptions parsed = NetOptions.from(options);
        long ttlMs = cacheTtlFrom(parsed);
        boolean stale = cacheStaleFrom(parsed);
        boolean persist = cachePersistFrom(parsed);
        CacheEntry entry = cache.get(key);
        long now = System.currentTimeMillis();
        if (entry != null && now - entry.at < ttlMs) return entry.value;
        if (entry != null && stale) {
            pool.execute(() -> {
                try {
                    String fresh = loader.call();
                    if (fresh != null) putCache(key, fresh, persist);
                } catch (Exception ignored) {
                }
            });
            return entry.value;
        }
        if (entry == null && persist) {
            CacheEntry disk = readPersistedCacheEntry(key);
            if (disk != null) {
                // TTL 按磁盘记录的写入时间判（以前读回时用当前时间，
                // 过期记录每次重启都“续命”）。
                cache.put(key, disk);
                if (now - disk.at < ttlMs) return disk.value;
                if (stale) {
                    pool.execute(() -> {
                        try {
                            String fresh = loader.call();
                            if (fresh != null) putCache(key, fresh, persist);
                        } catch (Exception ignored) {
                        }
                    });
                    return disk.value;
                }
            }
        }
        String value = loader.call();
        if (value != null) putCache(key, value, persist);
        return value;
    }

    private void putCache(String key, String value, boolean persist) {
        cache.put(key, new CacheEntry(System.currentTimeMillis(), value));
        if (persist) writePersistedCache(key, value);
    }

    private long cacheTtlFrom(NetOptions options) {
        long ttl = options.getTtl();
        return ttl > 0 ? ttl : CACHE_TTL_MS;
    }

    private boolean cacheStaleFrom(NetOptions options) {
        return options.isStale();
    }

    private boolean cachePersistFrom(NetOptions options) {
        return options.isPersist();
    }

    /** 磁盘持久化缓存的目录（cacheDir/netcache；Runtime 未初始化时返回 null，不落盘）。 */
    private File persistCacheDir() {
        try {
            android.content.Context ctx = com.github.catvod.Runtime.context();
            if (ctx == null) return null;
            File dir = new File(ctx.getCacheDir(), "netcache");
            dir.mkdirs();
            return dir;
        } catch (Exception e) {
            return null;
        }
    }

    /** 磁盘缓存文件名含 siteKey 指纹：同 key 不同站不串数据；
     * 前缀让 clearCache() 能只删本站的磁盘文件。 */
    private String persistFileName(String key) {
        return com.github.catvod.utils.Crypto.sha256(siteKey).substring(0, 16)
                + "-" + com.github.catvod.utils.Crypto.sha256(siteKey + "\u0001" + key);
    }

    private String persistPrefix() {
        return com.github.catvod.utils.Crypto.sha256(siteKey).substring(0, 16) + "-";
    }

    private void writePersistedCache(String key, String value) {
        try {
            File dir = persistCacheDir();
            if (dir == null) return;
            File file = new File(dir, persistFileName(key));
            // 首行写写入时间（TTL 判据），其余是值原文。
            String payload = "AYU1 " + System.currentTimeMillis() + "\n" + value;
            File tmp = new File(dir, persistFileName(key) + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            if (!tmp.renameTo(file)) {
                try (FileOutputStream out = new FileOutputStream(file)) {
                    out.write(payload.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }

    private CacheEntry readPersistedCacheEntry(String key) {
        try {
            File dir = persistCacheDir();
            if (dir == null) return null;
            File file = new File(dir, persistFileName(key));
            if (!file.exists()) return null;
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            String text = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
            if (text.startsWith("AYU1 ")) {
                int newline = text.indexOf('\n');
                if (newline > 0) {
                    long at = Long.parseLong(text.substring(5, newline).trim());
                    return new CacheEntry(at, text.substring(newline + 1));
                }
            }
            // 旧格式无写入时间：按文件 mtime 判 TTL。
            return new CacheEntry(file.lastModified(), text);
        } catch (Exception e) {
            return null;
        }
    }

    private void deletePersistedCache(String key) {
        try {
            File dir = persistCacheDir();
            if (dir == null) return;
            new File(dir, persistFileName(key)).delete();
        } catch (Exception ignored) {
        }
    }

    private void deleteAllPersistedCache() {
        try {
            File dir = persistCacheDir();
            if (dir == null) return;
            File[] files = dir.listFiles();
            if (files == null) return;
            String prefix = persistPrefix();
            for (File file : files) {
                if (file.getName().startsWith(prefix)) file.delete();
            }
        } catch (Exception ignored) {
        }
    }

    public CompletableFuture<String> cachedAsync(String key, Supplier<String> loader) {
        checkOpen();
        return CompletableFuture.supplyAsync(() -> cached(key, loader), pool);
    }

    public String peek(String key) {
        CacheEntry entry = cache.get(key);
        if (entry != null) return entry.value;
        // 内存没有时看磁盘持久化那份（重启后 peek 不再恒空）。
        CacheEntry disk = readPersistedCacheEntry(key);
        return disk == null ? null : disk.value;
    }

    public String refresh(String key) {
        cache.remove(key);
        deletePersistedCache(key);
        return null;
    }

    public void clearCache() {
        cache.clear();
        // 磁盘持久化那份一并删（以前只清内存，重启后旧值复活）。
        deleteAllPersistedCache();
    }

    /** v1.0.57：上游签名的 clearCache(key)——Demo 的 ttl_clear 动作调它。 */
    public void clearCache(String key) {
        cache.remove(key);
        deletePersistedCache(key);
    }

    /**
     * v1.0.72 JAR-2：FongMi Net.java:252 invalidateCache——条件失效：
     * 只有当前缓存值与 expected 相等时才清掉该 key（含磁盘持久化那份，
     * 与 clearCache(key) 同路），返回 true；值不等时返回 false、不动
     * 缓存（key 不存在且 expected 为 null 时按 FongMi 语义返回 true）。
     * 已知差异：FongMi 的 NetCache 有在途加载（Flight）登记，值相等但
     * 有加载在途时返回 false；本 App 的缓存是朴素 ConcurrentHashMap、
     * 无在途登记，该守卫恒不触发。
     */
    public boolean invalidateCache(String key, String expected) {
        String current = peek(key);
        if (!Objects.equals(current, expected)) return false;
        clearCache(key);
        return true;
    }

    /**
     * v1.0.57：上游签名的 refresh(key, optionsJson, Callable)——Demo 的
     * ttl_background 动作调它。后台跑 loader，跑完更新缓存（persist
     * 按 options），不阻塞调用方、不返回值。
     */
    public void refresh(String key, String options, Callable<String> loader) {
        checkOpen();
        NetOptions parsed = NetOptions.from(options);
        boolean persist = cachePersistFrom(parsed);
        pool.execute(() -> {
            try {
                String value = loader.call();
                if (value != null) putCache(key, value, persist);
            } catch (Exception ignored) {
            }
        });
    }

    // ---------- 快捷方法（返回 body 文本或元数据 JSON 串） ----------

    public String json(String url) throws Exception {
        return request(url, NetOptions.text("GET", null, null, TEXT_TIMEOUT)).json(NetOptions.from(null));
    }

    public String jsonText(String url) throws Exception {
        return text(url, NetOptions.text("GET", null, null, TEXT_TIMEOUT));
    }

    public String json(String url, String options) throws Exception {
        return request(url, NetOptions.from(options)).json(NetOptions.from(options));
    }

    public String jsonText(String url, String options) throws Exception {
        return text(url, NetOptions.from(options));
    }

    public String get(String url) throws Exception {
        return text(url, NetOptions.text("GET", null, null, TEXT_TIMEOUT));
    }

    public String get(String url, Map<String, String> headers) throws Exception {
        return text(url, NetOptions.text("GET", null, headers, TEXT_TIMEOUT));
    }

    public String get(String url, int timeout) throws Exception {
        return text(url, NetOptions.text("GET", null, null, timeout));
    }

    public String get(String url, String options) throws Exception {
        return text(url, NetOptions.from(options));
    }

    public String post(String url, String json) throws Exception {
        return text(url, NetOptions.text("POST", json, null, TEXT_TIMEOUT));
    }

    public String post(String url, String json, Map<String, String> headers) throws Exception {
        return text(url, NetOptions.text("POST", json, headers, TEXT_TIMEOUT));
    }

    public String post(String url, String json, String options) throws Exception {
        NetOptions parsed = NetOptions.from(options);
        if (json != null) parsed = NetOptions.text("POST", json, parsed.getHeader(), parsed.getTimeout());
        return text(url, parsed);
    }

    /**
     * v1.0.57：WebSocket 一次性请求（与上游 ws() 同款语义）——连上后
     * 若 options.data 有值就发出去，收集对方发回的消息直到对方关闭
     * 或超时（options.timeout，默认 15 秒），返回元数据 JSON
     * {"code":200,"headers":{},"content":"收到的消息拼接"}；连不上
     * 或超时且一条消息都没收到，返回带 error 的失败 JSON。
     * Demo 的 websocket() 动作调它（读 code/content/error）。
     */
    public String ws(String url) throws Exception {
        return ws(url, (String) null);
    }

    public String ws(String url, String options) throws Exception {
        NetOptions parsed = NetOptions.from(options);
        return wsResult(url, parsed).json(parsed);
    }

    public Object[] reqParts(String url, String options) throws Exception {
        return request(url, NetOptions.from(options)).parts(NetOptions.from(options));
    }

    public Object[] wsParts(String url, String options) throws Exception {
        NetOptions parsed = NetOptions.from(options);
        return wsResult(url, parsed).parts(parsed);
    }

    /**
     * v1.0.72 JAR-1：FongMi Net.java:673 webSocket——长连 WebSocket，
     * 首条消息即完成。语义与一次性的 ws() 不同：ws() 收集全部消息直到
     * 对方关闭或超时、返回 code 200；这里按 FongMi NetExchange 语义：
     * 首条消息（文本或二进制）返回 code 101 的 Result，关闭前无消息
     * 按失败，超时按 SocketTimeoutException 失败；complete 恰好调一次。
     * url/超时非法也走失败 Result，不抛异常（与 FongMi openSocket 的
     * try/catch 一致）。底层转调与 connect() 同款的 OkHttp WebSocket
     * 内核（client.newWebSocket + WebSocketListener），不另起新栈。
     */
    public void webSocket(String url, NetOptions options, Consumer<Result> complete) {
        openSocket(url, options, complete, null);
    }

    /**
     * v1.0.72 JAR-1：FongMi Net.java:677 socketAsync——webSocket 的
     * Future 版；取消 Future 即取消底层的 WebSocket 交换（与 FongMi
     * whenComplete 里 isCancelled 即 exchange.cancel() 一致）。
     */
    public CompletableFuture<Result> socketAsync(String url, NetOptions options) {
        CompletableFuture<Result> future = new CompletableFuture<>();
        AtomicReference<okhttp3.WebSocket> socketRef = new AtomicReference<>();
        openSocket(url, options, future::complete, socketRef);
        future.whenComplete((result, error) -> {
            if (future.isCancelled()) {
                okhttp3.WebSocket socket = socketRef.get();
                if (socket != null) socket.cancel();
            }
        });
        return future;
    }

    private void openSocket(String url, NetOptions options, Consumer<Result> complete, AtomicReference<okhttp3.WebSocket> socketRef) {
        if (complete == null) throw new IllegalArgumentException("WebSocket requires a completion callback");
        NetOptions parsed = options == null ? new NetOptions() : options;
        AtomicBoolean done = new AtomicBoolean(false);
        AtomicReference<ScheduledFuture<?>> deadlineRef = new AtomicReference<>();
        AtomicReference<okhttp3.WebSocket> ref = socketRef != null ? socketRef : new AtomicReference<>();
        AtomicReference<okhttp3.Headers> headersRef = new AtomicReference<>(new okhttp3.Headers.Builder().build());
        Consumer<Result> finish = result -> {
            if (!done.compareAndSet(false, true)) return;
            ScheduledFuture<?> deadline = deadlineRef.get();
            if (deadline != null) deadline.cancel(false);
            complete.accept(result);
        };
        try {
            checkOpen();
            if (url == null || url.isEmpty()) {
                finish.accept(Result.failure("URL must not be empty"));
                return;
            }
            long timeoutMs = parsed.getTimeout();
            // FongMi openSocket：timeout<=0 即 IllegalArgumentException
            //（“WebSocket requires a deadline”），由外层 catch 转成失败
            // Result 交给 complete，不直接抛给调用方。
            if (timeoutMs <= 0) throw new IllegalArgumentException("WebSocket requires a deadline");
            OkHttpClient client = OkHttp.client().newBuilder()
                    .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build();
            if (parsed.getPing() > 0) {
                client = client.newBuilder().pingInterval(parsed.getPing(), TimeUnit.MILLISECONDS).build();
            }
            Request request = buildRequest(url, parsed);
            ScheduledFuture<?> deadline = DEADLINES.schedule(() -> {
                finish.accept(Result.failure(new SocketTimeoutException("WebSocket timed out")));
                okhttp3.WebSocket socket = ref.get();
                if (socket != null) socket.cancel();
            }, timeoutMs, TimeUnit.MILLISECONDS);
            deadlineRef.set(deadline);
            okhttp3.WebSocket socket = client.newWebSocket(request, new okhttp3.WebSocketListener() {
                @Override
                public void onOpen(okhttp3.WebSocket ws, okhttp3.Response response) {
                    ref.set(ws);
                    headersRef.set(response.headers());
                    saveResponseCookies(response, parsed);
                    if (done.get()) {
                        ws.cancel();
                        return;
                    }
                    String message = socketMessage(parsed);
                    if (message != null && !ws.send(message)) {
                        finish.accept(Result.failure("IOException: WebSocket send failed"));
                    }
                }

                @Override
                public void onMessage(okhttp3.WebSocket ws, String text) {
                    finish.accept(Result.success(101, headersRef.get(), text.getBytes(java.nio.charset.StandardCharsets.UTF_8), false));
                }

                @Override
                public void onMessage(okhttp3.WebSocket ws, okio.ByteString bytes) {
                    finish.accept(Result.success(101, headersRef.get(), bytes.toByteArray(), false));
                }

                @Override
                public void onClosing(okhttp3.WebSocket ws, int code, String reason) {
                    finish.accept(Result.failure("IOException: WebSocket closed before a message"));
                    ws.close(code, reason);
                }

                @Override
                public void onClosed(okhttp3.WebSocket ws, int code, String reason) {
                    finish.accept(Result.failure("IOException: WebSocket closed before a message"));
                }

                @Override
                public void onFailure(okhttp3.WebSocket ws, Throwable t, okhttp3.Response response) {
                    if (response != null) {
                        saveResponseCookies(response, parsed);
                        finish.accept(Result.handshakeFailure(response.code(), response.headers()));
                    } else {
                        finish.accept(Result.failure(t));
                    }
                }
            });
            ref.set(socket);
            if (done.get()) socket.cancel();
        } catch (Exception e) {
            finish.accept(Result.failure(e));
        }
    }

    /**
     * v1.0.72 JAR-1：FongMi NetOptions.message() 同款——握手成功后发出去
     * 的首条消息：options.data 优先（字符串原样、其余类型转字符串），
     * 无 data 时用 body；两者皆无返回 null、不发消息。
     */
    private static String socketMessage(NetOptions options) {
        Object data = options.getData();
        if (data == null) return options.getBody();
        if (data instanceof String text) return text;
        return String.valueOf(data);
    }

    private Result wsResult(String url, NetOptions options) {
        checkOpen();
        if (url == null || url.isEmpty()) return Result.failure("URL must not be empty");
        NetOptions parsed = options == null ? new NetOptions() : options;
        long timeoutMs = parsed.getTimeout() > 0 ? parsed.getTimeout() : TEXT_TIMEOUT;
        OkHttpClient client = OkHttp.client().newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build();
        if (parsed.getPing() > 0) {
            client = client.newBuilder().pingInterval(parsed.getPing(), TimeUnit.MILLISECONDS).build();
        }
        Request request = buildRequest(url, parsed);
        StringBuilder received = new StringBuilder();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicReference<String> failure = new java.util.concurrent.atomic.AtomicReference<>();
        boolean finished = false;
        okhttp3.WebSocket socket = client.newWebSocket(request, new okhttp3.WebSocketListener() {
            @Override
            public void onOpen(okhttp3.WebSocket ws, okhttp3.Response response) {
                Object data = parsed.getData();
                if (data != null) {
                    String text = data instanceof String ? (String) data : String.valueOf(data);
                    if (!text.isEmpty()) ws.send(text);
                }
            }

            @Override
            public void onMessage(okhttp3.WebSocket ws, String text) {
                synchronized (received) {
                    received.append(text);
                }
            }

            @Override
            public void onMessage(okhttp3.WebSocket ws, okio.ByteString bytes) {
                synchronized (received) {
                    received.append(Base64.getEncoder().encodeToString(bytes.toByteArray()));
                }
            }

            @Override
            public void onClosing(okhttp3.WebSocket ws, int code, String reason) {
                ws.close(code, reason);
                done.countDown();
            }

            @Override
            public void onClosed(okhttp3.WebSocket ws, int code, String reason) {
                done.countDown();
            }

            @Override
            public void onFailure(okhttp3.WebSocket ws, Throwable t, okhttp3.Response response) {
                failure.set(t == null ? "WebSocket failure" : String.valueOf(t.getMessage()));
                done.countDown();
            }
        });
        try {
            finished = done.await(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                try {
                    socket.close(1000, null);
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Result.failure("WebSocket interrupted");
        }
        String body;
        synchronized (received) {
            body = received.toString();
        }
        if (body.isEmpty() && failure.get() != null) return Result.failure(failure.get());
        // v1.0.57：等满超时仍一条消息都没收到，不是成功——按失败报，
        // 不然蜘蛛会以为握手成功、拿着空 content 往下走。
        if (body.isEmpty() && !finished) return Result.failure("WebSocket timeout: no message received");
        return Result.success(200, new okhttp3.Headers.Builder().build(), body.getBytes(java.nio.charset.StandardCharsets.UTF_8), true);
    }

    // ---------- 核心请求 ----------

    /**
     * v1.0.57：改回 String（与上游一致）——返回元数据 JSON
     * {"code":200,"headers":{...},"content":"..."}。以前返回 Result，
     * jar 里 net.req(url, json) 编出来要的是 String，运行时会报
     * NoSuchMethodError（Demo 的 request()/requestSummary()/session
     * 动作都调它）。本 App 自己的代码不调 req()，只调 request()。
     */
    public String req(String url, String options) throws Exception {
        NetOptions parsed = NetOptions.from(options);
        return request(url, parsed).json(parsed);
    }

    public String req(String url, NetOptions options) throws Exception {
        NetOptions parsed = options == null ? new NetOptions() : options;
        return request(url, parsed).json(parsed);
    }

    public Result request(String url, String options) throws Exception {
        return request(url, NetOptions.from(options));
    }

    public Result request(String url, NetOptions options) throws Exception {
        checkOpen();
        if (url == null || url.isEmpty()) throw new IllegalArgumentException("URL must not be empty");
        NetOptions parsed = options == null ? new NetOptions() : options;
        OkHttpClient client = clientFor(parsed, false);
        Request request = buildRequest(url, parsed);
        try (Response response = executeWithRedirects(client, request, parsed)) {
            saveResponseCookies(response, parsed);
            ResponseBody responseBody = response.body();
            byte[] body = responseBody == null ? new byte[0] : readCapped(responseBody.byteStream(), MAX_BODY_BYTES);
            // v1.0.67：撞上验证页时不返回“成功但空内容”的 Result——直接抛
            // ChallengeException（IOException 子类），Store 认它走 WebView
            // 验证 + 同步 Cookie + 自动重试。只扫前 200KB（验证页的特征
            // 都在页头附近；正常大 JSON 不用全扫）。
            String snippet = new String(body, 0, Math.min(body.length, 200_000), java.nio.charset.StandardCharsets.UTF_8);
            java.util.List<String> markers = ChallengeDetector.findMarkers(response.code(), response.headers().toMultimap(), snippet);
            if (!markers.isEmpty()) throw new ChallengeException(url, response.code(), markers);
            return Result.success(response.code(), response.headers(), body, true);
        } catch (ChallengeException e) {
            throw e;
        } catch (IOException e) {
            return Result.failure(e);
        }
    }

    public CompletableFuture<Result> requestAsync(String url, String options) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                return request(url, NetOptions.from(options));
            } catch (Exception e) {
                return Result.failure(e);
            }
        }, pool);
    }

    public <T> Future<T> enqueue(String url, String options, Function<Result, T> callback) {
        return pool.submit((Callable<T>) () -> callback.apply(request(url, NetOptions.from(options))));
    }

    public void enqueue(String url, String options, Consumer<Result> callback) {
        pool.submit(() -> {
            try {
                callback.accept(request(url, NetOptions.from(options)));
            } catch (Exception ignored) {
            }
        });
    }

    /**
     * v1.0.57：上游签名的 requestStreamAsync(String, NetOptions)，
     * 返回 CompletableFuture<StreamResult>（流式读 body，不进内存；
     * Demo 的 openStream/countStreamBytes 调它，proxy("stream") 动作
     * 把 StreamResult 当 InputStream 交给播放器）。
     * 以前是 (String, String)->Result 还抛 UnsupportedOperationException，
     * jar 里编出来的调用根本链不上。
     */
    public CompletableFuture<StreamResult> requestStreamAsync(String url, NetOptions options) throws Exception {
        checkOpen();
        if (url == null || url.isEmpty()) throw new IllegalArgumentException("URL must not be empty");
        NetOptions parsed = options == null ? new NetOptions() : options;
        OkHttpClient client = clientFor(parsed, false);
        Request request = buildRequest(url, parsed);
        CompletableFuture<StreamResult> future = new CompletableFuture<>();
        pool.execute(() -> {
            try {
                Response response = executeWithRedirects(client, request, parsed);
                ResponseBody body = response.body();
                if (body == null) {
                    try {
                        response.close();
                    } catch (Exception ignored) {
                    }
                    future.completeExceptionally(new IOException("Empty response body"));
                    return;
                }
                saveResponseCookies(response, parsed);
                future.complete(new StreamResult(Net.this, response, body));
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    /**
     * v1.0.66：同步流式打开（与 requestStreamAsync 同款语义，同步返回
     * StreamResult；供 py 的 self.net.openStream/stream 用——Python 侧
     * 按约定调 openStream(url, options)，再用 StreamResult.metadata() /
     * readChunk(int) 读元数据与分块，用完 close）。响应 Set-Cookie 按
     * usesCookies 门控回写（与 request() 一致）。
     */
    public StreamResult openStream(String url, String options) throws Exception {
        checkOpen();
        if (url == null || url.isEmpty()) throw new IllegalArgumentException("URL must not be empty");
        NetOptions parsed = NetOptions.from(options);
        OkHttpClient client = clientFor(parsed, false);
        Request request = buildRequest(url, parsed);
        Response response = executeWithRedirects(client, request, parsed);
        ResponseBody body = response.body();
        if (body == null) {
            try {
                response.close();
            } catch (Exception ignored) {
            }
            throw new IOException("Empty response body");
        }
        saveResponseCookies(response, parsed);
        return new StreamResult(this, response, body);
    }

    /**
     * v1.0.57：上游签名的 connect(url, optionsJson, listener)，
     * 返回 NetSocket（长连 WebSocket；Demo 的 connectSocket/弹幕调它）。
     * 以前这个方法根本不存在，jar 一调就报 NoSuchMethodError。
     */
    public NetSocket connect(String url, String options, NetSocket.Listener listener) throws Exception {
        checkOpen();
        if (url == null || url.isEmpty()) throw new IllegalArgumentException("URL must not be empty");
        NetOptions parsed = NetOptions.from(options);
        long timeoutMs = parsed.getTimeout() > 0 ? parsed.getTimeout() : TEXT_TIMEOUT;
        OkHttpClient client = OkHttp.client().newBuilder()
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(parsed.getIdle() > 0 ? parsed.getIdle() : timeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build();
        if (parsed.getPing() > 0) {
            client = client.newBuilder().pingInterval(parsed.getPing(), TimeUnit.MILLISECONDS).build();
        }
        NetSocket socket = new NetSocket(this, url, parsed, listener);
        socket.start(client, buildRequest(url, parsed));
        return socket;
    }

    // ---------- 并行 map / batch ----------

    public <T, R> List<R> map(String json, Mapper<T, R> mapper) throws Exception {
        return map(json, 0, mapper);
    }

    @SuppressWarnings("unchecked")
    public <T, R> List<R> map(String json, int limit, Mapper<T, R> mapper) throws Exception {
        checkOpen();
        JSONArray array = new JSONArray(json == null ? "[]" : json);
        List<R> results = new ArrayList<>(Collections.nCopies(array.length(), null));
        if (limit <= 1) {
            for (int i = 0; i < array.length(); i++) results.set(i, mapper.apply((T) array.get(i), i));
            return results;
        }
        ExecutorService executor = Executors.newFixedThreadPool(Math.max(1, Math.min(Math.min(limit, 64), array.length())));
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    try {
                        results.set(index, mapper.apply((T) array.get(index), index));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) future.get();
        } finally {
            executor.shutdownNow();
        }
        return results;
    }

    /**
     * v1.0.57：上游签名的 map(List, Mapper[, int])——Demo 的 parallel_map
     * 动作调 net.map(urls, this::requestSummary, 2)。以前只有
     * map(String json, ...)（JSON 数组版），jar 里编出来的 List 版
     * 调用链不上（NoSuchMethodError）。
     */
    public <T, R> List<R> map(List<T> list, Mapper<T, R> mapper) throws Exception {
        return map(list, mapper, 0);
    }

    public <T, R> List<R> map(List<T> list, Mapper<T, R> mapper, int limit) throws Exception {
        checkOpen();
        List<T> items = list == null ? Collections.emptyList() : list;
        List<R> results = new ArrayList<>(Collections.nCopies(items.size(), null));
        if (limit <= 1) {
            for (int i = 0; i < items.size(); i++) results.set(i, mapper.apply(items.get(i), i));
            return results;
        }
        ExecutorService executor = Executors.newFixedThreadPool(Math.max(1, Math.min(Math.min(limit, 64), items.size())));
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < items.size(); i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    try {
                        results.set(index, mapper.apply(items.get(index), index));
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) future.get();
        } finally {
            executor.shutdownNow();
        }
        return results;
    }

    public Result[] batch(String json) throws Exception {
        return batch(json, 0);
    }

    public Result[] batch(String json, int limit) throws Exception {
        checkOpen();
        JSONArray array = new JSONArray(json == null ? "[]" : json);
        Result[] results = new Result[array.length()];
        if (limit <= 1) {
            for (int i = 0; i < array.length(); i++) results[i] = batchOne(array.getJSONObject(i));
            return results;
        }
        ExecutorService executor = Executors.newFixedThreadPool(Math.max(1, Math.min(Math.min(limit, 64), array.length())));
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < array.length(); i++) {
                final int index = i;
                futures.add(executor.submit(() -> {
                    try {
                        results[index] = batchOne(array.getJSONObject(index));
                    } catch (Exception e) {
                        results[index] = Result.failure(e);
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) future.get();
        } finally {
            executor.shutdownNow();
        }
        return results;
    }

    private Result batchOne(JSONObject item) throws Exception {
        String url = item.optString("url", "");
        JSONObject options = item.optJSONObject("options");
        return request(url, options == null ? new NetOptions() : NetOptions.from(options.toString()));
    }

    public Object[][] batchParts(String json) throws Exception {
        return batchParts(json, 0);
    }

    public Object[][] batchParts(String json, int limit) throws Exception {
        Result[] results = batch(json, limit);
        Object[][] parts = new Object[results.length][];
        for (int i = 0; i < results.length; i++) parts[i] = results[i].parts(NetOptions.from(null));
        return parts;
    }

    // ---------- 下载 ----------

    /**
     * v1.0.57：改回 void（与上游一致）。以前返回 File，jar 里
     * net.download(url, "{}", file) 编出来要的是 void，运行时会报
     * NoSuchMethodError（Demo 的 download() 动作调它）。调用方要文件
     * 直接用传入的 file 参数（下载落盘位置就是它）。
     */
    public void download(String url, String json, File file) throws Exception {
        checkOpen();
        NetOptions options = NetOptions.from(json);
        OkHttpClient client = clientFor(options, false);
        Request request = buildRequest(url, options);
        try (Response response = executeWithRedirects(client, request, options)) {
            saveResponseCookies(response, options);
            if (!response.isSuccessful()) throw new IOException("Download failed: HTTP " + response.code());
            ResponseBody body = response.body();
            if (body == null) throw new IOException("Download failed: empty body");
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            // 先写临时文件再原子替换：失败/超限不毁掉已有文件。
            File tmp = new File(file.getAbsolutePath() + ".tmp-" + System.nanoTime());
            try {
                try (InputStream input = body.byteStream(); FileOutputStream output = new FileOutputStream(tmp)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    long total = 0;
                    long max = options.getMaxBytes();
                    while ((count = input.read(buffer)) != -1) {
                        total += count;
                        if (total > max) throw new IOException("Download exceeds maxBytes");
                        output.write(buffer, 0, count);
                    }
                }
                try {
                    java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFailed) {
                    java.nio.file.Files.move(tmp.toPath(), file.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (IOException | RuntimeException e) {
                tmp.delete();
                throw e;
            }
        }
    }

    public CompletableFuture<File> downloadAsync(String url, String json, File file) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                download(url, json, file);
                return file;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, pool);
    }

    @Override
    public void close() {
        closed = true;
        cache.clear();
        pool.shutdownNow();
    }

    // ---------- 内部 ----------

    private void checkOpen() {
        if (closed) throw new IllegalStateException("Net is closed");
    }

    /** 统一 timeout：options 缺省/非正走 10 秒，上限已在 NetOptions 夹。 */
    private static int effectiveTimeout(NetOptions options) {
        int timeout = options == null ? 0 : options.getTimeout();
        return timeout > 0 ? timeout : 10_000;
    }

    private OkHttpClient clientFor(NetOptions options, boolean followRedirects) {
        int timeout = effectiveTimeout(options);
        OkHttpClient.Builder builder = OkHttp.client().newBuilder()
                .connectTimeout(timeout, TimeUnit.MILLISECONDS)
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .writeTimeout(timeout, TimeUnit.MILLISECONDS)
                .followRedirects(followRedirects)
                .followSslRedirects(followRedirects);
        if (options != null && options.getCallTimeout() > 0) {
            builder.callTimeout(options.getCallTimeout(), TimeUnit.MILLISECONDS);
        }
        return builder.build();
    }

    /** v1.0.66：FongMi usesCookies 门控（本 App 无 parent 概念，只看 options.cookie）。 */
    private static boolean usesCookies(NetOptions options) {
        return options != null && options.isCookie();
    }

    /**
     * 手动重定向（最多 5 跳）：每跳 saveResponseCookies；跨 host 时
     * 剥 Cookie/Authorization/Referer 等敏感头；303 与 301/302 的
     * POST 改 GET 丢 body，307/308 保持；cookie 门控开启时按新 host
     * 重新补 Cookie。options.redirect=false 时 3xx 原样返回。
     * 返回的 Response 由调用方关闭；中间跳响应在这里关掉。
     */
    private Response executeWithRedirects(OkHttpClient client, Request request, NetOptions options)
            throws IOException {
        Request current = request;
        for (int hop = 0; ; hop++) {
            Response response = client.newCall(current).execute();
            int code = response.code();
            String location = response.header("Location");
            boolean redirect = options.isRedirect() && location != null
                    && (code == 301 || code == 302 || code == 303 || code == 307 || code == 308);
            if (!redirect) return response;
            saveResponseCookies(response, options);
            if (hop >= 5) {
                response.close();
                throw new IOException("Too many redirects");
            }
            okhttp3.HttpUrl next = current.url().resolve(location);
            if (next == null) return response;
            boolean crossHost = !next.host().equalsIgnoreCase(current.url().host());
            Request.Builder builder = current.newBuilder().url(next);
            if (crossHost) {
                builder.removeHeader("Cookie");
                builder.removeHeader("Authorization");
                builder.removeHeader("Referer");
                builder.removeHeader("Proxy-Authorization");
            }
            String method = current.method();
            if ((code == 303 && !"HEAD".equals(method))
                    || ((code == 301 || code == 302) && "POST".equals(method))) {
                builder.method("GET", null);
                builder.removeHeader("Content-Type");
                builder.removeHeader("Content-Length");
            }
            // cookie 门控：无 Cookie 头时按新 host 补（显式头跨 host
            // 已剥，这里补的是新 host 自己的）。
            if (usesCookies(options) && builder.build().header("Cookie") == null) {
                String stored = getCookie(next.toString());
                if (stored != null && !stored.isEmpty()) builder.header("Cookie", stored);
            }
            String verified = VerifiedCookieStore.cookieFor(next.toString());
            if (verified != null && !verified.isEmpty()) {
                String existing = builder.build().header("Cookie");
                builder.header("Cookie", AgeGateCookies.mergeCookie(existing, verified));
            }
            response.close();
            current = builder.build();
        }
    }

    /** v1.0.66：响应 Set-Cookie 回写进 Net.Cookies（WebViewCookieStore → CookieManager），供 WebView/后续请求共享；失败不影响本次响应。 */
    private void saveResponseCookies(Response response, NetOptions options) {
        if (response == null || !usesCookies(options)) return;
        try {
            String url = response.request().url().toString();
            boolean clearance = false;
            for (String value : response.headers("Set-Cookie")) {
                setCookie(url, value);
                if (value.toLowerCase(Locale.ROOT).contains("cf_clearance")) clearance = true;
            }
            // v1.0.67：响应里出现 cf_clearance 时记下本次请求用的 UA
            // （Cookie 值本身已进 CookieManager；下次请求要带同一个 UA
            // 才认，见 VerifiedCookieStore.noteClearance）。
            if (clearance) {
                VerifiedCookieStore.noteClearance(url, response.request().header("User-Agent"));
            }
        } catch (Exception ignored) {
        }
    }

    private static String hostOf(String url) {
        try {
            okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(url);
            return parsed == null ? null : parsed.host();
        } catch (Exception e) {
            return null;
        }
    }

    private String text(String url, NetOptions options) throws Exception {
        Result result = request(url, options);
        if (result.error != null) throw new IOException(result.error);
        return result.text(options);
    }

    private Request buildRequest(String url, NetOptions options) {
        Request.Builder builder = new Request.Builder().url(url);
        Map<String, String> headers = options.getHeader();
        boolean hasUa = false;
        String explicitCookie = null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase("User-Agent")) hasUa = true;
            if (entry.getKey().equalsIgnoreCase("Cookie")) explicitCookie = entry.getValue();
            builder.header(entry.getKey(), entry.getValue());
        }
        if (!hasUa) builder.header("User-Agent", BROWSER_UA);
        // v1.0.66：显式带 Cookie（FongMi Net.java:732 withCookies 同款门控）——
        // 选项里已有 Cookie 头时用它；没有且 options.cookie=true 时取
        // Net.Cookies（WebViewCookieStore → CookieManager）存的值；确认
        // Cookie 表（AgeGateCookies，RedTube 年龄确认）不受该门控限制，
        // 命中 host 就补。表 Cookie 同时写进共享 MemoryCookieJar 一份：
        // OkHttp 的 BridgeInterceptor 在 jar 里有该站 Cookie 时会用 jar
        // 的值覆盖显式头，表 Cookie 只放显式头会被顶掉（RedTube 响应本身
        // 也可能带其他 Set-Cookie）；两路都有它，线上不重复。
        String cookie = explicitCookie;
        if (cookie == null && options.isCookie()) {
            String stored = getCookie(url);
            if (stored != null && !stored.isEmpty()) cookie = stored;
        }
        String host = hostOf(url);
        if (host != null) {
            String tableDomain = AgeGateCookies.domainForHost(host);
            if (tableDomain != null) {
                String tableCookie = AgeGateCookies.cookieForHost(host);
                cookie = AgeGateCookies.mergeCookie(cookie, tableCookie);
                OkHttp.saveCookie(url, tableCookie + "; domain=" + tableDomain);
            }
        }
        // v1.0.67：验证后同步来的 Cookie（VerifiedCookieStore）——不受
        // options.cookie 门控限制，命中 host 就补；同时把 UA 强制成过验证
        // 时用的 WebView UA（cf_clearance 绑定 UA 与 IP，换 UA 就不认，
        // 蜘蛛自带的 UA 这时必须让路）。
        String verified = VerifiedCookieStore.cookieFor(url);
        if (verified != null && !verified.isEmpty()) {
            cookie = AgeGateCookies.mergeCookie(cookie, verified);
        }
        String verifiedUa = VerifiedCookieStore.userAgentFor(url);
        if (verifiedUa != null && !verifiedUa.isEmpty()) {
            builder.header("User-Agent", verifiedUa);
            hasUa = true;
        }
        if (cookie != null && !cookie.isEmpty() && !cookie.equals(explicitCookie)) builder.header("Cookie", cookie);
        String method = options.getMethod().toUpperCase();
        String body = options.getBody();
        if ("GET".equals(method)) {
            builder.get();
        } else if ("HEAD".equals(method)) {
            builder.head();
        } else {
            RequestBody requestBody;
            if ("form".equalsIgnoreCase(options.getPostType())) {
                okhttp3.FormBody.Builder form = new okhttp3.FormBody.Builder();
                if (body != null) {
                    try {
                        JSONObject json = new JSONObject(body);
                        // Android 自带的 org.json.JSONObject 没有 keySet()
                        //（那是桌面版 org.json 的方法），用 keys() 迭代。
                        java.util.Iterator<String> keys = json.keys();
                        while (keys.hasNext()) {
                            String key = keys.next();
                            form.add(key, json.optString(key, ""));
                        }
                    } catch (Exception ignored) {
                        form.add("data", body);
                    }
                }
                requestBody = form.build();
            } else {
                MediaType type = MediaType.parse("application/json; charset=utf-8");
                requestBody = RequestBody.create(body == null ? "" : body, type);
            }
            builder.method(method, requestBody);
        }
        return builder.build();
    }

    private static byte[] readCapped(InputStream input, int maxBytes) throws IOException {
        byte[] buffer = new byte[8192];
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        int count;
        int total = 0;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > maxBytes) throw new IOException("Response body exceeds " + maxBytes + " bytes");
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static final class CacheEntry {
        final long at;
        final String value;

        CacheEntry(long at, String value) {
            this.at = at;
            this.value = value;
        }
    }

    /** 会话 Cookie 按 host 分名存取（以前按完整 URL 存整条 Set-Cookie，
     * /setcookie 存的到 /whoami 取不到，属性段还混进值里）。 */
    private static final class SessionCookies implements Cookies {
        private final Map<String, Map<String, String>> store = new ConcurrentHashMap<>();

        @Override
        public String getCookie(String url) {
            String host = hostOf(url);
            if (host == null) return null;
            Map<String, String> cookies = store.get(host.toLowerCase(Locale.ROOT));
            if (cookies == null || cookies.isEmpty()) return null;
            StringBuilder header = new StringBuilder();
            for (Map.Entry<String, String> entry : cookies.entrySet()) {
                if (header.length() > 0) header.append("; ");
                header.append(entry.getKey()).append('=').append(entry.getValue());
            }
            return header.toString();
        }

        @Override
        public boolean setCookie(String url, String cookie) {
            String host = hostOf(url);
            if (host == null || cookie == null) return false;
            String pair = cookie.split(";", 2)[0].trim();
            int eq = pair.indexOf('=');
            if (eq <= 0) return false;
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (name.isEmpty()) return false;
            store.computeIfAbsent(host.toLowerCase(Locale.ROOT), k -> new ConcurrentHashMap<>())
                    .put(name, value);
            return true;
        }
    }

    /**
     * v1.0.57：上游的流式响应（InputStream 包装；字段与 catvod-api.jar
     * 的 javap 一致：public final int code、headers、contentType）。
     * Demo 的 proxy("stream") 把它当 body 交给播放器，
     * countStreamBytes() 直接 read() 它。close() 时关 body + response
     *（response 不关会漏连接）。
     */
    public static final class StreamResult extends InputStream {
        public final int code;
        public final Map<String, Object> headers;
        public final String contentType;
        private final Response response;
        private final InputStream stream;
        private volatile boolean closed;

        StreamResult(Net net, Response response, ResponseBody body) {
            this.response = response;
            this.code = response.code();
            Map<String, Object> map = new LinkedHashMap<>();
            for (String name : response.headers().names()) {
                List<String> values = response.headers().values(name);
                map.put(name, values.size() == 1 ? values.get(0) : new ArrayList<>(values));
            }
            this.headers = map;
            this.contentType = body.contentType() == null ? "" : body.contentType().toString();
            this.stream = body.byteStream();
        }

        /** v1.0.66：元数据 JSON（与 Result.json 同款字段，不含 content）——供 py 的 openStream 读 code/headers/contentType。 */
        public String metadata() {
            try {
                JSONObject json = new JSONObject();
                json.put("code", code);
                JSONObject headerJson = new JSONObject();
                for (Map.Entry<String, Object> entry : headers.entrySet()) headerJson.put(entry.getKey(), entry.getValue());
                json.put("headers", headerJson);
                json.put("contentType", contentType);
                return json.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        /** v1.0.66：读下一块（最多 size 字节；流尽返回空数组，不返回 -1）——供 py 的 stream 按块迭代。 */
        public byte[] readChunk(int size) throws IOException {
            int n = size <= 0 ? 8192 : Math.min(size, 1024 * 1024);
            byte[] buf = new byte[n];
            int count = stream.read(buf);
            if (count <= 0) return new byte[0];
            if (count == n) return buf;
            return java.util.Arrays.copyOf(buf, count);
        }

        @Override
        public int read() throws IOException {
            return stream.read();
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return stream.read(b, off, len);
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try {
                stream.close();
            } catch (Exception ignored) {
            }
            try {
                response.close();
            } catch (Exception ignored) {
            }
        }

        /** 上游同名：异步读进 ByteBuffer（返回读到的字节数，-1 表示流尽）。 */
        public CompletableFuture<Integer> readAsync(java.nio.ByteBuffer buffer) {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    byte[] tmp = new byte[Math.min(buffer.remaining(), 8192)];
                    int count = stream.read(tmp);
                    if (count > 0) buffer.put(tmp, 0, count);
                    return count;
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
            });
        }
    }

    /** 请求结果（与上游同名同字段：code/headers/body/error）。 */
    public static final class Result {

        public final Object code;
        public final Map<String, Object> headers;
        public final byte[] body;
        public final String error;
        private final boolean http;
        private final String responseCharset;

        private Result(Object code, Map<String, Object> headers, byte[] body, String error, boolean http) {
            this.code = code;
            this.headers = headers;
            this.body = body;
            this.error = error;
            this.http = http;
            this.responseCharset = charsetFromHeaders(headers);
        }

        private static String charsetFromHeaders(Map<String, Object> headers) {
            if (headers == null) return null;
            for (Map.Entry<String, Object> entry : headers.entrySet()) {
                if (!entry.getKey().equalsIgnoreCase("Content-Type")) continue;
                Object value = entry.getValue();
                String contentType = value instanceof List
                        ? String.valueOf(((List<?>) value).isEmpty() ? "" : ((List<?>) value).get(0))
                        : String.valueOf(value);
                for (String part : contentType.split(";")) {
                    String text = part.trim();
                    if (text.regionMatches(true, 0, "charset=", 0, 8)) {
                        String charset = text.substring(8).trim().replace("\"", "");
                        if (!charset.isEmpty()) return charset;
                    }
                }
            }
            return null;
        }

        public static Result success(int code, Headers headers, byte[] body, boolean http) {
            Map<String, Object> map = new LinkedHashMap<>();
            if (headers != null) {
                for (String name : headers.names()) {
                    List<String> values = headers.values(name);
                    map.put(name, values.size() == 1 ? values.get(0) : new ArrayList<>(values));
                }
            }
            return new Result(code, map, body == null ? new byte[0] : body, null, http);
        }

        public static Result failure(Throwable error) {
            String message = error == null ? "Unknown error"
                    : error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            return new Result("", new HashMap<>(), new byte[0], message, false);
        }

        public static Result failure(String error) {
            return new Result("", new HashMap<>(), new byte[0], error, false);
        }

        /**
         * v1.0.72 JAR-1：FongMi Result.handshakeFailure 同款——握手失败时
         * code 取 HTTP 状态码、error 带状态码（不用裸 failure 丢掉 code）。
         */
        public static Result handshakeFailure(int code, Headers headers) {
            Map<String, Object> map = new LinkedHashMap<>();
            if (headers != null) {
                for (String name : headers.names()) {
                    List<String> values = headers.values(name);
                    map.put(name, values.size() == 1 ? values.get(0) : new ArrayList<>(values));
                }
            }
            return new Result(code, map, new byte[0], "WebSocket handshake failed (HTTP " + code + ")", false);
        }

        public boolean isHttp() {
            return http;
        }

        public String text() {
            return text(NetOptions.from(null));
        }

        public String text(NetOptions options) {
            if (body == null || body.length == 0) return "";
            // 响应头 charset 优先（以前只看请求头里的 Content-Type，
            // GBK 站回的页面被按 UTF-8 解成乱码）；没有才用 options。
            String charset = responseCharset != null
                    ? responseCharset
                    : (options == null ? "UTF-8" : options.getCharset());
            try {
                return new String(body, Charset.forName(charset));
            } catch (Exception e) {
                return new String(body, java.nio.charset.StandardCharsets.UTF_8);
            }
        }

        /** 元数据 JSON：{"code":200,"headers":{...},"content":"..."}（buffer=0 文本；2=base64；1/3 也按 base64 出，保证 JSON 合法）。 */
        public String json(NetOptions options) {
            NetOptions parsed = options == null ? new NetOptions() : options;
            try {
                JSONObject json = new JSONObject();
                json.put("code", code);
                JSONObject headerJson = new JSONObject();
                for (Map.Entry<String, Object> entry : headers.entrySet()) headerJson.put(entry.getKey(), entry.getValue());
                json.put("headers", headerJson);
                // v1.0.57：失败时带 error 键——上游的 req/ws 返回里有它，
                // Demo 的 checkResponse/websocket() 靠 has("error") 分流；
                // 以前没这个键，失败时调用方读 code 会拿到 "" 再抛错。
                if (error != null) json.put("error", error);
                int buffer = parsed.getBuffer();
                if (buffer == 2) {
                    json.put("content", Base64.getEncoder().encodeToString(body));
                } else if (buffer == 1 || buffer == 3) {
                    json.put("content", Base64.getEncoder().encodeToString(body));
                } else {
                    json.put("content", text(parsed));
                }
                return json.toString();
            } catch (Exception e) {
                return "{}";
            }
        }

        public Object[] parts(NetOptions options) {
            NetOptions parsed = options == null ? new NetOptions() : options;
            int buffer = parsed.getBuffer();
            Object content;
            if (buffer == 1 || buffer == 3) {
                content = body;
            } else if (buffer == 2) {
                content = Base64.getEncoder().encodeToString(body);
            } else {
                content = text(parsed);
            }
            return new Object[]{json(parsed), content};
        }
    }
}
