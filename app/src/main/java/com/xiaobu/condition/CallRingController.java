package com.xiaobu.condition;

import android.app.NotificationManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 来电自动响铃 —— 运行在小布进程内。
 *
 * 复用 小布 自带的「来电」触发（ShortcutTrigger.specId == 10015）：
 * 在 lw5.B 执行指令前，如果这条指令挂了启用的来电响铃配置：
 *   1) 读取当前通话状态与来电号码（root: dumpsys telephony.registry；读不到则退化为只看状态）；
 *   2) 号码命中名单（或未指定联系人）→ 强制切到响铃模式、关掉免打扰，再放行指令，
 *      音量由小布「就」里自带的铃声音量 / 媒体音量任务调节；
 *   3) 号码不在名单 → 返回 true（跳过本次指令）；
 *   4) 挂断（PHONE_STATE=IDLE）后恢复来电前的模式、免打扰与音量。
 */
final class CallRingController {

    static final int CALL_TRIGGER_SPEC_ID = 10015;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static BroadcastReceiver receiver;
    private static Context appCtx;

    private static final class Snapshot {
        final int ringerMode;
        final int ringVol;
        final int mediaVol;
        final int zenFilter;
        final int alertSlider;
        final boolean restore;

        Snapshot(int ringerMode, int ringVol, int mediaVol, int zenFilter, int alertSlider, boolean restore) {
            this.ringerMode = ringerMode;
            this.ringVol = ringVol;
            this.mediaVol = mediaVol;
            this.zenFilter = zenFilter;
            this.alertSlider = alertSlider;
            this.restore = restore;
        }
    }

    private static volatile Snapshot snapshot;

    private CallRingController() {
    }

