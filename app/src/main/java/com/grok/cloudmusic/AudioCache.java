/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 本地音频存储，分成两块：
 *  - 歌曲缓存（files/audio）：播放时后台自动缓存，容量上限默认 150MB（用户可在设置里自定义），
 *    超出按最近使用时间滚动淘汰最旧的；
 *  - 下载缓存（files/download）：用户自己点「下载」保存的，单独存放，不会自动清理。
 */
public class AudioCache {

    public static final int DEFAULT_LIMIT_MB = 150;
    public static final int MIN_LIMIT_MB = 10;
    public static final int MAX_LIMIT_MB = 4096;
    private static final String PREF = "ui";
    private static final String KEY_LIMIT_MB = "cacheLimitMb";
    private static final AtomicBoolean busy = new AtomicBoolean(false);
    /** 滚动缓存清空时递增；旧 worker 每轮读取/重试前检查，已取消任务不能把刚删文件写回来。 */
    private static final java.util.concurrent.atomic.AtomicLong AUTO_EPOCH = new java.util.concurrent.atomic.AtomicLong();
    private static volatile HttpURLConnection ACTIVE_AUTO_CONN;
    private static final List<String> pending = new ArrayList<>();
    private static final Object TRIM_LOCK = new Object();

    public interface DownloadCallback {
        void onDone(boolean ok);
    }

    /** 用户在设置里填写的歌曲缓存上限（MB）；没设置过默认 150MB。 */
    public static int limitMb(Context context) {
        int mb = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .getInt(KEY_LIMIT_MB, DEFAULT_LIMIT_MB);
        if (mb < MIN_LIMIT_MB) {
            mb = MIN_LIMIT_MB;
        }
        if (mb > MAX_LIMIT_MB) {
            mb = MAX_LIMIT_MB;
        }
        return mb;
    }

    public static void setLimitMb(Context context, int mb) {
        if (mb < MIN_LIMIT_MB) {
            mb = MIN_LIMIT_MB;
        }
        if (mb > MAX_LIMIT_MB) {
            mb = MAX_LIMIT_MB;
        }
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putInt(KEY_LIMIT_MB, mb).apply();
    }

