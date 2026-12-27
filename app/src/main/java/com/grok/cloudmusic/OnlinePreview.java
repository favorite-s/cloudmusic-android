/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 在线结果「试听」：独立 MediaPlayer 流式播放，用于确认是不是要找的版本；不写曲库、不缓存。
 * 起播前会停掉正在播放的本地曲库歌曲（PlayerService.stopNow）；试听后用户可再点曲库歌曲播放。
 */
public class OnlinePreview {
    public static final int STATE_IDLE = 0;
    public static final int STATE_LOADING = 1;
    public static final int STATE_PLAYING = 2;
    public static final int STATE_ERROR = 3;
    private static final String UA = "Mozilla/5.0 (Linux; Android 17; Pixel 7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36";

    private static int state = STATE_IDLE;
    private static String activeKey = "";
    private static String error = "";
    private static MediaPlayer player;
    private static volatile int seq;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    // 9.19.29：旧解析可能卡在网络读；不能让它独占单线程队列把最新试听堵死。允许并行少量解析，
    // 旧任务用 Future.cancel(true)+seq 淘汰，结果永远不会覆盖当前试听。
    private static final ExecutorService POOL = Executors.newCachedThreadPool();
    private static volatile java.util.concurrent.Future<?> resolveFuture;

    public static int stateOf(String key) {
        if (key == null || !key.equals(activeKey)) return STATE_IDLE;
        return state;
    }

    public static String errorOf(String key) {
        return key != null && key.equals(activeKey) ? error : "";
    }

    public static boolean isActive(String key) {
        int s = stateOf(key);
        return s == STATE_LOADING || s == STATE_PLAYING;
    }

    public static void toggle(final Context ctx, final OnlineSearch.Track t) {
        if (ctx == null || t == null) return;
        if (t.key != null && t.key.equals(activeKey)
                && (state == STATE_LOADING || state == STATE_PLAYING)) {
            stop();
            return;
        }
        start(ctx, t);
    }

    public static void start(final Context ctx, final OnlineSearch.Track t) {
        if (!onMain()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    start(ctx, t);
                }
            });
            return;
        }
        final int my = ++seq;
        java.util.concurrent.Future<?> oldFuture = resolveFuture;
        if (oldFuture != null) oldFuture.cancel(true);
        resolveFuture = null;
        releasePlayer();
        state = STATE_LOADING;
        activeKey = t.key == null ? "" : t.key;
        error = "";
        try {
            if (PlayerService.alive()) {
                PlayerService.stopNow();
            }
        } catch (Throwable ignored) {
        }
        notifyUi();
        final Context app = ctx.getApplicationContext();
        resolveFuture = POOL.submit(new Runnable() {
            @Override
            public void run() {
                try {
                    if (my != seq || Thread.currentThread().isInterrupted()) return;
                    final OnlineSearch.Resolved res = OnlineSearch.resolve(app, t);
                    if (my != seq || Thread.currentThread().isInterrupted()) return;
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (my != seq) return;
                            try {
                                MediaPlayer mp = new MediaPlayer();
                                player = mp;
                                mp.setAudioAttributes(new AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_MEDIA)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
                                Map<String, String> headers = new HashMap<String, String>();
                                headers.put("User-Agent", UA);
                                if ("flac".equals(t.sourceKind) && t.apiBase != null) {
                                    headers.put("Referer", t.apiBase + "/");
                                }
                                mp.setDataSource(app, Uri.parse(res.url), headers);
                                mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                                    @Override
                                    public void onPrepared(MediaPlayer m) {
                                        if (my != seq) return;
                                        try {
                                            m.start();
                                            state = STATE_PLAYING;
                                            notifyUi();
                                        } catch (Throwable e) {
                                            fail(my, e);
                                        }
                                    }
                                });
                                mp.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                                    @Override
                                    public void onCompletion(MediaPlayer m) {
                                        if (my != seq) return;
                                        releasePlayer();
                                        state = STATE_IDLE;
                                        activeKey = "";
                                        error = "";
                                        notifyUi();
                                    }
                                });
                                mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                                    @Override
                                    public boolean onError(MediaPlayer m, int what, int extra) {
                                        if (my == seq) {
                                            error = "试听失败（" + what + "）";
                                            state = STATE_ERROR;
                                            releasePlayer();
                                            notifyUi();
                                        }
                                        return true;
                                    }
                                });
                                mp.prepareAsync();
                            } catch (Throwable e) {
                                fail(my, e);
                            }
                        }
                    });
                } catch (final Throwable e) {
                    if (my != seq) return;
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            if (my == seq) fail(my, e);
                        }
                    });
                }
            }
        });
    }

    private static void fail(int my, Throwable e) {
        if (my != seq) return;
        releasePlayer();
        error = OnlineSearch.shortMessage(e);
        state = STATE_ERROR;
        notifyUi();
    }

    public static void stop() {
        if (!onMain()) {
            MAIN.post(new Runnable() {
                @Override
                public void run() {
                    stop();
                }
            });
            return;
        }
        seq++;
        java.util.concurrent.Future<?> f = resolveFuture;
        resolveFuture = null;
        if (f != null) f.cancel(true);
        releasePlayer();
        state = STATE_IDLE;
        activeKey = "";
        error = "";
        notifyUi();
    }

    private static void releasePlayer() {
        if (player != null) {
            try { player.reset(); } catch (Throwable ignored) {}
            try { player.release(); } catch (Throwable ignored) {}
            player = null;
        }
    }

    private static boolean onMain() {
        return Looper.myLooper() == Looper.getMainLooper();
    }

    private static void notifyUi() {
        MainActivity m = MainActivity.current;
        if (m != null) {
            m.onOnlinePreviewChanged();
        }
    }
}
