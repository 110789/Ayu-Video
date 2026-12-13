package com.github.catvod.net;

import org.json.JSONObject;

import java.util.Locale;

/**
 * v1.0.67：验证后同步来的 Cookie 的持久化记录（WebView 验证的通用兜底）。
 *
 * <p>分工（与 v1.0.66 的两套存取复用同一份 Cookie，不各存一份）：
 * <ul>
 *   <li>活的 Cookie 值住在 Android CookieManager 里（WebViewCookieStore
 *   读写，WebView 与 Net 共享）；本类只记“哪个站验证过 + 用哪个 UA 过的 +
 *   什么时候存的”，以及一份 Cookie 头的持久化副本（CookieManager 丢了
 *   session Cookie 或进程重启后，凭它把值写回去）。</li>
 *   <li>写入口只有一个：{@link #save}（验证通过后调）——它同时写
 *   SharedPreferences、CookieManager、OkHttp 共享内存 CookieJar
 *   （catvod client 的 BridgeInterceptor 靠 jar 带 Cookie，
 *   options.cookie 门控拦不住它）；读入口是 {@link #cookieFor} /
 *   {@link #userAgentFor}，供 Net.buildRequest 与 pybridge 用。</li>
 *   <li>年龄确认 Cookie 表（AgeGateCookies）不动：那是公开固定常量，
 *   不走这里。</li>
 * </ul>
 * Cookie 值绝不写进日志与诊断；JVM 单测里 Runtime.context() 为 null
 * 时全部操作静默 no-op（与 WebViewCookieStore 同款守卫）。
 */
public final class VerifiedCookieStore {

    private static final String PREFS_NAME = "verified_cookies";
    private static final String KEY_PREFIX = "site:";
    /** 记录有效期：过期后读不到并顺手删掉（cf_clearance 本身也会过期，
     * 拿着陈年记录 + UA 只会反复撞验证）。 */
    static final long RECORD_TTL_MS = 30L * 24 * 60 * 60 * 1000;

    private VerifiedCookieStore() {
    }

    /** 该 host 对应的存储键（精确 host）与父域键（去一级子域）。读时逐级上查。 */
    static String parentDomain(String host) {
        if (host == null) return null;
        int dot = host.indexOf('.');
        if (dot < 0) return null;
        return host.substring(dot + 1);
    }

    private static android.content.SharedPreferences prefs() {
        try {
            android.content.Context ctx = com.github.catvod.Runtime.context();
            if (ctx == null) return null;
            return ctx.getSharedPreferences(PREFS_NAME, android.content.Context.MODE_PRIVATE);
        } catch (Exception e) {
            return null;
        }
    }

