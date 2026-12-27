/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;
import android.util.LruCache;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 列表/播放页封面：内存 LruCache + files/cover 磁盘，失败才让调用方画占位。
 * 数据源：网易云 cloudsearch（旧 search/get 已不返回 picUrl），图片请求带 UA + Referer。
 */
public class CoverCache {
    public interface Callback {
        void onCover(String id, Bitmap bitmap);
    }

    private static final String TAG = "CoverHTTP";
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122 Safari/537.36";
    private static final String REFERER = "https://music.163.com/";
    private static final String SEARCH = "https://music.163.com/api/cloudsearch/pc?s=";
    private static final int COVER_SIZE = 500;
    private static final long MISS_TTL = 3L * 24L * 3600L * 1000L;

    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(8 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value.getByteCount();
        }
    };
    // 10.2.3：首装无缓存时列表可见封面要同时经历“搜歌→取图”两次 TLS 往返；原 2 线程偏慢，提升到 4 线程并行。
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Set<String> IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    private static final Object COVER_LOCK = new Object();
    /** 同一 id 正在下载时后来的调用者在这里排队，完成后统一回调（以前第二个请求会被直接丢掉）。 */
    private static final java.util.Map<String, java.util.List<Callback>> WAITERS =
            new java.util.concurrent.ConcurrentHashMap<String, java.util.List<Callback>>();
    /** 网易云对短时间连发会返回纯文本（限流），所有请求串一个最小间隔闸门。 */
    private static final long NET_GAP_MS = 120L;
    private static long lastNetAt;

    public static File fileFor(Context context, String id) {
        return new File(coverDir(context), safe(id) + ".img");
    }

    public static boolean hasCover(Context context, Song song) {
        if (song == null || song.id == null) {
            return false;
        }
        File file = fileFor(context, song.id);
        return file.exists() && file.length() > 1024;
    }

    /** 近 3 天已经搜过且没结果的，后台补图先跳过，避免每次启动都打一遍。 */
    public static boolean recentMiss(Context context, String id) {
        if (id == null) {
            return false;
        }
        File miss = new File(coverDir(context), safe(id) + ".miss");
        return miss.exists() && System.currentTimeMillis() - miss.lastModified() < MISS_TTL;
    }

    public static void load(final Context context, final Song song, final Callback callback) {
        if (song == null || song.id == null) {
            return;
        }
        Bitmap cached = MEM.get(song.id);
        if (cached != null) {
            callback.onCover(song.id, cached);
            return;
        }
        final File file = fileFor(context, song.id);
        if (file.exists() && file.length() > 1024) {
            Bitmap disk = decodeSample(file);
            if (disk != null) {
                MEM.put(song.id, disk);
                callback.onCover(song.id, disk);
                return;
            }
        }
        final String id = song.id;
        // 9.19.29：注册/完成等待队列与 IN_FLIGHT 在同一把锁内，避免新请求刚加入就被旧 worker 的 remove 丢掉。
        synchronized (COVER_LOCK) {
            if (!IN_FLIGHT.add(id)) {
                java.util.List<Callback> wait = WAITERS.get(id);
                if (wait == null) {
                    wait = new java.util.ArrayList<Callback>();
                    WAITERS.put(id, wait);
                }
                if (callback != null) wait.add(callback);
                return;
            }
            WAITERS.put(id, new java.util.ArrayList<Callback>());
        }
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bitmap = null;
                try {
                    byte[] bytes = fetchBytes(song.name);
                    if (bytes != null) {
                        write(file, bytes);
                        // 刚从网络拿到字节，直接在内存中解码，省去写盘后立刻重读一次；磁盘副本仍保留供下次冷启动秒开。
                        bitmap = decodeBytes(bytes);
                        if (bitmap != null) MEM.put(id, bitmap);
                    }
                } catch (Throwable ignored) {
                } finally {
                    final java.util.List<Callback> wait;
                    synchronized (COVER_LOCK) {
                        IN_FLIGHT.remove(id);
                        wait = WAITERS.remove(id);
                    }
                    // 失败也回调 null，等待者不会永远挂在加载中；成功时先通知原请求再通知后来等待者。
                    if (callback != null) {
                        try { callback.onCover(id, bitmap); } catch (Throwable ignored) { }
                    }
                    if (wait != null) {
                        for (Callback cb : wait) {
                            try { cb.onCover(id, bitmap); } catch (Throwable ignored) { }
                        }
                    }
                }
            }
        });
    }

    /** 后台补图：同步下载并落盘。成功返回 true；列表里的异步加载不要走这里。 */
    public static boolean fetchToDisk(Context context, Song song) {
        if (song == null || song.id == null) {
            return false;
        }
        File target = fileFor(context, song.id);
        if (target.exists() && target.length() > 1024) {
            return true;
        }
        byte[] bytes = fetchBytes(song.name);
        if (bytes == null) {
            // 偶发 DNS/限流：隔一下重试一次，别急着写 3 天有效期的 miss 标记
            try {
                Thread.sleep(800);
            } catch (InterruptedException ignored) {
            }
            bytes = fetchBytes(song.name);
        }
        if (bytes == null) {
            markMiss(context, song.id);
            return false;
        }
        write(target, bytes);
        File miss = new File(coverDir(context), safe(song.id) + ".miss");
        if (miss.exists()) {
            miss.delete();
        }
        return true;
    }

    /** 只联网拿图（播放页复用），不落盘，返回原图字节。 */
    public static byte[] fetchBytes(String name) {
        String query = queryOf(name);
        if (query.length() == 0) {
            return null;
        }
        JSONObject hit = search(query);
        if (hit == null) {
            String plain = plainQuery(query);
            if (plain.length() > 0 && !plain.equals(query)) {
                hit = search(plain);
            }
        }
        if (hit == null) {
            // 整名搜不到时退到「歌名」「歌手」，保证长串 DJ 串烧之类也能有图
            String[] pair = SongName.split(name);
            if (pair[1].length() > 0 && !pair[1].equals(query)) {
                hit = search(pair[1]);
            }
            if (hit == null && pair[0].length() > 0) {
                hit = search(pair[0]);
            }
        }
        if (hit == null) {
            return null;
        }
        String pic = picOf(hit);
        if (pic.length() == 0) {
            Log.i(TAG, "no pic for " + query);
            return null;
        }
        byte[] bytes = httpBytes(sized(pic, COVER_SIZE), REFERER);
        if (bytes != null && bytes.length > 1024 && isImage(bytes)) {
            return bytes;
        }
        return null;
    }

    /** 只查元数据：返回 {歌手, 歌名}，找不到返回 null（用来纠正文件名顺序放反）。 */
    public static String[] lookup(String name) {
        String query = queryOf(name);
        if (query.length() == 0) {
            return null;
        }
        JSONObject hit = search(query);
        if (hit == null) {
            String plain = plainQuery(query);
            if (plain.length() > 0 && !plain.equals(query)) {
                hit = search(plain);
            }
        }
        if (hit == null) {
            return null;
        }
        String title = hit.optString("name", "");
        JSONArray artists = hit.optJSONArray("ar");
        String artist = artists != null && artists.length() > 0 && artists.optJSONObject(0) != null
                ? artists.optJSONObject(0).optString("name", "") : "";
        if (title.length() == 0 || artist.length() == 0) {
            return null;
        }
        return new String[]{artist, title};
    }

    private static JSONObject search(String query) {
        try {
            String body = http(SEARCH + URLEncoder.encode(query, "UTF-8")
                    + "&type=1&limit=1&offset=0");
            JSONObject root = new JSONObject(unwrap(body));
            JSONObject result = root.optJSONObject("result");
            JSONArray songs = result == null ? null : result.optJSONArray("songs");
            if (songs != null && songs.length() > 0) {
                return songs.optJSONObject(0);
            }
            Log.i(TAG, "search miss " + query);
        } catch (Exception e) {
            Log.i(TAG, "search fail " + e.getClass().getSimpleName() + " " + query);
        }
        return null;
    }

    private static String picOf(JSONObject song) {
        JSONObject album = song.optJSONObject("al");
        String pic = album == null ? "" : album.optString("picUrl", "");
        if (pic.length() == 0) {
            JSONArray artists = song.optJSONArray("ar");
            if (artists != null && artists.length() > 0 && artists.optJSONObject(0) != null) {
                pic = artists.optJSONObject(0).optString("img1v1Url", "");
            }
        }
        // 10.2.1：网易 cloudsearch 返回的 picUrl 仍可能是 http://p1.music.126.net/...，
        // Release 禁止明文 HTTP 时会直接被系统拦截，表现为卸载重装后所有封面空白（旧缓存掩盖了问题）。
        // 网易图片 CDN 支持 HTTPS，统一切到 HTTPS；只升级协议，不改图片地址/域名。
        return securePic(pic == null ? "" : pic);
    }

    private static String securePic(String url) {
        if (url == null) return "";
        String u = url.trim();
        if (u.startsWith("http://")) {
            try {
                URL parsed = new URL(u);
                String host = parsed.getHost();
                if (host != null && (host.equals("music.126.net") || host.endsWith(".music.126.net"))) {
                    return "https://" + u.substring("http://".length());
                }
            } catch (Exception ignored) {
            }
        }
        return u;
    }

    /** 文件名 → 搜索词：去扩展名、去 [mqms2]、(2) 这类噪声。 */
    static String queryOf(String name) {
        String raw = name == null ? "" : name;
        int dot = raw.lastIndexOf('.');
        if (dot > 0) {
            raw = raw.substring(0, dot);
        }
        raw = raw.replaceAll("\\[[^\\]]*\\]", " ");
        raw = raw.replaceAll("\\(\\d+\\)", " ");
        raw = raw.replaceAll("【[^】]*】", " ");
        return raw.replaceAll("\\s+", " ").trim();
    }

    private static String plainQuery(String query) {
        return query.replace((char) 0xFF0C, ' ').replace((char) 0x3001, ' ')
                .replace((char) 0x3000, ' ').replace((char) 0xFF0D, '-')
                .replaceAll("\\s+", " ").trim();
    }

    private static String sized(String pic, int size) {
        return pic.indexOf('?') >= 0 ? pic + "&param=" + size + "y" + size
                : pic + "?param=" + size + "y" + size;
    }

    private static File coverDir(Context context) {
        return AccountScope.coverDir(context);
    }

    private static synchronized void netGate() {
        long now = System.currentTimeMillis();
        long wait = lastNetAt + NET_GAP_MS - now;
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException ignored) {
            }
        }
        lastNetAt = System.currentTimeMillis();
    }

    private static void markMiss(Context context, String id) {        try {
            File miss = new File(coverDir(context), safe(id) + ".miss");
            FileOutputStream out = new FileOutputStream(miss);
            out.write('1');
            out.close();
        } catch (Exception ignored) {
        }
    }

    private static void write(File file, byte[] bytes) {
        try {
            FileOutputStream out = new FileOutputStream(file);
            out.write(bytes);
            out.close();
        } catch (Exception ignored) {
        }
    }

    private static Bitmap decodeSample(File file) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = bounds.outWidth > 300 ? 2 : 1;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Exception e) {
            return null;
        }
    }

    private static Bitmap decodeBytes(byte[] bytes) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = bounds.outWidth > 300 ? 2 : 1;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean isImage(byte[] bytes) {
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        return opts.outWidth > 0 && opts.outHeight > 0;
    }

    private static String safe(String id) {
        return id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String unwrap(String body) {
        if (body == null) {
            return "{}";
        }
        int start = body.indexOf('{');
        int end = body.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return body.substring(start, end + 1);
        }
        return body;
    }

    private static String http(String url) {
        byte[] bytes = httpBytes(url, REFERER);
        if (bytes == null) {
            return "";
        }
        try {
            return new String(bytes, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static byte[] httpBytes(String url, String referer) {
        HttpURLConnection conn = null;
        String host = url;
        try {
            host = new URL(url).getHost();
        } catch (Exception ignored) {
        }
        netGate();
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(12000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", referer);
            conn.setRequestProperty("Accept", "image/*,*/*;q=0.8");
            int code = conn.getResponseCode();
            String type = conn.getContentType();
            if (code != 200) {
                Log.i(TAG, "code=" + code + " type=" + type + " host=" + host);
                return null;
            }
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            byte[] bytes = out.toByteArray();
            Log.i(TAG, "code=200 bytes=" + bytes.length + " type=" + type + " host=" + host);
            return bytes;
        } catch (Exception e) {
            Log.i(TAG, "fail " + e.getClass().getSimpleName() + " " + host);
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }
}
