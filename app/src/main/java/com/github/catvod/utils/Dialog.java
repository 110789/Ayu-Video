package com.github.catvod.utils;

import android.os.Looper;

import com.github.catvod.Runtime;

import org.json.JSONObject;

import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * v1.0.72：接通弹窗回调（去存根）。上游 Dialog.java 通过 Runtime.dialog
 * 把弹窗请求发给 App 层弹原生对话框（常用于蜘蛛要用户输入验证码/账号），
 * 本 App 在 v1.0.12 之前没有接这套回调，show() 直接抛
 * UnsupportedOperationException。本版改为与 FongMi 同款编排（分工参考，
 * 非逐字移植）：show() 把 options 发给 Runtime.dialog 拿回
 * CompletableFuture<String>，再用 BlockingQueue 泵把蜘蛛的 Callback
 * 事件（App 侧按钮不关闭时回传的 patch 请求）在蜘蛛线程上跑完、把结果
 * 写回 App；close() 取消所有未完成的弹窗请求。
 *
 * 与 FongMi 的差别：本 App 没有 CallTimeout（蜘蛛调用超时）那套
 * ThreadLocal 机制，所以等待超时由本类自己管——见 TIMEOUT_MS。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../utils/Dialog.java、
 * FongMi/TV catvod/.../utils/Dialog.java（分工参考）。
 */
public final class Dialog implements AutoCloseable {

    /**
     * 单次弹窗等待上限（毫秒），Dialog.show 与 App 侧 DialogHost 共用
     * 同一个值。300 秒：用户可能要去别处取验证码/账号，太短会误杀；
     * 超时后两边都收尾——App 侧关框并让 future 以 TimeoutException
     * 完成，蜘蛛侧取消请求并抛 TimeoutException，调用线程绝不永久卡死。
     * volatile：单测可临时调小再恢复（见 Fix72DialogTest）。
     */
    public static volatile long TIMEOUT_MS = 300_000L;

    private final Set<CompletableFuture<String>> requests = ConcurrentHashMap.newKeySet();
    private volatile boolean closed;
    private final Object stateLock = new Object();

    /** TIMEOUT_MS 快照并夹范围：被改成 <=0/超大值时不溢出、不立即超时。 */
    private static long effectiveTimeoutMs() {
        long timeout = TIMEOUT_MS;
        if (timeout <= 0) return 300_000L;
        return Math.max(10L, Math.min(timeout, 3_600_000L));
    }

    public JSONObject show(JSONObject options) throws Exception {
        return show(options, null);
    }

    public JSONObject show(JSONObject options, Callback callback) throws Exception {
        if (isMainThread()) throw new IllegalStateException("Dialog.show requires a worker thread");
        if (options == null) throw new IllegalArgumentException("Dialog options are required");
        if (closed) throw new IllegalStateException("Dialog owner is closed");
        BlockingQueue<Runnable> actions = new LinkedBlockingQueue<>();
        CompletableFuture<String> source = Runtime.dialog(options.toString(), callback == null ? null : event -> enqueue(actions, callback, event));
        synchronized (stateLock) {
            // close 后 show 的竞态：注册与 close 互斥，close 先到就
            // 取消刚建的请求并抛错，不把弹窗留在屏幕上。
            if (closed) {
                source.cancel(true);
                throw new IllegalStateException("Dialog owner is closed");
            }
            requests.add(source);
        }
        source.whenComplete((value, error) -> {
            requests.remove(source);
            actions.add(() -> {});
        });
        long timeoutMs = effectiveTimeoutMs();
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        try {
            while (!source.isDone()) {
                long remainingNanos = deadlineNanos - System.nanoTime();
                if (remainingNanos <= 0) {
                    source.cancel(true);
                    throw new TimeoutException("弹窗等待超时（" + TimeUnit.MILLISECONDS.toSeconds(timeoutMs) + " 秒内未操作）");
                }
                Runnable action = actions.poll(remainingNanos, TimeUnit.NANOSECONDS);
                if (action == null) {
                    // poll 耗尽剩余时间仍无动作：与上面 <= 0 分支同义，超时收尾。
                    source.cancel(true);
                    throw new TimeoutException("弹窗等待超时（" + TimeUnit.MILLISECONDS.toSeconds(timeoutMs) + " 秒内未操作）");
                }
                if (!source.isDone()) action.run();
            }
            String value;
            try {
                value = source.get();
            } catch (ExecutionException error) {
                // 拆开 ExecutionException：蜘蛛看到的是真实原因
                // （超时 / 回调抛错 / App 侧解析失败），不是包了一层的
                // ExecutionException。真实链路里回调抛错会多包一层：
                // DialogHost 的 .get() 把回调的错包成 ExecutionException
                // 再 completeExceptionally，show() 的 .get() 又包一层；
                // 只拆一层蜘蛛看到的仍是 ExecutionException，所以拆到底。
                Throwable cause = error.getCause();
                while (cause instanceof ExecutionException nested && nested.getCause() != null) {
                    cause = nested.getCause();
                }
                if (cause instanceof Exception exception) throw exception;
                if (cause instanceof Error err) throw err;
                throw error;
            }
            return value == null ? null : new JSONObject(value);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw error;
        } finally {
            if (!source.isDone()) source.cancel(true);
        }
    }

    private CompletableFuture<String> enqueue(BlockingQueue<Runnable> actions, Callback callback, String event) {
        CompletableFuture<String> result = new CompletableFuture<>();
        actions.add(() -> invoke(callback, event, result));
        return result;
    }

    private void invoke(Callback callback, String event, CompletableFuture<String> result) {
        if (result.isDone()) return;
        try {
            JSONObject update = callback.onAction(new JSONObject(event));
            result.complete(update == null ? null : update.toString());
        } catch (Exception | Error error) {
            result.completeExceptionally(error);
        }
    }

    /**
     * 是否主线程。JVM 单测没有 Looper（getMainLooper 抛 Stub 或返回
     * null），此时返回 false、不拦——单测跑的是工作线程语义；真机上
     * Looper 齐全，主线程调 show() 一律抛 IllegalStateException。
     */
    public static boolean isMainThread() {
        try {
            Looper main = Looper.getMainLooper();
            return main != null && Looper.myLooper() == main;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    public void close() {
        java.util.List<CompletableFuture<String>> active;
        synchronized (stateLock) {
            closed = true;
            active = new java.util.ArrayList<>(requests);
            requests.clear();
        }
        for (CompletableFuture<String> request : active) request.cancel(true);
    }

    public interface Callback {

        JSONObject onAction(JSONObject event) throws Exception;

    }
}
