package com.dsh.aitouch;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 到点自动下载服务。由 10:00 的 AlarmManager 精确闹钟启动；
 * 以 dataSync 前台服务 + 唤醒锁运行，锁屏/息屏下继续下载。
 */
public final class SupportAutoService extends Service {
    public static final String ACTION_SUPPORT = "com.dsh.aitouch.action.SCHEDULED_SUPPORT";
    public static final String ACTION_FULL = "com.dsh.aitouch.action.SCHEDULED_FULL";

    private volatile Job job;
    private volatile boolean stopping;
    private volatile int mode;
    private volatile PowerManager.WakeLock wake;
    private volatile Thread worker;

    @Override
    public void onCreate() {
        super.onCreate();
        SupportNotify.ensureChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (stopping) return START_NOT_STICKY;
        if (worker != null && worker.isAlive()) return START_REDELIVER_INTENT;
        mode = intent != null && ACTION_FULL.equals(intent.getAction())
                ? SupportPlan.MODE_FULL : SupportPlan.MODE_SUPPORT;
        SupportBg.start(mode);
        String title = mode == SupportPlan.MODE_FULL
                ? "正在下载完整包" : "正在下载本地模型";
        SupportBg.status = "正在获取更新信息";
        SupportBg.detail = "后台任务已由系统闹钟唤醒";
        try {
            Notification n = SupportNotify.progress(this, title, "正在准备（8 线程）", 0, 0, true);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(SupportNotify.NID_FOREGROUND, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(SupportNotify.NID_FOREGROUND, n);
            }
            acquireWake();
        } catch (Throwable t) {
            SupportBg.finish(SupportBg.PHASE_ERROR, "后台下载未能启动", String.valueOf(t.getMessage()));
            stopSelf();
            return START_NOT_STICKY;
        }
        final Job j = new Job();
        job = j;
        worker = new Thread(() -> runJob(j), "aitouch-scheduled-download");
        worker.setDaemon(true);
        worker.start();
        return START_REDELIVER_INTENT;
    }

