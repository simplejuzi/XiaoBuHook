package com.xiaobu.condition;

import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/**
 * 模块 App 进程里的通知监听服务：只把微信通知交给 WeChatCallMonitor 判断。
 * 需要在系统「通知使用权」里启用本应用。
 */
public class WeChatCallService extends NotificationListenerService {

    @Override
    public void onCreate() {
        super.onCreate();
        WeChatCallMonitor.log(this, "通知监听服务 onCreate");
    }

    @Override
    public void onListenerConnected() {
        super.onListenerConnected();
        WeChatCallMonitor.onConnected(this);
    }

    @Override
    public void onListenerDisconnected() {
        super.onListenerDisconnected();
        WeChatCallMonitor.onDisconnected(this);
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
