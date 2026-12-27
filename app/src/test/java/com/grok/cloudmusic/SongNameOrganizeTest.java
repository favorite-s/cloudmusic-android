/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * 自动整理：上传时间戳后缀 / 纯数字歌名 _N 重复后缀（只改显示与分组 key，不改 raw name/id）。
 */
public class SongNameOrganizeTest {

    @Test
    public void stripsUploadTimestampSuffixes() {
        assertEquals("盗将行", SongName.versionBase("盗将行_20190730_220150"));
        assertEquals("盗将行", SongName.versionBase("盗将行_20190814_011654"));
        assertEquals("某某", SongName.versionBase("某某_20190730_220204"));
        assertEquals("某某", SongName.versionBase("某某_20190730"));
        assertEquals("你是年少的欢喜", SongName.versionBase("你是年少的欢喜_20190814_011704"));
        assertEquals("盗将行", SongName.versionBase("盗将行_19991231_235959"));
        assertEquals("盗将行", SongName.versionBase("盗将行_20991231_000000"));
        assertEquals("盗将行", SongName.versionBase("盗将行 20190730_220150"));
        assertEquals("盗将行", SongName.versionBase("盗将行_20190909_220150 (Live)"));
        assertEquals("盗将行", SongName.versionBase("盗将行 (Live)_20190909_220150"));
        assertEquals("盗将行", SongName.versionBase("盗将行_20190909_220150 (现场版)"));
        assertEquals("盗将行", SongName.versionBase("盗将行 (Live) 20190909_220150"));
    }

    @Test
    public void invalidTimestampSuffixesAreNotStripped() {
        assertEquals("盗将行_20191332_220150", SongName.versionBase("盗将行_20191332_220150"));
        assertEquals("盗将行_20190010_220150", SongName.versionBase("盗将行_20190010_220150"));
        assertEquals("盗将行_20190100_220150", SongName.versionBase("盗将行_20190100_220150"));
        assertEquals("盗将行_20190132_220150", SongName.versionBase("盗将行_20190132_220150"));
        assertEquals("盗将行_20190101_240000", SongName.versionBase("盗将行_20190101_240000"));
        assertEquals("盗将行_20190101_236000", SongName.versionBase("盗将行_20190101_236000"));
        assertEquals("盗将行_20190101_235960", SongName.versionBase("盗将行_20190101_235960"));
        assertEquals("盗将行_18991231_235959", SongName.versionBase("盗将行_18991231_235959"));
        assertEquals("盗将行_20190101_23595", SongName.versionBase("盗将行_20190101_23595"));
        assertEquals("20190730_220150", SongName.versionBase("20190730_220150"));
        assertEquals("20190730", SongName.versionBase("20190730"));
    }

    @Test
    public void stripsNumericDuplicateSuffixOnlyForNumericBase() {
        String[] nums = {"211988085", "230435527", "306688724", "270097629", "299603511",
                "297455656", "295787673", "299515847", "284088863"};
        for (String n : nums) {
            assertEquals(n, SongName.versionBase(n + "_2"));
            assertEquals(n, SongName.organizeTitle(n + "_2"));
        }
        assertEquals("211988085", SongName.versionBase("211988085_100"));
        assertEquals("211988085_1000", SongName.versionBase("211988085_1000"));
        assertEquals("211988085", SongName.versionBase("211988085_0"));
        assertEquals("9277", SongName.versionBase("9277"));
        assertEquals("9277", SongName.organizeTitle("9277"));
        assertEquals("9277", SongName.versionBase("9277(1)"));
        assertEquals("9277", SongName.versionBase("9277 (2)"));
        assertEquals("9277", SongName.of(new Song("7", "9277(1).mp3", 3000000L), true)[1]);
        assertEquals("9277☆免费资源微信kisslixu_3", SongName.versionBase("9277☆免费资源微信kisslixu_3"));
        assertEquals("9277☆免费资源微信kisslixu_3", SongName.organizeTitle("9277☆免费资源微信kisslixu_3"));
        assertEquals("Track_2", SongName.versionBase("Track_2"));
        assertEquals("123_2_2", SongName.versionBase("123_2_2"));
    }

    @Test
    public void displayTitleStripsOnlyWhenOrganizeEnabled() {
        Song ts = new Song("1", "花粥 马雨阳 - 盗将行_20190730_220150.flac", 20791210L);
        String[] on = SongName.of(ts, true);
        assertEquals("花粥 马雨阳", on[0]);
        assertEquals("盗将行", on[1]);
        String[] off = SongName.of(ts, false);
        assertEquals("花粥 马雨阳", off[0]);
        assertEquals("盗将行_20190730_220150", off[1]);

        Song dd = new Song("2", "dd-211988085_2.mp3", 4344039L);
        on = SongName.of(dd, true);
        assertEquals("dd", on[0]);
        assertEquals("211988085", on[1]);
        off = SongName.of(dd, false);
        assertEquals("dd", off[0]);
        assertEquals("211988085_2", off[1]);

        assertEquals("9277", SongName.of(new Song("3", "9277.mp3", 5950772L), true)[1]);
        assertEquals("9277☆免费资源微信kisslixu_3",
                SongName.of(new Song("4", "9277☆免费资源微信kisslixu_3.mp3", 3000000L), true)[1]);
        assertEquals("9", SongName.of(new Song("5", "9 (2).wav", 3000000L), true)[1]);
        assertEquals("9 (2)", SongName.of(new Song("5", "9 (2).wav", 3000000L), false)[1]);

        Song fixed = new Song("6", "dd-211988085_2.mp3", 4344039L);
        fixed.artist = "dd";
        fixed.title = "211988085_2";
        assertEquals("211988085", SongName.of(fixed, true)[1]);
    }
}
