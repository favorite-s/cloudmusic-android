/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 给 ExoPlayer 用的并行 HTTP DataSource。
 *
 * 为什么需要它：天翼云盘直链的 CDN 地址自带 x-obs-traffic-limit=409600（约 50KB/s 的单连接限速），
 * 普通单连接流式播放 FLAC（约 120KB/s）会周期性缓冲、最后被 MIUI 冻结。这里把一次读取拆成
 * 64KB 的 Range 块，用多个连接并行预取、按顺序喂给 ExoPlayer；单连接限速被绕开，
 * 播放本身仍然是边下边播，不需要整首等完。
 *
 * URL 过期（X-Amz-Expires=300）时，任一连接拿到 401/403/410 会调 CloudUrlResolver 刷新一次 URL
 * 再用 Range 继续取当前块，不需要重启 ExoPlayer，播放位置也不会丢。
 */
public final class ParallelHttpDataSource extends BaseDataSource {

    public static final class Factory implements DataSource.Factory {
        private final Context context;
        private final Map<String, String> headers;
        private volatile String songId;

        public Factory(Context context, Map<String, String> headers) {
            this.context = context.getApplicationContext();
            this.headers = headers == null ? new HashMap<String, String>() : new HashMap<>(headers);
        }

        public void setSongId(String songId) {
            this.songId = songId;
        }

        @Override
        public ParallelHttpDataSource createDataSource() {
            return new ParallelHttpDataSource(context, songId, headers);
        }
    }

    private static final int CHUNK_SIZE = 64 * 1024;
    private static final int WORKERS = 6;
    private static final int WINDOW_CHUNKS = 12;
    private static final int HTTP_TIMEOUT_MS = 15000;
    private static final AtomicInteger SEQ = new AtomicInteger();

    private final Context appContext;
    private final String songId;
    private final Map<String, String> headers;

    private volatile String url;
    private Uri uri;
    private long readPos;
    private long limitPos;
    private volatile long totalLength = C.LENGTH_UNSET;
    private volatile boolean closed = true;
    private boolean transferStartedFlag;
    private ExecutorService pool;
    private final Map<Long, Future<byte[]>> futures = new HashMap<>();
    private final List<HttpURLConnection> active =
            Collections.synchronizedList(new ArrayList<HttpURLConnection>());
    private final Object lock = new Object();
    private final Object refreshLock = new Object();

    private ParallelHttpDataSource(Context context, String songId, Map<String, String> headers) {
        super(true);
        this.appContext = context.getApplicationContext();
        this.songId = songId;
        this.headers = headers;
    }

