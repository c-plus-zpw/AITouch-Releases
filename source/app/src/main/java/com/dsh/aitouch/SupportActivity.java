package com.dsh.aitouch;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 安装器/更新器页面：
 *  - 安装器 APK 不内置 OCR 模型；首启可选择并下载中文、英文、数字专用组合
 *  - 显示下载/校验/OCR 准备进度
 *  - 也可直接下载公有仓库中的完整 APK 到系统「下载」目录
 *
 * 这里不提供 AI 操作入口；模型未就绪时 Guard 也会拒绝所有 AI 控制接口。
 *
 * [REMOVED FOR SECURITY — 安全原因删减]
 * Guard（接口安全闸门）的实现没有放在公开源码里。
 * The Guard implementation is intentionally not included in this public source.
 */
public final class SupportActivity extends Activity {

    private static final int SEA_TOP = 0xFF306CFD;
    private static final int SEA_BOTTOM = 0xFF4186EC;
    private static final int REQ_NOTIF = 7313;

    static final String EXTRA_MODEL_ONLY = "model_only";
    static final String EXTRA_ZH = "zh";
    static final String EXTRA_ENGLISH = "english";
    static final String EXTRA_DIGITS = "digits";
    static final String EXTRA_RESULT_SUMMARY = "result_summary";

    private final Handler ui = new Handler(Looper.getMainLooper());

    private boolean standaloneModel;
    private String targetZh;
    private boolean targetEnglish;
    private boolean targetDigits;
    private String previousZh;
    private boolean previousEnglish;
    private boolean previousDigits;
    private boolean modelChosen;

    private ProgressBar bar;
    private TextView status;
    private TextView detail;
    private TextView error;
    private TextView retryBtn;
    private TextView fullBtn;

