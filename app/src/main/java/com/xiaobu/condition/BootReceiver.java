package com.xiaobu.condition;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.service.notification.NotificationListenerService;

/**
 * 开机后确保通知监听被系统重新绑定；同时记录一条日志，
 * 方便确认「后台被杀后还能不能自愈」。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (context == null || intent == null) return;
            String a = intent.getAction();
            if (!Intent.ACTION_BOOT_COMPLETED.equals(a)
                    && !"android.intent.action.MY_PACKAGE_REPLACED".equals(a)) return;
            WeChatCallMonitor.log(context, "收到 " + a + "，请求重新绑定监听");
            try {
                NotificationListenerService.requestRebind(
                        new android.content.ComponentName(context, WeChatCallService.class));
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }
}
