package com.dsh.aitouch;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

/**
 * 支持文件（本地 OCR 模型）：安装器按设置下载中文或英文模型。
 *
 * 模型不放在 assets 时，由安装器从公有更新仓库下载到应用私有目录；
 * 校验压缩文件和原始模型的长度/SHA-256 后才标记为可用。
 * 模型缺失期间由 Guard 拒绝 AI 接口，避免 OCR 敏感页兜底“失败开放”。
 *
 * [REMOVED FOR SECURITY — 安全原因删减]
 * Guard（接口安全闸门）的实现没有放在公开源码里。
 * The Guard implementation is intentionally not included in this public source.
 */
final class Support {

    /**
     * 公有更新仓库中的版本清单。使用 GitHub 公共 API 的 raw 媒体类型：
     * 部分网络会拦截 raw.githubusercontent.com，而 api.github.com 通常仍可访问。
     * 清单只有公开信息，不含个人数据。
     */
    static final String MANIFEST_URL =
            "https://api.github.com/repos/c-plus-zpw/AITouch-Releases/contents/latest.json?ref=main";

    static final String MODEL_STANDARD = "standard";
    static final String MODEL_BEST = "best";
    static final String MODEL_ENGLISH = "english";
    private static final String MODEL_CHI = "chi_sim.traineddata";
    private static final String MODEL_ENG = "eng.traineddata";
    private static final String MODEL_ASSET_STANDARD = "tessdata/" + MODEL_CHI;
    private static final String MODEL_ASSET_BEST = "tessdata_best/" + MODEL_CHI;
    private static final String MODEL_ASSET_ENGLISH = "tessdata_best/" + MODEL_ENG;
    private static final String USER_AGENT = "AITouch/" + Cfg.VERSION;
    private static final int MAX_MANIFEST_BYTES = 512 * 1024;
    private static final int MAX_DOWNLOAD_BYTES = 300 * 1024 * 1024;

    /**
     * 标准模型沿用 3.x 旧模型和旧目录，升级到新 OCR 引擎后仍可直接复用。
     * 高级模型使用 Tesseract 5 的 LSTM 高精度模型，单独存放，避免覆盖标准模型。
     */
    private static final int MODEL_EPOCH = 2;
    static final long EXPECTED_MODEL_SIZE = 42089623L;
    static final String EXPECTED_MODEL_SHA256 =
            "323ae74d4a2ff49e932dbb4d6282fe0e67ddfafda075ec85803ecd077207454c";
    private static final int BEST_MODEL_EPOCH = 1;
    static final long EXPECTED_BEST_MODEL_SIZE = 13077423L;
    static final String EXPECTED_BEST_MODEL_SHA256 =
            "4fef2d1306c8e87616d4d3e4c6c67faf5d44be3342290cf8f2f0f6e3aa7e735b";
    private static final int ENGLISH_MODEL_EPOCH = 1;
    static final long EXPECTED_ENGLISH_MODEL_SIZE = 15400601L;
    static final String EXPECTED_ENGLISH_MODEL_SHA256 =
            "8280aed0782fe27257a68ea10fe7ef324ca0f8d85bd2fd145d1c2b560bcb66ba";

    private static final Object MODEL_CHECK_LOCK = new Object();
    private static final ConcurrentHashMap<String, ModelCheck> MODEL_CHECKS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> EMBEDDED =
            new ConcurrentHashMap<>();

    private static final class ModelCheck {
        long len = -1L;
        long mtime = -1L;
        boolean ok;
        int epoch = -1;
    }

    private Support() {
    }

    interface Transfer {
        void onProgress(long done, long total);

        boolean isCancelled();

        /** 让界面线程可以断开正在阻塞的读取。 */
        void onConnection(HttpURLConnection conn);
    }

    static String normalizeModel(String model) {
        if (MODEL_ENGLISH.equals(model)) return MODEL_ENGLISH;
        if (MODEL_BEST.equals(model)) return MODEL_BEST;
        return MODEL_STANDARD;
    }

