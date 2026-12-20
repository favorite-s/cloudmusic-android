/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.List;

/** 歌词颜色：保存 + 变更通知（播放页、桌面歌词、首页底部一起变）。 */
public class LyricColor {
    private static final String KEY = "desktop_lyric_color";
    public interface Listener {
        void onColorChanged(int color);
    }

    private static final List<Listener> listeners = new ArrayList<>();

    public static void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public static void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public static int get(Context context) {
        SharedPreferences sp = context.getSharedPreferences("lyric_color", Context.MODE_PRIVATE);
        return sp.getInt(KEY, 0xFF1DB954);
    }

    public static void set(Context context, int color) {
        context.getSharedPreferences("lyric_color", Context.MODE_PRIVATE).edit().putInt(KEY, color).apply();
        for (Listener listener : new ArrayList<>(listeners)) {
            listener.onColorChanged(color);
        }
    }
}
