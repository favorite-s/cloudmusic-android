/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.widget.LinearLayout;

import androidx.viewpager2.widget.ViewPager2;

/**
 * 顶部可横滑的区域：在标题栏/标签栏左右拖，越过阈值就切页。
 * 列表里的横向手势留给行自身（左滑删除），所以 pager 的用户触摸是关闭的。
 */
public class PagerTouchBar extends LinearLayout {

    private final int touchSlop;
    private final float switchRatio = 0.16f;
    private ViewPager2 pager;
    private float downX;
    private float downY;
    private boolean dragging;

    public PagerTouchBar(Context context) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
    }

    public void bind(ViewPager2 viewPager) {
        this.pager = viewPager;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent ev) {
        if (pager == null) {
            return super.onInterceptTouchEvent(ev);
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = ev.getX();
                downY = ev.getY();
                dragging = false;
                break;
            case MotionEvent.ACTION_MOVE: {
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (!dragging && Math.abs(dx) > touchSlop && Math.abs(dx) > Math.abs(dy) * 1.5f) {
                    dragging = true;
                    return true;
                }
                break;
            }
            default:
                break;
        }
        return super.onInterceptTouchEvent(ev);
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!dragging || pager == null) {
            return super.onTouchEvent(ev);
        }
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                float dx = ev.getX() - downX;
                if (Math.abs(dx) > Math.max(touchSlop * 3, getWidth() * switchRatio)) {
                    int current = pager.getCurrentItem();
                    int target = current + (dx < 0 ? 1 : -1);
                    int count = pager.getAdapter() == null ? 0 : pager.getAdapter().getItemCount();
                    if (target >= 0 && target < count) {
                        pager.setCurrentItem(target, true);
                    }
                }
                dragging = false;
                return true;
            }
            default:
                return true;
        }
    }
}
