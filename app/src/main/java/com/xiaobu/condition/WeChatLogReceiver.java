package com.xiaobu.condition;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 只接收小布进程转发来的微信监听日志，写入模块 App 自己的
 * files/xb_wechat_diag.txt；不做任何通知监听。
 */
public class WeChatLogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (context == null || intent == null) return;
            if (!HostWeChatLog.ACTION.equals(intent.getAction())) return;
            if (!HostWeChatLog.TOKEN.equals(
                    intent.getStringExtra(HostWeChatLog.EXTRA_TOKEN))) return;
            String line = intent.getStringExtra(HostWeChatLog.EXTRA_LINE);
            if (line == null || line.isEmpty()) return;
            Diag.log(context, "xb_wechat_diag.txt", "WECHAT", line);
        } catch (Throwable ignored) {
        }
    }
}
