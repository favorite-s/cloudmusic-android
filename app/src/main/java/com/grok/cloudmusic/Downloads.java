/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 手动下载管理器（files/download）。
 *
 * 每首歌一个独立任务：
 *  - 下载中的数据持续写到 xxx.audio.part；
 *  - 暂停/网络中断/进程被杀后 .part 保留，再次开始时用 HTTP Range 从 .part 继续；
 *  - 403/401 这类链接过期会自动通过 CloudUrlResolver 重新取链后续传；
 *  - 支持多首同时下载，列表里每首歌各自显示进度条和暂停/继续按钮。
 */
public final class Downloads {

    public static final int STATE_NONE = 0;
    public static final int STATE_DOWNLOADING = 1;
    public static final int STATE_PAUSED = 2;
    public static final int STATE_FAILED = 3;

    public static final class Info {
        public final int state;
        public final long bytes;
        public final long total;
        public final String error;

        Info(int state, long bytes, long total, String error) {
            this.state = state;
            this.bytes = bytes;
            this.total = total;
            this.error = error;
        }
    }

    public interface Listener {
        /**
         * 后台线程回调；UI 层需要自己 post 到主线程。
         * finished=false 表示进度更新，finished=true 表示下载结束（ok 区分成功/失败）。
         */
        void onDownloadChanged(Song song, boolean finished, boolean ok);
    }

    private static final class Job {
        final Context app;
        final Song song;
        final String key;
        final File target;
        final File part;
        volatile int state = STATE_NONE;
        volatile long bytes;
        volatile long total;
        volatile String error;
        volatile String url;
        volatile boolean wantRun;
        volatile boolean removed;
        volatile int generation;
        Thread worker;
        HttpURLConnection connection;

        Job(Context app, Song song, String key) {
            this.app = app;
            this.song = song;
            this.key = key;
            this.target = AudioCache.downloadFile(app, song);
            this.part = AudioCache.downloadPartFile(app, song);
            this.total = song.size;
        }
    }

    private static final Object JOBS_LOCK = new Object();
    private static final Map<String, Job> JOBS = new HashMap<String, Job>();
    private static final CopyOnWriteArrayList<Listener> LISTENERS = new CopyOnWriteArrayList<Listener>();

    private Downloads() {
    }

    public static void addListener(Listener listener) {
        if (listener == null) {
            return;
        }
        if (!LISTENERS.contains(listener)) {
            LISTENERS.add(listener);
        }
    }

    public static void removeListener(Listener listener) {
        if (listener != null) {
            LISTENERS.remove(listener);
        }
    }

    private static String keyOf(Song song) {
        if (song == null) {
            return "";
        }
        String key = song.id != null && song.id.length() > 0 ? song.id : song.name;
        return key == null ? "" : key;
    }

    public static Info info(Song song) {
        if (song == null) {
            return new Info(STATE_NONE, 0L, 0L, null);
        }
        Job job;
        synchronized (JOBS_LOCK) {
            job = JOBS.get(keyOf(song));
        }
        if (job == null) {
            return new Info(STATE_NONE, 0L, song.size, null);
        }
        synchronized (job) {
            long total = job.total > 0 ? job.total : song.size;
            if (job.state == STATE_FAILED) {
                return new Info(job.state, job.bytes, total, job.error);
            }
            return new Info(job.state, job.bytes, total, null);
        }
    }

