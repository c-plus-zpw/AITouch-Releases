package com.dsh.aitouch;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.util.Log;

import com.googlecode.tesseract.android.ResultIterator;
import com.googlecode.tesseract.android.TessBaseAPI;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 本地 OCR（Tesseract 5）。
 *
 * 中文与英文分别加载模型；数字专用模式复用英文高精度模型，并设置数字/运算符白名单
 * 做第二次识别。最终结果按文字框重合、内容类型和置信度取信。
 */
final class Ocr {

    private static final String TAG = "AiTouch";
    static final String LANG = "chi_sim";
    private static final String LANG_ZH = "chi_sim";
    private static final String LANG_EN = "eng";
    private static final String DIGIT_WHITELIST =
            "0123456789+-*/%=.,()[]:¥￥$€£×÷±";
    private static final float MATCH_OVERLAP = 0.45f;
    private static final float MIN_DIGIT_CONF = 40f;
    private static final float UNMATCHED_DIGIT_CONF = 65f;

    private static final int SRC_ZH = 1;
    private static final int SRC_EN = 2;
    private static final int SRC_NUM = 3;

    private static final Object LOCK = new Object();
    private static TessBaseAPI zhApi;
    private static TessBaseAPI enApi;
    private static boolean inited;
    private static boolean failed;
    private static String lastError = "";
    private static String activeZh = "";
    private static String activeEn = "";
    private static boolean activeEnglish;
    private static boolean activeDigits;
    private static String activeSelection = "";
    private static java.io.File logFile;

    private static void log(Context c, String msg) {
        try {
            if (logFile == null && c != null) {
                logFile = new java.io.File(c.getFilesDir(), "ocr.log");
            }
            if (logFile == null) return;
            try (java.io.FileWriter w = new java.io.FileWriter(logFile, true)) {
                w.write(new java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
                        .format(new java.util.Date()) + " " + msg + "\n");
            }
        } catch (Throwable ignored) {}
    }

    /** 一行识别结果，box 是屏幕像素。 */
    static final class Line {
        final String text;
        final Rect box;
        final float conf;

        Line(String text, Rect box, float conf) {
            this.text = text;
            this.box = box;
            this.conf = conf;
        }
    }

    static String lastError() {
        synchronized (LOCK) {
            return lastError;
        }
    }

    static boolean ready() {
        synchronized (LOCK) {
            return inited;
        }
    }

    /** 实际正在使用的中文模型名；空串表示未加载中文。 */
    static String activeZhModel() {
        synchronized (LOCK) {
            return activeZh;
        }
    }

    static boolean englishTextActive() {
        synchronized (LOCK) {
            return activeEnglish;
        }
    }

    static boolean digitsActive() {
        synchronized (LOCK) {
            return activeDigits;
        }
    }

    static String activeLanguages() {
        synchronized (LOCK) {
            if (!activeZh.isEmpty() && activeEnglish) return LANG_ZH + "+" + LANG_EN;
            if (!activeZh.isEmpty()) return LANG_ZH;
            if (activeEnglish || activeDigits) return LANG_EN;
            return "";
        }
    }

    /** 给人看、也写进 /state 的实际加载模型摘要。 */
    static String activeSummary() {
        synchronized (LOCK) {
            List<String> parts = new ArrayList<>();
            if (!activeZh.isEmpty()) parts.add(Support.modelShortLabel(activeZh));
            if (activeEnglish) parts.add("英文");
            if (activeDigits) parts.add("数字");
            if (parts.isEmpty()) return "未就绪";
            return String.join(" + ", parts);
        }
    }

