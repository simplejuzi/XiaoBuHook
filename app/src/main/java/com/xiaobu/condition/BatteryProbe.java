package com.xiaobu.condition;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

/**
 * 读取当前电量百分比（0-100）。读取失败返回 -1。
 *
 * 优先使用 ACTION_BATTERY_CHANGED 粘性广播的 level/scale（不注册接收器、不需要权限），
 * 失败时回退到 BatteryManager.getIntProperty(CAPACITY)。模块运行在小布进程里，
 * 这两条路径都不需要额外权限。
 */
public final class BatteryProbe {

    private BatteryProbe() {
    }

    public static int percent(Context ctx) {
        if (ctx == null) return -1;
        try {
            Intent it = ctx.registerReceiver(null,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (it != null) {
                int level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (level >= 0 && scale > 0) {
                    int pct = Math.round(level * 100f / scale);
                    if (pct >= 0 && pct <= 100) return pct;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            BatteryManager bm = (BatteryManager) ctx.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (pct >= 0 && pct <= 100) return pct;
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }
}
