/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 第二版：天翼云盘目录整理（同盘 MOVE，保留 fileId）与通用目录/建目录接口。
 * 不动根目录的共享收藏名单；只处理 library.json 里记录的歌曲。
 * 目标同名同大小时按用户要求直接替换旧同名文件（先删旧目标再移入原名），不再追加 (2)/(3)。
 */
public class CloudDrive {
    public static final String MUSIC_FOLDER_NAME = "云盘音乐";
    private static final String PREF = "cloud_organize";
    private static final String CLOUD = "https://cloud.189.cn";
    private static final String API = "https://api.cloud.189.cn";
    private static final String UA = LoginActivity.DESKTOP_UA;
    private static final String CLIENT = "clientType=TELEMAC&version=1.0.0&channelId=web_cloud.189.cn";

    public static class Entry {
        public String id = "";
        public String name = "";
        public long size;
        public boolean folder;
    }

    public interface Progress {
        void onStage(String message, int percent);
    }

    public static class MigrationResult {
        public int total;
        public int already;
        public int moved;
        public int renamed;
        /** 同名同大小：直接替换掉的目标旧文件数（不产生 (2)/(3) 后缀）。 */
        public int replaced;
        public int skipped;
        public String targetId = "";
        public String targetName = MUSIC_FOLDER_NAME;
    }

    // ------------------------------------------------------------------
    // 账号级扫描根（按 encryptAccount 隔离；换号不串）
    // ------------------------------------------------------------------

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    private static String accountPrefKey(Context c, String name) {
        String k = AccountScope.currentKey(c);
        if (k == null) {
            k = "";
        }
        return k + "|" + name;
    }

    public static String scanRootId(Context c) {
        String v = prefs(c).getString(accountPrefKey(c, "scanRootId"), "-11");
        return v == null || v.length() == 0 ? "-11" : v;
    }

    public static String scanRootName(Context c) {
        String v = prefs(c).getString(accountPrefKey(c, "scanRootName"), "");
        if (v == null || v.length() == 0) {
            return "-11".equals(scanRootId(c)) ? "云盘根目录（全盘）" : "自定义文件夹";
        }
        return v;
    }

    public static void setScanRoot(Context c, String folderId, String folderName) {
        prefs(c).edit()
                .putString(accountPrefKey(c, "scanRootId"), folderId == null ? "-11" : folderId)
                .putString(accountPrefKey(c, "scanRootName"), folderName == null ? "" : folderName)
                .apply();
    }

    public static String musicFolderId(Context c) {
        String v = prefs(c).getString(accountPrefKey(c, "musicFolderId"), "");
        return v == null ? "" : v;
    }

    public static void saveMusicFolderId(Context c, String id) {
        prefs(c).edit().putString(accountPrefKey(c, "musicFolderId"), id == null ? "" : id).apply();
    }

    // ------------------------------------------------------------------
    // 基础 HTTP / Cookie
    // ------------------------------------------------------------------

    private static class Resp {
        int code;
        String text = "";
        byte[] bytes = new byte[0];
        String etag = "";
        String finalUrl = "";
    }

