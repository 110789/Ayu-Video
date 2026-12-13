/**
 * v1.0.12 移植（逐字照搬，仅加本注释头）。来源：TVboxOSC（AGPL-3.0），
 * engine/catvod/src/main/java/com/github/catvod/Proxy.java。
 * v1052 part2 P2-28：port 未设（-1）时 getUrl() 不再返回
 * http://127.0.0.1:-1/proxy 这种非法端口地址——直接抛明确异常；
 * App 启动时应用 Proxy.set(LocalProxy.ensureRunning()) 把本机代理的实际端口设进来。
 */
package com.github.catvod;

import com.github.catvod.utils.Util;

public class Proxy {

    private static int port = -1;

    public static void set(int port) {
        Proxy.port = port;
    }

    public static int getPort() {
        return port;
    }

    public static String getUrl(boolean local) {
        // v1052 part2 P2-28：port 未设时抛明确异常，不返回坏地址。
        if (port <= 0) {
            throw new IllegalStateException("本地代理服务未启动（Proxy.set(port) 未调），拿不到可用的 proxy 地址");
        }
        return "http://" + (local ? "127.0.0.1" : Util.getIp()) + ":" + getPort() + "/proxy";
    }
}
