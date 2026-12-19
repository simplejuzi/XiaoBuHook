package com.xiaobu.condition;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.util.Log;

/**
 * 一键重启「小布指令」App，让 LSPosed 作用域注入重新加载、配置立即生效。
 *
 * 策略（自动择优）：
 *   1) root：su 执行 am force-stop —— 最彻底，能杀掉前台/常驻进程；
 *   2) 无 root：ActivityManager.killBackgroundProcesses —— 普通权限即可，但杀不掉前台进程；
 *   3) 无论哪种，最后尝试重新拉起小布主界面，使其成为「重启」而非单纯「停止」。
 *
 * 注意：本类运行在模块自身进程（非 hook 进程），无需任何 Xposed API。
 */
public final class AppRestarter {

    public static final String TARGET = "com.coloros.shortcuts";

    public interface Callback {
        /** @param success 是否成功停止了小布进程 */
        void onResult(boolean success, String message);
    }

    private AppRestarter() {}

    public static void restart(final Context ctx, final Callback cb) {
        new Thread(() -> {
            boolean rootStopped = suForceStop();
            boolean bgKilled = false;
            if (!rootStopped) {
                bgKilled = killBackground(ctx);
            }
            boolean launched = launchApp(ctx);

            StringBuilder msg = new StringBuilder();
            if (rootStopped) {
                msg.append("已通过 root 强制停止小布");
            } else if (bgKilled) {
                msg.append("已结束小布后台进程（前台进程可能未被停止）");
            } else {
                msg.append("无法停止小布：设备未授予 root 权限，且无 KILL_BACKGROUND_PROCESSES 能力。"
                        + "请在 LSPosed 中强制停止小布，或给本模块授权 root。");
            }
            if (launched) {
                msg.append("，并已重新打开小布。");
            } else {
                msg.append("。请手动打开一次小布以加载模块。");
            }

            Log.i(Config.TAG, "restart: root=" + rootStopped + " bg=" + bgKilled + " launched=" + launched);
            final String finalMsg = msg.toString();
            final boolean ok = rootStopped || bgKilled;
            if (cb != null) cb.onResult(ok, finalMsg);
        }, "xb-restart").start();
    }

    /** 通过 su 强制停止目标进程（需 root，LSPosed 环境一般具备）。 */
    private static boolean suForceStop() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "am force-stop " + TARGET});
            int code = p.waitFor();
            return code == 0;
        } catch (Throwable t) {
            Log.d(Config.TAG, "su force-stop 不可用: " + t.getMessage());
            return false;
        } finally {
            if (p != null) p.destroy();
        }
    }

    /** 无 root 兜底：结束目标后台进程（普通 App 可调用，需声明 KILL_BACKGROUND_PROCESSES）。 */
    private static boolean killBackground(Context ctx) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            am.killBackgroundProcesses(TARGET);
            return true;
        } catch (Throwable t) {
            Log.d(Config.TAG, "killBackgroundProcesses 失败: " + t.getMessage());
            return false;
        }
    }

    /** 打开小布指令主界面（管理页「打开小布指令」按钮）。 */
    public static boolean openTarget(Context ctx) {
        return launchApp(ctx);
    }

    /** 重新拉起小布主界面，使「停止」变成真正的「重启」。 */
    private static boolean launchApp(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            Intent i = pm.getLaunchIntentForPackage(TARGET);
            if (i == null) return false;
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (Throwable t) {
            Log.d(Config.TAG, "launchApp 失败: " + t.getMessage());
            return false;
        }
    }
}
