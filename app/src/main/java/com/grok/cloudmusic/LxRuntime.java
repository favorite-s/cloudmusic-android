/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.PublicKey;

/**
 * LX Music 自定义音源（.js）运行时。
 *
 * PC 基准：globalThis.lx 注入 EVENT_NAMES/version/env/currentScriptInfo/on/send/request/utils；
 * utils 至少 buffer.from/bufToString、crypto.md5/randomBytes/aesEncrypt/rsaEncrypt、zlib。
 * Android 用隐藏 WebView 当 JS 引擎（隔离 window/document，脚本各自作用域 + 独立 lx 实例），
 * 网络/加解密通过 JS bridge 走原生，从而可读 Android 系统 HTTP 代理并避开 CORS。
 */
public final class LxRuntime {
    private LxRuntime() {
    }

    static final String PLATFORM_NAMES[] = {"wy", "tx", "kw", "kg", "mg", "qs"};
    private static final int MAX_SEARCH_RESULTS = 24;
    private static final int MAX_RESOLVE_SCRIPTS = 8;
    private static final long SCRIPT_INIT_TIMEOUT_MS = 25000L;
    private static final long SEARCH_TIMEOUT_MS = 28000L;
    private static final long RESOLVE_TIMEOUT_MS = 8000L;
    private static final long RESOLVE_PHASE_DEADLINE_MS = 18000L;
    private static final long MAX_SCRIPT_BYTES = 4L * 1024L * 1024L;

    private static final Object STATE_LOCK = new Object();
    private static WebView web;
    /** 设置页被系统单独恢复、MainActivity 不在栈中时的兜底运行时；仍须在主线程创建。 */
    private static WebView fallbackWeb;
    private static Context appContext;
    private static volatile boolean pageReady;
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final ConcurrentHashMap<String, CompletableFuture<JSONObject>> INIT_WAITERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompletableFuture<String>> CALL_WAITERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompletableFuture<Loaded>> CACHE =
            new ConcurrentHashMap<>();
    private static final ExecutorService LOAD_POOL = Executors.newFixedThreadPool(6);
    private static final ExecutorService HTTP_POOL = Executors.newFixedThreadPool(4);
    private static final ExecutorService SEARCH_POOL = Executors.newCachedThreadPool();
    private static final Object ADAPTIVE_LOCK = new Object();
    private static final String ADAPTIVE_PREF = "lx_adaptive";
    private static final int MAX_SEARCH_SOURCES = 6;
    private static final long SEARCH_PHASE_DEADLINE_MS = 9500L;

    /** 一个已启动的 LX 脚本。scriptKey 是 JS 侧 scripts Map 的键。 */
    static final class Loaded {
        String sourceId = "";
        String scriptKey = "";
        String name = "";
        JSONObject meta = new JSONObject();
        JSONObject sources = new JSONObject();
    }

    static final class Batch {
        final ArrayList<Loaded> loaded = new ArrayList<>();
        final ArrayList<OnlineSearch.Source> sources = new ArrayList<>();
        final ArrayList<String> errors = new ArrayList<>();
    }

    // ------------------------------------------------------------------
    // WebView 生命周期 / JS bridge
    // ------------------------------------------------------------------

