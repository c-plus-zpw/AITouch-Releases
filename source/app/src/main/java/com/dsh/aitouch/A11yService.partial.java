package com.dsh.aitouch;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.hardware.HardwareBuffer;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/*
 * PARTIAL TECHNICAL SOURCE / 部分技术源码
 *
 * This is NOT a buildable copy of the production A11yService. The production
 * authorization, pairing/consent, access-list, sensitive-page, admin, audit,
 * cooldown/panic and overlay safety paths are intentionally removed. Calls to
 * omitted gates (allowed(), pointAllowed(), noteOp(), touchPoint()) remain to
 * show where enforcement belongs; their implementations are not published.
 *
 * 这不是正式 A11yService 的可编译副本。会话授权、配对/调用方确认、应用访问名单、
 * 敏感页保护、管理员验证、审计、冷却/急停与悬浮层安全逻辑均已删除。代码中仍保留
 * 对 allowed()、pointAllowed()、noteOp()、touchPoint() 等校验的调用，用来标明安全
 * 检查应有的位置；这些实现不公开。
 */

/** 无障碍服务的技术执行路径节选：读窗口、抓帧、读节点、注入手势。 */
public class A11yService extends AccessibilityService {

    static final String TAG = "AiTouch";
    static volatile A11yService I;

    private volatile String fgPkg = "";
    private volatile List<Nodes.N> lastNodes = new ArrayList<>();
    private volatile String lastNodesApp = "";   // 这棵节点树来自哪个应用
    private volatile long lastDumpAt = 0L;
    private volatile long lastActionAt = 0L;
    private final Random rnd = new Random();

    /* ---------------- 窗口与节点读取 ---------------- */

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        CharSequence p = e.getPackageName();
        if (p == null) return;
        String pkg = p.toString();
        // 自己的悬浮窗/卡片也会发窗口事件，别把自己当成“正在操作的应用”。
        if (pkg.equals(getPackageName())) return;
        boolean changed = !pkg.equals(fgPkg);
        fgPkg = pkg;
        if (changed) {
            // [REMOVED / 已删减] 悬浮层的应用切换刷新不在本技术节选中。
        }
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        I = this;
        // [REMOVED FOR SECURITY — 安全原因删减]
        // 正式构建在这里清理旧授权/配对会话、执行管理员状态检查、注册锁屏监听、
        // 初始化悬浮层与急停接线。上述安全与界面接线代码不公开。
        // The production code resets authorization/pairing session, checks admin state,
        // registers the screen-off receiver, creates overlays and wires the panic stop.
        // All of that security/UI wiring is intentionally omitted from this public copy.

