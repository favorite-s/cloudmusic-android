/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/** 酷狗式「选择歌词」：搜索 + 多版本左右滑 + 使用/修改（Grok 绿色风格） */
public class LyricSearchActivity extends Activity {
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122 Safari/537.36";

    private EditText songInput;
    private EditText artistInput;
    private TextView pageLabel;
    private TextView hintLabel;
    private LinearLayout cards;
    private Button useButton;
    private HorizontalScrollView pager;
    private int searchSeq;
    /** 打开本页时锁定的目标歌曲：搜索/编辑期间自动切歌也不能把歌词存到别的歌上。 */
    private Song targetSong;

    private final List<Item> items = new ArrayList<Item>();
    private int index = 0;
    private int cardWidth = 1;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Preview> previews = new ArrayList<Preview>();

    private static class Preview {
        ScrollView scroll;
        LinearLayout linesBox;
        KaraokeText activeSweep;
        int[] times;
        String[] texts;
        int shown = -2;
    }
    private int previewOffset;

    private final Runnable previewTick = new Runnable() {
        @Override
        public void run() {
            int pos = PlayerService.position() + previewOffset;
            int duration = PlayerService.duration();
            for (int i = 0; i < previews.size(); i++) {
                Preview preview = previews.get(i);
                int[] times = preview.times;
                String[] texts = preview.texts;
                if (times == null || texts == null) continue;
                int at = -1;
                for (int k = 0; k < times.length && k < texts.length; k++) {
                    if (times[k] <= pos) at = k; else break;
                }
                if (at != preview.shown) {
                    preview.shown = at;
                    moveSweepToActiveLine(preview, at);
                    if (at >= 0) mainScrollToPreview(preview, at);
                }
                String line = at >= 0 && at < texts.length ? texts[at] : "";
                int start = at >= 0 && at < times.length ? times[at] : 0;
                int end = at >= 0 && at + 1 < times.length ? times[at + 1]
                        : (duration > start ? duration : start + 5000);
                float ratio = end > start ? (pos - start) / (float) (end - start) : 0f;
                ratio = Math.max(0f, Math.min(1f, ratio));
                if (preview.activeSweep != null) preview.activeSweep.setState(line, ratio);
            }
            handler.postDelayed(this, 80);
        }
    };

