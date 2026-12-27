/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import java.io.IOException;
import java.util.Locale;

/**
 * 统一取直链入口：按歌曲 id / 当前云盘账号选择后端。
 *  - 天翼云盘：CloudUrlResolver（原逻辑不变）
 *  - 移动云盘：McloudClient.getDownloadUrl（mcloud:<fileId> 或 active=mcloud）
 */
public final class CloudResolver {
    private CloudResolver() {
    }

    public static final String MCLOUD_ID_PREFIX = "mc:";

    public static boolean isMcloudSongId(String songId) {
        return songId != null && songId.startsWith(MCLOUD_ID_PREFIX);
    }

    public static boolean isMcloudContext(Context c, String songId) {
        if (isMcloudSongId(songId)) return true;
        // 在线试听/本地导入的设备歌曲即使 active=mcloud 也不是移动云盘文件，绝不能拿它的 id 去调云盘取链接口。
        if (songId != null && (songId.startsWith("local:") || songId.contains("://"))) return false;
        return c != null && CloudAccounts.isMcloud(c.getApplicationContext());
    }

    private static boolean looksGone(String msg) {
        if (msg == null) return false;
        String low = msg.toLowerCase(Locale.ROOT);
        return low.contains("不存在") || low.contains("已删除") || low.contains("已被删除")
                || low.contains("not found") || low.contains("notfound") || low.contains("not exist")
                || low.contains("filenotexist");
    }

    public static String resolveMcloud(Context c, String songId) throws Exception {
        String raw = songId == null ? "" : songId;
        if (raw.startsWith(MCLOUD_ID_PREFIX)) raw = raw.substring(MCLOUD_ID_PREFIX.length());
        if (raw.length() == 0) throw new IOException("移动云盘文件 id 为空");
        String auth = McloudClient.storedAuth(c);
        if (auth.length() < 20) throw new IOException("移动云盘未登录，请重新登录");
        try {
            return McloudClient.getDownloadUrl(auth, raw);
        } catch (McloudClient.AuthExpiredException ae) {
            throw new IOException("移动云盘登录已失效，请重新登录", ae);
        } catch (Throwable t) {
            String m = t.getMessage();
            if (looksGone(m)) throw new CloudUrlResolver.FileGoneException("移动云盘里已找不到该文件" + (m == null ? "" : "（" + m + "）"));
            throw t instanceof Exception ? (Exception) t : new IOException(String.valueOf(m));
        }
    }

    public static String resolve(Context c, String songId) throws Exception {
        if (c == null) throw new IOException("no context");
        Context app = c.getApplicationContext();
        if (songId != null && songId.startsWith("local:")) {
            throw new IOException("本地/在线试听歌曲不走云盘取链");
        }
        if (isMcloudContext(app, songId)) return resolveMcloud(app, songId);
        return CloudUrlResolver.resolve(app, songId);
    }
}
