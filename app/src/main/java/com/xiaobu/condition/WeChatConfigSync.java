package com.xiaobu.condition;

import android.content.Context;
import android.content.Intent;

import java.util.Map;

/**
 * 小布进程 → 模块 App 进程的微信来电开关同步。
 *
 * 自动指令编辑页每条指令一个开关；只要任意已保存指令开启，模块 App 的通知监听
 * 服务就开始处理微信语音/视频来电。这里通过显式广播把「任意开启」状态推给模块 App，
 * 不依赖 root 读取小布私有目录。
 */
final class WeChatConfigSync {

    static final String ACTION = "com.xiaobu.condition.WECHAT_CONFIG";
    static final String TOKEN = "xbwx-config-v1";
    static final String EXTRA_TOKEN = "token";
    static final String EXTRA_ANY = "any_enabled";
    static final String PREF = "xb_wechat";
    static final String KEY_ANY = "any_enabled";

    private WeChatConfigSync() {
    }

    static boolean anyEnabled(WeChatRingStore store) {
        if (store == null) return false;
        try {
            for (Map.Entry<Integer, WeChatRingConfig> e : store.all().entrySet()) {
                if (e.getKey() != null && e.getKey() > 0
                        && e.getValue() != null && e.getValue().enabled) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static void push(Context ctx, WeChatRingStore store) {
        if (ctx == null) return;
        try {
            boolean any = anyEnabled(store);
            Intent i = new Intent(ACTION);
            i.setPackage("com.xiaobu.condition");
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra(EXTRA_TOKEN, TOKEN);
            i.putExtra(EXTRA_ANY, any);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
