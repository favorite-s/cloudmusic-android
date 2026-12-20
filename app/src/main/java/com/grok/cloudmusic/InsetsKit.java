/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.view.View;
import android.view.WindowInsets;

/** 适配系统底部小白条（手势条），避免内容被压住。 */
public class InsetsKit {

    public static void applyBottom(final Activity activity, final View root) {
        if (root == null) {
            return;
        }
        final int left = root.getPaddingLeft();
        final int top = root.getPaddingTop();
        final int right = root.getPaddingRight();
        final int bottom = root.getPaddingBottom();
        activity.getWindow().getDecorView().setOnApplyWindowInsetsListener(new View.OnApplyWindowInsetsListener() {
            @Override
            public WindowInsets onApplyWindowInsets(View v, WindowInsets insets) {
                int nav = insets.getSystemWindowInsetBottom();
                root.setPadding(left, top, right, bottom + nav);
                return insets;
            }
        });
    }
}