    /** 歌曲缓存目录（自动缓存，滚动淘汰） */
    public static File dir(Context context) {
        File dir = new File(context.getFilesDir(), "audio");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** 下载缓存目录（手动下载，不参与滚动淘汰） */
    public static File downloadDir(Context context) {
        File dir = new File(context.getFilesDir(), "download");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File file(Context context, Song song) {
        if (song == null) {
            return null;
        }
        return new File(dir(context), keyOf(song) + ".audio");
    }

    public static File downloadFile(Context context, Song song) {
        if (song == null) {
            return null;
        }
        return new File(downloadDir(context), keyOf(song) + ".audio");
    }

    /** 手动下载的未完成文件（断点续传用） */
    public static File downloadPartFile(Context context, Song song) {
        File target = downloadFile(context, song);
        if (target == null) {
            return null;
        }
        return new File(target.getParentFile(), target.getName() + ".part");
    }

    private static String keyOf(Song song) {
        String key = song.id != null && song.id.length() > 0 ? song.id : song.name;
        return safe(key);
    }

    /** 是否在「歌曲缓存」里 */
    public static boolean has(Context context, Song song) {
        File file = file(context, song);
        return file != null && file.exists() && file.length() > 0;
    }

    /** 是否在「下载缓存」里 */
    public static boolean hasDownloaded(Context context, Song song) {
        File file = downloadFile(context, song);
        return file != null && file.exists() && file.length() > 0;
    }

    /**
     * 已从云盘手动下载完成的歌曲：读设备级索引 files/local/downloads.json，
     * 不再依赖 library.json（切换账号/退出后依然可列出）。旧版下载在首次读取时自动迁入索引。
     */
    public static List<Song> downloadedSongs(Context context) {
        if (context == null) {
            return new ArrayList<>();
        }
        return DeviceStore.downloads(context.getApplicationContext());
    }

    /** 能直接播放的本地文件：优先手动下载的，其次自动缓存的 */
    public static File localFile(Context context, Song song) {
        File imported = DeviceStore.localAudioFile(context, song);
        if (imported != null && imported.exists() && imported.length() > 0) {
            return imported;
        }
        File downloaded = downloadFile(context, song);
        if (downloaded != null && downloaded.exists() && downloaded.length() > 0) {
            return downloaded;
        }
        File cached = file(context, song);
        if (cached != null && cached.exists() && cached.length() > 0) {
            return cached;
        }
        return null;
    }

    /**
     * 删除这首歌在本机的所有音频文件（手动下载 + 自动缓存 + 未完成的 .part），
     * 曲库记录和收藏都保留。
     */
    public static boolean clearLocal(Context context, Song song) {
        if (context == null || song == null) {
            return false;
        }
        Context app = context.getApplicationContext();
        boolean removed = false;
        boolean removedDownload = false;
        File[] targets = {downloadFile(app, song), file(app, song)};
        for (int ti = 0; ti < targets.length; ti++) {
            File f = targets[ti];
            if (f == null) {
                continue;
            }
            if (f.exists() && f.delete()) {
                removed = true;
                if (ti == 0) removedDownload = true;
            }
            File part = new File(f.getParentFile(), f.getName() + ".part");
            if (part.exists() && part.delete()) {
                removed = true;
            }
        }
        if (removedDownload && song != null && song.id != null) {
            DeviceStore.removeDownload(app, song.id);
        }
        if (removed) {
            Diag.log(app, "audio local delete " + keyOf(song));
        }
        return removed;
    }

    /** 播放本地文件时刷新“最近使用时间”，让 LRU 淘汰更贴近实际使用 */
    public static void touch(Context context, Song song) {
        try {
            File file = localFile(context, song);
            if (file != null) {
                file.setLastModified(System.currentTimeMillis());
            }
        } catch (Exception ignored) {
        }
    }

    /** 后台下载整首到「歌曲缓存」；超过设置的上限（默认 150MB）时淘汰最旧的。 */
    public static void download(Context context, Song song, String url) {
        enqueue(context, song, url, false, null);
    }

    public static void download(Context context, Song song, String url, DownloadCallback callback) {
        enqueue(context, song, url, false, callback);
    }

    /** 取消所有自动滚动缓存任务（手动下载走 Downloads 自己的取消）。 */
    public static void cancelAutomatic() {
        AUTO_EPOCH.incrementAndGet();
        HttpURLConnection c = ACTIVE_AUTO_CONN;
        if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
    }

    // 9.19.42：手动下载统一只走 Downloads.start（files/download 单写者）。移除了旧的 AudioCache.saveDownload 入口，
    // 避免同一目标 .audio 被 Downloads 与 AudioCache 两套 worker 同时写；AudioCache 仅负责 files/audio 滚动缓存（busy 串行）。

    private static void enqueue(Context context, Song song, String url, boolean permanent,
                                DownloadCallback callback) {
        if (context == null || song == null || url == null || url.length() == 0) {
            if (callback != null) {
                callback.onDone(false);
            }
            return;
        }
        final Context app = context.getApplicationContext();
        final File target = permanent ? downloadFile(app, song) : file(app, song);
        if (target == null || target.exists()) {
            if (callback != null) {
                callback.onDone(target != null && target.exists());
            }
            return;
        }
        final String key = (permanent ? "D:" : "C:") + target.getName();
        synchronized (pending) {
            if (pending.contains(key)) {
                if (callback != null) {
                    callback.onDone(false);
                }
                return;
            }
            pending.add(key);
        }
        Diag.log(app, (permanent ? "audio download " : "audio cache download ") + target.getName());
        final long epoch = permanent ? -1L : AUTO_EPOCH.get();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    while (!busy.compareAndSet(false, true)) {
                        Thread.sleep(200);
                    }
                    if (!permanent && epoch != AUTO_EPOCH.get()) return;
                    if (isLocalPath(url)) {
                        copyLocal(app, target, url, permanent);
                    } else {
                    downloadNow(app, target, url, permanent, song.size, epoch);
                    }
                } catch (Throwable ignored) {
                } finally {
                    busy.set(false);
                    synchronized (pending) {
                        pending.remove(key);
                    }
                    if (callback != null) {
                        try {
                            callback.onDone(target.exists() && target.length() > 0);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }).start();
    }

    private static boolean isLocalPath(String url) {
        return url.startsWith("/") || url.startsWith("file://");
    }

    private static void copyLocal(Context context, File target, String src, boolean permanent) {
        File source = src.startsWith("file://") ? new File(src.substring(7)) : new File(src);
        File part = new File(target.getParentFile(), target.getName() + ".part");
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            if (!source.exists() || source.getAbsolutePath().equals(target.getAbsolutePath())) {
                if (source.getAbsolutePath().equals(target.getAbsolutePath())) {
                    target.setLastModified(System.currentTimeMillis());
                }
                return;
            }
            in = new FileInputStream(source);
            out = new FileOutputStream(part);
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                out.write(buffer, 0, n);
            }
            out.flush();
            try { out.getFD().sync(); } catch (Throwable ignoredSync) { }
            out.close();
            out = null;
            in.close();
            in = null;
            if (part.length() > 0) {
                if (target.exists()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                }
                if (!part.renameTo(target)) {
                    Diag.log(context, "audio copy rename fail " + target.getName());
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    return;
                }
                target.setLastModified(System.currentTimeMillis());
                Diag.log(context, (permanent ? "audio download ok " : "audio cache ok ")
                        + target.getName() + " " + (target.length() / 1024) + "KB(copy)");
                if (!permanent) {
                    trim(context);
                }
            }
        } catch (Throwable ignored) {
            Diag.log(context, "audio download fail " + target.getName() + " " + ignored);
            if (part.exists()) {
                part.delete();
            }
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Exception ignored) {
            }
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static long parseRangeStart(String header) {
        if (header == null) return -1L;
        try {
            String h = header.trim().toLowerCase(java.util.Locale.US);
            if (!h.startsWith("bytes")) return -1L;
            String rest = h.substring(5).trim();
            int dash = rest.indexOf('-');
            int slash = rest.indexOf('/');
            if (dash <= 0 || (slash >= 0 && slash < dash)) return -1L;
            return Long.parseLong(rest.substring(0, dash).trim());
        } catch (Throwable t) {
            return -1L;
        }
    }

    private static String readValidator(File f) {
        if (f == null || !f.isFile() || f.length() <= 0 || f.length() > 2048) return "";
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            return new String(b, 0, off, java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (Throwable t) {
            return "";
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
        }
    }

    private static void writeValidator(File f, String v) {
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f, false);
            out.write(v.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            try { if (out != null) out.close(); } catch (Throwable ignored) { }
        }
    }

    private static void downloadNow(Context context, File target, String url, boolean permanent,
                                    long expectedSize, long epoch) {
        File part = new File(target.getParentFile(), target.getName() + ".part");
        boolean done = false;
        // 滚动缓存预加载遇到 CDN 中途断流（unexpected end of stream）时，靠 Range 续传；
        // 3 次容易在最后几 MB 放弃，给 6 次机会把下一首整首缓存补完。
        for (int attempt = 1; attempt <= 6 && !done; attempt++) {
            if (!permanent && epoch != AUTO_EPOCH.get()) return;
            HttpURLConnection conn = null;
            InputStream in = null;
            FileOutputStream out = null;
            try {
                long existing = part.exists() ? part.length() : 0;
                File validatorFile = new File(part.getParentFile(), part.getName() + ".validator");
                String savedValidator = existing > 0 ? readValidator(validatorFile) : "";
                if (existing > 0 && savedValidator.length() == 0) {
                    // 无版本凭据的旧残片不可安全续传：丢弃从头下载。
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    existing = 0;
                }
                conn = (HttpURLConnection) new URL(url).openConnection();
                if (!permanent) ACTIVE_AUTO_CONN = conn;
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", PlayerService.DESKTOP_UA);
                conn.setRequestProperty("Referer", "https://cloud.189.cn/");
                if (existing > 0) {
                    conn.setRequestProperty("Range", "bytes=" + existing + "-");
                }
                int code = conn.getResponseCode();
                String remoteValidator = conn.getHeaderField("ETag");
                if (remoteValidator == null || remoteValidator.trim().length() == 0) {
                    remoteValidator = conn.getHeaderField("Last-Modified");
                }
                remoteValidator = remoteValidator == null ? "" : remoteValidator.trim();
                if ((code == 200 || code == 206) && existing > 0
                        && (remoteValidator.length() == 0 || !remoteValidator.equals(savedValidator))) {
                    Diag.log(context, "audio download validator changed -> restart " + target.getName());
                    //noinspection ResultOfMethodCallIgnored
                    part.delete();
                    //noinspection ResultOfMethodCallIgnored
                    validatorFile.delete();
                    Thread.sleep(200);
                    continue;
                }
                if (code == 206 && existing > 0) {
                    // 9.19.25：断点续传必须确认 Content-Range 起点就是已有 .part 长度，错位分片绝不能拼进来。
                    String cr = conn.getHeaderField("Content-Range");
                    long rangeStart = parseRangeStart(cr);
                    if (rangeStart < 0 || rangeStart != existing) {
                        Diag.log(context, "audio download range mismatch want=" + existing + " got=" + rangeStart);
                        if (part.exists()) part.delete();
                        Thread.sleep(500);
                        continue;
                    }
                } else if (code == 200) {
                    existing = 0; // 服务器不支持 Range 或从头开始，覆盖旧 .part
                    if (remoteValidator.length() > 0) writeValidator(validatorFile, remoteValidator);
                } else {
                    Diag.log(context, "audio download http " + code + " attempt=" + attempt
                            + " " + target.getName());
                    if (code == 416) {
                        // 本地残片已到/超过远端长度：丢弃后从头重取，不能把残片当完整文件。
                        if (part.exists()) part.delete();
                        //noinspection ResultOfMethodCallIgnored
                        validatorFile.delete();
                        continue;
                    }
                    if (code >= 400 && code < 500) {
                        break; // 401/403 这类过期/无权限，重试没有意义
                    }
                    Thread.sleep(1000);
                    continue;
                }
                String type = conn.getContentType();
                if (type != null && type.toLowerCase(java.util.Locale.US).contains("text/html")) {
                    Diag.log(context, "audio download html response " + target.getName());
                    break;
                }
                long expectedBody = conn.getContentLengthLong();
                in = conn.getInputStream();
                out = new FileOutputStream(part, existing > 0);
                byte[] buffer = new byte[64 * 1024];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    if (!permanent && epoch != AUTO_EPOCH.get()) {
                        throw new java.io.InterruptedIOException("audio cache cancelled");
                    }
                    out.write(buffer, 0, n);
                }
                out.flush();
                out.close();
                out = null;
                in.close();
                in = null;
                long got = part.length();
                if (expectedBody > 0 && got != existing + expectedBody) {
                    // 连接被中途掐断但没抛异常：保留 .part 续传，不能把半截文件当完整
                    Diag.log(context, "audio download short " + target.getName()
                            + " " + got + "/" + (existing + expectedBody));
                    Thread.sleep(1000);
                    continue;
                }
                if (expectedSize > 0 && got != expectedSize) {
                    // 下载结果与曲库记录大小明显不符（错误页/换了文件）：不能当作成功缓存
                        Diag.log(context, "audio download size mismatch " + target.getName()
                                + " got=" + got + " expected=" + expectedSize);
                        part.delete();
                        //noinspection ResultOfMethodCallIgnored
                        validatorFile.delete();
                        break;
                }
                if (got > 0) {
                    if (target.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        target.delete();
                    }
                    if (!part.renameTo(target)) {
                        Diag.log(context, "audio download rename fail " + target.getName());
                        // 保留 .part 不冒充已完成；下一次重新取链时可从头覆盖。
                        break;
                    }
                    //noinspection ResultOfMethodCallIgnored
                    validatorFile.delete();
                    target.setLastModified(System.currentTimeMillis());
                    Diag.log(context, (permanent ? "audio download ok " : "audio cache ok ")
                            + target.getName() + " " + (target.length() / 1024) + "KB attempt=" + attempt);
                    if (!permanent) {
                        trim(context);
                    }
                    done = true;
                }
            } catch (Throwable t) {
                if (!permanent && epoch != AUTO_EPOCH.get()) {
                    try { part.delete(); } catch (Throwable ignored) {}
                    Diag.log(context, "audio cache cancelled " + target.getName());
                    return;
                }
                Diag.log(context, "audio download retry " + attempt + " " + target.getName() + " " + t);
                // 保留 .part，下次用 Range 续传
            } finally {
                try {
                    if (out != null) {
                        out.close();
                    }
                } catch (Exception ignored) {
                }
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (Exception ignored) {
                }
                if (conn != null) {
                    if (ACTIVE_AUTO_CONN == conn) ACTIVE_AUTO_CONN = null;
                    conn.disconnect();
                }
            }
            if (!done) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException ignored) {
                    break;
                }
            }
        }
        if (!done) {
            Diag.log(context, "audio download gave up " + target.getName() + " part=" + part.length());
        }
    }

    /**
     * 歌曲缓存超过用户设置的上限（默认 150MB）时按最近修改/使用时间淘汰最旧的。
     * 统计口径 = files/audio 下真实占用的全部文件（含正在播放的音频与 .part 残片）；
     * 只有“正在播放的音频”与“仍在下载中的 .part”不可删（下载缓存 files/download 不在此目录，不参与）。
     */
    public static void trim(Context context) {
        synchronized (TRIM_LOCK) {
            trimLocked(context);
        }
    }

    private static void trimLocked(Context context) {
        final long limit = limitMb(context) * 1024L * 1024L;
        // 正在播放的缓存不能被淘汰：旧 MediaPlayer 可能还持有该文件，seek/重开时需要它
        String keepName = null;
        String playingId = PlayerService.currentSongId();
        if (playingId != null && playingId.length() > 0) {
            keepName = safe(playingId) + ".audio";
        }
        File[] files = dir(context).listFiles();
        if (files == null || files.length == 0) {
            return;
        }
        long total = 0;
        long now = System.currentTimeMillis();
        for (File file : files) {
            String name = file.getName();
            if (name.endsWith(".part") && !partInFlight(name)
                    && now - file.lastModified() > 24L * 60L * 60L * 1000L) {
                // 超过 24 小时的未完成下载直接清掉，避免 .part 越积越多
                file.delete();
                continue;
            }
            // 修复：以前把正在播放的音频与 .part 完全排除在 total 之外，
            // 导致设置写着“上限 150MB”，实际目录能到 205MB（当前播放 + 残片）。
            // 现在真实占用都算进总量，超了就按时间淘汰其它文件。
            total += file.length();
        }
        if (total <= limit) {
            return;
        }
        final long before = total;
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        for (File file : files) {
            if (total <= limit) {
                break;
            }
            String name = file.getName();
            if (keepName != null && keepName.equals(name)) {
                continue;
            }
            if (name.endsWith(".part") && partInFlight(name)) {
                // 正在下载的残片不能删，稍后下一轮 trim 再接续判断
                continue;
            }
            long len = file.length();
            if (file.delete()) {
                total -= len;
            }
        }
        if (total < before) {
            Diag.log(context, "audio trim " + (before / 1024 / 1024) + "MB -> "
                    + (total / 1024 / 1024) + "MB limit=" + limitMb(context) + "MB");
        }
    }

    /** 这个 .part 是否对应一个仍在队列里/正在写的下载（避免误删进行中的预取残片）。 */
    private static boolean partInFlight(String partName) {
        if (partName == null || !partName.endsWith(".part")) {
            return false;
        }
        String base = partName.substring(0, partName.length() - 5);
        synchronized (pending) {
            return pending.contains("C:" + base) || pending.contains("D:" + base);
        }
    }

    private static String safe(String value) {
        if (value == null) {
            return "unknown";
        }
        return value.replaceAll("[^0-9A-Za-z\\u4e00-\\u9fa5_-]", "_");
    }
}
