/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

/** 桌面歌词：单双行 / 开关状态。 */
public class FloatPrefs {
    public static boolean twoLines(Context context) {
        return context.getSharedPreferences("float_lyric", Context.MODE_PRIVATE).getBoolean("two_lines", true);
    }

    public static void setTwoLines(Context context, boolean value) {
        context.getSharedPreferences("float_lyric", Context.MODE_PRIVATE).edit().putBoolean("two_lines", value).apply();
    }
}
