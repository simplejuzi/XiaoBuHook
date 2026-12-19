package com.xiaobu.condition;

import android.util.Log;

import org.json.JSONObject;

/**
 * 由自动指令「如果」里的「微信语音/视频来电」触发条件推导出的标记。
 */
public final class WeChatRingConfig {

    public boolean enabled = false;

    public WeChatRingConfig() {
    }

    public boolean hasContent() {
        return enabled;
    }

    public static WeChatRingConfig parse(String json) {
        WeChatRingConfig c = new WeChatRingConfig();
        if (json == null || json.trim().isEmpty()) return c;
        try {
            c.enabled = new JSONObject(json).optBoolean("enabled", false);
        } catch (Throwable t) {
            Log.e(Config.TAG, "WeChatRingConfig parse error", t);
        }
        return c;
    }

    public String toJson() {
        try {
            JSONObject o = new JSONObject();
            o.put("enabled", enabled);
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }
}
