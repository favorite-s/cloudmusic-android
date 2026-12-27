/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.WebChromeClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

public class LoginActivity extends Activity {
    static final String DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";

    private WebView webView;
    private String bridgeJs;
    private boolean docStartBridge;
    private boolean entered;
    private boolean autoCheckPending;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // 与主界面统一主题（此前写死深绿状态栏 + 大白色矩形 WebView，深色下很突兀）
        ThemeKit.applyWindow(this);
        // 9.19.24：本 Activity 只承载天翼云盘网页登录。active=mcloud 时绝不能显示“天翼云盘（当前）”
        // 的旧页头；有授权直接回统一主界面，无授权去移动云盘登录页，保证两页对当前账号的标记一致。
        if (CloudAccounts.isMcloud(this)) {
            if (McloudClient.hasAuth(this)) CloudAccounts.openMainFresh(this);
            else CloudAccounts.openMcloudFresh(this);
            finish();
            return;
        }
        final boolean dark = ThemeKit.isDark(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ThemeKit.pageBackground(this));

        // 轻量品牌头：左侧主色竖条 + 标题，下面一行说明；不再用巨大的居中标题
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(22), dp(20), dp(22), dp(12));
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        View mark = new View(this);
        GradientDrawable markBg = new GradientDrawable();
        markBg.setColor(ThemeKit.accent(this));
        markBg.setCornerRadius(dp(5));
        mark.setBackground(markBg);
        brand.addView(mark, new LinearLayout.LayoutParams(dp(9), dp(28)));
        TextView title = new TextView(this);
        title.setText("云盘音乐");
        title.setTextSize(26);
        title.setTextColor(ThemeKit.text(this));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        titleLp.leftMargin = dp(12);
        brand.addView(title, titleLp);
        header.addView(brand);

        TextView sub = new TextView(this);
        sub.setText("天翼云盘官方登录 · 登录后自动扫描曲库");
        sub.setTextSize(13);
        sub.setTextColor(ThemeKit.sub(this));
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.leftMargin = dp(21);
        subLp.topMargin = dp(6);
        header.addView(sub, subLp);
        root.addView(header, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 9.19.16：两个云盘账号二选一，两个入口并排放在一起；互斥、互相独立。
        LinearLayout providerRow = new LinearLayout(this);
        providerRow.setOrientation(LinearLayout.HORIZONTAL);
        providerRow.setPadding(dp(22), dp(2), dp(22), dp(8));
        TextView tyProvider = providerPill("天翼云盘（当前）", true, v ->
                android.widget.Toast.makeText(LoginActivity.this, "当前登录：天翼云盘", android.widget.Toast.LENGTH_SHORT).show());
        TextView mcProvider = providerPill("移动云盘", false, v -> confirmSwitchToMcloud());
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        providerRow.addView(tyProvider, plp);
        LinearLayout.LayoutParams plp2 = new LinearLayout.LayoutParams(0, dp(42), 1f);
        plp2.leftMargin = dp(8);
        providerRow.addView(mcProvider, plp2);
        root.addView(providerRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        webView = new WebView(this);
        int cardColor = dark ? 0xFF15151B : 0xFFFFFFFF;
        webView.setBackgroundColor(cardColor);
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        // 不 nested 不 clipToOutline：WebView 自带圆角白底 + 6dp 内边距当相框，
        // 保留原版“直连 WebView”的渲染路径，只让外圈圆角和深色主题不再突兀。
        GradientDrawable webBg = new GradientDrawable();
        webBg.setColor(cardColor);
        webBg.setStroke(dp(1), dark ? 0x33FFFFFF : 0x14000000);
        webBg.setCornerRadius(dp(26));
        webView.setBackground(webBg);
        webView.setPadding(dp(6), dp(6), dp(6), dp(6));
        LinearLayout.LayoutParams webLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        webLp.leftMargin = dp(18);
        webLp.rightMargin = dp(18);
        webLp.topMargin = dp(4);
        webLp.bottomMargin = dp(12);
        root.addView(webView, webLp);

        TextView hint = new TextView(this);
        hint.setText("登录成功后会自动进入曲库；未跳转时点下方按钮");
        hint.setTextSize(12);
        hint.setTextColor(ThemeKit.sub(this));
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(dp(16), dp(2), dp(16), dp(10));
        root.addView(hint, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView localEntry = new TextView(this);
        localEntry.setText("先听本机音乐（已下载 / 本机导入）");
        localEntry.setTextSize(14);
        localEntry.setTextColor(ThemeKit.accent(this));
        localEntry.setGravity(Gravity.CENTER);
        localEntry.setPadding(dp(16), dp(4), dp(16), dp(12));
        localEntry.setOnClickListener(v -> {
            Intent local = new Intent(LoginActivity.this, MainActivity.class);
            local.putExtra("localOnly", true);
            startActivity(local);
            overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
        });
        root.addView(localEntry, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Button done = new Button(this);
        done.setText("登录完成，进入曲库");
        done.setTextColor(0xFFFFFFFF);
        done.setTextSize(16);
        done.setAllCaps(false);
        done.setTypeface(Typeface.DEFAULT_BOLD);
        done.setMinHeight(0);
        done.setMinimumHeight(0);
        done.setStateListAnimator(null);
        GradientDrawable btnBg = new GradientDrawable();
        btnBg.setColor(ThemeKit.accent(this));
        btnBg.setCornerRadius(dp(26));
        done.setBackground(btnBg);
        done.setOnClickListener(v -> enterLibrary());

        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(52));
        btnLp.leftMargin = dp(22);
        btnLp.rightMargin = dp(22);
        btnLp.topMargin = dp(2);
        btnLp.bottomMargin = dp(22);
        root.addView(done, btnLp);
        setContentView(root);

        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(webView, true);

        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        try {
            settings.setSafeBrowsingEnabled(true);
        } catch (Throwable ignored) {
        }
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        settings.setTextZoom(100);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                // 登录页随系统浅/深色自动调整；深色下由 WebView 算法变暗
                settings.setAlgorithmicDarkeningAllowed(dark);
            } else if (Build.VERSION.SDK_INT >= 29) {
                settings.setForceDark(dark ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
            }
        } catch (Throwable ignored) {
        }
        settings.setMixedContentMode(BuildConfig.DEBUG ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW : WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(DESKTOP_UA);

        installBridge();
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                String msg = message == null ? null : message.message();
                // 页面自己的 WebGL/指纹日志很多，只留我们注入脚本的状态标记
                if (msg != null && msg.contains("login-fix:")) {
                    Diag.log(LoginActivity.this, "login-js " + msg);
                }
                return true;
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (newProgress >= 100) {
                    maybeAutoEnter(view == null ? null : view.getUrl());
                }
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!docStartBridge && bridgeJs != null) {
                    view.evaluateJavascript(bridgeJs, null);
                }
                // 登录成功后天翼云盘会从 /web/login 跳到云盘主页；此时自动进曲库，
                // 不再把用户留在白色的登录后主页上。旧会话/过期 Cookie 留在登录页时不触发。
                Diag.log(LoginActivity.this, "login page finished " + url);
                maybeAutoEnter(url);
            }
        });
        webView.loadUrl("https://cloud.189.cn/web/login");
    }

    private void installBridge() {
        bridgeJs = readAsset("login_fix.js");
        if (bridgeJs == null) {
            Diag.log(this, "login bridge=no-asset");
            return;
        }
        try {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                Set<String> rules = new HashSet<>(Arrays.asList(
                        "https://cloud.189.cn", "https://open.e.189.cn"));
                WebViewCompat.addDocumentStartJavaScript(webView, bridgeJs, rules);
                docStartBridge = true;
                Diag.log(this, "login bridge=doc-start rules=" + rules);
                return;
            }
            Diag.log(this, "login bridge=doc-start unsupported");
        } catch (Throwable t) {
            Diag.log(this, "login bridge=error " + t);
        }
    }

    private String readAsset(String name) {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    private TextView providerPill(String label, boolean selected, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(14);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setTextColor(selected ? ThemeKit.onAccent(this) : ThemeKit.text(this));
        tv.setBackground(Glass.pill(this, selected));
        tv.setOnClickListener(click);
        return tv;
    }

    private void confirmSwitchToMcloud() {
        ThemeKit.dialog(this)
                .setTitle("切换到移动云盘？")
                .setMessage("两个云盘账号互相独立，同一时间只使用一个：\n"
                        + "• 切换不再退出已保存的天翼登录或清除移动云盘授权，来回切换无需重新登录。\n"
                        + "• 曲库/收藏/歌词同步仍按当前账号隔离；真正退出请用设置页的「退出登录」。")
                .setNegativeButton("取消", null)
                .setPositiveButton("切换到移动云盘", (d, w) -> CloudAccounts.switchToMcloud(this, () -> {
                    if (McloudClient.hasAuth(this)) CloudAccounts.openMainFresh(this);
                    else CloudAccounts.openMcloudFresh(this);
                    overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
                })).show();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void enterLibrary() {
        if (entered) {
            return;
        }
        entered = true;
        CookieManager.getInstance().flush();
        // 登录成功：先确认当前账号（拿到 encryptAccount）再进主页，歌词/封面缓存按账号目录读写
        AccountScope.discoverBlocking(this, 1800);
        Intent intent = new Intent(this, MainActivity.class);
        // 已有 MainActivity 时回到它，不把登录页留在返回栈；没有则新建
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
        finish();
    }

    private static final String LOGIN_FORM_JS =
            "(function(){var b=document.body;var t=(b&&b.innerText)?b.innerText:'';"
                    + "var f=!!document.getElementById('udb_login');"
                    + "var w=/(?:扫码登录|账号登录)/.test(t);"
                    + "return f||w||t.length<20;})()";

    /**
     * 登录成功后自动进入曲库。天翼登录页登录成功后 URL 仍可能停在 /web/login（页面内容其实已是云盘主页），
     * 所以不能只靠 URL：有登录 Cookie 时用 DOM 判断“登录表单是否已消失”。旧 Cookie 但登录表单还在时不触发。
     */
    private void maybeAutoEnter(String url) {
        if (entered || autoCheckPending || isFinishing() || isDestroyed()
                || url == null || webView == null) {
            return;
        }
        if (!url.startsWith("https://cloud.189.cn/") || url.contains("open.e.189.cn")) {
            return;
        }
        if (!hasLoginCookie()) {
            return;
        }
        autoCheckPending = true;
        final String checkUrl = url;
        try {
            webView.evaluateJavascript(LOGIN_FORM_JS, value -> {
                autoCheckPending = false;
                if (entered || isFinishing() || isDestroyed()) {
                    return;
                }
                boolean stillLoginForm = value != null && value.contains("true");
                Diag.log(LoginActivity.this, "login auto check url=" + checkUrl
                        + " loginForm=" + stillLoginForm);
                if (!stillLoginForm && hasLoginCookie()) {
                    Diag.log(LoginActivity.this, "login auto enter after success");
                    enterLibrary();
                }
            });
        } catch (Throwable ignored) {
            autoCheckPending = false;
        }
    }

    private boolean hasLoginCookie() {
        try {
            String cookies = CookieManager.getInstance().getCookie("https://cloud.189.cn");
            if (cookies == null) {
                return false;
            }
            for (String part : cookies.split(";")) {
                String p = part.trim();
                if (p.startsWith("COOKIE_LOGIN_USER=")
                        && p.length() > "COOKIE_LOGIN_USER=".length() + 4) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (webView != null) {
            webView.destroy();
            webView = null;
        }
        super.onDestroy();
    }

}
