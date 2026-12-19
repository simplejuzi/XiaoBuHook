package com.xiaobu.condition;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.net.Uri;
import android.provider.ContactsContract;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.NumberPicker;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 往小布「编辑自动指令」页内嵌一张 COUI 风格的「执行条件」卡片（v4）。
 *
 * 交互：
 *   - 编辑页内：分区小标题 + 圆角卡片行（图标 / 标题+摘要 / 箭头）
 *   - 点击后弹出 COUI 底部弹层：总开关 + 各条件独立开关（黑名单/白名单/屏幕/锁屏/时间段/充电）
 *     + AND/OR 组合 + 检测失败策略 + 复制/粘贴条件 + 可折叠调试信息
 */
public final class EditPageInjector {

    private static final int ID_RECYCLER_VIEW = 0x7f0904e0; // R.id.recycler_view
    private static final String TAG_CARD = "xb_condition_card";
    private static final String TAG_CALL_CARD = "xb_call_ring_card";
    private static final String TAG_WECHAT_CARD = "xb_wechat_card";
    public static final int REQ_CONTACT = 0x58A1;

    public static void inject(final Activity activity, final int shortcutId,
                              final ConditionStore store) {
        inject(activity, shortcutId, store, null);
    }

    public static void inject(final Activity activity, final int shortcutId,
                              final ConditionStore store, final CallRingStore callStore) {
        inject(activity, shortcutId, store, callStore, true);
    }

    public static void inject(final Activity activity, final int shortcutId,
                              final ConditionStore store, final CallRingStore callStore,
                              final boolean freshStart) {
        inject(activity, shortcutId, store, callStore, null, freshStart);
    }

    public static void inject(final Activity activity, final int shortcutId,
                              final ConditionStore store, final CallRingStore callStore,
                              final WeChatRingStore weChatStore, final boolean freshStart) {
        if (activity == null) return;
        final boolean isNew = shortcutId <= 0;
        if (isNew && freshStart) {
            // 新建指令尚未保存（id=0）：清掉上一次新建未保存残留的临时配置
            try {
                if (store != null && store.has(0)) {
                    store.remove(0);
                    store.save();
                }
            } catch (Throwable t) {
                Log.w(Config.TAG, "清理临时条件失败: " + t.getMessage());
            }
            try {
                if (callStore != null && callStore.has(0)) {
                    callStore.remove(0);
                    callStore.save();
                }
            } catch (Throwable t) {
                Log.w(Config.TAG, "清理临时来电响铃配置失败: " + t.getMessage());
            }
            try {
                if (weChatStore != null && weChatStore.has(0)) {
                    weChatStore.remove(0);
                    weChatStore.save();
                    WeChatConfigSync.push(activity, weChatStore);
                }
            } catch (Throwable t) {
                Log.w(Config.TAG, "清理临时微信来电配置失败: " + t.getMessage());
            }
        }
        activity.runOnUiThread(() -> {
            try {
                View rv = activity.findViewById(ID_RECYCLER_VIEW);
                if (rv == null || !(rv.getParent() instanceof ViewGroup)) {
                    Log.w(Config.TAG, "未找到 recycler_view 容器，跳过注入");
                    return;
                }
                ViewGroup container = (ViewGroup) rv.getParent();
                for (int i = container.getChildCount() - 1; i >= 0; i--) {
                    Object tag = container.getChildAt(i).getTag();
                    if (TAG_CARD.equals(tag) || TAG_CALL_CARD.equals(tag)
                            || TAG_WECHAT_CARD.equals(tag)) {
                        container.removeViewAt(i);
                    }
                }
                int index = container.indexOfChild(rv) + 1;
                View card = buildCard(activity, shortcutId, store);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.setMargins(Coui.dp(activity, 16), Coui.dp(activity, 8),
                        Coui.dp(activity, 16), Coui.dp(activity, 4));
                card.setLayoutParams(lp);
                container.addView(card, index);
                if (weChatStore != null) {
                    View wxCard = buildWeChatCard(activity, shortcutId, weChatStore);
                    LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
                    wlp.setMargins(Coui.dp(activity, 16), Coui.dp(activity, 8),
                            Coui.dp(activity, 16), Coui.dp(activity, 4));
                    wxCard.setLayoutParams(wlp);
                    container.addView(wxCard, index + 1);
                }
                WeChatConfigSync.push(activity, weChatStore);
                Log.i(Config.TAG, "COUI 条件卡片注入 OK, #" + shortcutId + " new=" + isNew);
            } catch (Throwable t) {
                Log.e(Config.TAG, "注入卡片失败", t);
            }
            attachCallTriggerHint(activity);
        });
    }

    /** 分区小标题（与原生「如果/就/其他设置」对齐）。 */
    private static TextView sectionLabel(Context c, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setTextColor(Coui.textSecondary(c));
        tv.setTypeface(Coui.medium());
        int padLr = Coui.dimen(c, "coui_card_list_item_left_padding", 32);
        tv.setPadding(padLr, Coui.dp(c, 8), padLr, Coui.dp(c, 6));
        return tv;
    }

    /** 编辑页内嵌卡片：标题 + 卡片行（图标 / 标题+摘要 / 箭头）。 */
    private static View buildCard(Activity a, int shortcutId, ConditionStore store) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setTag(TAG_CARD);
        wrap.addView(sectionLabel(a, "执行条件"));

