package com.dsh.aitouch;

import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 应用内更新：检查公开仓库清单、下载并校验完整包，再交给系统安装器。
 *
 * Android 不允许普通侧载应用静默覆盖安装；下载和校验可以自动完成，
 * 最后一步必须由用户在系统安装界面确认。管理员验证包不参与更新，
 * 否则会被公开用户包覆盖。
 *
 * [REMOVED FOR SECURITY — 安全原因删减]
 * 正式构建调用 AdminHooks.isAdminBuild() 识别管理员验证包；该安全相关类不在公开源码里。
 * The production build uses AdminHooks.isAdminBuild() to keep the admin-verification
 * package out of the public update channel. AdminHooks is intentionally not published.
 */
final class Updater {
    private static final long CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L;
    private static final String PREF = "app_update";
    private static final String K_LAST_CHECK = "lastCheck";
    private static final String K_ETAG = "manifestEtag";
    private static final String DIR = "updates";
    private static final String MANIFEST_CACHE = "manifest.json";
    private static final int MAX_MANIFEST_BYTES = 512 * 1024;
    private static final int MAX_APK_BYTES = 300 * 1024 * 1024;

    private final MainActivity a;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private volatile boolean fetching;
    private volatile boolean installing;
    private volatile boolean destroyed;
    private volatile NetJob job;

    private AlertDialog promptDialog;
    private AlertDialog progressDialog;
    private AlertDialog permissionDialog;
    private AlertDialog errorDialog;
    private ProgressBar progressBar;
    private TextView progressText;

    private Info pending;
    private File pendingApk;
    private Info pendingPrompt;
    private boolean resumeAfterPermission;

    Updater(MainActivity a) {
        this.a = a;
    }

    private static final class Info {
        int versionCode;
        String versionName;
        String name;
        String url;
        long size;
        String sha256;
        String notes;
    }

    /** 自动检查：每 6 小时最多一次；启动/回到前台时静默执行。 */
    void autoCheck() {
        if (destroyed || AdminHooks.isAdminBuild()) return;
        if (!a.canShowAutomaticUpdate()) return;
        if (fetching || job != null || installing || resumeAfterPermission) return;
        if (uiBusy()) return;
        if (pendingPrompt != null) {
            showPrompt(pendingPrompt);
            return;
        }
        long last = prefs().getLong(K_LAST_CHECK, 0L);
        long now = System.currentTimeMillis();
        if (last > 0L && now >= last && now - last < CHECK_INTERVAL_MS) return;
        startCheck(false);
    }

    /** 设置里的手动检查：始终联网验证；清单使用 ETag 条件请求提高缓存命中率。 */
    void manualCheck() {
        if (destroyed) return;
        if (AdminHooks.isAdminBuild()) {
            a.toast("管理员验证包不参与自动更新；请在安全设置中安装正式用户包");
            return;
        }
        if (fetching || job != null || installing) {
            a.toast("正在检查或下载更新，请稍候");
            return;
        }
        if (resumeAfterPermission) {
            a.toast("请先在系统设置中允许 AI 触控安装未知应用");
            return;
        }
        if (promptDialog != null && promptDialog.isShowing()) {
            a.toast("请先处理当前更新提示");
            return;
        }
        startCheck(true);
    }

    /** 从系统“允许安装未知应用”页面返回后继续上次操作。 */
    void onResume() {
        if (destroyed) return;
        if (resumeAfterPermission) {
            if (!canInstall()) {
                resumeAfterPermission = false;
                if (permissionDialog != null && permissionDialog.isShowing()) {
                    permissionDialog.dismiss();
                }
                a.toast("尚未允许安装未知应用，更新已暂停");
                clearPending();
                return;
            }
            resumeAfterPermission = false;
            if (permissionDialog != null && permissionDialog.isShowing()) {
                permissionDialog.dismiss();
            }
            if (pending != null) {
                if (pendingApk != null && pendingApk.isFile()) {
                    startInstall(pending, pendingApk);
                } else {
                    startDownload(pending);
                }
            }
            return;
        }
        if (pendingPrompt != null && !fetching && job == null && !installing
                && a.canShowAutomaticUpdate()) {
            showPrompt(pendingPrompt);
        }
    }

