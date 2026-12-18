package com.xiaobu.condition;

import android.content.Context;
import android.content.pm.PackageInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 应用内更新：从 GitHub Releases 检查最新版本并下载 APK。
 *
 * 仓库地址通过 api.github.com 查询 releases/latest，发布时把 APK 作为 asset 附在 release 上。
 */
final class UpdateManager {

    static final String OWNER = "simplejuzi";
    static final String REPO = "XiaoBuHook";
    static final String API_LATEST = "https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest";
    static final String CANCELED = "已取消下载";

    private UpdateManager() {
    }

    static final class Release {
        final String tag;
        final String version;
        final String name;
        final String notes;
        final String downloadUrl;
        final long size;

        Release(String tag, String name, String notes, String downloadUrl, long size) {
            this.tag = tag;
            this.version = normalizeVersion(tag);
            this.name = name;
            this.notes = notes;
            this.downloadUrl = downloadUrl;
            this.size = size;
        }
    }

    interface CheckCallback {
        void onResult(Release release, String error);
    }

    interface DownloadCallback {
        void onProgress(long downloaded, long total);
        void onFinish(File file, String error);
    }

    static File updateDir(Context ctx) {
        return new File(ctx.getCacheDir(), "update");
    }

    static File apkFile(Context ctx) {
        return new File(updateDir(ctx), "xiaobu_update.apk");
    }

    static String currentVersion(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "0" : pi.versionName;
        } catch (Throwable t) {
            return "0";
        }
    }

    private static String normalizeVersion(String v) {
        if (v == null) return "0";
        String s = v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        return s;
    }

    /** 版本号比较：按数字段逐段比较，a>b 返回正数。 */
    static int compareVersion(String a, String b) {
        String sa = normalizeVersion(a);
        String sb = normalizeVersion(b);
        String[] pa = sa.split("[^0-9]+");
        String[] pb = sb.split("[^0-9]+");
        int n = Math.max(pa.length, pb.length);
        for (int i = 0; i < n; i++) {
            int ia = 0, ib = 0;
            try {
                if (i < pa.length && !pa[i].isEmpty()) ia = Integer.parseInt(pa[i]);
            } catch (Throwable ignored) {
            }
            try {
                if (i < pb.length && !pb[i].isEmpty()) ib = Integer.parseInt(pb[i]);
            } catch (Throwable ignored) {
            }
            if (ia != ib) return ia > ib ? 1 : -1;
        }
        return 0;
    }

    static void checkLatest(Context ctx, CheckCallback cb) {
        final String ua = "XiaoBuHook/" + currentVersion(ctx);
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(API_LATEST + "?t=" + System.currentTimeMillis());
                conn = (HttpURLConnection) u.openConnection();
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("User-Agent", ua);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                int code = conn.getResponseCode();
                InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                String body = readAll(in);
                if (code != 200) {
                    String msg;
                    if (code == 404) msg = "仓库尚未发布版本";
                    else if (code == 403) msg = "GitHub 接口限流，请稍后再试";
                    else msg = "HTTP " + code;
                    cb.onResult(null, msg);
                    return;
                }
                JSONObject json = new JSONObject(body);
                String tag = json.optString("tag_name", "").trim();
                String name = json.optString("name", tag);
                String notes = json.optString("body", "");
                String dl = null;
                long size = 0;
                JSONArray assets = json.optJSONArray("assets");
                if (assets != null) {
                    for (int i = 0; i < assets.length(); i++) {
                        JSONObject a = assets.optJSONObject(i);
                        if (a == null) continue;
                        String an = a.optString("name", "");
                        if (an.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                            dl = a.optString("browser_download_url", null);
                            size = a.optLong("size", 0);
                            if (dl != null && !dl.isEmpty()) break;
                        }
                    }
                }
                if (tag.isEmpty()) {
                    cb.onResult(null, "release 缺少版本号");
                    return;
                }
                if (dl == null || dl.isEmpty()) {
                    cb.onResult(new Release(tag, name, notes, null, size), "该版本未上传 APK 附件");
                    return;
                }
                cb.onResult(new Release(tag, name, notes, dl, size), null);
            } catch (Throwable t) {
                cb.onResult(null, friendlyError(t));
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "xb-update-check").start();
    }

    static void download(Release rel, File dest, DownloadCallback cb, AtomicBoolean cancel) {
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                File dir = dest.getParentFile();
                if (dir != null && !dir.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
                File tmp = new File(dest.getAbsolutePath() + ".part");
                String urlStr = rel.downloadUrl;
                int code = 0;
                for (int hop = 0; hop < 6; hop++) {
                    conn = (HttpURLConnection) new URL(urlStr).openConnection();
                    conn.setInstanceFollowRedirects(false);
                    conn.setConnectTimeout(15000);
                    conn.setReadTimeout(30000);
                    conn.setRequestProperty("User-Agent", "XiaoBuHook");
                    conn.setRequestProperty("Accept", "application/octet-stream");
                    code = conn.getResponseCode();
                    if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                        String loc = conn.getHeaderField("Location");
                        conn.disconnect();
                        conn = null;
                        if (loc == null || loc.isEmpty()) throw new RuntimeException("重定向地址为空");
                        urlStr = new URL(new URL(urlStr), loc).toString();
                        continue;
                    }
                    break;
                }
                if (code != 200 || conn == null) {
                    throw new RuntimeException("下载失败 HTTP " + code);
                }
                long total = conn.getContentLengthLong();
                if (total <= 0) total = rel.size;
                long done = 0;
                long lastReport = 0;
                byte[] buf = new byte[16 * 1024];
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancel != null && cancel.get()) {
                            try {
                                fos.close();
                            } catch (Throwable ignored) {
                            }
                            //noinspection ResultOfMethodCallIgnored
                            tmp.delete();
                            cb.onFinish(null, CANCELED);
                            return;
                        }
                        fos.write(buf, 0, n);
                        done += n;
                        long now = System.currentTimeMillis();
                        if (now - lastReport >= 80 || (total > 0 && done >= total)) {
                            lastReport = now;
                            cb.onProgress(done, total);
                        }
                    }
                    fos.getFD().sync();
                }
                if (cancel != null && cancel.get()) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    cb.onFinish(null, CANCELED);
                    return;
                }
                if (dest.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    dest.delete();
                }
                if (!tmp.renameTo(dest)) {
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                    throw new RuntimeException("写入 APK 失败");
                }
                cb.onProgress(done, total > 0 ? total : done);
                cb.onFinish(dest, null);
            } catch (Throwable t) {
                if (cancel != null && cancel.get()) {
                    cb.onFinish(null, CANCELED);
                } else {
                    cb.onFinish(null, friendlyError(t));
                }
            } finally {
                if (conn != null) {
                    try {
                        conn.disconnect();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "xb-update-dl").start();
    }

    private static String readAll(InputStream in) throws Exception {
        if (in == null) return "";
        try (InputStream i = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 512 * 1024) break;
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String friendlyError(Throwable t) {
        if (t instanceof UnknownHostException) return "网络不可用";
        if (t instanceof SocketTimeoutException) return "连接超时";
        String m = t.getMessage();
        return m == null || m.isEmpty() ? t.getClass().getSimpleName() : m;
    }
}
