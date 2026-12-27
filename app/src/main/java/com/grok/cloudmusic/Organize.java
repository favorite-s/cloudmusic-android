/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 曲库整理开关：去下载器后缀 / 上传时间戳与纯数字 _N 重复序号 / 纠正歌手歌名顺序 / 过滤非音乐 /
 * 合并“同名且体积差 < 0.5MB”的重复版本。关掉即恢复原始文件名显示。
 */
public class Organize {

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("organize", Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context context) {
        return prefs(context).getBoolean("on", true);
    }

    public static void set(Context context, boolean on) {
        prefs(context).edit().putBoolean("on", on).apply();
    }

    /**
     * 合并同名歌曲：默认开，独立于自动整理曲库。
     * 打开：同名歌曲（不论体积差，Live/现场版/括号版本说明也按同名）只保留体积最大的一首；
     * 关闭：体积差 ≥0.5MB 的同名版本各自保留；体积差 <0.5MB 的仍由自动整理曲库合并。
     * 合并时若组内有已加入「我喜欢的」的版本，最终保留收藏的那个（多个收藏版本取最大的收藏版本）；
     * 取消收藏后恢复保留体积最大的版本；从曲库删除照常。
     */
    public static boolean mergeDuplicates(Context context) {
        return prefs(context).getBoolean("mergeDuplicates", true);
    }

    public static void setMergeDuplicates(Context context, boolean on) {
        prefs(context).edit().putBoolean("mergeDuplicates", on).apply();
    }
}