    static String modelLabel(String model) {
        String m = normalizeModel(model);
        if (MODEL_ENGLISH.equals(m)) return "英文模型（高精度）";
        if (MODEL_BEST.equals(m)) return "中文高精度模型";
        return "中文标准模型（简体中文）";
    }

    static String modelShortLabel(String model) {
        String m = normalizeModel(model);
        if (MODEL_ENGLISH.equals(m)) return "英文高精度";
        if (MODEL_BEST.equals(m)) return "中文高精度";
        return "中文标准";
    }

    static String modelAsset(String model) {
        String m = normalizeModel(model);
        if (MODEL_ENGLISH.equals(m)) return MODEL_ASSET_ENGLISH;
        return MODEL_BEST.equals(m) ? MODEL_ASSET_BEST : MODEL_ASSET_STANDARD;
    }

    static long expectedSize(String model) {
        String m = normalizeModel(model);
        if (MODEL_ENGLISH.equals(m)) return EXPECTED_ENGLISH_MODEL_SIZE;
        return MODEL_BEST.equals(m) ? EXPECTED_BEST_MODEL_SIZE : EXPECTED_MODEL_SIZE;
    }

    static String expectedSha256(String model) {
        String m = normalizeModel(model);
        if (MODEL_ENGLISH.equals(m)) return EXPECTED_ENGLISH_MODEL_SHA256;
        return MODEL_BEST.equals(m) ? EXPECTED_BEST_MODEL_SHA256 : EXPECTED_MODEL_SHA256;
    }

    private static int expectedEpoch(String model) {
        String m = normalizeModel(model);
        if (MODEL_ENGLISH.equals(m)) return ENGLISH_MODEL_EPOCH;
        return MODEL_BEST.equals(m) ? BEST_MODEL_EPOCH : MODEL_EPOCH;
    }

    private static String modelFileName(String model) {
        return MODEL_ENGLISH.equals(normalizeModel(model)) ? MODEL_ENG : MODEL_CHI;
    }

    static File baseDir(Context c, String model) {
        String m = normalizeModel(model);
        if (MODEL_ENGLISH.equals(m)) return new File(c.getFilesDir(), "ocr-eng");
        return new File(c.getFilesDir(), MODEL_BEST.equals(m) ? "ocr-best" : "ocr3");
    }

    /** 兼容旧调用：标准模型目录。 */
    static File baseDir(Context c) {
        return baseDir(c, MODEL_STANDARD);
    }

    static File modelFile(Context c, String model) {
        return new File(new File(baseDir(c, model), "tessdata"), modelFileName(model));
    }

    static File modelFile(Context c) {
        return modelFile(c, MODEL_STANDARD);
    }

    static File markerFile(Context c, String model) {
        return new File(baseDir(c, model), "support.json");
    }

    static File markerFile(Context c) {
        return markerFile(c, MODEL_STANDARD);
    }

    static boolean hasEmbeddedModel(Context c, String model) {
        String m = normalizeModel(model);
        Boolean v = EMBEDDED.get(m);
        if (v != null) return v;
        boolean found;
        try (InputStream in = c.getAssets().open(modelAsset(m))) {
            found = true;
        } catch (Throwable t) {
            found = false;
        }
        EMBEDDED.put(m, found);
        return found;
    }

    static boolean hasEmbeddedModel(Context c) {
        return hasEmbeddedModel(c, MODEL_STANDARD);
    }

