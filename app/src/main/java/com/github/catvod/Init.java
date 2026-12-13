/**
 * v1.0.15 阶段 5 移植（逐字照搬，仅加本注释头）。来源：TVboxOSC（AGPL-3.0），
 * engine/catvod/src/main/java/com/github/catvod/Init.java。
 * 蜘蛛运行时的 Context 入口（Init.set(context) / Init.context()）。
 * 许可证：本文件沿用上游 AGPL-3.0；本 App 开源时须保留该许可说明。
 */
package com.github.catvod;

import android.content.Context;

import java.lang.ref.WeakReference;

public class Init {

    private volatile WeakReference<Context> context;

    private static Init get() {
        return Loader.INSTANCE;
    }

    public static void set(Context context) {
        // 与 Runtime.set 同时调用（SpiderJarLoader.ensureRuntime）：
        // jar 蜘蛛可能读任一入口，只设一个时另一个曾裸 NPE。
        get().context = context == null ? null : new WeakReference<>(context);
        if (context != null) Runtime.set(context);
    }

    /** 未 set 时返回 null，不裸 NPE（调用方按 null 守卫处理）。 */
    public static Context context() {
        WeakReference<Context> ref = get().context;
        return ref == null ? null : ref.get();
    }

    private static class Loader {
        static volatile Init INSTANCE = new Init();
    }
}
