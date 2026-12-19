package com.xiaobu.condition;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 「来电自动响铃」配置：挂在一条「来电」触发的自动指令上。
 *
 * 触发流程：小布自己的「来电」触发命中 → 本模块在指令执行前判断来电号码是否在名单内，
 * 命中则强制切到响铃模式并把音量调到设定百分比，再放行指令自身任务；
 * 不命中则直接跳过本次执行，避免「静音模式下无法调节铃声音量」的报错。
 */
public final class CallRingConfig {

    /** 是否启用（关闭时这条指令的来电响铃逻辑不生效，按原样执行）。 */
    public boolean enabled = false;

    /** 挂断后恢复来电前的响铃模式与音量。 */
    public boolean restore = true;

    /** 铃声音量百分比 0-100。 */
    public int ringPct = 80;

    /** 媒体音量百分比 0-100。 */
    public int mediaPct = 50;

    /** 指定联系人；为空表示任意来电都生效。 */
    public final List<Contact> contacts = new ArrayList<>();

    public static final class Contact {
        public String name;
        public String number;

        public Contact(String name, String number) {
            this.name = name == null ? "" : name;
            this.number = number == null ? "" : number;
        }
    }

    public CallRingConfig() {
    }

    public boolean hasContent() {
        // 现在界面只配置联系人名单（空 = 全部来电，不落盘）
        return !contacts.isEmpty();
    }

    public CallRingConfig copy() {
        CallRingConfig c = new CallRingConfig();
        c.enabled = enabled;
        c.restore = restore;
        c.ringPct = ringPct;
        c.mediaPct = mediaPct;
        for (Contact x : contacts) c.contacts.add(new Contact(x.name, x.number));
        return c;
    }

    public void addContact(String name, String number) {
        String n = number == null ? "" : number.trim();
        if (n.isEmpty()) return;
        if (normalize(n).isEmpty()) return;
        for (Contact x : contacts) {
            if (matchNumber(x.number, n)) return; // 去重
        }
        contacts.add(new Contact(name == null || name.trim().isEmpty() ? n : name.trim(), n));
    }

    /** 来电号码是否命中名单（名单为空 = 任意来电）。 */
    public boolean matches(String incoming) {
        if (contacts.isEmpty()) return true;
        if (incoming == null || incoming.trim().isEmpty()) return false;
        for (Contact c : contacts) {
            if (matchNumber(c.number, incoming)) return true;
        }
        return false;
    }

    public static boolean matchNumber(String a, String b) {
        String na = normalize(a);
        String nb = normalize(b);
        if (na.isEmpty() || nb.isEmpty()) return false;
        if (na.equals(nb)) return true;
        // 至少 7 位才做尾部匹配，避免短号/服务号误命中
        if (na.length() >= 7 && nb.length() >= 7) {
            return na.endsWith(nb) || nb.endsWith(na);
        }
        return false;
    }

    /** 去掉空格、横杠、括号，统一 +86 / 0086 前缀，只留数字。 */
    public static String normalize(String raw) {
        if (raw == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(ch);
        }
        String s = sb.toString();
        if (s.length() == 15 && s.startsWith("0086")) s = s.substring(4);
        else if (s.length() == 13 && s.startsWith("86")) s = s.substring(2);
        return s;
    }

    /** 用于日志/界面展示的脱敏号码：保留前 3 后 4。 */
    public static String mask(String raw) {
        String n = normalize(raw);
        if (n.length() <= 7) return n;
        return n.substring(0, 3) + "****" + n.substring(n.length() - 4);
    }

    public JSONObject toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            o.put("restore", restore);
            o.put("ringPct", clampPct(ringPct));
            o.put("mediaPct", clampPct(mediaPct));
            JSONArray arr = new JSONArray();
            for (Contact c : contacts) {
                JSONObject co = new JSONObject();
                co.put("name", c.name);
                co.put("number", c.number);
                arr.put(co);
            }
            o.put("contacts", arr);
            return o;
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    public static CallRingConfig parse(String json) {
        CallRingConfig c = new CallRingConfig();
        if (json == null || json.trim().isEmpty()) return c;
        try {
            JSONObject o = new JSONObject(json);
            c.enabled = o.optBoolean("enabled", false);
            c.restore = o.optBoolean("restore", true);
            c.ringPct = clampPct(o.optInt("ringPct", 80));
            c.mediaPct = clampPct(o.optInt("mediaPct", 50));
            JSONArray arr = o.optJSONArray("contacts");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject co = arr.optJSONObject(i);
                    if (co == null) continue;
                    c.addContact(co.optString("name", ""), co.optString("number", ""));
                }
            }
        } catch (Throwable ignored) {
        }
        return c;
    }

    private static int clampPct(int v) {
        return Math.max(0, Math.min(100, v));
    }
}
