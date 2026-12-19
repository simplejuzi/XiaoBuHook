package com.xiaobu.condition;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.util.Log;

import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 微信语音 / 视频来电响铃（运行在模块 App 进程）。
 *
 * 检测路径：NotificationListenerService 监听 com.tencent.mm 的通知，
 * 识别到微信语音/视频来电后，把系统切到响铃模式并关掉免打扰，
 * 同时把铃声/媒体音量临时抬到至少 30%。按用户要求，音量结束后不恢复；
 * 响铃模式、免打扰和 ColorOS 三态开关在通话通知消失后恢复。
 */
final class WeChatCallMonitor {

    static final String TAG = "WECHAT";
    static final String PREF = "xb_wechat";
    static final String KEY_ENABLED = "any_enabled";
    static final String LOG_FILE = "xb_wechat_diag.txt";
    static final String WECHAT_PKG = "com.tencent.mm";

    private static final long RESTORE_DELAY_MS = 1500;
    private static final long CALL_TIMEOUT_MS = 120000;
    private static final int MIN_VOLUME_PERCENT = 30;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final Object LOCK = new Object();

    private static final class Snapshot {
        final int ringerMode;
        final int zenFilter;
        final int alertSlider;

        Snapshot(int ringerMode, int zenFilter, int alertSlider) {
            this.ringerMode = ringerMode;
            this.zenFilter = zenFilter;
            this.alertSlider = alertSlider;
        }
    }

    private static Snapshot snapshot;
    private static volatile boolean listenerConnected;
    private static boolean active;
    private static long lastSeenAt;
    private static Runnable restoreRunnable;
    private static Runnable timeoutRunnable;
    private static int restoreRetries;

    private WeChatCallMonitor() {
    }

