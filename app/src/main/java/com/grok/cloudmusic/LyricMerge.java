/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 纯逻辑的歌词 / 偏移合并（不依赖 Android），供 LyricSync 与向量测试共用。
 * 口径与 PC mergeLyricSync 一致：
 * - 按歌曲 id，updatedAt 较新者胜；相同时间本机优先（内容不同则本机保留并补传）。
 * - 无记录=无歌词 / 偏移 0，不代表删除。
 * - offset 统一 clamp ±30000ms；local: / local:online: 设备歌曲不进入共享字段。
 */
public final class LyricMerge {
    public static final int OFFSET_LIMIT = 30000;

    public static final class LyricRow {
        public String id;
        public String text;
        public long updatedAt;

        public LyricRow() {
        }

        public LyricRow(String id, String text, long updatedAt) {
            this.id = id;
            this.text = text;
            this.updatedAt = updatedAt;
        }
    }

    public static final class OffsetRow {
        public String id;
        public int offset;
        public long updatedAt;

        public OffsetRow() {
        }

        public OffsetRow(String id, int offset, long updatedAt) {
            this.id = id;
            this.offset = offset;
            this.updatedAt = updatedAt;
        }
    }

    public static final class Result {
        public final ArrayList<LyricRow> lyrics = new ArrayList<LyricRow>();
        public final ArrayList<OffsetRow> offsets = new ArrayList<OffsetRow>();
        public final ArrayList<LyricRow> appliedLyrics = new ArrayList<LyricRow>();
        public final ArrayList<OffsetRow> appliedOffsets = new ArrayList<OffsetRow>();
        public boolean lyricsNeedUpload;
        public boolean offsetsNeedUpload;
    }

    private LyricMerge() {
    }

    public static boolean isSyncedSongId(String id) {
        return id != null && id.length() > 0 && !id.startsWith("local:");
    }

    public static int clampOffset(int value) {
        if (value > OFFSET_LIMIT) {
            return OFFSET_LIMIT;
        }
        if (value < -OFFSET_LIMIT) {
            return -OFFSET_LIMIT;
        }
        return value;
    }

    private static long sharedTimestamp(long value) {
        return Math.max(0L, value);
    }

    private static LinkedHashMap<String, LyricRow> normalizeLyrics(List<LyricRow> list) {
        LinkedHashMap<String, LyricRow> map = new LinkedHashMap<String, LyricRow>();
        if (list == null) {
            return map;
        }
        for (LyricRow raw : list) {
            if (raw == null) {
                continue;
            }
            String id = raw.id == null ? "" : raw.id;
            String text = raw.text == null ? "" : raw.text;
            if (!isSyncedSongId(id) || text.trim().length() == 0) {
                continue;
            }
            LyricRow row = new LyricRow(id, text, sharedTimestamp(raw.updatedAt));
            LyricRow prev = map.get(id);
            if (prev == null || row.updatedAt >= prev.updatedAt) {
                map.put(id, row);
            }
        }
        return map;
    }

    private static LinkedHashMap<String, OffsetRow> normalizeOffsets(List<OffsetRow> list) {
        LinkedHashMap<String, OffsetRow> map = new LinkedHashMap<String, OffsetRow>();
        if (list == null) {
            return map;
        }
        for (OffsetRow raw : list) {
            if (raw == null) {
                continue;
            }
            String id = raw.id == null ? "" : raw.id;
            if (!isSyncedSongId(id)) {
                continue;
            }
            OffsetRow row = new OffsetRow(id, clampOffset(raw.offset), sharedTimestamp(raw.updatedAt));
            OffsetRow prev = map.get(id);
            if (prev == null || row.updatedAt >= prev.updatedAt) {
                map.put(id, row);
            }
        }
        return map;
    }

    public static Result merge(List<LyricRow> localLyrics, List<OffsetRow> localOffsets,
                               List<LyricRow> remoteLyrics, List<OffsetRow> remoteOffsets) {
        LinkedHashMap<String, LyricRow> localL = normalizeLyrics(localLyrics);
        LinkedHashMap<String, LyricRow> remoteL = normalizeLyrics(remoteLyrics);
        LinkedHashMap<String, OffsetRow> localO = normalizeOffsets(localOffsets);
        LinkedHashMap<String, OffsetRow> remoteO = normalizeOffsets(remoteOffsets);
        Result out = new Result();

        for (LyricRow local : localL.values()) {
            LyricRow remote = remoteL.get(local.id);
            if (remote == null || local.updatedAt > remote.updatedAt
                    || (local.updatedAt == remote.updatedAt && !local.text.equals(remote.text))) {
                out.lyricsNeedUpload = true;
            }
        }
        for (LyricRow remote : remoteL.values()) {
            LyricRow local = localL.get(remote.id);
            if (local == null || remote.updatedAt > local.updatedAt) {
                out.lyrics.add(remote);
                out.appliedLyrics.add(remote);
            } else {
                out.lyrics.add(local);
            }
        }
        for (LyricRow local : localL.values()) {
            if (!remoteL.containsKey(local.id)) {
                out.lyrics.add(local);
            }
        }

        for (OffsetRow local : localO.values()) {
            OffsetRow remote = remoteO.get(local.id);
            if (remote == null || local.updatedAt > remote.updatedAt
                    || (local.updatedAt == remote.updatedAt && local.offset != remote.offset)) {
                out.offsetsNeedUpload = true;
            }
        }
        for (OffsetRow remote : remoteO.values()) {
            OffsetRow local = localO.get(remote.id);
            if (local == null || remote.updatedAt > local.updatedAt) {
                out.offsets.add(remote);
                out.appliedOffsets.add(remote);
            } else {
                out.offsets.add(local);
            }
        }
        for (OffsetRow local : localO.values()) {
            if (!remoteO.containsKey(local.id)) {
                out.offsets.add(local);
            }
        }
        return out;
    }
}
