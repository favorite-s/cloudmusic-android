/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.Intent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

/**
 * 喜欢的歌曲：现有曲库歌曲以 **id 为唯一权威**；n:/c: 旧键只用于旧版本收藏迁移。
 * 9.9.5 之前 toggle 同时写 id/name/clean，会让同文件名+扩展名的不同版本被一起判为收藏，
 * 9.9.6 起统一迁移成 id，并只写 id。
 *
 * <p>同时记一个收藏时间戳（t:），「我喜欢的」列表按它倒序，最近加的歌排在最上面。
 */
public class Favorite {

    /** 收藏状态变化广播：播放页、列表、通知卡片之间同步红心 */
    public static final String ACTION_FAVORITE_CHANGED = "com.grok.cloudmusic.FAVORITE_CHANGED";
    /** 收藏数据版本号：Activity 从播放页/后台返回时用它判断是否需要重排列表（同名合并/收藏保护） */
    private static volatile long revision;
    /** 收藏变更与同步快照校验/落盘共用同一把锁，避免“刚落盘的收藏被旧同步覆盖”。 */
    public static final Object STATE_LOCK = new Object();

    public static long revision() {
        return revision;
    }

    /** 收藏名单里的一条记录；写进云盘 JSON，也用于从云盘恢复本机收藏。 */
    public static final class Item {
        public String id;
        public String name;
        public long size;
        public long addedAt;

        public Item() {
        }

        public Item(String id, String name, long size, long addedAt) {
            this.id = id;
            this.name = name;
            this.size = size;
            this.addedAt = addedAt;
        }
    }

