package com.xiaobu.condition;

import android.content.Context;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 把「微信语音/视频来电」注入小布自动指令的「如果」触发条件列表。
 *
 * 小布 17.8.0 的触发条件来自 lt6 的 TriggerSpec 列表；这里动态造一个
 * TriggerSpec（id=19999），只在 UI 里显示并随指令保存。真正的触发不交给
 * 小布的 Metis 规则引擎，而是由模块 App 的微信通知监听器发广播，小布进程
 * 收到后直接执行带这个触发条件的自动指令。
 */
final class WeChatTriggerHelper {

    static final int WECHAT_TRIGGER_ID = 19999;
    static final int CALL_SPEC_ID = 10015;

    private static volatile Object cachedSpec;
    private static volatile ClassLoader cachedCl;

    private WeChatTriggerHelper() {
    }

    static Class<?> findClass(ClassLoader cl, String name) {
        String[] candidates;
        if (name.startsWith("defpackage.")) {
            candidates = new String[]{name.substring("defpackage.".length()), name};
        } else if (name.indexOf('.') < 0) {
            candidates = new String[]{name, "defpackage." + name};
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

    static Object getCustomSpec(ClassLoader cl, Object lt6) {
        try {
            if (cachedCl == cl && cachedSpec != null) return cachedSpec;
            Object callSpec = null;
            try {
                Method p = lt6.getClass().getMethod("p", int.class);
                p.setAccessible(true);
                callSpec = p.invoke(lt6, CALL_SPEC_ID);
            } catch (Throwable ignored) {
            }
            if (callSpec == null) return null;

            Class<?> specCls = findClass(cl,
                    "com.coloros.shortcuts.framework.db.entity.TriggerSpec");
            if (specCls == null) return null;
            Object spec = specCls.getDeclaredConstructor().newInstance();

            setField(spec, "id", WECHAT_TRIGGER_ID);
            setField(spec, "resourceId", WECHAT_TRIGGER_ID);
            setField(spec, "isAvailable", true);
            setField(spec, "viewType", 0); // viewType 0：选完直接加入，不再弹原生配置页
            setField(spec, "revocable", false);
            setField(spec, "configSettingList", null);
            setField(spec, "sceneIds", new ArrayList<Integer>());
            setField(spec, "mutexTaskIds", new ArrayList<Integer>());
            setField(spec, "mutexTriggerIds", new ArrayList<Integer>());

            String category = "通话";
            int categoryIndex = 0;
            String icon = null;
            String grayIcon = null;
            Object c = getField(callSpec, "category");
            if (c instanceof String && !((String) c).isEmpty()) category = (String) c;
            Object ci = getField(callSpec, "categoryIndex");
            if (ci instanceof Number) categoryIndex = ((Number) ci).intValue();
            Object minVer = getField(callSpec, "minSceneServiceVersion");
            if (minVer instanceof Number) {
                setField(spec, "minSceneServiceVersion",
                        ((Number) minVer).intValue());
            }
            Object infos = getField(callSpec, "appInfos");
            if (infos instanceof List && !((List<?>) infos).isEmpty()) {
                Object ai = ((List<?>) infos).get(0);
                Object ic = getField(ai, "icon");
                Object gi = getField(ai, "grayIcon");
                if (ic instanceof String) icon = (String) ic;
                if (gi instanceof String) grayIcon = (String) gi;
            }
            setField(spec, "category", category);
            setField(spec, "categoryIndex", categoryIndex);

            Class<?> appInfoCls = findClass(cl,
                    "com.coloros.shortcuts.framework.db.entity.spec_app_info.AppInfo");
            if (appInfoCls != null) {
                Object ai = appInfoCls.getConstructor(String.class, String.class,
                        String.class, String.class, String.class)
                        .newInstance("微信语音/视频来电", "com.tencent.mm",
                                icon, grayIcon, null);
                setField(spec, "appInfos", new ArrayList<>(Collections.singletonList(ai)));
            }

            cachedCl = cl;
            cachedSpec = spec;
            return spec;
        } catch (Throwable t) {
            return null;
        }
    }

    static int specIdOf(Object spec) {
        Object v = getField(spec, "id");
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    static boolean containsSpecId(List<?> list, int id) {
        if (list == null) return false;
        for (Object o : list) {
            if (o != null && specIdOf(o) == id) return true;
        }
        return false;
    }

    static int indexOfSpecId(List<?> list, int id) {
        if (list == null) return -1;
        for (int i = 0; i < list.size(); i++) {
            Object o = list.get(i);
            if (o != null && specIdOf(o) == id) return i;
        }
        return -1;
    }

    static void ensureTriggerConfigs(ClassLoader cl, Object shortcut) {
        try {
            List<?> triggers = getTriggers(shortcut);
            if (triggers == null) return;
            for (Object t : triggers) {
                if (isWeChatTriggerEntity(t) && getField(t, "configSettingValue") == null) {
                    Object v = createListOptionsValue(cl);
                    if (v != null) setField(t, "configSettingValue", v);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    static void ensureTriggerConfig(ClassLoader cl, Object trigger) {
        try {
            if (isWeChatTriggerEntity(trigger)
                    && getField(trigger, "configSettingValue") == null) {
                Object v = createListOptionsValue(cl);
                if (v != null) setField(trigger, "configSettingValue", v);
            }
        } catch (Throwable ignored) {
        }
    }

    private static Object createListOptionsValue(ClassLoader cl) {
        try {
            Class<?> vCls = findClass(cl,
                    "com.coloros.shortcuts.framework.db.entity.spec_config.ConfigSettingValue$ListOptionsValue");
            if (vCls == null) return null;
            Object v = vCls.getDeclaredConstructor().newInstance();
            setField(v, "value", "wechat");
            setField(v, "index", 0);
            return v;
        } catch (Throwable t) {
            return null;
        }
    }

    static boolean isWeChatTriggerEntity(Object trigger) {
        Object v = getField(trigger, "specId");
        return v instanceof Number && ((Number) v).intValue() == WECHAT_TRIGGER_ID;
    }

    static boolean isWeChatTriggerWx0(Object wx0) {
        if (wx0 == null) return false;
        try {
            Method g = wx0.getClass().getMethod("g");
            g.setAccessible(true);
            Object v = g.invoke(wx0);
            if (v instanceof Number && ((Number) v).intValue() == WECHAT_TRIGGER_ID) return true;
        } catch (Throwable ignored) {
        }
        try {
            Object entity = getField(wx0, "b");
            Object v = getField(entity, "specId");
            return v instanceof Number && ((Number) v).intValue() == WECHAT_TRIGGER_ID;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static List<?> getTriggers(Object shortcut) {
        try {
            Method m = shortcut.getClass().getMethod("getTriggers");
            m.setAccessible(true);
            Object v = m.invoke(shortcut);
            if (v instanceof List) return (List<?>) v;
        } catch (Throwable ignored) {
        }
        Object v = getField(shortcut, "_triggers");
        return v instanceof List ? (List<?>) v : null;
    }

    static boolean setTriggers(Object shortcut, List<?> triggers) {
        try {
            Method m = shortcut.getClass().getMethod("setTriggers", List.class);
            m.setAccessible(true);
            m.invoke(shortcut, triggers);
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Field f = shortcut.getClass().getDeclaredField("_triggers");
            f.setAccessible(true);
            f.set(shortcut, triggers);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static boolean hasWeChatTrigger(Object shortcut) {
        List<?> triggers = getTriggers(shortcut);
        if (triggers == null) return false;
        for (Object t : triggers) {
            if (isWeChatTriggerEntity(t)) return true;
        }
        return false;
    }

    static int shortcutIdOf(Object shortcut) {
        if (shortcut == null) return 0;
        Object v = getField(shortcut, "id");
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    // ———————————————————— 微信来电 → 执行带自定义触发的指令 ————————————————————

    static boolean canDispatch(ClassLoader cl) {
        try {
            if (getShortcutRepo(cl) == null) return false;
            Class<?> lw5 = findClass(cl, "defpackage.lw5");
            if (lw5 == null) return false;
            Field jf = lw5.getDeclaredField("j");
            jf.setAccessible(true);
            return jf.get(null) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    static void dispatch(Context ctx, ClassLoader cl) {
        try {
            Object repo = getShortcutRepo(cl);
            if (repo == null) {
                Diag.log(ctx, "WXTRIG", "ShortcutRepo 不可用，跳过执行");
                return;
            }
            Method G = repo.getClass().getDeclaredMethod("G");
            G.setAccessible(true);
            Object all = G.invoke(repo);
            if (!(all instanceof List)) return;
            List<Integer> ids = new ArrayList<>();
            for (Object shortcut : (List<?>) all) {
                if (hasWeChatTrigger(shortcut)) {
                    int id = shortcutIdOf(shortcut);
                    if (id > 0) ids.add(id);
                }
            }
            if (ids.isEmpty()) {
                Diag.log(ctx, "WXTRIG", "微信来电：没有找到带微信触发条件的自动指令");
                return;
            }
            Class<?> lw5 = findClass(cl, "defpackage.lw5");
            if (lw5 == null) return;
            Field jf = lw5.getDeclaredField("j");
            jf.setAccessible(true);
            Object manager = jf.get(null);
            if (manager == null) {
                Diag.log(ctx, "WXTRIG", "ShortcutManager 尚未初始化，跳过执行");
                return;
            }
            Method B = lw5.getDeclaredMethod("B", List.class, String.class, boolean.class);
            B.setAccessible(true);
            B.invoke(manager, ids, "wechat_call", false);
            Diag.log(ctx, "WXTRIG", "微信来电：执行指令 " + ids);
        } catch (Throwable t) {
            Diag.log(ctx, "WXTRIG", "执行微信触发指令异常: " + t);
        }
    }

    static void reconcile(Context ctx, ClassLoader cl, WeChatRingStore store) {
        try {
            if (store == null) return;
            Object repo = getShortcutRepo(cl);
            if (repo == null) return;
            Method G = repo.getClass().getDeclaredMethod("G");
            G.setAccessible(true);
            Object all = G.invoke(repo);
            if (!(all instanceof List)) return;
            java.util.Set<Integer> keep = new java.util.HashSet<>();
            for (Object shortcut : (List<?>) all) {
                if (hasWeChatTrigger(shortcut)) {
                    int id = shortcutIdOf(shortcut);
                    if (id > 0) keep.add(id);
                }
            }
            Map<Integer, WeChatRingConfig> cur = store.all();
            for (Integer id : new ArrayList<>(cur.keySet())) {
                if (!keep.contains(id)) store.remove(id);
            }
            for (Integer id : keep) {
                WeChatRingConfig cfg = new WeChatRingConfig();
                cfg.enabled = true;
                store.put(id, cfg);
            }
            store.save();
            WeChatConfigSync.push(ctx, store);
            Diag.log(ctx, "WXTRIG", "reconcile 微信触发指令=" + keep);
        } catch (Throwable t) {
            Diag.log(ctx, "WXTRIG", "reconcile 异常: " + t);
        }
    }

    private static Object getShortcutRepo(ClassLoader cl) {
        try {
            Class<?> wx5 = findClass(cl, "defpackage.wx5");
            if (wx5 == null) return null;
            Field jf = wx5.getDeclaredField("j");
            jf.setAccessible(true);
            Object a = jf.get(null);
            if (a == null) return null;
            Method c = a.getClass().getDeclaredMethod("c");
            c.setAccessible(true);
            return c.invoke(a);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object getField(Object obj, String name) {
        if (obj == null) return null;
        try {
            Field f = obj.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void setField(Object obj, String name, Object value) {
        if (obj == null) return;
        try {
            Field f = obj.getClass().getDeclaredField(name);
            f.setAccessible(true);
            f.set(obj, value);
        } catch (Throwable ignored) {
        }
    }
}
