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
        TextView body;
        String lyric;
        int shown = -2;
    }

    private final Runnable previewTick = new Runnable() {
        @Override
        public void run() {
            int pos = PlayerService.position();
            for (int i = 0; i < previews.size(); i++) {
                Preview preview = previews.get(i);
                int at = lineIndex(preview.lyric, pos);
                if (at == preview.shown) {
                    continue;
                }
                preview.shown = at;
                preview.body.setText(highlightLyric(preview.lyric, at));
                if (at >= 0) {
                    int y = at * dp(22);
                    preview.scroll.smoothScrollTo(0, Math.max(0, y - dp(80)));
                }
            }
            handler.postDelayed(this, 500);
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
        root.setPadding(dp(16), dp(12), dp(16), dp(12));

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
        useButton = pill("使用", ThemeKit.accent(this), 0xFFFFFFFF);
        useButton.setOnClickListener(v -> useSelected());
        Button edit = pill("修改", ThemeKit.card(this), ThemeKit.text(this));
        edit.setOnClickListener(v -> editSelected());
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, dp(44), 1f);
        half.rightMargin = dp(10);
        actions.addView(useButton, half);
        actions.addView(edit, new LinearLayout.LayoutParams(0, dp(44), 1f));
        root.addView(actions);

        Button request = pill("没有满意的，我要求歌词", ThemeKit.card(this), ThemeKit.sub(this));
        request.setTextSize(11);
        request.setOnClickListener(v -> editSelected());
        LinearLayout.LayoutParams reqLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(36));
        reqLp.topMargin = dp(8);
        root.addView(request, reqLp);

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
            TextView body = new TextView(this);
            body.setText(highlightLyric(item.lyric, lineIndex(item.lyric, PlayerService.position())));
            body.setTextSize(14);
            body.setTextColor(ThemeKit.text(this));
            body.setLineSpacing(dp(6), 1f);
            scroll.addView(body);
            LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            scrollLp.topMargin = dp(8);
            card.addView(scroll, scrollLp);
            Preview preview = new Preview();
            preview.scroll = scroll;
            preview.body = body;
            preview.lyric = item.lyric;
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
        new AlertDialog.Builder(this)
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
        try {
            android.content.SharedPreferences sp = AccountScope.chosenPrefs(this);
            if (song != null && song.id != null) {
                sp.edit().putString("i:" + song.id, lyric).apply();
            } else if (song != null && song.name != null) {
                sp.edit().putString("n:" + song.name, lyric).apply();
            }
        } catch (Exception ignored) {
        }
        saveChosenFile(song, lyric);
        // 自定义歌词改了就触发云同步（和“我喜欢的”同一个云盘名单）
        LyricSync.markDirty(this);
        }
    }

    private void saveChosenFile(Song song, String lyric) {
        String songId = song == null || song.id == null ? "unknown" : song.id;
        try {
            File dir = AccountScope.metaDir(this);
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

    private List<Item> search(String title, String artist) {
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
