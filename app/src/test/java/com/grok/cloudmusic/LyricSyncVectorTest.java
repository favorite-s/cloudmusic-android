/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按 D:\yds\lyrics-sync-vector.json（PC 基准）对拍歌词/偏移纯逻辑合并。
 * 不依赖 Android / SharedPreferences / 网络，只测 LyricMerge.merge。
 */
public class LyricSyncVectorTest {

    private static String readResource(String name) throws Exception {
        InputStream in = LyricSyncVectorTest.class.getClassLoader().getResourceAsStream(name);
        assertNotNull("missing test resource: " + name, in);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private static ArrayList<LyricMerge.LyricRow> lyricRows(JSONArray arr) {
        ArrayList<LyricMerge.LyricRow> out = new ArrayList<>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            out.add(new LyricMerge.LyricRow(o.optString("id", ""), o.optString("text", ""),
                    o.optLong("updatedAt", 0L)));
        }
        return out;
    }

    private static ArrayList<LyricMerge.OffsetRow> offsetRows(JSONArray arr) {
        ArrayList<LyricMerge.OffsetRow> out = new ArrayList<>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            out.add(new LyricMerge.OffsetRow(o.optString("id", ""), o.optInt("offset", 0),
                    o.optLong("updatedAt", 0L)));
        }
        return out;
    }

    private static Map<String, String> lyricMap(List<LyricMerge.LyricRow> rows) {
        Map<String, String> out = new LinkedHashMap<>();
        for (LyricMerge.LyricRow r : rows) {
            out.put(r.id, r.text + "|" + r.updatedAt);
        }
        return out;
    }

    private static Map<String, String> offsetMap(List<LyricMerge.OffsetRow> rows) {
        Map<String, String> out = new LinkedHashMap<>();
        for (LyricMerge.OffsetRow r : rows) {
            out.put(r.id, r.offset + "|" + r.updatedAt);
        }
        return out;
    }

    private static ArrayList<String> ids(List<LyricMerge.LyricRow> rows) {
        ArrayList<String> out = new ArrayList<>();
        for (LyricMerge.LyricRow r : rows) {
            out.add(r.id);
        }
        return out;
    }

    private static ArrayList<String> offsetIds(List<LyricMerge.OffsetRow> rows) {
        ArrayList<String> out = new ArrayList<>();
        for (LyricMerge.OffsetRow r : rows) {
            out.add(r.id);
        }
        return out;
    }

    @Test
    public void vectorABC_mergeApplyUploadRoundTrip() throws Exception {
        JSONObject vector = new JSONObject(readResource("lyrics-sync-vector.json"));
        JSONObject input = vector.getJSONObject("input");
        JSONObject local = input.getJSONObject("local");
        JSONObject remote = input.getJSONObject("remote");
        JSONObject expected = vector.getJSONObject("expected");

        LyricMerge.Result merged = LyricMerge.merge(
                lyricRows(local.getJSONArray("lyrics")),
                offsetRows(local.getJSONArray("lyricOffsets")),
                lyricRows(remote.getJSONArray("lyrics")),
                offsetRows(remote.getJSONArray("lyricOffsets")));

        // mergedLyrics / mergedLyricOffsets：A 本机新、B 同时间本机胜、C 云端较新并入。
        Map<String, String> expLyrics = lyricMap(lyricRows(expected.getJSONArray("mergedLyrics")));
        Map<String, String> expOffsets = offsetMap(offsetRows(expected.getJSONArray("mergedLyricOffsets")));
        assertEquals("A/B/C merged lyrics", expLyrics, lyricMap(merged.lyrics));
        assertEquals("A/B/C merged offsets", expOffsets, offsetMap(merged.offsets));

        // appliedToLocalOnly：只把云端较新的 C 写回本机。
        JSONObject applied = expected.getJSONObject("appliedToLocalOnly");
        ArrayList<String> expectedAppliedLyrics = new ArrayList<>();
        ArrayList<String> expectedAppliedOffsets = new ArrayList<>();
        JSONArray al = applied.getJSONArray("lyrics");
        for (int i = 0; i < al.length(); i++) {
            expectedAppliedLyrics.add(al.getString(i));
        }
        JSONArray ao = applied.getJSONArray("lyricOffsets");
        for (int i = 0; i < ao.length(); i++) {
            expectedAppliedOffsets.add(ao.getString(i));
        }
        assertEquals("only remote-newer lyrics applied", expectedAppliedLyrics, ids(merged.appliedLyrics));
        assertEquals("only remote-newer offsets applied", expectedAppliedOffsets, offsetIds(merged.appliedOffsets));

        // needsUpload.lyrics / lyricsOffsets：A 本机较新、B 同时间不同内容 → 本机保留并补传。
        JSONObject needs = expected.getJSONObject("needsUpload");
        assertEquals(needs.getBoolean("lyrics"), merged.lyricsNeedUpload);
        assertEquals(needs.getBoolean("lyricOffsets"), merged.offsetsNeedUpload);
        assertTrue(merged.lyricsNeedUpload);
        assertTrue(merged.offsetsNeedUpload);

        // afterUploadRoundTrip：把 merged 当作上传后两端的快照再跑一遍 → 不再上传、不再应用。
        LyricMerge.Result second = LyricMerge.merge(merged.lyrics, merged.offsets,
                merged.lyrics, merged.offsets);
        assertFalse("second sync lyrics needUpload", second.lyricsNeedUpload);
        assertFalse("second sync offsets needUpload", second.offsetsNeedUpload);
        assertTrue("second sync no applied lyrics", second.appliedLyrics.isEmpty());
        assertTrue("second sync no applied offsets", second.appliedOffsets.isEmpty());
        assertEquals(expLyrics, lyricMap(second.lyrics));
        assertEquals(expOffsets, offsetMap(second.offsets));
        // 与 vector 的 afterUploadRoundTrip.secondSyncUpload 语义一致：第二轮不上传。
        assertFalse(expected.getJSONObject("afterUploadRoundTrip").getBoolean("secondSyncUpload"));

        // A 改歌词/偏移不影响 B：A 的时间再变新，B 保持同时间本机胜的版本/偏移，C 不被波及。
        ArrayList<LyricMerge.LyricRow> changedA = new ArrayList<>();
        for (LyricMerge.LyricRow r : merged.lyrics) {
            changedA.add(r.id.equals("A")
                    ? new LyricMerge.LyricRow("A", "A 再次修改", 4000L) : r);
        }
        LyricMerge.Result afterA = LyricMerge.merge(changedA, merged.offsets,
                merged.lyrics, merged.offsets);
        Map<String, String> lyr = lyricMap(afterA.lyrics);
        Map<String, String> off = offsetMap(afterA.offsets);
        assertEquals("A 再次修改|4000", lyr.get("A"));
        assertEquals("B 本机版本|1000", lyr.get("B"));
        assertEquals("C 云端较新歌词|3000", lyr.get("C"));
        assertEquals("B offset stays -500", -500, afterA.offsets.get(indexOffset(afterA.offsets, "B")).offset);
        assertEquals("C offset stays 0", 0, afterA.offsets.get(indexOffset(afterA.offsets, "C")).offset);
        assertTrue("A changed → lyrics need upload", afterA.lyricsNeedUpload);
        assertFalse("offset unchanged → no offset upload", afterA.offsetsNeedUpload);
        assertTrue(afterA.appliedLyrics.isEmpty());
        assertTrue(afterA.appliedOffsets.isEmpty());

        // rules 里的额外不变量：local: 不写共享；offset clamp ±30000。
        LyricMerge.Result guard = LyricMerge.merge(
                Arrays.asList(new LyricMerge.LyricRow("local:abc", "device only", 99L),
                        new LyricMerge.LyricRow("A", "A", 10L)),
                Arrays.asList(new LyricMerge.OffsetRow("local:abc", 99999, 99L),
                        new LyricMerge.OffsetRow("A", 999999, 10L)),
                new ArrayList<LyricMerge.LyricRow>(),
                new ArrayList<LyricMerge.OffsetRow>());
        assertNull("local: lyric excluded", lyricMap(guard.lyrics).get("local:abc"));
        assertNull("local: offset excluded", offsetMap(guard.offsets).get("local:abc"));
        assertEquals("offset clamped +30000", 30000, guard.offsets.get(indexOffset(guard.offsets, "A")).offset);
        assertTrue("local-only shared rows not uploaded", guard.lyricsNeedUpload && guard.offsetsNeedUpload);
    }

    private static int indexOffset(List<LyricMerge.OffsetRow> rows, String id) {
        for (int i = 0; i < rows.size(); i++) {
            if (id.equals(rows.get(i).id)) {
                return i;
            }
        }
        throw new AssertionError("offset row not found: " + id);
    }
}
