package com.xiaobu.condition;

import android.app.ActivityManager;
import android.app.Application;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.Log;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;

/**
 * 前台应用包名检测。
 *
 * ColorOS 上有多条路，按「小布自己已经在用的」优先排序，任一拿到即停：
 *   1. OplusActivityManager#getRunningTasks(1).topActivity   ← 小布 BackgroundMemoryHelper 同款
 *   2. OplusActivityManager#getAllTopAppInfos()               ← OPlusKey 同款（小窗场景多条）
 *   3. OplusActivityManager#getRunningAppProcesses() 里 importance=FOREGROUND 的进程
 *   4. 系统 ActivityManager#getRunningTasks(1)
 *   5. UsageStatsManager 最近一个 ACTIVITY_RESUMED（需要 usage access，最后兜底）
 *
 * 每条策略的失败原因都记在 Probe.notes 里，UI 上直接可看，方便真机定位。
 */
public final class ForegroundApp {

    private static final String[] AM_CLASS_NAMES = {
            "android.app.OplusActivityManager",
            "android.app.OppoActivityManager",
            "android.app.ColorActivityManager",
    };

    private static final String[] PKG_FIELDS = {"topActivity", "packageName", "mPackageName"};

    /** 一次探测结果：包名列表 + 命中的策略 + 每一步的尝试记录。 */
    public static final class Probe {
        public final List<String> pkgs = new ArrayList<>();
        public String source = "none";
        public final List<String> notes = new ArrayList<>();

        public boolean ok() {
            return !pkgs.isEmpty();
        }

        public String describeShort() {
            if (pkgs.isEmpty()) {
                return "取不到（" + (notes.isEmpty() ? "无可用方案" : notes.get(notes.size() - 1)) + "）";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < pkgs.size(); i++) {
                if (i > 0) sb.append(" / ");
                sb.append(pkgs.get(i));
            }
            return sb + "  [" + source + "]";
        }
    }

    private ForegroundApp() {
    }

    public static Probe probe(ClassLoader classLoader, int max) {
        Probe p = new Probe();
        try {
            strategyOplusRunningTasks(classLoader, max, p);
            if (p.ok()) return finish(p);
            strategyOplusTopAppInfos(classLoader, max, p);
            if (p.ok()) return finish(p);
            strategyOplusForegroundProcs(classLoader, max, p);
            if (p.ok()) return finish(p);
            strategySystemRunningTasks(max, p);
            if (p.ok()) return finish(p);
            strategyUsageStats(max, p);
        } catch (Throwable t) {
            p.notes.add("probe 异常: " + t);
            Log.w(Config.TAG, "ForegroundApp probe error", t);
        }
        return finish(p);
    }

    private static Probe finish(Probe p) {
        StringBuilder sb = new StringBuilder();
        for (String n : p.notes) sb.append(n).append("; ");
        Log.i(Config.TAG, "前台检测 => " + p.describeShort() + " | " + sb);
        return p;
    }

    /** 兼容旧调用：返回最前面的一个包名，取不到返回 null。 */
    public static String foregroundPackage(ClassLoader cl) {
        Probe p = probe(cl, 2);
        return p.pkgs.isEmpty() ? null : p.pkgs.get(0);
    }

    public static List<String> foregroundPackages(ClassLoader cl, int max) {
        return probe(cl, max).pkgs;
    }

    // ———————————————————— 1. OplusActivityManager.getRunningTasks(1) ————————————————————

    private static void strategyOplusRunningTasks(ClassLoader cl, int max, Probe p) {
        try {
            Class<?> cls = loadOplusClass(cl);
            if (cls == null) {
                p.notes.add("没有 OplusActivityManager");
                return;
            }
            Object am = newOplusManager(cls);
            if (am == null) {
                p.notes.add("new OplusActivityManager 失败");
                return;
            }
            Method m = findMethodExact(cls, "getRunningTasks", int.class);
            if (m == null) {
                m = findMethodExact(cls, "getRunningTasks", new Class<?>[]{int.class, int.class});
            }
            if (m == null) {
                p.notes.add("无 getRunningTasks");
                return;
            }
            m.setAccessible(true);
            Object ret = m.getParameterTypes().length == 1 ? m.invoke(am, 1) : m.invoke(am, 1, 1);
            if (!(ret instanceof List)) {
                p.notes.add("getRunningTasks 返回 " + ret);
                return;
            }
            for (Object info : (List<?>) ret) {
                String pkg = taskPkg(info);
                if (pkg != null && !pkg.isEmpty()) addPkg(p, pkg, max);
            }
            if (!p.pkgs.isEmpty()) {
                p.source = "Oplus.getRunningTasks";
            } else {
                p.notes.add("Oplus.getRunningTasks 空");
            }
        } catch (Throwable t) {
            p.notes.add("Oplus.getRunningTasks: " + rootMsg(t));
        }
    }

    // ———————————————————— 2. OplusActivityManager.getAllTopAppInfos() ————————————————————

