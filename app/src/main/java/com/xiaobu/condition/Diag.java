package com.xiaobu.condition;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 运行期诊断日志（写在小布私有目录 files/xb_diag.txt），
 * 用于在无法抓 logcat 时，直接从小布编辑页「诊断」区看到：
 *   - 哪些进程加载了模块、各 hook 注册成功与否
 *   - 执行钩子有没有被调用、当时看到的指令 id 与条件
 */
final class Diag {

    static final String FILE = "xb_diag.txt";
    private static final int MAX_BYTES = 24 * 1024;

    private Diag() {
    }

    static File file(Context ctx) {
        return file(ctx, FILE);
    }

    static File file(Context ctx, String name) {
        File dir = null;
        try {
            if (ctx != null) dir = ctx.getFilesDir();
        } catch (Throwable ignored) {
        }
        if (dir == null) dir = new File("/data/data/" + HookEntry.TARGET_PKG + "/files");
        return new File(dir, name == null ? FILE : name);
    }

    static synchronized void log(Context ctx, String tag, String msg) {
        log(ctx, FILE, tag, msg);
    }

    static synchronized void log(Context ctx, String fileName, String tag, String msg) {
        try {
            File f = file(ctx, fileName);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) {
                //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            }
            String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA).format(new Date())
                    + " [" + tag + "] " + msg + "\n";
            byte[] data = line.getBytes(StandardCharsets.UTF_8);
            // 控制体积：过大时只保留最后一段
            if (f.exists() && f.length() > MAX_BYTES) {
                byte[] old = readAll(f);
                int keep = Math.min(old.length, MAX_BYTES / 2);
                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                    fos.write(old, old.length - keep, keep);
                }
            }
            try (FileOutputStream fos = new FileOutputStream(f, true)) {
                fos.write(data);
            }
        } catch (Throwable ignored) {
        }
    }

    static String readTail(Context ctx, int maxChars) {
        return readTail(ctx, FILE, maxChars);
    }

    static String readTail(Context ctx, String fileName, int maxChars) {
        try {
            File f = file(ctx, fileName);
            if (!f.exists() || f.length() == 0) return null;
            byte[] all = readAll(f);
            String s = new String(all, StandardCharsets.UTF_8);
            if (s.length() <= maxChars) return s.trim();
            return "…" + s.substring(s.length() - maxChars).trim();
        } catch (Throwable t) {
            return null;
        }
    }

    static void clear(Context ctx, String fileName) {
        try {
            File f = file(ctx, fileName);
            if (f.exists()) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    private static byte[] readAll(File f) {
        try {
            int len = (int) Math.min(f.length(), MAX_BYTES * 2L);
            byte[] buf = new byte[len];
            try (FileInputStream fis = new FileInputStream(f)) {
                int n = fis.read(buf);
                if (n == len) return buf;
                byte[] out = new byte[Math.max(n, 0)];
                System.arraycopy(buf, 0, out, 0, Math.max(n, 0));
                return out;
            }
        } catch (Throwable t) {
            return new byte[0];
        }
    }
}
