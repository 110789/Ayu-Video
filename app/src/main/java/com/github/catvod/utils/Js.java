package com.github.catvod.utils;

import com.ayu.video.JsEval;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v1.0.15 阶段 5：上游 Js.java 的结构（eval/evalAsync/close + pending
 * 集合），求值走本 App 的 JsEval（Cash QuickJS，见 com.ayu.video.JsEval）。
 * v1.0.12 时这里是个存根（eval 直接抛“JS 引擎暂不支持”），因为当时 App
 * 没有 JS 引擎；阶段 4 接入 QuickJS 后，蜘蛛 jar 里调 js.eval 的脚本
 * 现在能真跑了。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../utils/Js.java；
 * 上游把脚本交给 com.github.catvod.runtime.QuickJsRuntime，本 App
 * 用自己的 JsEval 顶替它（同名同签名，行为一致：同步 eval 返回脚本
 * 结果字符串，超时抛错）。
 */
public final class Js implements AutoCloseable {

    // v1.0.47 P2-10：固定 4 线程，不再用无上限的 newCachedThreadPool——
    // jar 蜘蛛并发 evalAsync 时每个 eval 内部又走 JsEval 的共享单线程池
    // 排队，POOL 线程只是阻塞等结果，无上限建线程纯属浪费。
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "catvod-js");
        t.setDaemon(true);
        return t;
    });

    private final Set<CompletableFuture<String>> pending = new HashSet<>();
    private boolean closed;

    public String eval(String source) throws Exception {
        return eval(source, "{}");
    }

    public String eval(String source, String options) throws Exception {
        // 排队时间计入超时：deadline 从提交时刻起算（以前 result.get()
        // 无限等，POOL 排满时排队多久都不算超时）。
        long timeoutMs = parseTimeoutMs(options);
        long deadline = System.currentTimeMillis() + timeoutMs + 5_000L;
        CompletableFuture<String> result = evalAsync(source, options);
        try {
            long remaining = deadline - System.currentTimeMillis();
            if (remaining <= 0) throw new java.util.concurrent.TimeoutException("JS 求值排队超时");
            return result.get(remaining, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException error) {
            result.cancel(true);
            throw new Exception("JS 执行超时（" + timeoutMs + "ms，含排队）", error);
        } catch (InterruptedException error) {
            result.cancel(true);
            Thread.currentThread().interrupt();
            throw error;
        } catch (CancellationException error) {
            // v1.0.47 P2-10：close() 取消 pending 后 result.get() 抛的是
            // CancellationException（RuntimeException，旧代码没接、会原样
            // 抛给 jar 蜘蛛调用方）。语义上就是“已取消”，这里明确转成
            // 带原因的 IllegalStateException，不让裸的取消异常外泄。
            throw new IllegalStateException("JS 求值已取消", error);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof Exception cause) throw cause;
            if (error.getCause() instanceof Error cause) throw cause;
            throw new IllegalStateException(error.getCause());
        }
    }

    public synchronized CompletableFuture<String> evalAsync(String source, String options) {
        if (closed) throw new IllegalStateException("Script owner closed");
        CompletableFuture<String> result = CompletableFuture.supplyAsync(() -> {
            try {
                return JsEval.eval(source, options == null ? "{}" : options);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, POOL);
        pending.add(result);
        result.whenComplete((value, error) -> release(result));
        return result;
    }

    private static long parseTimeoutMs(String options) {
        try {
            int timeout = new org.json.JSONObject(options == null ? "{}" : options)
                    .optInt("timeout", 0);
            if (timeout > 0) return Math.max(100L, Math.min(timeout, 120_000L));
        } catch (Exception ignored) {
        }
        return 30_000L;
    }

    private synchronized void release(CompletableFuture<String> result) {
        pending.remove(result);
    }

    @Override
    public void close() {
        List<CompletableFuture<String>> active;
        synchronized (this) {
            if (closed) return;
            closed = true;
            active = new ArrayList<>(pending);
            pending.clear();
        }
        for (CompletableFuture<String> result : active) result.cancel(true);
    }
}
