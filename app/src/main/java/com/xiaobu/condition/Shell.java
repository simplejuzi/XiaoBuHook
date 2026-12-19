package com.xiaobu.condition;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 管理页用到的 root shell 助手（读取/写入小布私有目录里的条件与日志）。
 *
 * 小布是系统应用，数据目录可能落在 CE（/data/user/0）或 DE（/data/user_de/0），
 * 所以读写前都先用 root find 定位真实文件；找不到时再按候选路径逐个试。
 * 没有 root 时全部返回失败，界面会给出提示。
 */
final class Shell {

    private static final String PKG = AppRestarter.TARGET;
    static final String FILES_DIR = "/data/data/" + PKG + "/files";
    static final String COND_FILE = FILES_DIR + "/xb_conditions.json";
    static final String DIAG_FILE = FILES_DIR + "/xb_diag.txt";
    static final String LAST_FILE = FILES_DIR + "/xb_last_check.txt";
    static final String CALL_FILE = FILES_DIR + "/xb_call_ring.json";
    static final String WECHAT_FILE = FILES_DIR + "/xb_wechat_ring.json";

    private Shell() {
    }

    static final class Result {
        final boolean ok;
        final String out;

        Result(boolean ok, String out) {
            this.ok = ok;
            this.out = out;
        }
    }

    /**
     * 读文件结果：
     *   ok=true  → content 为内容；
     *   ok=false 且 error!=null → 读取出错（权限 / su 被拒等）；
     *   ok=false 且 error==null → 文件确实不存在（还没有生成过）。
     */
    static final class Read {
        final boolean ok;
        final String content;
        final String error;

        Read(boolean ok, String content, String error) {
            this.ok = ok;
            this.content = content;
            this.error = error;
        }
    }

