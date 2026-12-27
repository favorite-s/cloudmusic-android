/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

import java.io.File;
import java.util.HashMap;
import java.util.Map;

public class PlayerService extends Service {

    public static int resumeSeekMs;
    /** 只有这首等于 resumeTitle 时才跳到 resumeSeekMs，避免别的歌从中间开始 */
    public static String resumeTitle = "";

    /** 服务是否还活着：活着说明正在放，不该再走“续播上次”的逻辑 */
    public static boolean alive() {
        return instance != null;
    }

    /** 主页取链明确失败且无可跳下一首时，让Service结束“正在重连”状态并释放过渡WakeLock。 */
    public static void abortReconnect(String message) {
        PlayerService s = instance;
        if (s != null) s.abortReconnectInternal(message);
    }

    /** 后台导航请求代次：新的起播/取消会让旧的异步解析失效。 */
    private int backgroundNavSeq;

    private void abortReconnectInternal(String message) {
        releaseTransitionWakeLock();
        prepared = false;
        wantsPlay = false;
        lastPlaying = false;
        resumeSeekMs = 0;
        resumeTitle = "";
        Diag.log(this, "abort reconnect: " + message);
        showNotification(message == null ? "播放失败，请重试" : message);
        publishState(false);
    }

    /**
     * Activity 不在时由服务独立导航：读取主页最近一次显示的播放队列（内部prefs），优先本地缓存文件，
     * 否则后台线程走原生 CloudResolver 取链，再沿用正常 startPlayback/通知/媒体会话。
     * 在线上传/试听的临时 local:online 暂不跨进程解析；随机模式随机挑其它项，顺序/单曲用队列顺序。
     */
    private void playAdjacentFromService(final boolean next) {
        final int seq = ++backgroundNavSeq;
        final String fromId = currentSongId == null ? "" : currentSongId;
        acquireTransitionWakeLock();
        new Thread(() -> {
            com.grok.cloudmusic.Song chosen = null;
            String chosenUrl = null;
            String lastError = "";
            try {
                android.content.SharedPreferences sp = getSharedPreferences("playback_queue", MODE_PRIVATE);
                org.json.JSONArray arr = new org.json.JSONArray(sp.getString("queue", "[]"));
                int len = arr.length();
                int idx = -1;
                for (int i = 0; i < len; i++) {
                    org.json.JSONObject o = arr.optJSONObject(i);
                    if (o != null && fromId.equals(o.optString("id", ""))) { idx = i; break; }
                }
                int mode = getSharedPreferences("playback", MODE_PRIVATE).getInt("mode", 0);
                int probes = Math.min(Math.max(0, len - 1), 16);
                java.util.Random rnd = new java.util.Random();
                for (int i = 1; i <= probes; i++) {
                    int cand;
                    if (mode == 1 && len > 1) {
                        cand = (Math.max(0, idx) + 1 + rnd.nextInt(len - 1)) % len;
                    } else if (idx < 0) {
                        cand = next ? i - 1 : len - i;
                    } else {
                        cand = ((idx + (next ? i : -i)) % len + len) % len;
                    }
                    org.json.JSONObject o = arr.optJSONObject(cand);
                    if (o == null) continue;
                    String id = o.optString("id", "");
                    String name = o.optString("name", "");
                    if (id.length() == 0 || name.length() == 0 || id.equals(fromId)) continue;
                    Song s = new Song(id, name, o.optLong("size", 0L));
                    File local = AudioCache.localFile(getApplicationContext(), s);
                    if (local != null && local.exists() && local.length() > 0) {
                        chosen = s;
                        chosenUrl = local.getAbsolutePath();
                        break;
                    }
                    if (id.startsWith("local:online:")) continue;
                    try {
                        String u = CloudResolver.resolve(getApplicationContext(), id);
                        if (u != null && u.length() > 0) {
                            chosen = s;
                            chosenUrl = u;
                            break;
                        }
                    } catch (Throwable t) {
                        lastError = t.getClass().getSimpleName();
                    }
                }
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName();
            }
            final Song fs = chosen;
            final String fu = chosenUrl;
            final String fe = lastError;
            saveHandler.post(() -> {
                if (seq != backgroundNavSeq) return;
                if (fs == null || fu == null || fu.length() == 0) {
                    releaseTransitionWakeLock();
                    abortReconnectInternal("后台没有可播放的下一首");
                    return;
                }
                Diag.log(PlayerService.this, "background nav " + (next ? "next" : "prev")
                        + " -> " + fs.name + (fe.length() > 0 ? " skippedErr=" + fe : ""));
                currentSongId = fs.id;
                title = fs.name;
                userPaused = false;
                startPlayback(fu, fs.name);
            });
        }, "service-nav").start();
    }
    private boolean userPaused;
    private boolean wantsPlay;
    private boolean focusLost;
    private boolean focusPermanent;
    private final Runnable focusResume = new Runnable() {
        @Override
        public void run() {
            try {
                if (!focusPermanent && focusLost && wantsPlay && !userPaused
                        && hasEngine() && prepared && !enginePlaying()) {
                    engineStart();
                    showNotification("播放中");
                    publishState(true);
                    focusLost = false;
                }
            } catch (Exception ignored) {
            }
        }
    };
    private android.net.wifi.WifiManager.WifiLock wifiLock;
    /**
     * 切歌过渡期（本首播完 → 下一首起播）保住 CPU：
     * ExoPlayer 的 WAKE_MODE_NETWORK 只在自己播放中持有，STATE_ENDED 一释放，
     * 息屏时整台机器就睡了，主线程（心跳、WebView 取直链的回调、重试定时器）全停住，
     * 自动下一首就卡到亮屏才继续（2026-12-14 08:27 日志实测）。
     */
    private android.os.PowerManager.WakeLock transitionWakeLock;
    private final android.os.Handler watchdog = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable watchdogTick = new Runnable() {
        int stuck;
        @Override
        public void run() {
            try {
                if (prepared && wantsPlay && !userPaused && hasEngine() && !enginePlaying()) {
                    stuck++;
                    if (stuck == 3) {
                        Diag.log(PlayerService.this, "watchdog: not playing 6s, keep paused (no auto start)");
                        stuck = 0;
                    }
                } else {
                    stuck = 0;
                }
                syncPlaybackState();
            } catch (Exception ignored) {
            }
            watchdog.postDelayed(this, 2000);
        }
    };

    /**
     * 状态对齐：从通知栏卡片/锁屏/耳机按键暂停或继续时，走的是系统媒体会话，
     * 不经过我们的 togglePause，界面上的播放键就会滞后。
     * 这里每 2 秒比对一次真实状态，变了就补发一次广播（缓冲中不参与，避免“缓冲瞬间”来回闪）。
     */
    private void syncPlaybackState() {
        if (!prepared || !hasEngine()) {
            return;
        }
        if (exo != null && "BUFFERING".equals(exo.state())) {
            return;
        }
        boolean playing = enginePlaying();
        if (playing == lastPublishedPlaying) {
            return;
        }
        Diag.log(this, "state sync playing=" + playing);
        publishState(playing);
        showNotification(playing ? "播放中" : "已暂停");
    }
    private final android.os.Handler saveHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable saveTicker = new Runnable() {
        int ticks;

        @Override
        public void run() {
            saveProgress();
            ticks++;
            if (ticks % 3 == 0) {
                // 每约 9 秒一行心跳：出问题时能看清“停住/自己暂停”的那一刻服务里各标志是什么状态
                Diag.log(PlayerService.this, "hb " + engineName()
                        + " state=" + engineState()
                        + " pos=" + enginePosition() + "/" + engineDuration()
                        + " playing=" + enginePlaying()
                        + " prepared=" + prepared + " wantsPlay=" + wantsPlay
                        + " userPaused=" + userPaused + " focusLost=" + focusLost
                        + " retry=" + completionRetry);
            }
            // 快播完时补一次下一首直链预取（息屏后小米约 8 秒就会冻结音频 App，播完再取来不及）
            if (prepared && wantsPlay && !userPaused
                    && (MainActivity.playMode() == 0 || MainActivity.playMode() == 1)) {
                int dur = engineDuration();
                int pos = enginePosition();
                if (dur > 0 && pos > 0 && dur - pos > 0 && dur - pos <= 25000) {
                    MainActivity host = MainActivity.current;
                    if (host != null) {
                        host.prefetchNextForAuto();
                    }
                }
            }
            saveHandler.postDelayed(this, 3000);
        }
    };

    public static PlayerService instance;
    public static final String ACTION_PLAY = "com.grok.cloudmusic.PLAY";
    public static final String ACTION_PAUSE = "com.grok.cloudmusic.PAUSE";
    public static final String ACTION_STOP = "com.grok.cloudmusic.STOP";
    public static final String ACTION_STATE_CHANGED = "com.grok.cloudmusic.STATE_CHANGED";
    public static final String ACTION_TRACK_ENDED = "com.grok.cloudmusic.TRACK_ENDED";
    public static final String ACTION_TRACK_FAILED = "com.grok.cloudmusic.TRACK_FAILED";
    public static final String ACTION_TRACK_STARTED = "com.grok.cloudmusic.TRACK_STARTED";
    public static final String ACTION_PREV = "com.grok.cloudmusic.PREV";
    public static final String ACTION_NEXT = "com.grok.cloudmusic.NEXT";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SONG_ID = "songId";
    public static final String EXTRA_PLAYING = "isPlaying";
    /** 断流重试/刷新直链恢复用：保留用户暂停意图，不当作“手动点上一首/下一首/点歌”。 */
    public static final String EXTRA_KEEP_PAUSE = "keepPause";

