package com.xiaobu.condition;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.PowerManager;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 模块入口（libxposed API 102，匹配 LSPosed 2.2.2）。
 *
 * 执行侧多道拦截（任一命中即生效）：
 *   1) defpackage.tr#i(int)                     —— 触发收敛/入队前的 canRun 判定
 *   2) defpackage.e16#a(List ids, boolean)      —— 自动指令入队 WorkManager 前
 *   3) defpackage.lw5#B(List ids, String, ..)   —— WorkManager 真正执行前的最终入口
 *   4) defpackage.lw5#C / #D                    —— 手动「立即执行」的单条入口
 *
 * 编辑页注入：
 *   com.coloros.shortcuts.ui.my.auto.edit.BaseEditAutoShortcutActivity#onCreate(Bundle)
 *
 * 条件按单条指令 id 存储；配置界面与执行钩子都在小布进程内，读写同一个文件。
 */
public class HookEntry extends XposedModule {

    public static final String TARGET_PKG = "com.coloros.shortcuts";
    private static final String EDIT_ACTIVITY =
            "com.coloros.shortcuts.ui.my.auto.edit.BaseEditAutoShortcutActivity";

    private volatile ConditionStore store;
    private volatile ClassLoader appClassLoader;

    @Override
    public void onPackageReady(XposedModuleInterface.PackageReadyParam param) {
        String pkg = param.getPackageName();
        if (!TARGET_PKG.equals(pkg)) return;
        Log.i(Config.TAG, "module loaded for " + pkg);

        appClassLoader = param.getClassLoader();
        store = new ConditionStore(currentAppContext());
        Context bootCtx = currentAppContext();
        Diag.log(bootCtx, "BOOT", "v4.4 pid=" + android.os.Process.myPid()
                + " proc=" + processName(bootCtx)
                + " app=" + appVersion(bootCtx)
                + " clsLoader=" + (appClassLoader != null));

        hookE16Enqueue();
        hookLw5Execute();
        hookLw5OneKey();
        hookTrCanRun();
        hookDiagnostics();
        hookEditPage(appClassLoader);

        // 把各入口类/方法是否存在也记一笔（真机排查用）
        Diag.log(bootCtx, "BOOT", "classes: e16=" + (findClass("defpackage.e16") != null)
                + " lw5=" + (findClass("defpackage.lw5") != null)
                + " tr=" + (findClass("defpackage.tr") != null)
                + " storeFile=" + (store != null && store.getFile() != null
                ? (store.getFile().exists() + ":" + store.getFile().length() + ":" + store.getFile().getAbsolutePath())
                : "null"));

        // 保留一条标记，便于区分 3.6 与 3.7
        Diag.log(bootCtx, "BOOT", "resolve-ok");
    }

