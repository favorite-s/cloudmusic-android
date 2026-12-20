/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;

/** 苹果风毛玻璃：半透明 + 大圆角 + 细描边。 */
public class Glass {

    public static GradientDrawable panel(Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, 22));
        if (ThemeKit.isDark(context)) {
            d.setColor(0x1AFFFFFF);
            d.setStroke(dp(context, 1), 0x1AFFFFFF);
        } else {
            d.setColor(0xF2FFFFFF);
            d.setStroke(dp(context, 1), 0x66FFFFFF);
        }
        return d;
    }

    public static GradientDrawable row(Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, 18));
        if (ThemeKit.isDark(context)) {
            d.setColor(0x2BFFFFFF);
        } else {
            d.setColor(0xFFFFFFFF);
        }
        return d;
    }

    public static GradientDrawable pill(Context context, boolean accent) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, 20));
        if (accent) {
            d.setColor(ThemeKit.accent(context));
        } else if (ThemeKit.isDark(context)) {
            d.setColor(0x2BFFFFFF);
            d.setStroke(dp(context, 1), 0x1AFFFFFF);
        } else {
            d.setColor(0xF2FFFFFF);
            d.setStroke(dp(context, 1), 0x26000000);
        }
        return d;
    }

    /**
     * 左滑露出的操作底板：微信式——满行高、左缘直角（贴着被推开的内容），
     * 右缘跟行同圆角（因为行本身有 16dp 边距）。纯色，不放图标，只放文字。
     */
    public static GradientDrawable deleteAction(Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        float r = dp(context, 18);
        d.setCornerRadii(new float[]{0f, 0f, r, r, r, r, 0f, 0f});
        d.setColor(ThemeKit.danger(context));
        return d;
    }

    /** 弹窗底板：接近不透明的毛玻璃，保证浮在列表上时字看得清。 */
    public static GradientDrawable dialogPanel(Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, 24));
        if (ThemeKit.isDark(context)) {
            d.setColor(0xF2141419);
            d.setStroke(dp(context, 1), 0x33FFFFFF);
        } else {
            d.setColor(0xFAFFFFFF);
            d.setStroke(dp(context, 1), 0x14000000);
        }
        return d;
    }

    /** 选中态用的淡主色胶囊（浅色模式也看得见）。 */
    public static GradientDrawable tint(Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, 20));
        d.setColor((ThemeKit.accent(context) & 0x00FFFFFF) | 0x33000000);
        return d;
    }

    /** 分段控件选中滑块：白底/深色浮层，iOS Segmented Control 观感。 */
    public static GradientDrawable segmentThumb(Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, 16));
        if (ThemeKit.isDark(context)) {
            d.setColor(0x33FFFFFF);
            d.setStroke(dp(context, 1), 0x1AFFFFFF);
        } else {
            d.setColor(0xFFFFFFFF);
            d.setStroke(dp(context, 1), 0x14000000);
        }
        return d;
    }

    /** 底部播放条：比普通玻璃更实一点，避免列表透过边缘形成接缝。 */
    public static GradientDrawable bottomBar(Context context) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setCornerRadius(dp(context, 22));
        if (ThemeKit.isDark(context)) {
            d.setColor(0xF014141A);
            d.setStroke(dp(context, 1), 0x1FFFFFFF);
        } else {
            d.setColor(0xFAFFFFFF);
            d.setStroke(dp(context, 1), 0x14000000);
        }
        return d;
    }

    public static GradientDrawable circle(Context context, int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    public static int dp(Context context, float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }
}
