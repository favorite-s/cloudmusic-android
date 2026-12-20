/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

public class FloatLyricService extends Service {
    public static final String ACTION_STOP = "com.grok.cloudmusic.FLOAT_STOP";
    private static boolean running;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private android.view.View view;
    private WindowManager.LayoutParams lp;
    private TextView line1, line2;
    private float downX, downY, startX, startY;
    private boolean moved;
    private String lastPaintKey = "";

    public static boolean isRunning() {
        return running;
    }

    public static void start(Context context) {
        Intent intent = new Intent(context, FloatLyricService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        context.stopService(new Intent(context, FloatLyricService.class));
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            LyricLive.refresh(PlayerService.position());
            if (line1 != null) {
                line1.setTextColor(LyricColor.get(FloatLyricService.this));
            }
            if (line2 != null) {
                line2.setVisibility(FloatPrefs.twoLines(FloatLyricService.this) ? android.view.View.VISIBLE : android.view.View.GONE);
            }
            if (view != null) {
                String key = LyricLive.text + "|" + Math.round(LyricLive.progress * 100f) + "|"
                        + LyricColor.get(FloatLyricService.this);
                if (!key.equals(lastPaintKey)) {
                    lastPaintKey = key;
                    line1.setText(paint(LyricLive.text, LyricLive.progress));
                }
                if (line2 != null) { line2.setText(LyricLive.next == null ? "" : LyricLive.next); }
            }
            handler.postDelayed(this, 100);
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureChannel();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "float_lyric")
                : new Notification.Builder(this);
        Notification n = b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("桌面歌词")
                .setContentText("正在显示")
                .setOngoing(true)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(9, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(9, n);
        }
        if (view == null) {
            show();
        }
        running = true;
        handler.removeCallbacks(tick);
        handler.post(tick);
        return START_STICKY;
    }

    private void show() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(30, 14, 30, 16);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setColor(0x00000000);
        bg.setCornerRadius(28);
        box.setBackground(bg);
        line1 = new TextView(this);
        line1.setTextSize(16);
        line1.setTextColor(0xFF1B5E20);
        line1.setSingleLine(false);
        line1.setMaxLines(2);
        line1.setTextColor(LyricColor.get(this));
        line2 = new TextView(this);
        line2.setTextSize(13);
        line2.setTextColor(0xFF666666);
        line2.setSingleLine(false);
        line2.setMaxLines(2);
        line2.setPadding(0, 6, 0, 0);
        box.addView(line1);
        box.addView(line2);
        LinearLayout swatch = new LinearLayout(this);
        swatch.setOrientation(LinearLayout.HORIZONTAL);
        swatch.setPadding(0, 10, 0, 0);
        int[] colors = new int[]{0xFF1DB954, 0xFFFF4D6D, 0xFF3D8BFF, 0xFFFFB300, 0xFF9C27B0, 0xFFFFFFFF};
        for (int i = 0; i < colors.length; i++) {
            final int color = colors[i];
            android.widget.ImageView dot = new android.widget.ImageView(this);
            dot.setImageResource(R.drawable.ic_dot);
            dot.setColorFilter(color);
            dot.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
            dot.setPadding(10, 0, 10, 0);
            dot.setOnClickListener(v -> {
                LyricColor.set(FloatLyricService.this, color);
                line1.setTextColor(color);
            });
            swatch.addView(dot, new LinearLayout.LayoutParams(28, 28));
        }
        swatch.setVisibility(android.view.View.GONE);
        box.addView(swatch);
        view = box;
        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = 60;
        lp.y = 700;
        boolean topGravity = true;
        lp.x = 40;
        lp.y = 200;
        view.setOnTouchListener((v, event) -> {
            if (event.getAction() == MotionEvent.ACTION_DOWN) {
                downX = event.getRawX();
                downY = event.getRawY();
                startX = lp.x;
                startY = lp.y;
                moved = false;
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_MOVE) {
                float dx = event.getRawX() - downX;
                float dy = event.getRawY() - downY;
                if (Math.abs(dx) + Math.abs(dy) > 12) {
                    moved = true;
                }
                int nx = (int) (startX + dx);
                int ny = (int) (startY + dy);
                int sw = getResources().getDisplayMetrics().widthPixels;
                int sh = getResources().getDisplayMetrics().heightPixels;
                nx = Math.max(0, Math.min(sw - view.getWidth(), nx));
                ny = Math.max(0, Math.min(sh - view.getHeight(), ny));
                lp.x = nx;
                lp.y = ny;
                wm.updateViewLayout(view, lp);
                return true;
            }
            if (event.getAction() == MotionEvent.ACTION_UP && !moved) {
                stopSelf();
                return true;
            }
            return true;
        });
        wm.addView(view, lp);
    }

    private CharSequence paint(String text, float progress) {
        if (text == null || text.length() == 0) {
            return "♪";
        }
        float p = progress < 0f ? 0f : (progress > 1f ? 1f : progress);
        int litColor = LyricColor.get(this);
        int r1 = (litColor >> 16) & 0xFF;
        int g1 = (litColor >> 8) & 0xFF;
        int b1 = litColor & 0xFF;
        int dimColor = 0xFF9A9A9A;   // 两行/单行同一灰度，原来的三元两边完全一样
        int r0 = (dimColor >> 16) & 0xFF;
        int g0 = (dimColor >> 8) & 0xFF;
        int b0 = dimColor & 0xFF;
        SpannableString span = new SpannableString(text);
        float per = p * text.length();
        for (int i = 0; i < text.length(); i++) {
            float local = Math.max(0f, Math.min(1f, per - i));
            int r = (int) (r0 + (r1 - r0) * local);
            int g = (int) (g0 + (g1 - g0) * local);
            int b = (int) (b0 + (b1 - b0) * local);
            int color = 0xFF000000 | (r << 16) | (g << 8) | b;
            span.setSpan(new ForegroundColorSpan(color), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return span;
    }

    private boolean twoLines() {
        return FloatPrefs.twoLines(this);
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.createNotificationChannel(new NotificationChannel("float_lyric", "桌面歌词", NotificationManager.IMPORTANCE_LOW));
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        handler.removeCallbacks(tick);
        if (wm != null && view != null) {
            try {
                wm.removeView(view);
            } catch (Exception ignored) {
            }
        }
        view = null;
        stopForeground(true);
        super.onDestroy();
    }
}
