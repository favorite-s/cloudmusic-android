/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 中国移动云盘（yun.139.com，原和彩云）最小客户端：只做登录态校验、列目录、取下载直链。
 *
 * 协议参考公开逆向实现 dao-awa/mopan-proxy 的 internal/mopan/client.go（Go，2026-06）：
 *  - Web 端登录后，业务接口用 Authorization: Basic base64("pc:手机号:token")；
 *  - 每个请求带 mcloud-sign = "yyyy-MM-dd HH:mm:ss,<16位随机hex>,<签名>"；
 *  - 签名 = MD5(hex(MD5(base64(sort(encodeURIComponent(body)))))+hex(MD5(ts+":"+rand))) 大写；
 *  - 主机 personal-kd-njs.yun.139.com/hcy，JSON POST。
 * 不在这里保存任何密码；Authorization 只存应用私有 SharedPreferences，不写日志。
 */
public final class McloudClient {
    private McloudClient() {
    }

    public static final String PREFS = "mcloud_auth";
    private static final String KEY_AUTH = "authorization";
    private static final String KEY_AUTH_ENC = "authorization_enc";
    private static final String KEY_ALIAS = "cloudmusic_mcloud_auth_v1";
    private static volatile String sAuthCache = "";
    private static final String BASE = "https://personal-kd-njs.yun.139.com/hcy";
    private static final String APP_VERSION = "7.17.4";
    private static final String CLIENT_ID = "10701";
    private static final String DEVICE_INFO = "||9|7.17.4|edge||6bcccd2a27658b8342c5ffe03e5d91be||windows 10||zh-CN|||";
    private static final String CLIENT_INFO_FULL = DEVICE_INFO + "ZWRnZQ==||";

    public static class Item {
        public String id = "";
        public String parentId = "";
        public String name = "";
        public boolean folder = false;
        public long size = 0L;
    }

    public static class ListPage {
        public final ArrayList<Item> items = new ArrayList<>();
        public String nextCursor = "";
    }

    public static class AuthExpiredException extends IOException {
        public AuthExpiredException(String msg) {
            super(msg);
        }
    }

    // ------------------------------------------------------------------
    // 授权存取
    // ------------------------------------------------------------------

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static String storedAuth(Context c) {
        if (c == null) return "";
        if (sAuthCache.length() > 0) return sAuthCache;
        SharedPreferences p = sp(c);
        String enc = p.getString(KEY_AUTH_ENC, "");
        if (enc != null && enc.length() > 0) {
            try {
                String plain = decryptAuth(c, enc);
                if (plain.length() > 0) {
                    sAuthCache = plain;
                    return plain;
                }
            } catch (Throwable t) {
                Diag.log(c, "mcloud auth decrypt fail " + t.getClass().getSimpleName());
                return "";
            }
        }
        // 一次性迁移旧版明文存储；迁移后立刻删除明文键。
        String legacy = p.getString(KEY_AUTH, "");
        legacy = legacy == null ? "" : legacy.trim();
        if (legacy.length() > 0) {
            try {
                storeAuth(c, legacy);
                return sAuthCache;
            } catch (Throwable t) {
                Diag.log(c, "mcloud auth legacy migrate fail " + t.getClass().getSimpleName());
                return "";
            }
        }
        return "";
    }

    public static void storeAuth(Context c, String authorization) {
        String v = authorization == null ? "" : authorization.trim();
        if (v.length() == 0) {
            clearAuth(c);
            return;
        }
        String enc;
        try {
            enc = encryptAuth(c, v);
        } catch (Throwable t) {
            Diag.log(c, "mcloud auth encrypt fail " + t.getClass().getSimpleName());
            return;
        }
        sp(c).edit().putString(KEY_AUTH_ENC, enc).remove(KEY_AUTH).apply();
        sAuthCache = v;
        try {
            sp(c).edit().putLong("savedAt", System.currentTimeMillis()).apply();
        } catch (Throwable ignored) {
        }
    }

    public static void clearAuth(Context c) {
        if (c == null) return;
        sAuthCache = "";
        sp(c).edit().remove(KEY_AUTH).remove(KEY_AUTH_ENC).remove("savedAt").commit();
        clearWebSession(c);
    }