    static void attach(WebView w) {
        if (w == null) return;
        WebView staleFallback = null;
        synchronized (STATE_LOCK) {
            if (web != null && web != w) {
                // 页面/Activity 换代：旧脚本句柄、等待队列不能跨 WebView 复用。
                CACHE.clear();
                failPending(new IOException("LX 运行时已重建，请重试"));
                if (fallbackWeb != null && fallbackWeb == web) staleFallback = fallbackWeb;
                fallbackWeb = null;
            }
            web = w;
            appContext = w.getContext() == null ? null : w.getContext().getApplicationContext();
            pageReady = false;
        }
        if (staleFallback != null) {
            try {
                staleFallback.removeJavascriptInterface("AndroidLx");
                staleFallback.loadUrl("about:blank");
                staleFallback.destroy();
            } catch (Throwable ignored) {
            }
        }
        try {
            WebSettings st = w.getSettings();
            st.setJavaScriptEnabled(true);
            st.setDomStorageEnabled(true);
            st.setBlockNetworkImage(true);
            st.setMediaPlaybackRequiresUserGesture(true);
        } catch (Throwable ignored) {
        }
        w.addJavascriptInterface(new Bridge(), "AndroidLx");
        w.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (url != null && url.contains("lx_runtime.html")) {
                    pageReady = true;
                    Diag.log(view.getContext(), "lx runtime page ready");
                }
            }
        });
        w.loadUrl("file:///android_asset/lx_runtime.html");
        Diag.log(w.getContext(), "lx runtime load start");
    }

    /**
     * 10.2.4：设置页可能被系统直接恢复（或从通知/最近任务重开），此时 MainActivity 未创建，
     * 仅依赖它 attach 的 WebView 会为 null，连接测试就报“LX 运行时未初始化”。
     * 任一 LX 入口发现未挂载时，在主线程创建进程级隐藏 WebView 兜底，不要求用户重开 App。
     */
    private static void ensureAttached(Context ctx) throws IOException {
        if (web != null) return;
        if (ctx == null) throw new IOException("LX 运行时未初始化");
        final Context app = ctx.getApplicationContext() == null ? ctx : ctx.getApplicationContext();
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
            try {
                attachFallback(app);
            } catch (Throwable t) {
                throw new IOException("LX 运行时初始化失败：" + t.getClass().getSimpleName());
            }
            return;
        }
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final Throwable[] error = new Throwable[1];
        new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
            try {
                attachFallback(app);
            } catch (Throwable t) {
                error[0] = t;
            } finally {
                latch.countDown();
            }
        });
        try {
            if (!latch.await(8, TimeUnit.SECONDS)) throw new IOException("LX 运行时初始化超时");
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IOException("LX 运行时初始化被中断");
        }
        if (error[0] != null) {
            throw new IOException("LX 运行时初始化失败：" + error[0].getClass().getSimpleName());
        }
    }

    private static void attachFallback(Context app) {
        if (web != null) return;
        WebView w = new WebView(app);
        fallbackWeb = w;
        attach(w);
    }

    static void detach(WebView w) {
        synchronized (STATE_LOCK) {
            if (web == w) {
                web = null;
                pageReady = false;
                CACHE.clear();
                failPending(new IOException("LX 运行时已关闭，请重试"));
            }
        }
    }

    private static void failPending(IOException error) {
        for (CompletableFuture<JSONObject> f : INIT_WAITERS.values()) {
            try { f.completeExceptionally(error); } catch (Throwable ignored) {}
        }
        INIT_WAITERS.clear();
        for (CompletableFuture<String> f : CALL_WAITERS.values()) {
            try { f.completeExceptionally(error); } catch (Throwable ignored) {}
        }
        CALL_WAITERS.clear();
    }

    static void wake() {
        final WebView w = web;
        if (w == null) return;
        try {
            w.post(() -> {
                try {
                    w.resumeTimers();
                    w.onResume();
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void waitPageReady(long timeoutMs) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (web != null && pageReady) return;
            try {
                Thread.sleep(30L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        if (web == null) throw new IOException("LX 运行时未初始化，请重新打开 App");
        throw new IOException("LX 运行时页面未就绪");
    }

    private static void postJs(String js) throws IOException {
        final WebView w = web;
        if (w == null) throw new IOException("LX 运行时未初始化");
        w.post(() -> {
            try {
                w.evaluateJavascript(js, null);
            } catch (Throwable ignored) {
            }
        });
    }

    private static String evalSync(String js, long timeoutMs) throws IOException {
        final WebView w = web;
        if (w == null) throw new IOException("LX 运行时未初始化");
        final CompletableFuture<String> f = new CompletableFuture<>();
        w.post(() -> {
            try {
                w.evaluateJavascript(js, new ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        f.complete(value);
                    }
                });
            } catch (Throwable t) {
                f.completeExceptionally(t);
            }
        });
        try {
            String raw = f.get(timeoutMs, TimeUnit.MILLISECONDS);
            if (raw == null) return "";
            try {
                Object v = new JSONTokener(raw).nextValue();
                return v == null ? "" : String.valueOf(v);
            } catch (Throwable ignored) {
                return raw;
            }
        } catch (TimeoutException te) {
            throw new IOException("LX 运行时响应超时");
        } catch (Throwable t) {
            throw new IOException("LX 运行时错误：" + safeError(t));
        }
    }

    private static String q(String s) {
        return JSONObject.quote(s == null ? "" : s);
    }

    private static final class Bridge {
        @JavascriptInterface
        public void scriptEvent(String scriptKey, String type, String data) {
            CompletableFuture<JSONObject> f = INIT_WAITERS.get(scriptKey);
            if (f == null) return;
            if ("inited".equals(type)) {
                try {
                    JSONObject obj = new JSONObject(data == null ? "{}" : data);
                    f.complete(obj);
                } catch (Throwable t) {
                    f.completeExceptionally(new IOException("LX 脚本 inited 数据无效"));
                }
            } else {
                try {
                    Object v = new JSONTokener(data == null ? "\"\"" : data).nextValue();
                    String msg = v == null ? "脚本初始化失败" : String.valueOf(v);
                    f.completeExceptionally(new IOException(msg));
                } catch (Throwable t) {
                    f.completeExceptionally(new IOException(data == null ? "脚本初始化失败" : data));
                }
            }
        }

        @JavascriptInterface
        public void callDone(String callId, String json) {
            CompletableFuture<String> f = CALL_WAITERS.get(callId);
            if (f != null) f.complete(json == null ? "{}" : json);
        }

        @JavascriptInterface
        public void http(final String reqId, final String requestJson) {
            final Context ctx = appContext;
            HTTP_POOL.execute(() -> {
                String result;
                try {
                    result = LxHttp.processRequest(ctx, requestJson);
                } catch (Throwable t) {
                    result = "{\"error\":" + q(safeError(t)) + "}";
                }
                final String finalResult = result;
                final WebView w = web;
                if (w != null) {
                    w.post(() -> {
                        try {
                            w.evaluateJavascript("window.__lxRuntime&&window.__lxRuntime._httpDone("
                                    + q(reqId) + "," + q(finalResult) + ");", null);
                        } catch (Throwable ignored) {
                        }
                    });
                }
            });
        }

        @JavascriptInterface
        public String md5(String s) {
            try {
                MessageDigest md = MessageDigest.getInstance("MD5");
                byte[] d = md.digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
                return bytesToHex(d);
            } catch (Throwable t) {
                return "";
            }
        }

        @JavascriptInterface
        public String randomBytes(int n) {
            int size = Math.max(0, Math.min(n, 1024));
            byte[] b = new byte[size];
            new SecureRandom().nextBytes(b);
            return Base64.encodeToString(b, Base64.NO_WRAP);
        }

        @JavascriptInterface
        public String aesEncrypt(String dataB64, String mode, String keyB64, String ivB64) {
            try {
                byte[] data = Base64.decode(dataB64 == null ? "" : dataB64, Base64.DEFAULT);
                byte[] key = Base64.decode(keyB64 == null ? "" : keyB64, Base64.DEFAULT);
                byte[] iv = ivB64 == null || ivB64.length() == 0 ? null : Base64.decode(ivB64, Base64.DEFAULT);
                String m = (mode == null ? "aes-128-cbc" : mode).toLowerCase(Locale.US);
                boolean noPad = m.contains("nopadding") || m.contains("no-padding");
                String alg = "AES/" + (m.contains("ecb") ? "ECB" : "CBC") + "/"
                        + (noPad ? "NoPadding" : "PKCS5Padding");
                Cipher c = Cipher.getInstance(alg);
                SecretKeySpec ks = new SecretKeySpec(key, "AES");
                if (alg.contains("/CBC/")) {
                    if (iv == null) iv = new byte[16];
                    c.init(Cipher.ENCRYPT_MODE, ks, new IvParameterSpec(iv));
                } else {
                    c.init(Cipher.ENCRYPT_MODE, ks);
                }
                return Base64.encodeToString(c.doFinal(data), Base64.NO_WRAP);
            } catch (Throwable t) {
                return "";
            }
        }

        @JavascriptInterface
        public String rsaEncrypt(String dataB64, String keyPem, String padding) {
            try {
                byte[] data = Base64.decode(dataB64 == null ? "" : dataB64, Base64.DEFAULT);
                String pem = keyPem == null ? "" : keyPem;
                pem = pem.replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "").replaceAll("\\s+", "");
                byte[] der = Base64.decode(pem, Base64.DEFAULT);
                PublicKey pub = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
                String pad = padding == null ? "" : padding;
                String alg = (pad.contains("pkcs1") || pad.contains("PKCS1"))
                        ? "RSA/ECB/PKCS1Padding" : "RSA/ECB/OAEPWithSHA-1AndMGF1Padding";
                Cipher c = Cipher.getInstance(alg);
                c.init(Cipher.ENCRYPT_MODE, pub);
                return Base64.encodeToString(c.doFinal(data), Base64.NO_WRAP);
            } catch (Throwable t) {
                return "";
            }
        }

        @JavascriptInterface
        public String zlib(String op, String dataB64) {
            try {
                byte[] data = Base64.decode(dataB64 == null ? "" : dataB64, Base64.DEFAULT);
                if ("inflate".equals(op)) {
                    java.util.zip.Inflater inf = new java.util.zip.Inflater();
                    inf.setInput(data);
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    while (!inf.finished()) {
                        int n = inf.inflate(buf);
                        if (n > 0) out.write(buf, 0, n);
                        else if (inf.needsInput() || inf.needsDictionary()) break;
                    }
                    inf.end();
                    return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                }
                java.util.zip.Deflater def = new java.util.zip.Deflater();
                def.setInput(data);
                def.finish();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                while (!def.finished()) {
                    int n = def.deflate(buf);
                    if (n > 0) out.write(buf, 0, n);
                }
                def.end();
                return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
            } catch (Throwable t) {
                return "";
            }
        }
    }

    // ------------------------------------------------------------------
    // 加载脚本 / 元数据 / 缓存
    // ------------------------------------------------------------------

    private static String safeError(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        if (m == null) m = t.getClass().getSimpleName();
        if (m.length() > 180) m = m.substring(0, 180) + "…";
        return m;
    }

    private static String safeError(Object v) {
        if (v == null) return "未知错误";
        if (v instanceof Throwable) return safeError((Throwable) v);
        String s = String.valueOf(v);
        if (s.length() > 180) s = s.substring(0, 180) + "…";
        return s;
    }

    private static String scriptKey(OnlineSearch.Source s) {
        return "lx_" + Integer.toHexString((s.id + "\n" + s.baseUrl).hashCode());
    }

    private static JSONObject parseMeta(String scriptText, String fallbackName) {
        JSONObject info = new JSONObject();
        try {
            info.put("name", fallbackName == null ? "LX 音源" : fallbackName);
            info.put("description", "");
            info.put("version", "");
            info.put("author", "");
            info.put("homepage", "");
            String head = scriptText == null ? "" : scriptText.substring(0, Math.min(2500, scriptText.length()));
            int a = head.indexOf("/*");
            int b = a < 0 ? -1 : head.indexOf("*/", a + 2);
            if (a >= 0 && b > a) {
                String block = head.substring(a + 2, b);
                for (String key : new String[]{"name", "description", "version", "author", "homepage"}) {
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("@\\s*" + key + "\\s+([^\\r\\n]+)").matcher(block);
                    if (m.find()) {
                        String val = m.group(1).trim();
                        if (val.length() > 0) info.put(key, val);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return info;
    }

    private static String fetchScript(OnlineSearch.Source s) throws Exception {
        // 9.19.15：设置页直接粘贴/导入的本地脚本文本（lxtext://local/…），不联网下载。
        if (LxScriptStore.isLocalRef(s.baseUrl)) {
            if (appContext == null) throw new IOException("LX 运行时未初始化");
            String local = LxScriptStore.read(appContext, s.baseUrl);
            if (local == null || local.trim().length() == 0) throw new IOException("LX 脚本为空");
            return local;
        }
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/javascript,text/javascript,*/*");
        LxHttp.Resp r = LxHttp.request(appContext, s.baseUrl, "GET", h, null, 25000);
        // 9.19.16：网址脚本下载成功后落一份私有缓存；网络/代理/限流失败时用上次成功的版本兜底。
        if (r.error != null && r.error.length() > 0) {
            String cached = LxScriptStore.readRemoteCache(appContext, s.baseUrl);
            if (cached != null) {
                if (appContext != null) Diag.log(appContext, "lx script use disk cache (net error)");
                return cached;
            }
            throw new IOException("下载 LX 脚本失败：" + safeError(r.error));
        }
        if (r.code < 200 || r.code >= 300) {
            String cached = LxScriptStore.readRemoteCache(appContext, s.baseUrl);
            if (cached != null) {
                if (appContext != null) Diag.log(appContext, "lx script use disk cache (http " + r.code + ")");
                return cached;
            }
            throw new IOException("下载 LX 脚本 HTTP " + r.code);
        }
        if (r.body == null || r.body.length == 0) throw new IOException("LX 脚本为空");
        if (r.body.length > MAX_SCRIPT_BYTES) throw new IOException("LX 脚本过大（上限 4MB）");
        String text = new String(r.body, StandardCharsets.UTF_8);
        if (text.trim().length() == 0) throw new IOException("LX 脚本为空");
        LxScriptStore.cacheRemote(appContext, s.baseUrl, text);
        return text;
    }

    static Loaded loadSource(Context ctx, OnlineSearch.Source s) throws Exception {
        if (s == null || s.baseUrl == null || s.baseUrl.trim().length() == 0) {
            throw new IOException("LX 源缺少脚本地址");
        }
        final String key = scriptKey(s);
        CompletableFuture<Loaded> mine = new CompletableFuture<>();
        CompletableFuture<Loaded> old = CACHE.putIfAbsent(key, mine);
        if (old != null) {
            try {
                return old.get(60000, TimeUnit.MILLISECONDS);
            } catch (Throwable t) {
                throw new IOException(safeError(t.getCause() == null ? t : t.getCause()));
            }
        }
        try {
            waitPageReady(5000L);
            String code = fetchScript(s);
            JSONObject meta = parseMeta(code, s.name);
            String name = meta.optString("name", s.name);
            JSONObject metaForJs = new JSONObject(meta.toString());
            metaForJs.put("sourceId", s.id);
            metaForJs.put("sourceName", s.name == null ? "" : s.name);
            CompletableFuture<JSONObject> init = new CompletableFuture<>();
            INIT_WAITERS.put(key, init);
            postJs("window.__lxRuntime&&window.__lxRuntime.boot(" + q(key) + ","
                    + q(code) + "," + q(metaForJs.toString()) + ");");
            JSONObject inited;
            try {
                inited = init.get(SCRIPT_INIT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                throw new IOException("LX 脚本初始化超时");
            } catch (java.util.concurrent.ExecutionException ee) {
                throw new IOException("LX 脚本初始化失败：" + safeError(ee.getCause()));
            } finally {
                INIT_WAITERS.remove(key);
            }
            JSONObject sources = inited.optJSONObject("sources");
            if (sources == null || sources.length() == 0) {
                throw new IOException("LX 脚本初始化失败：没有返回 sources");
            }
            String has = evalSync("!!(window.__lxRuntime&&window.__lxRuntime.hasHandler(" + q(key) + "))", 3000L);
            if (!"true".equalsIgnoreCase(has)) {
                throw new IOException("LX 脚本初始化失败：没有注册 request 处理函数");
            }
            Loaded loaded = new Loaded();
            loaded.sourceId = s.id;
            loaded.scriptKey = key;
            loaded.name = (name == null || name.length() == 0) ? (s.name == null ? "LX 音源" : s.name) : name;
            loaded.meta = meta;
            loaded.sources = sources;
            if (appContext != null) {
                Diag.log(appContext, "lx script loaded source=" + loaded.name
                        + " platforms=" + joinKeys(sources));
            }
            mine.complete(loaded);
            return loaded;
        } catch (Throwable t) {
            CACHE.remove(key, mine);
            mine.completeExceptionally(t);
            throw (t instanceof Exception) ? (Exception) t : new IOException(safeError(t));
        }
    }

    private static String joinKeys(JSONObject o) {
        StringBuilder sb = new StringBuilder();
        if (o != null) {
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                if (sb.length() > 0) sb.append(",");
                sb.append(it.next());
            }
        }
        return sb.toString();
    }

    static Batch loadEnabled(Context ctx, List<OnlineSearch.Source> lxSources) {
        Batch batch = new Batch();
        ArrayList<OnlineSearch.Source> enabled = new ArrayList<>();
        if (lxSources != null) {
            for (OnlineSearch.Source s : lxSources) {
                if (s != null && s.isLx() && s.enabled && s.baseUrl != null
                        && s.baseUrl.trim().length() > 0) {
                    enabled.add(s);
                }
            }
        }
        if (enabled.isEmpty()) return batch;
        try {
            ensureAttached(ctx);
        } catch (Throwable t) {
            for (OnlineSearch.Source s : enabled) {
                batch.sources.add(s);
                batch.errors.add(s.title() + "：" + safeError(t));
            }
            if (ctx != null) Diag.log(ctx, "lx runtime ensure failed " + safeError(t));
            return batch;
        }
        ArrayList<Future<Loaded>> futures = new ArrayList<>();
        for (final OnlineSearch.Source s : enabled) {
            batch.sources.add(s);
            futures.add(LOAD_POOL.submit(() -> loadSource(ctx, s)));
        }
        for (int i = 0; i < enabled.size(); i++) {
            OnlineSearch.Source s = enabled.get(i);
            try {
                Loaded l = futures.get(i).get(90000, TimeUnit.MILLISECONDS);
                batch.loaded.add(l);
            } catch (TimeoutException te) {
                futures.get(i).cancel(true);
                batch.errors.add(s.title() + "：加载超时");
            } catch (Throwable t) {
                Throwable c = t.getCause() == null ? t : t.getCause();
                batch.errors.add(s.title() + "：" + safeError(c));
            }
        }
        if (appContext != null) {
            Diag.log(appContext, "lx load done ok=" + batch.loaded.size()
                    + " fail=" + batch.errors.size());
        }
        return batch;
    }

    private static ArrayList<OnlineSearch.Source> enabledLx(Context ctx) {
        ArrayList<OnlineSearch.Source> out = new ArrayList<>();
        for (OnlineSearch.Source s : OnlineSearch.loadSources(ctx)) {
            if (s != null && s.isLx() && s.enabled && s.baseUrl != null
                    && s.baseUrl.trim().length() > 0) {
                out.add(s);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 调用脚本 / 搜索 / 取链
    // ------------------------------------------------------------------

    private static Object callScript(Loaded loaded, String action, String source, JSONObject info,
                                     long timeoutMs) throws Exception {
        final String callId = "c" + SEQ.incrementAndGet();
        CompletableFuture<String> f = new CompletableFuture<>();
        CALL_WAITERS.put(callId, f);
        try {
            postJs("window.__lxRuntime&&window.__lxRuntime.call(" + q(loaded.scriptKey) + ","
                    + q(action) + "," + q(source) + ","
                    + q(info == null ? "{}" : info.toString()) + "," + q(callId) + ");");
            String json;
            try {
                json = f.get(timeoutMs, TimeUnit.MILLISECONDS);
            } catch (TimeoutException te) {
                throw new IOException("LX 脚本调用超时");
            } catch (java.util.concurrent.ExecutionException ee) {
                throw new IOException(safeError(ee.getCause()));
            }
            JSONObject res = new JSONObject(json);
            if (!res.optBoolean("ok", false)) {
                throw new IOException(res.optString("error", "LX 脚本调用失败"));
            }
            return res.opt("value");
        } finally {
            CALL_WAITERS.remove(callId);
        }
    }

    private static String platformName(String p) {
        if ("wy".equals(p)) return "网易云音乐";
        if ("tx".equals(p)) return "QQ音乐";
        if ("kw".equals(p)) return "酷我音乐";
        if ("kg".equals(p)) return "酷狗音乐";
        if ("mg".equals(p)) return "咪咕音乐";
        if ("qs".equals(p)) return "汽水音乐";
        return p == null ? "" : p;
    }

    private static JSONArray actionsOf(JSONObject info) {
        if (info == null) return null;
        return info.optJSONArray("actions");
    }

    private static boolean hasAction(JSONObject info, String action) {
        JSONArray a = actionsOf(info);
        if (a == null) return false;
        for (int i = 0; i < a.length(); i++) {
            if (action.equals(String.valueOf(a.opt(i)))) return true;
        }
        return false;
    }

    private static JSONArray qualitysOf(JSONObject info) {
        if (info == null) return new JSONArray();
        JSONArray q = info.optJSONArray("qualitys");
        return q == null ? new JSONArray() : q;
    }

    private static ArrayList<String> normalizeQualityList(JSONObject info, int mode) {
        ArrayList<String> available = new ArrayList<>();
        JSONArray q = qualitysOf(info);
        for (int i = 0; i < q.length(); i++) {
            Object v = q.opt(i);
            if (v != null && v != JSONObject.NULL) available.add(String.valueOf(v));
        }
        String[][] orders = {
                {"flac24bit", "flac", "hires", "master", "atmos_plus", "atmos", "320k", "128k"},
                {"320k", "flac", "flac24bit", "hires", "128k"},
                {"128k", "320k", "flac", "flac24bit"}
        };
        String[] wanted = orders[mode < 0 || mode > 2 ? 0 : mode];
        ArrayList<String> out = new ArrayList<>();
        for (String w : wanted) if (available.contains(w)) out.add(w);
        for (String a : available) if (!out.contains(a)) out.add(a);
        return out;
    }

    private static int bitrateOfQuality(String quality) {
        String s = quality == null ? "" : quality;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{2,3})k", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(s);
        if (m.find()) {
            try { return Integer.parseInt(m.group(1)); } catch (Throwable ignored) { }
        }
        if (s.toLowerCase(Locale.US).contains("flac") || s.toLowerCase(Locale.US).contains("hires")
                || s.toLowerCase(Locale.US).contains("master") || s.toLowerCase(Locale.US).contains("atmos")) {
            return 999;
        }
        return 128;
    }

    private static String formatOfQuality(String quality) {
        if (quality != null && quality.toLowerCase(Locale.US).contains("flac")) return "flac";
        if (quality != null && (quality.toLowerCase(Locale.US).contains("master")
                || quality.toLowerCase(Locale.US).contains("hires")
                || quality.toLowerCase(Locale.US).contains("atmos"))) return "flac";
        return "mp3";
    }

    private static String formatFromContentType(String contentType, String url, String fallback) {
        String ct = contentType == null ? "" : contentType.toLowerCase(Locale.US);
        if (ct.contains("flac")) return "flac";
        if (ct.contains("mpeg") || ct.contains("mp3")) return "mp3";
        if (ct.contains("mp4") || ct.contains("m4a") || ct.contains("aac")) return "m4a";
        if (ct.contains("ogg")) return "ogg";
        if (ct.contains("wav")) return "wav";
        try {
            String path = new java.net.URL(url).getPath().toLowerCase(Locale.US);
            int dot = path.lastIndexOf('.');
            if (dot >= 0) {
                String e = path.substring(dot + 1);
                if (e.equals("mp4") || e.equals("aac")) return "m4a";
                if (e.matches("flac|mp3|m4a|ogg|opus|wav")) return e;
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static Object extractUrlValue(Object raw) {
        if (raw == null || raw == JSONObject.NULL) return "";
        if (raw instanceof String) return raw;
        if (raw instanceof JSONObject) {
            JSONObject o = (JSONObject) raw;
            for (String k : new String[]{"url", "musicUrl", "playUrl", "src"}) {
                Object v = o.opt(k);
                if (v instanceof String) return v;
            }
            Object data = o.opt("data");
            if (data != null && data != JSONObject.NULL) return extractUrlValue(data);
        }
        return "";
    }

    private static String extractReferer(Object raw) {
        if (raw instanceof JSONObject) {
            Object v = ((JSONObject) raw).opt("referer");
            if (v instanceof String) return (String) v;
        }
        return "";
    }

    private static int parseIntervalMs(Object raw) {
        if (raw instanceof Number) {
            double d = ((Number) raw).doubleValue();
            if (Double.isFinite(d)) return (int) Math.round(d > 10000 ? d : d * 1000d);
        }
        String s = raw == null ? "" : String.valueOf(raw).trim();
        if (s.length() == 0) return 0;
        if (s.matches("\\d+")) {
            try { return Integer.parseInt(s) * 1000; } catch (Throwable ignored) { }
        }
        String[] p = s.split(":");
        try {
            if (p.length == 2) return (int) Math.round((Double.parseDouble(p[0]) * 60 + Double.parseDouble(p[1])) * 1000);
            if (p.length == 3) return (int) Math.round((Double.parseDouble(p[0]) * 3600 + Double.parseDouble(p[1]) * 60 + Double.parseDouble(p[2])) * 1000);
        } catch (Throwable ignored) {
        }
        return 0;
    }

    private static String artistText(Object raw) {
        if (raw == null || raw == JSONObject.NULL) return "";
        if (raw instanceof JSONArray) {
            JSONArray arr = (JSONArray) raw;
            ArrayList<String> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                Object it = arr.opt(i);
                if (it == null || it == JSONObject.NULL) continue;
                if (it instanceof String) out.add((String) it);
                else if (it instanceof JSONObject) {
                    JSONObject o = (JSONObject) it;
                    String n = o.optString("name", o.optString("singer", ""));
                    if (n.length() > 0) out.add(n);
                }
            }
            StringBuilder sb = new StringBuilder();
            for (String x : out) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(x);
            }
            return sb.toString();
        }
        if (raw instanceof JSONObject) {
            JSONObject o = (JSONObject) raw;
            return o.optString("name", o.optString("singer", ""));
        }
        return String.valueOf(raw);
    }

    private static Object firstRaw(JSONObject o, String... keys) {
        for (String k : keys) {
            Object v = o.opt(k);
            if (v != null && v != JSONObject.NULL && !(v instanceof String && ((String) v).length() == 0)) {
                return v;
            }
        }
        return null;
    }

    private static OnlineSearch.Track normalizeSearchItem(JSONObject raw, String platform,
                                                           OnlineSearch.Source searchSource, Loaded loaded) {
        if (raw == null) return null;
        Object nameObj = firstRaw(raw, "name", "songname", "title");
        String name = nameObj == null ? "" : String.valueOf(nameObj).trim();
        if (name.length() == 0) return null;
        Object rawId = firstRaw(raw, "id", "songmid", "songId", "mid", "hash");
        if (rawId == null) return null;
        String id = String.valueOf(rawId);
        if (id.length() == 0 || "null".equals(id)) return null;
        String singer = artistText(firstRaw(raw, "singer", "artist", "artists"));
        String album = "";
        Object al = raw.opt("albumName");
        if (al != null && al != JSONObject.NULL && String.valueOf(al).trim().length() > 0) {
            album = String.valueOf(al).trim();
        } else {
            Object a2 = raw.opt("album");
            if (a2 instanceof JSONObject) album = ((JSONObject) a2).optString("name", "");
            else if (a2 != null && a2 != JSONObject.NULL) album = String.valueOf(a2).trim();
        }
        JSONObject platformInfo = loaded.sources.optJSONObject(platform);
        ArrayList<String> qs = normalizeQualityList(platformInfo, 0);
        String maxQuality = qs.isEmpty() ? "128k" : qs.get(0);
        Object cover = firstRaw(raw, "img", "pic", "picture", "cover");
        if (cover == null && raw.optJSONObject("meta") != null) {
            cover = firstRaw(raw.optJSONObject("meta"), "picture", "pic", "cover");
        }
        String coverStr = cover == null ? "" : String.valueOf(cover);
        long duration = parseIntervalMs(firstRaw(raw, "interval", "duration"));
        JSONObject musicInfo;
        try {
            musicInfo = new JSONObject(raw.toString());
        } catch (Throwable t) {
            musicInfo = new JSONObject();
        }
        try {
            musicInfo.put("name", name);
            musicInfo.put("singer", singer);
            musicInfo.put("albumName", album);
            musicInfo.put("source", platform);
            musicInfo.put("id", rawId);
        } catch (Throwable ignored) {
        }
        String scriptName = (searchSource.name == null || searchSource.name.trim().length() == 0)
                ? loaded.name : searchSource.name.trim();
        OnlineSearch.Track t = new OnlineSearch.Track();
        t.sourceKind = "lx";
        t.sourceLabel = scriptName;
        t.sourceDetail = "LX 脚本 · " + platformName(platform);
        t.id = platform + ":" + id;
        t.name = name;
        t.artist = singer;
        t.album = album;
        t.picUrl = coverStr;
        t.coverUrl = coverStr;
        t.durationMs = duration;
        t.keyword = "";
        t.lxPlatform = platform;
        t.lxSearchSourceId = searchSource.id;
        t.lxMusicInfo = musicInfo.toString();
        t.qualityText = platformName(platform) + " · 最高 " + maxQuality;
        t.key = "lx:" + searchSource.id + ":" + platform + ":" + id;
        return t;
    }

    private static OnlineSearch.SearchResult searchLegacy(Context ctx, String keyword) {
        OnlineSearch.SearchResult out = new OnlineSearch.SearchResult();
        ArrayList<OnlineSearch.Source> lxSources = enabledLx(ctx);
        if (lxSources.isEmpty()) return out;
        String kw = keyword == null ? "" : keyword.trim();
        Batch batch = loadEnabled(ctx, lxSources);
        out.errors.addAll(batch.errors);
        ArrayList<Loaded> loadedList = batch.loaded;
        final class Provider {
            Loaded loaded;
            OnlineSearch.Source source;
            String platform;
        }
        ArrayList<Provider> providers = new ArrayList<>();
        for (Loaded l : loadedList) {
            OnlineSearch.Source src = null;
            for (OnlineSearch.Source s : batch.sources) {
                if (s.id.equals(l.sourceId)) { src = s; break; }
            }
            if (src == null) continue;
            java.util.Iterator<String> it = l.sources.keys();
            while (it.hasNext()) {
                String platform = it.next();
                JSONObject info = l.sources.optJSONObject(platform);
                if (info != null && hasAction(info, "search")) {
                    Provider p = new Provider();
                    p.loaded = l;
                    p.source = src;
                    p.platform = platform;
                    providers.add(p);
                }
            }
        }
        if (providers.isEmpty()) {
            out.errors.add("当前启用的 LX 音源都不支持搜索（多数 LX 脚本只提供取链 musicUrl）；请同时启用一个支持搜索的 LX 源（如飞长道），或搭配 flac / GD 兼容接口搜索。");
            return out;
        }
        ArrayList<OnlineSearch.Track> tracks = new ArrayList<>();
        HashSet<String> keys = new HashSet<>();
        HashSet<String> signatures = new HashSet<>();
        HashMap<String, ArrayList<String>> failedByPlatform = new HashMap<>();
        HashSet<String> succeededPlatforms = new HashSet<>();
        for (Provider p : providers) {
            JSONObject info = p.loaded.sources.optJSONObject(p.platform);
            try {
                JSONObject in = new JSONObject();
                in.put("keyword", kw);
                in.put("page", 1);
                in.put("limit", MAX_SEARCH_RESULTS);
                Object raw = callScript(p.loaded, "search", p.platform, in, SEARCH_TIMEOUT_MS);
                ArrayList<Object> list = new ArrayList<>();
                if (raw instanceof JSONArray) {
                    JSONArray a = (JSONArray) raw;
                    for (int i = 0; i < a.length(); i++) list.add(a.opt(i));
                } else if (raw instanceof JSONObject) {
                    JSONObject o = (JSONObject) raw;
                    JSONArray a = o.optJSONArray("list");
                    if (a == null) a = o.optJSONArray("data");
                    if (a == null) a = o.optJSONArray("songs");
                    if (a != null) {
                        for (int i = 0; i < a.length(); i++) list.add(a.opt(i));
                    } else {
                        list.add(o);
                    }
                } else if (raw instanceof String) {
                    try {
                        JSONTokener tk = new JSONTokener((String) raw);
                        Object v = tk.nextValue();
                        if (v instanceof JSONArray) {
                            JSONArray a = (JSONArray) v;
                            for (int i = 0; i < a.length(); i++) list.add(a.opt(i));
                        }
                    } catch (Throwable ignored) {
                    }
                }
                int count = 0;
                for (Object item : list) {
                    if (!(item instanceof JSONObject)) continue;
                    OnlineSearch.Track t = normalizeSearchItem((JSONObject) item, p.platform, p.source, p.loaded);
                    if (t == null) continue;
                    if (!keys.add(t.key)) continue;
                    String sig = (t.lxPlatform + "|" + t.name + "|" + t.artist + "|" + t.album).toLowerCase(Locale.ROOT);
                    if (!signatures.add(sig)) continue;
                    tracks.add(t);
                    count++;
                    if (count >= MAX_SEARCH_RESULTS) break;
                }
                if (count > 0) succeededPlatforms.add(p.platform);
                if (ctx != null) Diag.log(ctx, "lx search platform=" + p.platform + " tracks=" + count);
                if (ctx != null) Diag.log(ctx, "lx source search " + p.source.title() + " platform=" + p.platform
                        + " tracks=" + count);
            } catch (Throwable t) {
                String errText = safeError(t);
                boolean noResult = errText.contains("未找到") || errText.contains("没找到")
                        || errText.contains("无结果") || errText.contains("暂无")
                        || errText.toLowerCase(Locale.ROOT).contains("not found");
                if (noResult) {
                    // 9.19.46：某平台对当前关键词没有结果是正常空结果，不是“音源报错”，不进入部分源失败提示。
                    if (ctx != null) Diag.log(ctx, "lx source search empty " + p.source.title() + " platform=" + p.platform + " detail=" + errText);
                    continue;
                }
                String msg = p.source.title() + " · " + platformName(p.platform) + "：" + errText;
                if (ctx != null) Diag.log(ctx, "lx source search FAIL " + p.source.title() + " platform="
                        + p.platform + " err=" + errText);
                ArrayList<String> arr = failedByPlatform.get(p.platform);
                if (arr == null) { arr = new ArrayList<>(); failedByPlatform.put(p.platform, arr); }
                arr.add(msg);
            }
        }
        for (Map.Entry<String, ArrayList<String>> e : failedByPlatform.entrySet()) {
            if (!succeededPlatforms.contains(e.getKey())) out.errors.addAll(e.getValue());
        }
        if (tracks.size() > 80) tracks = new ArrayList<>(tracks.subList(0, 80));
        out.tracks.addAll(tracks);
        return out;
    }

    private static int coldPriority(String name) {
        if (name == null) return 50;
        if (name.contains("飞长道")) return 0;
        if (name.contains("素音")) return 1;
        if (name.contains("溯音")) return 2;
        if (name.contains("鱼")) return 3;
        if (name.contains("长青")) return 4;
        return 20;
    }

    /** 自动优化：记录每个脚本最近搜索耗时/连续失败，优先快且健康的；连续失败的短暂熔断，不永久禁用用户音源。 */
    private static void recordAdaptive(Context ctx, OnlineSearch.Source s, long ms, boolean ok) {
        if (ctx == null || s == null || s.id == null) return;
        synchronized (ADAPTIVE_LOCK) {
            try {
                android.content.SharedPreferences p = ctx.getApplicationContext()
                        .getSharedPreferences(ADAPTIVE_PREF, Context.MODE_PRIVATE);
                int fails = p.getInt("fail_" + s.id, 0);
                if (ok) {
                    long old = p.getLong("ms_" + s.id, 0L);
                    long avg = old <= 0 ? ms : (old * 2L + ms) / 3L;
                    p.edit().putLong("ms_" + s.id, Math.max(1L, avg)).putInt("fail_" + s.id, 0)
                            .putLong("until_" + s.id, 0L).apply();
                } else {
                    fails++;
                    long until = fails >= 2 ? System.currentTimeMillis() + 5L * 60L * 1000L : 0L;
                    p.edit().putInt("fail_" + s.id, fails).putLong("until_" + s.id, until).apply();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static ArrayList<OnlineSearch.Source> autoSelectSources(Context ctx, ArrayList<OnlineSearch.Source> enabled) {
        final long now = System.currentTimeMillis();
        final android.content.SharedPreferences p = ctx == null ? null :
                ctx.getApplicationContext().getSharedPreferences(ADAPTIVE_PREF, Context.MODE_PRIVATE);
        final ArrayList<OnlineSearch.Source> all = new ArrayList<>(enabled);
        final HashMap<String, Integer> order = new HashMap<>();
        for (int i = 0; i < all.size(); i++) order.put(all.get(i).id, i);
        java.util.Collections.sort(all, (a, b) -> {
            boolean ab = p != null && p.getInt("fail_" + a.id, 0) >= 2 && p.getLong("until_" + a.id, 0L) > now;
            boolean bb = p != null && p.getInt("fail_" + b.id, 0) >= 2 && p.getLong("until_" + b.id, 0L) > now;
            if (ab != bb) return ab ? 1 : -1;
            long am = p == null ? 0L : p.getLong("ms_" + a.id, 0L);
            long bm = p == null ? 0L : p.getLong("ms_" + b.id, 0L);
            if ((am > 0) != (bm > 0)) return am > 0 ? -1 : 1;
            if (am > 0 && am != bm) return am < bm ? -1 : 1;
            int ac = coldPriority(a.name), bc = coldPriority(b.name);
            if (ac != bc) return ac < bc ? -1 : 1;
            return Integer.compare(order.get(a.id), order.get(b.id));
        });
        if (all.size() > MAX_SEARCH_SOURCES) all.subList(MAX_SEARCH_SOURCES, all.size()).clear();
        if (ctx != null) {
            StringBuilder sb = new StringBuilder();
            for (OnlineSearch.Source s : all) { if (sb.length() > 0) sb.append(','); sb.append(s.title()); }
            Diag.log(ctx, "lx adaptive search sources=" + sb + " enabled=" + enabled.size());
        }
        return all;
    }

    private static final class ProviderOutcome {
        String platform = "";
        ArrayList<OnlineSearch.Track> tracks = new ArrayList<>();
        String error = "";
        boolean responsive = false;
        long ms;
    }

    private static ProviderOutcome searchProvider(Context ctx, String kw, OnlineSearch.Source src,
                                                   Loaded loaded, String platform) {
        ProviderOutcome r = new ProviderOutcome();
        r.platform = platform;
        long t0 = System.currentTimeMillis();
        try {
            JSONObject info = loaded.sources.optJSONObject(platform);
            JSONObject in = new JSONObject();
            in.put("keyword", kw);
            in.put("page", 1);
            in.put("limit", MAX_SEARCH_RESULTS);
            Object raw = callScript(loaded, "search", platform, in, 9000L);
            ArrayList<Object> list = new ArrayList<>();
            if (raw instanceof JSONArray) {
                JSONArray a = (JSONArray) raw;
                for (int i = 0; i < a.length(); i++) list.add(a.opt(i));
            } else if (raw instanceof JSONObject) {
                JSONObject o = (JSONObject) raw;
                JSONArray a = o.optJSONArray("list");
                if (a == null) a = o.optJSONArray("data");
                if (a == null) a = o.optJSONArray("songs");
                if (a != null) for (int i = 0; i < a.length(); i++) list.add(a.opt(i));
                else list.add(o);
            } else if (raw instanceof String) {
                try {
                    Object v = new JSONTokener((String) raw).nextValue();
                    if (v instanceof JSONArray) {
                        JSONArray a = (JSONArray) v;
                        for (int i = 0; i < a.length(); i++) list.add(a.opt(i));
                    }
                } catch (Throwable ignored) {}
            }
            int count = 0;
            HashSet<String> sigs = new HashSet<>();
            for (Object item : list) {
                if (!(item instanceof JSONObject)) continue;
                OnlineSearch.Track t = normalizeSearchItem((JSONObject) item, platform, src, loaded);
                if (t == null || !sigs.add((t.lxPlatform + "|" + t.name + "|" + t.artist + "|" + t.album).toLowerCase(Locale.ROOT))) continue;
                r.tracks.add(t);
                if (++count >= MAX_SEARCH_RESULTS) break;
            }
            r.responsive = true;
            if (ctx != null) Diag.log(ctx, "lx search platform=" + platform + " tracks=" + count + " source=" + src.title());
        } catch (Throwable t) {
            String err = safeError(t);
            boolean noResult = err.contains("未找到") || err.contains("没找到") || err.contains("无结果")
                    || err.contains("暂无") || err.toLowerCase(Locale.ROOT).contains("not found");
            r.responsive = noResult;
            if (!noResult) r.error = err;
        }
        r.ms = System.currentTimeMillis() - t0;
        return r;
    }

    /** 并发查询最多6个自动挑选的LX脚本；单项9秒，总阶段9.5秒，快速源先返回，不让单个慢源拖住整页。 */
    static OnlineSearch.SearchResult search(Context ctx, String keyword) {
        OnlineSearch.SearchResult out = new OnlineSearch.SearchResult();
        ArrayList<OnlineSearch.Source> enabled = autoSelectSources(ctx, enabledLx(ctx));
        if (enabled.isEmpty()) return out;
        String kw = keyword == null ? "" : keyword.trim();
        ArrayList<OnlineSearch.Source> chosen = autoSelectSources(ctx, enabled);
        Batch batch = loadEnabled(ctx, chosen);
        out.errors.addAll(batch.errors);
        final class Provider {
            Loaded loaded; OnlineSearch.Source source; String platform;
        }
        ArrayList<Provider> providers = new ArrayList<>();
        HashMap<String, Loaded> loadedBySource = new HashMap<>();
        for (Loaded l : batch.loaded) loadedBySource.put(l.sourceId, l);
        for (OnlineSearch.Source src : batch.sources) {
            Loaded l = loadedBySource.get(src.id);
            if (l == null) continue;
            java.util.Iterator<String> it = l.sources.keys();
            while (it.hasNext()) {
                String platform = it.next();
                JSONObject info = l.sources.optJSONObject(platform);
                if (info != null && hasAction(info, "search")) {
                    Provider p = new Provider(); p.loaded = l; p.source = src; p.platform = platform; providers.add(p);
                }
            }
        }
        if (providers.isEmpty()) {
            out.errors.add("当前启用的 LX 音源暂不支持搜索；请启用支持搜索的脚本，或使用内置搜索接口。");
            return out;
        }
        ArrayList<Future<ProviderOutcome>> fs = new ArrayList<>();
        final long startedAt = System.currentTimeMillis();
        for (Provider p : providers) {
            fs.add(SEARCH_POOL.submit(() -> searchProvider(ctx, kw, p.source, p.loaded, p.platform)));
        }
        long deadline = startedAt + SEARCH_PHASE_DEADLINE_MS;
        boolean[] seen = new boolean[providers.size()];
        int seenCount = 0;
        while (seenCount < fs.size()) {
            for (int i = 0; i < fs.size(); i++) {
                Future<ProviderOutcome> f = fs.get(i);
                if (!seen[i] && f.isDone()) { seen[i] = true; seenCount++; }
            }
            if (seenCount >= fs.size()) break;
            long now = System.currentTimeMillis();
            if (now >= deadline) break;
            try { Thread.sleep(40L); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); break; }
        }
        // 按provider原始顺序取已完成结果；超时取消并记录自动熔断。
        HashMap<String, ProviderOutcome> done = new HashMap<>();
        int pending = 0;
        for (int i = 0; i < fs.size(); i++) {
            Future<ProviderOutcome> f = fs.get(i);
            if (f.isDone()) {
                try { ProviderOutcome o = f.get(); done.put(providers.get(i).source.id + "|" + providers.get(i).platform + "|" + i, o); }
                catch (Throwable t) {
                    ProviderOutcome bad = new ProviderOutcome(); bad.platform = providers.get(i).platform;
                    bad.error = safeError(t.getCause() == null ? t : t.getCause()); done.put(providers.get(i).source.id + "|" + providers.get(i).platform + "|" + i, bad);
                }
            } else { f.cancel(true); pending++; }
        }
        ArrayList<OnlineSearch.Track> tracks = new ArrayList<>();
        HashSet<String> keys = new HashSet<>(), signatures = new HashSet<>();
        HashMap<String, ArrayList<String>> failedByPlatform = new HashMap<>();
        HashSet<String> succeeded = new HashSet<>();
        HashMap<String, Boolean> sourceResponsive = new HashMap<>();
        HashMap<String, Long> sourceSlowestMs = new HashMap<>();
        for (int i = 0; i < providers.size(); i++) {
            Provider p = providers.get(i);
            ProviderOutcome o = done.get(p.source.id + "|" + p.platform + "|" + i);
            if (o == null) {
                o = new ProviderOutcome(); o.platform = p.platform; o.error = "超时已跳过";
                o.ms = SEARCH_PHASE_DEADLINE_MS;
            } else {
                Boolean prev = sourceResponsive.get(p.source.id);
                sourceResponsive.put(p.source.id, (prev != null && prev) || o.responsive);
                Long oldMs = sourceSlowestMs.get(p.source.id);
                if (oldMs == null || o.ms > oldMs) sourceSlowestMs.put(p.source.id, o.ms);
            }
            if (o != null && o.responsive) {
                Boolean prev = sourceResponsive.get(p.source.id);
                sourceResponsive.put(p.source.id, true);
                Long oldMs = sourceSlowestMs.get(p.source.id);
                if (oldMs == null || o.ms > oldMs) sourceSlowestMs.put(p.source.id, o.ms);
            }
            if (!o.error.isEmpty()) {
                ArrayList<String> arr = failedByPlatform.get(p.platform);
                if (arr == null) { arr = new ArrayList<>(); failedByPlatform.put(p.platform, arr); }
                arr.add(p.source.title() + " · " + platformName(p.platform) + "：" + o.error);
                continue;
            }
            if (!o.tracks.isEmpty()) succeeded.add(p.platform);
            for (OnlineSearch.Track t : o.tracks) {
                if (!keys.add(t.key)) continue;
                String sig = (t.lxPlatform + "|" + t.name + "|" + t.artist + "|" + t.album).toLowerCase(Locale.ROOT);
                if (!signatures.add(sig)) continue;
                tracks.add(t);
                if (tracks.size() >= 80) break;
            }
        }
        HashSet<String> recorded = new HashSet<>();
        for (Provider p : providers) {
            if (!recorded.add(p.source.id)) continue;
            long ms = sourceSlowestMs.containsKey(p.source.id) ? sourceSlowestMs.get(p.source.id) : SEARCH_PHASE_DEADLINE_MS;
            recordAdaptive(ctx, p.source, ms, Boolean.TRUE.equals(sourceResponsive.get(p.source.id)));
        }
        for (Map.Entry<String, ArrayList<String>> e : failedByPlatform.entrySet()) {
            if (!succeeded.contains(e.getKey())) out.errors.addAll(e.getValue());
        }
        if (ctx != null) Diag.log(ctx, "lx adaptive search done providers=" + providers.size()
                + " done=" + done.size() + " pending=" + pending + " ms=" + (System.currentTimeMillis() - startedAt)
                + " tracks=" + tracks.size());
        out.tracks.addAll(tracks);
        return out;
    }

    static String testAll(Context ctx) {
        ArrayList<OnlineSearch.Source> lxSources = enabledLx(ctx);
        if (lxSources.isEmpty()) return "";
        Batch batch = loadEnabled(ctx, lxSources);
        StringBuilder sb = new StringBuilder();
        HashMap<String, Loaded> byId = new HashMap<>();
        for (Loaded l : batch.loaded) byId.put(l.sourceId, l);
        HashMap<String, String> errById = new HashMap<>();
        for (String e : batch.errors) errById.put(e, e);
        for (OnlineSearch.Source s : batch.sources) {
            if (sb.length() > 0) sb.append("\n");
            Loaded l = byId.get(s.id);
            if (l == null) {
                String msg = "加载失败";
                for (String e : batch.errors) {
                    if (e.startsWith(s.title() + "：")) { msg = e.substring(s.title().length() + 1); break; }
                }
                sb.append(s.title()).append("：失败（").append(msg).append("）");
                continue;
            }
            StringBuilder parts = new StringBuilder();
            java.util.Iterator<String> it = l.sources.keys();
            while (it.hasNext()) {
                String platform = it.next();
                JSONObject info = l.sources.optJSONObject(platform);
                if (info == null) continue;
                if (parts.length() > 0) parts.append("；");
                parts.append(platform).append("(");
                parts.append(hasAction(info, "search") ? "搜索+取链" : "取链");
                parts.append("，");
                JSONArray q = qualitysOf(info);
                if (q.length() == 0) parts.append("无音质");
                else {
                    for (int i = 0; i < q.length(); i++) {
                        if (i > 0) parts.append("/");
                        parts.append(q.opt(i));
                    }
                }
                parts.append(")");
            }
            sb.append(s.title()).append("：LX 脚本可用：").append(parts.length() == 0 ? "未声明平台" : parts);
        }
        if (ctx != null) Diag.log(ctx, "lx test done ok=" + batch.loaded.size() + " fail=" + batch.errors.size());
        return sb.toString();
    }

    /** 取 LX 曲目播放地址：搜索源优先，然后按配置顺序回退；最多 8 个脚本、每脚本最多 3 档音质；Range 探测 200/206 才交付。 */
    static OnlineSearch.Resolved resolve(Context ctx, OnlineSearch.Track track, int qualityMode) throws Exception {
        if (track == null || !"lx".equals(track.sourceKind) || track.lxPlatform == null || track.lxPlatform.length() == 0) {
            throw new IOException("不是 LX 音源歌曲");
        }
        long startedAt = System.currentTimeMillis();
        String platform = track.lxPlatform;
        ArrayList<OnlineSearch.Source> enabled = enabledLx(ctx);
        ArrayList<OnlineSearch.Source> ordered = new ArrayList<>();
        for (OnlineSearch.Source s : enabled) if (s.id.equals(track.lxSearchSourceId)) ordered.add(s);
        for (OnlineSearch.Source s : enabled) if (!s.id.equals(track.lxSearchSourceId)) ordered.add(s);
        ArrayList<String> failures = new ArrayList<>();
        int tried = 0;
        for (OnlineSearch.Source s : ordered) {
            long remainMs = RESOLVE_PHASE_DEADLINE_MS - (System.currentTimeMillis() - startedAt);
            if (tried >= MAX_RESOLVE_SCRIPTS || remainMs < 1200L) break;
            Loaded loaded;
            try {
                loaded = loadSource(ctx, s);
            } catch (Throwable t) {
                failures.add(s.title() + "：" + safeError(t));
                recordAdaptive(ctx, s, System.currentTimeMillis() - startedAt, false);
                continue;
            }
            JSONObject info = loaded.sources.optJSONObject(platform);
            if (info == null || !hasAction(info, "musicUrl")) continue;
            tried++;
            boolean scriptWorked = false;
            ArrayList<String> qualities = normalizeQualityList(info, qualityMode);
            for (int qi = 0; qi < Math.min(3, qualities.size()); qi++) {
                remainMs = RESOLVE_PHASE_DEADLINE_MS - (System.currentTimeMillis() - startedAt);
                if (remainMs < 1000L) break;
                String q = qualities.get(qi);
                try {
                    JSONObject in = new JSONObject();
                    in.put("type", q);
                    JSONObject mi = null;
                    try { mi = new JSONObject(track.lxMusicInfo == null ? "{}" : track.lxMusicInfo); }
                    catch (Throwable ignored) { mi = new JSONObject(); }
                    in.put("musicInfo", mi);
                    Object raw = callScript(loaded, "musicUrl", platform, in, Math.min(RESOLVE_TIMEOUT_MS, remainMs));
                    Object uv = extractUrlValue(raw);
                    String url = uv == null ? "" : String.valueOf(uv);
                    if (!url.matches("(?i)^https?://.*")) throw new IOException("返回的不是 http(s) 播放地址");
                    LxHttp.Resp probe = LxHttp.probe(ctx, url, (int) Math.max(1500L, Math.min(8000L,
                            RESOLVE_PHASE_DEADLINE_MS - (System.currentTimeMillis() - startedAt))));
                    if (probe.error != null && probe.error.length() > 0) {
                        throw new IOException("试听地址探测失败：" + safeError(probe.error));
                    }
                    if (probe.code != 200 && probe.code != 206) {
                        throw new IOException("试听地址返回不可用状态（HTTP " + probe.code + "）");
                    }
                    String ct = probe.header("content-type");
                    String format = formatFromContentType(ct, url, formatOfQuality(q));
                    OnlineSearch.Resolved res = new OnlineSearch.Resolved();
                    res.url = url;
                    res.format = format;
                    res.bitrate = bitrateOfQuality(q);
                    res.sizeBytes = 0;
                    res.qualityLabel = q + " · " + ((s.name == null || s.name.length() == 0) ? loaded.name : s.name);
                    res.referer = extractReferer(raw);
                    if (ctx != null) {
                        Diag.log(ctx, "lx resolve platform=" + platform + " source=" + s.title()
                                + " q=" + q + " format=" + format + " ct="
                                + (ct == null ? "" : ct) + " ms=" + (System.currentTimeMillis() - startedAt));
                    }
                    scriptWorked = true;
                    recordAdaptive(ctx, s, System.currentTimeMillis() - startedAt, true);
                    return res;
                } catch (Throwable t) {
                    failures.add(s.title() + "(" + q + ")：" + safeError(t));
                }
            }
            if (!scriptWorked) recordAdaptive(ctx, s, System.currentTimeMillis() - startedAt, false);
        }
        if (failures.isEmpty()) {
            throw new IOException("没有已启用的 LX 音源支持 " + platformName(platform) + " 取链");
        }
        int from = Math.max(0, failures.size() - 3);
        StringBuilder sb = new StringBuilder("所有 LX 音源取链失败：");
        for (int i = from; i < failures.size(); i++) {
            if (i > from) sb.append("；");
            sb.append(failures.get(i));
        }
        throw new IOException(sb.toString());
    }

    private static String bytesToHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder();
        for (byte b : bytes) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
        return sb.toString();
    }
}
