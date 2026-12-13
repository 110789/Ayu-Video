/**
 * 蜘蛛基类（v1.0.12 移植，逐字照搬，仅加本注释头）。
 * 来源：TVboxOSC（https://github.com/kukuqi666/TVboxOSC，AGPL-3.0），
 * engine/catvod/src/main/java/com/github/catvod/crawler/Spider.java。
 * 移植原因：蜘蛛 jar 里的类（如 com.github.catvod.spider.Xxx）继承这个类，
 * DexClassLoader 加载时按完整类名 + 方法签名链接它，本 App 必须提供同名同
 * 签名的基类，jar 才能跑。基类配套的 Net/Local/Js/Dialog 已是真实
 * 实现（Net 请求/缓存/Cookie、Js 走 QuickJS 求值、Dialog 弹窗回调，
 * 见各文件头说明），不再是早期版本所说的最小存根。
 * 许可证：本文件沿用上游 AGPL-3.0；本 App 开源时须保留该许可说明。
 */
package com.github.catvod.crawler;

import android.app.Activity;
import android.content.Context;
import android.net.Uri;

import com.github.catvod.Proxy;
import com.github.catvod.Runtime;
import com.github.catvod.net.Net;
import com.github.catvod.net.OkHttp;
import com.github.catvod.net.WebViewCookieStore;
import com.github.catvod.utils.Dialog;
import com.github.catvod.utils.Js;
import com.github.catvod.utils.Local;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import okhttp3.Dns;
import okhttp3.OkHttpClient;

public abstract class Spider implements AutoCloseable {

    public String siteKey;
    public Net net;
    public Local local;
    public Js js = new Js();
    private Dialog dialog = new Dialog();

    /**
     * v1.0.72 JAR-4：官方 CatVodSpider 基类（dongge 镜像 commit 9ca8f8e）
     * 的 proxy 标志位——只做标志位存取，不接管 LocalProxy 路由（语义未定，
     * 不动路由）。FongMi 同款缺失，属生态系谱分叉，这里按官方补齐。
     */
    private boolean proxy;

    /** TVboxOSC engine compatibility: (re)bind per-source runtime state. */
    public final void prepare(String key) {
        siteKey = key;
        // 旧资源关闭异常隔离：关不掉不挡新一轮绑定。
        try { if (net != null) net.close(); } catch (Throwable ignored) {}
        try { if (js != null) js.close(); } catch (Throwable ignored) {}
        try { if (dialog != null) dialog.close(); } catch (Throwable ignored) {}
        // v1.0.66：Net.Cookies 不再传 null——WebViewCookieStore（CookieManager
        // 为底）让 jar/py 蜘蛛的 self.net 与 WebView 共享 Cookie（FongMi
        // JsHost 同款）；请求路径显式带 getCookie（见 Net.buildRequest）。
        net = new Net(new WebViewCookieStore(), key);
        local = new Local(key);
        js = new Js();
        dialog = new Dialog();
    }

    public final void releaseNetwork() {
        try { if (net != null) net.close(); } catch (Throwable ignored) {}
        try { if (js != null) js.close(); } catch (Throwable ignored) {}
        try { if (dialog != null) dialog.close(); } catch (Throwable ignored) {}
    }

    public JSONObject dialog(JSONObject options) throws Exception {
        return dialog(options, null);
    }

    public JSONObject dialog(JSONObject options, Dialog.Callback callback) throws Exception {
        return dialog.show(options, callback);
    }

    public final void closeDialog() {
        if (dialog != null) dialog.close();
    }

    public static Dns safeDns() {
        return OkHttp.dns();
    }

    public Activity getActivity() {
        return Runtime.activity();
    }

    public String proxyUrl() {
        return proxyUrl(Collections.emptyMap());
    }

    public String danmakuUrl(String id) {
        return danmakuUrl(siteKey, id);
    }

    public static String danmakuUrl(String siteKey, String id) {
        if (siteKey == null || siteKey.isEmpty() || id == null || id.isEmpty()) throw new IllegalArgumentException("Danmaku requires a site key and ID");
        return new Uri.Builder().scheme("spider").authority(siteKey).appendPath(id).build().toString();
    }

    public String proxyUrl(Map<String, String> params) {
        return proxyUrl(params, true);
    }

