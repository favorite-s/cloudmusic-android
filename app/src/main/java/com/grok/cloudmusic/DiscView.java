/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;

/**
 * 迷你播放条左侧的旋转碟片：圆形封面 + 外圈进度描边。
 * 描边颜色由外部按“歌词进度色”设置，播放时随 tick 旋转。
 */
public class DiscView extends View {

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint placeholderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF oval = new RectF();
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Path clipPath = new Path();

    private Bitmap bitmap;
    private float rotation;
    private float progress;
    private int ringColor = 0xFF1DB954;
    private boolean spinning;
    private long lastFrameNanos;
    private static final float DEGREES_PER_SECOND = 24f;

    private final Runnable frameTicker = new Runnable() {
        @Override
        public void run() {
            if (!spinning) {
                return;
            }
            long now = System.nanoTime();
            if (lastFrameNanos != 0) {
                float dt = (now - lastFrameNanos) / 1_000_000_000f;
                rotation = (rotation + DEGREES_PER_SECOND * dt) % 360f;
                invalidate();
            }
            lastFrameNanos = now;
            postOnAnimation(this);
        }
    };

    /** 播放时逐帧转动，暂停即停。 */
    public void setSpinning(boolean value) {
        if (spinning == value) {
            return;
        }
        spinning = value;
        if (spinning) {
            lastFrameNanos = 0;
            postOnAnimation(frameTicker);
        } else {
            removeCallbacks(frameTicker);
        }
    }

    public DiscView(Context context) {
        super(context);
    }

    public void setBitmap(Bitmap value) {
        bitmap = value;
        invalidate();
    }

    public void setRingColor(int color) {
        if (color != 0 && color != ringColor) {
            ringColor = color;
            invalidate();
        }
    }

    public void setProgress(float value) {
        progress = Math.max(0f, Math.min(1f, value));
        invalidate();
    }

    public void spin(float degrees) {
        rotation = (rotation + degrees) % 360f;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) {
            return;
        }
        float cx = width / 2f;
        float cy = height / 2f;
        float stroke = Math.max(2.5f, Math.min(width, height) * 0.05f);
        float outer = Math.min(width, height) / 2f - stroke / 2f - 1f;
        // 碟片略微压进描边内沿，避免中间出现一圈“缝隙”
        float discR = Math.max(1f, outer - stroke / 2f + 1f);

        // 轨道
        trackPaint.setStyle(Paint.Style.STROKE);
        trackPaint.setStrokeWidth(stroke);
        trackPaint.setColor(ThemeKit.isDark(getContext()) ? 0x33FFFFFF : 0x22000000);
        canvas.drawCircle(cx, cy, outer, trackPaint);

        // 碟片
        canvas.save();
        clipPath.reset();
        clipPath.addCircle(cx, cy, discR, Path.Direction.CW);
        canvas.clipPath(clipPath);
        canvas.rotate(rotation, cx, cy);
        if (bitmap != null && !bitmap.isRecycled()) {
            int bw = bitmap.getWidth();
            int bh = bitmap.getHeight();
            int side = Math.min(bw, bh);
            srcRect.set((bw - side) / 2, (bh - side) / 2, (bw + side) / 2, (bh + side) / 2);
            dstRect.set(cx - discR, cy - discR, cx + discR, cy + discR);
            canvas.drawBitmap(bitmap, srcRect, dstRect, null);
        } else {
            placeholderPaint.setShader(new LinearGradient(cx - discR, cy - discR, cx + discR, cy + discR,
                    0xFF2D6CDF, 0xFF1DB954, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, discR, placeholderPaint);
            placeholderPaint.setShader(null);
        }
        // 中心不再画黑孔：要的是一整张会转的封面
        canvas.restore();

        // 进度描边
        if (progress > 0.001f) {
            ringPaint.setStyle(Paint.Style.STROKE);
            ringPaint.setStrokeWidth(stroke);
            ringPaint.setStrokeCap(Paint.Cap.ROUND);
            ringPaint.setColor(ringColor);
            oval.set(cx - outer, cy - outer, cx + outer, cy + outer);
            canvas.drawArc(oval, -90f, 360f * progress, false, ringPaint);
        }
    }
}
