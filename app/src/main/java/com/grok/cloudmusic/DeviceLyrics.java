/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/** 下载/导入本地歌曲时，后台自动抓一份歌词写入设备级歌词层（设备层 canonical）。 */
public final class DeviceLyrics {
    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/122 Safari/537.36";

    private DeviceLyrics() {
    }

    public static void prefetchAsync(final Context context, final Song song) {
        if (context == null || song == null || song.id == null || song.id.length() == 0) return;
        final Context app = context.getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (DeviceStore.hasLyric(app, song.id)) return;
                    String lyric = find(app, song);
                    if (lyric == null || lyric.length() < 20) return;
                    File f = DeviceStore.isDeviceSong(app, song)
                            ? DeviceStore.lrcFile(app, song.id)
                            : new File(AccountScope.metaDir(app), safe(song.id) + ".lrc");
                    FileOutputStream out = new FileOutputStream(f);
                    try {
                        out.write(lyric.getBytes("UTF-8"));
                        out.getFD().sync();
                    } finally {
                        out.close();
                    }
                    Diag.log(app, "device lyric prefetch ok id=" + song.id);
                    LyricLive.invalidate(song.id);
                } catch (Throwable ignored) {
                }
            }
        }, "device-lyric").start();
    }

    private static String find(Context app, Song song) {
        String[] pair = SongName.of(song, Organize.enabled(app));
        String title = pair[1] == null ? "" : pair[1].trim();
        String artist = pair[0] == null ? "" : pair[0].trim();
        if (title.length() == 0 && song.name != null) title = song.name;
        String query = artist.length() == 0 ? title : artist + " " + title;
        try {
            String body = http("https://music.163.com/api/search/get?s=" + URLEncoder.encode(query, "UTF-8")
                    + "&type=1&limit=3", "https://music.163.com");
            JSONObject result = new JSONObject(body).optJSONObject("result");
            JSONArray songs = result == null ? null : result.optJSONArray("songs");
            for (int i = 0; songs != null && i < songs.length(); i++) {
                JSONObject item = songs.optJSONObject(i);
                if (item == null) continue;
                long sid = item.optLong("id", 0);
                if (sid == 0) continue;
                String lrcBody = http("https://music.163.com/api/song/lyric?id=" + sid + "&lv=1&kv=1&tv=-1",
                        "https://music.163.com");
                JSONObject lrc = new JSONObject(lrcBody).optJSONObject("lrc");
                String lyric = lrc == null ? "" : lrc.optString("lyric", "");
                if (usable(lyric)) return lyric;
            }
        } catch (Throwable ignored) {
        }
        try {
            String body = http("https://lrclib.net/api/search?track_name=" + URLEncoder.encode(title, "UTF-8")
                    + "&artist_name=" + URLEncoder.encode(artist, "UTF-8"), "https://lrclib.net");
            JSONArray arr = new JSONArray(body);
            for (int i = 0; i < arr.length() && i < 5; i++) {
                JSONObject it = arr.optJSONObject(i);
                if (it == null) continue;
                String lyric = it.optString("syncedLyrics", "");
                if (usable(lyric)) return lyric;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean usable(String lyric) {
        if (lyric == null || lyric.length() < 20) return false;
        return lyric.indexOf('[') >= 0 && lyric.indexOf(':') >= 0;
    }

    private static String safe(String id) {
        return id == null ? "unknown" : id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String http(String url, String referer) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Referer", referer);
            c.setRequestProperty("Accept", "application/json, text/plain, */*");
            InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "";
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                return new String(out.toByteArray(), "UTF-8");
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
            }
        } finally {
            if (c != null) try { c.disconnect(); } catch (Throwable ignored) {}
        }
    }
}