    private static Resp http(String method, String url, Map<String, String> headers, byte[] body, int readTimeout, boolean follow)
            throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(readTimeout);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(follow);
            conn.setRequestProperty("User-Agent", UA);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream out = conn.getOutputStream();
                try {
                    out.write(body);
                } finally {
                    out.close();
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            byte[] bytes = in == null ? new byte[0] : readAll(in);
            Resp r = new Resp();
            r.code = code;
            r.bytes = bytes;
            r.text = new String(bytes, StandardCharsets.UTF_8);
            r.etag = conn.getHeaderField("ETag");
            r.finalUrl = conn.getURL().toString();
            return r;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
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

    private static String cookieFor(String url) {
        try {
            String c = CookieManager.getInstance().getCookie(url);
            return c == null ? "" : c;
        } catch (Throwable t) {
            return "";
        }
    }

    public static String cloudCookie() {
        return cookieFor(CLOUD);
    }

    private static void addCookies(Map<String, String> map, String header) {
        if (header == null || header.length() == 0) {
            return;
        }
        for (String part : header.split(";")) {
            String s = part.trim();
            int eq = s.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            map.put(s.substring(0, eq), s.substring(eq + 1));
        }
    }

    /** PC 签名通道需要网页 SSO 的 .e.189.cn Cookie；普通 API 只需要 cloud.189.cn 的。 */
    private static String pcCookie() {
        LinkedHashMap<String, String> map = new LinkedHashMap<String, String>();
        addCookies(map, cookieFor("https://cloud.189.cn"));
        addCookies(map, cookieFor("https://e.189.cn"));
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    private static Map<String, String> webHeaders(Context c) {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Accept", "application/json;charset=UTF-8");
        h.put("Referer", CLOUD + "/");
        String cookie = cloudCookie();
        if (cookie.length() > 0) {
            h.put("Cookie", cookie);
        }
        return h;
    }

    private static Resp webGet(Context c, String url) throws IOException {
        return http("GET", url, webHeaders(c), null, 30000, true);
    }

    // ------------------------------------------------------------------
    // 目录 / 建目录
    // ------------------------------------------------------------------

    public static ArrayList<Entry> listFolder(Context c, String folderId) throws Exception {
        ArrayList<Entry> out = new ArrayList<Entry>();
        int page = 1;
        int fetched = 0;
        int total = -1;
        while (page <= 200) {
            String url = CLOUD + "/api/open/file/listFiles.action?pageSize=60&pageNum=" + page
                    + "&mediaType=0&folderId=" + URLEncoder.encode(folderId == null ? "-11" : folderId, "UTF-8")
                    + "&iconOption=5&orderBy=name&descending=false";
            Resp r = null;
            IOException lastIo = null;
            for (int attempt = 0; attempt < 3; attempt++) {
                try {
                    r = webGet(c, url);
                    lastIo = null;
                    break;
                } catch (IOException io) {
                    lastIo = io;
                    if (attempt < 2) {
                        try {
                            Thread.sleep(900L * (attempt + 1));
                        } catch (InterruptedException ignored) {
                            Thread.currentThread().interrupt();
                            throw io;
                        }
                    }
                }
            }
            if (r == null) {
                throw lastIo == null ? new IOException("列目录失败") : lastIo;
            }
            if (r.code != 200) {
                throw new IOException("列目录 HTTP " + r.code);
            }
            JSONObject root;
            try {
                root = new JSONObject(r.text);
            } catch (Throwable t) {
                throw new IOException("列目录返回异常");
            }
            int rc = root.optInt("res_code", 0);
            if (rc != 0) {
                String msg = root.optString("res_message", "");
                throw new IOException(msg.length() > 0 ? msg : "列目录失败(" + rc + ")");
            }
            JSONObject ao = root.optJSONObject("fileListAO");
            if (ao == null) {
                throw new IOException("列目录返回缺少 fileListAO");
            }
            if (total < 0) {
                total = ao.optInt("count", -1);
            }
            JSONArray folders = ao.optJSONArray("folderList");
            JSONArray files = ao.optJSONArray("fileList");
            int len = 0;
            if (folders != null) {
                len += folders.length();
                for (int i = 0; i < folders.length(); i++) {
                    JSONObject o = folders.optJSONObject(i);
                    if (o == null) continue;
                    Entry e = entryOf(o);
                    e.folder = true;
                    out.add(e);
                }
            }
            if (files != null) {
                len += files.length();
                for (int i = 0; i < files.length(); i++) {
                    JSONObject o = files.optJSONObject(i);
                    if (o == null) continue;
                    Entry e = entryOf(o);
                    e.folder = false;
                    out.add(e);
                }
            }
            fetched += len;
            if (len == 0) {
                break;
            }
            if (total >= 0) {
                if (fetched >= total) {
                    break;
                }
            } else if (len < 60) {
                break;
            }
            // 目标目录可能有 1000+ 项、一轮要读 15+ 页；节流并允许单页超时重试，避免把服务端打急。
            try {
                Thread.sleep(60L);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
            page++;
        }
        return out;
    }

    /** 只取第一页的 count，用于确认一批 MOVE 是否已经生效（比每次都列完整目录轻）。 */
    private static int folderCount(Context c, String folderId) throws Exception {
        String url = CLOUD + "/api/open/file/listFiles.action?pageSize=1&pageNum=1&mediaType=0&folderId="
                + URLEncoder.encode(folderId == null ? "-11" : folderId, "UTF-8")
                + "&iconOption=5&orderBy=name&descending=false";
        Resp r = webGet(c, url);
        if (r.code != 200) {
            throw new IOException("读取目录数量 HTTP " + r.code);
        }
        JSONObject j = new JSONObject(r.text);
        JSONObject ao = j.optJSONObject("fileListAO");
        if (ao == null) {
            throw new IOException("读取目录数量返回异常");
        }
        return ao.optInt("count", -1);
    }

    private static Entry entryOf(JSONObject o) {
        Entry e = new Entry();
        e.id = o.optString("id", "");
        if (e.id.length() == 0) {
            long n = o.optLong("id", 0L);
            if (n != 0L) e.id = Long.toString(n);
        }
        e.name = o.optString("name", "");
        if (e.name.length() == 0) e.name = o.optString("fileName", "");
        e.size = o.optLong("size", 0L);
        return e;
    }

    public static String createFolder(Context c, String parentId, String name) throws Exception {
        String url = CLOUD + "/v2/createFolder.action?parentId=" + URLEncoder.encode(parentId, "UTF-8")
                + "&fileName=" + URLEncoder.encode(name, "UTF-8");
        Resp r = webGet(c, url);
        if (r.code != 200) {
            throw new IOException("建目录 HTTP " + r.code);
        }
        JSONObject o;
        try {
            o = new JSONObject(r.text);
        } catch (Throwable t) {
            throw new IOException("建目录返回异常");
        }
        String id = o.optString("fileId", "");
        if (id.length() == 0) {
            String msg = o.optString("res_message", o.optString("msg", ""));
            throw new IOException(msg.length() > 0 ? msg : "建目录失败");
        }
        return id;
    }

    private static final Object FOLDER_LOCK = new Object();

    public static String ensureMusicFolder(Context c) throws Exception {
        synchronized (FOLDER_LOCK) {
            String cached = musicFolderId(c);
            if (cached.length() > 0) {
                return cached;
            }
            ArrayList<Entry> root = listFolder(c, "-11");
            for (Entry e : root) {
                if (e.folder && MUSIC_FOLDER_NAME.equals(e.name)) {
                    saveMusicFolderId(c, e.id);
                    return e.id;
                }
            }
            String id = createFolder(c, "-11", MUSIC_FOLDER_NAME);
            saveMusicFolderId(c, id);
            Diag.log(c, "cloud music folder created");
            return id;
        }
    }

    /** 轻量查找已有 /云盘音乐 目录：不创建目录、不扫描全盘文件（只列根目录条目）。没有返回空串。 */
    public static String findMusicFolder(Context c) throws Exception {
        synchronized (FOLDER_LOCK) {
            String cached = musicFolderId(c);
            if (cached.length() > 0) {
                return cached;
            }
            ArrayList<Entry> root = listFolder(c, "-11");
            for (Entry e : root) {
                if (e.folder && MUSIC_FOLDER_NAME.equals(e.name)) {
                    saveMusicFolderId(c, e.id);
                    return e.id;
                }
            }
            return "";
        }
    }

    /** 与主页扫描一致的音频后缀判断；云盘目录轻量刷新、查重都只用它，不把非音频文件并入曲库。 */
    public static boolean isAudioFileName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".wav")
                || lower.endsWith(".m4a") || lower.endsWith(".aac") || lower.endsWith(".ogg")
                || lower.endsWith(".wma") || lower.endsWith(".ape") || lower.endsWith(".opus");
    }

    // ------------------------------------------------------------------
    // PC 签名通道：MOVE / 重命名
    // ------------------------------------------------------------------

    private static class PcSession {
        String cookie = "";
        String key = "";
        String secret = "";
    }

    private static PcSession pcSession;
    private static final Object PC_LOCK = new Object();

    private static PcSession getPcSession(Context c) throws Exception {
        String cookie = pcCookie();
        if (cookie.length() == 0) {
            throw new IOException("云盘登录已失效，请重新登录");
        }
        synchronized (PC_LOCK) {
            if (pcSession != null && cookie.equals(pcSession.cookie)) {
                return pcSession;
            }
            String ret = "https://m.cloud.189.cn/zhuanti/2020/loginErrorPc/index.html";
            long ts = System.currentTimeMillis();
            String entry = "https://cloud.189.cn/unifyLoginForPC.action?appId=8025431004&clientType=10020"
                    + "&returnURL=" + URLEncoder.encode(ret, "UTF-8") + "&timeStamp=" + ts;
            Map<String, String> h = new LinkedHashMap<String, String>();
            h.put("Cookie", cookie);
            h.put("Accept", "text/html,application/json;q=0.9,*/*;q=0.8");
            Resp r = http("GET", entry, h, null, 30000, true);
            String finalUrl = r.finalUrl == null ? "" : r.finalUrl;
            if (!finalUrl.contains("paras=") || !finalUrl.contains("loginErrorPc")) {
                throw new IOException("云盘网页登录状态无法换取 PC 会话，请重新登录");
            }
            String su = "https://api.cloud.189.cn/getSessionForPC.action?clientType=TELEMAC&version=1.0.0"
                    + "&channelId=web_cloud.189.cn&redirectURL=" + URLEncoder.encode(finalUrl, "UTF-8");
            Map<String, String> h2 = new LinkedHashMap<String, String>();
            h2.put("Cookie", cookie);
            h2.put("Accept", "application/json;charset=UTF-8");
            Resp r2 = http("GET", su, h2, null, 30000, true);
            if (r2.code != 200) {
                throw new IOException("PC 会话接口 HTTP " + r2.code);
            }
            JSONObject j = new JSONObject(r2.text);
            String key = j.optString("sessionKey", "");
            String secret = j.optString("sessionSecret", "");
            if (key.length() == 0 || secret.length() == 0) {
                String msg = j.optString("res_message", "");
                throw new IOException(msg.length() > 0 ? msg : "获取 PC 会话失败");
            }
            PcSession ps = new PcSession();
            ps.cookie = cookie;
            ps.key = key;
            ps.secret = secret;
            pcSession = ps;
            Diag.log(c, "cloud pc session ready");
            return ps;
        }
    }

    private static String urlEncodeForm(Map<String, String> m) throws IOException {
        StringBuilder sb = new StringBuilder();
        if (m != null) {
            for (Map.Entry<String, String> e : m.entrySet()) {
                if (sb.length() > 0) sb.append('&');
                sb.append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                        .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            }
        }
        return sb.toString();
    }

    private static String httpDate() {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date());
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(Character.forDigit((x >> 4) & 0xF, 16));
            sb.append(Character.forDigit(x & 0xF, 16));
        }
        return sb.toString();
    }

    private static JSONObject pcPost(Context c, String path, Map<String, String> query, Map<String, String> form)
            throws Exception {
        PcSession ps = getPcSession(c);
        String date = httpDate();
        String signText = "SessionKey=" + ps.key + "&Operate=POST&RequestURI=" + path + "&Date=" + date;
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(ps.secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        String sig = hex(mac.doFinal(signText.getBytes(StandardCharsets.UTF_8))).toUpperCase(Locale.US);
        StringBuilder url = new StringBuilder(API).append(path).append('?').append(CLIENT);
        if (query != null) {
            for (Map.Entry<String, String> e : query.entrySet()) {
                url.append('&').append(URLEncoder.encode(e.getKey(), "UTF-8")).append('=')
                        .append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
            }
        }
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("SessionKey", ps.key);
        h.put("Signature", sig);
        h.put("Date", date);
        h.put("X-Request-ID", UUID.randomUUID().toString());
        h.put("Accept", "application/json;charset=UTF-8");
        h.put("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
        byte[] body = form == null ? new byte[0] : urlEncodeForm(form).getBytes(StandardCharsets.UTF_8);
        Resp r = http("POST", url.toString(), h, body, 30000, false);
        if (r.code != 200) {
            String detail = "";
            try {
                JSONObject ej = new JSONObject(r.text);
                detail = ej.optString("res_code", "") + " " + ej.optString("res_message", "");
            } catch (Throwable ignored) {
            }
            if (r.code == 401 || r.code == 403 || detail.contains("Session") || detail.contains("session")) {
                pcSession = null;
            }
            throw new IOException("PC 接口 HTTP " + r.code + (detail.trim().length() > 0 ? "：" + detail.trim() : ""));
        }
        JSONObject j;
        try {
            j = new JSONObject(r.text);
        } catch (Throwable t) {
            throw new IOException("PC 接口返回异常");
        }
        int rc = j.optInt("res_code", -1);
        if (rc != 0) {
            String msg = j.optString("res_message", "");
            String rcText = j.optString("res_code", String.valueOf(rc));
            if (msg.contains("Session") || "InvalidSessionKey".equals(rcText)
                    || "NotLogin".equals(rcText) || "TokenExpired".equals(rcText)) {
                pcSession = null;
            }
            throw new IOException((msg.length() > 0 ? msg : "PC 接口失败") + " (" + rcText + ")");
        }
        return j;
    }

    private static void renameFile(Context c, String fileId, String newName) throws Exception {
        Map<String, String> q = new LinkedHashMap<String, String>();
        q.put("fileId", fileId);
        q.put("destFileName", newName);
        pcPost(c, "/renameFile.action", q, null);
    }

    /** 改名冲突时用于确认：那首歌是不是已经被改成目标名了（幂等重跑）。 */
    private static String cloudFileName(Context c, String fileId) throws Exception {
        Resp r = webGet(c, CLOUD + "/api/portal/getFileInfo.action?fileId="
                + URLEncoder.encode(fileId, "UTF-8"));
        if (r.code != 200) {
            throw new IOException("读取文件信息 HTTP " + r.code);
        }
        JSONObject j = new JSONObject(r.text);
        if (j.optInt("res_code", -1) != 0) {
            throw new IOException(j.optString("res_message", "读取文件信息失败"));
        }
        return j.optString("fileName", "");
    }

    private static void moveBatch(Context c, String targetId, List<Entry> items) throws Exception {
        JSONArray arr = new JSONArray();
        for (Entry e : items) {
            JSONObject o = new JSONObject();
            o.put("fileId", e.id);
            o.put("fileName", e.name);
            o.put("isFolder", 0);
            arr.put(o);
        }
        Map<String, String> form = new LinkedHashMap<String, String>();
        form.put("type", "MOVE");
        form.put("taskInfos", arr.toString());
        form.put("targetFolderId", targetId);
        pcPost(c, "/batch/createBatchTask.action", null, form);
    }

    // ------------------------------------------------------------------
    // PC 签名通道上传（createUploadFile → PUT 流式上传 → commit），用于在线搜到的音频
    // ------------------------------------------------------------------

    private static String pcSign(PcSession ps, String operate, String url, String date) throws Exception {
        String path = new URL(url).getPath();
        String text = "SessionKey=" + ps.key + "&Operate=" + operate + "&RequestURI=" + path + "&Date=" + date;
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec(ps.secret.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        return hex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8))).toUpperCase(Locale.US);
    }

    private static String md5HexFile(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        FileInputStream in = new FileInputStream(f);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            try { in.close(); } catch (Throwable ignored) {}
        }
        return hex(md.digest()).toUpperCase(Locale.US);
    }

    private static void putUploadFile(PcSession ps, String url, String uploadId, File file, long size, Progress p)
            throws Exception {
        String date = httpDate();
        String sig = pcSign(ps, "PUT", url, date);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod("PUT");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setUseCaches(false);
            conn.setDoOutput(true);
            conn.setFixedLengthStreamingMode(size);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("SessionKey", ps.key);
            conn.setRequestProperty("Date", date);
            conn.setRequestProperty("Signature", sig);
            conn.setRequestProperty("Edrive-UploadFileId", uploadId);
            conn.setRequestProperty("Accept", "application/json;charset=UTF-8");
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setRequestProperty("Edrive-UploadFileRange", "0-" + size);
            conn.setRequestProperty("ResumePolicy", "1");
            OutputStream out = conn.getOutputStream();
            FileInputStream in = new FileInputStream(file);
            try {
                byte[] buf = new byte[64 * 1024];
                long sent = 0L, lastNotify = 0L;
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    sent += n;
                    long now = System.currentTimeMillis();
                    if (now - lastNotify >= 400L || sent >= size) {
                        lastNotify = now;
                        stage(p, "正在上传 " + (int) (sent * 100L / Math.max(1L, size)) + "%", (int) (sent * 100L / Math.max(1L, size)));
                    }
                }
                out.flush();
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
                try { out.close(); } catch (Throwable ignored) {}
            }
            int code = conn.getResponseCode();
            InputStream ri = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            String body = ri == null ? "" : new String(readAll(ri), StandardCharsets.UTF_8);
            if (code != 200) {
                pcSession = null;
                throw new IOException("上传文件 HTTP " + code + (body.length() > 0 ? "：" + body.substring(0, Math.min(120, body.length())) : ""));
            }
            if (body.toLowerCase(Locale.US).contains("error") && !body.contains("UploadFileCompeletedError")) {
                pcSession = null;
                throw new IOException("上传返回错误：" + body.substring(0, Math.min(120, body.length())));
            }
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {}
            }
        }
    }

    /**
     * 把本地文件上传到指定云盘目录。返回云端 fileId。
     * progress 的 onStage 传 0–100 的文件上传阶段（不是整理总进度）。
     */
    public static String uploadFile(Context c, File file, String name, String parentFolderId, Progress p) throws Exception {
        if (file == null || !file.exists() || file.length() <= 0) {
            throw new IOException("本地临时文件不存在");
        }
        PcSession ps = getPcSession(c);
        long size = file.length();
        stage(p, "计算文件校验值…", 0);
        String md5 = md5HexFile(file);
        Map<String, String> form = new LinkedHashMap<String, String>();
        form.put("parentFolderId", parentFolderId);
        form.put("baseFileId", "");
        form.put("fileName", name);
        form.put("size", String.valueOf(size));
        form.put("md5", md5);
        form.put("lastWrite", "");
        form.put("localPath", "");
        form.put("opertype", "1");
        form.put("flag", "1");
        form.put("resumePolicy", "1");
        form.put("isLog", "0");
        stage(p, "创建上传任务…", 0);
        JSONObject init = pcPost(c, "/createUploadFile.action", null, form);
        String uploadId = init.optString("uploadFileId", "");
        if (uploadId.length() == 0) {
            throw new IOException("创建上传任务失败");
        }
        boolean dataExists = init.optInt("fileDataExists", 0) == 1;
        if (!dataExists) {
            String uploadUrl = init.optString("fileUploadUrl", "");
            if (uploadUrl.length() == 0) {
                throw new IOException("上传接口没有返回上传地址");
            }
            String putUrl = uploadUrl + (uploadUrl.contains("?") ? "&" : "?") + CLIENT;
            putUploadFile(ps, putUrl, uploadId, file, size, p);
        }
        String commitUrl = init.optString("fileCommitUrl", "");
        if (commitUrl.length() == 0) {
            throw new IOException("上传接口没有返回提交地址");
        }
        String cu = commitUrl + (commitUrl.contains("?") ? "&" : "?") + CLIENT;
        String date = httpDate();
        String sig = pcSign(ps, "POST", cu, date);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("SessionKey", ps.key);
        h.put("Date", date);
        h.put("Signature", sig);
        h.put("X-Request-ID", UUID.randomUUID().toString());
        h.put("Accept", "application/json,text/xml,*/*");
        h.put("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
        Map<String, String> cf = new LinkedHashMap<String, String>();
        cf.put("uploadFileId", uploadId);
        cf.put("opertype", "1");
        cf.put("isLog", "0");
        cf.put("ResumePolicy", "1");
        stage(p, "提交上传…", 100);
        Resp r = http("POST", cu, h, urlEncodeForm(cf).getBytes(StandardCharsets.UTF_8), 30000, false);
        if (r.code != 200) {
            pcSession = null;
            throw new IOException("提交上传 HTTP " + r.code);
        }
        String id = "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<id>\\s*(-?\\d+)\\s*</id>").matcher(r.text);
        if (m.find()) {
            id = m.group(1);
        } else {
            try {
                JSONObject cj = new JSONObject(r.text);
                id = cj.optString("fileId", "");
                if (id.length() == 0 && cj.opt("id") != null) id = String.valueOf(cj.opt("id"));
            } catch (Throwable ignored) {
            }
        }
        if (id.length() == 0) {
            // 提交偶尔返回空 body；调用方会用目标目录列表核对并拿到 id。
            return "";
        }
        return id;
    }

    // ------------------------------------------------------------------
    // 一键整理：建目录 → 重名加序号 → 同盘 MOVE → 校验 → 切扫描根
    // ------------------------------------------------------------------

    private static class LibItem {
        int index;
        String id;
        String name;
        long size;
    }

    private static class RenameItem {
        String id;
        String name;
    }

    private static ArrayList<LibItem> readLibrary(Context c) throws Exception {
        File f = AccountScope.libraryFile(c);
        if (!f.exists()) {
            throw new IOException("本机曲库为空，请先扫描");
        }
        byte[] b = new byte[(int) f.length()];
        FileInputStream in = new FileInputStream(f);
        try {
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
        JSONArray arr = new JSONArray(new String(b, StandardCharsets.UTF_8));
        ArrayList<LibItem> out = new ArrayList<LibItem>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            String name = o.optString("name", "");
            if (id.length() == 0 || name.length() == 0) continue;
            LibItem it = new LibItem();
            it.index = i;
            it.id = id;
            it.name = name;
            it.size = o.optLong("size", 0L);
            out.add(it);
        }
        return out;
    }

    /** [歌曲数, 总字节数]；仅用于设置页展示整理规模，读不到返回 0。 */
    public static long[] librarySummary(Context c) {
        try {
            ArrayList<LibItem> lib = readLibrary(c);
            long total = 0L;
            for (LibItem it : lib) total += it.size;
            return new long[]{lib.size(), total};
        } catch (Throwable t) {
            return new long[]{0L, 0L};
        }
    }

    private static void backupLibrary(Context c) {
        try {
            File src = AccountScope.libraryFile(c);
            File dst = new File(src.getParentFile(), "library.before-organize.json");
            if (!src.exists()) return;
            if (dst.exists() && dst.length() == src.length()) return;
            FileInputStream in = new FileInputStream(src);
            FileOutputStream out = new FileOutputStream(dst);
            try {
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.getFD().sync();
            } finally {
                try { out.close(); } catch (Throwable ignored) {}
                try { in.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {
        }
    }

    private static void writeLibrary(Context c, Map<String, String> names, Map<String, Long> sizes) throws Exception {
        writeLibrary(c, names, sizes, null);
    }

    private static void writeLibrary(Context c, Map<String, String> names, Map<String, Long> sizes,
                                     Set<String> removeIds) throws Exception {
        File f = AccountScope.libraryFile(c);
        JSONArray arr;
        try {
            byte[] old = new byte[(int) f.length()];
            FileInputStream in = new FileInputStream(f);
            try {
                int off = 0, n;
                while (off < old.length && (n = in.read(old, off, old.length - off)) > 0) off += n;
            } finally {
                try { in.close(); } catch (Throwable ignored) {}
            }
            arr = new JSONArray(new String(old, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            throw new IOException("读取 library.json 失败");
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            if (removeIds != null && removeIds.contains(id)) {
                arr.remove(i);
                i--;
                continue;
            }
            String n = names.get(id);
            if (n != null && n.length() > 0) o.put("name", n);
            Long sz = sizes.get(id);
            if (sz != null && sz > 0) o.put("size", sz);
        }
        synchronized (Favorite.STATE_LOCK) {
            File tmp = new File(f.getParentFile(), "library.json.v2.tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(arr.toString().getBytes(StandardCharsets.UTF_8));
                out.getFD().sync();
            } finally {
                try { out.close(); } catch (Throwable ignored) {}
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                throw new IOException("写回 library.json 失败");
            }
        }
    }

    /** 天翼云盘判重不区分大小写："张杰 - Perfume" 与 "张杰 - PERFUME" 视为同名。 */
    private static String foldName(String name) {
        return name == null ? "" : name.toLowerCase(java.util.Locale.ROOT);
    }

    private static String nextName(String original, Set<String> taken, Set<String> reserved) {
        int dot = original.lastIndexOf('.');
        String stem = original, ext = "";
        if (dot > 0 && dot < original.length() - 1) {
            stem = original.substring(0, dot);
            ext = original.substring(dot);
        }
        for (int i = 2; i < 10000; i++) {
            String cand = stem + " (" + i + ")" + ext;
            String folded = foldName(cand);
            if (!taken.contains(folded) && !reserved.contains(folded)) {
                return cand;
            }
        }
        return stem + " (" + System.currentTimeMillis() + ")" + ext;
    }

    private static void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
    }

    /** 这个 id 是否承载用户状态（收藏 / 自定义歌词 / 歌词偏移）：有则同名同大小去重时不让目标被删。 */
    private static boolean hasUserState(Context c, String id) {
        if (c == null || id == null || id.length() == 0) return false;
        try {
            if (c.getSharedPreferences("favorite", Context.MODE_PRIVATE).getBoolean("i:" + id, false)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        try {
            if (AccountScope.chosenPrefs(c).contains("i:" + id)) return true;
        } catch (Throwable ignored) {
        }
        try {
            String safe = id.replaceAll("[^0-9A-Za-z\\u4e00-\\u9fa5_-]", "_");
            File meta = AccountScope.metaDir(c);
            if (new File(meta, safe + ".lrc").exists()) return true;
            if (new File(meta, safe + ".off").exists()) return true;
            if (new File(meta, safe + ".chosen").exists()) return true;
        } catch (Throwable ignored) {
        }
        try {
            if (DeviceStore.hasLyric(c, id)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 整理时替换目标目录里同名同大小的旧文件（仅用于“直接替换”，不会动其他文件）。 */
    private static void deleteCloudFile(Context c, String fileId) throws Exception {
        if (fileId == null || fileId.length() == 0) {
            throw new IOException("缺少要替换的旧文件 id");
        }
        String url = CLOUD + "/api/open/file/deleteFile.action?fileId=" + URLEncoder.encode(fileId, "UTF-8");
        Resp r = http("POST", url, webHeaders(c), null, 30000, true);
        boolean ok = false;
        JSONObject j = null;
        try {
            j = new JSONObject(r.text);
            ok = j.optInt("res_code", -1) == 0;
        } catch (Throwable ignored) {
        }
        Diag.log(c, "cloud organize replace delete id=" + fileId + " http=" + r.code + " ok=" + ok);
        if (!ok) {
            String msg = j == null ? ("HTTP " + r.code) : j.optString("res_message", "res_code=" + j.optInt("res_code", -1));
            throw new IOException("替换旧同名文件失败：" + msg);
        }
    }

    /** 删除接口可能异步生效：等到目标目录真的不含这个 id 后再移动同名源文件。 */
    private static void waitGoneFromTarget(Context c, String targetId, String fileId) throws Exception {
        for (int attempt = 0; attempt < 10; attempt++) {
            checkInterrupted();
            Thread.sleep(attempt == 0 ? 350L : 700L);
            boolean found = false;
            for (Entry e : listFolder(c, targetId)) {
                if (fileId.equals(e.id)) {
                    found = true;
                    break;
                }
            }
            if (!found) return;
        }
        throw new IOException("旧同名文件删除后仍在目标目录：" + fileId);
    }

    /**
     * 幂等：若中途失败/被杀，重跑会跳过已在目标目录的 id，按同一规则补重命名/移动。
     * 只有全部校验通过才更新 library.json 与扫描根；中途失败仍保持全盘扫描，不丢歌。
     */
    public static MigrationResult migrateAll(Context c, Progress p) throws Exception {
        MigrationResult res = new MigrationResult();
        String cookie = cloudCookie();
        if (cookie.length() == 0) {
            throw new IOException("云盘登录已失效，请重新登录");
        }
        stage(p, "正在定位 /" + MUSIC_FOLDER_NAME + " …", 1);
        String targetId = ensureMusicFolder(c);
        res.targetId = targetId;
        Diag.log(c, "cloud organize start target=" + targetId);

        stage(p, "正在读取曲库与目标目录…", 3);
        ArrayList<Entry> targetEntries = listFolder(c, targetId);
        HashMap<String, Entry> targetById = new HashMap<String, Entry>();
        Set<String> taken = new HashSet<String>();
        for (Entry e : targetEntries) {
            targetById.put(e.id, e);
            if (e.name != null) taken.add(foldName(e.name));
        }
        ArrayList<LibItem> lib = readLibrary(c);
        res.total = lib.size();
        ArrayList<LibItem> pending = new ArrayList<LibItem>();
        for (LibItem it : lib) {
            if (targetById.containsKey(it.id)) {
                res.already++;
            } else {
                pending.add(it);
            }
        }
        // 同名同大小 = 同一首：不再堆 (2)/(3) 后缀；同名但大小不同仍保留两版（下面 nextName 加序号）。
        // 优先保留带收藏/歌词/偏移的目标文件；目标没有这些状态时才删旧目标，让源文件直接用回原名。
        // 先在 library 里去掉被替换/去重的旧 id，再删云端旧文件：中途失败重试也不会留下死 id。
        HashMap<String, Entry> targetByName = new HashMap<String, Entry>();
        for (Entry e : targetEntries) {
            if (e.name != null && !e.folder) targetByName.put(foldName(e.name), e);
        }
        HashMap<String, Entry> replacements = new HashMap<String, Entry>();
        Set<String> replacedTargetIds = new HashSet<String>();
        Set<String> replaceNames = new HashSet<String>();
        for (LibItem it : pending) {
            String fn = foldName(it.name);
            Entry te = targetByName.get(fn);
            if (te == null || te.folder) continue;
            if (it.size <= 0 || te.size <= 0 || it.size != te.size) continue;
            if (replaceNames.contains(fn)) continue;
            // 目标仍是用户收藏/歌词/偏移的载体时保留目标（后续把同名同大小的重复源删除并移出库），避免丢收藏/歌词。
            if (hasUserState(c, te.id)) continue;
            replaceNames.add(fn);
            replacements.put(it.id, te);
            replacedTargetIds.add(te.id);
        }
        // 待移动文件之间也有同名同大小重复：只留第一首作代表，其余作为重复品删除并从库移除（不造 (2) 后缀）。
        HashMap<String, LibItem> seenPending = new HashMap<String, LibItem>();
        ArrayList<LibItem> pendingForMove = new ArrayList<LibItem>();
        Set<String> dropPendingIds = new HashSet<String>();
        for (LibItem it : pending) {
            String fn = foldName(it.name);
            Entry te = targetByName.get(fn);
            boolean sameAsKeptTarget = te != null && !te.folder && it.size > 0 && te.size == it.size
                    && !replacements.containsKey(it.id);
            if (sameAsKeptTarget) {
                // 目标和源同名同大小：保留目标（含收藏/歌词状态），重复源删除并从库移除。
                dropPendingIds.add(it.id);
                continue;
            }
            String key = it.size > 0 ? foldName(it.name) + "\u0000" + it.size : "";
            if (key.length() > 0 && seenPending.containsKey(key)) {
                dropPendingIds.add(it.id);
                continue;
            }
            if (key.length() > 0) seenPending.put(key, it);
            pendingForMove.add(it);
        }
        Set<String> removeLibIds = new HashSet<String>(replacedTargetIds);
        removeLibIds.addAll(dropPendingIds);
        backupLibrary(c);
        if (!removeLibIds.isEmpty()) {
            writeLibrary(c, new HashMap<String, String>(), new HashMap<String, Long>(), removeLibIds);
            for (LibItem it : lib) {
                if (replacedTargetIds.contains(it.id)) res.already = Math.max(0, res.already - 1);
            }
        }
        if (!replacements.isEmpty()) {
            stage(p, "替换同名同大小文件 " + replacements.size() + " 首 …", 4);
            for (Entry te : replacements.values()) {
                checkInterrupted();
                deleteCloudFile(c, te.id);
            }
            for (Entry te : replacements.values()) {
                waitGoneFromTarget(c, targetId, te.id);
                targetById.remove(te.id);
                taken.remove(foldName(te.name));
            }
            res.replaced = replacements.size();
            Diag.log(c, "cloud organize replaced same-name-same-size count=" + res.replaced);
        }
        if (!dropPendingIds.isEmpty()) {
            stage(p, "跳过同名同大小重复 " + dropPendingIds.size() + " 首 …", 7);
            for (LibItem it : pending) {
                if (!dropPendingIds.contains(it.id)) continue;
                checkInterrupted();
                deleteCloudFile(c, it.id);
            }
            res.skipped = dropPendingIds.size();
            Diag.log(c, "cloud organize dropped duplicate pending count=" + res.skipped);
        }
        ArrayList<LibItem> libFinal = new ArrayList<LibItem>();
        for (LibItem it : lib) {
            if (!removeLibIds.contains(it.id)) libFinal.add(it);
        }
        res.total = libFinal.size();
        Set<String> reserved = new HashSet<String>();
        for (LibItem it : pendingForMove) reserved.add(foldName(it.name));

        // 为所有待移动文件确定最终文件名：原名优先；被占用则 (2)、(3)…，并避开其他歌的原始名。
        // 替换成功的代表先处理，拿到刚腾出来的原名；同名的其他大小版本再顺延 (2)。
        ArrayList<LibItem> orderedPending = new ArrayList<LibItem>();
        for (LibItem it : pendingForMove) if (replacements.containsKey(it.id)) orderedPending.add(it);
        for (LibItem it : pendingForMove) if (!replacements.containsKey(it.id)) orderedPending.add(it);
        HashMap<String, String> chosen = new HashMap<String, String>();
        ArrayList<RenameItem> toRename = new ArrayList<RenameItem>();
        for (LibItem it : orderedPending) {
            String n = it.name;
            if (taken.contains(foldName(n))) {
                n = nextName(it.name, taken, reserved);
            }
            taken.add(foldName(n));
            chosen.put(it.id, n);
            if (!n.equals(it.name)) {
                RenameItem r = new RenameItem();
                r.id = it.id;
                r.name = n;
                toRename.add(r);
            }
        }
        res.renamed = toRename.size();

        // 先改名（还没移动；中途失败仍在全盘扫描范围内，重跑可继续）
        for (int i = 0; i < toRename.size(); i++) {
            checkInterrupted();
            RenameItem r = toRename.get(i);
            stage(p, "重命名重名副本 " + (i + 1) + "/" + toRename.size() + " …", 5 + (int) (18L * i / Math.max(1, toRename.size())));
            try {
                renameFile(c, r.id, r.name);
            } catch (Exception renameErr) {
                // 幂等重跑：上一次已经改成目标名时会返回 FileAlreadyExists；核对当前名相同就当成功。
                boolean alreadyRenamed = false;
                try {
                    alreadyRenamed = r.name.equals(cloudFileName(c, r.id));
                } catch (Throwable ignored) {
                }
                if (!alreadyRenamed) {
                    throw renameErr;
                }
                Diag.log(c, "cloud organize rename already done id=" + r.id);
            }
        }
        if (!toRename.isEmpty()) {
            // 改名一成功就先写回 library：下一次重试不再对同样的 213 首重复发起改名。
            HashMap<String, String> renamed = new HashMap<String, String>();
            for (RenameItem r : toRename) renamed.put(r.id, r.name);
            writeLibrary(c, renamed, new HashMap<String, Long>());
        }

        // 分批 MOVE：每批最多 50 个；发完等目录 count 有变化后，再用完整目录结果核对“哪些 id 真的到了”。
        // 2026-12-20 实测：一次性连发 23 批 50 个，服务端回了 res_code=0 但只有 10 批落地；
        // 单批逐次等待能稳定落地，而且有的批次最后 1 首会晚到几十秒——所以不能用“固定总数”
        // 卡死等齐，而要以目标目录的实际 id 集合为准逐轮缩小 remaining，任何时刻有进展就继续。
        ArrayList<Entry> remaining = new ArrayList<Entry>();
        for (LibItem it : pendingForMove) {
            Entry e = new Entry();
            e.id = it.id;
            e.name = chosen.containsKey(it.id) ? chosen.get(it.id) : it.name;
            e.folder = false;
            remaining.add(e);
        }
        int verifiedMoved = 0;
        int round = 0;
        int batchSize = 50;
        Exception lastMoveErr = null;
        while (!remaining.isEmpty()) {
            checkInterrupted();
            if (++round > 200) {
                throw new IOException("移动轮次过多，已停手；扫描范围未切换");
            }
            int take = Math.min(batchSize, remaining.size());
            ArrayList<Entry> batch = new ArrayList<Entry>(remaining.subList(0, take));
            boolean progressed = false;
            for (int attempt = 0; attempt < 3 && !progressed; attempt++) {
                checkInterrupted();
                stage(p, "移动到 /" + MUSIC_FOLDER_NAME + "：已确认 " + verifiedMoved + " / " + pendingForMove.size()
                                + "（本批 " + take + " 首）…",
                        24 + (int) (66L * verifiedMoved / Math.max(1, pendingForMove.size())));
                try {
                    moveBatch(c, targetId, batch);
                } catch (Exception moveErr) {
                    lastMoveErr = moveErr;
                    Diag.log(c, "cloud organize move submit err round=" + round + " attempt=" + attempt);
                }
                // 不能用 listFiles 的 count 字段判断进度：实测 count 会比实际少 5（848 vs 853），
                // 而且异步 MOVE 的落地有快有慢；只看目录的实际 id 集合。发完等 1.5s，列一次
                // 全目录（最多 15 页）看有没有本批的 id 到了；没到就再等几次，仍没到才重发本批。
                for (int check = 0; check < 4 && !progressed; check++) {
                    Thread.sleep(check == 0 ? 1500L : 3000L);
                    checkInterrupted();
                    ArrayList<Entry> now = listFolder(c, targetId);
                    HashMap<String, Entry> nowMap = new HashMap<String, Entry>();
                    for (Entry e : now) nowMap.put(e.id, e);
                    int removed = 0;
                    for (java.util.Iterator<Entry> it = remaining.iterator(); it.hasNext(); ) {
                        if (nowMap.containsKey(it.next().id)) {
                            it.remove();
                            removed++;
                        }
                    }
                    if (removed > 0) {
                        verifiedMoved += removed;
                        progressed = true;
                        Diag.log(c, "cloud organize move progress round=" + round + " removed=" + removed
                                + " confirmed=" + verifiedMoved + "/" + pendingForMove.size());
                        break;
                    }
                }
                if (!progressed) {
                    Diag.log(c, "cloud organize move no-progress round=" + round + " attempt=" + attempt
                            + " remaining=" + remaining.size());
                    Thread.sleep(1200L);
                }
            }
            if (!progressed) {
                throw new IOException("移动停在第 " + verifiedMoved + " / " + pendingForMove.size()
                        + " 首；扫描范围未切换，可稍后再点整理重试"
                        + (lastMoveErr == null ? "" : "：" + shortError(lastMoveErr)));
            }
        }

        res.moved = pendingForMove.size();

        // 最终校验：目标目录里必须能按 id 找到每一首；全部确认才切扫描根。
        stage(p, "正在核对目标目录…", 92);
        ArrayList<Entry> finalList = listFolder(c, targetId);
        HashMap<String, Entry> finalById = new HashMap<String, Entry>();
        for (Entry e : finalList) finalById.put(e.id, e);
        int missing = 0;
        for (LibItem it : libFinal) if (!finalById.containsKey(it.id)) missing++;
        if (missing != 0) {
            throw new IOException("还差 " + missing + " 首没有在目标目录确认；扫描范围未切换，可返回后再点整理重试");
        }

        // 写回曲库（用目标目录的实际名称/大小），再切扫描根。都成功才返回。
        stage(p, "正在保存新曲库…", 96);
        HashMap<String, String> finalNames = new HashMap<String, String>();
        HashMap<String, Long> finalSizes = new HashMap<String, Long>();
        for (LibItem it : libFinal) {
            Entry e = finalById.get(it.id);
            if (e != null) {
                finalNames.put(it.id, e.name);
                if (e.size > 0) finalSizes.put(it.id, e.size);
            }
        }
        writeLibrary(c, finalNames, finalSizes, replacedTargetIds);
        setScanRoot(c, targetId, MUSIC_FOLDER_NAME);
        stage(p, "整理完成", 100);
        Diag.log(c, "cloud organize done total=" + res.total + " moved=" + res.moved + " already=" + res.already
                + " renamed=" + res.renamed + " replaced=" + res.replaced + " skipped=" + res.skipped);
        return res;
    }

    private static void stage(Progress p, String msg, int pct) {
        if (p != null) {
            try {
                p.onStage(msg, Math.max(0, Math.min(100, pct)));
            } catch (Throwable ignored) {
            }
        }
    }

    private static String shortError(Throwable t) {
        if (t == null) return "";
        String m = t.getMessage();
        if (m == null || m.length() == 0) m = t.getClass().getSimpleName();
        return m.length() > 120 ? m.substring(0, 120) : m;
    }

    /** 共用的小工具：md5（FavoritesSync 的 WebUploader 风格需要大写 hex）。 */
    public static String md5Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        return hex(md.digest(data)).toUpperCase(Locale.US);
    }
}
