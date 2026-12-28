package com.dsh.aitouch;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 完整更新页：主页面入口和自检与设置里的“检查更新”都打开这里。
 *
 * 页面自己显示当前版本、最新版本、更新说明、下载进度、权限提示和错误；
 * 下载校验通过后才交给系统安装器，最终安装确认仍由系统完成。
 */
public final class UpdateActivity extends Activity {
    public static final String EXTRA_AUTO_START = "auto_start";

    private static final int ACCENT = 0xFF2F6BFF;
    private static final int ACCENT_PRESS = 0xFF1F55D6;
    private static final int RED = 0xFFE5484D;

    private boolean darkMode;
    private int BG, CARD, PRESS, INK, SUB, LINE, BTN, GREEN;
    private int pad;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private TextView currentValue;
    private TextView latestValue;
    private TextView sizeValue;
    private TextView statusValue;
    private TextView detailValue;
    private TextView notesValue;
    private LinearLayout notesCard;
    private ProgressBar progressBar;
    private TextView primaryButton;

    private enum State {
        CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, PERMISSION, INSTALLING, ERROR
    }

    private State state = State.CHECKING;
    private boolean checking;
    private boolean downloading;
    private boolean installing;
    private boolean autoStart;
    private boolean autoStarted;
    private String errorMessage = "";
    private Updater.Info info;
    private NetJob job;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        autoStart = getIntent() != null
                && getIntent().getBooleanExtra(EXTRA_AUTO_START, false);
        pad = dp(18);
        applyPalette();
        applySystemBars();
        setContentView(buildPage());
        startCheck();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (state == State.PERMISSION && info != null
                && !checking && !downloading && !installing) {
            if (Updater.canInstall(this)) {
                startDownload();
            }
        }
    }

    @Override
    protected void onDestroy() {
        NetJob j = job;
        if (j != null) j.cancel();
        job = null;
        stopKeepAlive();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (downloading) {
            new AlertDialog.Builder(this,
                    darkMode ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                            : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                    .setTitle("取消下载？")
                    .setMessage("返回会中断正在下载的更新包，下次需要重新下载。")
                    .setPositiveButton("继续下载", null)
                    .setNegativeButton("取消下载并返回", (d, w) -> {
                        cancelDownload();
                        finish();
                    })
                    .show();
            return;
        }
        super.onBackPressed();
    }

    private void startCheck() {
        if (isFinishing() || isDestroyed()) return;
        if (checking || downloading || installing) return;
        checking = true;
        info = null;
        errorMessage = "";
        state = State.CHECKING;
        updateUi();
        Thread th = new Thread(() -> {
            try {
                final Updater.Info found = Updater.checkNow(getApplicationContext());
                ui.post(() -> onCheckDone(found));
            } catch (final Throwable t) {
                ui.post(() -> onCheckFailed(t));
            }
        }, "aitouch-update-page-check");
        th.setDaemon(true);
        th.start();
    }

    private void onCheckDone(Updater.Info found) {
        checking = false;
        if (isFinishing() || isDestroyed()) return;
        info = found;
        if (found == null) {
            state = State.UP_TO_DATE;
            updateUi();
            return;
        }
        state = State.AVAILABLE;
        updateUi();
        if (autoStart && !autoStarted) {
            autoStarted = true;
            beginUpdate();
        }
    }

    private void onCheckFailed(Throwable t) {
        checking = false;
        if (isFinishing() || isDestroyed()) return;
        errorMessage = message(t);
        state = State.ERROR;
        updateUi();
    }

    private void beginUpdate() {
        if (info == null || checking || downloading || installing) return;
        if (!Updater.canInstall(this)) {
            state = State.PERMISSION;
            updateUi();
            openInstallSettings();
            return;
        }
        startDownload();
    }

    private void startDownload() {
        if (info == null || checking || downloading || installing) return;
        if (!Updater.canInstall(this)) {
            state = State.PERMISSION;
            updateUi();
            return;
        }
        downloading = true;
        state = State.DOWNLOADING;
        errorMessage = "";
        updateUi();
        startKeepAlive("正在下载 AI 触控更新");
        final Updater.Info target = info;
        final File apk = Updater.cacheFile(this, target);
        final NetJob j = new NetJob();
        job = j;
        Thread th = new Thread(() -> download(j, target, apk),
                "aitouch-update-page-download");
        th.setDaemon(true);
        th.start();
    }

    private void download(NetJob j, Updater.Info target, File apk) {
        try {
            boolean reused = false;
            if (apk.isFile() && apk.length() == target.size) {
                try {
                    reused = Updater.verifyApk(getApplicationContext(), apk, target);
                } catch (Throwable ignored) {
                    reused = false;
                }
            }
            if (!reused) {
                if (apk.exists() && !apk.delete()) {
                    throw new IOException("无法清理旧缓存");
                }
                ui.post(() -> {
                    if (!j.cancelled.get() && !isFinishing()) {
                        detailValue.setText("正在下载更新（服务端支持时 8 线程）…");
                        progressBar.setIndeterminate(false);
                        progressBar.setProgress(0);
                    }
                });
                Support.downloadToFileFast(target.url, apk, target.size, target.sha256, j);
                if (j.isCancelled()) return;
                ui.post(() -> {
                    if (!j.cancelled.get() && !isFinishing()) {
                        detailValue.setText("正在校验更新包…");
                    }
                });
                if (!Updater.verifyApk(getApplicationContext(), apk, target)) {
                    throw new IOException("更新包校验失败");
                }
            }
            if (j.isCancelled()) return;
            ui.post(() -> onDownloaded(j, target, apk));
        } catch (final Throwable t) {
            if (j.isCancelled()) return;
            ui.post(() -> onDownloadFailed(j, t));
        }
    }

    private void onDownloaded(NetJob j, Updater.Info target, File apk) {
        if (job != j) return;
        job = null;
        downloading = false;
        stopKeepAlive();
        if (isFinishing() || isDestroyed()) return;
        if (!Updater.canInstall(this)) {
            state = State.PERMISSION;
            updateUi();
            openInstallSettings();
            return;
        }
        startInstall(target, apk);
    }

    private void onDownloadFailed(NetJob j, Throwable t) {
        if (job != j) return;
        job = null;
        downloading = false;
        stopKeepAlive();
        if (isFinishing() || isDestroyed()) return;
        errorMessage = message(t);
        state = State.ERROR;
        updateUi();
    }

    private void startInstall(final Updater.Info target, final File apk) {
        if (installing) return;
        if (!Updater.canInstall(this)) {
            state = State.PERMISSION;
            updateUi();
            openInstallSettings();
            return;
        }
        installing = true;
        state = State.INSTALLING;
        errorMessage = "";
        updateUi();
        Thread th = new Thread(() -> {
            try {
                Updater.commitInstall(getApplicationContext(), apk);
                ui.post(() -> onInstallStarted());
            } catch (final Throwable t) {
                ui.post(() -> onInstallFailed(t));
            }
        }, "aitouch-update-page-install");
        th.setDaemon(true);
        th.start();
    }

    private void onInstallStarted() {
        installing = false;
        if (isFinishing() || isDestroyed()) return;
        state = State.AVAILABLE;
        updateUi();
        toast("已打开系统安装器，请按提示确认更新");
    }

    private void onInstallFailed(Throwable t) {
        installing = false;
        if (isFinishing() || isDestroyed()) return;
        errorMessage = message(t);
        state = State.ERROR;
        updateUi();
    }

    private void cancelDownload() {
        NetJob j = job;
        if (j != null) j.cancel();
        job = null;
        downloading = false;
        stopKeepAlive();
        if (isFinishing() || isDestroyed()) return;
        state = State.AVAILABLE;
        updateUi();
        toast("已取消下载");
    }

    private void openInstallSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:" + getPackageName())));
            } catch (Throwable ignored) {
                errorMessage = "无法打开安装权限设置";
                state = State.ERROR;
                updateUi();
            }
        }
    }

    private void onPrimaryClick() {
        if (checking || installing) return;
        switch (state) {
            case DOWNLOADING:
                cancelDownload();
                break;
            case PERMISSION:
                openInstallSettings();
                break;
            case AVAILABLE:
                beginUpdate();
                break;
            case ERROR:
                if (info == null) startCheck();
                else beginUpdate();
                break;
            case UP_TO_DATE:
                startCheck();
                break;
            default:
                break;
        }
    }

    private void updateUi() {
        if (currentValue == null) return;
        currentValue.setText("v" + Updater.installedVersionName(this));
        latestValue.setText(info != null
                ? "v" + info.versionName
                : state == State.CHECKING ? "检查中…"
                : state == State.UP_TO_DATE ? "已是最新" : "—");
        sizeValue.setText(info != null ? Support.formatMb(info.size) : "—");
        notesValue.setText(info != null && info.notes != null ? info.notes : "");
        notesCard.setVisibility(info != null && info.notes != null
                && !info.notes.isEmpty() ? View.VISIBLE : View.GONE);
        statusValue.setTextColor(state == State.UP_TO_DATE ? GREEN
                : state == State.ERROR ? RED : ACCENT);
        switch (state) {
            case CHECKING:
                statusValue.setText("正在检查更新");
                detailValue.setText("正在读取 GitHub 公开版本清单…");
                break;
            case UP_TO_DATE:
                statusValue.setText("已是最新版本");
                detailValue.setText("当前版本 v" + Updater.installedVersionName(this)
                        + " 已是最新。");
                break;
            case AVAILABLE:
                statusValue.setText("发现新版本");
                detailValue.setText("下载并校验成功后会打开系统安装确认页。");
                break;
            case DOWNLOADING:
                statusValue.setText("正在下载更新");
                detailValue.setText("准备下载…");
                break;
            case PERMISSION:
                statusValue.setText("需要安装权限");
                detailValue.setText("系统需要允许“AI 触控”安装未知应用。"
                        + "授权后会自动继续更新。");
                break;
            case INSTALLING:
                statusValue.setText("正在打开系统安装器");
                detailValue.setText("正在把更新包交给系统安装器…");
                break;
            case ERROR:
                statusValue.setText("更新未完成");
                detailValue.setText(errorMessage);
                break;
            default:
                break;
        }
        boolean showProgress = state == State.CHECKING
                || state == State.DOWNLOADING
                || state == State.INSTALLING;
        progressBar.setVisibility(showProgress ? View.VISIBLE : View.GONE);
        if (state == State.CHECKING || state == State.INSTALLING) {
            progressBar.setIndeterminate(true);
        } else if (state == State.DOWNLOADING) {
            progressBar.setIndeterminate(false);
            progressBar.setMax(1000);
            progressBar.setProgress(0);
        }
        primaryButton.setText(primaryLabel());
        boolean enabled = state != State.CHECKING && state != State.INSTALLING;
        primaryButton.setEnabled(enabled);
        primaryButton.setAlpha(enabled ? 1f : 0.45f);
    }

    private String primaryLabel() {
        switch (state) {
            case CHECKING:
                return "正在检查…";
            case UP_TO_DATE:
                return "重新检查";
            case AVAILABLE:
                return "立即更新";
            case DOWNLOADING:
                return "取消下载";
            case PERMISSION:
                return "去允许安装";
            case INSTALLING:
                return "正在打开安装器…";
            case ERROR:
                return info == null ? "重试检查" : "重试下载";
            default:
                return "检查更新";
        }
    }

    private View buildPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars());
                v.setPadding(pad, i.top + dp(6), pad, i.bottom + dp(10));
            } else {
                v.setPadding(pad, insets.getSystemWindowInsetTop() + dp(6),
                        pad, insets.getSystemWindowInsetBottom() + dp(10));
            }
            return insets;
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("‹ 返回");
        back.setTextSize(14);
        back.setTextColor(BTN);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(6), dp(8), dp(10), dp(8));
        back.setOnClickListener(v -> onBackPressed());
        top.addView(back);
        TextView title = new TextView(this);
        title.setText("检查更新");
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(INK);
        title.setPadding(dp(8), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(top, lp(0, 0, 0, dp(8)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(2), 0, dp(8));

        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setBackground(round(CARD, LINE, 20));
        statusCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        statusValue = new TextView(this);
        statusValue.setTextSize(21);
        statusValue.setTypeface(Typeface.DEFAULT_BOLD);
        statusValue.setTextColor(ACCENT);
        statusCard.addView(statusValue);
        detailValue = new TextView(this);
        detailValue.setTextSize(13.5f);
        detailValue.setTextColor(SUB);
        detailValue.setLineSpacing(dp(3), 1f);
        detailValue.setPadding(0, dp(7), 0, 0);
        statusCard.addView(detailValue);
        progressBar = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(1000);
        progressBar.setIndeterminate(true);
        progressBar.setProgressTintList(ColorStateList.valueOf(ACCENT));
        progressBar.setProgressBackgroundTintList(ColorStateList.valueOf(LINE));
        progressBar.setIndeterminateTintList(ColorStateList.valueOf(ACCENT));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(14);
        statusCard.addView(progressBar, plp);
        notesCard = new LinearLayout(this);
        notesCard.setOrientation(LinearLayout.VERTICAL);
        notesCard.setBackground(round(CARD, LINE, 20));
        notesCard.setPadding(dp(18), dp(14), dp(18), dp(14));
        TextView notesTitle = new TextView(this);
        notesTitle.setText("更新说明");
        notesTitle.setTextSize(13);
        notesTitle.setTypeface(Typeface.DEFAULT_BOLD);
        notesTitle.setTextColor(INK);
        notesCard.addView(notesTitle);
        notesValue = new TextView(this);
        notesValue.setTextSize(13.5f);
        notesValue.setTextColor(SUB);
        notesValue.setLineSpacing(dp(3), 1f);
        notesValue.setPadding(0, dp(7), 0, 0);
        notesCard.addView(notesValue);
        content.addView(statusCard, lp(0, dp(4), 0, dp(12)));

        LinearLayout versionCard = new LinearLayout(this);
        versionCard.setOrientation(LinearLayout.VERTICAL);
        versionCard.setBackground(round(CARD, LINE, 20));
        versionCard.setPadding(dp(18), dp(12), dp(18), dp(12));
        TextView versionTitle = new TextView(this);
        versionTitle.setText("版本信息");
        versionTitle.setTextSize(13);
        versionTitle.setTypeface(Typeface.DEFAULT_BOLD);
        versionTitle.setTextColor(INK);
        versionCard.addView(versionTitle);
        currentValue = addInfoRow(versionCard, "当前版本");
        latestValue = addInfoRow(versionCard, "最新版本");
        sizeValue = addInfoRow(versionCard, "安装包大小");
        content.addView(versionCard, lp(0, 0, 0, dp(12)));
        content.addView(notesCard, lp(0, 0, 0, dp(12)));

        TextView footnote = new TextView(this);
        footnote.setText("下载完成后会打开系统安装界面，必须由你点“安装/更新”；"
                + "普通应用不能静默覆盖安装。");
        footnote.setTextSize(12);
        footnote.setTextColor(SUB);
        footnote.setLineSpacing(dp(2), 1f);
        content.addView(footnote, lp(0, dp(2), 0, dp(4)));

        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        primaryButton = new TextView(this);
        primaryButton.setText("检查更新");
        primaryButton.setTextSize(15f);
        primaryButton.setTypeface(Typeface.DEFAULT_BOLD);
        primaryButton.setTextColor(Color.WHITE);
        primaryButton.setGravity(Gravity.CENTER);
        primaryButton.setClickable(true);
        primaryButton.setFocusable(true);
        primaryButton.setPadding(dp(14), dp(14), dp(14), dp(14));
        primaryButton.setBackground(pressBg(ACCENT, ACCENT_PRESS, 0, 14));
        primaryButton.setOnClickListener(v -> onPrimaryClick());
        root.addView(primaryButton, lp(0, dp(10), 0, 0));
        return root;
    }

    private TextView addInfoRow(LinearLayout parent, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, 0);
        TextView k = new TextView(this);
        k.setText(label);
        k.setTextSize(13);
        k.setTextColor(SUB);
        row.addView(k, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = new TextView(this);
        v.setTextSize(14);
        v.setTextColor(INK);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setGravity(Gravity.END);
        row.addView(v);
        parent.addView(row);
        return v;
    }

    private void startKeepAlive(String title) {
        try {
            Intent i = new Intent(this, SupportKeepService.class);
            i.setAction(SupportKeepService.ACTION_START);
            i.putExtra(SupportKeepService.EXTRA_TITLE, title);
            startForegroundService(i);
        } catch (Throwable ignored) {
        }
    }

    private void stopKeepAlive() {
        try {
            stopService(new Intent(this, SupportKeepService.class));
        } catch (Throwable ignored) {
        }
    }

    private final class NetJob implements Support.Transfer {
        final Set<HttpURLConnection> conns = ConcurrentHashMap.newKeySet();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        private volatile long lastProgressAt;
        private volatile boolean lastIndeterminate;

        @Override
        public void onProgress(long done, long total) {
            if (cancelled.get()) return;
            long now = System.currentTimeMillis();
            if (done < total && now - lastProgressAt < 120L) return;
            lastProgressAt = now;
            ui.post(() -> {
                if (cancelled.get() || isFinishing() || isDestroyed()
                        || state != State.DOWNLOADING) return;
                long size = total > 0L ? total : info == null ? 0L : info.size;
                if (size > 0L) {
                    progressBar.setIndeterminate(false);
                    progressBar.setProgress((int) Math.max(0L,
                            Math.min(1000L, done * 1000L / size)));
                    detailValue.setText(Support.formatMb(done) + " / "
                            + Support.formatMb(size));
                }
            });
        }

        @Override
        public boolean isCancelled() {
            return cancelled.get();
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

    private void applyPalette() {
        int mode = Cfg.themeMode(this);
        darkMode = mode == 1 || (mode == 0 && isSystemNight());
        if (darkMode) {
            BG = 0xFF0B0B0C;
            CARD = 0xFF1D1D20;
            PRESS = 0xFF2A2A2E;
            INK = 0xFFFFFFFF;
            SUB = 0xFF8E8E93;
            LINE = 0xFF2E2E33;
            BTN = 0xFFE5E5EA;
            GREEN = 0xFF4FAF7C;
        } else {
            BG = 0xFFF2F2F7;
            CARD = 0xFFFFFFFF;
            PRESS = 0xFFE9E9EE;
            INK = 0xFF1A1D24;
            SUB = 0xFF757D8C;
            LINE = 0xFFEAECF1;
            BTN = 0xFF3A4150;
            GREEN = 0xFF2F8455;
        }
    }

    private boolean isSystemNight() {
        int m = getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK;
        return m == android.content.res.Configuration.UI_MODE_NIGHT_YES;
    }

    private void applySystemBars() {
        try {
            int bar = darkMode ? 0xFF000000 : 0xFFFFFFFF;
            getWindow().setStatusBarColor(bar);
            getWindow().setNavigationBarColor(bar);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = getWindow().getInsetsController();
                if (c != null) {
                    int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(darkMode ? 0 : light, light);
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(
                        darkMode ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
            }
        } catch (Throwable ignored) {
        }
    }

    private GradientDrawable round(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private StateListDrawable pressBg(int normal, int pressed, int stroke, float radius) {
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed}, round(pressed, stroke, radius));
        sl.addState(new int[0], round(normal, stroke, radius));
        return sl;
    }

    private LinearLayout.LayoutParams lp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(l, t, r, b);
        return p;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void toast(String msg) {
        if (isFinishing() || isDestroyed()) return;
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private static String message(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        if (m == null || m.isEmpty()) m = t.getClass().getSimpleName();
        return m;
    }
}
