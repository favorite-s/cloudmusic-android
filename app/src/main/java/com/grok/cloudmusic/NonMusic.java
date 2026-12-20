/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import java.util.Locale;

/** 课程/有声书/评书这类不是音乐的文件，整理开启时从列表里屏蔽（数据不删）。 */
public class NonMusic {

    private static final String[] KEYWORDS = new String[]{
            "教你", "炒股", "股票", "课程", "教程", "网课", "公开课", "讲座", "培训",
            "有声书", "有声小说", "评书", "相声", "朗读", "播讲", "讲书", "听书",
            "直播回放", "录音", "白噪音", "助眠", "催眠", "睡前故事", "单词", "英语听力"
    };

    public static boolean isNonMusic(String name) {
        if (name == null) {
            return false;
        }
        String text = SongName.clean(name).toLowerCase(Locale.ROOT);
        for (String keyword : KEYWORDS) {
            if (text.contains(keyword)) {
                return true;
            }
        }
        return text.matches(".*第[0-9一二三四五六七八九十百千]+[集课讲回章节].*");
    }
}