    public String proxyUrl(Map<String, String> params, boolean local) {
        if (params == null) params = Collections.emptyMap();
        Uri.Builder url = Uri.parse(Proxy.getUrl(local)).buildUpon();
        url.appendQueryParameter("do", "jar");
        url.appendQueryParameter("siteKey", siteKey);
        for (Map.Entry<?, ?> entry : params.entrySet()) appendProxyParam(url, entry.getKey(), entry.getValue());
        return url.build().toString();
    }

    private void appendProxyParam(Uri.Builder url, Object key, Object value) {
        if (!(key instanceof String name) || !(value instanceof String text)) throw new IllegalArgumentException("Proxy parameters require string keys and values");
        if (name.equals("do") || name.equals("siteKey")) throw new IllegalArgumentException("Reserved proxy parameter");
        url.appendQueryParameter(name, text);
    }

    public void init(Context context) throws Exception {
    }

    public void init(Context context, String extend) throws Exception {
        init(context);
    }

    public String homeContent(boolean filter) throws Exception {
        return "{\"class\":[]}";
    }

    public String homeVideoContent() throws Exception {
        return "{\"list\":[]}";
    }

    public String categoryContent(String tid, String pg, boolean filter, HashMap<String, String> extend) throws Exception {
        return "{\"list\":[]}";
    }

    public String detailContent(List<String> ids) throws Exception {
        return "{\"list\":[]}";
    }

    public String searchContent(String key, boolean quick) throws Exception {
        return searchContent(key, quick, "1");
    }

    public String searchContent(String key, boolean quick, String pg) throws Exception {
        return "{\"list\":[]}";
    }

    public String playerContent(String flag, String id, List<String> vipFlags) throws Exception {
        return "{}";
    }

    public String liveContent(String url) throws Exception {
        return "";
    }

    public boolean manualVideoCheck() throws Exception {
        return false;
    }

    public boolean isVideoFormat(String url) throws Exception {
        return false;
    }

    public Object[] proxy(Map<String, String> params) throws Exception {
        return new Object[]{404, "text/plain", new ByteArrayInputStream(new byte[0])};
    }

    /**
     * v1.0.72 JAR-4：官方同款 proxy 流式 setter——只存标志位（见字段注释），
     * 返回 this 供链式调用。
     */
    public Spider proxy(boolean proxy) {
        this.proxy = proxy;
        return this;
    }

    /** v1.0.72 JAR-4：官方同款 proxy getter——返回标志位。 */
    public boolean proxy() {
        return proxy;
    }

    /**
     * v1.0.72 JAR-4：官方同款 proxyLocal，默认返回 null（与官方一致）。
     * 子类可重写后返回本地代理的 [code, contentType, InputStream]。
     * 注：官方签名是 raw Map，本 App 用 Map<String, String>，擦除后为
     * 同一方法签名（proxyLocal(Ljava/util/Map;)），按官方编译的 jar
     * 链接不受影响。
     */
    public Object[] proxyLocal(Map<String, String> params) throws Exception {
        return null;
    }

    /**
     * v1.0.72 JAR-5：官方同款 client()——返回共享 OkHttpClient
     * （OkHttp.client()），供 jar 蜘蛛自组请求用。
     */
    public OkHttpClient client() {
        return OkHttp.client();
    }

    public String action(String action) throws Exception {
        return "{}";
    }

    public AutoCloseable danmaku(String id, Consumer<JSONObject> emit) throws Exception {
        throw new UnsupportedOperationException("Spider does not support live danmaku");
    }

    public void destroy() {
    }

    @Override
    public void close() {
        // destroy() 异常隔离：子类 destroy 抛错不挡 dialog/js/net 的
        // 关闭，首个失败在全部关完后才上抛（其余作 suppressed）。
        Throwable failure = null;
        try {
            destroy();
        } catch (RuntimeException | Error error) {
            failure = error;
        }
        try {
            closeDialog();
        } catch (RuntimeException | Error error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
        }
        Throwable jsFailure = closeJavaScript();
        if (jsFailure != null) {
            if (failure == null) failure = jsFailure;
            else if (failure != jsFailure) failure.addSuppressed(jsFailure);
        }
        failure = closeNetwork(failure);
        if (failure instanceof RuntimeException error) throw error;
        if (failure instanceof Error error) throw error;
    }

    private Throwable closeJavaScript() {
        try {
            js.close();
            return null;
        } catch (RuntimeException | Error error) {
            return error;
        }
    }

    private Throwable closeNetwork(Throwable failure) {
        try {
            if (net != null) net.close();
        } catch (RuntimeException | Error error) {
            if (failure == null) failure = error;
            else if (failure != error) failure.addSuppressed(error);
        }
        return failure;
    }
}
