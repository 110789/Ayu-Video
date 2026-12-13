package com.github.catvod.net;

import org.json.JSONObject;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * v1.0.12 最小实现（非上游逐字移植）：上游 NetOptions.java 用 Gson
 * （JsonElement），本 App 不引 Gson；这里用 org.json 做同样的事——
 * 选项 JSON 的键名与缺省值与上游一致（buffer/redirect/timeout/callTimeout/
 * postType/method/body/data/headers/params/cookie/ping/idle/reconnect/
 * maxBytes/size/threads）。Net 内部解析选项 JSON 用它，jar 蜘蛛也可
 * 直接构造/传入（Net.req(url, NetOptions) 等重载）。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../net/NetOptions.java。
 */
public class NetOptions {

    private final JSONObject values;

    public NetOptions() {
        this.values = new JSONObject();
    }

    private NetOptions(JSONObject values) {
        this.values = values == null ? new JSONObject() : values;
    }

    public static NetOptions from(String json) {
        if (json == null || json.isEmpty()) return new NetOptions();
        try {
            return new NetOptions(new JSONObject(json));
        } catch (Exception e) {
            return new NetOptions();
        }
    }

    static NetOptions text(String method, String body, Map<String, String> headers, int timeout) {
        JSONObject values = new JSONObject();
        try {
            if (headers != null) {
                JSONObject headerJson = new JSONObject();
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    headerJson.put(entry.getKey(), entry.getValue());
                }
                values.put("headers", headerJson);
            }
            if ("POST".equals(method)) {
                JSONObject headerJson = values.optJSONObject("headers");
                if (headerJson == null) {
                    headerJson = new JSONObject();
                    values.put("headers", headerJson);
                }
                boolean hasContentType = false;
                Iterator<String> keys = headerJson.keys();
                while (keys.hasNext()) {
                    if (keys.next().equalsIgnoreCase("Content-Type")) {
                        hasContentType = true;
                        break;
                    }
                }
                if (!hasContentType) headerJson.put("Content-Type", "application/json; charset=utf-8");
            }
            values.put("method", method);
            if (body != null) values.put("body", body);
            values.put("timeout", timeout);
        } catch (Exception ignored) {
        }
        return new NetOptions(values);
    }

    public long getMaxBytes() {
        long maxBytes = values.optLong("maxBytes", Long.MAX_VALUE);
        if (maxBytes <= 0) throw new IllegalArgumentException("Invalid download size limit");
        return maxBytes;
    }

    public long getSize() {
        return values.optLong("size", -1);
    }

    public int getThreads() {
        int threads = values.optInt("threads", 0);
        if (threads < 0 || threads > 4) throw new IllegalArgumentException("Invalid download threads");
        return threads;
    }

    public int getBuffer() {
        int value = values.optInt("buffer", 0);
        if (value < 0 || value > 3) throw new IllegalArgumentException("Buffer must be an integer from 0 to 3");
        return value;
    }

    /** redirect 认 boolean/数字/字符串（true/false/1/0），缺省 1。 */
    public int getRedirect() {
        Object raw = values.opt("redirect");
        if (raw == null || raw == JSONObject.NULL) return 1;
        if (raw instanceof Boolean) return (Boolean) raw ? 1 : 0;
        if (raw instanceof Number) return ((Number) raw).intValue() != 0 ? 1 : 0;
        String text = String.valueOf(raw).trim();
        if (text.equalsIgnoreCase("true")) return 1;
        if (text.equalsIgnoreCase("false")) return 0;
        try {
            return Integer.parseInt(text) != 0 ? 1 : 0;
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    /** timeout 夹范围：负数按 0（调用方走缺省），上限 120 秒。 */
    public int getTimeout() {
        int timeout = values.optInt("timeout", 10000);
        if (timeout < 0) return 0;
        return Math.min(timeout, 120_000);
    }

    public int getCallTimeout() {
        int callTimeout = values.optInt("callTimeout", 0);
        if (callTimeout < 0) throw new IllegalArgumentException("callTimeout must not be negative");
        return Math.min(callTimeout, 120_000);
    }

    public int getPing() {
        int ping = values.optInt("ping", 0);
        if (ping < 0) throw new IllegalArgumentException("ping must not be negative");
        return Math.min(ping, 120_000);
    }

    public int getIdle() {
        int idle = values.optInt("idle", 0);
        if (idle < 0) throw new IllegalArgumentException("idle must not be negative");
        return Math.min(idle, 120_000);
    }

    private boolean boolOption(String key, boolean fallback) {
        Object raw = values.opt(key);
        if (raw == null || raw == JSONObject.NULL) return fallback;
        if (raw instanceof Boolean) return (Boolean) raw;
        if (raw instanceof Number) return ((Number) raw).intValue() != 0;
        String text = String.valueOf(raw).trim();
        if (text.equalsIgnoreCase("true") || text.equals("1")) return true;
        if (text.equalsIgnoreCase("false") || text.equals("0")) return false;
        return fallback;
    }

    public boolean isReconnect() {
        return boolOption("reconnect", false);
    }

    public String getPostType() {
        String postType = values.optString("postType", "");
        return postType.isEmpty() ? "json" : postType;
    }

    public String getMethod() {
        String method = values.optString("method", "");
        return method.isEmpty() ? "get" : method;
    }

    public String getBody() {
        Object raw = values.opt("body");
        if (raw == null || raw == JSONObject.NULL) return null;
        if (!(raw instanceof String)) throw new IllegalArgumentException("Body must be text");
        return (String) raw;
    }

    /** JSON null 转 Java null（以前回 JSONObject.NULL，调用方判 null 漏检）。 */
    public Object getData() {
        Object raw = values.opt("data");
        return raw == JSONObject.NULL ? null : raw;
    }

    public Object getParams() {
        Object raw = values.opt("params");
        return raw == JSONObject.NULL ? null : raw;
    }

    public boolean isRedirect() {
        return getRedirect() != 0;
    }

    /** v1.0.57：cached(key, optionsJson, Callable) 用的三个选项。 */
    public long getTtl() {
        long ttl = values.optLong("ttl", 0);
        if (ttl < 0) return 0;
        return Math.min(ttl, 30L * 24 * 60 * 60 * 1000);
    }

    public boolean isStale() {
        return boolOption("stale", false);
    }

    public boolean isPersist() {
        return boolOption("persist", false);
    }

    public boolean isCookie() {
        return boolOption("cookie", false);
    }

    public Map<String, String> getHeader() {
        Map<String, String> map = new HashMap<>();
        JSONObject headers = values.optJSONObject("headers");
        if (headers == null) {
            String raw = values.optString("headers", "");
            if (!raw.isEmpty()) {
                try {
                    headers = new JSONObject(raw);
                } catch (Exception ignored) {
                    return map;
                }
            }
        }
        if (headers == null) return map;
        Iterator<String> keys = headers.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            Object value = headers.opt(key);
            if (key == null || key.trim().isEmpty() || value == null || value == JSONObject.NULL) {
                continue;
            }
            map.put(key.trim(), String.valueOf(value).trim());
        }
        return map;
    }

    public String getCharset() {
        for (Map.Entry<String, String> entry : getHeader().entrySet()) {
            if (!entry.getKey().equalsIgnoreCase("Content-Type")) continue;
            String charset = findCharset(entry.getValue());
            if (charset != null) return charset;
        }
        return "UTF-8";
    }

    private String findCharset(String contentType) {
        for (String part : contentType.split(";")) {
            String text = part.trim();
            if (text.regionMatches(true, 0, "charset=", 0, 8)) {
                String charset = text.substring(8).trim().replace("\"", "").replace("'", "");
                return charset.isEmpty() ? null : charset;
            }
        }
        return null;
    }
}
