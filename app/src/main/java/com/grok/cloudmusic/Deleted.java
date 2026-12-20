/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 用户从曲库删除的歌：
 *  - id:/ns: 旧格式 key 继续用于扫描跳过和向后兼容；
 *  - 每次删除再追加一条 JSON 记录（id/name/size/deletedAt），设置里的「已从曲库删除」名单靠它恢复；
 *  - 9.9.8 起记录删除时间；恢复时移除删除记录，并写一条“已恢复”墓碑
 *    （deleted_restored.txt）。删除/恢复事件随共享名单 deleted[] 云同步。
 */
public class Deleted {
    public static class Record {
        public final String id;
        public final String name;
        public final long size;
        /** 删除时间（毫秒）；9.9.7 及更早写入的记录没有该字段，为 0。 */
        public long deletedAt;

        public Record(String id, String name, long size) {
            this(id, name, size, 0L);
        }

        public Record(String id, String name, long size, long deletedAt) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.size = size;
            this.deletedAt = deletedAt;
        }
    }

    /** 9.9.8：恢复墓碑（用于云同步把“恢复”动作传给其它设备）。 */
    public static class Restored {
        public final String id;
        public final String name;
        public final long size;
        public final long restoredAt;

        public Restored(String id, String name, long size, long restoredAt) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.size = size;
            this.restoredAt = restoredAt;
        }
    }

    private static final Set<String> KEYS = new HashSet<>();
    private static final List<Record> RECORDS = new ArrayList<>();
    private static final List<Restored> RESTORED = new ArrayList<>();
    private static final String RESTORED_FILE = "deleted_restored.txt";

    private static File file(Context context) {
        return new File(context.getFilesDir(), "deleted.txt");
    }

    private static File restoredFile(Context context) {
        return new File(context.getFilesDir(), RESTORED_FILE);
    }

    public static synchronized void load(Context context) {
        KEYS.clear();
        RECORDS.clear();
        RESTORED.clear();
        File f = file(context);
        if (f.exists()) {
            BufferedReader reader = null;
            try {
                reader = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.length() == 0) {
                        continue;
                    }
                    if (line.charAt(0) == '{') {
                        try {
                            JSONObject obj = new JSONObject(line);
                            Record record = new Record(obj.optString("id", ""),
                                    obj.optString("name", ""), obj.optLong("size", 0L),
                                    obj.optLong("deletedAt", 0L));
                            if (record.id.length() > 0 || record.name.length() > 0) {
                                if (!hasRecord(record)) {
                                    RECORDS.add(record);
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    } else {
                        KEYS.add(line);
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (reader != null) {
                    try {
                        reader.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        loadRestored(context);
        // 迁移旧数据：带 id 的记录只用 id 键；同 name+size 但不同 id 的歌不能互相吞并/跳过。
        for (Record r : RECORDS) {
            if (r.id.length() > 0) {
                KEYS.remove(keyName(r.name, r.size));
                KEYS.add(keyId(r.id));
            } else if (r.name.length() > 0) {
                KEYS.add(keyName(r.name, r.size));
            }
        }
        if (!RECORDS.isEmpty() || !KEYS.isEmpty()) {
            save(context);
        }
        if (!RESTORED.isEmpty()) {
            saveRestored(context);
        }
    }

    private static void loadRestored(Context context) {
        File f = restoredFile(context);
        if (!f.exists()) {
            return;
        }
        BufferedReader reader = null;
        try {
            reader = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.length() == 0) {
                    continue;
                }
                try {
                    JSONObject obj = new JSONObject(line);
                    Restored r = new Restored(obj.optString("id", ""),
                            obj.optString("name", ""), obj.optLong("size", 0L),
                            obj.optLong("restoredAt", 0L));
                    if (r.id.length() == 0 && r.name.length() == 0) {
                        continue;
                    }
                    boolean dup = false;
                    for (Restored old : RESTORED) {
                        if (matchesRestored(old, r.id, r.name, r.size)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) {
                        RESTORED.add(r);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (reader != null) {
                try {
                    reader.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static String keyId(String id) {
        return id == null || id.length() == 0 ? null : "id:" + id;
    }

    private static String keyName(String name, long size) {
        return name == null ? null : "ns:" + size + ":" + name;
    }

    private static boolean matches(Record record, String id, String name, long size) {
        if (record == null) {
            return false;
        }
        if (record.id.length() > 0 && id != null && id.length() > 0) {
            // id 权威：同名同大小但不同 id 是两首歌，不能匹配
            return record.id.equals(id);
        }
        return record.id.length() == 0 && name != null && name.length() > 0
                && name.equals(record.name) && size == record.size;
    }

    private static boolean matchesRestored(Restored record, String id, String name, long size) {
        if (record == null) {
            return false;
        }
        if (record.id.length() > 0 && id != null && id.length() > 0) {
            return record.id.equals(id);
        }
        return record.id.length() == 0 && name != null && name.length() > 0
                && name.equals(record.name) && size == record.size;
    }

    private static boolean hasRecord(Record record) {
        for (Record r : RECORDS) {
            if (matches(r, record.id, record.name, record.size)) {
                return true;
            }
        }
        return false;
    }

    public static synchronized boolean contains(String id, String name, long size) {
        String a = keyId(id);
        String b = keyName(name, size);
        if (a != null && KEYS.contains(a)) {
            return true;
        }
        for (Record r : RECORDS) {
            if (matches(r, id, name, size)) {
                return true;
            }
        }
        // 旧版无记录、仅留 ns: 键的条目继续兼容；有 id 记录的 ns 键已在 load 时清理
        if (b != null && KEYS.contains(b)) {
            return true;
        }
        return false;
    }

    public static synchronized void add(Context context, String id, String name, long size) {
        String a = keyId(id);
        String b = keyName(name, size);
        long now = System.currentTimeMillis();
        boolean changed = false;
        Record existing = null;
        for (Record r : RECORDS) {
            if (matches(r, id, name, size)) {
                existing = r;
                break;
            }
        }
        if (existing != null) {
            existing.deletedAt = now;
            changed = true;
        } else if (a != null || b != null) {
            RECORDS.add(new Record(id, name, size, now));
            changed = true;
        }
        // 再次删除优先于之前的“已恢复”墓碑
        for (int i = RESTORED.size() - 1; i >= 0; i--) {
            if (matchesRestored(RESTORED.get(i), id, name, size)) {
                RESTORED.remove(i);
                changed = true;
            }
        }
        if (a != null) {
            // 带 id 的删除只写 id 键：同名同大小不同 id 的另一首仍可扫描/恢复
            changed |= KEYS.add(a);
        } else if (b != null) {
            changed |= KEYS.add(b);
        }
        if (changed) {
            save(context);
            saveRestored(context);
        }
    }

    public static synchronized List<Record> list() {
        return new ArrayList<>(RECORDS);
    }

    public static synchronized List<Restored> restoredList() {
        return new ArrayList<>(RESTORED);
    }

    /** 从名单里恢复：移除跳过标记并记一条“已恢复”墓碑，返回是否有变化。 */
    public static synchronized boolean restore(Context context, Record record) {
        if (record == null) {
            return false;
        }
        boolean changed = removeRecord(record.id, record.name, record.size);
        if (!changed) {
            return false;
        }
        long now = System.currentTimeMillis();
        for (int i = RESTORED.size() - 1; i >= 0; i--) {
            if (matchesRestored(RESTORED.get(i), record.id, record.name, record.size)) {
                RESTORED.remove(i);
            }
        }
        RESTORED.add(new Restored(record.id, record.name, record.size, now));
        save(context);
        saveRestored(context);
        return true;
    }

    private static boolean removeRecord(String id, String name, long size) {
        boolean changed = false;
        for (int i = 0; i < RECORDS.size(); i++) {
            if (matches(RECORDS.get(i), id, name, size)) {
                RECORDS.remove(i);
                changed = true;
                break;
            }
        }
        String a = keyId(id);
        if (a != null && KEYS.remove(a)) {
            changed = true;
        }
        String b = keyName(name, size);
        if (id == null || id.length() == 0) {
            if (b != null && KEYS.remove(b)) {
                changed = true;
            }
        } else {
            // 还有其他同 name+size 的旧记录时，共享 ns: 键必须保留
            boolean shared = false;
            for (Record r : RECORDS) {
                if (r.id.length() == 0 && r.name.equals(name) && r.size == size) {
                    shared = true;
                    break;
                }
            }
            if (!shared && b != null && KEYS.remove(b)) {
                changed = true;
            }
        }
        return changed;
    }

    // ------------------------------------------------------------------
    // 云同步（DeletedSync）用的写入：保留远端事件的时间戳
    // ------------------------------------------------------------------

    /** 云同步：把远端“已删除”事件写入本机。 */
    public static synchronized void putRemoteDeleted(Context context, String id, String name,
                                                     long size, long at) {
        Record existing = null;
        for (Record r : RECORDS) {
            if (matches(r, id, name, size)) {
                existing = r;
                break;
            }
        }
        if (existing != null) {
            existing.deletedAt = at;
        } else if ((id != null && id.length() > 0) || (name != null && name.length() > 0)) {
            RECORDS.add(new Record(id, name, size, at));
        }
        for (int i = RESTORED.size() - 1; i >= 0; i--) {
            if (matchesRestored(RESTORED.get(i), id, name, size)) {
                RESTORED.remove(i);
            }
        }
        String a = keyId(id);
        String b = keyName(name, size);
        if (a != null) {
            KEYS.add(a);
        } else if (b != null) {
            KEYS.add(b);
        }
        save(context);
        saveRestored(context);
    }

    /** 云同步：把远端“已恢复”事件写入本机。 */
    public static synchronized void putRemoteRestored(Context context, String id, String name,
                                                      long size, long at) {
        removeRecord(id, name, size);
        for (int i = RESTORED.size() - 1; i >= 0; i--) {
            if (matchesRestored(RESTORED.get(i), id, name, size)) {
                RESTORED.remove(i);
            }
        }
        if ((id != null && id.length() > 0) || (name != null && name.length() > 0)) {
            RESTORED.add(new Restored(id, name, size, at));
        }
        save(context);
        saveRestored(context);
    }

    /** 退出登录/换号：清空内存与磁盘上的已删除名单和恢复墓碑。 */
    public static synchronized void clearAll(Context context) {
        KEYS.clear();
        RECORDS.clear();
        RESTORED.clear();
        if (context != null) {
            try {
                file(context).delete();
            } catch (Throwable ignored) {
            }
            try {
                restoredFile(context).delete();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void save(Context context) {
        FileOutputStream out = null;
        try {
            StringBuilder sb = new StringBuilder();
            for (String key : KEYS) {
                sb.append(key).append('\n');
            }
            for (Record r : RECORDS) {
                JSONObject obj = new JSONObject();
                obj.put("id", r.id);
                obj.put("name", r.name);
                obj.put("size", r.size);
                obj.put("deletedAt", r.deletedAt);
                sb.append(obj.toString()).append('\n');
            }
            out = new FileOutputStream(file(context));
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
            out = null;
        } catch (Exception ignored) {
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static void saveRestored(Context context) {
        FileOutputStream out = null;
        try {
            StringBuilder sb = new StringBuilder();
            for (Restored r : RESTORED) {
                JSONObject obj = new JSONObject();
                obj.put("id", r.id);
                obj.put("name", r.name);
                obj.put("size", r.size);
                obj.put("restoredAt", r.restoredAt);
                sb.append(obj.toString()).append('\n');
            }
            out = new FileOutputStream(restoredFile(context));
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
            out = null;
        } catch (Exception ignored) {
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
    }
}
