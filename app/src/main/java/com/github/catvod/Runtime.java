/**
 * v1.0.12 移植（来源：TVboxOSC，AGPL-3.0，engine/catvod/.../Runtime.java）。
 * 唯一改动：上游的 Task.failedFuture 换成本地 failedFuture（Task 是上游
 * 另一个工具类，本 App 不引它）。其余逐字照搬。
 * 用途：给蜘蛛基类提供 Application Context / 当前 Activity / 弹窗回调。
 * 本 App 在 MainActivity.onCreate 里调 Runtime.set(context) 初始化；
 * 没调时 context() 会空指针——SpiderJarLoader 在 init 前保证已调。
 */
package com.github.catvod;

import android.app.Activity;
import android.content.Context;

import java.lang.ref.WeakReference;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

public class Runtime {

    private volatile Supplier<Activity> activity;
    private volatile Consumer<String> toast;
    private volatile BiFunction<String, Function<String, CompletableFuture<String>>, CompletableFuture<String>> dialog;
    private volatile WeakReference<Context> context;
    private volatile WeakReference<Activity> current;

    private static Runtime get() {
        return Loader.INSTANCE;
    }

    public static void set(Context context) {
        get().context = context == null ? null : new WeakReference<>(context);
        // 与 Init.set 同时：两个入口保持一致（Init.set 反过来也会调
        // 这里，靠下面的等值守卫避免互相递归）。
        if (context != null && Init.context() != context) Init.set(context);
    }

    /** 未 set 时返回 null，不裸 NPE。 */
    public static Context context() {
        WeakReference<Context> ref = get().context;
        return ref == null ? null : ref.get();
    }

    public static void setActivity(Supplier<Activity> activity) {
        get().activity = activity;
    }

    public static Activity activity() {
        Supplier<Activity> supplier = get().activity;
        Activity activity = supplier == null ? null : supplier.get();
        return activity == null || activity.isFinishing() || activity.isDestroyed() ? null : activity;
    }

    public static void resumed(Activity activity) { get().current = new WeakReference<>(activity); }

    public static void paused(Activity activity) { WeakReference<Activity> current = get().current; if (current != null && current.get() == activity) get().current.clear(); }

    public static void setToast(Consumer<String> toast) {
        get().toast = toast;
    }

    public static void toast(String text) {
        // v1052 part2 P2-28：toast 回调从未被设置时静默丢弃——以前裸调
        // get().toast.accept(text)，toast 是 null 就空指针；dialog() 有
        // null 守卫，只有 toast() 没有。
        Consumer<String> toast = get().toast;
        if (toast == null) return;
        toast.accept(text);
    }

    public static void setDialog(BiFunction<String, Function<String, CompletableFuture<String>>, CompletableFuture<String>> dialog) {
        get().dialog = dialog;
    }

    public static CompletableFuture<String> dialog(String options, Function<String, CompletableFuture<String>> callback) {
        var dialog = get().dialog;
        if (dialog == null) return failedFuture(new UnsupportedOperationException("Dialog requires a compatible App"));
        return dialog.apply(options, callback);
    }

    private static <T> CompletableFuture<T> failedFuture(Throwable error) {
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(error);
        return future;
    }

    private static class Loader {
        static volatile Runtime INSTANCE = new Runtime();
    }
}