    /**
     * 根据设置加载中文、英文和数字需要的本地 OCR 引擎。
     * 中文档位缺失时优先回退到另一个已安装的中文档位；其他模型缺失时跳过对应能力。
     */
    static boolean ensure(Context c) {
        synchronized (LOCK) {
            if (inited) {
                String selection = Cfg.ocrSelectionKey(c);
                if (!selection.equals(activeSelection)) {
                    shutdown();
                } else {
                    return true;
                }
            }
            if (failed) return false;
            try {
                log(c, "ensure start sdk=" + android.os.Build.VERSION.SDK_INT);
                String zhWant = Cfg.ocrZhModel(c);
                boolean wantEn = Cfg.ocrEnglish(c);
                boolean wantDigits = Cfg.ocrDigits(c);
                if (Cfg.OCR_ZH_NONE.equals(zhWant) && !wantEn && !wantDigits) {
                    failed = true;
                    lastError = "no_model_selected";
                    log(c, "no_model_selected");
                    return false;
                }

                String zh = "";
                if (!Cfg.OCR_ZH_NONE.equals(zhWant)) {
                    if (Support.modelReady(c, zhWant)) {
                        zh = zhWant;
                    } else {
                        String other = Support.MODEL_BEST.equals(zhWant)
                                ? Support.MODEL_STANDARD : Support.MODEL_BEST;
                        if (Support.modelReady(c, other)) {
                            log(c, "zh model missing " + zhWant + ", fallback " + other);
                            zh = other;
                        }
                    }
                }
                String en = "";
                if ((wantEn || wantDigits) && Support.modelReady(c, Support.MODEL_ENGLISH)) {
                    en = Support.MODEL_ENGLISH;
                }

                TessBaseAPI za = null;
                TessBaseAPI ea = null;
                String err = "";
                if (!zh.isEmpty()) {
                    za = initEngine(c, zh, LANG_ZH);
                    if (za == null) err = lastError;
                }
                if (!en.isEmpty()) {
                    ea = initEngine(c, en, LANG_EN);
                    if (ea == null) {
                        if (err.isEmpty()) err = lastError;
                    }
                }
                if (za == null && ea == null) {
                    failed = true;
                    lastError = err.isEmpty() ? "support_missing" : err;
                    log(c, "init failed: " + lastError);
                    return false;
                }
                zhApi = za;
                enApi = ea;
                activeZh = za == null ? "" : zh;
                activeEn = ea == null ? "" : en;
                activeEnglish = ea != null && wantEn;
                activeDigits = ea != null && wantDigits;
                activeSelection = Cfg.ocrSelectionKey(c);
                inited = true;
                log(c, "init ok zh=" + activeZh + " en=" + activeEn
                        + " englishText=" + activeEnglish + " digits=" + activeDigits);
                return true;
            } catch (Throwable t) {
                failed = true;
                lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
                log(c, "init error " + lastError + "\n" + android.util.Log.getStackTraceString(t));
                Log.w(TAG, "ocr init error", t);
                return false;
            }
        }
    }

