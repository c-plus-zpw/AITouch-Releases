package com.dsh.aitouch;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 从无障碍节点树里抽取「可点/可滚/可编辑」的控件，并编号。 */
final class Nodes {

    static final class N {
        int id;
        String text = "";
        String cls = "";
        String vid = "";
        boolean clickable;
        boolean scrollable;
        boolean editable;
        boolean checked;
        Rect b = new Rect();

        int cx() { return b.centerX(); }
        int cy() { return b.centerY(); }
    }

    private Nodes() {}

    static List<N> collect(AccessibilityNodeInfo root) {
        List<N> out = new ArrayList<>();
        if (root == null) return out;

        List<AccessibilityNodeInfo> all = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 1200) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isVisibleToUser()) all.add(n);
            int cnt = n.getChildCount();
            for (int i = 0; i < cnt && i < 40; i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }

        int id = 0;
        for (AccessibilityNodeInfo n : all) {
            if (isInteractive(n)) {
                N d = toDto(n, ++id, true);
                if (d != null) out.add(d);
            }
        }
        if (out.isEmpty()) {
            // 没有标准控件（游戏/自绘）时，退回「有文字的位置」
            for (AccessibilityNodeInfo n : all) {
                if (n.getText() != null || n.getContentDescription() != null) {
                    N d = toDto(n, ++id, false);
                    if (d != null) out.add(d);
                    if (out.size() >= 60) break;
                }
            }
        }
        return out;
    }

    /**
     * 精简模式：只取当前窗口里可见、可点的控件；文本只用自己的，不拼子节点长句，
     * 便于一轮观察省 token，也避免「点谁」歧义。
     */
    static List<N> brief(AccessibilityNodeInfo root) {
        List<N> out = new ArrayList<>();
        if (root == null) return out;
        List<AccessibilityNodeInfo> all = new ArrayList<>();
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 1200) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isVisibleToUser()) all.add(n);
            int cnt = n.getChildCount();
            for (int i = 0; i < cnt && i < 40; i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        int id = 0;
        for (AccessibilityNodeInfo n : all) {
            if (!isInteractive(n)) continue;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (r.width() < 8 || r.height() < 8) continue;
            N d = new N();
            d.id = ++id;
            d.b = r;
            String t = join(n.getText(), n.getContentDescription());
            d.text = t.length() > 40 ? t.substring(0, 40) : t;
            d.clickable = n.isClickable();
            d.scrollable = n.isScrollable();
            d.editable = n.isEditable();
            out.add(d);
            if (out.size() >= 40) break;
        }
        return out;
    }

    /** 精简模式的 JSON：只有 id / text / b / c。 */
    static Map<String, Object> toBriefJson(N n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.id);
        m.put("text", n.text);
        m.put("b", new int[]{n.b.left, n.b.top, n.b.right, n.b.bottom});
        m.put("c", new int[]{n.cx(), n.cy()});
        return m;
    }

    static boolean isInteractive(AccessibilityNodeInfo n) {
        if (n.isClickable() || n.isLongClickable() || n.isScrollable() || n.isEditable()) return true;
        String c = String.valueOf(n.getClassName());
        return c.endsWith("SeekBar") || c.endsWith("Switch") || c.endsWith("CompoundButton");
    }

    private static N toDto(AccessibilityNodeInfo n, int id, boolean interactive) {
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.width() < 6 || r.height() < 6) return null;
        N d = new N();
        d.id = id;
        d.b = r;
        d.cls = shortName(String.valueOf(n.getClassName()));
        CharSequence t = n.getText();
        CharSequence cd = n.getContentDescription();
        d.text = join(t, cd);
        if (d.text.isEmpty()) d.text = childLabel(n, 0, 4);
        d.clickable = n.isClickable();
        d.scrollable = n.isScrollable();
        d.editable = n.isEditable();
        d.checked = n.isChecked();
        String vid = n.getViewIdResourceName();
        d.vid = vid == null ? "" : vid;
        if (!interactive && d.text.isEmpty()) return null;
        return d;
    }

    private static String childLabel(AccessibilityNodeInfo n, int depth, int max) {
        if (depth > 2) return "";
        StringBuilder sb = new StringBuilder();
        int cnt = n.getChildCount();
        for (int i = 0; i < cnt && i < max; i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c == null) continue;
            String s = join(c.getText(), c.getContentDescription());
            if (s.isEmpty()) s = childLabel(c, depth + 1, max);
            if (!s.isEmpty()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(s);
            }
            if (sb.length() > 80) break;
        }
        return sb.toString().trim();
    }

    private static String join(CharSequence a, CharSequence b) {
        StringBuilder sb = new StringBuilder();
        if (a != null && a.length() > 0) sb.append(a.toString().trim());
        if (b != null && b.length() > 0) {
            String d = b.toString().trim();
            if (d.length() > 0 && sb.indexOf(d) < 0) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(d);
            }
        }
        return sb.length() > 120 ? sb.substring(0, 120) : sb.toString();
    }

    private static String shortName(String cls) {
        int i = cls.lastIndexOf('.');
        return i >= 0 ? cls.substring(i + 1) : cls;
    }

    /** 在当前界面里按矩形找回真实节点，用于 ACTION_CLICK（比坐标点更稳）。 */
    static AccessibilityNodeInfo findByRect(AccessibilityNodeInfo root, Rect target) {
        if (root == null) return null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 1200) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            if (n.isVisibleToUser() && r.equals(target) && n.isClickable()) return n;
            int cnt = n.getChildCount();
            for (int i = 0; i < cnt && i < 40; i++) {
                AccessibilityNodeInfo c = n.getChild(i);
                if (c != null) q.add(c);
            }
        }
        return null;
    }

    static Map<String, Object> toJson(N n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", n.id);
        m.put("text", n.text);
        if (!n.cls.isEmpty()) m.put("cls", n.cls);
        if (!n.vid.isEmpty()) m.put("vid", n.vid);
        if (n.clickable) m.put("clickable", true);
        if (n.scrollable) m.put("scrollable", true);
        if (n.editable) m.put("editable", true);
        if (n.checked) m.put("checked", true);
        m.put("b", new int[]{n.b.left, n.b.top, n.b.right, n.b.bottom});
        m.put("c", new int[]{(n.b.left + n.b.right) / 2, (n.b.top + n.b.bottom) / 2});
        return m;
    }
}
