/**
 * v1.0.12 移植（逐字照搬，仅加本注释头）。来源：TVboxOSC（AGPL-3.0），
 * engine/catvod/src/main/java/com/github/catvod/utils/Local.java。
 * 蜘蛛的 per-site 键值存储（SharedPreferences，key 由 siteKey 的 sha256 派生）。
 * 依赖的 Crypto.sha256 / Json.strict 由本 App 的最小实现提供（见同目录）。
 */
package com.github.catvod.utils;

import android.content.Context;
import android.content.SharedPreferences;

import androidx.annotation.Keep;

import com.github.catvod.Runtime;

@Keep
public final class Local {

    private final String name;

    public Local(String siteKey) {
        if (siteKey == null || siteKey.isEmpty()) throw new IllegalArgumentException("Local requires a site key");
        name = "spider_local_" + Crypto.sha256(siteKey);
    }

    public String get(String key) {
        return getPrefs().getString(key(key), null);
    }

    public void set(String key, String value) {
        // 普通字符串也存（以前 Json.strict 校验，非 JSON 字符串直接
        // 抛错，蜘蛛存 token/cookie 全挂）；value=null 等于删除。
        if (value == null) {
            delete(key);
            return;
        }
        getPrefs().edit().putString(key(key), value).apply();
    }

    public void delete(String key) {
        getPrefs().edit().remove(key(key)).apply();
    }

    public void clear() {
        getPrefs().edit().clear().apply();
    }

    private SharedPreferences getPrefs() {
        Context ctx = Runtime.context();
        if (ctx == null) throw new IllegalStateException("Runtime context 未初始化（Local 需要 Application Context）");
        return ctx.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    private String key(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("Local requires a nonempty key");
        return key;
    }
}