    /** 目标 App 版本名，用于判断是否仍是我们适配的 17.8.0。 */
    static String appVersion(Context ctx) {
        try {
            Context c = ctx != null ? ctx : null;
            if (c == null) return "?";
            return c.getPackageManager().getPackageInfo(TARGET_PKG, 0).versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String processName(Context ctx) {
        try {
            if (ctx != null) {
                String p = ctx.getPackageName() != null
                        ? android.app.Application.getProcessName() : null;
                if (p != null) return p;
            }
        } catch (Throwable ignored) {
        }
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method m = at.getDeclaredMethod("currentProcessName");
            m.setAccessible(true);
            Object p = m.invoke(null);
            if (p != null) return String.valueOf(p);
        } catch (Throwable ignored) {
        }
        return "?";
    }

    // ———————————————————— ① 入队入口 e16.a(List, boolean) ————————————————————

    private void hookE16Enqueue() {
        try {
            Class<?> cls = findClass("defpackage.e16");
            Method target = findMethodExact(cls, "a", new Class<?>[]{List.class, boolean.class});
            if (target == null) {
                Log.e(Config.TAG, "未找到 defpackage.e16#a(List,boolean)");
                return;
            }
            hook(target).intercept(chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    Object arg0 = args.get(0);
                    if (!(arg0 instanceof List)) return chain.proceed();

                    List<?> ids = (List<?>) arg0;
                    ProbeCache cache = new ProbeCache();
                    Diag.log(currentAppContext(), "HIT", "e16.a ids=" + ids + " conds=" + condSummary(ids));
                    List<Object> kept = filterIds(ids, "e16.a", cache);
                    if (kept.size() == ids.size()) return chain.proceed();
                    if (kept.isEmpty()) {
                        Log.i(Config.TAG, "[e16.a] 全部被拦截，放弃入队 ids=" + ids);
                        return null; // 原方法 void
                    }
                    Object[] newArgs = new Object[]{kept, args.get(1)};
                    Log.i(Config.TAG, "[e16.a] 过滤后放行 " + kept.size() + "/" + ids.size());
                    return chain.proceed(newArgs);
                } catch (Throwable t) {
                    Log.e(Config.TAG, "[e16.a] hook 异常（放行）", t);
                    return chain.proceed();
                }
            });
            Log.i(Config.TAG, "hooked e16.a OK");
            Diag.log(currentAppContext(), "HOOK", "e16.a OK");
        } catch (Throwable t) {
            Log.e(Config.TAG, "hook e16 失败", t);
            Diag.log(currentAppContext(), "HOOK", "e16.a FAIL " + t);
        }
    }

    // ———————————————————— ② 执行入口 lw5.B(List, String, boolean) ————————————————————

    private void hookLw5Execute() {
        try {
            Class<?> cls = findClass("defpackage.lw5");
            Method target = findMethodExact(cls, "B",
                    new Class<?>[]{List.class, String.class, boolean.class});
            if (target == null) {
                Log.e(Config.TAG, "未找到 defpackage.lw5#B(List,String,boolean)");
                return;
            }
            hook(target).intercept(chain -> {
                try {
                    List<Object> args = chain.getArgs();
                    Object arg0 = args.get(0);
                    if (!(arg0 instanceof List)) return chain.proceed();
                    List<?> ids = (List<?>) arg0;
                    ProbeCache cache = new ProbeCache();
                    Diag.log(currentAppContext(), "HIT", "lw5.B ids=" + ids + " conds=" + condSummary(ids));
                    List<Object> kept = filterIds(ids, "lw5.B", cache);
                    if (kept.size() == ids.size()) return chain.proceed();
                    if (kept.isEmpty()) {
                        Log.i(Config.TAG, "[lw5.B] 全部被拦截，不执行 ids=" + ids);
                        return null; // 原方法 void
                    }
                    Object[] newArgs = new Object[]{kept, args.get(1), args.get(2)};
                    Log.i(Config.TAG, "[lw5.B] 过滤后放行 " + kept.size() + "/" + ids.size());
                    return chain.proceed(newArgs);
                } catch (Throwable t) {
                    Log.e(Config.TAG, "[lw5.B] hook 异常（放行）", t);
                    return chain.proceed();
                }
            });
            Log.i(Config.TAG, "hooked lw5.B OK");
            Diag.log(currentAppContext(), "HOOK", "lw5.B OK");
        } catch (Throwable t) {
            Log.e(Config.TAG, "hook lw5.B 失败", t);
            Diag.log(currentAppContext(), "HOOK", "lw5.B FAIL " + t);
        }
    }

    // ———————————————————— ③ 手动单条执行 lw5.C(int, Context, String) / lw5.D(Shortcut, String) ————————————————————

    private void hookLw5OneKey() {
        try {
            Class<?> cls = findClass("defpackage.lw5");
            if (cls == null) return;
            // C: 返回 boolean
            Method c = findMethodExact(cls, "C",
                    new Class<?>[]{int.class, Context.class, String.class});
            if (c != null && c.getReturnType() == boolean.class) {
                hook(c).intercept(chain -> {
                    try {
                        int id = ((Number) chain.getArgs().get(0)).intValue();
                        Diag.log(currentAppContext(), "HIT", "lw5.C id=" + id);
                        ProbeCache cache = new ProbeCache();
                        String reason = blockedReason(id, "lw5.C", cache);
                        if (reason != null) {
                            Log.i(Config.TAG, "[lw5.C] 拦截指令 #" + id + " 原因=" + reason);
                            return Boolean.FALSE;
                        }
                    } catch (Throwable t) {
                        Log.e(Config.TAG, "[lw5.C] hook 异常（放行）", t);
                    }
                    return chain.proceed();
                });
                Log.i(Config.TAG, "hooked lw5.C OK");
                Diag.log(currentAppContext(), "HOOK", "lw5.C OK");
            }
            // D: (Shortcut, String) 返回 boolean
            Method d = findMethodByArity(cls, "D", 2);
            if (d != null && d.getReturnType() == boolean.class) {
                hook(d).intercept(chain -> {
                    try {
                        Object shortcut = chain.getArgs().get(0);
                        int id = shortcutIdOf(shortcut);
                        Diag.log(currentAppContext(), "HIT", "lw5.D id=" + id);
                        if (id > 0) {
                            ProbeCache cache = new ProbeCache();
                            String reason = blockedReason(id, "lw5.D", cache);
                            if (reason != null) {
                                Log.i(Config.TAG, "[lw5.D] 拦截指令 #" + id + " 原因=" + reason);
                                return Boolean.FALSE;
                            }
                        }
                    } catch (Throwable t) {
                        Log.e(Config.TAG, "[lw5.D] hook 异常（放行）", t);
                    }
                    return chain.proceed();
                });
                Log.i(Config.TAG, "hooked lw5.D OK");
                Diag.log(currentAppContext(), "HOOK", "lw5.D OK");
            }
        } catch (Throwable t) {
            Log.e(Config.TAG, "hook lw5.C/D 失败", t);
            Diag.log(currentAppContext(), "HOOK", "lw5.CD FAIL " + t);
        }
    }

    // ———————————————————— ④ 入队前判定 tr.i(int) ————————————————————

    private void hookTrCanRun() {
        try {
            Class<?> trCls = findClass("defpackage.tr");
            Method target = findMethodExact(trCls, "i", new Class<?>[]{int.class});
            if (target == null || target.getReturnType() != boolean.class) {
                Diag.log(currentAppContext(), "HOOK", "tr.i MISSING");
                return;
            }
            hook(target).intercept(chain -> {
                try {
                    int id = ((Number) chain.getArgs().get(0)).intValue();
                    Diag.log(currentAppContext(), "HIT", "tr.i id=" + id);
                    ProbeCache cache = new ProbeCache();
                    String reason = blockedReason(id, "tr.i", cache);
                    if (reason != null) {
                        Log.i(Config.TAG, "[tr.i] 拦截指令 #" + id + " 原因=" + reason);
                        return Boolean.FALSE;
                    }
                } catch (Throwable t) {
                    Log.e(Config.TAG, "[tr.i] hook 异常（放行）", t);
                }
                return chain.proceed();
            });
            Log.i(Config.TAG, "hooked tr.i OK");
            Diag.log(currentAppContext(), "HOOK", "tr.i OK");
        } catch (Throwable t) {
            Log.e(Config.TAG, "hook tr.i 失败", t);
            Diag.log(currentAppContext(), "HOOK", "tr.i FAIL " + t);
        }
    }

    // ———————————————————— 诊断：只记录轨迹，不改变行为 ————————————————————

    private void hookDiagnostics() {
        // tr.e(Bundle)：触发管理入口（AppDataProvider / 场景服务都会调用）
        try {
            Class<?> tr = findClass("defpackage.tr");
            final Method e = findMethodExact(tr, "e", new Class<?>[]{Bundle.class});
            if (e != null) {
                hook(e).intercept(chain -> {
                    try {
                        Bundle b = (Bundle) chain.getArgs().get(0);
                        Diag.log(currentAppContext(), "HIT", "tr.e keys="
                                + (b == null ? "null" : b.keySet())
                                + " ids=" + (b == null ? null : b.getIntegerArrayList("shortcutIds")));
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                Diag.log(currentAppContext(), "HOOK", "tr.e(diag) OK");
            }
        } catch (Throwable t) {
            Diag.log(currentAppContext(), "HOOK", "tr.e(diag) FAIL " + t);
        }

        // 场景服务 ws6.handleBundle(int, Bundle)
        try {
            Class<?> ws6 = findClass("defpackage.ws6");
            final Method hb = findMethodByArity(ws6, "handleBundle", 2);
            if (hb != null) {
                hook(hb).intercept(chain -> {
                    try {
                        Diag.log(currentAppContext(), "HIT", "ws6.handleBundle arg1="
                                + chain.getArgs().get(1));
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                Diag.log(currentAppContext(), "HOOK", "ws6.handleBundle(diag) OK");
            }
        } catch (Throwable t) {
            Diag.log(currentAppContext(), "HOOK", "ws6.handleBundle(diag) FAIL " + t);
        }

        // 小布对外 ContentProvider.call(String, String, Bundle)（可能由系统/语音跨进程调用）
        try {
            Class<?> provider = findClass("com.coloros.shortcuts.framework.db.AppDataProvider");
            final Method call = findMethodExact(provider, "call",
                    new Class<?>[]{String.class, String.class, Bundle.class});
            if (call != null) {
                hook(call).intercept(chain -> {
                    try {
                        Diag.log(currentAppContext(), "HIT", "AppDataProvider.call method="
                                + chain.getArgs().get(1) + " args=" + chain.getArgs().get(2));
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                Diag.log(currentAppContext(), "HOOK", "AppDataProvider.call(diag) OK");
            }
        } catch (Throwable t) {
            Diag.log(currentAppContext(), "HOOK", "AppDataProvider.call(diag) FAIL " + t);
        }

        // WorkManager worker 实际运行点
        try {
            Class<?> worker = findClass("com.coloros.shortcuts.framework.service.AutoShortcutWorker");
            final Method doWork = findMethodByArity(worker, "doWork", 0);
            if (doWork != null) {
                hook(doWork).intercept(chain -> {
                    try {
                        Object thisObj = chain.getThisObject();
                        Object input = null;
                        try {
                            Method gi = thisObj.getClass().getMethod("getInputData");
                            input = gi.invoke(thisObj);
                        } catch (Throwable ignored) {
                        }
                        Diag.log(currentAppContext(), "HIT", "AutoShortcutWorker.doWork input=" + input);
                    } catch (Throwable ignored) {
                    }
                    return chain.proceed();
                });
                Diag.log(currentAppContext(), "HOOK", "AutoShortcutWorker.doWork(diag) OK");
            }
        } catch (Throwable t) {
            Diag.log(currentAppContext(), "HOOK", "AutoShortcutWorker.doWork(diag) FAIL " + t);
        }
    }

    // ———————————————————— 公共过滤逻辑 ————————————————————

    /** 一次钩子调用内共享的前台探测结果（同一批 ids 只探一次）。 */
    private static final class ProbeCache {
        ForegroundApp.Probe probe;
    }

    /** 对 id 判定是否需要拦截；返回原因（非 null 表示拦截）。只读日志，不给 UI 用。 */
    private String blockedReason(int id, String where, ProbeCache cache) {
        ensureStore();
        Config cond = store.get(id);
        if (cond == null || !cond.enabled) return null;

        boolean needFg = (cond.blacklistEnabled && !cond.blacklistApps.isEmpty())
                || (cond.whitelistEnabled && !cond.whitelistApps.isEmpty())
                || (cond.blacklistEnabled && cond.blockWhenUnknown)
                || (cond.whitelistEnabled && cond.blockWhenUnknown);
        if (needFg && cache.probe == null) {
            cache.probe = ForegroundApp.probe(classLoaderOf(currentAppContext()), 4);
        }
        java.util.Set<String> fg = new java.util.HashSet<>();
        if (cache.probe != null) fg.addAll(cache.probe.pkgs);

        Context ctx = currentAppContext();
        String reason = cond.check(fg, isScreenOn(ctx), isLocked(ctx),
                Config.currentMinute(), isCharging(ctx));
        Log.i(Config.TAG, "[" + where + "] #" + id
                + " enabled=" + cond.enabled
                + " bl=" + (cond.blacklistEnabled ? cond.blacklistApps : "-")
                + " wl=" + (cond.whitelistEnabled ? cond.whitelistApps : "-")
                + " 前台=" + (cache.probe == null ? "未探测" : cache.probe.describeShort())
                + " => " + (reason == null ? "放行" : "拦截(" + reason + ")"));
        writeLastCheck(where, id, cond, cache.probe, reason);
        return reason;
    }

    private boolean isLocked(Context ctx) {
        try {
            Context c = ctx != null ? ctx : currentAppContext();
            if (c == null) return false;
            android.app.KeyguardManager km =
                    (android.app.KeyguardManager) c.getSystemService(Context.KEYGUARD_SERVICE);
            return km != null && km.isKeyguardLocked();
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean isCharging(Context ctx) {
        try {
            Context c = ctx != null ? ctx : currentAppContext();
            if (c == null) return false;
            android.os.BatteryManager bm = (android.os.BatteryManager)
                    c.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int status = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_STATUS);
                if (status == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                        || status == android.os.BatteryManager.BATTERY_STATUS_FULL) {
                    return true;
                }
                if (status == android.os.BatteryManager.BATTERY_STATUS_DISCHARGING) return false;
            }
            android.content.Intent it = c.registerReceiver(null,
                    new android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED));
            if (it != null) {
                int s = it.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1);
                return s == android.os.BatteryManager.BATTERY_STATUS_CHARGING
                        || s == android.os.BatteryManager.BATTERY_STATUS_FULL;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 把最近一次判定写到小布私有目录，供编辑页诊断区直接显示。 */
    private void writeLastCheck(String where, int id, Config cond,
                                ForegroundApp.Probe probe, String reason) {
        try {
            if (store == null || store.getFile().getParentFile() == null) return;
            java.io.File f = new java.io.File(store.getFile().getParentFile(), "xb_last_check.txt");
            String line = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA)
                    .format(new java.util.Date())
                    + " " + where + " #" + id
                    + " apps=" + cond.blacklistApps
                    + " 前台=" + (probe == null ? "无" : probe.describeShort())
                    + " => " + (reason == null ? "放行" : "拦截(" + reason + ")");
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false)) {
                fos.write(line.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
        }
    }

    private String condSummary(List<?> ids) {
        try {
            ensureStore();
            StringBuilder sb = new StringBuilder();
            for (Object o : ids) {
                int id = ((Number) o).intValue();
                Config c = store.get(id);
                sb.append(id).append(":").append(c.enabled ? "on" : "off");
                if (!c.blacklistApps.isEmpty()) sb.append(c.blacklistApps);
                sb.append(" ");
            }
            sb.append("file=").append(store.getFile().exists() ? store.getFile().length() : -1);
            return sb.toString();
        } catch (Throwable t) {
            return "err:" + t;
        }
    }

    private List<Object> filterIds(List<?> ids, String where, ProbeCache cache) {
        List<Object> kept = new ArrayList<>();
        for (Object o : ids) {
            int id;
            try {
                id = ((Number) o).intValue();
            } catch (Throwable t) {
                kept.add(o);
                continue;
            }
            String reason = blockedReason(id, where, cache);
            if (reason == null) kept.add(o);
        }
        return kept;
    }

    private static int shortcutIdOf(Object shortcut) {
        if (shortcut == null) return 0;
        try {
            Field f = shortcut.getClass().getDeclaredField("id");
            f.setAccessible(true);
            Object v = f.get(shortcut);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        try {
            Method m = shortcut.getClass().getMethod("getId");
            Object v = m.invoke(shortcut);
            if (v instanceof Number) return ((Number) v).intValue();
        } catch (Throwable ignored) {
        }
        return 0;
    }

    // ———————————————————— 编辑页注入 ————————————————————

    private void hookEditPage(ClassLoader cl) {
        try {
            Class<?> editCls = Class.forName(EDIT_ACTIVITY, false, cl);
            Method onCreate = findMethodExact(editCls, "onCreate", new Class<?>[]{Bundle.class});
            if (onCreate == null) {
                Log.w(Config.TAG, "未找到编辑页 onCreate，跳过 UI 注入");
                return;
            }
            hook(onCreate).intercept(chain -> {
                Object result = chain.proceed(); // 先让页面正常构建完成
                try {
                    Object thisObj = chain.getThisObject();
                    if (!(thisObj instanceof Activity)) return result;
                    Activity activity = (Activity) thisObj;
                    int shortcutId = activity.getIntent().getIntExtra("key_shortcut_id", 0);
                    ensureStore();
                    EditPageInjector.inject(activity, shortcutId, store);
                } catch (Throwable t) {
                    Log.e(Config.TAG, "编辑页注入异常", t);
                }
                return result;
            });
            Log.i(Config.TAG, "hooked 编辑页 onCreate OK");
        } catch (Throwable t) {
            Log.e(Config.TAG, "编辑页 hook 失败: " + t.getMessage());
        }
    }

    // ———————————————————— 基础工具 ————————————————————

    private void ensureStore() {
        if (store == null) {
            synchronized (this) {
                if (store == null) store = new ConditionStore(currentAppContext());
            }
        } else {
            store.reload();
        }
    }

    private ClassLoader classLoaderOf(Context ctx) {
        if (appClassLoader != null) return appClassLoader;
        if (ctx != null && ctx.getClassLoader() != null) return ctx.getClassLoader();
        return HookEntry.class.getClassLoader();
    }

    private boolean isScreenOn(Context ctx) {
        try {
            Context c = ctx != null ? ctx : currentAppContext();
            if (c == null) return true;
            PowerManager pm = (PowerManager) c.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return true;
            return pm.isInteractive();
        } catch (Throwable t) {
            return true;
        }
    }

    private Context currentAppContext() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method gac = at.getDeclaredMethod("currentApplication");
            gac.setAccessible(true);
            return (android.app.Application) gac.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 小布 17.8.0 里 e16 / lw5 / tr 这些混淆类是「默认包」类（无包名）。
     * jadx 只是把默认包类摆进 defpackage/ 目录并加了 package defpackage，真实类名没有前缀，
     * 所以两种写法都要试。
     */
    private Class<?> findClass(String name) {
        ClassLoader cl = appClassLoader != null ? appClassLoader : HookEntry.class.getClassLoader();
        String[] candidates;
        final String fakePrefix = "defpackage.";
        if (name.startsWith(fakePrefix)) {
            candidates = new String[]{name.substring(fakePrefix.length()), name};
        } else if (name.indexOf('.') < 0) {
            candidates = new String[]{name, fakePrefix + name};
        } else {
            candidates = new String[]{name};
        }
        for (String n : candidates) {
            try {
                return Class.forName(n, false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Method findMethodExact(Class<?> cls, String methodName, Class<?>[] params) {
        if (cls == null) return null;
        try {
            Class<?> c = cls;
            while (c != null) {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(methodName)
                            && java.util.Arrays.equals(m.getParameterTypes(), params)) {
                        m.setAccessible(true);
                        return m;
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable t) {
            Log.w(Config.TAG, "findMethod " + methodName + ": " + t.getMessage());
        }
        return null;
    }

    private static Method findMethodByArity(Class<?> cls, String methodName, int arity) {
        if (cls == null) return null;
        try {
            Class<?> c = cls;
            while (c != null) {
                for (Method m : c.getDeclaredMethods()) {
                    if (m.getName().equals(methodName)
                            && m.getParameterTypes().length == arity) {
                        m.setAccessible(true);
                        return m;
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable t) {
            Log.w(Config.TAG, "findMethodByArity " + methodName + ": " + t.getMessage());
        }
        return null;
    }
}
