package com.grok.cloudmusic;

import static org.junit.Assert.*;

import org.junit.Test;

/** 9.19.31：纯 JVM 契约回归，锁住重构后的 provider id/扩展名/令牌归一化边界。 */
public class RefactorContractTest {
    @Test public void mcloudIdPrefixIsStrict() {
        assertTrue(CloudResolver.isMcloudSongId("mc:Fi-K0_abc"));
        assertFalse(CloudResolver.isMcloudSongId("Fi-K0_abc"));
        assertFalse(CloudResolver.isMcloudSongId("524631286058070957"));
        assertFalse(CloudResolver.isMcloudSongId("https://x/mc:a"));
        assertFalse(CloudResolver.isMcloudSongId(""));
        assertFalse(CloudResolver.isMcloudSongId(null));
    }

    @Test public void mcloudMusicWhitelistExcludesVideos() {
        assertTrue(McloudClient.isMusicName("song.flac"));
        assertTrue(McloudClient.isMusicName("SONG.MP3"));
        assertTrue(McloudClient.isMusicName("voice.m4a"));
        assertTrue(McloudClient.isMusicName("track.opus"));
        assertFalse(McloudClient.isMusicName("video.mp4"));
        assertFalse(McloudClient.isMusicName("clip.MP4"));
        assertFalse(McloudClient.isMusicName("cover.jpg"));
        assertFalse(McloudClient.isMusicName(null));
    }

    @Test public void authorizationNormalizationNeverDropsBasicPrefix() {
        assertEquals("Basic abc+/=", McloudClient.normalizeAuth("abc+/="));
        assertEquals("Basic abc+/=", McloudClient.normalizeAuth("  Basic   abc+/=  "));
        assertEquals("basic abc+/=", McloudClient.normalizeAuth("basic abc+/=").replace("Basic", "basic"));
        assertEquals("", McloudClient.normalizeAuth(null));
    }

    @Test public void promotionalAudioFilterRejectsAppDownloadsButKeepsSongs() {
        assertTrue(OnlineSearch.isPromotionalAudio("酷我音乐APP下载", "酷我音乐", "官方"));
        assertTrue(OnlineSearch.isPromotionalAudio("立即下载客户端", "KuWo", "酷我音乐客户端"));
        assertTrue(OnlineSearch.isPromotionalAudio("酷我音乐", "酷我音乐", ""));
        assertTrue(OnlineSearch.isPromotionalAudio("下载App听歌", "", "酷狗音乐"));
        assertFalse(OnlineSearch.isPromotionalAudio("下载", "李宇春", "正常歌曲"));
        assertFalse(OnlineSearch.isPromotionalAudio("酷我风格", "某独立乐队", "专辑名"));
        assertFalse(OnlineSearch.isPromotionalAudio("再见", "G.E.M. 邓紫棋", "新的心跳"));
    }
}
