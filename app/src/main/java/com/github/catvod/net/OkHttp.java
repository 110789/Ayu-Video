package com.github.catvod.net;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import com.ayu.video.AppDns;
import com.ayu.video.AppHttp;

import okhttp3.Call;
import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.Dns;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * v1.0.12 最小实现（非上游逐字移植）：上游 OkHttp.java 带拦截器/Auth/
 * 代理选择器/OkDns 等一整套，本 App 只保留蜘蛛运行时真正需要的两个入口——
 * client()（共享 OkHttpClient，30 秒超时、内存 CookieJar）与 dns()
 * （蜘蛛基类 safeDns() 用，返回系统 DNS）。
 * v1.0.71 S6：client() 的 builder 加 .dns(AppDns)（只换 DNS，不动其余
 * 配置）——jar 蜘蛛经此单例发请求时同样吃到 AppDns 的缓存 + 系统 DNS
 * 失败回退 DoH + IPv4 优先。player()/client(timeout)/noRedirect() 均
 * 由 client().newBuilder() 派生，DNS 一并继承。dns() 仍返回系统 DNS
 * （safeDns() 的语义不动；只换 client 的解析路径，行为面最小）。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../net/OkHttp.java。
 */
public class OkHttp {

    private static final long TIMEOUT = TimeUnit.SECONDS.toMillis(30);

    private static volatile OkHttpClient client;

    // v1.0.66：共享 client 用的 MemoryCookieJar 实例（saveCookie 写表 Cookie 用）。
    private static volatile MemoryCookieJar cookieJar;

    private OkHttp() {
    }

    public static OkHttpClient client() {
        OkHttpClient result = client;
        if (result == null) {
            synchronized (OkHttp.class) {
                result = client;
                if (result == null) {
                    MemoryCookieJar jar = new MemoryCookieJar();
                    result = new OkHttpClient.Builder()
                            .connectTimeout(TIMEOUT, TimeUnit.MILLISECONDS)
                            .readTimeout(TIMEOUT, TimeUnit.MILLISECONDS)
                            .writeTimeout(TIMEOUT, TimeUnit.MILLISECONDS)
                            .dns(AppDns.INSTANCE)
                            // v1.0.89：URL 带账号密码时自动补 Authorization:
                            // Basic 头并剥掉 URL 里的 userinfo（与 AppHttp
                            // 共享同一拦截器；jar/py/js 蜘蛛经 Net/Download/
                            // Spider.client() 发的请求一并覆盖）。
                            .addInterceptor(AppHttp.INSTANCE.userinfoAuthInterceptor())
                            // 不用 OkHttp 的 cookieJar 机制：BridgeInterceptor
                            // 会用 jar 的值覆盖请求里显式的 Cookie 头。
                            // 改走网络拦截器（每跳都跑）：显式 Cookie 头
                            // 存在时不加 jar 的，没有时才按域名补 jar，
                            // 响应 Set-Cookie 每跳写回 jar。按站隔离的
                            // 边界：共享 client 的请求不带 siteKey，jar
                            // 只能按 Cookie 域名隔离，做不到按站隔离。
                            .addNetworkInterceptor(new CookieInterceptor(jar))
                            .build();
                    cookieJar = jar;
                    client = result;
                }
            }
        }
        return result;
    }

    /**
     * v1.0.66：把一条 "name=value[; domain=...]" 写进共享内存 CookieJar
     * （确认 Cookie 表用——OkHttp 的 BridgeInterceptor 在 jar 里有该站
     * Cookie 时会用 jar 的值覆盖显式 Cookie 头，表 Cookie 只放显式头
     * 会被顶掉；同时写进 jar 后两路都有它，线上不重复。失败静默，不影响请求）。
     */
    public static void saveCookie(String url, String cookie) {
        try {
            HttpUrl httpUrl = url == null ? null : HttpUrl.parse(url);
            MemoryCookieJar jar = cookieJar;
            if (httpUrl == null || jar == null || cookie == null || cookie.isEmpty()) return;
            Cookie parsed = Cookie.parse(httpUrl, cookie);
            if (parsed != null) jar.saveFromResponse(httpUrl, java.util.Collections.singletonList(parsed));
        } catch (Exception ignored) {
        }
    }

    public static Dns dns() {
        return Dns.SYSTEM;
    }

    // v1.0.15 阶段 5：补上游 OkHttp.java 里蜘蛛常调的静态助手（照抄上游实现，
    // 只取不依赖拦截器/Auth/OkDns 的部分；需要拦截器/Auth/OkProxySelector
    // 的 get()/dns() 实例版、responseInterceptor/requestInterceptor/
    // authInterceptor/authenticator()/selector()、player(Auth.Context) 与
    // 带 Auth.Context / ArrayMap 参数的 newCall 没补——本 App 没有那套栈，
    // 遇上会报缺方法（见 SpiderJarLoader.MissingDependency），不假装有）。
    // dns() 仍返回系统 DNS（上游返回自带的 OkDns，本 App 不引它）。

    /** 播放器用的 client（与 client() 同一配置，另建一份免得互相干扰）。 */
    public static OkHttpClient player() {
        return client().newBuilder().build();
    }

    /** 超时夹范围（毫秒）：非正走缺省，超大夹到 120 秒。 */
    static long clampTimeout(long timeout) {
        if (timeout <= 0) return TIMEOUT;
        return Math.min(timeout, 120_000L);
    }

    public static OkHttpClient client(long timeout) {
        long t = clampTimeout(timeout);
        return client().newBuilder().connectTimeout(t, TimeUnit.MILLISECONDS).readTimeout(t, TimeUnit.MILLISECONDS).writeTimeout(t, TimeUnit.MILLISECONDS).build();
    }

