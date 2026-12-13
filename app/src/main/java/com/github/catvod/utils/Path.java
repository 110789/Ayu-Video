/**
 * v1.0.57 新增：文件路径宿主类（最小实现，非上游逐字移植）。
 * 上游 Path.java（FongMi CatVodSpider 的 catvod-api，AGPL-3.0）是
 * 蜘蛛用的文件目录 + 读写工具；本 App 以前没有这个类，jar 蜘蛛一调
 * Path.list/move 就报 NoClassDefFoundError（custom_spider.jar 的
 * AList/WebDAV 用它列目录、移文件）。
 * 公开签名逐项对照 catvod-api.jar 的 javap 钉死（目录方法、读写、
 * copy/move/size/list/clear/create/chmod/writeAtomically 等全量在列）。
 * 目录映射取舍（诚实写清）：上游的 root() 是外置存储上的 App 专属
 * 目录，本 App 没有外置存储约定，root()/files() 一律指 filesDir，
 * cache() 指 cacheDir，各子目录（tv/backup/font/so/js/py/jar/epg/
 * thunder/mpv）在其下按名建；jar() 指 filesDir/spider（与本 App
 * 的 jar 缓存目录一致）。Runtime.context() 未初始化（JVM 测试里）
 * 时目录方法抛 IllegalStateException，不返回假路径。
 * 来源参考：TVboxOSC（AGPL-3.0）engine/catvod/.../utils/Path.java
 * 与 FongMi CatVodSpider 的 catvod-api；本文件沿用 AGPL-3.0。
 */
package com.github.catvod.utils;

import android.content.Context;
import android.net.Uri;