    /** 在小布进程启动时调用一次：注册通话状态广播，用于挂断后恢复。 */
    static void init(Context ctx) {
        if (ctx == null || receiver != null) return;
        try {
            appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        if (intent == null) return;
                        String state = intent.getStringExtra(TelephonyManager.EXTRA_STATE);
                        if (TelephonyManager.EXTRA_STATE_RINGING.equals(state)) {
                            // 来电响铃瞬间就在后台预取号码，避免指令执行时在主线程等 root
                            prefetchRegistry(appCtx);
                        } else if (TelephonyManager.EXTRA_STATE_IDLE.equals(state)) {
                            lastReg = null;
                            lastRegAt = 0;
                            // 等系统通话状态稳定后再恢复
                            MAIN.postDelayed(() -> {
                                try {
                                    if (snapshot != null && !isRinging(appCtx)) restoreIfNeeded(appCtx);
                                } catch (Throwable ignored) {
                                }
                            }, 1200);
                        }
                    } catch (Throwable t) {
                        Log.w(Config.TAG, "call state receiver error", t);
                    }
                }
            };
            IntentFilter f = new IntentFilter(TelephonyManager.ACTION_PHONE_STATE_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                appCtx.registerReceiver(receiver, f, Context.RECEIVER_EXPORTED);
            } else {
                appCtx.registerReceiver(receiver, f);
            }
            Log.i(Config.TAG, "CallRing receiver registered");
        } catch (Throwable t) {
            Log.w(Config.TAG, "CallRing receiver register fail: " + t);
        }
    }

    // ———————————————————— 指令执行前判断 ————————————————————

    /**
     * 来电指令执行前：
     *   - 仅处理「来电(ringing)」触发的指令；
     *   - 指定了联系人名单且来电号码不在名单内 → 返回 true 跳过本次指令；
     *   - 命中（或未指定联系人）→ 强制切响铃 + 关免打扰，再放行指令自身任务
     *     （「就」里的铃声音量 / 媒体音量由小布原生任务调节，本模块不再改音量）。
     *
     * @return true 表示本次这条指令应被跳过；false 表示放行。
     */
    static boolean handleBeforeExecute(Context ctx, ClassLoader cl, int id, CallRingStore store) {
        try {
            if (ctx == null) return false;
            if (!hasRingingCallTrigger(cl, id)) return false;

            RegistryInfo info = readRegistry(ctx);
            if (info.state != TelephonyManager.CALL_STATE_RINGING) {
                // 未接来电触发 / 手动执行 / 状态未知：不介入，按原逻辑执行
                return false;
            }
            CallRingConfig cfg = store != null ? store.get(id) : new CallRingConfig();
            if (cfg.contacts != null && !cfg.contacts.isEmpty()) {
                boolean hit = false;
                for (String num : info.numbers) {
                    if (cfg.matches(num)) {
                        hit = true;
                        break;
                    }
                }
                if (!hit) {
                    Diag.log(ctx, "CALL", "来电 #" + id + " 号码=" + info.maskedNumbers()
                            + " 不在名单(" + cfg.contacts.size() + "人) → 跳过本次指令");
                    return true;
                }
            }
            apply(ctx, info, id);
            return false;
        } catch (Throwable t) {
            Diag.log(ctx, "CALL", "执行前判断异常（放行）: " + t);
            return false;
        }
    }

    /** 这条自动指令是否由「来电(ringing)」触发（specId 10015，非未接来电）。 */
    static boolean hasRingingCallTrigger(ClassLoader cl, int shortcutId) {
        try {
            Object shortcut = shortcutOf(cl, shortcutId);
            if (shortcut == null) return false;
            Object triggers = null;
            try {
                Method m = shortcut.getClass().getMethod("getTriggers");
                m.setAccessible(true);
                triggers = m.invoke(shortcut);
            } catch (Throwable ignored) {
                triggers = getField(shortcut, "_triggers");
            }
            if (!(triggers instanceof List)) return false;
            for (Object t : (List<?>) triggers) {
                if (t == null) continue;
                if (!isCallTriggerEntity(t)) continue;
                Object v = getField(t, "configSettingValue");
                if (v == null) return true; // 未设置 = 默认第一项「来电」
                Object val = getField(v, "value");
                if (val instanceof String && "missed".equals(val)) continue;
                Object idx = getField(v, "index");
                if (idx instanceof Number && ((Number) idx).intValue() == 1) continue;
                return true;
            }
        } catch (Throwable t) {
            Log.w(Config.TAG, "hasRingingCallTrigger error: " + t);
        }
        return false;
    }

    private static boolean isCallTriggerEntity(Object t) {
        Object sid = getField(t, "specId");
        if (sid instanceof Number) return ((Number) sid).intValue() == CALL_TRIGGER_SPEC_ID;
        Object spec = getField(t, "spec");
        if (spec != null) {
            Object id = getField(spec, "id");
            if (id instanceof Number) return ((Number) id).intValue() == CALL_TRIGGER_SPEC_ID;
        }
        return false;
    }

    private static Object getField(Object obj, String name) {
        Class<?> c = obj.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(obj);
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
        }
        return null;
    }

    /** 从小布的 ShortcutRepo 取单条指令对象：wx5.j.c().B(id)。 */
    private static Object shortcutOf(ClassLoader cl, int shortcutId) {
        try {
            Class<?> wx5 = findClass(cl, "wx5");
            if (wx5 == null) return null;
            Field jf = wx5.getDeclaredField("j");
            jf.setAccessible(true);
            Object a = jf.get(null);
            if (a == null) return null;
            Method c = a.getClass().getDeclaredMethod("c");
            c.setAccessible(true);
            Object mgr = c.invoke(a);
            if (mgr == null) return null;
            Method b = mgr.getClass().getDeclaredMethod("B", int.class);
            b.setAccessible(true);
            return b.invoke(mgr, shortcutId);
        } catch (Throwable t) {
            Log.w(Config.TAG, "shortcutOf error: " + t);
            return null;
        }
    }

    private static Class<?> findClass(ClassLoader cl, String name) {
        ClassLoader loader = cl != null ? cl : CallRingController.class.getClassLoader();
        String[] names = {name, "defpackage." + name};
        for (String n : names) {
            try {
                return Class.forName(n, false, loader);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    // ———————————————————— 通话状态 / 来电号码 ————————————————————

    private static final class RegistryInfo {
        int state = -1;
        final java.util.List<String> numbers = new java.util.ArrayList<>();

        String maskedNumbers() {
            if (numbers.isEmpty()) return "未读到";
            StringBuilder sb = new StringBuilder();
            for (String n : numbers) {
                if (sb.length() > 0) sb.append("/");
                sb.append(CallRingConfig.mask(n));
            }
            return sb.toString();
        }
    }

    private static volatile long lastRegAt = 0;
    private static volatile RegistryInfo lastReg;
    private static volatile boolean regLoading = false;
    private static final Object REG_LOCK = new Object();

    private static void prefetchRegistry(Context ctx) {
        new Thread(() -> {
            try {
                loadRegistry(ctx, true);
            } catch (Throwable ignored) {
            }
        }, "xb-call-prefetch").start();
    }

    private static RegistryInfo readRegistry(Context ctx) {
        RegistryInfo cached = lastReg;
        boolean onMain = Looper.myLooper() == Looper.getMainLooper();
        if (cached != null && System.currentTimeMillis() - lastRegAt < 4000) return cached;
        if (regLoading) {
            if (onMain) return fallbackTmAware(ctx, cached);
            synchronized (REG_LOCK) {
                try {
                    REG_LOCK.wait(900);
                } catch (InterruptedException ignored) {
                }
            }
            cached = lastReg;
            if (cached != null) return cached;
        }
        if (onMain) return fallbackTmAware(ctx, cached);
        return loadRegistry(ctx, false);
    }

    /** 主线程不能等 root：用 TelephonyManager 状态 + 已有缓存号码。 */
    private static RegistryInfo fallbackTmAware(Context ctx, RegistryInfo cached) {
        RegistryInfo info = new RegistryInfo();
        if (cached != null) {
            info.state = cached.state;
            info.numbers.addAll(cached.numbers);
        }
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null) {
                int st = tm.getCallState();
                if (st == TelephonyManager.CALL_STATE_RINGING) info.state = st;
                else if (info.state < 0) info.state = st;
            }
        } catch (Throwable ignored) {
        }
        return info;
    }

    private static RegistryInfo loadRegistry(Context ctx, boolean background) {
        synchronized (REG_LOCK) {
            regLoading = true;
        }
        RegistryInfo info = new RegistryInfo();
        try {
            String out = execRoot("dumpsys telephony.registry");
            if (out != null && !out.isEmpty()) {
                parseRegistry(out, info);
            }
        } catch (Throwable t) {
            Log.w(Config.TAG, "readRegistry error: " + t);
        }
        if (info.state < 0 || info.state == 0) {
            // 某些版本 dumpsys 字段不全，用 TelephonyManager 补状态
            try {
                TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
                if (tm != null && info.state < 0) info.state = tm.getCallState();
            } catch (Throwable ignored) {
            }
        }
        lastReg = info;
        lastRegAt = System.currentTimeMillis();
        synchronized (REG_LOCK) {
            regLoading = false;
            REG_LOCK.notifyAll();
        }
        return info;
    }

    /**
     * 从 dumpsys telephony.registry 中解析 mCallState 与 mCallIncomingNumber。
     * 多卡时可能有多组 PhoneState，把所有非空来电号码都收集起来（匹配任一即可）。
     */
    private static void parseRegistry(String out, RegistryInfo info) {
        String[] lines = out.split("\n");
        int state = -1;
        for (String raw : lines) {
            String line = raw.trim();
            int ci = line.indexOf("mCallState=");
            if (ci >= 0) {
                int st = parseIntPrefix(line.substring(ci + "mCallState=".length()).trim());
                if (st == TelephonyManager.CALL_STATE_RINGING) {
                    state = st; // 响铃优先
                } else if (state != TelephonyManager.CALL_STATE_RINGING && st >= 0) {
                    state = st;
                }
                continue;
            }
            int ni = line.indexOf("mCallIncomingNumber=");
            if (ni >= 0) {
                String v = line.substring(ni + "mCallIncomingNumber=".length()).trim();
                if (v.startsWith("\"")) v = v.substring(1);
                if (v.endsWith("\"")) v = v.substring(0, v.length() - 1);
                v = v.trim();
                if (!v.isEmpty() && !"null".equalsIgnoreCase(v)
                        && !info.numbers.contains(v)
                        && CallRingConfig.normalize(v).length() >= 3) {
                    info.numbers.add(v);
                }
            }
        }
        if (state >= 0) info.state = state;
    }

    private static int parseIntPrefix(String v) {
        try {
            int end = 0;
            while (end < v.length() && (Character.isDigit(v.charAt(end)) || v.charAt(end) == '-')) end++;
            if (end == 0) return -1;
            return Integer.parseInt(v.substring(0, end));
        } catch (Throwable t) {
            return -1;
        }
    }

    private static boolean isRinging(Context ctx) {
        if (ctx == null) return false;
        try {
            TelephonyManager tm = (TelephonyManager) ctx.getSystemService(Context.TELEPHONY_SERVICE);
            if (tm != null && tm.getCallState() == TelephonyManager.CALL_STATE_RINGING) return true;
        } catch (Throwable ignored) {
        }
        return readRegistry(ctx).state == TelephonyManager.CALL_STATE_RINGING;
    }

    // ———————————————————— 音频切换与恢复 ————————————————————

    private static synchronized void apply(Context ctx, RegistryInfo info, int id) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
        if (am == null) return;
        try {
            int ringerBefore = am.getRingerMode();
            int ringVolBefore = am.getStreamVolume(AudioManager.STREAM_RING);
            int mediaVolBefore = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int zenBefore = 0;
            try {
                if (nm != null) zenBefore = nm.getCurrentInterruptionFilter();
            } catch (Throwable ignored) {
            }
            int alertBefore = alertSlider(ctx);
            if (snapshot == null) {
                snapshot = new Snapshot(ringerBefore, ringVolBefore, mediaVolBefore,
                        zenBefore, alertBefore, true);
            }

            boolean policyOk = ensureDndAccess(ctx, nm);
            boolean filterOk = false;
            if (nm != null) {
                try {
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALL);
                    filterOk = true;
                } catch (Throwable t) {
                    Log.w(Config.TAG, "setInterruptionFilter error: " + t);
                }
            }

            boolean ringerOk = false;
            try {
                am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
                ringerOk = true;
            } catch (Throwable t) {
                Log.w(Config.TAG, "setRingerMode error: " + t);
            }
            int alertAfter = alertSlider(ctx);
            if (alertAfter != 3 && alertAfter != -1) {
                // ColorOS 三态开关（alert_slider_mode: 1 静音 / 2 振动 / 3 响铃）兜底
                execRoot("settings put global alert_slider_mode 3");
                try {
                    am.setRingerMode(AudioManager.RINGER_MODE_NORMAL);
                } catch (Throwable ignored) {
                }
            }

            int ringerAfter = am.getRingerMode();
            int alertFinal = alertSlider(ctx);
            Diag.log(ctx, "CALL", "命中来电 #" + id + " 号码=" + info.maskedNumbers()
                    + " → 已切响铃，交由小布任务调音量"
                    + " ringer:" + ringerBefore + "→" + ringerAfter
                    + " alert:" + alertBefore + "→" + alertFinal
                    + " policy=" + policyOk + " filter=" + filterOk
                    + " ringerSet=" + ringerOk);
        } catch (Throwable t) {
            Diag.log(ctx, "CALL", "切换响铃异常: " + t);
        }
    }

    /**
     * 小布自己调 DND/音量前会给自己授予通知策略权限（见 xn.b），这里照做一遍；
     * 已授权时直接返回 true。
     */
    private static boolean ensureDndAccess(Context ctx, NotificationManager nm) {
        try {
            if (nm != null && nm.isNotificationPolicyAccessGranted()) return true;
        } catch (Throwable ignored) {
        }
        try {
            Class<?> cls = Class.forName("android.app.OplusNotificationManager");
            Object o = cls.newInstance();
            Method m = cls.getMethod("setNotificationListenerAccessGranted",
                    ComponentName.class, boolean.class, boolean.class);
            m.invoke(o, new ComponentName(HookEntry.TARGET_PKG, "a"), true, true);
        } catch (Throwable t) {
            Log.w(Config.TAG, "grant policy access error: " + t);
        }
        try {
            return nm != null && nm.isNotificationPolicyAccessGranted();
        } catch (Throwable t) {
            return false;
        }
    }

    private static int alertSlider(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(), "alert_slider_mode", -1);
        } catch (Throwable t) {
            return -1;
        }
    }

    private static synchronized void restoreIfNeeded(Context ctx) {
        Snapshot s = snapshot;
        if (s == null) return;
        if (!s.restore) {
            snapshot = null;
            Diag.log(ctx, "CALL", "通话结束：未开启恢复，保持当前模式");
            return;
        }
        try {
            AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (am != null) {
                try {
                    am.setRingerMode(s.ringerMode);
                } catch (Throwable t) {
                    Log.w(Config.TAG, "restore ringer error: " + t);
                }
                try {
                    am.setStreamVolume(AudioManager.STREAM_RING, s.ringVol, 0);
                } catch (Throwable t) {
                    Log.w(Config.TAG, "restore ring vol error: " + t);
                }
                try {
                    am.setStreamVolume(AudioManager.STREAM_MUSIC, s.mediaVol, 0);
                } catch (Throwable t) {
                    Log.w(Config.TAG, "restore media vol error: " + t);
                }
                if (s.alertSlider > 0 && alertSlider(ctx) != s.alertSlider) {
                    execRoot("settings put global alert_slider_mode " + s.alertSlider);
                }
            }
            if (nm != null) {
                try {
                    nm.setInterruptionFilter(s.zenFilter);
                } catch (Throwable ignored) {
                }
            }
            Diag.log(ctx, "CALL", "通话结束：已恢复 ringer=" + s.ringerMode
                    + " ringVol=" + s.ringVol + " mediaVol=" + s.mediaVol
                    + " zen=" + s.zenFilter + " alert=" + s.alertSlider);
        } catch (Throwable t) {
            Diag.log(ctx, "CALL", "恢复异常: " + t);
        } finally {
            snapshot = null;
        }
    }

    // ———————————————————— root 读取 ————————————————————

    private static String execRoot(String cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line).append('\n');
                }
            }
            boolean done = p.waitFor(6, TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return null;
            }
            return sb.toString();
        } catch (Throwable t) {
            Log.w(Config.TAG, "execRoot fail: " + t.getMessage());
            return null;
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
