/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 第二版：在线结果一键上传。
 * 直链下载到本地临时文件 → 校验文件头/大小 → PC 签名通道传到 /云盘音乐 → 回调 MainActivity 增量入库。
 * 串行队列，防止连点重复上传；同一 Track 进行中会被拒绝重复入队。
 */
public class OnlineUploader {
    private static final long MIN_SONG_BYTES = 2L * 1024L * 1024L;
    /** 单首最大1GB，防止第三方源异常响应/错误大文件写满临时目录；超限立即断开并删除临时文件。 */
    private static final long MAX_SONG_BYTES = 1024L * 1024L * 1024L;
    private static final String UA = "Mozilla/5.0 (Linux; Android 17; Pixel 7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36";

    public interface Listener {
        void onProgress(int percent, String stage);
        void onDone(boolean ok, String message, Song song);
    }

    private static final ExecutorService POOL = Executors.newSingleThreadExecutor();
    private static final Set<String> ACTIVE = Collections.synchronizedSet(new HashSet<String>());
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    public static boolean isActive(String key) {
        return key != null && ACTIVE.contains(key);
    }

    public static boolean enqueue(final Context context, final OnlineSearch.Track track, final Listener listener) {
        if (context == null || track == null || listener == null) {
            return false;
        }
        final String key = track.key == null ? "" : track.key;
        if (key.length() > 0 && !ACTIVE.add(key)) {
            return false;
        }
        final Context app = context.getApplicationContext();
        POOL.execute(new Runnable() {
            @Override
            public void run() {
                File tmp = null;
                try {
                    progress(listener, 1, "正在解析音质…");
                    OnlineSearch.Resolved res = OnlineSearch.resolve(app, track);
                    if (res == null || res.url == null || res.url.length() == 0) {
                        throw new IOException("没有取到下载地址");
                    }
                    String ext = extOf(res);
                    String wanted = buildFileName(track, ext);

                    File dir = new File(app.getFilesDir(), "online_tmp");
                    if (!dir.exists() && !dir.mkdirs()) {
                        throw new IOException("无法创建临时目录");
                    }
                    tmp = new File(dir, "dl-" + System.currentTimeMillis() + "-" + Math.abs(key.hashCode()) + ".part");

        String referer = (res.referer != null && res.referer.length() > 0) ? res.referer
                : ("flac".equals(track.sourceKind) ? (track.apiBase + "/") : null);
                    progress(listener, 2, "正在下载 " + res.qualityLabel + "…");
                    download(app, res.url, referer, tmp, listener);

                    long len = tmp.length();
                    if (len < MIN_SONG_BYTES) {
                        throw new IOException("文件只有 " + OnlineSearch.prettyBytes(len) + "，小于曲库 2MB 的最小限制");
                    }
                    validateAudio(tmp, ext);
                    progress(listener, 33, "下载完成，准备上传…");

                    if (CloudAccounts.isMcloud(app)) {
                        uploadMcloud(app, track, tmp, wanted, len, listener);
                        return;
                    }

                    String folderId = CloudDrive.ensureMusicFolder(app);
                    ArrayList<CloudDrive.Entry> entries = CloudDrive.listFolder(app, folderId);
                    Set<String> taken = new HashSet<String>();
                    for (CloudDrive.Entry e : entries) {
                        // 天翼云盘判重不区分大小写，这里统一按小写比较。
                        if (e.name != null) taken.add(e.name.toLowerCase(Locale.ROOT));
                    }
                    // 上传前查重（B 口径）：同 fileId 或同名(fold)+同大小已在 /云盘音乐 → 不再创建，
                    // 直接复用已有文件加入本机曲库，提示「已在云盘音乐」。
                    String wantedFold = wanted.toLowerCase(Locale.ROOT);
                    CloudDrive.Entry existing = null;
                    for (CloudDrive.Entry e : entries) {
                        if (e == null || e.folder || e.id == null || e.id.length() == 0 || e.name == null) continue;
                        if (e.name.toLowerCase(Locale.ROOT).equals(wantedFold) && e.size > 0 && e.size == len) {
                            existing = e;
                            break;
                        }
                    }
                    if (existing != null) {
                        progress(listener, 99, "云端已有同文件，加入曲库…");
                        Song same = new Song(existing.id, existing.name,
                                existing.size > 0 ? existing.size : len);
                        Diag.log(app, "online upload already exists name=" + existing.name + " id=" + existing.id);
                        done(listener, true, "已在云盘音乐：" + existing.name, same);
                        return;
                    }
                    final String finalName = uniqueFileName(wanted, taken);

                    progress(listener, 36, "上传到 /云盘音乐：" + finalName);
                    String fileId = CloudDrive.uploadFile(app, tmp, finalName, folderId, new CloudDrive.Progress() {
                        @Override
                        public void onStage(String message, int percent) {
                            progress(listener, 36 + (int) (60L * Math.max(0, Math.min(100, percent)) / 100L), message);
                        }
                    });

                    if (fileId == null || fileId.length() == 0) {
                        // 提交返回空 body 时，列目录按唯一文件名找回 id。
                        for (int attempt = 0; attempt < 5 && (fileId == null || fileId.length() == 0); attempt++) {
                            try {
                                Thread.sleep(500L);
                            } catch (InterruptedException ignored) {
                            }
                            ArrayList<CloudDrive.Entry> after = CloudDrive.listFolder(app, folderId);
                            for (CloudDrive.Entry e : after) {
                                if (finalName.equalsIgnoreCase(e.name)) {
                                    fileId = e.id;
                                    break;
                                }
                            }
                        }
                    }
                    if (fileId == null || fileId.length() == 0) {
                        throw new IOException("上传已提交但未在目标目录里确认到文件，请稍后重新扫描");
                    }
                    progress(listener, 99, "已上传，加入曲库…");
                    Song song = new Song(fileId, finalName, len);
                    done(listener, true, "已上传到 /云盘音乐：" + finalName, song);
                } catch (Throwable t) {
                    done(listener, false, "上传失败：" + OnlineSearch.shortMessage(t), null);
                } finally {
                    if (tmp != null && tmp.exists()) {
                        //noinspection ResultOfMethodCallIgnored
                        tmp.delete();
                    }
                    if (key.length() > 0) {
                        ACTIVE.remove(key);
                    }
                }
            }
        });
        return true;
    }

