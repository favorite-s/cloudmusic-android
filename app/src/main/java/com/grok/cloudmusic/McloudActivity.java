/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;

/**
 * 9.19.16 新增：中国移动云盘（原和彩云）独立入口。
 *
 * 第一阶段范围（只读、独立于天翼云盘曲库）：
 *  - 在 App 内打开 yun.139.com 官方网页，用户自行用手机号+验证码登录；本应用不接触验证码/密码；
 *  - 登录后页面发出的业务请求带 Authorization，注入的只读钩子只把该头交给原生校验并保存到应用私有 prefs；
 *  - 也可手动粘贴浏览器 F12 里的 Authorization 头；
 *  - 授权有效后递归列出个人云盘里的音频文件，点击通过 PlayerService 用官方返回的下载直链播放。
 * 不改天翼云盘曲库/收藏同步/上传；不写移动云盘内容。
 */
public class McloudActivity extends Activity {
    private static final String LOGIN_URL = "https://yun.139.com/w/";
    private static final String AUTH_HOOK_JS =
            "(function(){try{"
                    + "if(window.__cmAuthHookInstalled)return;window.__cmAuthHookInstalled=true;window.__mcloudAuth='';"
                    + "function remember(v){try{v=String(v||'').trim();if(!v)return;if(v.toLowerCase().indexOf('basic ')!==0)return;"
                    + "if(v.length>40&&v!==window.__mcloudAuth){window.__mcloudAuth=v;}}catch(e){}}"
                    + "var p=window.XMLHttpRequest&&window.XMLHttpRequest.prototype;"
                    + "if(p&&p.setRequestHeader){var o=p.setRequestHeader;p.setRequestHeader=function(k,v){try{if(String(k).toLowerCase()==='authorization')remember(v);}catch(e){}return o.apply(this,arguments);};}"
                    + "if(window.fetch){var f=window.fetch;window.fetch=function(input,init){try{var h=init&&init.headers;if(h){"
                    + "if(typeof h.get==='function'){var a=h.get('Authorization')||h.get('authorization');if(a)remember(a);}"
                    + "else{if(h.Authorization)remember(h.Authorization);if(h.authorization)remember(h.authorization);}}}catch(e){}return f.apply(this,arguments);};}"
                    + "}catch(e){}})();";

    private final Handler main = new Handler(Looper.getMainLooper());
    private FrameLayout root;
    private LinearLayout loginBox;
    private LinearLayout libraryBox;
    private WebView webView;
    private TextView loginStatus;
    private TextView statusView;
    private TextView titleView;
    private EditText filterBox;
    private ListView listView;

    private final ArrayList<McloudClient.Item> allItems = new ArrayList<>();
    private final ArrayList<McloudClient.Item> shownItems = new ArrayList<>();
    private boolean validatingAuth;
    private boolean scanning;
    /** 会话代次：旧授权的校验/旧扫描晚到一律丢弃，不能在切换账号后写列表或清掉新授权。 */
    private int authGeneration;
    private int scanGeneration;
    private boolean hookInstalledByDocStart;
    private boolean pollLoopRunning;

