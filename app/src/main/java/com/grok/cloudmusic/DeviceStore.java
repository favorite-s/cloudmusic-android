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
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 设备级（不跟账号走）的本机音乐数据：
 *  - files/local/downloads.json：云盘手动下载的设备级索引（不再依赖 library.json 才能列出来）
 *  - files/local/local_music.json：用户从本机导入的音频（复制到 files/local/music）
 *  - files/local/lyrics：设备级歌词层（下载/导入歌曲的 lrc / off / chosen，退出换号保留）
 */
public final class DeviceStore {
    private static final Object LOCK = new Object();

    private DeviceStore() {
    }

    private static File localRoot(Context c) {
        File d = new File(c.getFilesDir(), "local");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File downloadsFile(Context c) {
        return new File(localRoot(c), "downloads.json");
    }

    public static File localMusicIndexFile(Context c) {
        return new File(localRoot(c), "local_music.json");
    }

    public static File localMusicDir(Context c) {
        File d = new File(localRoot(c), "music");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static File lyricsDir(Context c) {
        File d = new File(localRoot(c), "lyrics");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static SharedPreferences chosenPrefs(Context c) {
        return c.getSharedPreferences("device_chosen_lyric", Context.MODE_PRIVATE);
    }

    private static String safe(String value) {
        if (value == null) return "unknown";
        return value.replaceAll("[^0-9A-Za-z\\u4e00-\\u9fa5_-]", "_");
    }

    public static File lrcFile(Context c, String songId) {
        return new File(lyricsDir(c), safe(songId) + ".lrc");
    }

    public static File offsetFile(Context c, String songId) {
        return new File(lyricsDir(c), safe(songId) + ".off");
    }

    public static File chosenFile(Context c, String songId) {
        return new File(lyricsDir(c), safe(songId) + ".chosen");
    }

    public static File localAudioFile(Context c, Song s) {
        if (s == null || s.id == null) return null;
        return new File(localMusicDir(c), safe(s.id) + ".audio");
    }

    public static boolean isLocalId(Song s) {
        return s != null && s.id != null && s.id.startsWith("local:");
    }

    public static boolean isDeviceSong(Context c, Song s) {
        if (s == null || s.id == null || s.id.length() == 0) return false;
        if (s.id.startsWith("local:")) return true;
        File f = new File(AudioCache.downloadDir(c), safe(s.id) + ".audio");
        return f.exists() && f.length() > 0;
    }

    /** 设备级歌曲（云盘手动下载的文件仍在，或本机导入 id）。按 id 判断，不依赖 library/账号。 */
    public static boolean isDeviceSongId(Context c, String id) {
        if (c == null || id == null || id.length() == 0) return false;
        if (id.startsWith("local:")) return true;
        File f = new File(AudioCache.downloadDir(c), safe(id) + ".audio");
        return f.exists() && f.length() > 0;
    }

    // ------------------------------------------------------------------
    // generic JSON array helpers
    // ------------------------------------------------------------------

    private static JSONArray readArray(File f) {
        JSONArray a = new JSONArray();
        if (f == null || !f.exists() || f.length() <= 0 || f.length() > 8L * 1024 * 1024) {
            return a;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            a = new JSONArray(new String(buf, 0, off, "UTF-8"));
        } catch (Throwable ignored) {
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignored) {}
            }
        }
        return a;
    }

    private static final Object WRITE_LOCK = new Object();

    private static void writeArray(File f, JSONArray a) {
        // 9.19.29：设备索引/收藏/歌词标记的写操作全部串行；临时文件 fsync 后 rename，
        // rename 失败绝不再先删旧文件（之前旧目标可能被删且临时文件也删掉 → 索引整体丢失）。
        synchronized (WRITE_LOCK) {
            File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
            FileOutputStream out = null;
            try {
                if (f.getParentFile() != null && !f.getParentFile().exists()) f.getParentFile().mkdirs();
                out = new FileOutputStream(tmp, false);
                out.write(a.toString().getBytes("UTF-8"));
                out.getFD().sync();
                out.close();
                out = null;
                if (!tmp.renameTo(f)) {
                    Diag.log(null, "device store rename fail " + f.getName() + " old_kept=" + f.exists());
                    //noinspection ResultOfMethodCallIgnored
                    tmp.delete();
                }
            } catch (Throwable ignored) {
                try { if (out != null) out.close(); } catch (Throwable ignored2) { }
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        }
    }

    private static Song songOf(JSONObject o) {
        if (o == null) return null;
        Song s = new Song(o.optString("id", ""), o.optString("name", ""), o.optLong("size", 0L));
        String artist = o.optString("artist", "");
        String title = o.optString("title", "");
        // 空串会让 SongName.of 误以为“联网校正过歌手/歌名”，导致显示未知歌手；缺省保持 null。
        if (artist.length() > 0) s.artist = artist;
        if (title.length() > 0) s.title = title;
        return s;
    }

    private static JSONObject jsonOf(Song s) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", s.id == null ? "" : s.id);
        o.put("name", s.name == null ? "" : s.name);
        o.put("size", s.size);
        if (s.artist != null && s.artist.length() > 0) o.put("artist", s.artist);
        if (s.title != null && s.title.length() > 0) o.put("title", s.title);
        return o;
    }

    // ------------------------------------------------------------------
    // downloads index (device level)
    // ------------------------------------------------------------------

    private static void migrateLegacyDownloads(Context c) {
        try {
            if (downloadsFile(c).exists()) return;
            JSONArray out = new JSONArray();
            File lib = AccountScope.libraryFile(c);
            if (lib.exists() && lib.length() > 0) {
                FileInputStream in = new FileInputStream(lib);
                byte[] buf = new byte[(int) lib.length()];
                int off = 0, n;
                while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
                in.close();
                JSONArray arr = new JSONArray(new String(buf, 0, off, "UTF-8"));
                for (int i = 0; i < arr.length(); i++) {
                    Song s = songOf(arr.optJSONObject(i));
                    if (s == null || s.id.length() == 0) continue;
                    File f = AudioCache.downloadFile(c, s);
                    if (f != null && f.exists() && f.length() > 0) out.put(jsonOf(s));
                }
            }
            synchronized (LOCK) {
                if (!downloadsFile(c).exists()) writeArray(downloadsFile(c), out);
            }
        } catch (Throwable ignored) {
        }
    }

    public static List<Song> downloads(Context c) {
        migrateLegacyDownloads(c);
        List<Song> out = new ArrayList<Song>();
        JSONArray a = readArray(downloadsFile(c));
        for (int i = 0; i < a.length(); i++) {
            Song s = songOf(a.optJSONObject(i));
            if (s == null || s.id.length() == 0) continue;
            File f = AudioCache.downloadFile(c, s);
            if (f != null && f.exists() && f.length() > 0) {
                // 只补空：设备层已有的不覆盖；缺失的 lrc/off/chosen 从账号层迁移一次。
                copyLyricsFromAccount(c, s.id);
                out.add(s);
            }
        }
        return out;
    }

    /** 启动时做一次只补空的迁移：把旧版本镜像到账号层的歌词/偏移/chosen 补到设备层（已有设备数据不覆盖）。 */
    private static volatile boolean existingDownloadLyricsMigrated;

    public static void migrateExistingDownloadLyricsOnce(Context c) {
        if (c == null || existingDownloadLyricsMigrated) return;
        existingDownloadLyricsMigrated = true;
        try {
            downloads(c);
        } catch (Throwable ignored) {
        }
    }

    public static void addDownload(Context c, Song song) {
        if (song == null || song.id == null || song.id.length() == 0) return;
        synchronized (LOCK) {
            JSONArray a = readArray(downloadsFile(c));
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !song.id.equals(o.optString("id", ""))) out.put(o);
            }
            try { out.put(jsonOf(song)); } catch (Throwable ignored) {}
            writeArray(downloadsFile(c), out);
        }
    }

    public static void removeDownload(Context c, String id) {
        if (id == null) return;
        synchronized (LOCK) {
            JSONArray a = readArray(downloadsFile(c));
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !id.equals(o.optString("id", ""))) out.put(o);
            }
            writeArray(downloadsFile(c), out);
            deleteLyrics(c, id);
        }
    }

    public static void clearDownloads(Context c) {
        synchronized (LOCK) {
            JSONArray a = readArray(downloadsFile(c));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) deleteLyrics(c, o.optString("id", ""));
            }
            writeArray(downloadsFile(c), new JSONArray());
        }
    }

    // ------------------------------------------------------------------
    // local imported music (device level)
    // ------------------------------------------------------------------

    public static List<Song> localSongs(Context c) {
        List<Song> out = new ArrayList<Song>();
        JSONArray a = readArray(localMusicIndexFile(c));
        for (int i = 0; i < a.length(); i++) {
            Song s = songOf(a.optJSONObject(i));
            if (s == null || s.id.length() == 0) continue;
            File f = localAudioFile(c, s);
            if (f != null && f.exists() && f.length() > 0) out.add(s);
        }
        return out;
    }

    public static void addLocalSong(Context c, Song song) {
        if (song == null || song.id == null || song.id.length() == 0) return;
        synchronized (LOCK) {
            JSONArray a = readArray(localMusicIndexFile(c));
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !song.id.equals(o.optString("id", ""))) out.put(o);
            }
            try { out.put(jsonOf(song)); } catch (Throwable ignored) {}
            writeArray(localMusicIndexFile(c), out);
        }
    }

    public static void removeLocalSong(Context c, Song song) {
        if (song == null || song.id == null) return;
        synchronized (LOCK) {
            JSONArray a = readArray(localMusicIndexFile(c));
            JSONArray out = new JSONArray();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null && !song.id.equals(o.optString("id", ""))) out.put(o);
            }
            writeArray(localMusicIndexFile(c), out);
            File f = localAudioFile(c, song);
            if (f != null) f.delete();
            deleteLyrics(c, song.id);
        }
    }

    // ------------------------------------------------------------------
    // device lyrics helpers
    // ------------------------------------------------------------------

    public static boolean hasLyric(Context c, String id) {
        File f = lrcFile(c, id);
        return f.exists() && f.length() > 0;
    }

    public static void deleteLyrics(Context c, String id) {
        if (id == null) return;
        lrcFile(c, id).delete();
        offsetFile(c, id).delete();
        chosenFile(c, id).delete();
        try { chosenPrefs(c).edit().remove("i:" + id).apply(); } catch (Throwable ignored) {}
    }

    /** 把账号层当前歌词复制到设备层（下载完成时调用；设备层已有内容时不覆盖）。 */
    public static void copyLyricsFromAccount(Context c, String id) {
        if (id == null || id.length() == 0) return;
        File dir = AccountScope.metaDir(c);
        copyIfMissing(new File(dir, safe(id) + ".lrc"), lrcFile(c, id));
        copyIfMissing(new File(dir, safe(id) + ".off"), offsetFile(c, id));
        copyMarkerIfMissing(new File(dir, safe(id) + ".chosen"), chosenFile(c, id));
        try {
            String chosen = AccountScope.chosenPrefs(c).getString("i:" + id, null);
            if (chosen != null && chosen.length() > 0 && !chosenPrefs(c).contains("i:" + id)) {
                chosenPrefs(c).edit().putString("i:" + id, chosen).apply();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void copyIfMissing(File src, File dst) {
        if (src == null || dst == null || dst.exists() || !src.exists() || src.length() <= 0) return;
        FileInputStream in = null;
        FileOutputStream out = null;
        try {
            in = new FileInputStream(src);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.getFD().sync();
        } catch (Throwable ignored) {
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
        }
    }

    /** .chosen 是 0 字节标记文件：即使账号层文件为空，也要把“已选歌词”标记补到设备层。 */
    private static void copyMarkerIfMissing(File src, File dst) {
        if (src == null || dst == null || dst.exists() || !src.exists()) return;
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(dst);
        } catch (Throwable ignored) {
        } finally {
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
        }
    }

}
