/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.os.SystemClock;
import android.view.View;

/**
 * 首页底部歌词：用 LinearGradient 着色器做逐字扫光，进度越平滑越顺。
 *
 * <p>长歌词滚动按「唱词进度」走：把当前唱到的位置稳定在可视区左边约 1/3，
 * 剩下的字顺次从右边补进来，不会出现“匀速漂移跟不上唱”。
 *
 * <p>进度本身是每 150ms 刷新一次（barTick），如果直接拿它当滚动目标，
 * 画面就会“追一下、停一下”。所以这里按最近几次进度的差算出**实测语速**，
 * 帧间按语速外推，每帧连续推进；语速快的歌自动滚得快，慢的自动慢。
 */
public class KaraokeText extends View {
    private static final int DIM = 0xFF9A9A9A;
    private static final float PAD_LEFT = 8f;
    /** 当前唱到的字固定在可视宽度的这个比例处（0.33 = 左三分之一） */
    private static final float LEAD_RATIO = 0.33f;
    /** 外推上限：最多往前看 160ms，别超过一屏的刷新间隔太多，免得比人声跑得快 */
    private static final float MAX_LOOKAHEAD_MS = 160f;
    /** 语速上限（progress/ms）：约等于 0.5 秒唱完一句，再快就算跳变 */
    private static final float MAX_VELOCITY = 0.002f;

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private String text = "";
    private float progress;
    private int lastColor;
    private android.graphics.Shader cachedShader;
    private float cachedProgress = -1f;
    private int cachedWidth = -1;
    private int cachedColor = -1;
    private int textSizePx = 30;

    /** 平滑后的实际横向偏移（文字坐标，>=0 表示整体向左挪了这么多像素） */
    private float drawOffset;
    /** 语速估计：progress / ms */
    private float velocity;
    private long lastUpdateMs;
    private float lastProgress;

    public KaraokeText(Context context) {
        super(context);
        paint.setTextSize(textSizePx);
        paint.setSubpixelText(true);
        paint.setFakeBoldText(true);
    }

    public void setTextSizeDp(float sp) {
        textSizePx = (int) (sp * getResources().getDisplayMetrics().scaledDensity);
        paint.setTextSize(textSizePx);
        requestLayout();
        invalidate();
    }

    public void setState(String value, float ratio) {
        if (value == null) {
            value = "";
        }
        int color = LyricColor.get(getContext());
        if (value.equals(text) && Math.abs(ratio - progress) < 0.002f && color == lastColor) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        boolean sameLine = value.equals(text);
        if (!sameLine) {
            // 换了一行歌词：滚动从头开始，语速重新估
            drawOffset = 0f;
            velocity = 0f;
        } else if (lastUpdateMs > 0) {
            long dt = now - lastUpdateMs;
            float dp = Math.max(0f, Math.min(1f, ratio)) - lastProgress;
            if (dt > 16 && dp > 0f) {
                float instant = Math.min(MAX_VELOCITY, dp / dt);
                // 平滑语速估计：换歌、拖进度条造成的跳变不会把速度带飞
                velocity = velocity * 0.6f + instant * 0.4f;
            } else if (dp <= 0f) {
                velocity = 0f;
            }
        }
        lastUpdateMs = now;
        lastColor = color;
        text = value;
        progress = Math.max(0f, Math.min(1f, ratio));
        lastProgress = progress;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int textWidth = (int) paint.measureText(text) + (int) PAD_LEFT;
        int height = (int) (paint.getFontMetrics().descent - paint.getFontMetrics().ascent) + 4;
        int mode = MeasureSpec.getMode(widthMeasureSpec);
        int size = MeasureSpec.getSize(widthMeasureSpec);
        int finalWidth;
        if (mode == MeasureSpec.EXACTLY) {
            finalWidth = size;
        } else if (mode == MeasureSpec.AT_MOST) {
            // 直接铺满父容器给的宽度：以前按文字宽度收缩，短句看着还行，
            // 长句只有一个“刚好够放当前这句”的窄条，看起来就是“歌词区变短了”
            finalWidth = size;
        } else {
            finalWidth = textWidth;
        }
        setMeasuredDimension(finalWidth, height);
    }

    /** 目标偏移：把当前唱到的位置固定在左边 1/3，长句跟着唱词走，短句不偏移 */
    private static float targetOffset(float fullWidth, float visible, float ratio) {
        float max = fullWidth - visible;
        if (max <= 0f) {
            return 0f;
        }
        float target = ratio * fullWidth - visible * LEAD_RATIO;
        return Math.max(0f, Math.min(max, target));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (text.length() == 0) {
            return;
        }
        int width = getWidth();
        if (width <= 0) {
            return;
        }
        float fullWidth = paint.measureText(text);
        float visible = Math.max(1f, width - PAD_LEFT);

        // 帧间按实测语速外推，让滚动是连续的；暂停时 velocity 归零，画面就停住
        long sinceUpdate = SystemClock.uptimeMillis() - lastUpdateMs;
        if (sinceUpdate < 0L) {
            sinceUpdate = 0L;
        }
        if (sinceUpdate > 400L) {
            // 超过 400ms 没新进度：说明暂停/后台了，别再 60fps 空转
            velocity = 0f;
        }
        float predicted = progress;
        if (velocity > 0f) {
            long elapsed = Math.min(sinceUpdate, (long) MAX_LOOKAHEAD_MS);
            predicted = Math.min(1f, progress + velocity * elapsed);
        }

        float target = targetOffset(fullWidth, visible, predicted);
        float delta = target - drawOffset;
        if (Math.abs(delta) > 0.5f) {
            // 每帧追 50%，约两帧到位；配合上面的外推，滚动是匀速连续的
            drawOffset += delta * 0.5f;
            postInvalidateOnAnimation();
        } else if (delta != 0f) {
            drawOffset = target;
        } else if (velocity > 0f) {
            // 正好停住也要继续出帧，否则下一帧不会重新外推
            postInvalidateOnAnimation();
        }

        int lit = LyricColor.get(getContext());
        if (cachedShader != null && Math.abs(cachedProgress - predicted) < 0.001f
                && cachedWidth == (int) fullWidth && cachedColor == lit) {
            paint.setShader(cachedShader);
        } else {
            // 着色器按“文字坐标”算（0..fullWidth），画的时候整体平移，
            // 这样滚动时不用每帧重建 shader。
            // split 用 predicted：进度本身每 150ms 才刷新一次，直接用 progress 会一格一格跳
            float split = Math.max(0f, Math.min(1f, predicted));
            cachedShader = new LinearGradient(
                    0f, 0f, Math.max(1f, fullWidth), 0f,
                    new int[]{lit, lit, DIM, DIM},
                    new float[]{0f, split, split, 1f},
                    Shader.TileMode.CLAMP);
            cachedProgress = predicted;
            cachedWidth = (int) fullWidth;
            cachedColor = lit;
            paint.setShader(cachedShader);
        }
        float baseline = getHeight() / 2f - (paint.getFontMetrics().ascent + paint.getFontMetrics().descent) / 2f;
        canvas.save();
        canvas.clipRect(0, 0, width, getHeight());
        canvas.translate(PAD_LEFT - drawOffset, 0f);
        canvas.drawText(text, 0f, baseline, paint);
        canvas.restore();
    }
}
