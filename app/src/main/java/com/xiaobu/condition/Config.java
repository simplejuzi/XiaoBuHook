package com.xiaobu.condition;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashSet;
import java.util.Set;
/**
 * 单条自动指令的执行条件（v2）。
 *
 * 每个条件都有独立的「启用」开关，可单独使用；整体再按 AND（全部满足）或 OR（任一满足）
 * 组合。字段全部带默认值，老版本（v1）的 json 也能正确读入。
 */
public final class Config {

    public static final String TAG = "XiaoBuCondition";

    /** 总开关：关闭时这条指令永远放行（即使下面配了条件）。 */
    public boolean enabled = false;

    /** 组合方式：false = 全部满足(AND)，true = 任一满足(OR)。 */
    public boolean anyMatch = false;

    /** 前台检测失败时的策略：false = 放行（保守），true = 当作命中而拦截。 */
    public boolean blockWhenUnknown = false;

    /** 是否把拦截事件写入日志（调试用）。 */
    public boolean logBlocked = true;

    // —— ① 前台 App 黑名单 ——
    public boolean blacklistEnabled = false;
    public final Set<String> blacklistApps = new HashSet<>();

    // —— ② 前台 App 白名单 ——
    public boolean whitelistEnabled = false;
    public final Set<String> whitelistApps = new HashSet<>();

    // —— ③ 屏幕状态 ——
    public boolean screenEnabled = false;
    /** 0 = 仅亮屏时执行，1 = 仅熄屏时执行。 */
    public int screenMode = 0;

    // —— ④ 锁屏状态 ——
    public boolean lockEnabled = false;
    /** 1 = 仅锁屏时执行，2 = 仅解锁（亮屏未锁）时执行。 */
    public int lockMode = 1;

    // —— ⑤ 时间段 ——
    public boolean timeEnabled = false;
    /** 允许执行的起始/结束分钟（0-1439）；start > end 表示跨午夜。 */
    public int allowStartMinute = 0;
    public int allowEndMinute = 1439;

    // —— ⑥ 充电状态 ——
    public boolean chargeEnabled = false;
    /** 1 = 仅充电时执行，2 = 仅未充电时执行。 */
    public int chargeMode = 1;

    // —— ⑦ 电量 ——
    public boolean batteryEnabled = false;
    /** 1 = 电量低于阈值时执行，2 = 电量不低于阈值时执行。 */
    public int batteryMode = 1;
    /** 电量阈值（0-100）。 */
    public int batteryThreshold = 20;

    public Config() {
    }

    /** 是否配置了任何实际内容（用于判断能否落盘 / 是否显示为已设置）。 */
    public boolean hasContent() {
        return enabled || blacklistEnabled || !blacklistApps.isEmpty()
                || whitelistEnabled || !whitelistApps.isEmpty()
                || screenEnabled || lockEnabled || timeEnabled || chargeEnabled
                || batteryEnabled;
    }

    /** 有几条子条件处于启用状态。 */
    public int activeCount() {
        int n = 0;
        if (blacklistEnabled) n++;
        if (whitelistEnabled) n++;
        if (screenEnabled) n++;
        if (lockEnabled) n++;
        if (timeEnabled) n++;
        if (chargeEnabled) n++;
        if (batteryEnabled) n++;
        return n;
    }

