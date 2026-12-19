package com.xiaobu.condition;

import android.content.Context;
import android.content.Intent;

/**
 * 小布进程 → 模块 App 的微信监听日志转发。
 * 监听仍在（小布进程），模块 App 只接收日志并写进自己的文件，供管理页查看/复制。
 */
final class HostWeChatLog {

    static final String ACTION = "com.xiaobu.condition.WECHAT_LOG";
    static final String TOKEN = "xbwx-log-v1";
    static final String EXTRA_TOKEN = "token";
    static final String EXTRA_LINE = "line";

    private HostWeChatLog() {
    }

    static void send(Context ctx, String line) {
        if (ctx == null || line == null || line.isEmpty()) return;
        try {
            Intent i = new Intent(ACTION);
            i.setPackage("com.xiaobu.condition");
            i.addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES);
            i.putExtra(EXTRA_TOKEN, TOKEN);
            i.putExtra(EXTRA_LINE, line);
            ctx.sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }
}