    private static android.content.SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("favorite", Context.MODE_PRIVATE);
    }

    public static boolean isFav(Context context, Song song) {
        if (song == null) {
            return false;
        }
        android.content.SharedPreferences sp = prefs(context);
        if (song.id != null && song.id.length() > 0) {
            return sp.getBoolean("i:" + song.id, false);
        }
        // 没有 id 的旧数据只能退回旧键
        if (song.name != null && sp.getBoolean("n:" + song.name, false)) {
            return true;
        }
        String clean = SongName.clean(song.name);
        return clean.length() > 0 && sp.getBoolean("c:" + clean, false);
    }

    /**
     * 旧版只有 n:/c: 键的收藏迁移到 i:<id>：每个“clean 歌名”只保留体积最大的候选
     * （旧模型无法区分同名版本，避免把同名不同版本都变成收藏），随后移除所有旧 n/c/tn/tc 键。
     * 已有 i: 键的数据不动；当前 22 条收藏均已带 i:。
     */
    public static void migrateLegacy(Context context, List<Song> library) {
        if (context == null || library == null || library.isEmpty()) {
            return;
        }
        synchronized (STATE_LOCK) {
            android.content.SharedPreferences sp = prefs(context);
            Map<String, ?> all = sp.getAll();
            boolean hasLegacy = false;
            for (String key : all.keySet()) {
                if ((key.startsWith("n:") || key.startsWith("c:"))
                        && Boolean.TRUE.equals(all.get(key))) {
                    hasLegacy = true;
                    break;
                }
            }
            if (!hasLegacy) {
                return;
            }
            java.util.LinkedHashMap<String, Song> chosen = new java.util.LinkedHashMap<>();
            java.util.HashMap<Song, Long> stamps = new java.util.HashMap<>();
            for (Song song : library) {
                if (song == null || song.id == null || song.id.length() == 0) {
                    continue;
                }
                if (sp.contains("i:" + song.id)) {
                    continue; // 已有明确 id 状态，以它为准
                }
                boolean legacy = (song.name != null
                        && Boolean.TRUE.equals(all.get("n:" + song.name)));
                String clean = SongName.clean(song.name);
                if (!legacy && clean.length() > 0) {
                    legacy = Boolean.TRUE.equals(all.get("c:" + clean));
                }
                if (!legacy) {
                    continue;
                }
                String key = clean.length() > 0 ? clean : (song.name == null ? song.id : song.name);
                Song prev = chosen.get(key);
                if (prev == null || song.size > prev.size) {
                    chosen.put(key, song);
                    long stamp = 0L;
                    if (song.name != null) {
                        stamp = Math.max(stamp, asLong(all.get("tn:" + song.name)));
                    }
                    if (clean.length() > 0) {
                        stamp = Math.max(stamp, asLong(all.get("tc:" + clean)));
                    }
                    stamps.put(song, stamp);
                }
            }
            android.content.SharedPreferences.Editor editor = sp.edit();
            for (String key : all.keySet()) {
                if (key.startsWith("n:") || key.startsWith("c:")
                        || key.startsWith("tn:") || key.startsWith("tc:")) {
                    editor.remove(key);
                }
            }
            for (Map.Entry<String, Song> entry : chosen.entrySet()) {
                Song song = entry.getValue();
                if (song == null || song.id == null) {
                    continue;
                }
                editor.putBoolean("i:" + song.id, true);
                Long stamp = stamps.get(song);
                // 1.2 兼容：旧收藏没有 addedAt 就记 0，不凭空造新时间（否则会压过别的设备上的删除墓碑）
                editor.putLong("t:" + song.id, stamp == null ? 0L : stamp);
            }
            editor.apply();
            revision++;
        }
    }

    private static long asLong(Object value) {
        if (value instanceof Long) {
            return (Long) value;
        }
        if (value instanceof Number) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong((String) value);
            } catch (Exception ignored) {
            }
        }
        return 0L;
    }

    /**
     * 收藏时间（毫秒）。没有任何记录时返回 0——老版本收藏上线的这批歌都是 0，
     * 排序时统一按曲库顺序倒序垫底，不会乱跳。
     */
    public static long timeOf(Context context, Song song) {
        if (song == null) {
            return 0L;
        }
        android.content.SharedPreferences sp = prefs(context);
        long time = 0L;
        if (song.id != null) {
            time = sp.getLong("t:" + song.id, 0L);
        }
        if (time == 0L && song.name != null) {
            time = sp.getLong("tn:" + song.name, 0L);
        }
        if (time == 0L) {
            String clean = SongName.clean(song.name);
            if (clean.length() > 0) {
                time = sp.getLong("tc:" + clean, 0L);
            }
        }
        return time;
    }

    public static boolean toggle(Context context, Song song) {
        boolean now;
        synchronized (STATE_LOCK) {
            now = !isFav(context, song);
            long stamp = now ? System.currentTimeMillis() : 0L;
            android.content.SharedPreferences.Editor editor = prefs(context).edit();
            if (song.id != null && song.id.length() > 0) {
                editor.putBoolean("i:" + song.id, now);
                if (now) {
                    editor.putLong("t:" + song.id, stamp);
                } else {
                    editor.remove("t:" + song.id);
                }
            } else {
                if (song.name != null) {
                    editor.putBoolean("n:" + song.name, now);
                    if (now) {
                        editor.putLong("tn:" + song.name, stamp);
                    } else {
                        editor.remove("tn:" + song.name);
                    }
                }
                String clean = SongName.clean(song.name);
                if (clean.length() > 0) {
                    editor.putBoolean("c:" + clean, now);
                    if (now) {
                        editor.putLong("tc:" + clean, stamp);
                    } else {
                        editor.remove("tc:" + clean);
                    }
                }
            }
            editor.apply();
            // 同步标准 v2：取消收藏写墓碑（重新收藏清墓碑），这样合并时能区分“取消”与“别的设备新加”
            if (now) {
                FavTombstone.clearKey(context, song);
            } else {
                FavTombstone.recordRemoved(context, song, System.currentTimeMillis());
            }
            revision++;
            try {
                context.getSharedPreferences("favorites_sync", Context.MODE_PRIVATE).edit()
                        .putBoolean("dirty", true)
                        .putLong("changedAt", System.currentTimeMillis())
                        .apply();
            } catch (Throwable ignored) {
            }
        }
        try {
            Intent changed = new Intent(ACTION_FAVORITE_CHANGED);
            changed.setPackage(context.getPackageName());
            context.sendBroadcast(changed);
        } catch (Throwable ignored) {
        }
        try {
            // 用户点收藏/取消收藏：触发实时自动同步，完成后提示是否成功
            FavoritesSync.scheduleSync(context, true);
        } catch (Throwable ignored) {
        }
        return now;
    }

    /** 当前曲库里所有已收藏的歌，导出成可写入云盘的名单。 */
    public static ArrayList<Item> exportItems(Context context, List<Song> library) {
        migrateLegacy(context, library);
        ArrayList<Item> out = new ArrayList<>();
        if (library == null) {
            return out;
        }
        HashSet<String> seen = new HashSet<>();
        for (Song song : library) {
            if (song == null || !isFav(context, song)) {
                continue;
            }
            String key = song.id != null && song.id.length() > 0 ? "i:" + song.id : "n:" + song.name;
            if (!seen.add(key)) {
                continue;
            }
            out.add(new Item(song.id, song.name, song.size, timeOf(context, song)));
        }
        return out;
    }

    /**
     * 用云盘名单整体替换本机收藏（用于从云盘恢复/合并后落盘）。
     * 不会标记 dirty，也不会再触发一次上传；完成后只发广播让界面刷新红心。
     */
    public static void replaceAll(Context context, List<Item> items) {
        synchronized (STATE_LOCK) {
            android.content.SharedPreferences.Editor editor = prefs(context).edit();
            editor.clear();
            if (items != null) {
                for (Item item : items) {
                    if (item == null) {
                        continue;
                    }
                    // 缺失 addedAt 的旧收藏按 0 处理，不凭空造新时间（同步标准 v2）
                    long stamp = item.addedAt > 0 ? item.addedAt : 0L;
                    String id = item.id;
                    if (id != null && id.length() > 0) {
                        // id 权威：只写 id，不再写 n:/c:（否则同名不同版本会被连带判收藏）
                        editor.putBoolean("i:" + id, true);
                        editor.putLong("t:" + id, stamp);
                    } else {
                        String name = item.name;
                        if (name != null && name.length() > 0) {
                            editor.putBoolean("n:" + name, true);
                            editor.putLong("tn:" + name, stamp);
                            String clean = SongName.clean(name);
                            if (clean.length() > 0) {
                                editor.putBoolean("c:" + clean, true);
                                editor.putLong("tc:" + clean, stamp);
                            }
                        }
                    }
                }
            }
            editor.apply();
            revision++;
        }
        try {
            Intent changed = new Intent(ACTION_FAVORITE_CHANGED);
            changed.setPackage(context.getPackageName());
            context.sendBroadcast(changed);
        } catch (Throwable ignored) {
        }
    }

    /** 本机是否还有任何收藏（不依赖曲库是否已加载）。 */
    public static boolean hasAny(Context context) {
        Map<String, ?> all = prefs(context).getAll();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            String key = entry.getKey();
            if ((key.startsWith("i:") || key.startsWith("n:") || key.startsWith("c:"))
                    && Boolean.TRUE.equals(entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    /** 退出登录/换号时彻底清除本机收藏（云盘名单不删）。 */
    public static void clear(Context context) {
        synchronized (STATE_LOCK) {
            prefs(context).edit().clear().apply();
            FavTombstone.clear(context);
            revision++;
        }
        try {
            Intent changed = new Intent(ACTION_FAVORITE_CHANGED);
            changed.setPackage(context.getPackageName());
            context.sendBroadcast(changed);
        } catch (Throwable ignored) {
        }
    }
}
