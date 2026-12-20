/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 文件名歌手/歌名顺序放反了的修正表：key 是去后缀后的歌名，值存校正后的 {歌手, 歌名}。
 * 联网确认一次后落盘（files/namefix.json），换设备/重扫都不再错。
 */
public class NameFix {

    private static final Map<String, String[]> MAP = new HashMap<String, String[]>();
    private static final java.util.Set<String> CHECKED = new java.util.HashSet<String>();
    private static int pendingChecks;

    private static File file(Context context) {
        return new File(context.getFilesDir(), "namefix.json");
    }

    private static File checkFile(Context context) {
        return new File(context.getFilesDir(), "namecheck.txt");
    }

    public static synchronized void load(Context context) {
        MAP.clear();
        CHECKED.clear();
        pendingChecks = 0;
        File f = file(context);
        if (f.exists() && f.length() > 0) {
            try {
                byte[] buf = new byte[(int) f.length()];
                FileInputStream in = new FileInputStream(f);
                int offset = 0;
                int read;
                while (offset < buf.length && (read = in.read(buf, offset, buf.length - offset)) > 0) {
                    offset += read;
                }
                in.close();
                JSONObject root = new JSONObject(new String(buf, 0, offset, "UTF-8"));
                Iterator<String> keys = root.keys();
                while (keys.hasNext()) {
                    String key = keys.next();
                    JSONObject value = root.optJSONObject(key);
                    if (value == null) {
                        continue;
                    }
                    String artist = value.optString("a", "");
                    String title = value.optString("t", "");
                    if (artist.length() > 0 && title.length() > 0) {
                        MAP.put(key, new String[]{artist, title});
                    }
                }
            } catch (Exception ignored) {
            }
        }
        File checks = checkFile(context);
        if (checks.exists() && checks.length() > 0) {
            try {
                java.io.BufferedReader reader = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new FileInputStream(checks), "UTF-8"));
                String line;
                while ((line = reader.readLine()) != null) {
                    line = line.trim();
                    if (line.length() > 0) {
                        CHECKED.add(line);
                    }
                }
                reader.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static synchronized void apply(Song song) {
        if (song == null || song.name == null) {
            return;
        }
        String[] fix = MAP.get(SongName.key(song.name));
        if (fix != null) {
            song.artist = fix[0];
            song.title = fix[1];
        }
    }

    public static synchronized boolean has(String rawName) {
        return rawName != null && MAP.containsKey(SongName.key(rawName));
    }

    public static synchronized boolean isChecked(String rawName) {
        return rawName != null && CHECKED.contains(SongName.key(rawName));
    }

    public static synchronized void markChecked(Context context, String rawName) {
        if (rawName == null) {
            return;
        }
        if (CHECKED.add(SongName.key(rawName))) {
            pendingChecks++;
            if (pendingChecks >= 25) {
                saveChecks(context);
            }
        }
    }

    public static synchronized void flush(Context context) {
        if (pendingChecks > 0) {
            saveChecks(context);
        }
    }

    private static void saveChecks(Context context) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String key : CHECKED) {
                sb.append(key).append('\n');
            }
            FileOutputStream out = new FileOutputStream(checkFile(context));
            out.write(sb.toString().getBytes("UTF-8"));
            out.close();
            pendingChecks = 0;
        } catch (Exception ignored) {
        }
    }

    public static synchronized void put(Context context, String rawName, String artist, String title) {
        if (rawName == null || artist == null || title == null || artist.length() == 0 || title.length() == 0) {
            return;
        }
        MAP.put(SongName.key(rawName), new String[]{artist, title});
        save(context);
    }

    private static void save(Context context) {
        try {
            JSONObject root = new JSONObject();
            for (Map.Entry<String, String[]> entry : MAP.entrySet()) {
                JSONObject value = new JSONObject();
                value.put("a", entry.getValue()[0]);
                value.put("t", entry.getValue()[1]);
                root.put(entry.getKey(), value);
            }
            FileOutputStream out = new FileOutputStream(file(context));
            out.write(root.toString().getBytes("UTF-8"));
            out.close();
        } catch (Exception ignored) {
        }
    }
}
