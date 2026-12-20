/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.text.Layout;
import android.widget.TextView;

/**
 * 歌词当前行：像 KTV 那样「从左往右逐像素」填色。
 *
 * <p>别的行是逐字染色（最小粒度一个字），所以看起来一格一格蹦。这里改成：
 * 先用暗灰画整行（交给 TextView 正常绘制），再用高亮色直接 {@link Layout#draw} 画第二遍，
 * 第二遍用 clipRect 按播放进度裁掉右边没唱到的部分——填充边界是连续的。
 *
 * <p>注意：第二遍不能再用 super.onDraw()，TextView 每次绘制会把自己的文字色重新套上去，
 * 手写的 setColor 会被吃掉（这就是第一版“只有灰色、粉色不出现”的原因）。
 */
public class SweepTextView extends TextView {

    private boolean sweeping;
    private float sweep = 1f;
    private int litColor = 0xFF1DB954;
    private int dimColor = 0xFF8A8A8A;

    public SweepTextView(Context context) {
        super(context);
    }

    /** ratio: 0..1，这一行已经唱到的比例 */
    public void setSweep(int lit, int dim, float ratio) {
        float next = Math.max(0f, Math.min(1f, ratio));
        boolean changed = !sweeping || Math.abs(next - sweep) > 0.0005f
                || lit != litColor || dim != dimColor;
        sweeping = true;
        litColor = lit;
        dimColor = dim;
        sweep = next;
        if (changed) {
            setTextColor(dimColor);
            invalidate();
        }
    }

    public boolean isSweeping() {
        return sweeping;
    }

    public float sweepValue() {
        return sweep;
    }

    /** 不再是当前行：停止扫光，恢复成普通纯色文字（颜色由调用方 setTextColor 控制） */
    public void clearSweep() {
        if (sweeping) {
            sweeping = false;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!sweeping) {
            super.onDraw(canvas);
            return;
        }
        // 第一遍：整行暗色（没唱到的样子），交给 TextView 自己画（多行折行也对）
        super.onDraw(canvas);
        Layout layout = getLayout();
        int clipRight = Math.round(getWidth() * sweep);
        if (layout == null || clipRight <= 0) {
            return;
        }
        // 第二遍：同一份 Layout 用高亮色再画一次，只露左边 clipRight 那一段。
        // 用 Layout 而不是手写 drawText：长句会折行，手写只会画一行，而且基线容易算偏，
        // 结果就是“同一行出现上下两层”（踩过，用户截图里能看到）。
        int save = canvas.save();
        canvas.clipRect(0, 0, clipRight, getHeight());
        canvas.translate(getTotalPaddingLeft(), getTotalPaddingTop());
        getPaint().setColor(litColor);
        layout.draw(canvas);
        canvas.restoreToCount(save);
    }
}
