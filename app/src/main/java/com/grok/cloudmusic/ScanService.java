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
import android.os.Build;
import android.os.IBinder;

public class ScanService extends Service {
    public static final String ACTION_STOP = "com.grok.cloudmusic.SCAN_STOP";
    public static final String ACTION_DONE = "com.grok.cloudmusic.SCAN_DONE";
    private static final String CHANNEL_ID = "cloudmusic_scan";
    private static final int NOTIF_ID = 7;
    private static final int DONE_ID = 8;

    public static void start(Context context) {
        Intent intent = new Intent(context, ScanService.class);
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, ScanService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    public static void finish(Context context, int count) {
        Intent intent = new Intent(context, ScanService.class);
        intent.setAction(ACTION_DONE);
        intent.putExtra("count", count);
        context.startService(intent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null) {
            // 进程被杀后系统用 null intent 重建：MainActivity 的扫描状态已丢，
            // 这里不能再显示一条永远“正在扫描”的通知。
            stopSelf();
            return START_NOT_STICKY;
        }
        ensureChannel();
        Notification notification = buildNotification();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        } else {
            startForeground(NOTIF_ID, notification);
        }
        if (intent != null && ACTION_DONE.equals(intent.getAction())) {
            int count = intent.getIntExtra("count", 0);
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(DONE_ID, doneNotification(count));
            }
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_NOT_STICKY;
    }

    private Notification doneNotification(int count) {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        return builder.setSmallIcon(android.R.drawable.ic_menu_search)
                .setContentTitle("扫描完成")
                .setContentText("共 " + count + " 首，已写入曲库")
                .setAutoCancel(true)
                .build();
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT < 26) {
            return;
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID, "曲库扫描", NotificationManager.IMPORTANCE_LOW);
        nm.createNotificationChannel(channel);
    }

    private Notification buildNotification() {
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
            builder.setPriority(Notification.PRIORITY_LOW);
        }
        return builder.setSmallIcon(android.R.drawable.ic_menu_search)
                .setContentTitle("正在扫描曲库")
                .setContentText("退到后台也会继续，完成后写入曲库")
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build();
    }
}