    void onDestroy() {
        destroyed = true;
        ui.removeCallbacksAndMessages(null);
        NetJob j = job;
        if (j != null) j.cancel();
        stopKeepAlive();
        dismiss(promptDialog);
        dismiss(progressDialog);
        dismiss(permissionDialog);
        dismiss(errorDialog);
        promptDialog = null;
        progressDialog = null;
        permissionDialog = null;
        errorDialog = null;
        progressBar = null;
        progressText = null;
        pending = null;
        pendingApk = null;
        pendingPrompt = null;
    }

    private boolean uiBusy() {
        return (promptDialog != null && promptDialog.isShowing())
                || (progressDialog != null && progressDialog.isShowing())
                || (permissionDialog != null && permissionDialog.isShowing())
                || (errorDialog != null && errorDialog.isShowing());
    }

    private void startCheck(final boolean manual) {
        fetching = true;
        try {
            prefs().edit().putLong(K_LAST_CHECK, System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
        Thread th = new Thread(() -> {
            try {
                JSONObject m = fetchManifestCached();
                final Info info = parseManifest(m);
                ui.post(() -> {
                    fetching = false;
                    if (destroyed) return;
                    if (info == null) {
                        if (manual) a.toast("已是最新版本 v" + Cfg.VERSION);
                        return;
                    }
                    if (manual || a.canShowAutomaticUpdate()) {
                        showPrompt(info);
                    } else {
                        pendingPrompt = info;
                    }
                });
            } catch (final Throwable t) {
                ui.post(() -> {
                    fetching = false;
                    if (!destroyed && manual) {
                        a.toast("检查更新失败：" + message(t));
                    }
                });
            }
        }, "aitouch-update-check");
        th.setDaemon(true);
        th.start();
    }

    /**
     * 清单缓存：有 ETag 时发送 If-None-Match，304 直接复用本地 JSON。
     * GitHub 的 304 不消耗配额，也减少流量；没有缓存或缓存损坏时自动回退完整请求。
     */
    private JSONObject fetchManifestCached() throws Exception {
        File cache = new File(updateDir(), MANIFEST_CACHE);
        String etag = prefs().getString(K_ETAG, "");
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
            // 不走 Cache-Control: no-cache；ETag 条件请求才是这里的缓存命中路径。
            if (conditional) conn.setRequestProperty("If-None-Match", etag);
            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                if (cached != null) return cached;
                if (conditional) {
                    // 服务器返回 304，但本地缓存不可读：退回到无条件请求。
                    conn.disconnect();
                    conn = null;
                    return fetchManifestFresh(u);
                }
                throw new IOException("HTTP 304 但本地没有可用缓存");
            }
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + code);
            String body = readText(conn.getInputStream(), MAX_MANIFEST_BYTES);
            JSONObject obj = new JSONObject(body);
            String newEtag = conn.getHeaderField("ETag");
            writeCache(cache, body);
            SharedPreferences.Editor e = prefs().edit();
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

    private JSONObject fetchManifestFresh(URL u) throws Exception {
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
            writeCache(new File(updateDir(), MANIFEST_CACHE), body);
            SharedPreferences.Editor e = prefs().edit();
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

    private Info parseManifest(JSONObject m) throws Exception {
        if (m == null) throw new IOException("版本清单为空");
        String app = m.optString("app", "");
        if (!a.getPackageName().equals(app)) throw new IOException("版本清单包名不匹配");
        int code = m.optInt("versionCode", -1);
        if (code <= 0) throw new IOException("版本清单缺少版本号");
        int installed = installedVersionCode();
        if (installed <= 0) throw new IOException("无法读取当前版本");
        pruneInstalledCaches(installed);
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
    private void pruneInstalledCaches(int installed) {
        try {
            File[] files = updateDir().listFiles();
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

    private int installedVersionCode() {
        try {
            PackageInfo pi = a.getPackageManager().getPackageInfo(a.getPackageName(), 0);
            return (int) pi.getLongVersionCode();
        } catch (Throwable t) {
            return -1;
        }
    }

    private void showPrompt(Info info) {
        if (destroyed || info == null) return;
        pendingPrompt = null;
        if ((promptDialog != null && promptDialog.isShowing())
                || (progressDialog != null && progressDialog.isShowing())
                || (permissionDialog != null && permissionDialog.isShowing())) return;
        StringBuilder sb = new StringBuilder();
        sb.append("当前版本：v").append(Cfg.VERSION)
                .append("\n新版本：v").append(info.versionName)
                .append("\n更新包大小：").append(Support.formatMb(info.size));
        if (info.notes != null && !info.notes.isEmpty()) {
            sb.append("\n\n").append(info.notes);
        }
        sb.append("\n\n点击“立即更新”后会自动下载并校验；下载完成后打开系统安装界面，")
                .append("由你确认安装。\n\n普通应用不能静默安装，系统可能需要你允许")
                .append("“安装未知应用”，这是 Android 的安全要求。");
        File cached = new File(updateDir(), cacheName(info.versionCode));
        if (cached.isFile() && cached.length() == info.size) {
            sb.append("\n\n已检测到缓存更新包，将先校验并直接复用。");
        }
        AlertDialog d = a.builder()
                .setTitle("发现新版本 v" + info.versionName)
                .setMessage(sb.toString())
                .setPositiveButton("立即更新", (x, w) -> beginUpdate(info))
                .setNegativeButton("稍后", null)
                .create();
        d.setOnDismissListener(x -> {
            if (promptDialog == d) promptDialog = null;
        });
        promptDialog = d;
        d.show();
    }

    private void beginUpdate(Info info) {
        if (destroyed) return;
        pending = info;
        pendingApk = null;
        if (!canInstall()) {
            resumeAfterPermission = true;
            showPermissionDialog(info);
            return;
        }
        startDownload(info);
    }

    private boolean canInstall() {
        try {
            return a.getPackageManager().canRequestPackageInstalls();
        } catch (Throwable t) {
            return false;
        }
    }

    private void showPermissionDialog(Info info) {
        if (destroyed) return;
        if (permissionDialog != null && permissionDialog.isShowing()) return;
        AlertDialog d = a.builder()
                .setTitle("需要安装权限")
                .setMessage("应用内更新需要允许“AI 触控”安装未知来源的应用。\n\n"
                        + "请在接下来的系统页面里允许安装；返回后会自动继续更新。\n"
                        + "这是系统要求的安全授权，普通应用不能静默跳过。")
                .setPositiveButton("去允许", (x, w) -> openInstallSettings())
                .setNegativeButton("取消", (x, w) -> {
                    resumeAfterPermission = false;
                    clearPending();
                })
                .create();
        d.setOnDismissListener(x -> {
            if (permissionDialog == d) permissionDialog = null;
        });
        d.setOnCancelListener(x -> {
            resumeAfterPermission = false;
            clearPending();
        });
        permissionDialog = d;
        d.show();
    }

    private void openInstallSettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + a.getPackageName()));
            a.startActivity(i);
        } catch (Throwable t) {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + a.getPackageName()));
                a.startActivity(i);
            } catch (Throwable ignored) {
                a.toast("无法打开安装权限设置");
                resumeAfterPermission = false;
                clearPending();
            }
        }
    }

    private void clearPending() {
        pending = null;
        pendingApk = null;
        if (permissionDialog != null && permissionDialog.isShowing()) {
            permissionDialog.dismiss();
        }
    }

    private void startDownload(final Info info) {
        if (destroyed || info == null) return;
        if (job != null || installing) return;
        if (!canInstall()) {
            pending = info;
            resumeAfterPermission = true;
            showPermissionDialog(info);
            return;
        }
        final File apk = new File(updateDir(), cacheName(info.versionCode));
        final NetJob j = new NetJob();
        job = j;
        showProgress("正在下载更新 v" + info.versionName,
                "正在检查本地缓存…", true);
        startKeepAlive("正在下载 AI 触控更新");
        Thread th = new Thread(() -> downloadThread(j, info, apk),
                "aitouch-update-download-" + info.versionCode);
        th.setDaemon(true);
        th.start();
    }

    private void downloadThread(final NetJob j, final Info info, final File apk) {
        try {
            boolean reused = false;
            if (apk.isFile() && apk.length() == info.size) {
                try {
                    reused = verifyApk(apk, info);
                } catch (Throwable ignored) {
                    reused = false;
                }
            }
            if (!reused) {
                if (apk.exists() && !apk.delete()) throw new IOException("无法清理旧缓存");
                if (!j.cancelled.get()) {
                    postText("正在下载更新（8 线程）");
                }
                Support.downloadToFileFast(info.url, apk, info.size, info.sha256, j);
                if (j.cancelled.get() || destroyed) return;
                postText("正在校验更新包");
                if (!verifyApk(apk, info)) throw new IOException("更新包校验失败");
            }
            if (j.cancelled.get() || destroyed) return;
            ui.post(() -> onDownloaded(j, info, apk));
        } catch (Throwable t) {
            if (j.cancelled.get() || destroyed) return;
            bestEffortDelete(apk);
            ui.post(() -> onDownloadFailed(j, info, t));
        }
    }

    private final class NetJob implements Support.Transfer {
        final Set<HttpURLConnection> conns = ConcurrentHashMap.newKeySet();
        final AtomicBoolean cancelled = new AtomicBoolean(false);

        @Override
        public void onProgress(long done, long total) {
            postProgress(done, total);
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get() || destroyed;
        }

        @Override
        public void onConnection(HttpURLConnection conn) {
            if (conn == null) return;
            conns.add(conn);
            if (cancelled.get()) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }

        void cancel() {
            cancelled.set(true);
            for (HttpURLConnection c : conns) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
            conns.clear();
        }
    }

    private void postText(String text) {
        ui.post(() -> {
            if (progressText != null && !destroyed) progressText.setText(text);
        });
    }

    private void postProgress(long done, long total) {
        if (destroyed) return;
        ui.post(() -> {
            if (destroyed || progressBar == null || progressText == null) return;
            long totalSize = total > 0L ? total : pending == null ? 0L : pending.size;
            progressText.setText(Support.formatMb(done) + " / " + Support.formatMb(totalSize));
            if (totalSize > 0L) {
                progressBar.setProgress((int) Math.max(0L,
                        Math.min(1000L, done * 1000L / totalSize)));
            }
        });
    }

    private void showProgress(String title, String text, boolean cancellable) {
        if (destroyed) return;
        if (progressDialog != null && progressDialog.isShowing()) return;
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = a.dp(20);
        box.setPadding(pad, a.dp(4), pad, a.dp(4));
        progressText = new TextView(a);
        progressText.setText(text);
        progressText.setTextSize(14f);
        box.addView(progressText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        progressBar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setIndeterminate(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.topMargin = a.dp(12);
        box.addView(progressBar, blp);
        AlertDialog.Builder b = a.builder()
                .setTitle(title)
                .setView(box)
                .setCancelable(false);
        if (cancellable) {
            b.setNegativeButton("取消", (x, w) -> cancelDownload());
        }
        AlertDialog d = b.create();
        d.setOnDismissListener(x -> {
            if (progressDialog == d) {
                progressDialog = null;
                progressBar = null;
                progressText = null;
            }
        });
        progressDialog = d;
        d.show();
    }

    private void cancelDownload() {
        NetJob j = job;
        if (j != null) j.cancel();
        stopKeepAlive();
        if (!destroyed) a.toast("已取消更新");
        job = null;
        pending = null;
        pendingApk = null;
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }
    }

    private void onDownloaded(NetJob j, Info info, File apk) {
        if (destroyed || job != j) return;
        job = null;
        stopKeepAlive();
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }
        pending = info;
        pendingApk = apk;
        if (!canInstall()) {
            resumeAfterPermission = true;
            showPermissionDialog(info);
            return;
        }
        startInstall(info, apk);
    }

    private void onDownloadFailed(NetJob j, Info info, Throwable t) {
        if (destroyed || job != j) return;
        job = null;
        stopKeepAlive();
        if (progressDialog != null && progressDialog.isShowing()) {
            progressDialog.dismiss();
        }
        if (j.cancelled.get()) return;
        showError("更新下载失败", message(t), info);
    }

    private void startInstall(final Info info, final File apk) {
        if (destroyed || info == null || apk == null || !apk.isFile()) return;
        if (installing) return;
        if (!canInstall()) {
            pending = info;
            pendingApk = apk;
            resumeAfterPermission = true;
            showPermissionDialog(info);
            return;
        }
        installing = true;
        showProgress("正在准备安装", "正在把更新包交给系统安装器…", false);
        Thread th = new Thread(() -> {
            try {
                commitInstall(apk);
                ui.post(() -> {
                    installing = false;
                    if (progressDialog != null && progressDialog.isShowing()) {
                        progressDialog.dismiss();
                    }
                    if (!destroyed) {
                        a.toast("已打开系统安装器，请按提示确认更新");
                    }
                    pending = null;
                    pendingApk = null;
                });
            } catch (final Throwable t) {
                ui.post(() -> {
                    installing = false;
                    if (progressDialog != null && progressDialog.isShowing()) {
                        progressDialog.dismiss();
                    }
                    if (!destroyed) showError("无法打开安装器", message(t), info);
                });
            }
        }, "aitouch-update-install");
        th.setDaemon(true);
        th.start();
    }

    private void commitInstall(File apk) throws Exception {
        Context c = a.getApplicationContext();
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(c.getPackageName());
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
                Intent status = new Intent(c, UpdateInstallReceiver.class);
                status.setAction(UpdateInstallReceiver.ACTION_STATUS);
                PendingIntent pi = PendingIntent.getBroadcast(c, 0, status,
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

    private boolean verifyApk(File apk, Info info) throws Exception {
        if (apk == null || !apk.isFile()) throw new IOException("更新包不存在");
        if (apk.length() != info.size) throw new IOException("更新包长度不符");
        if (!Support.sha256(apk).equalsIgnoreCase(info.sha256)) {
            throw new IOException("更新包 SHA-256 不符");
        }
        PackageManager pm = a.getPackageManager();
        PackageInfo archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                PackageManager.GET_SIGNING_CERTIFICATES);
        if (archive == null) throw new IOException("无法读取更新包");
        if (!a.getPackageName().equals(archive.packageName)) {
            throw new IOException("更新包不是 AI 触控");
        }
        if ((int) archive.getLongVersionCode() != info.versionCode) {
            throw new IOException("更新包版本与清单不符");
        }
        PackageInfo installed = pm.getPackageInfo(a.getPackageName(),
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

    private void showError(String title, String text, final Info info) {
        if (destroyed) return;
        if (errorDialog != null && errorDialog.isShowing()) return;
        AlertDialog d = a.builder()
                .setTitle(title)
                .setMessage(text == null || text.isEmpty() ? "请稍后重试" : text)
                .setPositiveButton("重试", (x, w) -> {
                    if (info != null) startDownload(info);
                })
                .setNegativeButton("关闭", null)
                .create();
        d.setOnDismissListener(x -> {
            if (errorDialog == d) errorDialog = null;
        });
        errorDialog = d;
        d.show();
    }

    private File updateDir() {
        File f = new File(a.getCacheDir(), DIR);
        if (!f.exists()) f.mkdirs();
        return f;
    }

    private static String cacheName(int versionCode) {
        return "update-" + versionCode + ".apk";
    }

    private JSONObject readCachedJson(File f) {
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

    private void startKeepAlive(String title) {
        try {
            Intent i = new Intent(a, SupportKeepService.class);
            i.setAction(SupportKeepService.ACTION_START);
            i.putExtra(SupportKeepService.EXTRA_TITLE, title);
            a.startForegroundService(i);
        } catch (Throwable ignored) {
        }
    }

    private void stopKeepAlive() {
        try {
            a.stopService(new Intent(a, SupportKeepService.class));
        } catch (Throwable ignored) {
        }
    }

    private SharedPreferences prefs() {
        return a.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String message(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        if (m == null || m.isEmpty()) m = t.getClass().getSimpleName();
        return m;
    }

    private static void bestEffortDelete(File f) {
        try {
            if (f != null && f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
    }

    private static void dismiss(AlertDialog d) {
        try {
            if (d != null && d.isShowing()) d.dismiss();
        } catch (Throwable ignored) {
        }
    }
}