    private static void strategyOplusTopAppInfos(ClassLoader cl, int max, Probe p) {
        try {
            Class<?> cls = loadOplusClass(cl);
            if (cls == null) return;
            Object am = oplusInstance(cls);
            if (am == null) {
                am = newOplusManager(cls);
            }
            if (am == null) return;
            Method m = findMethodByArity(cls, "getAllTopAppInfos", 0);
            if (m == null) m = findMethodByArity(cls, "getTopAppInfos", 0);
            if (m == null) {
                p.notes.add("无 getAllTopAppInfos");
                return;
            }
            m.setAccessible(true);
            Object ret = m.invoke(am);
            if (!(ret instanceof List)) {
                p.notes.add("getAllTopAppInfos 返回 " + ret);
                return;
            }
            for (Object info : (List<?>) ret) {
                String pkg = packageNameOf(info);
                if (pkg != null && !pkg.isEmpty()) addPkg(p, pkg, max);
            }
            if (!p.pkgs.isEmpty()) {
                p.source = "Oplus.getAllTopAppInfos";
            } else {
                p.notes.add("getAllTopAppInfos 空");
            }
        } catch (Throwable t) {
            p.notes.add("Oplus.getAllTopAppInfos: " + rootMsg(t));
        }
    }

    // ———————————————————— 3. OplusActivityManager.getRunningAppProcesses() ————————————————————

    private static void strategyOplusForegroundProcs(ClassLoader cl, int max, Probe p) {
        try {
            Class<?> cls = loadOplusClass(cl);
            if (cls == null) return;
            Object am = newOplusManager(cls);
            if (am == null) return;
            Method m = findMethodByArity(cls, "getRunningAppProcesses", 0);
            if (m == null) {
                p.notes.add("无 getRunningAppProcesses");
                return;
            }
            m.setAccessible(true);
            Object ret = m.invoke(am);
            if (!(ret instanceof List)) {
                p.notes.add("getRunningAppProcesses 返回 " + ret);
                return;
            }
            for (Object info : (List<?>) ret) {
                if (!(info instanceof ActivityManager.RunningAppProcessInfo)) continue;
                ActivityManager.RunningAppProcessInfo pi = (ActivityManager.RunningAppProcessInfo) info;
                if (pi.importance != ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) continue;
                if (pi.pkgList != null) {
                    for (String pkg : pi.pkgList) {
                        if (pkg != null && !pkg.isEmpty()) addPkg(p, pkg, max);
                    }
                }
                if (pi.processName != null && pi.processName.contains(".")) {
                    addPkg(p, pi.processName, max);
                }
            }
            if (!p.pkgs.isEmpty()) {
                p.source = "Oplus.getRunningAppProcesses";
            } else {
                p.notes.add("getRunningAppProcesses 无前置进程");
            }
        } catch (Throwable t) {
            p.notes.add("Oplus.getRunningAppProcesses: " + rootMsg(t));
        }
    }

    // ———————————————————— 4. 系统 ActivityManager.getRunningTasks(1) ————————————————————

    private static void strategySystemRunningTasks(int max, Probe p) {
        try {
            Application app = currentApplication();
            if (app == null) {
                p.notes.add("currentApplication 为空");
                return;
            }
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return;
            @SuppressWarnings("deprecation")
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(1);
            if (tasks == null || tasks.isEmpty()) {
                p.notes.add("系统 getRunningTasks 空");
                return;
            }
            for (ActivityManager.RunningTaskInfo info : tasks) {
                if (info == null) continue;
                ComponentName cn = info.topActivity;
                if (cn != null && cn.getPackageName() != null) addPkg(p, cn.getPackageName(), max);
            }
            if (!p.pkgs.isEmpty()) {
                p.source = "system.getRunningTasks";
            }
        } catch (Throwable t) {
            p.notes.add("系统 getRunningTasks: " + rootMsg(t));
        }
    }

    // ———————————————————— 5. UsageStatsManager 兜底 ————————————————————

