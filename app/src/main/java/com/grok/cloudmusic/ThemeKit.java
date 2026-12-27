/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;

/** 统一配色：iOS 风浅色 / 深色。 */
public class ThemeKit {

    public static boolean isDark(Context context) {
        int mode = context.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    public static int bg(Context context) {
        return isDark(context) ? 0xFF0B0B0F : 0xFFF4F5F7;
    }

    public static int bgTop(Context context) {
        return isDark(context) ? 0xFF15151B : 0xFFFAFBFC;
    }

    public static int card(Context context) {
        return isDark(context) ? 0x14FFFFFF : 0xE6FFFFFF;
    }

    public static int text(Context context) {
        return isDark(context) ? 0xFFF5F5F7 : 0xFF141416;
    }

    public static int sub(Context context) {
        return isDark(context) ? 0xFF9B9BA1 : 0xFF6C6C72;
    }

    public static int dim(Context context) {
        return isDark(context) ? 0xFFB4B4BA : 0xFF8E8E93;
    }

    public static int divider(Context context) {
        return isDark(context) ? 0x1AFFFFFF : 0x11000000;
    }

    public static int accent(Context context) {
        return isDark(context) ? 0xFF0A84FF : 0xFF0A66D8;
    }

    /** 收藏/删除用的苹果红。 */
    public static int danger(Context context) {
        return 0xFFFF3B5C;
    }

    /** 主题色底上的文字/图标：深色和浅色的主题色都偏深，统一用白字 */
    public static int onAccent(Context context) {
        return 0xFFFFFFFF;
    }

    /**
     * 所有 AlertDialog 统一入口：按当前深浅模式选系统浅/深对话主题。
     * 之前直接 new AlertDialog.Builder(context) 时，浅色模式下也是黑底弹窗（DeviceDefault 默认深色）。
     */
    public static android.app.AlertDialog.Builder dialog(Context context) {
        return new android.app.AlertDialog.Builder(context, dialogTheme(context));
    }

    /** 供 ProgressDialog / 自定义 Dialog 用同一套浅/深窗口主题。 */
    public static int dialogTheme(Context context) {
        return isDark(context)
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
    }

    /** 半透明胶囊/圆形底（按钮悬浮在封面或列表上时用） */
    public static int chip(Context context) {
        return isDark(context) ? 0x1FFFFFFF : 0xF2FFFFFF;
    }

    /** 歌词里还没唱到的那部分：中性灰，深浅色都能看清 */
    public static int lyricDim(Context context) {
        return isDark(context) ? 0xFF8A8A8A : 0xFF7A7A80;
    }

    /** 页面背景：浅色带一层极淡的上下渐变，让玻璃卡片有层次 */
    public static GradientDrawable pageBackground(Context context) {
        GradientDrawable d = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{bgTop(context), bg(context)});
        return d;
    }

    /** 统一设置状态栏/导航栏底色和图标明暗，浅色系必须配深色图标。 */
    public static void applyWindow(android.app.Activity activity) {
        android.view.Window window = activity.getWindow();
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                | android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        window.getDecorView().setBackground(pageBackground(activity));
        window.setStatusBarColor(bgTop(activity));
        window.setNavigationBarColor(bg(activity));
        android.view.View decor = window.getDecorView();
        int flags = decor.getSystemUiVisibility();
        if (isDark(activity)) {
            flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                flags &= ~android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        } else {
            flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                flags |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
        }
        decor.setSystemUiVisibility(flags);
        applyMaxRefreshRate(activity);
    }

    private static String sLastRefreshLog;

    /**
     * 自适应刷新率适配。
     *
     * <p>不再用 preferredDisplayModeId / preferredRefreshRate 把窗口锁死在 120Hz —— 那样系统的
     * “自适应刷新率 / 智能刷新率”就降不下来了。改成：
     *  · 让系统按触摸、内容动画、省电策略在 120/90/60Hz 间自行切换；
     *  · Android 15+（API 35）保持 ARR 的窗口策略开启（省电平衡、触摸升帧；系统默认也是开）；
     *  · Android 15+ 给窗口根 View 提交“重绘时需要高帧率”的 View 帧率投票
     *    （View.setRequestedFrameRate，反射调用）；View 不重绘时不参与投票，静止时自然回落。
     */
    public static void applyMaxRefreshRate(android.app.Activity activity) {
        try {
            android.view.Window window = activity.getWindow();
            android.view.Display display = activity.getWindowManager().getDefaultDisplay();
            android.view.Display.Mode current = display.getMode();
            float curHz = current.getRefreshRate();
            float maxAll = curHz;
            android.view.Display.Mode[] modes = display.getSupportedModes();
            if (modes != null) {
                for (int i = 0; i < modes.length; i++) {
                    android.view.Display.Mode m = modes[i];
                    if (m == null) {
                        continue;
                    }
                    if (m.getRefreshRate() > maxAll) {
                        maxAll = m.getRefreshRate();
                    }
                }
            }
            boolean savings = false;
            boolean touchBoost = false;
            boolean viewVote = false;
            if (android.os.Build.VERSION.SDK_INT >= 35) {
                savings = invokeBool(window, "setFrameRatePowerSavingsBalanced", true);
                touchBoost = invokeBool(window, "setFrameRateBoostOnTouchEnabled", true);
                viewVote = invokeFloat(window.getDecorView(), "setRequestedFrameRate", maxAll);
            }
            String key = Math.round(maxAll) + "/" + Math.round(curHz) + "/" + savings
                    + "/" + touchBoost + "/" + viewVote;
            if (!key.equals(sLastRefreshLog)) {
                sLastRefreshLog = key;
                Diag.log(activity, "display adaptive refresh maxSupportedHz=" + maxAll
                        + " currentHz=" + curHz
                        + " arrPowerSavingsBalanced=" + savings
                        + " arrTouchBoost=" + touchBoost
                        + " viewFrameRateVote=" + viewVote);
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean invokeBool(Object target, String name, boolean value) {
        try {
            java.lang.reflect.Method m = target.getClass().getMethod(name, boolean.class);
            m.invoke(target, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean invokeFloat(Object target, String name, float value) {
        try {
            java.lang.reflect.Method m = target.getClass().getMethod(name, float.class);
            m.invoke(target, value);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }
}