    static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";

    private static final String CHANNEL_ID = "cloudmusic_play";
    private static final int NOTIF_ID = 1;

    private MediaPlayer player;
    /** 新引擎（设置里的“新版播放引擎”，见 {@link ExoEngine}）：非 null 时所有播放控制都走它 */
    private ExoEngine exo;
    /** 系统媒体会话：让通知栏/锁屏显示成媒体卡片，并接管耳机按键 */
    private androidx.media3.session.MediaSession mediaSession;
    /** 旧 MediaPlayer 引擎的系统媒体会话：让 HyperOS 也把通知渲染成原生媒体卡片 */
    private MediaSession legacySession;
    /** 原生媒体卡片需要 Bitmap 封面；按歌曲缓存，换歌时重建 */
    private Bitmap legacyArtwork;
    private String legacyArtworkSongId = "";
    private long legacyArtworkAt;
    private boolean legacyMetaHasArt;
    private String legacyMetaTitle = "";
    private String legacyMetaArtist = "";
    private String legacyMetaSongId = "";
    private long legacyMetaDuration = -1L;
    /** 连续无法播放的歌曲数：自动跳到下一首，连续多首失败时停止，避免无限跳歌 */
    private static final int MAX_CONSECUTIVE_FAILURES = 5;
    private int consecutiveFailures;
    private boolean autoSkipPending;
    /** 上一次起播的“歌 id|歌名”：换歌才重置重试计数，同一首的刷新重试不重置 */
    private String lastPlaybackKey = "";
    /** 系统媒体卡片上的收藏按钮（PlaybackState CustomAction；HyperOS 可能默认隐藏） */
    private static final String CARD_ACTION_FAVORITE = "com.grok.cloudmusic.action.CARD_FAVORITE";
    private static final String CARD_ACTION_MODE = "com.grok.cloudmusic.action.CARD_MODE";
    /** 当前歌 id：通知栏卡片的封面从这里找 */
    private String currentSongId;
    /** 每次起播自增：断流延迟重试前用它确认“这期间用户没切别的歌” */
    private int playbackToken;
    /** ExoPlayer 只能在主线程访问，非主线程读位置/状态时返回这里的缓存值 */
    private volatile int lastPosition;
    private volatile int lastDuration;
    private volatile boolean lastPlaying;
    /** 最近一次广播出去的播放状态：用来和真实状态比对，做“外部暂停后补一次对齐” */
    private boolean lastPublishedPlaying;
    private boolean prepared;
    private String title = "云盘音乐";
    private String currentUrl;
    private int completionRetry;
    private long lastCompletionRetryMs;
    private boolean mediaRetryPending;
    private String notificationStateText = "播放中";
    private String lastNotificationTitle = "";
    private String statusLyricSongId;
    private long statusLyricStamp = -1L;
    private String statusOffsetSongId;
    private long statusOffsetStamp = -1L;
    private int statusLyricOffset;
    private int[] statusLyricTimes;
    private String[] statusLyricTexts;
    private final Handler mediaTickerHandler = new Handler(Looper.getMainLooper());
    private final Runnable mediaTickerTick = new Runnable() {
        @Override
        public void run() {
            if (!prepared) {
                return;
            }
            try {
                // 10.2.17：恢复后已稳定播放超过10秒，重置本轮重试/连续失败预算；以后偶发瞬断仍有完整恢复机会。
                if (enginePlaying() && lastCompletionRetryMs > 0
                        && System.currentTimeMillis() - lastCompletionRetryMs > 10000L) {
                    Diag.log(PlayerService.this, "playback stable -> reset retry budget");
                    completionRetry = 0;
                    consecutiveFailures = 0;
                    lastCompletionRetryMs = 0L;
                }
                updateLegacyMediaSession();
                String display = notificationTitle();
                if (!display.equals(lastNotificationTitle)) {
                    lastNotificationTitle = display;
                    showNotification(notificationStateText);
                }
            } catch (Throwable ignored) {
            }
            mediaTickerHandler.postDelayed(this, enginePlaying() ? 500L : 1500L);
        }
    };
    /** 起播请求时刻：用来记“从点击到出声”的耗时，方便对比新旧引擎 */
    private long prepareStartedAt;

