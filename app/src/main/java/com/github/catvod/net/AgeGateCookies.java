package com.github.catvod.net;

/**
 * v1.0.66：表驱动的“已确认 Cookie”（自动过年龄确认门）。
 *
 * <p>只放实测验证过的条目。本版只有 RedTube 一条（2026-12-10 构建机 curl
 * 首页原样页面核实：内嵌 JS 写明 {@code age_disclaimer.cookie_name =
 * "showAgeDisclaimer"}，点同意执行 {@code document.cookie = cookie_name +
 * '=1;expires=' + ...}，即同意后种下 {@code showAgeDisclaimer=1}）。
 * 其他站等机制验证后再往表里加，不要猜 Cookie 名、不要按站打补丁。
 *
 * <p>与 pybridge.py 的 {@code _CONFIRMED_COOKIES} 是同一张表，两边改动须
 * 同步：Java 这边服务 self.net（Net.buildRequest），Python 那边服务蜘蛛
 * 自己的 requests.Session（pybridge 的 recorded_request 包点）。
 *
 * <p>Cookie 值是固定公开常量（年龄确认标志），不是用户凭证；诊断里写出
 * 名字与值无妨，但不要把其他 Cookie 值写进诊断或日志。
 */
public final class AgeGateCookies {

    /** 一条表项：域名后缀（带前导点，匹配该域名及全部子域名）、Cookie 头值。 */
    private static final String[][] TABLE = {
            // RedTube 年龄确认：点“确认 18”后种下的 Cookie。
            {".redtube.com", "showAgeDisclaimer=1"},
    };

    private AgeGateCookies() {
    }

    /** 该 host 是否在表里（host == 域名，或 host 以带点后缀结尾；evilredtube.com 不匹配）。 */
    public static String domainForHost(String host) {
        if (host == null || host.isEmpty()) return null;
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        for (String[] entry : TABLE) {
            String domain = entry[0];
            String bare = domain.substring(1);
            if (lower.equals(bare) || lower.endsWith(domain)) return domain;
        }
        return null;
    }

    /** 该 host 对应的 Cookie 头值（"name=value"），不在表里返回 null。 */
    public static String cookieForHost(String host) {
        if (host == null || host.isEmpty()) return null;
        String lower = host.toLowerCase(java.util.Locale.ROOT);
        for (String[] entry : TABLE) {
            String domain = entry[0];
            String bare = domain.substring(1);
            if (lower.equals(bare) || lower.endsWith(domain)) return entry[1];
        }
        return null;
    }

    /** 把表 Cookie 并进已有的 Cookie 头（同名已存在时不覆盖已有值）。 */
    public static String mergeCookie(String existing, String extra) {
        if (extra == null || extra.isEmpty()) return existing;
        if (existing == null || existing.isEmpty()) return extra;
        String name = extra.substring(0, extra.indexOf('=') + 1);
        for (String part : existing.split(";")) {
            if (part.trim().startsWith(name)) return existing;
        }
        return existing + "; " + extra;
    }
}
