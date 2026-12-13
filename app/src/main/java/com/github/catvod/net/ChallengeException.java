package com.github.catvod.net;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * v1.0.67：蜘蛛请求撞上验证页时抛出的信号异常（IOException 子类，
 * 调用方按普通网络错处理也不会崩；Store 的 ChallengeGate 认它做
 * WebView 验证 + 自动重试的触发器）。
 *
 * <p>只带 URL、状态码与命中的特征词名，不带响应体、不带 Cookie 值。
 */
public class ChallengeException extends IOException {

    private final String url;
    private final int status;
    private final List<String> markers;

    public ChallengeException(String url, int status, List<String> markers) {
        super(buildMessage(url, status, markers));
        this.url = url == null ? "" : url;
        this.status = status;
        this.markers = markers == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(markers));
    }

    private static String buildMessage(String url, int status, List<String> markers) {
        String host = "";
        try {
            host = okhttp3.HttpUrl.parse(url) == null ? "" : okhttp3.HttpUrl.parse(url).host();
        } catch (Exception ignored) {
        }
        String mark = markers == null || markers.isEmpty() ? "" : "（" + String.join("、", markers) + "）";
        return "需要验证：" + (host.isEmpty() ? url : host) + " 返回了验证页（HTTP " + status + "）" + mark
                + "，请在弹出的验证页点一下确认";
    }

    public String getUrl() {
        return url;
    }

    public int getStatus() {
        return status;
    }

    public List<String> getMarkers() {
        return markers;
    }
}
