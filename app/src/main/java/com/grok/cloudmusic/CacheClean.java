/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.webkit.WebView;

import java.io.File;

public class CacheClean {
    public static final long LIMIT = 200L * 1024L * 1024L;

    public static long dirSize(File dir) {
        if (dir == null || !dir.exists()) {
            return 0L;
        }
        if (dir.isFile()) {
            return dir.length();
        }
        long total = 0L;
        File[] kids = dir.listFiles();
        if (kids == null) {
            return 0L;
        }
        for (int i = 0; i < kids.length; i++) {
            total += dirSize(kids[i]);
        }
        return total;
    }

    public static int fileCount(File dir) {
        if (dir == null || !dir.exists()) {
            return 0;
        }
        if (dir.isFile()) {
            return 1;
        }
        File[] kids = dir.listFiles();
        if (kids == null) {
            return 0;
        }
        int n = 0;
        for (int i = 0; i < kids.length; i++) {
            n += fileCount(kids[i]);
        }
        return n;
    }

    public static void deleteChildren(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (int i = 0; i < kids.length; i++) {
            deleteRec(kids[i]);
        }
    }

    private static void deleteRec(File file) {
        if (file.isDirectory()) {
            File[] kids = file.listFiles();
            if (kids != null) {
                for (int i = 0; i < kids.length; i++) {
                    deleteRec(kids[i]);
                }
            }
        }
        file.delete();
    }

    public static void clearWeb(Context context) {
        try {
            new WebView(context).clearCache(true);
        } catch (Exception ignored) {
        }
        deleteChildren(context.getCacheDir());
        deleteChildren(context.getCodeCacheDir());
    }

    public static void trimIfHuge(Context context) {
        if (dirSize(context.getCacheDir()) + dirSize(context.getCodeCacheDir()) > LIMIT) {
            clearWeb(context);
        }
    }

    public static String human(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        }
        if (bytes < 1024L * 1024L) {
            return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
        }
        return String.format(java.util.Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0);
    }

    /** 封面缓存最多保留 maxFiles 个文件，超出按最后修改时间删最旧的。 */
    public static void trimCovers(java.io.File dir, int maxFiles) {
        try {
            java.io.File[] files = dir.listFiles();
            if (files == null || files.length <= maxFiles) {
                return;
            }
            java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            int remove = files.length - maxFiles;
            for (int i = 0; i < remove; i++) {
                files[i].delete();
            }
        } catch (Exception ignored) {
        }
    }

    /** 只保留 歌词(files/meta) 与 封面(files/cover)，其它缓存全部清掉。 */
    public static long purgeNonEssential(android.content.Context context) {
        long freed = 0;
        try {
            java.io.File cache = context.getCacheDir();
            freed += deleteAll(cache, null);
            freed += deleteAll(new java.io.File(context.getFilesDir(), "webview"),
                    new String[]{"accounts", "meta", "cover", "library.json", "deleted.txt",
                            "deleted_restored.txt", "favorite_removed.json",
                            "namefix.json", "namecheck.txt"});
            java.io.File dataDir = context.getFilesDir();
            java.io.File[] children = dataDir.listFiles();
            if (children != null) {
                for (java.io.File child : children) {
                    String name = child.getName();
                    if ("accounts".equals(name)
                            // 9.14.0：歌词/封面按账号分目录放在 accounts/<key>/{meta,cover}，必须保留
                            || "meta".equals(name) || "cover".equals(name)
                            || "library.json".equals(name)
                            || "deleted.txt".equals(name)
                            || "deleted_restored.txt".equals(name)
                            // 9.13.0 收藏取消墓碑：不是缓存，启动清理不能删
                            || "favorite_removed.json".equals(name)
                            || "namefix.json".equals(name)
                            || "namecheck.txt".equals(name)
                            // 诊断日志要留着：启动就清掉的话，出事之后根本没法查
                            || "diag.log".equals(name)
                            || "diag.log.1".equals(name)
                            // 歌曲缓存有用户设置的滚动上限（默认 150MB），下载缓存是用户手动下载的；
                            // 两者都走设置里的单独清理按钮，这里不能顺手删
                            || "audio".equals(name)
                            || "download".equals(name)) {
                        continue;
                    }
                    freed += deleteAll(child, null);
                    child.delete();
                }
            }
        } catch (Exception ignored) {
        }
        return freed;
    }

    private static long deleteAll(java.io.File file, String[] keep) {
        long freed = 0;
        if (file == null || !file.exists()) {
            return 0;
        }
        if (file.isDirectory()) {
            java.io.File[] children = file.listFiles();
            if (children != null) {
                for (java.io.File child : children) {
                    boolean keepIt = false;
                    if (keep != null) {
                        for (String name : keep) {
                            if (name.equals(child.getName())) {
                                keepIt = true;
                                break;
                            }
                        }
                    }
                    if (keepIt) {
                        continue;
                    }
                    freed += deleteAll(child, null);
                    child.delete();
                }
            }
        } else {
            long length = file.length();
            if (file.delete()) {
                freed += length;
            }
        }
        return freed;
    }

}
