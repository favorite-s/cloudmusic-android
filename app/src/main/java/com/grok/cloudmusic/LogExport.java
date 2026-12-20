/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 诊断日志导出 / 分享。
 *
 * <p>Android 10+ 用 MediaStore 保存到公共 Download/云盘音乐日志/（不需要存储权限）；
 * Android 9 及以下保存到应用专属外部目录，再用 FileProvider 分享。
 * 内容 = 设备/版本信息头 + 上一份滚动日志（diag.log.1，如有）+ 当前 diag.log。
 */
public final class LogExport {

    public static final class Result {
        public boolean ok;
        public String path;
        public String fileName;
        public Uri uri;
        public long bytes;
        public String error;
    }

    private LogExport() {
    }

    public static Result export(Context context) {
        Result result = new Result();
        try {
            Context app = context.getApplicationContext();
            byte[] data = buildContent(app);
            String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
            String fileName = "cloudmusic-diag-" + stamp + ".log";
            result.fileName = fileName;
            result.bytes = data.length;

            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    saveToMediaStore(app, fileName, data, result);
                } catch (Throwable mediaError) {
                    // 个别 ROM 的 MediaStore 写入失败时，退回应用专属外部目录
                    Diag.log(app, "log export mediastore fail " + mediaError);
                    saveToExternalFiles(app, fileName, data, result);
                }
            } else {
                saveToExternalFiles(app, fileName, data, result);
            }
            result.ok = true;
        } catch (Throwable t) {
            result.ok = false;
            result.error = t.getClass().getSimpleName() + ": " + t.getMessage();
        }
        return result;
    }

    private static void saveToMediaStore(Context context, String fileName, byte[] data, Result result)
            throws Exception {
        ContentResolver resolver = context.getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
        // 用 octet-stream 避免部分 ROM 给 .log 自动追加 .txt；同时仍保留 .log 文件名
        values.put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream");
        values.put(MediaStore.Downloads.RELATIVE_PATH,
        Environment.DIRECTORY_DOWNLOADS + "/云盘音乐日志");
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) {
            throw new IOException("MediaStore insert returned null");
        }
        OutputStream out = null;
        try {
            out = resolver.openOutputStream(uri);
            if (out == null) {
                throw new IOException("MediaStore openOutputStream returned null");
            }
            out.write(data);
            out.flush();
        } catch (Exception writeError) {
            // 写入失败不要留下 IS_PENDING=1 的孤儿条目；外层会回退到应用专属目录
            try {
                resolver.delete(uri, null, null);
            } catch (Throwable ignored) {
            }
            throw writeError;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
        ContentValues done = new ContentValues();
        done.put(MediaStore.Downloads.IS_PENDING, 0);
        resolver.update(uri, done, null, null);
        // 有些 ROM 会改写实际文件名；以 MediaStore 查到的为准，保证弹窗路径和真实文件一致
        String actualName = fileName;
        Cursor cursor = null;
        try {
            cursor = resolver.query(uri,
                    new String[]{MediaStore.Downloads.DISPLAY_NAME}, null, null, null);
            if (cursor != null && cursor.moveToFirst()) {
                String name = cursor.getString(0);
                if (name != null && name.length() > 0) {
                    actualName = name;
                }
            }
        } finally {
            if (cursor != null) {
                try {
                    cursor.close();
                } catch (Exception ignored) {
                }
            }
        }
        result.fileName = actualName;
        result.uri = uri;
        result.path = "手机存储/Download/云盘音乐日志/" + actualName;
    }

    private static void saveToExternalFiles(Context context, String fileName, byte[] data, Result result)
            throws Exception {
        File base = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (base == null) {
            throw new IOException("external files dir unavailable");
        }
        File dir = new File(base, "云盘音乐日志");
        if (!dir.exists() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir);
        }
        File file = new File(dir, fileName);
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(data);
            out.flush();
        } finally {
            out.close();
        }
        result.path = file.getAbsolutePath();
        try {
            result.uri = FileProvider.getUriForFile(context,
                    context.getPackageName() + ".fileprovider", file);
        } catch (Throwable ignored) {
            // 文件仍已保存；分享按钮会提示不可分享
        }
    }

    private static byte[] buildContent(Context context) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        File current = new File(context.getFilesDir(), "diag.log");
        File previous = new File(context.getFilesDir(), "diag.log.1");
        out.write(header(context, current, previous).getBytes("UTF-8"));
        if (previous.exists() && previous.length() > 0) {
            out.write("\n----- 上一份滚动日志（diag.log.1）-----\n".getBytes("UTF-8"));
            copyFile(previous, out);
        }
        if (current.exists() && current.length() > 0) {
            out.write("\n----- 当前日志（diag.log）-----\n".getBytes("UTF-8"));
            copyFile(current, out);
        } else {
            out.write("(diag.log 为空)\n".getBytes("UTF-8"));
        }
        return out.toByteArray();
    }

    private static String header(Context context, File current, File previous) {
        String version = "未知";
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            version = info.versionName + " (" + info.versionCode + ")";
        } catch (Throwable ignored) {
        }
        String engine = ExoEngine.enabled(context) ? "ExoPlayer（试用）" : "MediaPlayer";
        boolean preload = context.getSharedPreferences("ui", Context.MODE_PRIVATE)
                .getBoolean("preload", true);
        return "===== 云盘音乐诊断日志 =====\n"
                + "导出时间：" + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()) + "\n"
                + "应用版本：" + version + "\n"
                + "包名：" + context.getPackageName() + "\n"
                + "设备：" + Build.MANUFACTURER + " " + Build.MODEL + "\n"
                + "Android：" + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")\n"
                + "系统版本：" + Build.DISPLAY + "\n"
                + "播放引擎：" + engine + "\n"
                + "预加载：" + (preload ? "开" : "关") + "\n"
                + "详细日志：" + (Diag.verbose(context) ? "开" : "关") + "\n"
                + "日志文件：diag.log " + (current.exists() ? current.length() : 0) + " 字节"
                + (previous.exists() && previous.length() > 0
                ? "；diag.log.1 " + previous.length() + " 字节" : "") + "\n"
                + "==============================\n";
    }

    private static void copyFile(File file, OutputStream out) throws IOException {
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            out.write('\n');
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public static void share(Context context, Result result) {
        if (result == null || !result.ok || result.uri == null) {
            Toast.makeText(context, "日志文件不可分享，请到保存位置手动发送", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_STREAM, result.uri);
        send.putExtra(Intent.EXTRA_SUBJECT, "云盘音乐诊断日志");
            send.putExtra(Intent.EXTRA_TEXT,
                "云盘音乐诊断日志：" + result.fileName + "\n保存位置：" + result.path);
            send.setClipData(ClipData.newUri(context.getContentResolver(), "diag", result.uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            Intent chooser = Intent.createChooser(send, "发送诊断日志到微信 / QQ / 邮箱");
            if (!(context instanceof Activity)) {
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            }
            context.startActivity(chooser);
        } catch (Throwable t) {
            Toast.makeText(context, "没有可用的分享应用，请到保存位置手动发送", Toast.LENGTH_LONG).show();
        }
    }
}
