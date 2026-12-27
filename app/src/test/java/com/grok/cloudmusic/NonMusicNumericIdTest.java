package com.grok.cloudmusic;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 自动整理时隐藏失效纯数字资源编号，但不误伤正常短数字歌名。 */
public class NonMusicNumericIdTest {
    @Test
    public void hidesLongNumericPlaceholderNames() {
        assertTrue(NonMusic.isNonMusic("dd-270097629_2.mp3"));
        assertTrue(NonMusic.isNonMusic("dd-297455656_2.mp3"));
        assertTrue(NonMusic.isNonMusic("dd-211988085_2.mp3"));
        assertTrue(NonMusic.isNonMusic("299603511.mp3"));
        assertTrue(NonMusic.isNonMusic("dd-299603511_2 (1).mp3"));
    }

    @Test
    public void keepsNormalSongs() {
        assertFalse(NonMusic.isNonMusic("9277.mp3"));
        assertFalse(NonMusic.isNonMusic("3号0807.mp3"));
        assertFalse(NonMusic.isNonMusic("2024.mp3"));
        assertFalse(NonMusic.isNonMusic("杨清柠 - 四年半.mp3"));
        assertFalse(NonMusic.isNonMusic("许嵩-YTW.mp3"));
    }
}
