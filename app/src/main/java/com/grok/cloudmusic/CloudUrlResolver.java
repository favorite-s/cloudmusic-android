/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 天翼云盘取直链（同步版本，可在任意后台线程调用）。
 *
 * 走的接口和网页一致：
 *  - getFileInfo.action → downloadFile.action → 302 → cloudcube CDN；
 *  - 失败时再用网页下载按钮的 getFileDownloadUrl.action。
 * 302 链里如果带 limitrate 参数会先去掉；最终 CDN 地址自带只读的
 * x-obs-traffic-limit / X-Amz-Expires，无法靠改链接去掉——所以播放端还必须
 * 用并行 Range 连接（见 ParallelHttpDataSource），单连接只有约 50KB/s。
 */
public final class CloudUrlResolver {

    private static final String INFO_URL =
            "https://cloud.189.cn/api/portal/getFileInfo.action?fileId=";
    private static final String FAST_URL_API =
            "https://cloud.189.cn/api/open/file/getFileDownloadUrl.action?noCache=%d&fileId=%s&dt=1";
    private static final String UA = PlayerService.DESKTOP_UA;

    private CloudUrlResolver() {
    }

    /** 9.19.16：天翼云盘里文件已被删除/移走（接口明确说找不到），不是网络抖动，不该反复重试。 */
    public static class FileGoneException extends java.io.IOException {
        public FileGoneException(String msg) {
            super(msg);
        }
    }

    public static final String FILE_GONE_MARK = "FILE_GONE:";

    public static boolean isFileGone(Throwable t) {
        return t instanceof FileGoneException;
    }

