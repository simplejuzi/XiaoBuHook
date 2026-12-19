package com.xiaobu.condition;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 模块自身进程的管理页（仿 OPlusKey 的「更多选项」）：
 *   运行状态（小布版本 / root / 模块加载 / 条件数量）、已配置条件总览与清除、
 *   导入导出 JSON、日志查看与清空、一键重启小布作用域。
 *
 * 条件文件位于小布私有目录，需要 root（su）读写；没有 root 时界面会提示。
 */
public class SettingsActivity extends Activity {

    private static final int C_BG = 0xFF000000;
    private static final int C_CARD = 0xFF1A1A1C;
    private static final int C_FILL = 0xFF26262A;
    private static final int C_TEXT = 0xFFEDEDED;
    private static final int C_SUB = 0xFF8A8A8F;
    private static final int C_BLUE = 0xFF1A8CFF;
    private static final int C_RED = 0xFFEB493D;
    private static final int C_GREEN = 0xFF3DDC84;
    private static final int C_ORANGE = 0xFFFFA726;

    static final String URL_COOLAPK = "https://www.coolapk.com/u/2456761";
    static final String URL_GITHUB = "https://github.com/simplejuzi/XiaoBuHook";
    static final String URL_RELEASES = URL_GITHUB + "/releases";
    private static final String PREF_FIRST_RUN = "xb_guide_shown";

    private final Handler main = new Handler(Looper.getMainLooper());
    private TextView tvVersion, tvRoot, tvPid, tvModule, tvCount, tvCallRing;
    private TextView tvDiag;
    private TextView tvWxNotify, tvWxState;
    private LinearLayout condList;
    private String cachedCondJson;

