/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.view.View;

/**
 * 播放页封面模式的两行歌词。
 *
 * <p>刻意不继承 TextView：试过在 TextView 子类里重写 onDraw 画两遍，
 * 在全屏歌词列表里能用，但在这两行（singleLine + MATCH_PARENT + 居中）上第二遍怎么都不落地。
 * 这里从 View 起手，measure 和 baseline 全自己算，两遍 drawText 用同一个基线，
 * 所以既不会画重、也不会偏移。
 */
public class SweepLineView extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint.FontMetrics fm = new Paint.FontMetrics();
    private final int padV;
    private final float textSizePx;
    private final boolean bold;

    private String text = "";
    private float sweep = 1f;
    private boolean sweeping;
    private int litColor = 0xFF1DB954;
    private int dimColor = 0xFF8A8A8A;

    public SweepLineView(Context context, float textSizePx, boolean bold) {
        super(context);
        this.textSizePx = textSizePx;
        this.bold = bold;
        this.padV = (int) (6 * getResources().getDisplayMetrics().density);
        paint.setTextSize(textSizePx);
        paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        paint.setSubpixelText(true);
    }

    /**
     * @param ratio 0..1 = 这一行唱到的比例；负数表示不是当前行（整行暗色）
     */
    public void setLine(String value, float ratio, int lit, int dim) {
        String next = value == null ? "" : value;
        boolean changed = !next.equals(text);
        text = next;
        litColor = lit;
        dimColor = dim;
        sweeping = ratio >= 0f;
        float clamped = ratio < 0f ? 1f : Math.max(0f, Math.min(1f, ratio));
        if (changed || Math.abs(clamped - sweep) > 0.001f) {
            sweep = clamped;
            if (changed) {
                requestLayout();
            }
            invalidate();
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        paint.setTextSize(textSizePx);
        paint.getFontMetrics(fm);
        int height = (int) Math.ceil(fm.descent - fm.ascent) + padV * 2;
        int width;
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            width = (int) Math.ceil(paint.measureText(text)) + padV * 2;
        } else {
            width = MeasureSpec.getSize(widthMeasureSpec);
        }
        setMeasuredDimension(width, height);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (text.length() == 0) {
            return;
        }
        paint.setTextSize(textSizePx);
        paint.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        paint.getFontMetrics(fm);
        float baseline = (getHeight() - (fm.descent - fm.ascent)) / 2f - fm.ascent;
        float textWidth = paint.measureText(text);
        float x = (getWidth() - textWidth) / 2f;

        // 第一遍：整行暗色
        paint.setColor(dimColor);
        canvas.drawText(text, x, baseline, paint);

        // 第二遍：同一基线、同一 x，只露出左边已唱的那一段
        if (!sweeping || sweep <= 0f) {
            return;
        }
        // 裁切按「文字的起点 + 文字宽度 × 比例」算，不能按视图宽度：
        // 这一行是整宽的、文字居中，按视图宽度算会让填充看起来比歌词页快一截。
        int clipRight = Math.round(x + textWidth * sweep);
        int clipLeft = Math.round(x);
        if (clipRight <= clipLeft) {
            return;
        }
        int save = canvas.save();
        canvas.clipRect(clipLeft, 0, clipRight, getHeight());
        paint.setColor(litColor);
        canvas.drawText(text, x, baseline, paint);
        canvas.restoreToCount(save);
    }
}
