/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/** 播放页与列表页共用的“当前歌词行”计算，保证内外一致。 */
public class LyricLive {
    public static volatile String text = "";
    public static volatile String next = "";
    public static volatile float progress = 0f;
    public static volatile boolean active = false;
    public static volatile int offset;
    /**
     * 已经为哪首歌加载/尝试过歌词。MainActivity 底栏不等打开播放页，直接从本地缓存读当前歌歌词；
     * 这个标记避免每 150ms 的 barTick 重复读文件。
     */
    public static volatile String loadedFor = "";
    /** 没找到歌词时也记一下，避免 150ms 的底栏 tick 每帧读文件；3 秒后可重试（下载/自动抓词晚到）。 */
    private static volatile String missFor = "";
    private static volatile long missAt = 0L;

    private static volatile int[] times;
    private static volatile String[] texts;

    public static void setLines(int[] t, String[] x) {
        setLines(t, x, "");
    }

    public static void setLines(int[] t, String[] x, String songId) {
        times = t;
        texts = x;
        loadedFor = songId == null ? "" : songId;
        text = "";
        next = "";
        progress = 0f;
        active = false;
    }

    public static void clear() {
        times = null;
        texts = null;
        text = "";
        next = "";
        progress = 0f;
        active = false;
        loadedFor = "";
        missFor = "";
        missAt = 0L;
    }

    /** 歌词文件被写入/替换后调用：让底栏下一 tick 重新读取。 */
    public static void invalidate(String songId) {
        if (songId == null || songId.equals(loadedFor)) loadedFor = "";
        if (songId == null || songId.equals(missFor)) {
            missFor = "";
            missAt = 0L;
        }
    }

    /**
     * 首页底栏歌词：不打开 PlayerActivity 也能立即显示当前歌的歌词。
     * 读账号级 chosen_lyric / meta/[id].lrc（已缓存的直接出）；没有缓存则保持空白，等播放页首次加载。
     */
    public static void ensureFromCache(Context context, Song song) {
        if (context == null || song == null || song.id == null) {
            return;
        }
        if (song.id.equals(loadedFor)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (song.id.equals(missFor) && now - missAt < 3000L) {
            return;
        }
        String lyric = null;
        boolean deviceSong = DeviceStore.isDeviceSong(context, song);
        try {
            SharedPreferences sp = deviceSong ? DeviceStore.chosenPrefs(context)
                    : AccountScope.chosenPrefs(context);
            lyric = sp.getString("i:" + song.id, null);
            if (lyric == null) {
                // 兼容旧版按文件名保存的歌词（与 PlayerActivity.loadMeta 一致）
                lyric = sp.getString("n:" + (song.name == null ? "" : song.name), null);
            }
        } catch (Throwable ignored) {
        }
        if (lyric == null || lyric.length() == 0) {
            try {
                File f = LyricCache.lrcFile(context, song.id);
                if (f.exists() && f.length() > 0) {
                    lyric = LyricCache.readText(f);
                }
            } catch (Throwable ignored) {
            }
        }
        boolean got = false;
        if (lyric != null && lyric.length() > 0) {
            LyricCache.Parsed p = LyricCache.parse(lyric);
            if (p.times.length > 0) {
                setLines(p.times, p.texts, song.id);
                got = true;
            }
        }
        if (!got) {
            loadedFor = "";
            missFor = song.id;
            missAt = now;
        } else {
            missFor = "";
        }
        try {
            offset = LyricCache.readOffset(context, song.id);
        } catch (Throwable ignored) {
        }
    }

    /** 按播放进度算出当前行与行内进度，内部外部都用这一个结果 */
    public static void refresh(int positionMs) {
        int[] t = times;
        String[] x = texts;
        if (t == null || x == null || t.length == 0) {
            return;
        }
        int pos = positionMs + offset;
        int index = -1;
        for (int i = 0; i < t.length; i++) {
            if (t[i] <= pos) {
                index = i;
            } else {
                break;
            }
        }
        if (index < 0) {
            text = "";
            progress = 0f;
            return;
        }
        int start = t[index];
        int end = index + 1 < t.length ? t[index + 1] : start + 4000;
        float ratio = end > start ? (pos - start) / (float) (end - start) : 1f;
        if (ratio < 0f) {
            ratio = 0f;
        }
        if (ratio > 1f) {
            ratio = 1f;
        }
        text = x[index];
        next = index + 1 < x.length ? x[index + 1] : "";
        progress = ratio;
        active = true;
    }
}
