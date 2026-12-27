package com.grok.cloudmusic;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** 移动云盘偏移文件名脱敏还原，避免云端写入 mc_123 与 PC 的 mc:123 不一致。 */
public class LyricSyncOffsetIdTest {
    @Test
    public void normalizesOnlyMobileFileIdToken() {
        assertEquals("mc:123456789", LyricSync.normalizeOffsetSongId("mc_123456789"));
        assertEquals("123456789", LyricSync.normalizeOffsetSongId("123456789"));
        assertEquals("local:ms_18", LyricSync.normalizeOffsetSongId("local:ms_18"));
        assertEquals("mc:123", LyricSync.normalizeOffsetSongId("mc:123"));
    }
}
