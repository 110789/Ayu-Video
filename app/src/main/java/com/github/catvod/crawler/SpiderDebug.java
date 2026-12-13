package com.github.catvod.crawler;

import android.text.TextUtils;
import android.util.Log;

/**
 * v1.0.12 移植（来源：TVboxOSC，AGPL-3.0，engine/catvod/.../crawler/SpiderDebug.java）。
 * 唯一改动：上游用的 com.orhanobut.logger.Logger 本 App 不引，改成 android.util.Log。
 * 蜘蛛 jar 里有类直接调它（如 fty.jar 实测 2 处引用），必须提供同名同签名的类。
 */
public class SpiderDebug {

    private static final String TAG = SpiderDebug.class.getSimpleName();
    private static final int MAX_LENGTH = 4096;

    public static void log(Throwable th) {
        if (th != null) th.printStackTrace();
    }

    public static void log(String msg) {
        if (!TextUtils.isEmpty(msg)) safeLog(TAG, trim(msg));
    }

    public static void log(String tag, String msg, Object... args) {
        if (TextUtils.isEmpty(msg)) return;
        String text = msg;
        if (args != null && args.length > 0) {
            try {
                text = String.format(msg, args);
            } catch (Exception formatError) {
                // msg 里有裸 % 或参数对不上：format 不抛给蜘蛛，
                // 回退原文 + 参数串。
                text = msg + " " + java.util.Arrays.toString(args);
            }
        }
        safeLog(tag == null || tag.isEmpty() ? TAG : tag, trim(text));
    }

    private static void safeLog(String tag, String message) {
        try {
            Log.d(tag, message);
        } catch (RuntimeException ignored) {
            // JVM 单测 Log 桩抛错时不连累蜘蛛。
        }
    }

    private static String trim(String message) {
        if (message == null) return "";
        return message.length() <= MAX_LENGTH ? message : message.substring(0, MAX_LENGTH) + " [" + message.length() + " chars]";
    }
}