    private static void progress(final Listener l, final int pct, final String stage) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                l.onProgress(Math.max(0, Math.min(100, pct)), stage);
            }
        });
    }

    private static void done(final Listener l, final boolean ok, final String msg, final Song song) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                l.onDone(ok, msg, song);
            }
        });
    }

    private static String extOf(OnlineSearch.Resolved res) {
        String f = res.format == null ? "" : res.format.toLowerCase(Locale.US).trim();
        if (f.equals("mpeg")) f = "mp3";
        if (f.equals("aiff")) f = "aif";
        if (f.matches("[a-z0-9]{2,5}")) {
            return f;
        }
        try {
            String path = new URL(res.url).getPath();
            int dot = path.lastIndexOf('.');
            if (dot > 0) {
                String e = path.substring(dot + 1).toLowerCase(Locale.US);
                if (e.matches("[a-z0-9]{2,5}")) return e;
            }
        } catch (Throwable ignored) {
        }
        return res.bitrate > 320 ? "flac" : "mp3";
    }

    private static String buildFileName(OnlineSearch.Track t, String ext) {
        String artist = t.artist == null ? "" : t.artist.trim();
        String name = t.name == null ? "未知歌曲" : t.name.trim();
        String base = artist.length() > 0 ? artist + " - " + name : name;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < base.length(); i++) {
            char c = base.charAt(i);
            if (c < 32 || c == '\\' || c == '/' || c == ':' || c == '*' || c == '?' || c == '"'
                    || c == '<' || c == '>' || c == '|') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        String s = sb.toString().replaceAll("\\s+", " ").trim();
        while (s.endsWith(".")) s = s.substring(0, s.length() - 1).trim();
        if (s.length() == 0) s = "未知歌曲";
        if (s.length() > 120) s = s.substring(0, 120).trim();
        return s + "." + ext;
    }

    private static String uniqueFileName(String original, Set<String> taken) {
        if (!taken.contains(original.toLowerCase(Locale.ROOT))) return original;
        int dot = original.lastIndexOf('.');
        String stem = original, ext = "";
        if (dot > 0 && dot < original.length() - 1) {
            stem = original.substring(0, dot);
            ext = original.substring(dot);
        }
        for (int i = 2; i < 10000; i++) {
            String cand = stem + " (" + i + ")" + ext;
            if (!taken.contains(cand.toLowerCase(Locale.ROOT))) return cand;
        }
        return stem + " (" + System.currentTimeMillis() + ")" + ext;
    }

    /** 移动云盘上传：直接传到根目录 /云盘音乐（先建/定位目录），按 fileId 加 mc: 前缀入库。 */
    private static void uploadMcloud(Context app, OnlineSearch.Track track, File tmp, String wanted,
                                     long len, Listener listener) throws Exception {
        String auth = McloudClient.storedAuth(app);
        if (auth.length() < 20) throw new IOException("移动云盘未登录，请重新登录");
        String folderId = McloudClient.ensureFolder(auth, "/", CloudDrive.MUSIC_FOLDER_NAME);
        ArrayList<McloudClient.Item> entries = McloudClient.listAllItems(auth, folderId);
        java.util.HashSet<String> taken = new java.util.HashSet<>();
        String wantedFold = wanted.toLowerCase(Locale.ROOT);
        McloudClient.Item existing = null;
        for (McloudClient.Item e : entries) {
            if (e == null || e.folder || e.name == null) continue;
            taken.add(e.name.toLowerCase(Locale.ROOT));
            if (e.name.toLowerCase(Locale.ROOT).equals(wantedFold) && e.size > 0 && e.size == len) existing = e;
        }
        if (existing != null) {
            progress(listener, 99, "云端已有同文件，加入曲库…");
            Song same = new Song(CloudResolver.MCLOUD_ID_PREFIX + existing.id, existing.name,
                    existing.size > 0 ? existing.size : len);
            Diag.log(app, "mcloud online upload already exists name=" + existing.name);
            done(listener, true, "已在云盘音乐：" + existing.name, same);
            return;
        }
        final String finalName = uniqueFileName(wanted, taken);
        progress(listener, 36, "上传到移动云盘 /云盘音乐：" + finalName);
        String fid = McloudClient.uploadLargeFile(auth, folderId, finalName, tmp,
                new McloudClient.ByteProgress() {
                    @Override
                    public void onProgress(long doneBytes, long total) {
                        int pct = total > 0 ? (int) Math.min(100L, doneBytes * 100L / total) : 0;
                        progress(listener, 36 + (int) (60L * pct / 100L),
                                "上传到移动云盘 " + OnlineSearch.prettyBytes(doneBytes)
                                        + (total > 0 ? " / " + OnlineSearch.prettyBytes(total) : ""));
                    }
                });
        if (fid == null || fid.length() == 0) {
            for (int attempt = 0; attempt < 5 && (fid == null || fid.length() == 0); attempt++) {
                Thread.sleep(400L);
                for (McloudClient.Item e : McloudClient.listAllItems(auth, folderId)) {
                    if (finalName.equals(e.name)) { fid = e.id; break; }
                }
            }
        }
        if (fid == null || fid.length() == 0) throw new IOException("上传完成但未在移动云盘 /云盘音乐 确认到文件，请稍后重新扫描");
        progress(listener, 99, "已上传移动云盘，加入曲库…");
        Song song = new Song(CloudResolver.MCLOUD_ID_PREFIX + fid, finalName, len);
        Diag.log(app, "mcloud online uploaded name=" + finalName + " size=" + len);
        done(listener, true, "已上传到移动云盘 /云盘音乐：" + finalName, song);
    }

    private static void download(Context app, String url, String referer, File dest, Listener l) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(45000);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept", "*/*");
            if (referer != null && referer.length() > 0) {
                conn.setRequestProperty("Referer", referer);
            }
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                InputStream e = conn.getErrorStream();
                String msg = "";
                if (e != null) {
                    byte[] buf = new byte[512];
                    int n = e.read(buf);
                    if (n > 0) msg = new String(buf, 0, n, "UTF-8").replace('\n', ' ');
                    try { e.close(); } catch (Throwable ignored) {}
                }
                throw new IOException("下载 HTTP " + code + (msg.length() > 0 ? "：" + (msg.length() > 120 ? msg.substring(0, 120) : msg) : ""));
            }
            long total = conn.getContentLengthLong();
            String ct = conn.getContentType();
            if (ct != null && ct.toLowerCase(Locale.US).contains("text/html")) {
                throw new IOException("下载地址返回的是网页，可能已失效");
            }
            if (total > MAX_SONG_BYTES) {
                throw new IOException("音频超过单首1GB上限，已拒绝下载");
            }
            in = conn.getInputStream();
            out = new FileOutputStream(dest);
            byte[] buf = new byte[64 * 1024];
            long got = 0L, lastNotify = 0L;
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                got += n;
                if (got > MAX_SONG_BYTES) {
                    throw new IOException("音频超过单首1GB上限，已中止并清理");
                }
                long now = System.currentTimeMillis();
                if (now - lastNotify >= 400L) {
                    lastNotify = now;
                    int pct = total > 0 ? (int) (2 + 29L * got / total) : 15;
                    progress(l, pct, "正在下载 " + OnlineSearch.prettyBytes(got)
                            + (total > 0 ? " / " + OnlineSearch.prettyBytes(total) : ""));
                }
            }
            out.flush();
            out.close();
            out = null;
            if (total > 0 && got != total) {
                throw new IOException("下载不完整（" + got + "/" + total + " 字节）");
            }
            if (got == 0) {
                throw new IOException("下载结果为空");
            }
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void validateAudio(File f, String ext) throws IOException {
        byte[] h = new byte[12];
        int n = 0;
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            n = in.read(h);
        } catch (Throwable ignored) {
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) {}
        }
        if (n < 4) {
            throw new IOException("下载内容太短，不像音频");
        }
        boolean ok = true;
        if ("flac".equals(ext)) {
            ok = (h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C')
                    || (h[0] == 'I' && h[1] == 'D' && h[2] == '3');
        } else if ("mp3".equals(ext)) {
            ok = (h[0] == 'I' && h[1] == 'D' && h[2] == '3')
                    || ((h[0] & 0xFF) == 0xFF && (h[1] & 0xE0) == 0xE0);
        } else if ("m4a".equals(ext) || "mp4".equals(ext)) {
            ok = n >= 8 && h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p';
        } else if ("wav".equals(ext)) {
            ok = h[0] == 'R' && h[1] == 'I' && h[2] == 'F' && h[3] == 'F';
        } else if ("ape".equals(ext)) {
            ok = h[0] == 'M' && h[1] == 'A' && h[2] == 'C' && h[3] == ' ';
        } else if ("ogg".equals(ext) || "opus".equals(ext)) {
            ok = h[0] == 'O' && h[1] == 'g' && h[2] == 'g' && h[3] == 'S';
        } else if ("aif".equals(ext) || "aiff".equals(ext)) {
            ok = h[0] == 'F' && h[1] == 'O' && h[2] == 'R' && h[3] == 'M';
        }
        if (!ok) {
            String got = "";
            for (int i = 0; i < Math.min(8, n); i++) got += String.format(Locale.US, "%02X ", h[i] & 0xFF);
            throw new IOException("下载内容不像有效 " + ext.toUpperCase(Locale.US) + "（文件头 " + got.trim() + "）");
        }
    }
}
