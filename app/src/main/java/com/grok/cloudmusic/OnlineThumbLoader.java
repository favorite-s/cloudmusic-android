/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 在线搜索结果的封面缩略图：内存 LRU + 懒加载。flac 源用 search 自带 pic_url，GD 源才请求 types=pic。 */
public class OnlineThumbLoader {
    // 一次搜索最多 70 条（300px 封面 × RGB_565 ≈ 180KB，合计约 13MB）；容量太小会边加载边淘汰，
    // 列表就永远只看到占位符。留 32MB 给整组结果。
    private static final LruCache<String, Bitmap> MEM = new LruCache<String, Bitmap>(32 * 1024 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return value == null ? 0 : value.getByteCount();
        }
    };
    // JOOX 的 image CDN 单张要 ~4–5 秒；2 个线程会让 30 张封面排队两分钟。缩略图是独立下载，
    // 多开几个线程（URL 已就绪，不再占 GD API 限额）让可见行尽快出图。
    private static final ExecutorService POOL = Executors.newFixedThreadPool(8);
    private static final Set<String> IN_FLIGHT = Collections.synchronizedSet(new HashSet<String>());
    /** 临时网络失败只冷却60秒，恢复网络/重新搜索后可重试，不再本进程永久黑名单。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> FAILED_AT =
            new java.util.concurrent.ConcurrentHashMap<String, Long>();
    private static final long FAIL_TTL_MS = 60_000L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final String UA = "Mozilla/5.0 (Linux; Android 17; Pixel 7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36";

    private static String keyOf(OnlineSearch.Track t) {
        if (t == null) return "";
        return t.key == null ? ("c:" + System.identityHashCode(t)) : t.key;
    }

    public static Bitmap peek(OnlineSearch.Track t) {
        if (t == null) return null;
        return MEM.get(keyOf(t));
    }

    public static void request(final Context ctx, final OnlineSearch.Track t) {
        if (ctx == null || t == null) return;
        final String key = keyOf(t);
        if (key.length() == 0 || MEM.get(key) != null) return;
        Long failedAt = FAILED_AT.get(key);
        if (failedAt != null) {
            if (System.currentTimeMillis() - failedAt < FAIL_TTL_MS) return;
            FAILED_AT.remove(key, failedAt);
        }
        if (!IN_FLIGHT.add(key)) return;
        final Context app = ctx.getApplicationContext();
        Diag.log(app, "online cover req src=" + t.sourceKind + " pic="
                + (t.picId == null ? 0 : t.picId.length()) + " keylen=" + key.length());
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                Bitmap bmp = null;
                try {
                    String url = OnlineSearch.coverUrl(app, t);
                    if (url != null && url.length() > 0) {
                        bmp = download(url, t);
                        Diag.log(app, "online cover " + (bmp != null ? "ok" : "decode-fail")
                                + " src=" + t.sourceKind + " url=" + url);
                    } else {
                        Diag.log(app, "online cover empty-url src=" + t.sourceKind);
                    }
                } catch (Throwable e) {
                    Diag.log(app, "online cover err src=" + t.sourceKind + " "
                            + OnlineSearch.shortMessage(e));
                }
                if (bmp != null) {
                    MEM.put(key, bmp);
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            MainActivity m = MainActivity.current;
                            if (m != null) m.onOnlineCoverReady();
                        }
                    });
                } else {
                    FAILED_AT.put(key, System.currentTimeMillis());
                }
                IN_FLIGHT.remove(key);
            }
        });
    }

    private static Bitmap download(String url, OnlineSearch.Track t) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "image/avif,image/webp,image/*,*/*;q=0.8");
            if ("flac".equals(t.sourceKind) && t.apiBase != null) {
                conn.setRequestProperty("Referer", t.apiBase + "/");
            }
            if (conn.getResponseCode() != 200) return null;
            InputStream in = conn.getInputStream();
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n, total = 0;
                while ((n = in.read(buf)) > 0) {
                    total += n;
                    if (total > 3 * 1024 * 1024) break;
                    out.write(buf, 0, n);
                }
                byte[] data = out.toByteArray();
                if (data.length < 100) return null;
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
                int sample = 1;
                while (bounds.outWidth / (sample * 2) >= 220 && bounds.outHeight / (sample * 2) >= 220) {
                    sample *= 2;
                }
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inPreferredConfig = Bitmap.Config.RGB_565;
                o.inSampleSize = sample;
                return BitmapFactory.decodeByteArray(data, 0, data.length, o);
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }
}
