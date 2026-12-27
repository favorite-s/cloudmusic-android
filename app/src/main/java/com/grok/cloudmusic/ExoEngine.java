/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.net.Uri;

import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.DefaultHttpDataSource;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

/**
 * Media3 / ExoPlayer 封装，只负责“一首歌怎么加载、怎么播”。
 *
 * <p>刻意不碰这些：音频焦点、通知栏、自动下一首、断流重试上限。
 * 它们全部留在 {@link PlayerService}，两条引擎（MediaPlayer 旧 / ExoPlayer 新）
 * 共用同一套状态机，避免“两套引擎各跑一条自动下一首的链”这种重复跳歌。
 *
 * <p>音频焦点：构造时 setAudioAttributes(attrs, false)，即 handleAudioFocus=false，
 * ExoPlayer 自己不申请/不释放焦点，继续由 PlayerService 那套手写焦点管——
 * 迁移期只允许存在一套焦点逻辑，否则两套互相 pause/play 就是“播到一半自己停”。
 */
public class ExoEngine {
    private boolean rebuiltDuringPrepare;

    /** 本次 prepare 是否因并行/普通数据源切换重建了底层播放器；Service据此重建MediaSession。 */
    public boolean consumeRebuiltDuringPrepare() {
        boolean v = rebuiltDuringPrepare;
        rebuiltDuringPrepare = false;
        return v;
    }

    /** 设置项（ui 里）：新版播放引擎开关，默认关，双引擎灰度 */
    public static final String PREF_KEY = "exo";

    public static boolean enabled(Context context) {
        return context != null
                && context.getSharedPreferences("ui", Context.MODE_PRIVATE).getBoolean(PREF_KEY, false);
    }

    public static void setEnabled(Context context, boolean on) {
        if (context == null) {
            return;
        }
        context.getSharedPreferences("ui", Context.MODE_PRIVATE).edit().putBoolean(PREF_KEY, on).apply();
    }

    /** 起播缓冲约 5 秒再出声：网络抖动时少一点“播一下就卡”。 */
    private static final int BUFFER_FOR_PLAYBACK_MS = 5000;
    private static final int BUFFER_MIN_MS = 10000;
    private static final int BUFFER_MAX_MS = 50000;

    /** 回调都在主线程触发（ExoPlayer 建在主线程，回调也回主线程） */
    public interface Listener {
        /** 首次进入 STATE_READY（准备完成、可以出声），带总时长 */
        void onEngineReady(int durationMs);

        /** 真正播到结尾（STATE_ENDED）。断流不会走这里，断流走 onEngineError */
        void onEngineEnded();

        /** 播放出错。ioError=true 表示网络/IO 类错误（断流） */
        void onEngineError(String errorName, boolean ioError);
    }

    private final Context context;
    private final Listener listener;
    private ExoPlayer player;
    private boolean readyOnce;
    private ParallelHttpDataSource.Factory parallelFactory;
    private String songId = "";
    private boolean builtParallel;

