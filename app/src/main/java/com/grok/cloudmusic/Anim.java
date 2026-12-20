/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;

/** 轻量微交互动画：心形收藏弹跳等。 */
public final class Anim {

    private Anim() {
    }

    /**
     * 小心心点击动效：收藏时放大回弹，取消收藏时先缩一下再回弹。
     * 只改 View 的 scale，不改业务状态，可反复快速点击。
     */
    public static void heartPop(View view, boolean nowFavorite) {
        if (view == null) {
            return;
        }
        view.animate().cancel();
        view.setScaleX(1f);
        view.setScaleY(1f);
        final float peak = nowFavorite ? 1.42f : 0.78f;
        view.animate()
                .scaleX(peak).scaleY(peak)
                .setDuration(110)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        view.animate()
                                .scaleX(1f).scaleY(1f)
                                .setDuration(nowFavorite ? 260 : 180)
                                .setInterpolator(new OvershootInterpolator(nowFavorite ? 2.6f : 1.8f))
                                .start();
                    }
                })
                .start();
    }

    /** 通用轻弹：按下去缩一下、松开回弹（用于封面等可点区域）。 */
    public static void pressPop(View view) {
        if (view == null) {
            return;
        }
        view.animate().cancel();
        view.animate()
                .scaleX(0.96f).scaleY(0.96f)
                .setDuration(90)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        view.animate()
                                .scaleX(1f).scaleY(1f)
                                .setDuration(180)
                                .setInterpolator(new OvershootInterpolator(2.2f))
                                .start();
                    }
                })
                .start();
    }
}
