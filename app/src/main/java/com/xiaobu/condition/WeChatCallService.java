package com.xiaobu.condition;

import android.content.ComponentName;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * 模块 App 进程里的通知监听服务：只把微信通知交给 WeChatCallMonitor 判断。
 * 需要在系统「通知使用权」里启用本应用。
 */
public class WeChatCallService extends NotificationListenerService {

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        WeChatCallMonitor.onConnected(this);
    }

    @Override
    public void onListenerDisconnected() {
        WeChatCallMonitor.onDisconnected();
        // 被系统/省电策略断开后主动请求重新绑定，尽量自愈
        WeChatCallMonitor.log(this, "监听断开，请求重新绑定");
        try {
            requestRebind(new ComponentName(this, WeChatCallService.class));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        WeChatCallMonitor.onPosted(this, sbn);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        WeChatCallMonitor.onRemoved(this, sbn);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn, NotificationListenerService.RankingMap rankingMap) {
        WeChatCallMonitor.onRemoved(this, sbn);
    }
}