    // 版本更新
    private TextView tvUpdateState, tvUpdateNote, tvUpdateBtn, tvUpdateProgressText;
    private ProgressBar updateProgress;
    private LinearLayout updateProgressBox;
    private UpdateManager.Release latestRelease;
    private File downloadedApk;
    private volatile boolean downloading;
    private AtomicBoolean downloadCancel;
    private volatile boolean checkingUpdate;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean wxNotify = WeChatCallMonitor.hasNotificationAccess(this);
        WeChatCallMonitor.log(this, "管理页打开 通知使用权=" + wxNotify
                + " 监听已连接=" + WeChatCallMonitor.isListenerConnected());
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        // targetSdk 35 强制 edge-to-edge：手动把状态栏/导航栏高度让出来
        sv.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = 0, bottom = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                top = bars.top;
                bottom = bars.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            v.setPadding(0, top, 0, bottom);
            return insets;
        });
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, dp(12), pad, dp(32));
        sv.addView(root);

        // 标题
        TextView title = new TextView(this);
        title.setText("小布指令hook");
        title.setTextSize(24);
        title.setTextColor(C_TEXT);
        title.setTypeface(Coui.medium());
        root.addView(title);
        TextView sub = new TextView(this);
        sub.setText("v" + UpdateManager.currentVersion(this) + " · 针对小布指令 17.8.0");
        sub.setTextSize(13);
        sub.setTextColor(C_SUB);
        sub.setPadding(0, dp(2), 0, dp(14));
        root.addView(sub);

        // —— 运行状态 ——
        root.addView(sectionTitle("运行状态"));
        LinearLayout status = card();
        tvVersion = addInfoRow(status, "小布指令版本", "读取中…");
        tvRoot = addInfoRow(status, "root 权限", "读取中…");
        tvPid = addInfoRow(status, "小布进程", "读取中…");
        tvModule = addInfoRow(status, "模块加载（最近一次）", "读取中…");
        tvCount = addInfoRow(status, "已配置条件", "读取中…");
        tvCallRing = addInfoRow(status, "来电响铃指令", "读取中…");
        root.addView(status);

        LinearLayout quick = new LinearLayout(this);
        quick.setOrientation(LinearLayout.HORIZONTAL);
        quick.setPadding(0, dp(10), 0, 0);
        TextView btnRefresh = actionBtn("刷新状态", C_BLUE);
        btnRefresh.setOnClickListener(v -> refresh());
        TextView btnOpen = actionBtn("打开小布指令", C_TEXT);
        btnOpen.setOnClickListener(v -> {
            if (!AppRestarter.openTarget(this)) {
                Toast.makeText(this, "未找到小布指令，请确认已安装", Toast.LENGTH_SHORT).show();
            }
        });
        quick.addView(btnRefresh);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(dp(10), 1);
        quick.addView(new View(this), gap);
        quick.addView(btnOpen);
        root.addView(quick);
        TextView btnRestart = actionBtn("重启小布指令", C_TEXT);
        btnRestart.setOnClickListener(v -> {
            Toast.makeText(this, "正在重启小布指令…", Toast.LENGTH_SHORT).show();
            AppRestarter.restart(this, (ok, message) ->
                    Toast.makeText(this, message, Toast.LENGTH_LONG).show());
        });
        LinearLayout restartWrap = new LinearLayout(this);
        restartWrap.setOrientation(LinearLayout.HORIZONTAL);
        restartWrap.setPadding(0, dp(10), 0, 0);
        restartWrap.addView(btnRestart, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(restartWrap);

        // —— 微信语音/视频来电：监听在小布进程，这里只显示日志 ——
        root.addView(sectionTitle("微信语音/视频来电"));
        LinearLayout wechatCard = card();
        TextView wechatHint = new TextView(this);
        wechatHint.setText("触发条件在小布自动指令的「如果」里添加「微信语音/视频来电」。本应用用「通知使用权」监听微信通知并负责响铃（不需要 root）；小布有 root 时宿主通道也会兜底，并执行这条自动指令的「就」任务。日志都写在本应用里。");
        wechatHint.setTextSize(12);
        wechatHint.setTextColor(C_SUB);
        wechatHint.setLineSpacing(dp(2), 1f);
        wechatHint.setPadding(0, dp(4), 0, dp(8));
        wechatCard.addView(wechatHint);
        wechatCard.addView(line());
        tvWxNotify = addInfoRow(wechatCard, "通知使用权",
                WeChatCallMonitor.hasNotificationAccess(this) ? "已开启" : "未开启（必需）");
        wechatCard.addView(line());
        LinearLayout rowWxNotifySet = clickableRow("打开通知使用权",
                "系统设置 → 通知使用权 → 小布指令hook", C_BLUE);
        rowWxNotifySet.setOnClickListener(v -> openNotificationAccessSettings());
        wechatCard.addView(rowWxNotifySet);
        wechatCard.addView(line());
        tvWxState = addInfoRow(wechatCard, "监听连接",
                WeChatCallMonitor.isListenerConnected() ? "已连接" : "未连接（点下面按钮重绑）");
        wechatCard.addView(line());
        LinearLayout rowWxRebind = clickableRow("重新绑定监听",
                "断开或被清理后点这里，无需重启手机", C_BLUE);
        rowWxRebind.setOnClickListener(v -> {
            try {
                android.service.notification.NotificationListenerService.requestRebind(
                        new android.content.ComponentName(this, WeChatCallService.class));
                Toast.makeText(this, "已请求重新绑定，几秒后刷新看状态", Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Toast.makeText(this, "重绑失败：" + t, Toast.LENGTH_LONG).show();
            }
        });
        wechatCard.addView(rowWxRebind);
        wechatCard.addView(line());
        LinearLayout rowWxLog = clickableRow("查看微信监听日志",
                "日志由小布进程转发到本应用", C_TEXT);
        rowWxLog.setOnClickListener(v -> showWeChatLog());
        wechatCard.addView(rowWxLog);
        wechatCard.addView(line());
        LinearLayout rowWxCopy = clickableRow("复制日志（微信 + 小布运行）",
                "复制完整日志，直接粘贴发给开发者", C_BLUE);
        rowWxCopy.setOnClickListener(v -> copyAllLogs());
        wechatCard.addView(rowWxCopy);
        root.addView(wechatCard);

        // —— 版本更新 ——
        root.addView(sectionTitle("版本更新"));
        LinearLayout updateCard = card();
        LinearLayout upHead = new LinearLayout(this);
        upHead.setOrientation(LinearLayout.HORIZONTAL);
        upHead.setGravity(Gravity.CENTER_VERTICAL);
        upHead.setPadding(0, dp(10), 0, dp(6));
        TextView upCur = new TextView(this);
        upCur.setText("当前版本 v" + UpdateManager.currentVersion(this));
        upCur.setTextSize(14);
        upCur.setTextColor(C_TEXT);
        upCur.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        upHead.addView(upCur);
        TextView btnCheck = new TextView(this);
        btnCheck.setText("检查更新");
        btnCheck.setTextSize(13);
        btnCheck.setTextColor(C_BLUE);
        btnCheck.setPadding(dp(10), dp(4), dp(2), dp(4));
        btnCheck.setOnClickListener(v -> checkForUpdate(true));
        upHead.addView(btnCheck);
        updateCard.addView(upHead);

        tvUpdateState = new TextView(this);
        tvUpdateState.setText("准备检查更新…");
        tvUpdateState.setTextSize(13);
        tvUpdateState.setTextColor(C_SUB);
        tvUpdateState.setPadding(0, dp(2), 0, dp(8));
        updateCard.addView(tvUpdateState);

        tvUpdateNote = new TextView(this);
        tvUpdateNote.setTextSize(12);
        tvUpdateNote.setTextColor(C_SUB);
        tvUpdateNote.setVisibility(View.GONE);
        tvUpdateNote.setPadding(0, 0, 0, dp(8));
        updateCard.addView(tvUpdateNote);

        updateProgressBox = new LinearLayout(this);
        updateProgressBox.setOrientation(LinearLayout.VERTICAL);
        updateProgressBox.setVisibility(View.GONE);
        updateProgressBox.setPadding(0, dp(2), 0, dp(6));
        updateProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        updateProgress.setMax(100);
        try {
            updateProgress.setProgressTintList(android.content.res.ColorStateList.valueOf(C_BLUE));
        } catch (Throwable ignored) {
        }
        updateProgressBox.addView(updateProgress, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));
        tvUpdateProgressText = new TextView(this);
        tvUpdateProgressText.setTextSize(12);
        tvUpdateProgressText.setTextColor(C_SUB);
        tvUpdateProgressText.setPadding(0, dp(4), 0, 0);
        updateProgressBox.addView(tvUpdateProgressText);
        updateCard.addView(updateProgressBox);

        tvUpdateBtn = new TextView(this);
        tvUpdateBtn.setTextSize(14);
        tvUpdateBtn.setTypeface(Coui.medium());
        tvUpdateBtn.setTextColor(C_BLUE);
        tvUpdateBtn.setGravity(Gravity.CENTER);
        GradientDrawable upBg = new GradientDrawable();
        upBg.setColor(C_FILL);
        upBg.setCornerRadius(dp(18));
        tvUpdateBtn.setBackground(upBg);
        tvUpdateBtn.setPadding(dp(8), dp(11), dp(8), dp(11));
        tvUpdateBtn.setVisibility(View.GONE);
        tvUpdateBtn.setOnClickListener(v -> onUpdateButton());
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        upLp.topMargin = dp(2);
        upLp.bottomMargin = dp(8);
        updateCard.addView(tvUpdateBtn, upLp);
        root.addView(updateCard);

        // —— 已配置的指令 ——
        root.addView(sectionTitle("已配置的指令"));
        LinearLayout condCard = card();
        condList = new LinearLayout(this);
        condList.setOrientation(LinearLayout.VERTICAL);
        condCard.addView(condList);
        root.addView(condCard);

        // —— 备份 / 恢复 ——
        root.addView(sectionTitle("备份与恢复"));
        LinearLayout backup = card();
        LinearLayout rowExport = clickableRow("导出条件到剪贴板", "复制全部条件 JSON", C_TEXT);
        rowExport.setOnClickListener(v -> exportConfig());
        backup.addView(rowExport);
        backup.addView(line());
        LinearLayout rowImport = clickableRow("从剪贴板导入", "覆盖当前全部条件", C_TEXT);
        rowImport.setOnClickListener(v -> importConfig());
        backup.addView(rowImport);
        backup.addView(line());
        LinearLayout rowClearAll = clickableRow("清空全部条件", "不会删除指令本身", C_RED);
        rowClearAll.setOnClickListener(v -> confirm("清空全部条件？", "所有指令将恢复为无限制执行。", () -> {
            new Thread(() -> {
                boolean ok = Shell.writeFile(Shell.COND_FILE, "{\n  \"v\": 2,\n  \"items\": {}\n}");
                toastMain(ok ? "已清空全部条件" : "清空失败：需要 root 权限");
                refresh();
            }).start();
        }));
        backup.addView(rowClearAll);
        root.addView(backup);

        // —— 运行日志 ——
        root.addView(sectionTitle("运行日志"));
        LinearLayout logCard = card();
        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);
        TextView logTitle = new TextView(this);
        logTitle.setText("运行日志（最近 3000 字）");
        logTitle.setTextSize(14);
        logTitle.setTextColor(C_TEXT);
        logTitle.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        logHead.addView(logTitle);
        TextView btnClearLog = new TextView(this);
        btnClearLog.setText("清空");
        btnClearLog.setTextSize(13);
        btnClearLog.setTextColor(C_BLUE);
        btnClearLog.setPadding(dp(10), dp(4), dp(2), dp(4));
        btnClearLog.setOnClickListener(v -> new Thread(() -> {
            Shell.rm(Shell.DIAG_FILE);
            Shell.rm(Shell.LAST_FILE);
            toastMain("日志已清空");
            refresh();
        }).start());
        logHead.addView(btnClearLog);
        logCard.addView(logHead);
        tvDiag = new TextView(this);
        tvDiag.setTextSize(11);
        tvDiag.setTextColor(C_SUB);
        tvDiag.setTypeface(android.graphics.Typeface.MONOSPACE);
        tvDiag.setPadding(0, dp(8), 0, 0);
        tvDiag.setTextIsSelectable(true);
        logCard.addView(tvDiag);
        root.addView(logCard);

        // —— 使用说明与关于 ——
        root.addView(sectionTitle("使用说明与关于"));
        LinearLayout about = card();
        LinearLayout rowGuide = clickableRow("使用说明", "三步上手：启用模块 → 重启小布 → 编辑指令设置条件", C_TEXT);
        rowGuide.setOnClickListener(v -> showGuide(false));
        about.addView(rowGuide);
        about.addView(line());
        about.addView(linkRow("作者酷安主页", "反馈问题 · 获取更新动态", URL_COOLAPK));
        about.addView(line());
        about.addView(linkRow("GitHub 仓库", "simplejuzi/XiaoBuHook · 源码与说明", URL_GITHUB));
        about.addView(line());
        about.addView(linkRow("GitHub Releases", "手动下载最新版 / 历史版本", URL_RELEASES));
        about.addView(line());
        LinearLayout rowCopy = clickableRow("复制项目链接", "把模块分享给朋友", C_TEXT);
        rowCopy.setOnClickListener(v -> {
            copyText("小布指令hook：" + URL_GITHUB + "\n作者酷安：" + URL_COOLAPK);
            Toast.makeText(this, "已复制项目链接", Toast.LENGTH_SHORT).show();
        });
        about.addView(rowCopy);
        root.addView(about);

        TextView tip = new TextView(this);
        tip.setText("免责声明：本项目仅用于个人学习与设备自动化体验优化，请勿用于违反法律法规或侵犯他人权益的用途。修改系统应用运行逻辑存在一定风险，使用前请确保了解如何通过 LSPosed 停用模块。");
        tip.setTextSize(12);
        tip.setTextColor(C_SUB);
        tip.setLineSpacing(dp(3), 1f);
        tip.setPadding(dp(6), dp(16), dp(6), 0);
        root.addView(tip);

        TextView footer = new TextView(this);
        footer.setText("小布指令hook v" + UpdateManager.currentVersion(this)
                + " · 作者 simplejuzi\n" + URL_COOLAPK);
        footer.setTextSize(12);
        footer.setTextColor(0xFF6B6B70);
        footer.setGravity(Gravity.CENTER);
        footer.setPadding(0, dp(18), 0, 0);
        root.addView(footer);

        setContentView(sv);
        refresh();
        checkForUpdate(false);

        boolean shown = getSharedPreferences("xb_settings", MODE_PRIVATE).getBoolean(PREF_FIRST_RUN, false);
        if (!shown) {
            getSharedPreferences("xb_settings", MODE_PRIVATE).edit().putBoolean(PREF_FIRST_RUN, true).apply();
            main.postDelayed(() -> showGuide(true), 350);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tvWxNotify != null) {
            boolean n = WeChatCallMonitor.hasNotificationAccess(this);
            tvWxNotify.setText(n ? "已开启" : "未开启（必需）");
            tvWxNotify.setTextColor(n ? C_GREEN : C_ORANGE);
        }
        if (tvWxState != null) {
            boolean c = WeChatCallMonitor.isListenerConnected();
            tvWxState.setText(c ? "已连接" : "未连接（点下面按钮重绑）");
            tvWxState.setTextColor(c ? C_GREEN : C_ORANGE);
        }
    }

    @Override
    protected void onDestroy() {
        if (downloading && downloadCancel != null) downloadCancel.set(true);
        super.onDestroy();
    }

    private void openNotificationAccessSettings() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
                i.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        new android.content.ComponentName(this, WeChatCallService.class)
                                .flattenToString());
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                return;
            } catch (Throwable ignored) {
            }
        }
        openWeChatSetting(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
                "无法打开通知使用权设置");
    }

    private void openWeChatSetting(String action, String errorMsg) {
        try {
            Intent i = new Intent(action);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, errorMsg + "：" + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showWeChatLog() {
        final String shown;
        String log = Diag.readTail(this, "xb_wechat_diag.txt", 6000);
        if (log == null || log.trim().isEmpty()) {
            shown = "暂无日志。先确认小布已授予 root、自动指令带「微信语音/视频来电」并保存，然后打一次微信语音/视频电话。";
        } else {
            shown = log;
        }
        new AlertDialog.Builder(this)
                .setTitle("微信监听日志")
                .setMessage(shown)
                .setPositiveButton("关闭", null)
                .setNegativeButton("复制日志", (d, w) -> {
                    copyText(shown);
                    Toast.makeText(this, "日志已复制，直接粘贴发给开发者", Toast.LENGTH_LONG).show();
                })
                .setNeutralButton("清空", (d, w) -> {
                    Diag.clear(this, "xb_wechat_diag.txt");
                    Toast.makeText(this, "已清空微信监听日志", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    /** 复制模块 App 收到的微信监听日志 + 小布运行日志。 */
    private void copyAllLogs() {
        new Thread(() -> {
            String wechat = Diag.readTail(this, "xb_wechat_diag.txt", 16000);
            String moduleDiag = Diag.readTail(this, 8000);
            String xiaobu = null;
            String xiaobuError = null;
            try {
                Shell.Read r = Shell.read(Shell.DIAG_FILE);
                if (r.ok) xiaobu = r.content;
                else xiaobuError = r.error == null
                        ? "（小布日志不存在：模块没被加载进小布。请在 LSPosed 里确认模块已启用、作用域勾选「小布指令」，再点本页「重启小布指令」）"
                        : r.error;
            } catch (Throwable t) {
                xiaobuError = "读取失败：" + t;
            }
            String time;
            try {
                time = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                        java.util.Locale.getDefault()).format(new java.util.Date());
            } catch (Throwable t) {
                time = "";
            }
            StringBuilder env = new StringBuilder();
            try {
                boolean root = Shell.hasRoot();
                env.append("root: ").append(root ? "可用" : "不可用").append('\n');
                Shell.Result pid = Shell.exec("su", "-c", "pidof com.coloros.shortcuts");
                env.append("小布进程: ")
                        .append(pid.ok ? (pid.out == null || pid.out.trim().isEmpty()
                                ? "未运行" : pid.out.trim()) : "查询失败")
                        .append('\n');
                for (String dir : new String[]{
                        "/data/user/0/com.coloros.shortcuts/files",
                        "/data/user_de/0/com.coloros.shortcuts/files"}) {
                    Shell.Result ls = Shell.exec("su", "-c",
                            "ls -l '" + dir + "' 2>&1 | head -20");
                    env.append(dir).append(":\n")
                            .append(ls.out == null ? "" : ls.out.trim()).append('\n');
                }
                Shell.Result pkg = Shell.exec("su", "-c",
                        "dumpsys package com.coloros.shortcuts 2>/dev/null"
                                + " | grep -E 'dataDir|userId=|codePath' | head -5");
                env.append("包信息: ").append('\n')
                        .append(pkg.out == null ? "" : pkg.out.trim()).append('\n');
                String pidStr = pid.ok && pid.out != null ? pid.out.trim() : "";
                String firstPid = pidStr.isEmpty() ? ""
                        : pidStr.split("\\s+")[0];
                if (!firstPid.isEmpty()) {
                    Shell.Result maps = Shell.exec("su", "-c",
                            "grep -c com.xiaobu /proc/" + firstPid + "/maps 2>/dev/null");
                    env.append("模块是否注入小布(maps): ")
                            .append(maps.out == null ? "" : maps.out.trim()).append('\n');
                }
                env.append("找到的 xb_diag.txt: ")
                        .append(Shell.findAny("xb_diag.txt").replace('\n', ' ')).append('\n');
                env.append("找到的 xb_conditions.json: ")
                        .append(Shell.findAny("xb_conditions.json").replace('\n', ' ')).append('\n');
                Shell.Result logs = Shell.exec("su", "-c",
                        "logcat -d -s XiaoBuCondition XiaoBuWX 2>/dev/null | tail -25");
                env.append("模块 logcat 尾部:\n")
                        .append(logs.out == null ? "" : logs.out.trim()).append('\n');
                Shell.Result lsPkg = Shell.exec("su", "-c",
                        "ls -la /data/data/com.coloros.shortcuts 2>&1 | head -15");
                env.append("/data/data/com.coloros.shortcuts:\n")
                        .append(lsPkg.out == null ? "" : lsPkg.out.trim()).append('\n');
            } catch (Throwable t) {
                env.append("自检失败: ").append(t).append('\n');
            }
            StringBuilder sb = new StringBuilder();
            sb.append("小布指令hook 日志\n");
            sb.append("版本: ").append(UpdateManager.currentVersion(this)).append('\n');
            sb.append("时间: ").append(time).append('\n');
            sb.append("\n=== 自检 ===\n");
            sb.append(env).append('\n');
            sb.append("\n=== 微信监听日志（由小布转发到模块 App） ===\n");
            sb.append(wechat == null || wechat.trim().isEmpty() ? "（空）" : wechat).append('\n');
            sb.append("\n=== 模块 App 运行日志 ===\n");
            sb.append(moduleDiag == null || moduleDiag.trim().isEmpty() ? "（空）" : moduleDiag).append('\n');
            sb.append("\n=== 小布运行日志 ===\n");
            if (xiaobu != null && !xiaobu.trim().isEmpty()) sb.append(xiaobu).append('\n');
            else sb.append(xiaobuError == null ? "（空）" : xiaobuError).append('\n');
            final String text = sb.toString();
            runOnUiThread(() -> {
                copyText(text);
                Toast.makeText(this, "完整日志已复制，直接粘贴发给开发者", Toast.LENGTH_LONG).show();
            });
        }, "xb-copy-logs").start();
    }

    // ———————————————————— 使用说明与链接 ————————————————————

    private void showGuide(boolean firstRun) {
        String text = "小布指令hook 需要配合 LSPosed 使用，三步上手：\n\n"
                + "1. 在 LSPosed 管理器中启用「小布指令hook」，作用域只勾选「小布指令」。\n\n"
                + "2. 回到本页点「重启小布指令」（或在系统里强行停止小布后重新打开）。\n\n"
                + "3. 打开小布指令 → 编辑任意一条已有的自动指令 → 在「如果 / 就」下方找到「执行条件」，按需开启并选择 App、屏幕、锁屏、时间段、充电状态或电量阈值。\n\n"
                + "• 每条指令的条件独立保存，互不影响；支持「复制 / 粘贴」套用到其它指令。\n"
                + "• 来电自动响铃：在指令的「如果」里点「来电」触发项（标题下有点击提示），可切到来电 / 未接来电；点「选择联系人」可多选联系人并显示勾选状态，不选 = 全部来电。音量用「就」里自带的铃声音量任务，来电时模块会自动切到响铃并关免打扰，挂断后恢复。\n"
                + "• 微信语音/视频来电响铃：打开「小布指令 → 编辑自动指令」，在「如果」的触发条件列表里添加「微信语音/视频来电」。监听和响铃全部在小布进程里完成（需要给小布 root 权限）：小布用 root 读取通知，识别「视频通话 / 语音通话」，命中后切响铃、提音量并执行这条自动指令；通话结束恢复响铃模式/免打扰，但音量不恢复。监听日志由小布转发到本应用，在本页「微信语音/视频来电」里查看和复制。\n"
                + "• 新建指令（含未保存的新建页）同样有「执行条件」卡片，点保存后自动绑定到新指令。\n"
                + "• 本页读取状态、导入导出条件需要 root；在编辑页内设置条件不需要 root。\n"
                + "• 小布指令升级后若提示「未适配此版本」，请等待模块更新。\n\n"
                + "项目地址：" + URL_GITHUB + "\n作者酷安：" + URL_COOLAPK;
        new AlertDialog.Builder(this)
                .setTitle(firstRun ? "欢迎使用 小布指令hook" : "使用说明")
                .setMessage(text)
                .setPositiveButton("知道了", null)
                .setNeutralButton("复制全部", (d, w) -> {
                    copyText(text);
                    Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show();
                })
                .show();
    }

    private LinearLayout linkRow(String title, String sub, String url) {
        LinearLayout row = clickableRow(title, sub, C_TEXT);
        row.setOnClickListener(v -> openUrl(url));
        row.setOnLongClickListener(v -> {
            copyText(url);
            Toast.makeText(this, "已复制链接", Toast.LENGTH_SHORT).show();
            return true;
        });
        TextView arrow = new TextView(this);
        arrow.setText("↗");
        arrow.setTextSize(16);
        arrow.setTextColor(C_BLUE);
        arrow.setPadding(dp(10), 0, dp(2), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_VERTICAL;
        arrow.setLayoutParams(lp);
        row.addView(arrow);
        return row;
    }

    private void openUrl(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable t) {
            copyText(url);
            Toast.makeText(this, "没有可用浏览器，链接已复制到剪贴板", Toast.LENGTH_LONG).show();
        }
    }

    private void copyText(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("xiaobu_hook", text));
        } catch (Throwable ignored) {
        }
    }

    // ———————————————————— 数据加载 ————————————————————

    private void refresh() {
        new Thread(() -> {
            final String ver = targetVersion();
            final boolean root = Shell.hasRoot();
            final String pidText = root ? runningPid() : null;
            final Shell.Read diagRead = Shell.read(Shell.DIAG_FILE);
            final Shell.Read condRead = Shell.read(Shell.COND_FILE);
            final Shell.Read callRead = Shell.read(Shell.CALL_FILE);
            final String diag = diagRead.ok ? diagRead.content : null;
            cachedCondJson = condRead.ok ? condRead.content : null;

            final Boot boot = parseBoot(diag);
            final List<Config> cfgs = new ArrayList<>();
            final List<Integer> ids = new ArrayList<>();
            if (condRead.ok && condRead.content != null) {
                try {
                    JSONObject j = new JSONObject(condRead.content);
                    JSONObject items = j.optJSONObject("items");
                    if (items != null) {
                        Iterator<String> keys = items.keys();
                        while (keys.hasNext()) {
                            String k = keys.next();
                            try {
                                int cid = Integer.parseInt(k);
                                if (cid <= 0) continue; // 新建未保存的临时配置，不展示
                                ids.add(cid);
                                cfgs.add(Config.parse(items.optJSONObject(k).toString()));
                            } catch (Throwable ignoredEx) {
                            }
                        }
                    }
                } catch (Throwable t) {
                    Log.w(Config.TAG, "parse cond json in settings failed", t);
                }
            }
            final String diagTail;
            if (!diagRead.ok) {
                diagTail = diagRead.error == null
                        ? "（暂无日志：小布启动并加载模块后会生成）"
                        : "读取日志失败：" + brief(diagRead.error);
            } else if (diag == null || diag.trim().isEmpty()) {
                diagTail = "（暂无日志）";
            } else {
                diagTail = diag.length() > 3000 ? "…" + diag.substring(diag.length() - 3000) : diag;
            }

            main.post(() -> {
                boolean adapted = "17.8.0".equals(ver);
                tvVersion.setText(ver == null ? "未检测到（未安装或无权查询）" : ver + (adapted ? " · 已适配" : " · 未适配此版本"));
                tvVersion.setTextColor(adapted ? C_GREEN : C_ORANGE);
                tvRoot.setText(root ? "可用" : "不可用（状态/配置管理受限）");
                tvRoot.setTextColor(root ? C_GREEN : C_ORANGE);
                if (!root) {
                    tvPid.setText("未知（需 root）");
                    tvPid.setTextColor(C_ORANGE);
                } else if (pidText == null) {
                    tvPid.setText("未运行");
                    tvPid.setTextColor(C_ORANGE);
                } else {
                    tvPid.setText("运行中 · pid " + pidText);
                    tvPid.setTextColor(C_GREEN);
                }
                if (!diagRead.ok) {
                    tvModule.setText(diagRead.error == null
                            ? "暂无记录（重启小布作用域并打开一次编辑页）"
                            : "读取失败：" + brief(diagRead.error));
                    tvModule.setTextColor(C_ORANGE);
                } else if (boot == null) {
                    tvModule.setText("未检测到（日志中无启动记录，请重启小布作用域）");
                    tvModule.setTextColor(C_ORANGE);
                } else {
                    tvModule.setText("已加载 · " + boot.version
                            + (boot.proc != null ? " · " + boot.proc : "")
                            + (boot.pid != null ? " (pid " + boot.pid + ")" : ""));
                    tvModule.setTextColor(C_GREEN);
                }
                if (condRead.ok) {
                    tvCount.setText(ids.size() + " 条指令");
                    tvCount.setTextColor(C_SUB);
                } else if (condRead.error == null) {
                    tvCount.setText("0 条指令（暂无数据文件）");
                    tvCount.setTextColor(C_SUB);
                } else {
                    tvCount.setText("读取失败：" + brief(condRead.error));
                    tvCount.setTextColor(C_ORANGE);
                }
                if (callRead.ok) {
                    tvCallRing.setText(countItems(callRead.content) + " 条指令");
                    tvCallRing.setTextColor(C_SUB);
                } else if (callRead.error == null) {
                    tvCallRing.setText("0 条指令（暂无数据文件）");
                    tvCallRing.setTextColor(C_SUB);
                } else {
                    tvCallRing.setText("读取失败：" + brief(callRead.error));
                    tvCallRing.setTextColor(C_ORANGE);
                }
                renderConds(ids, cfgs, condRead);
                tvDiag.setText(diagTail);
            });
        }, "xb-settings").start();
    }

    private void renderConds(List<Integer> ids, List<Config> cfgs, Shell.Read condRead) {
        condList.removeAllViews();
        if (ids.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(condRead.ok || condRead.error == null ? "暂无已配置条件的指令"
                    : "无法读取条件文件：" + brief(condRead.error));
            empty.setTextSize(14);
            empty.setTextColor(C_SUB);
            empty.setPadding(0, dp(6), 0, dp(6));
            condList.addView(empty);
            return;
        }
        for (int i = 0; i < ids.size(); i++) {
            if (i > 0) condList.addView(line());
            final int id = ids.get(i);
            Config cfg = cfgs.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, dp(10));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView t = new TextView(this);
            t.setText("指令 #" + id + (cfg.enabled ? "  · 已启用" : "  · 未启用"));
            t.setTextSize(15);
            t.setTextColor(cfg.enabled ? C_TEXT : C_SUB);
            t.setTypeface(Coui.medium());
            TextView s = new TextView(this);
            s.setText(EditPageInjector.summaryText(this, cfg));
            s.setTextSize(12);
            s.setTextColor(C_SUB);
            s.setPadding(0, dp(2), 0, 0);
            texts.addView(t);
            texts.addView(s);
            row.addView(texts);
            TextView del = new TextView(this);
            del.setText("清除");
            del.setTextSize(13);
            del.setTextColor(C_RED);
            del.setPadding(dp(12), dp(6), dp(2), dp(6));
            del.setOnClickListener(v -> confirm("清除指令 #" + id + " 的条件？",
                    "清除后这条指令恢复为无限制执行。", () -> removeCond(id)));
            row.addView(del);
            condList.addView(row);
        }
    }

    private void removeCond(int id) {
        new Thread(() -> {
            try {
                Shell.Read curRead = Shell.read(Shell.COND_FILE);
                if (!curRead.ok) {
                    toastMain("读取条件失败：" + (curRead.error == null ? "条件文件不存在" : brief(curRead.error)));
                    return;
                }
                JSONObject root = new JSONObject(curRead.content);
                JSONObject items = root.optJSONObject("items");
                if (items != null) items.remove(String.valueOf(id));
                boolean ok = Shell.writeFile(Shell.COND_FILE, root.toString(2));
                toastMain(ok ? "已清除指令 #" + id + " 的条件" : "写入失败");
            } catch (Throwable t) {
                toastMain("清除失败: " + t.getMessage());
            }
            refresh();
        }, "xb-rm").start();
    }

    // ———————————————————— 导入导出 ————————————————————

    private void exportConfig() {
        if (cachedCondJson == null || cachedCondJson.trim().isEmpty()) {
            Toast.makeText(this, "没有可导出的条件（或需要 root）", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("xb_conditions", cachedCondJson));
                Toast.makeText(this, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "复制失败: " + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void importConfig() {
        final EditText et = new EditText(this);
        et.setTextSize(12);
        et.setTextColor(C_TEXT);
        et.setHint("粘贴此前导出的 JSON");
        et.setHintTextColor(C_SUB);
        et.setTypeface(android.graphics.Typeface.MONOSPACE);
        et.setMinLines(8);
        et.setGravity(Gravity.TOP);
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (cs != null) et.setText(cs.toString());
            }
        } catch (Throwable ignored) {
        }
        new AlertDialog.Builder(this)
                .setTitle("从剪贴板导入")
                .setMessage("将覆盖当前全部条件，确定继续？")
                .setView(et)
                .setNegativeButton("取消", null)
                .setPositiveButton("导入", (d, w) -> {
                    String text = et.getText() == null ? "" : et.getText().toString().trim();
                    new Thread(() -> {
                        try {
                            JSONObject j = new JSONObject(text);
                            if (!j.has("items")) {
                                toastMain("内容不是有效的条件备份（缺少 items）");
                                return;
                            }
                            boolean ok = Shell.writeFile(Shell.COND_FILE, j.toString(2));
                            toastMain(ok ? "导入成功" : "写入失败：需要 root 权限");
                        } catch (Throwable t) {
                            toastMain("JSON 解析失败");
                        }
                        refresh();
                    }).start();
                })
                .show();
    }

    // ———————————————————— 小工具 ————————————————————

    private String targetVersion() {
        try {
            String v = getPackageManager().getPackageInfo(AppRestarter.TARGET, 0).versionName;
            if (v != null && !v.isEmpty()) return v;
        } catch (Throwable ignored) {
        }
        // 兜底：包可见性受限时，用 root 从 dumpsys 里取
        try {
            Shell.Result r = Shell.exec("su", "-c",
                    "dumpsys package " + AppRestarter.TARGET + " 2>/dev/null | grep -m1 versionName");
            if (r.ok && r.out != null) {
                for (String line : r.out.split("\n")) {
                    int i = line.indexOf("versionName=");
                    if (i >= 0) {
                        String v = line.substring(i + "versionName=".length()).trim();
                        if (!v.isEmpty()) return v;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private String runningPid() {
        try {
            Shell.Result r = Shell.pidOf(AppRestarter.TARGET);
            if (r.ok && r.out != null) {
                String s = r.out.trim();
                if (!s.isEmpty()) {
                    // pidof 多进程时用空格分隔，取第一个
                    String first = s.split("\\s+")[0];
                    if (first.matches("\\d+")) return first;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int countItems(String json) {
        try {
            JSONObject items = new JSONObject(json).optJSONObject("items");
            if (items == null) return 0;
            int n = 0;
            Iterator<String> keys = items.keys();
            while (keys.hasNext()) {
                try {
                    if (Integer.parseInt(keys.next()) > 0) n++;
                } catch (Throwable ignored) {
                }
            }
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static final class Boot {
        String version;
        String pid;
        String proc;
    }

    /** 从诊断日志里找最后一条「[BOOT] vX pid=.. proc=..」并解析。 */
    private static Boot parseBoot(String diag) {
        if (diag == null) return null;
        String last = null;
        for (String line : diag.split("\n")) {
            if (line.contains("[BOOT] v")) last = line.trim();
        }
        if (last == null) return null;
        Boot b = new Boot();
        int bi = last.indexOf("[BOOT] ");
        String rest = last.substring(bi + 7).trim();
        int sp = rest.indexOf(' ');
        b.version = sp > 0 ? rest.substring(0, sp) : rest;
        for (String tok : (sp > 0 ? rest.substring(sp + 1) : "").split("\\s+")) {
            if (tok.startsWith("pid=")) b.pid = tok.substring(4);
            else if (tok.startsWith("proc=")) b.proc = tok.substring(5);
        }
        return b;
    }

    private static String brief(String s) {
        if (s == null) return "未知错误";
        String t = s.replace("\n", " ").trim();
        if (t.length() > 80) t = t.substring(0, 80) + "…";
        return t;
    }


    // ———————————————————— 版本更新 ————————————————————

    private void checkForUpdate(boolean manual) {
        if (checkingUpdate || downloading) {
            if (manual) Toast.makeText(this, "正在进行更新操作，请稍候", Toast.LENGTH_SHORT).show();
            return;
        }
        checkingUpdate = true;
        tvUpdateState.setText("正在检查更新…");
        tvUpdateState.setTextColor(C_SUB);
        if (manual) tvUpdateBtn.setVisibility(View.GONE);
        UpdateManager.checkLatest(this, (rel, err) -> main.post(() -> {
            checkingUpdate = false;
            if (err != null) {
                tvUpdateState.setText("检查更新失败：" + err + "（可点下方 GitHub Releases 手动下载）");
                tvUpdateState.setTextColor(manual ? C_ORANGE : C_SUB);
                if (manual) Toast.makeText(this, "检查更新失败：" + err, Toast.LENGTH_SHORT).show();
                return;
            }
            latestRelease = rel;
            String cur = UpdateManager.currentVersion(this);
            int cmp = UpdateManager.compareVersion(rel.version, cur);
            if (cmp <= 0) {
                tvUpdateState.setText("已是最新版本（v" + cur + "）");
                tvUpdateState.setTextColor(C_GREEN);
                tvUpdateNote.setVisibility(View.GONE);
                tvUpdateBtn.setVisibility(View.GONE);
                if (manual) Toast.makeText(this, "已是最新版本", Toast.LENGTH_SHORT).show();
            } else {
                tvUpdateState.setText("发现新版本 v" + rel.version + "（当前 v" + cur + "）");
                tvUpdateState.setTextColor(C_BLUE);
                showNotes(rel.notes);
                tvUpdateBtn.setText("立即下载并更新" + (rel.size > 0 ? "（" + mb(rel.size) + " MB）" : ""));
                tvUpdateBtn.setVisibility(View.VISIBLE);
            }
        }));
    }

    private void showNotes(String notes) {
        if (notes == null || notes.trim().isEmpty()) {
            tvUpdateNote.setVisibility(View.GONE);
            return;
        }
        String n = notes.trim();
        if (n.length() > 400) n = n.substring(0, 400) + "…";
        tvUpdateNote.setText(n);
        tvUpdateNote.setVisibility(View.VISIBLE);
    }

    private void onUpdateButton() {
        if (downloading) {
            if (downloadCancel != null) downloadCancel.set(true);
            return;
        }
        if (downloadedApk != null && downloadedApk.exists()) {
            installApk(downloadedApk);
            return;
        }
        if (latestRelease == null || latestRelease.downloadUrl == null) return;
        if (UpdateManager.compareVersion(latestRelease.version, UpdateManager.currentVersion(this)) <= 0) return;
        startDownload(latestRelease);
    }

    private void startDownload(UpdateManager.Release rel) {
        downloading = true;
        downloadCancel = new AtomicBoolean(false);
        downloadedApk = null;
        updateProgressBox.setVisibility(View.VISIBLE);
        updateProgress.setProgress(0);
        tvUpdateProgressText.setText("准备下载…");
        tvUpdateBtn.setText("取消下载");
        tvUpdateBtn.setTextColor(C_TEXT);
        tvUpdateState.setText("正在下载 v" + rel.version + "…");
        tvUpdateState.setTextColor(C_BLUE);
        tvUpdateNote.setVisibility(View.GONE);
        final File dest = UpdateManager.apkFile(this);
        final AtomicBoolean cancel = downloadCancel;
        UpdateManager.download(rel, dest, new UpdateManager.DownloadCallback() {
            private long lastUi = 0;

            @Override
            public void onProgress(long downloaded, long total) {
                long now = System.currentTimeMillis();
                if (now - lastUi < 80 && (total <= 0 || downloaded < total)) return;
                lastUi = now;
                main.post(() -> {
                    if (!downloading) return;
                    int pct = total > 0 ? (int) Math.min(100, downloaded * 100 / total) : 0;
                    updateProgress.setProgress(pct);
                    tvUpdateProgressText.setText(pct + "%  ·  " + mb(downloaded) + " MB"
                            + (total > 0 ? " / " + mb(total) + " MB" : ""));
                });
            }

            @Override
            public void onFinish(File file, String error) {
                main.post(() -> {
                    downloading = false;
                    tvUpdateBtn.setTextColor(C_BLUE);
                    if (error != null) {
                        updateProgressBox.setVisibility(View.GONE);
                        if (UpdateManager.CANCELED.equals(error)) {
                            tvUpdateState.setText("已取消下载");
                            tvUpdateState.setTextColor(C_SUB);
                            tvUpdateBtn.setText("重新下载并更新");
                        } else {
                            tvUpdateState.setText("下载失败：" + error);
                            tvUpdateState.setTextColor(C_ORANGE);
                            tvUpdateBtn.setText("重试下载");
                        }
                        tvUpdateBtn.setVisibility(View.VISIBLE);
                        return;
                    }
                    downloadedApk = file;
                    updateProgress.setProgress(100);
                    tvUpdateProgressText.setText("100%  ·  " + mb(file.length()) + " MB  ·  下载完成");
                    tvUpdateState.setText("新版本 v" + rel.version + " 已下载，正在打开安装…");
                    tvUpdateState.setTextColor(C_GREEN);
                    tvUpdateBtn.setText("安装更新");
                    tvUpdateBtn.setVisibility(View.VISIBLE);
                    installApk(file);
                });
            }
        }, cancel);
    }

    private void installApk(File apk) {
        if (apk == null || !apk.exists()) {
            Toast.makeText(this, "安装包不存在，请重新下载", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, "请允许本应用「安装未知应用」，返回后点「安装更新」", Toast.LENGTH_LONG).show();
            try {
                Intent s = new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                s.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(s);
            } catch (Throwable t) {
                Toast.makeText(this, "无法打开安装权限设置：" + t.getMessage(), Toast.LENGTH_SHORT).show();
            }
            return;
        }
        try {
            Uri uri = ApkProvider.uriFor(apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            i.setClipData(ClipData.newRawUri("apk", uri));
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "无法启动安装器：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private static String mb(long bytes) {
        return String.format(java.util.Locale.US, "%.1f", bytes / 1048576.0);
    }

    private void toastMain(String msg) {
        main.post(() -> Toast.makeText(this, msg, Toast.LENGTH_SHORT).show());
    }

    private void confirm(String title, String msg, Runnable onYes) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> onYes.run())
                .show();
    }

    private TextView sectionTitle(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(C_SUB);
        tv.setPadding(dp(6), dp(18), dp(6), dp(8));
        return tv;
    }

    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_CARD);
        bg.setCornerRadius(dp(20));
        card.setBackground(bg);
        card.setPadding(dp(16), dp(6), dp(16), dp(6));
        return card;
    }

    private TextView addInfoRow(LinearLayout card, String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(11), 0, dp(11));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(14);
        l.setTextColor(C_TEXT);
        l.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(l);
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(13);
        v.setTextColor(C_SUB);
        v.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.56));
        v.setGravity(Gravity.END);
        row.addView(v);
        card.addView(row);
        if (card.getChildCount() > 1) {
            // 之后的间隔由下面统一控制：这里保持紧凑，用 padding 分隔
        }
        return v;
    }

    private LinearLayout clickableRow(String title, String sub, int titleColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(titleColor);
        texts.addView(t);
        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextSize(12);
        s.setTextColor(C_SUB);
        s.setPadding(0, dp(2), 0, 0);
        texts.addView(s);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        row.addView(texts);
        return row;
    }

    private View line() {
        View v = new View(this);
        v.setBackgroundColor(0xFF2C2C30);
        v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        return v;
    }

    private TextView actionBtn(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setTypeface(Coui.medium());
        tv.setTextColor(color);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(C_FILL);
        bg.setCornerRadius(dp(18));
        tv.setBackground(bg);
        tv.setPadding(dp(8), dp(12), dp(8), dp(12));
        tv.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return tv;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density);
    }

}
