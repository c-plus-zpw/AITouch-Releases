package com.dsh.aitouch;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 应用内更新的核心：清单缓存、版本比较、下载文件校验和 PackageInstaller 入口。
 *
 * 这里不显示界面；UpdateActivity 负责完整更新页，MainActivity 只在首页入口
 * 显示是否有新版本。Android 不允许普通应用静默安装，最后一步仍由系统确认。
 */
final class Updater {
    static final long CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final String PREF = "app_update";
    private static final String K_LAST_CHECK = "lastCheck";
    private static final String K_ETAG = "manifestEtag";
    private static final String K_AVAILABLE_CODE = "availableVersionCode";
    private static final String K_AVAILABLE_NAME = "availableVersionName";
    private static final String DIR = "updates";
    private static final String MANIFEST_CACHE = "manifest.json";
    private static final int MAX_MANIFEST_BYTES = 512 * 1024;
    private static final int MAX_APK_BYTES = 300 * 1024 * 1024;

    private Updater() {
    }

    static final class Info {
        int versionCode;
        String versionName;
        String name;
        String url;
        long size;
        String sha256;
        String notes;
    }

    /** 是否到了自动检查时间；手动检查不看这个。 */
    static boolean autoDue(Context c) {
        long last = prefs(c).getLong(K_LAST_CHECK, 0L);
        long now = System.currentTimeMillis();
        return last <= 0L || now < last || now - last >= CHECK_INTERVAL_MS;
    }

    /** 自动检查结果保存在本机；只有版本号仍大于已安装版本时才展示。 */
    static String availableVersionName(Context c) {
        SharedPreferences p = prefs(c);
        int code = p.getInt(K_AVAILABLE_CODE, 0);
        String name = p.getString(K_AVAILABLE_NAME, "");
        if (name == null || name.isEmpty()) return "";
        if (code <= installedVersionCode(c)) return "";
        return name;
    }

    static void clearAvailable(Context c) {
        prefs(c).edit().remove(K_AVAILABLE_CODE).remove(K_AVAILABLE_NAME).apply();
    }

    private static void saveAvailable(Context c, Info info) {
        prefs(c).edit()
                .putInt(K_AVAILABLE_CODE, info.versionCode)
                .putString(K_AVAILABLE_NAME, info.versionName)
                .apply();
    }

    static void markChecked(Context c) {
        prefs(c).edit().putLong(K_LAST_CHECK, System.currentTimeMillis()).apply();
    }

    /**
     * 立即读取清单（有 ETag 时走 304 缓存）。返回 null 表示已是最新。
     * 失败会抛异常，并保留上次发现的可用版本信息。
     */
    static Info checkNow(Context c) throws Exception {
        markChecked(c);
        JSONObject m = fetchManifestCached(c);
        Info info = parseManifest(c, m);
        if (info == null) clearAvailable(c);
        else saveAvailable(c, info);
        return info;
    }

    static File updateDir(Context c) {
        File f = new File(c.getCacheDir(), DIR);
        if (!f.exists()) f.mkdirs();
        return f;
    }

    static File cacheFile(Context c, Info info) {
        return new File(updateDir(c), "update-" + info.versionCode + ".apk");
    }

