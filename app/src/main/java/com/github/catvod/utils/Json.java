/**
 * v1.0.15 阶段 5 移植（逐字照搬，仅加本注释头）。来源：TVboxOSC（AGPL-3.0），
 * engine/catvod/src/main/java/com/github/catvod/utils/Json.java。
 * Gson 工具（strict/parse/isObj/isArray/safeString/safeList/toMap）。
 * 许可证：本文件沿用上游 AGPL-3.0；本 App 开源时须保留该许可说明。
 */
package com.github.catvod.utils;

import android.text.TextUtils;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Json {

    private static final Gson OUTPUT = new GsonBuilder().disableHtmlEscaping().create();
    private static final Gson STRICT = new GsonBuilder().setStrictness(Strictness.STRICT).create();

    public static JsonElement strict(String value) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Value must be JSON");
        return STRICT.fromJson(value, JsonElement.class);
    }

    public static String link(String name, JsonObject target) {
        if (target == null) throw new IllegalArgumentException("Link requires a target object");
        return "[a=cr:" + OUTPUT.toJson(target) + "/]" + name + "[/a]";
    }

    public static JsonElement parse(String json) {
        if (json == null || json.isBlank()) return com.google.gson.JsonNull.INSTANCE;
        try {
            return JsonParser.parseString(json);
        } catch (Throwable e) {
            return new JsonParser().parse(json);
        }
    }

    public static boolean isObj(String text) {
        try {
            if (TextUtils.isEmpty(text)) return false;
            new JSONObject(text);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isArray(String text) {
        try {
            if (TextUtils.isEmpty(text)) return false;
            new JSONArray(text);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isEmpty(JsonObject obj, String key) {
        if (obj == null || key == null || !obj.has(key)) return true;
        JsonElement element = obj.get(key);
        if (element == null || element.isJsonNull()) return true;
        if (element.isJsonArray()) return element.getAsJsonArray().isEmpty();
        if (element.isJsonObject()) return element.getAsJsonObject().size() == 0;
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return element.getAsString().trim().isEmpty();
        }
        // 数字/布尔等非空原语不算空（以前一律 return true）。
        return false;
    }

    public static String safeString(JsonObject obj, String key) {
        try {
            if (obj == null || key == null) return "";
            JsonElement element = obj.get(key);
            if (element == null || element.isJsonNull()) return "";
            return element.isJsonPrimitive() ? element.getAsString().trim() : element.toString();
        } catch (Exception e) {
            return "";
        }
    }

    public static List<String> safeListString(JsonObject obj, String key) {
        List<String> result = new ArrayList<>();
        if (obj == null || key == null || !obj.has(key)) return result;
        JsonElement element = obj.get(key);
        if (element == null || element.isJsonNull()) return result;
        if (element.isJsonArray()) {
            for (JsonElement opt : element.getAsJsonArray()) {
                if (opt == null || opt.isJsonNull()) continue;
                result.add(opt.isJsonPrimitive() ? opt.getAsString() : opt.toString());
            }
        } else if (element.isJsonPrimitive()) {
            result.add(element.getAsString());
        } else {
            result.add(element.toString());
        }
        return result;
    }

    public static List<JsonElement> safeListElement(JsonObject obj, String key) {
        List<JsonElement> result = new ArrayList<>();
        if (obj == null || key == null || !obj.has(key)) return result;
        JsonElement element = obj.get(key);
        if (element == null || element.isJsonNull()) return result;
        if (element.isJsonArray()) {
            for (JsonElement opt : element.getAsJsonArray()) {
                if (opt != null && !opt.isJsonNull()) result.add(safeObject(opt));
            }
        } else {
            result.add(safeObject(element));
        }
        return result;
    }

    public static JsonObject safeObject(JsonElement element) {
        try {
            if (element.isJsonPrimitive()) element = parse(element.getAsJsonPrimitive().getAsString());
            return element.getAsJsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    public static Map<String, String> toMap(String json) {
        return TextUtils.isEmpty(json) ? null : toMap(parse(json));
    }

    public static Map<String, String> toMap(JsonElement element) {
        Map<String, String> map = new HashMap<>();
        JsonObject object = safeObject(element);
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) map.put(entry.getKey(), safeString(object, entry.getKey()));
        return map;
    }
}