    private static void strategyUsageStats(int max, Probe p) {
        try {
            Application app = currentApplication();
            if (app == null) return;
            UsageStatsManager usm = (UsageStatsManager) app.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm == null) return;
            long now = System.currentTimeMillis();
            String last = usageLastResumed(usm, now - 30 * 60_000L, now);
            if (last == null) last = usageLastResumed(usm, now - 6 * 3600_000L, now);
            if (last != null && !last.isEmpty()) {
                addPkg(p, last, max);
                p.source = "UsageStats";
            } else {
                p.notes.add("UsageStats 无事件(未授权?)");
            }
        } catch (Throwable t) {
            p.notes.add("UsageStats: " + rootMsg(t));
        }
    }

    private static String usageLastResumed(UsageStatsManager usm, long begin, long end) {
        UsageEvents ev = usm.queryEvents(begin, end);
        if (ev == null) return null;
        UsageEvents.Event e = new UsageEvents.Event();
        String last = null;
        long ts = 0;
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e);
            // ACTIVITY_RESUMED = 1（API 29 前为 MOVE_TO_FOREGROUND）
            if (e.getEventType() == UsageEvents.Event.ACTIVITY_RESUMED && e.getTimeStamp() >= ts) {
                ts = e.getTimeStamp();
                String pkg = e.getPackageName();
                if (pkg != null && !pkg.equals("com.coloros.shortcuts")) last = pkg;
            }
        }
        return last;
    }

    // ———————————————————— 反射工具 ————————————————————

    private static Class<?> loadOplusClass(ClassLoader cl) {
        for (String name : AM_CLASS_NAMES) {
            try {
                return Class.forName(name, false, cl);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** OplusKey 的方式：静态 getInstance()。 */
    private static Object oplusInstance(Class<?> cls) {
        try {
            Method gi = cls.getDeclaredMethod("getInstance");
            if (!Modifier.isStatic(gi.getModifiers())) return null;
            gi.setAccessible(true);
            return gi.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 小布自己代码的方式：new OplusActivityManager()。 */
    private static Object newOplusManager(Class<?> cls) {
        try {
            Constructor<?> c = cls.getDeclaredConstructor();
            c.setAccessible(true);
            return c.newInstance();
        } catch (Throwable ignored) {
        }
        try {
            Constructor<?> c = cls.getDeclaredConstructor(Context.class);
            c.setAccessible(true);
            Application app = currentApplication();
            if (app != null) return c.newInstance(app);
        } catch (Throwable ignored) {
        }
        return oplusInstance(cls);
    }

    private static void addPkg(Probe p, String pkg, int max) {
        if (pkg == null) return;
        pkg = pkg.trim();
        if (pkg.isEmpty() || p.pkgs.contains(pkg)) return;
        if (p.pkgs.size() < Math.max(1, max)) p.pkgs.add(pkg);
    }

    private static String taskPkg(Object info) {
        if (info == null) return null;
        // ActivityManager.RunningTaskInfo#topActivity（public 字段）
        try {
            Field f = findField(info.getClass(), "topActivity");
            if (f != null) {
                f.setAccessible(true);
                String pkg = extractPkg(f.get(info));
                if (pkg != null && !pkg.isEmpty()) return pkg;
            }
        } catch (Throwable ignored) {
        }
        try {
            Method m = findMethodByArity(info.getClass(), "getTopActivity", 0);
            if (m != null) {
                m.setAccessible(true);
                String pkg = extractPkg(m.invoke(info));
                if (pkg != null && !pkg.isEmpty()) return pkg;
            }
        } catch (Throwable ignored) {
        }
        for (String fn : new String[]{"baseActivity", "origActivity"}) {
            try {
                Field f = findField(info.getClass(), fn);
                if (f != null) {
                    f.setAccessible(true);
                    String pkg = extractPkg(f.get(info));
                    if (pkg != null && !pkg.isEmpty()) return pkg;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static String packageNameOf(Object info) {
        if (info == null) return null;
        Class<?> cls = info.getClass();
        for (String fieldName : PKG_FIELDS) {
            try {
                Field f = findField(cls, fieldName);
                if (f == null) continue;
                f.setAccessible(true);
                String pkg = extractPkg(f.get(info));
                if (pkg != null && !pkg.isEmpty()) return pkg;
            } catch (Throwable ignored) {
            }
        }
        // topActivity 是 ActivityInfo 的情况
        try {
            Field ta = findField(cls, "topActivity");
            if (ta != null) {
                ta.setAccessible(true);
                Object ai = ta.get(info);
                if (ai != null) {
                    Field pnf = findField(ai.getClass(), "packageName");
                    if (pnf != null) {
                        pnf.setAccessible(true);
                        Object pv = pnf.get(ai);
                        if (pv instanceof String) return (String) pv;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String extractPkg(Object v) {
        if (v == null) return null;
        if (v instanceof ComponentName) {
            return ((ComponentName) v).getPackageName();
        }
        if (v instanceof String) {
            String s = ((String) v).trim();
            if (s.startsWith("ComponentInfo{")) s = s.substring("ComponentInfo{".length());
            if (s.contains("/")) s = s.substring(0, s.indexOf('/'));
            return s.trim();
        }
        try {
            Method mgp = v.getClass().getMethod("getPackageName");
            Object r = mgp.invoke(v);
            if (r instanceof String) return (String) r;
        } catch (Throwable ignored) {
        }
        try {
            Field f = findField(v.getClass(), "packageName");
            if (f != null) {
                f.setAccessible(true);
                Object r = f.get(v);
                if (r instanceof String) return (String) r;
            }
        } catch (Throwable ignored) {
        }
        String s = String.valueOf(v);
        if (s.startsWith("ComponentInfo{")) s = s.substring("ComponentInfo{".length());
        if (s.contains("/")) s = s.substring(0, s.indexOf('/'));
        return s.trim();
    }

    private static Method findMethodExact(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static Method findMethodByArity(Class<?> cls, String name, int arity) {
        Class<?> c = cls;
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == arity) {
                    m.setAccessible(true);
                    return m;
                }
            }
            c = c.getSuperclass();
        }
        return null;
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static String rootMsg(Throwable t) {
        Throwable r = t;
        while (r.getCause() != null) r = r.getCause();
        return r.getClass().getSimpleName() + ": " + r.getMessage();
    }

    private static Application currentApplication() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Method gac = at.getDeclaredMethod("currentApplication");
            gac.setAccessible(true);
            return (Application) gac.invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }
}