    /** 从暂停/焦点丢失恢复播放前重新申请音频焦点；被别的应用占着时不要直接叠着出声。 */
    private boolean requestAudioFocusNow() {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) {
                return false;
            }
            int r = am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
            Diag.log(this, "requestFocus resume ok=" + (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED));
            return r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    private final AudioManager.OnAudioFocusChangeListener focusListener = new AudioManager.OnAudioFocusChangeListener() {
        @Override
        public void onAudioFocusChange(int focusChange) {
            Diag.log(PlayerService.this, "audioFocus " + focusChange);
            if (!prepared || !hasEngine()) {
                return;
            }
            try {
                if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                        || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    focusLost = true;
                    focusPermanent = focusChange == AudioManager.AUDIOFOCUS_LOSS;
                    if (enginePlaying()) {
                        enginePause();
                        showNotification("已暂停");
                        publishState(false);
                    }
                    // 不再自动续播
                } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN) {
                    try {
                        player.setVolume(1f, 1f);
                    } catch (Exception ignored) {
                    }
                    focusPermanent = false;
                    focusLost = false;
                    // 不自动 start：交给用户/界面，避免系统焦点来回切换时播放状态反复跳
                }
            } catch (IllegalStateException ignored) {
            }
        }
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private final Runnable idleStop = new Runnable() {
        @Override
        public void run() {
            if (!prepared) {
                stopPlayback();
            }
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        Diag.log(this, "service onCreate engine=" + (ExoEngine.enabled(this) ? "exo" : "mp"));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel();
        // 用户/系统的新动作优先于上一首失败后的自动跳歌等待
        autoSkipPending = false;
        if (intent == null) {
            ensureForeground("云盘音乐");
            stopPlayback();
            return START_NOT_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_STOP.equals(action)) {
            ensureForeground("停止");
            stopPlayback();
            return START_NOT_STICKY;
        }
        if (ACTION_PAUSE.equals(action)) {
            ensureForeground(title);
            togglePause();
            return START_NOT_STICKY;
        }
        if (ACTION_NEXT.equals(action)) {
            ensureForeground(title);
            MainActivity next = MainActivity.current;
            if (next != null) {
                next.playNextPublic();
            } else {
                playAdjacentFromService(true);
            }
            return START_NOT_STICKY;
        }
        if (ACTION_PREV.equals(action)) {
            ensureForeground(title);
            MainActivity prev = MainActivity.current;
            if (prev != null) {
                prev.playPrevPublic();
            } else {
                playAdjacentFromService(false);
            }
            return START_NOT_STICKY;
        }
        String url = intent.getStringExtra(EXTRA_URL);
        String incoming = intent.getStringExtra(EXTRA_TITLE);
        String incomingId = intent.getStringExtra(EXTRA_SONG_ID);
        // 9.19.23：每个起播请求都覆盖 songId；无 ID 的新请求必须清空，不能继承上一首导致重试解析/播放错歌。
        currentSongId = incomingId == null ? "" : incomingId;
        if (incoming != null && incoming.length() > 0) {
            title = incoming;
        }
        ensureForeground(title);
        if (url != null && url.length() > 0) {
            // 点上一首/下一首（或主页点歌）是明确的“开始播放”请求：
            // 清掉上一首暂停时留下的 userPaused，否则新歌 buffering 完 onPrepared 会继续停在暂停态。
            // 断流重试/刷新直链用 EXTRA_KEEP_PAUSE=true，保留暂停意图（暂停中恢复完仍暂停）。
            if (!intent.getBooleanExtra(EXTRA_KEEP_PAUSE, false)) {
                userPaused = false;
                wantsPlay = true;
            }
            startPlayback(url, title);
        }
        return START_NOT_STICKY;
    }

    private void startPlayback(String url, String songTitle) {
        backgroundNavSeq++;
        Diag.log(this, "startPlayback engine=" + (ExoEngine.enabled(this) ? "exo" : "mp")
                + " title=" + songTitle
                + " url=" + (url == null ? "null" : url.substring(0, Math.min(50, url.length()))));
        title = songTitle;
        currentUrl = url;
        String playbackKey = (currentSongId == null ? "" : currentSongId)
                + "|" + (songTitle == null ? "" : songTitle);
        if (!playbackKey.equals(lastPlaybackKey)) {
            lastPlaybackKey = playbackKey;
            completionRetry = 0;
            lastCompletionRetryMs = 0;
            consecutiveFailures = 0;
        }
        prepared = false;
        wantsPlay = true;
        autoSkipPending = false;
        prepareStartedAt = System.currentTimeMillis();
        playbackToken++;
        mediaRetryPending = false;
        lastPosition = 0;
        lastDuration = 0;
        if (ExoEngine.enabled(this)) {
            // 双引擎灰度：新分支只走 ExoPlayer，旧 MediaPlayer 那条路完全不碰
            releaseLegacySession();
            releaseLegacy();
            if (startPlaybackExo(url)) {
                return;
            }
            Diag.log(this, "exo unavailable, fall back to MediaPlayer");
        }
        releaseExo();
        ensureLegacySession();
        if (player != null) {
            try {
                player.reset();
            } catch (Exception ignored) {
                player.release();
                player = null;
            }
        }
        if (player == null) {
            player = new MediaPlayer();
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer mp) {
                    releaseTransitionWakeLock();
                    Diag.log(PlayerService.this, "prepared title=" + title + " dur=" + mp.getDuration()
                            + " in " + (System.currentTimeMillis() - prepareStartedAt) + "ms");
                    mediaRetryPending = false;
                    autoSkipPending = false;
                    prepared = true;
                    boolean stayPaused = userPaused;
                    wantsPlay = !stayPaused;
                    focusLost = false;
                    acquireWifiLock();
                    AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
                    if (am != null) {
                        am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
                        Diag.log(PlayerService.this, "requestFocus ok=" + true);
                    }
                    if (!stayPaused) {
                        mp.start();
                        userPaused = false;
                    } else {
                        // 缓冲期间用户按了暂停：prepared 后保持暂停，不能自动 start
                        Diag.log(PlayerService.this, "prepared while pause requested -> stay paused");
                    }
                    saveHandler.removeCallbacks(idleStop);
                    if (resumeSeekMs > 0 && resumeTitle != null && resumeTitle.length() > 0
                            && resumeTitle.equals(title)) {
                        try {
                            mp.seekTo(resumeSeekMs);
                            Diag.log(PlayerService.this, "resume seek " + resumeSeekMs);
                        } catch (Exception ignored) {
                        }
                    }
                    resumeSeekMs = 0;
                    resumeTitle = "";
                    showNotification(stayPaused ? "已暂停" : "播放中");
                    saveHandler.removeCallbacks(saveTicker);
                    saveHandler.postDelayed(saveTicker, 3000);
                    watchdog.removeCallbacks(watchdogTick);
                    watchdog.postDelayed(watchdogTick, 3000);
                    publishState(!stayPaused);
                    startMediaTicker();                }
            });
            player.setOnCompletionListener(new MediaPlayer.OnCompletionListener() {
                @Override
                public void onCompletion(MediaPlayer mp) {
                    // 判断是否真的放到结尾：流式播放断流时 MediaPlayer 也会回调 onCompletion，
                    // 之前会误以为播完而自动切歌，表现为“播到一半自己暂停/换歌”。
                    int duration = 0;
                    int position = 0;
                    try {
                        duration = mp.getDuration();
                        position = mp.getCurrentPosition();
                    } catch (Exception ignored) {
                    }
                    boolean reallyEnded = duration <= 0 || position >= duration - 2500;
                    Diag.log(PlayerService.this, "completion pos=" + position + "/" + duration + " ended=" + reallyEnded);
                    if (!reallyEnded && currentUrl != null && currentUrl.length() > 0) {
                        // 流式播放中途被掐断时 MediaPlayer 也会回调 onCompletion。
                        // 不能再用旧 URL 从 0 重开：旧链接可能已过期，而且用户会听到“突然从头播放”。
                        // 统一走“从当前位置续播 + 刷新直链”，见 scheduleMediaRetry。
                        scheduleMediaRetry(position, "completion");
                        return;
                    }
                    onTrackEndedConfirmed();
                }
            });
            player.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer mp, int what, int extra) {
                    Diag.log(PlayerService.this, "mediaError what=" + what + " extra=" + extra);
                    int position = 0;
                    try {
                        position = mp.getCurrentPosition();
                    } catch (Exception ignored) {
                    }
                    if (position <= 0) {
                        position = lastPosition;
                    }
                    if (position <= 0) {
                        position = Math.max(0, resumeSeekMs);
                    }
                    scheduleMediaRetry(position, "error " + what + "/" + extra);
                    return true;
                }
            });
        }
        player.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
        player.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
        try {
            java.lang.reflect.Method m = android.media.MediaPlayer.class
                    .getMethod("setBufferSizeInBytes", int.class);
            m.invoke(player, 6 * 1024 * 1024);
        } catch (Throwable ignored) {
        }
        acquireWifiLock();
        Map<String, String> headers = new HashMap<String, String>();
        headers.put("User-Agent", DESKTOP_UA);
        headers.put("Referer", (currentSongId != null && currentSongId.startsWith(CloudResolver.MCLOUD_ID_PREFIX))
                ? "https://yun.139.com/" : "https://cloud.189.cn/");
        try {
            if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                // 9.19.20：旧 MediaPlayer 也必须真正带上 UA/Referer（之前构造了 headers 却没用）。
                player.setDataSource(this, android.net.Uri.parse(url), headers);
            } else {
                player.setDataSource(url);
            }
            player.prepareAsync();
            showNotification("缓冲中");
        } catch (Exception e) {
            showNotification("无法打开音频");
        }
    }

    private void togglePause() {
        Diag.log(this, "togglePause engine=" + engineName()
                + " playing=" + (hasEngine() && prepared && enginePlaying())
                + " pos=" + (hasEngine() ? enginePosition() : 0)
                + "/" + (hasEngine() ? engineDuration() : 0));
        saveProgress();
        if (!hasEngine() || !prepared) {
            if (hasEngine()) {
                // 缓冲/准备阶段也允许“暂停意图”：准备完成后不要自动起播；再按一次恢复待播。
                boolean wantPause = !userPaused;
                userPaused = wantPause;
                wantsPlay = !wantPause;
                try {
                    if (wantPause) {
                        if (exo != null) {
                            exo.pause();
                        } else if (player != null) {
                            player.pause();
                        }
                    }
                } catch (Throwable ignored) {
                }
                Diag.log(this, "togglePause preparing -> " + (wantPause ? "paused intent" : "play intent"));
                showNotification(wantPause ? "已暂停" : "缓冲中");
                publishState(false);
            } else {
                Diag.log(this, "togglePause ignored hasEngine=" + hasEngine() + " prepared=" + prepared);
            }
            return;
        }
        try {
            if (enginePlaying()) {
                userPaused = true;
                wantsPlay = false;
                watchdog.removeCallbacks(focusResume);
                enginePause();
                Diag.log(this, "togglePause -> paused");
                showNotification("已暂停");
                publishState(false);
            } else {
                if (!requestAudioFocusNow()) {
                    Diag.log(this, "togglePause resume denied by audio focus");
                    showNotification("其他应用正在播放");
                    publishState(false);
                    return;
                }
                focusLost = false;
                userPaused = false;
                wantsPlay = true;
                engineStart();
                Diag.log(this, "togglePause -> playing");
                showNotification("播放中");
                publishState(true);
            }
        } catch (IllegalStateException e) {
            Diag.log(this, "togglePause failed " + e);
            showNotification("播放器未就绪");
        }
    }

    // ======================= 引擎分派：旧 MediaPlayer / 新 ExoPlayer =======================

    private boolean hasEngine() {
        return exo != null || player != null;
    }

    private String engineName() {
        return exo != null ? "exo" : "mp";
    }

    private String engineState() {
        if (exo != null) {
            return exo.state();
        }
        if (player == null) {
            return "none";
        }
        try {
            return player.isPlaying() ? "PLAYING" : "READY";
        } catch (Exception e) {
            return "?";
        }
    }

    private boolean enginePlaying() {
        if (exo != null) {
            try {
                boolean playing = exo.isPlaying();
                lastPlaying = playing;
                return playing;
            } catch (Exception e) {
                return false;
            }
        }
        try {
            return player != null && player.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    private int enginePosition() {
        if (exo != null) {
            int pos = exo.position();
            lastPosition = pos;
            return pos;
        }
        try {
            int pos = player == null ? 0 : player.getCurrentPosition();
            if (pos >= 0) {
                lastPosition = pos;
            }
            return pos;
        } catch (Exception e) {
            return lastPosition;
        }
    }

    /** 可能被非主线程调用时的安全读法：Exo 不给跨线程碰，只回缓存值 */
    private int safePosition() {
        if (exo != null && !onMainThread()) {
            return lastPosition;
        }
        return enginePosition();
    }

    private int engineDuration() {
        if (exo != null) {
            int dur = exo.duration();
            lastDuration = dur;
            return dur;
        }
        try {
            return player == null ? 0 : player.getDuration();
        } catch (Exception e) {
            return 0;
        }
    }

    private void enginePause() {
        if (exo != null) {
            exo.pause();
        } else if (player != null) {
            player.pause();
        }
        lastPlaying = false;
    }

    private void engineStart() {
        if (exo != null) {
            exo.play();
        } else if (player != null) {
            player.start();
        }
    }

    private void engineSeekTo(int ms) {
        if (exo != null) {
            exo.seekTo(ms);
        } else if (player != null) {
            try {
                player.seekTo(ms);
            } catch (Exception ignored) {
            }
        }
        lastPosition = Math.max(0, ms);
    }

    private void releaseExo() {
        releaseMediaSession();
        if (exo != null) {
            exo.release();
            exo = null;
        }
        lastPlaying = false;
    }

    private void releaseLegacy() {
        if (player != null) {
            try {
                player.reset();
            } catch (Exception ignored) {
                try {
                    player.release();
                } catch (Exception ignored2) {
                }
            }
            try {
                player.release();
            } catch (Exception ignored) {
            }
            player = null;
        }
    }

    /** 新引擎起播；返回 false 表示建不起来（比如机型不支持），调用方回退旧引擎 */
    private boolean startPlaybackExo(String url) {
        Diag.log(this, "exo startPlayback token=" + playbackToken
                + " url=" + (url == null ? "null" : url.substring(0, Math.min(50, url.length()))));
        acquireWifiLock();
        try {
            if (exo == null) {
                exo = new ExoEngine(this, exoListener);
            }
            lastPosition = 0;
            lastDuration = 0;
            // 9.19.20：断流重试/刷新直链保留暂停意图；暂停中不能因为缓冲完成就自己出声。
            exo.prepare(url, !userPaused, cardTitle(), cardArtist(), cardArtwork(), currentSongId);
            // 并行/普通源切换会重建底层ExoPlayer；旧MediaSession仍绑已释放实例，必须先释放再重建。
            if (exo.consumeRebuiltDuringPrepare()) releaseMediaSession();
            ensureMediaSession();
            showNotification("缓冲中");
            return true;
        } catch (Throwable t) {
            Diag.log(this, "exo prepare failed " + t);
            releaseExo();
            return false;
        }
    }

    // ======================= 通知栏的媒体卡片 =======================

    /**
     * 通知栏卡片的「歌手 / 歌名」：原始名一般是 "歌手 - 歌名.mp3"，
     * 这里拆成两段再各自交给系统，免得标题里同时又出现歌手又带扩展名。
     */
    private String[] cardParts() {
        String raw = title == null ? "" : title;
        if (raw.length() == 0) {
            return new String[]{"", "云盘音乐"};
        }
        if (Organize.enabled(this)) {
            raw = SongName.clean(raw);
        }
        int dot = raw.lastIndexOf('.');
        if (dot > 0 && raw.length() - dot <= 6) {
            raw = raw.substring(0, dot);
        }
        int dash = raw.indexOf(" - ");
        if (dash > 0) {
            return new String[]{raw.substring(0, dash).trim(), raw.substring(dash + 3).trim()};
        }
        // 兼容 "歌手-歌名" 这种不带空格的写法，避免卡片第二行空掉
        dash = raw.indexOf('-');
        if (dash > 0) {
            return new String[]{raw.substring(0, dash).trim(), raw.substring(dash + 1).trim()};
        }
        return new String[]{"", raw.trim()};
    }

    /** 通知栏/锁屏显示的标题 */
    private String cardTitle() {
        return cardParts()[1];
    }

    /** 通知栏/锁屏显示的歌手 */
    private String cardArtist() {
        return cardParts()[0];
    }

    /** 封面：直接读账号目录 accounts/<key>/cover/<id>.img，读不到就让系统用图标 */
    private byte[] cardArtwork() {
        String id = currentSongId;
        if (id == null || id.length() == 0) {
            return null;
        }
        java.io.FileInputStream in = null;
        try {
            java.io.File file = new java.io.File(AccountScope.coverDir(this),
                    id.replaceAll("[^A-Za-z0-9._-]", "_") + ".img");
            if (!file.exists() || file.length() <= 0 || file.length() > 4 * 1024 * 1024) {
                return null;
            }
            byte[] buffer = new byte[(int) file.length()];
            in = new java.io.FileInputStream(file);
            int offset = 0;
            while (offset < buffer.length) {
                int read = in.read(buffer, offset, buffer.length - offset);
                if (read <= 0) {
                    break;
                }
                offset += read;
            }
            return offset == buffer.length ? buffer : null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    /** ExoPlayer 的 Media3 会话；旧 MediaPlayer 用下面独立的平台 MediaSession */
    private void ensureMediaSession() {
        if (mediaSession != null || exo == null || exo.player() == null) {
            return;
        }
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent content = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            mediaSession = new androidx.media3.session.MediaSession.Builder(this, sessionPlayer())
                    .setId("cloudmusic")
                    .setSessionActivity(content)
                    .build();
            Diag.log(this, "mediaSession created");
        } catch (Throwable t) {
            Diag.log(this, "mediaSession create failed " + t);
        }
    }

    /**
     * 给系统媒体卡片用的 Player 视图。
     *
     * <p>卡片上的按钮是跟着「会话上报的可用命令」画的，而 ExoPlayer 里只挂了一首歌
     * （hasNext / hasPrevious 都是 false），于是系统只画了上一首、没有下一首。
     * 这里用 ForwardingPlayer 声明“有上一首/下一首”，并把这两个命令转给我们自己的切歌链，
     * 播放列表本身不动，自动下一首仍然只有 onTrackEndedConfirmed() 那一条触发路径。
     */
    @androidx.media3.common.util.UnstableApi
    private androidx.media3.common.Player sessionPlayer() {
        return new androidx.media3.common.ForwardingPlayer(exo.player()) {
            @Override
            public androidx.media3.common.Player.Commands getAvailableCommands() {
                // 系统媒体卡片是照这个命令集合画按钮的：把上一首/下一首加进去，卡片才会出现这两个键
                return super.getAvailableCommands().buildUpon()
                        .add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT)
                        .add(androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                        .add(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS)
                        .add(androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                        .build();
            }

            @Override
            public boolean isCommandAvailable(int command) {
                if (command == androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT
                        || command == androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
                        || command == androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS
                        || command == androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM) {
                    return true;
                }
                return super.isCommandAvailable(command);
            }

            @Override
            public boolean hasNextMediaItem() {
                return true;
            }

            @Override
            public boolean hasPreviousMediaItem() {
                return true;
            }

            @Override
            public void seekToNext() {
                sessionSkip(true);
            }

            @Override
            public void seekToNextMediaItem() {
                sessionSkip(true);
            }

            @Override
            public void seekToPrevious() {
                sessionSkip(false);
            }

            @Override
            public void seekToPreviousMediaItem() {
                sessionSkip(false);
            }

            @Override
            public void play() {
                // 锁屏/通知媒体卡的外部播放暂停也要更新Service意图，否则READY后可能覆盖暂停。
                userPaused = false;
                wantsPlay = true;
                super.play();
                publishState(true);
            }

            @Override
            public void pause() {
                userPaused = true;
                wantsPlay = false;
                super.pause();
                publishState(false);
            }
        };
    }

    /** 通知栏/锁屏/耳机按上下一首：转给主页那条唯一链 */
    private void sessionSkip(boolean next) {
        Diag.log(this, "session skip " + (next ? "next" : "prev"));
        MainActivity host = MainActivity.current;
        if (host == null) {
            playAdjacentFromService(next);
            return;
        }
        if (next) {
            host.playNextPublic();
        } else {
            host.playPrevPublic();
        }
    }

    private void releaseMediaSession() {
        if (mediaSession != null) {
            Diag.log(this, "mediaSession release");
            try {
                mediaSession.release();
            } catch (Throwable ignored) {
            }
            mediaSession = null;
        }
    }

    // ======================= 旧 MediaPlayer 引擎的系统媒体卡片 =======================

    /**
     * 给 MediaPlayer 建平台 MediaSession：Android 13+ / HyperOS 会据此把通知渲染成
     * 原生媒体卡片（封面、标题=当前歌词、歌名·歌手、进度、上一首/播放暂停/下一首、投屏）。
     * 这样旧引擎也能有和参考图接近的卡片，而不是普通通知。
     */
    private void ensureLegacySession() {
        if (legacySession != null) {
            return;
        }
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent activity = PendingIntent.getActivity(this, 0, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            legacySession = new MediaSession(this, "cloudmusic-mp");
            legacySession.setCallback(legacySessionCallback, new Handler(Looper.getMainLooper()));
            legacySession.setSessionActivity(activity);
            legacySession.setActive(true);
            Diag.log(this, "legacy mediaSession created");
        } catch (Throwable t) {
            Diag.log(this, "legacy mediaSession create failed " + t);
            legacySession = null;
        }
    }

    private void releaseLegacySession() {
        if (legacySession != null) {
            Diag.log(this, "legacy mediaSession release");
            try {
                legacySession.setActive(false);
            } catch (Throwable ignored) {
            }
            try {
                legacySession.release();
            } catch (Throwable ignored) {
            }
            legacySession = null;
        }
        legacyArtwork = null;
        legacyArtworkSongId = "";
        legacyArtworkAt = 0L;
        legacyMetaHasArt = false;
        legacyMetaTitle = "";
        legacyMetaArtist = "";
        legacyMetaSongId = "";
        legacyMetaDuration = -1L;
    }

    private boolean legacySessionActive() {
        return legacySession != null && exo == null;
    }

    private final MediaSession.Callback legacySessionCallback = new MediaSession.Callback() {
        @Override
        public void onPlay() {
            Diag.log(PlayerService.this, "legacy session onPlay prepared=" + prepared);
            if (prepared && hasEngine()) {
                if (!enginePlaying()) {
                    togglePause();
                }
            } else {
                MainActivity host = MainActivity.current;
                if (host != null) {
                    host.playCurrentPublic();
                }
            }
        }

        @Override
        public void onPause() {
            Diag.log(PlayerService.this, "legacy session onPause");
            if (prepared && hasEngine() && enginePlaying()) {
                togglePause();
            }
        }

        @Override
        public void onSkipToNext() {
            sessionSkip(true);
        }

        @Override
        public void onSkipToPrevious() {
            sessionSkip(false);
        }

        @Override
        public void onSeekTo(long pos) {
            Diag.log(PlayerService.this, "legacy session seek " + pos);
            PlayerService.seekTo((int) Math.max(0L, Math.min(Integer.MAX_VALUE, pos)));
            mediaTickerHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    updateLegacyMediaSession();
                }
            }, 250L);
        }

        @Override
        public void onStop() {
            Diag.log(PlayerService.this, "legacy session stop");
            stopPlayback();
        }

        @Override
        public void onCustomAction(String action, android.os.Bundle extras) {
            Diag.log(PlayerService.this, "legacy session custom " + action);
            if (CARD_ACTION_FAVORITE.equals(action)) {
                toggleCardFavorite();
            } else if (CARD_ACTION_MODE.equals(action)) {
                cyclePlayModeFromCard();
            }
        }
    };

    /**
     * 通知卡片的文字：有歌词时主标题显示当前歌词、副标题显示「歌名 · 歌手」；
     * 没有歌词时主标题回落歌名、副标题显示歌手。和参考图的“歌词大标题 + 专辑/歌手小字”一致。
     */
    private String[] legacyCardTexts() {
        String song = cardTitle();
        if (song == null) {
            song = "";
        }
        String artist = cardArtist();
        if (artist == null) {
            artist = "";
        }
        String lyric = currentStatusLyric();
        if (lyric != null && lyric.length() > 0) {
            String sub;
            if (song.length() > 0 && artist.length() > 0) {
                sub = song + " · " + artist;
            } else if (song.length() > 0) {
                sub = song;
            } else {
                sub = artist;
            }
            return new String[]{lyric, sub};
        }
        if (song.length() == 0) {
            song = "云盘音乐";
        }
        return new String[]{song, artist};
    }

    private String notificationTitle() {
        if (legacySessionActive()) {
            return legacyCardTexts()[0];
        }
        String song = cardTitle();
        return song == null || song.length() == 0 ? "云盘音乐" : song;
    }

    private String notificationText() {
        if (legacySessionActive()) {
            return legacyCardTexts()[1];
        }
        String artist = cardArtist();
        return artist == null || artist.length() == 0 ? notificationStateText : artist;
    }

    /** 读 files/cover/<id>.img 并解码成 Bitmap；文件还没写好时每 5 秒重试一次 */
    private Bitmap legacyArtworkBitmap() {
        String id = currentSongId == null ? "" : currentSongId;
        if (id.equals(legacyArtworkSongId) && legacyArtwork != null) {
            return legacyArtwork;
        }
        long now = SystemClock.elapsedRealtime();
        if (id.equals(legacyArtworkSongId) && legacyArtwork == null && now - legacyArtworkAt < 5000L) {
            return null;
        }
        legacyArtworkAt = now;
        legacyArtworkSongId = id;
        byte[] bytes = cardArtwork();
        Bitmap bitmap = null;
        if (bytes != null && bytes.length > 0) {
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
                int sample = 1;
                int maxSide = Math.max(bounds.outWidth, bounds.outHeight);
                while (maxSide / sample > 1024) {
                    sample *= 2;
                }
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = sample;
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
            } catch (Throwable ignored) {
            }
        }
        legacyArtwork = bitmap;
        return bitmap;
    }

    /** 把当前歌名/歌词/歌手/封面/进度同步给系统媒体卡片 */
    private void updateLegacyMediaSession() {
        if (!legacySessionActive()) {
            return;
        }
        try {
            int duration = prepared && hasEngine() ? engineDuration() : 0;
            int position = prepared && hasEngine() ? enginePosition() : Math.max(0, lastPosition);
            boolean playing = prepared && hasEngine() && enginePlaying();
            String[] texts = legacyCardTexts();
            String metaTitle = texts[0];
            String metaArtist = texts[1];
            String songId = currentSongId == null ? "" : currentSongId;
            Bitmap art = legacyArtworkBitmap();
            boolean hasArt = art != null;
            boolean metaChanged = !metaTitle.equals(legacyMetaTitle)
                    || !metaArtist.equals(legacyMetaArtist)
                    || duration != legacyMetaDuration
                    || !songId.equals(legacyMetaSongId)
                    || hasArt != legacyMetaHasArt;
            if (metaChanged) {
                MediaMetadata.Builder mb = new MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, metaTitle)
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, metaArtist)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, metaTitle)
                        .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, metaArtist)
                        .putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0, duration));
                if (art != null) {
                    mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
                    mb.putBitmap(MediaMetadata.METADATA_KEY_ART, art);
                }
                legacySession.setMetadata(mb.build());
                legacyMetaTitle = metaTitle;
                legacyMetaArtist = metaArtist;
                legacyMetaDuration = duration;
                legacyMetaSongId = songId;
                legacyMetaHasArt = hasArt;
            }
            int state;
            float speed;
            if (playing) {
                state = PlaybackState.STATE_PLAYING;
                speed = 1f;
            } else if (prepared && hasEngine()) {
                state = PlaybackState.STATE_PAUSED;
                speed = 0f;
            } else if (wantsPlay) {
                state = PlaybackState.STATE_BUFFERING;
                speed = 0f;
            } else {
                state = PlaybackState.STATE_PAUSED;
                speed = 0f;
            }
            long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                    | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                    | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
                    | PlaybackState.ACTION_STOP;
            PlaybackState.Builder pb = new PlaybackState.Builder()
                    .setActions(actions)
                    .setState(state, Math.max(0, position), speed, SystemClock.elapsedRealtime());
            boolean fav = false;
            if (currentSongId != null && currentSongId.length() > 0) {
                try {
                    fav = Favorite.isFav(this, new Song(currentSongId, title, 0));
                } catch (Throwable ignored) {
                }
            }
            // 自 Android 13 起系统媒体卡片按 PlaybackState 渲染 5 个槽位：
            // 左自定义槽 + 上一首 + 播放/暂停 + 下一首 + 右自定义槽。
            // 之前只加了一个“收藏”，它占了左槽（截图里心在左边）；现在先加“播放模式”占左槽，
            // 收藏放第二个 → 落到最右槽，心就移到右边了。
            int mode = getSharedPreferences("playback", MODE_PRIVATE).getInt("mode", 0);
            int modeIcon = mode == 2 ? R.drawable.ic_repeat_one
                    : (mode == 1 ? R.drawable.ic_shuffle : R.drawable.ic_repeat);
            String modeName = mode == 2 ? "单曲循环" : (mode == 1 ? "随机播放" : "顺序播放");
            pb.addCustomAction(new PlaybackState.CustomAction.Builder(
                    CARD_ACTION_MODE, "播放模式：" + modeName, modeIcon).build());
            pb.addCustomAction(new PlaybackState.CustomAction.Builder(
                    CARD_ACTION_FAVORITE,
                    fav ? "取消收藏" : "收藏",
                    fav ? R.drawable.ic_heart_filled : R.drawable.ic_heart).build());
            legacySession.setPlaybackState(pb.build());
        } catch (Throwable t) {
            Diag.log(this, "legacy mediaSession update failed " + t);
        }
    }

    /** 系统媒体卡片上的收藏按钮：切换当前歌的喜欢状态，并刷新卡片/通知 */
    private void toggleCardFavorite() {
        if (currentSongId == null || currentSongId.length() == 0) {
            return;
        }
        boolean now = Favorite.toggle(this, new Song(currentSongId, title, 0));
        Diag.log(this, "card favorite -> " + now + " " + title);
        showNotification(notificationStateText);
    }

    /** 系统媒体卡片左侧的播放模式按钮：顺序 → 随机 → 单曲循环；与播放页模式按钮共用 playback.mode */
    private void cyclePlayModeFromCard() {
        android.content.SharedPreferences sp = getSharedPreferences("playback", MODE_PRIVATE);
        int mode = (sp.getInt("mode", 0) + 1) % 3;
        sp.edit().putInt("mode", mode).apply();
        Diag.log(this, "card play mode -> " + mode);
        updateLegacyMediaSession();
        showNotification(notificationStateText);
    }

    private final ExoEngine.Listener exoListener = new ExoEngine.Listener() {
        @Override
        public void onEngineReady(int durationMs) {
            releaseTransitionWakeLock();
            Diag.log(PlayerService.this, "exo prepared title=" + title + " dur=" + durationMs
                    + " in " + (System.currentTimeMillis() - prepareStartedAt) + "ms");
            lastDuration = durationMs;
            lastPosition = 0;
            mediaRetryPending = false;
            autoSkipPending = false;
            prepared = true;
            boolean stayPaused = userPaused;
            wantsPlay = !stayPaused;
            focusLost = false;
            acquireWifiLock();
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) {
                // 焦点仍然只有这一套：ExoPlayer 侧是 handleAudioFocus=false，不自己抢
                am.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
            if (!stayPaused && exo != null) {
                exo.play();
            }
            if (stayPaused) {
                if (exo != null) {
                    try { exo.pause(); } catch (Throwable ignored) { }
                }
                Diag.log(PlayerService.this, "exo prepared while pause requested -> stay paused");
            } else {
                userPaused = false;
            }
            saveHandler.removeCallbacks(idleStop);
            if (resumeSeekMs > 0 && resumeTitle != null && resumeTitle.length() > 0
                    && resumeTitle.equals(title)) {
                try {
                    engineSeekTo(resumeSeekMs);
                    Diag.log(PlayerService.this, "resume seek " + resumeSeekMs);
                } catch (Exception ignored) {
                }
            }
            resumeSeekMs = 0;
            resumeTitle = "";
            showNotification(stayPaused ? "已暂停" : "播放中");
            saveHandler.removeCallbacks(saveTicker);
            saveHandler.postDelayed(saveTicker, 3000);
            watchdog.removeCallbacks(watchdogTick);
            watchdog.postDelayed(watchdogTick, 3000);
            publishState(!stayPaused);        }

        @Override
        public void onEngineEnded() {
            Diag.log(PlayerService.this, "exo ended pos=" + enginePosition() + "/" + engineDuration());
            onTrackEndedConfirmed();
        }

        @Override
        public void onEngineError(String errorName, boolean ioError) {
            Diag.log(PlayerService.this, "exo error " + errorName + " io=" + ioError
                    + " retry=" + completionRetry + " pos=" + lastPosition + "/" + lastDuration);
            handleExoError(errorName, ioError);
        }
    };

    /**
     * 断流：ExoPlayer 会明确报 onPlayerError（不像 MediaPlayer 那样偶尔“假装播完”），
     * 所以重试入口也从 completion 换成这里；策略与旧引擎保持一致：
     * 最多 2 次、两次之间至少 2 秒，超了就停在“播放失败”，不无限重启声音。
     */
    private void handleExoError(String errorName, boolean ioError) {
        try {
            if (hasEngine()) {
                lastPosition = enginePosition();
            }
        } catch (Throwable ignored) {
        }
        prepared = false;
        wantsPlay = false;
        lastPlaying = false;
        if (currentUrl == null || currentUrl.length() == 0) {
            showNotification("播放失败，请重试");
            publishState(false);
            return;
        }
        if (completionRetry >= 2) {
            Diag.log(this, "exo retry exhausted " + errorName);
            releaseTransitionWakeLock();
            releaseExo();
            resumeSeekMs = 0;
            resumeTitle = "";
            final boolean autoSkip = !userPaused && MainActivity.current != null
                    && consecutiveFailures < MAX_CONSECUTIVE_FAILURES;
            if (autoSkip) {
                consecutiveFailures++;
                autoSkipPending = true;
                Diag.log(this, "auto skip exo #" + consecutiveFailures + " " + title);
            }
            showNotification(autoSkip ? "当前歌曲无法播放，跳到下一首" : "播放失败，请重试");
            publishState(false);
            broadcastTrackFailed();
            if (autoSkip) {
                final int token = playbackToken;
                saveHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (token != playbackToken || !autoSkipPending || userPaused) {
                            return;
                        }
                        autoSkipPending = false;
                        MainActivity host = MainActivity.current;
                        if (host != null) {
                            Diag.log(PlayerService.this, "auto skip exo -> next " + title);
                            host.playNextFromService();
                        }
                    }
                }, 300L);
            }
            return;
        }
        long now = System.currentTimeMillis();
        long wait = 2000;
        if (lastCompletionRetryMs > 0) {
            long since = now - lastCompletionRetryMs;
            if (since < 2000) {
                wait = 2000 - since;
            }
        }
        completionRetry++;
        lastCompletionRetryMs = now;
        // 断流重试的 2 秒定时器在息屏时同样需要 CPU 醒着，否则重试要等亮屏
        acquireTransitionWakeLock();
        showNotification("播放中断，正在重连");
        publishState(false);
        broadcastTrackFailed();
        final int token = playbackToken;
        final String url = currentUrl;
        final String songTitle = title;
        // 网络类错误多半是直链过期（403）：拿同一个过期地址重试两次没有意义，
        // 让主页重新解析一条直链，再从断掉的位置接着放。
        final boolean refreshUrl = ioError && MainActivity.current != null
                && currentSongId != null && currentSongId.length() > 0;
        Diag.log(this, "exo retry " + completionRetry + " in " + wait + "ms"
                + (refreshUrl ? " freshUrl" : " sameUrl"));
        saveHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (token != playbackToken) {
                    // 等这两秒里用户已经切歌了，别再拿旧地址重开
                    return;
                }
                if (refreshUrl) {
                    resumeSeekMs = lastPosition;
                    resumeTitle = songTitle;
                    releaseExo();
                    MainActivity host = MainActivity.current;
                    if (host != null) {
                        host.refreshUrlFromService();
                    } else {
                        resumeSeekMs = 0;
                        resumeTitle = "";
                        startPlayback(url, songTitle);
                    }
                    return;
                }
                releaseExo();
                startPlayback(url, songTitle);
            }
        }, wait);
    }

    /**
     * MediaPlayer 断流 / 链接过期时的恢复：
     *  - 记住当前播放位置（resumeSeekMs），新播放器准备完成后会 seek 回去；
     *  - 优先让主页刷新直链，避免反复拿已经过期的 URL 重开；
     *  - onCompletion / onError 都可能有重复回调，mediaRetryPending 防止一次故障触发多次重试。
     */
    private void scheduleMediaRetry(final int position, String reason) {
        if (mediaRetryPending) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean tooFast = lastCompletionRetryMs > 0 && now - lastCompletionRetryMs < 2000L;
        final long fastRetryDelay = tooFast ? Math.max(0L, 2000L - (now - lastCompletionRetryMs)) : 0L;
        // 10.2.17：tooFast 只用于延迟下一次重试，不再等同于重试耗尽（以前快速失败只试一次就自动跳歌）。
        if (completionRetry >= 2) {
            Diag.log(this, "media retry exhausted pos=" + position + " reason=" + reason);
            final boolean autoSkip = !userPaused && MainActivity.current != null
                    && consecutiveFailures < MAX_CONSECUTIVE_FAILURES;
            if (autoSkip) {
                consecutiveFailures++;
                autoSkipPending = true;
                Diag.log(this, "auto skip mp #" + consecutiveFailures + " " + title);
            }
            mediaRetryPending = true;
            resumeSeekMs = 0;
            resumeTitle = "";
            releaseTransitionWakeLock();
            prepared = false;
            wantsPlay = false;
            lastPlaying = false;
            showNotification(autoSkip ? "当前歌曲无法播放，跳到下一首" : "播放失败，请重试");
            publishState(false);
            broadcastTrackFailed();
            final int token = playbackToken;
            saveHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (token != playbackToken) {
                        autoSkipPending = false;
                        releaseLegacy();
                        return;
                    }
                    releaseLegacy();
                    if (autoSkip && autoSkipPending) {
                        autoSkipPending = false;
                        MainActivity host = MainActivity.current;
                        if (host != null) {
                            Diag.log(PlayerService.this, "auto skip mp -> next " + title);
                            host.playNextFromService();
                        }
                    }
                }
            });
            return;
        }
        mediaRetryPending = true;
        acquireTransitionWakeLock();
        completionRetry++;
        lastCompletionRetryMs = now;
        resumeSeekMs = Math.max(0, position);
        resumeTitle = title == null ? "" : title;
        final int token = playbackToken;
        final String retryUrl = currentUrl;
        final String retryTitle = title;
        final String retrySongId = currentSongId;
        final boolean local = retryUrl != null
                && (retryUrl.startsWith("/") || retryUrl.startsWith("file://"));
        Diag.log(this, "media retry " + completionRetry + " reason=" + reason
                + " pos=" + position + (local ? " local" : " freshUrl"));
        prepared = false;
        wantsPlay = false;
        lastPlaying = false;
        lastPosition = Math.max(0, position);
        showNotification("播放中断，正在重连");
        publishState(false);
        broadcastTrackFailed();
        saveHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (token != playbackToken) {
                    return;
                }
                releaseLegacy();
                if (local) {
                    startPlayback(retryUrl, retryTitle);
                    return;
                }
                MainActivity host = MainActivity.current;
                if (host != null && retrySongId != null && retrySongId.length() > 0) {
                    host.refreshUrlFromService();
                } else if (retrySongId != null && retrySongId.length() > 0) {
                    resolveMediaRetryUrl(retrySongId, retryTitle, token);
                } else {
                    startPlayback(retryUrl, retryTitle);
                }
            }
        }, fastRetryDelay);
    }

    /** 主页不在时（例如被系统回收后只剩播放服务），由服务自己重新取一条直链。 */
    private void resolveMediaRetryUrl(final String songId, final String songTitle, final int token) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                String resolved = null;
                Throwable error = null;
                try {
                    resolved = CloudResolver.resolve(getApplicationContext(), songId);
                } catch (Throwable t) {
                    error = t;
                }
                final String url = resolved;
                final Throwable err = error;
                saveHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (token != playbackToken) {
                            return;
                        }
                        if (url != null && url.length() > 0) {
                            Diag.log(PlayerService.this, "media retry url ok " + songTitle);
                            startPlayback(url, songTitle);
                        } else {
                            Diag.log(PlayerService.this, "media retry url fail " + songTitle + " " + err);
                            resumeSeekMs = 0;
                            resumeTitle = "";
                            releaseTransitionWakeLock();
                            prepared = false;
                            wantsPlay = false;
                            showNotification("播放失败，请重试");
                            publishState(false);
                            broadcastTrackFailed();
                        }
                    }
                });
            }
        }, "mediaRetryResolve").start();
    }

    /**
     * 真正播到结尾：单曲循环 / 广播 / 自动下一首都在这里，
     * 整个 App 只有这一条“自动下一首”的触发链（界面侧的接收器只刷新 UI）。
     */
    private void onTrackEndedConfirmed() {
        int mode = getSharedPreferences("playback", MODE_PRIVATE).getInt("mode", 0);
        Diag.log(this, "trackEnded engine=" + engineName() + " mode=" + mode
                + " host=" + (MainActivity.current != null));
        // 从这里到下一首真正起播（onEngineReady / onPrepared）之间保持 CPU 唤醒：
        // 否则息屏时 ExoPlayer 一放唤醒锁，机器就睡了，取下一首直链的回调、重试定时器全停住。
        acquireTransitionWakeLock();
        prepared = false;
        wantsPlay = false;
        lastPlaying = false;
        showNotification("播放完毕");
        publishState(false);
        clearProgress();
        if (mode == 2) {
            try {
                engineSeekTo(0);
                engineStart();
                prepared = true;
                wantsPlay = true;
                showNotification("播放中");
                publishState(true);
                startMediaTicker();
                releaseTransitionWakeLock();
                return;
            } catch (Exception ignored) {
            }
        }
        broadcastTrackEnded();
        MainActivity host = MainActivity.current;
        if (host != null) {
            // 播放页/列表还在：让界面拿下一首，并保持服务存活，
            // 否则这里 stopSelf() 会把即将开始的新播放一起掐掉。
            android.util.Log.i("CloudMusic", "auto-next requested");
            host.playNextFromService();
            saveHandler.postDelayed(idleStop, 15000);
            return;
        }
        // Activity 已真正退出：Service 自己从持久化播放队列选下一首，后台连续播放不依赖主页。
        playAdjacentFromService(true);
    }

    private void broadcastTrackEnded() {
        try {
            Intent ended = new Intent(ACTION_TRACK_ENDED);
            ended.setPackage(getPackageName());
            android.util.Log.i("CloudMusic", "TRACK_ENDED sent");
            sendBroadcast(ended);
        } catch (Exception ignored) {
        }
    }

    private void broadcastTrackFailed() {
        try {
            Intent failed = new Intent(ACTION_TRACK_FAILED);
            failed.setPackage(getPackageName());
            sendBroadcast(failed);
        } catch (Exception ignored) {
        }
    }

    private void acquireWifiLock() {
        try {
            if (wifiLock == null) {
                android.net.wifi.WifiManager wm =
                        (android.net.wifi.WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm == null) {
                    return;
                }
                wifiLock = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "cloudmusic:play");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseWifiLock() {
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    /** 进入「本首已播完、正在等下一首直链」的窗口时叫一次，保住 CPU 与主线程 */
    private void acquireTransitionWakeLock() {
        try {
            if (transitionWakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm == null) {
                    return;
                }
                transitionWakeLock = pm.newWakeLock(
                        PowerManager.PARTIAL_WAKE_LOCK, "cloudmusic:next");
                transitionWakeLock.setReferenceCounted(false);
            }
            if (!transitionWakeLock.isHeld()) {
                transitionWakeLock.acquire();
                Diag.log(this, "wakeLock acquire");
            }
        } catch (Exception e) {
            Diag.log(this, "wakeLock acquire failed " + e);
        }
    }

    private void releaseTransitionWakeLock() {
        try {
            if (transitionWakeLock != null && transitionWakeLock.isHeld()) {
                transitionWakeLock.release();
                Diag.log(this, "wakeLock release");
            }
        } catch (Exception ignored) {
        }
    }

    private void publishState(boolean isPlaying) {
        lastPublishedPlaying = isPlaying;
        Intent intent = new Intent(ACTION_STATE_CHANGED);
        intent.setPackage(getPackageName());
        intent.putExtra(EXTRA_PLAYING, isPlaying);
        sendBroadcast(intent);
    }

    private void stopPlayback() {
        Diag.log(this, "stopPlayback engine=" + engineName() + " title=" + title);
        // 让停止之前已经发出的异步取链/重试回调失效（resolveMediaRetryUrl 在后台线程，
        // 只 removeCallbacks 管不到它返回后再 post 的任务），避免停止后被重新起播。
        playbackToken++;
        saveHandler.removeCallbacks(saveTicker);
        saveHandler.removeCallbacks(idleStop);
        // 断流重试的延迟任务也一起取消，否则服务都停了还在后台重开播放
        saveHandler.removeCallbacksAndMessages(null);
        stopMediaTicker();
        watchdog.removeCallbacks(watchdogTick);
        saveProgress();
        prepared = false;
        wantsPlay = false;
        userPaused = false;
        autoSkipPending = false;
        releaseTransitionWakeLock();
        releaseWifiLock();
        publishState(false);
        releaseLegacySession();
        releaseLegacy();
        releaseExo();
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        if (am != null) {
            am.abandonAudioFocus(focusListener);
        }
        stopForeground(true);
        stopSelf();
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
                CHANNEL_ID, "音乐播放", NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("云盘音乐播放控制");
        nm.createNotificationChannel(channel);
    }

    private void ensureForeground(String text) {
        Notification notification = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    private void showNotification(String text) {
        notificationStateText = text == null ? "" : text;
        lastNotificationTitle = notificationTitle();
        updateLegacyMediaSession();
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(notificationStateText));
        }
    }

    /** 旧 MediaPlayer 的歌词/进度刷新器；Exo 路径由 Media3 的 MediaSession 自己上报 */
    private void startMediaTicker() {
        mediaTickerHandler.removeCallbacks(mediaTickerTick);
        mediaTickerHandler.post(mediaTickerTick);
    }

    private void stopMediaTicker() {
        mediaTickerHandler.removeCallbacks(mediaTickerTick);
    }

    /**
     * 当前歌词：读取当前歌曲的 .lrc 缓存，按播放位置算出当前这一行，
     * 作为通知媒体卡片的大标题（无歌词时回落到歌名）。
     * 依赖 PlayerActivity 已经抓取并写好的歌词缓存；用户点「换歌词」后也是写回同一个 .lrc。
     */
    private String currentStatusLyric() {
        if (!prepared || !hasEngine()) {
            return "";
        }
        try {
            loadStatusLyricsIfNeeded();
            if (statusLyricTimes == null || statusLyricTexts == null
                    || statusLyricTimes.length == 0 || statusLyricTimes.length != statusLyricTexts.length) {
                return "";
            }
            int pos;
            try {
                pos = enginePosition();
            } catch (Throwable t) {
                pos = lastPosition;
            }
            int p = pos + statusLyricOffset;
            int index = -1;
            for (int i = 0; i < statusLyricTimes.length; i++) {
                if (statusLyricTimes[i] <= p) {
                    index = i;
                } else {
                    break;
                }
            }
            if (index < 0) {
                return "";
            }
            String line = statusLyricTexts[index];
            return line == null ? "" : line;
        } catch (Throwable t) {
            return "";
        }
    }

    private void loadStatusLyricsIfNeeded() {
        String sid = currentSongId;
        if (sid == null || sid.length() == 0) {
            statusLyricSongId = null;
            statusLyricStamp = -1L;
            statusLyricTimes = null;
            statusLyricTexts = null;
            statusOffsetSongId = null;
            statusOffsetStamp = -1L;
            statusLyricOffset = 0;
            return;
        }
        File lrc = LyricCache.lrcFile(this, sid);
        long stamp = lrc.exists() && lrc.length() > 0
                ? lrc.lastModified() * 31L + lrc.length() : -1L;
        if (!sid.equals(statusLyricSongId) || stamp != statusLyricStamp) {
            statusLyricSongId = sid;
            statusLyricStamp = stamp;
            String chosen = null;
            try {
                android.content.SharedPreferences sp = DeviceStore.isDeviceSongId(this, sid)
                        ? DeviceStore.chosenPrefs(this) : AccountScope.chosenPrefs(this);
                chosen = sp.getString("i:" + sid, null);
                if (chosen == null) {
                    if (title != null) {
                        chosen = sp.getString("n:" + title, null);
                    }
                }
            } catch (Throwable ignored) {
            }
            String text = chosen != null && chosen.length() > 0
                    ? chosen : (stamp >= 0 ? LyricCache.readText(lrc) : "");
            if (text.length() == 0) {
                statusLyricTimes = null;
                statusLyricTexts = null;
            } else {
                LyricCache.Parsed parsed = LyricCache.parse(text);
                statusLyricTimes = parsed.times;
                statusLyricTexts = parsed.texts;
            }
        }
        File off = LyricCache.offsetFile(this, sid);
        long offStamp = off.exists() ? off.lastModified() * 31L + off.length() : -1L;
        if (!sid.equals(statusOffsetSongId) || offStamp != statusOffsetStamp) {
            statusOffsetSongId = sid;
            statusOffsetStamp = offStamp;
            statusLyricOffset = LyricCache.readOffset(this, sid);
        }
    }

    private Notification buildNotification(String text) {
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        boolean playing = hasEngine() && prepared && enginePlaying();
        String contentTitle = notificationTitle();
        String contentText = notificationText();
        if (contentText == null || contentText.length() == 0) {
            contentText = text == null ? "" : text;
        }

        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent content = PendingIntent.getActivity(this, 0, open, piFlags);

        PendingIntent prevPi = serviceAction(10, ACTION_PREV);
        PendingIntent togglePi = serviceAction(1, ACTION_PAUSE);
        PendingIntent nextPi = serviceAction(11, ACTION_NEXT);
        PendingIntent stopPi = serviceAction(2, ACTION_STOP);

        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
            builder.setPriority(Notification.PRIORITY_LOW);
        }
        // 透明 smallIcon：系统会在媒体卡片封面左下角叠 smallIcon，原先用播放三角会多一个图标；
        // 媒体通知已由 MediaStyle/MediaSession 提供封面与按钮，这里用透明占位去掉那个叠加图标。
        builder.setSmallIcon(R.drawable.ic_stat_blank)
                .setContentTitle(contentTitle)
                .setContentText(contentText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_TRANSPORT)
                .setContentIntent(content)
                .addAction(android.R.drawable.ic_media_previous, "上一首", prevPi)
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "暂停" : "播放", togglePi)
                .addAction(android.R.drawable.ic_media_next, "下一首", nextPi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPi);
        if (legacySessionActive()) {
            Bitmap art = legacyArtworkBitmap();
            if (art != null) {
                builder.setLargeIcon(art);
            }
        }
        // 绑上 MediaSession 后系统会把这条通知渲染成原生媒体卡片（封面 + 进度 + 按钮）
        try {
            android.media.session.MediaSession.Token token = null;
            if (legacySessionActive()) {
                token = legacySession.getSessionToken();
            } else if (mediaSession != null) {
                token = mediaSession.getPlatformToken();
            }
            if (token != null) {
                builder.setStyle(new Notification.MediaStyle()
                        .setMediaSession(token)
                        .setShowActionsInCompactView(0, 1, 2));
            }
        } catch (Throwable t) {
            Diag.log(this, "mediaStyle failed " + t);
        }
        return builder.build();
    }

    private PendingIntent serviceAction(int requestCode, String action) {
        Intent intent = new Intent(this, PlayerService.class);
        intent.setAction(action);
        return PendingIntent.getService(this, requestCode, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override
    public void onDestroy() {
        Diag.log(this, "service onDestroy");
        teardownPlaybackResources();
        super.onDestroy();
    }

    /** 幂等统一回收：停引擎/定时器/看门狗/WiFi锁/过渡锁/音频焦点/媒体会话/前台通知。 */
    private void teardownPlaybackResources() {
        playbackToken++;
        wantsPlay = false;
        prepared = false;
        autoSkipPending = false;
        mediaRetryPending = false;
        try { saveProgress(); } catch (Throwable ignored) { }
        try { saveHandler.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        try { watchdog.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        try { stopMediaTicker(); } catch (Throwable ignored) { }
        releaseTransitionWakeLock();
        releaseWifiLock();
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) am.abandonAudioFocus(focusListener);
        } catch (Throwable ignored) {
        }
        releaseLegacy();
        releaseExo();
        releaseMediaSession();
        releaseLegacySession();
        if (instance == this) instance = null;
    }

    public static void startPlay(Context context, String url, String title) {
        startPlay(context, url, title, null);
    }

    /** songId 用于通知栏卡片的封面（files/cover/&lt;id&gt;.img） */
    public static void startPlay(Context context, String url, String title, String songId) {
        Intent intent = new Intent(context, PlayerService.class);
        intent.setAction(ACTION_PLAY);
        intent.putExtra(EXTRA_URL, url);
        intent.putExtra(EXTRA_TITLE, title);
        if (songId != null) {
            intent.putExtra(EXTRA_SONG_ID, songId);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    /**
     * 断流重试 / 刷新直链后的恢复：和手动点歌区分开，不清 userPaused。
     * （用户暂停后如果正好在重试，恢复完仍保持暂停；手动上一首/下一首/点歌则会自动播放。）
     */
    public static void startPlayKeepPause(Context context, String url, String title, String songId) {
        Intent intent = new Intent(context, PlayerService.class);
        intent.setAction(ACTION_PLAY);
        intent.putExtra(EXTRA_URL, url);
        intent.putExtra(EXTRA_TITLE, title);
        intent.putExtra(EXTRA_KEEP_PAUSE, true);
        if (songId != null) {
            intent.putExtra(EXTRA_SONG_ID, songId);
        }
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }


    private static boolean onMainThread() {
        return android.os.Looper.myLooper() == android.os.Looper.getMainLooper();
    }

    public static int position() {
        PlayerService svc = instance;
        if (svc == null || !svc.prepared) {
            return 0;
        }
        if (svc.exo != null) {
            // ExoPlayer 线程绑定，只能在主线程访问；别的线程读缓存值
            return onMainThread() ? svc.enginePosition() : svc.lastPosition;
        }
        try {
            return svc.player != null ? svc.player.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 服务里是否已有一个 prepared 的播放器（用于区分“暂停”与“没起播”）。 */
    public static boolean hasPrepared() {
        return instance != null && instance.prepared;
    }

    /** 已有播放引擎、正在准备/缓冲（尚未 prepared）：不能让播放键重新取链起播。 */
    public static boolean isPreparing() {
        PlayerService svc = instance;
        return svc != null && svc.hasEngine() && !svc.prepared;
    }

    /** 当前播放源是否是本地文件（滚动缓存/手动下载）：清缓存前要先停掉，别删正在读的文件。 */
    public static boolean isCurrentLocal() {
        PlayerService svc = instance;
        return svc != null && svc.currentUrl != null && svc.currentUrl.startsWith("/");
    }

    /** 当前服务里的歌曲 id；界面判断“删的是不是正在播放的那首”时用。 */
    public static String currentSongId() {
        PlayerService svc = instance;
        return svc == null ? null : svc.currentSongId;
    }

    /** 当前正在播放歌曲的直链（手动下载用）；songId 不匹配时返回 null */
    public static String currentUrlFor(String songId) {
        PlayerService svc = instance;
        if (svc == null || svc.currentUrl == null) {
            return null;
        }
        if (songId != null && songId.length() > 0 && svc.currentSongId != null
                && !songId.equals(svc.currentSongId)) {
            return null;
        }
        return svc.currentUrl;
    }

    public static boolean playing() {
        PlayerService svc = instance;
        if (svc == null || !svc.prepared || !svc.hasEngine()) {
            return false;
        }
        if (svc.exo != null) {
            return onMainThread() ? svc.enginePlaying() : svc.lastPlaying;
        }
        try {
            return svc.player != null && svc.player.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    public static int duration() {
        PlayerService svc = instance;
        if (svc == null || !svc.prepared) {
            return 0;
        }
        if (svc.exo != null) {
            return onMainThread() ? svc.engineDuration() : svc.lastDuration;
        }
        try {
            return svc.player != null ? svc.player.getDuration() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    public static void seekTo(final int ms) {
        if (ms < 0) {
            return;
        }
        final PlayerService svc = instance;
        if (svc == null) {
            return;
        }
        Diag.log(svc, "seekTo " + ms + " engine=" + svc.engineName()
                + " from=" + (svc.hasEngine() ? svc.safePosition() : 0));
        if (svc.exo != null) {
            // ExoPlayer 的方法必须回到创建它的线程（主线程）上调用，
            // 不能再像 MediaPlayer 那样直接丢工作线程，否则抛 wrong thread。
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    if (svc.exo != null && svc.prepared) {
                        svc.engineSeekTo(ms);
                    }
                }
            });
            return;
        }
        // MediaPlayer.seekTo 在流式播放时可能阻塞，放到工作线程避免拖进度条卡顿
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (svc.player != null && svc.prepared) {
                        svc.player.seekTo(ms);
                    }
                } catch (Exception ignored) {
                }
            }
        }).start();
    }

    private void saveProgress() {
        try {
            int pos = prepared && hasEngine() ? enginePosition() : 0;
            android.content.SharedPreferences sp = getSharedPreferences("playback", MODE_PRIVATE);
            sp.edit().putInt("pos", pos).putString("title", title == null ? "" : title)
                    .putLong("ts", System.currentTimeMillis()).apply();
        } catch (Exception ignored) {
        }
    }

    private void clearProgress() {
        try {
            getSharedPreferences("playback", MODE_PRIVATE).edit()
                    .putInt("pos", 0).putString("title", "").putLong("ts", 0L).apply();
        } catch (Exception ignored) {
        }
    }

    /** 切歌时立刻停掉当前音频，避免“界面换了声音没换” */
    public static void stopNow() {
        PlayerService service = instance;
        if (service != null) {
            Diag.log(service, "stopNow full teardown engine=" + service.engineName());
            // 立刻停掉引擎并完整释放资源；之前的重试/取链回调因 token 递增全部失效，不能在 stopNow 后把歌又放起来。
            service.teardownPlaybackResources();
            try { service.publishState(false); } catch (Throwable ignored) { }
            try { service.stopForeground(true); } catch (Throwable ignored) { }
            try { service.stopSelf(); } catch (Throwable ignored) { }
        }
    }
}
