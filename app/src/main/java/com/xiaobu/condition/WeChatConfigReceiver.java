package com.xiaobu.condition;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 接收自动指令编辑页推来的「是否有任意指令开启微信来电响铃」状态。
 * 只接受带约定 token 的显式包内广播，避免被其它应用随意改状态。
 */
public class WeChatConfigReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            if (context == null || intent == null) return;
            if (!WeChatConfigSync.ACTION.equals(intent.getAction())) return;
            if (!WeChatConfigSync.TOKEN.equals(intent.getStringExtra(WeChatConfigSync.EXTRA_TOKEN))) return;
            boolean any = intent.getBooleanExtra(WeChatConfigSync.EXTRA_ANY, false);
            WeChatCallMonitor.setAnyInstructionEnabled(context, any);
            WeChatCallMonitor.log(context, "收到配置同步 any_enabled=" + any);
        } catch (Throwable ignored) {
        }
    }
}
