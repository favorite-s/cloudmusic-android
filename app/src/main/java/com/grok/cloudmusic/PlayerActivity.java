/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewTreeObserver;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * 播放页：旋转唱片封面 + 居中滚动歌词 + 上一曲/下一曲 + 换歌词（多版本，缓存选择）。
 */
public class PlayerActivity extends Activity {
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122 Safari/537.36";
    private static final long TTL = 30L * 24 * 3600 * 1000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Line> lines = new ArrayList<Line>();
    private final List<TextView> lineViews = new ArrayList<TextView>();

    private ImageView cover;
    private TextView titleView;
    private TextView artistView;
    private android.widget.ImageView playBtn;
    private SweepLineView lineNow;
    private SweepLineView lineNext;
    private TextView floatBtn;
    private TextView downloadBtn;
    private long downloadUiAt;
    private android.widget.FrameLayout lyricLayer;
    private android.view.View layerSpacer;
    private LinearLayout progressRow2;
    private boolean fullLyric;
    private ScrollView scroll;
    private LinearLayout lyricBox;
    private android.animation.ObjectAnimator disc;
    private int current = -2;
    /** 下一次 highlight 的滚动直接跳到目标位置（进入歌词页时用，不播滚动动画）。 */
    private boolean snapNextScroll;
    /** 进入歌词页后等下一帧布局完成再校正一次位置（刚由 GONE 变 VISIBLE 时行高可能还是 0）。 */
    private ViewTreeObserver.OnPreDrawListener snapPreDrawListener;
    private SeekBar seekBar;
    private TextView timeView;
    private boolean userSeeking;
    private int offsetMs;
    private boolean ticking;
    private final com.grok.cloudmusic.LyricColor.Listener colorListener = color -> {
        current = -2;
        highlight(indexAt(PlayerService.position() + offsetMs));
    };
    private int lastColoredCount = -1;
    private int lastColoredIndex = -1;
    private boolean endedRegistered;
    private String metaLoadingId;
    private long metaLoadingAt;
    /** 歌词/封面请求代次：切歌、手动换歌词、重载、onDestroy 后旧线程的结果一律丢弃。 */
    private int metaGen;
    private final android.content.BroadcastReceiver startedReceiver =
            new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(android.content.Context context, android.content.Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    if (Favorite.ACTION_FAVORITE_CHANGED.equals(intent.getAction())) {
                        refreshFavIcon();
                        return;
                    }
                    if (LyricSync.ACTION_LYRIC_SYNCED.equals(intent.getAction())) {
                        // 云同步把远端较新的歌词/偏移写回账号层：当前歌立即重读（设备层仍是 canonical）。
                        ArrayList<String> ids = intent.getStringArrayListExtra(LyricSync.EXTRA_CHANGED_IDS);
                        String cur = id();
                        if (ids == null || ids.contains(cur)) {
                            Diag.log(PlayerActivity.this, "remote lyric sync refresh " + cur);
                            loadOffset();
                            loadMeta();
                        }
                        return;
                    }
                    Song now = MainActivity.current == null ? null : MainActivity.current.currentSongPublic();
                    if (now != null && (song == null || song.id == null || !song.id.equals(now.id))) {
                        song = now;
                        applyTitles(now);
                        lines.clear();
                        lineViews.clear();
                        lyricBox.removeAllViews();
                        clearKaraokeNow();
                        current = -2;
                        scroll.scrollTo(0, 0);
                        loadOffset();
                        loadMeta();
                    }
                }
            };
    private Song song;

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!ticking) {
                return;
            }
            boolean playing = PlayerService.playing();
            playBtn.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
            if (playing) {
                startDisc();
            } else {
                pauseDisc();
            }
            int pos = PlayerService.position();
            int dur = PlayerService.duration();
            if (seekBar != null && !userSeeking && dur > 0) {
                seekBar.setMax(dur);
                seekBar.setProgress(pos);
            }
            if (timeView != null) {
                timeView.setText(String.format(LocaleHolder.US, "%d:%02d/%d:%02d", (pos / 1000) / 60, (pos / 1000) % 60, (dur / 1000) / 60, (dur / 1000) % 60));
            }
            Song now = MainActivity.current == null ? null : MainActivity.current.currentSongPublic();
            if (now != null && (song == null || song.id == null || !song.id.equals(now.id))) {
                song = now;
                applyTitles(now);
                lines.clear();
                lineViews.clear();
                lyricBox.removeAllViews();
                clearKaraokeNow();
                current = -2;
                scroll.scrollTo(0, 0);
                loadOffset();
                loadMeta();
                refreshFavIcon();
                updateDownloadUi();
            }
            if (downloadBtn != null && System.currentTimeMillis() - downloadUiAt > 700) {
                downloadUiAt = System.currentTimeMillis();
                updateDownloadUi();
            }
            LyricLive.offset = offsetMs;
            LyricLive.refresh(pos);
            int index = indexAt(pos + offsetMs);
            paintKaraoke(index, pos + offsetMs);
            // 逐字染色只管当前行；已经唱过的行要单独刷颜色，
            // 以前这段只在 fullLyric 里跑，所以普通歌词页“唱过不留色”
            colorLines(index);
            if (fullLyric) {
                highlight(index);
            }
            handler.postDelayed(this, 60);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeKit.applyWindow(this);
        song = MainActivity.current == null ? null : MainActivity.current.currentSongPublic();
        if (song == null) {
            // 进程被回收后 MainActivity 还没重建，用上次记住的歌曲兜底，避免封面/标题消失
            android.content.SharedPreferences ui = getSharedPreferences("ui", MODE_PRIVATE);
            String lastName = ui.getString("lastSongName", null);
            if (lastName != null && lastName.length() > 0) {
                song = new Song(ui.getString("lastSongId", lastName), lastName, ui.getLong("lastSongSize", 0L));
            }
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ThemeKit.pageBackground(this));
        root.setPadding(dp(14), dp(14), dp(14), dp(14));

        android.widget.ImageView back = Ui.backButton(this, v -> finish(), ThemeKit.text(this));

        cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        cover.setClipToOutline(true);
        GradientDrawable coverBg = new GradientDrawable();
        coverBg.setColors(new int[]{0xFF2D6CDF, 0xFF1DB954});
        coverBg.setOrientation(GradientDrawable.Orientation.TL_BR);
        cover.setBackground(coverBg);
        int coverPx = (int) (getResources().getDisplayMetrics().widthPixels * 0.58f);
        if (coverPx > dp(250)) {
            coverPx = dp(250);
        }
        if (coverPx < dp(210)) {
            coverPx = dp(210);
        }
        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(coverPx, coverPx);
        coverLp.gravity = Gravity.CENTER_HORIZONTAL;
        coverLp.topMargin = dp(48);
        coverLp.bottomMargin = dp(22);
        modeBtn = new android.widget.ImageView(this);
        modeBtn.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        modeBtn.setBackground(Glass.circle(this, ThemeKit.chip(this)));
        modeBtn.setColorFilter(ThemeKit.sub(this));
        modeBtn.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(36)));
        modeBtn.setOnClickListener(v -> cycleMode());
        refreshModeIcon();

        cover.setOnClickListener(v -> showFull(true));

        titleView = new TextView(this);
        titleView.setText("");
        titleView.setTextColor(ThemeKit.text(this));
        titleView.setTextSize(19);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setGravity(Gravity.CENTER);
        titleView.setSingleLine(true);

        artistView = new TextView(this);
        artistView.setText("");
        artistView.setTextColor(ThemeKit.sub(this));
        artistView.setTextSize(13);
        artistView.setGravity(Gravity.CENTER);
        artistView.setPadding(0, dp(4), 0, dp(8));
        float nowPx = 18 * getResources().getDisplayMetrics().scaledDensity;
        float nextPx = 15 * getResources().getDisplayMetrics().scaledDensity;
        lineNow = new SweepLineView(this, nowPx, true);
        lineNext = new SweepLineView(this, nextPx, false);

        scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setScrollbarFadingEnabled(true);
        scroll.setVisibility(View.GONE);
        scroll.setFillViewport(true);
        lyricBox = new LinearLayout(this);
        lyricBox.setOrientation(LinearLayout.VERTICAL);
        lyricBox.setGravity(Gravity.CENTER_HORIZONTAL);
        lyricBox.setPadding(0, dp(20), 0, dp(60));
        lyricBox.setOnClickListener(v -> { if (fullLyric) showFull(false); });
        scroll.addView(lyricBox, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));

        LinearLayout tools = new LinearLayout(this);
        tools.setGravity(Gravity.CENTER);
        android.widget.ImageView prev = iconCircle(R.drawable.ic_prev);
        prev.setBackground(glassCircleDrawable());
        prev.setOnClickListener(v -> {
            if (MainActivity.current != null) {
                MainActivity.current.playPrevPublic();
            }
        });
        playBtn = playCircle();
        playBtn.setOnClickListener(v -> {
            // 进程重启后服务里还没有播放器，直接 toggle 会被忽略（以前在封面页/歌词页按播放没反应）；
            // 这种情况交给主页按“当前歌曲”重新起播。
            MainActivity host = MainActivity.current;
            if (!PlayerService.hasPrepared() && host != null) {
                host.playCurrentPublic();
                return;
            }
            Intent intent = new Intent(this, PlayerService.class);
            intent.setAction(PlayerService.ACTION_PAUSE);
            startService(intent);
        });
        android.widget.ImageView next = iconCircle(R.drawable.ic_next);
        next.setBackground(glassCircleDrawable());
        next.setOnClickListener(v -> {
            if (MainActivity.current != null) {
                MainActivity.current.playNextPublic();
            }
        });
        TextView switchBtn = new TextView(this);
        switchBtn.setText("换歌词");
        switchBtn.setTextColor(ThemeKit.sub(this));
        switchBtn.setTextSize(12);
        switchBtn.setSingleLine(true);
        switchBtn.setGravity(Gravity.CENTER);
        switchBtn.setPadding(0, dp(10), 0, dp(10));
        GradientDrawable switchBg = new GradientDrawable();
        switchBg.setColor(ThemeKit.card(this));
        switchBg.setCornerRadius(dp(16));
        switchBtn.setBackground(null);
        switchBtn.setOnClickListener(v -> {
            startActivity(new Intent(this, LyricSearchActivity.class));
            overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
        });
        GradientDrawable switchBg2 = (GradientDrawable) switchBtn.getBackground();
        LinearLayout.LayoutParams toolLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        toolLp.leftMargin = dp(3);
        toolLp.rightMargin = dp(3);
        tools.addView(switchBtn, toolLp);
        // 桌面歌词依赖 SYSTEM_ALERT_WINDOW 悬浮窗；release 包为过安全检测/上架移除了该权限和入口
        if (BuildConfig.FLOAT_LYRIC) {
            floatBtn = new TextView(this);
            floatBtn.setText("桌面歌词");
            floatBtn.setTextColor(ThemeKit.sub(this));
            floatBtn.setTextSize(12);
            floatBtn.setSingleLine(true);
            floatBtn.setGravity(Gravity.CENTER);
            floatBtn.setPadding(0, dp(10), 0, dp(10));
            floatBtn.setOnClickListener(v -> toggleFloat());
            LinearLayout.LayoutParams toolLp2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
            toolLp2.leftMargin = dp(3);
            toolLp2.rightMargin = dp(3);
            tools.addView(floatBtn, toolLp2);
            final TextView linesBtn = new TextView(this);
            linesBtn.setText(FloatPrefs.twoLines(this) ? "双行" : "单行");
            linesBtn.setTextColor(ThemeKit.sub(this));
            linesBtn.setTextSize(12);
            linesBtn.setSingleLine(true);
            linesBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
            linesBtn.setGravity(Gravity.CENTER);
            linesBtn.setPadding(0, dp(10), 0, dp(10));
            linesBtn.setIncludeFontPadding(false);
            linesBtn.setOnClickListener(v -> {
                boolean now = !FloatPrefs.twoLines(this);
                FloatPrefs.setTwoLines(this, now);
                linesBtn.setText(now ? "双行" : "单行");
            });
            LinearLayout.LayoutParams linesLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
            linesLp.leftMargin = dp(4);
            linesLp.rightMargin = dp(4);
            tools.addView(linesBtn, linesLp);
        }
        downloadBtn = new TextView(this);
        downloadBtn.setText("下载");
        downloadBtn.setTextColor(ThemeKit.sub(this));
        downloadBtn.setTextSize(12);
        downloadBtn.setSingleLine(true);
        downloadBtn.setEllipsize(android.text.TextUtils.TruncateAt.END);
        downloadBtn.setGravity(Gravity.CENTER);
        downloadBtn.setPadding(0, dp(10), 0, dp(10));
        downloadBtn.setIncludeFontPadding(false);
        downloadBtn.setOnClickListener(v -> {
            if (song == null) {
                android.widget.Toast.makeText(this, "当前没有歌曲", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if (AudioCache.hasDownloaded(this, song)) {
                android.widget.Toast.makeText(this, "已下载过，可在设置里清空下载缓存", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            Downloads.Info info = Downloads.info(song);
            if (info.state == Downloads.STATE_DOWNLOADING) {
                Haptics.tap(this);
                Downloads.pause(song);
                Diag.log(this, "manual download pause " + song.name);
                updateDownloadUi();
                return;
            }
            Haptics.tap(this);
            String url = null;
            if (info.state == Downloads.STATE_NONE || info.state == Downloads.STATE_FAILED) {
                // 正在播放时顺手用它已经拿到的直链；没有链接就交给 Downloads 自己取
                String current = PlayerService.currentUrlFor(song.id);
                if (current != null && current.startsWith("http")) {
                    url = current;
                }
            }
            Downloads.start(this, song, url);
            Diag.log(this, (info.state == Downloads.STATE_PAUSED ? "manual download resume " : "manual download ") + song.name);
            updateDownloadUi();
        });
        LinearLayout.LayoutParams downloadLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        downloadLp.leftMargin = dp(4);
        downloadLp.rightMargin = dp(4);
        tools.addView(downloadBtn, downloadLp);
        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        pressAccent(playBtn);
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        sideLp.leftMargin = dp(18);
        sideLp.rightMargin = dp(18);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(72), dp(72));
        playLp.leftMargin = dp(8);
        playLp.rightMargin = dp(8);
        LinearLayout.LayoutParams modeLp3 = new LinearLayout.LayoutParams(dp(36), dp(36));
        modeLp3.rightMargin = dp(6);
        controls.addView(modeBtn, modeLp3);
        controls.addView(prev, sideLp);
        controls.addView(playBtn, playLp);
        controls.addView(next, sideLp);
        favBtn = new android.widget.ImageView(this);
        favBtn.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        favBtn.setBackground(Glass.circle(this, ThemeKit.chip(this)));
        LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        favLp.leftMargin = dp(8);
        controls.addView(favBtn, favLp);
        refreshFavIcon();
        if (switchBg2 != null) {
            switchBg2.setCornerRadius(dp(16));
        }

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.addView(back, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout.LayoutParams modeLp2 = new LinearLayout.LayoutParams(dp(40), dp(40));
        modeLp2.leftMargin = dp(10);
        root.addView(topRow);
        layerSpacer = new android.view.View(this);
        root.addView(layerSpacer, new LinearLayout.LayoutParams(1, dp(0)));
        root.addView(cover, coverLp);
        attachOpenLayer(cover);
        root.addView(titleView);
        attachOpenLayer(titleView);
        root.addView(artistView);
        attachOpenLayer(artistView);
        root.addView(lineNow);
        attachOpenLayer(lineNow);
        root.addView(lineNext);
        attachOpenLayer(lineNext);
        lyricLayer = new android.widget.FrameLayout(this);
        lyricLayer.addView(scroll, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        scroll.setVisibility(View.GONE);
        android.widget.FrameLayout.LayoutParams railLp = new android.widget.FrameLayout.LayoutParams(dp(28),
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT);
        railLp.gravity = Gravity.END;
        lyricLayer.setOnClickListener(v -> { if (fullLyric) showFull(false); });
        LinearLayout.LayoutParams layerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        layerLp.bottomMargin = dp(52);
        root.addView(lyricLayer, layerLp);
        root.setOnTouchListener(new View.OnTouchListener() {
            float y0;
            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    y0 = e.getY();
                } else if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
                    float dy = e.getY() - y0;
                    if (dy < -dp(48)) {
                        showFull(true);
                    } else if (dy > dp(48) && fullLyric) {
                        showFull(false);
                    }
                }
                return false;
            }
        });
        LinearLayout progressRow = new LinearLayout(this);
        progressRow.setGravity(Gravity.CENTER_VERTICAL);
        seekBar = new SeekBar(this);
        seekBar.setSplitTrack(false);
        timeView = new TextView(this);
        timeView.setTextSize(9);
        timeView.setIncludeFontPadding(false);
        timeView.setTextColor(ThemeKit.sub(this));
        timeView.setPadding(dp(8), 0, dp(14), 0);
        timeView.setSingleLine(true);
        progressRow.addView(seekBar, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        progressRow.addView(timeView);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
                userSeeking = true;
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                userSeeking = false;
                PlayerService.seekTo(bar.getProgress());
            }
        });
        progressRow2 = progressRow;
        root.addView(progressRow);

        LinearLayout offsetRow = new LinearLayout(this);
        offsetRow.setGravity(Gravity.CENTER);
        TextView minus = new TextView(this);
        minus.setText("歌词 -0.5s");
        minus.setTextColor(ThemeKit.sub(this));
        minus.setTextSize(11);
        minus.setPadding(dp(10), dp(6), dp(10), dp(6));
        minus.setIncludeFontPadding(false);
        minus.setGravity(Gravity.CENTER);
        minus.setBackground(Glass.pill(this, false));
        minus.setOnClickListener(v -> shiftOffset(-500));
        TextView plus = new TextView(this);
        plus.setText("歌词 +0.5s");
        plus.setTextColor(ThemeKit.sub(this));
        plus.setTextSize(11);
        plus.setPadding(dp(10), dp(6), dp(10), dp(6));
        plus.setIncludeFontPadding(false);
        plus.setGravity(Gravity.CENTER);
        plus.setBackground(Glass.pill(this, false));
        plus.setOnClickListener(v -> shiftOffset(500));
        offsetRow.addView(minus);
        offsetRow.addView(plus);
        root.addView(offsetRow);

        root.addView(tools);
        LinearLayout colorRow = new LinearLayout(this);
        colorRow.setGravity(Gravity.CENTER);
        colorRow.setPadding(0, dp(6), 0, 0);
        final int[] palette = ThemeKit.isDark(this)
                ? new int[]{0xFF1DB954, 0xFFFF4D6D, 0xFF3D8BFF, 0xFFFFB300, 0xFF9C27B0, 0xFFFFFFFF}
                : new int[]{0xFF12833B, 0xFFD92B47, 0xFF1F6BD8, 0xFFC77F00, 0xFF7B1FA2, 0xFF111111};
        final java.util.ArrayList<android.view.View> dots = new java.util.ArrayList<>();
        for (int ci = 0; ci < palette.length; ci++) {
            final int cc = palette[ci];
            final android.view.View dot = new android.view.View(this);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(16), dp(16));
            dotLp.leftMargin = dp(9);
            dotLp.rightMargin = dp(9);
            dot.setLayoutParams(dotLp);
            dot.setBackground(circleDrawable(cc, false));
            dot.setOnClickListener(v -> {
                LyricColor.set(this, cc);
                current = -2;
                highlight(indexAt(PlayerService.position() + offsetMs));
                for (int k = 0; k < dots.size(); k++) {
                    dots.get(k).setBackground(circleDrawable(palette[k], palette[k] == cc));
                }
            });
            dots.add(dot);
            colorRow.addView(dot, dotLp);
        }
        int savedColor = LyricColor.get(this);
        for (int k = 0; k < palette.length; k++) {
            dots.get(k).setBackground(circleDrawable(palette[k], palette[k] == savedColor));
        }
        root.addView(colorRow);

        LinearLayout.LayoutParams controlsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        controlsLp.topMargin = dp(10);
        controlsLp.bottomMargin = dp(6);
        root.addView(controls, controlsLp);
        setContentView(root);
        InsetsKit.applyBottom(this, root);
        final LinearLayout upperTapGuard = root;
        upperTapGuard.setOnTouchListener(new View.OnTouchListener() {
            float downY;

            @Override
            public boolean onTouch(View v, android.view.MotionEvent e) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    downY = e.getY();
                    return false;
                }
                if (e.getAction() == android.view.MotionEvent.ACTION_UP) {
                    int limit = progressRow2 == null ? 0 : progressRow2.getTop();
                    boolean aboveBar = limit > 0 && downY > 0 && downY < limit;
                    float dy = e.getY() - downY;
                    if (aboveBar && !fullLyric && dy < -dp(36)) {
                        showFull(true);          // 进度条以上区域上滑 → 歌词页
                    } else if (limit > 0 && downY > 0 && downY < limit && fullLyric && dy > dp(36)) {
                        showFull(false);         // 下滑退回封面
                    } else if (aboveBar && Math.abs(dy) < dp(12)) {
                        showFull(!fullLyric);    // 轻点仍然切换
                    }
                }
                return false;
            }
        });

        applyTitles(song);
        int half = getResources().getDisplayMetrics().heightPixels / 2;
        lyricBox.setPadding(0, half, 0, half);
        root.setAlpha(0f);
        root.setTranslationY(dp(40));
        root.animate().alpha(1f).translationY(0f).setDuration(240).start();

        loadOffset();
        loadMeta();
        handler.postDelayed(this::retryLoadMeta, 350);
    }

    /**
     * 播放/暂停键：矢量图标 + 实心主题色圆底。
     * 以前是把 "▶" / "II" 当文字画在 TextView 里，字形的字身框和基线导致图标偏小、也不居中；
     * 现在用 padding 直接控制图标占圆的比例（72dp 圆 - 11dp 边距 → 图标区 50dp），
     * play/pause 两个图标的笔画高度都是 14/24，注视高度一致，切换时不会一跳一跳。
     */
    private android.widget.ImageView playCircle() {
        android.widget.ImageView view = new android.widget.ImageView(this);
        view.setImageResource(R.drawable.ic_play);
        // FIT_CENTER 会把 22dp 的矢量图放大到整个图标区（CENTER_INSIDE 只缩小不放大，图标就显得小）
        view.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        view.setColorFilter(ThemeKit.onAccent(this));
        view.setBackground(Glass.circle(this, ThemeKit.accent(this)));
        // 72dp 圆留 15dp 边距 → 图标区 42dp
        int pad = dp(15);
        view.setPadding(pad, pad, pad, pad);
        return view;
    }

    private float swipeDownY;
    private float swipeDownX;

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent ev) {
        int action = ev.getActionMasked();
        if (action == android.view.MotionEvent.ACTION_DOWN) {
            swipeDownY = ev.getY();
            swipeDownX = ev.getX();
        } else if (action == android.view.MotionEvent.ACTION_UP) {
            int limit = progressRow2 == null ? 0 : progressRow2.getTop();
            float dy = ev.getY() - swipeDownY;
            float dx = Math.abs(ev.getX() - swipeDownX);
            boolean upperArea = swipeDownY > 0 && (limit <= 0 || swipeDownY < limit);
            if (!fullLyric && upperArea && dy < -dp(36) && dx < dp(90) && Math.abs(dy) > dx * 1.2f) {
                showFull(true);          // 整个上半区上滑进歌词
            } else if (fullLyric && swipeDownY < dp(220) && dy > dp(36) && dx < dp(90)
                    && Math.abs(dy) > dx * 1.2f) {
                showFull(false);         // 顶部空白区下滑退出（不影响歌词列表滚动）
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void startDisc() {
        if (disc == null) {
            disc = android.animation.ObjectAnimator.ofFloat(cover, "rotation", 0f, 360f);
            disc.setDuration(24000);
            disc.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            disc.setInterpolator(new LinearInterpolator());
        }
        if (!disc.isStarted()) {
            disc.start();
        } else if (disc.isPaused()) {
            disc.resume();
        }
    }

    private void pauseDisc() {
        if (disc != null && disc.isRunning()) {
            disc.pause();
        }
    }

    private File metaDir() {
        // 按登录账号分目录（accounts/<key>/meta）：换账号互不干扰，切回原账号复用缓存
        if (song != null && DeviceStore.isDeviceSong(this, song)) {
            return DeviceStore.lyricsDir(this);
        }
        return AccountScope.metaDir(this);
    }

    private android.content.SharedPreferences chosenPrefs() {
        if (song != null && DeviceStore.isDeviceSong(this, song)) {
            return DeviceStore.chosenPrefs(this);
        }
        return AccountScope.chosenPrefs(this);
    }

    private File coverDir() {
        return AccountScope.coverDir(this);
    }

    private String id() {
        return song == null ? "unknown" : song.id;
    }

    private void loadMeta() {
        if (song == null) {
            showHint("没有正在播放的歌曲");
            return;
        }
        final int gen = ++metaGen;
        final String songName = song.name;
        final String sid = id();
        String chosenLyric = null;
        try {
            android.content.SharedPreferences sp = chosenPrefs();
            chosenLyric = sp.getString("i:" + sid, null);
            if (chosenLyric == null) {
                // 兼容旧版按文件名保存的歌词；新数据只按唯一 id 保存，避免同名歌曲串用
                chosenLyric = sp.getString("n:" + (song.name == null ? "" : song.name), null);
            }
        } catch (Exception ignored) {
        }
        if (chosenLyric != null && chosenLyric.length() > 0) {
            showLyrics(parse(chosenLyric));
            loadCoverOnly();
            return;
        }
        File lrcFile = new File(metaDir(), safe(sid) + ".lrc");
        File coverFile = new File(coverDir(), safe(sid) + ".img");
        Diag.log(this, "loadMeta " + songName + " freshLyric=" + fresh(lrcFile));
        if (lrcFile.exists() && lrcFile.length() > 0) {
            // 过期缓存也先显示，后台再刷新；比退后台回来只剩“歌词加载中”强得多
            showLyrics(parse(readText(lrcFile)));
        } else {
            showHint("歌词加载中…");
        }
        if (fresh(coverFile)) {
            Bitmap cached = decodeSampled(coverFile);
            if (cached != null) {
                cover.setImageBitmap(round(cached));
            }
        }
        final boolean chosen = new File(metaDir(), safe(sid) + ".chosen").exists();
        final boolean needLyric = !fresh(lrcFile) && !chosen;
        final boolean needCover = !fresh(coverFile);
        if (needLyric || needCover) {
            metaLoadingId = sid;
            metaLoadingAt = System.currentTimeMillis();
        } else {
            metaLoadingId = null;
        }
        new Thread(() -> {
            List<Line> parsed = null;
            if (needLyric) {
                String lyric = fetchBestLyric(song);
                if (gen == metaGen && lyric != null) {
                    writeText(lrcFile, lyric);
                    parsed = parse(lyric);
                }
                Diag.log(PlayerActivity.this, "lyric fetch " + (lyric != null ? "ok" : "fail") + " " + songName);
            }
            if (needCover) {
                byte[] bytes = fetchCover(songName);
                if (gen == metaGen && bytes != null) {
                    try {
                        writeBytes(coverFile, bytes);
                    } catch (Exception ignored) {
                    }
                    final Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                    if (bitmap != null) {
                        handler.post(() -> {
                            if (gen == metaGen && sid.equals(id()) && !isFinishing() && !isDestroyed()) {
                                cover.setImageBitmap(round(bitmap));
                            }
                        });
                    }
                }
            }
            if (parsed != null) {
                final List<Line> result = parsed;
                handler.post(() -> {
                    if (gen == metaGen && sid.equals(id()) && !isFinishing() && !isDestroyed()) {
                        showLyrics(result);
                    }
                });
            } else if (needLyric) {
                handler.post(() -> {
                    if (gen == metaGen && sid.equals(id()) && lines.isEmpty() && !isFinishing()) {
                        showHint("没找到歌词，可点「换歌词」再搜");
                    }
                });
            }
            handler.post(() -> {
                if (gen == metaGen && sid.equals(metaLoadingId)) {
                    metaLoadingId = null;
                }
            });
        }).start();
    }

    private void applyTitles(Song item) {
        if (item == null) {
            titleView.setText("未在播放");
            artistView.setText("回到列表里点一首歌开始");
            return;
        }
        String[] pair = SongName.of(item, Organize.enabled(this));
        titleView.setText(pair[1].length() == 0 ? item.name : pair[1]);
        artistView.setText(pair[0].length() == 0 ? "未知歌手" : pair[0]);
    }

    private String[] split(String name) {
        String raw = name == null ? "" : name;
        int dot = raw.lastIndexOf('.');
        if (dot > 0) {
            raw = raw.substring(0, dot);
        }
        int at = raw.indexOf(" - ");
        if (at > 0) {
            return new String[]{raw.substring(0, at).trim(), raw.substring(at + 3).trim()};
        }
        at = raw.indexOf('-');
        if (at > 0) {
            return new String[]{raw.substring(0, at).trim(), raw.substring(at + 1).trim()};
        }
        return new String[]{"", raw.trim()};
    }

    private String fetchBestLyric(Song target) {
        // 与“换歌词”手动搜索使用同一套歌名归一化（去掉 [mqms2]/(1)、纠正顺序），
        // 否则自动搜索会把后缀当歌名查不到，而手动搜索又能找到。
        String[] pair = SongName.of(target, Organize.enabled(this));
        String title = pair[1] == null ? "" : pair[1].trim();
        String artist = pair[0] == null ? "" : pair[0].trim();
        if (title.length() == 0 && target != null) {
            String[] raw = split(target.name);
            title = raw[1];
            if (artist.length() == 0) {
                artist = raw[0];
            }
        }
        if (title.length() == 0) {
            return null;
        }
        int trackMs = 0;
        for (int i = 0; i < 8 && trackMs <= 0; i++) {
            trackMs = PlayerService.duration();
            if (trackMs <= 0) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException ignored) {
                }
            }
        }
        String query = artist.length() == 0 ? title : artist + " " + title;
        java.util.List<String> pool = collectLyricPool(query, title, artist);
        // 自动先查“歌手+歌名”；歌手写法不同/文件里歌手为空时，再只按歌名查一次
        if (pool.isEmpty() && artist.length() > 0) {
            pool = collectLyricPool(title, title, "");
        }
        // 仍找不到时去掉 Live/现场版 等版本词再试（手动搜索可用，自动也应尽量先拿到）
        String baseTitle = SongName.versionBase(title);
        if (pool.isEmpty() && baseTitle.length() > 0 && !baseTitle.equals(title)) {
            pool = collectLyricPool(artist.length() == 0 ? baseTitle : artist + " " + baseTitle,
                    baseTitle, artist);
            if (pool.isEmpty() && artist.length() > 0) {
                pool = collectLyricPool(baseTitle, baseTitle, "");
            }
        }
        return pickBestByDuration(pool, trackMs);
    }

    private java.util.List<String> collectLyricPool(String query, String title, String artist) {
        java.util.List<String> pool = new java.util.ArrayList<String>();
        try {
            String body = http("https://music.163.com/api/search/get?s=" + URLEncoder.encode(query, "UTF-8")
                    + "&type=1&limit=5", "https://music.163.com");
            JSONObject result = new JSONObject(unwrap(body)).optJSONObject("result");
            JSONArray songs = result == null ? null : result.optJSONArray("songs");
            if (songs != null) {
                for (int i = 0; i < songs.length(); i++) {
                    JSONObject item = songs.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    long sid = item.optLong("id", 0);
                    if (sid == 0) {
                        continue;
                    }
                    String lrcBody = http("https://music.163.com/api/song/lyric?id=" + sid + "&lv=1&kv=1&tv=-1",
                            "https://music.163.com");
                    JSONObject lrc = new JSONObject(unwrap(lrcBody)).optJSONObject("lrc");
                    String lyric = lrc == null ? "" : lrc.optString("lyric", "");
                    if (usable(lyric)) {
                        pool.add(lyric);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            String body = http("https://lrclib.net/api/search?track_name=" + URLEncoder.encode(title, "UTF-8")
                    + "&artist_name=" + URLEncoder.encode(artist, "UTF-8"), "https://lrclib.net");
            JSONArray array = new JSONArray(unwrap(body));
            for (int i = 0; i < array.length() && pool.size() < 10; i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String lyric = item.optString("syncedLyrics", "");
                if (usable(lyric)) {
                    pool.add(lyric);
                }
            }
        } catch (Exception ignored) {
        }
        pool.addAll(extraLyrics(query, title, artist));
        return pool;
    }

    /** 歌词最后一句时间（毫秒） */
    private int lastTimeOf(String lrc) {
        int last = 0;
        int end = 0;
        while (true) {
            int open = lrc.indexOf('[', end);
            int close = open < 0 ? -1 : lrc.indexOf(']', open);
            if (open < 0 || close < 0) {
                break;
            }
            String tag = lrc.substring(open + 1, close);
            if (tag.indexOf(':') > 0) {
                try {
                    String[] parts = tag.split(":");
                    int min = Integer.parseInt(parts[0]);
                    String secPart = parts[1];
                    int sec;
                    int frac = 0;
                    int dot = secPart.indexOf('.');
                    if (dot >= 0) {
                        sec = Integer.parseInt(secPart.substring(0, dot));
                        String f = secPart.substring(dot + 1);
                        frac = Integer.parseInt(f.length() > 3 ? f.substring(0, 3) : f);
                        if (f.length() == 2) {
                            frac *= 10;
                        } else if (f.length() == 1) {
                            frac *= 100;
                        }
                    } else {
                        sec = Integer.parseInt(secPart.trim());
                    }
                    last = Math.max(last, (min * 60 + sec) * 1000 + frac);
                } catch (Exception ignored) {
                }
            }
            end = close + 1;
        }
        return last;
    }

    /** 用真实时长挑最吻合的一版；即便都对不上也返回最接近的一版，用户可再点“换歌词”手动纠正。 */
    private String pickBestByDuration(java.util.List<String> pool, int trackMs) {
        if (pool.isEmpty()) {
            return null;
        }
        String best = null;
        int bestDiff = Integer.MAX_VALUE;
        for (String lrc : pool) {
            int diff = trackMs > 0 ? Math.abs(lastTimeOf(lrc) - trackMs) : 0;
            if (diff < bestDiff) {
                bestDiff = diff;
                best = lrc;
            }
        }
        return best;
    }

    private java.util.List<String> extraLyrics(String query, String title, String artist) {
        java.util.List<String> extra = new java.util.ArrayList<String>();
        try {
            String body = http("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&p=1&n=3&w="
                    + URLEncoder.encode(query, "UTF-8") + "&cr=1", "https://y.qq.com/");
            JSONObject data = new JSONObject(unwrap(body)).optJSONObject("data");
            JSONObject wrap = data == null ? null : data.optJSONObject("song");
            JSONArray list = wrap == null ? null : wrap.optJSONArray("list");
            if (list != null) {
                for (int i = 0; i < list.length() && i < 3; i++) {
                    String mid = list.optJSONObject(i) == null ? "" : list.optJSONObject(i).optString("songmid", "");
                    if (mid.length() == 0) {
                        continue;
                    }
                    String lyric = qqLyric(mid);
                    if (usable(lyric)) {
                        extra.add(lyric);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            String body = http("https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword="
                    + URLEncoder.encode(query, "UTF-8"), "https://www.kugou.com/");
            JSONArray candidates = new JSONObject(unwrap(body)).optJSONArray("candidates");
            if (candidates != null) {
                for (int i = 0; i < candidates.length() && i < 3; i++) {
                    JSONObject item = candidates.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String lyric = kugouLyric(item.optString("id", ""), item.optString("accesskey", ""));
                    if (usable(lyric)) {
                        extra.add(lyric);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return extra;
    }

    private String qqLyric(String mid) {
        try {
            String body = http("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=" + mid
                    + "&format=json&nobase64=1&g_tk=5381", "https://y.qq.com/");
            String lyric = new JSONObject(unwrap(body)).optString("lyric", "");
            if (lyric.indexOf('[') >= 0) {
                return lyric;
            }
            byte[] raw = android.util.Base64.decode(lyric, android.util.Base64.DEFAULT);
            return new String(raw, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private String kugouLyric(String id, String key) {
        if (id.length() == 0 || key.length() == 0) {
            return "";
        }
        try {
            String body = http("https://lyrics.kugou.com/download?ver=1&client=pc&id=" + id
                    + "&accesskey=" + key + "&fmt=lrc&charset=utf8", "https://www.kugou.com/");
            String content = new JSONObject(unwrap(body)).optString("content", "");
            if (content.indexOf('[') >= 0) {
                return content;
            }
            byte[] raw = android.util.Base64.decode(content, android.util.Base64.DEFAULT);
            return new String(raw, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private byte[] fetchCover(String name) {
        return CoverCache.fetchBytes(name);
    }

    private void showLyrics(List<Line> loaded) {
        lines.clear();
        lineViews.clear();
        lyricBox.removeAllViews();
        if (loaded != null) {
            lines.addAll(loaded);
        }
        if (lines.isEmpty()) {
            LyricLive.clear();
            clearKaraokeNow();
            showHint("暂无歌词");
            return;
        }
        for (int i = 0; i < lines.size(); i++) {
            final Line line = lines.get(i);
            TextView tv = new SweepTextView(this);
            tv.setText(line.text);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(15);
            tv.setTextColor(ThemeKit.dim(this));
            tv.setPadding(dp(8), dp(9), dp(8), dp(9));
            tv.setOnClickListener(v -> PlayerService.seekTo(Math.max(0, line.ms - offsetMs)));
            android.widget.LinearLayout.LayoutParams tvLp = new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
            tvLp.gravity = Gravity.CENTER_HORIZONTAL;
            lyricBox.addView(tv, tvLp);
            lineViews.add(tv);
        }
        current = -2;
        int[] ts = new int[lines.size()];
        String[] xs = new String[lines.size()];
        for (int i = 0; i < lines.size(); i++) {
            ts[i] = lines.get(i).ms;
            xs[i] = lines.get(i).text;
        }
        LyricLive.setLines(ts, xs, id());
        int index = indexAt(PlayerService.position() + offsetMs);
        snapNextScroll = fullLyric && index >= 0;
        highlight(index);
        snapNextScroll = false;
        if (fullLyric) {
            // 歌词页里切歌/换歌词后也直接居中，不等下一句
            snapToCurrentOnNextDraw(index);
        }
    }

    private void showHint(String text) {
        lyricBox.removeAllViews();
        lineViews.clear();
        LyricLive.clear();
        clearKaraokeNow();
        TextView hint = new TextView(this);
        hint.setText(text);
        hint.setTextColor(ThemeKit.dim(this));
        hint.setTextSize(14);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(40), 0, 0);
        lyricBox.addView(hint);
    }

    /** 切歌/无歌词时清掉全局与播放页两行，避免上一首歌词残留。 */
    private void clearKaraokeNow() {
        LyricLive.clear();
        if (lineNow != null) {
            lineNow.setLine("", 0f, ThemeKit.dim(this), ThemeKit.dim(this));
        }
        if (lineNext != null) {
            lineNext.setLine("", 0f, ThemeKit.dim(this), ThemeKit.dim(this));
        }
    }

    private int indexAt(int ms) {
        int index = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).ms <= ms) {
                index = i;
            } else {
                break;
            }
        }
        return index;
    }

    private int lastColoredColor;
    private int lastSweptIndex = -1;
    private long lastSweepLog;
    private long lastNowLog;

    /** 行级配色：唱过的行用高亮色（含整段变色的 Spannable），还没唱的用暗灰 */
    private void colorLines(int index) {
        int lit = com.grok.cloudmusic.LyricColor.get(this);
        if (index == lastColoredIndex && lit == lastColoredColor) {
            return;
        }
        lastColoredIndex = index;
        lastColoredColor = lit;
        if (lastSweptIndex >= 0 && lastSweptIndex != index && lastSweptIndex < lineViews.size()
                && lineViews.get(lastSweptIndex) instanceof SweepTextView) {
            ((SweepTextView) lineViews.get(lastSweptIndex)).clearSweep();
        }
        lastSweptIndex = index;
        Diag.log(this, "lyric line=" + index + " lit=" + Integer.toHexString(lit)
                + " views=" + lineViews.size());
        for (int i = 0; i < lineViews.size(); i++) {
            if (i == index) {
                // 当前行由逐字染色负责
                continue;
            }
            TextView tv = lineViews.get(i);
            String plain = lines.get(i).text;
            if (i < index) {
                // 唱过的行：整行直接贴一个全高亮色的 Spannable，
                // 不再依赖它以前残留的 span，也不受 setTextColor 被 span 覆盖的影响
                SpannableString litLine = new SpannableString(plain);
                if (plain.length() > 0) {
                    litLine.setSpan(new ForegroundColorSpan(lit), 0, plain.length(),
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                tv.setText(litLine);
            } else {
                tv.setText(plain);
                tv.setTextColor(ThemeKit.dim(this));
            }
        }
    }

    /**
     * 只负责「当前行放大加粗 + 滚到中间」。
     *
     * <p>以前这里还会 tv.setText(纯文本) 并统一刷颜色，结果是把逐字染色用的 Spannable
     * 抹成字符串（表现为换行时颜色闪一下就没了），而颜色又在 showLyrics/highlight/paintKaraoke
     * 三处各写一遍互相覆盖。现在文本和颜色分别只由 paintKaraoke / colorLines 负责。
     */
    private void highlight(int index) {
        if (index == current) {
            return;
        }
        current = index;
        for (int i = 0; i < lineViews.size(); i++) {
            TextView tv = lineViews.get(i);
            boolean active = i == index;
            tv.setTextSize(active ? 18 : 15);
            tv.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        if (index >= 0) {
            lastColoredIndex = -1;
            colorLines(index);
            paintKaraoke(index, PlayerService.position() + offsetMs);
        }
        if (index >= 0 && index < lineViews.size()) {
            final TextView line = lineViews.get(index);
            final boolean snap = snapNextScroll;
            snapNextScroll = false;
            scroll.post(() -> {
                if (index != current || scroll.getVisibility() != View.VISIBLE) {
                    return;
                }
                int screenHalf = getResources().getDisplayMetrics().heightPixels / 2;
                int raise = dp(104);
                int y = Math.max(0, line.getTop() + line.getHeight() / 2 - screenHalf + raise);
                if (snap) {
                    // 进入歌词页：直接跳到位（不播滚动动画），并取消可能还在跑的平滑滚动
                    scroll.scrollTo(0, y);
                    scroll.smoothScrollBy(0, 0);
                    Diag.log(PlayerActivity.this, "lyric snap idx=" + index + " y=" + y
                            + " top=" + line.getTop() + " h=" + line.getHeight()
                            + " scrollY=" + scroll.getScrollY()
                            + " sh=" + scroll.getHeight()
                            + " ch=" + (scroll.getChildCount() > 0 ? scroll.getChildAt(0).getHeight() : -1));
                } else {
                    scroll.smoothScrollTo(0, y);
                }
            });
        }
    }

    /**
     * 进入歌词页时，等这一帧布局完成（onPreDraw）再把当前行直接摆到居中位置。
     *
     * <p>歌词列表之前是 GONE，刚变 VISIBLE 时 line.getTop()/getHeight() 还是旧值或 0；
     * 只靠 highlight 里 post 的那次 scroll 可能赶在 layout 之前把位置算错。这里在 onPreDraw
     * 再校正一次，并且直接用 scrollTo（不用滚动动画），进歌词页第一帧就是居中的。
     */
    private void snapToCurrentOnNextDraw(final int index) {
        if (scroll == null || index < 0 || index >= lineViews.size()) {
            return;
        }
        final ViewTreeObserver vto = scroll.getViewTreeObserver();
        if (snapPreDrawListener != null) {
            try {
                vto.removeOnPreDrawListener(snapPreDrawListener);
            } catch (Throwable ignored) {
            }
            snapPreDrawListener = null;
        }
        ViewTreeObserver.OnPreDrawListener listener = new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                if (!vto.isAlive()) {
                    return true;
                }
                vto.removeOnPreDrawListener(this);
                if (snapPreDrawListener == this) {
                    snapPreDrawListener = null;
                }
                if (!fullLyric || index != current || index >= lineViews.size()) {
                    return true;
                }
                TextView line = lineViews.get(index);
                int screenHalf = getResources().getDisplayMetrics().heightPixels / 2;
                int raise = dp(104);
                int y = Math.max(0, line.getTop() + line.getHeight() / 2 - screenHalf + raise);
                scroll.scrollTo(0, y);
                scroll.smoothScrollBy(0, 0);
                Diag.log(PlayerActivity.this, "lyric snap preDraw idx=" + index + " y=" + y
                        + " top=" + line.getTop() + " h=" + line.getHeight()
                        + " scrollY=" + scroll.getScrollY()
                        + " sh=" + scroll.getHeight()
                        + " ch=" + (scroll.getChildCount() > 0 ? scroll.getChildAt(0).getHeight() : -1));
                return true;
            }
        };
        snapPreDrawListener = listener;
        try {
            vto.addOnPreDrawListener(listener);
        } catch (Throwable ignored) {
        }
    }

    private List<Line> parse(String lrc) {
        List<Line> out = new ArrayList<Line>();
        if (lrc == null) {
            return out;
        }
        int offset = 0;
        String[] rows = lrc.split("\\r?\\n");
        for (String row : rows) {
            String text = row.trim();
            if (text.startsWith("[offset:")) {
                try {
                    offset = Integer.parseInt(text.substring(8, text.length() - 1).trim());
                } catch (Exception ignored) {
                }
                continue;
            }
            int end = 0;
            List<Integer> times = new ArrayList<Integer>();
            while (true) {
                int open = text.indexOf('[', end);
                int close = open < 0 ? -1 : text.indexOf(']', open);
                if (open < 0 || close < 0) {
                    break;
                }
                String tag = text.substring(open + 1, close);
                if (tag.indexOf(':') > 0) {
                    String[] parts = tag.split(":");
                    try {
                        int min = Integer.parseInt(parts[0]);
                        String secPart = parts[1];
                        int sec;
                        int frac = 0;
                        int dot = secPart.indexOf('.');
                        if (dot >= 0) {
                            sec = Integer.parseInt(secPart.substring(0, dot));
                            String fracStr = secPart.substring(dot + 1);
                            frac = Integer.parseInt(fracStr.length() > 3 ? fracStr.substring(0, 3) : fracStr);
                            if (fracStr.length() == 2) {
                                frac *= 10;
                            } else if (fracStr.length() == 1) {
                                frac *= 100;
                            }
                        } else {
                            sec = Integer.parseInt(secPart.trim());
                        }
                        times.add((min * 60 + sec) * 1000 + frac + offset);
                    } catch (Exception ignored) {
                    }
                }
                end = close + 1;
            }
            if (times.isEmpty()) {
                continue;
            }
            String content = text.substring(end).trim();
            if (content.length() == 0) {
                continue;
            }
            for (Integer ms : times) {
                out.add(new Line(ms, content));
            }
        }
        java.util.Collections.sort(out, (a, b) -> a.ms - b.ms);
        return out;
    }

    private Bitmap round(Bitmap src) {
        int size = Math.min(src.getWidth(), src.getHeight());
        Bitmap square = Bitmap.createBitmap(src, (src.getWidth() - size) / 2, (src.getHeight() - size) / 2, size, size);
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setShader(new BitmapShader(square, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint);
        return out;
    }

    private static boolean usable(String lyric) {
        return lyric != null && lyric.indexOf('[') >= 0 && lyric.indexOf(':') >= 0;
    }

    private static boolean fresh(File file) {
        return file.exists() && file.length() > 0 && System.currentTimeMillis() - file.lastModified() < TTL;
    }

    private static String safe(String id) {
        return id == null ? "unknown" : id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String unwrap(String body) {
        if (body == null) {
            return "{}";
        }
        String text = body.trim();
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        start = text.indexOf('[');
        end = text.lastIndexOf(']');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return text;
    }

    private static String http(String url, String referer) {
        byte[] bytes = httpBytes(url, referer);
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
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("User-Agent", UA);
            if (referer != null) {
                conn.setRequestProperty("Referer", referer);
            }
            InputStream in = conn.getResponseCode() >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) {
                return null;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readText(File file) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) {
                off += n;
            }
            return new String(buf, 0, off, "UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void writeText(File file, String text) {
        try {
            writeBytes(file, text == null ? new byte[0] : text.getBytes("UTF-8"));
        } catch (Exception ignored) {
        }
    }

    private static void writeBytes(File file, byte[] bytes) throws Exception {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        FileOutputStream out = new FileOutputStream(file);
        out.write(bytes);
        out.close();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            ThemeKit.applyWindow(this);
            Diag.log(this, "windowFocus statusBar=" + Integer.toHexString(getWindow().getStatusBarColor())
                    + " navBar=" + Integer.toHexString(getWindow().getNavigationBarColor())
                    + " dark=" + ThemeKit.isDark(this));
        }
    }

    @Override
    protected void onResume() {
        ThemeKit.applyWindow(this);
        super.onResume();
        // 通知栏媒体卡片可以切播放模式；回到播放页时同步一下模式图标
        refreshModeIcon();
        // 颜色监听放在这里跟 onPause 的 remove 配对：只写在 onCreate 的话，
        // 退过一次后台回来，从别处改歌词颜色播放页就不再同步了
        com.grok.cloudmusic.LyricColor.addListener(colorListener);
        if (!endedRegistered) {
            // 只监听“新曲开始”，用来换标题/歌词；TRACK_ENDED 不处理，
            // 自动下一首只由 PlayerService 触发，界面再跳一次会连跳两首。
            android.content.IntentFilter filter = new android.content.IntentFilter(PlayerService.ACTION_TRACK_STARTED);
            filter.addAction(Favorite.ACTION_FAVORITE_CHANGED);
            filter.addAction(LyricSync.ACTION_LYRIC_SYNCED);
            try {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    registerReceiver(startedReceiver, filter, RECEIVER_NOT_EXPORTED);
                } else {
                    registerReceiver(startedReceiver, filter);
                }
            } catch (Exception ignored) {
            }
            endedRegistered = true;
        }
        ticking = true;
        if (LyricBus.pendingLyric != null) {
            // 手动换歌词/改歌词：让还在跑的自动歌词线程失效，不能再覆盖刚选的词
            metaGen++;
            showLyrics(parse(LyricBus.pendingLyric));
            LyricBus.pendingLyric = null;
        }
        Diag.log(this, "PlayerActivity onResume song=" + (song == null ? "null" : song.name)
                + " lines=" + lines.size() + " loading=" + metaLoadingId);
        if (song != null && lines.isEmpty()) {
            boolean loading = id().equals(metaLoadingId)
                    && System.currentTimeMillis() - metaLoadingAt < 15000L;
            if (!loading) {
                Diag.log(this, "resume reload lyric " + song.name);
                loadMeta();
            }
        }
        playBtn.setImageResource(PlayerService.playing() ? R.drawable.ic_pause : R.drawable.ic_play);
        updateDownloadUi();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        Diag.log(this, "PlayerActivity onPause song=" + (song == null ? "null" : song.name));
        if (endedRegistered) {
            try {
                unregisterReceiver(startedReceiver);
            } catch (Exception ignored) {
            }
            endedRegistered = false;
        }
        ticking = false;
        // 碟片是 INFINITE 的 ObjectAnimator，不停就会在后台一直按 60fps 转（白烧电）
        pauseDisc();
        com.grok.cloudmusic.LyricColor.removeListener(colorListener);
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        // 动画、定时任务、颜色回调全部在这里收干净，避免退页后还在驱动已销毁的 View
        ticking = false;
        metaGen++;
        handler.removeCallbacksAndMessages(null);
        com.grok.cloudmusic.LyricColor.removeListener(colorListener);
        if (disc != null) {
            try {
                disc.cancel();
            } catch (Exception ignored) {
            }
            disc = null;
        }
        super.onDestroy();
    }

    @Override
    public void finish() {
        // 全屏歌词页按返回（系统返回或左上角返回箭头）直接回主页，不再先退回封面页、
        // 要按两下才会回到列表定位。想从歌词页回封面页可以下滑或点歌词层空白处。
        Diag.log(this, "PlayerActivity finish fullLyric=" + fullLyric);
        // 缓存清理放后台，别在返回动画时占主线程
        final android.content.Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                CacheClean.trimIfHuge(app);
            }
        }).start();
        super.finish();
        overridePendingTransition(R.anim.hold, R.anim.slide_down_out);
    }

    private static class Line {
        final int ms;
        final String text;

        Line(int ms, String text) {
            this.ms = ms;
            this.text = text;
        }
    }

    private static class LocaleHolder {
        static final java.util.Locale US = java.util.Locale.US;
    }

    private void shiftOffset(int delta) {
        synchronized (Favorite.STATE_LOCK) {
        // 统一口径：±500ms 步进、总范围 ±30s（与 iOS 对齐，PC 上限 15s 是其自身限制）。
        int next = offsetMs + delta;
        if (next > 30000) next = 30000;
        if (next < -30000) next = -30000;
        offsetMs = next;
        current = -2;
        highlight(indexAt(PlayerService.position() + offsetMs));
        String sid = song == null ? "" : song.id;
        try {
            java.io.File dir = metaDir();
            java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(dir, safe(sid) + ".off"));
            out.write(Integer.toString(offsetMs).getBytes("UTF-8"));
            out.close();
            // 设备级歌曲：歌词/偏移只走设备层，不镜像账号层、不触发账号同步。
            boolean device = song != null && DeviceStore.isDeviceSong(this, song);
            if (!device) {
                // 歌词时间偏移改了就触发云同步
                LyricSync.markDirty(this);
            }
        } catch (Exception ignored) {
        }
        }
    }

    private void loadOffset() {
        String sid = song == null ? "" : song.id;
        // 切歌时先归零：上一首的 .off 不能沿用到没有设置偏移的新歌上
        offsetMs = 0;
        try {
            java.io.File f = new java.io.File(metaDir(), safe(sid) + ".off");
            if (f.exists()) {
                offsetMs = Math.max(-30000, Math.min(30000, Integer.parseInt(readText(f).trim())));
            }
        } catch (Exception ignored) {
        }
    }


    /** KTV 逐字染色：本行按进度从 0% 到 100% 依次变绿 */
    private void paintKaraoke(int index, int posMs) {
        if (index < 0 || index >= lines.size()) {
            return;
        }
        Line line = lines.get(index);
        int start = line.ms;
        int end = index + 1 < lines.size() ? lines.get(index + 1).ms : line.ms + 4000;
        float ratio = end > start ? (posMs - start) / (float) (end - start) : 1f;
        if (ratio < 0f) {
            ratio = 0f;
        }
        if (ratio > 1f) {
            ratio = 1f;
        }
        int len = line.text.length();
        int colored = (int) Math.ceil(len * ratio);
        SpannableString spanned = new SpannableString(line.text);
        float progressPerChar = ratio * len;
        // 颜色每次重绘只读一次：原先在逐字循环里调 LyricColor.get()，
        // 每次都要 getSharedPreferences + getInt，一行英文歌词就要读上百次
        final int litColor = com.grok.cloudmusic.LyricColor.get(this);
        for (int i = 0; i < len; i++) {
            float local = Math.max(0f, Math.min(1f, progressPerChar - i));
            int color;
            if (local >= 1f) {
                color = litColor;
            } else if (local <= 0f) {
                color = ThemeKit.lyricDim(this);
            } else {
                int r0 = 0x80, g0 = 0x80, b0 = 0x80;
                int lit = litColor;
                int r1 = (lit >> 16) & 0xFF, g1 = (lit >> 8) & 0xFF, b1 = lit & 0xFF;
                int r = (int) (r0 + (r1 - r0) * local);
                int g = (int) (g0 + (g1 - g0) * local);
                int b = (int) (b0 + (b1 - b0) * local);
                color = 0xFF000000 | (r << 16) | (g << 8) | b;
            }
            spanned.setSpan(new ForegroundColorSpan(color), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        if (lineNow != null) {
            lineNow.setLine(line.text, ratio, litColor, ThemeKit.lyricDim(this));
        }
        if (lineNext != null) {
            lineNext.setLine(index + 1 < lines.size() ? lines.get(index + 1).text : "",
                    -1f, litColor, ThemeKit.lyricDim(this));
        }
        if (index >= 0 && index < lineViews.size()) {
            TextView cur = lineViews.get(index);
            if (cur instanceof SweepTextView) {
                // 当前行用自绘扫光：整行暗色 + 按进度裁出高亮那一段，填充边界是连续的
                if (!line.text.contentEquals(cur.getText())) {
                    cur.setText(line.text);
                }
                ((SweepTextView) cur).setSweep(litColor, ThemeKit.lyricDim(this), ratio);
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastSweepLog > 1500L) {
                    lastSweepLog = nowMs;
                    Diag.log(this, "sweep idx=" + index + " ratio=" + ratio
                            + " w=" + cur.getWidth() + " h=" + cur.getHeight());
                }
            } else {
                cur.setText(spanned);
            }
        }
        LyricLive.text = line.text;
        LyricLive.progress = ratio;
        LyricLive.active = true;
    }

    /** 第一层（封面+两行歌词）/ 第二层（全屏歌词）切换 */
    private void showFull(boolean full) {
        if (fullLyric == full) {
            return;
        }
        fullLyric = full;
        if (layerSpacer != null) {
            layerSpacer.setVisibility(full ? View.GONE : View.VISIBLE);
            LinearLayout.LayoutParams spacerLp = new LinearLayout.LayoutParams(1, 0, full ? 0f : 1f);
            layerSpacer.setLayoutParams(spacerLp);
        }
        if (lyricLayer != null) {
            lyricLayer.animate().cancel();
            lyricLayer.setVisibility(View.VISIBLE);
            lyricLayer.setAlpha(1f);
            lyricLayer.setTranslationY(0f);
        }
        // 这几层直接切显隐：来回切时不再叠加位移动画，避免封面位置跳/卡
        showLayer(cover, !full);
        showLayer(titleView, !full);
        showLayer(artistView, !full);
        showLayer(lineNow, !full);
        showLayer(lineNext, !full);
        if (scroll != null) {
            scroll.animate().cancel();
            if (full) {
                scroll.setVisibility(View.VISIBLE);
                scroll.setAlpha(0f);
                scroll.setTranslationY(dp(48));
                scroll.animate().alpha(1f).translationY(0f).setDuration(240).start();
            } else {
                scroll.animate().alpha(0f).translationY(dp(48)).setDuration(200).withEndAction(new Runnable() {
                    @Override
                    public void run() {
                        scroll.setVisibility(View.GONE);
                    }
                }).start();
            }
        }
        if (full) {
            int index = indexAt(PlayerService.position() + offsetMs);
            // 进歌词页：current 通常已经是这一句（歌词载入时 highlight 过），
            // 不重置的话 highlight 会直接 return，既不重排也不滚动，只能等下一句才居中。
            current = -2;
            snapNextScroll = index >= 0;
            highlight(index);
            snapNextScroll = false;
            snapToCurrentOnNextDraw(index);
            Diag.log(this, "lyric full index=" + index + " pos=" + PlayerService.position()
                    + " offset=" + offsetMs);
            scroll.postDelayed(() -> Diag.log(this, "lyric snap after scrollY=" + scroll.getScrollY()
                    + " sh=" + scroll.getHeight()
                    + " ch=" + (scroll.getChildCount() > 0 ? scroll.getChildAt(0).getHeight() : -1)), 500L);
        }
        if (lyricBox != null) {
            int half = getResources().getDisplayMetrics().heightPixels / 2;
            lyricBox.setPadding(0, half, 0, half);
        }

    }

    private void showLayer(View view, boolean show) {
        if (view == null) {
            return;
        }
        view.animate().cancel();
        view.setTranslationY(0f);
        view.setAlpha(1f);
        view.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    /** 桌面歌词开关 */
    private void toggleFloat() {
        if (FloatLyricService.isRunning()) {
            FloatLyricService.stop(this);
            if (floatBtn != null) {
                floatBtn.setText("桌面歌词");
            }
            return;
        }
        if (!android.provider.Settings.canDrawOverlays(this)) {
            try {
                startActivity(new android.content.Intent(
                        android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName())));
            } catch (Exception ignored) {
            }
            return;
        }
        FloatLyricService.start(this);
        if (floatBtn != null) {
            floatBtn.setText("关闭桌面歌词");
        }
    }

    private void attachOpenLayer(View view) {
        if (view == null) {
            return;
        }
        view.setClickable(true);
        view.setOnClickListener(v -> {
            if (!fullLyric) {
                showFull(true);
            }
        });
    }

    private void loadCoverOnly() {
        final int gen = ++metaGen;
        final String sid = id();
        File coverFile = new File(coverDir(), safe(sid) + ".img");
        if (fresh(coverFile)) {
            Bitmap cached = BitmapFactory.decodeFile(coverFile.getAbsolutePath());
            if (cached != null) {
                cover.setImageBitmap(round(cached));
            }
            return;
        }
        final String coverName = song == null ? "" : song.name;
        new Thread(() -> {
            byte[] bytes = fetchCover(coverName);
            if (gen == metaGen && bytes != null) {
                try {
                    writeBytes(coverFile, bytes);
                } catch (Exception ignored) {
                }
                final Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
                if (bitmap != null) {
                    runOnUiThread(() -> {
                        if (gen == metaGen && sid.equals(id()) && !isFinishing() && !isDestroyed()) {
                            cover.setImageBitmap(round(bitmap));
                        }
                    });
                }
            }
        }).start();
    }

    private android.graphics.drawable.GradientDrawable circleDrawable(int color, boolean selected) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        d.setColor(color);
        if (selected) {
            d.setStroke(dp(2), ThemeKit.onAccent(this));
        }
        return d;
    }

    private Bitmap decodeSampled(File file) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), options);
        int sample = 1;
        int target = 512;
        int max = Math.max(options.outWidth, options.outHeight);
        while (max / sample > target * 2) {
            sample *= 2;
        }
        BitmapFactory.Options out = new BitmapFactory.Options();
        out.inSampleSize = sample;
        out.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeFile(file.getAbsolutePath(), out);
    }

    private android.graphics.drawable.GradientDrawable glassCircleDrawable() {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        if (ThemeKit.isDark(this)) {
            d.setColor(0x14FFFFFF);
            d.setStroke(dp(1), 0x33FFFFFF);
        } else {
            d.setColor(0xB3FFFFFF);
            d.setStroke(dp(1), 0x33FFFFFF);
        }
        return d;
    }

    /** 播放键按压：用主题色与稍亮的同色，避免按下后变成写死的绿色 */
    private void pressAccent(final View target) {
        target.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent event) {
                int base = ThemeKit.accent(PlayerActivity.this);
                int r = Math.min(255, ((base >> 16) & 0xFF) + 20);
                int g = Math.min(255, ((base >> 8) & 0xFF) + 20);
                int b = Math.min(255, (base & 0xFF) + 20);
                int lighter = 0xFF000000 | (r << 16) | (g << 8) | b;
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    v.setBackground(Glass.circle(PlayerActivity.this, lighter));
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start();
                } else if (event.getAction() == MotionEvent.ACTION_UP
                        || event.getAction() == MotionEvent.ACTION_CANCEL) {
                    v.setBackground(Glass.circle(PlayerActivity.this, base));
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                }
                return false;
            }
        });
    }

    /** 主题切换后重建 Activity 时，播放器信息可能还没就绪，稍后补一次 */
    private void retryLoadMeta() {
        if (song == null) {
            song = MainActivity.current == null ? null : MainActivity.current.currentSongPublic();
        }
        if (song != null && (cover.getDrawable() == null)) {
            boolean loading = id().equals(metaLoadingId)
                    && System.currentTimeMillis() - metaLoadingAt < 15000L;
            if (loading) {
                return;
            }
            applyTitles(song);
            loadMeta();
        }
    }

    private android.widget.ImageView modeBtn;

    private void cycleMode() {
        int mode = (MainActivity.playMode() + 1) % 3;
        getSharedPreferences("playback", MODE_PRIVATE).edit().putInt("mode", mode).apply();
        refreshModeIcon();
    }

    private void refreshModeIcon() {
        if (modeBtn == null) {
            return;
        }
        int mode = MainActivity.playMode();
        if (mode == 2) {
            modeBtn.setImageResource(R.drawable.ic_repeat_one);
        } else if (mode == 1) {
            modeBtn.setImageResource(R.drawable.ic_shuffle);
        } else {
            modeBtn.setImageResource(R.drawable.ic_repeat);
        }
    }

    private android.widget.ImageView iconCircle(int resId) {
        android.widget.ImageView view = new android.widget.ImageView(this);
        view.setImageResource(resId);
        view.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        view.setColorFilter(ThemeKit.text(this));
        view.setBackground(Glass.circle(this, ThemeKit.chip(this)));
        view.setPadding(0, 0, 0, 0);
        return view;
    }

    private android.widget.ImageView favBtn;

    private void refreshFavIcon() {
        if (favBtn == null || song == null) {
            return;
        }
        boolean fav = Favorite.isFav(this, song);
        favBtn.setImageResource(fav ? R.drawable.ic_heart_filled : R.drawable.ic_heart);
        favBtn.setColorFilter(fav ? ThemeKit.danger(this) : ThemeKit.sub(this));
        favBtn.setOnClickListener(v -> {
            boolean now = Favorite.toggle(this, song);
            refreshFavIcon();
            Anim.heartPop(favBtn, now);
        });
    }

    private void updateDownloadUi() {
        if (downloadBtn == null) {
            return;
        }
        if (song == null) {
            downloadBtn.setText("下载");
            return;
        }
        if (AudioCache.hasDownloaded(this, song)) {
            downloadBtn.setText("已下载");
            return;
        }
        Downloads.Info info = Downloads.info(song);
        File part = AudioCache.downloadPartFile(this, song);
        long partLength = part != null && part.exists() ? part.length() : 0L;
        long total = info.total > 0 ? info.total : song.size;
        boolean paused;
        long bytes;
        if (info.state == Downloads.STATE_DOWNLOADING) {
            paused = false;
            bytes = info.bytes;
        } else if (info.state == Downloads.STATE_PAUSED) {
            paused = true;
            bytes = info.bytes;
        } else if (partLength > 0L) {
            // 暂停后重启 App（或上次网络中断）只剩 .part：仍然可以根据已有字节继续
            paused = true;
            bytes = partLength;
        } else {
            downloadBtn.setText(info.state == Downloads.STATE_FAILED ? "重试下载" : "下载");
            return;
        }
        String amount = total > 0
                ? String.format(java.util.Locale.US, "%d%%", (int) Math.min(100L, Math.max(0L, Math.round(bytes * 100.0 / total))))
                : SongAdapter.formatSize(bytes);
        downloadBtn.setText(paused ? "继续 " + amount : "下载中 " + amount);
    }
}