    /**
     * 只清移动官方域网页登录态（Cookie + WebStorage），不清天翼 cloud.189.cn 的 Cookie。
     * 否则点退出登录后重新加载 Mcloud 登录页时，旧网页会话仍有效，轮询会立刻自动取回旧授权，
     * 看起来就像“退出登录没生效 / 又自动登录了”。
     */
    private static void clearWebSession(Context c) {
        try {
            android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
            String[] urls = new String[]{
                    "https://yun.139.com", "https://139.com", "https://personal-kd-njs.yun.139.com",
                    "https://passport.139.com", "https://login.139.com", "https://mcloud.139.com"
            };
            for (String url : urls) {
                String cookies = cm.getCookie(url);
                if (cookies == null || cookies.length() == 0) continue;
                String[] parts = cookies.split(";");
                for (String part : parts) {
                    int eq = part.indexOf('=');
                    if (eq <= 0) continue;
                    String name = part.substring(0, eq).trim();
                    if (name.length() == 0) continue;
                    cm.setCookie(url, name + "=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Secure");
                }
            }
            cm.flush();
        } catch (Throwable ignored) {
        }
        try {
            android.webkit.WebStorage ws = android.webkit.WebStorage.getInstance();
            ws.deleteOrigin("https://yun.139.com");
            ws.deleteOrigin("https://139.com");
        } catch (Throwable ignored) {
        }
    }

    public static boolean hasAuth(Context c) {
        return storedAuth(c).length() > 20;
    }

