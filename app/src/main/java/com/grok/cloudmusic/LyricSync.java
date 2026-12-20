/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 自定义歌词 + 歌词时间偏移（±0.5s）的云同步数据（9.9.6 新增）。
 *
 * <p>随“我喜欢的”同一个云盘名单文件一起同步（文件里新增 lyrics / lyricOffsets 数组），
 * 这样删 App/重装/换设备登录后，之前改过的歌词和每首歌的偏移时间都能自动恢复；
 * 旧版本 App 会忽略这两个新字段，不会破坏收藏名单。
 *
 * <p>每个条目以歌曲 id 为键，并带 updatedAt（毫秒）做“较新者胜”合并：
 * 本地改动会立即标 dirty 并触发上传；远端较新条目在恢复收藏时写回本机。
 */
public final class LyricSync {

    public static final class Lyric {
        public String id;
        public String text;
        public long updatedAt;
    }

    public static final class Offset {
        public String id;
        public int offset;
        public long updatedAt;
    }

    public static final class Snapshot {
        public final LinkedHashMap<String, Lyric> lyrics = new LinkedHashMap<>();
        public final LinkedHashMap<String, Offset> offsets = new LinkedHashMap<>();
    }

    private LyricSync() {
    }

    private static File metaDir(Context context) {
        return AccountScope.metaDir(context);
    }