    private volatile JSONObject manifest;
    private Job current;
    private int nextJobId;
    private String lastMode = "support";
    private boolean fullBtnSwitch;
    private boolean routed;
    private boolean awaitingExactSettings;
    private volatile boolean jobRunning;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        Intent in = getIntent();
        standaloneModel = in != null && in.getBooleanExtra(EXTRA_MODEL_ONLY, false);
        previousZh = Cfg.ocrZhModel(this);
        previousEnglish = Cfg.ocrEnglish(this);
        previousDigits = Cfg.ocrDigits(this);
        String requestedZh = in == null ? null : in.getStringExtra(EXTRA_ZH);
        targetZh = normalizeZh(requestedZh == null ? previousZh : requestedZh);
        targetEnglish = in != null && in.hasExtra(EXTRA_ENGLISH)
                ? in.getBooleanExtra(EXTRA_ENGLISH, previousEnglish) : previousEnglish;
        targetDigits = in != null && in.hasExtra(EXTRA_DIGITS)
                ? in.getBooleanExtra(EXTRA_DIGITS, previousDigits) : previousDigits;
        applySystemBars();
        setContentView(buildView());
        if (standaloneModel) {
            if (targetValid() && targetReady()) {
                Cfg.setOcrSelection(this, targetZh, targetEnglish, targetDigits);
                Ocr.shutdown();
                finishModelResult();
                return;
            }
        } else if (Support.selectionReady(this)) {
            route();
            return;
        }
        if (SupportBg.running) {
            showBackgroundRunning();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
            return;
        }
        startInitialFlow();
    }

    private static String normalizeZh(String zh) {
        if (Support.MODEL_BEST.equals(zh)) return Support.MODEL_BEST;
        if (Cfg.OCR_ZH_NONE.equals(zh)) return Cfg.OCR_ZH_NONE;
        return Support.MODEL_STANDARD;
    }

    private List<String> targetModels() {
        return Support.requiredModels(targetZh, targetEnglish, targetDigits);
    }

    private boolean targetValid() {
        return !Cfg.OCR_ZH_NONE.equals(targetZh) || targetEnglish || targetDigits;
    }

    private boolean targetReady() {
        List<String> models = targetModels();
        return !models.isEmpty() && Support.modelsReady(this, models);
    }

    private void startInitialFlow() {
        if (isFinishing() || isDestroyed()) return;
        if (standaloneModel) {
            if (!targetValid()) {
                toast("至少选择一种本地模型");
                setResult(RESULT_CANCELED);
                finish();
                return;
            }
            if (targetReady()) {
                Cfg.setOcrSelection(this, targetZh, targetEnglish, targetDigits);
                Ocr.shutdown();
                finishModelResult();
                return;
            }
            beginSupport();
            return;
        }
        if (Support.selectionReady(this)) {
            if (modelChosen) Ocr.shutdown();
            route();
            return;
        }
        if (handlePendingExactOnCreate()) return;
        if (SupportPlan.hasScheduled(this)
                && SupportPlan.scheduledAt(this) > System.currentTimeMillis()) {
            showScheduledDialog();
            return;
        }
        if (SupportPlan.hasScheduled(this)) SupportPlan.clearSchedule(this);
        if (!modelChosen) {
            showModelChoice();
            return;
        }
        if (SupportPlan.isNight()) {
            showNightPrompt(SupportPlan.MODE_SUPPORT);
        } else {
            beginSupport();
        }
    }

    private void showModelChoice() {
        if (isFinishing() || isDestroyed()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(10), dp(22), dp(4));

        TextView note = new TextView(this);
        note.setText("只下载本地 OCR 模型，不接入需要 API key 的云端模型。\n"
                + "不提供 API key 的原因：API key 会把屏幕消息发送到第三方接口，"
                + "存在泄露屏幕内容的风险。\n\n"
                + "默认：中文标准 + 英文高精度 + 数字专用。\n"
                + "数字专用复用英文高精度模型，只做数字/运算符的二次识别；"
                + "勾选英文或数字都会用到英文模型。以后可在设置里切换。\n"
                + "多模型同时启用时，按文字框重合、语言类型和置信度取信；"
                + "数字专用不覆盖中英混排文字。");
        note.setTextSize(13);
        note.setTextColor(0xFF222222);
        note.setLineSpacing(dp(3), 1f);
        box.addView(note, marginLp(0, 0, 0, dp(4)));

        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        RadioButton std = new RadioButton(this);
        std.setText("中文标准模型（简体中文，约 18 MB）");
        std.setTextSize(14);
        RadioButton best = new RadioButton(this);
        best.setText("中文高精度模型（约 12 MB）");
        best.setTextSize(14);
        RadioButton none = new RadioButton(this);
        none.setText("不使用中文");
        none.setTextSize(14);
        group.addView(std);
        group.addView(best);
        group.addView(none);
        if (Support.MODEL_BEST.equals(targetZh)) best.setChecked(true);
        else if (Cfg.OCR_ZH_NONE.equals(targetZh)) none.setChecked(true);
        else std.setChecked(true);
        box.addView(group);

        CheckBox en = new CheckBox(this);
        en.setText("英文模型（高精度，约 13 MB）");
        en.setTextSize(14);
        en.setChecked(targetEnglish);
        box.addView(en);
        CheckBox num = new CheckBox(this);
        num.setText("数字专用模型（高精度，复用英文模型）");
        num.setTextSize(14);
        num.setChecked(targetDigits);
        box.addView(num);

        final AlertDialog d = new AlertDialog.Builder(this,
                android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("选择本地 OCR 模型组合")
                .setView(box)
                .setPositiveButton("下载并使用", null)
                .setNegativeButton("退出", (x, w) -> finish())
                .setCancelable(false)
                .create();
        d.setOnShowListener(x -> d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String zh = best.isChecked() ? Support.MODEL_BEST
                    : (none.isChecked() ? Cfg.OCR_ZH_NONE : Support.MODEL_STANDARD);
            boolean useEn = en.isChecked();
            boolean useNum = num.isChecked();
            if (Cfg.OCR_ZH_NONE.equals(zh) && !useEn && !useNum) {
                toast("至少选择一种本地模型");
                return;
            }
            targetZh = zh;
            targetEnglish = useEn;
            targetDigits = useNum;
            modelChosen = true;
            Cfg.setOcrSelection(this, targetZh, targetEnglish, targetDigits);
            d.dismiss();
            startInitialFlow();
        }));
        d.show();
    }

    private void finishModelResult() {
        if (standaloneModel) {
            Cfg.setOcrSelection(this, targetZh, targetEnglish, targetDigits);
        }
        Intent data = new Intent();
        data.putExtra(EXTRA_RESULT_SUMMARY, Cfg.ocrConfigSummary(this));
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIF) startInitialFlow();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (awaitingExactSettings) {
            awaitingExactSettings = false;
            handlePendingExactReturn();
        }
    }

    private void applySystemBars() {
        try {
            getWindow().setStatusBarColor(SEA_TOP);
            getWindow().setNavigationBarColor(SEA_TOP);
            if (Build.VERSION.SDK_INT >= 30) {
                WindowInsetsController c = getWindow().getInsetsController();
                if (c != null) {
                    int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                            | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                    c.setSystemBarsAppearance(0, light);
                }
            } else {
                getWindow().getDecorView().setSystemUiVisibility(0);
            }
        } catch (Throwable ignored) {
        }
    }

    private View buildView() {
        FrameLayout root = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{SEA_TOP, SEA_BOTTOM});
        root.setBackground(bg);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(28), dp(42), dp(28), dp(28));

        FrameLayout iconBox = new FrameLayout(this);
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(0xFFFFFFFF);
        boxBg.setCornerRadius(dp(24));
        iconBox.setBackground(boxBg);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setContentDescription("AI 触控");
        iconBox.addView(icon, new FrameLayout.LayoutParams(dp(74), dp(74), Gravity.CENTER));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(104), dp(104));
        col.addView(iconBox, ilp);

        TextView label = new TextView(this);
        label.setText(standaloneModel ? "下载本地模型" : "安装本地模型");
        label.setTextSize(12);
        label.setLetterSpacing(0.12f);
        label.setTextColor(0xB3FFFFFF);
        label.setGravity(Gravity.CENTER);
        col.addView(label, marginLp(0, dp(22), 0, 0));

        TextView title = new TextView(this);
        title.setText("AI 触控");
        title.setTextSize(28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        col.addView(title, marginLp(0, dp(4), 0, 0));

        status = new TextView(this);
        status.setTextSize(16);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setText("正在获取更新信息…");
        col.addView(status, marginLp(0, dp(26), 0, 0));

        bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setIndeterminate(true);
        bar.setMax(1000);
        bar.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.WHITE));
        bar.setProgressBackgroundTintList(
                android.content.res.ColorStateList.valueOf(0x40FFFFFF));
        col.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10)));

        detail = new TextView(this);
        detail.setTextSize(13);
        detail.setTextColor(0xD9FFFFFF);
        detail.setGravity(Gravity.CENTER);
        detail.setLineSpacing(dp(3), 1f);
        col.addView(detail, marginLp(0, dp(10), 0, 0));

        error = new TextView(this);
        error.setTextSize(13);
        error.setTextColor(0xFFFFD6D2);
        error.setGravity(Gravity.CENTER);
        error.setLineSpacing(dp(3), 1f);
        error.setVisibility(View.GONE);
        col.addView(error, marginLp(0, dp(12), 0, 0));

        retryBtn = makeButton("重试", true);
        retryBtn.setOnClickListener(v -> {
            if ("full".equals(lastMode)) handleFullRequest();
            else handleSupportRequest();
        });
        retryBtn.setVisibility(View.GONE);
        col.addView(retryBtn, buttonLp(dp(14)));

        fullBtn = makeButton("直接下载完整包", false);
        fullBtn.setEnabled(false);
        fullBtn.setAlpha(0.45f);
        if (standaloneModel) fullBtn.setVisibility(View.GONE);
        fullBtn.setOnClickListener(v -> {
            if (fullBtnSwitch) handleSupportRequest();
            else handleFullRequest();
        });
        col.addView(fullBtn, buttonLp(dp(10)));

        TextView note = new TextView(this);
        note.setText("本地 OCR 模型从 GitHub 公共仓库下载（中文标准约 18 MB、中文高精度约 12 MB、"
                + "英文高精度约 13 MB），使用 8 线程分块加速。夜间可自动推迟到 10:00，由系统闹钟唤醒，"
                + "锁屏也会继续下载。数字专用复用英文高精度模型。\n"
                + "本应用只使用本地模型，不提供 API key：API key 会把屏幕消息发送到第三方接口，"
                + "存在泄露屏幕内容的风险。\n不会主动发送屏幕内容或输入内容；GitHub 会收到 IP "
                + "等常规访问信息，详见《隐私政策》。");
        note.setTextSize(12);
        note.setTextColor(0xB3FFFFFF);
        note.setGravity(Gravity.CENTER);
        note.setLineSpacing(dp(3), 1f);
        col.addView(note, marginLp(0, dp(26), 0, 0));

        TextView ver = new TextView(this);
        ver.setText("版本 " + Cfg.VERSION + " · 测试版");
        ver.setTextSize(11.5f);
        ver.setTextColor(0x80FFFFFF);
        ver.setGravity(Gravity.CENTER);
        col.addView(ver, marginLp(0, dp(14), 0, 0));

        scroll.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets i = insets.getInsets(WindowInsets.Type.systemBars());
                top = i.top;
                bottom = i.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            scroll.setPadding(0, top, 0, bottom);
            return insets;
        });
        root.requestApplyInsets();
        return root;
    }

    private void handleSupportRequest() {
        if (isFinishing() || isDestroyed()) return;
        if (standaloneModel) {
            if (targetReady()) {
                finishModelResult();
                return;
            }
        } else if (Support.selectionReady(this)) {
            route();
            return;
        }
        if (SupportBg.running) {
            showBackgroundRunning();
            return;
        }
        if (!standaloneModel && SupportPlan.isNight()) {
            showNightPrompt(SupportPlan.MODE_SUPPORT);
        } else {
            beginSupport();
        }
    }

    private void handleFullRequest() {
        if (isFinishing() || isDestroyed()) return;
        if (manifest == null) {
            toast("正在获取版本信息，请稍候");
            return;
        }
        if (SupportPlan.isNight() && !jobRunning) {
            showNightPrompt(SupportPlan.MODE_FULL);
        } else {
            confirmFull();
        }
    }

    private void showBackgroundRunning() {
        String what = SupportBg.mode == SupportPlan.MODE_FULL ? "完整包" : "支持文件";
        String s = "后台正在下载" + what + "。\n\n"
                + "由系统到点任务启动，完成后会通知。\n可通过通知栏查看进度；关闭本页不会中断下载。";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("后台下载进行中")
                .setMessage(s)
                .setPositiveButton("后台运行", (d, w) -> finish())
                .setCancelable(false)
                .show();
    }

    private boolean handlePendingExactOnCreate() {
        int mode = SupportPlan.pendingExactMode(this);
        if (mode == 0) return false;
        if (SupportPlan.canExact(this)) {
            long at = SupportPlan.nextTenAm();
            if (SupportPlan.scheduleExact(this, mode, at)) {
                SupportPlan.clearPendingExact(this);
                showScheduledDone(mode, at);
                return true;
            }
        }
        SupportPlan.clearPendingExact(this);
        return false;
    }

    private void handlePendingExactReturn() {
        int mode = SupportPlan.pendingExactMode(this);
        if (mode == 0) return;
        if (SupportPlan.canExact(this)) {
            long at = SupportPlan.nextTenAm();
            if (SupportPlan.scheduleExact(this, mode, at)) {
                SupportPlan.clearPendingExact(this);
                showScheduledDone(mode, at);
            } else {
                SupportPlan.clearPendingExact(this);
                toast("无法设置系统闹钟，请稍后重试");
            }
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("未开启精确闹钟")
                .setMessage("系统未允许「闹钟和提醒」，10:00 自动下载暂时不能安排。")
                .setPositiveButton("重新设置", (d, w) -> {
                    awaitingExactSettings = true;
                    if (!SupportPlan.openExactPermission(this)) {
                        awaitingExactSettings = false;
                        SupportPlan.clearPendingExact(this);
                        toast("无法打开系统闹钟设置");
                        if (SupportPlan.isNight()) showNightPrompt(mode);
                        else startImmediateMode(mode);
                    }
                })
                .setNegativeButton("现在下载", (d, w) -> startImmediateMode(mode))
                .setCancelable(false)
                .show();
    }

    private void showNightPrompt(int mode) {
        final long at = SupportPlan.nextTenAm();
        final String what = mode == SupportPlan.MODE_FULL ? "完整包" : "支持文件";
        status.setText("夜间下载较慢");
        detail.setText("可自动推迟到 " + SupportPlan.format(at) + "，锁屏也会继续");
        bar.setIndeterminate(false);
        bar.setProgress(0);
        AlertDialog.Builder b = new AlertDialog.Builder(
                        this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("夜间下载较慢")
                .setMessage("现在是夜间（23:00–07:00），下载" + what + "可能较慢。\n\n"
                        + "是否自动推迟到 " + SupportPlan.format(at) + " 再下载？\n"
                        + "到时会由系统闹钟唤醒，锁屏也会继续下载。")
                .setPositiveButton("10:00 自动下载", (d, w) -> requestSchedule(mode))
                .setNegativeButton("现在下载", (d, w) -> startImmediateMode(mode))
                .setCancelable(false);
        if (mode == SupportPlan.MODE_FULL) b.setNeutralButton("取消", null);
        b.show();
    }

    private void requestSchedule(int mode) {
        if (SupportPlan.canExact(this)) {
            long at = SupportPlan.nextTenAm();
            if (SupportPlan.scheduleExact(this, mode, at)) {
                showScheduledDone(mode, at);
            } else {
                toast("无法设置系统闹钟，请稍后重试");
            }
            return;
        }
        SupportPlan.setPendingExact(this, mode);
        showExactPermissionDialog(mode);
    }

    private void showExactPermissionDialog(int mode) {
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("需要精确闹钟权限")
                .setMessage("为了在 10:00 准时唤醒下载，需要允许 AI 触控使用"
                        + "「闹钟和提醒」。\n\n打开设置后请开启再返回，返回后会自动安排。")
                .setPositiveButton("去设置", (d, w) -> {
                    awaitingExactSettings = true;
                    if (!SupportPlan.openExactPermission(this)) {
                        awaitingExactSettings = false;
                        SupportPlan.clearPendingExact(this);
                        toast("无法打开系统闹钟设置");
                        if (SupportPlan.isNight()) showNightPrompt(mode);
                        else startImmediateMode(mode);
                    }
                })
                .setNegativeButton("现在下载", (d, w) -> startImmediateMode(mode))
                .setCancelable(false)
                .show();
    }

    private void startImmediateMode(int mode) {
        SupportPlan.clearSchedule(this);
        SupportPlan.clearPendingExact(this);
        if (mode == SupportPlan.MODE_FULL) beginFull();
        else beginSupport();
    }

    private void showScheduledDialog() {
        final int mode = SupportPlan.scheduledMode(this);
        final long at = SupportPlan.scheduledAt(this);
        if (mode == 0 || at <= 0L) return;
        final String what = mode == SupportPlan.MODE_FULL ? "完整包" : "支持文件";
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("已安排在 " + SupportPlan.format(at) + " 自动下载")
                .setMessage("系统会在 " + SupportPlan.format(at) + " 唤醒下载" + what + "。\n"
                        + "锁屏也会继续，完成后会通知。\n\n要现在开始下载吗？")
                .setPositiveButton("现在下载", (d, w) -> startImmediateMode(mode))
                .setNegativeButton("继续等待", (d, w) -> finish())
                .setCancelable(false)
                .show();
    }

    private void showScheduledDone(int mode, long at) {
        final String what = mode == SupportPlan.MODE_FULL ? "完整包" : "支持文件";
        final boolean needBattery = !SupportPlan.ignoringBattery(this);
        String msg = "将在 " + SupportPlan.format(at) + " 自动下载" + what + "。\n"
                + "到点会由系统闹钟唤醒，锁屏也会继续。\n\n";
        if (needBattery) {
            msg += "为保证锁屏时不被系统暂停，建议允许忽略电池优化。";
        } else {
            msg += "系统已允许忽略电池优化。";
        }
        AlertDialog.Builder b = new AlertDialog.Builder(
                        this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("已安排 10:00 自动下载")
                .setMessage(msg)
                .setCancelable(false);
        if (needBattery) {
            b.setPositiveButton("去允许后台", (d, w) -> {
                if (!SupportPlan.openBatteryPermission(this)) toast("无法打开电池优化设置");
                finish();
            });
            b.setNegativeButton("完成", (d, w) -> finish());
        } else {
            b.setPositiveButton("完成", (d, w) -> finish());
        }
        b.show();
    }

    private void startKeepAlive(String title) {
        try {
            Intent i = new Intent(this, SupportKeepService.class);
            i.setAction(SupportKeepService.ACTION_START);
            i.putExtra(SupportKeepService.EXTRA_TITLE, title);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
    }

    private void stopKeepAlive() {
        try {
            stopService(new Intent(this, SupportKeepService.class));
        } catch (Throwable ignored) {
        }
    }

    private void beginSupport() {
        if (isFinishing() || isDestroyed()) return;
        if (!standaloneModel) {
            SupportPlan.clearSchedule(this);
            SupportPlan.clearPendingExact(this);
        }
        cancelCurrent();
        manifest = null;
        lastMode = "support";
        fullBtnSwitch = false;
        error.setVisibility(View.GONE);
        retryBtn.setVisibility(View.GONE);
        fullBtn.setText("直接下载完整包");
        fullBtn.setVisibility(standaloneModel ? View.GONE : View.VISIBLE);
        setFullEnabled(false);
        status.setText("正在获取更新信息…");
        detail.setText("正在连接 GitHub 公共仓库");
        bar.setIndeterminate(true);
        bar.setProgress(0);

        final Job j = new Job();
        current = j;
        jobRunning = true;
        startKeepAlive("正在下载本地 OCR 模型（8 线程）");
        Thread th = new Thread(() -> runSupport(j), "support-download");
        th.setDaemon(true);
        th.start();
    }

    private void runSupport(Job j) {
        final String zh = targetZh;
        final boolean useEn = targetEnglish;
        final boolean useNum = targetDigits;
        final List<String> required = Support.requiredModels(zh, useEn, useNum);
        try {
            if (required.isEmpty()) throw new IllegalStateException("没有选择任何本地模型");
            JSONObject m = Support.fetchManifest(j);
            if (j.isCancelled()) return;
            Support.validateManifest(m);
            manifest = m;

            List<String> todo = new ArrayList<>();
            for (String model : required) {
                if (!Support.modelReady(this, model)) todo.add(model);
            }
            final int totalCount = todo.size();
            int doneCount = 0;
            for (String model : todo) {
                final String fm = model;
                final int idx = ++doneCount;
                final JSONObject s = Support.modelEntry(m, fm);
                if (s == null) {
                    throw new IllegalStateException("更新清单里没有" + Support.modelShortLabel(fm)
                            + "，请稍后重试");
                }
                Support.validateModelEntry(s);
                final long total = s.getLong("compressedSize");
                if (!isCurrent(j)) return;
                ui.post(() -> {
                    if (!isCurrent(j)) return;
                    fullBtn.setVisibility(standaloneModel ? View.GONE : View.VISIBLE);
                    setFullEnabled(!standaloneModel);
                    status.setText("正在下载" + Support.modelShortLabel(fm)
                            + "（" + idx + "/" + totalCount + "）");
                    detail.setText(Support.formatMb(0) + " / " + Support.formatMb(total));
                    bar.setIndeterminate(false);
                    bar.setMax(1000);
                    bar.setProgress(0);
                });

                File gz = new File(getCacheDir(), "support-" + j.id + "-" + fm + ".gz");
                try {
                    Support.downloadToFileFast(s.getString("url"), gz, total,
                            s.getString("compressedSha256"), j);
                    if (j.isCancelled()) return;

                    ui.post(() -> {
                        if (!isCurrent(j)) return;
                        status.setText("正在校验并安装" + Support.modelShortLabel(fm)
                                + "（" + idx + "/" + totalCount + "）");
                        bar.setIndeterminate(true);
                        detail.setText("正在解压 " + Support.modelLabel(fm));
                    });
                    Support.installModel(this, fm, gz, s, j);
                } finally {
                    gz.delete();
                }
                if (j.isCancelled()) return;
            }

            ui.post(() -> {
                if (!isCurrent(j)) return;
                status.setText("正在准备本地 OCR 模型");
                bar.setIndeterminate(true);
                detail.setText("请稍候");
            });
            Cfg.setOcrSelection(this, zh, useEn, useNum);
            Ocr.shutdown();
            if (!Ocr.ensure(this)) {
                if (standaloneModel) {
                    Cfg.setOcrSelection(this, previousZh, previousEnglish, previousDigits);
                }
                Ocr.shutdown();
                if (Support.selectionReady(this)) Ocr.ensure(this);
                throw new IllegalStateException("OCR 初始化失败");
            }
            if (j.isCancelled()) return;

            ui.post(() -> {
                if (!isCurrent(j)) return;
                status.setText(standaloneModel ? "模型已安装" : "本地模型已就绪");
                detail.setText(standaloneModel ? "正在返回设置" : "正在进入 AI 触控");
                bar.setIndeterminate(false);
                bar.setProgress(bar.getMax());
                retryBtn.setVisibility(View.GONE);
                fullBtn.setVisibility(View.GONE);
                ui.postDelayed(() -> {
                    if (!isCurrent(j)) return;
                    if (standaloneModel) finishModelResult();
                    else route();
                }, 450L);
            });
        } catch (Throwable t) {
            if (!j.isCancelled()) {
                ui.post(() -> {
                    if (!isCurrent(j)) return;
                    showError(standaloneModel ? "模型下载失败" : "本地模型下载失败", t);
                    lastMode = "support";
                    fullBtnSwitch = false;
                    fullBtn.setText("直接下载完整包");
                    fullBtn.setVisibility(standaloneModel ? View.GONE : View.VISIBLE);
                    setFullEnabled(manifest != null);
                });
            }
        } finally {
            if (isCurrent(j)) {
                jobRunning = false;
                stopKeepAlive();
            }
        }
    }

    private void confirmFull() {
        if (manifest == null) {
            toast("正在获取版本信息，请稍候");
            return;
        }
        JSONObject f = manifest.optJSONObject("full");
        if (f == null) {
            toast("版本清单缺少完整包信息");
            return;
        }
        String size = Support.formatMb(f.optLong("size", 0));
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle("下载完整包")
                .setMessage("将停止下载支持文件，改为下载完整 APK（约 " + size + "）。\n\n"
                        + "完整包会保存到「下载」，下载完成后请在文件管理器中打开安装。")
                .setPositiveButton("下载完整包", (d, w) -> beginFull())
                .setNegativeButton("取消", null)
                .show();
    }

    private void beginFull() {
        if (isFinishing() || isDestroyed()) return;
        SupportPlan.clearSchedule(this);
        SupportPlan.clearPendingExact(this);
        cancelCurrent();
        lastMode = "full";
        fullBtnSwitch = false;
        error.setVisibility(View.GONE);
        retryBtn.setVisibility(View.GONE);
        fullBtn.setText("直接下载完整包");
        fullBtn.setVisibility(View.VISIBLE);
        setFullEnabled(false);
        status.setText(manifest == null ? "正在获取更新信息…" : "正在下载完整包（8 线程）");
        detail.setText(manifest == null ? "正在连接 GitHub 公共仓库" : "准备下载");
        bar.setIndeterminate(true);
        bar.setProgress(0);

        final Job j = new Job();
        current = j;
        jobRunning = true;
        startKeepAlive("正在下载完整包（8 线程）");
        Thread th = new Thread(() -> runFull(j), "full-package-download");
        th.setDaemon(true);
        th.start();
    }

    private void runFull(Job j) {
        File cache = null;
        try {
            JSONObject m = manifest;
            if (m == null) {
                JSONObject fetched = Support.fetchManifest(j);
                if (j.isCancelled()) return;
                Support.validateManifest(fetched);
                manifest = m = fetched;
            }
            JSONObject f = m.getJSONObject("full");
            long size = f.getLong("size");
            String name = Support.safeApkName(f.optString("name"));
            String url = f.getString("url");
            String sha = f.getString("sha256");
            if (!isCurrent(j)) return;
            ui.post(() -> {
                if (!isCurrent(j)) return;
                status.setText("正在下载完整包（8 线程）");
                detail.setText(Support.formatMb(0) + " / " + Support.formatMb(size));
                bar.setIndeterminate(false);
                bar.setMax(1000);
                bar.setProgress(0);
            });

            cache = new File(getCacheDir(), "full-" + j.id + ".apk");
            Support.downloadToFileFast(url, cache, size, sha, j);
            if (j.isCancelled()) return;

            ui.post(() -> {
                if (!isCurrent(j)) return;
                status.setText("正在保存完整包");
                bar.setIndeterminate(true);
                detail.setText("保存到 下载");
            });
            String saved = Support.saveToDownloads(this, cache, name);
            if (j.isCancelled()) return;

            ui.post(() -> {
                if (!isCurrent(j)) return;
                status.setText("完整包已下载");
                detail.setText("已保存到 下载/" + saved
                        + "\n请在文件管理器中打开安装。");
                error.setVisibility(View.GONE);
                retryBtn.setText("重新下载支持文件");
                retryBtn.setVisibility(View.VISIBLE);
                fullBtn.setVisibility(View.GONE);
                lastMode = "support";
                fullBtnSwitch = false;
                bar.setIndeterminate(false);
                bar.setProgress(bar.getMax());
            });
        } catch (Throwable t) {
            if (!j.isCancelled()) {
                ui.post(() -> {
                    if (!isCurrent(j)) return;
                    showError("完整包下载失败", t);
                    lastMode = "full";
                    fullBtnSwitch = true;
                    fullBtn.setText("改为下载支持文件");
                    fullBtn.setVisibility(View.VISIBLE);
                    setFullEnabled(true);
                });
            }
        } finally {
            if (cache != null) cache.delete();
            if (isCurrent(j)) {
                jobRunning = false;
                stopKeepAlive();
            }
        }
    }

    private void showError(String title, Throwable t) {
        status.setText(title);
        detail.setText("");
        String msg = t == null ? "" : String.valueOf(t.getMessage());
        if (msg.isEmpty()) msg = t == null ? "" : t.getClass().getSimpleName();
        error.setText(msg);
        error.setVisibility(View.VISIBLE);
        retryBtn.setText("重试");
        retryBtn.setVisibility(View.VISIBLE);
        bar.setIndeterminate(false);
    }

    private void route() {
        if (routed || isFinishing() || isDestroyed()) return;
        routed = true;
        Intent i;
        if (!Cfg.guideDone(this)) {
            i = new Intent(this, GuideActivity.class);
        } else {
            i = new Intent(this, MainActivity.class);
            if (getIntent().getBooleanExtra("skip_splash", false)) {
                i.putExtra("skip_splash", true);
            }
        }
        startActivity(i);
        finish();
    }

    private void cancelCurrent() {
        if (current != null) {
            current.cancel();
            current = null;
        }
        jobRunning = false;
        stopKeepAlive();
    }

    private boolean isCurrent(Job j) {
        return current == j && !j.isCancelled();
    }

    private void setFullEnabled(boolean on) {
        fullBtn.setEnabled(on);
        fullBtn.setAlpha(on ? 1f : 0.45f);
    }

    private String saveToDownloads(File src, String name) throws Exception {
        ContentResolver r = getContentResolver();
        ContentValues v = new ContentValues();
        v.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        v.put(MediaStore.MediaColumns.MIME_TYPE, "application/vnd.android.package-archive");
        v.put(MediaStore.MediaColumns.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS);
        v.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = r.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
        if (uri == null) throw new IllegalStateException("无法创建下载文件");
        boolean ok = false;
        try {
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = r.openOutputStream(uri)) {
                if (out == null) throw new IllegalStateException("无法写入下载文件");
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
            }
            ContentValues done = new ContentValues();
            done.put(MediaStore.MediaColumns.IS_PENDING, 0);
            r.update(uri, done, null, null);
            ok = true;
        } finally {
            if (!ok) {
                try {
                    r.delete(uri, null, null);
                } catch (Throwable ignored) {
                }
            }
        }
        String saved = name;
        try (Cursor c = r.query(uri, new String[]{MediaStore.MediaColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && !n.isEmpty()) saved = n;
            }
        } catch (Throwable ignored) {
        }
        return saved;
    }

    private final class Job implements Support.Transfer {
        final int id = ++nextJobId;
        volatile boolean cancelled;
        final Set<HttpURLConnection> conns = ConcurrentHashMap.newKeySet();
        long lastUi;
        boolean postedLast;

        @Override
        public synchronized void onProgress(long done, long total) {
            long now = SystemClock.uptimeMillis();
            boolean last = total > 0 && done >= total;
            if (!last && now - lastUi < 90L) return;
            lastUi = now;
            ui.post(() -> {
                if (!isCurrent(this)) return;
                if (total > 0 && lastMode != null) {
                    bar.setIndeterminate(false);
                    bar.setMax(1000);
                    bar.setProgress((int) Math.min(1000L, done * 1000L / total));
                    detail.setText(Support.formatMb(done) + " / " + Support.formatMb(total));
                }
            });
        }

        @Override
        public boolean isCancelled() {
            return cancelled || isFinishing() || isDestroyed()
                    || Thread.currentThread().isInterrupted();
        }

        @Override
        public void onConnection(HttpURLConnection c) {
            if (c == null) return;
            conns.add(c);
            if (cancelled) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }

        void cancel() {
            cancelled = true;
            for (HttpURLConnection c : conns) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    public void onBackPressed() {
        boolean need = standaloneModel ? targetReady() : Support.selectionReady(this);
        if (!need && !routed) {
            new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                    .setTitle(standaloneModel ? "取消下载？" : "退出安装？")
                    .setMessage(standaloneModel
                            ? "模型还没有下载完成，退出会取消本次下载。"
                            : "支持文件还没有安装，退出后下次打开会重新开始下载。")
                    .setPositiveButton("退出", (d, w) -> {
                        cancelCurrent();
                        if (standaloneModel) {
                            setResult(RESULT_CANCELED);
                            finish();
                        } else {
                            finishAffinity();
                        }
                    })
                    .setNegativeButton("继续下载", null)
                    .show();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        cancelCurrent();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private TextView makeButton(String text, boolean solid) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(solid ? SEA_TOP : Color.WHITE);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(14), dp(13), dp(14), dp(13));
        b.setClickable(true);
        b.setFocusable(true);
        StateListDrawable sl = new StateListDrawable();
        sl.addState(new int[]{android.R.attr.state_pressed},
                round(solid ? 0xCCFFFFFF : 0x33FFFFFF,
                        solid ? 0x00FFFFFF : 0x80FFFFFF, 16));
        sl.addState(new int[0],
                round(solid ? 0xFFFFFFFF : 0x1AFFFFFF,
                        solid ? 0x00FFFFFF : 0x66FFFFFF, 16));
        b.setBackground(sl);
        return b;
    }

    private LinearLayout.LayoutParams marginLp(int l, int t, int r, int b) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(l, t, r, b);
        return p;
    }

    private LinearLayout.LayoutParams buttonLp(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
        p.setMargins(0, top, 0, 0);
        return p;
    }

    private GradientDrawable round(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) g.setStroke(dp(1), stroke);
        return g;
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
