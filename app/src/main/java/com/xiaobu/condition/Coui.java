package com.xiaobu.condition;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;

/**
 * 读取小布（com.coloros.shortcuts）自带的 COUI 配色与资源。
 *
 * hook 运行在目标进程内，传入的 Context 就是小布 Activity / Application，
 * 因此 getResources() 拿到的就是小布当前主题（COUI，深色/浅色自动适配）。
 *
 * 注意：以前用 theme attr（?couiColorLabelTheme）解析，部分小布 Activity 主题
 * 没定义这些 attr 时会落到系统默认 accent（洋红），导致整套 UI 变紫。
 * 现在一律直接取颜色资源（同一资源名有 values / values-night 两套），
 * 再按 17.8.0 资源 id、最后按 COUI 官方色值兜底，保证颜色永远正确。
 */
public final class Coui {
    private static final String PKG = "com.coloros.shortcuts";

    // —— 硬编码兜底 id（小布 17.8.0）——
    private static final int ID_COLOR_PRIMARY = 0x7f06047a;      // coui_color_label_primary / primary_neutral
    private static final int ID_COLOR_SECONDARY = 0x7f0604bf;    // coui_color_label_secondary / secondary_neutral
    private static final int ID_COLOR_BG_ELEVATED = 0x7f060371;  // coui_color_background_elevated
    private static final int ID_COLOR_BG_TOP = 0x7f060379;       // coui_color_background_top
    private static final int ID_COLOR_DIVIDER = 0x7f0603fc;      // coui_color_divider

    private Coui() {}

    private static int id(Context c, String name, String type, int fallback) {
        try {
            int i = c.getResources().getIdentifier(name, type, PKG);
            return i != 0 ? i : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    /** 主文字色（标题），随深浅主题自动变化。 */
    public static int textPrimary(Context c) {
        return color(c, "coui_color_label_primary", ID_COLOR_PRIMARY,
                isNight(c) ? 0xE6FFFFFF : 0xE6000000);
    }

    /** 次要文字色（分区小标题/副标题）。 */
    public static int textSecondary(Context c) {
        return color(c, "coui_color_label_secondary", ID_COLOR_SECONDARY,
                isNight(c) ? 0x8AFFFFFF : 0x8A000000);
    }

    /** 三级文字色（提示语、占位符）。 */
    public static int textTertiary(Context c) {
        return color(c, "coui_color_label_tertiary", 0,
                isNight(c) ? 0x4DFFFFFF : 0x42000000);
    }

    /** 卡片/面板背景色（#1E1E1E 夜间 / #FFFFFF 日间）。 */
    public static int cardBg(Context c) {
        return color(c, "coui_color_background_elevated", ID_COLOR_BG_ELEVATED,
                isNight(c) ? 0xFF1E1E1E : 0xFFFFFFFF);
    }

    /** 顶栏背景色。 */
    public static int topBg(Context c) {
        return color(c, "coui_color_background_top", ID_COLOR_BG_TOP,
                isNight(c) ? 0xFF333333 : 0xFFF5F5F5);
    }

    /** 分割线颜色。 */
    public static int divider(Context c) {
        return color(c, "coui_color_divider", ID_COLOR_DIVIDER,
                isNight(c) ? 0x33FFFFFF : 0x1F000000);
    }

    /** COUI 主题蓝：日间 #0080FF / 夜间 #1A8CFF（coui_color_label_theme_blue）。 */
    public static int blue(Context c) {
        return color(c, "coui_color_label_theme_blue", 0,
                isNight(c) ? 0xFF1A8CFF : 0xFF0080FF);
    }

    /** 细填充色（搜索框、输入框、时间块底色）：夜间 8% 白 / 日间 4% 黑。 */
    public static int fillThin(Context c) {
        return color(c, "coui_color_fill_thin", 0,
                isNight(c) ? 0x14FFFFFF : 0x0A000000);
    }

    /** 实填充色（弹窗内分组块底色）：夜间 #262626 / 日间 #EBEBEB。 */
    public static int fillSolid(Context c) {
        return color(c, "coui_color_fill_solid", 0,
                isNight(c) ? 0xFF262626 : 0xFFEBEBEB);
    }

    /** COUI 警示红（删除按钮）。 */
    public static int red(Context c) {
        return color(c, "coui_color_red", 0,
                isNight(c) ? 0xFFEB493D : 0xFFEB3B2F);
    }

    /** 搜索放大镜图标，着色成次要文字色（复用 COUI 自带图标）。 */
    public static Drawable searchIcon(Context c) {
        try {
            String[] names = {"ic_search_black_24", "coui_search_view_icon", "coui_search_view_icon_normal"};
            for (String n : names) {
                int i = id(c, n, "drawable", 0);
                if (i != 0) {
                    Drawable d = c.getDrawable(i);
                    if (d != null) {
                        Drawable m = d.mutate();
                        m.setTint(textSecondary(c));
                        return m;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** COUI 蓝色加号图标：取原生 vector 后统一染成 COUI 主题蓝（原图引用的主题色在页面主题里解析不到时会变紫）。 */
    public static Drawable addIcon(Context c) {
        try {
            int i = id(c, "color_add_icon_v2", "drawable", 0);
            if (i != 0) {
                Drawable d = c.getDrawable(i);
                if (d != null) {
                    Drawable m = d.mutate();
                    m.setTint(blue(c));
                    return m;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static int color(Context c, String name, int fallbackId, int hardFallback) {
        try {
            int i = id(c, name, "color", fallbackId);
            if (i == 0) return hardFallback;
            return c.getResources().getColor(i, c.getTheme());
        } catch (Throwable ignored) {
            return hardFallback;
        }
    }

    public static boolean isNight(Context c) {
        int mask = c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    /** COUI 中等字重字体（couiTextAppearanceHeadline6 ≈ sans-serif-medium）。 */
    public static Typeface medium() {
        try {
            return Typeface.create("sans-serif-medium", Typeface.NORMAL);
        } catch (Throwable t) {
            return Typeface.DEFAULT;
        }
    }

    /** 按名字读取小布的 dimen（单位 dp），失败用兜底值。 */
    public static int dimen(Context c, String name, int fallbackDp) {
        try {
            int i = c.getResources().getIdentifier(name, "dimen", PKG);
            if (i != 0) return c.getResources().getDimensionPixelSize(i);
        } catch (Throwable ignored) {
        }
        return dp(c, fallbackDp);
    }

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density);
    }

    public static int sp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v,
                c.getResources().getDisplayMetrics());
    }
}
