/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/** 统一样式工厂：以后改 UI 只改这里，避免被各处硬编码覆盖。 */
public class Ui {

    public static int dp(Context context, float value) {
        return (int) (value * context.getResources().getDisplayMetrics().density + 0.5f);
    }

    /** 返回按钮：40dp 玻璃圆 + 居中箭头图标 */
    public static android.widget.ImageView backButton(Context context, View.OnClickListener click, int tint) {
        android.widget.ImageView back = new android.widget.ImageView(context);
        back.setImageResource(R.drawable.ic_chevron_left);
        back.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        back.setColorFilter(tint);
        back.setBackground(Glass.circle(context, ThemeKit.isDark(context) ? 0x1FFFFFFF : 0xF2FFFFFF));
        back.setOnClickListener(click);
        back.setLayoutParams(new LinearLayout.LayoutParams(dp(context, 40), dp(context, 40)));
        return back;
    }

    /** 工具按钮（换歌词 / 桌面歌词 / 单行） */
    public static TextView toolButton(Context context, String text, int heightDp) {
        TextView view = new TextView(context);
        view.setText(text);
        view.setTextSize(11);
        view.setGravity(Gravity.CENTER);
        view.setSingleLine(true);
        view.setTextColor(ThemeKit.text(context));
        view.setBackground(Glass.pill(context, false));
        view.setPadding(0, 0, 0, 0);
        view.setIncludeFontPadding(false);
        view.setLayoutParams(new LinearLayout.LayoutParams(0, dp(context, heightDp), 1f));
        return view;
    }

    /** 两行歌词里的一行 */
    public static TextView lyricLine(Context context, int sp, boolean bold) {
        TextView text = new TextView(context);
        text.setTextSize(sp);
        text.setTextColor(bold ? LyricColor.get(context) : ThemeKit.dim(context));
        text.setTypeface(bold ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
        text.setGravity(Gravity.CENTER);
        text.setSingleLine(true);
        text.setIncludeFontPadding(false);
        return text;
    }

    public static GradientDrawable circle(Context context, int color) {
        return Glass.circle(context, color);
    }
}
