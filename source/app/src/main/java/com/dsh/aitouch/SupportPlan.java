package com.dsh.aitouch;

import android.app.Activity;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/** 夜间延迟下载的计划、精确闹钟和权限判断。 */
final class SupportPlan {
    static final int MODE_SUPPORT = 1;
    static final int MODE_FULL = 2;
    static final int NIGHT_START_HOUR = 23;
    static final int NIGHT_END_HOUR = 7;
    static final String ACTION_FIRE = "com.dsh.aitouch.action.SUPPORT_WAKE";
    private static final String PREF = "support_plan";
    private static final String K_AT = "scheduledAt";
    private static final String K_MODE = "scheduledMode";
    private static final String K_PENDING_MODE = "pendingExactMode";
    private static final int REQ = 7311;

    private SupportPlan() {
    }

    static boolean isNight() {
        return isNight(System.currentTimeMillis());
    }

    static boolean isNight(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        int h = c.get(Calendar.HOUR_OF_DAY);
        return h >= NIGHT_START_HOUR || h < NIGHT_END_HOUR;
    }

    static long nextTenAm() {
        return nextTenAm(System.currentTimeMillis());
    }

    static long nextTenAm(long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        Calendar t = (Calendar) c.clone();
        t.set(Calendar.HOUR_OF_DAY, 10);
        t.set(Calendar.MINUTE, 0);
        t.set(Calendar.SECOND, 0);
        t.set(Calendar.MILLISECOND, 0);
        if (t.getTimeInMillis() <= now) t.add(Calendar.DAY_OF_YEAR, 1);
        return t.getTimeInMillis();
    }

    static String format(long at) {
        return new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA).format(new Date(at));
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    static boolean canExact(Context c) {
        if (Build.VERSION.SDK_INT < 31) return true;
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            return am != null && am.canScheduleExactAlarms();
        } catch (Throwable t) {
            return false;
        }
    }

    static Intent exactAlarmSettingsIntent(Context c) {
        Intent i;
        if (Build.VERSION.SDK_INT >= 31) {
            i = new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.parse("package:" + c.getPackageName()));
        } else {
            i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + c.getPackageName()));
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    static Intent batterySettingsIntent(Context c) {
        Intent i = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:" + c.getPackageName()));
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    static boolean ignoringBattery(Context c) {
        try {
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(c.getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private static PendingIntent alarmIntent(Context c, int flags) {
        Intent i = new Intent(c, SupportAlarmReceiver.class);
        i.setAction(ACTION_FIRE);
        return PendingIntent.getBroadcast(c, REQ, i, flags | PendingIntent.FLAG_IMMUTABLE);
    }

    static boolean scheduleExact(Context c, int mode, long at) {
        if (!canExact(c)) return false;
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return false;
            PendingIntent pi = alarmIntent(c, PendingIntent.FLAG_UPDATE_CURRENT);
            Intent show = new Intent(c, SupportActivity.class);
            show.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent showPi = PendingIntent.getActivity(c, 7312, show,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, showPi), pi);
            prefs(c).edit().putLong(K_AT, at).putInt(K_MODE, mode)
                    .remove(K_PENDING_MODE).commit();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static long scheduledAt(Context c) {
        return prefs(c).getLong(K_AT, 0L);
    }

    static int scheduledMode(Context c) {
        return prefs(c).getInt(K_MODE, 0);
    }

    static boolean hasScheduled(Context c) {
        return scheduledAt(c) > 0L && scheduledMode(c) != 0;
    }

    static void clearSchedule(Context c) {
        try {
            AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                PendingIntent pi = alarmIntent(c, PendingIntent.FLAG_NO_CREATE);
                if (pi != null) am.cancel(pi);
            }
        } catch (Throwable ignored) {
        }
        prefs(c).edit().remove(K_AT).remove(K_MODE).commit();
    }

    static void setPendingExact(Context c, int mode) {
        prefs(c).edit().putInt(K_PENDING_MODE, mode).commit();
    }

    static int pendingExactMode(Context c) {
        return prefs(c).getInt(K_PENDING_MODE, 0);
    }

    static void clearPendingExact(Context c) {
        prefs(c).edit().remove(K_PENDING_MODE).commit();
    }

    static boolean openExactPermission(Activity a) {
        try {
            a.startActivity(exactAlarmSettingsIntent(a));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean openBatteryPermission(Activity a) {
        try {
            a.startActivity(batterySettingsIntent(a));
            return true;
        } catch (Throwable t) {
            return false;
        }
    }
}
