/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/**
 * “已从曲库删除”名单的云同步（9.9.8）。
 *
 * <p>共享的收藏名单元文件里新增 deleted[] 字段，记录两种墓碑事件：
 * <pre>
 *   {"id":"...","name":"...","size":123,"deletedAt":1797668029000}  // 从曲库删除
 *   {"id":"...","name":"...","size":123,"restoredAt":1797668029123} // 恢复回曲库（撤销删除）
 * </pre>
 * 同一首歌（有 id 按 id，无 id 按 name+size）只认时间较新的一条事件；时间相同时删除优先，
 * 避免设备时钟误差把已删除的歌错误复活。旧版本 App 会忽略这个字段。
 */
public final class DeletedSync {
    /** 云同步把远端删除/恢复写回本机后广播，主页收到后重读 library.json。 */
    public static final String ACTION_DELETED_CHANGED = "com.grok.cloudmusic.DELETED_CHANGED";

    public static final class Event {
        public final String id;
        public final String name;
        public final long size;
        public final long at;
        public final boolean deleted;

        public Event(String id, String name, long size, long at, boolean deleted) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.size = size;
            this.at = at;
            this.deleted = deleted;
        }
    }

    public static final class MergeResult {
        /** 本机 deleted 名单/墓碑被远端事件更新了。 */
        public boolean localChanged;
        /** library.json 被删歌/恢复改动，需要让主页重读。 */
        public boolean libraryChanged;
        /** 合并后本机仍有云端没有的事件（或时间更新），需要补传共享名单。 */
        public boolean needsUpload;
        public int appliedDeleted;
        public int appliedRestored;
    }

    private DeletedSync() {
    }

    public static String key(Event e) {
        if (e == null) {
            return null;
        }
        if (e.id != null && e.id.length() > 0) {
            return "i:" + e.id;
        }
        if (e.name != null && e.name.length() > 0) {
            return "n:" + e.size + ":" + e.name;
        }
        return null;
    }

    /** a 是否比 b 新（b 为空=新）。同一时刻删除优先。 */
    static boolean newer(Event a, Event b) {
        if (a == null) {
            return false;
        }
        if (b == null) {
            return true;
        }
        if (a.at != b.at) {
            return a.at > b.at;
        }
        if (a.deleted != b.deleted) {
            return a.deleted;
        }
        return false;
    }

    private static LinkedHashMap<String, Event> index(List<Event> events) {
        LinkedHashMap<String, Event> map = new LinkedHashMap<>();
        if (events == null) {
            return map;
        }
        for (Event e : events) {
            String k = key(e);
            if (k == null) {
                continue;
            }
            Event old = map.get(k);
            if (old == null || newer(e, old)) {
                map.put(k, e);
            }
        }
        return map;
    }

    /** 本机所有墓碑事件：当前删除（deletedAt）+ 历史恢复（restoredAt）。 */
    public static ArrayList<Event> localEvents(Context app) {
        ArrayList<Event> out = new ArrayList<>();
        if (app == null) {
            return out;
        }
        Deleted.load(app);
        for (Deleted.Record r : Deleted.list()) {
            out.add(new Event(r.id, r.name, r.size, r.deletedAt, true));
        }
        for (Deleted.Restored r : Deleted.restoredList()) {
            out.add(new Event(r.id, r.name, r.size, r.restoredAt, false));
        }
        return out;
    }

    /** 解析共享名单 JSON 的 deleted[]；旧文件/坏字段返回空表。 */
    public static ArrayList<Event> parseRemote(String json) {
        ArrayList<Event> out = new ArrayList<>();
        if (json == null || json.length() == 0) {
            return out;
        }
        try {
            JSONObject root = new JSONObject(json);
            JSONArray arr = root.optJSONArray("deleted");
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
                long size = o.optLong("size", 0L);
                boolean hasDeleted = o.has("deletedAt");
                boolean hasRestored = o.has("restoredAt");
                if (!hasDeleted && !hasRestored) {
                    continue;
                }
                long deletedAt = hasDeleted ? o.optLong("deletedAt", 0L) : Long.MIN_VALUE;
                long restoredAt = hasRestored ? o.optLong("restoredAt", 0L) : Long.MIN_VALUE;
                Event e;
                if (hasDeleted && (!hasRestored || deletedAt >= restoredAt)) {
                    e = new Event(id, name, size, deletedAt, true);
                } else {
                    e = new Event(id, name, size, restoredAt, false);
                }
                if (key(e) == null) {
                    continue;
                }
                out.add(e);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 本机是否还有任何删除/恢复记录（用于“云盘还没有名单”时决定要不要上传）。 */
    public static boolean hasAny(Context app) {
        if (app == null) {
            return false;
        }
        Deleted.load(app);
        return !Deleted.list().isEmpty() || !Deleted.restoredList().isEmpty();
    }

    /**
     * 把远端墓碑事件按“同一首歌较新的事件胜”合并进本机：
     *  - 远端更新且是删除 → 本机 Deleted 记一条删除，并从 library.json 移除该歌；
     *  - 远端更新且是恢复 → 移除本机删除记录并记恢复墓碑，把歌加回 library.json（按 id）。
     * 不会修改 favorites_sync 的 dirty/changedAt（由调用方决定后续上传）。
     */
    public static MergeResult mergeRemote(Context app, List<Event> remoteEvents) {
        // 与主页 saveLibrary、恢复歌曲共用同一把锁：防止合并旧快照覆盖刚结束的用户操作
        synchronized (Favorite.STATE_LOCK) {
            return mergeRemoteLocked(app, remoteEvents);
        }
    }

    private static MergeResult mergeRemoteLocked(Context app, List<Event> remoteEvents) {
        MergeResult out = new MergeResult();
        if (app == null) {
            return out;
        }
        LinkedHashMap<String, Event> localMap = index(localEvents(app));
        LinkedHashMap<String, Event> remoteMap = index(remoteEvents);
        for (Event r : remoteMap.values()) {
            Event l = localMap.get(key(r));
            if (!newer(r, l)) {
                continue;
            }
            if (r.deleted) {
                Deleted.putRemoteDeleted(app, r.id, r.name, r.size, r.at);
                if (removeFromLibrary(app, r)) {
                    out.libraryChanged = true;
                }
                out.appliedDeleted++;
            } else {
                Deleted.putRemoteRestored(app, r.id, r.name, r.size, r.at);
                if (addToLibrary(app, r)) {
                    out.libraryChanged = true;
                }
                out.appliedRestored++;
            }
            out.localChanged = true;
            localMap.put(key(r), r);
        }
        for (Event l : localMap.values()) {
            Event r = remoteMap.get(key(l));
            if (r == null || r.deleted != l.deleted || r.at != l.at) {
                out.needsUpload = true;
                break;
            }
        }
        if (out.localChanged) {
            if (out.libraryChanged) {
                MainActivity.libraryNeedsReload = true;
            }
            try {
                Intent intent = new Intent(ACTION_DELETED_CHANGED);
                intent.setPackage(app.getPackageName());
                app.sendBroadcast(intent);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** 把本机的删除/恢复墓碑写入共享名单 JSON（字段名 deleted）。 */
    public static void appendToJson(Context app, JSONObject root) {
        if (app == null || root == null) {
            return;
        }
        try {
            LinkedHashMap<String, Event> map = index(localEvents(app));
            JSONArray arr = new JSONArray();
            for (Event e : map.values()) {
                JSONObject o = new JSONObject();
                if (e.id.length() > 0) {
                    o.put("id", e.id);
                }
                o.put("name", e.name);
                o.put("size", e.size);
                if (e.deleted) {
                    o.put("deletedAt", e.at);
                } else {
                    o.put("restoredAt", e.at);
                }
                arr.put(o);
            }
            root.put("deleted", arr);
        } catch (Throwable ignored) {
        }
    }

    /** 用户删除/恢复歌曲后：标 dirty（与收藏/歌词共用防抖同步）并触发自动上传。 */
    public static void markDirty(Context context) {
        if (context == null) {
            return;
        }
        Context app = context.getApplicationContext();
        long now = System.currentTimeMillis();
        synchronized (Favorite.STATE_LOCK) {
            try {
                app.getSharedPreferences("favorites_sync", Context.MODE_PRIVATE).edit()
                        .putBoolean("dirty", true)
                        .putLong("changedAt", now)
                        .apply();
            } catch (Throwable ignored) {
            }
        }
        Diag.log(app, "deleted list changed, schedule cloud sync");
        try {
            FavoritesSync.scheduleSync(app, true, "删除");
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // library.json 的删歌/加回（与 DeletedSongsActivity 的恢复逻辑一致）
    // ------------------------------------------------------------------

    private static boolean removeFromLibrary(Context app, Event e) {
        File file = new File(app.getFilesDir(), "library.json");
        if (!file.exists() || file.length() <= 0) {
            return false;
        }
        try {
            JSONArray arr = new JSONArray(readText(file));
            JSONArray kept = new JSONArray();
            boolean removed = false;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String id = o.optString("id", "");
                String name = o.optString("name", "");
                long size = o.optLong("size", 0L);
                boolean match;
                if (e.id.length() > 0) {
                    match = e.id.equals(id);
                } else {
                    match = e.name.length() > 0 && e.name.equals(name) && e.size == size;
                }
                if (match) {
                    removed = true;
                    continue;
                }
                kept.put(o);
            }
            if (removed) {
                writeAtomic(app, file, kept.toString());
            }
            return removed;
        } catch (Throwable t) {
            Diag.log(app, "deleted sync library remove fail " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean addToLibrary(Context app, Event e) {
        if (e.id.length() == 0 || e.name.length() == 0) {
            return false;
        }
        File file = new File(app.getFilesDir(), "library.json");
        try {
            JSONArray arr;
            if (file.exists() && file.length() > 0) {
                arr = new JSONArray(readText(file));
            } else {
                arr = new JSONArray();
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && e.id.equals(o.optString("id", ""))) {
                    return false;
                }
            }
            JSONObject item = new JSONObject();
            item.put("id", e.id);
            item.put("name", e.name);
            item.put("size", e.size);
            arr.put(item);
            writeAtomic(app, file, arr.toString());
            return true;
        } catch (Throwable t) {
            Diag.log(app, "deleted sync library add fail " + t.getClass().getSimpleName());
            return false;
        }
    }

    private static String readText(File file) throws Exception {
        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), "UTF-8");
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void writeAtomic(Context app, File file, String text) throws Exception {
        File tmp = new File(app.getFilesDir(), file.getName() + ".deleted.tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            out.write(text.getBytes("UTF-8"));
            out.getFD().sync();
        } finally {
            try {
                out.close();
            } catch (Throwable ignored) {
            }
        }
        if (!tmp.renameTo(file)) {
            tmp.delete();
            throw new java.io.IOException("library rename failed");
        }
    }
}