    private static String safe(String id) {
        return id == null ? "unknown" : id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    /** 读取本机：chosen_lyric 的 i:<id>（自定义歌词） + files/meta/<id>.off（偏移）。 */
    public static Snapshot readLocal(Context context) {
        Snapshot out = new Snapshot();
        if (context == null) {
            return out;
        }
        try {
            SharedPreferences sp = AccountScope.chosenPrefs(context);
            File dir = metaDir(context);
            Map<String, ?> all = sp.getAll();
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                String key = entry.getKey();
                if (key == null || !key.startsWith("i:") || !(entry.getValue() instanceof String)) {
                    continue;
                }
                String id = key.substring(2);
                String text = (String) entry.getValue();
                if (id.length() == 0 || text == null || text.length() == 0) {
                    continue;
                }
                File chosen = new File(dir, safe(id) + ".chosen");
                File lrc = new File(dir, safe(id) + ".lrc");
                long ts = chosen.exists() ? chosen.lastModified() : (lrc.exists() ? lrc.lastModified() : 0L);
                Lyric row = new Lyric();
                row.id = id;
                row.text = text;
                row.updatedAt = ts;
                out.lyrics.put(id, row);
            }
        } catch (Throwable ignored) {
        }
        try {
            File dir = metaDir(context);
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f == null || !f.getName().endsWith(".off")) {
                        continue;
                    }
                    String id = f.getName().substring(0, f.getName().length() - 4);
                    if (id.length() == 0) {
                        continue;
                    }
                    Offset o = new Offset();
                    o.id = id;
                    o.offset = LyricCache.readOffset(context, id);
                    o.updatedAt = f.lastModified();
                    out.offsets.put(id, o);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 解析云盘名单里的 lyrics / lyricOffsets；旧文件没有这两个字段则返回空快照。 */
    public static Snapshot parseRemote(String json) {
        Snapshot out = new Snapshot();
        if (json == null || json.length() == 0) {
            return out;
        }
        try {
            JSONObject root = new JSONObject(json);
            JSONArray lyrics = root.optJSONArray("lyrics");
            if (lyrics != null) {
                for (int i = 0; i < lyrics.length(); i++) {
                    JSONObject o = lyrics.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    String id = o.optString("id", "");
                    String text = o.optString("text", "");
                    if (id.length() == 0 || text.length() == 0) {
                        continue;
                    }
                    Lyric row = new Lyric();
                    row.id = id;
                    row.text = text;
                    row.updatedAt = o.optLong("updatedAt", 0L);
                    out.lyrics.put(id, row);
                }
            }
            JSONArray offsets = root.optJSONArray("lyricOffsets");
            if (offsets != null) {
                for (int i = 0; i < offsets.length(); i++) {
                    JSONObject o = offsets.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    String id = o.optString("id", "");
                    if (id.length() == 0) {
                        continue;
                    }
                    Offset row = new Offset();
                    row.id = id;
                    row.offset = o.optInt("offset", 0);
                    row.updatedAt = o.optLong("updatedAt", 0L);
                    out.offsets.put(id, row);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 把云盘里比本机新的自定义歌词/偏移写回本机；本机较新或相等的保留（稍后会再上传）。 */
    public static void applyRemoteNewer(Context context, Snapshot remote) {
        if (context == null || remote == null) {
            return;
        }
        // 与 UI 保存歌词/偏移同一把锁：避免“读旧快照 → 覆盖刚保存的新值”
        synchronized (Favorite.STATE_LOCK) {
            applyRemoteNewerLocked(context, remote);
        }
    }

    private static void applyRemoteNewerLocked(Context context, Snapshot remote) {
        Snapshot local = readLocal(context);
        File dir = metaDir(context);
        SharedPreferences sp = AccountScope.chosenPrefs(context);
        SharedPreferences.Editor editor = null;
        try {
            for (Lyric r : remote.lyrics.values()) {
                Lyric l = local.lyrics.get(r.id);
                if (l != null && l.updatedAt >= r.updatedAt) {
                    continue;
                }
                if (editor == null) {
                    editor = sp.edit();
                }
                editor.putString("i:" + r.id, r.text);
                try {
                    File lrc = new File(dir, safe(r.id) + ".lrc");
                    FileOutputStream out = new FileOutputStream(lrc);
                    try {
                        out.write(r.text.getBytes("UTF-8"));
                    } finally {
                        out.close();
                    }
                    File chosen = new File(dir, safe(r.id) + ".chosen");
                    if (!chosen.exists()) {
                        chosen.createNewFile();
                    }
                    long ts = r.updatedAt > 0 ? r.updatedAt : 1L;
                    lrc.setLastModified(ts);
                    chosen.setLastModified(ts);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (editor != null) {
                editor.apply();
            }
        } catch (Throwable ignored) {
        }
        try {
            for (Offset r : remote.offsets.values()) {
                Offset l = local.offsets.get(r.id);
                if (l != null && l.updatedAt >= r.updatedAt) {
                    continue;
                }
                File off = new File(dir, safe(r.id) + ".off");
                try {
                    FileOutputStream out = new FileOutputStream(off);
                    try {
                        out.write(Integer.toString(r.offset).getBytes("UTF-8"));
                    } finally {
                        out.close();
                    }
                    off.setLastModified(r.updatedAt > 0 ? r.updatedAt : 1L);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 本机是否有云盘尚未包含/比云盘更新的歌词或偏移（用于恢复后把这些本机数据补传上去）。 */
    public static boolean needsUpload(Context context, Snapshot remote) {
        Snapshot local = readLocal(context);
        if (remote == null) {
            return !local.lyrics.isEmpty() || !local.offsets.isEmpty();
        }
        for (Lyric l : local.lyrics.values()) {
            Lyric r = remote.lyrics.get(l.id);
            if (r == null || l.updatedAt > r.updatedAt
                    || (l.updatedAt == r.updatedAt && !l.text.equals(r.text))) {
                return true;
            }
        }
        for (Offset l : local.offsets.values()) {
            Offset r = remote.offsets.get(l.id);
            if (r == null || l.updatedAt > r.updatedAt
                    || (l.updatedAt == r.updatedAt && l.offset != r.offset)) {
                return true;
            }
        }
        return false;
    }

    /** 把本机自定义歌词/偏移写入收藏名单 JSON（字段名 lyrics / lyricOffsets）。 */
    public static void appendToJson(Context context, JSONObject root) {
        if (context == null || root == null) {
            return;
        }
        try {
            Snapshot local = readLocal(context);
            JSONArray lyrics = new JSONArray();
            for (Lyric row : local.lyrics.values()) {
                JSONObject o = new JSONObject();
                o.put("id", row.id);
                o.put("text", row.text);
                o.put("updatedAt", row.updatedAt);
                lyrics.put(o);
            }
            JSONArray offsets = new JSONArray();
            for (Offset row : local.offsets.values()) {
                JSONObject o = new JSONObject();
                o.put("id", row.id);
                o.put("offset", row.offset);
                o.put("updatedAt", row.updatedAt);
                offsets.put(o);
            }
            root.put("lyrics", lyrics);
            root.put("lyricOffsets", offsets);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 退出登录/换号：账号级歌词/封面缓存不删（保留在 accounts/&lt;key&gt;/ 下，切回同账号免重下）；
     * 只清当前账号指针与内存歌词轴，下次登录确认账号后自动切到对应目录。
     */
    public static void onLogout(Context context) {
        AccountScope.clearCurrent(context);
        LyricBus.pendingLyric = null;
        LyricLive.clear();
        LyricLive.offset = 0;
    }

    /** 清掉当前账号的自定义歌词、歌词偏移和 chosen 标记（缓存清理用；退出登录不调用它）。 */
    public static void clearAll(Context context) {
        if (context == null) {
            return;
        }
        try {
            AccountScope.chosenPrefs(context).edit().clear().commit();
        } catch (Throwable ignored) {
        }
        try {
            File dir = metaDir(context);
            File[] files = dir.listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f == null) {
                        continue;
                    }
                    String name = f.getName();
                    if (name.endsWith(".lrc") || name.endsWith(".chosen") || name.endsWith(".off")) {
                        f.delete();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        LyricBus.pendingLyric = null;
        LyricLive.clear();
        LyricLive.offset = 0;
    }

    /** 用户改了歌词或歌词时间偏移：标 dirty + 触发既有的 700ms 防抖自动同步。 */
    public static void markDirty(Context context) {
        if (context == null) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (Favorite.STATE_LOCK) {
            try {
                context.getSharedPreferences("favorites_sync", Context.MODE_PRIVATE).edit()
                        .putBoolean("dirty", true)
                        .putLong("changedAt", now)
                        .apply();
            } catch (Throwable ignored) {
            }
        }
        Diag.log(context, "lyric settings changed, schedule cloud sync");
        try {
            // 与收藏共用 700ms 防抖自动同步；完成后按“歌词”文案 Toast（失败提示手动同步）
            FavoritesSync.scheduleSync(context, true, "歌词");
        } catch (Throwable ignored) {
        }
    }
}
