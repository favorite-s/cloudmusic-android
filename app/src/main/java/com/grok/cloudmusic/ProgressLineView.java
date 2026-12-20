/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

/** 列表行内的细进度条，圆角、跟随主题色。 */
public class ProgressLineView extends View {

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private float ratio;

    public ProgressLineView(Context context) {
        super(context);
        trackPaint.setColor(ThemeKit.isDark(context) ? 0x33FFFFFF : 0x22000000);
        fillPaint.setColor(ThemeKit.accent(context));
        setWillNotDraw(false);
    }

    public void setProgress(long bytes, long total) {
        float r = 0f;
        if (total > 0) {
            r = Math.max(0f, Math.min(1f, (float) bytes / (float) total));
        }
        if (Math.abs(r - ratio) > 0.00001f) {
            ratio = r;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) {
            return;
        }
        float radius = h / 2f;
        rect.set(0f, 0f, w, h);
        canvas.drawRoundRect(rect, radius, radius, trackPaint);
        if (ratio > 0f) {
            rect.set(0f, 0f, w * ratio, h);
            canvas.drawRoundRect(rect, radius, radius, fillPaint);
        }
    }
}