    private void acquireWake() {
        try {
            PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
            if (pm != null) {
                PowerManager.WakeLock w = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                        "AiTouch:scheduled-download");
                w.setReferenceCounted(false);
                w.acquire(40L * 60L * 1000L);
                wake = w;
            }
        } catch (Throwable ignored) {
        }
    }

    private void releaseWake() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Throwable ignored) {
        }
        wake = null;
    }

    private void setStage(String title, String text, boolean indeterminate) {
        SupportBg.status = title;
        SupportBg.detail = text;
        try {
            Notification n = SupportNotify.progress(this, title, text, 0, 0, indeterminate);
            ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                    .notify(SupportNotify.NID_FOREGROUND, n);
        } catch (Throwable ignored) {
        }
    }

    private void notifyProgress(long done, long total) {
        try {
            String title = mode == SupportPlan.MODE_FULL
                    ? "正在下载完整包（8 线程）" : "正在下载本地模型（8 线程）";
            String text = total > 0
                    ? Support.formatMb(done) + " / " + Support.formatMb(total)
                    : "正在下载（8 线程）";
            Notification n = SupportNotify.progress(this, title, text, done, total, false);
            ((android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE))
                    .notify(SupportNotify.NID_FOREGROUND, n);
        } catch (Throwable ignored) {
        }
    }

    private void runJob(Job j) {
        String finalTitle = "后台下载失败";
        String finalText = "请打开 AI 触控重试";
        boolean success = false;
        File cache = null;
        try {
            if (mode == SupportPlan.MODE_SUPPORT && Support.selectionReady(this)) {
                finalTitle = "本地模型已就绪";
                finalText = "可打开 AI 触控使用";
                success = true;
                SupportBg.finish(SupportBg.PHASE_DONE, finalTitle, finalText);
                return;
            }
            setStage("正在获取更新信息", "正在连接 GitHub 公开仓库", true);
            JSONObject m = Support.fetchManifest(j);
            if (j.isCancelled()) return;
            Support.validateManifest(m);
            if (mode == SupportPlan.MODE_FULL) {
                JSONObject f = m.getJSONObject("full");
                long size = f.getLong("size");
                String name = Support.safeApkName(f.optString("name"));
                cache = new File(getCacheDir(), "scheduled-full-" + System.currentTimeMillis() + ".apk");
                SupportBg.total = size;
                setStage("正在下载完整包（8 线程）", "0.0 MB / " + Support.formatMb(size), false);
                Support.downloadToFileFast(f.getString("url"), cache, size,
                        f.getString("sha256"), j);
                if (j.isCancelled()) return;
                setStage("正在保存完整包", "保存到 下载", true);
                String saved = Support.saveToDownloads(this, cache, name);
                if (j.isCancelled()) return;
                finalTitle = "完整包已下载";
                finalText = "已保存到 下载/" + saved + "，请在文件管理器中打开安装";
                SupportBg.savedName = saved;
                success = true;
            } else {
                List<String> required = Support.requiredModels(Cfg.ocrZhModel(this),
                        Cfg.ocrEnglish(this), Cfg.ocrDigits(this));
                if (required.isEmpty()) {
                    throw new IllegalStateException("没有选择任何本地模型");
                }
                List<String> todo = new ArrayList<>();
                for (String model : required) {
                    if (!Support.modelReady(this, model)) todo.add(model);
                }
                if (todo.isEmpty()) {
                    finalTitle = "本地模型已就绪";
                    finalText = "可打开 AI 触控使用";
                    success = true;
                    SupportBg.finish(SupportBg.PHASE_DONE, finalTitle, finalText);
                    return;
                }
                int done = 0;
                for (String model : todo) {
                    done++;
                    JSONObject s = Support.modelEntry(m, model);
                    if (s == null) {
                        throw new IllegalStateException("更新清单里没有" + Support.modelShortLabel(model));
                    }
                    Support.validateModelEntry(s);
                    long size = s.getLong("compressedSize");
                    cache = new File(getCacheDir(),
                            "scheduled-support-" + System.currentTimeMillis() + "-" + model + ".gz");
                    SupportBg.total = size;
                    setStage("正在下载" + Support.modelShortLabel(model) + "（" + done + "/" + todo.size() + "）",
                            "0.0 MB / " + Support.formatMb(size), false);
                    Support.downloadToFileFast(s.getString("url"), cache, size,
                            s.getString("compressedSha256"), j);
                    if (j.isCancelled()) return;
                    setStage("正在校验并安装" + Support.modelShortLabel(model),
                            "正在解压 " + Support.modelLabel(model), true);
                    Support.installModel(this, model, cache, s, j);
                    if (j.isCancelled()) return;
                    try {
                        cache.delete();
                    } catch (Throwable ignored) {
                    }
                    cache = null;
                }
                setStage("正在准备本地 OCR 模型", "请稍候", true);
                Ocr.shutdown();
                if (!Ocr.ensure(this)) {
                    throw new IllegalStateException("OCR 初始化失败");
                }
                if (j.isCancelled()) return;
                finalTitle = "本地模型已安装";
                finalText = "可打开 AI 触控使用";
                success = true;
            }
        } catch (Throwable t) {
            if (!j.isCancelled()) {
                finalText = errorText(t);
                SupportBg.error = finalText;
                SupportBg.finish(SupportBg.PHASE_ERROR, "后台下载失败", finalText);
            }
        } finally {
            if (cache != null) {
                try {
                    cache.delete();
                } catch (Throwable ignored) {
                }
            }
            j.cancel();
            if (success) {
                SupportBg.finish(SupportBg.PHASE_DONE, finalTitle, finalText);
            } else {
                if (SupportBg.error.isEmpty()) SupportBg.error = "下载被中断";
                SupportBg.finish(SupportBg.PHASE_ERROR, finalTitle, SupportBg.error);
            }
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (Throwable ignored) {
            }
            SupportNotify.postFinal(this, finalTitle, finalText);
            releaseWake();
            stopSelf();
        }
    }

    private static String errorText(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        if (m != null && !m.isEmpty()) return m;
        return t.getClass().getSimpleName();
    }

    @Override
    public void onDestroy() {
        stopping = true;
        Job j = job;
        if (j != null) j.cancel();
        releaseWake();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private final class Job implements Support.Transfer {
        final int id = (int) (System.currentTimeMillis() & 0x7fffffff);
        final Set<HttpURLConnection> conns = ConcurrentHashMap.newKeySet();
        volatile boolean cancelled;
        volatile long lastNotify;

        @Override
        public void onProgress(long done, long total) {
            SupportBg.done = done;
            SupportBg.total = total;
            long now = SystemClock.uptimeMillis();
            if (done < total && now - lastNotify < 250L) return;
            lastNotify = now;
            notifyProgress(done, total);
        }

        @Override
        public boolean isCancelled() {
            return cancelled || stopping;
        }

        @Override
        public void onConnection(HttpURLConnection c) {
            if (c == null) return;
            conns.add(c);
            if (cancelled || stopping) {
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
}