    static JSONObject readMarker(Context c, String model) {
        File f = markerFile(c, model);
        if (!f.isFile() || f.length() <= 0 || f.length() > 512 * 1024) return null;
        try {
            byte[] data = readAll(new FileInputStream(f), 512 * 1024);
            return new JSONObject(new String(data, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean downloadedModelReady(Context c, String model) {
        String m = normalizeModel(model);
        JSONObject marker = readMarker(c, m);
        if (marker == null) return false;
        long expectedSize = expectedSize(m);
        int expectedEpoch = expectedEpoch(m);
        if (marker.optInt("epoch", 0) != expectedEpoch) return false;
        if (marker.optLong("size", -1L) != expectedSize) return false;
        if (!expectedSha256(m).equals(normalizeSha(marker.optString("sha256", "")))) {
            return false;
        }
        File f = modelFile(c, m);
        if (!f.isFile() || f.length() != expectedSize) return false;
        long mt = f.lastModified();
        synchronized (MODEL_CHECK_LOCK) {
            ModelCheck chk = MODEL_CHECKS.get(m);
            if (chk == null) {
                chk = new ModelCheck();
                MODEL_CHECKS.put(m, chk);
            }
            if (chk.ok && chk.len == expectedSize && chk.mtime == mt
                    && chk.epoch == expectedEpoch) {
                return true;
            }
            boolean ok = false;
            try {
                ok = expectedSha256(m).equals(sha256(f));
            } catch (Throwable ignored) {
            }
            chk.len = expectedSize;
            chk.mtime = mt;
            chk.epoch = expectedEpoch;
            chk.ok = ok;
            return ok;
        }
    }

    static boolean downloadedModelReady(Context c) {
        return downloadedModelReady(c, MODEL_STANDARD);
    }

    private static void invalidateModelCheck(String model) {
        synchronized (MODEL_CHECK_LOCK) {
            MODEL_CHECKS.remove(normalizeModel(model));
        }
    }

    static boolean modelReady(Context c, String model) {
        String m = normalizeModel(model);
        return hasEmbeddedModel(c, m) || downloadedModelReady(c, m);
    }

    /** 任一本地 OCR 模型可用，就允许进入主界面。实际识别用哪些由 Ocr 和设置组合决定。 */
    static boolean ready(Context c) {
        return modelReady(c, MODEL_STANDARD) || modelReady(c, MODEL_BEST)
                || modelReady(c, MODEL_ENGLISH);
    }

    /** 当前设置要求加载的模型清单（数字模式复用英文模型）。 */
    static java.util.ArrayList<String> requiredModels(String zh, boolean english, boolean digits) {
        java.util.ArrayList<String> out = new java.util.ArrayList<>();
        if (MODEL_STANDARD.equals(zh)) out.add(MODEL_STANDARD);
        else if (MODEL_BEST.equals(zh)) out.add(MODEL_BEST);
        if (english || digits) out.add(MODEL_ENGLISH);
        return out;
    }

    static boolean modelsReady(Context c, java.util.List<String> models) {
        for (String m : models) {
            if (!modelReady(c, m)) return false;
        }
        return true;
    }

    static boolean selectionReady(Context c) {
        java.util.List<String> models = requiredModels(Cfg.ocrZhModel(c),
                Cfg.ocrEnglish(c), Cfg.ocrDigits(c));
        return !models.isEmpty() && modelsReady(c, models);
    }

    static void writeMarker(Context c, String model, JSONObject support) throws Exception {
        String m = normalizeModel(model);
        File dir = baseDir(c, m);
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建支持文件目录");
        File tmp = new File(dir, "support.json.tmp");
        File dst = markerFile(c, m);
        support.put("epoch", expectedEpoch(m));
        support.put("model", m);
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(support.toString().getBytes(StandardCharsets.UTF_8));
            out.getFD().sync();
        }
        if (dst.exists() && !dst.delete()) throw new IOException("无法替换支持文件标记");
        if (!tmp.renameTo(dst)) throw new IOException("无法写入支持文件标记");
    }

    static void clearInstalledModel(Context c, String model) {
        String m = normalizeModel(model);
        try {
            File marker = markerFile(c, m);
            if (marker.exists()) marker.delete();
        } catch (Throwable ignored) {
        }
        try {
            File f = modelFile(c, m);
            if (f.exists()) f.delete();
        } catch (Throwable ignored) {
        }
        invalidateModelCheck(m);
    }

    static void clearInstalledModel(Context c) {
        clearInstalledModel(c, MODEL_STANDARD);
    }

    /** 从清单中取指定模型的信息；旧清单没有 supportModels 时标准模型回退到 support。 */
    static JSONObject modelEntry(JSONObject manifest, String model) {
        if (manifest == null) return null;
        String m = normalizeModel(model);
        JSONObject models = manifest.optJSONObject("supportModels");
        if (models != null) {
            JSONObject e = models.optJSONObject(m);
            if (e != null) return e;
        }
        if (MODEL_STANDARD.equals(m)) return manifest.optJSONObject("support");
        return null;
    }

    static void validateModelEntry(JSONObject s) throws Exception {
        if (s == null) throw new IllegalStateException("版本清单缺少模型信息");
        if (s.optString("url", "").isEmpty()) {
            throw new IllegalStateException("版本清单缺少下载地址");
        }
        if (s.optLong("size", -1) <= 0 || s.optLong("compressedSize", -1) <= 0) {
            throw new IllegalStateException("版本清单文件大小异常");
        }
        if (s.optString("sha256", "").length() != 64
                || s.optString("compressedSha256", "").length() != 64) {
            throw new IllegalStateException("版本清单校验值异常");
        }
    }

    static JSONObject fetchManifest(Transfer t) throws Exception {
        return new JSONObject(httpText(MANIFEST_URL, MAX_MANIFEST_BYTES, t));
    }

    /**
     * 分块下载：先探测 Range，再起 8 个线程写同一临时文件的不同偏移。
     * 端点不支持 206 时退回单线程；任何一块失败都不会替换目标文件。
     */
    static void downloadToFileFast(String url, File dst, long expectedSize, String expectedSha256,
                                   Transfer t) throws Exception {
        if (expectedSize <= 0 || expectedSize > MAX_DOWNLOAD_BYTES) {
            throw new IOException("文件大小异常");
        }
        if (expectedSize < 2L * 1024 * 1024) {
            downloadToFile(url, dst, expectedSize, expectedSha256, t);
            return;
        }
        if (!supportsRange(url, expectedSize, t)) {
            if (t != null && t.isCancelled()) throw new IOException("已取消");
            downloadToFile(url, dst, expectedSize, expectedSha256, t);
            return;
        }
        String wantSha = normalizeSha(expectedSha256);
        if (wantSha == null) throw new IOException("缺少文件校验值");
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建下载目录");
        }
        File part = new File(dst.getAbsolutePath() + ".part");
        if (part.exists()) part.delete();
        final int THREADS = 8;
        final AtomicBoolean abort = new AtomicBoolean(false);
        final AtomicReference<Throwable> failure = new AtomicReference<>();
        final AtomicLong progress = new AtomicLong(0L);
        final AtomicLong lastProgress = new AtomicLong(0L);
        final Set<HttpURLConnection> live = ConcurrentHashMap.newKeySet();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS,
                r -> {
                    Thread th = new Thread(r, "aitouch-dl");
                    th.setDaemon(true);
                    return th;
                });
        boolean success = false;
        try {
        try (RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
            raf.setLength(0L);
            raf.setLength(expectedSize);
            FileChannel ch = raf.getChannel();
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                final long from = expectedSize * i / THREADS;
                final long toExclusive = expectedSize * (i + 1) / THREADS;
                futures.add(pool.submit(() -> {
                    HttpURLConnection conn = null;
                    try {
                        conn = open(url, t, "bytes=" + from + "-" + (toExclusive - 1L));
                        live.add(conn);
                        int code = conn.getResponseCode();
                        if (code != HttpURLConnection.HTTP_PARTIAL) {
                            throw new IOException("服务器不支持分块下载 (HTTP " + code + ")");
                        }
                        long pos = from;
                        long remain = toExclusive - from;
                        try (InputStream in = conn.getInputStream()) {
                            byte[] buf = new byte[64 * 1024];
                            while (remain > 0) {
                                if (t != null && t.isCancelled()) throw new IOException("已取消");
                                if (abort.get()) throw new IOException("其他分块失败");
                                int want = (int) Math.min(buf.length, remain);
                                int n = in.read(buf, 0, want);
                                if (n < 0) throw new IOException("分块提前结束");
                                ByteBuffer bb = ByteBuffer.wrap(buf, 0, n);
                                long at = pos;
                                while (bb.hasRemaining()) {
                                    int w = ch.write(bb, at);
                                    at += w;
                                }
                                pos += n;
                                remain -= n;
                                long done = progress.addAndGet(n);
                                long now = System.nanoTime() / 1_000_000L;
                                long prev = lastProgress.get();
                                if (done >= expectedSize
                                        || (now - prev >= 80L
                                        && lastProgress.compareAndSet(prev, now))) {
                                    if (t != null) t.onProgress(done, expectedSize);
                                }
                            }
                        }
                    } catch (Throwable e) {
                        if (!abort.get()) {
                            failure.compareAndSet(null, e);
                            abort.set(true);
                        }
                        for (HttpURLConnection c : live) {
                            try {
                                c.disconnect();
                            } catch (Throwable ignored) {
                            }
                        }
                        if (e instanceof RuntimeException) throw (RuntimeException) e;
                        if (e instanceof Error) throw (Error) e;
                        throw new RuntimeException(e);
                    } finally {
                        if (conn != null) {
                            live.remove(conn);
                            try {
                                conn.disconnect();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }));
            }
            try {
                for (Future<?> f : futures) f.get();
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof Exception) throw (Exception) cause;
                throw new IOException(cause);
            }
            if (abort.get() || failure.get() != null) {
                Throwable ft = failure.get();
                if (ft instanceof Exception) throw (Exception) ft;
                throw new IOException("分块下载失败");
            }
            ch.force(true);
        }
        if (part.length() != expectedSize) throw new IOException("下载长度不符");
        if (!sha256(part).equals(wantSha)) throw new IOException("下载校验失败");
        if (dst.exists() && !dst.delete()) throw new IOException("无法替换旧文件");
        if (!part.renameTo(dst)) throw new IOException("无法保存下载文件");
        success = true;
        if (t != null) t.onProgress(expectedSize, expectedSize);
        } finally {
            abort.set(true);
            for (HttpURLConnection c : live) {
                try {
                    c.disconnect();
                } catch (Throwable ignored) {
                }
            }
            pool.shutdownNow();
            try {
                pool.awaitTermination(5, TimeUnit.SECONDS);
            } catch (Throwable ignored) {
            }
            if (!success && part.exists()) part.delete();
        }
    }

    private static boolean supportsRange(String url, long expectedSize, Transfer t) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(url, t, "bytes=0-0");
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_PARTIAL) return false;
            String cr = conn.getHeaderField("Content-Range");
            if (cr != null) {
                int slash = cr.lastIndexOf('/');
                if (slash >= 0) {
                    try {
                        long total = Long.parseLong(cr.substring(slash + 1).trim());
                        if (total != expectedSize) return false;
                    } catch (Throwable ignored) {
                    }
                }
            }
            return true;
        } catch (Throwable e) {
            return false;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static String httpText(String url, int maxBytes, Transfer t) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = open(url, t);
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + code);
            }
            try (InputStream in = conn.getInputStream()) {
                return new String(readAll(in, maxBytes), StandardCharsets.UTF_8);
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        return hex(md.digest());
    }

    static void downloadToFile(String url, File dst, long expectedSize, String expectedSha256,
                               Transfer t) throws Exception {
        if (expectedSize <= 0 || expectedSize > MAX_DOWNLOAD_BYTES) {
            throw new IOException("文件大小异常");
        }
        String wantSha = normalizeSha(expectedSha256);
        if (wantSha == null) throw new IOException("缺少文件校验值");
        File parent = dst.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建下载目录");
        }
        File part = new File(dst.getAbsolutePath() + ".part");
        if (part.exists()) part.delete();
        boolean okFile = false;
        HttpURLConnection conn = null;
        try {
            conn = open(url, t);
            int code = conn.getResponseCode();
            if (code != HttpURLConnection.HTTP_OK) throw new IOException("HTTP " + code);
            long length = conn.getContentLengthLong();
            long total = length > 0 ? length : expectedSize;
            if (t != null) t.onProgress(0L, total);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long done = 0;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream out = new FileOutputStream(part)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (t != null && t.isCancelled()) throw new IOException("已取消");
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    done += n;
                    if (done > expectedSize) throw new IOException("下载内容超过预期");
                    if (t != null) t.onProgress(done, total);
                }
                out.getFD().sync();
            }
            if (done != expectedSize) throw new IOException("下载长度不符");
            if (!hex(md.digest()).equals(wantSha)) throw new IOException("下载校验失败");
            if (dst.exists() && !dst.delete()) throw new IOException("无法替换旧文件");
            if (!part.renameTo(dst)) throw new IOException("无法保存下载文件");
            okFile = true;
            if (t != null) t.onProgress(expectedSize, expectedSize);
        } finally {
            if (conn != null) conn.disconnect();
            if (!okFile && part.exists()) part.delete();
        }
    }

    /** 下载的压缩包校验通过后，解出模型；再校验原始模型，最后写标记。 */
    static void installModel(Context c, String model, File gz, JSONObject support, Transfer t)
            throws Exception {
        String m = normalizeModel(model);
        String id = support == null ? "" : support.optString("id", "");
        long rawSize = support == null ? -1L : support.optLong("size", -1L);
        String rawSha = support == null ? null : normalizeSha(support.optString("sha256", ""));
        long compSize = support == null ? -1L : support.optLong("compressedSize", -1L);
        String compSha = support == null
                ? null : normalizeSha(support.optString("compressedSha256", ""));
        if (id.isEmpty() || rawSize <= 0 || rawSize > MAX_DOWNLOAD_BYTES
                || rawSha == null || compSha == null) {
            throw new IOException("支持文件清单不完整");
        }
        if (rawSize != expectedSize(m) || !expectedSha256(m).equals(rawSha)) {
            throw new IOException("模型版本与当前应用不匹配");
        }
        if (gz == null || !gz.isFile()) throw new IOException("支持文件不存在");
        if (compSize > 0 && gz.length() != compSize) throw new IOException("支持文件长度不符");
        String gotComp = sha256(gz);
        if (!gotComp.equals(compSha)) throw new IOException("支持文件校验失败");

        File dir = new File(baseDir(c, m), "tessdata");
        if (!dir.exists() && !dir.mkdirs()) throw new IOException("无法创建模型目录");
        File dst = modelFile(c, m);
        File tmp = new File(dst.getAbsolutePath() + ".tmp");
        if (tmp.exists()) tmp.delete();
        invalidateModelCheck(m);
        boolean installed = false;
        long total = 0;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (GZIPInputStream in = new GZIPInputStream(new FileInputStream(gz));
                 FileOutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (t != null && t.isCancelled()) throw new IOException("已取消");
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    total += n;
                    if (t != null) t.onProgress(total, rawSize);
                }
                out.getFD().sync();
            }
            if (total != rawSize) throw new IOException("模型长度不符");
            if (!hex(md.digest()).equals(rawSha)) throw new IOException("模型校验失败");
            if (dst.exists() && !dst.delete()) throw new IOException("无法替换模型");
            if (!tmp.renameTo(dst)) throw new IOException("无法安装模型");
            installed = true;
            writeMarker(c, m, support);
        } finally {
            if (!installed && tmp.exists()) tmp.delete();
            invalidateModelCheck(m);
        }
    }

    static String formatMb(long bytes) {
        return String.format(Locale.CHINA, "%.1f MB", bytes / 1024.0 / 1024.0);
    }

    static void validateManifest(JSONObject m) throws Exception {
        if (m == null) throw new IllegalStateException("版本清单为空");
        JSONObject models = m.optJSONObject("supportModels");
        JSONObject std = m.optJSONObject("support");
        if (std == null && models != null) std = models.optJSONObject(MODEL_STANDARD);
        if (std == null) throw new IllegalStateException("版本清单缺少模型信息");
        validateModelEntry(std);
        if (models != null) {
            JSONObject std2 = models.optJSONObject(MODEL_STANDARD);
            if (std2 != null) validateModelEntry(std2);
            JSONObject best = models.optJSONObject(MODEL_BEST);
            if (best != null) validateModelEntry(best);
            JSONObject en = models.optJSONObject(MODEL_ENGLISH);
            if (en != null) validateModelEntry(en);
        }
        JSONObject f = m.optJSONObject("full");
        if (f == null) throw new IllegalStateException("版本清单缺少完整包信息");
        if (f.optString("url", "").isEmpty()) {
            throw new IllegalStateException("版本清单缺少下载地址");
        }
        if (f.optLong("size", -1) <= 0) {
            throw new IllegalStateException("版本清单文件大小异常");
        }
        if (f.optString("sha256", "").length() != 64) {
            throw new IllegalStateException("版本清单校验值异常");
        }
    }

    static String safeApkName(String n) {
        if (n == null) n = "";
        n = n.replace('\\', '_').replace('/', '_').trim();
        if (n.isEmpty()) n = "AITouch-" + Cfg.VERSION + ".apk";
        if (!n.toLowerCase(Locale.ROOT).endsWith(".apk")) n = n + ".apk";
        if (n.length() > 90) n = n.substring(n.length() - 90);
        return n;
    }

    /** 把已校验的完整 APK 保存到系统公共「下载」目录。 */
    static String saveToDownloads(Context c, File src, String name) throws Exception {
        ContentResolver r = c.getContentResolver();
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
        try (Cursor cur = r.query(uri,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            if (cur != null && cur.moveToFirst()) {
                String got = cur.getString(0);
                if (got != null && !got.isEmpty()) saved = got;
            }
        } catch (Throwable ignored) {
        }
        return saved;
    }

    private static HttpURLConnection open(String url, Transfer t) throws Exception {
        return open(url, t, null);
    }

    private static HttpURLConnection open(String url, Transfer t, String range) throws Exception {
        if (url == null || !url.startsWith("https://")) {
            throw new IOException("只允许 HTTPS 下载");
        }
        URL u = new URL(url);
        HttpURLConnection conn = (HttpURLConnection) u.openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(20_000);
        conn.setReadTimeout(30_000);
        conn.setRequestProperty("User-Agent", USER_AGENT);
        conn.setRequestProperty("Accept",
                "api.github.com".equalsIgnoreCase(u.getHost())
                        ? "application/vnd.github.raw" : "*/*");
        conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        conn.setRequestProperty("Accept-Encoding", "identity");
        conn.setRequestProperty("Cache-Control", "no-cache");
        if (range != null) conn.setRequestProperty("Range", range);
        if (t != null) t.onConnection(conn);
        return conn;
    }

    private static byte[] readAll(InputStream in, int maxBytes) throws IOException {
        try (InputStream src = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            int total = 0;
            while ((n = src.read(buf)) > 0) {
                total += n;
                if (total > maxBytes) throw new IOException("响应过大");
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    static String normalizeSha(String s) {
        if (s == null) return null;
        s = s.trim().toLowerCase(Locale.ROOT);
        if (s.length() != 64) return null;
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean hex = (ch >= '0' && ch <= '9') || (ch >= 'a' && ch <= 'f');
            if (!hex) return null;
        }
        return s;
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }
}