    /**
     * 开始或继续下载。url 可以为空；空着时后台会用 CloudUrlResolver 取链。
     * 如果已经下载完成，直接返回。
     */
    public static void start(Context context, Song song, String url) {
        if (context == null || song == null) {
            return;
        }
        Context app = context.getApplicationContext();
        String key = keyOf(song);
        if (key.length() == 0) {
            return;
        }
        if (AudioCache.hasDownloaded(app, song)) {
            return;
        }
        Job loaded;
        synchronized (JOBS_LOCK) {
            loaded = JOBS.get(key);
            if (loaded == null) {
                loaded = new Job(app, song, key);
                JOBS.put(key, loaded);
            }
        }
        final Job job = loaded;
        boolean launch = false;
        boolean notify = false;
        synchronized (job) {
            if (job.removed) {
                return;
            }
            if (job.state == STATE_DOWNLOADING && job.wantRun) {
                return;
            }
            if (url != null && url.length() > 0) {
                job.url = url;
            }
            job.error = null;
            job.bytes = job.part != null && job.part.exists() ? job.part.length() : 0L;
            if (job.total <= 0) {
                job.total = song.size;
            }
            job.state = STATE_DOWNLOADING;
            job.wantRun = true;
            job.generation++;
            if (job.worker == null || !job.worker.isAlive()) {
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        runJob(job);
                    }
                }, "download-" + key);
                job.worker = t;
                launch = true;
            } else {
                job.notifyAll();
            }
            notify = true;
        }
        if (launch) {
            job.worker.start();
        }
        if (notify) {
            notifyListeners(job.song, false, false);
        }
    }

    public static void pause(Song song) {
        if (song == null) {
            return;
        }
        Job job;
        synchronized (JOBS_LOCK) {
            job = JOBS.get(keyOf(song));
        }
        if (job == null) {
            return;
        }
        HttpURLConnection conn;
        synchronized (job) {
            if (job.state != STATE_DOWNLOADING || !job.wantRun) {
                return;
            }
            job.wantRun = false;
            job.state = STATE_PAUSED;
            conn = job.connection;
            job.notifyAll();
        }
        disconnectQuietly(conn);
        notifyListeners(job.song, false, false);
    }

    /** 停止任务并删除内存状态（.part 文件由调用方决定是否删除）。 */
    public static void cancel(Song song) {
        if (song == null) {
            return;
        }
        Job job;
        synchronized (JOBS_LOCK) {
            job = JOBS.remove(keyOf(song));
        }
        stopJob(job);
        awaitWorkerExit(job, 2500L);
    }

    public static void cancelAll() {
        List<Job> all;
        synchronized (JOBS_LOCK) {
            if (JOBS.isEmpty()) {
                return;
            }
            all = new ArrayList<Job>(JOBS.values());
            JOBS.clear();
        }
        for (Job job : all) {
            stopJob(job);
        }
        // 先全部断连/标记取消，再分别等旧 worker 退出；避免旧线程在新任务/删除之后继续写 .part 或 rename。
        for (Job job : all) {
            awaitWorkerExit(job, 2500L);
        }
    }

    /** 主线程清空下载队列：只发取消/断连，后台等待旧worker退出后再回调，避免逐个join冻结UI。 */
    public static void cancelAllAsync(final Runnable afterMain) {
        List<Job> all;
        synchronized (JOBS_LOCK) {
            if (JOBS.isEmpty()) {
                if (afterMain != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(afterMain);
                return;
            }
            all = new ArrayList<Job>(JOBS.values());
            JOBS.clear();
        }
        for (Job job : all) stopJob(job);
        final List<Job> snapshot = all;
        new Thread(() -> {
            for (Job job : snapshot) awaitWorkerExit(job, 2500L);
            if (afterMain != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(afterMain);
        }, "download-cancel-wait").start();
    }

    /** 单曲删除/清缓存：主线程只发取消，旧worker退出后再回主线程执行文件清理。 */
    public static void cancelAsync(Song song, final Runnable afterMain) {
        Job job = null;
        if (song != null) {
            synchronized (JOBS_LOCK) {
                job = JOBS.remove(keyOf(song));
            }
            stopJob(job);
        }
        final Job fjob = job;
        if (fjob == null) {
            if (afterMain != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(afterMain);
            return;
        }
        new Thread(() -> {
            awaitWorkerExit(fjob, 2500L);
            if (afterMain != null) new android.os.Handler(android.os.Looper.getMainLooper()).post(afterMain);
        }, "download-cancel-one").start();
    }

    /** 取消/删除时等待旧 worker 真正退出（有上限，断连后通常毫秒级结束；当前线程自身不 join）。 */
    private static void awaitWorkerExit(Job job, long timeoutMs) {
        if (job == null) return;
        Thread worker;
        synchronized (job) { worker = job.worker; }
        if (worker == null || worker == Thread.currentThread()) return;
        try {
            worker.join(Math.max(1L, timeoutMs));
            if (worker.isAlive()) {
                Diag.log(job.app, "download cancel wait timeout key=" + job.key);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static void stopJob(Job job) {
        if (job == null) {
            return;
        }
        job.removed = true;
        HttpURLConnection conn;
        synchronized (job) {
            job.wantRun = false;
            job.state = STATE_NONE;
            conn = job.connection;
            job.notifyAll();
        }
        disconnectQuietly(conn);
    }

    private static void runJob(Job job) {
        while (true) {
            int gen;
            synchronized (job) {
                while (!job.wantRun && !job.removed) {
                    try {
                        job.wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (job.removed) {
                    return;
                }
                gen = job.generation;
            }
            boolean complete = false;
            Throwable failure = null;
            try {
                complete = transfer(job, gen);
            } catch (Throwable t) {
                failure = t;
            }
            boolean exit = false;
            boolean finishOk = false;
            boolean finishFail = false;
            synchronized (job) {
                if (job.removed) {
                    exit = true;
                } else if (complete) {
                    job.state = STATE_NONE;
                    job.wantRun = false;
                    exit = true;
                    finishOk = true;
                } else if (job.generation != gen) {
                    // 暂停后马上又点了继续：旧连接退出，worker 直接开始新一轮
                } else if (!job.wantRun) {
                    job.state = STATE_PAUSED;
                } else {
                    job.state = STATE_FAILED;
                    job.wantRun = false;
                    job.error = failure != null ? String.valueOf(failure) : "下载失败";
                    finishFail = true;
                }
            }
            if (exit && complete) {
                removeJob(job);
            }
            if (finishOk) {
                Diag.log(job.app, "download ok " + job.song.name + " " + job.bytes + "/" + job.total);
                // 设备级下载索引 + 把当前账号已有歌词复制到设备歌词层（独立于 library/账号）
                DeviceStore.addDownload(job.app, job.song);
                DeviceStore.copyLyricsFromAccount(job.app, job.song.id);
                DeviceLyrics.prefetchAsync(job.app, job.song);
                notifyListeners(job.song, true, true);
            } else if (exit) {
                // 已被取消/删除
            } else if (finishFail) {
                Diag.log(job.app, "download fail " + job.song.name + " " + failure);
                notifyListeners(job.song, true, false);
            }
            if (exit) {
                return;
            }
        }
    }

    private static void removeJob(Job job) {
        synchronized (JOBS_LOCK) {
            if (JOBS.get(job.key) == job) {
                JOBS.remove(job.key);
            }
        }
    }

    private static boolean transfer(Job job, int gen) throws Exception {
        int retries = 0;
        int refreshes = 0;
        while (true) {
            if (stopRequested(job, gen)) {
                return false;
            }
            if (job.total <= 0) {
                job.total = job.song.size;
            }
            if (!ensureUrl(job, gen)) {
                return false;
            }
            File part = job.part;
            File target = job.target;
            if (part == null || target == null) {
                throw new IOException("无法建立下载文件");
            }
            long existing = part.exists() ? part.length() : 0L;
            job.bytes = existing;
            File validatorFile = new File(part.getParentFile(), part.getName() + ".validator");
            String savedValidator = existing > 0 ? readValidator(validatorFile) : "";
            if (existing > 0 && savedValidator.length() == 0) {
                // 9.19.30：旧版本留下的分片没有 ETag/Last-Modified 绑定，无法确认同一版本，丢弃重下而不是冒险拼接。
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                existing = 0L;
                job.bytes = 0L;
            }
            if (job.total > 0 && existing >= job.total) {
                return finishFile(job);
            }
            HttpURLConnection conn = null;
            InputStream in = null;
            FileOutputStream out = null;
            try {
                conn = openConnection(job, existing);
                synchronized (job) {
                    if (stopRequested(job, gen)) {
                        return false;
                    }
                    job.connection = conn;
                }
                int code = conn.getResponseCode();
                if (stopRequested(job, gen)) {
                    return false;
                }
                if (code == 401 || code == 403 || code == 410) {
                    if (refreshes++ < 6) {
                        job.url = null;
                        Diag.log(job.app, "download link expired " + job.song.name + " http=" + code);
                        continue;
                    }
                    throw new IOException("HTTP " + code);
                }
                if (code == 416) {
                    if (job.total > 0 && existing >= job.total) {
                        return finishFile(job);
                    }
                    throw new IOException("HTTP 416");
                }
                if (code != 200 && code != 206) {
                    throw new IOException("HTTP " + code);
                }
                String type = conn.getContentType();
                if (type != null && type.toLowerCase(java.util.Locale.US).contains("text/html")) {
                    // 直链过期时 302 可能落到登录页/错误页：绝不能把 HTML 当音频保存成功
                    throw new IOException("下载返回 HTML 页面");
                }
                if (code == 200 && job.total > 0 && conn.getContentLengthLong() > 0
                        && Math.abs(conn.getContentLengthLong() - job.total) > 1024) {
                    // 200 的 body 长度与曲库记录的大小明显不符（错误页/别的文件）：不能覆盖已知总长
                    throw new IOException("下载大小不符 body=" + conn.getContentLengthLong()
                            + " expected=" + job.total);
                }
                long responseStart;
                if (code == 200) {
                    if (existing > 0) {
                        Diag.log(job.app, "download range ignored " + job.song.name);
                        job.bytes = 0L;
                    }
                    responseStart = 0L;
                } else {
                    responseStart = existing;
                }
                String contentRange = conn.getHeaderField("Content-Range");
                String remoteValidator = conn.getHeaderField("ETag");
                if (remoteValidator == null || remoteValidator.trim().length() == 0) {
                    remoteValidator = conn.getHeaderField("Last-Modified");
                }
                remoteValidator = remoteValidator == null ? "" : remoteValidator.trim();
                if (existing > 0) {
                    if (remoteValidator.length() == 0 || !remoteValidator.equals(savedValidator)) {
                        Diag.log(job.app, "download validator changed -> restart " + job.song.name);
                        //noinspection ResultOfMethodCallIgnored
                        part.delete();
                        //noinspection ResultOfMethodCallIgnored
                        validatorFile.delete();
                        job.bytes = 0L;
                        continue;
                    }
                } else if (remoteValidator.length() > 0) {
                    writeValidator(validatorFile, remoteValidator);
                }
                if (code == 206) {
                    long rangeStart = parseContentRangeStart(contentRange);
                    // 9.19.24：断点续传必须确认服务器从我们要的 existing 偏移开始，否则会把错位分片拼成坏文件。
                    if (rangeStart >= 0 && rangeStart != existing) {
                        throw new IOException("续传范围错位 want=" + existing + " got=" + rangeStart);
                    }
                    if (rangeStart < 0 && existing > 0) {
                        throw new IOException("续传响应缺少有效 Content-Range");
                    }
                }
                long rangeTotal = parseContentRangeTotal(contentRange);
                long bodyLength = conn.getContentLengthLong();
                long total = rangeTotal > 0 ? rangeTotal
                        : (bodyLength > 0 ? responseStart + bodyLength : job.total);
                if (total > 0) {
                    job.total = total;
                }
                in = conn.getInputStream();
                out = new FileOutputStream(part, responseStart > 0);
                long written = responseStart;
                long lastNotify = 0L;
                byte[] buffer = new byte[32 * 1024];
                while (true) {
                    if (stopRequested(job, gen)) {
                        break;
                    }
                    int n = in.read(buffer);
                    if (n < 0) {
                        break;
                    }
                    out.write(buffer, 0, n);
                    written += n;
                    job.bytes = written;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify >= 250L) {
                        lastNotify = now;
                        notifyListeners(job.song, false, false);
                    }
                }
                out.flush();
                out.close();
                out = null;
                if (stopRequested(job, gen)) {
                    return false;
                }
                boolean complete;
                if (job.total > 0) {
                    complete = written >= job.total;
                } else if (bodyLength > 0) {
                    complete = written >= responseStart + bodyLength;
                } else {
                    complete = true;
                }
                if (complete) {
                    return finishFile(job);
                }
                Diag.log(job.app, "download short " + job.song.name + " " + written + "/" + job.total);
                if (++retries > 3) {
                    throw new IOException("下载不完整 " + written + "/" + job.total);
                }
                sleepQuietly(600L);
            } catch (IOException e) {
                if (stopRequested(job, gen)) {
                    return false;
                }
                if (++retries > 3) {
                    throw e;
                }
                sleepQuietly(800L);
            } finally {
                closeQuietly(out);
                closeQuietly(in);
                if (conn != null) {
                    synchronized (job) {
                        if (job.connection == conn) {
                            job.connection = null;
                        }
                    }
                    disconnectQuietly(conn);
                }
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private static boolean stopRequested(Job job, int gen) {
        return job.removed || !job.wantRun || job.generation != gen;
    }

    private static boolean ensureUrl(Job job, int gen) throws Exception {
        if (job.url != null && job.url.length() > 0) {
            return true;
        }
        if (stopRequested(job, gen)) {
            return false;
        }
                String resolved = CloudResolver.resolve(job.app, job.song.id);
        if (stopRequested(job, gen)) {
            return false;
        }
        if (resolved == null || resolved.length() == 0) {
            throw new IOException("无法获取下载地址");
        }
        job.url = resolved;
        return true;
    }

    private static HttpURLConnection openConnection(Job job, long existing) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) new URL(job.url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", PlayerService.DESKTOP_UA);
        conn.setRequestProperty("Referer", "https://cloud.189.cn/");
        if (existing > 0) {
            conn.setRequestProperty("Range", "bytes=" + existing + "-");
        }
        return conn;
    }

    private static long parseContentRangeTotal(String header) {
        if (header == null) {
            return -1L;
        }
        int slash = header.lastIndexOf('/');
        if (slash < 0 || slash + 1 >= header.length()) {
            return -1L;
        }
        try {
            return Long.parseLong(header.substring(slash + 1).trim());
        } catch (NumberFormatException ignored) {
            return -1L;
        }
    }

    /** 解析 "bytes start-end/total" 中的 start；无效返回 -1。 */
    private static long parseContentRangeStart(String header) {
        if (header == null) return -1L;
        String h = header.trim().toLowerCase(java.util.Locale.US);
        if (!h.startsWith("bytes")) return -1L;
        try {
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
            closeQuietly(in);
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
            closeQuietly(out);
        }
    }

    private static boolean finishFile(Job job) throws IOException {
        File part = job.part;
        File target = job.target;
        if (part == null || target == null) {
            return false;
        }
        if (!part.exists()) {
            if (target.exists()) {
                job.bytes = target.length();
                return true;
            }
            throw new IOException("临时文件不存在");
        }
        File validatorFile = new File(part.getParentFile(), part.getName() + ".validator");
        if (job.total > 0 && part.length() < job.total) {
            throw new IOException("下载临时文件不完整 " + part.length() + "/" + job.total);
        }
        boolean renamed = part.renameTo(target);
        if (!renamed) {
            // 9.19.24：回退复制先写独立临时文件并 fsync，成功后才替换目标；失败只留完整 .part 供续传，绝不把半截目标当已下载。
            File tmp = new File(part.getParentFile(), part.getName() + ".copy.tmp");
            if (tmp.exists()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
            FileInputStream in = null;
            FileOutputStream out = null;
            try {
                in = new FileInputStream(part);
                out = new FileOutputStream(tmp, false);
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                out.flush();
                try { out.getFD().sync(); } catch (Throwable ignored) { }
            } finally {
                closeQuietly(out);
                closeQuietly(in);
            }
            if (tmp.length() < part.length()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new IOException("回退复制不完整");
            }
            // 二次复审：临时副本完整并落盘后才删除旧目标，避免复制失败时连旧文件也提前丢了。
            if (target.exists() && !target.delete()) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new IOException("无法覆盖旧下载文件");
            }
            if (!tmp.renameTo(target)) {
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                throw new IOException("临时下载文件替换目标失败");
            }
            if (!part.delete()) {
                Diag.log(job.app, "download part delete fail " + part.getName());
            }
        }
        job.bytes = target.length();
        //noinspection ResultOfMethodCallIgnored
        validatorFile.delete();
        if (job.total <= 0) {
            job.total = job.bytes;
        }
        target.setLastModified(System.currentTimeMillis());
        Diag.log(job.app, "download file ok " + job.song.name + " " + job.bytes);
        return true;
    }

    private static void notifyListeners(Song song, boolean finished, boolean ok) {
        if (LISTENERS.isEmpty()) {
            return;
        }
        for (Listener l : LISTENERS) {
            try {
                l.onDownloadChanged(song, finished, ok);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) {
            return;
        }
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }

    private static void disconnectQuietly(HttpURLConnection conn) {
        if (conn == null) {
            return;
        }
        try {
            conn.disconnect();
        } catch (Throwable ignored) {
        }
    }
}