        try {
            if (!Ocr.ready()) {
                Thread ocrInit = new Thread(() -> Ocr.ensure(A11yService.this),
                        "aitouch-ocr-init");
                ocrInit.setDaemon(true);
                ocrInit.start();
            }
        } catch (Throwable ignored) {
        }
        Log.i(TAG, "a11y connected");
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // [REMOVED FOR SECURITY — 安全原因删减] 关机/解绑时的安全状态清理与
        // 配对、悬浮层的拆除代码没有公开。
        // Security-state cleanup, pairing teardown and overlay teardown are omitted.
        I = null;
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        // [REMOVED FOR SECURITY — 安全原因删减] 同上。
        // See the security-state cleanup note above.
        I = null;
        super.onDestroy();
    }

    static boolean ready() {
        return I != null;
    }

    static String foreground() {
        A11yService s = I;
        return s == null ? "" : s.fgPkg;
    }

    private static String windowPackage(AccessibilityWindowInfo w) {
        if (w == null) return "";
        try {
            AccessibilityNodeInfo r = w.getRoot();
            if (r != null && r.getPackageName() != null) return r.getPackageName().toString();
        } catch (Throwable ignored) {
        }
        return "";
    }

    /** 当前真正拿到焦点的窗口；通知栏/系统弹窗等非应用窗口也算，不能跳过。 */
    private static AccessibilityWindowInfo focusedWindow() {
        A11yService s = I;
        if (s == null) return null;
        try {
            List<AccessibilityWindowInfo> ws = s.getWindows();
            if (ws == null) return null;
            for (AccessibilityWindowInfo w : ws) {
                if (w != null && w.isFocused()) return w;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    static AccessibilityWindowInfo currentWindow() {
        AccessibilityWindowInfo w = focusedWindow();
        if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) return null;
        String pkg = windowPackage(w);
        if (pkg.isEmpty() || pkg.equals("com.android.systemui")) return null;
        return w;
    }

    static String topApp() {
        AccessibilityWindowInfo w = currentWindow();
        return w == null ? "" : windowPackage(w);
    }

    static String currentApp() {
        return topApp();
    }

    static Rect currentWindowBounds() {
        AccessibilityWindowInfo w = currentWindow();
        if (w == null) return null;
        try {
            Rect r = new Rect();
            w.getBoundsInScreen(r);
            return r.isEmpty() ? null : r;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 只取当前焦点应用窗口的根节点；焦点不在应用上时返回 null。 */
    AccessibilityNodeInfo appRoot() {
        AccessibilityWindowInfo w = focusedWindow();
        if (w == null || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) return null;
        try {
            AccessibilityNodeInfo r = w.getRoot();
            if (r == null) return null;
            CharSequence p = r.getPackageName();
            if (p == null || "com.android.systemui".contentEquals(p)) return null;
            return r;
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------------- 系统原生截图（API 30+） ---------------- */

    private static final ExecutorService SHOT_EXEC = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "aitouch-shot");
        t.setDaemon(true);
        return t;
    });
    private volatile int lastShotErr;

    static boolean nativeShotAvailable() {
        return Build.VERSION.SDK_INT >= 30 && I != null;
    }

    int lastShotError() {
        return lastShotErr;
    }

    /**
     * 用 AccessibilityService.takeScreenshot() 抓一帧，不需要 MediaProjection
     * 授权。失败返回 null；取图间隔太短（错误 3）时等 350ms 重试一次。
     */
    Bitmap nativeShot(long timeoutMs) {
        if (Build.VERSION.SDK_INT < 30 || I == null) return null;
        Bitmap b = takeShotOnce(timeoutMs);
        if (b == null && lastShotErr == 3) {
            try {
                Thread.sleep(350L);
            } catch (InterruptedException ignored) {
            }
            b = takeShotOnce(timeoutMs);
        }
        return b;
    }

    private Bitmap takeShotOnce(long timeoutMs) {
        if (Build.VERSION.SDK_INT < 30 || I == null) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final Bitmap[] out = {null};
        final int[] fail = {0};
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, SHOT_EXEC, new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult r) {
                    HardwareBuffer hb = null;
                    try {
                        hb = r.getHardwareBuffer();
                        android.graphics.ColorSpace cs = r.getColorSpace();
                        if (cs == null) {
                            cs = android.graphics.ColorSpace.get(
                                    android.graphics.ColorSpace.Named.SRGB);
                        }
                        Bitmap hard = Bitmap.wrapHardwareBuffer(hb, cs);
                        if (hard != null) {
                            out[0] = hard.copy(Bitmap.Config.ARGB_8888, false);
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "native shot convert failed", t);
                    } finally {
                        if (hb != null) {
                            try {
                                hb.close();
                            } catch (Throwable ignored) {
                            }
                        }
                        latch.countDown();
                    }
                }

                @Override
                public void onFailure(int code) {
                    fail[0] = code;
                    latch.countDown();
                }
            });
            if (!latch.await(Math.max(300L, timeoutMs), TimeUnit.MILLISECONDS)) {
                lastShotErr = -2;
                Log.w(TAG, "native shot timeout");
                return null;
            }
        } catch (Throwable t) {
            lastShotErr = -3;
            Log.w(TAG, "native shot failed", t);
            return null;
        }
        lastShotErr = fail[0];
        return out[0];
    }

    /* ---------------- 节点树快照 ---------------- */

    List<Nodes.N> dump() {
        return dump(false);
    }

    /** brief=true：只看当前窗口可见可点的控件，字段也精简。 */
    List<Nodes.N> dump(boolean brief) {
        AccessibilityNodeInfo root = appRoot();
        List<Nodes.N> list = brief ? Nodes.brief(root) : Nodes.collect(root);
        // [REMOVED FOR SECURITY — 安全原因删减]
        // 正式构建在返回节点前会执行敏感页扫描与阻断（包括 OCR 兜底）。
        // 该安全层的实现不公开。
        // The production build scans and blocks sensitive pages (with an OCR fallback)
        // before returning nodes. That security layer is intentionally not published.
        lastNodes = list;
        try {
            CharSequence p = root == null ? null : root.getPackageName();
            lastNodesApp = p == null ? "" : p.toString();
        } catch (Throwable t) {
            lastNodesApp = "";
        }
        lastDumpAt = System.currentTimeMillis();
        return list;
    }

    String lastNodesApp() {
        return lastNodesApp;
    }

    List<Nodes.N> lastNodes() {
        return lastNodes;
    }

    long lastDumpAt() {
        return lastDumpAt;
    }

    Nodes.N find(int id) {
        for (Nodes.N n : lastNodes) if (n.id == id) return n;
        return null;
    }

    /*
     * [REMOVED FOR SECURITY — 安全原因删减]
     * 以下安全实现均未公开：
     * - 会话开关、15 分钟授权/心跳、锁屏与前后台校验（session / allowed / secure flags）
     * - 配对、8 位验证码、点阵授权、调用方确认、悬浮授权卡
     * - 应用白名单/黑名单、敏感页、ADB 防护、冷却/宽松模式
     * - 管理员验证、审计、急停与音量键
     * - 截图前摘除悬浮层、截图后恢复、点击提示点与操作计数
     *
     * The following security implementations are intentionally omitted:
     * session/authorization gates, pairing/verification/dot authorization, caller
     * confirmation, app allow/deny lists, sensitive-page blocking, ADB guard,
     * cooldown/relaxed mode, admin verification, audit, panic stop, screenshot
     * overlay hiding/restore, touch markers and operation counters.
     *
     * The action methods below keep calls to the omitted gates so the technical
     * path is readable; allowed(), pointAllowed(), touchPoint() and noteOp() are
     * not published and this file cannot compile on its own.
     * 下面的动作方法保留了对未公开校验的调用，方便看清技术路径；allowed()、
     * pointAllowed()、touchPoint()、noteOp() 的实现未公开，本文件不能独立编译。
     */

    /* ---------------- 动作注入 ---------------- */

    boolean tap(Nodes.N n, boolean preferAction) {
        if (n == null || !allowed()) return false;
        if (!pointAllowed(n.cx(), n.cy())) return false;
        touchPoint(n.cx(), n.cy());
        try {
            if (preferAction) {
                try {
                    AccessibilityNodeInfo real = Nodes.findByRect(appRoot(), n.b);
                    if (real != null && real.performAction(
                            AccessibilityNodeInfo.ACTION_CLICK)) {
                        return true;
                    }
                } catch (Throwable ignored) {
                }
            }
            int x = n.b.left + (int) (n.b.width() * (0.2 + rnd.nextDouble() * 0.6));
            int y = n.b.top + (int) (n.b.height() * (0.2 + rnd.nextDouble() * 0.6));
            return tapAt(x, y);
        } finally {
            lastActionAt = SystemClock.uptimeMillis();
        }
    }

    boolean tapAt(int x, int y) {
        if (!allowed()) return false;
        if (!pointAllowed(x, y)) return false;
        touchPoint(x, y);
        try {
            Path p = new Path();
            p.moveTo(x, y);
            return dispatch(p, 90 + rnd.nextInt(60));
        } finally {
            lastActionAt = SystemClock.uptimeMillis();
        }
    }

    boolean longPressAt(int x, int y, int ms) {
        if (!allowed()) return false;
        if (!pointAllowed(x, y)) return false;
        touchPoint(x, y);
        try {
            Path p = new Path();
            p.moveTo(x, y);
            return dispatch(p, Math.max(500, Math.min(ms, 3000)));
        } finally {
            lastActionAt = SystemClock.uptimeMillis();
        }
    }

    boolean swipe(int x1, int y1, int x2, int y2, int ms) {
        if (!allowed()) return false;
        if (!pointAllowed(x1, y1) || !pointAllowed(x2, y2)
                || !pointAllowed((x1 + x2) / 2, (y1 + y2) / 2)) return false;
        touchPoint(x1, y1);
        try {
            Path p = new Path();
            p.moveTo(x1, y1);
            p.lineTo(x2, y2);
            return dispatch(p, Math.max(120, Math.min(ms, 4000)));
        } finally {
            lastActionAt = SystemClock.uptimeMillis();
        }
    }

    boolean setText(Nodes.N n, String text) {
        if (n == null || !allowed()) return false;
        try {
            AccessibilityNodeInfo root = appRoot();
            AccessibilityNodeInfo real = Nodes.findByRect(root, n.b);
            if (real == null) {
                AccessibilityNodeInfo focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (focused != null) real = focused;
            }
            if (real == null) return false;
            Bundle b = new Bundle();
            b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
            boolean done = real.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
            if (done) noteOp();
            return done;
        } catch (Throwable t) {
            return false;
        } finally {
            lastActionAt = SystemClock.uptimeMillis();
        }
    }

    boolean scroll(Nodes.N n, boolean forward) {
        if (!allowed()) return false;
        try {
            try {
                AccessibilityNodeInfo root = appRoot();
                AccessibilityNodeInfo real = n != null ? Nodes.findByRect(root, n.b) : null;
                if (real == null) {
                    AccessibilityNodeInfo focused = findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                    real = focused;
                }
                if (real != null && real.performAction(
                        forward ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                                : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)) {
                    return true;
                }
            } catch (Throwable ignored) {
            }
            // 退化成坐标滑动：以当前焦点应用窗口为边界，不按整屏乱滑。
            Rect r = currentWindowBounds();
            if (r == null) return false;
            int cx = r.centerX();
            int top = r.top + Math.max(1, r.height() / 5);
            int bottom = r.bottom - Math.max(1, r.height() / 5);
            if (!allowed()) return false;
            if (!pointAllowed(cx, top) || !pointAllowed(cx, bottom)) return false;
            Path p = new Path();
            if (forward) {
                p.moveTo(cx, bottom);
                p.lineTo(cx, top);
            } else {
                p.moveTo(cx, top);
                p.lineTo(cx, bottom);
            }
            return dispatch(p, 260);
        } finally {
            lastActionAt = SystemClock.uptimeMillis();
        }
    }

    /** 系统键：back / home / recents / notifications。 */
    boolean globalKey(String key) {
        int a;
        if ("home".equals(key)) a = GLOBAL_ACTION_HOME;
        else if ("recents".equals(key)) a = GLOBAL_ACTION_RECENTS;
        else if ("notifications".equals(key)) a = GLOBAL_ACTION_NOTIFICATIONS;
        else a = GLOBAL_ACTION_BACK;
        try {
            boolean ok = performGlobalAction(a);
            if (ok) noteOp();
            return ok;
        } catch (Throwable t) {
            return false;
        } finally {
            lastActionAt = SystemClock.uptimeMillis();
        }
    }

    /* [REMOVED FOR SECURITY — 安全原因删减]
     * launchApp()（应用访问名单校验）、requestConsent()（授权入口）、
     * beginSession()/endSession()/allowed()（会话安全闸门）、onKeyEvent()/panicStop()
     * （音量急停）、敏感页扫描和配对/管理员逻辑不公开。
     * The referenced security methods are not included in this public copy.
     */

    private boolean dispatch(Path path, int durationMs) {
        if (!allowed()) return false;
        final CountDownLatch latch = new CountDownLatch(1);
        final boolean[] ok = {false};
        try {
            GestureDescription.StrokeDescription stroke =
                    new GestureDescription.StrokeDescription(path, 0, durationMs);
            GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
            lastActionAt = SystemClock.uptimeMillis();
            boolean sent = dispatchGesture(gd, new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription g) {
                    ok[0] = true;
                    latch.countDown();
                }

                @Override
                public void onCancelled(GestureDescription g) {
                    latch.countDown();
                }
            }, null);
            if (!sent) return false;
            latch.await(durationMs + 2500L, TimeUnit.MILLISECONDS);
            if (ok[0]) noteOp();
        } catch (Throwable t) {
            Log.w(TAG, "dispatch failed", t);
            return false;
        }
        return ok[0];
    }
}
