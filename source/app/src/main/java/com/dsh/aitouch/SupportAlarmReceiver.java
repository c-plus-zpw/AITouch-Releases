package com.dsh.aitouch;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/** 10:00 精确闹钟到点后启动前台下载服务。 */
public final class SupportAlarmReceiver extends BroadcastReceiver {
    private static final String TAG = "AiTouchAlarm";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        int mode = SupportPlan.scheduledMode(context);
        if (intent.hasExtra("mode")) mode = intent.getIntExtra("mode", mode);
        if (mode != SupportPlan.MODE_FULL) mode = SupportPlan.MODE_SUPPORT;
        SupportPlan.clearSchedule(context);
        Intent svc = new Intent(context, SupportAutoService.class);
        svc.setAction(mode == SupportPlan.MODE_FULL
                ? SupportAutoService.ACTION_FULL : SupportAutoService.ACTION_SUPPORT);
        try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(svc);
            else context.startService(svc);
        } catch (Throwable t) {
            Log.w(TAG, "到点启动后台下载失败", t);
            SupportBg.start(mode);
            SupportBg.error = "系统限制了后台启动，请打开 AI 触控继续";
            SupportBg.phase = SupportBg.PHASE_ERROR;
            SupportBg.running = false;
            SupportNotify.postFinal(context, "到点下载未能启动",
                    "请在通知栏点击本应用，或直接打开 AI 触控继续下载");
        }
    }
}
