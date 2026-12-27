package com.dsh.aitouch;

import android.app.Notification;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/** 立即下载时拉起的前台保活服务：只维持进程和 CPU，实际网络线程在页面里。 */
public final class SupportKeepService extends Service {
    static final String ACTION_START = "com.dsh.aitouch.action.KEEPALIVE_START";
    static final String ACTION_STOP = "com.dsh.aitouch.action.KEEPALIVE_STOP";
    static final String EXTRA_TITLE = "title";

    private PowerManager.WakeLock wake;

    @Override
    public void onCreate() {
        super.onCreate();
        SupportNotify.ensureChannel(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) {
            finish();
            return START_NOT_STICKY;
        }
        String title = intent == null ? null : intent.getStringExtra(EXTRA_TITLE);
        if (title == null || title.isEmpty()) title = "正在下载（8 线程）";
        Notification n = SupportNotify.progress(this, title,
                "锁屏或切到后台时仍会继续，完成后会通知", 0, 0, true);
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(SupportNotify.NID_FOREGROUND, n,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(SupportNotify.NID_FOREGROUND, n);
            }
        } catch (Throwable t) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            if (wake == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AiTouch:keepalive");
                    wake.setReferenceCounted(false);
                }
            }
            if (wake != null && !wake.isHeld()) wake.acquire(40L * 60L * 1000L);
        } catch (Throwable ignored) {
        }
        return START_NOT_STICKY;
    }

    private void finish() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Throwable ignored) {
        }
        wake = null;
        try {
            stopForeground(STOP_FOREGROUND_REMOVE);
        } catch (Throwable ignored) {
        }
        stopSelf();
    }

    @Override
    public void onDestroy() {
        try {
            if (wake != null && wake.isHeld()) wake.release();
        } catch (Throwable ignored) {
        }
        wake = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