    private static String hostOf(String url) {
        try {
            okhttp3.HttpUrl parsed = okhttp3.HttpUrl.parse(url);
            return parsed == null ? null : parsed.host().toLowerCase(Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 保存某站验证后拿到的 Cookie（一行 "a=1; b=2" 的 Cookie 头）与过验证
     * 时用的 WebView UA。cookie 为空时只记 UA（有的站只靠 UA + 已有
     * CookieManager 里的值）；ua 为空时不覆盖已存 UA。
     */
    public static void save(String url, String cookieHeader, String userAgent) {
        String host = hostOf(url);
        if (host == null) return;
        try {
            if (cookieHeader != null && !cookieHeader.isEmpty()) {
                WebViewCookieStore store = new WebViewCookieStore();
                for (String part : cookieHeader.split(";")) {
                    String piece = part.trim();
                    if (!piece.isEmpty() && piece.indexOf('=') > 0) {
                        store.setCookie(url, piece);
                        OkHttp.saveCookie(url, piece + "; domain=" + host);
                    }
                }
            }
            android.content.SharedPreferences prefs = prefs();
            if (prefs == null) return;
            JSONObject record = new JSONObject();
            String old = prefs.getString(KEY_PREFIX + host, null);
            if (old != null) {
                try {
                    record = new JSONObject(old);
                } catch (Exception ignored) {
                }
            }
            if (cookieHeader != null && !cookieHeader.isEmpty()) record.put("cookies", cookieHeader);
            if (userAgent != null && !userAgent.isEmpty()) record.put("ua", userAgent);
            record.put("savedAt", System.currentTimeMillis());
            // 只存精确 host：以前同时写父域键，www 的验证 Cookie 会
            // 被同父域的兄弟子域读到（跨站泄漏）。
            prefs.edit().putString(KEY_PREFIX + host, record.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 精确 host 的记录（过期返回 null 并删掉；不查父域）。 */
    private static JSONObject recordFor(String url) {
        String host = hostOf(url);
        if (host == null) return null;
        android.content.SharedPreferences prefs = prefs();
        if (prefs == null) return null;
        String raw = prefs.getString(KEY_PREFIX + host, null);
        if (raw == null) return null;
        try {
            JSONObject record = new JSONObject(raw);
            long savedAt = record.optLong("savedAt", 0);
            if (savedAt > 0 && System.currentTimeMillis() - savedAt > RECORD_TTL_MS) {
                prefs.edit().remove(KEY_PREFIX + host).apply();
                return null;
            }
            return record;
        } catch (Exception ignored) {
            return null;
        }
    }

    /** 该 URL 精确 host 已存的 Cookie 头（没有返回 null）。 */
    public static String cookieFor(String url) {
        JSONObject record = recordFor(url);
        if (record == null) return null;
        String value = record.optString("cookies", "");
        return value.isEmpty() ? null : value;
    }

    /** 该 URL 精确 host 过验证时用的 WebView UA（没有返回 null）。 */
    public static String userAgentFor(String url) {
        JSONObject record = recordFor(url);
        if (record == null) return null;
        String value = record.optString("ua", "");
        return value.isEmpty() ? null : value;
    }

    /** 该 URL 所属站有没有验证后存下的记录。 */
    public static boolean hasVerified(String url) {
        return cookieFor(url) != null || userAgentFor(url) != null;
    }

    /**
     * 响应 Set-Cookie 里出现 cf_clearance 时记下本次请求用的 UA（Cookie
     * 值本身已由 Net.saveResponseCookies 写进 CookieManager，不在这里
     * 重复记）；已有记录时不覆盖。供 Net.saveResponseCookies 调——蜘蛛
     * 自己的请求也可能拿到 clearance，这时 UA 配对才不会丢。
     */
    public static void noteClearance(String url, String userAgent) {
        if (url == null || userAgent == null || userAgent.isEmpty()) return;
        try {
            String host = hostOf(url);
            if (host == null) return;
            android.content.SharedPreferences prefs = prefs();
            if (prefs == null) return;
            // 更新 UA（以前已有记录就跳过，换 UA 后 clearance 与记录
            // 的 UA 对不上）；保留已有 cookies，只换 ua/savedAt。
            JSONObject record = new JSONObject();
            String old = prefs.getString(KEY_PREFIX + host, null);
            if (old != null) {
                try {
                    record = new JSONObject(old);
                } catch (Exception ignored) {
                }
            }
            record.put("ua", userAgent);
            record.put("savedAt", System.currentTimeMillis());
            prefs.edit().putString(KEY_PREFIX + host, record.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** 清掉某站的验证记录（CookieManager 里的值不动，由系统过期机制处理）。 */
    public static void clearFor(String url) {
        String host = hostOf(url);
        if (host == null) return;
        try {
            android.content.SharedPreferences prefs = prefs();
            if (prefs == null) return;
            // 只删精确 host，不连带删父域记录（那可能是别站的）。
            prefs.edit().remove(KEY_PREFIX + host).apply();
        } catch (Exception ignored) {
        }
    }

    /** 清掉全部验证记录（设置页“清除验证 Cookie”用，暂未接 UI，先留接口）。 */
    public static void clearAll() {
        try {
            android.content.SharedPreferences prefs = prefs();
            if (prefs == null) return;
            prefs.edit().clear().apply();
        } catch (Exception ignored) {
        }
    }
}