    /**
     * 清单缓存：有 ETag 时发送 If-None-Match，304 直接复用本地 JSON。
     * 没有缓存或缓存损坏时自动回退完整请求。
     */
    private static JSONObject fetchManifestCached(Context c) throws Exception {
        File cache = new File(updateDir(c), MANIFEST_CACHE);
        SharedPreferences p = prefs(c);
        String etag = p.getString(K_ETAG, "");
        JSONObject cached = etag.isEmpty() ? null : readCachedJson(cache);
        boolean conditional = !etag.isEmpty() && cached != null;
        HttpURLConnection conn = null;
        try {
            URL u = new URL(Support.MANIFEST_URL);
            conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(20_000);
            conn.setRequestProperty("User-Agent", "AITouch/" + Cfg.VERSION);
            conn.setRequestProperty("Accept", "application/vnd.github.raw");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (conditional) conn.setRequestProperty("If-None-Match", etag);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                if (cached != null) return cached;
                if (conditional) {
                    conn.disconnect();
                    conn = null;
                    return fetchManifestFresh(c, u);
                }
                throw new IOException("HTTP 304 但本地没有可用缓存");
            }
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + code);
            String body = readText(conn.getInputStream(), MAX_MANIFEST_BYTES);
            JSONObject obj = new JSONObject(body);
            String newEtag = conn.getHeaderField("ETag");
            writeCache(cache, body);
            SharedPreferences.Editor e = prefs(c).edit();
            if (newEtag == null || newEtag.isEmpty()) e.remove(K_ETAG);
            else e.putString(K_ETAG, newEtag);
            e.apply();
            return obj;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static JSONObject fetchManifestFresh(Context c, URL u) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        try {
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(20_000);
            conn.setRequestProperty("User-Agent", "AITouch/" + Cfg.VERSION);
            conn.setRequestProperty("Accept", "application/vnd.github.raw");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("Accept-Encoding", "identity");
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + code);
            String body = readText(conn.getInputStream(), MAX_MANIFEST_BYTES);
            JSONObject obj = new JSONObject(body);
            String newEtag = conn.getHeaderField("ETag");
            writeCache(new File(updateDir(c), MANIFEST_CACHE), body);
            SharedPreferences.Editor e = prefs(c).edit();
            if (newEtag == null || newEtag.isEmpty()) e.remove(K_ETAG);
            else e.putString(K_ETAG, newEtag);
            e.apply();
            return obj;
        } finally {
            try {
                conn.disconnect();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Info parseManifest(Context c, JSONObject m) throws Exception {
        if (m == null) throw new IOException("版本清单为空");
        String app = m.optString("app", "");
        if (!c.getPackageName().equals(app)) throw new IOException("版本清单包名不匹配");
        int code = m.optInt("versionCode", -1);
        if (code <= 0) throw new IOException("版本清单缺少版本号");
        int installed = installedVersionCode(c);
        if (installed <= 0) throw new IOException("无法读取当前版本");
        pruneInstalledCaches(c, installed);
        if (code <= installed) return null;
        String versionName = m.optString("versionName", "").trim();
        if (versionName.isEmpty()) versionName = String.valueOf(code);
        JSONObject full = m.optJSONObject("full");
        if (full == null) throw new IOException("版本清单缺少完整包信息");
        String url = full.optString("url", "").trim();
        if (!url.startsWith("https://api.github.com/")) {
            throw new IOException("更新地址不是 GitHub 公共仓库");
        }
        long size = full.optLong("size", -1L);
        if (size <= 0L || size > MAX_APK_BYTES) throw new IOException("更新包大小异常");
        String sha = Support.normalizeSha(full.optString("sha256", ""));
        if (sha == null) throw new IOException("更新包缺少校验值");
        Info info = new Info();
        info.versionCode = code;
        info.versionName = versionName;
        info.name = Support.safeApkName(full.optString("name"));
        info.url = url;
        info.size = size;
        info.sha256 = sha;
        String notes = m.optString("releaseNotes", "").trim();
        if (notes.length() > 700) notes = notes.substring(0, 700).trim();
        info.notes = notes;
        return info;
    }

    /** 已经安装的版本不再需要留在 cache；保留尚未安装的新版本以便复用。 */
    private static void pruneInstalledCaches(Context c, int installed) {
        try {
            File[] files = updateDir(c).listFiles();
            if (files == null) return;
            for (File f : files) {
                String n = f.getName();
                if (!n.startsWith("update-") || !n.endsWith(".apk")) continue;
                int v;
                try {
                    v = Integer.parseInt(n.substring("update-".length(),
                            n.length() - ".apk".length()));
                } catch (Throwable ignored) {
                    continue;
                }
                if (v <= installed) f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    static int installedVersionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return (int) pi.getLongVersionCode();
        } catch (Throwable t) {
            return -1;
        }
    }

    static String installedVersionName(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            if (pi.versionName != null && !pi.versionName.isEmpty()) return pi.versionName;
        } catch (Throwable ignored) {
        }
        return Cfg.VERSION;
    }

    static boolean canInstall(Context c) {
        try {
            return c.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 校验下载好的 APK：长度、SHA-256、包名、versionCode 和签名。
     * 系统安装器仍会再做一次签名与版本检查。
     */
    static boolean verifyApk(Context c, File apk, Info info) throws Exception {
        if (apk == null || !apk.isFile()) throw new IOException("更新包不存在");
        if (apk.length() != info.size) throw new IOException("更新包长度不符");
        if (!Support.sha256(apk).equalsIgnoreCase(info.sha256)) {
            throw new IOException("更新包 SHA-256 不符");
        }
        PackageManager pm = c.getPackageManager();
        PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (archive == null) throw new IOException("无法读取更新包");
        if (!c.getPackageName().equals(archive.packageName)) {
            throw new IOException("更新包不是 AI 触控");
        }
        if ((int) archive.getLongVersionCode() != info.versionCode) {
            throw new IOException("更新包版本与清单不符");
        }
        PackageInfo installed = pm.getPackageInfo(c.getPackageName(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (archive.signingInfo == null || installed.signingInfo == null
                || !signers(archive.signingInfo).equals(signers(installed.signingInfo))) {
            throw new IOException("更新包签名与当前应用不一致");
        }
        return true;
    }

    private static String signers(SigningInfo info) throws Exception {
        Signature[] sigs = info.getApkContentsSigners();
        if (sigs == null || sigs.length == 0) throw new IOException("无法读取签名");
        List<String> out = new ArrayList<>();
        for (Signature sig : sigs) {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sig.toByteArray());
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
            out.add(sb.toString());
        }
        Collections.sort(out);
        return String.join(",", out);
    }

    /** 把已校验的更新包交给 PackageInstaller；系统会再显示确认页。 */
    static void commitInstall(Context c, File apk) throws Exception {
        Context app = c.getApplicationContext();
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(app.getPackageName());
        params.setSize(apk.length());
        int sessionId = installer.createSession(params);
        boolean committed = false;
        try {
            try (PackageInstaller.Session session = installer.openSession(sessionId);
                 InputStream in = new FileInputStream(apk);
                 OutputStream out = session.openWrite("base.apk", 0, apk.length())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
                Intent status = new Intent(app, UpdateInstallReceiver.class);
                status.setAction(UpdateInstallReceiver.ACTION_STATUS);
                PendingIntent pi = PendingIntent.getBroadcast(app, 0, status,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_MUTABLE);
                session.commit(pi.getIntentSender());
                committed = true;
            }
        } finally {
            if (!committed) {
                try {
                    installer.abandonSession(sessionId);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static JSONObject readCachedJson(File f) {
        if (!f.isFile() || f.length() <= 0 || f.length() > MAX_MANIFEST_BYTES) return null;
        try (InputStream in = new FileInputStream(f)) {
            return new JSONObject(readText(in, MAX_MANIFEST_BYTES));
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeCache(File f, String text) {
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(text.getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            }
            if (f.exists()) f.delete();
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (Throwable ignored) {
        }
    }

    private static String readText(InputStream in, int max) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16 * 1024];
        int n;
        int total = 0;
        while ((n = in.read(buf)) >= 0) {
            if (n == 0) continue;
            total += n;
            if (total > max) throw new IOException("文件过大");
            out.write(buf, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }
}