    private static TessBaseAPI initEngine(Context c, String model, String lang) {
        try {
            boolean embedded = Support.hasEmbeddedModel(c, model);
            if (!embedded && !Support.downloadedModelReady(c, model)) {
                lastError = "support_missing:" + model;
                return null;
            }
            File base = Support.baseDir(c, model);
            File dir = new File(base, "tessdata");
            File file = Support.modelFile(c, model);
            if (!dir.exists() && !dir.mkdirs()) {
                lastError = "mkdir failed:" + dir;
                return null;
            }
            if (embedded) {
                copyAsset(c, model, file);
                log(c, "embedded model copied, model=" + model + " size=" + file.length());
            } else {
                log(c, "using downloaded model, model=" + model + " size=" + file.length());
            }
            TessBaseAPI a = new TessBaseAPI();
            if (!a.init(base.getAbsolutePath(), lang)) {
                a.recycle();
                lastError = "init false, lang=" + lang + ", model=" + model + ", dir=" + dir;
                return null;
            }
            a.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO);
            a.setVariable("tessedit_char_whitelist", "");
            return a;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            log(c, "engine error " + lastError);
            return null;
        }
    }


    /** 识别整张图；失败返回 null。 */
    static List<Line> recognize(Context c, Bitmap bmp) {
        if (bmp == null || !ensure(c)) return null;
        synchronized (LOCK) {
            try {
                log(c, "rec start " + bmp.getWidth() + "x" + bmp.getHeight()
                        + " " + activeSummary());
                List<Line> out = recognizeOnce(c, bmp);
                if (out.isEmpty() && isDark(bmp)) {
                    Bitmap inv = invert(bmp);
                    if (inv != null) {
                        try {
                            List<Line> alt = recognizeOnce(c, inv);
                            if (alt != null && !alt.isEmpty()) {
                                out = alt;
                                log(c, "rec inverted lines=" + out.size());
                            }
                        } catch (Throwable t) {
                            log(c, "rec inverted error " + t);
                        } finally {
                            inv.recycle();
                        }
                    }
                }
                log(c, "rec ok lines=" + out.size());
                return out;
            } catch (Throwable t) {
                log(c, "rec error " + t);
                Log.w(TAG, "ocr recognize error", t);
                return null;
            }
        }
    }

    private static List<Line> recognizeOnce(Context c, Bitmap bmp) {
        List<Line> zh = new ArrayList<>();
        List<Line> en = new ArrayList<>();
        List<Line> num = new ArrayList<>();
        if (zhApi != null) zh = readLines(zhApi, bmp);
        if (enApi != null && activeEnglish) {
            enApi.setVariable("tessedit_char_whitelist", "");
            en = readLines(enApi, bmp);
        }
        if (enApi != null && activeDigits) {
            try {
                enApi.setVariable("tessedit_char_whitelist", DIGIT_WHITELIST);
                num = readLines(enApi, bmp);
            } finally {
                enApi.setVariable("tessedit_char_whitelist", "");
            }
        }
        return fuse(c, zh, en, num, activeEnglish || !activeZh.isEmpty());
    }

    /** 调用方必须持有 LOCK。 */
    private static List<Line> readLines(TessBaseAPI api, Bitmap bmp) {
        api.setImage(bmp);
        // Tesseract 5 的 getResultIterator() 不会自行触发识别；未先识别时
        // page_res_ 仍为空，迭代器为 null，结果就会一直是 0 行。
        // getUTF8Text() 会先完成识别，随后迭代器才能读出每个文本框。
        api.getUTF8Text();
        ResultIterator it = api.getResultIterator();
        List<Line> out = new ArrayList<>();
        int lvl = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE;
        if (it != null) {
            try {
                it.begin();
                do {
                    String s = it.getUTF8Text(lvl);
                    Rect r = it.getBoundingRect(lvl);
                    float cf = it.confidence(lvl);
                    if (s == null || r == null) continue;
                    s = s.replace('\n', ' ').trim();
                    if (s.isEmpty() || r.width() <= 0 || r.height() <= 0) continue;
                    out.add(new Line(s, r, cf));
                } while (it.next(lvl));
            } finally {
                it.delete();
            }
        }
        api.clear();
        return out;
    }

    private static final class Pick {
        final Line line;
        final int source;
        final float trust;

        Pick(Line line, int source, float trust) {
            this.line = line;
            this.source = source;
            this.trust = trust;
        }
    }

    /**
     * 取信算法：
     *  - 中文、英文输出按文字框重合比较；中文优先含汉字的结果，英文优先纯英文结果。
     *  - 数字专用结果只参与纯数字/运算符区域，并且不与中英混排行争抢；
     *    没有重合的高置信数字才补入。
     *  - 分数 = 原始置信度 + 内容类型加权；已有区域只有更高分才被替换。
     */
    private static List<Line> fuse(Context c, List<Line> zh, List<Line> en, List<Line> num,
                                   boolean textMode) {
        List<Pick> picked = new ArrayList<>();
        addCandidates(picked, zh, SRC_ZH, c);
        addCandidates(picked, en, SRC_EN, c);
        addDigitCandidates(picked, num, textMode, c);
        Collections.sort(picked, new Comparator<Pick>() {
            @Override
            public int compare(Pick a, Pick b) {
                int t = Integer.compare(a.line.box.top, b.line.box.top);
                if (t != 0) return t;
                return Integer.compare(a.line.box.left, b.line.box.left);
            }
        });
        List<Line> out = new ArrayList<>();
        for (Pick p : picked) out.add(p.line);
        return out;
    }

    private static void addCandidates(List<Pick> picked, List<Line> lines, int source, Context c) {
        if (lines == null) return;
        for (Line line : lines) {
            if (line == null || line.text.isEmpty()) continue;
            float tr = trust(line, source);
            int idx = bestOverlap(picked, line.box, source);
            if (idx >= 0) {
                Pick old = picked.get(idx);
                if (tr > old.trust + 0.5f) {
                    picked.set(idx, new Pick(line, source, tr));
                }
            } else {
                picked.add(new Pick(line, source, tr));
            }
        }
    }

    private static void addDigitCandidates(List<Pick> picked, List<Line> lines,
                                          boolean textMode, Context c) {
        if (lines == null) return;
        for (Line line : lines) {
            if (line == null || !isNumericLike(line.text) || !hasDigit(line.text)) continue;
            if (line.conf < MIN_DIGIT_CONF) continue;
            float tr = trust(line, SRC_NUM);
            int idx = bestOverlap(picked, line.box, SRC_NUM);
            if (idx >= 0) {
                Pick old = picked.get(idx);
                // 数字结果只替换纯数字区域，不覆盖中英混排行。
                if (!isNumericLike(old.line.text)) continue;
                if (tr > old.trust + 0.5f) picked.set(idx, new Pick(line, SRC_NUM, tr));
            } else if (!textMode || line.conf >= UNMATCHED_DIGIT_CONF) {
                picked.add(new Pick(line, SRC_NUM, tr));
            }
        }
    }

    private static int bestOverlap(List<Pick> picked, Rect box, int source) {
        int best = -1;
        float bestRatio = MATCH_OVERLAP;
        for (int i = 0; i < picked.size(); i++) {
            Pick p = picked.get(i);
            if (p.source == source) continue;
            float ratio = overlapRatio(box, p.line.box);
            if (ratio >= bestRatio) {
                bestRatio = ratio;
                best = i;
            }
        }
        return best;
    }

    private static float overlapRatio(Rect a, Rect b) {
        int l = Math.max(a.left, b.left);
        int t = Math.max(a.top, b.top);
        int r = Math.min(a.right, b.right);
        int btm = Math.min(a.bottom, b.bottom);
        int w = Math.max(0, r - l);
        int h = Math.max(0, btm - t);
        long inter = (long) w * (long) h;
        long minArea = Math.min((long) a.width() * a.height(),
                (long) b.width() * b.height());
        return minArea <= 0 ? 0f : (float) inter / (float) minArea;
    }

    private static float trust(Line line, int source) {
        float s = line.conf;
        boolean cjk = hasCjk(line.text);
        boolean latin = hasLatin(line.text);
        boolean numeric = isNumericLike(line.text);
        if (source == SRC_ZH) {
            if (cjk) s += 14f;
            else if (latin) s -= 6f;
            if (numeric) s -= 8f;
        } else if (source == SRC_EN) {
            if (cjk) s -= 30f;
            else if (latin) s += 8f;
            if (numeric) s -= 4f;
        } else {
            if (!numeric || !hasDigit(line.text)) return -1000000f;
            s += 20f;
            if (line.conf >= 75f) s += 4f;
        }
        return s;
    }

    private static boolean hasCjk(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if ((cp >= 0x4E00 && cp <= 0x9FFF)
                    || (cp >= 0x3400 && cp <= 0x4DBF)
                    || (cp >= 0xF900 && cp <= 0xFAFF)
                    || (cp >= 0x20000 && cp <= 0x2FA1F)) return true;
        }
        return false;
    }

    private static boolean hasLatin(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z')) return true;
        }
        return false;
    }

    private static boolean hasDigit(String s) {
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= '0' && ch <= '9') return true;
        }
        return false;
    }

    private static boolean isNumericLike(String s) {
        boolean digit = false;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch <= ' ') continue;
            if (ch >= '0' && ch <= '9') {
                digit = true;
                continue;
            }
            if ("+-*/%=.,()[]:¥￥$€£×÷±".indexOf(ch) >= 0) continue;
            return false;
        }
        return digit;
    }

    /** 采样估计亮度；深色界面的白字黑底反色后更利于 Tesseract。 */
    private static boolean isDark(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w <= 0 || h <= 0) return false;
        int sx = Math.max(1, w / 32);
        int sy = Math.max(1, h / 32);
        long sum = 0;
        int n = 0;
        for (int y = 0; y < h; y += sy) {
            for (int x = 0; x < w; x += sx) {
                int p = bmp.getPixel(x, y);
                int r = (p >> 16) & 0xff;
                int g = (p >> 8) & 0xff;
                int b = p & 0xff;
                sum += (r * 299 + g * 587 + b * 114) / 1000;
                n++;
            }
        }
        return n > 0 && (sum / n) < 110;
    }

    private static Bitmap invert(Bitmap src) {
        try {
            int w = src.getWidth();
            int h = src.getHeight();
            if (w <= 0 || h <= 0) return null;
            Bitmap out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(out);
            Paint paint = new Paint();
            ColorMatrix cm = new ColorMatrix(new float[]{
                    -1, 0, 0, 0, 255,
                    0, -1, 0, 0, 255,
                    0, 0, -1, 0, 255,
                    0, 0, 0, 1, 0
            });
            paint.setColorFilter(new ColorMatrixColorFilter(cm));
            cv.drawBitmap(src, 0, 0, paint);
            return out;
        } catch (Throwable t) {
            log(null, "invert error " + t);
            return null;
        }
    }

    static void shutdown() {
        synchronized (LOCK) {
            try {
                if (zhApi != null) zhApi.recycle();
            } catch (Throwable ignored) {}
            try {
                if (enApi != null) enApi.recycle();
            } catch (Throwable ignored) {}
            zhApi = null;
            enApi = null;
            inited = false;
            failed = false;
            lastError = "";
            activeZh = "";
            activeEn = "";
            activeEnglish = false;
            activeDigits = false;
            activeSelection = "";
        }
    }

    private static void copyAsset(Context c, String model, File dst) throws Exception {
        String asset = Support.modelAsset(model);
        String expected = Support.expectedSha256(model);
        long want = -1;
        try {
            want = c.getAssets().openFd(asset).getLength();
        } catch (Throwable ignored) {}
        if (dst.exists() && dst.length() > 0 && (want <= 0 || dst.length() == want)) {
            try {
                if (expected.equals(Support.sha256(dst))) return;
            } catch (Throwable ignored) {
            }
        }
        File tmp = new File(dst.getAbsolutePath() + ".tmp");
        try (InputStream in = c.getAssets().open(asset);
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.getFD().sync();
        }
        if (!expected.equals(Support.sha256(tmp))) {
            try {
                tmp.delete();
            } catch (Throwable ignored) {
            }
            throw new IllegalStateException("embedded model hash mismatch: " + model);
        }
        if (dst.exists() && !dst.delete()) {
            throw new IllegalStateException("cannot replace " + dst);
        }
        if (!tmp.renameTo(dst)) throw new IllegalStateException("cannot move " + tmp);
    }
}