    public ExoEngine(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    private static String stateName(int state) {
        switch (state) {
            case Player.STATE_IDLE:
                return "IDLE";
            case Player.STATE_BUFFERING:
                return "BUFFERING";
            case Player.STATE_READY:
                return "READY";
            case Player.STATE_ENDED:
                return "ENDED";
            default:
                return "S" + state;
        }
    }

    private String stateNow() {
        return player == null ? "none" : stateName(player.getPlaybackState());
    }

    /** 给服务的心跳日志用 */
    public String state() {
        return stateNow();
    }

    /** URL 只记头和尾：够定位是哪个 CDN、又不把签名串整条写进日志 */
    private static String briefUrl(String url) {
        if (url == null) {
            return "null";
        }
        int cut = url.indexOf('?');
        String base = cut > 0 ? url.substring(0, cut) : url;
        if (base.length() > 70) {
            base = base.substring(0, 50) + "…" + base.substring(base.length() - 12);
        }
        return base + (cut > 0 ? "?…" : "");
    }

    private static Uri sourceUri(String url) {
        if (url == null || url.length() == 0) {
            return null;
        }
        // 本地缓存文件传进来的是绝对路径（旧引擎 MediaPlayer 直接吃路径），
        // ExoPlayer 需要 file:// URI，否则会被当成相对 URI。
        if (url.indexOf("://") > 0) {
            return Uri.parse(url);
        }
        return Uri.fromFile(new File(url));
    }

    /** 只有天翼云盘自己的 CDN 才用并行 Range；移动云盘/第三方任意 URL 走标准单连接 HTTP，避免不支持 Range 时首块后必失败。 */
    private static boolean wantsParallel(String url) {
        if (url == null) return false;
        try {
            Uri u = Uri.parse(url);
            String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(java.util.Locale.ROOT);
            if (!scheme.equals("http") && !scheme.equals("https")) return false;
            String h = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
            return h.contains("cloudcube") || h.equals("cloud.189.cn") || h.endsWith(".cloud.189.cn")
                    || h.contains("189.cn");
        } catch (Throwable t) {
            return false;
        }
    }

    private ExoPlayer build(boolean useParallel) {
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("User-Agent", PlayerService.DESKTOP_UA);
        headers.put("Referer", songId != null && songId.startsWith(CloudResolver.MCLOUD_ID_PREFIX)
                ? "https://yun.139.com/" : "https://cloud.189.cn/");
        androidx.media3.datasource.DataSource.Factory httpFactory;
        if (useParallel) {
            if (parallelFactory == null) {
                parallelFactory = new ParallelHttpDataSource.Factory(context, headers);
            }
            parallelFactory.setSongId(songId);
            // 天翼云盘 CDN 单连接限速约 50KB/s，交给并行 Range DataSource；
            httpFactory = parallelFactory;
        } else {
            // 9.19.20：移动云盘/普通 HTTP(S) 用系统标准 HTTP 数据源，支持 302、无 Range、任意 Content-Type。
            DefaultHttpDataSource.Factory plain = new DefaultHttpDataSource.Factory()
                    .setUserAgent(PlayerService.DESKTOP_UA)
                    .setDefaultRequestProperties(headers)
                    .setAllowCrossProtocolRedirects(true)
                    .setConnectTimeoutMs(15000)
                    .setReadTimeoutMs(20000);
            httpFactory = plain;
        }
        builtParallel = useParallel;
        // file:// 本地播放仍由 DefaultDataSource 自己处理
        DefaultDataSource.Factory dataSource = new DefaultDataSource.Factory(context, httpFactory);
        DefaultLoadControl loadControl = new DefaultLoadControl.Builder()
                .setBufferDurationsMs(BUFFER_MIN_MS, BUFFER_MAX_MS,
                        BUFFER_FOR_PLAYBACK_MS, BUFFER_FOR_PLAYBACK_MS)
                .setPrioritizeTimeOverSizeThresholds(true)
                .build();
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build();
        return new ExoPlayer.Builder(context)
                .setMediaSourceFactory(new DefaultMediaSourceFactory(dataSource))
                .setLoadControl(loadControl)
                // 第二个参数 false = handleAudioFocus=false：焦点交回 PlayerService 手写那套
                .setAudioAttributes(attrs, false)
                .setHandleAudioBecomingNoisy(false)
                .setWakeMode(C.WAKE_MODE_NETWORK)
                .build();
    }

    /** 换源并准备；autoPlay=true 时缓冲够了自动出声。metadata 用于通知栏/锁屏的媒体卡片。 */
    public void prepare(String url, boolean autoPlay, String title, String artist, byte[] artwork,
                        String songId) {
        Uri uri = sourceUri(url);
        if (uri == null) {
            throw new IllegalArgumentException("empty url");
        }
        this.songId = songId == null ? "" : songId;
        rebuiltDuringPrepare = false;
        if (parallelFactory != null) {
            parallelFactory.setSongId(this.songId);
        }
        boolean useParallel = wantsParallel(url);
        if (player != null && builtParallel != useParallel) {
            try { player.removeListener(playerListener); } catch (Throwable ignored) { }
            try { player.release(); } catch (Throwable ignored) { }
            player = null;
            rebuiltDuringPrepare = true;
        }
        Diag.log(context, "exo prepare " + briefUrl(url) + " autoplay=" + autoPlay
                + " artwork=" + (artwork == null ? 0 : artwork.length)
                + " songId=" + this.songId);
        if (player == null) {
            player = build(useParallel);
            player.addListener(playerListener);
            Diag.log(context, "exo built wakeMode=NETWORK buffer="
                    + BUFFER_FOR_PLAYBACK_MS + "ms focus=own parallel=" + useParallel);
        } else {
            player.stop();
            player.clearMediaItems();
            Diag.log(context, "exo reuse after stop state=" + stateNow());
        }
        readyOnce = false;
        androidx.media3.common.MediaMetadata.Builder meta =
                new androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(title == null ? "" : title)
                        .setArtist(artist == null ? "" : artist)
                        .setIsBrowsable(false)
                        .setIsPlayable(true);
        if (artwork != null && artwork.length > 0) {
            meta.setArtworkData(artwork,
                    androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER);
        }
        player.setMediaItem(new MediaItem.Builder()
                .setUri(uri)
                .setMediaMetadata(meta.build())
                .build());
        player.prepare();
        player.setPlayWhenReady(autoPlay);
        Diag.log(context, "exo prepare issued state=" + stateNow()
                + " pwrr=" + player.getPlayWhenReady());
    }

    /** 给 MediaSession 用：会话必须绑在这个 Player 上 */
    public ExoPlayer player() {
        return player;
    }

    public void play() {
        if (player != null) {
            Diag.log(context, "exo play requested pos=" + position() + " state=" + stateNow());
            player.play();
        }
    }

    public void pause() {
        if (player != null) {
            Diag.log(context, "exo pause requested pos=" + position() + " state=" + stateNow());
            player.pause();
        }
    }

    public void seekTo(int ms) {
        if (player != null) {
            Diag.log(context, "exo seek " + ms + " from=" + position() + " dur=" + duration());
            player.seekTo(Math.max(0, ms));
        }
    }

    public boolean isPlaying() {
        return player != null && player.isPlaying();
    }

    public int position() {
        if (player == null) {
            return 0;
        }
        long pos = player.getCurrentPosition();
        return (int) Math.max(0L, pos);
    }

    public int duration() {
        if (player == null) {
            return 0;
        }
        long dur = player.getDuration();
        if (dur == C.TIME_UNSET || dur <= 0) {
            return 0;
        }
        return (int) dur;
    }

    public void release() {
        readyOnce = false;
        if (player != null) {
            Diag.log(context, "exo release state=" + stateNow() + " pos=" + position());
            try {
                player.removeListener(playerListener);
            } catch (Exception ignored) {
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    private static String causeChain(Throwable t) {
        if (t == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        while (t != null && depth < 4) {
            sb.append(depth == 0 ? "" : " <- ").append(t.getClass().getSimpleName());
            if (t.getMessage() != null) {
                String msg = t.getMessage();
                sb.append("(").append(msg.length() > 120 ? msg.substring(0, 120) : msg).append(")");
            }
            t = t.getCause();
            depth++;
        }
        return sb.toString();
    }

    private final Player.Listener playerListener = new Player.Listener() {
        @Override
        public void onPlaybackStateChanged(int playbackState) {
            Diag.log(context, "exo state=" + stateName(playbackState)
                    + " pwrr=" + (player != null && player.getPlayWhenReady())
                    + " pos=" + position() + "/" + duration());
            if (playbackState == Player.STATE_READY) {
                if (!readyOnce) {
                    readyOnce = true;
                    listener.onEngineReady(duration());
                }
            } else if (playbackState == Player.STATE_ENDED) {
                listener.onEngineEnded();
            }
        }

        @Override
        public void onIsPlayingChanged(boolean isPlaying) {
            // 这条是排查“播到一半自己停”的关键：只在实际出声状态翻转时打一行
            Diag.log(context, "exo isPlaying=" + isPlaying
                    + " state=" + stateNow() + " pos=" + position() + "/" + duration());
        }

        @Override
        public void onPlayerError(PlaybackException error) {
            String name = error == null ? "null"
                    : PlaybackException.getErrorCodeName(error.errorCode);
            // Media3 把 IO/网络类错误编成 2xxx；断流映射到这些，交给服务按旧策略重试
            boolean ioError = error != null && error.errorCode >= 2000 && error.errorCode < 3000;
            Diag.log(context, "exo onPlayerError " + name
                    + " code=" + (error == null ? -1 : error.errorCode)
                    + " io=" + ioError
                    + " pos=" + position() + "/" + duration()
                    + " state=" + stateNow()
                    + " cause=" + causeChain(error == null ? null : error.getCause()));
            listener.onEngineError(name, ioError);
        }
    };
}
