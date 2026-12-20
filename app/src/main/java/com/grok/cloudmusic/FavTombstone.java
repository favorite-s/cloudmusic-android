/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 取消收藏的墓碑（同步标准 v2，2026-12-19）。
 *
 * <p>没有墓碑时，只要本机 dirty 就整份覆盖云端，会把另一台设备刚加的收藏吞掉；
 * 而只按 addedAt 求并集又无法同步“取消收藏”。所以取消收藏记录
 * {id?, name, size, removedAt}：和收藏的 addedAt 比较，时间较新者胜（相同时间删除优先）。
 * 重新收藏会清掉同一 key 的墓碑。
 *
 * <p>文件名 `files/favorite_removed.json`，与 Android / 电脑版共享 JSON 的
 * `favoriteRemoved` 字段一一对应（见 SYNC-STANDARD-v2.md）。
 */
public final class FavTombstone {

    public String key = "";
    public String id = "";
    public String name = "";
    public long size;
    public long removedAt;

    public FavTombstone() {
    }

    public FavTombstone(String id, String name, long size, long removedAt) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
        this.size = size;
        this.removedAt = removedAt;
        this.key = keyFor(this.id, this.name);
    }

    /** 与 FavoritesSync.itemKey 一致的 key：有 id 用 id，否则用文件名。 */
    public static String keyFor(String id, String name) {
        if (id != null && id.length() > 0) {
            return "i:" + id;
        }
        if (name != null && name.length() > 0) {
            return "n:" + name;
        }
        return null;
    }

    private static File file(Context context) {
        return new File(context.getFilesDir(), "favorite_removed.json");
    }

    public static ArrayList<FavTombstone> load(Context context) {
        ArrayList<FavTombstone> out = new ArrayList<FavTombstone>();
        if (context == null) {
            return out;
        }
        File f = file(context);
        if (!f.exists() || f.length() <= 0) {
            return out;
        }
        try {
            String text = new String(readAll(new FileInputStream(f)), "UTF-8");
            return parse(new JSONArray(text));
        } catch (Throwable ignored) {
            return out;
        }
    }

    public static ArrayList<FavTombstone> parse(JSONArray arr) {
        ArrayList<FavTombstone> out = new ArrayList<FavTombstone>();
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            String id = o.optString("id", "");
            String name = o.optString("name", "");
            long removedAt = o.optLong("removedAt", 0L);
            if (removedAt <= 0 || keyFor(id, name) == null) {
                continue;
            }
            out.add(new FavTombstone(id, name, o.optLong("size", 0L), removedAt));
        }
        return out;
    }

    /** 以本地文件为准生成 JSON 数组（供 buildJson 写入 favoriteRemoved）。 */
    public static JSONArray toJson(Context context) {
        return toJson(load(context));
    }

    public static JSONArray toJson(List<FavTombstone> events) {
        JSONArray arr = new JSONArray();
        if (events != null) {
            for (FavTombstone e : events) {
                if (e == null || e.removedAt <= 0 || keyFor(e.id, e.name) == null) {
                    continue;
                }
                try {
                    JSONObject o = new JSONObject();
                    if (e.id != null && e.id.length() > 0) {
                        o.put("id", e.id);
                    }
                    o.put("name", e.name == null ? "" : e.name);
                    o.put("size", e.size);
                    o.put("removedAt", e.removedAt);
                    arr.put(o);
                } catch (Throwable ignored) {
                }
            }
        }
        return arr;
    }

    public static void save(Context context, List<FavTombstone> events) {
        if (context == null) {
            return;
        }
        synchronized (Favorite.STATE_LOCK) {
            try {
                File f = file(context);
                File tmp = new File(context.getFilesDir(), "favorite_removed.tmp");
                FileOutputStream out = new FileOutputStream(tmp);
                try {
                    out.write(toJson(events).toString().getBytes("UTF-8"));
                    out.getFD().sync();
                } finally {
                    try {
                        out.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (!tmp.renameTo(f)) {
                    tmp.delete();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 取消收藏：记录/更新墓碑。 */
    public static void recordRemoved(Context context, Song song, long at) {
        if (context == null || song == null) {
            return;
        }
        String key = keyFor(song.id, song.name);
        if (key == null) {
            return;
        }
        synchronized (Favorite.STATE_LOCK) {
            ArrayList<FavTombstone> all = load(context);
            FavTombstone found = null;
            for (FavTombstone e : all) {
                if (key.equals(e.key)) {
                    found = e;
                    break;
                }
            }
            if (found == null) {
                found = new FavTombstone(song.id, song.name, song.size, at);
                all.add(found);
            } else {
                found.removedAt = Math.max(found.removedAt, at);
                found.name = song.name;
                found.size = song.size;
            }
            save(context, all);
        }
    }

    /** 重新收藏：清掉同一首歌的取消墓碑。 */
    public static void clearKey(Context context, Song song) {
        if (context == null || song == null) {
            return;
        }
        String key = keyFor(song.id, song.name);
        if (key == null) {
            return;
        }
        synchronized (Favorite.STATE_LOCK) {
            ArrayList<FavTombstone> all = load(context);
            boolean changed = false;
            for (int i = all.size() - 1; i >= 0; i--) {
                if (key.equals(all.get(i).key)) {
                    all.remove(i);
                    changed = true;
                }
            }
            if (changed) {
                save(context, all);
            }
        }
    }

    public static void clear(Context context) {
        if (context == null) {
            return;
        }
        synchronized (Favorite.STATE_LOCK) {
            try {
                file(context).delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static byte[] readAll(FileInputStream in) throws Exception {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
