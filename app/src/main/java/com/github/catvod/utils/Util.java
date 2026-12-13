/**
 * v1.0.15 阶段 5 移植（逐字照搬，仅加本注释头）。来源：TVboxOSC（AGPL-3.0），
 * engine/catvod/src/main/java/com/github/catvod/utils/Util.java。
 * 蜘蛛常用小工具（base64/decode/hex2byte/containOrMatch/substring/getIp）。
 * 许可证：本文件沿用上游 AGPL-3.0；本 App 开源时须保留该许可说明。
 */
package com.github.catvod.utils;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Base64;

import com.github.catvod.Runtime;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Enumeration;
import java.util.Locale;

import okhttp3.OkHttp;

public class Util {

    public static final String OKHTTP = "okhttp/" + OkHttp.VERSION;
    public static final String CHROME = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/151.0.0.0 Safari/537.36";
    public static final int URL_SAFE = Base64.DEFAULT | Base64.URL_SAFE | Base64.NO_WRAP;

    public static String base64(String s) {
        return s == null ? "" : base64(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public static String base64(byte[] bytes) {
        return base64(bytes, Base64.DEFAULT | Base64.NO_WRAP);
    }

    public static String base64(String s, int flags) {
        return s == null ? "" : base64(s.getBytes(java.nio.charset.StandardCharsets.UTF_8), flags);
    }

    public static String base64(byte[] bytes, int flags) {
        return bytes == null ? "" : Base64.encodeToString(bytes, flags);
    }

    public static byte[] decode(String s) {
        return decode(s, Base64.DEFAULT | Base64.NO_WRAP);
    }

    public static byte[] decode(String s, int flags) {
        return s == null || s.isEmpty() ? new byte[0] : Base64.decode(s, flags);
    }

    public static byte[] hex2byte(String s) {
        if (s == null || s.isEmpty()) return new byte[0];
        String hex = s.trim();
        if (hex.length() % 2 != 0) {
            throw new IllegalArgumentException("hex string must have even length: " + hex.length());
        }
        byte[] bytes = new byte[hex.length() / 2];
        for (int i = 0; i < bytes.length; i++) {
            try {
                bytes[i] = Integer.valueOf(hex.substring(i * 2, i * 2 + 2), 16).byteValue();
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("invalid hex at " + (i * 2), e);
            }
        }
        return bytes;
    }

    public static boolean containOrMatch(String text, String regex) {
        if (text == null || regex == null) return false;
        try {
            return text.contains(regex) || text.matches(regex);
        } catch (Exception e) {
            return false;
        }
    }

    public static String substring(String text) {
        return substring(text, 1);
    }

    /** 去掉末尾 num 个字符；num<=0 原样，num>=长度返回空串。 */
    public static String substring(String text, int num) {
        if (text == null || num <= 0) return text;
        if (num >= text.length()) return "";
        return text.substring(0, text.length() - num);
    }

    public static String getIp() {
        try {
            String ip = getHostAddress("wlan");
            if (!ip.isEmpty()) return ip;
            ip = getHostAddress("eth");
            if (!ip.isEmpty()) return ip;
            ip = getWifiAddress();
            if (!ip.isEmpty()) return ip;
            return getHostAddress("");
        } catch (Exception e) {
            return "";
        }
    }

    private static String getWifiAddress() {
        Context ctx = Runtime.context();
        if (ctx == null) return "";
        WifiManager manager = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (manager == null || manager.getConnectionInfo() == null) return "";
        int ip = manager.getConnectionInfo().getIpAddress();
        return ip == 0 ? "" : String.format(Locale.getDefault(), "%d.%d.%d.%d", ip & 0xFF, (ip >> 8) & 0xFF, (ip >> 16) & 0xFF, (ip >> 24) & 0xFF);
    }

    private static String getHostAddress(String keyword) throws SocketException {
        for (Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces(); en.hasMoreElements(); ) {
            NetworkInterface nif = en.nextElement();
            if (!keyword.isEmpty() && !nif.getName().startsWith(keyword)) continue;
            for (Enumeration<InetAddress> addresses = nif.getInetAddresses(); addresses.hasMoreElements(); ) {
                InetAddress addr = addresses.nextElement();
                if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) return addr.getHostAddress();
            }
        }
        return "";
    }
}
