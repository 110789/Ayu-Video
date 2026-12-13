package com.github.catvod.net;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * v1.0.67：验证页判定（纯函数，可单测）。
 *
 * <p>用途：蜘蛛某次请求撞上 Cloudflare / 人机验证页时识别出来，走
 * WebView 验证 + 同步 Cookie + 自动重试；正常空列表（站真没数据）
 * 绝不能误判成验证。
 *
 * <p>判定规则（缺一不可的收紧口径）：
 * <ul>
 *   <li>响应头 {@code cf-mitigated: challenge}（Cloudflare 明确标记）——任何状态码都算；</li>
 *   <li>响应体含 Cloudflare 挑战平台表单（{@code /cdn-cgi/challenge-platform/}）——任何状态码都算；</li>
 *   <li>状态码 403/503 且响应体含任一挑战特征词——见 {@link #MARKERS}。</li>
 * </ul>
 * 年龄确认页（200、含 {@code age_disclaimer}）不是 CF 验证，v1.0.66
 * 的确认 Cookie 表管它，这里不认（否则 RedTube 每次都会误弹验证）。
 * 正常 JSON/XML 空列表（200、无特征词）不认。
 *
 * <p>证据只记“状态码 + 命中的特征词名”，绝不记响应体内容（可能含
 * token/签名参数）。
 */
public final class ChallengeDetector {

    /**
     * 挑战特征词（与 pybridge.py 的 {@code _CHALLENGE_MARKERS} 同一份
     * 列表，两边改动须同步；匹配时统一转小写）。
     */
    static final String[] MARKERS = {
            "challenges.cloudflare.com",
            "/cdn-cgi/challenge-platform/",
            "cf-challenge",
            "cf_turnstile",
            "turnstile",
            "verify you are human",
            "just a moment",
            "checking your browser",
            "attention required",
            "hcaptcha",
            "recaptcha",
            "captcha",
    };

    private ChallengeDetector() {
    }

    /** 该响应是不是验证页。headers 可为 null；body 可为 null（按空串处理）。 */
    public static boolean isChallenge(int status, Map<String, List<String>> headers, String body) {
        return !findMarkers(status, headers, body).isEmpty();
    }

    /** 命中的特征词（按 MARKERS 顺序，最多 3 个；没有返回空列表）。 */
    public static List<String> findMarkers(int status, Map<String, List<String>> headers, String body) {
        if (headers != null) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase("cf-mitigated")) {
                    for (String value : entry.getValue()) {
                        if (value != null && value.equalsIgnoreCase("challenge")) {
                            return Collections.singletonList("cf-mitigated: challenge");
                        }
                    }
                }
            }
        }
        String lower = body == null ? "" : body.toLowerCase(Locale.ROOT);
        List<String> found = new ArrayList<>();
        for (String marker : MARKERS) {
            if (lower.contains(marker)) found.add(marker);
        }
        if (!found.isEmpty()) {
            // 挑战平台表单本身就是确证（任何状态码都算）；其他特征词
            // 只在 403/503 时算（200 里嵌 Turnstile 挂件的正常页不算）。
            if (found.contains("/cdn-cgi/challenge-platform/")) {
                return found.subList(0, Math.min(3, found.size()));
            }
            if (status == 403 || status == 503) {
                return found.subList(0, Math.min(3, found.size()));
            }
        }
        return Collections.emptyList();
    }

    /** 仅按响应体判（py 蜘蛛 _get 那路没有状态码时用）：只认挑战平台表单
     * 与 challenges.cloudflare.com 两个确证特征，其他词不认（200 正常页
     * 里也可能出现 "captcha" 这类字眼）。 */
    public static boolean isChallengeBodyOnly(String body) {
        String lower = body == null ? "" : body.toLowerCase(Locale.ROOT);
        return lower.contains("/cdn-cgi/challenge-platform/")
                || lower.contains("challenges.cloudflare.com");
    }
}