import com.github.catvod.Runtime;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public class Path {

    private static Context context() {
        Context ctx = Runtime.context();
        if (ctx == null) throw new IllegalStateException("Runtime context 未初始化（Path 需要 Application Context）");
        return ctx;
    }

    public static boolean exists(String path) {
        return path != null && new File(path).exists();
    }

    public static boolean exists(File file) {
        return file != null && file.exists();
    }

    public static File root() {
        return context().getFilesDir();
    }

    public static File cache() {
        return context().getCacheDir();
    }

    public static File files() {
        return context().getFilesDir();
    }

    public static String rootPath() {
        return root().getAbsolutePath();
    }

    public static File tv() {
        return mkdirs(new File(files(), "tv"));
    }

    public static File backup() {
        return mkdirs(new File(files(), "backup"));
    }

    public static File font() {
        return mkdirs(new File(files(), "font"));
    }

    public static File wall(int index) {
        return mkdirs(new File(wallCache(), String.valueOf(index)));
    }

    public static File wallCache() {
        return mkdirs(new File(cache(), "wall"));
    }

    public static File so() {
        return mkdirs(new File(files(), "so"));
    }

    public static File js() {
        return mkdirs(new File(files(), "js"));
    }

    public static File py() {
        return mkdirs(new File(files(), "py"));
    }

    public static File jar() {
        return mkdirs(new File(files(), "spider"));
    }

    public static File exoCache() {
        return mkdirs(new File(cache(), "exo"));
    }

    public static File mpvCache() {
        return mkdirs(new File(cache(), "mpv"));
    }

    public static File mpv() {
        return mkdirs(new File(files(), "mpv"));
    }

    public static File epg() {
        return mkdirs(new File(files(), "epg"));
    }

    public static File thunder() {
        return mkdirs(new File(files(), "thunder"));
    }

    public static File root(String name) {
        return child(root(), name);
    }

    public static File root(String parent, String name) {
        return child(root(parent), name);
    }

    public static File cache(String name) {
        return child(cache(), name);
    }

    public static File files(String name) {
        return child(files(), name);
    }

    public static File mpv(String name) {
        return child(mpv(), name);
    }

    public static File epg(String name) {
        return child(epg(), name);
    }

    public static File js(String name) {
        return child(js(), name);
    }

    public static File py(String name) {
        return child(py(), name);
    }

    public static File jar(String name) {
        return child(jar(), name);
    }

    public static File thunder(String name) {
        return child(thunder(), name);
    }

    public static File local(String name) {
        return child(files(), name);
    }

    private static File mkdirs(File dir) {
        dir.mkdirs();
        return dir;
    }

    /**
     * 命名子目录必须留在 base 内：name 含 ../ 时以前直接穿出去
     * （root("../../x") 能在 filesDir 外建目录）。规范化后校验
     * 前缀，越界抛 IllegalArgumentException。
     */
    private static File child(File base, String name) {
        if (name == null || name.isEmpty()) return mkdirs(base);
        try {
            File baseCanonical = base.getCanonicalFile();
            File target = new File(baseCanonical, name).getCanonicalFile();
            String basePath = baseCanonical.getPath();
            if (!target.getPath().equals(basePath)
                    && !target.getPath().startsWith(basePath + File.separator)) {
                throw new IllegalArgumentException("Path escapes base directory: " + name);
            }
            return mkdirs(target);
        } catch (IOException e) {
            throw new IllegalArgumentException("Bad path: " + name, e);
        }
    }

    public static String read(File file) {
        try {
            if (file == null || !file.exists()) return "";
            return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return "";
        }
    }

    public static String read(InputStream input) {
        try {
            return readOrThrow(input);
        } catch (Exception e) {
            return "";
        }
    }

    public static String readOrThrow(InputStream input) throws IOException {
        return new String(readToByte(input), StandardCharsets.UTF_8);
    }

    public static InputStream open(Uri uri, String mode) throws IOException {
        return context().getContentResolver().openInputStream(uri);
    }

    public static byte[] readToByte(File file) {
        try {
            if (file == null || !file.exists()) return new byte[0];
            return Files.readAllBytes(file.toPath());
        } catch (Exception e) {
            return new byte[0];
        }
    }

    public static byte[] readToByte(InputStream input) throws IOException {
        if (input == null) throw new IOException("input is null");
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
        return output.toByteArray();
    }

    public static File write(File file, InputStream input) {
        try {
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            try (OutputStream output = new FileOutputStream(file)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            return file;
        } catch (Exception e) {
            return file;
        }
    }

    public static void writeAtomically(File file, InputStream input) throws IOException {
        if (file == null || input == null) throw new IOException("writeAtomically requires file and input");
        // tmp 名带随机后缀：固定 .tmp 时并发写同一文件互相踩。
        File tmp = new File(file.getAbsolutePath() + ".tmp-" + System.nanoTime()
                + "-" + java.util.concurrent.ThreadLocalRandom.current().nextInt(1_000_000));
        if (tmp.getParentFile() != null) tmp.getParentFile().mkdirs();
        try {
            try (OutputStream output = new FileOutputStream(tmp)) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            }
            moveAtomically(tmp, file);
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            throw e;
        }
    }

    private static void moveAtomically(File from, File to) throws IOException {
        try {
            Files.move(from.toPath(), to.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException atomicFailed) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static void writeAtomically(File file, File source) throws IOException {
        try (InputStream input = new FileInputStream(source)) {
            writeAtomically(file, input);
        }
    }

    public static void writeAtomically(File file, Uri uri) throws IOException {
        try (InputStream input = open(uri, "r")) {
            if (input == null) throw new IOException("Cannot open " + uri);
            writeAtomically(file, input);
        }
    }

    public static void writeAtomically(File file, byte[] bytes) throws IOException {
        if (file == null || bytes == null) throw new IOException("writeAtomically requires file and bytes");
        File tmp = new File(file.getAbsolutePath() + ".tmp-" + System.nanoTime()
                + "-" + java.util.concurrent.ThreadLocalRandom.current().nextInt(1_000_000));
        if (tmp.getParentFile() != null) tmp.getParentFile().mkdirs();
        try {
            Files.write(tmp.toPath(), bytes);
            moveAtomically(tmp, file);
        } catch (IOException | RuntimeException e) {
            tmp.delete();
            throw e;
        }
    }

    public static File write(File file, byte[] bytes) {
        if (file == null || bytes == null) return file;
        try {
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            Files.write(file.toPath(), bytes);
        } catch (Exception ignored) {
        }
        return file;
    }

    public static void copy(File source, File target) {
        try {
            if (target.getParentFile() != null) target.getParentFile().mkdirs();
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (Exception ignored) {
        }
    }

    public static void copy(InputStream input, File target) {
        write(target, input);
    }

    public static void move(File source, File target) throws IOException {
        if (target.getParentFile() != null) target.getParentFile().mkdirs();
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (!source.delete()) throw e;
        }
    }

    public static long size(File file) {
        if (file == null || !file.exists()) return 0;
        // 符号链接不跟随：指向目录的链接不递归统计目标。
        if (Files.isSymbolicLink(file.toPath())) return 0;
        if (file.isFile()) return file.length();
        long total = 0;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) total += size(child);
        return total;
    }

    public static long available(File file) {
        try {
            if (file == null) return 0;
            return file.getUsableSpace();
        } catch (Exception e) {
            return 0;
        }
    }

    public static void requireSpace(File file, long bytes) throws IOException {
        if (available(file) < bytes) throw new IOException("Insufficient space: need " + bytes + " bytes");
    }

    public static void sort(File[] files) {
        if (files == null) return;
        Arrays.sort(files, Comparator.nullsLast(
                Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER)));
    }

    public static List<File> list(File dir) {
        List<File> result = new ArrayList<>();
        if (dir == null || !dir.isDirectory()) return result;
        File[] children = dir.listFiles();
        if (children != null) result.addAll(Arrays.asList(children));
        result.sort(Comparator.comparing(File::getName, String.CASE_INSENSITIVE_ORDER));
        return result;
    }

    public static void clear(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        if (Files.isSymbolicLink(dir.toPath())) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) deleteRecursively(child);
    }

    private static void deleteRecursively(File file) {
        // 符号链接只删链接本身，不递归删目标目录里的文件。
        if (Files.isSymbolicLink(file.toPath())) {
            file.delete();
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) for (File child : children) deleteRecursively(child);
        }
        file.delete();
    }

    public static File create(File file) {
        if (file == null) return null;
        try {
            if (file.getParentFile() != null) file.getParentFile().mkdirs();
            if (!file.exists()) file.createNewFile();
        } catch (Exception ignored) {
        }
        return file;
    }

    public static File chmod(File file) {
        if (file == null) return null;
        try {
            Files.setPosixFilePermissions(file.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
        } catch (Exception ignored) {
        }
        return file;
    }
}
