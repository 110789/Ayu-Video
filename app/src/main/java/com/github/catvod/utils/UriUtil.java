/**
 * v1.0.57 新增：URI 工具宿主类（最小实现，非上游逐字移植）。
 * 上游 UriUtil.java（FongMi CatVodSpider 的 catvod-api，AGPL-3.0）
 * 是纯字符串/URI 操作；本 App 以前没有这个类，jar 蜘蛛一调
 * UriUtil.resolve 就报 NoClassDefFoundError（custom_spider.jar 的
 * AList/WebDAV 用它拼相对地址）。
 * 公开签名逐项对照 catvod-api.jar 的 javap 钉死：uri/scheme/host/
 * path（String 与 Uri 两个重载）/stripQueryAndFragment/getName/
 * resolve(String, String)。
 * resolve 语义：按 java.net.URI.resolve 拼相对地址（base 尾段是文件
 * 时先去掉再拼）；base 非法或解析失败时回退到字符串拼接，不抛错。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../utils/UriUtil.java
 * 与 FongMi CatVodSpider 的 catvod-api；本文件沿用 AGPL-3.0。
 */
package com.github.catvod.utils;

import android.net.Uri;

import java.net.URI;

public final class UriUtil {

    private UriUtil() {
    }

    public static Uri uri(String url) {
        return url == null ? null : Uri.parse(url);
    }

    public static String scheme(String url) {
        if (url == null) return "";
        try {
            String scheme = new URI(url).getScheme();
            return scheme == null ? "" : scheme;
        } catch (Exception e) {
            return "";
        }
    }

    public static String scheme(Uri uri) {
        if (uri == null) return "";
        String scheme = uri.getScheme();
        return scheme == null ? "" : scheme;
    }

    public static String host(String url) {
        if (url == null) return "";
        try {
            String host = new URI(url).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    public static String host(Uri uri) {
        if (uri == null) return "";
        String host = uri.getHost();
        return host == null ? "" : host;
    }

    public static String path(String url) {
        if (url == null) return "";
        try {
            String path = new URI(url).getPath();
            return path == null ? "" : path;
        } catch (Exception e) {
            return "";
        }
    }

    public static String path(Uri uri) {
        if (uri == null) return "";
        String path = uri.getPath();
        return path == null ? "" : path;
    }

    public static String stripQueryAndFragment(String url) {
        if (url == null) return "";
        int cut = url.length();
        int q = url.indexOf('?');
        if (q >= 0) cut = Math.min(cut, q);
        int f = url.indexOf('#');
        if (f >= 0) cut = Math.min(cut, f);
        return url.substring(0, cut);
    }

    public static String getName(String url) {
        String stripped = stripQueryAndFragment(url == null ? "" : url);
        int slash = stripped.lastIndexOf('/');
        return slash < 0 ? stripped : stripped.substring(slash + 1);
    }

    public static String resolve(String base, String relative) {
        if (relative == null) return base == null ? "" : base;
        if (base == null || base.isEmpty()) return relative;
        try {
            return new URI(base).resolve(relative).toString();
        } catch (Exception e) {
            if (relative.startsWith("http://") || relative.startsWith("https://")) return relative;
            String b = base.endsWith("/") ? base : base.substring(0, base.lastIndexOf('/') + 1);
            return b + relative;
        }
    }
}
