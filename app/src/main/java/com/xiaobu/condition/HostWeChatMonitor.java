package com.xiaobu.condition;

import android.content.Context;
import android.media.AudioManager;
import android.os.SystemClock;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.util.Locale;
import java.util.Map;

/**
 * 运行在小布指令进程里的微信来电监听。
 *
 * 小布本身没有声明 NotificationListenerService，LSPosed 也不能给宿主加 manifest 组件，
 * 所以这里不再让模块 App 监听通知；改由小布进程用 root 定时读取
 * `dumpsys notification --noredact`，从 com.tencent.mm 的通知块里识别
 * 「视频通话 / 语音通话 / 视频电话 / 语音电话」。
 *
 * 只有至少一条已保存自动指令带「微信语音/视频来电」触发条件时才轮询。
 * 命中后由小布进程自己切响铃/提音量，并直接执行带该触发条件的自动指令。
 * 所有状态改动都走 root shell（小布 manifest 没有 MODIFY_AUDIO_SETTINGS /
 * ACCESS_NOTIFICATION_POLICY 权限）；音量按用户要求不恢复。
 */
final class HostWeChatMonitor {

    static final String LOG_FILE = "xb_wechat_diag.txt";
    static final String TAG = "WXHOST";
    private static final String LOCK_FILE = "xb_wechat_monitor.lock";

    private static final long POLL_MS = 2000;
    private static final long RESTORE_DELAY_MS = 1500;
    private static final int MIN_VOLUME_PERCENT = 30;

    private static final Object LOCK = new Object();
    private static volatile boolean started;
    private static volatile boolean active;
    private static long lastSeenAt;
    private static Snapshot snapshot;

    private static final class Snapshot {
        int ringerMode = -1;
        int zenMode = -1;
        int alertSlider = -1;
    }

    private HostWeChatMonitor() {
    }