    /** 只允许官方登录域的 HTTPS 主文档；不把登录 Cookie/授权暴露给任意第三方网页。 */
    private static boolean isTrustedLoginUrl(String raw) {
        try {
            Uri u = Uri.parse(raw == null ? "" : raw);
            if (!"https".equalsIgnoreCase(String.valueOf(u.getScheme()))) return false;
            String h = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.ROOT);
            return h.equals("139.com") || h.endsWith(".139.com")
                    || h.equals("10086.cn") || h.endsWith(".10086.cn")
                    || h.equals("chinamobile.com") || h.endsWith(".chinamobile.com")
                    || h.equals("cmic.cn") || h.endsWith(".cmic.cn");
        } catch (Throwable t) {
            return false;
        }
    }

    private final Runnable authPollLoop = new Runnable() {
        @Override
        public void run() {
            if (!pollLoopRunning || isFinishing() || isDestroyed()) return;
            if (webView != null && loginBox != null && loginBox.getVisibility() == View.VISIBLE && !validatingAuth) {
                pollAuthFromPage(webView);
            }
            main.postDelayed(this, 1500L);
        }
    };

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override
        public int getCount() {
            return shownItems.size();
        }

        @Override
        public Object getItem(int position) {
            return position >= 0 && position < shownItems.size() ? shownItems.get(position) : null;
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            LinearLayout row;
            TextView title;
            TextView sub;
            if (convertView instanceof LinearLayout && ((LinearLayout) convertView).getChildCount() >= 2) {
                row = (LinearLayout) convertView;
                title = (TextView) row.getChildAt(0);
                sub = (TextView) row.getChildAt(1);
            } else {
                row = new LinearLayout(McloudActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(12), dp(10), dp(12), dp(10));
                row.setBackground(Glass.panel(McloudActivity.this));
                title = new TextView(McloudActivity.this);
                title.setTextSize(15);
                title.setTextColor(ThemeKit.text(McloudActivity.this));
                title.setSingleLine(true);
                title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
                sub = new TextView(McloudActivity.this);
                sub.setTextSize(12);
                sub.setTextColor(ThemeKit.sub(McloudActivity.this));
                sub.setPadding(0, dp(3), 0, 0);
                row.addView(title);
                row.addView(sub);
            }
            if (position >= 0 && position < shownItems.size()) {
                McloudClient.Item it = shownItems.get(position);
                title.setText(it.name);
                sub.setText(humanSize(it.size) + " · 点击播放（官方直链）");
            }
            row.setMinimumHeight(dp(56));
            return row;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.applyWindow(this);
        super.onCreate(savedInstanceState);
        // 9.19.16：两个云盘账号二选一。只有当前激活移动云盘时才允许进入；否则回天翼登录/主界面。
        if (!CloudAccounts.isMcloud(this)) {
            CloudAccounts.openTianyiLoginFresh(this);
            finish();
            return;
        }
        // 9.19.19：移动云盘登录成功后不再停留在独立只读页，直接进入同一个主界面（扫描/我喜欢的/本地全部复用）。
        if (McloudClient.hasAuth(this)) {
            CloudAccounts.openMainFresh(this);
            finish();
            return;
        }
        root = new FrameLayout(this);
        root.setBackground(ThemeKit.pageBackground(this));
        loginBox = buildLoginBox();
        libraryBox = buildLibraryBox();
        root.addView(loginBox, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        root.addView(libraryBox, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);
        if (McloudClient.hasAuth(this)) {
            showLibrary();
            scanLibrary(false);
        } else {
            showLogin();
        }
    }

    // ------------------------------------------------------------------
    // UI
    // ------------------------------------------------------------------

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private LinearLayout topBar(String titleText, boolean withAccount) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        TextView back = new TextView(this);
        back.setText("‹ 返回");
        back.setTextSize(15);
        back.setTextColor(ThemeKit.accent(this));
        back.setPadding(dp(4), dp(10), dp(14), dp(10));
        back.setOnClickListener(v -> finish());
        bar.addView(back);
        TextView title = new TextView(this);
        title.setText(titleText);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(ThemeKit.text(this));
        bar.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (withAccount) {
            titleView = title;
        }
        return bar;
    }

    private Button pillButton(String label, boolean primary, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(primary ? ThemeKit.onAccent(this) : ThemeKit.text(this));
        b.setBackground(Glass.pill(this, primary));
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setStateListAnimator(null);
        b.setOnClickListener(click);
        return b;
    }

    /** 两个云盘登录入口并排：移动云盘（当前选中）/ 天翼云盘；切换需明确确认，二者同一时间只登录一个。 */
    private LinearLayout providerBar() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, 0, 0, dp(6));
        Button ty = pillButton("天翼云盘", false, v -> confirmSwitchToTianyi());
        Button mc = pillButton("移动云盘（当前）", true, v ->
                android.widget.Toast.makeText(this, "当前登录：移动云盘", android.widget.Toast.LENGTH_SHORT).show());
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        row.addView(ty, lp1);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, dp(38), 1f);
        lp2.leftMargin = dp(6);
        row.addView(mc, lp2);
        return row;
    }

    private void confirmSwitchToTianyi() {
        ThemeKit.dialog(this)
                .setTitle("切换到天翼云盘？")
                .setMessage("两个云盘账号互相独立，同一时间只使用一个：\n"
                        + "• 切换不再清除移动云盘授权或天翼登录态，来回切换无需重新登录。\n"
                        + "• 曲库/收藏/歌词同步仍按当前账号隔离；真正退出请用设置页的「退出登录」。")
                .setNegativeButton("取消", null)
                .setPositiveButton("切换到天翼云盘", (d, w) -> CloudAccounts.switchToTianyi(this, () -> {
                    if (CloudAccounts.hasTianyiLogin()) CloudAccounts.openMainFresh(this);
                    else CloudAccounts.openTianyiLoginFresh(this);
                    overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
                })).show();
    }

    private LinearLayout buildLoginBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(6), dp(18), dp(14));
        box.addView(topBar("移动云盘登录", false));
        box.addView(providerBar());

        TextView sub = new TextView(this);
        sub.setText("中国移动云盘（原和彩云）官方网页登录");
        sub.setTextSize(13);
        sub.setTextColor(ThemeKit.sub(this));
        sub.setPadding(dp(4), dp(2), dp(4), dp(8));
        box.addView(sub);

        webView = new WebView(this);
        webView.setBackgroundColor(ThemeKit.bg(this));
        webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeKit.bg(this));
        bg.setStroke(dp(1), ThemeKit.isDark(this) ? 0x33FFFFFF : 0x14000000);
        bg.setCornerRadius(dp(18));
        webView.setBackground(bg);
        WebSettings st = webView.getSettings();
        st.setJavaScriptEnabled(true);
        st.setDomStorageEnabled(true);
        st.setDatabaseEnabled(true);
        st.setAllowFileAccess(false);
        st.setAllowContentAccess(false);
        st.setUseWideViewPort(true);
        st.setLoadWithOverviewMode(true);
        st.setSupportZoom(false);
        st.setBuiltInZoomControls(false);
        st.setDisplayZoomControls(false);
        st.setTextZoom(100);
        try {
            st.setSafeBrowsingEnabled(true);
        } catch (Throwable ignored) {
        }
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(webView, false);
        // 9.19.28：不再向网页暴露任何 @JavascriptInterface。登录授权只由本应用在主帧轮询读取，
        // 原生侧仍用 API 验证 token 有效性后才保存；第三方页面/iframe 无法直接调用桥。
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage message) {
                return true;
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request == null ? null : request.getUrl();
                String url = u == null ? "" : u.toString();
                if (isTrustedLoginUrl(url)) return false;
                Diag.log(McloudActivity.this, "mcloud login blocked navigation host=" + (u == null ? "" : u.getHost()));
                if (loginStatus != null) loginStatus.setText("已拦截非官方/非 HTTPS 跳转。请返回官方登录页继续操作。");
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!isTrustedLoginUrl(url)) {
                    Diag.log(McloudActivity.this, "mcloud login skip untrusted page");
                    return;
                }
                String host = "";
                try {
                    host = Uri.parse(url).getHost();
                } catch (Throwable ignored) {
                }
                Diag.log(McloudActivity.this, "mcloud login page finished host=" + host);
                installAuthHook(view);
                main.postDelayed(() -> pollAuthFromPage(view), 1200L);
                main.postDelayed(() -> pollAuthFromPage(view), 4000L);
            }
        });
        box.addView(webView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        loginStatus = new TextView(this);
        loginStatus.setTextSize(12);
        loginStatus.setTextColor(ThemeKit.sub(this));
        loginStatus.setLineSpacing(dp(2), 1f);
        loginStatus.setPadding(dp(4), dp(8), dp(4), dp(6));
        loginStatus.setText("请在上方官方页面用手机号 + 短信验证码登录（本应用不读取账号密码/验证码）。\n登录成功后会自动读取授权；若一直没反应，点「读取授权」或「手动粘贴」。");
        box.addView(loginStatus);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setPadding(0, dp(2), 0, 0);
        Button readBtn = pillButton("读取授权", true, v -> manualPollAuth());
        Button pasteBtn = pillButton("手动粘贴", false, v -> showManualAuthDialog());
        Button reloadBtn = pillButton("重新加载", false, v -> {
            if (webView != null) webView.loadUrl(LOGIN_URL);
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        btns.addView(readBtn, blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        blp2.leftMargin = dp(6);
        btns.addView(pasteBtn, blp2);
        LinearLayout.LayoutParams blp3 = new LinearLayout.LayoutParams(0, dp(40), 1f);
        blp3.leftMargin = dp(6);
        btns.addView(reloadBtn, blp3);
        box.addView(btns);
        return box;
    }

    private LinearLayout buildLibraryBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(6), dp(18), dp(12));
        box.addView(topBar("移动云盘", false));
        box.addView(providerBar());

        statusView = new TextView(this);
        statusView.setTextSize(12);
        statusView.setTextColor(ThemeKit.sub(this));
        statusView.setLineSpacing(dp(2), 1f);
        statusView.setPadding(dp(4), dp(2), dp(4), dp(8));
        statusView.setText("准备读取移动云盘曲库…");
        box.addView(statusView);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        Button refresh = pillButton("刷新曲库", true, v -> scanLibrary(true));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, dp(38), 1f);
        btns.addView(refresh, rlp);
        Button relogin = pillButton("清除授权并重新登录", false, v -> {
            ThemeKit.dialog(this).setTitle("清除移动云盘授权")
                    .setMessage("只清除本机保存的移动云盘 Authorization，不会删除云盘里的任何文件；之后可重新登录。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("清除", (d, w) -> {
                        authGeneration++;
                        scanGeneration++;
                        validatingAuth = false;
                        scanning = false;
                        McloudClient.clearAuth(this);
                        allItems.clear();
                        shownItems.clear();
                        adapter.notifyDataSetChanged();
                        showLogin();
                    }).show();
        });
        LinearLayout.LayoutParams rlp2 = new LinearLayout.LayoutParams(0, dp(38), 1.25f);
        rlp2.leftMargin = dp(6);
        btns.addView(relogin, rlp2);
        box.addView(btns);

        filterBox = new EditText(this);
        filterBox.setHint("筛选移动云盘歌曲（歌名 / 文件名）");
        filterBox.setSingleLine(true);
        filterBox.setTextSize(14);
        filterBox.setTextColor(ThemeKit.text(this));
        filterBox.setHintTextColor(ThemeKit.sub(this));
        filterBox.setBackground(Glass.panel(this));
        filterBox.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(8);
        box.addView(filterBox, flp);
        filterBox.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyItemFilter();
            }
        });

        listView = new ListView(this);
        listView.setDivider(null);
        listView.setDividerHeight(dp(6));
        listView.setPadding(0, dp(8), 0, dp(8));
        listView.setClipToPadding(false);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < shownItems.size()) playItem(shownItems.get(position));
        });
        box.addView(listView, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        TextView hint = new TextView(this);
        hint.setText("只读曲库：播放/试听移动云盘里的音频，不会上传、移动或删除云盘文件。播放由同一播放服务负责，返回后继续播放。");
        hint.setTextSize(11);
        hint.setTextColor(ThemeKit.sub(this));
        hint.setPadding(dp(4), dp(2), dp(4), dp(2));
        box.addView(hint);
        return box;
    }

    private void showLogin() {
        loginBox.setVisibility(View.VISIBLE);
        libraryBox.setVisibility(View.GONE);
        if (webView != null) {
            try {
                webView.onResume();
                webView.resumeTimers();
                webView.loadUrl(LOGIN_URL);
            } catch (Throwable ignored) {
            }
        }
    }

    private void showLibrary() {
        loginBox.setVisibility(View.GONE);
        libraryBox.setVisibility(View.VISIBLE);
        String masked = McloudClient.maskPhone(McloudClient.phoneFromAuth(McloudClient.storedAuth(this)));
        if (titleView != null) titleView.setText(masked.length() == 0 ? "移动云盘" : "移动云盘 · " + masked);
    }

    // ------------------------------------------------------------------
    // 登录态捕获 / 校验
    // ------------------------------------------------------------------

    private void installAuthHook(WebView view) {
        if (view == null || hookInstalledByDocStart) return;
        try {
            view.evaluateJavascript(AUTH_HOOK_JS, null);
        } catch (Throwable ignored) {
        }
    }

    private void manualPollAuth() {
        if (webView == null) return;
        pollAuthFromPage(webView);
        loginStatus.setText("正在向已登录页面读取授权…如仍无反应，请等页面加载完再点一次，或点「手动粘贴」。");
    }

    private void pollAuthFromPage(WebView view) {
        if (view == null || libraryBox.getVisibility() == View.VISIBLE) return;
        try {
            view.evaluateJavascript("(window.__mcloudAuth||'')", value -> {
                if (value == null) return;
                try {
                    Object v = new org.json.JSONTokener(value).nextValue();
                    if (v instanceof String) handleAuthCandidate((String) v, "poll");
                } catch (Throwable ignored) {
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static boolean plausibleAuth(String auth) {
        try {
            if (auth == null || !auth.regionMatches(true, 0, "Basic ", 0, 6)) return false;
            String s = new String(android.util.Base64.decode(auth.substring(6).trim(), android.util.Base64.DEFAULT),
                    java.nio.charset.StandardCharsets.UTF_8);
            String[] p = s.split(":", 3);
            return p.length >= 3 && p[1].length() >= 6 && p[2].length() >= 8;
        } catch (Throwable t) {
            return false;
        }
    }

    private void handleAuthCandidate(final String raw, final String source) {
        final String auth = McloudClient.normalizeAuth(raw);
        if (!plausibleAuth(auth)) {
            if ("manual".equals(source)) {
                loginStatus.setText("格式不对：应为 Authorization: Basic base64(\"pc:手机号:token\") 或仅粘贴其中的 base64 部分。");
            }
            return;
        }
        if (auth.equals(McloudClient.storedAuth(this))) {
            showLibrary();
            return;
        }
        final String oldPhone = McloudClient.phoneFromAuth(McloudClient.storedAuth(this));
        final String newPhone = McloudClient.phoneFromAuth(auth);
        final int ag = ++authGeneration;
        validatingAuth = true;
        loginStatus.setText("已捕获登录授权，正在验证…");
        new Thread(() -> {
            String err = null;
            try {
                McloudClient.listFiles(auth, "/", "");
            } catch (Throwable t) {
                err = OnlineSearch.shortMessage(t);
            }
            final String ferr = err;
            main.post(() -> {
                if (ag != authGeneration) return;
                validatingAuth = false;
                if (isFinishing() || isDestroyed()) return;
                if (ferr == null) {
                    if (oldPhone != null && oldPhone.length() > 0 && !oldPhone.equals(newPhone)) {
                        // 换号：先把旧账号的收藏/墓碑/歌词工作态清干净，再保存新授权，阻止跨账号合并上传。
                        CloudAccounts.onMcloudAccountLostOrChanged(this);
                    }
                    McloudClient.storeAuth(this, auth);
                    scanGeneration++;
                    scanning = false;
                    allItems.clear();
                    shownItems.clear();
                    adapter.notifyDataSetChanged();
                    Diag.log(this, "mcloud auth ok source=" + source + " account="
                            + McloudClient.maskPhone(McloudClient.phoneFromAuth(auth)));
                    loginStatus.setText("登录成功，正在进入云盘音乐…");
                    CloudAccounts.openMainFresh(this);
                    finish();
                } else {
                    Diag.log(this, "mcloud auth rejected source=" + source + " err=" + ferr);
                    loginStatus.setText("授权暂不可用：" + ferr + "\n请确认官方页面已登录成功；或稍后点「读取授权」重试。");
                }
            });
        }, "mcloud-auth-check").start();
    }

    private void showManualAuthDialog() {
        final EditText input = new EditText(this);
        input.setHint("Basic ... 或 base64 部分");
        input.setTextSize(13);
        input.setTextColor(ThemeKit.text(this));
        input.setHintTextColor(ThemeKit.sub(this));
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMinLines(3);
        int pad = dp(16);
        FrameLayout wrap = new FrameLayout(this);
        wrap.setPadding(pad, dp(4), pad, 0);
        wrap.addView(input);
        ThemeKit.dialog(this)
                .setTitle("手动粘贴 Authorization")
                .setMessage("在电脑浏览器登录 yun.139.com 后，按 F12 → Network 任选一个 yun.139.com 请求，复制请求头里的 Authorization 值（只填到本机）。")
                .setView(wrap)
                .setNegativeButton("取消", null)
                .setPositiveButton("验证并登录", (d, w) -> handleAuthCandidate(input.getText() == null ? "" : input.getText().toString().trim(), "manual"))
                .show();
    }

    // ------------------------------------------------------------------
    // 曲库扫描（只读）
    // ------------------------------------------------------------------

    private static boolean isAudioName(String name) {
        return McloudClient.isMusicName(name);
    }

    private static String humanSize(long n) {
        if (n <= 0) return "大小未知";
        if (n < 1024) return n + " B";
        if (n < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", n / 1024.0);
        if (n < 1024L * 1024L * 1024L) return String.format(Locale.US, "%.1f MB", n / 1024.0 / 1024.0);
        return String.format(Locale.US, "%.2f GB", n / 1024.0 / 1024.0 / 1024.0);
    }

    private void scanLibrary(boolean manual) {
        if (scanning) {
            if (manual) statusView.setText("正在扫描中，请稍候…");
            return;
        }
        final String auth = McloudClient.storedAuth(this);
        if (!McloudClient.hasAuth(this)) {
            showLogin();
            return;
        }
        scanning = true;
        final int gen = ++scanGeneration;
        statusView.setText("正在扫描移动云盘目录（仅音频文件）…");
        Diag.log(this, "mcloud scan start manual=" + manual);
        new Thread(() -> {
            final LinkedHashMap<String, McloudClient.Item> found = new LinkedHashMap<>();
            final HashSet<String> seenFolders = new HashSet<>();
            final ArrayDeque<String> queue = new ArrayDeque<>();
            queue.add("/");
            seenFolders.add("/");
            int folders = 0, pages = 0;
            String fatal = null;
            boolean authExpired = false;
            long lastUiAt = 0L;
            try {
                while (!queue.isEmpty() && folders < 400 && found.size() < 5000) {
                    String fid = queue.poll();
                    String cursor = "";
                    HashSet<String> seenCursors = new HashSet<>();
                    int guard = 0;
                    do {
                        McloudClient.ListPage pg = McloudClient.listFiles(auth, fid, cursor);
                        pages++;
                        for (McloudClient.Item it : pg.items) {
                            if (it == null) continue;
                            if (it.folder) {
                                if (it.id.length() > 0 && seenFolders.add(it.id)) queue.add(it.id);
                            } else if (isAudioName(it.name)) {
                                found.put(it.id, it);
                            }
                        }
                        String next = pg.nextCursor == null ? "" : pg.nextCursor;
                        if (next.length() == 0 || !seenCursors.add(next)) break;
                        cursor = next;
                        guard++;
                    } while (guard < 500);
                    folders++;
                    long now = System.currentTimeMillis();
                    if (manual && now - lastUiAt > 600L) {
                        lastUiAt = now;
                        final int ff = folders, fp = pages, fa = found.size();
                        main.post(() -> {
                            if (gen != scanGeneration || !scanning || isFinishing() || isDestroyed()) return;
                            statusView.setText("正在扫描移动云盘… 已看 " + ff + " 个目录 / " + fp + " 页，找到音频 " + fa + " 首");
                        });
                    }
                }
            } catch (McloudClient.AuthExpiredException ae) {
                authExpired = true;
                fatal = ae.getMessage();
            } catch (Throwable t) {
                fatal = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : " " + t.getMessage());
            }
            final ArrayList<McloudClient.Item> list = new ArrayList<>(found.values());
            Collections.sort(list, new Comparator<McloudClient.Item>() {
                @Override
                public int compare(McloudClient.Item a, McloudClient.Item b) {
                    return String.valueOf(a.name).compareToIgnoreCase(String.valueOf(b.name));
                }
            });
            final boolean fExpired = authExpired;
            final String ffatal = fatal;
            final int ff = folders, fp = pages;
            main.post(() -> {
                if (gen != scanGeneration) return;
                scanning = false;
                if (isFinishing() || isDestroyed()) return;
                if (fExpired) {
                    McloudClient.clearAuth(this);
                    CloudAccounts.onMcloudAccountLostOrChanged(this);
                    allItems.clear();
                    shownItems.clear();
                    adapter.notifyDataSetChanged();
                    Diag.log(this, "mcloud scan auth expired folders=" + ff + " pages=" + fp);
                    showLogin();
                    loginStatus.setText("移动云盘登录已失效：" + (ffatal == null ? "" : ffatal) + "\n请重新登录。");
                    return;
                }
                if (ffatal != null) {
                    Diag.log(this, "mcloud scan fail folders=" + ff + " pages=" + fp + " err=" + ffatal);
                    statusView.setText("扫描失败：" + ffatal + "\n已保留之前列出的 " + allItems.size() + " 首。");
                    return;
                }
                allItems.clear();
                allItems.addAll(list);
                applyItemFilter();
                Diag.log(this, "mcloud scan done audio=" + list.size() + " folders=" + ff + " pages=" + fp);
            });
        }, "mcloud-scan").start();
    }

    private void applyItemFilter() {
        String q = filterBox == null || filterBox.getText() == null ? ""
                : filterBox.getText().toString().trim().toLowerCase(Locale.ROOT);
        shownItems.clear();
        if (q.length() == 0) {
            shownItems.addAll(allItems);
        } else {
            for (McloudClient.Item it : allItems) {
                if (it != null && it.name != null && it.name.toLowerCase(Locale.ROOT).contains(q)) {
                    shownItems.add(it);
                }
            }
        }
        adapter.notifyDataSetChanged();
        if (!scanning && statusView != null && allItems.size() > 0) {
            statusView.setText("共找到 " + allItems.size() + " 首音频"
                    + (q.length() > 0 ? "，当前筛选显示 " + shownItems.size() + " 首" : "")
                    + " · 点击歌曲即可播放");
        } else if (!scanning && statusView != null && allItems.size() == 0 && filterBox != null) {
            statusView.setText("没有找到音频文件。若歌曲在子目录/相册里，请确认移动云盘里文件类型是音频；可点「刷新曲库」重试。");
        }
    }

    private void playItem(final McloudClient.Item item) {
        if (item == null || item.id == null || item.id.length() == 0) return;
        final String auth = McloudClient.storedAuth(this);
        statusView.setText("正在获取播放地址：" + item.name + " …");
        new Thread(() -> {
            String url = null;
            String err = null;
            try {
                url = McloudClient.getDownloadUrl(auth, item.id);
            } catch (Throwable t) {
                err = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : " " + t.getMessage());
            }
            final String fu = url, fe = err;
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (fu != null && fu.length() > 0) {
                    try {
                        String host = "";
                        try {
                            host = Uri.parse(fu).getHost();
                        } catch (Throwable ignored) {
                        }
                        Diag.log(this, "mcloud play start id=" + item.id + " host=" + host);
                        PlayerService.startPlay(McloudActivity.this, fu, item.name, "mcloud:" + item.id);
                        statusView.setText("正在播放：" + item.name + "（播放控制见通知栏/系统媒体面板）");
                    } catch (Throwable t) {
                        statusView.setText("播放启动失败：" + OnlineSearch.shortMessage(t));
                    }
                } else {
                    Diag.log(this, "mcloud play url fail id=" + item.id + " err=" + fe);
                    statusView.setText("获取播放地址失败：" + (fe == null ? "未知错误" : fe));
                }
            });
        }, "mcloud-play-url").start();
    }

    @Override
    public void onBackPressed() {
        if (loginBox != null && loginBox.getVisibility() == View.VISIBLE && webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null && loginBox != null && loginBox.getVisibility() == View.VISIBLE) {
            try {
                webView.onResume();
            } catch (Throwable ignored) {
            }
            if (!pollLoopRunning) {
                pollLoopRunning = true;
                main.postDelayed(authPollLoop, 1500L);
            }
        }
    }

    @Override
    protected void onPause() {
        pollLoopRunning = false;
        main.removeCallbacks(authPollLoop);
        if (webView != null && loginBox != null && loginBox.getVisibility() == View.VISIBLE) {
            try {
                webView.onPause();
            } catch (Throwable ignored) {
            }
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        if (webView != null) {
            try {
                webView.destroy();
            } catch (Throwable ignored) {
            }
            webView = null;
        }
        super.onDestroy();
    }
}