    private static boolean isMissingErrorText(String text) {
        if (text == null) return false;
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("invalidsessionkey") || low.contains("session")) return false;
        return low.contains("filenotfound") || low.contains("file_not_found")
                || low.contains("filenotexist") || low.contains("file_not_exist")
                || low.contains("file_no_exist") || low.contains("notexist")
                || low.contains("invalidfileid") || low.contains("filenotexist")
                || low.contains("nofile") || low.contains("filemissing")
                || low.contains("文件不存在") || low.contains("文件已被删除")
                || low.contains("文件已删除") || low.contains("已被删除") || low.contains("文件不存在或已删除");
    }

    private static String shortErrorCode(String body) {
        if (body == null) return "";
        try {
            JSONObject o = new JSONObject(body);
            String code = o.optString("errorCode", o.optString("code", o.optString("resCode", o.optString("res_code", ""))));
            if (code.length() > 0) return " [" + code + "]";
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static String resolve(Context context, String songId) throws Exception {
        if (songId == null || songId.length() == 0) {
            throw new IllegalArgumentException("no song");
        }
        Context app = context.getApplicationContext();
        String cookies = getCookies();
        String err = null;
        String finalUrl = null;
        String src = "";
        int goneHints = 0;
        String goneDetail = "";
        boolean anyUrlObtained = false;

        // 路径 1：老接口 getFileInfo
        try {
            String body = httpGetText(INFO_URL + songId, cookies, UA);
            String downloadUrl = extractDownloadUrl(body);
            src = "info";
            if (downloadUrl != null && downloadUrl.length() > 0) {
                anyUrlObtained = true;
                if (downloadUrl.startsWith("//")) {
                    downloadUrl = "https:" + downloadUrl;
                }
                Diag.log(app, "native raw id=" + songId + " src=info host=" + hostOf(downloadUrl)
                        + " limitrate=" + queryValue(downloadUrl, "limitrate")
                        + " limit=" + queryValue(downloadUrl, "x-obs-traffic-limit"));
                downloadUrl = stripLimitRate(downloadUrl);
                finalUrl = downloadUrl.contains("downloadFile.action")
                        ? resolveRedirectNative(app, downloadUrl, cookies, UA)
                        : downloadUrl;
                if (finalUrl == null) {
                    err = "no redirect";
                }
            } else {
                err = "no downloadUrl";
                if (isMissingErrorText(body)) {
                    goneHints++;
                    goneDetail = shortErrorCode(body);
                }
            }
        } catch (Throwable t) {
            err = t.getClass().getSimpleName() + " " + t.getMessage();
            if (isFileGone(t)) {
                goneHints++;
                goneDetail = t.getMessage() == null ? "" : t.getMessage();
            }
        }

        // 路径 2：网页“下载”按钮接口，仅在路径 1 失败时兜底
        if (finalUrl == null) {
            try {
                String fastBody = httpGetText(String.format(Locale.US, FAST_URL_API,
                        System.currentTimeMillis(), songId), cookies, UA);
                String fast = extractFileDownloadUrl(fastBody);
                if (fast != null && fast.length() > 0) {
                    anyUrlObtained = true;
                    if (fast.startsWith("//")) {
                        fast = "https:" + fast;
                    }
                    Diag.log(app, "native raw id=" + songId + " src=fast host=" + hostOf(fast)
                            + " limitrate=" + queryValue(fast, "limitrate")
                            + " limit=" + queryValue(fast, "x-obs-traffic-limit"));
                    fast = stripLimitRate(fast);
                    String fastFinal = fast.contains("downloadFile.action")
                            ? resolveRedirectNative(app, fast, cookies, UA)
                            : fast;
                    if (fastFinal != null) {
                        finalUrl = fastFinal;
                        src = "fast";
                    } else if (err == null) {
                        err = "no redirect";
                    }
                } else if (err == null) {
                    err = "no downloadUrl";
                }
                if ((fast == null || fast.length() == 0) && isMissingErrorText(fastBody)) {
                    goneHints++;
                    if (goneDetail.length() == 0) goneDetail = shortErrorCode(fastBody);
                }
            } catch (Throwable t) {
                if (err == null) {
                    err = t.getClass().getSimpleName() + " " + t.getMessage();
                }
                if (isFileGone(t)) {
                    goneHints++;
                    if (goneDetail.length() == 0) goneDetail = t.getMessage() == null ? "" : t.getMessage();
                }
            }
        }

        if (finalUrl == null) {
            // 只要任一接口曾返回过真实下载地址（哪怕后续重定向失败/超时），就不能判定文件已被删除；
            // 仅当两路最终都没有任何 URL 且至少一路明确 FileNotFound 时才归为 FileGone。
            if (goneHints > 0 && !anyUrlObtained) {
                throw new FileGoneException("云盘里已找不到该文件" + (goneDetail.length() == 0 ? "" : "（" + goneDetail + "）"));
            }
            throw new java.io.IOException(err == null ? "no url" : err);
        }
        Diag.log(app, "native url src=" + src + " host=" + hostOf(finalUrl)
                + " limit=" + queryValue(finalUrl, "x-obs-traffic-limit")
                + " expires=" + queryValue(finalUrl, "X-Amz-Expires")
                + " date=" + queryValue(finalUrl, "X-Amz-Date"));
        return finalUrl;
    }

    private static String getCookies() {
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                return CookieManager.getInstance().getCookie("https://cloud.189.cn");
            }
            final String[] holder = new String[1];
            final CountDownLatch latch = new CountDownLatch(1);
            new Handler(Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        holder[0] = CookieManager.getInstance().getCookie("https://cloud.189.cn");
                    } catch (Throwable ignored) {
                    }
                    latch.countDown();
                }
            });
            latch.await(3, TimeUnit.SECONDS);
            return holder[0];
        } catch (Throwable t) {
            return null;
        }
    }

    private static String httpGetText(String url, String cookies, String ua) throws Exception {
        String current = url;
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            InputStream in = null;
            try {
                conn = (HttpURLConnection) new URL(current).openConnection();
                // 不自动跟随重定向：默认实现会把 Cookie 头原样带到新主机（可能是登录页/第三方）。
                // 手动逐跳，只有仍是 https 的 *.cloud.189.cn 才带 Cookie。
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", ua);
                conn.setRequestProperty("Accept", "application/json;charset=UTF-8");
                conn.setRequestProperty("Referer", "https://cloud.189.cn/");
                if (cookies != null && cookies.length() > 0 && isCloudApiUrl(current)) {
                    conn.setRequestProperty("Cookie", cookies);
                }
                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    String location = conn.getHeaderField("Location");
                    String next = null;
                    if (location != null && location.length() > 0) {
                        try {
                            next = new URL(new URL(current), location).toString();
                        } catch (Exception ignored) {
                        }
                    }
                    if (next == null || !isCloudApiUrl(next)) {
                        throw new IllegalStateException("redirect blocked host=" + hostOf(next));
                    }
                    current = next;
                    continue;
                }
                if (code != 200) {
                    in = conn.getErrorStream();
                    String errBody = "";
                    if (in != null) {
                        ByteArrayOutputStream eb = new ByteArrayOutputStream();
                        byte[] ebuf = new byte[4096];
                        int en;
                        while (eb.size() < 64 * 1024 && (en = in.read(ebuf)) > 0) {
                            eb.write(ebuf, 0, en);
                        }
                        errBody = new String(eb.toByteArray(), StandardCharsets.UTF_8);
                    }
                    if (isMissingErrorText(errBody)) {
                        throw new FileGoneException("云盘文件不存在或已删除（HTTP " + code + shortErrorCode(errBody) + "）");
                    }
                    throw new IllegalStateException("http " + code + shortErrorCode(errBody));
                }
                in = conn.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    if (out.size() > 512 * 1024) {
                        break;
                    }
                }
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (Exception ignored) {
                }
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        throw new IllegalStateException("too many redirects");
    }

    private static String resolveRedirectNative(Context app, String url, String cookies, String ua)
            throws Exception {
        String current = stripLimitRate(url);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(current).openConnection();
                // Java 默认不跟 https→http 的 302，而云盘下载会跳到 http://cloudcube…，必须手动跟
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", ua);
                conn.setRequestProperty("Referer", "https://cloud.189.cn/");
                if (cookies != null && cookies.length() > 0 && isCloudApiUrl(current)) {
                    conn.setRequestProperty("Cookie", cookies);
                }
                int code = conn.getResponseCode();
                String location = conn.getHeaderField("Location");
                String next = null;
                if (location != null && location.length() > 0) {
                    try {
                        next = new URL(new URL(current), location).toString();
                    } catch (Exception ignored) {
                    }
                }
                String rawLimit = queryValue(next, "limitrate");
                if (next != null) {
                    next = stripLimitRate(next);
                }
                Diag.log(app, "native http code=" + code + " from=" + hostOf(current)
                        + " to=" + (next == null ? "null" : hostOf(next))
                        + " limitrate=" + rawLimit);
                if (code >= 300 && code < 400 && next != null && !next.equals(current)) {
                    current = next;
                    if (!current.contains("downloadFile.action")) {
                        return current;
                    }
                    continue;
                }
                return null;
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    private static String extractDownloadUrl(String body) {
        if (body == null || body.length() == 0) {
            return null;
        }
        return extractField(body, "downloadUrl");
    }

    private static String extractFileDownloadUrl(String body) {
        if (body == null || body.length() == 0) {
            return null;
        }
        return extractField(body, "fileDownloadUrl");
    }

    private static String extractField(String body, String field) {
        try {
            JSONObject root = new JSONObject(body);
            String direct = root.optString(field, "");
            if (direct.length() > 0) {
                return direct;
            }
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                Object value = root.opt(keys.next());
                if (value instanceof JSONObject) {
                    String nested = ((JSONObject) value).optString(field, "");
                    if (nested.length() > 0) {
                        return nested;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        int key = body.indexOf("\"" + field + "\"");
        if (key < 0) {
            return null;
        }
        int colon = body.indexOf(':', key);
        int quote = body.indexOf('"', colon + 1);
        int end = quote < 0 ? -1 : body.indexOf('"', quote + 1);
        if (quote >= 0 && end > quote) {
            return body.substring(quote + 1, end);
        }
        return null;
    }

    private static String hostOf(String url) {
        if (url == null) {
            return "null";
        }
        try {
            int start;
            if (url.contains("://")) {
                start = url.indexOf("://") + 3;
            } else if (url.startsWith("//")) {
                start = 2;
            } else {
                start = 0;
            }
            int slash = url.indexOf('/', start);
            String host = slash > 0 ? url.substring(start, slash) : url.substring(Math.min(start, url.length()));
            int q = host.indexOf('?');
            if (q >= 0) {
                host = host.substring(0, q);
            }
            return host;
        } catch (Exception e) {
            return "?";
        }
    }

    private static String queryValue(String url, String key) {
        if (url == null) {
            return "-";
        }
        String k = key + "=";
        int i = url.indexOf(k);
        if (i < 0) {
            return "-";
        }
        int end = url.indexOf('&', i + k.length());
        return url.substring(i + k.length(), end < 0 ? url.length() : end);
    }

    /** 只允许把云盘网页 Cookie 发给 cloud.189.cn 的 HTTPS 接口，绝不发给 CDN/任意外部主机。 */
    private static boolean isCloudApiUrl(String url) {
        if (url == null) {
            return false;
        }
        try {
            java.net.URL u = new java.net.URL(url);
            if (!"https".equalsIgnoreCase(u.getProtocol())) {
                return false;
            }
            String host = u.getHost() == null ? "" : u.getHost().toLowerCase(java.util.Locale.ROOT);
            return "cloud.189.cn".equals(host) || host.endsWith(".cloud.189.cn");
        } catch (Exception e) {
            return false;
        }
    }

    private static String stripLimitRate(String url) {
        if (url == null) {
            return null;
        }
        String out = url.replaceAll("(?i)&limitrate=[^&]*", "");
        out = out.replaceAll("(?i)\\?limitrate=[^&]*&", "?");
        out = out.replaceAll("(?i)\\?limitrate=[^&]*$", "");
        return out;
    }
}
