/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.webkit.ValueCallback;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONTokener;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * GD音乐台新版接口（music.gdstudio.org/api.php，国内直连）要求每个请求带 8 位签名 s。
 * 签名由官网页面 js/crc32.min.js 的 crc32(urlEncode(参数)) 生成，并带时间窗；
 * 站点自己的算法并非标准 CRC32/MD5，无法用普通摘要复现。
 * 这里让 MainActivity 常驻一个 1x1 隐藏 WebView 打开官网，用官网现成的函数计算，
 * 避免把站点脚本硬编码进 App，也能跟着官网升级自动刷新。
 */
public final class GdSigner {
    private static final Object STATE = new Object();
    private static final Object SIGN_LOCK = new Object();
    private static final String HOME = "https://music.gdstudio.org/";

    private static WebView web;
    private static Context appContext;
    private static volatile boolean pageReady;
    private static volatile boolean pageFailed;
    private static long lastReadyAt;
    private static int debugEvalCount;

    private GdSigner() {
    }

    public static void attach(final WebView w) {
        if (w == null) {
            return;
        }
        synchronized (STATE) {
            web = w;
            appContext = w.getContext() == null ? null : w.getContext().getApplicationContext();
            pageReady = false;
            pageFailed = false;
            lastReadyAt = 0L;
            debugEvalCount = 0;
        }
        try {
            WebSettings st = w.getSettings();
            st.setJavaScriptEnabled(true);
            st.setDomStorageEnabled(true);
            st.setDatabaseEnabled(true);
            st.setBlockNetworkImage(true);
            st.setMediaPlaybackRequiresUserGesture(true);
            st.setCacheMode(WebSettings.LOAD_DEFAULT);
        } catch (Throwable ignored) {
        }
        w.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                if (url == null || !url.contains("music.gdstudio.org")) {
                    return;
                }
                if (pageFailed) {
                    Diag.log(view.getContext(), "gd signer page finished after error, skip ready");
                    return;
                }
                pageReady = true;
                pageFailed = false;
                lastReadyAt = System.currentTimeMillis();
                Diag.log(view.getContext(), "gd signer page ready");
            }

            @Override
            public void onReceivedError(WebView view, android.webkit.WebResourceRequest request,
                                        android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    pageFailed = true;
                    pageReady = false;
                    Diag.log(view.getContext(), "gd signer page error " + (error == null ? "" :
                            (error.getErrorCode() + " " + error.getDescription())) + " url=" + (urlOrDash(request.getUrl())));
                }
            }

            private String urlOrDash(android.net.Uri u) {
                return u == null ? "-" : String.valueOf(u.getHost());
            }
        });
        w.loadUrl(HOME);
        Diag.log(w.getContext(), "gd signer load start");
    }

    public static void detach(WebView w) {
        synchronized (STATE) {
            if (web == w) {
                web = null;
                pageReady = false;
                pageFailed = false;
                lastReadyAt = 0L;
            }
        }
    }

    public static boolean isReady() {
        synchronized (STATE) {
            return web != null && pageReady;
        }
    }

    /** 唤醒被播放页/息屏挂起的签名页；与主界面 wakeWebViews 一样只是 resumeTimers/onResume。 */
    public static void wake() {
        final WebView w;
        synchronized (STATE) {
            w = web;
        }
        if (w == null) {
            return;
        }
        try {
            w.post(new Runnable() {
                @Override
                public void run() {
                    try {
                        w.resumeTimers();
                        w.onResume();
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    /**
     * 返回 8 位大写签名。text 传给官网的 urlEncode 后再进 crc32，与站点搜索/取链一致。
     * 同步阻塞（调用方都在后台线程）；超时抛 IOException。
     */
    public static String sign(String text) throws IOException {
        synchronized (SIGN_LOCK) {
            long deadline = System.currentTimeMillis() + 12000L;
            String last = "";
            while (System.currentTimeMillis() < deadline) {
                final WebView w;
                synchronized (STATE) {
                    w = web;
                    if (w != null && pageFailed && !pageReady) {
                        // 页面加载报错后也允许下一次尝试时用户重新切页/网络恢复；这里直接等超时。
                    }
                }
                if (w == null) {
                    throw new IOException("GD 签名页未初始化，请重新打开 App");
                }
                if (pageReady) {
                    final String literal = org.json.JSONObject.quote(text == null ? "" : text);
                    final String js = "typeof crc32==='function'&&typeof urlEncode==='function'"
                            + "?crc32(urlEncode(" + literal + ")):''";
                    final CountDownLatch latch = new CountDownLatch(1);
                    final String[] box = new String[1];
                    try {
                        w.post(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    w.resumeTimers();
                                    w.onResume();
                                    w.evaluateJavascript(js, new ValueCallback<String>() {
                                        @Override
                                        public void onReceiveValue(String value) {
                                            box[0] = decodeJsString(value);
                                            latch.countDown();
                                        }
                                    });
                                } catch (Throwable ignored) {
                                    latch.countDown();
                                }
                            }
                        });
                    } catch (Throwable ignored) {
                        latch.countDown();
                    }
                    try {
                        latch.await(2500L, TimeUnit.MILLISECONDS);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("GD 签名被中断");
                    }
                    String s = box[0];
                    if (debugEvalCount < 6) {
                        debugEvalCount++;
                        Diag.log(appContext, "gd signer eval len=" + (s == null ? -1 : s.length())
                                + " val=" + (s == null ? "null" : s) + " ready=" + pageReady);
                    }
                    if (s != null) {
                        s = s.trim().toUpperCase(java.util.Locale.US);
                        last = s;
                        if (s.matches("[0-9A-F]{8}")) {
                            return s;
                        }
                    }
                }
                try {
                    Thread.sleep(pageReady ? 80L : 150L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    throw new IOException("GD 签名被中断");
                }
            }
            throw new IOException("GD 签名页尚未就绪"
                    + (last.length() > 0 ? "（返回：" + last + "）" : "") + "，请稍后再试");
        }
    }

    private static String decodeJsString(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            Object v = new JSONTokener(raw).nextValue();
            if (v == null || JSONObjectNull.isNullValue(v)) {
                return null;
            }
            return String.valueOf(v);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class JSONObjectNull {
        static boolean isNullValue(Object v) {
            return v == null || "null".equals(String.valueOf(v));
        }
    }
}
