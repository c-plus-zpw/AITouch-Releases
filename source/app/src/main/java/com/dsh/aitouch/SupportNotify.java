package com.dsh.aitouch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** 安装器下载通知，供前台保活/到点后台下载/完成提醒复用。 */
final class SupportNotify {
    static final String CHANNEL = "aitouch_support_download";
    static final int NID_FOREGROUND = 7201;
    static final int NID_FINAL = 7202;

    private SupportNotify() {
    }

    static void ensureChannel(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL, "安装器下载",
                        NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("支持文件与完整包的下载进度和完成提醒");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent openIntent(Context c) {
        Intent i = new Intent(c, SupportActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(c, 7200, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static Notification progress(Context c, String title, String text, long done, long total,
                                 boolean indeterminate) {
        ensureChannel(c);
        Notification.Builder b = new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_aitouch)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setShowWhen(false)
                .setCategory(Notification.CATEGORY_PROGRESS)
                .setContentIntent(openIntent(c));
        if (indeterminate || total <= 0) {
            b.setProgress(0, 0, true);
        } else {
            int permille = (int) Math.max(0L, Math.min(1000L, done * 1000L / total));
            b.setProgress(1000, permille, false);
        }
        return b.build();
    }

    static Notification finalNotice(Context c, String title, String text) {
        ensureChannel(c);
        return new Notification.Builder(c, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_aitouch)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .setShowWhen(false)
                .setContentIntent(openIntent(c))
                .build();
    }

    static void postFinal(Context c, String title, String text) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NID_FINAL, finalNotice(c, title, text));
        } catch (Throwable ignored) {
        }
    }
}
