package com.xiaobu.condition;

import android.app.Activity;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 操作小布编辑页里「来电」触发（TriggerSpec id=10015）的选项与联系人入口。
 *
 * 触发配置值结构：ConfigSettingValue$ListOptionsValue { index=0 value="ringing" / index=1 value="missed" }
 * 修改走原生 wx0.h(ConfigSettingValue) + wx0.m(index)，小布会自己写回数据库。
 */
final class CallTriggerHelper {

    static final int CALL_TRIGGER_SPEC_ID = 10015;
    private static final String LIST_OPTIONS_VALUE =
            "com.coloros.shortcuts.framework.db.entity.spec_config.ConfigSettingValue$ListOptionsValue";

    private CallTriggerHelper() {
    }

    static boolean isCallTrigger(Object wx0) {
        if (wx0 == null) return false;
        try {
            Method g = wx0.getClass().getMethod("g");
            Object spec = g.invoke(wx0);
            if (!(spec instanceof Number) || ((Number) spec).intValue() != CALL_TRIGGER_SPEC_ID) {
                return false;
            }
            Method a = wx0.getClass().getMethod("a");
            Object entity = a.invoke(wx0);
            return entity != null && hasField(entity.getClass(), "specId");
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean hasOptionValue(Object wx0) {
        try {
            Method c = wx0.getClass().getMethod("c");
            return c.invoke(wx0) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /** true=未接来电(missed)，false=来电(ringing)；未配置时默认来电。 */
    static boolean isMissed(Object wx0) {
        try {
            Method c = wx0.getClass().getMethod("c");
            Object v = c.invoke(wx0);
            if (v == null) return false;
            Object idx = getField(v, "index");
            if (idx instanceof Number && ((Number) idx).intValue() == 1) return true;
            Object val = getField(v, "value");
            return val instanceof String && "missed".equals(val);
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean setOption(Activity a, Object wx0, boolean missed) {
        try {
            int index = missed ? 1 : 0;
            String value = missed ? "missed" : "ringing";
            Class<?> cls = Class.forName(LIST_OPTIONS_VALUE, false, wx0.getClass().getClassLoader());
            Object v = cls.getDeclaredConstructor().newInstance();
            try {
                cls.getMethod("setIndex", int.class).invoke(v, index);
            } catch (Throwable ignored) {
            }
            try {
                cls.getMethod("setValue", String.class).invoke(v, value);
            } catch (Throwable ignored) {
            }
            try {
                Method m = wx0.getClass().getMethod("m", int.class);
                m.invoke(wx0, index);
            } catch (Throwable ignored) {
            }
            Method h = wx0.getClass().getMethod("h",
                    Class.forName("com.coloros.shortcuts.framework.db.entity.spec_config.ConfigSettingValue",
                            false, wx0.getClass().getClassLoader()));
            h.invoke(wx0, v);
            refreshEditPage(a);
            Log.i(Config.TAG, "来电触发选项 -> " + value);
            return true;
        } catch (Throwable t) {
            Log.w(Config.TAG, "修改来电触发选项失败: " + t);
            return false;
        }
    }

    /** 让小布编辑页刷新触发项标题/摘要。 */
    static void refreshEditPage(Activity a) {
        if (a == null) return;
        try {
            Method y = a.getClass().getMethod("Y");
            Object vm = y.invoke(a);
            if (vm == null) return;
            Method h0 = vm.getClass().getMethod("h0");
            h0.invoke(vm);
        } catch (Throwable t) {
            Log.w(Config.TAG, "刷新编辑页失败: " + t);
        }
    }

    private static boolean hasField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                c.getDeclaredField(name);
                return true;
            } catch (Throwable ignored) {
            }
            c = c.getSuperclass();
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
}
