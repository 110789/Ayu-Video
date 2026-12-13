/**
 * v1.0.57 新增：WebSocket 宿主类（最小实现，非上游逐字移植）。
 * 上游 NetSocket.java（FongMi CatVodSpider 的 catvod-api，AGPL-3.0）是
 * okhttp3.WebSocket 的包装；本 App 以前没有这个类，jar 蜘蛛一调
 * net.connect(...) 就报 NoClassDefFoundError（custom_spider.jar 的
 * Demo 已证实：connectSocket 调 net.connect + NetSocket.send）。
 * 公开签名逐项对照 catvod-api.jar 的 javap 钉死：
 * - NetSocket(Net, String, NetOptions, Listener) 包内构造；
 *   send(String)/send(byte[]):boolean、close()、cancel()、AutoCloseable。
 * - Event：public final type/content/binary/code/reason/error + parts()。
 * - Listener.accept(NetSocket, Event)。
 * 事件 type 取值与 Demo 的 socketEvent 分支一致：
 * "open"（连上；连上后若 options.data 有值就发出去）、"message"
 * （content 是 String 或 byte[]，binary 标明）、"error"（error 是
 * 失败信息）、"retry"（reconnect=true 时断线重连，code 是重连次数）、
 * "close"（code/reason 是关闭码与原因）。重连退避 1s→2s→4s…上限 10s，
 * 直到 cancel()/close() 才停（与 Demo 弹幕长连的用法一致）。
 * ping：options.ping>0 时设 OkHttp pingInterval；idle>0 时作读超时。
 * 注意：本实现不照搬上游的重连细节，只保证上面这份事件契约；蜘蛛
 * 只按这份契约消费（Demo 只读 type/binary/error/code + 调 send）。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../net/NetSocket.java
 * 与 FongMi CatVodSpider 的 catvod-api；本文件沿用 AGPL-3.0。
 */
package com.github.catvod.net;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

public final class NetSocket implements AutoCloseable {

    public static final class Event {
        public final String type;
        public final Object content;
        public final boolean binary;
        public final int code;
        public final String reason;
        public final String error;

        public Event(String type, Object content, boolean binary, int code, String reason, String error) {
            this.type = type;
            this.content = content;
            this.binary = binary;
            this.code = code;
            this.reason = reason;
            this.error = error;
        }

        public static Event open() {
            return new Event("open", null, false, 0, null, null);
        }

        public static Event message(String text) {
            return new Event("message", text, false, 0, null, null);
        }

        public static Event message(byte[] bytes) {
            return new Event("message", bytes, true, 0, null, null);
        }

        public static Event error(String error) {
            return new Event("error", null, false, 0, null, error);
        }

        public static Event retry(int attempt) {
            return new Event("retry", null, false, attempt, null, null);
        }

        public static Event close(int code, String reason) {
            return new Event("close", null, false, code, reason, null);
        }

        /** 与上游同名：事件拆成数组（顺序与字段一致）。 */
        public Object[] parts() {
            return new Object[]{type, content, binary, code, reason, error};
        }
    }

    public interface Listener {
        void accept(NetSocket socket, Event event);
    }

    private final Net net;
    private final String url;
    private final NetOptions options;
    private final Listener listener;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean cancelled = new AtomicBoolean(false);
    private final AtomicInteger retries = new AtomicInteger(0);
    private volatile WebSocket socket;
    private volatile OkHttpClient client;
    private volatile Request request;
    private final AtomicBoolean closeEmitted = new AtomicBoolean(false);
    private volatile long openedAt;
    private volatile Thread retryThread;

    NetSocket(Net net, String url, NetOptions options, Listener listener) {
        this.net = net;
        this.url = url;
        this.options = options == null ? new NetOptions() : options;
        this.listener = listener;
    }

    synchronized void start(OkHttpClient client, Request request) {
        this.client = client;
        this.request = request;
        connect();
    }

    private void connect() {
        if (cancelled.get() || closed.get()) return;
        closeEmitted.set(false);
        openedAt = 0;
        OkHttpClient wsClient = client;
        if (wsClient == null) wsClient = OkHttp.client();
        socket = wsClient.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                // 不在这里清重连计数：连上立刻断的抖动连接会永远
                // 用第一档退避。稳定存活够久才在 onFailure 里清。
                openedAt = System.currentTimeMillis();
                emit(Event.open());
                Object data = options.getData();
                if (data != null) {
                    String text = data instanceof String ? (String) data : String.valueOf(data);
                    if (!text.isEmpty()) send(text);
                }
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                emit(Event.message(text));
            }

            @Override
            public void onMessage(WebSocket ws, ByteString bytes) {
                emit(Event.message(bytes.toByteArray()));
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                emitCloseOnce(code, reason);
                ws.close(code, reason);
            }

            @Override
            public void onClosed(WebSocket ws, int code, String reason) {
                emitCloseOnce(code, reason);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable t, Response response) {
                if (response != null) {
                    try {
                        response.close();
                    } catch (Exception ignored) {
                    }
                }
                if (cancelled.get() || closed.get()) return;
                // 稳定存活 >=30 秒才算真连上过，清重连计数重新退避。
                long opened = openedAt;
                if (opened > 0 && System.currentTimeMillis() - opened >= 30_000) {
                    retries.set(0);
                }
                String message = t == null ? "WebSocket failure" : String.valueOf(t.getMessage());
                emit(Event.error(message));
                if (options.isReconnect()) {
                    int attempt = retries.incrementAndGet();
                    long delayMs = Math.min(1000L << Math.min(attempt - 1, 3), 10000L);
                    emit(Event.retry(attempt));
                    // 退避等待放单独线程做，不占 OkHttp 的回调线程。
                    Thread thread = new Thread(() -> {
                        try {
                            Thread.sleep(delayMs);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                        connect();
                    });
                    thread.setDaemon(true);
                    retryThread = thread;
                    thread.start();
                }
            }
        });
    }

    /** close 事件每条连接只发一次（onClosing+onClosed 以前各发一遍）。 */
    private void emitCloseOnce(int code, String reason) {
        if (closeEmitted.compareAndSet(false, true)) emit(Event.close(code, reason));
    }

    private void emit(Event event) {
        if (listener == null) return;
        try {
            listener.accept(this, event);
        } catch (Throwable ignored) {
        }
    }

    public boolean send(String text) {
        WebSocket ws = socket;
        if (ws == null || text == null || closed.get()) return false;
        try {
            return ws.send(text);
        } catch (Exception e) {
            return false;
        }
    }

    public boolean send(byte[] bytes) {
        WebSocket ws = socket;
        if (ws == null || bytes == null || closed.get()) return false;
        try {
            return ws.send(ByteString.of(bytes));
        } catch (Exception e) {
            return false;
        }
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        cancelled.set(true);
        Thread thread = retryThread;
        if (thread != null) thread.interrupt();
        WebSocket ws = socket;
        socket = null;
        if (ws != null) {
            try {
                ws.close(1000, null);
            } catch (Exception ignored) {
            }
        }
    }

    /** 与上游同名：停掉重连并关闭连接（Demo 的 connectSocket 里先调它再重连）。 */
    public void cancel() {
        cancelled.set(true);
        close();
    }
}
