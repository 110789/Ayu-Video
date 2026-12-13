/**
 * v1.0.57 新增：后台任务宿主类（最小实现，非上游逐字移植）。
 * 上游 Task.java（FongMi CatVodSpider 的 catvod-api，AGPL-3.0）用
 * Guava 的 ListeningExecutorService；本 App 不引 Guava（上游的
 * submit(Callable, long)/callback(FutureCallback) 依赖它），所以
 * 只按标准库实现 jar 真正调用的那一部分：
 * - submit(Runnable):Future（custom_spider.jar 的 AList/WebDAV 调它
 *   跑后台任务；javap 钉死的唯一 Task 调用）。
 * - submitLarge/execute/executeSerial/schedule：同款语义的标准库实现。
 * - executor()/largeExecutor()/scheduler()：返回标准 ExecutorService，
 *   不返回 Guava 的 ListeningExecutorService（jar 不调这两个方法；
 *   若某 jar 调了会报 NoSuchMethodError，由 MissingDependency 通道
 *   可读上报，不静默错行为）。
 * - failedFuture(Throwable)：返回已失败的 CompletableFuture。
 * 上游的 callback(Consumer[, Consumer]) 返回 Guava FutureCallback，
 * 本版不提供（同上：不引 Guava、不编造类型）。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../utils/Task.java
 * 与 FongMi CatVodSpider 的 catvod-api；本文件沿用 AGPL-3.0。
 */
package com.github.catvod.utils;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public class Task {

    // 有界池 + daemon 线程：以前 cached 无上限且非 daemon，蜘蛛
    // 狂 submit 会建一堆线程且拖住进程退出。队列满走 CallerRuns
    // （提交方自己跑，不丢任务也不无限排队）。
    private static java.util.concurrent.ThreadFactory daemonFactory(String name) {
        return runnable -> {
            Thread thread = new Thread(runnable, name);
            thread.setDaemon(true);
            return thread;
        };
    }

    private static final ExecutorService EXECUTOR = new java.util.concurrent.ThreadPoolExecutor(
            4, 16, 60L, TimeUnit.SECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(256),
            daemonFactory("catvod-task"),
            new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
    private static final ExecutorService LARGE_EXECUTOR = new java.util.concurrent.ThreadPoolExecutor(
            2, 8, 60L, TimeUnit.SECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(64),
            daemonFactory("catvod-task-large"),
            new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
    private static final ExecutorService SERIAL_EXECUTOR = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0L, TimeUnit.MILLISECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(256),
            daemonFactory("catvod-task-serial"),
            new java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy());
    private static final ScheduledExecutorService SCHEDULER =
            Executors.newScheduledThreadPool(2, daemonFactory("catvod-task-scheduler"));

    public static ExecutorService executor() {
        return EXECUTOR;
    }

    public static ExecutorService largeExecutor() {
        return LARGE_EXECUTOR;
    }

    public static ScheduledExecutorService scheduler() {
        return SCHEDULER;
    }

    public static <T> CompletableFuture<T> failedFuture(Throwable error) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(error);
        return future;
    }

    public static Future<?> submit(Runnable runnable) {
        if (runnable == null) throw new NullPointerException("runnable");
        return EXECUTOR.submit(runnable);
    }

    /** 延时提交（上游签名是 submit(Callable, long)：第二个参数是延时毫秒）。 */
    public static <T> Future<T> submit(java.util.concurrent.Callable<T> callable, long delayMs) {
        if (callable == null) throw new NullPointerException("callable");
        return SCHEDULER.schedule(callable, Math.max(0, delayMs), TimeUnit.MILLISECONDS);
    }

    public static Future<?> submitLarge(Runnable runnable) {
        if (runnable == null) throw new NullPointerException("runnable");
        return LARGE_EXECUTOR.submit(runnable);
    }

    public static void execute(Runnable runnable) {
        if (runnable == null) throw new NullPointerException("runnable");
        EXECUTOR.execute(runnable);
    }

    public static void executeSerial(Runnable runnable) {
        if (runnable == null) throw new NullPointerException("runnable");
        SERIAL_EXECUTOR.execute(runnable);
    }

    public static void schedule(Runnable runnable, long delay, TimeUnit unit) {
        if (runnable == null) throw new NullPointerException("runnable");
        SCHEDULER.schedule(runnable, Math.max(0, delay),
                unit == null ? TimeUnit.MILLISECONDS : unit);
    }
}