        final Config cur = store.get(shortcutId);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Coui.cardBg(a));
        bg.setCornerRadius(Coui.dp(a, 20));
        card.setBackground(bg);
        card.setPadding(Coui.dp(a, 16), Coui.dp(a, 14), Coui.dp(a, 16), Coui.dp(a, 14));

        // 左侧圆形图标
        TextView icon = new TextView(a);
        int isz = Coui.dp(a, 36);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = Coui.dp(a, 12);
        icon.setLayoutParams(ilp);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setShape(GradientDrawable.OVAL);
        ibg.setColor(cur.enabled ? blueBg(a) : Coui.fillThin(a));
        icon.setBackground(ibg);
        icon.setGravity(Gravity.CENTER);
        icon.setTextSize(15);
        icon.setTypeface(Coui.medium());
        icon.setTextColor(cur.enabled ? Coui.blue(a) : Coui.textSecondary(a));
        icon.setText(cur.enabled ? "✓" : "条");
        card.addView(icon);

        // 标题 + 摘要
        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(a);
        title.setText("执行条件");
        title.setTextSize(16);
        title.setTextColor(Coui.textPrimary(a));
        title.setTypeface(Coui.medium());
        final TextView summary = new TextView(a);
        summary.setTextSize(13);
        summary.setTextColor(Coui.textSecondary(a));
        summary.setPadding(0, Coui.dp(a, 2), 0, 0);
        summary.setText(summaryText(a, cur));
        texts.addView(title);
        texts.addView(summary);
        card.addView(texts);

        // 右侧箭头
        TextView arrow = new TextView(a);
        arrow.setText("›");
        arrow.setTextSize(22);
        arrow.setTextColor(Coui.textTertiary(a));
        arrow.setPadding(Coui.dp(a, 8), 0, 0, 0);
        card.addView(arrow);

        card.setOnClickListener(v -> showPanel(a, shortcutId, store, summary, icon));
        card.setOnLongClickListener(v -> {
            if (!store.has(shortcutId)) return true;
            confirmDelete(a, () -> {
                store.remove(shortcutId);
                store.save();
                summary.setText(summaryText(a, store.get(shortcutId)));
                icon.setText("条");
                icon.setTextColor(Coui.textSecondary(a));
                GradientDrawable g = new GradientDrawable();
                g.setShape(GradientDrawable.OVAL);
                g.setColor(Coui.fillThin(a));
                icon.setBackground(g);
            });
            return true;
        });
        wrap.addView(card);
        return wrap;
    }

    // ———————————————————— 编辑页内嵌：微信语音/视频来电 ————————————————————

    private static View buildWeChatCard(final Activity a, final int shortcutId,
                                        final WeChatRingStore store) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setTag(TAG_WECHAT_CARD);
        wrap.addView(sectionLabel(a, "微信语音/视频来电"));

        final WeChatRingConfig cur = store.get(shortcutId);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Coui.cardBg(a));
        bg.setCornerRadius(Coui.dp(a, 20));
        card.setBackground(bg);
        card.setPadding(Coui.dp(a, 16), Coui.dp(a, 14),
                Coui.dp(a, 16), Coui.dp(a, 14));

        final TextView icon = new TextView(a);
        int isz = Coui.dp(a, 36);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = Coui.dp(a, 12);
        icon.setLayoutParams(ilp);
        icon.setGravity(Gravity.CENTER);
        icon.setTextSize(15);
        icon.setTypeface(Coui.medium());
        styleWeChatIcon(a, icon, cur.enabled);
        card.addView(icon);

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(a);
        title.setText("微信语音/视频来电");
        title.setTextSize(16);
        title.setTextColor(Coui.textPrimary(a));
        title.setTypeface(Coui.medium());
        final TextView summary = new TextView(a);
        summary.setTextSize(13);
        summary.setTextColor(Coui.textSecondary(a));
        summary.setPadding(0, Coui.dp(a, 2), 0, 0);
        summary.setText(weChatSummary(shortcutId, cur));
        texts.addView(title);
        texts.addView(summary);
        card.addView(texts);

        final Switch sw = makeSwitch(a);
        sw.setChecked(cur.enabled);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.leftMargin = Coui.dp(a, 8);
        card.addView(sw, slp);

        sw.setOnCheckedChangeListener((button, checked) -> saveWeChatSwitch(
                a, shortcutId, store, checked, summary, icon));
        card.setOnClickListener(v -> sw.toggle());

        wrap.addView(card);
        return wrap;
    }

    private static String weChatSummary(int shortcutId, WeChatRingConfig cfg) {
        if (cfg != null && cfg.enabled) {
            return shortcutId <= 0
                    ? "已开启 · 保存指令后生效"
                    : "已开启 · 微信语音/视频来电时自动切响铃";
        }
        return "未开启 · 点击开启微信来电响铃";
    }

    private static void styleWeChatIcon(Activity a, TextView icon, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(on ? blueBg(a) : Coui.fillThin(a));
        icon.setBackground(g);
        icon.setText(on ? "✓" : "微");
        icon.setTextColor(on ? Coui.blue(a) : Coui.textSecondary(a));
    }

    private static void saveWeChatSwitch(Activity a, int shortcutId, WeChatRingStore store,
                                         boolean checked, TextView summary, TextView icon) {
        try {
            WeChatRingConfig cfg = store.get(shortcutId);
            cfg.enabled = checked;
            store.put(shortcutId, cfg);
            boolean ok = store.save();
            summary.setText(weChatSummary(shortcutId, store.get(shortcutId)));
            styleWeChatIcon(a, icon, checked);
            WeChatConfigSync.push(a, store);
            Toast.makeText(a, !ok ? "保存失败" : (checked
                    ? (shortcutId <= 0 ? "已开启，保存指令后生效" : "已开启微信来电响铃")
                    : "已关闭微信来电响铃"), Toast.LENGTH_SHORT).show();
            Log.i(Config.TAG, "微信来电开关 #" + shortcutId
                    + " enabled=" + checked + " ok=" + ok);
        } catch (Throwable t) {
            Toast.makeText(a, "保存失败：" + t, Toast.LENGTH_SHORT).show();
        }
    }

    // ———————————————————— 底部弹层：执行条件 ————————————————————

    private static void showPanel(final Activity a, final int shortcutId, final ConditionStore store,
                                  final TextView entrySummary, final TextView entryIcon) {
        final Context c = a;
        final Config draft = store.get(shortcutId).copy();
        final boolean[] hadConfig = {store.has(shortcutId)};

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(topRound(c, Coui.cardBg(c), 28));

        // 拖拽条
        View handle = new View(c);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(Coui.divider(c));
        hbg.setCornerRadius(Coui.dp(c, 2));
        handle.setBackground(hbg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Coui.dp(c, 36), Coui.dp(c, 4));
        hlp.topMargin = Coui.dp(c, 10);
        hlp.bottomMargin = Coui.dp(c, 4);
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(handle, hlp);

        // 头部：标题 + 复制/粘贴
        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Coui.dp(c, 22), Coui.dp(c, 8), Coui.dp(c, 20), Coui.dp(c, 10));
        LinearLayout titleBox = new LinearLayout(c);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(c);
        title.setText("执行条件");
        title.setTextSize(21);
        title.setTextColor(Coui.textPrimary(c));
        title.setTypeface(Coui.medium());
        TextView sub = new TextView(c);
        sub.setText(shortcutId <= 0
                ? "新建指令 · 保存后自动绑定 · 对所有指令生效"
                : "仅对这条自动指令生效 · 指令 #" + shortcutId);
        sub.setTextSize(13);
        sub.setTextColor(Coui.textSecondary(c));
        sub.setPadding(0, Coui.dp(c, 2), 0, 0);
        titleBox.addView(title);
        titleBox.addView(sub);
        header.addView(titleBox);

        final TextView copyBtn = smallAction(c, "复制");
        header.addView(copyBtn);
        final TextView pasteBtn = smallAction(c, "粘贴");
        header.addView(pasteBtn);
        if (store.getTemplate() == null) pasteBtn.setVisibility(View.GONE);
        root.addView(header);

        // 内容滚动区
        ScrollView scroller = new ScrollView(c);
        scroller.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        scroller.setClipToPadding(false);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int bodyPad = Coui.dp(c, 18);
        body.setPadding(bodyPad, 0, bodyPad, Coui.dp(c, 12));
        scroller.addView(body);
        root.addView(scroller);

        // —— 总开关 ——
        LinearLayout enableCard = groupCard(c);
        final Switch swEnable = makeSwitch(c);
        swEnable.setChecked(draft.enabled);
        enableCard.addView(condHeader(c, "⚡", "启用条件拦截",
                "关闭后这条指令不受任何限制", swEnable));
        body.addView(enableCard);

        boolean multi = draft.activeCount() >= 2;

        // —— 组合方式（仅在启用 2 条以上条件时出现）——
        final LinearLayout comboCard = groupCard(c);
        TextView comboTitle = rowTitle(c, "条件之间");
        comboCard.addView(comboTitle);
        final PillGroup comboTabs = new PillGroup(c, new String[]{"全部满足", "任一满足"},
                draft.anyMatch ? 1 : 0, null);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = Coui.dp(c, 8);
        comboCard.addView(comboTabs.view, clp);
        comboCard.setVisibility(multi ? View.VISIBLE : View.GONE);
        body.addView(comboCard);

        // —— ① 前台应用黑名单 ——
        final LinearLayout blackCard = groupCard(c);
        final Switch swBlack = makeSwitch(c);
        swBlack.setChecked(draft.blacklistEnabled);
        blackCard.addView(condHeader(c, "黑", "前台应用黑名单",
                "这些应用在前台时，不执行", swBlack));
        final LinearLayout blackExtra = new LinearLayout(c);
        blackExtra.setOrientation(LinearLayout.VERTICAL);
        blackExtra.setVisibility(draft.blacklistEnabled ? View.VISIBLE : View.GONE);
        blackCard.addView(blackExtra);
        body.addView(blackCard);

        // —— ② 前台应用白名单 ——
        final LinearLayout whiteCard = groupCard(c);
        final Switch swWhite = makeSwitch(c);
        swWhite.setChecked(draft.whitelistEnabled);
        whiteCard.addView(condHeader(c, "白", "前台应用白名单",
                "只有这些应用在前台时才执行", swWhite));
        final LinearLayout whiteExtra = new LinearLayout(c);
        whiteExtra.setOrientation(LinearLayout.VERTICAL);
        whiteExtra.setVisibility(draft.whitelistEnabled ? View.VISIBLE : View.GONE);
        whiteCard.addView(whiteExtra);
        body.addView(whiteCard);

        // —— ③ 屏幕状态 ——
        final LinearLayout screenCard = groupCard(c);
        final Switch swScreen = makeSwitch(c);
        swScreen.setChecked(draft.screenEnabled);
        screenCard.addView(condHeader(c, "屏", "屏幕状态", "按亮屏 / 熄屏执行", swScreen));
        final LinearLayout screenExtra = new LinearLayout(c);
        screenExtra.setOrientation(LinearLayout.VERTICAL);
        final PillGroup screenTabs = new PillGroup(c,
                new String[]{"仅亮屏", "仅熄屏"}, draft.screenMode == 1 ? 1 : 0, null);
        screenExtra.addView(screenTabs.view, pillRowLp(c));
        screenExtra.setVisibility(draft.screenEnabled ? View.VISIBLE : View.GONE);
        screenCard.addView(screenExtra);
        body.addView(screenCard);

        // —— ④ 锁屏状态 ——
        final LinearLayout lockCard = groupCard(c);
        final Switch swLock = makeSwitch(c);
        swLock.setChecked(draft.lockEnabled);
        lockCard.addView(condHeader(c, "锁", "锁屏状态", "按是否锁屏执行", swLock));
        final LinearLayout lockExtra = new LinearLayout(c);
        lockExtra.setOrientation(LinearLayout.VERTICAL);
        final PillGroup lockTabs = new PillGroup(c,
                new String[]{"仅锁屏", "仅解锁"}, draft.lockMode == 2 ? 1 : 0, null);
        lockExtra.addView(lockTabs.view, pillRowLp(c));
        lockExtra.setVisibility(draft.lockEnabled ? View.VISIBLE : View.GONE);
        lockCard.addView(lockExtra);
        body.addView(lockCard);

        // —— ⑤ 时间段 ——
        final LinearLayout timeCard = groupCard(c);
        final Switch swTime = makeSwitch(c);
        swTime.setChecked(draft.timeEnabled);
        timeCard.addView(condHeader(c, "时", "时间段", "只在设定时间范围内执行", swTime));
        final LinearLayout timeExtra = new LinearLayout(c);
        timeExtra.setOrientation(LinearLayout.VERTICAL);
        final TextView startTv = timeBox(c);
        final TextView endTv = timeBox(c);
        startTv.setText(Config.fmt(draft.allowStartMinute));
        endTv.setText(Config.fmt(draft.allowEndMinute));
        LinearLayout timeRow = new LinearLayout(c);
        timeRow.setOrientation(LinearLayout.HORIZONTAL);
        timeRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        tlp.topMargin = Coui.dp(c, 12);
        timeRow.addView(startTv, tlp);
        TextView dash = new TextView(c);
        dash.setText("~");
        dash.setTextSize(18);
        dash.setTextColor(Coui.textSecondary(c));
        dash.setPadding(Coui.dp(c, 10), 0, Coui.dp(c, 10), 0);
        timeRow.addView(dash);
        LinearLayout.LayoutParams tlp2 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        tlp2.topMargin = Coui.dp(c, 12);
        timeRow.addView(endTv, tlp2);
        timeExtra.addView(timeRow);
        TextView timeHint = new TextView(c);
        timeHint.setText("跨午夜也支持，如 22:00 ~ 06:00");
        timeHint.setTextSize(12);
        timeHint.setTextColor(Coui.textTertiary(c));
        timeHint.setPadding(0, Coui.dp(c, 8), 0, 0);
        timeExtra.addView(timeHint);
        timeExtra.setVisibility(draft.timeEnabled ? View.VISIBLE : View.GONE);
        timeCard.addView(timeExtra);
        body.addView(timeCard);

        // —— ⑥ 充电状态 ——
        final LinearLayout chargeCard = groupCard(c);
        final Switch swCharge = makeSwitch(c);
        swCharge.setChecked(draft.chargeEnabled);
        chargeCard.addView(condHeader(c, "电", "充电状态", "按是否在充电执行", swCharge));
        final LinearLayout chargeExtra = new LinearLayout(c);
        chargeExtra.setOrientation(LinearLayout.VERTICAL);
        final PillGroup chargeTabs = new PillGroup(c,
                new String[]{"充电时", "未充电"}, draft.chargeMode == 2 ? 1 : 0, null);
        chargeExtra.addView(chargeTabs.view, pillRowLp(c));
        chargeExtra.setVisibility(draft.chargeEnabled ? View.VISIBLE : View.GONE);
        chargeCard.addView(chargeExtra);
        body.addView(chargeCard);

        // —— ⑦ 电量 ——
        final LinearLayout batteryCard = groupCard(c);
        final Switch swBattery = makeSwitch(c);
        swBattery.setChecked(draft.batteryEnabled);
        batteryCard.addView(condHeader(c, "量", "电量",
                "按当前电量百分比执行", swBattery));
        final LinearLayout batteryExtra = new LinearLayout(c);
        batteryExtra.setOrientation(LinearLayout.VERTICAL);
        final PillGroup batteryTabs = new PillGroup(c,
                new String[]{"低于", "不低于"}, draft.batteryMode == 2 ? 1 : 0, null);
        batteryExtra.addView(batteryTabs.view, pillRowLp(c));
        volumeRow(c, batteryExtra, "电量阈值", Config.clampPct(draft.batteryThreshold),
                val -> {
                    draft.batteryThreshold = Config.clampPct(val);
                    entrySummary.setText(summaryText(c, draft));
                });
        TextView batteryHint = new TextView(c);
        batteryHint.setText("例：选「低于」并把阈值拖到 20，电量小于 20% 时才执行");
        batteryHint.setTextSize(12);
        batteryHint.setTextColor(Coui.textTertiary(c));
        batteryHint.setPadding(0, Coui.dp(c, 8), 0, 0);
        batteryExtra.addView(batteryHint);
        batteryExtra.setVisibility(draft.batteryEnabled ? View.VISIBLE : View.GONE);
        batteryCard.addView(batteryExtra);
        body.addView(batteryCard);

        // —— 检测失败策略 ——
        final LinearLayout failCard = groupCard(c);
        failCard.addView(rowTitle(c, "前台检测失败时"));
        final PillGroup failTabs = new PillGroup(c,
                new String[]{"放行", "拦截"}, draft.blockWhenUnknown ? 1 : 0, null);
        failCard.addView(failTabs.view, pillRowLp(c));
        TextView failHint = new TextView(c);
        failHint.setText("系统拿不到前台应用时的处理方式，默认放行更安全");
        failHint.setTextSize(12);
        failHint.setTextColor(Coui.textTertiary(c));
        failHint.setPadding(0, Coui.dp(c, 8), 0, 0);
        failCard.addView(failHint);
        body.addView(failCard);

        // —— 调试信息（默认折叠）——
        final TextView diagToggle = new TextView(c);
        diagToggle.setText("调试信息  ▸");
        diagToggle.setTextSize(13);
        diagToggle.setTextColor(Coui.textSecondary(c));
        diagToggle.setPadding(Coui.dp(c, 4), Coui.dp(c, 14), Coui.dp(c, 4), Coui.dp(c, 4));
        final TextView diagBody = new TextView(c);
        diagBody.setTextSize(12);
        diagBody.setTextColor(Coui.textTertiary(c));
        diagBody.setPadding(Coui.dp(c, 4), Coui.dp(c, 4), Coui.dp(c, 4), 0);
        diagBody.setVisibility(View.GONE);
        final boolean[] diagOpen = {false};
        diagToggle.setOnClickListener(v -> {
            diagOpen[0] = !diagOpen[0];
            diagBody.setVisibility(diagOpen[0] ? View.VISIBLE : View.GONE);
            diagToggle.setText(diagOpen[0] ? "调试信息  ▾" : "调试信息  ▸");
            if (diagOpen[0]) refreshDiag(c, diagBody, store);
        });
        body.addView(diagToggle);
        body.addView(diagBody);

        // 底部按钮
        root.addView(divider(c));
        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(Coui.dp(c, 8), Coui.dp(c, 2), Coui.dp(c, 8), Coui.dp(c, 8));
        TextView btnDelete = footerBtn(c, "删除", Coui.red(c));
        TextView btnCancel = footerBtn(c, "取消", Coui.textSecondary(c));
        TextView btnSave = footerBtn(c, "保存", Coui.blue(c));
        btnSave.setTypeface(Coui.medium());
        actions.addView(btnDelete);
        actions.addView(btnCancel);
        actions.addView(btnSave);
        root.addView(actions);

        final Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = (int) (c.getResources().getDisplayMetrics().heightPixels * 0.9);
            lp.gravity = Gravity.BOTTOM;
            w.setAttributes(lp);
            w.setDimAmount(0.6f);
        }

        // —— 联动逻辑 ——
        final int[] comboState = {draft.anyMatch ? 1 : 0};

        Runnable refreshSummary = () -> entrySummary.setText(summaryText(c, draft));

        Runnable refreshComboVisibility = () -> comboCard.setVisibility(
                draft.activeCount() >= 2 ? View.VISIBLE : View.GONE);

        Runnable persistNow = () -> {
            store.put(shortcutId, draft.copy());
            boolean ok = store.save();
            refreshSummary.run();
            if (!ok) Toast.makeText(c, "保存失败：无法写入小布私有目录", Toast.LENGTH_SHORT).show();
        };

        // 首次配置时自动打开总开关，避免「配了条件但忘开开关」
        Runnable autoEnable = () -> {
            if (!hadConfig[0] && !draft.enabled) {
                draft.enabled = true;
                swEnable.setChecked(true);
            }
            hadConfig[0] = true;
        };

        // 重新渲染某个应用列表（chips + 选择入口）
        final Runnable[] renderBlack = new Runnable[1];
        final Runnable[] renderWhite = new Runnable[1];
        renderBlack[0] = () -> renderAppSection(c, blackExtra, draft.blacklistApps,
                () -> {
                    autoEnable.run();
                    persistNow.run();
                    renderBlack[0].run();
                    refreshComboVisibility.run();
                },
                () -> {
                    autoEnable.run();
                    persistNow.run();
                    renderBlack[0].run();
                    refreshComboVisibility.run();
                });
        renderWhite[0] = () -> renderAppSection(c, whiteExtra, draft.whitelistApps,
                () -> {
                    autoEnable.run();
                    persistNow.run();
                    renderWhite[0].run();
                    refreshComboVisibility.run();
                },
                () -> {
                    autoEnable.run();
                    persistNow.run();
                    renderWhite[0].run();
                    refreshComboVisibility.run();
                });
        renderBlack[0].run();
        renderWhite[0].run();

        swEnable.setOnCheckedChangeListener((b, checked) -> draft.enabled = checked);

        swBlack.setOnCheckedChangeListener((b, checked) -> {
            draft.blacklistEnabled = checked;
            blackExtra.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) autoEnable.run();
            refreshComboVisibility.run();
            refreshSummary.run();
        });
        swWhite.setOnCheckedChangeListener((b, checked) -> {
            draft.whitelistEnabled = checked;
            whiteExtra.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) autoEnable.run();
            refreshComboVisibility.run();
            refreshSummary.run();
        });
        swScreen.setOnCheckedChangeListener((b, checked) -> {
            draft.screenEnabled = checked;
            screenExtra.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) autoEnable.run();
            refreshComboVisibility.run();
            refreshSummary.run();
        });
        swLock.setOnCheckedChangeListener((b, checked) -> {
            draft.lockEnabled = checked;
            lockExtra.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) autoEnable.run();
            refreshComboVisibility.run();
            refreshSummary.run();
        });
        swTime.setOnCheckedChangeListener((b, checked) -> {
            draft.timeEnabled = checked;
            timeExtra.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) autoEnable.run();
            refreshComboVisibility.run();
            refreshSummary.run();
        });
        swCharge.setOnCheckedChangeListener((b, checked) -> {
            draft.chargeEnabled = checked;
            chargeExtra.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) autoEnable.run();
            refreshComboVisibility.run();
            refreshSummary.run();
        });
        swBattery.setOnCheckedChangeListener((b, checked) -> {
            draft.batteryEnabled = checked;
            batteryExtra.setVisibility(checked ? View.VISIBLE : View.GONE);
            if (checked) autoEnable.run();
            refreshComboVisibility.run();
            refreshSummary.run();
        });

        comboTabs.setOnChange(() -> {
            draft.anyMatch = comboTabs.getIndex() == 1;
            refreshSummary.run();
        });
        screenTabs.setOnChange(() -> {
            draft.screenMode = screenTabs.getIndex() == 1 ? 1 : 0;
            refreshSummary.run();
        });
        lockTabs.setOnChange(() -> {
            draft.lockMode = lockTabs.getIndex() == 1 ? 2 : 1;
            refreshSummary.run();
        });
        chargeTabs.setOnChange(() -> {
            draft.chargeMode = chargeTabs.getIndex() == 1 ? 2 : 1;
            refreshSummary.run();
        });
        batteryTabs.setOnChange(() -> {
            draft.batteryMode = batteryTabs.getIndex() == 1 ? 2 : 1;
            refreshSummary.run();
        });
        failTabs.setOnChange(() -> draft.blockWhenUnknown = failTabs.getIndex() == 1);

        startTv.setOnClickListener(v -> showTimePicker(c, draft.allowStartMinute, val -> {
            draft.allowStartMinute = val;
            startTv.setText(Config.fmt(val));
            refreshSummary.run();
        }));
        endTv.setOnClickListener(v -> showTimePicker(c, draft.allowEndMinute, val -> {
            draft.allowEndMinute = val;
            endTv.setText(Config.fmt(val));
            refreshSummary.run();
        }));

        copyBtn.setOnClickListener(v -> {
            store.saveTemplate(draft);
            boolean ok = store.save();
            pasteBtn.setVisibility(View.VISIBLE);
            Toast.makeText(c, ok ? "已复制条件，可在其他指令里粘贴" : "复制失败", Toast.LENGTH_SHORT).show();
        });
        pasteBtn.setOnClickListener(v -> {
            Config tpl = store.getTemplate();
            if (tpl == null) {
                Toast.makeText(c, "没有可粘贴的条件", Toast.LENGTH_SHORT).show();
                return;
            }
            store.put(shortcutId, tpl);
            boolean ok = store.save();
            hadConfig[0] = true;
            refreshSummary.run();
            dialog.dismiss();
            Toast.makeText(c, ok ? "已粘贴保存" : "保存失败", Toast.LENGTH_SHORT).show();
            // 重新打开面板，让各开关状态与粘贴后的条件一致
            showPanel(a, shortcutId, store, entrySummary, entryIcon);
        });

        btnDelete.setOnClickListener(v -> {
            store.remove(shortcutId);
            store.save();
            entrySummary.setText(summaryText(c, new Config()));
            setEntryIcon(entryIcon, c, false);
            dialog.dismiss();
            Toast.makeText(c, "已删除这条指令的条件", Toast.LENGTH_SHORT).show();
        });
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnSave.setOnClickListener(v -> {
            if (draft.activeCount() == 0 && draft.enabled) {
                // 开着总开关但没设任何子条件：相当于“永远放行”，提示一下
                Toast.makeText(c, "还没有启用任何条件（等同不限制）", Toast.LENGTH_SHORT).show();
            }
            hadConfig[0] = true;
            store.put(shortcutId, draft.copy());
            boolean ok = store.save();
            refreshSummary.run();
            setEntryIcon(entryIcon, c, draft.enabled);
            dialog.dismiss();
            String msg = !ok ? "保存失败"
                    : (draft.enabled ? "已保存，立即生效" : "已保存，但未启用拦截");
            Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
            Log.i(Config.TAG, "面板保存 #" + shortcutId + " enabled=" + draft.enabled
                    + " bl=" + draft.blacklistEnabled + draft.blacklistApps
                    + " wl=" + draft.whitelistEnabled + draft.whitelistApps
                    + " screen=" + draft.screenEnabled + draft.screenMode
                    + " lock=" + draft.lockEnabled + draft.lockMode
                    + " time=" + draft.timeEnabled
                    + " battery=" + draft.batteryEnabled + draft.batteryMode
                    + "@" + draft.batteryThreshold + "% ok=" + ok);
        });

        dialog.show();
    }

    // ———————————————————— 「如果 → 来电」联系人设置弹层 ————————————————————

    /**
     * 用户在小布编辑页点击「如果」里的来电触发项时弹出：
     *   - 触发时机：来电 / 有未接来电
     *   - 来电联系人：全部来电（不选）/ 指定联系人（可逐个添加、移除、清空）
     * 音量不在本弹层设置，直接用小布「就」里自带的铃声音量 / 媒体音量任务。
     */
    public static void showCallTriggerSheet(final Activity a, final Object wx0,
                                            final int shortcutId, final CallRingStore store) {
        if (a == null || wx0 == null || store == null) return;
        final Context c = a;
        final CallRingConfig[] holder = { store.get(shortcutId).copy() };
        // 新建的来电触发可能还没选「来电/未接来电」，先落一个默认值「来电」，否则小布触发规则拿不到 value
        if (!CallTriggerHelper.hasOptionValue(wx0)) {
            CallTriggerHelper.setOption(a, wx0, false);
        }
        final boolean[] missed = { CallTriggerHelper.isMissed(wx0) };

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(topRound(c, Coui.cardBg(c), 28));

        View handle = new View(c);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(Coui.divider(c));
        hbg.setCornerRadius(Coui.dp(c, 2));
        handle.setBackground(hbg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Coui.dp(c, 36), Coui.dp(c, 4));
        hlp.topMargin = Coui.dp(c, 10);
        hlp.bottomMargin = Coui.dp(c, 4);
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(handle, hlp);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Coui.dp(c, 22), Coui.dp(c, 8), Coui.dp(c, 20), Coui.dp(c, 10));
        LinearLayout titleBox = new LinearLayout(c);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(c);
        title.setText("来电");
        title.setTextSize(21);
        title.setTextColor(Coui.textPrimary(c));
        title.setTypeface(Coui.medium());
        TextView sub = new TextView(c);
        sub.setText(shortcutId <= 0
                ? "新建指令 · 保存后自动绑定"
                : "仅对这条自动指令生效 · 指令 #" + shortcutId);
        sub.setTextSize(13);
        sub.setTextColor(Coui.textSecondary(c));
        sub.setPadding(0, Coui.dp(c, 2), 0, 0);
        titleBox.addView(title);
        titleBox.addView(sub);
        header.addView(titleBox);
        root.addView(header);

        ScrollView scroller = new ScrollView(c);
        scroller.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        scroller.setClipToPadding(false);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int bodyPad = Coui.dp(c, 18);
        body.setPadding(bodyPad, 0, bodyPad, Coui.dp(c, 12));
        scroller.addView(body);
        root.addView(scroller);

        final Dialog[] dialogHolder = new Dialog[1];
        final Runnable[] refreshRange = new Runnable[1];
        final Runnable[] pickAdd = new Runnable[1];

        // —— 触发时机 ——
        LinearLayout timeCard = groupCard(c);
        timeCard.addView(rowTitle(c, "触发时机"));
        final PillGroup[] timePills = new PillGroup[1];
        timePills[0] = new PillGroup(c, new String[]{"来电", "有未接来电"},
                missed[0] ? 1 : 0, () -> {
            missed[0] = timePills[0].getIndex() == 1;
            CallTriggerHelper.setOption(a, wx0, missed[0]);
            if (refreshRange[0] != null) refreshRange[0].run();
        });
        timeCard.addView(timePills[0].view, pillRowLp(c));
        body.addView(timeCard);

        // —— 来电联系人 ——
        final LinearLayout contactCard = groupCard(c);
        contactCard.addView(rowTitle(c, "来电联系人"));
        final LinearLayout contactBody = new LinearLayout(c);
        contactBody.setOrientation(LinearLayout.VERTICAL);
        contactCard.addView(contactBody);
        body.addView(contactCard);

        TextView tip = new TextView(c);
        tip.setText("未勾选联系人 = 全部来电都执行；点击「选择联系人」可一次勾选多位，只有勾选的联系人来电时才执行。"
                + "来电时模块会先把手机切到响铃并关闭免打扰，再执行「就」里的铃声音量等任务，挂断后恢复原模式与音量。");
        tip.setTextSize(12);
        tip.setTextColor(Coui.textTertiary(c));
        tip.setLineSpacing(Coui.dp(c, 2), 1f);
        tip.setPadding(Coui.dp(c, 4), Coui.dp(c, 2), Coui.dp(c, 4), Coui.dp(c, 6));
        body.addView(tip);

        // 底部按钮
        root.addView(divider(c));
        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(Coui.dp(c, 8), Coui.dp(c, 2), Coui.dp(c, 8), Coui.dp(c, 8));
        TextView btnDone = footerBtn(c, "完成", Coui.blue(c));
        btnDone.setTypeface(Coui.medium());
        actions.addView(btnDone);
        root.addView(actions);

        pickAdd[0] = () -> {
            if (dialogHolder[0] != null) dialogHolder[0].dismiss();
            pickContacts(a, list -> {
                int before = holder[0].contacts.size();
                if (list != null) {
                    for (CallRingConfig.Contact ct : list) {
                        if (ct != null) holder[0].addContact(ct.name, ct.number);
                    }
                }
                int added = holder[0].contacts.size() - before;
                if (added > 0) {
                    persistContacts(store, shortcutId, holder[0]);
                    Toast.makeText(a, "已勾选 " + holder[0].contacts.size()
                            + " 位联系人（新添加 " + added + " 位）", Toast.LENGTH_SHORT).show();
                }
                refreshCallTriggerHint(a);
                showCallTriggerSheet(a, wx0, shortcutId, store);
            });
        };

        refreshRange[0] = () -> {
            contactBody.removeAllViews();
            if (missed[0]) {
                contactCard.setVisibility(View.GONE);
                return;
            }
            contactCard.setVisibility(View.VISIBLE);
            final int n = holder[0].contacts.size();
            final boolean all = n == 0;

            TextView state = new TextView(c);
            state.setText(all ? "当前：全部来电（未勾选联系人）"
                    : "当前：已勾选 " + n + " 位联系人");
            state.setTextSize(15);
            state.setTextColor(Coui.textPrimary(c));
            state.setTypeface(Coui.medium());
            state.setPadding(0, Coui.dp(c, 6), 0, Coui.dp(c, 2));
            contactBody.addView(state);

            TextView subHint = new TextView(c);
            subHint.setText(all
                    ? "不勾选任何联系人 = 所有号码来电都执行；点下方按钮可多选联系人。"
                    : "只有已勾选的联系人来电时才会执行；点击联系人行或「取消勾选」可移除。");
            subHint.setTextSize(12);
            subHint.setTextColor(Coui.textSecondary(c));
            subHint.setLineSpacing(Coui.dp(c, 2), 1f);
            subHint.setPadding(0, 0, 0, Coui.dp(c, 6));
            contactBody.addView(subHint);

            if (!all) {
                for (int i = 0; i < n; i++) {
                    final int idx = i;
                    CallRingConfig.Contact ct = holder[0].contacts.get(i);
                    contactBody.addView(checkedContactRow(c, ct, () -> {
                        if (idx < holder[0].contacts.size()) holder[0].contacts.remove(idx);
                        persistContacts(store, shortcutId, holder[0]);
                        refreshCallTriggerHint(a);
                        refreshRange[0].run();
                    }));
                }
            }

            TextView add = new TextView(c);
            add.setText(all ? "＋ 选择联系人（可多选）" : "＋ 继续选择联系人（可多选）");
            add.setTextSize(14);
            add.setTextColor(Coui.blue(c));
            add.setTypeface(Coui.medium());
            add.setPadding(0, Coui.dp(c, 12), 0, Coui.dp(c, 4));
            add.setOnClickListener(v -> pickAdd[0].run());
            contactBody.addView(add);

            if (!all) {
                TextView clear = new TextView(c);
                clear.setText("清空已勾选（改为全部来电）");
                clear.setTextSize(13);
                clear.setTextColor(Coui.textSecondary(c));
                clear.setPadding(0, Coui.dp(c, 8), 0, Coui.dp(c, 2));
                clear.setOnClickListener(v -> {
                    holder[0].contacts.clear();
                    persistContacts(store, shortcutId, holder[0]);
                    refreshCallTriggerHint(a);
                    refreshRange[0].run();
                });
                contactBody.addView(clear);
            }
        };

        final Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = (int) (c.getResources().getDisplayMetrics().heightPixels * 0.85);
            lp.gravity = Gravity.BOTTOM;
            w.setAttributes(lp);
            w.setDimAmount(0.6f);
        }
        dialogHolder[0] = dialog;
        btnDone.setOnClickListener(v -> dialog.dismiss());
        dialog.setOnDismissListener(d -> refreshCallTriggerHint(a));
        refreshRange[0].run();
        dialog.show();
    }

    /** 已勾选联系人行：左侧蓝色勾选框 + 姓名/号码，点击整行或「取消勾选」取消勾选。 */
    private static LinearLayout checkedContactRow(Context c, CallRingConfig.Contact ct,
                                                  final Runnable onRemove) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Coui.dp(c, 4), Coui.dp(c, 11), Coui.dp(c, 2), Coui.dp(c, 11));

        TextView check = new TextView(c);
        int sz = Coui.dp(c, 22);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(sz, sz);
        clp.rightMargin = Coui.dp(c, 12);
        check.setLayoutParams(clp);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Coui.blue(c));
        check.setBackground(bg);
        check.setGravity(Gravity.CENTER);
        check.setText("✓");
        check.setTextColor(Color.WHITE);
        check.setTextSize(13);
        check.setTypeface(Coui.medium());
        row.addView(check);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView nm = new TextView(c);
        nm.setText(ct.name == null || ct.name.isEmpty() ? ct.number : ct.name);
        nm.setTextSize(15);
        nm.setTextColor(Coui.textPrimary(c));
        TextView no = new TextView(c);
        no.setText(ct.number);
        no.setTextSize(12);
        no.setTextColor(Coui.textSecondary(c));
        no.setPadding(0, Coui.dp(c, 1), 0, 0);
        texts.addView(nm);
        texts.addView(no);
        row.addView(texts);

        TextView rm = new TextView(c);
        rm.setText("取消勾选");
        rm.setTextSize(13);
        rm.setTextColor(Coui.textSecondary(c));
        rm.setPadding(Coui.dp(c, 8), Coui.dp(c, 6), 0, Coui.dp(c, 6));
        row.addView(rm);

        row.setOnClickListener(v -> {
            if (onRemove != null) onRemove.run();
        });
        return row;
    }

    private static void persistContacts(CallRingStore store, int shortcutId, CallRingConfig cfg) {
        try {
            if (cfg.contacts.isEmpty()) {
                store.remove(shortcutId);
            } else {
                store.put(shortcutId, cfg.copy());
            }
            boolean ok = store.save();
            Log.i(Config.TAG, "来电联系人保存 #" + shortcutId + " contacts="
                    + cfg.contacts.size() + " ok=" + ok);
        } catch (Throwable t) {
            Log.e(Config.TAG, "来电联系人保存失败", t);
        }
    }

    /** 单选行：左侧圆形勾选 + 标题 + 说明。 */
    private static LinearLayout optionRow(Context c, String title, String subtitle,
                                          boolean selected, Runnable onClick) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Coui.dp(c, 10), 0, Coui.dp(c, 10));
        TextView radio = new TextView(c);
        int sz = Coui.dp(c, 20);
        radio.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (selected) {
            bg.setColor(Coui.blue(c));
        } else {
            bg.setColor(Color.TRANSPARENT);
            bg.setStroke(Math.max(1, Coui.dp(c, 1.5f)), Coui.textTertiary(c));
        }
        radio.setBackground(bg);
        radio.setGravity(Gravity.CENTER);
        radio.setText(selected ? "✓" : "");
        radio.setTextColor(Color.WHITE);
        radio.setTextSize(12);
        radio.setTypeface(Coui.medium());
        row.addView(radio);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = Coui.dp(c, 12);
        texts.setLayoutParams(tlp);
        TextView t = new TextView(c);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(Coui.textPrimary(c));
        t.setTypeface(Coui.medium());
        TextView st = new TextView(c);
        st.setText(subtitle);
        st.setTextSize(12);
        st.setTextColor(Coui.textSecondary(c));
        st.setPadding(0, Coui.dp(c, 1), 0, 0);
        texts.addView(t);
        texts.addView(st);
        row.addView(texts);
        row.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        return row;
    }

    // ———————————————————— 来电自动响铃卡片与弹层 ————————————————————

    private static View buildCallRingCard(final Activity a, final int shortcutId,
                                          final CallRingStore store) {
        LinearLayout wrap = new LinearLayout(a);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setTag(TAG_CALL_CARD);
        wrap.addView(sectionLabel(a, "来电响铃"));

        final CallRingConfig cur = store.get(shortcutId);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Coui.cardBg(a));
        bg.setCornerRadius(Coui.dp(a, 20));
        card.setBackground(bg);
        card.setPadding(Coui.dp(a, 16), Coui.dp(a, 14), Coui.dp(a, 16), Coui.dp(a, 14));

        TextView icon = new TextView(a);
        int isz = Coui.dp(a, 36);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
        ilp.rightMargin = Coui.dp(a, 12);
        icon.setLayoutParams(ilp);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setShape(GradientDrawable.OVAL);
        ibg.setColor(cur.enabled ? blueBg(a) : Coui.fillThin(a));
        icon.setBackground(ibg);
        icon.setGravity(Gravity.CENTER);
        icon.setTextSize(15);
        icon.setTypeface(Coui.medium());
        icon.setTextColor(cur.enabled ? Coui.blue(a) : Coui.textSecondary(a));
        icon.setText(cur.enabled ? "✓" : "铃");
        card.addView(icon);

        LinearLayout texts = new LinearLayout(a);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(a);
        title.setText("来电时自动响铃");
        title.setTextSize(16);
        title.setTextColor(Coui.textPrimary(a));
        title.setTypeface(Coui.medium());
        final TextView summary = new TextView(a);
        summary.setTextSize(13);
        summary.setTextColor(Coui.textSecondary(a));
        summary.setPadding(0, Coui.dp(a, 2), 0, 0);
        summary.setText(callSummary(a, cur));
        texts.addView(title);
        texts.addView(summary);
        card.addView(texts);

        TextView arrow = new TextView(a);
        arrow.setText("›");
        arrow.setTextSize(22);
        arrow.setTextColor(Coui.textTertiary(a));
        arrow.setPadding(Coui.dp(a, 8), 0, 0, 0);
        card.addView(arrow);

        card.setOnClickListener(v -> showCallRingPanel(a, shortcutId, store, summary, icon));
        card.setOnLongClickListener(v -> {
            if (!store.has(shortcutId)) return true;
            confirmDelete(a, () -> {
                store.remove(shortcutId);
                store.save();
                summary.setText(callSummary(a, new CallRingConfig()));
                setEntryIcon(icon, a, false);
                icon.setText("铃");
            });
            return true;
        });
        wrap.addView(card);
        return wrap;
    }

    private interface ContactsCallback {
        void onPicked(List<CallRingConfig.Contact> contacts);
    }

    private static ContactsCallback pendingContacts;

    private static void showCallRingPanel(final Activity a, final int shortcutId,
                                          final CallRingStore store,
                                          final TextView entrySummary, final TextView entryIcon) {
        final Context c = a;
        final CallRingConfig draft = store.get(shortcutId).copy();
        final boolean[] hadConfig = {store.has(shortcutId)};

        LinearLayout root = new LinearLayout(c);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(topRound(c, Coui.cardBg(c), 28));

        View handle = new View(c);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(Coui.divider(c));
        hbg.setCornerRadius(Coui.dp(c, 2));
        handle.setBackground(hbg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Coui.dp(c, 36), Coui.dp(c, 4));
        hlp.topMargin = Coui.dp(c, 10);
        hlp.bottomMargin = Coui.dp(c, 4);
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(handle, hlp);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Coui.dp(c, 22), Coui.dp(c, 8), Coui.dp(c, 20), Coui.dp(c, 10));
        LinearLayout titleBox = new LinearLayout(c);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView title = new TextView(c);
        title.setText("来电响铃");
        title.setTextSize(21);
        title.setTextColor(Coui.textPrimary(c));
        title.setTypeface(Coui.medium());
        TextView sub = new TextView(c);
        sub.setText(shortcutId <= 0
                ? "新建指令 · 保存后自动绑定 · 来电触发时生效"
                : "来电触发时生效 · 指令 #" + shortcutId);
        sub.setTextSize(13);
        sub.setTextColor(Coui.textSecondary(c));
        sub.setPadding(0, Coui.dp(c, 2), 0, 0);
        titleBox.addView(title);
        titleBox.addView(sub);
        header.addView(titleBox);
        root.addView(header);

        ScrollView scroller = new ScrollView(c);
        scroller.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));
        scroller.setClipToPadding(false);
        LinearLayout body = new LinearLayout(c);
        body.setOrientation(LinearLayout.VERTICAL);
        int bodyPad = Coui.dp(c, 18);
        body.setPadding(bodyPad, 0, bodyPad, Coui.dp(c, 12));
        scroller.addView(body);
        root.addView(scroller);

        // —— 总开关 ——
        LinearLayout enableCard = groupCard(c);
        final Switch swEnable = makeSwitch(c);
        swEnable.setChecked(draft.enabled);
        enableCard.addView(condHeader(c, "铃", "来电时自动响铃",
                "静音 / 振动 / 免打扰下也会响铃并调音量", swEnable));
        body.addView(enableCard);

        // —— 指定联系人 ——
        LinearLayout contactCard = groupCard(c);
        contactCard.addView(rowTitle(c, "指定联系人"));
        TextView contactHint = new TextView(c);
        contactHint.setText("不选 = 任意来电都生效；选了之后只有名单内的号码才会响铃并执行这条指令。读取来电号码需给「小布指令」授予 root 权限。");
        contactHint.setTextSize(12);
        contactHint.setTextColor(Coui.textTertiary(c));
        contactHint.setLineSpacing(Coui.dp(c, 2), 1f);
        contactHint.setPadding(0, Coui.dp(c, 6), 0, 0);
        contactCard.addView(contactHint);
        final LinearLayout contactsBox = new LinearLayout(c);
        contactsBox.setOrientation(LinearLayout.VERTICAL);
        contactCard.addView(contactsBox);
        body.addView(contactCard);

        // —— 音量 ——
        LinearLayout volCard = groupCard(c);
        volCard.addView(rowTitle(c, "音量"));
        volumeRow(c, volCard, "铃声音量", draft.ringPct, v -> draft.ringPct = v);
        volumeRow(c, volCard, "媒体音量", draft.mediaPct, v -> draft.mediaPct = v);

        // —— 结束后恢复 ——
        LinearLayout restoreCard = groupCard(c);
        final Switch swRestore = makeSwitch(c);
        swRestore.setChecked(draft.restore);
        restoreCard.addView(condHeader(c, "恢", "挂断后恢复原模式",
                "通话结束后恢复来电前的静音状态与音量", swRestore));
        body.addView(restoreCard);

        TextView tip = new TextView(c);
        tip.setText("命中来电时：先切到响铃模式、关闭免打扰，再按上方百分比设置铃声与媒体音量；未命中名单则跳过这条指令，不会报错。");
        tip.setTextSize(12);
        tip.setTextColor(Coui.textTertiary(c));
        tip.setLineSpacing(Coui.dp(c, 2), 1f);
        tip.setPadding(Coui.dp(c, 4), Coui.dp(c, 2), Coui.dp(c, 4), Coui.dp(c, 6));
        body.addView(tip);

        // 底部按钮
        root.addView(divider(c));
        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(Coui.dp(c, 8), Coui.dp(c, 2), Coui.dp(c, 8), Coui.dp(c, 8));
        TextView btnDelete = footerBtn(c, "删除", Coui.red(c));
        TextView btnCancel = footerBtn(c, "取消", Coui.textSecondary(c));
        TextView btnSave = footerBtn(c, "保存", Coui.blue(c));
        btnSave.setTypeface(Coui.medium());
        actions.addView(btnDelete);
        actions.addView(btnCancel);
        actions.addView(btnSave);
        root.addView(actions);

        final Dialog dialog = new Dialog(a);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = (int) (c.getResources().getDisplayMetrics().heightPixels * 0.9);
            lp.gravity = Gravity.BOTTOM;
            w.setAttributes(lp);
            w.setDimAmount(0.6f);
        }

        final Runnable refreshSummary = () -> entrySummary.setText(callSummary(c, draft));
        final Runnable refreshIcon = () -> setEntryIcon(entryIcon, c, draft.enabled);
        final Runnable persistNow = () -> {
            store.put(shortcutId, draft.copy());
            boolean ok = store.save();
            refreshSummary.run();
            if (!ok) Toast.makeText(c, "保存失败：无法写入小布私有目录", Toast.LENGTH_SHORT).show();
        };
        final Runnable autoEnable = () -> {
            if (!hadConfig[0] && !draft.enabled) {
                draft.enabled = true;
                swEnable.setChecked(true);
            }
            hadConfig[0] = true;
        };

        final Runnable[] renderContacts = new Runnable[1];
        renderContacts[0] = () -> {
            contactsBox.removeAllViews();
            if (draft.contacts.isEmpty()) {
                TextView empty = new TextView(c);
                empty.setText("未选择（任意来电都生效）");
                empty.setTextSize(13);
                empty.setTextColor(Coui.textTertiary(c));
                empty.setPadding(0, Coui.dp(c, 10), 0, Coui.dp(c, 2));
                contactsBox.addView(empty);
            } else {
                for (int i = 0; i < draft.contacts.size(); i++) {
                    final int idx = i;
                    CallRingConfig.Contact ct = draft.contacts.get(i);
                    LinearLayout row = new LinearLayout(c);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, Coui.dp(c, 10), 0, Coui.dp(c, 6));
                    LinearLayout texts = new LinearLayout(c);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                    TextView nm = new TextView(c);
                    nm.setText(ct.name == null || ct.name.isEmpty() ? ct.number : ct.name);
                    nm.setTextSize(15);
                    nm.setTextColor(Coui.textPrimary(c));
                    TextView no = new TextView(c);
                    no.setText(ct.number);
                    no.setTextSize(12);
                    no.setTextColor(Coui.textSecondary(c));
                    no.setPadding(0, Coui.dp(c, 1), 0, 0);
                    texts.addView(nm);
                    texts.addView(no);
                    row.addView(texts);
                    TextView rm = new TextView(c);
                    rm.setText("移除");
                    rm.setTextSize(13);
                    rm.setTextColor(Coui.red(c));
                    rm.setPadding(Coui.dp(c, 12), Coui.dp(c, 6), Coui.dp(c, 2), Coui.dp(c, 6));
                    rm.setOnClickListener(v -> {
                        if (idx < draft.contacts.size()) draft.contacts.remove(idx);
                        persistNow.run();
                        renderContacts[0].run();
                    });
                    row.addView(rm);
                    contactsBox.addView(row);
                }
            }
            TextView add = new TextView(c);
            add.setText("＋ 添加联系人");
            add.setTextSize(14);
            add.setTextColor(Coui.blue(c));
            add.setTypeface(Coui.medium());
            add.setPadding(0, Coui.dp(c, 10), 0, Coui.dp(c, 2));
            add.setOnClickListener(v -> pickContacts(a, list -> {
                if (list == null || list.isEmpty()) return;
                for (CallRingConfig.Contact ct : list) draft.addContact(ct.name, ct.number);
                autoEnable.run();
                persistNow.run();
                renderContacts[0].run();
                refreshIcon.run();
            }));
            contactsBox.addView(add);
        };
        renderContacts[0].run();

        swEnable.setOnCheckedChangeListener((b, checked) -> {
            draft.enabled = checked;
            refreshSummary.run();
        });
        swRestore.setOnCheckedChangeListener((b, checked) -> {
            draft.restore = checked;
            refreshSummary.run();
        });
        btnDelete.setOnClickListener(v -> {
            store.remove(shortcutId);
            store.save();
            entrySummary.setText(callSummary(c, new CallRingConfig()));
            setEntryIcon(entryIcon, c, false);
            entryIcon.setText("铃");
            dialog.dismiss();
            Toast.makeText(c, "已删除这条指令的来电响铃设置", Toast.LENGTH_SHORT).show();
        });
        btnCancel.setOnClickListener(v -> dialog.dismiss());
        btnSave.setOnClickListener(v -> {
            hadConfig[0] = true;
            draft.ringPct = Math.max(0, Math.min(100, draft.ringPct));
            draft.mediaPct = Math.max(0, Math.min(100, draft.mediaPct));
            store.put(shortcutId, draft.copy());
            boolean ok = store.save();
            refreshSummary.run();
            setEntryIcon(entryIcon, c, draft.enabled);
            dialog.dismiss();
            String msg = !ok ? "保存失败"
                    : (draft.enabled ? "已保存，下次来电生效" : "已保存，但未启用");
            Toast.makeText(c, msg, Toast.LENGTH_SHORT).show();
            Log.i(Config.TAG, "来电响铃保存 #" + shortcutId + " enabled=" + draft.enabled
                    + " contacts=" + draft.contacts.size()
                    + " ring=" + draft.ringPct + " media=" + draft.mediaPct
                    + " restore=" + draft.restore + " ok=" + ok);
        });

        dialog.show();
    }

    private interface IntCallback {
        void onValue(int v);
    }

    /** 一行：标签 + 百分比 + 滑块；拖动时回调数值。 */
    private static TextView volumeRow(Context c, LinearLayout parent, String label,
                                      int initial, IntCallback cb) {
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Coui.dp(c, 12);
        head.setLayoutParams(hlp);
        TextView l = new TextView(c);
        l.setText(label);
        l.setTextSize(15);
        l.setTextColor(Coui.textPrimary(c));
        l.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        head.addView(l);
        final TextView val = new TextView(c);
        val.setText(initial + "%");
        val.setTextSize(15);
        val.setTextColor(Coui.blue(c));
        val.setTypeface(Coui.medium());
        head.addView(val);
        parent.addView(head);

        SeekBar sb = new SeekBar(c);
        sb.setMax(100);
        sb.setProgress(Math.max(0, Math.min(100, initial)));
        try {
            sb.setProgressTintList(ColorStateList.valueOf(Coui.blue(c)));
            sb.setThumbTintList(ColorStateList.valueOf(Coui.blue(c)));
            sb.setProgressBackgroundTintList(ColorStateList.valueOf(Coui.fillThin(c)));
        } catch (Throwable ignored) {
        }
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                val.setText(progress + "%");
                cb.onValue(progress);
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
            }
        });
        parent.addView(sb, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return val;
    }

    // ———————————————————— 联系人选择（系统选择器 + 手动兜底） ————————————————————

    /** 调起系统通讯录选择器（支持长按/勾选多选），返回后统一回调解析出的联系人列表。 */
    private static void pickContacts(final Activity a, final ContactsCallback cb) {
        pendingContacts = cb;
        try {
            Intent i = new Intent(Intent.ACTION_PICK,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI);
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            a.startActivityForResult(i, REQ_CONTACT);
        } catch (Throwable t) {
            pendingContacts = null;
            showManualContactDialog(a, cb, null);
        }
    }

    public static void handleActivityResult(final Activity a, int requestCode,
                                            int resultCode, Intent data) {
        if (requestCode != REQ_CONTACT) return;
        final ContactsCallback cb = pendingContacts;
        pendingContacts = null;
        if (cb == null) return;
        if (resultCode != Activity.RESULT_OK || data == null) {
            cb.onPicked(new ArrayList<>());
            return;
        }
        List<CallRingConfig.Contact> out = new ArrayList<>();
        try {
            android.content.ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                // 多选：系统联系人选择器把勾选的每一位放进 ClipData
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri uri = clip.getItemAt(i) == null ? null : clip.getItemAt(i).getUri();
                    CallRingConfig.Contact ct = queryContact(a, uri);
                    if (ct != null) out.add(ct);
                }
            } else {
                CallRingConfig.Contact ct = queryContact(a, data.getData());
                if (ct != null) out.add(ct);
            }
        } catch (Throwable t) {
            Log.w(Config.TAG, "解析联系人结果失败: " + t.getMessage());
        }
        if (!out.isEmpty()) {
            cb.onPicked(out);
        } else {
            showManualContactDialog(a, cb, "未读取到联系人号码，可手动输入");
        }
    }

    private static CallRingConfig.Contact queryContact(Activity a, Uri uri) {
        if (a == null || uri == null) return null;
        String name = null;
        String number = null;
        Cursor cur = null;
        try {
            ContentResolver cr = a.getContentResolver();
            cur = cr.query(uri, new String[]{
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER}, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                name = cur.getString(0);
                number = cur.getString(1);
            }
        } catch (Throwable t) {
            Log.w(Config.TAG, "query contact failed: " + t.getMessage());
        } finally {
            if (cur != null) {
                try {
                    cur.close();
                } catch (Throwable ignored) {
                }
            }
        }
        if (number == null || number.trim().isEmpty()) return null;
        return new CallRingConfig.Contact(name, number);
    }

    private static void showManualContactDialog(final Activity a, final ContactsCallback cb,
                                                String hint) {
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = Coui.dp(a, 20);
        box.setPadding(p, p / 2, p, 0);
        final EditText etName = new EditText(a);
        etName.setHint("姓名（可选）");
        etName.setHintTextColor(Coui.textSecondary(a));
        etName.setTextColor(Coui.textPrimary(a));
        etName.setTextSize(15);
        etName.setSingleLine(true);
        final EditText etNum = new EditText(a);
        etNum.setHint("电话号码");
        etNum.setHintTextColor(Coui.textSecondary(a));
        etNum.setTextColor(Coui.textPrimary(a));
        etNum.setTextSize(15);
        etNum.setSingleLine(true);
        etNum.setInputType(InputType.TYPE_CLASS_PHONE);
        box.addView(etName);
        box.addView(etNum);
        if (hint != null) {
            TextView tv = new TextView(a);
            tv.setText(hint);
            tv.setTextSize(12);
            tv.setTextColor(Coui.textTertiary(a));
            box.addView(tv);
        }
        new android.app.AlertDialog.Builder(a)
                .setTitle("添加联系人")
                .setView(box)
                .setNegativeButton("取消", (d, w) -> cb.onPicked(new ArrayList<>()))
                .setPositiveButton("添加", (d, w) -> {
                    String n = etNum.getText() == null ? "" : etNum.getText().toString().trim();
                    List<CallRingConfig.Contact> one = new ArrayList<>();
                    if (!n.isEmpty()) {
                        String nm = etName.getText() == null ? "" : etName.getText().toString().trim();
                        one.add(new CallRingConfig.Contact(nm, n));
                    }
                    cb.onPicked(one);
                })
                .show();
    }

    // ———————————————————— 编辑页「来电」触发项提示 ————————————————————

    /** 在「如果」的「来电」触发项副标题上追加一行提示，让用户知道可以点击设置联系人。 */
    private static final String CALL_TRIGGER_HINT = "点击设置联系人与来电范围";
    private static final java.util.WeakHashMap<View, Boolean> HINT_HOOKED = new java.util.WeakHashMap<>();

    public static void attachCallTriggerHint(final Activity activity) {
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            try {
                View rv = activity.findViewById(ID_RECYCLER_VIEW);
                if (!(rv instanceof ViewGroup)) return;
                final ViewGroup rvGroup = (ViewGroup) rv;
                Runnable apply = () -> applyCallTriggerHint(rvGroup);
                apply.run();
                rv.postDelayed(apply, 350);
                rv.postDelayed(apply, 1000);
                if (!HINT_HOOKED.containsKey(rvGroup)) {
                    HINT_HOOKED.put(rvGroup, Boolean.TRUE);
                    rvGroup.getViewTreeObserver().addOnGlobalLayoutListener(apply::run);
                }
            } catch (Throwable t) {
                Log.w(Config.TAG, "来电触发提示注入失败: " + t.getMessage());
            }
        });
    }

    public static void refreshCallTriggerHint(final Activity activity) {
        if (activity == null) return;
        activity.runOnUiThread(() -> {
            try {
                View rv = activity.findViewById(ID_RECYCLER_VIEW);
                if (rv instanceof ViewGroup) applyCallTriggerHint((ViewGroup) rv);
            } catch (Throwable ignored) {
            }
        });
    }

    private static void applyCallTriggerHint(ViewGroup rv) {
        if (rv == null) return;
        try {
            List<TextView> tvs = new ArrayList<>();
            collectTextViews(rv, tvs);
            for (TextView tv : tvs) {
                CharSequence tx = tv.getText();
                if (tx == null || !"来电".equals(tx.toString().trim())) continue;
                TextView sub = findCallSubtitle(tv);
                if (sub == null) continue;
                CharSequence curCs = sub.getText();
                String cur = curCs == null ? "" : curCs.toString().trim();
                if (cur.equals(CALL_TRIGGER_HINT) || cur.endsWith(CALL_TRIGGER_HINT)) continue;
                String desired = cur.isEmpty() ? CALL_TRIGGER_HINT
                        : cur + " · " + CALL_TRIGGER_HINT;
                sub.setText(desired);
                sub.setVisibility(View.VISIBLE);
                sub.setTextColor(Coui.textSecondary(rv.getContext()));
                sub.setTextSize(12);
            }
        } catch (Throwable ignored) {
        }
    }

    private static void collectTextViews(View v, List<TextView> out) {
        if (v == null) return;
        if (v instanceof TextView) out.add((TextView) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collectTextViews(g.getChildAt(i), out);
        }
    }

    /** 从「来电」标题往上找同一触发行里的小字副标题 TextView。 */
    private static TextView findCallSubtitle(TextView title) {
        View node = title;
        for (int depth = 0; depth < 5 && node != null; depth++) {
            android.view.ViewParent vp = node.getParent();
            if (!(vp instanceof ViewGroup)) return null;
            ViewGroup parent = (ViewGroup) vp;
            String cls = parent.getClass().getName();
            if (cls != null && cls.contains("RecyclerView")) return null;
            List<TextView> tvs = new ArrayList<>();
            collectTextViews(parent, tvs);
            if (tvs.size() >= 2) {
                TextView best = null;
                for (TextView t : tvs) {
                    if (t == title) continue;
                    if (best == null || t.getTextSize() < best.getTextSize()) best = t;
                }
                return best;
            }
            node = parent;
        }
        return null;
    }

    public static String callSummary(Context c, CallRingConfig cfg) {
        if (cfg == null || !cfg.hasContent()) {
            return "未设置，点击添加联系人与音量";
        }
        StringBuilder sb = new StringBuilder();
        if (cfg.contacts.isEmpty()) {
            sb.append("任意来电");
        } else {
            int n = 0;
            for (CallRingConfig.Contact ct : cfg.contacts) {
                if (n > 0) sb.append("、");
                sb.append(ct.name == null || ct.name.isEmpty() ? ct.number : ct.name);
                if (++n >= 2) {
                    if (cfg.contacts.size() > 2) sb.append("等").append(cfg.contacts.size()).append("人");
                    break;
                }
            }
        }
        sb.append(" · 铃声").append(cfg.ringPct).append("%");
        sb.append(" · 媒体").append(cfg.mediaPct).append("%");
        sb.append(cfg.restore ? " · 挂断后恢复" : " · 保持响铃");
        if (!cfg.enabled) return "未启用：" + sb;
        return sb.toString();
    }

    private static void setEntryIcon(TextView icon, Context c, boolean on) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(on ? blueBg(c) : Coui.fillThin(c));
        icon.setBackground(g);
        icon.setTextColor(on ? Coui.blue(c) : Coui.textSecondary(c));
        icon.setText(on ? "✓" : "条");
    }

    // ———————————————————— 应用列表区域（chips + 选择） ————————————————————

    private static void renderAppSection(Context c, LinearLayout box, final Set<String> apps,
                                         Runnable beforePick, Runnable afterPick) {
        box.removeAllViews();
        PackageManager pm = c.getPackageManager();
        if (apps.isEmpty()) {
            TextView empty = new TextView(c);
            empty.setText("未选择应用");
            empty.setTextSize(13);
            empty.setTextColor(Coui.textTertiary(c));
            empty.setPadding(0, Coui.dp(c, 10), 0, Coui.dp(c, 2));
            box.addView(empty);
        } else {
            FlowLayout flow = new FlowLayout(c, Coui.dp(c, 6), Coui.dp(c, 6));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            flp.topMargin = Coui.dp(c, 12);
            flow.setLayoutParams(flp);
            for (String pkg : apps) {
                flow.addView(chip(c, pm, pkg));
            }
            box.addView(flow);
        }
        TextView pick = new TextView(c);
        pick.setText(apps.isEmpty() ? "＋ 选择应用" : "＋ 修改选择");
        pick.setTextSize(14);
        pick.setTextColor(Coui.blue(c));
        pick.setTypeface(Coui.medium());
        pick.setPadding(0, Coui.dp(c, 10), 0, Coui.dp(c, 2));
        pick.setOnClickListener(v -> {
            beforePick.run();
            showAppPicker(c, apps, new Runnable() {
                @Override
                public void run() {
                    afterPick.run();
                }
            });
        });
        box.addView(pick);
    }

    private static View chip(Context c, PackageManager pm, String pkg) {
        TextView tv = new TextView(c);
        tv.setText(appLabel(pm, pkg));
        tv.setTextSize(13);
        tv.setTextColor(Coui.textPrimary(c));
        tv.setSingleLine(true);
        tv.setMaxWidth(Coui.dp(c, 150));
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setPadding(Coui.dp(c, 10), Coui.dp(c, 6), Coui.dp(c, 10), Coui.dp(c, 6));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Coui.fillThin(c));
        bg.setCornerRadius(Coui.dp(c, 14));
        tv.setBackground(bg);
        try {
            Drawable ic = pm.getApplicationIcon(pkg);
            int sz = Coui.dp(c, 16);
            ic.setBounds(0, 0, sz, sz);
            tv.setCompoundDrawables(ic, null, null, null);
            tv.setCompoundDrawablePadding(Coui.dp(c, 6));
        } catch (Throwable ignored) {
        }
        return tv;
    }

    // ———————————————————— 可折叠诊断区 ————————————————————

    private static void refreshDiag(Context c, final TextView tv, ConditionStore store) {
        tv.setText("读取中…");
        final String last = readLastCheck(store);
        final String trace = Diag.readTail(c, 900);
        final ClassLoader cl = c.getClassLoader();
        new Thread(() -> {
            String cur;
            try {
                ForegroundApp.Probe p = ForegroundApp.probe(cl, 4);
                cur = p.describeShort();
            } catch (Throwable t) {
                cur = "探测异常: " + t;
            }
            int batteryPct = BatteryProbe.percent(c);
            final String text = "当前前台：" + cur
                    + "\n当前电量：" + (batteryPct < 0 ? "读取失败" : batteryPct + "%")
                    + "\n最近判定：" + (last == null ? "（还没执行过带条件的指令）" : last)
                    + "\n运行日志：\n" + (trace == null ? "（空）" : trace);
            tv.post(() -> tv.setText(text));
        }, "xb-probe").start();
    }

    private static String readLastCheck(ConditionStore store) {
        try {
            java.io.File f = new java.io.File(store.getFile().getParentFile(), "xb_last_check.txt");
            if (!f.exists() || f.length() == 0) return null;
            try (java.io.FileInputStream fis = new java.io.FileInputStream(f)) {
                byte[] buf = new byte[(int) Math.min(f.length(), 4096)];
                int n = fis.read(buf);
                if (n > 0) {
                    return new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8).trim();
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ———————————————————— 组件工厂 ————————————————————

    private static GradientDrawable topRound(Context c, int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        float r = Coui.dp(c, radiusDp);
        g.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return g;
    }

    private static int blueBg(Context c) {
        return (Coui.blue(c) & 0x00FFFFFF) | 0x26000000;
    }

    private static LinearLayout groupCard(Context c) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Coui.fillSolid(c));
        bg.setCornerRadius(Coui.dp(c, 16));
        card.setBackground(bg);
        int p = Coui.dp(c, 14);
        card.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = Coui.dp(c, 10);
        card.setLayoutParams(lp);
        return card;
    }

    /** 条件卡片头部：圆形文字图标 + 标题 + 副标题 + 开关。 */
    private static LinearLayout condHeader(Context c, String glyph, String title,
                                           String subtitle, Switch sw) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView icon = new TextView(c);
        int sz = Coui.dp(c, 30);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
        ilp.rightMargin = Coui.dp(c, 10);
        icon.setLayoutParams(ilp);
        GradientDrawable ibg = new GradientDrawable();
        ibg.setShape(GradientDrawable.OVAL);
        ibg.setColor(Coui.fillThin(c));
        icon.setBackground(ibg);
        icon.setGravity(Gravity.CENTER);
        icon.setText(glyph);
        icon.setTextSize(13);
        icon.setTextColor(Coui.blue(c));
        row.addView(icon);

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        TextView t = new TextView(c);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(Coui.textPrimary(c));
        t.setTypeface(Coui.medium());
        TextView s = new TextView(c);
        s.setText(subtitle);
        s.setTextSize(12);
        s.setTextColor(Coui.textSecondary(c));
        s.setPadding(0, Coui.dp(c, 1), 0, 0);
        texts.addView(t);
        texts.addView(s);
        row.addView(texts);
        row.addView(sw);
        return row;
    }

    private static TextView rowTitle(Context c, String text) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(15);
        t.setTextColor(Coui.textPrimary(c));
        t.setTypeface(Coui.medium());
        return t;
    }

    private static Switch makeSwitch(Context c) {
        Switch sw = new Switch(c);
        try {
            sw.setShowText(false);
            sw.setThumbTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{Color.WHITE, Coui.isNight(c) ? 0xFFBFBFBF : 0xFFFFFFFF}));
            sw.setTrackTintList(new ColorStateList(
                    new int[][]{{android.R.attr.state_checked}, {}},
                    new int[]{Coui.blue(c), Coui.isNight(c) ? 0x33FFFFFF : 0x22000000}));
        } catch (Throwable ignored) {
        }
        return sw;
    }

    private static LinearLayout.LayoutParams pillRowLp(Context c) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Coui.dp(c, 12);
        return lp;
    }

    private static TextView timeBox(Context c) {
        TextView tv = new TextView(c);
        tv.setTextSize(18);
        tv.setTextColor(Coui.textPrimary(c));
        tv.setTypeface(Coui.medium());
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Coui.fillThin(c));
        bg.setCornerRadius(Coui.dp(c, 12));
        tv.setBackground(bg);
        tv.setPadding(Coui.dp(c, 4), Coui.dp(c, 10), Coui.dp(c, 4), Coui.dp(c, 10));
        return tv;
    }

    private static TextView smallAction(Context c, String text) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setTypeface(Coui.medium());
        tv.setTextColor(Coui.blue(c));
        tv.setPadding(Coui.dp(c, 10), Coui.dp(c, 6), Coui.dp(c, 10), Coui.dp(c, 6));
        return tv;
    }

    private static TextView footerBtn(Context c, String text, int color) {
        TextView tv = new TextView(c);
        tv.setText(text);
        tv.setTextSize(16);
        tv.setTypeface(Coui.medium());
        tv.setTextColor(color);
        tv.setGravity(Gravity.CENTER);
        int v = Coui.dp(c, 12);
        tv.setPadding(Coui.dp(c, 8), v, Coui.dp(c, 8), v);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        return tv;
    }

    private static View divider(Context c) {
        View v = new View(c);
        v.setBackgroundColor(Coui.divider(c));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Coui.dp(c, 0.5f)));
        v.setLayoutParams(lp);
        return v;
    }

    /** 胶囊分段选择器（全部满足/任一满足、仅亮屏/仅熄屏…）。 */
    private static final class PillGroup {
        final LinearLayout view;
        final TextView[] tabs;
        int index;
        Runnable onChange;

        PillGroup(Context c, String[] labels, int idx, Runnable onChange) {
            this.onChange = onChange;
            view = new LinearLayout(c);
            view.setOrientation(LinearLayout.HORIZONTAL);
            tabs = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int ii = i;
                TextView tv = new TextView(c);
                tv.setText(labels[i]);
                tv.setTextSize(14);
                tv.setGravity(Gravity.CENTER);
                tv.setPadding(Coui.dp(c, 6), Coui.dp(c, 8), Coui.dp(c, 6), Coui.dp(c, 8));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1);
                if (i < labels.length - 1) lp.rightMargin = Coui.dp(c, 8);
                tv.setLayoutParams(lp);
                tv.setOnClickListener(v -> {
                    index = ii;
                    refresh();
                    if (this.onChange != null) this.onChange.run();
                });
                tabs[i] = tv;
                view.addView(tv);
            }
            index = idx;
            refresh();
        }

        void setOnChange(Runnable r) {
            this.onChange = r;
        }

        int getIndex() {
            return index;
        }

        void refresh() {
            for (int i = 0; i < tabs.length; i++) {
                Context c = tabs[i].getContext();
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(i == index ? Coui.blue(c) : Coui.fillThin(c));
                bg.setCornerRadius(Coui.dp(c, 16));
                tabs[i].setBackground(bg);
                tabs[i].setTextColor(i == index ? Color.WHITE : Coui.textSecondary(c));
                tabs[i].setTypeface(i == index ? Coui.medium() : Typeface.DEFAULT);
            }
        }
    }

    /** 自动换行的标签容器。 */
    private static final class FlowLayout extends ViewGroup {
        private final int hGap;
        private final int vGap;

        FlowLayout(Context c, int hGap, int vGap) {
            super(c);
            this.hGap = hGap;
            this.vGap = vGap;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int widthSize = MeasureSpec.getSize(widthMeasureSpec);
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int avail = widthMode == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE / 2 : widthSize - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, rowH = 0, maxW = 0;
            int childHSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                ch.measure(MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST), childHSpec);
                int cw = ch.getMeasuredWidth();
                int chh = ch.getMeasuredHeight();
                if (x > 0 && x + cw > avail) {
                    x = 0;
                    y += rowH + vGap;
                    rowH = 0;
                }
                x += cw + hGap;
                rowH = Math.max(rowH, chh);
                maxW = Math.max(maxW, x - hGap);
            }
            int totalH = y + rowH + getPaddingTop() + getPaddingBottom();
            int w = widthMode == MeasureSpec.EXACTLY ? widthSize
                    : Math.min(maxW + getPaddingLeft() + getPaddingRight(), avail);
            setMeasuredDimension(w, resolveSize(totalH, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int avail = r - l - getPaddingLeft() - getPaddingRight();
            int x = getPaddingLeft();
            int y = getPaddingTop();
            int rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                if (ch.getVisibility() == GONE) continue;
                int cw = ch.getMeasuredWidth();
                int chh = ch.getMeasuredHeight();
                if (x > getPaddingLeft() && x + cw > getPaddingLeft() + avail) {
                    x = getPaddingLeft();
                    y += rowH + vGap;
                    rowH = 0;
                }
                ch.layout(x, y, x + cw, y + chh);
                x += cw + hGap;
                rowH = Math.max(rowH, chh);
            }
        }
    }

    // ———————————————————— 摘要文案 ————————————————————

    public static String summaryText(Context c, Config cfg) {
        if (cfg == null || !cfg.hasContent()) {
            return "未设置，点击添加：应用 / 屏幕 / 时间等";
        }
        StringBuilder sb = new StringBuilder();
        if (cfg.blacklistEnabled && !cfg.blacklistApps.isEmpty()) {
            part(sb, appNames(c, cfg.blacklistApps, 2) + " 前台时不执行");
        }
        if (cfg.whitelistEnabled && !cfg.whitelistApps.isEmpty()) {
            part(sb, "仅 " + appNames(c, cfg.whitelistApps, 2) + " 前台");
        }
        if (cfg.screenEnabled) part(sb, cfg.screenMode == 1 ? "仅熄屏" : "仅亮屏");
        if (cfg.lockEnabled) part(sb, cfg.lockMode == 2 ? "仅解锁" : "仅锁屏");
        if (cfg.timeEnabled) {
            part(sb, Config.fmt(cfg.allowStartMinute) + "~" + Config.fmt(cfg.allowEndMinute));
        }
        if (cfg.chargeEnabled) part(sb, cfg.chargeMode == 2 ? "未充电" : "充电时");
        if (cfg.batteryEnabled) {
            int pct = Config.clampPct(cfg.batteryThreshold);
            part(sb, cfg.batteryMode == 2 ? "电量≥" + pct + "%" : "电量<" + pct + "%");
        }
        if (sb.length() == 0) {
            return cfg.enabled ? "已启用（未选具体条件，等同不限制）" : "已配置，未启用拦截";
        }
        String body = sb.toString();
        if (cfg.activeCount() >= 2 && cfg.anyMatch) body = "任一满足：" + body;
        if (!cfg.enabled) return "未启用：" + body;
        return body;
    }

    private static void part(StringBuilder sb, String s) {
        if (sb.length() > 0) sb.append(" · ");
        sb.append(s);
    }

    private static String appNames(Context c, Set<String> pkgs, int max) {
        PackageManager pm = c.getPackageManager();
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String p : pkgs) {
            if (n > 0) sb.append("、");
            sb.append(appLabel(pm, p));
            if (++n >= max) {
                if (pkgs.size() > max) sb.append("等").append(pkgs.size()).append("个");
                break;
            }
        }
        return sb.toString();
    }

    private static String appLabel(PackageManager pm, String pkg) {
        try {
            CharSequence cs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Throwable ignored) {
        }
        return pkg;
    }

    // ———————————————————— 应用选择器（底部弹层） ————————————————————

    private static void showAppPicker(final Context c, final Set<String> target, final Runnable onChanged) {
        final PackageManager pm = c.getPackageManager();
        final List<App> allApps = new ArrayList<>();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if (ai.packageName.equals(HookEntry.TARGET_PKG)) continue;
            CharSequence label = ai.loadLabel(pm);
            String name = label == null ? ai.packageName : label.toString().trim();
            if (name.isEmpty()) name = ai.packageName;
            allApps.add(new App(ai.packageName, name));
        }
        Collections.sort(allApps, (x, y) -> x.label.compareToIgnoreCase(y.label));

        final Set<String> selected = new HashSet<>(target);
        final List<App> shown = new ArrayList<>(allApps);
        final AppAdapter adapter = new AppAdapter(c, pm, shown, selected);

        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(topRound(c, Coui.cardBg(c), 28));

        View handle = new View(c);
        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(Coui.divider(c));
        hbg.setCornerRadius(Coui.dp(c, 2));
        handle.setBackground(hbg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(Coui.dp(c, 36), Coui.dp(c, 4));
        hlp.topMargin = Coui.dp(c, 10);
        hlp.bottomMargin = Coui.dp(c, 2);
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        box.addView(handle, hlp);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Coui.dp(c, 24), Coui.dp(c, 8), Coui.dp(c, 24), Coui.dp(c, 10));
        TextView title = new TextView(c);
        title.setText("选择应用");
        title.setTextSize(20);
        title.setTextColor(Coui.textPrimary(c));
        title.setTypeface(Coui.medium());
        title.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1));
        header.addView(title);
        final TextView tvCount = new TextView(c);
        tvCount.setTextSize(13);
        tvCount.setTextColor(Coui.textSecondary(c));
        header.addView(tvCount);
        box.addView(header);

        LinearLayout searchWrap = new LinearLayout(c);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(Coui.fillThin(c));
        sbg.setCornerRadius(Coui.dp(c, 20));
        searchWrap.setBackground(sbg);
        searchWrap.setPadding(Coui.dp(c, 14), 0, Coui.dp(c, 14), 0);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Coui.dp(c, 40));
        swlp.setMargins(Coui.dp(c, 20), 0, Coui.dp(c, 20), Coui.dp(c, 8));
        searchWrap.setLayoutParams(swlp);
        Drawable glass = Coui.searchIcon(c);
        if (glass != null) {
            ImageView iv = new ImageView(c);
            int isz = Coui.dp(c, 18);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(isz, isz);
            ilp.rightMargin = Coui.dp(c, 8);
            iv.setLayoutParams(ilp);
            iv.setImageDrawable(glass);
            searchWrap.addView(iv);
        }
        final EditText search = new EditText(c);
        search.setBackground(null);
        search.setHint("搜索应用名称或包名");
        search.setHintTextColor(Coui.textSecondary(c));
        search.setTextColor(Coui.textPrimary(c));
        search.setTextSize(15);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(0, 0, 0, 0);
        search.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1));
        searchWrap.addView(search);
        box.addView(searchWrap);

        FrameLayout listWrap = new FrameLayout(c);
        listWrap.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1));

        final ListView lv = new ListView(c);
        lv.setAdapter(adapter);
        lv.setDivider(new ColorDrawable(Coui.divider(c)));
        lv.setDividerHeight(1);
        lv.setCacheColorHint(Color.TRANSPARENT);
        lv.setSelector(new ColorDrawable(Color.TRANSPARENT));
        lv.setClipToPadding(false);
        lv.setPadding(0, 0, 0, Coui.dp(c, 6));
        lv.setVerticalScrollBarEnabled(false);
        listWrap.addView(lv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        final TextView emptyHint = new TextView(c);
        emptyHint.setText("没有找到匹配的应用");
        emptyHint.setTextSize(14);
        emptyHint.setTextColor(Coui.textSecondary(c));
        emptyHint.setGravity(Gravity.CENTER);
        emptyHint.setVisibility(View.GONE);
        listWrap.addView(emptyHint, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        box.addView(listWrap);

        final TextView done = new TextView(c);
        done.setTextSize(16);
        done.setTextColor(Color.WHITE);
        done.setTypeface(Coui.medium());
        done.setGravity(Gravity.CENTER);
        GradientDrawable dbg = new GradientDrawable();
        dbg.setColor(Coui.blue(c));
        dbg.setCornerRadius(Coui.dp(c, 22));
        done.setBackground(dbg);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Coui.dp(c, 44));
        dlp.setMargins(Coui.dp(c, 20), Coui.dp(c, 10), Coui.dp(c, 20), Coui.dp(c, 18));
        done.setLayoutParams(dlp);

        final Runnable refresh = () -> {
            int n = selected.size();
            tvCount.setText(n == 0 ? "未选择" : "已选 " + n + " 个");
            done.setText(n == 0 ? "完成" : "完成 · 已选 " + n + " 个");
        };

        lv.setOnItemClickListener((parent, view, position, id) -> {
            App app = shown.get(position);
            if (selected.contains(app.pkg)) selected.remove(app.pkg);
            else selected.add(app.pkg);
            adapter.notifyDataSetChanged();
            refresh.run();
            // 即选即存：任意方式关闭弹窗都不会丢选择
            target.clear();
            target.addAll(selected);
            onChanged.run();
        });

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString().trim().toLowerCase();
                shown.clear();
                if (q.isEmpty()) {
                    shown.addAll(allApps);
                } else {
                    for (App a : allApps) {
                        if (a.label.toLowerCase().contains(q) || a.pkg.toLowerCase().contains(q)) {
                            shown.add(a);
                        }
                    }
                }
                adapter.notifyDataSetChanged();
                boolean empty = shown.isEmpty();
                emptyHint.setVisibility(empty ? View.VISIBLE : View.GONE);
                lv.setVisibility(empty ? View.INVISIBLE : View.VISIBLE);
            }
        });

        final Dialog[] ref = new Dialog[1];
        done.setOnClickListener(v -> {
            target.clear();
            target.addAll(selected);
            onChanged.run();
            ref[0].dismiss();
        });
        refresh.run();
        box.addView(done);

        Dialog d = new Dialog(c);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(box);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = (int) (c.getResources().getDisplayMetrics().heightPixels * 0.86);
            lp.gravity = Gravity.BOTTOM;
            w.setAttributes(lp);
            w.setDimAmount(0.6f);
        }
        ref[0] = d;
        d.show();
    }

    private static final class AppAdapter extends BaseAdapter {
        private final Context ctx;
        private final PackageManager pm;
        private final List<App> items;
        private final Set<String> selected;
        private final Map<String, Drawable> iconCache = new HashMap<>();

        AppAdapter(Context ctx, PackageManager pm, List<App> items, Set<String> selected) {
            this.ctx = ctx;
            this.pm = pm;
            this.items = items;
            this.selected = selected;
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Hold h;
            if (convertView == null) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int padH = Coui.dp(ctx, 24);
                row.setPadding(padH, 0, padH, 0);
                row.setMinimumHeight(Coui.dp(ctx, 60));

                ImageView icon = new ImageView(ctx);
                int sz = Coui.dp(ctx, 36);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(sz, sz);
                ilp.rightMargin = Coui.dp(ctx, 14);
                icon.setLayoutParams(ilp);
                row.addView(icon);

                TextView name = new TextView(ctx);
                name.setTextSize(16);
                name.setSingleLine(true);
                name.setEllipsize(TextUtils.TruncateAt.END);
                name.setTextColor(Coui.textPrimary(ctx));
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1);
                nlp.rightMargin = Coui.dp(ctx, 10);
                name.setLayoutParams(nlp);
                row.addView(name);

                TextView check = new TextView(ctx);
                int csz = Coui.dp(ctx, 22);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(csz, csz);
                check.setLayoutParams(clp);
                check.setGravity(Gravity.CENTER);
                check.setTextSize(14);
                row.addView(check);

                h = new Hold(icon, name, check);
                row.setTag(h);
                convertView = row;
            } else {
                h = (Hold) convertView.getTag();
            }
            App app = items.get(position);
            h.name.setText(app.label);
            boolean on = selected.contains(app.pkg);
            GradientDrawable cbg = new GradientDrawable();
            cbg.setShape(GradientDrawable.OVAL);
            cbg.setColor(on ? Coui.blue(ctx) : Coui.fillThin(ctx));
            h.check.setBackground(cbg);
            h.check.setText(on ? "✓" : "");
            h.check.setTextColor(Color.WHITE);
            Drawable ic = iconCache.get(app.pkg);
            if (!iconCache.containsKey(app.pkg)) {
                try {
                    ic = pm.getApplicationIcon(app.pkg);
                } catch (Throwable t) {
                    ic = null;
                }
                iconCache.put(app.pkg, ic);
            }
            if (ic != null) {
                h.icon.setImageDrawable(ic);
                h.icon.setVisibility(View.VISIBLE);
            } else {
                h.icon.setVisibility(View.INVISIBLE);
            }
            return convertView;
        }

        private static final class Hold {
            final ImageView icon;
            final TextView name;
            final TextView check;

            Hold(ImageView icon, TextView name, TextView check) {
                this.icon = icon;
                this.name = name;
                this.check = check;
            }
        }
    }

    // ———————————————————— 时间选择（底部滚轮） ————————————————————

    private interface TimeCallback {
        void onTime(int minute);
    }

    private static void showTimePicker(final Context c, int initial, final TimeCallback cb) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(topRound(c, Coui.cardBg(c), 28));
        box.setPadding(Coui.dp(c, 24), Coui.dp(c, 16), Coui.dp(c, 24), Coui.dp(c, 12));

        TextView h = new TextView(c);
        h.setText("选择时间");
        h.setTextSize(19);
        h.setTextColor(Coui.textPrimary(c));
        h.setTypeface(Coui.medium());
        h.setGravity(Gravity.CENTER);
        box.addView(h);

        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, Coui.dp(c, 8), 0, 0);
        final NumberPicker npHour = new NumberPicker(c);
        final NumberPicker npMin = new NumberPicker(c);
        npHour.setMinValue(0);
        npHour.setMaxValue(23);
        npHour.setValue(initial / 60);
        npHour.setFormatter(i -> String.format("%02d", i));
        npMin.setMinValue(0);
        npMin.setMaxValue(59);
        npMin.setValue(initial % 60);
        npMin.setFormatter(i -> String.format("%02d", i));
        try {
            npHour.setTextColor(Coui.textPrimary(c));
            npMin.setTextColor(Coui.textPrimary(c));
        } catch (Throwable ignored) {
        }
        npHour.setLayoutParams(new LinearLayout.LayoutParams(Coui.dp(c, 96),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        npMin.setLayoutParams(new LinearLayout.LayoutParams(Coui.dp(c, 96),
                LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView colon = new TextView(c);
        colon.setText(":");
        colon.setTextSize(22);
        colon.setTextColor(Coui.textPrimary(c));
        row.addView(npHour);
        row.addView(colon);
        row.addView(npMin);
        box.addView(row);

        LinearLayout actions = new LinearLayout(c);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setPadding(0, Coui.dp(c, 10), 0, 0);
        TextView cancel = footerBtn(c, "取消", Coui.textSecondary(c));
        TextView done = footerBtn(c, "确定", Coui.blue(c));
        actions.addView(cancel);
        actions.addView(done);
        box.addView(actions);

        final Dialog d = new Dialog(c);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setContentView(box);
        Window tw = d.getWindow();
        if (tw != null) {
            tw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = tw.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.BOTTOM;
            tw.setAttributes(lp);
            tw.setDimAmount(0.6f);
        }
        cancel.setOnClickListener(v -> d.dismiss());
        done.setOnClickListener(v -> {
            cb.onTime(npHour.getValue() * 60 + npMin.getValue());
            d.dismiss();
        });
        d.show();
    }

    private static void confirmDelete(Context c, Runnable onYes) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Coui.dp(c, 24), Coui.dp(c, 24), Coui.dp(c, 24), Coui.dp(c, 10));
        TextView t = new TextView(c);
        t.setText("删除这条指令的条件？");
        t.setTextSize(18);
        t.setTypeface(Coui.medium());
        t.setTextColor(Coui.textPrimary(c));
        box.addView(t);
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, Coui.dp(c, 14), 0, 0);
        TextView cancel = footerBtn(c, "取消", Coui.textSecondary(c));
        TextView yes = footerBtn(c, "删除", Coui.red(c));
        row.addView(cancel);
        row.addView(yes);
        box.addView(row);
        final Dialog[] ref = new Dialog[1];
        cancel.setOnClickListener(v -> ref[0].dismiss());
        yes.setOnClickListener(v -> {
            onYes.run();
            ref[0].dismiss();
        });
        Dialog d = new Dialog(c);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Coui.cardBg(c));
        bg.setCornerRadius(Coui.dp(c, 28));
        box.setBackground(bg);
        d.setContentView(box);
        Window dw = d.getWindow();
        if (dw != null) {
            dw.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = dw.getAttributes();
            lp.width = (int) (c.getResources().getDisplayMetrics().widthPixels * 0.8);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            dw.setAttributes(lp);
            dw.setDimAmount(0.6f);
        }
        ref[0] = d;
        d.show();
    }

    private static final class App {
        final String pkg;
        final String label;

        App(String pkg, String label) {
            this.pkg = pkg;
            this.label = label;
        }
    }
}