    @Override
    public Uri getUri() {
        return uri;
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        close();
        transferInitializing(dataSpec);
        uri = dataSpec.uri;
        url = uri.toString();
        readPos = dataSpec.position;
        limitPos = dataSpec.length == C.LENGTH_UNSET ? Long.MAX_VALUE : readPos + dataSpec.length;
        if (limitPos < readPos) {
            limitPos = readPos;
        }
        totalLength = C.LENGTH_UNSET;
        closed = false;
        synchronized (lock) {
            futures.clear();
            pool = Executors.newFixedThreadPool(WORKERS, new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "parHttp-" + SEQ.incrementAndGet());
                    t.setDaemon(true);
                    return t;
                }
            });
            scheduleLocked();
        }
        transferStarted(dataSpec);
        transferStartedFlag = true;
        return C.LENGTH_UNSET;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        if (closed) {
            throw new IOException("closed");
        }
        if (readPos >= limitPos) {
            return C.RESULT_END_OF_INPUT;
        }
        long total = totalLength;
        if (total >= 0 && readPos >= total) {
            return C.RESULT_END_OF_INPUT;
        }
        long chunkIndex = readPos / CHUNK_SIZE;
        int chunkOffset = (int) (readPos % CHUNK_SIZE);
        byte[] data = getChunk(chunkIndex);
        if (data == null || chunkOffset >= data.length) {
            return C.RESULT_END_OF_INPUT;
        }
        int max = (int) Math.min(length, limitPos - readPos);
        if (total >= 0) {
            max = (int) Math.min(max, total - readPos);
        }
        int n = Math.min(max, data.length - chunkOffset);
        System.arraycopy(data, chunkOffset, buffer, offset, n);
        readPos += n;
        bytesTransferred(n);
        synchronized (lock) {
            scheduleLocked();
        }
        return n;
    }

    private byte[] getChunk(long index) throws IOException {
        Future<byte[]> f;
        synchronized (lock) {
            if (closed) {
                throw new IOException("closed");
            }
            f = futures.get(index);
            if (f == null) {
                f = pool.submit(new ChunkTask(index));
                futures.put(index, f);
            }
        }
        try {
            return f.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (CancellationException e) {
            throw new IOException("cancelled", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException) {
                throw (IOException) cause;
            }
            throw new IOException(cause == null ? "chunk failed" : cause.toString(), cause);
        }
    }

    /** 调用方必须持有 lock */
    private void scheduleLocked() {
        if (closed || pool == null) {
            return;
        }
        long current = readPos / CHUNK_SIZE;
        long total = totalLength;
        long lastChunk = total > 0 ? (total - 1) / CHUNK_SIZE : Long.MAX_VALUE;
        if (limitPos != Long.MAX_VALUE && limitPos > 0) {
            long byLimit = (limitPos - 1) / CHUNK_SIZE;
            if (byLimit < lastChunk) {
                lastChunk = byLimit;
            }
        }
        long end = current + WINDOW_CHUNKS - 1;
        if (end > lastChunk) {
            end = lastChunk;
        }
        for (long idx = current; idx <= end; idx++) {
            if (!futures.containsKey(idx)) {
                futures.put(idx, pool.submit(new ChunkTask(idx)));
            }
        }
        Iterator<Map.Entry<Long, Future<byte[]>>> it = futures.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Long, Future<byte[]>> e = it.next();
            if (e.getKey() < current) {
                e.getValue().cancel(false);
                it.remove();
            }
        }
    }

    @Override
    public void close() {
        closed = true;
        synchronized (lock) {
            for (Future<byte[]> f : futures.values()) {
                f.cancel(true);
            }
            futures.clear();
            if (pool != null) {
                pool.shutdownNow();
                pool = null;
            }
        }
        synchronized (active) {
            for (HttpURLConnection conn : active) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
            active.clear();
        }
        if (transferStartedFlag) {
            transferEnded();
            transferStartedFlag = false;
        }
        uri = null;
        url = null;
        totalLength = C.LENGTH_UNSET;
    }

    private boolean refreshUrl(String failedUrl) {
        if (songId == null || songId.length() == 0) {
            return false;
        }
        synchronized (refreshLock) {
            if (!failedUrl.equals(url)) {
                return true;
            }
            Diag.log(appContext, "parallel url refresh start");
            try {
                String fresh = CloudUrlResolver.resolve(appContext, songId);
                if (fresh != null && fresh.length() > 0) {
                    url = fresh;
                    Diag.log(appContext, "parallel url refresh ok");
                    return true;
                }
            } catch (Throwable t) {
                Diag.log(appContext, "parallel url refresh fail " + t);
            }
            return false;
        }
    }

    private final class ChunkTask implements Callable<byte[]> {
        private final long index;

        ChunkTask(long index) {
            this.index = index;
        }

        @Override
        public byte[] call() throws Exception {
            long start = index * CHUNK_SIZE;
            int same403 = 0;
            int refresh = 0;
            int ioRetry = 0;
            while (true) {
                if (closed) {
                    return null;
                }
                String use = url;
                if (use == null) {
                    throw new IOException("no url");
                }
                try {
                    return fetchChunk(use, start);
                } catch (HttpStatusException e) {
                    if (e.code == 401 || e.code == 403 || e.code == 410) {
                        // 这个 CDN 偶尔会对少量并发/边缘请求返回 403 SignatureDoesNotMatch，
                        // 同一个 URL 重试通常就好；连续失败两次再换新签名的 URL
                        if (same403++ < 2) {
                            if (!closed) {
                                Thread.sleep(80);
                            }
                            continue;
                        }
                        if (refresh++ < 1 && refreshUrl(use)) {
                            continue;
                        }
                    }
                    throw e;
                } catch (IOException e) {
                    if (closed) {
                        return null;
                    }
                    if (ioRetry++ < 1) {
                        Thread.sleep(300);
                        continue;
                    }
                    throw e;
                }
            }
        }
    }

    private byte[] fetchChunk(String baseUrl, long start) throws IOException {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(baseUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(HTTP_TIMEOUT_MS);
            conn.setReadTimeout(HTTP_TIMEOUT_MS);
            for (Map.Entry<String, String> e : headers.entrySet()) {
                conn.setRequestProperty(e.getKey(), e.getValue());
            }
            conn.setRequestProperty("Accept-Encoding", "identity");
            conn.setRequestProperty("Range", "bytes=" + start + "-");
            active.add(conn);
            int code = conn.getResponseCode();
            if (code == 416) {
                // 9.19.32：只有请求位置正好等于已知总长才是合法 EOF；其它 416 是错位/错误响应，不能当正常结束。
                if (totalLength > 0 && start == totalLength) return null;
                throw new IOException("range 416 start=" + start + " total=" + totalLength);
            }
            if (code == 401 || code == 403 || code == 410) {
                throw new HttpStatusException(code);
            }
            if (code == 200 && start > 0) {
                throw new IOException("range not supported");
            }
            if (code != 206 && code != 200) {
                throw new IOException("http " + code);
            }
            String cr = conn.getHeaderField("Content-Range");
            if (code == 206) {
                if (cr == null) throw new IOException("206 missing Content-Range");
                try {
                    String h = cr.trim();
                    if (!h.toLowerCase(java.util.Locale.US).startsWith("bytes ")) throw new IllegalArgumentException("unit");
                    String range = h.substring(6).trim();
                    int dash = range.indexOf('-');
                    int slash = range.indexOf('/');
                    if (dash <= 0 || slash <= dash) throw new IllegalArgumentException("format");
                    long rs = Long.parseLong(range.substring(0, dash).trim());
                    long re = Long.parseLong(range.substring(dash + 1, slash).trim());
                    long rt = Long.parseLong(range.substring(slash + 1).trim());
                    if (rs != start || re < rs || rt <= 0 || re >= rt) throw new IOException("bad range start=" + rs + " end=" + re + " total=" + rt);
                    if (totalLength > 0 && totalLength != rt) throw new IOException("range total changed " + totalLength + " -> " + rt);
                    totalLength = rt;
                } catch (IOException e) {
                    throw e;
                } catch (Throwable t) {
                    throw new IOException("bad Content-Range " + cr, t);
                }
            } else {
                long cl = conn.getContentLengthLong();
                if (cl > 0) totalLength = cl;
            }
            in = conn.getInputStream();
            byte[] buf = new byte[CHUNK_SIZE];
            int n = 0;
            while (n < CHUNK_SIZE) {
                int r = in.read(buf, n, CHUNK_SIZE - n);
                if (r < 0) {
                    break;
                }
                n += r;
            }
            if (n == 0) {
                if (totalLength > 0 && start >= totalLength) return null;
                throw new IOException("unexpected eof at " + start + " total=" + totalLength);
            }
            if (n == CHUNK_SIZE) {
                return buf;
            }
            if (totalLength <= 0 || start + n < totalLength) {
                throw new IOException("short read at " + start + " got=" + n + " total=" + totalLength);
            }
            byte[] trimmed = new byte[n];
            System.arraycopy(buf, 0, trimmed, 0, n);
            return trimmed;
        } finally {
            try {
                if (in != null) {
                    in.close();
                }
            } catch (Exception ignored) {
            }
            active.remove(conn);
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static final class HttpStatusException extends IOException {
        final int code;

        HttpStatusException(int code) {
            super("HTTP " + code);
            this.code = code;
        }
    }
}
