package com.xiaobu.condition;

import android.content.Context;
import android.content.Intent;

/**
 * 模块 App（通知监听）→ 小布进程（自动指令执行）的微信来电事件广播。
 * 小布进程里的 HookEntry 动态注册接收器，收到后执行带自定义微信触发条件的自动指令。
 */
final class WeChatTriggerBridge {

    static final String ACTION = "com.xiaobu.condition.WECHAT_CALL_EVENT";
    static final String TOKEN = "xbwx-trigger-v1";
    static final String EXTRA_TOKEN = "token";
    static final String EXTRA_EVENT_ID = "event_id";

    private WeChatTriggerBridge() {
    }

    static void fire(Context ctx) {
        if (ctx == null) return;
        try {
            Intent i = new Intent(ACTION);
            i.setPackage("com.coloros.shortcuts");
            i.putExtra(EXTRA_TOKEN, TOKEN);
            i.putExtra(EXTRA_EVENT_ID, System.currentTimeMillis());
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