    private static javax.crypto.SecretKey authKey() throws Exception {
        java.security.KeyStore ks = java.security.KeyStore.getInstance("AndroidKeyStore");
        ks.load(null);
        if (ks.containsAlias(KEY_ALIAS)) {
            java.security.Key k = ks.getKey(KEY_ALIAS, null);
            if (k instanceof javax.crypto.SecretKey) return (javax.crypto.SecretKey) k;
        }
        javax.crypto.KeyGenerator kg = javax.crypto.KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build());
        return kg.generateKey();
    }

    private static String encryptAuth(Context c, String plain) throws Exception {
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, authKey());
        byte[] iv = cipher.getIV();
        byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        // Android Keystore GCM 默认 12 字节 IV；把 iv 长度一并放入封装格式，未来升级可兼容。
        ByteBuffer bb = ByteBuffer.allocate(1 + iv.length + ct.length);
        bb.put((byte) iv.length).put(iv).put(ct);
        return Base64.encodeToString(bb.array(), Base64.NO_WRAP);
    }

    private static String decryptAuth(Context c, String wrapped) throws Exception {
        byte[] all = Base64.decode(wrapped, Base64.NO_WRAP);
        if (all.length < 3) throw new IOException("bad cipher");
        ByteBuffer bb = ByteBuffer.wrap(all);
        int ivLen = bb.get() & 0xFF;
        if (ivLen <= 0 || ivLen >= all.length - 1) throw new IOException("bad iv");
        byte[] iv = new byte[ivLen];
        bb.get(iv);
        byte[] ct = new byte[bb.remaining()];
        bb.get(ct);
        javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, authKey(), new javax.crypto.spec.GCMParameterSpec(128, iv));
        return new String(cipher.doFinal(ct), StandardCharsets.UTF_8).trim();
    }

    /** 移动云盘只读曲库的“音乐”扩展名白名单：不包含 .mp4 等视频容器，避免把视频/录屏当歌曲。 */
    public static boolean isMusicName(String name) {
        if (name == null) return false;
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".wav")
                || lower.endsWith(".m4a") || lower.endsWith(".aac") || lower.endsWith(".ogg")
                || lower.endsWith(".wma") || lower.endsWith(".ape") || lower.endsWith(".opus")
                || lower.endsWith(".aiff") || lower.endsWith(".aif")
                || lower.endsWith(".dsf") || lower.endsWith(".dff");
    }

    /** 规范化从网页/手工拿到的 Authorization：允许只粘贴 base64 部分，自动补 Basic 前缀。 */
    public static String normalizeAuth(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 0) return "";
        if (s.regionMatches(true, 0, "Basic ", 0, 6)) {
            return "Basic " + s.substring(6).trim();
        }
        if (s.matches("[A-Za-z0-9+/=]+")) return "Basic " + s;
        return s;
    }

    /** 从 Basic base64("pc:手机号:token") 里取手机号（只用于界面展示脱敏账号）。 */
    public static String phoneFromAuth(String authorization) {
        try {
            String a = normalizeAuth(authorization);
            if (!a.regionMatches(true, 0, "Basic ", 0, 6)) return "";
            byte[] b = Base64.decode(a.substring(6).trim(), Base64.DEFAULT);
            String s = new String(b, StandardCharsets.UTF_8);
            String[] parts = s.split(":", 3);
            if (parts.length >= 2) return parts[1];
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static String maskPhone(String phone) {
        if (phone == null) return "";
        String p = phone.trim();
        if (p.length() >= 7) return p.substring(0, 3) + "****" + p.substring(p.length() - 4);
        return p.length() == 0 ? "" : "已登录";
    }

    // ------------------------------------------------------------------
    // 签名（与 mopan-proxy/AList 的 calSign 一致）
    // ------------------------------------------------------------------

    static String encodeUriComponent(String s) {
        try {
            String r = java.net.URLEncoder.encode(s == null ? "" : s, "UTF-8");
            r = r.replace("+", "%20")
                    .replace("%7E", "~")
                    .replace("%21", "!")
                    .replace("%27", "'")
                    .replace("%28", "(")
                    .replace("%29", ")")
                    .replace("%2A", "*");
            return r;
        } catch (Throwable t) {
            return s == null ? "" : s;
        }
    }

    private static String md5Hex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] d = md.digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    static String calSign(String body, String ts, String rand) {
        try {
            String enc = encodeUriComponent(body);
            char[] cs = enc.toCharArray();
            Arrays.sort(cs);
            String sorted = new String(cs);
            String b64 = Base64.encodeToString(sorted.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
            String h1 = md5Hex(b64);
            String h2 = md5Hex(ts + ":" + rand);
            return md5Hex(h1 + h2).toUpperCase(Locale.US);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String randomHex(int len) {
        byte[] b = new byte[(len + 1) / 2];
        new SecureRandom().nextBytes(b);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xFF));
        return sb.substring(0, len);
    }

    private static String nowStamp() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
        f.setTimeZone(TimeZone.getDefault());
        return f.format(new Date());
    }

    private static String decode(byte[] data) {
        if (data == null) return "";
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(data)).toString();
        } catch (CharacterCodingException e) {
            try {
                return new String(data, Charset.forName("GB18030"));
            } catch (Throwable ignored) {
                return new String(data, StandardCharsets.UTF_8);
            }
        }
    }

    // ------------------------------------------------------------------
    // 请求
    // ------------------------------------------------------------------

    private static JSONObject post(String authorization, String path, JSONObject data) throws Exception {
        String body = data == null ? "{}" : data.toString();
        String ts = nowStamp();
        String rand = randomHex(16);
        String sign = ts + "," + rand + "," + calSign(body, ts, rand);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(BASE + path).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            // 与浏览器抓包一致的 PC 网页版头
            conn.setRequestProperty("Accept", "application/json, text/plain, */*");
            conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
            conn.setRequestProperty("Authorization", authorization == null ? "" : authorization);
            conn.setRequestProperty("CMS-DEVICE", "default");
            conn.setRequestProperty("caller", "web");
            conn.setRequestProperty("mcloud-channel", "1000101");
            conn.setRequestProperty("mcloud-client", CLIENT_ID);
            conn.setRequestProperty("mcloud-route", "001");
            conn.setRequestProperty("mcloud-sign", sign);
            conn.setRequestProperty("mcloud-version", APP_VERSION);
            conn.setRequestProperty("x-yun-api-version", "v1");
            conn.setRequestProperty("x-yun-app-channel", "10000034");
            conn.setRequestProperty("x-yun-channel-source", "10000034");
            conn.setRequestProperty("x-yun-client-info", CLIENT_INFO_FULL);
            conn.setRequestProperty("x-yun-module-type", "100");
            conn.setRequestProperty("x-yun-svc-type", "1");
            conn.setRequestProperty("x-DeviceInfo", DEVICE_INFO);
            conn.setRequestProperty("x-huawei-channelSrc", "10000034");
            conn.setRequestProperty("x-inner-ntwk", "2");
            conn.setRequestProperty("x-m4c-caller", "PC");
            conn.setRequestProperty("x-m4c-src", "10002");
            conn.setRequestProperty("x-SvcType", "1");
            conn.setRequestProperty("Inner-Hcy-Router-Https", "1");
            conn.setRequestProperty("Origin", "https://yun.139.com");
            conn.setRequestProperty("Referer", "https://yun.139.com/");
            conn.setFixedLengthStreamingMode(bytes.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(bytes);
                os.flush();
            } finally {
                os.close();
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            if (in != null) {
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0 && bo.size() < 4 * 1024 * 1024) {
                        bo.write(buf, 0, n);
                    }
                } finally {
                    in.close();
                }
            }
            String text = decode(bo.toByteArray());
            JSONObject root = null;
            try {
                root = new JSONObject(text);
            } catch (Throwable ignored) {
            }
            if (code == 401 || code == 403) {
                throw new AuthExpiredException("移动云盘登录已失效，请重新登录（HTTP " + code + "）");
            }
            if (root == null) {
                throw new IOException("移动云盘接口返回异常（HTTP " + code + "）");
            }
            return root;
        } catch (IOException e) {
            throw e;
        } catch (Throwable t) {
            throw new IOException("移动云盘网络错误：" + t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : " " + t.getMessage()));
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void checkSuccess(JSONObject root) throws IOException {
        if (root == null) throw new IOException("移动云盘接口无响应");
        if (root.optBoolean("success", false)) return;
        String code = root.optString("code", "");
        String msg = root.optString("message", root.optString("msg", ""));
        // 无授权实测：HTTP 200 {"success":false,"code":"04000005","message":"验证失败"}
        if ("04000005".equals(code) || code.contains("04000005") || msg.contains("验证失败")
                || msg.contains("登录已失效") || msg.contains("未登录")) {
            throw new AuthExpiredException("移动云盘登录已失效，请重新登录" + (msg.length() > 0 ? "（" + msg + "）" : ""));
        }
        throw new IOException("移动云盘：" + (msg.length() > 0 ? msg : "接口失败") + (code.length() > 0 ? " [" + code + "]" : ""));
    }

    private static Item parseItem(JSONObject o) {
        if (o == null) return null;
        Item it = new Item();
        it.id = o.optString("fileId", o.optString("id", ""));
        it.parentId = o.optString("parentFileId", o.optString("parentId", ""));
        it.name = o.optString("name", o.optString("fileName", ""));
        String type = o.optString("type", "");
        String ft = o.optString("fileType", "");
        if (type.length() > 0) {
            it.folder = "folder".equalsIgnoreCase(type) || "dir".equalsIgnoreCase(type)
                    || "directory".equalsIgnoreCase(type);
        } else if (ft.length() > 0) {
            it.folder = "2".equals(ft) || "folder".equalsIgnoreCase(ft);
        }
        it.size = o.optLong("size", o.optLong("fileSize", 0L));
        if (it.id == null) it.id = "";
        if (it.name == null) it.name = "";
        return it.id.length() == 0 ? null : it;
    }

    /** 列出某个目录的一页（根目录用 "/"）。 */
    public static ListPage listFiles(String auth, String parentId, String pageCursor) throws Exception {
        JSONObject data = new JSONObject();
        data.put("parentFileId", parentId == null || parentId.length() == 0 ? "/" : parentId);
        JSONObject pi = new JSONObject();
        pi.put("pageSize", 100);
        pi.put("pageCursor", pageCursor == null ? "" : pageCursor);
        data.put("pageInfo", pi);
        data.put("orderBy", "updated_at");
        data.put("orderDirection", "DESC");
        data.put("imageThumbnailStyleList", new JSONArray(Arrays.asList("Small", "Middle", "Big", "Large")));
        JSONObject root = post(auth, "/file/list", data);
        checkSuccess(root);
        ListPage out = new ListPage();
        JSONObject d = root.optJSONObject("data");
        JSONArray arr = d == null ? null : d.optJSONArray("items");
        if (arr == null && d != null) {
            JSONObject ao = d.optJSONObject("fileListAO");
            if (ao != null) arr = ao.optJSONArray("fileList");
        }
        if (arr == null) arr = root.optJSONArray("items");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                Item it = parseItem(arr.optJSONObject(i));
                if (it != null) out.items.add(it);
            }
        }
        String next = "";
        if (d != null && !d.isNull("nextPageCursor")) next = d.optString("nextPageCursor", "");
        if ((next == null || next.length() == 0) && d != null && !d.isNull("nextCursor")) {
            next = d.optString("nextCursor", "");
        }
        out.nextCursor = next == null ? "" : next;
        return out;
    }

    /** 取单个文件的下载地址（公开 CDN，无需再带 Cookie）。 */
    public static String getDownloadUrl(String auth, String fileId) throws Exception {
        JSONObject data = new JSONObject();
        data.put("fileId", fileId == null ? "" : fileId);
        JSONObject root = post(auth, "/file/getDownloadUrl", data);
        checkSuccess(root);
        Object d = root.opt("data");
        if (d instanceof String) {
            String s = ((String) d).trim();
            if (s.startsWith("http://") || s.startsWith("https://")) return s;
        }
        if (d instanceof JSONObject) {
            JSONObject o = (JSONObject) d;
            for (String k : new String[]{"cdnUrl", "url", "downloadUrl", "downloadURL", "contentUrl", "fileUrl", "presignedUrl"}) {
                String s = o.optString(k, "");
                if (s == null) continue;
                s = s.trim();
                // Android org.json 对 JSON null 调 optString 可能得到字面量 "null"；真实响应 cdnUrl=null、url=有效签名地址。
                if (s.length() == 0 || "null".equalsIgnoreCase(s)) continue;
                if (s.startsWith("http://") || s.startsWith("https://")) return s;
            }
        }
        throw new IOException("移动云盘没有返回下载地址");
    }

    // ------------------------------------------------------------------
    // 小文件上传 / 删除（收藏名单 JSON 同步用；协议参考 mopan-proxy UploadFile/DeleteFiles）
    // ------------------------------------------------------------------

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(bytes);
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }

    /**
     * 上传小文件到移动云盘指定目录（收藏名单只有几十 KB，走单分片 create → PUT → complete）。
     * 成功返回 true；认证失效抛 AuthExpiredException，其它失败抛 IOException。
     */
    public static boolean uploadFile(String auth, String parentId, String name, byte[] bytes) throws Exception {
        if (bytes == null) throw new IOException("上传内容为空");
        if (bytes.length > 4 * 1024 * 1024) throw new IOException("名单文件过大");
        String hash = sha256Hex(bytes);
        JSONObject part = new JSONObject();
        part.put("partNumber", 1);
        part.put("partSize", bytes.length);
        part.put("contentHash", hash);
        JSONArray parts = new JSONArray();
        parts.put(part);
        JSONObject create = new JSONObject();
        create.put("parentFileId", parentId == null || parentId.length() == 0 ? "/" : parentId);
        create.put("name", name == null ? "" : name);
        create.put("type", "file");
        create.put("size", bytes.length);
        create.put("contentHash", hash);
        create.put("contentHashAlgorithm", "SHA256");
        create.put("contentType", "application/octet-stream");
        create.put("parallelUpload", false);
        create.put("fileRenameMode", "auto_rename");
        create.put("partInfos", parts);
        JSONObject root = post(auth, "/file/create", create);
        checkSuccess(root);
        JSONObject d = root.optJSONObject("data");
        if (d == null) throw new IOException("移动云盘创建上传任务无数据");
        if (d.optBoolean("exist", false) || d.optBoolean("rapidUpload", false)) return true;
        String fileId = d.optString("fileId", "");
        String uploadId = d.optString("uploadId", "");
        JSONArray backParts = d.optJSONArray("partInfos");
        if (backParts == null || backParts.length() == 0) throw new IOException("移动云盘未返回上传地址");
        for (int i = 0; i < backParts.length(); i++) {
            JSONObject pi = backParts.optJSONObject(i);
            if (pi == null) continue;
            String uploadUrl = pi.optString("uploadUrl", "");
            if (uploadUrl.length() == 0) continue;
            if (uploadId.length() == 0) {
                try {
                    int qi = uploadUrl.indexOf("uploadId=");
                    if (qi >= 0) {
                        String rest = uploadUrl.substring(qi + 9);
                        int amp = rest.indexOf('&');
                        uploadId = amp >= 0 ? rest.substring(0, amp) : rest;
                    }
                } catch (Throwable ignored) {
                }
            }
            putBytes(uploadUrl, bytes);
        }
        if (fileId.length() == 0 || uploadId.length() == 0) {
            throw new IOException("移动云盘上传任务缺少 fileId/uploadId");
        }
        JSONObject complete = new JSONObject();
        complete.put("contentHash", hash);
        complete.put("contentHashAlgorithm", "SHA256");
        complete.put("fileId", fileId);
        complete.put("uploadId", uploadId);
        JSONObject done = post(auth, "/file/complete", complete);
        checkSuccess(done);
        return true;
    }

    private static void putBytes(String uploadUrl, byte[] bytes) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL u = new URL(uploadUrl);
            conn = (HttpURLConnection) u.openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(60000);
            conn.setRequestMethod("PUT");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setFixedLengthStreamingMode(bytes.length);
            OutputStream os = conn.getOutputStream();
            try {
                os.write(bytes);
                os.flush();
            } finally {
                os.close();
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                try {
                    InputStream in = conn.getErrorStream();
                    if (in != null) in.close();
                } catch (Throwable ignored) {
                }
                throw new IOException("移动云盘分片上传 HTTP " + code);
            }
        } finally {
            if (conn != null) {
                try { conn.disconnect(); } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 删除移动云盘文件（仅用于清理本应用创建的旧收藏名单；失败抛异常）。 */
    public static void deleteFiles(String auth, java.util.List<String> fileIds) throws Exception {
        if (fileIds == null || fileIds.isEmpty()) return;
        JSONArray arr = new JSONArray();
        for (String id : fileIds) {
            if (id != null && id.length() > 0) arr.put(id);
        }
        if (arr.length() == 0) return;
        JSONObject data = new JSONObject();
        data.put("fileIds", arr);
        JSONObject root = post(auth, "/file/batchDelete", data);
        checkSuccess(root);
    }

    /** 列出一个目录的全部分页条目（最多 500 页防护）；失败抛异常。 */
    public static ArrayList<Item> listAllItems(String auth, String parentId) throws Exception {
        ArrayList<Item> out = new ArrayList<>();
        String cursor = "";
        java.util.HashSet<String> seen = new java.util.HashSet<>();
        for (int guard = 0; guard < 500; guard++) {
            ListPage pg = listFiles(auth, parentId == null || parentId.length() == 0 ? "/" : parentId, cursor);
            out.addAll(pg.items);
            String next = pg.nextCursor == null ? "" : pg.nextCursor;
            if (next.length() == 0 || !seen.add(next)) break;
            cursor = next;
        }
        return out;
    }

    /** 在 parentId 下按名字找文件夹；没有则创建。返回文件夹 id。 */
    public static String ensureFolder(String auth, String parentId, String name) throws Exception {
        String parent = parentId == null || parentId.length() == 0 ? "/" : parentId;
        for (int attempt = 0; attempt < 2; attempt++) {
            for (Item it : listAllItems(auth, parent)) {
                if (it != null && it.folder && name.equals(it.name) && it.id.length() > 0) return it.id;
            }
            if (attempt == 0) {
                JSONObject data = new JSONObject();
                data.put("parentFileId", parent);
                data.put("name", name);
                data.put("description", "");
                data.put("type", "folder");
                data.put("fileRenameMode", "force_rename");
                checkSuccess(post(auth, "/file/create", data));
            }
        }
        throw new IOException("移动云盘创建/定位目录失败：" + name);
    }

    public static void renameFile(String auth, String fileId, String newName) throws Exception {
        JSONObject data = new JSONObject();
        data.put("fileId", fileId);
        data.put("fileName", newName);
        checkSuccess(post(auth, "/file/update", data));
    }

    public static void moveFiles(String auth, java.util.List<String> fileIds, String toParentId) throws Exception {
        if (fileIds == null || fileIds.isEmpty()) return;
        JSONArray arr = new JSONArray();
        for (String id : fileIds) if (id != null && id.length() > 0) arr.put(id);
        if (arr.length() == 0) return;
        JSONObject data = new JSONObject();
        data.put("fileIds", arr);
        data.put("toParentFileId", toParentId);
        checkSuccess(post(auth, "/file/batchMove", data));
    }

    public interface ByteProgress {
        void onProgress(long done, long total);
    }

    /**
     * 从本地文件流式上传到移动云盘（单分片 create→PUT→complete），用于在线搜索上传；
     * 不在内存里缓存整首歌，支持秒传（exist/rapidUpload），成功返回新文件 id。
     */
    public static String uploadLargeFile(String auth, String parentId, String name, java.io.File file,
                                         ByteProgress progress) throws Exception {
        if (file == null || !file.isFile() || file.length() <= 0) throw new IOException("上传文件不存在或为空");
        long size = file.length();
        if (size > 1024L * 1024L * 1024L) throw new IOException("文件超过 1GB 上限");
        String hash;
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        InputStream digestIn = new java.io.FileInputStream(file);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = digestIn.read(buf)) > 0) md.update(buf, 0, n);
        } finally {
            try { digestIn.close(); } catch (Throwable ignored) { }
        }
        byte[] dg = md.digest();
        StringBuilder hs = new StringBuilder();
        for (byte b : dg) hs.append(String.format(Locale.US, "%02x", b & 0xFF));
        hash = hs.toString();
        JSONObject part = new JSONObject();
        part.put("partNumber", 1);
        part.put("partSize", size);
        part.put("contentHash", hash);
        JSONArray parts = new JSONArray();
        parts.put(part);
        JSONObject create = new JSONObject();
        create.put("parentFileId", parentId == null || parentId.length() == 0 ? "/" : parentId);
        create.put("name", name == null ? "" : name);
        create.put("type", "file");
        create.put("size", size);
        create.put("contentHash", hash);
        create.put("contentHashAlgorithm", "SHA256");
        create.put("contentType", "application/octet-stream");
        create.put("parallelUpload", false);
        create.put("fileRenameMode", "auto_rename");
        create.put("partInfos", parts);
        JSONObject root = post(auth, "/file/create", create);
        checkSuccess(root);
        JSONObject d = root.optJSONObject("data");
        if (d == null) throw new IOException("移动云盘创建上传任务无数据");
        String fileId = d.optString("fileId", "");
        if (d.optBoolean("exist", false) || d.optBoolean("rapidUpload", false)) return fileId;
        String uploadId = d.optString("uploadId", "");
        JSONArray backParts = d.optJSONArray("partInfos");
        if (backParts == null || backParts.length() == 0) throw new IOException("移动云盘未返回上传地址");
        for (int i = 0; i < backParts.length(); i++) {
            JSONObject pi = backParts.optJSONObject(i);
            if (pi == null) continue;
            String uploadUrl = pi.optString("uploadUrl", "");
            if (uploadUrl.length() == 0) continue;
            putFile(uploadUrl, file, progress);
        }
        if (fileId.length() == 0 || uploadId.length() == 0) throw new IOException("移动云盘上传任务缺少 fileId/uploadId");
        JSONObject complete = new JSONObject();
        complete.put("contentHash", hash);
        complete.put("contentHashAlgorithm", "SHA256");
        complete.put("fileId", fileId);
        complete.put("uploadId", uploadId);
        checkSuccess(post(auth, "/file/complete", complete));
        return fileId;
    }

    private static void putFile(String uploadUrl, java.io.File file, ByteProgress progress) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        OutputStream os = null;
        try {
            conn = (HttpURLConnection) new URL(uploadUrl).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(120000);
            conn.setRequestMethod("PUT");
            conn.setDoOutput(true);
            conn.setUseCaches(false);
            conn.setRequestProperty("Content-Type", "application/octet-stream");
            conn.setFixedLengthStreamingMode(file.length());
            in = new java.io.FileInputStream(file);
            os = conn.getOutputStream();
            byte[] buf = new byte[64 * 1024];
            long done = 0L, last = 0L, total = file.length();
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (progress != null && now - last >= 300L) {
                    last = now;
                    progress.onProgress(done, total);
                }
            }
            os.flush();
            os.close();
            os = null;
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) throw new IOException("移动云盘分片上传 HTTP " + code);
            if (progress != null) progress.onProgress(total, total);
        } finally {
            try { if (os != null) os.close(); } catch (Throwable ignored) { }
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            if (conn != null) { try { conn.disconnect(); } catch (Throwable ignored) { } }
        }
    }
}