    private static class Item {
        String label;
        String lyric;
        int endMs;
        int diffMs;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ThemeKit.applyWindow(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ThemeKit.pageBackground(this));
        root.setPadding(dp(16), dp(12), dp(16), dp(26));
        root.setFitsSystemWindows(true);
        // 9.20.4：使用/修改按钮区避开底部手势条与全面屏圆角。
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottom = 0;
            try { bottom = insets.getSystemWindowInsetBottom(); } catch (Throwable ignored) { }
            v.setPadding(dp(16), dp(12), dp(16), dp(26) + Math.max(0, bottom));
            return insets;
        });

        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        android.widget.ImageView close = new android.widget.ImageView(this);
        close.setImageResource(R.drawable.ic_close);
        close.setColorFilter(ThemeKit.text(this));
        close.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        close.setBackground(Glass.circle(this, ThemeKit.isDark(this) ? 0x1FFFFFFF : 0xF2FFFFFF));
        close.setPadding(dp(10), dp(10), dp(10), dp(10));
        close.setOnClickListener(v -> finish());
        TextView title = new TextView(this);
        title.setText("选择歌词");
        title.setTextSize(17);
        title.setTextColor(ThemeKit.text(this));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(close, new LinearLayout.LayoutParams(dp(38), dp(38)));
        top.addView(title);
        top.addView(new TextView(this), new LinearLayout.LayoutParams(dp(34), 1));
        root.addView(top);

        Song current = MainActivity.current == null ? null : MainActivity.current.currentSongPublic();
        targetSong = current;
        // 与真实歌词播放页同一时间轴：PlayerService 原始位置 + 当前歌曲已保存 lyricOffset（旧预览只用原始位置，
        // 且自己用简化行号解析，遇到 [offset] / 毫秒 / 多时间标签会错位；选中后真正播放走 LyricCache.parse+offset 才对上）。
        previewOffset = LyricCache.readOffset(this, current == null ? null : current.id);
        String[] pair = SongName.of(current, Organize.enabled(this));
        songInput = input(pair[1]);
        root.addView(row("歌曲", songInput, null));
        artistInput = input(pair[0]);
        Button search = pill("搜索", ThemeKit.accent(this), 0xFFFFFFFF);
        search.setOnClickListener(v -> doSearch());
        root.addView(row("歌手", artistInput, search));

        pageLabel = new TextView(this);
        pageLabel.setTextSize(12);
        pageLabel.setTextColor(ThemeKit.sub(this));
        pageLabel.setGravity(Gravity.CENTER);
        pageLabel.setPadding(0, dp(8), 0, dp(4));
        root.addView(pageLabel);

        hintLabel = new TextView(this);
        hintLabel.setTextSize(12);
        hintLabel.setTextColor(0xFFFFA726);
        hintLabel.setGravity(Gravity.CENTER);
        root.addView(hintLabel);

        pager = new HorizontalScrollView(this);
        pager.setHorizontalScrollBarEnabled(false);
        cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        pager.addView(cards);
        pager.setOnScrollChangeListener(new View.OnScrollChangeListener() {
            @Override
            public void onScrollChange(View v, int scrollX, int scrollY, int oldScrollX, int oldScrollY) {
                int next = Math.round(scrollX / (float) cardWidth);
                if (next != index && next >= 0 && next < items.size()) {
                    index = next;
                    pageLabel.setText((index + 1) + "/" + items.size());
                }
            }
        });
        root.addView(pager, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(Gravity.CENTER);
        // 10.1.0：底部操作条改为不透明独立卡片并加阴影，浅色主题下按钮不再融进渐变背景显得“像被遮挡”。
        boolean darkTheme = ThemeKit.isDark(this);
        GradientDrawable actionBg = new GradientDrawable();
        actionBg.setColor(darkTheme ? 0xFF17171E : 0xFFFFFFFF);
        actionBg.setStroke(dp(1), darkTheme ? 0x24FFFFFF : 0x182A3448);
        actionBg.setCornerRadius(dp(28));
        actions.setBackground(actionBg);
        actions.setElevation(dp(4));
        actions.setPadding(dp(6), dp(6), dp(6), dp(6));
        useButton = pill("使用", ThemeKit.accent(this), 0xFFFFFFFF);
        useButton.setOnClickListener(v -> useSelected());
        Button edit = pill("修改", darkTheme ? 0xFF30303A : 0xFFE4EAF3, ThemeKit.text(this));
        edit.setOnClickListener(v -> editSelected());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(52), 1f);
        half.rightMargin = dp(10);
        actions.addView(useButton, half);
        actions.addView(edit, new LinearLayout.LayoutParams(0, dp(52), 1f));
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        actionsLp.topMargin = dp(6);
        root.addView(actions, actionsLp);

        setContentView(root);
        doSearch();
    }

    @Override
    protected void onResume() {
        ThemeKit.applyWindow(this);
        super.onResume();
        handler.post(previewTick);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(previewTick);
        searchSeq++;
        super.onPause();
    }

    private void doSearch() {
        final String title = songInput.getText().toString().trim();
        final String artist = artistInput.getText().toString().trim();
        if (title.length() == 0) {
            Toast.makeText(this, "先填歌名", Toast.LENGTH_SHORT).show();
            return;
        }
        hintLabel.setText("正在搜索…");
        final int seq = ++searchSeq;
        new Thread(() -> {
            int trackMs = 0;
            for (int i = 0; i < 10 && trackMs <= 0; i++) {
                trackMs = PlayerService.duration();
                if (trackMs <= 0) {
                    try {
                        Thread.sleep(200);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
            List<Item> list = search(title, artist);
            for (Item item : list) {
                item.endMs = lastTime(item.lyric);
                item.diffMs = trackMs > 0 ? Math.abs(item.endMs - trackMs) : 0;
            }
            java.util.Collections.sort(list, (a, b) -> a.diffMs - b.diffMs);
            final List<Item> result = list;
            runOnUiThread(() -> {
                if (seq != searchSeq || isFinishing() || isDestroyed()) {
                    return;
                }
                render(result);
            });
        }).start();
    }

    private void render(List<Item> list) {
        previews.clear();
        items.clear();
        items.addAll(list);
        index = 0;
        cards.removeAllViews();
        if (pager != null) {
            // 重新搜索必须回到第一张卡，否则画面还停在上次滑到的卡片，
            // 但 index=0，“使用”会保存成另一版歌词。
            pager.scrollTo(0, 0);
        }
        hintLabel.setText(items.isEmpty() ? "没搜到，改个歌名或歌手再试" : "");
        pageLabel.setText(items.isEmpty() ? "" : "1/" + items.size());
        for (Item item : items) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(12), dp(10), dp(12), dp(10));
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            card.setBackground(Glass.panel(this));

            TextView head = new TextView(this);
            String tag = item.diffMs <= 2000 ? "✓ 时长吻合" : ("差 " + (item.diffMs / 1000) + "s");
            head.setText(item.label + "   " + tag);
            head.setTextSize(12);
            head.setTextColor(item.diffMs <= 2000 ? ThemeKit.accent(this) : ThemeKit.sub(this));
            head.setSingleLine(true);
            card.addView(head);

            TextView meta = new TextView(this);
            meta.setText("结尾 " + fmt(item.endMs));
            meta.setTextSize(11);
            meta.setTextColor(ThemeKit.sub(this));
            card.addView(meta);

            ScrollView scroll = new ScrollView(this);
            LyricCache.Parsed parsed = LyricCache.parse(item.lyric);
            LinearLayout linesBox = new LinearLayout(this);
            linesBox.setOrientation(LinearLayout.VERTICAL);
            // 上下留白让第一句/最后一句也能滚到视口中央，扫光行不会贴顶或贴底。
            linesBox.setPadding(0, dp(170), 0, dp(190));
            for (String lyricLine : parsed.texts) {
                linesBox.addView(makeLyricLine(lyricLine == null ? "" : lyricLine));
            }
            scroll.addView(linesBox);
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            scrollLp.topMargin = dp(8);
            card.addView(scroll, scrollLp);
            Preview preview = new Preview();
            preview.scroll = scroll;
            preview.linesBox = linesBox;
            preview.times = parsed.times;
            preview.texts = parsed.texts;
            previews.add(preview);

            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    getResources().getDisplayMetrics().widthPixels - dp(56),
                    ViewGroup.LayoutParams.MATCH_PARENT);
            cardLp.rightMargin = dp(12);
            cards.addView(card, cardLp);
        }
        cardWidth = Math.max(1, getResources().getDisplayMetrics().widthPixels - dp(32));
    }

    private void useSelected() {
        if (items.isEmpty()) {
            return;
        }
        Item item = items.get(index);
        Song target = usableTarget();
        if (target == null) {
            return;
        }
        LyricBus.pendingLyric = item.lyric;
        saveChosen(target, item.lyric);
        
        finish();
    }

    private void editSelected() {
        if (items.isEmpty()) {
            Toast.makeText(this, "先搜索一版", Toast.LENGTH_SHORT).show();
            return;
        }
        Item item = items.get(index);
        EditText editor = new EditText(this);
        editor.setText(preview(item.lyric));
        editor.setTextSize(12);
        editor.setMinLines(12);
        editor.setGravity(Gravity.TOP);
        ThemeKit.dialog(this)
                .setTitle("修改歌词（保存后使用）")
                .setView(editor)
                .setPositiveButton("保存并使用", (d, w) -> {
                    String text = editor.getText().toString().trim();
                    if (text.length() == 0) {
                        return;
                    }
                    Song target = usableTarget();
                    if (target == null) {
                        return;
                    }
                    LyricBus.pendingLyric = text;
                    saveChosen(target, text);
                    finish();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 搜索/编辑期间如果自动切了歌，丢弃本次结果，绝不把旧歌歌词写到新歌上。 */
    private Song usableTarget() {
        Song current = MainActivity.current == null ? null : MainActivity.current.currentSongPublic();
        if (targetSong == null || targetSong.id == null || current == null || current.id == null
                || !targetSong.id.equals(current.id)) {
            Toast.makeText(this, "歌曲已切换，请重新打开「换歌词」", Toast.LENGTH_SHORT).show();
            return null;
        }
        return targetSong;
    }

    private void saveChosen(Song song, String lyric) {
        synchronized (Favorite.STATE_LOCK) {
            boolean device = song != null && DeviceStore.isDeviceSong(this, song);
            try {
                android.content.SharedPreferences sp = device ? DeviceStore.chosenPrefs(this)
                        : AccountScope.chosenPrefs(this);
                if (song != null && song.id != null) {
                    sp.edit().putString("i:" + song.id, lyric).apply();
                } else if (song != null && song.name != null) {
                    sp.edit().putString("n:" + song.name, lyric).apply();
                }
            } catch (Exception ignored) {
            }
            if (device) {
                writeChosenFileTo(DeviceStore.lyricsDir(this), song, lyric);
                // 设备层 canonical：只写设备层，不镜像账号层、不触发账号歌词同步。
            } else {
                writeChosenFileTo(AccountScope.metaDir(this), song, lyric);
                // 自定义歌词改了就触发云同步（和“我喜欢的”同一个云盘名单）
                LyricSync.markDirty(this);
            }
            // 底栏/主页立即重读这份新歌词，不用再切封面页再返回
            LyricLive.invalidate(song == null ? null : song.id);
        }
    }

    private void writeChosenFileTo(File dir, Song song, String lyric) {
        String songId = song == null || song.id == null ? "unknown" : song.id;
        try {
            if (!dir.exists()) {
                dir.mkdirs();
            }
            File file = new File(dir, safe(songId) + ".lrc");
            FileOutputStream out = new FileOutputStream(file);
            out.write(lyric.getBytes("UTF-8"));
            out.close();
            new FileOutputStream(new File(dir, safe(songId) + ".chosen")).close();
        } catch (Exception ignored) {
        }
    }

    private interface LyricSource { void fetch(String title, String artist, String query, List<Item> out) throws Exception; }

    private void addResult(List<Item> out, String label, String lyric, String title) {
        if (!usable(lyric)) return;
        Item it = new Item();
        it.label = label + title;
        it.lyric = lyric;
        out.add(it);
    }

    /**
     * 9.19.35：四个歌词源并行请求（以前网易→LRCLIB→QQ→酷狗完全串行，任一慢/超时都会叠加拖慢）。
     * 单源超时保留独立线程，最后合并；另给常用查询做 10 分钟内存缓存，重复搜索/改歌手重搜秒开。
     */
    private List<Item> search(String title, String artist) {
        final String cacheKey = title + "\u0000" + artist;
        synchronized (SEARCH_CACHE) {
            List<Item> cached = SEARCH_CACHE.get(cacheKey);
            if (cached != null) {
                ArrayList<Item> copy = new ArrayList<>();
                for (Item x : cached) { Item y = new Item(); y.label = x.label; y.lyric = x.lyric; copy.add(y); }
                return copy;
            }
        }
        final List<Item> out = java.util.Collections.synchronizedList(new ArrayList<Item>());
        final String query = artist.length() == 0 ? title : artist + " " + title;
        LyricSource netease = (t, a, q, dst) -> {
            String body = http("https://music.163.com/api/search/get?s=" + URLEncoder.encode(q, "UTF-8")
                    + "&type=1&limit=5", "https://music.163.com");
            JSONObject result = new JSONObject(unwrap(body)).optJSONObject("result");
            JSONArray songs = result == null ? null : result.optJSONArray("songs");
            if (songs == null) return;
            for (int i = 0; i < songs.length(); i++) {
                JSONObject item = songs.optJSONObject(i);
                if (item == null) continue;
                long sid = item.optLong("id", 0);
                if (sid == 0) continue;
                String lb = http("https://music.163.com/api/song/lyric?id=" + sid + "&lv=1&kv=1&tv=-1", "https://music.163.com");
                JSONObject lrc = new JSONObject(unwrap(lb)).optJSONObject("lrc");
                addResult(dst, "网易云 · ", lrc == null ? "" : lrc.optString("lyric", ""), item.optString("name", t));
            }
        };
        LyricSource lrclib = (t, a, q, dst) -> {
            String body = http("https://lrclib.net/api/search?track_name=" + URLEncoder.encode(t, "UTF-8")
                    + "&artist_name=" + URLEncoder.encode(a, "UTF-8"), "https://lrclib.net");
            JSONArray arr = new JSONArray(unwrap(body));
            for (int i = 0; i < arr.length() && i < 6; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                addResult(dst, "LRCLIB · ", item.optString("syncedLyrics", ""), item.optString("trackName", t));
            }
        };
        LyricSource qq = (t, a, q, dst) -> {
            String body = http("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&p=1&n=3&w="
                    + URLEncoder.encode(q, "UTF-8") + "&cr=1", "https://y.qq.com/");
            JSONObject data = new JSONObject(unwrap(body)).optJSONObject("data");
            JSONObject wrap = data == null ? null : data.optJSONObject("song");
            JSONArray songs = wrap == null ? null : wrap.optJSONArray("list");
            if (songs == null) return;
            for (int i = 0; i < songs.length() && i < 3; i++) {
                JSONObject item = songs.optJSONObject(i);
                if (item == null) continue;
                String lyric = decodeMaybe(http("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid="
                        + item.optString("songmid", "") + "&format=json&nobase64=1&g_tk=5381", "https://y.qq.com/"), "lyric");
                addResult(dst, "QQ音乐 · ", lyric, item.optString("songname", t));
            }
        };
        LyricSource kugou = (t, a, q, dst) -> {
            String body = http("https://krcs.kugou.com/search?ver=1&man=yes&client=mobi&keyword=" + URLEncoder.encode(q, "UTF-8"),
                    "https://www.kugou.com/");
            JSONArray candidates = new JSONObject(unwrap(body)).optJSONArray("candidates");
            if (candidates == null) return;
            for (int i = 0; i < candidates.length() && i < 3; i++) {
                JSONObject item = candidates.optJSONObject(i);
                if (item == null) continue;
                String lyric = decodeMaybe(http("https://lyrics.kugou.com/download?ver=1&client=pc&id="
                        + item.optString("id", "") + "&accesskey=" + item.optString("accesskey", "")
                        + "&fmt=lrc&charset=utf8", "https://www.kugou.com/"), "content");
                addResult(dst, "酷狗 · ", lyric, item.optString("song", t));
            }
        };
        final LyricSource[] sources = {netease, lrclib, qq, kugou};
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(4);
        java.util.List<java.util.concurrent.Future<?>> futures = new ArrayList<>();
        for (LyricSource src : sources) {
            futures.add(pool.submit(() -> {
                try { src.fetch(title, artist, query, out); } catch (Throwable ignored) { }
            }));
        }
        pool.shutdown();
        try { pool.awaitTermination(12, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        for (java.util.concurrent.Future<?> f : futures) {
            if (!f.isDone()) f.cancel(true);
        }
        ArrayList<Item> result;
        synchronized (out) { result = new ArrayList<>(out); }
        synchronized (SEARCH_CACHE) {
            if (SEARCH_CACHE.size() > 24) SEARCH_CACHE.clear();
            SEARCH_CACHE.put(cacheKey, result);
        }
        return result;
    }

    private static final java.util.Map<String, List<Item>> SEARCH_CACHE = new java.util.LinkedHashMap<>();

    private List<Item> searchSequential(String title, String artist) {
        List<Item> list = new ArrayList<Item>();
        String query = artist.length() == 0 ? title : artist + " " + title;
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
                        Item out = new Item();
                        out.label = "网易云 · " + item.optString("name", title);
                        out.lyric = lyric;
                        list.add(out);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        try {
            String body = http("https://lrclib.net/api/search?track_name=" + URLEncoder.encode(title, "UTF-8")
                    + "&artist_name=" + URLEncoder.encode(artist, "UTF-8"), "https://lrclib.net");
            JSONArray array = new JSONArray(unwrap(body));
            for (int i = 0; i < array.length() && list.size() < 10; i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String lyric = item.optString("syncedLyrics", "");
                if (usable(lyric)) {
                    Item out = new Item();
                    out.label = "LRCLIB · " + item.optString("trackName", title);
                    out.lyric = lyric;
                    list.add(out);
                }
            }
        } catch (Exception ignored) {
        }
        try {
            String body = http("https://c.y.qq.com/soso/fcgi-bin/client_search_cp?format=json&p=1&n=3&w="
                    + URLEncoder.encode(query, "UTF-8") + "&cr=1", "https://y.qq.com/");
            JSONObject data = new JSONObject(unwrap(body)).optJSONObject("data");
            JSONObject wrap = data == null ? null : data.optJSONObject("song");
            JSONArray songs = wrap == null ? null : wrap.optJSONArray("list");
            if (songs != null) {
                for (int i = 0; i < songs.length() && i < 3; i++) {
                    JSONObject item = songs.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String lyric = decodeMaybe(http("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid="
                            + item.optString("songmid", "") + "&format=json&nobase64=1&g_tk=5381", "https://y.qq.com/"), "lyric");
                    if (usable(lyric)) {
                        Item out = new Item();
                        out.label = "QQ音乐 · " + item.optString("songname", title);
                        out.lyric = lyric;
                        list.add(out);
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
                    String lyric = decodeMaybe(http("https://lyrics.kugou.com/download?ver=1&client=pc&id="
                            + item.optString("id", "") + "&accesskey=" + item.optString("accesskey", "")
                            + "&fmt=lrc&charset=utf8", "https://www.kugou.com/"), "content");
                    if (usable(lyric)) {
                        Item out = new Item();
                        out.label = "酷狗 · " + item.optString("song", title);
                        out.lyric = lyric;
                        list.add(out);
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private String decodeMaybe(String body, String field) {
        try {
            String text = new JSONObject(unwrap(body)).optString(field, "");
            if (text.indexOf('[') >= 0) {
                return text;
            }
            return new String(android.util.Base64.decode(text, android.util.Base64.DEFAULT), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private int lineIndex(String lrc, int pos) {
        int index = -1;
        int end = 0;
        int n = 0;
        if (lrc == null) {
            return -1;
        }
        while (true) {
            int open = lrc.indexOf('[', end);
            int close = open < 0 ? -1 : lrc.indexOf(']', open);
            if (open < 0 || close < 0) {
                break;
            }
            String tag = lrc.substring(open + 1, close);
            int colon = tag.indexOf(':');
            if (colon > 0) {
                try {
                    int min = Integer.parseInt(tag.substring(0, colon).trim());
                    int sec = Integer.parseInt(tag.substring(colon + 1).split("\\.")[0].trim());
                    if ((min * 60 + sec) * 1000 <= pos) {
                        index = n;
                    }
                    n++;
                } catch (Exception ignored) {
                }
            }
            end = close + 1;
        }
        return index;
    }

    private CharSequence highlightLyric(String lrc, int at) {
        if (lrc == null) {
            return "";
        }
        String[] rows = lrc.split("\\r?\\n");
        StringBuilder plain = new StringBuilder();
        int line = 0;
        int start = -1;
        int stop = -1;
        for (int i = 0; i < rows.length; i++) {
            String row = rows[i].replaceAll("\\[[^\\]]*]", "").trim();
            if (row.length() == 0 || rows[i].indexOf(':') < 0) {
                continue;
            }
            if (plain.length() > 0) {
                plain.append('\n');
            }
            if (line == at) {
                start = plain.length();
            }
            plain.append(row);
            if (line == at) {
                stop = plain.length();
            }
            line++;
        }
        if (start < 0) {
            return plain.toString();
        }
        android.text.SpannableString span = new android.text.SpannableString(plain.toString());
        span.setSpan(new android.text.style.ForegroundColorSpan(ThemeKit.accent(this)), start, stop,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    /** 用与播放页相同的 LyricCache.parse 结果做预览高亮，行号与扫光 100% 对齐。 */
    private CharSequence highlightTexts(String[] texts, int at) {
        if (texts == null) return "";
        StringBuilder plain = new StringBuilder();
        int start = -1, stop = -1;
        for (int i = 0; i < texts.length; i++) {
            if (i > 0) plain.append('\n');
            if (i == at) start = plain.length();
            plain.append(texts[i] == null ? "" : texts[i]);
            if (i == at) stop = plain.length();
        }
        if (at < 0 || start < 0) return plain.toString();
        android.text.SpannableString span = new android.text.SpannableString(plain.toString());
        span.setSpan(new android.text.style.ForegroundColorSpan(ThemeKit.accent(this)), start, stop,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return span;
    }

    private TextView makeLyricLine(String line) {
        TextView tv = new TextView(this);
        tv.setText(line);
        tv.setTextSize(14);
        tv.setTextColor(ThemeKit.text(this));
        tv.setLineSpacing(dp(6), 1f);
        tv.setPadding(0, dp(1), 0, dp(1));
        return tv;
    }

    /** 把扫光 K 线就地放进当前行原来的位置：上一行恢复普通文本，当前行替换为 KaraokeText，不再额外占底部一行。 */
    private void moveSweepToActiveLine(Preview preview, int at) {
        LinearLayout box = preview.linesBox;
        if (box == null) return;
        for (int i = box.getChildCount() - 1; i >= 0; i--) {
            if (box.getChildAt(i) instanceof KaraokeText) {
                String old = i < preview.texts.length ? preview.texts[i] : "";
                box.removeViewAt(i);
                box.addView(makeLyricLine(old == null ? "" : old), i);
            }
        }
        preview.activeSweep = null;
        if (at < 0 || at >= preview.texts.length || at >= box.getChildCount()) return;
        KaraokeText k = new KaraokeText(this);
        k.setTextSizeDp(14);
        k.setPadding(0, dp(1), 0, dp(1));
        box.removeViewAt(at);
        box.addView(k, at);
        preview.activeSweep = k;
    }

    private void mainScrollToPreview(Preview preview, int at) {
        if (preview == null || preview.scroll == null || preview.linesBox == null) return;
        final ScrollView scroll = preview.scroll;
        final LinearLayout box = preview.linesBox;
        // 当前唱到的扫光行始终滚到歌词视口垂直居中（不是贴在顶部）；等新行替换完成布局后再量真实 top/height。
        scroll.post(new Runnable() {
            @Override
            public void run() {
                try {
                    View child = box.getChildAt(at);
                    if (child == null) return;
                    int viewport = scroll.getHeight();
                    if (viewport <= 0) viewport = dp(360);
                    int top = child.getTop();
                    int h = child.getHeight() > 0 ? child.getHeight() : dp(32);
                    int target = top + h / 2 - viewport / 2;
                    scroll.smoothScrollTo(0, Math.max(0, target));
                } catch (Throwable ignored) { }
            }
        });
    }

    private static boolean usable(String lyric) {
        return lyric != null && lyric.indexOf('[') >= 0 && lyric.indexOf(':') >= 0;
    }

    private int lastTime(String lrc) {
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

    private String preview(String lrc) {
        List<LyricsLine> lines = parse(lrc);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(lines.get(i).text);
        }
        return sb.length() == 0 ? "（没有解析出歌词行）" : sb.toString();
    }

    private static class LyricsLine {
        final int ms;
        final String text;

        LyricsLine(int ms, String text) {
            this.ms = ms;
            this.text = text;
        }
    }

    private List<LyricsLine> parse(String lrc) {
        List<LyricsLine> out = new ArrayList<LyricsLine>();
        if (lrc == null) {
            return out;
        }
        for (String row : lrc.split("\\r?\\n")) {
            String text = row.trim();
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
                        times.add((min * 60 + sec) * 1000 + frac);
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
                out.add(new LyricsLine(ms, content));
            }
        }
        return out;
    }

    private static String[] split(String name) {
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
                return "";
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            in.close();
            return new String(out.toByteArray(), "UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private EditText input(String value) {
        EditText edit = new EditText(this);
        edit.setText(value);
        edit.setSingleLine(true);
        edit.setTextSize(14);
        edit.setTextColor(ThemeKit.text(this));
        edit.setHintTextColor(ThemeKit.sub(this));
        edit.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeKit.card(this));
        bg.setCornerRadius(dp(16));
        edit.setBackground(bg);
        return edit;
    }

    private LinearLayout row(String label, EditText edit, Button button) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));
        TextView tag = new TextView(this);
        tag.setText(label);
        tag.setTextSize(13);
        tag.setTextColor(ThemeKit.sub(this));
        tag.setWidth(dp(44));
        row.addView(tag);
        row.addView(edit, new LinearLayout.LayoutParams(0, dp(40), 1f));
        if (button != null) {
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(64), dp(40));
            lp.leftMargin = dp(8);
            row.addView(button, lp);
        }
        return row;
    }

    private Button pill(String text, int bg, int fg) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setTextColor(fg);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinHeight(0);
        button.setMinimumHeight(0);
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(bg);
        drawable.setCornerRadius(dp(18));
        button.setBackground(drawable);
        return button;
    }

    private String fmt(int ms) {
        int total = Math.max(0, ms) / 1000;
        return String.format(java.util.Locale.US, "%d:%02d", total / 60, total % 60);
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