    public static Config parse(String json) {
        Config c = new Config();
        if (json == null || json.trim().isEmpty()) {
            return c;
        }
        try {
            JSONObject o = new JSONObject(json);
            c.enabled = o.optBoolean("enabled", false);
            c.logBlocked = o.optBoolean("logBlocked", true);
            c.anyMatch = o.optBoolean("anyMatch", false);
            c.blockWhenUnknown = o.optBoolean("blockWhenUnknown", false);

            JSONArray bl = o.optJSONArray("blacklistApps");
            if (bl != null) {
                for (int i = 0; i < bl.length(); i++) {
                    String p = bl.optString(i, "");
                    if (!p.isEmpty()) c.blacklistApps.add(p);
                }
            }
            // v1 兼容：老配置没有 blacklistEnabled 字段时，有应用就算启用
            c.blacklistEnabled = o.has("blacklistEnabled")
                    ? o.optBoolean("blacklistEnabled", false)
                    : !c.blacklistApps.isEmpty();

            JSONArray wl = o.optJSONArray("whitelistApps");
            if (wl != null) {
                for (int i = 0; i < wl.length(); i++) {
                    String p = wl.optString(i, "");
                    if (!p.isEmpty()) c.whitelistApps.add(p);
                }
            }
            c.whitelistEnabled = o.has("whitelistEnabled")
                    ? o.optBoolean("whitelistEnabled", false)
                    : !c.whitelistApps.isEmpty();

            // 屏幕 / 锁屏 / 充电 支持 v1/v2 两种结构
            JSONObject screen = o.optJSONObject("screen");
            if (screen != null) {
                c.screenEnabled = screen.optBoolean("enabled", false);
                c.screenMode = screen.optInt("mode", 0);
            } else {
                int sm = o.optInt("screenMode", -1);
                c.screenMode = sm == 1 ? 1 : 0;
                c.screenEnabled = sm >= 0;
            }
            JSONObject lock = o.optJSONObject("lock");
            if (lock != null) {
                c.lockEnabled = lock.optBoolean("enabled", false);
                c.lockMode = lock.optInt("mode", 1);
            }
            JSONObject charge = o.optJSONObject("charge");
            if (charge != null) {
                c.chargeEnabled = charge.optBoolean("enabled", false);
                c.chargeMode = charge.optInt("mode", 1);
            }
            JSONObject time = o.optJSONObject("time");
            if (time != null) {
                c.timeEnabled = time.optBoolean("enabled", false);
                c.allowStartMinute = time.optInt("start", 0);
                c.allowEndMinute = time.optInt("end", 1439);
            }
            JSONObject battery = o.optJSONObject("battery");
            if (battery != null) {
                c.batteryEnabled = battery.optBoolean("enabled", false);
                c.batteryMode = battery.optInt("mode", 1) == 2 ? 2 : 1;
                c.batteryThreshold = clampPct(battery.optInt("threshold", 20));
            }
        } catch (Throwable t) {
            Log.e(TAG, "parse config error", t);
        }
        return c;
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("logBlocked", logBlocked);
            o.put("anyMatch", anyMatch);
            o.put("blockWhenUnknown", blockWhenUnknown);
            o.put("blacklistEnabled", blacklistEnabled);
            o.put("blacklistApps", arr(blacklistApps));
            o.put("whitelistEnabled", whitelistEnabled);
            o.put("whitelistApps", arr(whitelistApps));

            JSONObject screen = new JSONObject();
            screen.put("enabled", screenEnabled);
            screen.put("mode", screenMode);
            o.put("screen", screen);

            JSONObject lock = new JSONObject();
            lock.put("enabled", lockEnabled);
            lock.put("mode", lockMode);
            o.put("lock", lock);

            JSONObject time = new JSONObject();
            time.put("enabled", timeEnabled);
            time.put("start", allowStartMinute);
            time.put("end", allowEndMinute);
            o.put("time", time);

            JSONObject charge = new JSONObject();
            charge.put("enabled", chargeEnabled);
            charge.put("mode", chargeMode);
            o.put("charge", charge);

            JSONObject battery = new JSONObject();
            battery.put("enabled", batteryEnabled);
            battery.put("mode", batteryMode == 2 ? 2 : 1);
            battery.put("threshold", clampPct(batteryThreshold));
            o.put("battery", battery);
            return o.toString(2);
        } catch (Throwable t) {
            Log.e(TAG, "build config json error", t);
            return "{}";
        }
    }

    private static JSONArray arr(Set<String> set) {
        JSONArray a = new JSONArray();
        for (String p : set) a.put(p);
        return a;
    }

    public static int clampPct(int v) {
        return Math.max(0, Math.min(100, v));
    }

    /** 单条条件的判定结果。 */
    private static final class Item {
        final boolean pass;
        final String failReason;

        Item(boolean pass, String failReason) {
            this.pass = pass;
            this.failReason = failReason;
        }
    }

    /**
     * 判定当前是否允许执行。
     *
     * @param fgPkgs    当前前台候选包名集合（空 = 未探测到）
     * @param screenOn  屏幕是否点亮
     * @param locked    是否处于锁屏
     * @param nowMinute 当前时间（当天分钟数）
     * @param charging  是否正在充电
     * @param batteryPct 当前电量百分比（0-100，-1 = 读取失败）
     * @return null = 放行；非 null = 拦截原因
     */
    public String check(Set<String> fgPkgs, boolean screenOn,
                        boolean locked, int nowMinute, boolean charging,
                        int batteryPct) {
        if (!enabled) return null;

        boolean fgKnown = fgPkgs != null && !fgPkgs.isEmpty();
        boolean tracked = false;
        int passed = 0;
        StringBuilder fails = new StringBuilder();

        if (blacklistEnabled) {
            tracked = true;
            boolean hit;
            if (!fgKnown) {
                hit = blockWhenUnknown;
            } else {
                hit = false;
                for (String p : fgPkgs) {
                    if (blacklistApps.contains(p)) {
                        hit = true;
                        break;
                    }
                }
            }
            if (!hit) {
                passed++;
            } else {
                append(fails, fgKnown ? "前台是黑名单App" : "前台检测失败（按策略拦截）");
            }
        }

        if (whitelistEnabled) {
            tracked = true;
            boolean ok;
            if (!fgKnown) {
                ok = !blockWhenUnknown;
            } else {
                ok = false;
                for (String p : fgPkgs) {
                    if (whitelistApps.contains(p)) {
                        ok = true;
                        break;
                    }
                }
            }
            if (ok) {
                passed++;
            } else {
                append(fails, fgKnown ? "前台不在白名单" : "前台检测失败（按策略拦截）");
            }
        }

        if (screenEnabled) {
            tracked = true;
            boolean ok = screenMode == 1 ? !screenOn : screenOn;
            if (ok) {
                passed++;
            } else {
                append(fails, screenMode == 1 ? "屏幕已点亮（要求熄屏）" : "屏幕已熄灭（要求亮屏）");
            }
        }

        if (lockEnabled) {
            tracked = true;
            boolean ok = lockMode == 2 ? !locked : locked;
            if (ok) {
                passed++;
            } else {
                append(fails, lockMode == 2 ? "当前已锁屏（要求解锁）" : "当前未锁屏（要求锁屏）");
            }
        }

        if (timeEnabled) {
            tracked = true;
            boolean inWindow;
            if (allowStartMinute <= allowEndMinute) {
                inWindow = nowMinute >= allowStartMinute && nowMinute <= allowEndMinute;
            } else {
                inWindow = nowMinute >= allowStartMinute || nowMinute <= allowEndMinute;
            }
            if (inWindow) {
                passed++;
            } else {
                append(fails, "不在允许的时间段内");
            }
        }

        if (chargeEnabled) {
            tracked = true;
            boolean ok = chargeMode == 2 ? !charging : charging;
            if (ok) {
                passed++;
            } else {
                append(fails, chargeMode == 2 ? "正在充电（要求未充电）" : "未在充电（要求充电中）");
            }
        }

        if (batteryEnabled) {
            tracked = true;
            if (batteryPct < 0) {
                append(fails, "电量读取失败");
            } else {
                int threshold = clampPct(batteryThreshold);
                boolean ok = batteryMode == 2
                        ? batteryPct >= threshold
                        : batteryPct < threshold;
                if (ok) {
                    passed++;
                } else {
                    append(fails, batteryMode == 2
                            ? "电量 " + batteryPct + "% 低于阈值 " + threshold + "%"
                            : "电量 " + batteryPct + "% 不低于阈值 " + threshold + "%");
                }
            }
        }

        if (!tracked) return null;

        if (anyMatch) {
            // 任一满足即放行
            return passed > 0 ? null : "没有满足任何一条条件（" + fails + "）";
        }
        return fails.length() == 0 ? null : fails.toString();
    }

    private static void append(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append("；");
        sb.append(s);
    }

    public static int currentMinute() {
        java.util.Calendar cal = java.util.Calendar.getInstance();
        return cal.get(java.util.Calendar.HOUR_OF_DAY) * 60 + cal.get(java.util.Calendar.MINUTE);
    }

    public static String fmt(int minute) {
        return String.format("%02d:%02d", minute / 60, minute % 60);
    }

    /** 深拷贝。 */
    public Config copy() {
        Config c = new Config();
        c.enabled = enabled;
        c.logBlocked = logBlocked;
        c.anyMatch = anyMatch;
        c.blockWhenUnknown = blockWhenUnknown;
        c.blacklistEnabled = blacklistEnabled;
        c.blacklistApps.addAll(blacklistApps);
        c.whitelistEnabled = whitelistEnabled;
        c.whitelistApps.addAll(whitelistApps);
        c.screenEnabled = screenEnabled;
        c.screenMode = screenMode;
        c.lockEnabled = lockEnabled;
        c.lockMode = lockMode;
        c.timeEnabled = timeEnabled;
        c.allowStartMinute = allowStartMinute;
        c.allowEndMinute = allowEndMinute;
        c.chargeEnabled = chargeEnabled;
        c.chargeMode = chargeMode;
        c.batteryEnabled = batteryEnabled;
        c.batteryMode = batteryMode;
        c.batteryThreshold = batteryThreshold;
        return c;
    }
}
