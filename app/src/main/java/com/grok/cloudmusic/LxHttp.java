/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** LX 脚本运行时的 HTTP 工具：走安卓系统 HTTP 代理（与 PC 的默认系统代理思路一致），带重定向与 Range 探测。 */
final class LxHttp {
    static final String UA = "Mozilla/5.0 (Linux; Android 17; Pixel 7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36";

    static final class Resp {
        int code;
        final LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        byte[] body = new byte[0];
        String error = "";
        /** 仅 TCP/代理建连阶段失败（可安全判定为代理/链路不可达并重试幂等/直连）。 */
        boolean connectFailure;

        String header(String name) {
            if (name == null) return "";
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (name.equalsIgnoreCase(e.getKey())) {
                    return e.getValue() == null ? "" : e.getValue();
                }
            }
            return "";
        }
    }

    private LxHttp() {
    }

    /**
     * 9.19.16：代理熔断。系统代理或 App 内 lx_proxy 可能已失效（例如电脑上的 :7897 临时关闭、
     * 手机换了网络），旧逻辑会每条脚本都干等 12 秒连接超时，17 条脚本让搜索卡到 1~2 分钟。
     * 这里先做 700ms TCP 探活；失败/请求失败则短时间拉黑该代理并直接回退直连，后续请求不再重复等。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> PROXY_BAD_UNTIL =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long PROXY_RETRY_AFTER_MS = 30000L;

    private static String proxyKey(Proxy p) {
        if (p == null || p.address() == null) return "";
        if (p.address() instanceof InetSocketAddress) {
            InetSocketAddress a = (InetSocketAddress) p.address();
            return a.getHostString() + ":" + a.getPort();
        }
        return String.valueOf(p.address());
    }

    private static boolean proxyRecentlyBad(String key) {
        if (key == null || key.length() == 0) return false;
        Long until = PROXY_BAD_UNTIL.get(key);
        return until != null && System.currentTimeMillis() < until.longValue();
    }

    private static void markProxyBad(String key) {
        if (key != null && key.length() > 0) {
            PROXY_BAD_UNTIL.put(key, Long.valueOf(System.currentTimeMillis() + PROXY_RETRY_AFTER_MS));
        }
    }

    /** 700ms 内能建立到代理端口的 TCP 连接才算可用；本机 LAN 代理关闭时通常立即 refused。 */
    private static boolean proxyTcpAlive(Proxy p) {
        if (p == null) return true;
        if (!(p.address() instanceof InetSocketAddress)) return false;
        InetSocketAddress a = (InetSocketAddress) p.address();
        Socket s = new Socket();
        try {
            s.connect(new InetSocketAddress(a.getHostString(), a.getPort()), 700);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    /** 读取系统 http_proxy（settings put global http_proxy host:port）；也兼容 App 内临时 lx_proxy。 */
    static Proxy proxyFor(Context ctx) {
        if (ctx == null) return null;
        String value = null;
        try {
            value = Settings.Global.getString(ctx.getContentResolver(), "http_proxy");
        } catch (Throwable ignored) {
        }
        String globalValue = value == null ? "" : value.trim();
        if (globalValue.length() == 0 || "null".equalsIgnoreCase(globalValue) || ":0".equals(globalValue)) {
            try {
                SharedPreferences sp = ctx.getSharedPreferences(OnlineSearch.PREFS, Context.MODE_PRIVATE);
                value = sp.getString("lx_proxy", "");
            } catch (Throwable ignored) {
            }
        }
        if (value == null) return null;
        String s = value.trim();
        if (s.length() == 0 || "null".equalsIgnoreCase(s) || ":0".equals(s)) return null;
        try {
            if (s.contains("://")) s = s.substring(s.indexOf("://") + 3);
            int slash = s.indexOf('/');
            if (slash >= 0) s = s.substring(0, slash);
            int colon = s.lastIndexOf(':');
            String host;
            int port;
            if (colon > 0) {
                host = s.substring(0, colon);
                port = Integer.parseInt(s.substring(colon + 1));
            } else {
                host = s;
                port = 8080;
            }
            if (host.length() == 0 || port <= 0) return null;
            return new Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(host, port));
        } catch (Throwable ignored) {
            return null;
        }
    }

    static Resp request(Context ctx, String url, String method, Map<String, String> headers,
                        byte[] body, int timeoutMs) {
        return request(ctx, url, method, headers, body, timeoutMs, 24 * 1024 * 1024);
    }

    static Resp probe(Context ctx, String url, int timeoutMs) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Range", "bytes=0-1023");
        h.put("Accept", "*/*");
        return request(ctx, url, "GET", h, null, timeoutMs, 4096);
    }

    static Resp request(Context ctx, String url, String method, Map<String, String> headers,
                        byte[] body, int timeoutMs, int maxBytes) {
        Proxy proxy = proxyFor(ctx);
        String key = proxyKey(proxy);
        if (proxy != null) {
            if (proxyRecentlyBad(key)) {
                proxy = null;
            } else if (!proxyTcpAlive(proxy)) {
                markProxyBad(key);
                if (ctx != null) Diag.log(ctx, "lx proxy unreachable " + key + " -> direct");
                proxy = null;
            }
        }
        Resp first = requestOnce(ctx, url, method, headers, body, timeoutMs, maxBytes, proxy);
        if (proxy != null) {
            String m0 = method == null ? "GET" : method.toUpperCase(Locale.US);
            boolean idempotent = "GET".equals(m0) || "HEAD".equals(m0) || "OPTIONS".equals(m0);
            boolean hasError = first.error != null && first.error.length() > 0;
            // 只有可证明是代理/链路建连故障才拉黑代理；读超时或源站 5xx 可能已经执行了请求，
            // 非幂等 POST 绝不自动重放；GET/HEAD 才允许在错误时改走直连一次。
            boolean proxyFault = first.connectFailure || first.code == 407;
            boolean canRetryDirect = proxyFault || (idempotent && hasError);
            if (canRetryDirect) {
                if (proxyFault) markProxyBad(key);
                if (ctx != null) {
                    Diag.log(ctx, "lx proxy " + (proxyFault ? "connect-fault" : "idempotent-fail") + " " + key
                            + " code=" + first.code + (hasError ? " err=" + first.error : "")
                            + " -> retry direct");
                }
                return requestOnce(ctx, url, method, headers, body, timeoutMs, maxBytes, null);
            }
        }
        return first;
    }

    private static boolean isConnectFailure(Throwable t) {
        if (t == null) return false;
        if (t instanceof java.net.ConnectException || t instanceof java.net.NoRouteToHostException
                || t instanceof java.net.UnknownHostException) return true;
        if (t instanceof java.net.SocketTimeoutException) {
            String m = t.getMessage();
            m = m == null ? "" : m.toLowerCase(Locale.US);
            // 区分“连不上代理”与“已连上但源站读超时”：只认连接阶段消息。
            return m.contains("connect") && (m.contains("timed out") || m.contains("failed to connect"));
        }
        return false;
    }

    private static boolean sameOrigin(URL a, URL b) {
        if (a == null || b == null) return false;
        String p1 = a.getProtocol() == null ? "" : a.getProtocol().toLowerCase(Locale.US);
        String p2 = b.getProtocol() == null ? "" : b.getProtocol().toLowerCase(Locale.US);
        String h1 = a.getHost() == null ? "" : a.getHost().toLowerCase(Locale.US);
        String h2 = b.getHost() == null ? "" : b.getHost().toLowerCase(Locale.US);
        return p1.equals(p2) && h1.equals(h2) && effectivePort(a) == effectivePort(b);
    }

    private static int effectivePort(URL u) {
        if (u.getPort() > 0) return u.getPort();
        return "https".equalsIgnoreCase(u.getProtocol()) ? 443 : 80;
    }

    private static void stripSensitiveHeaders(Map<String, String> h) {
        if (h == null) return;
        java.util.Iterator<Map.Entry<String, String>> it = h.entrySet().iterator();
        while (it.hasNext()) {
            String k = it.next().getKey();
            String low = k == null ? "" : k.toLowerCase(Locale.US);
            if (low.equals("cookie") || low.equals("authorization") || low.equals("proxy-authorization")
                    || low.equals("cookie2")) {
                it.remove();
            }
        }
    }

    private static Resp requestOnce(Context ctx, String url, String method, Map<String, String> headers,
                                    byte[] body, int timeoutMs, int maxBytes, Proxy proxy) {
        Resp out = new Resp();
        String m = method == null || method.length() == 0 ? "GET" : method.toUpperCase(Locale.US);
        int timeout = Math.max(1000, Math.min(timeoutMs, 30000));
        String currentUrl = url;
        byte[] currentBody = body;
        Map<String, String> activeHeaders = headers == null ? null : new LinkedHashMap<>(headers);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(currentUrl);
                conn = (HttpURLConnection) (proxy == null ? u.openConnection() : u.openConnection(proxy));
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(Math.min(timeout, 12000));
                conn.setReadTimeout(timeout);
                conn.setRequestMethod(m);
                boolean hasUa = false;
                if (activeHeaders != null) {
                    for (Map.Entry<String, String> e : activeHeaders.entrySet()) {
                        String k = e.getKey();
                        if (k == null || k.length() == 0) continue;
                        String low = k.toLowerCase(Locale.US);
                        if (low.equals("host") || low.equals("content-length")) continue;
                        if (low.equals("user-agent")) hasUa = true;
                        conn.setRequestProperty(k, e.getValue() == null ? "" : e.getValue());
                    }
                }
                if (!hasUa) conn.setRequestProperty("User-Agent", UA);
                if (currentBody != null && !"GET".equals(m) && !"HEAD".equals(m)) {
                    conn.setDoOutput(true);
                    conn.setFixedLengthStreamingMode(currentBody.length);
                    OutputStream os = conn.getOutputStream();
                    try {
                        os.write(currentBody);
                        os.flush();
                    } finally {
                        os.close();
                    }
                }
                int code = conn.getResponseCode();
                String location = conn.getHeaderField("Location");
                if ((code == 301 || code == 302 || code == 303 || code == 307 || code == 308)
                        && location != null && location.length() > 0) {
                    String next = new URL(u, location).toString();
                    URL nextUrl = new URL(u, location);
                    // 跨源或 HTTPS→HTTP 降级时不转发任何认证/Cookie 头（即使 307/308 保留方法也不保留凭据）。
                    if (!sameOrigin(u, nextUrl)
                            || ("https".equalsIgnoreCase(u.getProtocol()) && !"https".equalsIgnoreCase(nextUrl.getProtocol()))) {
                        stripSensitiveHeaders(activeHeaders);
                    }
                    if (code == 303 || ((code == 301 || code == 302)
                            && !"GET".equals(m) && !"HEAD".equals(m))) {
                        m = "GET";
                        currentBody = null;
                        if (activeHeaders != null) {
                            java.util.Iterator<Map.Entry<String, String>> hit = activeHeaders.entrySet().iterator();
                            while (hit.hasNext()) {
                                String hk = hit.next().getKey();
                                if (hk != null && hk.equalsIgnoreCase("Content-Type")) hit.remove();
                            }
                        }
                    }
                    conn.disconnect();
                    currentUrl = next;
                    continue;
                }
                out.code = code;
                for (Map.Entry<String, java.util.List<String>> e : conn.getHeaderFields().entrySet()) {
                    if (e.getKey() == null || e.getValue() == null) continue;
                    StringBuilder sb = new StringBuilder();
                    for (String v : e.getValue()) {
                        if (sb.length() > 0) sb.append(", ");
                        sb.append(v);
                    }
                    out.headers.put(e.getKey().toLowerCase(Locale.US), sb.toString());
                }
                InputStream in = null;
                try {
                    in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
                    if (in != null) {
                        ByteArrayOutputStream bo = new ByteArrayOutputStream();
                        byte[] buf = new byte[16384];
                        int n;
                        int total = 0;
                        while ((n = in.read(buf)) > 0) {
                            if (total + n > maxBytes) {
                                bo.write(buf, 0, Math.max(0, maxBytes - total));
                                total = maxBytes;
                                break;
                            }
                            bo.write(buf, 0, n);
                            total += n;
                        }
                        out.body = bo.toByteArray();
                    }
                } finally {
                    if (in != null) {
                        try { in.close(); } catch (Throwable ignored) { }
                    }
                }
                return out;
            } catch (Throwable t) {
                out.error = t.getClass().getSimpleName()
                        + (t.getMessage() == null || t.getMessage().length() == 0 ? "" : ": " + t.getMessage());
                out.connectFailure = isConnectFailure(t);
                return out;
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Throwable ignored) { }
                }
            }
        }
        out.error = "重定向次数过多";
        return out;
    }

    static String bodyText(Resp r) {
        if (r == null || r.body == null) return "";
        return new String(r.body, StandardCharsets.UTF_8);
    }

    /** 处理 JS lx.request 传来的参数并返回给 JS 的 JSON（statusCode/headers/body 或 error）。 */
    static String processRequest(Context ctx, String requestJson) {
        try {
            JSONObject req = new JSONObject(requestJson == null ? "{}" : requestJson);
            String url = req.optString("url", "");
            String method = req.optString("method", "GET");
            int timeout = req.optInt("timeout", 15000);
            JSONObject hs = req.optJSONObject("headers");
            Map<String, String> headers = new LinkedHashMap<>();
            if (hs != null) {
                Iterator<String> it = hs.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    headers.put(k, hs.optString(k, ""));
                }
            }
            byte[] body = null;
            String bodyText = req.optString("body", "");
            if (bodyText.length() > 0) {
                if (req.optBoolean("bodyBase64", false)) {
                    body = android.util.Base64.decode(bodyText, android.util.Base64.DEFAULT);
                } else {
                    body = bodyText.getBytes(StandardCharsets.UTF_8);
                }
            }
            Resp r = request(ctx, url, method, headers, body, timeout);
            JSONObject out = new JSONObject();
            if (r.error != null && r.error.length() > 0) {
                out.put("error", r.error);
                return out.toString();
            }
            out.put("statusCode", r.code);
            JSONObject oh = new JSONObject();
            for (Map.Entry<String, String> e : r.headers.entrySet()) {
                oh.put(e.getKey(), e.getValue());
            }
            out.put("headers", oh);
            out.put("body", bodyText(r));
            return out.toString();
        } catch (Throwable t) {
            try {
                JSONObject out = new JSONObject();
                out.put("error", t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : ": " + t.getMessage()));
                return out.toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"request failed\"}";
            }
        }
    }
}
