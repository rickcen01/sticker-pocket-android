package com.stickerpocket.app;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

final class PocketUpdates {
    private static final int MAX_MANIFEST = 128 * 1024;
    private static final int MAX_APK = 128 * 1024 * 1024;

    static final class Release {
        final String version, sha, notes;
        final long code;
        final URI apk;

        Release(String version, long code, String sha, String notes, URI apk) {
            this.version = version;
            this.code = code;
            this.sha = sha;
            this.notes = notes;
            this.apk = apk;
        }
    }

    static URI address(String value) throws IOException {
        URI uri;
        try { uri = URI.create(value); }
        catch (IllegalArgumentException e) { throw new IOException("请输入有效的 HTTPS 地址。"); }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                || uri.getFragment() != null) throw new IOException("请输入 HTTPS 地址，地址中不能含有账户信息或片段。");
        return uri;
    }

    private static URI resolve(URI base, String value) throws IOException {
        if (value == null || value.trim().isEmpty()) throw new IOException("缺少下载地址。");
        try { return address(base.resolve(value.trim()).toString()); }
        catch (IllegalArgumentException e) { throw new IOException("下载地址无效。"); }
    }

    /** Every redirect, including a CDN hop, is independently constrained to HTTPS. */
    private static HttpURLConnection get(URI url, String accept) throws Exception {
        for (int i = 0; i <= 5; i++) {
            HttpURLConnection connection = (HttpURLConnection) url.toURL().openConnection();
            boolean handOff = false;
            try {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setConnectTimeout(15_000);
                connection.setReadTimeout(30_000);
                connection.setRequestProperty("Accept", accept);
                int status = connection.getResponseCode();
                if (status == 200) {
                    handOff = true;
                    return connection;
                }
                if (status != 301 && status != 302 && status != 303 && status != 307 && status != 308) {
                    throw new IOException("更新服务器返回 HTTP " + status + "，请检查下载地址。");
                }
                url = resolve(url, connection.getHeaderField("Location"));
            } finally {
                if (!handOff) connection.disconnect();
            }
        }
        throw new IOException("更新地址重定向次数过多。");
    }

    static Release check(URI source) throws Exception {
        HttpURLConnection connection = get(source, "application/json");
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(connection, out, MAX_MANIFEST, null);
            return parse(connection.getURL().toURI(), new String(out.toByteArray(), StandardCharsets.UTF_8));
        } finally { connection.disconnect(); }
    }

    static Release parse(URI source, String json) throws Exception {
        JSONObject root = new JSONObject(json);
        JSONObject android = root.getJSONObject("android");
        String version = root.getString("version").trim();
        if (version.isEmpty() || version.length() > 64) throw new IOException("清单中的版本名称无效。");
        String sha = android.getString("sha256").trim().toLowerCase(Locale.ROOT);
        if (!sha.matches("[0-9a-f]{64}")) throw new IOException("清单缺少有效的 SHA-256。");
        long code = 0;
        if (android.has("versionCode")) {
            String raw = String.valueOf(android.get("versionCode"));
            if (!raw.matches("[1-9][0-9]{0,9}")) throw new IOException("清单中的 versionCode 无效。");
            code = Long.parseLong(raw);
            if (code > 2_100_000_000L) throw new IOException("清单中的 versionCode 超出范围。");
        }
        return new Release(version, code, sha, root.optString("notes", ""), resolve(source, android.getString("url")));
    }

    static boolean newer(Release release, PackageInfo installed) throws IOException {
        if (release.code > 0) return release.code > version(installed);
        if (release.version.equals(installed.versionName)) return false;
        String pattern = "[0-9]{1,8}(\\.[0-9]{1,8}){0,3}";
        if (!release.version.matches(pattern) || installed.versionName == null || !installed.versionName.matches(pattern)) {
            throw new IOException("请在更新清单的 android 项中提供 versionCode。");
        }
        String[] next = release.version.split("\\."), current = installed.versionName.split("\\.");
        for (int i = 0; i < Math.max(next.length, current.length); i++) {
            int a = i < next.length ? Integer.parseInt(next[i]) : 0;
            int b = i < current.length ? Integer.parseInt(current[i]) : 0;
            if (a != b) return a > b;
        }
        return false;
    }

    static long version(PackageInfo info) {
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    static File download(Context context, Release release) throws Exception {
        File dir = UpdateProvider.directory(context);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("无法创建更新缓存。");
        long cutoff = System.currentTimeMillis() - 86_400_000L;
        File[] stale = dir.listFiles((d, name) -> name.endsWith(".part") || name.endsWith(".apk"));
        if (stale != null) for (File f : stale) if (f.lastModified() < cutoff) f.delete();
        String id = UUID.randomUUID().toString();
        // PackageManager expects an APK suffix. The private provider rejects this staging filename.
        File part = new File(dir, id + ".pending.apk");
        File ready = new File(dir, id + ".apk");
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            HttpURLConnection connection = get(release.apk, "application/octet-stream, */*");
            try (FileOutputStream out = new FileOutputStream(part)) {
                copy(connection, out, MAX_APK, digest);
                out.getFD().sync();
            } finally { connection.disconnect(); }
            if (!release.sha.equals(hex(digest.digest()))) throw new IOException("APK 的 SHA-256 与清单不一致。");
            verifyArchive(context, part, release);
            if (!part.renameTo(ready)) throw new IOException("无法保存已校验的更新包。");
            return ready;
        } finally { part.delete(); }
    }

    static void verifyArchive(Context context, File apk, Release release) throws Exception {
        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= 28 ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo current = pm.getPackageInfo(context.getPackageName(), flags);
        PackageInfo next = pm.getPackageArchiveInfo(apk.getAbsolutePath(), flags);
        if (next == null) throw new IOException("系统无法解析更新 APK。");
        if (!current.packageName.equals(next.packageName)) throw new IOException("APK 的包名与表情口袋不匹配。");
        if (version(next) <= version(current)) throw new IOException("APK 的版本号必须高于已安装版本。");
        if (!release.version.equals(next.versionName) || (release.code != 0 && release.code != version(next))) {
            throw new IOException("APK 的版本与清单不一致。");
        }
        Set<Signature> installed = certs(current);
        if (installed.isEmpty() || !installed.equals(certs(next))) throw new IOException("APK 签名与当前安装的表情口袋不一致。");
    }

    private static Set<Signature> certs(PackageInfo app) {
        Signature[] signatures = Build.VERSION.SDK_INT >= 28
                ? (app.signingInfo == null ? null : app.signingInfo.getApkContentsSigners()) : app.signatures;
        Set<Signature> set = new HashSet<>();
        if (signatures != null) java.util.Collections.addAll(set, signatures);
        return set;
    }

    private static String hex(byte[] bytes) {
        char[] alphabet = "0123456789abcdef".toCharArray();
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) result.append(alphabet[(b & 255) >>> 4]).append(alphabet[b & 15]);
        return result.toString();
    }

    private static void copy(HttpURLConnection connection, OutputStream out, int max, MessageDigest digest) throws IOException {
        if (connection.getContentLengthLong() > max) throw new IOException("更新文件超过容量限制。");
        byte[] buffer = new byte[32 * 1024];
        int total = 0, n;
        try (InputStream in = connection.getInputStream()) {
            while ((n = in.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("更新已取消。");
                if (n > max - total) throw new IOException("更新文件超过容量限制。");
                out.write(buffer, 0, n);
                if (digest != null) digest.update(buffer, 0, n);
                total += n;
            }
        }
        if (total == 0) throw new IOException("服务器返回了空文件。");
    }
}
