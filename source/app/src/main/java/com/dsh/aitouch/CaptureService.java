package com.dsh.aitouch;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;

import java.nio.ByteBuffer;

/** 屏幕采集（MediaProjection）。一次授权，进程存活期间一直可用。 */
public class CaptureService extends Service {

    static final String TAG = "AiTouch";
    static volatile CaptureService I;
    static final String CH_ID = "aitouch_cap";
    static final int NOTIF_ID = 0x41;

    private MediaProjection projection;
    private VirtualDisplay vd;
    private ImageReader reader;
    private HandlerThread bg;
    private Handler handler;

    private final Object lock = new Object();
    private volatile Bitmap latest;
    private volatile long latestAt;
    private volatile long lastConvertAt;
    private volatile boolean ready;

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        bg = new HandlerThread("cap");
        bg.start();
        handler = new Handler(bg.getLooper());
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        int code = intent.getIntExtra("code", 0);
        Intent data = Build.VERSION.SDK_INT >= 33
                ? intent.getParcelableExtra("data", Intent.class)
                : intent.getParcelableExtra("data");
        if (data == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startFg();
        try {
            MediaProjectionManager mpm =
                    (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) {
                stopSelf();
                return START_NOT_STICKY;
            }
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    teardown();
                    stopSelf();
                }
            }, handler);
            startVirtualDisplay();
            I = this;
        } catch (Throwable t) {
            Log.w(TAG, "capture start failed", t);
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private void startFg() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(
                    CH_ID, "屏幕采集", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH_ID)
                .setContentTitle("AI 触控 · 屏幕采集中")
                .setContentText("外部 AI 可读取当前画面")
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentIntent(pi)
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }

    private void startVirtualDisplay() {
        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Rect r = wm.getMaximumWindowMetrics().getBounds();
            dm.widthPixels = r.width();
            dm.heightPixels = r.height();
        } else {
            wm.getDefaultDisplay().getRealMetrics(dm);
        }
        dm.densityDpi = getResources().getDisplayMetrics().densityDpi;
        int w = Math.max(1, dm.widthPixels);
        int h = Math.max(1, dm.heightPixels);
        reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2);
        reader.setOnImageAvailableListener(r -> {
            Image img = null;
            try {
                img = r.acquireLatestImage();
                if (img == null) return;
                long now = System.currentTimeMillis();
                if (now - lastConvertAt > 90) {
                    lastConvertAt = now;
                    Bitmap b = toBitmap(img, w, h);
                    if (b != null) {
                        synchronized (lock) {
                            latest = b;
                            latestAt = now;
                            ready = true;
                            lock.notifyAll();
                        }
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "frame fail", t);
            } finally {
                if (img != null) {
                    try { img.close(); } catch (Throwable ignored) {}
                }
            }
        }, handler);
        vd = projection.createVirtualDisplay("aitouch", w, h, dm.densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.getSurface(), null, handler);
    }

    private Bitmap toBitmap(Image img, int w, int h) {
        Image.Plane plane = img.getPlanes()[0];
        ByteBuffer buf = plane.getBuffer();
        int pixelStride = plane.getPixelStride();
        int rowStride = plane.getRowStride();
        int rowPadded = (w * pixelStride);
        int padding = rowStride - rowPadded;
        if (padding <= 0) {
            Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            b.copyPixelsFromBuffer(buf);
            return b;
        }
        Bitmap padded = Bitmap.createBitmap(w + padding / pixelStride, h, Bitmap.Config.ARGB_8888);
        padded.copyPixelsFromBuffer(buf);
        Bitmap out = Bitmap.createBitmap(padded, 0, 0, w, h);
        padded.recycle();
        return out;
    }

    /** 抓一帧；失败返回 null。 */
    Bitmap grab(long timeoutMs) {
        if (!ready) {
            synchronized (lock) {
                try { lock.wait(Math.max(50, timeoutMs)); } catch (InterruptedException ignored) {}
            }
        }
        synchronized (lock) {
            return latest;
        }
    }

    static boolean ok() {
        return I != null && I.ready;
    }

    private void teardown() {
        ready = false;
        try { if (vd != null) vd.release(); } catch (Throwable ignored) {}
        vd = null;
        try { if (reader != null) reader.close(); } catch (Throwable ignored) {}
        reader = null;
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) {}
        projection = null;
        I = null;
    }

    @Override
    public void onDestroy() {
        teardown();
        if (bg != null) bg.quitSafely();
        super.onDestroy();
    }
}