    public static OkHttpClient noRedirect() {
        return noRedirect(TIMEOUT);
    }

    public static OkHttpClient noRedirect(long timeout) {
        long t = clampTimeout(timeout);
        return client().newBuilder().connectTimeout(t, TimeUnit.MILLISECONDS).readTimeout(t, TimeUnit.MILLISECONDS).writeTimeout(t, TimeUnit.MILLISECONDS).followRedirects(false).followSslRedirects(false).build();
    }

    public static OkHttpClient client(boolean redirect, long timeout) {
        return redirect ? client(timeout) : noRedirect(timeout);
    }

    /** GET 文本（非 http(s) 地址或失败返回 ""，与上游一致）。 */
    public static String string(String url) {
        if (url == null || !url.startsWith("http")) return "";
        try (Response res = newCall(url).execute()) {
            return res.body() == null ? "" : res.body().string();
        } catch (Exception e) {
            e.printStackTrace();
            return "";
        }
    }

    public static String string(String url, Map<String, String> headers) {
        if (url == null || !url.startsWith("http")) return "";
        try (Response res = newCall(url, headers).execute()) {
            return res.body() == null ? "" : res.body().string();
        } catch (Exception e) {
            e.printStackTrace();
            return "";
        }
    }

    public static Call newCall(String url) {
        return client().newCall(new Request.Builder().url(url).build());
    }

    public static Call newCall(String url, String tag) {
        return client().newCall(new Request.Builder().url(url).tag(tag).build());
    }

    public static Call newCall(OkHttpClient client, String url) {
        return client.newCall(new Request.Builder().url(url).build());
    }

    public static Call newCall(OkHttpClient client, String url, String tag) {
        return client.newCall(new Request.Builder().url(url).tag(tag).build());
    }

    public static Call newCall(String url, Map<String, String> headers) {
        return client().newCall(new Request.Builder().url(url).headers(Headers.of(headers)).build());
    }

    public static Call newCall(String url, Map<String, String> headers, RequestBody body) {
        return client().newCall(new Request.Builder().url(url).headers(Headers.of(headers)).post(body).build());
    }

    public static Call newCall(String url, RequestBody body, String tag) {
        return client().newCall(new Request.Builder().url(url).post(body).tag(tag).build());
    }

    public static Call newCall(OkHttpClient client, String url, RequestBody body) {
        return client.newCall(new Request.Builder().url(url).post(body).build());
    }

    public static void cancel(String tag) {
        cancel(client(), tag);
    }

    public static void cancel(OkHttpClient client, String tag) {
        for (Call call : client.dispatcher().queuedCalls()) if (tag.equals(call.request().tag())) call.cancel();
        for (Call call : client.dispatcher().runningCalls()) if (tag.equals(call.request().tag())) call.cancel();
    }

    public static void cancelAll() {
        cancelAll(client());
    }

    public static void cancelAll(OkHttpClient client) {
        client.dispatcher().cancelAll();
    }

    /** 最简单的内存 CookieJar（够蜘蛛跨请求保持登录态；进程退出即丢）。 */
    /**
     * Cookie 网络拦截器：显式 Cookie 头优先、永不被 jar 覆盖；无显式
     * 头时按域名从 jar 补；响应 Set-Cookie 写回 jar（每跳都处理，
     * 重定向中间跳种的 Cookie 不丢）。
     */
    private static final class CookieInterceptor implements okhttp3.Interceptor {
        private final MemoryCookieJar jar;

        CookieInterceptor(MemoryCookieJar jar) {
            this.jar = jar;
        }

        @Override
        public Response intercept(Chain chain) throws java.io.IOException {
            Request request = chain.request();
            if (request.header("Cookie") == null) {
                List<Cookie> cookies = jar.loadForRequest(request.url());
                if (!cookies.isEmpty()) {
                    StringBuilder header = new StringBuilder();
                    for (Cookie cookie : cookies) {
                        if (header.length() > 0) header.append("; ");
                        header.append(cookie.name()).append('=').append(cookie.value());
                    }
                    request = request.newBuilder().header("Cookie", header.toString()).build();
                }
            }
            Response response = chain.proceed(request);
            List<String> setCookies = response.headers("Set-Cookie");
            if (!setCookies.isEmpty()) {
                List<Cookie> parsed = new ArrayList<>();
                for (String value : setCookies) {
                    Cookie cookie = Cookie.parse(request.url(), value);
                    if (cookie != null) parsed.add(cookie);
                }
                if (!parsed.isEmpty()) jar.saveFromResponse(request.url(), parsed);
            }
            return response;
        }
    }

    private static final class MemoryCookieJar implements CookieJar {

        private final List<Cookie> store = new ArrayList<>();

        private static final int MAX_COOKIES = 512;

        @Override
        public synchronized void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
            for (Cookie cookie : cookies) {
                store.removeIf(old -> old.name().equals(cookie.name())
                        && old.domain().equals(cookie.domain())
                        && old.path().equals(cookie.path()));
                if (cookie.expiresAt() > System.currentTimeMillis()) store.add(cookie);
            }
            long now = System.currentTimeMillis();
            store.removeIf(cookie -> cookie.expiresAt() <= now);
            while (store.size() > MAX_COOKIES) store.remove(0);
        }

        @Override
        public synchronized List<Cookie> loadForRequest(HttpUrl url) {
            long now = System.currentTimeMillis();
            store.removeIf(cookie -> cookie.expiresAt() <= now);
            List<Cookie> result = new ArrayList<>();
            for (Cookie cookie : store) {
                if (cookie.matches(url)) result.add(cookie);
            }
            return result;
        }
    }
}
