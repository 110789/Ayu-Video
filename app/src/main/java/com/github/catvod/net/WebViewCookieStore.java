package com.github.catvod.net;

/**
 * v1.0.66：以 Android CookieManager 为底的 Net.Cookies 实现（仿 FongMi
 * 的 JsHost/WebViewCookies：getCookie/setCookie 直通 CookieManager，
 * setAcceptCookie(true)，set 后 flush 落盘）。
 *
 * <p>与现有 MemoryCookieJar 的关系：两者是两套存储，Net 请求时显式 Cookie
 * 头优先走这里的值（见 Net.buildRequest），响应 Set-Cookie 由 Net 回写到
 * 这里（见 Net.saveResponseCookies），WebView 与蜘蛛从此共享同一份 Cookie。
 * CookieManager 不可用时（单元测试 JVM、无 WebView 初始化）一律返回
 * null/false，不抛错、不让请求失败。
 *
 * <p>setCookie 的两种输入都支持：单条 Set-Cookie（含 expires/path/domain
 * 等属性）整串交给 CookieManager 解析；Cookie 头格式的多条 "a=1; b=2"
 * 逐条存，否则只有第一条会生效。含换行符的输入直接拒绝（FongMi 同款防护）。
 */
public final class WebViewCookieStore implements Net.Cookies {

    @Override
    public String getCookie(String url) {
        try {
            if (!isHttp(url)) return null;
            String value = android.webkit.CookieManager.getInstance().getCookie(url);
            if (value == null || value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) return null;
            return value;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public boolean setCookie(String url, String cookie) {
        try {
            if (!isHttp(url) || cookie == null || cookie.isEmpty()) return false;
            if (cookie.indexOf('\r') >= 0 || cookie.indexOf('\n') >= 0) return false;
            android.webkit.CookieManager manager = android.webkit.CookieManager.getInstance();
            manager.setAcceptCookie(true);
            if (looksLikeSetCookie(cookie)) {
                manager.setCookie(url, cookie);
            } else {
                for (String part : cookie.split(";")) {
                    String piece = part.trim();
                    if (!piece.isEmpty() && piece.indexOf('=') > 0) manager.setCookie(url, piece);
                }
            }
            manager.flush();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static boolean isHttp(String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    /** 第一段之后出现 expires/path/domain/max-age/secure/httponly/samesite 任一属性名即为单条 Set-Cookie。 */
    public static boolean looksLikeSetCookie(String cookie) {
        String[] parts = cookie.split(";");
        for (int i = 1; i < parts.length; i++) {
            String attr = parts[i].trim().toLowerCase(java.util.Locale.ROOT);
            if (attr.startsWith("expires=") || attr.startsWith("path=") || attr.startsWith("domain=")
                    || attr.startsWith("max-age=") || attr.equals("secure") || attr.equals("httponly")
                    || attr.startsWith("samesite=")) return true;
        }
        return false;
    }
}