    static Result exec(String... cmd) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            p = pb.start();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            try (InputStream in = p.getInputStream()) {
                byte[] buf = new byte[4096];
                int n;
                long deadline = System.currentTimeMillis() + 8000;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                    if (bos.size() > 512 * 1024) break;
                    if (System.currentTimeMillis() > deadline) break;
                }
            }
            boolean finished = p.waitFor(8, TimeUnit.SECONDS);
            int code = finished ? p.exitValue() : -1;
            if (!finished) p.destroy();
            String out = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            return new Result(finished && code == 0, out);
        } catch (Throwable t) {
            Log.d(Config.TAG, "shell failed: " + t.getMessage());
            return new Result(false, String.valueOf(t));
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    static boolean hasRoot() {
        Result r = exec("su", "-c", "id");
        return r.ok && r.out.contains("uid=0");
    }

    /** 读取小布私有文件；失败时带回具体原因，不再静默。 */
    static Read read(String path) {
        String name = basename(path);
        List<String> cands = candidates(path);
        String found = findExisting(name);
        if (found != null) {
            cands.remove(found);
            cands.add(0, found);
        }
        String lastErr = null;
        boolean allMissing = true;
        for (String p : cands) {
            Result r = rootCat(p);
            if (r.ok) return new Read(true, r.out, null);
            lastErr = r.out;
            if (!isMissingError(r.out)) allMissing = false;
        }
        if (allMissing) return new Read(false, null, null);
        return new Read(false, null, lastErr == null || lastErr.trim().isEmpty()
                ? "root 命令执行失败" : lastErr.trim());
    }

    /** 兼容旧调用：失败返回 null。 */
    static String readFile(String path) {
        Read r = read(path);
        return r.ok ? r.content : null;
    }

    /** 以 root 执行 cat 并带回真实退出码，避免错误被 2>/dev/null 吞掉。 */
    private static Result rootCat(String path) {
        String cmd = "cat '" + path + "' 2>&1; echo __XB_RC=$?";
        Result r = exec("su", "-c", cmd);
        if (!r.ok && r.out.trim().isEmpty()) {
            return new Result(false, "su 调用失败（未授权或超时）");
        }
        String out = r.out;
        int idx = out.lastIndexOf("__XB_RC=");
        if (idx < 0) {
            // su 自身报错（例如 permission denied），没有走到 cat 的回显
            return new Result(false, out.trim());
        }
        String body = out.substring(0, idx);
        String rcLine = out.substring(idx + "__XB_RC=".length()).trim();
        int rc;
        try {
            rc = Integer.parseInt(rcLine.split("\\s+")[0]);
        } catch (Throwable t) {
            rc = -1;
        }
        if (rc == 0) {
            if (body.endsWith("\n")) body = body.substring(0, body.length() - 1);
            return new Result(true, body);
        }
        return new Result(false, body.trim().isEmpty() ? ("cat 退出码 " + rc) : body.trim());
    }

    private static boolean isMissingError(String s) {
        if (s == null) return false;
        return s.contains("No such file") || s.contains("not found");
    }

    /** 在小布的 CE / DE 数据目录里查找同名文件（最多 3 层），找到返回绝对路径。 */
    private static String findExisting(String name) {
        // 小布是预装应用，数据目录不一定是 /data/user/0；在多个候选根下都找一遍。
        String cmd = "find /data/user /data/user_de /data/data /data/system"
                + " -maxdepth 6 -name '" + name + "' 2>/dev/null | head -3";
        Result r = exec("su", "-c", cmd);
        if (r.ok && r.out != null) {
            for (String line : r.out.split("\n")) {
                String p = line.trim();
                if (p.startsWith("/") && !p.contains(" ")) return p;
            }
        }
        return null;
    }

    /** 自检用：把找到的同名文件都列出来。 */
    static String findAny(String name) {
        Result r = exec("su", "-c", "find /data/user /data/user_de /data/data"
                + " -maxdepth 6 -name '" + name + "' 2>/dev/null | head -5");
        return r.out == null ? "" : r.out.trim();
    }

    private static List<String> candidates(String path) {
        List<String> out = new ArrayList<>();
        String name = basename(path);
        if (path != null && path.startsWith("/data/data/")) {
            String rest = path.substring("/data/data/".length());
            out.add("/data/user/0/" + rest);
            out.add("/data/user_de/0/" + rest);
            out.add(path);
        } else if (path != null && path.startsWith("/data/user/0/")) {
            String rest = path.substring("/data/user/0/".length());
            out.add(path);
            out.add("/data/data/" + rest);
            out.add("/data/user_de/0/" + rest);
        } else if (path != null && path.startsWith("/data/user_de/0/")) {
            String rest = path.substring("/data/user_de/0/".length());
            out.add(path);
            out.add("/data/user/0/" + rest);
            out.add("/data/data/" + rest);
        } else {
            out.add(path);
        }
        // 常见的 files 目录兜底（即使 find 匹配不到也试一下）
        for (String dir : new String[]{"/data/user/0/" + PKG + "/files",
                "/data/user_de/0/" + PKG + "/files"}) {
            String p = dir + "/" + name;
            if (!out.contains(p)) out.add(p);
        }
        return out;
    }

    private static String basename(String path) {
        if (path == null) return "";
        int i = path.lastIndexOf('/');
        return i >= 0 ? path.substring(i + 1) : path;
    }

    static Result pidOf(String pkg) {
        return exec("su", "-c", "pidof " + pkg + " 2>/dev/null");
    }

    /** 写入前决定真实落盘路径：文件已存在就写回原处，否则选一个已存在的 files 目录。 */
    private static String resolveWritePath(String path) {
        String name = basename(path);
        String found = findExisting(name);
        if (found != null) return found;
        for (String dir : new String[]{"/data/user/0/" + PKG + "/files",
                "/data/user_de/0/" + PKG + "/files"}) {
            Result r = exec("su", "-c", "[ -d '" + dir + "' ] && echo Y");
            if (r.ok && r.out.contains("Y")) return dir + "/" + name;
        }
        return "/data/user/0/" + PKG + "/files/" + name;
    }

    /** 以 root 写入文件，写入后把属主恢复成小布自己的 uid，权限 660。 */
    static boolean writeFile(String path, String content) {
        try {
            String target = resolveWritePath(path);
            String b64 = android.util.Base64.encodeToString(
                    content.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
            String cmd = "T='" + target + "'; D=$(dirname \"$T\"); mkdir -p \"$D\"; "
                    + "P=$(stat -c %u:%g /data/user/0/" + PKG + " 2>/dev/null); "
                    + "[ -z \"$P\" ] && P=$(stat -c %u:%g /data/user_de/0/" + PKG + " 2>/dev/null); "
                    + "if [ -n \"$P\" ]; then chown $P \"$D\" 2>/dev/null; fi; "
                    + "echo '" + b64 + "' | base64 -d > \"$T\"; "
                    + "if [ -n \"$P\" ]; then chown $P \"$T\" 2>/dev/null; fi; "
                    + "chmod 660 \"$T\" 2>/dev/null; restorecon \"$T\" 2>/dev/null; echo OK";
            Result r = exec("su", "-c", cmd);
            return r.ok && r.out.contains("OK");
        } catch (Throwable t) {
            Log.d(Config.TAG, "writeFile failed", t);
            return false;
        }
    }

    static boolean rm(String path) {
        String target = resolveWritePath(path);
        Result r = exec("su", "-c", "rm -f '" + target + "'");
        return r.ok;
    }
}