    static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            return sp.getBoolean(KEY_ENABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    static void setAnyInstructionEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        try {
            ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_ENABLED, enabled).apply();
        } catch (Throwable ignored) {
        }
        if (!enabled) {
            cancelScheduled();
            synchronized (LOCK) {
                if (active) {
                    active = false;
                    WORKER.execute(() -> restore(ctx.getApplicationContext()));
                }
            }
        }
    }

    static boolean hasNotificationAccess(Context ctx) {
        if (ctx == null) return false;
        try {
            String enabled = Settings.Secure.getString(ctx.getContentResolver(),
                    "enabled_notification_listeners");
            if (enabled == null || enabled.isEmpty()) return false;
            String pkg = ctx.getPackageName();
            String full = pkg + "/" + WeChatCallService.class.getName();
            String shortName = pkg + "/." + WeChatCallService.class.getSimpleName();
            return enabled.contains(full) || enabled.contains(shortName);
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasPolicyAccess(Context ctx) {
        if (ctx == null) return false;
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(
                    Context.NOTIFICATION_SERVICE);
            return nm != null && nm.isNotificationPolicyAccessGranted();
        } catch (Throwable t) {
            return false;
        }
    }

    // ———————————————————— NotificationListenerService 回调 ————————————————————

    static boolean isListenerConnected() {
        return listenerConnected;
    }

    static void onConnected(NotificationListenerService service) {
        if (service == null) return;
        try {
            listenerConnected = true;
            StatusBarNotification[] active = service.getActiveNotifications();
            int count = active == null ? 0 : active.length;
            log(service, "监听服务已连接 enabled=" + isEnabled(service) + " active=" + count);
            if (!isEnabled(service)) return;
            if (active == null) return;
            for (StatusBarNotification sbn : active) {
                if (isWeChatCall(sbn)) {
                    onCall(service, sbn);
                    return;
                }
            }
        } catch (Throwable t) {
            log(service, "onConnected 异常: " + t);
        }
    }

    static void onDisconnected(NotificationListenerService service) {
        listenerConnected = false;
        log(service, "监听服务已断开");
    }

    static void onPosted(NotificationListenerService service, StatusBarNotification sbn) {
        if (service == null || sbn == null) return;
        try {
            if (!WECHAT_PKG.equals(sbn.getPackageName())) return;
            Notification n = sbn.getNotification();
            if (n == null) return;
            boolean call = isWeChatCall(sbn);
            logNotification(service, sbn, call);
            if (!isEnabled(service)) {
                if (call) log(service, "识别到微信来电但 any_enabled=false，未联动");
                return;
            }
            if (call) {
                onCall(service, sbn);
            } else if (active) {
                // 同一微信通知可能从“邀请”更新为“通话中/未接”，此时检查还有没有来电通知
                if (!hasAnyCall(service)) {
                    scheduleRestore(service, RESTORE_DELAY_MS);
                }
            }
        } catch (Throwable t) {
            log(service, "onPosted 异常: " + t);
        }
    }

    static void onRemoved(NotificationListenerService service, StatusBarNotification sbn) {
        if (service == null || sbn == null) return;
        try {
            if (!WECHAT_PKG.equals(sbn.getPackageName())) return;
            if (sbn.getNotification() != null) {
                log(service, "移除通知 key=" + sbn.getKey()
                        + " flags=" + sbn.getNotification().flags);
            }
            if (!active) return;
            if (!hasAnyCall(service)) {
                scheduleRestore(service, RESTORE_DELAY_MS);
            }
        } catch (Throwable t) {
            log(service, "onRemoved 异常: " + t);
        }
    }

    // ———————————————————— 识别 ————————————————————

    static boolean isWeChatCall(StatusBarNotification sbn) {
        try {
            if (sbn == null || !WECHAT_PKG.equals(sbn.getPackageName())) return false;
            Notification n = sbn.getNotification();
            if (n == null) return false;
            Bundle extras = n.extras;
            String title = text(extras, Notification.EXTRA_TITLE);
            String titleBig = text(extras, Notification.EXTRA_TITLE_BIG);
            String body = text(extras, Notification.EXTRA_TEXT);
            String big = text(extras, Notification.EXTRA_BIG_TEXT);
            String sub = text(extras, Notification.EXTRA_SUB_TEXT);
            String summary = text(extras, Notification.EXTRA_SUMMARY_TEXT);
            String info = text(extras, Notification.EXTRA_INFO_TEXT);
            String lines = "";
            try {
                CharSequence[] arr = extras == null ? null
                        : extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
                if (arr != null) {
                    StringBuilder sb = new StringBuilder();
                    for (CharSequence cs : arr) {
                        if (cs != null) sb.append(' ').append(cs);
                    }
                    lines = sb.toString();
                }
            } catch (Throwable ignored) {
            }
            String all = (title + " " + titleBig + " " + body + " " + big + " "
                    + sub + " " + summary + " " + info + " " + lines + " "
                    + (n.tickerText == null ? "" : n.tickerText))
                    .toLowerCase(Locale.ROOT);

            // 只排除确定不是“来电中”的通知；微信来电通知本身可能带“通话中/等待接听”
            if (containsAny(all, "未接来电", "未接听", "已取消", "已结束",
                    "已拒绝", "通话结束", "已挂断", "对方拒绝")) {
                return false;
            }

            String category = n.category == null ? "" : n.category;
            String channel = "";
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26) channel = n.getChannelId();
            } catch (Throwable ignored) {
            }
            channel = channel == null ? "" : channel.toLowerCase(Locale.ROOT);

            boolean categoryCall = Notification.CATEGORY_CALL.equals(category);
            boolean messageCategory = Notification.CATEGORY_MESSAGE.equals(category)
                    || Notification.CATEGORY_EMAIL.equals(category);
            boolean fullScreen = n.fullScreenIntent != null;
            boolean channelCall = containsAny(channel, "voip", "call", "voice",
                    "video", "ring", "wx_call", "wechat_call");
            boolean ongoing = (n.flags & Notification.FLAG_ONGOING_EVENT) != 0;
            boolean high = (n.flags & Notification.FLAG_HIGH_PRIORITY) != 0;
            boolean groupSummary = (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0;
            if (groupSummary) return false;

            // 用户确认的真实微信关键字：视频通话 / 语音通话
            boolean strongKeyword = containsAny(all, "视频通话", "语音通话", "视频电话", "语音电话");
            boolean otherKeyword = containsAny(all, "视频聊天", "语音聊天",
                    "视频来电", "语音来电", "微信电话");
            boolean keywordAtHead = equalsOrStartsWithAny(title, "视频通话", "语音通话",
                    "视频电话", "语音电话")
                    || equalsOrStartsWithAny(titleBig, "视频通话", "语音通话",
                    "视频电话", "语音电话")
                    || equalsOrStartsWithAny(body, "视频通话", "语音通话",
                    "视频电话", "语音电话")
                    || equalsOrStartsWithAny(big, "视频通话", "语音通话",
                    "视频电话", "语音电话")
                    || equalsOrStartsWithAny(sub, "视频通话", "语音通话",
                    "视频电话", "语音电话");
            boolean invite = containsAny(all, "邀请你") && containsAny(all, "视频", "语音");

            if (categoryCall || fullScreen || channelCall) return true;
            if (strongKeyword) return true;
            if (otherKeyword && (ongoing || high
                    || containsAny(all, "邀请", "来电", "接听", "接通", "拨打"))) {
                return true;
            }
            if (keywordAtHead) return true;
            if (containsAny(all, "正在呼叫", "等待对方", "等待接听",
                    "正在接通", "对方忙", "通话中")) {
                return false;
            }
            if (messageCategory) return false;
            return invite;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String text(Bundle extras, String key) {
        try {
            if (extras == null) return "";
            CharSequence cs = extras.getCharSequence(key);
            return cs == null ? "" : cs.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    private static boolean containsAny(String s, String... needles) {
        if (s == null) return false;
        for (String n : needles) {
            if (n != null && !n.isEmpty() && s.contains(n)) return true;
        }
        return false;
    }

    private static boolean equalsOrStartsWithAny(String s, String... needles) {
        if (s == null) return false;
        String t = s.trim();
        for (String n : needles) {
            if (n != null && !n.isEmpty() && (t.equals(n) || t.startsWith(n))) return true;
        }
        return false;
    }

    private static boolean hasAnyCall(NotificationListenerService service) {
        try {
            StatusBarNotification[] active = service.getActiveNotifications();
            if (active == null) return false;
            for (StatusBarNotification sbn : active) {
                if (isWeChatCall(sbn)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void logNotification(NotificationListenerService service,
                                        StatusBarNotification sbn, boolean call) {
        try {
            Notification n = sbn.getNotification();
            Bundle ex = n == null ? null : n.extras;
            StringBuilder keys = new StringBuilder();
            if (ex != null) {
                for (String k : ex.keySet()) {
                    if (keys.length() > 0) keys.append(',');
                    keys.append(k);
                }
            }
            String title = text(ex, Notification.EXTRA_TITLE);
            String body = text(ex, Notification.EXTRA_TEXT);
            String big = text(ex, Notification.EXTRA_BIG_TEXT);
            String channel = "";
            try {
                if (android.os.Build.VERSION.SDK_INT >= 26) channel = n.getChannelId();
            } catch (Throwable ignored) {
            }
            log(service, "通知 call=" + call
                    + " enabled=" + isEnabled(service)
                    + " key=" + sbn.getKey()
                    + " channel=" + channel
                    + " category=" + (n == null ? "?" : n.category)
                    + " flags=" + (n == null ? "?" : n.flags)
                    + " full=" + (n != null && n.fullScreenIntent != null)
                    + " title=" + cut(title)
                    + " text=" + cut(body)
                    + " big=" + cut(big)
                    + " extras=" + keys);
        } catch (Throwable t) {
            log(service, "记录通知字段异常: " + t);
        }
    }

    private static String cut(String s) {
        if (s == null) return "";
        String one = s.replace('\n', ' ');
        return one.length() > 120 ? one.substring(0, 120) + "…" : one;
    }

    // ———————————————————— 响铃 / 恢复 ————————————————————

    private static void onCall(NotificationListenerService service, StatusBarNotification sbn) {
        long now = SystemClock.elapsedRealtime();
        boolean first;
        synchronized (LOCK) {
            first = !active;
            active = true;
            lastSeenAt = now;
        }
        cancelScheduled();
        if (first) {
            log(service, "命中微信来电 key=" + sbn.getKey() + "，切换响铃");
            Context app = service.getApplicationContext();
            WORKER.execute(() -> apply(app));
            WeChatTriggerBridge.fire(service);
        } else {
            log(service, "微信来电仍在响铃 key=" + sbn.getKey());
        }

        timeoutRunnable = () -> {
            try {
                boolean still;
                synchronized (LOCK) {
                    still = active;
                }
                if (!still) return;
                if (SystemClock.elapsedRealtime() - lastSeenAt >= CALL_TIMEOUT_MS - 1000) {
                    log(service, "微信通话通知超时，恢复响铃状态");
                    scheduleRestore(service, 0);
                } else {
                    MAIN.postDelayed(timeoutRunnable, 5000);
                }
            } catch (Throwable ignored) {
            }
        };
        MAIN.postDelayed(timeoutRunnable, CALL_TIMEOUT_MS);
    }

    private static void scheduleRestore(NotificationListenerService service, long delayMs) {
        if (restoreRunnable != null) MAIN.removeCallbacks(restoreRunnable);
        restoreRunnable = () -> {
            restoreRunnable = null;
            try {
                if (!active) return;
                if (hasAnyCall(service)) return;
                synchronized (LOCK) {
                    active = false;
                }
                cancelTimeout();
                log(service, "微信通话通知已结束，恢复原响铃/免打扰（音量不恢复）");
                Context app = service.getApplicationContext();
                WORKER.execute(() -> restore(app));
            } catch (Throwable t) {
                log(service, "延迟恢复异常: " + t);
            }
        };
        MAIN.postDelayed(restoreRunnable, Math.max(0, delayMs));
    }

    private static void cancelScheduled() {
        if (restoreRunnable != null) {
            MAIN.removeCallbacks(restoreRunnable);
            restoreRunnable = null;
        }
        cancelTimeout();
    }

    private static void cancelTimeout() {
        if (timeoutRunnable != null) {
            MAIN.removeCallbacks(timeoutRunnable);
            timeoutRunnable = null;
        }
    }

    private static void apply(Context ctx) {
        if (ctx == null) return;
        synchronized (LOCK) {
            try {
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                NotificationManager nm = (NotificationManager) ctx.getSystemService(
                        Context.NOTIFICATION_SERVICE);
                if (am == null) {
                    log(ctx, "AudioManager 不可用");
                    return;
                }
                int mode = am.getMode();
                if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL) {
                    log(ctx, "当前是系统通话（audioMode=" + mode + "），跳过微信响铃切换");
                    return;
                }
                if (snapshot == null) {
                    int zen = 0;
                    try {
                        if (nm != null) zen = nm.getCurrentInterruptionFilter();
                    } catch (Throwable ignored) {
                    }
                    snapshot = new Snapshot(am.getRingerMode(), zen, alertSlider(ctx));
                }
                int ringBefore = am.getStreamVolume(AudioManager.STREAM_RING);
                int mediaBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                boolean policyOk = false;
                try {
                    if (nm != null) {
                        policyOk = nm.isNotificationPolicyAccessGranted();
                        nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
                    }
                } catch (Throwable t) {
                    log(ctx, "关闭免打扰失败: " + t);
                }
                boolean ringerSet = false;
                try {
                    am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
                    ringerSet = true;
                } catch (Throwable t) {
                    log(ctx, "setRingerMode 失败: " + t);
                }
                int alertBefore = alertSlider(ctx);
                if (alertBefore != 3 && alertBefore != -1) {
                    Shell.Result r = Shell.exec("su", "-c",
                            "settings put global alert_slider_mode 3");
                    log(ctx, "alert_slider_mode 3 结果=" + r.ok
                            + (r.ok ? "" : " " + cut(r.out)));
                    try {
                        am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
                    } catch (Throwable ignored) {
                    }
                }
                raiseVolume(ctx, am, AudioManager.STREAM_RING, MIN_VOLUME_PERCENT);
                raiseVolume(ctx, am, AudioManager.STREAM_MUSIC, MIN_VOLUME_PERCENT);
                int ringAfter = am.getStreamVolume(AudioManager.STREAM_RING);
                int mediaAfter = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                log(ctx, "已切换微信来电响铃"
                        + " ringer:" + snapshot.ringerMode + "→" + am.getRingerMode()
                        + " ring:" + ringBefore + "→" + ringAfter
                        + " media:" + mediaBefore + "→" + mediaAfter
                        + " alert:" + alertBefore + "→" + alertSlider(ctx)
                        + " policy=" + policyOk + " ringerSet=" + ringerSet);
            } catch (Throwable t) {
                log(ctx, "切换响铃异常: " + t);
            }
        }
    }

    private static void raiseVolume(Context ctx, AudioManager am, int stream, int percent) {
        try {
            int max = am.getStreamMaxVolume(stream);
            if (max <= 0) return;
            int target = Math.round(max * percent / 100f);
            int cur = am.getStreamVolume(stream);
            if (cur < target) {
                am.setStreamVolume(stream, target, 0);
            }
        } catch (Throwable t) {
            log(ctx, "提高音量失败 stream=" + stream + " " + t);
        }
    }

    private static void restore(Context ctx) {
        if (ctx == null) return;
        synchronized (LOCK) {
            try {
                Snapshot s = snapshot;
                if (s == null) return;
                AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
                NotificationManager nm = (NotificationManager) ctx.getSystemService(
                        Context.NOTIFICATION_SERVICE);
                if (am != null) {
                    int mode = am.getMode();
                    if (mode == AudioManager.MODE_RINGTONE || mode == AudioManager.MODE_IN_CALL) {
                        if (restoreRetries++ < 24) {
                            log(ctx, "系统通话中，延后恢复（" + restoreRetries + "/24）");
                            MAIN.postDelayed(() -> WORKER.execute(() -> restore(ctx)), 5000);
                            return;
                        }
                    }
                    try {
                        am.setRingerMode(s.ringerMode);
                    } catch (Throwable t) {
                        log(ctx, "恢复 ringerMode 失败: " + t);
                    }
                    if (s.alertSlider > 0 && alertSlider(ctx) != s.alertSlider) {
                        Shell.Result r = Shell.exec("su", "-c",
                                "settings put global alert_slider_mode " + s.alertSlider);
                        log(ctx, "恢复 alert_slider_mode=" + s.alertSlider
                                + " 结果=" + r.ok);
                    }
                }
                if (nm != null) {
                    try {
                        nm.setInterruptionFilter(s.zenFilter);
                    } catch (Throwable t) {
                        log(ctx, "恢复免打扰失败: " + t);
                    }
                }
                log(ctx, "恢复完成 ringer=" + s.ringerMode
                        + " zen=" + s.zenFilter + " alert=" + s.alertSlider
                        + "（音量保持当前值，不恢复）");
                snapshot = null;
                restoreRetries = 0;
            } catch (Throwable t) {
                log(ctx, "恢复异常: " + t);
            }
        }
    }

    private static int alertSlider(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    "alert_slider_mode", -1);
        } catch (Throwable t) {
            return -1;
        }
    }

    static void log(Context ctx, String msg) {
        try {
            Diag.log(ctx, LOG_FILE, TAG, msg);
        } catch (Throwable ignored) {
        }
    }
}