    static void start(Context ctx, ClassLoader cl, WeChatRingStore store) {
        if (ctx == null || store == null) return;
        synchronized (LOCK) {
            if (started) return;
            started = true;
        }
        final Context app = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        Thread t = new Thread(() -> {
            // 小布刚起来时 Application / DB / 单例都没初始化好，先等一会儿。
            sleepQuiet(10000);
            monitorWithLock(app, cl, store);
        }, "xb-host-wx");
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    /**
     * 小布可能有多个进程。每个进程都起一个等待线程，但只有能拿到文件锁、并且
     * 能调用 lw5 的那个进程真正轮询；进程死掉后锁释放，其它进程可以接手。
     * 整个循环再包一层 try/catch，绝不让异常冒到宿主进程。
     */
    private static void monitorWithLock(Context ctx, ClassLoader cl, WeChatRingStore store) {
        while (true) {
            FileChannel channel = null;
            FileLock lock = null;
            try {
                if (!WeChatTriggerHelper.canDispatch(cl)) {
                    sleepQuiet(8000);
                    continue;
                }
                File lockFile = new File(ctx.getFilesDir(), LOCK_FILE);
                channel = new RandomAccessFile(lockFile, "rw").getChannel();
                try {
                    lock = channel.tryLock();
                } catch (OverlappingFileLockException e) {
                    lock = null;
                } catch (Throwable t) {
                    lock = null;
                }
                if (lock == null) {
                    sleepQuiet(8000);
                    continue;
                }
                log(ctx, "宿主微信监听线程启动（进程=" + processName() + "）");
                try {
                    WeChatTriggerHelper.reconcile(ctx, cl, store);
                } catch (Throwable t) {
                    log(ctx, "reconcile 异常：" + t);
                }
                loop(ctx, cl, store);
            } catch (Throwable t) {
                log(ctx, "监听异常：" + t);
            } finally {
                try {
                    if (lock != null) lock.release();
                } catch (Throwable ignored) {
                }
                try {
                    if (channel != null) channel.close();
                } catch (Throwable ignored) {
                }
            }
            sleepQuiet(8000);
        }
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private static String processName() {
        try {
            return android.app.Application.getProcessName();
        } catch (Throwable t) {
            return "?";
        }
    }

    static boolean isActive() {
        return active;
    }

    static boolean anyEnabled(WeChatRingStore store) {
        if (store == null) return false;
        try {
            for (Map.Entry<Integer, WeChatRingConfig> e : store.all().entrySet()) {
                if (e.getKey() != null && e.getKey() > 0
                        && e.getValue() != null && e.getValue().enabled) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void loop(Context ctx, ClassLoader cl, WeChatRingStore store) {
        boolean rootChecked = false;
        boolean rootOk = true;
        boolean wasEnabled = false;
        boolean firstPoll = true;
        String lastBlock = "";
        while (true) {
            try {
                try {
                    store.reload();
                } catch (Throwable ignored) {
                }
                if (!rootChecked) {
                    rootChecked = true;
                    try {
                        rootOk = Shell.hasRoot();
                    } catch (Throwable t) {
                        rootOk = false;
                    }
                    log(ctx, rootOk ? "root 可用，开始轮询" : "没有 root 权限，微信来电无法监听");
                }
                if (!rootOk) {
                    sleepQuiet(15000);
                    continue;
                }
                boolean enabled = anyEnabled(store);
                if (enabled != wasEnabled) {
                    wasEnabled = enabled;
                    log(ctx, enabled ? "检测到微信触发条件，开始轮询通知"
                            : "没有微信触发条件，暂停轮询通知");
                }
                if (!enabled) {
                    if (active) {
                        restore(ctx);
                        active = false;
                    }
                    Thread.sleep(3000);
                    continue;
                }

                Shell.Result r = Shell.exec("su", "-c",
                        "dumpsys notification --noredact | awk '/NotificationRecord/{if (buf ~ /com.tencent.mm/) printf \"%s\", buf; buf=$0\"\\n\"; next} {buf=buf $0\"\\n\"} END{if (buf ~ /com.tencent.mm/) printf \"%s\", buf}'");
                if (!r.ok) {
                    // awk 不可用或命令失败时退回 grep，尽量还能拿到微信通知块
                    Shell.Result fallback = Shell.exec("su", "-c",
                            "dumpsys notification --noredact | grep -E 'com.tencent.mm|视频通话|语音通话|视频电话|语音电话|NotificationRecord'");
                    if (fallback.ok) {
                        r = fallback;
                    } else {
                        log(ctx, "dumpsys notification 失败：" + cut(r.out));
                        Thread.sleep(4000);
                        continue;
                    }
                }
                if (firstPoll) {
                    firstPoll = false;
                    log(ctx, "首次轮询 dumpsys ok=true len="
                            + (r.out == null ? 0 : r.out.length()));
                }

                String block = findWeChatBlock(r.out);
                if (block != null && !block.equals(lastBlock)) {
                    lastBlock = block;
                    log(ctx, "微信通知块：" + cut(block));
                } else if (block == null && !lastBlock.isEmpty()) {
                    lastBlock = "";
                    log(ctx, "微信通知块已消失");
                }

                boolean call = isWeChatCall(r.out);
                long now = SystemClock.elapsedRealtime();
                if (call) {
                    if (!active) {
                        snapshot = readSnapshot(ctx);
                        boolean applied = apply(ctx);
                        if (applied) {
                            active = true;
                            log(ctx, "命中微信来电，已切响铃并执行自动指令");
                            new android.os.Handler(android.os.Looper.getMainLooper())
                                    .post(() -> WeChatTriggerHelper.dispatch(ctx, cl));
                        } else {
                            log(ctx, "命中微信来电，但当前系统通话中，跳过本次");
                        }
                    }
                    lastSeenAt = now;
                } else if (active && now - lastSeenAt > RESTORE_DELAY_MS) {
                    restore(ctx);
                    active = false;
                    log(ctx, "微信来电结束，恢复响铃模式（音量不恢复）");
                }
                Thread.sleep(POLL_MS);
            } catch (Throwable t) {
                log(ctx, "宿主微信监听异常：" + t);
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ignored) {
                }
            }
        }
    }

    // ———————————————————— 识别 ————————————————————

    static boolean isWeChatCall(String dump) {
        if (dump == null || dump.isEmpty()) return false;
        String[] blocks = dump.split("NotificationRecord[({]");
        boolean sawWeChat = false;
        for (int i = 1; i < blocks.length; i++) {
            String block = blocks[i];
            if (!block.contains("com.tencent.mm")) continue;
            sawWeChat = true;
            if (containsAny(block, "GROUP_SUMMARY", "groupSummary", "isGroupSummary=true")) {
                continue;
            }
            if (containsAny(block, "未接来电", "未接听", "已取消", "已结束",
                    "已拒绝", "通话结束", "已挂断", "对方拒绝")) {
                continue;
            }
            if (containsAny(block, "视频通话", "语音通话", "视频电话", "语音电话")) {
                return true;
            }
        }
        if (!sawWeChat) {
            // 某些版本 dumpsys 格式不同；退化为全局匹配
            return dump.contains("com.tencent.mm")
                    && containsAny(dump, "视频通话", "语音通话", "视频电话", "语音电话")
                    && !containsAny(dump, "未接来电", "未接听", "已取消", "已结束",
                    "已拒绝", "通话结束", "已挂断", "对方拒绝");
        }
        return false;
    }

    private static String findWeChatBlock(String dump) {
        if (dump == null || dump.isEmpty()) return null;
        String[] blocks = dump.split("NotificationRecord[({]");
        for (int i = 1; i < blocks.length; i++) {
            if (blocks[i].contains("com.tencent.mm")) return blocks[i];
        }
        int idx = dump.indexOf("com.tencent.mm");
        if (idx >= 0) {
            int from = Math.max(0, idx - 200);
            int to = Math.min(dump.length(), idx + 1000);
            return dump.substring(from, to);
        }
        return null;
    }

    private static boolean containsAny(String s, String... needles) {
        if (s == null) return false;
        String low = s.toLowerCase(Locale.ROOT);
        for (String n : needles) {
            if (n != null && !n.isEmpty() && low.contains(n)) return true;
        }
        return false;
    }

    private static String cut(String s) {
        if (s == null) return "";
        String one = s.replace('\n', ' ').replace('\r', ' ').trim();
        return one.length() > 400 ? one.substring(0, 400) + "…" : one;
    }

    // ———————————————————— 响铃 / 恢复 ————————————————————

    private static Snapshot readSnapshot(Context ctx) {
        Snapshot s = new Snapshot();
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) s.ringerMode = am.getRingerMode();
        } catch (Throwable ignored) {
        }
        s.zenMode = getGlobalInt("zen_mode");
        s.alertSlider = getGlobalInt("alert_slider_mode");
        return s;
    }

    private static boolean apply(Context ctx) {
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                int mode = am.getMode();
                if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL) {
                    return false;
                }
            }
            // 1. 关免打扰
            shell(ctx, "settings put global zen_mode 0");
            // 2. 铃声模式恢复
            shell(ctx, "cmd audio set-ringer-mode 2");
            // 3. ColorOS 三态开关切到响铃
            shell(ctx, "settings put global alert_slider_mode 3");

            // 4. 音量只往上抬，至少 30%；结束不恢复
            if (am != null) {
                raiseStream(ctx, am, AudioManager.STREAM_RING, 2);
                raiseStream(ctx, am, AudioManager.STREAM_MUSIC, 3);
            }
            log(ctx, "已执行：zen_mode=0 / ringer=2 / alert_slider=3 / 音量≥30%");
            return true;
        } catch (Throwable t) {
            log(ctx, "应用响铃失败：" + t);
            return false;
        }
    }

    private static void raiseStream(Context ctx, AudioManager am, int stream, int streamId) {
        try {
            int max = am.getStreamMaxVolume(stream);
            int cur = am.getStreamVolume(stream);
            int target = (max * MIN_VOLUME_PERCENT + 99) / 100;
            if (target < 1) target = 1;
            if (cur >= target) return;

            Shell.Result r = Shell.exec("su", "-c",
                    "cmd audio set-stream-volume " + streamId + " " + target);
            if (!r.ok) {
                Shell.exec("su", "-c",
                        "cmd media_session volume --stream " + streamId + " --set " + target);
            }
            try {
                am.setStreamVolume(stream, target, 0);
            } catch (Throwable ignored) {
            }
            log(ctx, "音量 " + (stream == AudioManager.STREAM_RING ? "铃声" : "媒体")
                    + " " + cur + "→" + target + " (max=" + max + ")");
        } catch (Throwable t) {
            log(ctx, "提音量失败 stream=" + stream + " : " + t);
        }
    }

    private static void restore(Context ctx) {
        Snapshot s = snapshot;
        if (s == null) return;
        try {
            if (s.ringerMode >= 0) {
                shell(ctx, "cmd audio set-ringer-mode " + s.ringerMode);
            }
            if (s.zenMode >= 0) {
                shell(ctx, "settings put global zen_mode " + s.zenMode);
            }
            if (s.alertSlider >= 0) {
                shell(ctx, "settings put global alert_slider_mode " + s.alertSlider);
            }
            log(ctx, "恢复 ringer=" + s.ringerMode + " zen=" + s.zenMode
                    + " alert_slider=" + s.alertSlider + "（音量不恢复）");
        } catch (Throwable t) {
            log(ctx, "恢复失败：" + t);
        } finally {
            snapshot = null;
        }
    }

    private static int getGlobalInt(String key) {
        try {
            Shell.Result r = Shell.exec("su", "-c", "settings get global " + key);
            if (!r.ok || r.out == null) return -1;
            String s = r.out.trim();
            if (s.isEmpty() || "null".equals(s)) return -1;
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static void shell(Context ctx, String cmd) {
        Shell.Result r = Shell.exec("su", "-c", cmd);
        String out = r.out == null ? "" : r.out;
        boolean error = !r.ok
                || out.contains("Unknown") || out.contains("Error")
                || out.contains("Exception") || out.contains("Permission denied");
        if (error) {
            // 不打断后续步骤，日志里留一笔
            log(ctx, "root 命令失败：" + cmd + " => " + cut(out));
        }
    }

    private static void log(Context ctx, String msg) {
        // 主日志由小布转发到模块 App（App 里写 xb_wechat_diag.txt）；
        // 同时在小布 xb_diag.txt 留一条，广播失败时也能从「小布运行日志」看到。
        try {
            HostWeChatLog.send(ctx, msg);
        } catch (Throwable ignored) {
        }
        try {
            Diag.log(ctx, "WXHOST", msg);
        } catch (Throwable ignored) {
        }
        try {
            android.util.Log.i("XiaoBuWX", msg);
        } catch (Throwable ignored) {
        }
    }
}
