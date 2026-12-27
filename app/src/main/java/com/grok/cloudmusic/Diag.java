/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 诊断日志：写到 files/diag.log，出问题可以导出给开发者排查。
 * 当前文件上限 2MB；超过后把旧文件滚动为 diag.log.1（只保留一份），再重新开始。
 * 这样最多保留 2MB 当前 + 2MB 上一份，避免出问题后关键日志刚好被整份清空。
 */
public class Diag {
    private static final Object LOCK = new Object();
    /** 单个文件上限；超限滚动保留上一份，总占用最多约 4MB */
    private static final long MAX_BYTES = 2L * 1024L * 1024L;
    private static volatile boolean crashHandlerInstalled;

    /**
     * 详细日志：扫描每页、列表刷新耗时这类“逐步”记录。
     * 默认开（出问题时才有据可查），觉得刷屏可以在设置里关掉。
     */
    public static boolean verbose(Context context) {
        return context != null
                && context.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("diagVerbose", BuildConfig.DEBUG);
    }

    public static void log(Context context, String message) {
        if (context == null) {
            return;
        }
        // 发布包默认不落盘诊断日志（包含歌名/主机等使用痕迹）；用户可在设置里显式开启，debug 构建保持默认开启。
        if (!context.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("diag", BuildConfig.DEBUG)) {
            return;
        }
        try {
            // 线程标记：M=主线程 B=后台，扫卡顿时一眼能看出这条是谁打的
            String thread = android.os.Looper.myLooper() == android.os.Looper.getMainLooper() ? "M" : "B";
            String line = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date())
                    + " " + thread + "  " + message + "\n";
            synchronized (LOCK) {
                appendLocked(context, line);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 应用启动时安装未捕获异常处理器：闪退也会把堆栈写进 diag.log，方便用户发回来排查。 */
    public static void installCrashHandler(Context context) {
        if (crashHandlerInstalled || context == null) {
            return;
        }
        crashHandlerInstalled = true;
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler(new Thread.UncaughtExceptionHandler() {
            @Override
            public void uncaughtException(Thread thread, Throwable error) {
                try {
        if (app.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean("diag", BuildConfig.DEBUG)) {
                        StringWriter writer = new StringWriter();
                        if (error != null) {
                            error.printStackTrace(new PrintWriter(writer));
                        }
                        String stamp = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(new Date());
                        String text = stamp + " M  crash thread=" + thread.getName() + "\n"
                                + writer + "\n";
                        synchronized (LOCK) {
                            appendLocked(app, text);
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (previous != null) {
                    previous.uncaughtException(thread, error);
                }
            }
        });
    }

    private static void appendLocked(Context context, String text) throws Exception {
        File file = new File(context.getFilesDir(), "diag.log");
        if (file.length() > MAX_BYTES) {
            File backup = new File(context.getFilesDir(), "diag.log.1");
            if (backup.exists()) {
                backup.delete();
            }
            file.renameTo(backup);
        }
        FileOutputStream out = new FileOutputStream(file, true);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }
}
