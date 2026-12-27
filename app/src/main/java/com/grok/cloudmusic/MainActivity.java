/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.Manifest;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.content.Intent;
import android.content.IntentFilter;
import android.text.TextUtils;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.AdapterView;
import android.widget.Button;
import android.graphics.Bitmap;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {
    public static MainActivity current;
    /** 在线上传跨Activity生命周期：只有发起时的实例世代仍有效才更新UI/写曲库。 */
    private static final java.util.concurrent.atomic.AtomicInteger UPLOAD_LIFECYCLE =
            new java.util.concurrent.atomic.AtomicInteger();
    private int uploadLifecycle;
    /** SettingsActivity 恢复已删除歌曲后置 true，回主页时重读 library.json */
    public static volatile boolean libraryNeedsReload;
    /** 云盘整理成功后：回主页时自动按新的扫描范围重扫一次 */
    public static volatile boolean rescanAfterResume;
    /** 从登录页「先听本机音乐」进入：不强制跳登录，直接看本地音乐 tab。 */
    private boolean localOnly;
    private static final long MIN_SONG = 2L * 1024 * 1024;
    private static final long MAX_SONG = 150L * 1024 * 1024;
    private static final String TAG_G = "CloudMusic";
    private static final int PAGE_SIZE = 60;
    private static final int PAGE_COUNT = 1000;
    private static final int TAB_COUNT = 4;
    /** 必须是 TAB_COUNT 的倍数，否则 500+tabIndex 的取模会错位。 */
    private static final int PAGE_START = 504;
    private static final String TAG_EMPTY = "cmEmptyView";
    private static final String TAG_ONLINE_STATUS = "cmOnlineStatus";
    private static final String TAG_ONLINE_EMPTY = "cmOnlineEmpty";
    private static final String TAG_DEVICE_INFO = "cmDeviceInfo";
    private static final String TAG_DEVICE_EMPTY = "cmDeviceEmpty";
    private static final int REQ_IMPORT_LOCAL = 5301;
    private static final int REQ_SCAN_LOCAL_MEDIA = 5302;
    private static final int MAX_IN_FLIGHT = 4;
    private static final String LIST_URL =
            "https://cloud.189.cn/api/open/file/listFiles.action?pageSize=60&pageNum=%d&mediaType=0&folderId=%s&iconOption=5&orderBy=name&descending=false";
    private static final String INFO_URL =
            "https://cloud.189.cn/api/portal/getFileInfo.action?fileId=";
    /** 网页“下载”按钮用的取链接口；它的 fileDownloadUrl 是真正的直链（不再走 downloadFile.action 的 50KB/s 限速跳转） */
    private static final String FAST_URL_API =
            "https://cloud.189.cn/api/open/file/getFileDownloadUrl.action?noCache=%d&fileId=%s&dt=1";
    private static final String BOOTSTRAP =
            "(function(){window.__cmFetch=function(id,url){fetch(url,{credentials:'include',headers:{'Accept':'application/json;charset=UTF-8'}})" +
                    ".then(function(r){return r.text();})" +
                    ".then(function(text){text=text.replace(/\"id\":(\\d+)/g,'\"id\":\"$1\"');CloudBridge.onResult(id,'__CM_NONCE__',text);})" +
                    ".catch(function(e){CloudBridge.onError(id,'__CM_NONCE__',String(e));});};return 'ok';})()";
    /** 每次Activity实例随机生成，只注入BOOTSTRAP闭包；旧页面/伪造脚本没有当前nonce且请求ID必须真在等待。 */
    private final String bridgeNonce = java.util.UUID.randomUUID().toString().replace("-", "");
    private final java.util.Set<String> pendingBridgeIds =
            java.util.Collections.synchronizedSet(new java.util.HashSet<String>());

    private final Handler main = new Handler(Looper.getMainLooper());
    /** 输入搜索词时防抖：连续输入只在停顿后重算一次，避免每个字符都同步 buildGroupPlan/filter 卡主线程。 */
    private final Runnable searchFilterDebounce = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (tabIndex == 0 || tabIndex == 1) applyFilter();
        }
    };
    private final List<Song> all = new ArrayList<Song>();
    private final List<Song> shownLocal = new ArrayList<Song>();
    private final List<Song> shownFav = new ArrayList<Song>();
    /** 当前页的数据，播放上一首/下一首跟它走 */
    private List<Song> shown = shownLocal;
    private final List<Runnable> pendingJs = new ArrayList<Runnable>();
    private final Map<String, Song> found = new LinkedHashMap<String, Song>();
    private final ArrayDeque<ScanTask> scanQueue = new ArrayDeque<ScanTask>();
    private final Set<String> seenFolders = new HashSet<String>();
    private final Set<Long> seenSizes = new HashSet<Long>();

    private WebView apiWeb;
    /** 仅用于打开 GD 官网计算新版接口签名（1x1 隐藏，不用来取链） */
    private WebView gdSignWeb;
    /** LX Music 自定义音源 JS 运行时（1x1 隐藏；网络/加解密走 AndroidLx bridge） */
    private WebView lxWeb;
    private String prefetchSongId;
    private final java.util.ArrayDeque<String> prefetchQueue = new java.util.ArrayDeque<>();
    private boolean prefetchBusy;
    private int prefetchSeq;
    /** 天翼云盘直链有时效：实测 4 分钟还能放，6 分多钟会 403；4 分钟内可复用，久了先刷新，刷新失败才当兜底 */
    private static final long URL_TTL_MS = 4L * 60L * 1000L;
    /** 快播完时刷新下一首直链：只要不是 1 分钟内拿到的，就重新解析一次 */
    private static final long AUTO_REFRESH_MS = 60L * 1000L;
    /** 原生 HTTP 取链（不依赖 WebView，息屏时也能用） */
    private boolean nativeFetchBusy;
    private String nativeFetchSongId;
    private long nativeFetchAt;
    /** 随机播放：当前列表的一份固定洗牌顺序；预取和自动下一首都查它，保证“缓存的就是下一首” */
    private final ArrayList<String> shuffleOrder = new ArrayList<>();
    private int shufflePos = -1;
    private String shuffleListStamp = "";
    /** 预加载开着时，正在为哪首歌提前缓存音频（null=没有） */
    private String preloadNextId;
    /** 主播放流程的 dlWeb 还在截获直链：预取让路，避免两个下载回调串台 */
    private boolean mainDlPending;
    /** apiWeb 主文档加载失败（停在错误页）时为 true，此时不能注入 BOOTSTRAP */
    private boolean apiLoadFailed;
    private int apiReloadAttempts;
    private WebView dlWeb;
    private EditText searchBox;
    private TextView statusView;
    private TextView emptyLocal;
    private TextView emptyFav;
    private DiscView barCover;
    private TextView barTitle;
    private TextView barSub;
    private ImageView playButton;
    private Button scanButton;
    private Button relogin;
    private SongAdapter adapterLocal;
    private SongAdapter adapterFav;
    private Song pendingSong;
    private OnlineSearch.Track onlinePlayingTrack;
    private ListView listLocal;
    private ListView listFav;
    private int shownLimit = 150;
    /** 搜索时是否要等搜索结束（清空）后高亮/定位到某一首（点击搜索结果时设置） */
    private String pendingLocateId;
    /** 从搜索结果点歌后，回到主页时再定位一次（防止打开播放页期间 ListView 滚动丢失） */
    private String homeLocateId;
    /** 定位重试序号：新的点击/返回定位会让旧的重试自动失效 */
    private int locateSeq;
    /** 从底部播放条进入封面页，返回时定位到当前歌曲位置 */
    private boolean locateCurrentOnReturn;
    /** 上一次筛选的查询串：查询变化时结果列表回到顶部，避免残留旧滚动位置把前几首藏起来 */
    private String lastFilterQuery = "";
    private String searchHighlightId;
    private int totalLocal;
    private int totalFav;
    private boolean favOnly;
    private TextView tabLocalView;
    private TextView tabFavView;
    private TextView tabOnlineView;
    private TextView tabDeviceView;
    private ViewPager2 pager;
    private int tabIndex;
    /** 10.2.27：最近一次无搜索筛选时的当前标签队列；搜索只影响显示，不让上/下一首失效或跳错。 */
    private final ArrayList<Song> playbackBaseQueue = new ArrayList<>();
    private int scrollLocal;
    private int scrollFav;
    // ---- 第二版：主页第三个「在线」标签 ----
    private final ArrayList<OnlineSearch.Track> onlineTracks = new ArrayList<OnlineSearch.Track>();
    private final java.util.HashMap<String, String> onlineRowState = new java.util.HashMap<String, String>();
    private final java.util.HashMap<String, Integer> onlineRowPct = new java.util.HashMap<String, Integer>();
    private final java.util.HashSet<String> onlineRowOk = new java.util.HashSet<String>();
    private android.widget.BaseAdapter onlineAdapter;
    private boolean onlineSearching;
    private boolean onlineHasResult;
    private String onlineQuery = "";
    private String onlineErrors = "";
    private int onlineSearchSeq;
    private int onlinePlaySeq;
    private String onlineLastTriggerQuery = "";
    private long onlineLastTriggerAt;
    /** 上传成功的那首：用户切回「云盘音乐」时清掉在线搜索词并定位，立即可见，不用点扫描。 */
    private String uploadedRevealId;
    // ---- 云盘 /云盘音乐 前台轻量刷新（B：上传后三端互见；只读云端文件树，不写共享 schema） ----
    private boolean cloudFolderRefreshBusy;
    private long cloudFolderLastFavSyncAt;
    /** 9.19.16：轻量目录刷新失败时退避（20s→40s→…最多5分钟），别对异常接口每20秒死磕。 */
    private volatile int cloudFolderFailStreak;
    private volatile long cloudFolderBackoffUntil;
    /** 上一次在 /云盘音乐 里见到的音频 id（逗号分隔）；用于发现“被用户移走/删掉”的文件并核实。 */
    private static final String PREF_CLOUD_FOLDER_SEEN = "cloudFolderSeenAudioIds";
    private final Runnable cloudFolderTick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            requestCloudFolderRefresh();
            main.postDelayed(this, 20000L);
        }
    };
    /** 收藏同步完成信号：FavoritesSync 无广播，前台轻量轮询 lastSuccessAt，变化就补一次目录刷新。 */
    private final Runnable cloudFolderSyncWatch = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            long at = FavoritesSync.lastSuccessAt();
            if (at > cloudFolderLastFavSyncAt) {
                cloudFolderLastFavSyncAt = at;
                requestCloudFolderRefresh();
            }
            main.postDelayed(this, 2000L);
        }
    };
    // ---- 收藏页同步状态行 / 手动同步按钮 / 前台自动拉取（2026-12-20 用户反馈） ----
    private LinearLayout favSyncBar;
    private TextView favSyncTitle;
    private TextView favSyncSub;
    private TextView favSyncBtn;
    private int totalFavRaw;
    private int favMergedCount;
    private int localMergedCount;
    private long lastFavAutoRequestAt;
    private boolean favSyncTickFirst;
    private String favSyncTitleShown = "";
    private String favSyncSubShown = "";
    private String favSyncBtnShown = "";
    /** 每 500ms 只更新收藏页状态行（同步中 / 上次成功时间 / 失败提示），不重建列表。 */
    private final Runnable favSyncUiTick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            updateFavSyncBarVisibility();
            updateFavSyncBar();
            main.postDelayed(this, 500L);
        }
    };
    /** 前台每 2 分钟与回前台后核对一次云端名单；已有 running/dirty/20s 节流则跳过。 */
    private final Runnable favSyncPeriodicTick = new Runnable() {
        @Override
        public void run() {
            if (!resumed) return;
            String reason = favSyncTickFirst ? "foreground" : "periodic";
            favSyncTickFirst = false;
            maybeRequestAutomaticFavoritesSync(reason);
            main.postDelayed(this, 120000L);
        }
    };
    // ---- 第四版：主页第四个「本地音乐」标签（云盘下载 + 本机导入，设备级） ----
    private final ArrayList<Song> deviceSongs = new ArrayList<Song>();
    /** 本地音乐未应用搜索框筛选前的真实总数（被旧搜索词挡住时标题仍能看出已有多少首）。 */
    private int deviceTotalCount;
    private volatile boolean localCacheScanning;
    private android.widget.BaseAdapter deviceAdapter;
    private boolean userScrolling;
    /** 手势保护状态：0=还没判定；1=按竖向锁定（禁 pager）；2=明确横向（放行 pager）。 */
    private float pagerGuardX;
    private float pagerGuardY;
    private int pagerGuardState;
    private final java.util.HashSet<String> allIds = new java.util.HashSet<>();
    private android.os.FileObserver[] localFileObservers;
    private final Runnable downloadBadgeRefresh = new Runnable() {
        @Override
        public void run() {
            refreshDownloadStates();
        }
    };
    private final Downloads.Listener downloadsListener = new Downloads.Listener() {
        @Override
        public void onDownloadChanged(final Song song, final boolean finished, final boolean ok) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (isFinishing()) {
                        return;
                    }
                    updateDownloadViews();
                    if (finished && tabIndex == 3) {
                        refreshDeviceViews();
                    }
                    if (finished && statusView != null) {
                        statusView.setText((ok ? "已下载：" : "下载失败：") + displayName(song));
                    }
                }
            });
        }
    };
    private long lastStreamAt;
    private ScrollRail railLocal;
    private ScrollRail railFav;
    private int retryCount;
    private int playToken;
    /** 9.19.16：云盘文件被删除后自动移除并跳过；每分钟最多自动跳 5 首，避免一批失效条目把接口打爆。 */
    private int missingAutoSkips;
    private long missingAutoSkipWindowAt;
    private int loadToken = -1;
    /** onInfo 已接管当前 playToken 的取链；原生兜底看到这个就不再重复起播 */
    private int urlInfoToken = -1;
    /** 原生取链直接起播的 playToken；迟到的 onInfo 看到相同 token 就跳过 */
    private int nativePlaybackToken = -1;
    /** 原生快速取链拿到的 URL（不走 WebView 的 50KB/s 限速跳转） */
    private final Set<String> fastUrlIds = new HashSet<String>();
    /** WebView 兜底取链已经为哪个 playToken 启动过，避免重复 */
    private int webviewFetchToken = -1;
    private final java.util.HashMap<String, String> urlCache = new java.util.HashMap<>();
    private final java.util.HashMap<String, Long> urlCacheTime = new java.util.HashMap<>();
    private int sortMode;
    /** 默认排序（扫描顺序）基准：排序会原地改 all，需记住原始顺序才能从其他排序切回来。 */
    private final java.util.HashMap<String, Integer> scanOrder = new java.util.HashMap<>();
    private KaraokeText barKaraoke;
    private boolean apiReady;
    private boolean playRx;
    private boolean scanning;
    /** 扫描中有页面失败/解析失败/被取消：结果不完整，不能覆盖旧曲库。 */
    private boolean scanHadError;
    private boolean organizeSnapshot;
    private boolean mergeSnapshot;
    private long favoriteRevision;
    private long playRequestAt;
    private int inFlight;
    private boolean tagPassStarted;

    private static class ScanTask {
        final String folderId;
        final int page;

        ScanTask(String folderId, int page) {
            this.folderId = folderId;
            this.page = page;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        uploadLifecycle = UPLOAD_LIFECYCLE.incrementAndGet();
        // 公开发布版：不自动替用户打开任何云盘登录页，也不内置账号。未登录时主界面显示登录入口，由用户自行选择。
        // 账号级歌词/封面缓存：启动即确定当前账号；升级首次或刚登录时短暂获取账号标识并迁移旧缓存
        if (!CloudAccounts.isMcloud(this)) {
            AccountScope.discoverBlocking(this, 1500);
            AccountScope.migrateLegacyLibrary(this);
        }
        if (savedInstanceState != null) {
            scrollLocal = savedInstanceState.getInt("scrollLocal", 0);
            scrollFav = savedInstanceState.getInt("scrollFav", 0);
            tabIndex = savedInstanceState.getInt("tabIndex", 0);
            shownLimit = Math.max(150, savedInstanceState.getInt("shownLimit", 150));
        }
        if (tabIndex < 0 || tabIndex >= TAB_COUNT) {
            tabIndex = 0;
        }
        localOnly = getIntent().getBooleanExtra("localOnly", false);
        if (localOnly) tabIndex = 3;
        sortMode = getSharedPreferences("ui", MODE_PRIVATE).getInt("sortMode", 0);
        if (sortMode < 0 || sortMode > 3) {
            sortMode = 0;
        }
        current = this;
        Diag.log(this, "MainActivity onCreate dark=" + ThemeKit.isDark(this));
        ThemeKit.applyWindow(this);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ThemeKit.pageBackground(this));
        root.setPadding(dp(16), dp(12), dp(16), 0);

        PagerTouchBar header = new PagerTouchBar(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView menu = new ImageView(this);
        menu.setImageResource(R.drawable.ic_menu);
        menu.setColorFilter(ThemeKit.text(this));
        menu.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        menu.setOnClickListener(v -> {
            startActivity(new Intent(this, SettingsActivity.class));
            overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left);
        });
        LinearLayout.LayoutParams menuLp = new LinearLayout.LayoutParams(dp(34), dp(30));
        menuLp.rightMargin = dp(6);
        header.addView(menu, menuLp);
        TextView title = new TextView(this);
        title.setText("云盘音乐");
        title.setTextSize(28);
        title.setTextColor(ThemeKit.text(this));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        scanButton = new Button(this);
        scanButton.setText("扫描");
        scanButton.setEnabled(false);
        scanButton.setAllCaps(false);
        scanButton.setTextSize(13);
        scanButton.setTextColor(ThemeKit.onAccent(this));
        scanButton.setPadding(dp(14), 0, dp(14), 0);
        scanButton.setMinWidth(0);
        scanButton.setMinimumWidth(0);
        scanButton.setBackground(Glass.pill(this, true));
        relogin = new Button(this);
        relogin.setText("登录");
        relogin.setAllCaps(false);
        relogin.setTextSize(13);
        relogin.setTextColor(ThemeKit.text(this));
        relogin.setPadding(dp(14), 0, dp(14), 0);
        relogin.setMinWidth(0);
        relogin.setMinimumWidth(0);
        relogin.setBackground(Glass.pill(this, false));
        // 已登录时隐藏“登录”入口；登录态可能在 LoginActivity 成功返回后才变化，onResume 会再刷新。
        updateReloginVisibility();
        LinearLayout.LayoutParams smallBtn = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        smallBtn.leftMargin = dp(8);
        ImageView sortButton = new ImageView(this);
        sortButton.setImageResource(R.drawable.ic_sort);
        sortButton.setColorFilter(ThemeKit.text(this));
        sortButton.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        sortButton.setPadding(dp(9), dp(9), dp(9), dp(9));
        sortButton.setBackground(Glass.pill(this, false));
        sortButton.setOnClickListener(v -> showSortDialog());
        header.addView(sortButton, headerButton(40));
        header.addView(scanButton, headerButton(0));
        header.addView(relogin, headerButton(0));

        searchBox = new EditText(this);
        searchBox.setHint("搜索");
        searchBox.setSingleLine(true);
        searchBox.setTextSize(15);
        searchBox.setTextColor(ThemeKit.text(this));
        searchBox.setHintTextColor(ThemeKit.sub(this));
        searchBox.setPadding(dp(16), dp(10), dp(16), dp(10));
        searchBox.setBackground(Glass.panel(this));


        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(4), dp(6), 0, dp(2));
        tabLocalView = new TextView(this);
        final TextView tabLocal = tabLocalView;
        tabLocal.setText("云盘音乐");
        tabLocal.setTextSize(14);
        tabLocal.setGravity(Gravity.CENTER);
        tabLocal.setPadding(dp(10), dp(6), dp(14), dp(6));
        tabFavView = new TextView(this);
        final TextView tabFav = tabFavView;
        tabFav.setText("我喜欢的");
        tabFav.setTextSize(14);
        tabFav.setGravity(Gravity.CENTER);
        tabFav.setPadding(dp(14), dp(6), dp(10), dp(6));
        tabOnlineView = new TextView(this);
        final TextView tabOnline = tabOnlineView;
        tabOnline.setText("在线");
        tabOnline.setTextSize(14);
        tabOnline.setGravity(Gravity.CENTER);
        tabOnline.setPadding(dp(14), dp(6), dp(10), dp(6));
        tabDeviceView = new TextView(this);
        final TextView tabDevice = tabDeviceView;
        tabDevice.setText("本地音乐");
        tabDevice.setTextSize(14);
        tabDevice.setGravity(Gravity.CENTER);
        tabDevice.setPadding(dp(14), dp(6), dp(10), dp(6));
        View.OnClickListener tabClick = v -> {
            Haptics.tap(this);
            if (pager != null) {
                int target = v == tabFav ? 1 : (v == tabOnline ? 2 : (v == tabDevice ? 3 : 0));
                int current = pager.getCurrentItem();
                int currentIndex = ((current % TAB_COUNT) + TAB_COUNT) % TAB_COUNT;
                int delta = target - currentIndex;
                if (delta != 0) {
                    pager.setCurrentItem(current + delta, true);
                }
            }
        };
        tabLocal.setTextColor(ThemeKit.accent(this));
        tabFav.setTextColor(ThemeKit.sub(this));
        tabOnline.setTextColor(ThemeKit.sub(this));
        tabDevice.setTextColor(ThemeKit.sub(this));
        tabLocal.setOnClickListener(tabClick);
        tabFav.setOnClickListener(tabClick);
        tabOnline.setOnClickListener(tabClick);
        tabDevice.setOnClickListener(tabClick);

        statusView = new TextView(this);
        statusView.setTextSize(12);
        statusView.setTextColor(ThemeKit.dim(this));
        statusView.setPadding(dp(8), dp(8), dp(8), dp(8));
        statusView.setText("正在连接天翼云盘…");

        adapterLocal = new SongAdapter(this, shownLocal);
        adapterFav = new SongAdapter(this, shownFav);
        adapterLocal.setOnFavChanged(this::onFavQuick);
        adapterFav.setOnFavChanged(this::onFavQuick);
        adapterLocal.setOnDownloadClicked(this::onDownloadButtonClicked);
        adapterFav.setOnDownloadClicked(this::onDownloadButtonClicked);
        startLocalFileObservers();
        onlineAdapter = createOnlineAdapter();
        deviceAdapter = createDeviceAdapter();

        pager = new ViewPager2(this);
        pager.setOrientation(ViewPager2.ORIENTATION_HORIZONTAL);
        // 恢复原生 ViewPager2 翻页：页面跟手横向滑动、松手回弹/吸附，tab 点击同样平滑滑到目标页。
        pager.setUserInputEnabled(true);
        pager.setOffscreenPageLimit(1);
        pager.setAdapter(new PagesAdapter());
        // 原生滑动配原版轻微的淡入淡出+缩放（不做横向位移），避免叠影并保留以前那种桌面翻页感。
        pager.setPageTransformer(new ViewPager2.PageTransformer() {
            @Override
            public void transformPage(View page, float position) {
                float abs = Math.min(1f, Math.abs(position));
                page.setAlpha(1f - 0.28f * abs);
                page.setScaleX(1f - 0.02f * abs);
                page.setScaleY(1f - 0.02f * abs);
                page.setTranslationX(0f);
            }
        });
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override
            public void onPageSelected(int position) {
                int index = position % TAB_COUNT;
                tabIndex = index;
                favOnly = index == 1;
                shown = index == 1 ? shownFav : (index == 3 ? deviceSongs : shownLocal);
                refreshTabStyle(tabLocalView, tabFavView);
                syncPageRefs();
                updateSearchHintForTab();
                if (index == 0 && uploadedRevealId != null) {
                    final String reveal = uploadedRevealId;
                    uploadedRevealId = null;
                    if (searchBox != null && searchBox.getText().length() > 0) {
                        searchBox.setText("");
                    }
                    lastFilterQuery = "";
                    main.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            pendingLocateId = reveal;
                            homeLocateId = reveal;
                            locateHomeSong(reveal);
                        }
                    }, 260L);
                }
                if (index == 2) {
                    refreshOnlineViews();
                } else if (index == 3) {
                    refreshDeviceViews();
                } else if (!lastFilterQuery.equals(currentQuery())) {
                    applyFilter();
                }
                capturePlaybackBaseQueue();
                updateLibraryStatus();
                if (index == 0) {
                    // 打开「云盘音乐」页：马上轻量拉一次 /云盘音乐，不等 20s tick
                    requestCloudFolderRefresh();
                }
                // 切标签后按新列表重新预取上下 2 首，避免用另一个标签的相邻歌曲
                // 没在播放时不要触发随机缓存下载：只是切标签/搜索定位，不应该后台吞流量
                if (pendingSong != null && (PlayerService.playing() || PlayerService.hasPrepared())) {
                    prefetchAround(pendingSong);
                }
            }
        });
        // 注册回调后再落初始页，确保恢复 savedInstanceState 的非零 tab 时 favOnly/shown/标题样式同步初始化。
        pager.setCurrentItem(PAGE_START + tabIndex, false);

        LinearLayout bar = buildPlayerBar();

        root.addView(header, matchWrap());
        LinearLayout.LayoutParams searchLp = matchWrap();
        searchLp.topMargin = dp(14);
        root.addView(searchBox, searchLp);
        PagerTouchBar tabBar = new PagerTouchBar(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setGravity(Gravity.CENTER_VERTICAL);
        tabBar.setBackground(Glass.panel(this));
        tabBar.setPadding(dp(6), dp(4), dp(6), dp(4));
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tabLocal.setGravity(Gravity.CENTER);
        tabFav.setGravity(Gravity.CENTER);
        tabOnline.setGravity(Gravity.CENTER);
        tabDevice.setGravity(Gravity.CENTER);
        tabLocal.setPadding(0, dp(8), 0, dp(8));
        tabFav.setPadding(0, dp(8), 0, dp(8));
        tabOnline.setPadding(0, dp(8), 0, dp(8));
        tabDevice.setPadding(0, dp(8), 0, dp(8));
        tabBar.addView(tabLocal, tabLp);
        tabBar.addView(tabFav, tabLp);
        tabBar.addView(tabOnline, tabLp);
        tabBar.addView(tabDevice, tabLp);
        header.bind(pager);
        tabBar.bind(pager);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(4);
        root.addView(tabBar, barLp);

        favSyncBar = buildFavSyncBar();
        root.addView(favSyncBar, matchWrap());
        root.addView(statusView, matchWrap());
        updateFavSyncBarVisibility();
        root.addView(pager, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        root.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(72)));
        apiWeb = new WebView(this);
        dlWeb = new WebView(this);
        gdSignWeb = new WebView(this);
        lxWeb = new WebView(this);
        root.addView(apiWeb, new LinearLayout.LayoutParams(1, 1));
        root.addView(dlWeb, new LinearLayout.LayoutParams(1, 1));
        root.addView(gdSignWeb, new LinearLayout.LayoutParams(1, 1));
        root.addView(lxWeb, new LinearLayout.LayoutParams(1, 1));
        setContentView(root);
        GdSigner.attach(gdSignWeb);
        LxRuntime.attach(lxWeb);

        searchBox.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (tabIndex == 2) {
                    refreshOnlineLabels();
                    return;
                }
                if (tabIndex == 3) {
                    refreshDeviceViews();
                    return;
                }
                main.removeCallbacks(searchFilterDebounce);
                // 清空搜索立即恢复完整列表；连续输入 110ms 内只保留最后一次，减少 applyFilter SLOW 卡顿。
                int len = s == null ? 0 : s.length();
                if (len == 0) applyFilter();
                else main.postDelayed(searchFilterDebounce, 110L);
            }
        });
        // 回车/搜索键：只确认当前输入，不把焦点交给 ViewPager/列表；否则光标消失、键盘还在但打字没反应
        searchBox.setOnEditorActionListener((v, actionId, event) -> {
            boolean keyEnter = event != null
                    && event.getKeyCode() == android.view.KeyEvent.KEYCODE_ENTER;
            boolean imeEnter = actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND
                    || actionId == android.view.inputmethod.EditorInfo.IME_ACTION_NEXT;
            if (!keyEnter && !imeEnter) {
                return false;
            }
            if (tabIndex == 2) {
                Diag.log(MainActivity.this, "online search enter action=" + actionId);
                hideSearchKeyboard();
                runOnlineSearchFromBox();
                return true;
            }
            if (tabIndex == 3) {
                hideSearchKeyboard();
                refreshDeviceViews();
                return true;
            }
            Diag.log(MainActivity.this, "search enter action=" + actionId + " key="
                    + (event == null ? 0 : event.getKeyCode()));
            keepSearchFocus();
            main.postDelayed(() -> Diag.log(MainActivity.this, "search enter after focus="
                    + (searchBox != null && searchBox.hasFocus())), 180L);
            return true;
        });
        searchBox.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_ENTER) {
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    if (tabIndex == 2) {
                        hideSearchKeyboard();
                        runOnlineSearchFromBox();
                        return true;
                    }
                    if (tabIndex == 3) {
                        hideSearchKeyboard();
                        refreshDeviceViews();
                        return true;
                    }
                    Diag.log(MainActivity.this, "search enter key action=down");
                    keepSearchFocus();
                }
                return true;
            }
            return false;
        });
        scanButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startScan();
            }
        });
        relogin.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (CloudAccounts.isMcloud(MainActivity.this)) {
                    if (McloudClient.hasAuth(MainActivity.this)) {
                        updateReloginVisibility();
                        return;
                    }
                    CloudAccounts.openMcloudFresh(MainActivity.this);
                    return;
                }
                // 已登录态绝不重复打开天翼登录页（否则 LoginActivity 检测到已登录又自动回主页）。
                if (CloudAccounts.hasTianyiLogin()) {
                    updateReloginVisibility();
                    return;
                }
                startActivity(new Intent(MainActivity.this, LoginActivity.class));
                overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
            }
        });
        setupApiWeb();
        setupDownloadWeb();
        if (CloudAccounts.isMcloud(this)) {
            // 9.19.19：移动云盘不依赖天翼 WebView，授权有效即可扫描；主界面/四 tab 完全复用。
            scanButton.setEnabled(!scanning && McloudClient.hasAuth(this));
            statusView.setText(McloudClient.hasAuth(this) ? "移动云盘已登录。" + libraryCountLabel() : "移动云盘未登录");
        }
        // 不自动跳登录：用户需自行点击“登录”并选择云盘账号。
        Deleted.load(this);
        NameFix.load(this);
        CacheClean.trimCovers(AccountScope.coverDir(this), 2000);
        CacheClean.purgeNonEssential(this);
        // 启动时按当前上限（默认 150MB）清理自动歌曲缓存：
        // 旧版未把“当前播放音频/.part”计入上限，9.15 可能出现 205MB > 150MB；升 9.16 后立即收敛。
        try {
            AudioCache.trim(this);
        } catch (Throwable ignored) {
        }
        loadLibrary();
        // 升级迁移：设备层（下载/导入）只补空吸收账号层已有的歌词/偏移/chosen，之后设备歌曲只走设备层。
        new Thread(() -> {
            try {
                DeviceStore.migrateExistingDownloadLyricsOnce(getApplicationContext());
            } catch (Throwable ignored) {
            }
        }, "device-lyric-migrate").start();
        boolean restoring = savedInstanceState != null;
        if (restoring || PlayerService.alive()) {
            if (scrollLocal == 0 && scrollFav == 0) {
                android.content.SharedPreferences ui = getSharedPreferences("ui", MODE_PRIVATE);
                scrollLocal = ui.getInt("scrollLocal", 0);
                scrollFav = ui.getInt("scrollFav", 0);
                int prefTab = ui.getInt("tab", tabIndex);
                tabIndex = prefTab >= 0 && prefTab < TAB_COUNT ? prefTab : 0;
                if (pager != null && pager.getCurrentItem() != PAGE_START + tabIndex) {
                    pager.setCurrentItem(PAGE_START + tabIndex, false);
                }
            }
            main.postDelayed(this::restoreScroll, 250);
        } else {
            resumeFromPrefs();
            main.postDelayed(this::scrollToCurrentSong, 400);
            main.postDelayed(this::scrollToCurrentSong, 1400);
        }
        // 无账号「先听本机音乐」入口：上面的 pref 恢复可能把 tabIndex 覆盖回上次的云盘页，这里强制回本地音乐。
        if (localOnly) {
            tabIndex = 3;
            if (pager != null) pager.setCurrentItem(PAGE_START + tabIndex, false);
        }
        main.postDelayed(this::prefetchCovers, 3000);
        main.postDelayed(this::fixReversedNames, 9000);
        applyFilter();
        refreshTabStyle(tabLocalView, tabFavView);
        updateSearchHintForTab();
        if (tabIndex == 2) {
            refreshOnlineViews();
        } else if (tabIndex == 3) {
            refreshDeviceViews();
        }
        restoreLastSong();
    }

    private LinearLayout buildPlayerBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(8), dp(10), dp(8));
        bar.setBackground(Glass.bottomBar(this));
        bar.setElevation(dp(2));
        bar.setClickable(true);
        bar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                locateCurrentOnReturn = true;
                openPlayer();
            }
        });

        barCover = new DiscView(this);
        barCover.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                locateCurrentOnReturn = true;
                openPlayer();
            }
        });
        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(dp(42), dp(42));
        coverLp.rightMargin = dp(10);
        bar.addView(barCover, coverLp);

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        barTitle = new TextView(this);
        barTitle.setText("未在播放");
        barTitle.setTextSize(15);
        barTitle.setTextColor(ThemeKit.text(this));
        barTitle.setSingleLine(true);
        barSub = new TextView(this);
        barSub.setText("选择一首歌曲");
        barSub.setTextSize(12);
        barSub.setTextColor(ThemeKit.sub(this));
        barSub.setSingleLine(true);
        text.addView(barTitle);
        // 补充：barSub 之前只设置文案却没 add 进布局，导致没有歌词时底栏只有歌名；
        // 加回来后：有歌词显示 KaraokeText，没歌词回落到“歌手 · 大小”。
        text.addView(barSub);
        barKaraoke = new KaraokeText(this);
        barKaraoke.setTextSizeDp(12);
        barKaraoke.setVisibility(android.view.View.GONE);
        text.addView(barKaraoke, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        bar.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageView prevButton = iconButton(R.drawable.ic_prev);
        // 9.20.4：矢量图标固定白色，浅色模式必须染成深色并配更清晰的圆形底，否则上一曲/下一曲几乎看不见。
        int sideIcon = ThemeKit.isDark(this) ? 0xFFFFFFFF : 0xFF252A33;
        int sideNormal = ThemeKit.isDark(this) ? 0xFF2A2A2A : 0xFFD9DEE8;
        int sidePressed = ThemeKit.isDark(this) ? 0xFF3E3E3E : 0xFFBFC7D6;
        prevButton.setColorFilter(sideIcon);
        prevButton.setBackground(Glass.circle(this, sideNormal));
        prevButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playPrevPublic();
            }
        });
        playButton = iconButton(R.drawable.ic_play);
        playButton.setBackground(Glass.circle(this, ThemeKit.accent(this)));
        playButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playCurrentPublic();
            }
        });
        ImageView nextButton = iconButton(R.drawable.ic_next);
        nextButton.setColorFilter(sideIcon);
        nextButton.setBackground(Glass.circle(this, sideNormal));
        nextButton.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playNext();
            }
        });
        pressAnim(prevButton, sideNormal, sidePressed);
        pressAnim(playButton, ThemeKit.accent(this), ThemeKit.accent(this));
        pressAnim(nextButton, sideNormal, sidePressed);
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        sideLp.leftMargin = dp(3);
        LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        playLp.leftMargin = dp(4);
        playLp.rightMargin = dp(2);
        bar.addView(prevButton, sideLp);
        bar.addView(playButton, playLp);
        bar.addView(nextButton, sideLp);
        return bar;
    }

    /** 图标按钮：矢量图标 + 圆形底，ScaleType.CENTER_INSIDE 保证居中，不再用字符当图标。 */
    private ImageView iconButton(int res) {
        ImageView view = new ImageView(this);
        view.setImageResource(res);
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setPadding(0, 0, 0, 0);
        view.setBackground(Glass.circle(this, ThemeKit.isDark(this) ? 0xFF2A2A2A : 0xFFE9E9EF));
        return view;
    }

    private void pressAnim(View view, final int normal, final int pressed) {
        view.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, android.view.MotionEvent event) {
                int action = event.getAction();
                GradientDrawable bg = v.getBackground() instanceof GradientDrawable
                        ? (GradientDrawable) v.getBackground() : null;
                if (action == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.86f).scaleY(0.86f).setDuration(80).start();
                    if (bg != null) {
                        bg.setColor(pressed);
                    }
                } else if (action == android.view.MotionEvent.ACTION_UP
                        || action == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(140).start();
                    if (bg != null) {
                        bg.setColor(normal);
                    }
                }
                return false;
            }
        });
    }

    private void stylePill(Button button, int color) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(color);
        bg.setCornerRadius(dp(18));
        button.setBackground(bg);
    }

    private void bindBar(Song song) {
        if (song == null) {
            return;
        }
        // 记住最后一首，进程被回收后从桌面重进也能恢复封面/标题
        getSharedPreferences("ui", MODE_PRIVATE).edit()
                .putString("lastSongName", song.name)
                .putString("lastSongId", song.id)
                .putLong("lastSongSize", song.size)
                .apply();
        barTitle.setText(displayName(song));
        barSub.setText(SongAdapter.formatSize(song.size));
        if (barCover != null) {
            barCover.setBitmap(null);
            barCover.setTag(song.id);
            CoverCache.load(this, song, new CoverCache.Callback() {
                @Override
                public void onCover(final String id, final Bitmap bitmap) {
                    barCover.post(new Runnable() {
                        @Override
                        public void run() {
                            if (id.equals(barCover.getTag())) {
                                barCover.setBitmap(bitmap);
                            }
                        }
                    });
                }
            });
        }
    }

    private void playNext() {
        // 下一首/上一首（底部播放条、播放页、通知栏）都不自动滚动主页列表：
        // 用户可能正在滑动或看歌，强制定位会突然跳走；要定位可点底部播放条进播放页再返回（returnLocate）。
        playNext(false);
    }

    /**
     * @param locate 是否把主页列表滚到新歌所在行。现在自动/手动切换下一首、上一首都传 false：
     *               用户可能正在滑动或看歌，不能被强制跳走；要定位用从播放页返回的 returnLocate。
     */
    private void playNext(boolean locate) {
        Diag.log(this, "playNext mode=" + playMode() + " current=" + (pendingSong == null ? "null" : pendingSong.name)
                + (locate ? " locate" : " no-locate"));
        if (isOnlineSong(pendingSong)) {
            if (!navigateOnline(1)) statusView.setText("没有下一首");
            return;
        }
        restoreShownIfNeeded();
        List<Song> nav = playbackNavigationList();
        if (nav.isEmpty()) {
            statusView.setText("没有下一首");
            return;
        }
        if (playMode() == 1) {
            // 随机播放走固定洗牌队列，和提前预取/缓存保持同一首；不再每次临时 Math.random()
            Song next = shuffleNextSong(pendingSong, true);
            if (next == null) {
                statusView.setText("没有下一首");
                return;
            }
            playSong(next, locate);
            return;
        }
        int currentIndex = pendingSong == null ? -1 : indexOfVisible(nav, pendingSong.id);
        int index = currentIndex >= 0 ? (currentIndex + 1) % nav.size() : 0;
        playSong(nav.get(index), locate);
    }

    private LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    private LinearLayout.LayoutParams headerButton(int widthDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                widthDp > 0 ? dp(widthDp) : LinearLayout.LayoutParams.WRAP_CONTENT, dp(36));
        lp.leftMargin = dp(8);
        return lp;
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void setupApiWeb() {
        CookieManager cookieManager = CookieManager.getInstance();
        cookieManager.setAcceptCookie(true);
        cookieManager.setAcceptThirdPartyCookies(apiWeb, true);
        WebSettings settings = apiWeb.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        try {
            settings.setSafeBrowsingEnabled(true);
        } catch (Throwable ignored) {
        }
        settings.setMixedContentMode(BuildConfig.DEBUG ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW : WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(LoginActivity.DESKTOP_UA);
        apiWeb.addJavascriptInterface(new CloudBridge(), "CloudBridge");
        apiWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                if (request != null && request.isForMainFrame()) {
                    String u = request.getUrl() == null ? null : request.getUrl().toString();
                    if (!isTrustedTianyiUrl(u)) {
                        Diag.log(MainActivity.this, "apiWeb blocked untrusted navigation host=" + hostOf(u == null ? "" : u));
                        return true;
                    }
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                apiLoadFailed = false;
                apiReady = false;
                scanButton.setEnabled(false);
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request != null && request.isForMainFrame()) {
                    apiLoadFailed = true;
                    Diag.log(MainActivity.this, "apiWeb load error code="
                            + (error == null ? "?" : error.getErrorCode())
                            + " desc=" + (error == null ? "?" : error.getDescription())
                            + " host=" + (request.getUrl() == null ? "?" : request.getUrl().getHost()));
                    scheduleApiReload();
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (apiLoadFailed || url == null || url.startsWith("chrome-error://")) {
                    // 停在 Chromium 错误页时 page 的 origin 是 null，注入 BOOTSTRAP 后 fetch 会被 CORS 拦死
                    Diag.log(MainActivity.this, "apiWeb finished on error page url="
                            + (url == null ? "null" : hostOf(url)) + ", skip bootstrap");
                    scheduleApiReload();
                    return;
                }
                if (!isTrustedTianyiUrl(url)) {
                    apiReady = false;
                    Diag.log(MainActivity.this, "apiWeb skip bootstrap untrusted host=" + hostOf(url));
                    return;
                }
                view.evaluateJavascript(BOOTSTRAP.replace("__CM_NONCE__", bridgeNonce), new android.webkit.ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String value) {
                        apiReloadAttempts = 0;
                        apiReady = true;
                        scanButton.setEnabled(!scanning);
            statusView.setText("已连接。" + libraryCountLabel());
                        List<Runnable> copy = new ArrayList<Runnable>(pendingJs);
                        pendingJs.clear();
                        for (int i = 0; i < copy.size(); i++) {
                            copy.get(i).run();
                        }
                        // 登录/回到主页后同步一次“我喜欢的”云盘名单（会把重装/新设备上的收藏恢复回来）
                        FavoritesSync.scheduleSync(MainActivity.this);
                    }
                });
            }
        });
        apiWeb.loadUrl("https://cloud.189.cn/");
    }

    /** apiWeb的永久CloudBridge只允许天翼官方HTTPS页面；第三方跳转/降级明文不注入、不携带Bridge。 */
    static boolean isTrustedTianyiUrl(String url) {
        try {
            android.net.Uri u = android.net.Uri.parse(url == null ? "" : url.trim());
            String scheme = u.getScheme();
            String host = u.getHost();
            if (!"https".equalsIgnoreCase(scheme) || host == null) return false;
            host = host.toLowerCase(java.util.Locale.ROOT);
            return host.equals("189.cn") || host.endsWith(".189.cn");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private final Runnable apiReload = new Runnable() {
        @Override
        public void run() {
            if (apiWeb == null || isFinishing() || isDestroyed()) {
                return;
            }
            Diag.log(MainActivity.this, "apiWeb reload");
            apiWeb.loadUrl("https://cloud.189.cn/");
        }
    };

    /** apiWeb 主文档加载失败（网络抖动/启动时还没网）时退避重载，避免永远停在错误页 */
    private void scheduleApiReload() {
        if (apiReloadAttempts >= 6) {
            Diag.log(this, "apiWeb reload give up attempts=" + apiReloadAttempts);
            return;
        }
        long wait = 1500L * (1L << Math.min(apiReloadAttempts, 3));
        apiReloadAttempts++;
        Diag.log(this, "apiWeb reload in " + wait + "ms attempt=" + apiReloadAttempts);
        main.removeCallbacks(apiReload);
        main.postDelayed(apiReload, wait);
    }

    /**
     * 预取当前歌的直链（只解析 URL，不下载音频文件）。
     * 「预加载歌曲」开着时预取上/下各 2 首；关着时也预取下一首：
     * 息屏后小米 GreezeManager 会在音频停止约 8 秒时冻结整个 App（reason=AUDIO_APP），
     * 等播完才去 WebView 取下一首直链就会被冻到亮屏（2026-12-14 19:09 实测）。
     * 下一首直链必须在还在播（active audio 不被冻）时就备好。
     */
    private void prefetchAround(Song current) {
        persistPlaybackQueue();
        List<Song> nav = playbackNavigationList();
        if (current == null || nav.isEmpty()) {
            preloadNextId = null;
            return;
        }
        if (CloudAccounts.isMcloud(this)) {
            // 移动云盘：只用原生 McloudClient 取链预取，不走天翼 WebView。
            prefetchNextForAuto();
            return;
        }
        if (playMode() == 2) {
            // 单曲循环没有“下一首”：不要按顺序预取/整首缓存列表下一首（9.11.9 顺序预载的回归）
            preloadNextId = null;
            prefetchQueue.clear();
            prefetchSongId = null;
            prefetchBusy = false;
            return;
        }
        if (playMode() == 1) {
            // 随机模式：只预取/缓存洗牌队列里的下一首，缓存走在播放前面
            prefetchNextForAuto();
            return;
        }
        int index = -1;
        for (int i = 0; i < nav.size(); i++) {
            if (current.id != null && current.id.equals(nav.get(i).id)) {
                index = i;
                break;
            }
        }
        if (index < 0) {
            preloadNextId = null;
            return;
        }
        prefetchSongId = null;
        prefetchQueue.clear();
        prefetchBusy = false;
        if (dlWeb != null && !mainDlPending) {
            try {
                dlWeb.stopLoading();
            } catch (Throwable ignored) {
            }
        }
        int size = nav.size();
        if (size <= 1) {
            preloadNextId = null;
            return;
        }
        boolean full = preloadEnabled();
        // 10.2.7：原先顺序模式下“下一首/上下2首”通过隐藏 dlWeb 截 DownloadListener 取链，
        // 小米 WebView 实际只加载到中间页，onDownloadStart 不触发，日志大量 prefetch timeout，
        // 导致滚动缓存只缓存当前歌，下一首预加载并未真正生效（随机模式早已改走原生）。
        // 现在顺序/随机/移动云盘全部走原生 CloudResolver（官方接口/快速接口直链），统一只预取真正要播的下一首。
        Song nextSong = nav.get((index + 1) % size);
        preloadNextId = full && nextSong != null ? nextSong.id : null;
        if (nextSong != null) {
            nativePrefetchNext(nextSong);
        }
    }

    /** 搜索框有字时，显示列表可能为空/只剩匹配项，但播放导航仍使用筛选前的当前标签队列。 */
    private List<Song> playbackNavigationList() {
        if (currentQuery().length() > 0 && !playbackBaseQueue.isEmpty()) return playbackBaseQueue;
        return shown;
    }

    /** 仅在无搜索筛选时记录当前标签的完整可见列表。 */
    private void capturePlaybackBaseQueue() {
        if (currentQuery().length() > 0) return;
        List<Song> base = tabIndex == 1 ? shownFav : (tabIndex == 3 ? deviceSongs : shownLocal);
        playbackBaseQueue.clear();
        if (base != null) playbackBaseQueue.addAll(base);
    }

    /** 保存播放导航真实顺序，Activity退出后由PlayerService独立选下一首；只存内部曲库id/名/大小，不写日志。 */
    private void persistPlaybackQueue() {
        try {
            JSONArray arr = new JSONArray();
            for (Song s : playbackNavigationList()) {
                if (s == null || s.id == null || s.id.length() == 0) continue;
                JSONObject o = new JSONObject();
                o.put("id", s.id);
                o.put("name", s.name == null ? "" : s.name);
                o.put("size", s.size);
                arr.put(o);
                if (arr.length() >= 600) break;
            }
            if (arr.length() == 0) return;
            getSharedPreferences("playback_queue", MODE_PRIVATE).edit()
                    .putString("queue", arr.toString()).apply();
        } catch (Throwable ignored) {
        }
    }

    private void pumpPrefetch() {
        if (prefetchBusy || prefetchQueue.isEmpty()) {
            return;
        }
        String id = prefetchQueue.poll();
        if (id == null) {
            return;
        }
        prefetchBusy = true;
        prefetchSongId = id;
        prefetchSeq++;
        Diag.log(this, "prefetch start id=" + id + " seq=" + prefetchSeq);
        evalFetch("Q:" + id + ":" + prefetchSeq, INFO_URL + id);
    }

    private void onPrefetchQueued(String rest, String body) {
        int colon = rest.lastIndexOf(':');
        String id = colon > 0 ? rest.substring(0, colon) : rest;
        Diag.log(this, "prefetch queued id=" + id + " busy=" + prefetchBusy
                + " expect=" + prefetchSongId + " hasBody=" + (body != null));
        if (!prefetchBusy || prefetchSongId == null || !prefetchSongId.equals(id)) {
            return;
        }
        String url = extractDownloadUrl(body);
        Diag.log(this, "prefetch queued url=" + (url == null ? "null" : hostOf(url)));
        if (url == null || url.length() == 0) {
            prefetchBusy = false;
            pumpPrefetch();
            return;
        }
        if (url.startsWith("//")) {
            url = "https:" + url;
        }
        if (mainDlPending) {
            // 主播放还在用 dlWeb 截获直链，预取让路：把 id 放回队首，等一会儿重来
            prefetchBusy = false;
            if (prefetchQueue.size() < 8) {
                prefetchQueue.addFirst(id);
            }
            prefetchSongId = null;
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    pumpPrefetch();
                }
            }, 1500);
            return;
        }
        // 主页面被播放页压住 / 息屏时 WebView 会被挂起，下载回调要等回前台才触发；
        // 每次 load 前必须显式 resume 一次，否则预取会卡在“prefetch queued”直到亮屏。
        wakeWebViews();
        dlWeb.stopLoading();
        dlWeb.loadUrl(url);
        final String expectedId = id;
        final int expectedSeq = prefetchSeq;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!prefetchBusy || prefetchSongId == null || !prefetchSongId.equals(expectedId)
                        || prefetchSeq != expectedSeq) {
                    return;
                }
                Diag.log(MainActivity.this, "prefetch timeout id=" + expectedId);
                prefetchBusy = false;
                prefetchSongId = null;
                if (prefetchQueue.size() < 8) {
                    prefetchQueue.addFirst(expectedId);
                }
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        pumpPrefetch();
                    }
                }, 1500);
            }
        }, 6000);
    }

    private void setupDownloadWeb() {
        CookieManager.getInstance().setAcceptThirdPartyCookies(dlWeb, true);
        WebSettings settings = dlWeb.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        try {
            settings.setSafeBrowsingEnabled(true);
        } catch (Throwable ignored) {
        }
        settings.setMixedContentMode(BuildConfig.DEBUG ? WebSettings.MIXED_CONTENT_ALWAYS_ALLOW : WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setUserAgentString(PlayerService.DESKTOP_UA);
        dlWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }
        });
        dlWeb.setDownloadListener(new android.webkit.DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition, String mimetype, long contentLength) {
        android.util.Log.i("PlayFlow", "download " + (url == null ? "null" : url.substring(0, Math.min(60, url.length()))));
                if (!mainDlPending && prefetchBusy && prefetchSongId != null && url != null) {
                    fastUrlIds.remove(prefetchSongId);
                    urlCache.put(prefetchSongId, url);
                    urlCacheTime.put(prefetchSongId, System.currentTimeMillis());
                    Song cachedNext = songById(prefetchSongId);
                    prefetchBusy = false;
                    dlWeb.stopLoading();
                    Diag.log(MainActivity.this, "prefetch url ok " + prefetchSongId);
                    if (cachedNext != null) {
                        cacheNextAudio(cachedNext, url);
                    }
                    pumpPrefetch();
                    return;
                }
                if (!mainDlPending) {
                    // 没有主播放请求在等：这是被取消/过期的预取跳转，不能当主播放起播
                    Diag.log(MainActivity.this, "stale download ignored host=" + hostOf(url));
                    dlWeb.stopLoading();
                    return;
                }
                mainDlPending = false;
                dlWeb.stopLoading();
                if (pendingSong == null || url == null || url.length() == 0) {
                    statusView.setText("没有拿到 CDN 地址");
                    return;
                }
                if (loadToken < playToken - 1) {
                    return;
                }
                statusView.setText("播放：" + displayName(pendingSong));
                bindBar(pendingSong);
                Diag.log(MainActivity.this, "download intercepted id=" + (pendingSong == null ? "null" : pendingSong.id)
                        + " host=" + (url == null ? "null" : hostOf(url)) + " playToken=" + playToken);
                fastUrlIds.remove(pendingSong.id);
                urlCache.put(pendingSong.id, url);
                urlCacheTime.put(pendingSong.id, System.currentTimeMillis());
                java.io.File local = AudioCache.localFile(MainActivity.this, pendingSong);
                if (local != null) {
                    AudioCache.touch(MainActivity.this, pendingSong);
                    PlayerService.startPlay(MainActivity.this, local.getAbsolutePath(), pendingSong.name, pendingSong.id);
                } else {
                    PlayerService.startPlay(MainActivity.this, url, pendingSong.name, pendingSong.id);
                    if (preloadEnabled()) {
                        AudioCache.download(getApplicationContext(), pendingSong, url);
                    }
                }
                prefetchAround(pendingSong);
            }
        });
    }

    /**
     * 主页被播放页压在后面时，系统会把它的 WebView 当成“不可见”而挂起：
     * 直链截获的下载回调要等主页回到前台才触发，表现就是“在封面页/歌词页点播放没反应”。
     * 每次取直链前显式把两个 WebView 恢复一次（它们本来就是常驻的，不需要真的显示）。
     */
    private void wakeWebViews() {
        try {
            if (apiWeb != null) {
                apiWeb.resumeTimers();
                apiWeb.onResume();
            }
        } catch (Exception ignored) {
        }
        try {
            if (dlWeb != null) {
                dlWeb.resumeTimers();
                dlWeb.onResume();
            }
        } catch (Exception ignored) {
        }
        try {
            if (gdSignWeb != null) {
                gdSignWeb.resumeTimers();
                gdSignWeb.onResume();
            }
        } catch (Exception ignored) {
        }
        try {
            if (lxWeb != null) {
                lxWeb.resumeTimers();
                lxWeb.onResume();
            }
        } catch (Exception ignored) {
        }
    }

    /** 日志里只记主机名，不把签名串写进去 */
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

    private interface NativeCallback {
        void onResult(String url, String error);
    }

    /**
     * 不依赖 WebView 的取链：用 WebView 同一份 Cookie 调 getFileInfo 接口，
     * 再原生跟随 downloadFile.action 的 302 到最终 CDN 地址。
     * 息屏时 Chromium 会挂起后台页面的 fetch，这条路径不受影响。
     */
    private void nativeResolve(final Song song, final NativeCallback cb) {
        nativeResolveId(song == null ? null : song.id, cb);
    }

    private void nativeResolveId(final String songId, final NativeCallback cb) {
        if (songId == null || songId.length() == 0) {
            cb.onResult(null, "no song");
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                String finalUrl = null;
                String err = null;
                try {
                    finalUrl = CloudResolver.resolve(MainActivity.this.getApplicationContext(), songId);
                } catch (Throwable t) {
                    if (CloudUrlResolver.isFileGone(t)) {
                        err = CloudUrlResolver.FILE_GONE_MARK + (t.getMessage() == null ? "云盘文件已不存在" : t.getMessage());
                    } else {
                        err = t.getClass().getSimpleName() + " " + t.getMessage();
                    }
                }
                final String fn = finalUrl;
                final String fe = err;
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        cb.onResult(fn, fe);
                    }
                });
            }
        }, "nativeResolve").start();
    }

    /** 没带 x-obs-traffic-limit 的更好；都带的话取限速值更大的 */
    private static boolean betterUrl(String candidate, String current) {
        if (candidate == null) {
            return false;
        }
        if (current == null) {
            return true;
        }
        long a = trafficLimitOf(candidate);
        long b = trafficLimitOf(current);
        if (a < 0 && b >= 0) {
            return true;
        }
        if (a >= 0 && b < 0) {
            return false;
        }
        if (a < 0 && b < 0) {
            return false;
        }
        return a > b;
    }

    private static long trafficLimitOf(String url) {
        String v = queryValue(url, "x-obs-traffic-limit");
        if (v == null || v.length() == 0 || "-".equals(v)) {
            return -1L;
        }
        try {
            return Long.parseLong(v);
        } catch (Exception e) {
            return -1L;
        }
    }

    private static String httpGetText(String url, String cookies, String ua) throws Exception {
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", ua);
            conn.setRequestProperty("Accept", "application/json;charset=UTF-8");
            conn.setRequestProperty("Referer", "https://cloud.189.cn/");
            if (cookies != null && cookies.length() > 0) {
                conn.setRequestProperty("Cookie", cookies);
            }
            int code = conn.getResponseCode();
            if (code != 200) {
                throw new IllegalStateException("http " + code);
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

    private String resolveRedirectNative(String url, String cookies, String ua) throws Exception {
        String current = stripLimitRate(url);
        for (int hop = 0; hop < 6; hop++) {
            HttpURLConnection conn = null;
            InputStream in = null;
            try {
                conn = (HttpURLConnection) new URL(current).openConnection();
                // Java 默认不跟随 https→http 的 302，而云盘下载会跳到 http://cloudcube…，必须手动跟
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("User-Agent", ua);
                conn.setRequestProperty("Referer", "https://cloud.189.cn/");
                if (cookies != null && cookies.length() > 0) {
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
                Diag.log(this, "native http code=" + code + " from=" + hostOf(current)
                        + " to=" + (next == null ? "null" : hostOf(next))
                        + " limitrate=" + rawLimit);
                if (code >= 300 && code < 400 && next != null && !next.equals(current)) {
                    current = next;
                    if (!current.contains("downloadFile.action")) {
                        return current;
                    }
                    continue;
                }
                if (code != 200 && code != 206) {
                    return null;
                }
                if (!current.equals(url)) {
                    return current;
                }
                // 没跳转：可能是 HTML/JS 跳转页或错误 JSON；读一点响应体（日志去掉查询串）
                in = conn.getInputStream();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                int total = 0;
                while (total < 32768 && (n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    total += n;
                }
                String body = new String(out.toByteArray(), StandardCharsets.UTF_8);
                String preview = body.replaceAll("\\?[^\\s\"'<>]*", "?…").replace("\n", " ");
                if (preview.length() > 200) {
                    preview = preview.substring(0, 200);
                }
                Diag.log(this, "native body=" + preview);
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("https?://[^\\s\"'<>]+").matcher(body);
                while (m.find()) {
                    String cand = m.group();
                    if (cand.contains("cloudcube") || cand.contains(".mp3")) {
                        return cand;
                    }
                }
                return null;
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
        return null;
    }

    private void evalFetch(final String id, final String url) {
        android.util.Log.i("PlayFlow", "fetch " + id);
        if (!id.startsWith("L:")) {
            Diag.log(this, "evalFetch " + id + " apiReady=" + apiReady + " scan=" + scanning);
        }
        wakeWebViews();
        pendingBridgeIds.add(id);
        Runnable task = new Runnable() {
            @Override
            public void run() {
                if (apiWeb == null || isFinishing() || isDestroyed()) {
                    return;
                }
                String js = "window.__cmFetch(" + JSONObject.quote(id) + "," + JSONObject.quote(url) + ");";
                apiWeb.evaluateJavascript(js, null);
            }
        };
        if (apiReady) {
            task.run();
        } else {
            pendingJs.add(task);
        }
    }

    /** 扫描进度：即使新歌数量暂时不涨，已查页数也持续更新，避免“找到 N 首”长时间不动看起来像卡死。 */
    private void updateScanStatus() {
        if (statusView != null) {
            statusView.setText("扫描中：已找到 " + found.size() + " 首 · 已查 " + scanPages + " 页");
        }
    }

    private void startScan() {
        if (CloudAccounts.isMcloud(this)) {
            startMcloudScan();
            return;
        }
        if (!apiReady || scanning) {
            statusView.setText(apiReady ? "正在扫描" : "云盘页面还没就绪");
            return;
        }
        scanning = true;
        updateFavSyncBarVisibility();
        scanHadError = false;
        scanStartMs = android.os.SystemClock.uptimeMillis();
        scanPages = 0;
        Diag.log(this, "scan start folders=1 queue=" + scanQueue.size());
        scanButton.setEnabled(false);
        inFlight = 0;
        found.clear();
        scanQueue.clear();
        seenFolders.clear();
        seenSizes.clear();
        // 保留旧曲库时先把旧 id 种子放进 allIds：新扫到的旧歌不会重复 add，
        // 新歌会边扫边加；扫描完整成功后再用 found 整体替换。
        allIds.clear();
        for (Song oldSong : all) {
            if (oldSong != null && oldSong.id != null) {
                allIds.add(oldSong.id);
            }
        }
        // 第二版：可按账号持久化扫描根（/云盘音乐）；默认仍是全盘 -11。
        enqueueFolder(CloudDrive.scanRootId(this));
        updateScanStatus();
        ScanService.start(this);
        if (apiWeb != null) { apiWeb.resumeTimers(); }
        main.removeCallbacks(keepAlive);
        main.post(keepAlive);
        pumpSoon();
    }

    /**
     * 9.19.19：移动云盘账号使用同一个主界面/曲库/收藏/本地播放流程，仅把“扫描”后端换成 McloudClient。
     * 只收集真实音频扩展名（不含 .mp4 视频）；id 统一加 mc: 前缀，与天翼数字 id、收藏/下载键隔离。
     */
    private void startMcloudScan() {
        if (scanning) {
            statusView.setText("正在扫描移动云盘…");
            return;
        }
        final String auth = McloudClient.storedAuth(this);
        if (auth.length() < 20) {
            CloudAccounts.openMcloudFresh(this);
            finish();
            return;
        }
        scanning = true;
        scanHadError = false;
        scanStartMs = android.os.SystemClock.uptimeMillis();
        scanPages = 0;
        scanButton.setEnabled(false);
        updateFavSyncBarVisibility();
        statusView.setText("扫描中（移动云盘）：准备读取目录…");
        ScanService.start(this);
        Diag.log(this, "mcloud main scan start");
        final Context app = getApplicationContext();
        new Thread(() -> {
            final LinkedHashMap<String, Song> out = new LinkedHashMap<>();
            final ArrayDeque<String> queue = new ArrayDeque<>();
            final HashSet<String> seenFolders = new HashSet<>();
            queue.add("/");
            seenFolders.add("/");
            int folders = 0, pages = 0;
            String fatal = null;
            boolean authExpired = false;
            long lastUi = 0L;
            try {
                while (!queue.isEmpty() && folders < 600 && out.size() < 5000) {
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
                            } else if (McloudClient.isMusicName(it.name)) {
                                Song s = new Song(CloudResolver.MCLOUD_ID_PREFIX + it.id, it.name, it.size);
                                NameFix.apply(s);
                                out.put(s.id, s);
                            }
                        }
                        String next = pg.nextCursor == null ? "" : pg.nextCursor;
                        if (next.length() == 0 || !seenCursors.add(next)) break;
                        cursor = next;
                        guard++;
                    } while (guard < 500);
                    folders++;
                    long now = System.currentTimeMillis();
                    if (now - lastUi > 500L) {
                        lastUi = now;
                        final int ff = folders, fp = pages, fa = out.size();
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                statusView.setText("扫描中（移动云盘）：已找到 " + fa + " 首 · 已查 " + fp + " 页");
                            }
                        });
                    }
                }
            } catch (McloudClient.AuthExpiredException ae) {
                authExpired = true;
                fatal = ae.getMessage();
            } catch (Throwable t) {
                fatal = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : " " + t.getMessage());
            }
            final String ffatal = fatal;
            final boolean fauth = authExpired;
            final int ff = folders, fp = pages;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (fauth) {
                    scanning = false;
                    scanButton.setEnabled(false);
                    McloudClient.clearAuth(MainActivity.this);
                    CloudAccounts.onMcloudAccountLostOrChanged(MainActivity.this);
                    Diag.log(MainActivity.this, "mcloud main scan auth expired folders=" + ff + " pages=" + fp);
                    CloudAccounts.openMcloudFresh(MainActivity.this);
                    finish();
                    return;
                }
                if (ffatal != null) {
                    scanHadError = true;
                    Diag.log(MainActivity.this, "mcloud main scan fail folders=" + ff + " pages=" + fp + " err=" + ffatal);
                }
                found.clear();
                found.putAll(out);
                scanPages = fp;
                Diag.log(MainActivity.this, "mcloud main scan collected audio=" + out.size()
                        + " folders=" + ff + " pages=" + fp + (ffatal == null ? "" : " err=" + ffatal));
                finishScan();
            });
        }, "mcloud-main-scan").start();
    }

    private final Runnable keepAlive = new Runnable() {
        @Override
        public void run() {
            if (!scanning) {
                return;
            }
            // 每秒调一次 WebView.onResume() 会持续打断渲染，扫描时滑动很卡；
            // 只保留轻量的 resumeTimers，并降到 2.5 秒一次
            if (apiWeb != null) { apiWeb.resumeTimers(); }
            main.postDelayed(this, 2500);
        }
    };

    private void enqueueFolder(String folderId) {
        if (folderId == null || folderId.length() == 0) {
            return;
        }
        if (!seenFolders.add(folderId)) {
            return;
        }
        scanQueue.add(new ScanTask(folderId, 1));
    }

    /**
     * 让出一帧再派发下一页：扫描时每个回调都要 JSON 解析一整页，
     * 如果回调里同步 pump() 下一条，主线程会被请求-解析循环占满，滑动就一顿一顿的。
     */
    private boolean pumpPending;

    private void pumpSoon() {
        if (pumpPending || !scanning) {
            return;
        }
        pumpPending = true;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                pumpPending = false;
                pump();
            }
        }, 16);
    }

    private void pump() {
        if (!scanning) {
            return;
        }
        while (inFlight < MAX_IN_FLIGHT && !scanQueue.isEmpty()) {
            ScanTask task = scanQueue.removeFirst();
            inFlight++;
            evalFetch("L:" + task.folderId + ":" + task.page,
                    String.format(java.util.Locale.US, LIST_URL, task.page, task.folderId));
        }
        if (inFlight == 0 && scanQueue.isEmpty()) {
            finishScan();
        }
    }

    private void onListPage(String folderId, int page, String body) {
        long pageStart = android.os.SystemClock.uptimeMillis();
        int itemsInPage = 0;
        int newSongs = 0;
        int prevFound = found.size();
        inFlight = Math.max(0, inFlight - 1);
        if (!scanning) {
            return;
        }
        if (body != null && body.indexOf("InvalidSessionKey") >= 0) {
            scanning = false;
            main.removeCallbacks(keepAlive);
            scanQueue.clear();
            scanButton.setEnabled(apiReady || CloudAccounts.isMcloud(this));
            ScanService.stop(this);
            statusView.setText("会话失效（InvalidSessionKey），请重新登录");
            return;
        }
        boolean shortPage = true;
        try {
            JSONObject root = new JSONObject(body == null ? "{}" : body);
            JSONObject ao = root.optJSONObject("fileListAO");
            if (ao == null || ao.optJSONArray("fileList") == null) {
                // 空 body / 错误 JSON / 缺 fileListAO 不能当成“空目录”，否则不完整的结果会覆盖旧曲库
                Diag.log(this, "scanPage incomplete folder=" + folderId + " page=" + page
                        + " bodyLen=" + (body == null ? -1 : body.length()));
                scanHadError = true;
            }
            JSONArray folders = ao == null ? null : ao.optJSONArray("folderList");
            if (folders != null) {
        android.util.Log.i(TAG_G, "folderList=" + folders.length() + " parent=" + folderId);
                for (int i = 0; i < folders.length(); i++) {
                    JSONObject folder = folders.optJSONObject(i);
                    if (folder == null) {
                        continue;
                    }
                    String fid = itemId(folder);
                    if (fid.length() > 0) {
                        enqueueFolder(fid);
                    }
                }
            }
            JSONArray list = ao == null ? null : ao.optJSONArray("fileList");
            int count = ao == null ? -1 : ao.optInt("count", -1);
            int len = list == null ? 0 : list.length();
            shortPage = len < PAGE_SIZE;
            if (count >= 0 && page * PAGE_SIZE >= count) {
                shortPage = true;
            }
            if (list != null) {
                for (int i = 0; i < list.length(); i++) {
                    JSONObject item = list.optJSONObject(i);
                    if (item == null) {
                        continue;
                    }
                    String id = itemId(item);
                    if (isFolderItem(item)) {
                        enqueueFolder(id);
                        continue;
                    }
                    String name = item.optString("name", "");
                    if (name.length() == 0) {
                        name = item.optString("fileName", "");
                    }
                    if (!isAudioName(name) || id.length() == 0) {
                        continue;
                    }
                    long size = item.optLong("size", 0L);
                    if (size >= MIN_SONG && size <= MAX_SONG
                            && !Deleted.contains(id, name, size)) {
                    Song scanned = new Song(id, name, size);
                    NameFix.apply(scanned);
                    found.put(id, scanned);
                }
            scheduleStream();
                }
            }
        } catch (Exception e) {
            // 解析失败以前被当成“到末页”静默了：表现为扫描少一批歌却没有任何提示。
            // 现在至少留一条日志（目录 + 页码 + 异常），排障时能看出是哪一页坏了。
            android.util.Log.w(TAG_G, "list page parse failed folder=" + folderId + " page=" + page, e);
            Diag.log(this, "scanPage parse failed folder=" + folderId + " page=" + page
                    + " " + e.getClass().getSimpleName());
            shortPage = true;
            scanHadError = true;
        }
        if (!shortPage) {
            scanQueue.add(new ScanTask(folderId, page + 1));
        }
        scanPages++;
        updateScanStatus();
        if (scanPages == 1 || scanPages % 250 == 0) {
            Diag.log(this, "scan progress pages=" + scanPages + " folders=" + seenFolders.size()
                    + " found=" + found.size() + " queue=" + scanQueue.size() + " inflight=" + inFlight);
        }
        long pageCost = android.os.SystemClock.uptimeMillis() - pageStart;
        if (Diag.verbose(this) || pageCost >= 20) {
            Diag.log(this, "scanPage f=" + folderId + " p=" + page
                    + " new=" + (found.size() - prevFound) + " total=" + found.size()
                    + " q=" + scanQueue.size() + " inflight=" + inFlight
                    + " short=" + shortPage + " cost=" + pageCost + "ms"
                    + (pageCost >= 20 ? " SLOW" : ""));
        }
        pumpSoon();
    }

    private boolean isFolderItem(JSONObject item) {
        if (item.optBoolean("isFolder", false) || item.optInt("isFolder", 0) == 1) {
            return true;
        }
        String flag = item.optString("isFolder", "");
        return "1".equals(flag) || "true".equalsIgnoreCase(flag);
    }

    private String itemId(JSONObject item) {
        String id = item.optString("id", "");
        if (id.length() == 0) {
            long numeric = item.optLong("id", 0L);
            if (numeric != 0L) {
                id = Long.toString(numeric);
            }
        }
        return id;
    }

    private void onListError(String id, String message) {
        inFlight = Math.max(0, inFlight - 1);
        if (message != null && message.indexOf("InvalidSessionKey") >= 0) {
            scanning = false;
            scanHadError = true;
            scanQueue.clear();
            scanButton.setEnabled(apiReady || CloudAccounts.isMcloud(this));
            ScanService.stop(this);
            statusView.setText("会话失效，请重新登录");
            return;
        }
        scanHadError = true;
        updateScanStatus();
        pumpSoon();
    }

    private void finishScan() {
        if (!scanning) {
            return;
        }
        scanning = false;
        updateFavSyncBarVisibility();
        main.removeCallbacks(keepAlive);
        scanButton.setEnabled(apiReady || CloudAccounts.isMcloud(this));
        if (scanHadError) {
            // 有目录页失败/解析失败：旧曲库保持不动，不能用不完整结果覆盖
            try {
                ScanService.stop(this);
            } catch (Throwable ignored) {
            }
            statusView.setText("扫描未完整（部分目录失败），曲库未改动，可再扫描一次");
            Diag.log(this, "scan incomplete, keep old library=" + all.size()
                    + " found=" + found.size());
            refreshDownloadStates();
            return;
        }
        all.clear();
        all.addAll(found.values());
        // 扫描过程中可能收到云同步的删除事件：按最新 Deleted 名单过滤（9.9.8）
        for (int i = all.size() - 1; i >= 0; i--) {
            Song scannedSong = all.get(i);
            if (Deleted.contains(scannedSong.id, scannedSong.name, scannedSong.size)) {
                all.remove(i);
            }
        }
        rememberScanOrder();
        java.util.Comparator<Song> finishCmp = sortComparator();
        if (finishCmp != null) {
            java.util.Collections.sort(all, finishCmp);
        }
        Favorite.migrateLegacy(this, all);
        invalidateGroupTokens();
        for (Song song : found.values()) {
            allIds.add(song.id);
        }
        // 即使是合法空库也要刷新+落盘，不能只清内存列表而保留旧曲库/旧列表
        saveLibrary();
        applyFilter();
        refreshDownloadStates();
        statusView.setText("扫描完成，共 " + all.size() + " 首");
        consumeReturnLocate();
        Diag.log(this, "scan done songs=" + all.size() + " pages=" + scanPages
                + " took=" + (android.os.SystemClock.uptimeMillis() - scanStartMs) + "ms");
        final android.content.Context appCtx = getApplicationContext();
        new Thread(new Runnable() {
            @Override
            public void run() {
                CacheClean.trimIfHuge(appCtx);
            }
        }).start();
        CacheClean.trimCovers(AccountScope.coverDir(this), 2000);
        CacheClean.purgeNonEssential(this);
        ScanService.finish(this, all.size());
        FavoritesSync.scheduleSync(this);
    }

    private boolean preloadEnabled() {
        return getSharedPreferences("ui", MODE_PRIVATE).getBoolean("preload", true);
    }

    /**
     * 列表右侧下载键：未下载→开始；下载中→暂停；已暂停/有 .part→断点继续。
     */
    private void onDownloadButtonClicked(final Song song) {
        if (song == null) {
            return;
        }
        Downloads.Info info = Downloads.info(song);
        if (info.state == Downloads.STATE_DOWNLOADING) {
            Downloads.pause(song);
            statusView.setText("已暂停下载：" + displayName(song));
            updateDownloadViews();
            Diag.log(this, "download pause " + song.name);
            return;
        }
        if (AudioCache.hasDownloaded(this, song)) {
            refreshDownloadStates();
            return;
        }
        java.io.File part = AudioCache.downloadPartFile(this, song);
        boolean resuming = info.state == Downloads.STATE_PAUSED
                || (part != null && part.exists() && part.length() > 0);
        String initialUrl = null;
        Long when = urlCacheTime.get(song.id);
        if (fastUrlIds.contains(song.id) && when != null
                && System.currentTimeMillis() - when < URL_TTL_MS) {
            initialUrl = urlCache.get(song.id);
        }
        statusView.setText((resuming ? "继续下载：" : "正在下载：") + displayName(song));
        Downloads.start(this, song, initialUrl);
        updateDownloadViews();
        Diag.log(this, (resuming ? "download resume " : "download start ") + song.name);
    }

    /** 只更新可见行的下载进度/按钮，不触发整行重绑。 */
    private void updateDownloadViews() {
        syncPageRefs();
        if (adapterLocal != null) {
            adapterLocal.updateVisibleDownload(listLocal);
        }
        if (adapterFav != null) {
            adapterFav.updateVisibleDownload(listFav);
        }
    }

    /** 下载完成后或本地文件夹里的文件变化后，重绑可见行，让下载图标/对号立即更新。 */
    private void refreshDownloadStates() {
        syncPageRefs();
        // 10.2.10：只更新屏幕上实际可见行的下载/缓存标记。以前回主页会 notifyDataSetChanged + invalidateViews
        // 两个列表各两遍，强制重绑可见行、重新解码封面，导致从封面页返回卡一下；收藏/歌名/顺序都没有变化。
        if (adapterLocal != null) adapterLocal.updateVisibleDownload(listLocal);
        if (adapterFav != null) adapterFav.updateVisibleDownload(listFav);
    }

    private void scheduleDownloadBadgeRefresh() {
        main.removeCallbacks(downloadBadgeRefresh);
        main.postDelayed(downloadBadgeRefresh, 120);
    }

    @SuppressWarnings("deprecation")
    private void startLocalFileObservers() {
        stopLocalFileObservers();
        final int mask = android.os.FileObserver.CLOSE_WRITE
                | android.os.FileObserver.DELETE
                | android.os.FileObserver.MOVED_FROM
                | android.os.FileObserver.MOVED_TO
                | android.os.FileObserver.CREATE;
        File[] dirs;
        try {
            dirs = new File[]{AudioCache.dir(this), AudioCache.downloadDir(this)};
        } catch (Exception t) {
            Diag.log(this, "file observer dirs fail " + t);
            return;
        }
        localFileObservers = new android.os.FileObserver[dirs.length];
        for (int i = 0; i < dirs.length; i++) {
            try {
                android.os.FileObserver observer = new android.os.FileObserver(
                        dirs[i].getAbsolutePath(), mask) {
                    @Override
                    public void onEvent(int event, String path) {
                        scheduleDownloadBadgeRefresh();
                    }
                };
                observer.startWatching();
                localFileObservers[i] = observer;
            } catch (Throwable t) {
                Diag.log(this, "file observer start fail " + t);
            }
        }
    }

    private void stopLocalFileObservers() {
        if (localFileObservers == null) {
            return;
        }
        for (android.os.FileObserver observer : localFileObservers) {
            if (observer != null) {
                try {
                    observer.stopWatching();
                } catch (Throwable ignored) {
                }
            }
        }
        localFileObservers = null;
    }

    private void playSong(Song song) {
        playSong(song, true);
    }

    private void playSong(Song song, boolean locate) {
        Diag.log(this, "playSong " + (song == null ? "null" : song.name));
        persistPlaybackQueue();
        android.util.Log.i("PlayFlow", "playSong " + song.name + " token=" + (playToken + 1));
        Song previous = pendingSong;
        playToken++;
        // 用户改播本地/云盘歌曲时，让仍在后台解析的旧在线试听结果失效，不能再抢回播放器。
        onlinePlaySeq++;
        nativePlaybackToken = -1;
        playRequestAt = System.currentTimeMillis();
        prefetchBusy = false;
        prefetchQueue.clear();
        prefetchSongId = null;
        mainDlPending = false;
        // 把上一首/上一次预取还在加载的 WebView 停掉，减少迟到 DownloadListener 串到新请求
        if (dlWeb != null) {
            try {
                dlWeb.stopLoading();
            } catch (Throwable ignored) {
            }
        }
        pendingSong = song;
        // 切到新歌时清掉全局歌词轴：MainActivity 底部播放条的 LyricLive 还留着上一首的词表，
        // 新歌位置一旦越过旧时间戳就会显示旧歌词；清空后等新歌歌词加载完再填。
        if (song == null || previous == null || previous.id == null || song.id == null
                || !previous.id.equals(song.id)) {
            LyricLive.clear();
            LyricLive.offset = 0;
        }
        // 底栏歌词不必等打开播放页：切歌即从账号级缓存读当前歌的歌词（chosen_lyric / meta/<id>.lrc）
        LyricLive.ensureFromCache(this, song);
        ensureBackgroundLyric(song);
        // 本地已有（手动下载优先，其次歌曲缓存）就直接起播，不再等 WebView 取链
        java.io.File local = AudioCache.localFile(this, song);
        if (local != null) {
            AudioCache.touch(this, song);
            bindBar(song);
            statusView.setText("播放：" + displayName(song));
            PlayerService.startPlay(MainActivity.this, local.getAbsolutePath(), song.name, song.id);
            if (locate) {
                scrollToCurrentSong();
            }
            prefetchAround(song);
            return;
        }
        String cached = urlCache.get(song.id);
        Long when = urlCacheTime.get(song.id);
        if (cached != null && when != null && fastUrlIds.contains(song.id)
                && System.currentTimeMillis() - when < URL_TTL_MS) {
            bindBar(song);
            statusView.setText("播放：" + displayName(song));
            PlayerService.startPlay(MainActivity.this, cached, song.name, song.id);
            if (preloadEnabled()) {
                AudioCache.download(getApplicationContext(), song, cached);
            }
            if (locate) {
                scrollToCurrentSong();
            }
            prefetchAround(song);
            return;
        }
        if (retryCount == 0) {
            retryCount = 0;
        }
        if (locate) {
            scrollToCurrentSong();
        }
        bindBar(song);
        statusView.setText("获取直链：" + song.name);
        final int token = playToken;
        final Song target = song;
        // 原生取链优先：网页“下载”接口拿到的 fileDownloadUrl 是真正直链（不再走 50KB/s 的
        // downloadFile.action 跳转），且不依赖 WebView，息屏/后台也能用；2.5 秒没结果再让 WebView 兜底
        Diag.log(this, "playSong native first " + song.name);
        nativeResolve(target, new NativeCallback() {
            @Override
            public void onResult(String url, String error) {
                if (token != playToken) {
                    return;
                }
                if (url != null && url.length() > 0) {
                    if (urlInfoToken == token || webviewFetchToken == token) {
                        return;
                    }
                    Diag.log(MainActivity.this, "native play ok host=" + hostOf(url));
                    missingAutoSkips = 0;
                    fastUrlIds.add(target.id);
                    urlCache.put(target.id, url);
                    urlCacheTime.put(target.id, System.currentTimeMillis());
                    nativePlaybackToken = token;
                    bindBar(target);
                    statusView.setText("播放：" + displayName(target));
                    PlayerService.startPlay(MainActivity.this, url, target.name, target.id);
                    if (preloadEnabled()) {
                        AudioCache.download(getApplicationContext(), target, url);
                    }
                    prefetchAround(target);
                    return;
                }
                boolean gone = error != null && error.startsWith(CloudUrlResolver.FILE_GONE_MARK);
                Diag.log(MainActivity.this, "native play fail " + error + (gone ? " -> auto remove" : " -> webview"));
                if (gone) {
                    onCloudSongMissing(target, error, false);
                    return;
                }
                if (CloudResolver.isMcloudContext(MainActivity.this, target.id)) {
                    Diag.log(MainActivity.this, "mcloud play resolve fail " + error);
                    statusView.setText("获取移动云盘播放地址失败：" + (error == null ? "未知错误" : error));
                    return;
                }
                webViewFetchForPlay(token, target);
            }
        });
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                webViewFetchForPlay(token, target);
            }
        }, 2500);
    }

    /** WebView 兜底取链（原生接口失败或超时 2.5 秒后才用） */
    private void webViewFetchForPlay(final int token, final Song target) {
        if (CloudResolver.isMcloudContext(this, target == null ? null : target.id)) return;
        if (apiWeb == null || isFinishing() || isDestroyed()
                || token != playToken || nativePlaybackToken == token || urlInfoToken == token
                || webviewFetchToken == token) {
            return;
        }
        webviewFetchToken = token;
        Diag.log(this, "playSong webview fetch " + target.name);
        evalFetch("I:" + target.id, INFO_URL + target.id);
    }

    /**
     * 服务播放中遇到 403 / 断流：直链过期了，丢掉缓存重新走一遍取链流程。
     * 播放位置由 PlayerService.resumeSeekMs/resumeTitle 在 onEngineReady 里续上。
     */
    public void refreshUrlFromService() {
        main.post(new Runnable() {
            @Override
            public void run() {
                final Song song = pendingSong;
                if (song == null) {
                    Diag.log(MainActivity.this, "service refresh skipped: no pendingSong");
                    PlayerService.abortReconnect("播放失败，请重试");
                    return;
                }
                urlCache.remove(song.id);
                urlCacheTime.remove(song.id);
                Diag.log(MainActivity.this, "service refresh url " + song.name);
                final int token = playToken;
                if (song.id != null && song.id.startsWith("local:online:")) {
                    refreshOnlineUrlFromService(song, token);
                    return;
                }
                nativeResolve(song, new NativeCallback() {
                    @Override
                    public void onResult(String url, String error) {
                        if (token != playToken || pendingSong == null
                                || pendingSong.id == null || !pendingSong.id.equals(song.id)) {
                            // 等结果期间用户已经切歌/点了播放，别用旧结果抢回来
                            return;
                        }
                        if (url != null && url.length() > 0) {
                            Diag.log(MainActivity.this, "service refresh native ok host=" + hostOf(url));
                            fastUrlIds.add(song.id);
                            urlCache.put(song.id, url);
                            urlCacheTime.put(song.id, System.currentTimeMillis());
                            bindBar(song);
                            statusView.setText("播放：" + displayName(song));
                            // 断流重试/刷新直链：保留暂停意图，不触发“暂停中自动播放”
                            PlayerService.startPlayKeepPause(MainActivity.this, url, song.name, song.id);
                            return;
                        }
                        boolean gone = error != null && error.startsWith(CloudUrlResolver.FILE_GONE_MARK);
                        Diag.log(MainActivity.this, "service refresh native fail " + error
                                + (gone ? " -> auto remove/skip" : " -> webview"));
                        if (gone) {
                            onCloudSongMissing(song, error, true);
                            return;
                        }
                        if (CloudResolver.isMcloudContext(MainActivity.this, song.id)) {
                            Diag.log(MainActivity.this, "mcloud refresh fail " + error);
                            statusView.setText("移动云盘取链失败，请稍后重试或重新扫描");
                            PlayerService.abortReconnect("移动云盘取链失败，请稍后重试");
                            return;
                        }
                        // 自动重连/恢复路径不能把主页列表跳走（用户可能正在看歌）
                        playSong(song, false);
                    }
                });
            }
        });
    }

    /**
     * 9.19.39：在线搜索试听走主播放器后，断流续链必须重新走 OnlineSearch.resolve(track)，不能拿 local:online: id
     * 当云盘文件去取链（13:32:47 真实日志：移动云盘请求参数不合法，导致歌播到 224853/253995 秒突然停住）。
     */
    private void refreshOnlineUrlFromService(final Song song, final int token) {
        final OnlineSearch.Track track = onlinePlayingTrack;
        if (track == null) {
            statusView.setText("在线试听地址已失效，请返回「在线」重新点播");
            Diag.log(this, "online refresh skipped: no track");
            PlayerService.abortReconnect("在线试听地址已失效");
            return;
        }
        final Context app = getApplicationContext();
        new Thread(() -> {
            String url = null, err = null;
            try {
                OnlineSearch.Resolved r = OnlineSearch.resolve(app, track);
                if (r != null) url = r.url;
                if (url == null || url.length() == 0) err = "没有取得新地址";
            } catch (Throwable t) {
                err = OnlineSearch.shortMessage(t);
            }
            final String fu = url, fe = err;
            main.post(() -> {
                if (token != playToken || pendingSong == null || pendingSong.id == null
                        || !pendingSong.id.equals(song.id)) return;
                if (fu != null && fu.length() > 0) {
                    Diag.log(MainActivity.this, "online refresh ok host=" + hostOf(fu));
                    statusView.setText("在线试听：" + displayName(song));
                    PlayerService.startPlayKeepPause(MainActivity.this, fu, song.name, song.id);
                } else {
                    Diag.log(MainActivity.this, "online refresh fail " + fe);
                    statusView.setText("在线试听续链失败：" + (fe == null ? "未知错误" : fe));
                    PlayerService.abortReconnect("在线试听续链失败");
                }
            });
        }, "online-refresh").start();
    }

    /**
     * 9.19.16：用户在天翼云盘里删掉/移走了文件（接口明确返回不存在）时，本机不再死磕这条失效记录：
     *  - 从当前曲库移除该 id，清直链缓存并刷新列表；不写收藏墓碑，文件以后移回/恢复仍能被扫描重新发现；
     *  - 正在播放/断流重连时遇到，自动试下一首；每分钟最多自动跳 5 首，避免一批失效条目把接口打爆；
     *  - 手动点一条已失效的歌：只移除并 Toast 提示，不自动连播。
     * 注意：只有接口明确说“找不到文件”才走这里；网络超时/会话失效/403 等仍走原重试或提示逻辑。
     */
    private void onCloudSongMissing(final Song song, String detail, boolean fromService) {
        if (song == null || song.id == null || song.id.length() == 0) return;
        Song nextAfter = null;
        if (fromService) {
            try {
                nextAfter = nextSongForMode(song);
            } catch (Throwable ignored) {
            }
        }
        boolean removed = false;
        for (int i = all.size() - 1; i >= 0; i--) {
            Song s = all.get(i);
            if (s != null && song.id.equals(s.id)) {
                all.remove(i);
                removed = true;
            }
        }
        allIds.remove(song.id);
        urlCache.remove(song.id);
        urlCacheTime.remove(song.id);
        fastUrlIds.remove(song.id);
        if (pendingSong == song) pendingSong = null;
        if (removed) {
            Diag.log(this, "cloud song gone -> remove from library id=" + song.id
                    + " name=" + song.name + " fromService=" + fromService + " detail=" + detail);
            try { rememberScanOrder(); } catch (Throwable ignored) {
            }
            invalidateGroupTokens();
            saveLibrary();
            applyFilter();
            refreshDownloadStates();
            updateLibraryStatus();
            Toast.makeText(this, "云盘里已找不到《" + displayName(song) + "》，已自动从曲库移除",
                    Toast.LENGTH_LONG).show();
        } else {
            Diag.log(this, "cloud song gone (not in library) id=" + song.id + " detail=" + detail);
        }
        if (fromService && removed) {
            long now = System.currentTimeMillis();
            if (now - missingAutoSkipWindowAt > 60000L) {
                missingAutoSkipWindowAt = now;
                missingAutoSkips = 0;
            }
            if (nextAfter != null && !song.id.equals(nextAfter.id)
                    && songById(nextAfter.id) != null && missingAutoSkips < 5) {
                missingAutoSkips++;
                final Song next = nextAfter;
                Diag.log(this, "cloud song gone -> auto next " + next.name + " skip#" + missingAutoSkips);
                main.postDelayed(() -> {
                    if (!isFinishing() && !isDestroyed()) playSong(next, false);
                }, 350L);
            } else {
                Diag.log(this, "cloud song gone -> no auto next (budget=" + missingAutoSkips + ")");
                PlayerService.abortReconnect("云盘歌曲已不存在，没有下一首");
            }
        }
    }

    private void onInfo(String id, String body) {
        android.util.Log.i("PlayFlow", "onInfo " + id + " body=" + (body == null ? "null" : body.substring(0, Math.min(200, body.length()))));
        String downloadUrl = extractDownloadUrl(body);
        Diag.log(this, "onInfo id=" + id + " hasUrl=" + (downloadUrl != null && downloadUrl.length() > 0)
                + " len=" + (body == null ? 0 : body.length()));
        if (pendingSong == null || !pendingSong.id.equals(id)) {
            return;
        }
        if (nativePlaybackToken == playToken) {
            Diag.log(this, "onInfo skipped: native already started " + id);
            return;
        }
        urlInfoToken = playToken;
        if (body != null && body.indexOf("InvalidSessionKey") >= 0) {
            statusView.setText("会话失效，请重新登录");
            return;
        }
        if (downloadUrl == null || downloadUrl.length() == 0) {
            statusView.setText("没有 downloadUrl");
            return;
        }
        if (downloadUrl.startsWith("//")) {
            downloadUrl = "https:" + downloadUrl;
        }
        if (!isTrustedTianyiUrl(downloadUrl)) {
            Diag.log(this, "onInfo blocked untrusted downloadUrl host=" + hostOf(downloadUrl));
            statusView.setText("取链返回了非官方地址，已拒绝");
            return;
        }
        statusView.setText("打开直链以截获 CDN…");
        dlWeb.stopLoading();
        // 主播放取链优先：把可能还在跑的直链预取停掉，免得下载回调串台
        prefetchBusy = false;
        prefetchQueue.clear();
        prefetchSongId = null;
        mainDlPending = true;
        loadToken = playToken;
        wakeWebViews();
        dlWeb.loadUrl(downloadUrl);
        // 冷启动时 WebView 可能还没就绪，第一次 load 不一定触发下载回调；4 秒没起播就再拉一次
        final String firstUrl = downloadUrl;
        final int tokenAtSchedule = playToken;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (playToken == tokenAtSchedule && loadToken == tokenAtSchedule
                        && pendingSong != null && !PlayerService.hasPrepared()) {
                    Diag.log(MainActivity.this, "download timeout, reload once");
                    dlWeb.stopLoading();
                    dlWeb.loadUrl(firstUrl);
                    // 再给一次机会；6 秒还没截获就放开预取，别让预取一直重排
                    main.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            if (playToken == tokenAtSchedule && !PlayerService.hasPrepared()) {
                                mainDlPending = false;
                            }
                        }
                    }, 6000);
                }
            }
        }, 4000);
    }

    private String extractDownloadUrl(String body) {
        if (body == null || body.length() == 0) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(body);
            String direct = root.optString("downloadUrl", "");
            if (direct.length() > 0) {
                return direct;
            }
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                Object value = root.opt(keys.next());
                if (value instanceof JSONObject) {
                    String nested = ((JSONObject) value).optString("downloadUrl", "");
                    if (nested.length() > 0) {
                        return nested;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        int key = body.indexOf("\"downloadUrl\"");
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

    private String extractFileDownloadUrl(String body) {
        if (body == null || body.length() == 0) {
            return null;
        }
        try {
            JSONObject root = new JSONObject(body);
            String direct = root.optString("fileDownloadUrl", "");
            if (direct.length() > 0) {
                return direct;
            }
            JSONObject data = root.optJSONObject("data");
            if (data != null) {
                String nested = data.optString("fileDownloadUrl", "");
                if (nested.length() > 0) {
                    return nested;
                }
            }
            Iterator<String> keys = root.keys();
            while (keys.hasNext()) {
                Object value = root.opt(keys.next());
                if (value instanceof JSONObject) {
                    String nested = ((JSONObject) value).optString("fileDownloadUrl", "");
                    if (nested.length() > 0) {
                        return nested;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        int key = body.indexOf("\"fileDownloadUrl\"");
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

    /** 去掉 URL 查询串里的 limitrate 参数（天翼云盘用它限带宽） */
    private static String stripLimitRate(String url) {
        if (url == null) {
            return null;
        }
        String out = url.replaceAll("(?i)&limitrate=[^&]*", "");
        out = out.replaceAll("(?i)\\?limitrate=[^&]*&", "?");
        out = out.replaceAll("(?i)\\?limitrate=[^&]*$", "");
        return out;
    }

    private boolean isAudioName(String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(java.util.Locale.US);
        return lower.endsWith(".mp3")
                || lower.endsWith(".flac")
                || lower.endsWith(".wav")
                || lower.endsWith(".m4a")
                || lower.endsWith(".aac")
                || lower.endsWith(".ogg")
                || lower.endsWith(".wma")
                || lower.endsWith(".ape")
                || lower.endsWith(".opus");
    }

    /** 打开整理/合并后实际显示的曲目数（规则与 fillPage 完全一致）。 */
    private int visibleCount() {
        boolean organize = Organize.enabled(this);
        boolean mergeSameName = Organize.mergeDuplicates(this);
        if (!organize && !mergeSameName) {
            return all.size();
        }
        return buildGroupPlan(organize, mergeSameName).localOrder.size();
    }

    /** 状态栏数量：本地页显示曲库总数；“我喜欢的”页显示喜欢的显示行数（同名合并后 17 首）。 */
    private String libraryCountLabel() {
        if (tabIndex == 2) {
            if (onlineSearching) {
                return "在线搜索中…";
            }
            return "在线搜索" + (onlineHasResult ? " · " + onlineTracks.size() + " 条" : "");
        }
        if (tabIndex == 3) {
            if (currentQuery().length() > 0) {
                return "本地音乐 · 匹配 " + deviceSongs.size() + " / 共 " + deviceTotalCount + " 首";
            }
            return "本地音乐 · " + deviceSongs.size() + " 首";
        }
        return favOnly ? "我喜欢的 " + totalFav + " 首" : "曲库 " + visibleCount() + " 首";
    }

    private void updateLibraryStatus() {
        if (statusView == null) {
            return;
        }
        updateFavSyncBarVisibility();
        updateFavSyncBar();
        if (scanning || shouldShowSyncBar()) {
            return;
        }
        statusView.setText(libraryCountLabel());
    }

    // ---- 收藏页同步状态行 + 手动同步按钮（不改变 FavoritesSync 合并逻辑） ----

    private LinearLayout buildFavSyncBar() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(8), dp(3), dp(8), dp(3));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        favSyncTitle = new TextView(this);
        favSyncTitle.setTextSize(12);
        favSyncTitle.setTextColor(ThemeKit.sub(this));
        favSyncTitle.setSingleLine(true);
        favSyncTitle.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(favSyncTitle, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        favSyncSub = new TextView(this);
        favSyncSub.setTextSize(11);
        favSyncSub.setTextColor(ThemeKit.dim(this));
        favSyncSub.setSingleLine(true);
        favSyncSub.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(1);
        col.addView(favSyncSub, subLp);
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        favSyncBtn = new TextView(this);
        favSyncBtn.setText("同步");
        favSyncBtn.setTextSize(12);
        favSyncBtn.setTextColor(ThemeKit.accent(this));
        favSyncBtn.setGravity(Gravity.CENTER);
        favSyncBtn.setSingleLine(true);
        favSyncBtn.setMinHeight(dp(28));
        favSyncBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        favSyncBtn.setBackground(Glass.pill(this, false));
        favSyncBtn.setContentDescription("同步收藏");
        favSyncBtn.setOnClickListener(v -> onFavSyncClick());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLp.leftMargin = dp(6);
        row.addView(favSyncBtn, btnLp);
        row.setVisibility(View.GONE);
        return row;
    }

    /** 云盘音乐 / 我喜欢的 两页顶部都显示同步状态行+小按钮；扫描中让位给扫描进度。 */
    private boolean shouldShowSyncBar() {
        return !scanning && (tabIndex == 0 || tabIndex == 1);
    }

    private void updateFavSyncBarVisibility() {
        boolean show = shouldShowSyncBar();
        if (favSyncBar != null) {
            favSyncBar.setVisibility(show ? View.VISIBLE : View.GONE);
        }
        if (statusView != null) {
            statusView.setVisibility(show ? View.GONE : View.VISIBLE);
        }
    }

    private void updateFavSyncBar() {
        if (favSyncTitle == null || favSyncSub == null || favSyncBtn == null) {
            return;
        }
        boolean running = FavoritesSync.isRunning();
        long attempt = FavoritesSync.lastAttemptAt();
        long success = FavoritesSync.lastSuccessAt();
        long last = success;
        if (last <= 0) {
            try {
                last = getSharedPreferences("favorites_sync", MODE_PRIVATE).getLong("lastSyncAt", 0L);
            } catch (Throwable ignored) {
            }
        }
        boolean failed = !running && attempt > 0 && attempt > success
                && FavoritesSync.lastMessage() != null && FavoritesSync.lastMessage().length() > 0;
        boolean dirty = false;
        try {
            dirty = getSharedPreferences("favorites_sync", MODE_PRIVATE).getBoolean("dirty", false);
        } catch (Throwable ignored) {
        }
        String state;
        if (running) {
            state = "同步中…";
        } else if (failed) {
            state = "自动同步未生效";
        } else if (dirty) {
            state = "待同步…";
        } else {
            state = "自动同步";
        }
        String title;
        if (tabIndex == 1) {
            title = totalFavRaw + " 条收藏 · 合并后 " + favMergedCount + " 首 · " + state;
        } else {
            title = "曲库 " + localMergedCount + " 首 · " + state;
        }
        String time = last > 0
                ? android.text.format.DateFormat.format("HH:mm", last).toString() : "";
        String sub;
        if (running) {
            sub = time.length() > 0 ? "正在核对云端名单… · 上次成功 " + time : "正在核对云端名单…";
        } else if (failed) {
            sub = time.length() > 0 ? "上次成功 " + time + " · 点右侧同步重试" : "点右侧同步重试";
        } else if (dirty) {
            sub = time.length() > 0 ? "上次成功 " + time : "等待自动同步";
        } else {
            sub = time.length() > 0 ? "上次成功 " + time : "等待首次同步";
        }
        String btn = running ? "同步中…" : "同步";
        if (!title.equals(favSyncTitleShown)) {
            favSyncTitleShown = title;
            favSyncTitle.setText(title);
        }
        if (!sub.equals(favSyncSubShown)) {
            favSyncSubShown = sub;
            favSyncSub.setText(sub);
        }
        if (!btn.equals(favSyncBtnShown)) {
            favSyncBtnShown = btn;
            favSyncBtn.setText(btn);
        }
        if (favSyncBtn.isEnabled() == running) {
            favSyncBtn.setEnabled(!running);
            favSyncBtn.setAlpha(running ? 0.55f : 1f);
        }
    }

    private void onFavSyncClick() {
        if (FavoritesSync.isRunning()) {
            Toast.makeText(this, "正在同步，请稍候…", Toast.LENGTH_SHORT).show();
            updateFavSyncBar();
            return;
        }
        Diag.log(this, "fav manual button click");
        Toast.makeText(this, "正在同步云端数据…", Toast.LENGTH_SHORT).show();
        FavoritesSync.requestManual(this, (ok, message) -> {
            if (isFinishing() || isDestroyed()) {
                return;
            }
            updateFavSyncBar();
            Toast.makeText(MainActivity.this, message,
                    ok ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show();
        });
        main.postDelayed(this::updateFavSyncBar, 30L);
    }

    private void startFavSyncTimers() {
        main.removeCallbacks(favSyncUiTick);
        main.removeCallbacks(favSyncPeriodicTick);
        favSyncTickFirst = true;
        main.postDelayed(favSyncUiTick, 300L);
        main.postDelayed(favSyncPeriodicTick, 4000L);
        updateFavSyncBar();
    }

    private void stopFavSyncTimers() {
        main.removeCallbacks(favSyncUiTick);
        main.removeCallbacks(favSyncPeriodicTick);
    }

    /** 前台/回前台自动核对云端名单（补齐其它端改动）；runner/dirty/20s 内已尝试则跳过，避免重复上传。 */
    private void maybeRequestAutomaticFavoritesSync(String reason) {
        if (!resumed || scanning || FavoritesSync.isRunning()) {
            return;
        }
        if (CloudAccounts.isMcloud(this)) {
            // 自动核对（其它端改了收藏）也要走当前 provider；之前误检查天翼 Cookie，移动模式回前台永远不自动同步。
            if (!McloudClient.hasAuth(this)) return;
        } else {
            String cookie = CloudDrive.cloudCookie();
            if (cookie == null || cookie.length() == 0) return;
        }
        long now = System.currentTimeMillis();
        if (lastFavAutoRequestAt > 0 && now - lastFavAutoRequestAt < 20000L) {
            return;
        }
        long lastAttempt = FavoritesSync.lastAttemptAt();
        if (lastAttempt > 0 && now - lastAttempt < 20000L) {
            return;
        }
        boolean dirty = false;
        try {
            dirty = getSharedPreferences("favorites_sync", MODE_PRIVATE).getBoolean("dirty", false);
        } catch (Throwable ignored) {
        }
        if (dirty) {
            return;
        }
        lastFavAutoRequestAt = now;
        Diag.log(this, "fav auto sync request reason=" + reason);
        FavoritesSync.requestSync(this);
    }

    /** 同名歌曲体积差小于 0.5MB 视为同一版本（例如 28.1MB 与 27.9MB、两个 7.2MB）。 */
    private static final long SAME_SIZE_TOLERANCE = 512L * 1024L;

    /** 一次分组计划：local = 本地列表保留的索引；fav = 「我喜欢的」保留的索引。 */
    private static final class GroupPlan {
        final java.util.HashSet<Integer> local = new java.util.HashSet<>();
        /** 本地列表最终顺序：同名（含不同大小版本）保证相邻，组内按体积从大到小。 */
        final java.util.ArrayList<Integer> localOrder = new java.util.ArrayList<>();
        final java.util.HashSet<Integer> fav = new java.util.HashSet<>();
        /** 代表行 idx → 该显示组内所有已收藏成员的 max addedAt（收藏排序用，跨端一致）。 */
        final java.util.HashMap<Integer, Long> favTime = new java.util.HashMap<>();
        /** 收藏原始条数（合并前）；用于收藏页同步状态行「X 条收藏 · 合并后 Y 首」。 */
        int favRawCount;
    }

    /** id → 当前显示分组 token；用于“当前歌是否属于同一显示组”、定位隐藏重复版本等。 */
    private final java.util.HashMap<String, String> groupTokens = new java.util.HashMap<>();
    private int groupTokensAllSize = -1;
    private boolean groupTokensOrganize;
    private boolean groupTokensMerge;
    /** 10.2.8：同一曲库/开关/收藏版本下复用分组计划，避免每次刷新主线程重复跑300ms。 */
    private GroupPlan cachedApplyPlan;
    private int cachedApplySize = -1;
    private long cachedApplyFavRevision = -1L;
    private boolean cachedApplyOrganize;
    private boolean cachedApplyMerge;

    /** 歌名（不含歌手）作为「同名」判断依据：白小白朱鸽 / 白小白&朱鸽、未知歌手 / 南征北战 视为同名。 */
    private final java.util.HashMap<String, String> titleKeyMemo = new java.util.HashMap<>();

    private String songTitleKey(Song song) {
        if (song == null) {
            return "";
        }
        String memoKey = (song.name == null ? "" : song.name) + "\u0001"
                + (song.artist == null ? "" : song.artist) + "\u0001"
                + (song.title == null ? "" : song.title);
        String cached = titleKeyMemo.get(memoKey);
        if (cached != null) {
            return cached;
        }
        String title = "";
        String[] pair = SongName.of(song, true);
        if (pair != null && pair.length > 1) {
            title = pair[1] == null ? "" : pair[1];
        }
        if (title.trim().length() == 0) {
            title = SongName.base(song.name);
        }
        String norm = SongName.norm(SongName.versionBase(title));
        String key = norm.length() > 0 ? norm : SongName.key(song.name);
        if (titleKeyMemo.size() < 4000) {
            titleKeyMemo.put(memoKey, key);
        }
        return key;
    }

    private String tokenKey(Song song, int index) {
        if (song != null && song.id != null && song.id.length() > 0) {
            return song.id;
        }
        return "idx:" + index;
    }

    private boolean isFavoriteFast(android.content.SharedPreferences sp, Song song) {
        if (song == null) {
            return false;
        }
        if (song.id != null && song.id.length() > 0) {
            // id 权威；旧 n:/c: 键只用于迁移（Favorite.migrateLegacy 在载入曲库后先跑）
            return sp.getBoolean("i:" + song.id, false);
        }
        if (song.name != null && sp.getBoolean("n:" + song.name, false)) {
            return true;
        }
        String clean = cleanName(song.name);
        return clean.length() > 0 && sp.getBoolean("c:" + clean, false);
    }

    /**
     * 生成显示分组与保留项。核心规则：
     * 1) 自动整理打开、合并同名关闭：同名且体积差 < 0.5MB 归为一组，只留体积最大的；
     *    体积差 ≥ 0.5MB 的版本各自保留。
     * 2) 合并同名打开：同名（含 Live/现场版/括号版本说明，忽略歌手写法）全部归为一组，只留体积最大的。
     * 3) 两者都关：不过滤非音乐、不分组合并，全部保留。
     * 4) 组内有已收藏版本时，合并后的代表行优先保留收藏版本（多个收藏版本取体积最大的收藏版本）；
     *    没有收藏版本时才取体积最大的。本地列表和「我喜欢的」都只显示这一行，不再额外拆出两行。
     *    取消收藏后代表行恢复为体积最大的版本；从曲库删除照常（删除除外）。
     */
    private GroupPlan buildGroupPlan(boolean organize, boolean mergeSameName) {
        GroupPlan plan = new GroupPlan();
        groupTokens.clear();
        groupTokensAllSize = all.size();
        groupTokensOrganize = organize;
        groupTokensMerge = mergeSameName;
        int n = all.size();
        android.content.SharedPreferences favSp = getSharedPreferences("favorite", MODE_PRIVATE);
        boolean[] fav = new boolean[n];
        int favRaw = 0;
        for (int i = 0; i < n; i++) {
            fav[i] = isFavoriteFast(favSp, all.get(i));
            if (fav[i]) {
                favRaw++;
            }
        }
        plan.favRawCount = favRaw;
        if (!organize && !mergeSameName) {
            for (int i = 0; i < n; i++) {
                Song song = all.get(i);
                String key = tokenKey(song, i);
                groupTokens.put(key, "I:" + key);
                plan.local.add(i);
                if (fav[i]) {
                    plan.fav.add(i);
                }
            }
            fillGroupPlanFavTimes(plan, fav, n);
            fillLocalOrder(plan);
            return plan;
        }
        java.util.HashMap<String, java.util.ArrayList<Integer>> byTitle = new java.util.HashMap<>();
        for (int i = 0; i < n; i++) {
            Song song = all.get(i);
            if (song == null) {
                continue;
            }
            String key = tokenKey(song, i);
            boolean eligible = song.name != null && song.name.length() > 0
                    && (!organize || !nonMusic(song.name));
            if (!eligible) {
                if (organize) {
                    continue;
                }
                // 不整理时，坏名字/非音乐也按单首保留，不能被误删
                groupTokens.put(key, "I:" + key);
                plan.local.add(i);
                if (fav[i]) {
                    plan.fav.add(i);
                }
                continue;
            }
            String title = songTitleKey(song);
            if (mergeSameName) {
                groupTokens.put(key, "T:" + title);
            } else {
                java.util.ArrayList<Integer> members = byTitle.get(title);
                if (members == null) {
                    members = new java.util.ArrayList<>();
                    byTitle.put(title, members);
                }
                members.add(i);
            }
        }
        if (organize && !mergeSameName) {
            for (java.util.Map.Entry<String, java.util.ArrayList<Integer>> entry : byTitle.entrySet()) {
                java.util.ArrayList<Integer> members = entry.getValue();
                java.util.Collections.sort(members, new java.util.Comparator<Integer>() {
                    @Override
                    public int compare(Integer a, Integer b) {
                        return Long.compare(all.get(b).size, all.get(a).size);
                    }
                });
                long clusterMax = -1L;
                int clusterNo = -1;
                for (int index : members) {
                    long size = all.get(index).size;
                    // 体积差 < 0.5MB 视为同一版本；与当前组最大体积比较，避免链式误并
                    if (clusterNo < 0 || clusterMax - size >= SAME_SIZE_TOLERANCE) {
                        clusterNo++;
                        clusterMax = size;
                    }
                    groupTokens.put(tokenKey(all.get(index), index),
                            "S:" + entry.getKey() + "#" + clusterNo);
                }
            }
        }
        // 代表行：组内有收藏版本时优先保留收藏版本（多个收藏取最大的），否则取体积最大的；
        // 本地列表和「我喜欢的」都只显示这一行。
        java.util.HashMap<String, Integer> bestLocal = new java.util.HashMap<>();
        java.util.HashMap<String, Integer> bestFav = new java.util.HashMap<>();
        for (int i = 0; i < n; i++) {
            Song song = all.get(i);
            if (song == null) {
                continue;
            }
            String token = groupTokens.get(tokenKey(song, i));
            if (token == null) {
                continue;
            }
            Integer currentLocal = bestLocal.get(token);
            boolean betterLocal;
            if (currentLocal == null) {
                betterLocal = true;
            } else {
                boolean songFav = fav[i];
                boolean currentFav = fav[currentLocal];
                if (songFav != currentFav) {
                    betterLocal = songFav;
                } else {
                    betterLocal = song.size > all.get(currentLocal).size;
                }
            }
            if (betterLocal) {
                bestLocal.put(token, i);
            }
            if (fav[i]) {
                Integer currentFav = bestFav.get(token);
                if (currentFav == null || betterFavVersion(song, all.get(currentFav))) {
                    bestFav.put(token, i);
                }
            }
        }
        plan.local.addAll(bestLocal.values());
        plan.fav.addAll(bestFav.values());
        fillGroupPlanFavTimes(plan, fav, n);
        fillLocalOrder(plan);
        return plan;
    }

    /** 收藏组代表：size 大的优先；size 相同取 song.id 字符串较小者（id 缺失才用 name 字典序较小）。 */
    private static boolean betterFavVersion(Song a, Song b) {
        if (b == null) return true;
        if (a == null) return false;
        if (a.size != b.size) return a.size > b.size;
        boolean ai = a.id != null && a.id.length() > 0;
        boolean bi = b.id != null && b.id.length() > 0;
        if (ai && bi) {
            int c = a.id.compareTo(b.id);
            if (c != 0) return c < 0;
        } else if (ai != bi) {
            return ai;
        }
        String an = a.name == null ? "" : a.name;
        String bn = b.name == null ? "" : b.name;
        return an.compareTo(bn) < 0;
    }

    /**
     * 收藏排序取「显示组内全部已收藏成员的 max addedAt」——不取代表歌自己的时间。
     * 同步合并仍然按每个成员的 addedAt 事件时间，不变；这里只影响「我喜欢的」显示排序。
     */
    private void fillGroupPlanFavTimes(GroupPlan plan, boolean[] fav, int n) {
        java.util.HashMap<String, Long> maxByToken = new java.util.HashMap<>();
        for (int i = 0; i < n; i++) {
            if (!fav[i] || all.get(i) == null) continue;
            String token = groupTokens.get(tokenKey(all.get(i), i));
            if (token == null) continue;
            long t = Favorite.timeOf(this, all.get(i));
            Long old = maxByToken.get(token);
            if (old == null || t > old) {
                maxByToken.put(token, t);
            }
        }
        for (Integer rep : plan.fav) {
            if (rep == null || rep < 0 || rep >= n || all.get(rep) == null) continue;
            String token = groupTokens.get(tokenKey(all.get(rep), rep));
            Long t = token == null ? null : maxByToken.get(token);
            plan.favTime.put(rep, t == null ? Favorite.timeOf(this, all.get(rep)) : t);
        }
    }

    /**
     * 本地列表排序：同名歌曲（即使大小不同、没有被合并）必须挨在一起；
     * 组与组之间保持曲库原始顺序，组内体积大的在前。
     */
    private void fillLocalOrder(GroupPlan plan) {
        plan.localOrder.clear();
        java.util.LinkedHashMap<String, java.util.ArrayList<Integer>> groups =
                new java.util.LinkedHashMap<>();
        for (int i = 0; i < all.size(); i++) {
            if (!plan.local.contains(i)) {
                continue;
            }
            Song song = all.get(i);
            String title = song == null ? "" : songTitleKey(song);
            String key = title.length() > 0 ? title : "I:" + (song == null ? "" : song.id);
            java.util.ArrayList<Integer> members = groups.get(key);
            if (members == null) {
                members = new java.util.ArrayList<>();
                groups.put(key, members);
            }
            members.add(i);
        }
        for (java.util.ArrayList<Integer> members : groups.values()) {
            java.util.Collections.sort(members, new java.util.Comparator<Integer>() {
                @Override
                public int compare(Integer a, Integer b) {
                    int bySize = Long.compare(all.get(b).size, all.get(a).size);
                    return bySize != 0 ? bySize : Integer.compare(a, b);
                }
            });
            plan.localOrder.addAll(members);
        }
    }

    /** 保证 groupTokens 与当前曲库/开关一致（延迟重建）。 */
    private void invalidateGroupTokens() {
        groupTokens.clear();
        groupTokensAllSize = -1;
        cachedApplyPlan = null;
        cachedApplySize = -1;
    }

    private void ensureGroupTokens() {
        boolean organize = Organize.enabled(this);
        boolean mergeSameName = Organize.mergeDuplicates(this);
        boolean stale = groupTokensAllSize != all.size() || groupTokensOrganize != organize
                || groupTokensMerge != mergeSameName
                || (all.size() > 0 && groupTokens.isEmpty());
        if (stale) {
            buildGroupPlan(organize, mergeSameName);
        }
    }

    private String groupTokenFor(Song song) {
        ensureGroupTokens();
        if (song == null) {
            return null;
        }
        String key = song.id != null && song.id.length() > 0 ? song.id : "";
        String token = groupTokens.get(key);
        return token != null ? token : "I:" + key;
    }

    /** 两首歌是否属于当前列表里的同一个显示项（id 相同，或属于同一合并组）。 */
    private boolean sameVisibleGroup(Song a, Song b) {
        if (a == null || b == null) {
            return false;
        }
        if (a.id != null && a.id.equals(b.id)) {
            return true;
        }
        ensureGroupTokens();
        String ta = groupTokenFor(a);
        String tb = groupTokenFor(b);
        return ta != null && ta.equals(tb);
    }

    /** 收藏变化会改变同名合并分组（收藏版本不参与合并），本地列表和“我喜欢的”都要重算。 */
    private void onFavQuick() {
        syncPageRefs();
        applyFilter();
    }

    /** 下面两个都是纯函数（同输入同输出）但内部是正则，959 首 × 两遍 × 每秒都在跑，必须缓存 */
    private final java.util.HashMap<String, String> cleanMemo = new java.util.HashMap<>();
    private final java.util.HashMap<String, Boolean> nonMusicMemo = new java.util.HashMap<>();

    private String cleanName(String name) {
        if (name == null) {
            return "";
        }
        String cached = cleanMemo.get(name);
        if (cached != null) {
            return cached;
        }
        String value = SongName.clean(name);
        if (cleanMemo.size() < 4000) {
            cleanMemo.put(name, value);
        }
        return value;
    }

    private boolean nonMusic(String name) {
        if (name == null) {
            return false;
        }
        Boolean cached = nonMusicMemo.get(name);
        if (cached != null) {
            return cached;
        }
        boolean value = NonMusic.isNonMusic(name);
        if (nonMusicMemo.size() < 4000) {
            nonMusicMemo.put(name, value);
        }
        return value;
    }

    private String currentQuery() {
        return searchBox == null || searchBox.getText() == null
                ? "" : searchBox.getText().toString().trim().toLowerCase(java.util.Locale.US);
    }

    /** 回车后保住搜索框焦点/光标和键盘；键盘若被系统隐藏，稍后再拉起来。 */
    private void keepSearchFocus() {
        if (searchBox == null) {
            return;
        }
        searchBox.requestFocus();
        Editable text = searchBox.getText();
        if (text != null) {
            searchBox.setSelection(text.length());
        }
        final android.view.inputmethod.InputMethodManager imm =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null) {
            searchBox.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (searchBox != null && searchBox.hasFocus() && !isFinishing()) {
                        imm.showSoftInput(searchBox,
                                android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
                    }
                }
            }, 80L);
        }
    }

    /** 搜索筛选：输入时只显示匹配歌曲；查询变化时结果列表回到顶部，点击结果后再回完整列表定位。 */
    private void applyFilter() {
        // 扫描时主页很可能被播放页盖住：列表看不见还刷它，等于每 900ms 抢走主线程 70ms，
        // 播放页的碟片旋转就会一顿一顿。不可见就先记一笔，回到前台再补。
        if (scanning && !resumed) {
            filterPending = true;
            return;
        }
        // 页面可能被 ViewPager2 重绑；先把 list/empty 字段校正到当前真正挂载的页面
        syncPageRefs();
        long filterStart = android.os.SystemClock.uptimeMillis();
        boolean organize = Organize.enabled(this);
        boolean mergeSameName = Organize.mergeDuplicates(this);
        organizeSnapshot = organize;
        mergeSnapshot = mergeSameName;
        favoriteRevision = Favorite.revision();
        GroupPlan plan;
        if (cachedApplyPlan != null && cachedApplySize == all.size()
                && cachedApplyFavRevision == favoriteRevision
                && cachedApplyOrganize == organize && cachedApplyMerge == mergeSameName
                && groupTokensAllSize == all.size()) {
            plan = cachedApplyPlan;
        } else {
            plan = buildGroupPlan(organize, mergeSameName);
            cachedApplyPlan = plan;
            cachedApplySize = all.size();
            cachedApplyFavRevision = favoriteRevision;
            cachedApplyOrganize = organize;
            cachedApplyMerge = mergeSameName;
        }
        totalFavRaw = plan.favRawCount;
        favMergedCount = plan.fav.size();
        localMergedCount = plan.localOrder.size();
        String query = currentQuery();
        boolean searching = query.length() > 0;
        boolean queryChanged = !query.equals(lastFilterQuery);
        if (queryChanged) {
            lastFilterQuery = query;
            // 查询一变，旧的定位重试立刻失效，避免清空搜索后又被旧目标滚走
            locateSeq++;
        }
        // 搜索时列表只显示匹配歌曲（单独列出结果）；点结果播放时再清空搜索、回完整列表定位。
        // 输入过程中不切换标签、不滚列表、不抢焦点，避免输入法光标丢失。
        boolean keepFocus = searchBox != null && searchBox.hasFocus();
        totalLocal = fillPage(shownLocal, false, query, plan);
        totalFav = fillPage(shownFav, true, query, plan);
        if (!searching) capturePlaybackBaseQueue();
        updateLibraryStatus();
        TextView currentEmptyLocal = pageEmptyForTab(false);
        if (currentEmptyLocal != null) {
            currentEmptyLocal.setText(searching
                    ? "没有找到匹配的歌曲。可输入汉字、拼音全拼、首字母或拼音+汉字混合（如 tianhou / th / tian后）。"
                    : "曲库为空。登录后点「扫描」。");
        }
        TextView currentEmptyFav = pageEmptyForTab(true);
        if (currentEmptyFav != null) {
            currentEmptyFav.setText(searching
                    ? "没有找到匹配的歌曲。可输入汉字、拼音全拼、首字母或拼音+汉字混合（如 tianhou / th / tian后）。"
                    : "还没有收藏。点歌曲行里右侧的红心，收藏后出现在这里。");
        }
        String stampLocal = stampOf(shownLocal);
        String stampFav = stampOf(shownFav);
        // 内容没变就不要 notify：否则每轮刷新都把可见行全部重绑，滑动自然就卡
        boolean notified = false;
        if (adapterLocal != null && !stampLocal.equals(lastStampLocal)) {
            lastStampLocal = stampLocal;
            adapterLocal.notifyDataSetChanged();
            notified = true;
        }
        if (adapterFav != null && !stampFav.equals(lastStampFav)) {
            lastStampFav = stampFav;
            adapterFav.notifyDataSetChanged();
            notified = true;
        }
        boolean hadPendingLocate = pendingLocateId != null;
        if (searching) {
            clearSearchHighlight();
        } else if (pendingLocateId != null) {
            String target = pendingLocateId;
            pendingLocateId = null;
            applySearchHighlight(target);
        } else {
            clearSearchHighlight();
        }
        if (queryChanged) {
            // 搜索结果换了一批：把列表滚回顶部，让第一首匹配歌曲真的出现在第一行。
            // 之前这里保留旧的滚动像素位置，用户会看到结果从第 4 行开始、前几首藏在上面。
            scrollLocal = 0;
            scrollFav = 0;
            final ListView ll = pageListForTab(false);
            final ListView lf = pageListForTab(true);
            if (ll != null) {
                ll.setSelection(0);
                ll.post(new Runnable() {
                    @Override
                    public void run() {
                        ll.setSelection(0);
                    }
                });
            }
            if (lf != null) {
                lf.setSelection(0);
                lf.post(new Runnable() {
                    @Override
                    public void run() {
                        lf.setSelection(0);
                    }
                });
            }
            Diag.log(this, "searchFilter changed qlen=" + query.length()
                    + " local=" + shownLocal.size() + " fav=" + shownFav.size()
                    + " pending=" + hadPendingLocate + " focus=" + keepFocus);
        }
        if (keepFocus && searchBox != null && !searchBox.hasFocus() && !isFinishing()) {
            // 画面刷新/列表重绑如果碰掉了搜索框焦点，立刻还回去，保证输入法光标不丢
            searchBox.requestFocus();
            Editable text = searchBox.getText();
            if (text != null) {
                searchBox.setSelection(text.length());
            }
        }
        long cost = android.os.SystemClock.uptimeMillis() - filterStart;
        // 超过 25ms 就要点名：这已经是掉一到两帧的量级，扫描时滑动卡通常就是它
        if (Diag.verbose(this) || cost >= 25) {
            Diag.log(this, "applyFilter " + (cost >= 25 ? "SLOW " : "") + cost + "ms"
                    + " all=" + all.size() + " local=" + shownLocal.size()
                    + " fav=" + shownFav.size() + " notified=" + notified
                    + " search=" + searching + " scan=" + scanning);
        }
    }

    private void applySearchHighlight(String id) {
        if (id == null ? searchHighlightId == null : id.equals(searchHighlightId)) {
            return;
        }
        searchHighlightId = id;
        if (adapterLocal != null) {
            adapterLocal.setHighlight(id);
        }
        if (adapterFav != null) {
            adapterFav.setHighlight(id);
        }
    }

    private void clearSearchHighlight() {
        if (searchHighlightId == null) {
            return;
        }
        searchHighlightId = null;
        if (adapterLocal != null) {
            adapterLocal.setHighlight(null);
        }
        if (adapterFav != null) {
            adapterFav.setHighlight(null);
        }
    }

    /** 填一页的数据：搜索词 + 是否只看收藏 + 分页上限。返回总命中数。 */
    private int fillPage(List<Song> out, boolean favoritesOnly, String query, GroupPlan plan) {
        out.clear();
        boolean organize = Organize.enabled(this);
        // 分组/保留规则统一由 buildGroupPlan 计算，避免状态栏、搜索、收藏列表各用一套规则。
        // 本地列表按 localOrder（同名相邻、组内大体积在前）；我喜欢的仍按收藏时间倒序。
        java.util.ArrayList<Integer> order = favoritesOnly
                ? new java.util.ArrayList<>(plan.fav) : plan.localOrder;
        java.util.ArrayList<FavHit> favHits = favoritesOnly ? new java.util.ArrayList<FavHit>() : null;
        int count = 0;
        for (int oi = 0; oi < order.size(); oi++) {
            int i = order.get(oi);
            Song song = all.get(i);
            if (song == null) {
                continue;
            }
            String haystack = organize ? cleanName(song.name)
                    : (song.name == null ? "" : song.name);
            // 支持中文、拼音全拼和首字母（如 tianhou / th / tian hou）直接定位歌曲
            if (query.length() > 0 && !PinyinSearch.matches(haystack, query)) {
                continue;
            }
            if (favoritesOnly) {
                // 「我喜欢的」按显示组的收藏时间倒序（组内已收藏成员的 max addedAt），先全收最后再排
                Long groupTime = plan.favTime.get(i);
                long favTime = groupTime == null ? Favorite.timeOf(this, song) : groupTime;
                favHits.add(new FavHit(song, favTime, i, songTitleKey(song)));
                count++;
                continue;
            }
            if (count < shownLimit) {
                out.add(song);
            }
            count++;
        }
        if (favoritesOnly) {
            java.util.Collections.sort(favHits, FAV_ORDER);
            for (int i = 0; i < favHits.size() && i < shownLimit; i++) {
                out.add(favHits.get(i).song);
            }
        }
        return count;
    }

    /**
     * 收藏排序（三方统一 spec，2026-12-20）：
     * 组时间 ts 新→旧，ts=0 全部垫后；同 ts 按 UTF-16 code unit 降序依次比较
     * 代表行 song.id 字符串 → 代表行 rawName → size → titleKey；index 只作最后兜底。
     * 不使用 locale、不受本地 sortMode 影响。
     */
    private static final class FavHit {
        final Song song;
        final long time;
        final int index;
        final String titleKey;

        FavHit(Song song, long time, int index, String titleKey) {
            this.song = song;
            this.time = time;
            this.index = index;
            this.titleKey = titleKey == null ? "" : titleKey;
        }
    }

    private static final java.util.Comparator<FavHit> FAV_ORDER = new java.util.Comparator<FavHit>() {
        @Override
        public int compare(FavHit a, FavHit b) {
            boolean aHas = a.time > 0L;
            boolean bHas = b.time > 0L;
            if (aHas != bHas) {
                return aHas ? -1 : 1;
            }
            if (aHas && a.time != b.time) {
                return a.time > b.time ? -1 : 1;
            }
            // 同 ts（含都为 0）：跨设备稳定键，UTF-16 code unit 降序。
            String ai = a.song.id == null ? "" : a.song.id;
            String bi = b.song.id == null ? "" : b.song.id;
            int c = bi.compareTo(ai);
            if (c != 0) return c;
            String an = a.song.name == null ? "" : a.song.name;
            String bn = b.song.name == null ? "" : b.song.name;
            c = bn.compareTo(an);
            if (c != 0) return c;
            if (a.song.size != b.song.size) {
                return a.song.size > b.song.size ? -1 : 1;
            }
            c = b.titleKey.compareTo(a.titleKey);
            if (c != 0) return c;
            // 所有稳定键都相同才退回本地 index；只用于完全同名同大小的兜底。
            if (a.index == b.index) {
                return 0;
            }
            return a.index > b.index ? -1 : 1;
        }
    };

    private File libraryFile() {
        return AccountScope.libraryFile(this);
    }

    private void loadLibrary() {
        File file = libraryFile();
        if (!file.exists() || file.length() <= 0) {
            return;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] buf = new byte[(int) file.length()];
            int offset = 0;
            int read;
            while (offset < buf.length && (read = in.read(buf, offset, buf.length - offset)) > 0) {
                offset += read;
            }
            String text = new String(buf, 0, offset, "UTF-8");
            JSONArray array = new JSONArray(text);
            int raw = array.length();
            all.clear();
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String id = item.optString("id", "");
                String name = item.optString("name", "");
                if (id.length() == 0 || name.length() == 0) {
                    continue;
                }
                long loadedSize = item.optLong("size", 0L);
                if (loadedSize < MIN_SONG || loadedSize > MAX_SONG || Deleted.contains(id, name, loadedSize)) {
                    continue;
                }
                Song loaded = new Song(id, name, loadedSize);
                NameFix.apply(loaded);
                all.add(loaded);
            }
            rememberScanOrder();
            java.util.Comparator<Song> sortCmp = sortComparator();
            if (sortCmp != null) {
                java.util.Collections.sort(all, sortCmp);
            }
            Favorite.migrateLegacy(this, all);
            invalidateGroupTokens();
            if (all.size() != raw) {
                saveLibrary();
            }
            updateLibraryStatus();
        } catch (Exception ignored) {
            statusView.setText("本地曲库读取失败，可重新扫描");
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void saveLibrary() {
        Diag.log(this, "saveLibrary songs=" + all.size());
        try {
            // 10.2.17：所有快照构造、与磁盘远端变更对账、写入都在同一把 STATE_LOCK 内。
            // 旧实现先在锁外拍快照，后台 DeletedSync 刚恢复/删除的条目会被旧快照覆盖丢数据。
            synchronized (Favorite.STATE_LOCK) {
                JSONArray array = new JSONArray();
                java.util.HashSet<String> ids = new java.util.HashSet<>();
                for (int i = 0; i < all.size(); i++) {
                    Song song = all.get(i);
                    if (song == null || song.id == null) continue;
                    // 远端墓碑已到达时，即使本机内存 all 还是旧快照也不能写回已删除歌曲。
                    if (Deleted.contains(song.id, song.name, song.size)) continue;
                    JSONObject item = new JSONObject();
                    item.put("id", song.id);
                    item.put("name", song.name);
                    item.put("size", song.size);
                    array.put(item);
                    ids.add(song.id);
                }
                // 磁盘上比本次内存快照更新的条目（典型为 DeletedSync 刚恢复）且没有删除墓碑：补回保存结果。
                File disk = libraryFile();
                if (disk.exists() && disk.length() > 0 && disk.length() < 16L * 1024 * 1024) {
                    try (FileInputStream in = new FileInputStream(disk)) {
                        byte[] buf = new byte[(int) disk.length()];
                        int off = 0, n;
                        while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
                        JSONArray old = new JSONArray(new String(buf, 0, off, "UTF-8"));
                        for (int i = 0; i < old.length(); i++) {
                            JSONObject o = old.optJSONObject(i);
                            if (o == null) continue;
                            String id = o.optString("id", "");
                            String name = o.optString("name", "");
                            long size = o.optLong("size", 0L);
                            if (id.length() == 0 || name.length() == 0 || ids.contains(id)) continue;
                            if (Deleted.contains(id, name, size)) continue;
                            JSONObject item = new JSONObject();
                            item.put("id", id);
                            item.put("name", name);
                            item.put("size", size);
                            array.put(item);
                            ids.add(id);
                        }
                    } catch (Throwable ignored) {
                        // 旧文件损坏时不拿它覆盖本次仍可保存的内存曲库。
                    }
                }
                File tmp = new File(libraryFile().getParentFile(), "library.json.save.tmp");
                try (FileOutputStream out = new FileOutputStream(tmp)) {
                    out.write(array.toString().getBytes("UTF-8"));
                    out.getFD().sync();
                }
                if (!tmp.renameTo(libraryFile())) {
                    tmp.delete();
                    throw new java.io.IOException("library rename failed");
                }
            }
        } catch (Exception e) {
            Diag.log(this, "saveLibrary failed " + e.getClass().getSimpleName());
            statusView.setText("保存曲库失败");
        }
    }

    private void handleResult(String id, String body) {
        if (id == null) {
            return;
        }
        if (id.startsWith("L:")) {
            String rest = id.substring(2);
            int colon = rest.lastIndexOf(':');
            if (colon <= 0) {
                inFlight = Math.max(0, inFlight - 1);
                pumpSoon();
                return;
            }
            String folderId = rest.substring(0, colon);
            int page = 1;
            try {
                page = Integer.parseInt(rest.substring(colon + 1));
            } catch (Exception ignored) {
            }
            onListPage(folderId, page, body);
        } else if (id.startsWith("I:")) {
            onInfo(id.substring(2), body);
        } else if (id.startsWith("Q:")) {
            Diag.log(this, "handleResult Q id=" + id);
            onPrefetchQueued(id.substring(2), body);
        }
    }

    private void handleError(String id, String message) {
        Diag.log(this, "cloud error id=" + id + " msg=" + message);
        if (id != null && id.startsWith("L:")) {
            onListError(id, message);
        } else {
            statusView.setText("请求失败：" + message);
        }
    }

    private class CloudBridge {
        private boolean accept(String id, String nonce) {
            if (nonce == null || !bridgeNonce.equals(nonce)) {
                Diag.log(MainActivity.this, "CloudBridge ignored bad nonce");
                return false;
            }
            if (id == null || !pendingBridgeIds.remove(id)) {
                Diag.log(MainActivity.this, "CloudBridge ignored unexpected request id");
                return false;
            }
            return true;
        }

        private boolean trustedCaller() {
            WebView w = apiWeb;
            if (w == null) return false;
            String u = w.getUrl();
            if (isTrustedTianyiUrl(u)) return true;
            Diag.log(MainActivity.this, "CloudBridge ignored untrusted host=" + hostOf(u == null ? "" : u));
            return false;
        }

        @JavascriptInterface
        public void onResult(final String id, final String nonce, final String body) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (!trustedCaller() || !accept(id, nonce)) return;
                    handleResult(id, body);
                }
            });
        }

        @JavascriptInterface
        public void onError(final String id, final String nonce, final String message) {
            main.post(new Runnable() {
                @Override
                public void run() {
                    if (!trustedCaller() || !accept(id, nonce)) return;
                    handleError(id, message);
                }
            });
        }
    }

    @Override
    protected void onDestroy() {
        main.removeCallbacks(keepAlive);
        main.removeCallbacks(downloadBadgeRefresh);
        // 失效所有在途异步回调（取链/预取/2.5s 兜底/重试/延时封面/改名）：
        // 否则 Activity 已销毁仍可能调用已置空的 WebView 或后台起播。
        playToken++;
        locateSeq++;
        main.removeCallbacksAndMessages(null);
        pendingBridgeIds.clear();
        apiReady = false;
        stopLocalFileObservers();
        if (scanning) {
            scanning = false;
            scanHadError = true;
            Diag.log(this, "scan interrupted by onDestroy, found=" + found.size()
                    + " keep old library=" + all.size());
            // 扫描被取消（返回键/销毁）绝不把部分 found 写回曲库
            try {
                ScanService.stop(this);
            } catch (Throwable ignored) {
            }
        }
        if (current == this) {
            Diag.log(this, "MainActivity onDestroy");
            UPLOAD_LIFECYCLE.incrementAndGet();
            current = null;
        }
        if (apiWeb != null) {
            apiWeb.removeJavascriptInterface("CloudBridge");
            apiWeb.destroy();
            apiWeb = null;
        }
        if (dlWeb != null) {
            dlWeb.destroy();
            dlWeb = null;
        }
        if (gdSignWeb != null) {
            GdSigner.detach(gdSignWeb);
            gdSignWeb.destroy();
            gdSignWeb = null;
        }
        if (lxWeb != null) {
            LxRuntime.detach(lxWeb);
            lxWeb.removeJavascriptInterface("AndroidLx");
            lxWeb.destroy();
            lxWeb = null;
        }
        super.onDestroy();
    }

    private String[] splitName(String name) {
        return SongName.split(name);
    }

    public Song currentSongPublic() {
        return pendingSong;
    }

    /** 当前账号的云盘曲库是否仍包含这个 id（设备歌词→账号层镜像同步前判断用）。 */
    public boolean inCloudLibrary(String id) {
        if (id == null || id.length() == 0) return false;
        for (int i = 0; i < all.size(); i++) {
            Song s = all.get(i);
            if (s != null && id.equals(s.id)) return true;
        }
        return false;
    }

    /** 「已下载」管理页（设置里进入）的播放/配歌词入口：让本地播放走主页同一套队列与歌词层。 */
    public void playDeviceSongPublic(Song song, boolean openLyric) {
        if (song == null) return;
        shown = deviceSongs;
        playSong(song, false);
        if (openLyric) {
            startActivity(new Intent(this, LyricSearchActivity.class));
        } else {
            openPlayer();
        }
    }

    public void playPrevPublic() {
        if (isOnlineSong(pendingSong)) {
            if (!navigateOnline(-1)) statusView.setText("没有上一首");
            return;
        }
        restoreShownIfNeeded();
        List<Song> nav = playbackNavigationList();
        if (nav.isEmpty()) {
            return;
        }
        if (playMode() == 1) {
            Song prev = shufflePrevSong(pendingSong);
            if (prev != null) {
                playSong(prev, false);
                return;
            }
        }
        int currentIndex = pendingSong == null ? -1 : indexOfVisible(nav, pendingSong.id);
        int index = currentIndex >= 0 ? (currentIndex - 1 + nav.size()) % nav.size()
                : nav.size() - 1;
        playSong(nav.get(index), false);
    }

    public void playNextPublic() {
        playNext();
    }

    /**
     * 播放按钮的统一入口：主页播放条、播放页封面、播放页歌词页都走这里。
     *
     * <p>进程重启后服务里还没有 prepared 的播放器，这时候发 ACTION_PAUSE 只会被忽略
     * （以前在封面页/歌词页按播放没反应就是这个原因），所以先用当前歌曲重新起播；
     * 已经有播放器的才交给服务去 toggle 暂停/继续。
     */
    public void playCurrentPublic() {
        if (!PlayerService.hasPrepared()) {
            if (PlayerService.isPreparing()) {
                // 缓冲/准备中按播放键 = 切换暂停意图，不能重新 playSong 取链（会永远起不来）
                Diag.log(this, "play button -> toggle while preparing (pause intent)");
                Intent preparingIntent = new Intent(this, PlayerService.class);
                preparingIntent.setAction(PlayerService.ACTION_PAUSE);
                startService(preparingIntent);
                applyPlaying(PlayerService.playing());
                return;
            }
            if (pendingSong == null) {
                statusView.setText("没有正在播放的歌曲");
                return;
            }
            Diag.log(this, "play button -> start streaming (no prepared player)");
            playSong(pendingSong);
            applyPlaying(PlayerService.playing());
            return;
        }
        Diag.log(this, "play button -> toggle prepared playing=" + PlayerService.playing());
        Intent intent = new Intent(this, PlayerService.class);
        intent.setAction(PlayerService.ACTION_PAUSE);
        startService(intent);
        applyPlaying(PlayerService.playing());
    }

    private final BroadcastReceiver playReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent != null && PlayerService.ACTION_TRACK_ENDED.equals(intent.getAction())) {
                // 下一首由 PlayerService 通过 playNextFromService() 触发，这里只记日志，避免重复跳歌
                android.util.Log.i("CloudMusic", "receiver got TRACK_ENDED");
                return;
            }
            if (intent != null && Favorite.ACTION_FAVORITE_CHANGED.equals(intent.getAction())) {
                onFavQuick();
                refreshDownloadStates();
                return;
            }
            if (intent != null && DeletedSync.ACTION_DELETED_CHANGED.equals(intent.getAction())) {
                // 云同步把远端的删除/恢复写回了 library.json：重读曲库并刷新列表
                if (!scanning) {
                    libraryNeedsReload = false;
                    loadLibrary();
                    applyFilter();
                    refreshDownloadStates();
                }
                return;
            }
            applyPlaying(intent != null && intent.getBooleanExtra(PlayerService.EXTRA_PLAYING, false));
        }
    };

    private final Runnable barTick = new Runnable() {
        @Override
        public void run() {
            refreshBarLyric();
            if (barCover != null) {
                int duration = PlayerService.duration();
                int position = PlayerService.position();
                barCover.setProgress(duration > 0 ? position / (float) duration : 0f);
                barCover.setRingColor(LyricColor.get(MainActivity.this));
                barCover.setSpinning(PlayerService.playing());
            }
            main.postDelayed(this, 150);
        }
    };

    private void applyPlaying(boolean playing) {
        if (playButton != null) {
            playButton.setImageResource(playing ? R.drawable.ic_pause : R.drawable.ic_play);
        }
    }

    private void refreshBarLyric() {
        // 修复：以前 LyricLive 只有 PlayerActivity 加载歌词后才有内容，回主页才有底栏歌词。
        // 现在 MainActivity 自己读本地缓存，切歌后底栏立刻能显示当前歌词行。
        LyricLive.ensureFromCache(this, pendingSong);
        LyricLive.refresh(PlayerService.position());
        if (barSub == null) {
            return;
        }
        String lyric = LyricLive.text;
        if (lyric != null && lyric.length() > 0 && barKaraoke != null) {
            barSub.setVisibility(android.view.View.GONE);
            barKaraoke.setVisibility(android.view.View.VISIBLE);
            barKaraoke.setState(lyric, LyricLive.progress);
            return;
        }
        if (barKaraoke != null) {
            barKaraoke.setVisibility(android.view.View.GONE);
        }
        barSub.setVisibility(android.view.View.VISIBLE);
        barSub.setEllipsize(TextUtils.TruncateAt.END);
        if (pendingSong != null) {
            String[] pair = SongName.of(pendingSong, Organize.enabled(this));
            String artist = pair[0].length() == 0 ? "未知歌手" : pair[0];
            barSub.setText(artist + " · " + SongAdapter.formatSize(pendingSong.size));
        }
    }


    private void openPlayer() {
        Intent intent = new Intent(this, PlayerActivity.class);
        startActivity(intent);
        overridePendingTransition(R.anim.slide_up_in, R.anim.hold);
    }

    @Override
    protected void onPause() {
        resumed = false;
        stopCloudFolderTimers();
        stopFavSyncTimers();
        Downloads.removeListener(downloadsListener);
        if (playRx) {
            unregisterReceiver(playReceiver);
            playRx = false;
        }
        main.removeCallbacks(barTick);
        main.removeCallbacks(resumeSoftRefresh);
        super.onPause();
        if (scanning) {
            if (apiWeb != null) { apiWeb.resumeTimers(); }
            if (apiWeb != null) {
                apiWeb.onResume();
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        OnlinePreview.stop();
        if (scanning) {
            if (apiWeb != null) { apiWeb.resumeTimers(); }
            if (apiWeb != null) {
                apiWeb.onResume();
            }
        }
    }

    private boolean needLogin() {
        if (CloudAccounts.isMcloud(this)) return !McloudClient.hasAuth(this);
        String cookie = CookieManager.getInstance().getCookie("https://cloud.189.cn");
        return cookie == null || cookie.length() == 0;
    }

    /**
     * 9.19.33：右上角“登录”只在未登录时显示。
     * 之前已登录仍显示，点它进 LoginActivity 后检测到已登录又自动回主页，看起来像没用还退回主页。
     */
    private void updateReloginVisibility() {
        if (relogin == null) return;
        boolean loggedIn = CloudAccounts.isMcloud(this)
                ? McloudClient.hasAuth(this) : CloudAccounts.hasTianyiLogin();
        relogin.setVisibility(loggedIn ? View.GONE : View.VISIBLE);
    }

    /**
     * 防误切页：歌曲列表竖向滚动，但 ViewPager2 内置 RecyclerView 的横向拦截阈值很小
     * （横向位移一超过 touchSlop 就抢事件）。上滑时手指稍斜就会被它当成横滑切页。
     *
     * <p>改成“默认先锁竖向”：一次手势里位移超过 touchSlop 时先禁止 ViewPager2 拦截，
     * 交给列表滚动；只有后续变成非常明确的横向（|dx| > 2.2×|dy| 且 > 2.5×touchSlop）
     * 才 requestDisallowInterceptTouchEvent(false) 放行给 ViewPager2，保证横滑切页仍可用。
     *
     * <p>注意：ViewPager2 没有重写 requestDisallowInterceptTouchEvent，直接调在 pager 上
     * 只会拦它自己/父级，拦不住真正负责横滑的**内部 RecyclerView**；所以必须对这个子 View 调。
     */
    private android.view.ViewGroup pagerTouchTarget() {
        if (pager == null) {
            return null;
        }
        for (int i = 0; i < pager.getChildCount(); i++) {
            android.view.View child = pager.getChildAt(i);
            if (child instanceof RecyclerView) {
                return (RecyclerView) child;
            }
        }
        if (pager.getChildCount() > 0 && pager.getChildAt(0) instanceof android.view.ViewGroup) {
            return (android.view.ViewGroup) pager.getChildAt(0);
        }
        return pager;
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (pager != null && ev != null) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                pagerGuardX = ev.getX();
                pagerGuardY = ev.getY();
                pagerGuardState = 0;
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = Math.abs(ev.getX() - pagerGuardX);
                float dy = Math.abs(ev.getY() - pagerGuardY);
                float slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
                if (pagerGuardState == 0) {
                    if (Math.max(dx, dy) > slop) {
                        // 一律先锁：竖向、斜向、1:1 抖动乃至起步横向，都先留给列表滚动
                        pagerGuardState = 1;
                        android.view.ViewGroup target = pagerTouchTarget();
                        if (target != null) {
                            target.requestDisallowInterceptTouchEvent(true);
                        }
                        Diag.log(this, "pager swipe lock vertical dx=" + (int) dx + " dy=" + (int) dy
                                + " slop=" + (int) slop);
                    }
                } else if (pagerGuardState == 1) {
                    // 一开始按竖向锁了，但后续变成非常明确的横向：放行（横滑切页仍可用）
                    if (dx > dy * 2.2f && dx > slop * 2.5f) {
                        pagerGuardState = 2;
                        android.view.ViewGroup target = pagerTouchTarget();
                        if (target != null) {
                            target.requestDisallowInterceptTouchEvent(false);
                        }
                        Diag.log(this, "pager swipe unlock horizontal dx=" + (int) dx + " dy=" + (int) dy);
                    }
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                pagerGuardState = 0;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    // ---- B：上传后三端互见；前台只轻量 list /云盘音乐，按 fileId 合并进本地账号库 ----

    private void startCloudFolderTimers() {
        main.removeCallbacks(cloudFolderTick);
        main.removeCallbacks(cloudFolderSyncWatch);
        cloudFolderLastFavSyncAt = FavoritesSync.lastSuccessAt();
        main.postDelayed(cloudFolderTick, 700L);
        main.postDelayed(cloudFolderSyncWatch, 2000L);
    }

    private void stopCloudFolderTimers() {
        main.removeCallbacks(cloudFolderTick);
        main.removeCallbacks(cloudFolderSyncWatch);
    }

    private void requestCloudFolderRefresh() {
        if (!resumed || scanning || cloudFolderRefreshBusy) return;
        if (CloudAccounts.isMcloud(this)) return; // 天翼目录刷新不参与移动云盘账号
        if (System.currentTimeMillis() < cloudFolderBackoffUntil) return;
        String cookie = CloudDrive.cloudCookie();
        if (cookie == null || cookie.length() == 0) return;
        cloudFolderRefreshBusy = true;
        final Context app = getApplicationContext();
        new Thread(() -> {
            try {
                String folderId = CloudDrive.findMusicFolder(app);
                if (folderId == null || folderId.length() == 0) {
                    Diag.log(app, "cloud folder refresh skip no-folder");
                    cloudFolderRefreshBusy = false;
                    noteCloudFolderFailure();
                    return;
                }
                final String fid = folderId;
                final ArrayList<CloudDrive.Entry> entries = CloudDrive.listFolder(app, folderId);
                cloudFolderFailStreak = 0;
                cloudFolderBackoffUntil = 0L;
                // 9.19.16：和上次见到的 /云盘音乐 音频 id 对比；消失的 id 先逐一核实：
                //  - 文件还在（只是被移到别的目录/改名）：全盘模式下保留，不误删；
                //  - 接口明确说文件不存在（用户删除/移到回收站）：从曲库移除，不再反复取链。
                LinkedHashSet<String> nowIds = new LinkedHashSet<>();
                for (CloudDrive.Entry e : entries) {
                    if (e != null && !e.folder && e.id != null && e.id.length() > 0
                            && CloudDrive.isAudioFileName(e.name)) {
                        nowIds.add(e.id);
                    }
                }
                String prevRaw = getSharedPreferences("ui", MODE_PRIVATE).getString(PREF_CLOUD_FOLDER_SEEN, "");
                ArrayList<String> gone = new ArrayList<>();
                if (prevRaw != null && prevRaw.length() > 0) {
                    int checked = 0;
                    for (String oldId : prevRaw.split(",")) {
                        String id = oldId == null ? "" : oldId.trim();
                        if (id.length() == 0 || nowIds.contains(id)) continue;
                        if (checked >= 40) break;
                        checked++;
                        try {
                            CloudUrlResolver.resolve(app, id);
                        } catch (Throwable t) {
                            if (CloudUrlResolver.isFileGone(t)) gone.add(id);
                        }
                    }
                }
                final ArrayList<String> confirmedGone = gone;
                final String nowCsv = joinIds(nowIds);
                main.post(() -> {
                    cloudFolderRefreshBusy = false;
                    if (isFinishing() || isDestroyed()) return;
                    if (scanning) {
                        Diag.log(MainActivity.this, "cloud folder refresh skip scanning");
                        return;
                    }
                    applyCloudFolderEntries(fid, entries, confirmedGone, nowCsv);
                });
            } catch (Throwable t) {
                Diag.log(app, "cloud folder refresh fail " + t.getClass().getSimpleName()
                        + (t.getMessage() == null ? "" : " " + t.getMessage()));
                cloudFolderRefreshBusy = false;
                noteCloudFolderFailure();
            }
        }, "cloud-folder-refresh").start();
    }

    /** 失败退避：首次仍等下一轮 20s；连续失败 40s、80s、160s、最长 5 分钟后再试。 */
    private void noteCloudFolderFailure() {
        cloudFolderFailStreak = Math.min(8, cloudFolderFailStreak + 1);
        long delay = 20000L << Math.min(4, cloudFolderFailStreak - 1);
        if (delay > 300000L) delay = 300000L;
        cloudFolderBackoffUntil = System.currentTimeMillis() + delay;
        Diag.log(getApplicationContext(), "cloud folder refresh backoff streak=" + cloudFolderFailStreak
                + " nextMs=" + delay);
    }

    private static String joinIds(java.util.Collection<String> ids) {
        StringBuilder sb = new StringBuilder();
        if (ids != null) {
            for (String id : ids) {
                if (id == null || id.length() == 0) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(id);
            }
        }
        return sb.toString();
    }

    private void applyCloudFolderEntries(String folderId, ArrayList<CloudDrive.Entry> entries,
                                         java.util.Collection<String> confirmedGone, String nowIdsCsv) {
        if (folderId == null || entries == null) return;
        if (nowIdsCsv != null) {
            getSharedPreferences("ui", MODE_PRIVATE).edit().putString(PREF_CLOUD_FOLDER_SEEN, nowIdsCsv).apply();
        }
        boolean prune = folderId.equals(CloudDrive.scanRootId(this));
        HashMap<String, Song> byId = new HashMap<>();
        for (Song s : all) {
            if (s != null && s.id != null) byId.put(s.id, s);
        }
        LinkedHashMap<String, CloudDrive.Entry> audio = new LinkedHashMap<>();
        for (CloudDrive.Entry e : entries) {
            if (e == null || e.folder || e.id == null || e.id.length() == 0) continue;
            if (!CloudDrive.isAudioFileName(e.name)) continue;
            audio.put(e.id, e);
        }
        int added = 0, updated = 0, removed = 0;
        for (CloudDrive.Entry e : audio.values()) {
            Song cur = byId.get(e.id);
            if (cur != null) {
                long size = e.size > 0 ? e.size : cur.size;
                Song probe = new Song(cur.id, e.name, size);
                NameFix.apply(probe);
                if (!probe.name.equals(cur.name) || size != cur.size) {
                    cur.name = probe.name;
                    cur.size = size;
                    updated++;
                }
                continue;
            }
            if (e.size < MIN_SONG || e.size > MAX_SONG) continue;
            if (Deleted.contains(e.id, e.name, e.size)) continue;
            Song s = new Song(e.id, e.name, e.size);
            NameFix.apply(s);
            all.add(s);
            allIds.add(s.id);
            added++;
        }
        // 9.19.18 修复：不再用“/云盘音乐 顶层列表差集”直接清库——扫描是递归的，子目录歌曲会被误删。
        // 无论全盘还是单目录模式，都只移除“上次见过、这次消失、且接口明确确认已不存在”的条目；
        // 被移到其它目录但还存在的文件保留。删除确认只认 confirmedGone。
        if (confirmedGone != null && !confirmedGone.isEmpty()) {
            for (int i = all.size() - 1; i >= 0; i--) {
                Song s = all.get(i);
                if (s != null && s.id != null && confirmedGone.contains(s.id) && !audio.containsKey(s.id)) {
                    all.remove(i);
                    allIds.remove(s.id);
                    urlCache.remove(s.id);
                    urlCacheTime.remove(s.id);
                    fastUrlIds.remove(s.id);
                    removed++;
                }
            }
        }
        if (added + updated + removed == 0) {
            return;
        }
        rememberScanOrder();
        java.util.Comparator<Song> cmp = sortComparator();
        if (cmp != null) java.util.Collections.sort(all, cmp);
        Favorite.migrateLegacy(this, all);
        invalidateGroupTokens();
        saveLibrary();
        applyFilter();
        refreshDownloadStates();
        updateLibraryStatus();
        Diag.log(this, "cloud folder refresh added=" + added + " updated=" + updated + " removed=" + removed
                + " prune=" + prune + " verifiedGone=" + (confirmedGone == null ? 0 : confirmedGone.size())
                + " total=" + all.size());
        if (added > 0 && resumed) {
            Toast.makeText(MainActivity.this, "云盘音乐新增 " + added + " 首",
                    Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        updateReloginVisibility();
        startCloudFolderTimers();
        startFavSyncTimers();
        // 从播放页/设置页返回时页面可能被重绑，先校正当前 ListView 引用
        syncPageRefs();
        Downloads.addListener(downloadsListener);
        if (filterPending) {
            filterPending = false;
            applyFilter();
        }
        applyPlaying(PlayerService.playing());
        if (!playRx) {
            IntentFilter filter = new IntentFilter(PlayerService.ACTION_STATE_CHANGED);
            filter.addAction(PlayerService.ACTION_TRACK_ENDED);
            filter.addAction(PlayerService.ACTION_TRACK_FAILED);
            filter.addAction(Favorite.ACTION_FAVORITE_CHANGED);
            filter.addAction(DeletedSync.ACTION_DELETED_CHANGED);
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(playReceiver, filter, RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(playReceiver, filter);
            }
            playRx = true;
        }
        main.removeCallbacks(barTick);
        main.post(barTick);
        if (apiLoadFailed && !apiReady) {
            // 回到前台时如果 apiWeb 还停在错误页，重新来一轮重载
            apiReloadAttempts = 0;
            scheduleApiReload();
        }
        if (pendingSong != null && !PlayerService.hasPrepared()
                && System.currentTimeMillis() - playRequestAt > 5000 && playRequestAt > 0) {
            Diag.log(this, "resume: retry pending play " + pendingSong.name);
            playRequestAt = System.currentTimeMillis();
            evalFetch("I:" + pendingSong.id, INFO_URL + pendingSong.id);
        }
        if (scanning) {
            if (apiWeb != null) { apiWeb.resumeTimers(); }
            updateScanStatus();
            return;
        }
        // 从播放页/设置页返回时不重读曲库、不重排列表：只有曲库为空、自动整理或合并同名开关变了、
        // 或设置里刚恢复过已删除歌曲才刷新，
        // 否则 733 首的 JSON 解析 + 排序 + 150 行重绑全在主线程，返回必然卡。
        if (libraryNeedsReload || all.isEmpty() || organizeSnapshot != Organize.enabled(this)
                || mergeSnapshot != Organize.mergeDuplicates(this)
                || favoriteRevision != Favorite.revision()) {
            libraryNeedsReload = false;
            loadLibrary();
            applyFilter();
        }
        // 10.2.10：先让返回/滑下动画顺畅启动，再在 320ms 后刷新轻量状态；不再在 onResume 首帧前重绑在线/本地整页。
        main.removeCallbacks(resumeSoftRefresh);
        main.postDelayed(resumeSoftRefresh, 320L);
        if (rescanAfterResume) {
            rescanAfterResume = false;
            if (apiReady && !scanning) {
                startScan();
            } else {
                statusView.setText("整理完成：云盘页面就绪后请点「扫描」");
            }
        }
        consumeReturnLocate();
        if (getSharedPreferences("favorites_sync", MODE_PRIVATE).getBoolean("dirty", false)) {
            FavoritesSync.scheduleSync(this);
        }
    }

    /** 返回主页动画之后再做非紧急刷新；只更新可见下载标记/文字，不重载列表封面。 */
    private final Runnable resumeSoftRefresh = new Runnable() {
        @Override
        public void run() {
            if (isFinishing() || isDestroyed() || !resumed) return;
            refreshDownloadStates();
            updateLibraryStatus();
            refreshOnlineLabels();
            if (tabIndex == 3) {
                // 本地页可能刚完成手动下载：需要把新下载加入列表，但不在动画期间做。
                refreshDeviceViews();
            }
        }
    };

    /**
     * 消费“从播放页/搜索返回要定位”的标记。onResume 里正常调用；扫描中 onResume 会提前 return，
     * 所以 finishScan 末尾也补调一次，避免扫描一结束就丢了返回定位（REVIEW D.2）。
     */
    private void consumeReturnLocate() {
        if (homeLocateId != null) {
            // 从播放页返回：再定位一次搜索点歌时的那一行（打开播放页期间列表可能还没完成布局）
            final String targetId = homeLocateId;
            homeLocateId = null;
            if (currentQuery().length() == 0) {
                Diag.log(this, "searchLocate resume id=" + targetId);
                locateHomeSong(targetId);
            }
        }
        if (locateCurrentOnReturn) {
            locateCurrentOnReturn = false;
            if (currentQuery().length() == 0) {
                locateCurrentAfterBar();
            }
        }
    }

        /** 启动时把底部播放条恢复到上次的歌（只显示，不自动播放）。 */
    private void restoreLastSong() {
        if (pendingSong != null) {
            return;
        }
        android.content.SharedPreferences ui = getSharedPreferences("ui", MODE_PRIVATE);
        String lastName = ui.getString("lastSongName", null);
        if (lastName == null || lastName.length() == 0) {
            return;
        }
        for (int i = 0; i < all.size(); i++) {
            Song candidate = all.get(i);
            if (lastName.equals(candidate.name)) {
                pendingSong = candidate;
                bindBar(candidate);
                return;
            }
        }
    }

private void resumeFromPrefs() {
        // PlayService alive check：正在播放就不续播，避免突然插播旧记录
        if (PlayerService.alive()) {
            return;
        }
        android.util.Log.i("CloudMusic", "resumeLog check");
        try {
            android.content.SharedPreferences sp = getSharedPreferences("playback", MODE_PRIVATE);
            String title = sp.getString("title", "");
            int pos = sp.getInt("pos", 0);
            long ts = sp.getLong("ts", 0L);
            if (ts <= 0 || System.currentTimeMillis() - ts > 6L * 3600 * 1000) {
                return;
            }
            if (title == null || title.length() == 0 || pos < 3000) {
                return;
            }
            for (int i = 0; i < all.size(); i++) {
                Song song = all.get(i);
                if (song.name != null && song.name.equals(title)) {
                    PlayerService.resumeSeekMs = pos;
                    PlayerService.resumeTitle = title;
                    pendingSong = song;
                    bindBar(song);
                    scrollToCurrentSong();
                    statusView.setText("上次听到：" + splitName(title)[1] + "  " + (pos / 1000) + "s");
                    return;
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void showSortDialog() {
        String[] items = new String[]{"默认（扫描顺序）", "按歌名（拼音）", "按歌手", "按文件大小"};
        ThemeKit.dialog(this)
                .setTitle("排序方式")
                .setSingleChoiceItems(items, sortMode, (dialog, which) -> {
                    sortMode = which;
                    getSharedPreferences("ui", MODE_PRIVATE).edit()
                            .putInt("sortMode", sortMode).apply();
                    applySort();
                    dialog.dismiss();
                })
                .show();
    }

    private void applySort() {
        long started = android.os.SystemClock.uptimeMillis();
        int mode = sortMode;
        final java.util.IdentityHashMap<Song, String> sortKeys = new java.util.IdentityHashMap<>();
        if (mode == 1 || mode == 2) {
            // 10.2.5：以前每次 compare 都重新 SongName.of（拆分/正则整理），1500+ 首排序要算两三万次导致点击卡顿。
            // 每首歌只计算一次排序键，比较器只读缓存；默认扫描顺序与文件大小无需解析。
            boolean organize = Organize.enabled(this);
            for (Song s : all) {
                if (s == null) continue;
                String[] pair = SongName.of(s, organize);
                if (mode == 1) {
                    sortKeys.put(s, pair[1].length() == 0 ? (s.name == null ? "" : s.name) : pair[1]);
                } else {
                    sortKeys.put(s, pair[0].length() == 0 ? "未知歌手" : pair[0]);
                }
            }
        }
        java.util.Comparator<Song> cmp = sortComparator(sortKeys, mode);
        if (cmp != null) {
            java.util.Collections.sort(all, cmp);
            // 排序改变的是下标顺序，GroupPlan 存的是下标，必须失效后重建。
            invalidateGroupTokens();
        }
        applyFilter();
        updateLibraryStatus();
        Diag.log(this, "sort mode=" + mode + " n=" + all.size() + " ms="
                + (android.os.SystemClock.uptimeMillis() - started));
    }

    private java.util.Comparator<Song> sortComparator() {
        return sortComparator(null, sortMode);
    }

    private java.util.Comparator<Song> sortComparator(
            final java.util.IdentityHashMap<Song, String> precomputed, final int mode) {
        if (mode == 0) {
            return (a, b) -> Integer.compare(
                    scanOrder.containsKey(a.id) ? scanOrder.get(a.id) : Integer.MAX_VALUE,
                    scanOrder.containsKey(b.id) ? scanOrder.get(b.id) : Integer.MAX_VALUE);
        }
        if (mode == 1 || mode == 2) {
            if (precomputed != null) {
                return (a, b) -> {
                    String ka = precomputed.get(a);
                    String kb = precomputed.get(b);
                    return (ka == null ? "" : ka).compareToIgnoreCase(kb == null ? "" : kb);
                };
            }
            if (mode == 1) {
                return (a, b) -> displayName(a).compareToIgnoreCase(displayName(b));
            }
            return (a, b) -> artistOf(a).compareToIgnoreCase(artistOf(b));
        }
        if (mode == 3) {
            return (a, b) -> Long.compare(a.size, b.size);
        }
        return null;
    }

    private void rememberScanOrder() {
        scanOrder.clear();
        for (int i = 0; i < all.size(); i++) {
            Song s = all.get(i);
            if (s != null && s.id != null) {
                scanOrder.put(s.id, i);
            }
        }
    }

    private String displayName(Song song) {
        String[] pair = SongName.of(song, Organize.enabled(this));
        return pair[1].length() == 0 ? (song.name == null ? "" : song.name) : pair[1];
    }

    private String artistOf(Song song) {
        String[] pair = SongName.of(song, Organize.enabled(this));
        return pair[0].length() == 0 ? "未知歌手" : pair[0];
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        getSharedPreferences("ui", MODE_PRIVATE).edit()
                .putInt("scrollLocal", scrollLocal)
                .putInt("scrollFav", scrollFav)
                .putInt("tab", tabIndex)
                .apply();
        outState.putInt("scrollLocal", scrollLocal);
        outState.putInt("scrollFav", scrollFav);
        outState.putInt("tabIndex", tabIndex);
        outState.putInt("shownLimit", shownLimit);
    }

    private void restoreScroll() {
        syncPageRefs();
        if (listLocal != null) {
            listLocal.setSelection(scrollLocal);
        }
        if (listFav != null) {
            listFav.setSelection(scrollFav);
        }
    }

    /**
     * 搜索点歌后的主页定位：先高亮，等列表完成一次布局后再滚到目标行；
     * 从播放页返回时 onResume 还会再调用一次，确保“回到主页能看到它”。
     */
    private void locateHomeSong(final String id) {
        if (id == null) {
            return;
        }
        applySearchHighlight(id);
        locateHomeAttempt(id, 0, ++locateSeq);
    }

    /**
     * 列表完成布局/Activity 恢复的时机不稳定：分多次重试，直到当前标签的目标行真的滚到附近。
     * 每次重试前后都打日志，便于确认是“post 没跑”“ListView 未 attach”还是被后续刷新顶回顶部。
     */
    private void locateHomeAttempt(final String id, final int attempt, final int seq) {
        long delay = attempt == 0 ? 140L : 380L;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (seq != locateSeq || currentQuery().length() > 0) {
                    return;
                }
                syncPageRefs();
                final ListView cur = pageListForTab(favOnly);
                final List<Song> curData = favOnly ? shownFav : shownLocal;
                final int idx = indexOfVisible(curData, id);
                Diag.log(MainActivity.this, "searchLocate attempt=" + attempt + " id=" + id
                        + " tab=" + (favOnly ? "fav" : "local")
                        + " idx=" + idx
                        + " attached=" + (cur != null && cur.isAttachedToWindow())
                        + " shown=" + (cur != null && cur.isShown())
                        + " children=" + (cur == null ? -1 : cur.getChildCount())
                        + " topBefore=" + (cur == null ? -1 : cur.getFirstVisiblePosition())
                        + " listHash=" + System.identityHashCode(cur)
                        + " qlen=" + currentQuery().length());
                selectSong(id, pageListForTab(false), shownLocal);
                selectSong(id, pageListForTab(true), shownFav);
                main.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != locateSeq) {
                            return;
                        }
                        syncPageRefs();
                        ListView now = pageListForTab(favOnly);
                        int nowIdx = indexOfVisible(favOnly ? shownFav : shownLocal, id);
                        int top = now == null ? -1 : now.getFirstVisiblePosition();
                        int expected = Math.max(0, nowIdx - 1);
                        boolean ok = nowIdx >= 0 && Math.abs(top - expected) <= 2;
                        Diag.log(MainActivity.this, "searchLocate check attempt=" + attempt
                                + " id=" + id + " idx=" + nowIdx + " expectedTop=" + expected
                                + " top=" + top + " ok=" + ok
                                + " attached=" + (now != null && now.isAttachedToWindow())
                                + " children=" + (now == null ? -1 : now.getChildCount())
                                + " listHash=" + System.identityHashCode(now));
                        if (!ok && attempt < 4 && currentQuery().length() == 0) {
                            locateHomeAttempt(id, attempt + 1, seq);
                        }
                    }
                }, 240L);
            }
        }, delay);
    }

    private int indexOfId(List<Song> data, String id) {
        if (data == null || id == null) {
            return -1;
        }
        for (int i = 0; i < data.size(); i++) {
            if (id.equals(data.get(i).id)) {
                return i;
            }
        }
        return -1;
    }

    /** 在当前显示列表里找 id；找不到就按整理/合并后的同一组找代表行（当前歌的重复文件被隐藏时用）。 */
    private int indexOfVisible(List<Song> data, String id) {
        int idx = indexOfId(data, id);
        if (idx >= 0) {
            return idx;
        }
        if (data == null || id == null) {
            return -1;
        }
        ensureGroupTokens();
        String token = groupTokens.get(id);
        if (token != null) {
            for (int i = 0; i < data.size(); i++) {
                Song item = data.get(i);
                if (item != null && token.equals(groupTokens.get(tokenKey(item, i)))) {
                    return i;
                }
            }
        }
        // 兜底：token 表异常/未命中时按基础歌名找当前显示行（当前歌可能被合并到收藏/最大版本）
        Song target = songById(id);
        if (target != null) {
            String title = songTitleKey(target);
            if (title.length() > 0) {
                for (int i = 0; i < data.size(); i++) {
                    Song item = data.get(i);
                    if (item != null && title.equals(songTitleKey(item))) {
                        return i;
                    }
                }
            }
        }
        return -1;
    }

    private void scrollToCurrentSong() {
        // 刚发起的 playSong（尤其删掉当前歌→播下一首、点歌换歌）服务里 currentSongId 要等 startPlay 才更新，
        // 这期间它还是上一首；优先用本次目标 pendingSong，否则会去定位已不在列表的旧歌。
        String currentId = pendingSong == null ? null : pendingSong.id;
        if (currentId == null || currentId.length() == 0) {
            currentId = PlayerService.currentSongId();
        }
        if (currentId == null) {
            return;
        }
        syncPageRefs();
        // syncPageRefs 已把字段校正到当前挂载页面；直接用字段避免页面切换初期 pageListForTab 返回 null
        if (listLocal != null) {
            selectSong(currentId, listLocal, shownLocal);
        }
        if (listFav != null) {
            selectSong(currentId, listFav, shownFav);
        }
    }

    /**
     * 从底部播放条进入封面页后返回：回到原来的标签（本地音乐或我喜欢的），
     * 定位到当前播放歌曲所在行。动态页面查找 + 两次延迟，覆盖页面重绑/布局。
     */
    private void locateCurrentAfterBar() {
        // 主页列表默认只加载前 150 首；当前歌可能在第 600 行之外，先展开完整列表再定位
        if (all.size() > shownLimit) {
            shownLimit = Math.max(150, all.size());
            if (currentQuery().length() == 0) {
                applyFilter();
            }
        }
        // 强制按最新曲库/收藏/开关重建分组，避免 token 表残留导致当前歌定位失败
        invalidateGroupTokens();
        final int seq = ++locateSeq;
        Diag.log(this, "returnLocate start tab=" + (favOnly ? "fav" : "local")
                + " currentId=" + PlayerService.currentSongId() + " pending="
                + (pendingSong == null ? "null" : pendingSong.id));
        // 从播放页返回时页面可能在 0.6s 后才重新 attach；分多次重试直到当前标签定位成功
        long[] delays = new long[]{160L, 560L, 1000L, 1500L};
        for (int i = 0; i < delays.length; i++) {
            final int attempt = i;
            main.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (seq != locateSeq || currentQuery().length() > 0) {
                        return;
                    }
                    syncPageRefs();
                    String currentId = PlayerService.currentSongId();
                    if (currentId == null && pendingSong != null) {
                        currentId = pendingSong.id;
                    }
                    if (currentId == null) {
                        return;
                    }
                    scrollToCurrentSong();
                    List<Song> data = favOnly ? shownFav : shownLocal;
                    ListView list = favOnly ? listFav : listLocal;
                    int idx = indexOfVisible(data, currentId);
                    int expected = Math.max(0, idx - 1);
                    int top = list == null ? -1 : list.getFirstVisiblePosition();
                    boolean ok = idx >= 0 && Math.abs(top - expected) <= 2;
                    Diag.log(MainActivity.this, "returnLocate attempt=" + attempt
                            + " tab=" + (favOnly ? "fav" : "local")
                            + " currentId=" + currentId + " idx=" + idx
                            + " expectedTop=" + expected + " top=" + top + " ok=" + ok
                            + " attached=" + (list != null && list.isAttachedToWindow())
                            + " localAttached=" + (listLocal != null && listLocal.isAttachedToWindow())
                            + " favAttached=" + (listFav != null && listFav.isAttachedToWindow()));
                    if (ok) {
                        locateSeq++;
                    }
                }
            }, delays[i]);
        }
    }

    private void selectSong(final String id, final ListView list, final List<Song> data) {
        if (list == null || data.isEmpty()) {
            return;
        }
        ensureGroupTokens();
        String targetToken = id == null ? null : groupTokens.get(id);
        Song targetSong = songById(id);
        String targetTitle = targetSong == null ? null : songTitleKey(targetSong);
        int groupIndex = -1;
        int found = -1;
        for (int i = 0; i < data.size(); i++) {
            Song item = data.get(i);
            if (id.equals(item.id)) {
                found = i;
                break;
            }
            if (targetToken != null && groupIndex < 0 && item != null) {
                String itemToken = groupTokens.get(tokenKey(item, i));
                if (targetToken.equals(itemToken)) {
                    groupIndex = i;
                }
            }
        }
        if (found < 0) {
            found = groupIndex;
        }
        if (found < 0 && targetTitle != null && targetTitle.length() > 0) {
            // token 表异常时按基础歌名兜底；当前歌被合并后通常能在同歌名行找到
            for (int i = 0; i < data.size(); i++) {
                Song item = data.get(i);
                if (item != null && targetTitle.equals(songTitleKey(item))) {
                    found = i;
                    break;
                }
            }
        }
        if (found < 0) {
            return;
        }
        final int target = Math.max(0, found - 1);
        if (data == shownLocal) {
            scrollLocal = target;
        } else if (data == shownFav) {
            scrollFav = target;
        }
        if (list.isAttachedToWindow()) {
            // 页面正在暂停/恢复时 post 可能排在旧布局之后，先立刻定位一次
            list.setSelectionFromTop(target, dp(8));
        }
        list.post(new Runnable() {
            @Override
            public void run() {
                Diag.log(MainActivity.this, "selectSong apply local=" + (data == shownLocal)
                        + " target=" + target + " attached=" + list.isAttachedToWindow()
                        + " topBefore=" + list.getFirstVisiblePosition()
                        + " children=" + list.getChildCount()
                        + " count=" + (list.getAdapter() == null ? -1 : list.getAdapter().getCount()));
                list.setSelection(target);
                list.setSelectionFromTop(target, dp(8));
            }
        });
    }


    /** 右侧细滑块：可拖动快速定位 */
    private class ScrollRail extends View {
        private final android.os.Handler hideHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        private final Runnable hideTask = new Runnable() {
            @Override
            public void run() {
                animate().alpha(0f).setDuration(300).start();
            }
        };
        private final ListView target;
        private final List<Song> data;

        ScrollRail(Context context, ListView target, List<Song> data) {
            super(context);
            this.target = target;
            this.data = data;
            setAlpha(0f);
        }

        void show() {
            hideHandler.removeCallbacks(hideTask);
            if (getAlpha() < 1f) {
                animate().alpha(1f).setDuration(160).start();
            }
            invalidate();
            hideHandler.postDelayed(hideTask, 1000);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int h = getHeight();
            int total = data.size();
            if (total <= 1 || target == null) {
                return;
            }
            int first = target.getFirstVisiblePosition();
            float top = h * (first / (float) total);
            float len = Math.max(dp(48), h * (1f / Math.max(1, total / 8f)));
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setColor(ThemeKit.isDark(this.getContext()) ? 0x40FFFFFF : 0x33000000);
            float cx = getWidth() - dp(3);
            canvas.drawRoundRect(cx - dp(2), top, cx + dp(2), Math.min(h, top + len), dp(2), dp(2), paint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (target == null) {
                return false;
            }
            if (event.getAction() == MotionEvent.ACTION_DOWN || event.getAction() == MotionEvent.ACTION_MOVE) {
                show();
                float ratio = Math.max(0f, Math.min(1f, event.getY() / Math.max(1f, getHeight())));
                int index = (int) (ratio * Math.max(0, data.size() - 1));
                target.setSelection(index);
                invalidate();
                return true;
            }
            return true;
        }
    }

    /** 后台把整库封面补齐到本地：只补缺的，近 3 天失败过的跳过；串行+节流避免被限流。 */
    private void prefetchCovers() {
        new Thread(() -> {
            try {
                Thread.sleep(1500);
                List<Song> snapshot = new ArrayList<>(all);
                int total = snapshot.size();
                int fetched = 0;
                int checked = 0;
                for (Song song : snapshot) {
                    checked++;
                    if (CoverCache.hasCover(MainActivity.this, song)
                            || CoverCache.recentMiss(MainActivity.this, song.id)) {
                        continue;
                    }
                    boolean ok = CoverCache.fetchToDisk(MainActivity.this, song);
                    if (ok) {
                        fetched++;
                    }
                    Thread.sleep(ok ? 120 : 220);
                    if (fetched > 0 && fetched % 25 == 0) {
                        final int got = fetched;
                        final int at = checked;
                        main.post(() -> {
                            if (!scanning && statusView != null && tabIndex != 3) {
                                statusView.setText("封面补齐 " + got + " 张（已检查 " + at + "/" + total + "）");
                            }
                        });
                    }
                }
                final int got = fetched;
                main.post(() -> {
                    if (!scanning && statusView != null) {
                        if (tabIndex == 3) {
                            statusView.setText(libraryCountLabel());
                        } else {
                            statusView.setText(libraryCountLabel() + " · 本次新补封面 " + got + " 张");
                        }
                    }
                });
            } catch (Exception ignored) {
            }
        }).start();
    }

    /**
     * 联网核对「歌手/歌名」顺序：只有命中歌手的名字正好等于现在的歌名时才交换。
     * 核对过的记进 namecheck.txt，之后不再重复请求；修正落盘到 namefix.json。
     */
    private void fixReversedNames() {
        if (!Organize.enabled(this)) {
            return;
        }
        new Thread(() -> {
            int changed = 0;
            try {
                Thread.sleep(500);
                for (Song song : new ArrayList<>(all)) {
                    String base = SongName.base(song.name);
                    if (!base.contains(" - ") && !base.contains("-")) {
                        continue;
                    }
                    if (NameFix.has(song.name) || NameFix.isChecked(song.name)) {
                        continue;
                    }
                    if (needsTagLookup(song)) {
                        continue;   // 乱码名/未知歌手交给标签识别那一轮
                    }
                    if (nonMusic(song.name)) {
                        continue;
                    }
                    String[] hit = CoverCache.lookup(song.name);
                    NameFix.markChecked(MainActivity.this, song.name);
                    if (hit == null) {
                        Thread.sleep(120);
                        continue;
                    }
                    String hitArtist = SongName.norm(hit[0]);
                    String hitTitle = SongName.norm(hit[1]);
                    String[] current = SongName.split(song.name);
                    String currentArtist = SongName.norm(current[0]);
                    String currentTitle = SongName.norm(current[1]);
                    // 两边都要对得上才换：命中歌手 == 现在的歌名，且命中歌名 == 现在的歌手
                    if (hitArtist.length() > 0 && hitTitle.length() > 1
                            && hitArtist.equals(currentTitle)
                            && !hitArtist.equals(currentArtist)
                            && (currentArtist.contains(hitTitle) || hitTitle.contains(currentArtist))) {
                        NameFix.put(MainActivity.this, song.name, hit[0], hit[1]);
                        song.artist = hit[0];
                        song.title = hit[1];
                        changed++;
                        android.util.Log.i("CloudMusic", "namefix " + song.name + " -> " + hit[0] + " / " + hit[1]);
                    }
                    Thread.sleep(300);
                }
            } catch (Exception ignored) {
            }
            NameFix.flush(MainActivity.this);
            if (changed > 0) {
                final int total = changed;
                main.post(() -> {
                    applyFilter();
                    android.util.Log.i("CloudMusic", "namefix corrected=" + total);
                });
            }
        }).start();
    }

    /** 名字像乱码，或者压根没有歌手：值得去音频标签里碰碰运气。 */
    private boolean needsTagLookup(Song song) {
        if (song == null || song.name == null) {
            return false;
        }
        String[] parts = SongName.parts(song.name);
        if (parts[0].length() == 0) {
            return true;
        }
        return looksGarbage(parts[0]) || looksGarbage(parts[1]);
    }

    private boolean looksGarbage(String value) {
        if (value == null) {
            return false;
        }
        String text = value.trim();
        if (text.length() < 6) {
            return false;
        }
        if (text.matches("[0-9a-fA-F]{8,}")) {
            return true;
        }
        return text.matches("[0-9_\\- .]{6,}");
    }

    private boolean isSaneTag(String artist, String title) {
        if (artist == null || title == null) {
            return false;
        }
        if (artist.length() == 0 || title.length() == 0 || artist.length() > 60 || title.length() > 60) {
            return false;
        }
        if (artist.equalsIgnoreCase(title) || artist.matches(".*\\d{6,}.*") || title.matches(".*\\d{6,}.*")) {
            return false;
        }
        return !looksGarbage(artist) && !looksGarbage(title);
    }

    /**
     * ViewPager2 会预取/重绑页面，buildPage 会被多次调用；listLocal/listFav 字段可能指向
     * 已经 detach 的旧页面（日志表现为 attached=false/shown=false，top 永远是旧值）。
     * 这里每次从当前 ViewPager2 的 RecyclerView 子页面动态找当前/相邻标签页的 ListView 和空视图。
     */
    private View findPageForTab(boolean fav) {
        return findPageForIndex(fav ? 1 : 0);
    }

    /** 虚拟页取模 TAB_COUNT 后，找到指定标签当前/相邻的页面根。 */
    private View findPageForIndex(int tab) {
        if (pager == null) {
            return null;
        }
        View rv = pager.getChildAt(0);
        if (!(rv instanceof RecyclerView)) {
            return null;
        }
        RecyclerView recycler = (RecyclerView) rv;
        int current = pager.getCurrentItem();
        View fallback = null;
        for (int i = 0; i < recycler.getChildCount(); i++) {
            View child = recycler.getChildAt(i);
            int pos = recycler.getChildAdapterPosition(child);
            if (pos == RecyclerView.NO_POSITION) {
                continue;
            }
            if (((pos % TAB_COUNT) + TAB_COUNT) % TAB_COUNT != tab) {
                continue;
            }
            if (pos == current) {
                return child;
            }
            if (fallback == null) {
                fallback = child;
            }
        }
        return fallback;
    }

    private ListView findListView(View root) {
        if (root == null) {
            return null;
        }
        if (root instanceof ListView) {
            return (ListView) root;
        }
        if (root instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                ListView found = findListView(group.getChildAt(i));
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    /** 动态解析指定标签页的 ListView，并顺手把字段校正到真正挂载的页面。 */
    private ListView pageListForTab(boolean fav) {
        View page = findPageForTab(fav);
        ListView list = page == null ? null : findListView(page);
        if (list != null) {
            if (fav) {
                listFav = list;
            } else {
                listLocal = list;
            }
            return list;
        }
        ListView field = fav ? listFav : listLocal;
        if (field != null && field.isAttachedToWindow()) {
            return field;
        }
        return null;
    }

    private TextView pageEmptyForTab(boolean fav) {
        View page = findPageForTab(fav);
        View empty = page == null ? null : page.findViewWithTag(TAG_EMPTY);
        if (empty instanceof TextView) {
            if (fav) {
                emptyFav = (TextView) empty;
            } else {
                emptyLocal = (TextView) empty;
            }
            return (TextView) empty;
        }
        return fav ? emptyFav : emptyLocal;
    }

    /** 所有依赖 listLocal/listFav/emptyLocal/emptyFav 的操作前先调用它。 */
    private void syncPageRefs() {
        if (pager == null) {
            return;
        }
        pageListForTab(false);
        pageListForTab(true);
        pageEmptyForTab(false);
        pageEmptyForTab(true);
    }

    private View buildPage(int index) {
        final List<Song> data = index == 0 ? shownLocal : shownFav;
        final SongAdapter adapter = index == 0 ? adapterLocal : adapterFav;
        final boolean favPage = index == 1;
        final ListView list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setCacheColorHint(ThemeKit.bg(this));
        list.setVerticalScrollBarEnabled(false);
        list.setHorizontalScrollBarEnabled(false);
        list.setScrollbarFadingEnabled(false);
        // 按下时才显示淡灰，松开后透明。纯 ColorDrawable 不看状态：ListView 点击后 selector
        // 矩形仍会保留，切歌/返回后（浅色模式最明显）会残留一条灰色背景。
        android.graphics.drawable.StateListDrawable rowSelector =
                new android.graphics.drawable.StateListDrawable();
        rowSelector.addState(new int[]{android.R.attr.state_pressed}, new ColorDrawable(0x14000000));
        rowSelector.addState(new int[]{android.R.attr.state_focused}, new ColorDrawable(0x14000000));
        rowSelector.addState(new int[]{}, new ColorDrawable(0x00000000));
        list.setSelector(rowSelector);
        list.setPadding(0, dp(2), 0, dp(104));
        list.setClipToPadding(false);
        // 列表不要抢输入焦点：搜索时用户一直在打字，滚动/重绑列表不能把光标从搜索框顶掉
        list.setFocusable(false);
        list.setFocusableInTouchMode(false);
        list.setAdapter(adapter);
        list.setSelection(favPage ? scrollFav : scrollLocal);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < data.size()) {
                final Song picked = data.get(position);
                final boolean fromSearch = currentQuery().length() > 0;
                if (fromSearch) {
                    // 搜索态：列表里是单独的匹配结果；点歌后清空搜索，回到完整列表并定位到这首歌
                    pendingLocateId = picked.id;
                    homeLocateId = picked.id;
                    shownLimit = Math.max(150, all.size());
                    Diag.log(this, "searchLocate click id=" + picked.id + " name=" + picked.name
                            + " tab=" + (favPage ? "fav" : "local"));
                    searchBox.setText("");
                }
                String nowPlayingId = PlayerService.currentSongId();
                Song nowPlaying = songById(nowPlayingId);
                if (nowPlaying == null) {
                    nowPlaying = pendingSong;
                }
                // 正在播放的歌可能因为同名合并被另一个代表行替代；同一显示组也视为当前歌，不重播
                boolean sameAsCurrent = nowPlaying != null && sameVisibleGroup(picked, nowPlaying)
                        && (PlayerService.playing() || PlayerService.hasPrepared());
                if (sameAsCurrent) {
                    // 点的是正在播放/暂停的那首：保持进度继续，不从头重播
                    Diag.log(this, "click current song keep playing " + picked.name
                            + " playingId=" + nowPlayingId);
                    bindBar(picked);
                    applyPlaying(PlayerService.playing());
                } else {
                    playSong(picked);
                }
                if (fromSearch) {
                    locateHomeSong(picked.id);
                }
                if (!fromSearch) {
                    // 从列表点歌进播放页，返回后同样定位到当前播放歌曲。
                    // 以前只有点底部播放条才置 locateCurrentOnReturn，点行进播放页返回不定位。
                    locateCurrentOnReturn = true;
                }
                openPlayer();
            }
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position >= 0 && position < data.size()) {
                showDeleteDialog(data.get(position));
                return true;
            }
            return false;
        });

        TextView empty = new TextView(this);
        empty.setTag(TAG_EMPTY);
        empty.setText(currentQuery().length() > 0
                ? "没有找到匹配的歌曲。可输入汉字、拼音全拼、首字母或拼音+汉字混合（如 tianhou / th / tian后）。"
                : (favPage ? "还没有收藏。点歌曲行里右侧的红心，收藏后出现在这里。" : "曲库为空。登录后点「扫描」。"));
        empty.setTextColor(ThemeKit.sub(this));
        empty.setTextSize(14);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(36), dp(24), dp(24));
        list.setEmptyView(empty);

        final ScrollRail rail = new ScrollRail(this, list, data);
        android.widget.FrameLayout page = new android.widget.FrameLayout(this);
        page.addView(list, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        page.addView(empty, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        android.widget.FrameLayout.LayoutParams railLp = new android.widget.FrameLayout.LayoutParams(
                dp(10), android.widget.FrameLayout.LayoutParams.MATCH_PARENT);
        railLp.gravity = Gravity.END;
        page.addView(rail, railLp);

        list.setOnScrollListener(new android.widget.AbsListView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(android.widget.AbsListView view, int state) {
                userScrolling = state != android.widget.AbsListView.OnScrollListener.SCROLL_STATE_IDLE;
            }

            @Override
            public void onScroll(android.widget.AbsListView view, int first, int visible, int total) {
                rail.show();
                if (userScrolling) {
                    if (favPage) {
                        scrollFav = first;
                    } else {
                        scrollLocal = first;
                    }
                }
                int matched = favPage ? totalFav : totalLocal;
                if (total > 0 && first + visible >= total - 4 && data.size() < matched) {
                    shownLimit += 150;
                    applyFilter();
                }
            }
        });

        if (favPage) {
            listFav = list;
            emptyFav = empty;
            railFav = rail;
        } else {
            listLocal = list;
            emptyLocal = empty;
            railLocal = rail;
        }
        return page;
    }

    // ------------------------------------------------------------------
    // 第二版：第三「在线」标签（搜索、上传、连接状态）
    // ------------------------------------------------------------------

    private String currentQueryRaw() {
        if (searchBox == null || searchBox.getText() == null) return "";
        return searchBox.getText().toString().trim();
    }

    private void hideSearchKeyboard() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && searchBox != null) {
                imm.hideSoftInputFromWindow(searchBox.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private void updateSearchHintForTab() {
        if (searchBox == null) return;
        searchBox.setHint(tabIndex == 2 ? "在线搜索：歌名 / 歌手（回车搜索）"
                : (tabIndex == 3 ? "搜索本地音乐（下载 / 本机导入）" : "搜索"));
    }

    private String onlineTopText() {
        if (!OnlineSearch.enabled(this)) {
            return "在线搜索未开启 · 到 设置 → 在线搜索 打开";
        }
        ArrayList<OnlineSearch.Source> sources = OnlineSearch.loadSources(this);
        int enabled = 0;
        StringBuilder names = new StringBuilder();
        for (OnlineSearch.Source s : sources) {
            if (!s.enabled) continue;
            enabled++;
            if (names.length() < 54) {
                if (names.length() > 0) names.append("、");
                names.append(s.title());
            }
        }
        if (enabled == 0) {
            return "还没有启用的在线连接 · 到 设置 → 在线搜索 → 管理连接 添加";
        }
        String q = currentQueryRaw();
        if (onlineSearching) {
            return "正在搜索「" + onlineQuery + "」…";
        }
        if (onlineHasResult && q.equalsIgnoreCase(onlineQuery)) {
            return "「" + onlineQuery + "」找到 " + onlineTracks.size() + " 条"
                    + (onlineErrors.length() > 0 ? " · 部分源失败" : "");
        }
        if (q.length() > 0) {
            return "按键盘的搜索/回车键搜索「" + q + "」";
        }
        String n = names.toString();
        if (enabled > 3 || n.length() >= 54) n = n + "…";
        return "已启用 " + enabled + " 个连接：" + n;
    }

    private String onlineEmptyText() {
        if (!OnlineSearch.enabled(this)) {
            return "在线搜索未开启。\n到 设置 → 在线搜索 打开后，输入歌名或歌手开始。";
        }
        ArrayList<OnlineSearch.Source> sources = OnlineSearch.loadSources(this);
        int enabled = 0;
        for (OnlineSearch.Source s : sources) if (s.enabled) enabled++;
        if (enabled == 0) {
            return "还没有启用的在线连接。\n到 设置 → 在线搜索 → 管理连接 添加地址。";
        }
        if (onlineSearching) {
            return "正在搜索「" + onlineQuery + "」…";
        }
        if (onlineHasResult && onlineTracks.isEmpty()) {
            return "没有找到结果。" + (onlineErrors.length() > 0 ? "\n" + onlineErrors : "");
        }
        String q = currentQueryRaw();
        if (q.length() > 0) {
            return "按键盘的搜索/回车键搜索「" + q + "」。";
        }
        return "在顶部输入歌名或歌手，按键盘的搜索/回车键。\n在线结果可直接点「上传」保存到 /云盘音乐，并加入本地曲库。";
    }

    private void refreshOnlineLabels() {
        if (pager == null) return;
        View page = findPageForIndex(2);
        if (page == null) return;
        View top = page.findViewWithTag(TAG_ONLINE_STATUS);
        if (top instanceof TextView) {
            ((TextView) top).setText(onlineTopText());
        }
        View empty = page.findViewWithTag(TAG_ONLINE_EMPTY);
        if (empty instanceof TextView) {
            ((TextView) empty).setText(onlineEmptyText());
        }
    }

    private void refreshOnlineViews() {
        refreshOnlineLabels();
        if (onlineAdapter != null) {
            onlineAdapter.notifyDataSetChanged();
        }
    }

    /** OnlineThumbLoader 在主线程回调：某张封面到了，重绘在线列表。 */
    public void onOnlineCoverReady() {
        if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
    }

    /** OnlinePreview 状态变化（加载/播放/停止/失败）时重绘在线列表按钮。 */
    public void onOnlinePreviewChanged() {
        if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------
    // 第二版升级弹窗：首次打开时建议整理云盘（不强制，可在设置关闭提醒）
    // ------------------------------------------------------------------

    private void maybeShowOrganizePrompt() {
        if (isFinishing() || isDestroyed() || scanning) return;
        android.content.SharedPreferences ui = getSharedPreferences("ui", MODE_PRIVATE);
        if (!ui.getBoolean("organizePrompt", true)) return;
        if (ui.getInt("organizePromptShown", 0) == BuildConfig.VERSION_CODE) return;
        if (!"-11".equals(CloudDrive.scanRootId(this))) return;
        if (all.isEmpty()) return;
        ui.edit().putInt("organizePromptShown", BuildConfig.VERSION_CODE).apply();
        long total = 0L;
        for (Song s : all) if (s != null) total += s.size;
        final String msg = "第二版新增了「在线搜索」：搜到的歌可以直接上传到云盘的 /云盘音乐 文件夹。\n\n"
                + "整理的好处：\n"
                + "• 把当前曲库 " + all.size() + " 首（约 " + OnlineSearch.prettyBytes(total) + "）同盘移到 /云盘音乐；\n"
                + "• 以后只扫描这个文件夹，更快、目录更干净；在线搜到的歌也统一进这里；\n"
                + "• 收藏/歌词/播放记录按文件 id 保留；同名同大小直接替换旧同名文件（不再堆 (2)、(3) 后缀），同名不同大小才保留两版并自动加 (2)…；\n"
                + "• 只是移动，不删除其他文件，旧目录保留；根目录的共享收藏名单不动。\n\n"
                + "需要知道：\n"
                + "• 会改变云盘里的文件位置；\n"
                + "• 分批进行，云盘异步任务有时会延迟，失败可在 设置 → 云盘整理 里继续；\n"
                + "• 只有全部核对通过才切换扫描范围，中途失败不影响曲库。\n\n"
                + "以后可在「设置 → 云盘整理」操作，或关掉「打开 App 时提醒整理云盘」。";
        ThemeKit.dialog(this)
                .setTitle("要整理云盘歌曲吗？（建议）")
                .setMessage(msg)
                .setPositiveButton("去整理…", (d, w) -> {
                    Intent i = new Intent(MainActivity.this, SettingsActivity.class);
                    i.putExtra("autoOrganize", true);
                    startActivity(i);
                    overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
                })
                .setNegativeButton("暂不整理", null)
                .show();
    }

    private android.widget.BaseAdapter createOnlineAdapter() {
        return new android.widget.BaseAdapter() {
            @Override
            public int getCount() {
                return onlineTracks.size();
            }

            @Override
            public Object getItem(int position) {
                return onlineTracks.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                if (position < 0 || position >= onlineTracks.size()) {
                    return new TextView(MainActivity.this);
                }
                return buildOnlineRow(onlineTracks.get(position));
            }
        };
    }

    private View buildOnlinePage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(4), dp(2), dp(4), dp(4));
        TextView info = new TextView(this);
        info.setTag(TAG_ONLINE_STATUS);
        info.setText(onlineTopText());
        info.setTextColor(ThemeKit.sub(this));
        info.setTextSize(12);
        info.setLineSpacing(dp(2), 1f);
        info.setPadding(dp(2), dp(4), dp(2), dp(4));
        head.addView(info, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        page.addView(head, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(0x00000000));
        list.setDividerHeight(dp(8));
        list.setCacheColorHint(ThemeKit.bg(this));
        list.setVerticalScrollBarEnabled(false);
        list.setHorizontalScrollBarEnabled(false);
        list.setScrollbarFadingEnabled(false);
        list.setPadding(0, dp(2), 0, dp(104));
        list.setClipToPadding(false);
        list.setFocusable(false);
        list.setFocusableInTouchMode(false);
        list.setAdapter(onlineAdapter);

        TextView empty = new TextView(this);
        empty.setTag(TAG_ONLINE_EMPTY);
        empty.setText(onlineEmptyText());
        empty.setTextColor(ThemeKit.sub(this));
        empty.setTextSize(14);
        empty.setLineSpacing(dp(4), 1f);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(30), dp(24), dp(24));
        list.setEmptyView(empty);

        wrap.addView(list, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        wrap.addView(empty, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        page.addView(wrap, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private View buildOnlineRow(final OnlineSearch.Track t) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Glass.row(this));
        row.setPadding(dp(14), dp(10), dp(14), dp(10));
        row.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                android.widget.AbsListView.LayoutParams.MATCH_PARENT,
                android.widget.AbsListView.LayoutParams.WRAP_CONTENT));

        // 封面：先用内存缩略图；没有就懒加载（flac 的 pic_url / GD 的 types=pic）。
        android.widget.FrameLayout coverBox = new android.widget.FrameLayout(this);
        coverBox.setBackground(Glass.pill(this, false));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverBox.addView(cover, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        TextView note = new TextView(this);
        note.setText("♪");
        note.setTextSize(22);
        note.setTextColor(ThemeKit.accent(this));
        android.widget.FrameLayout.LayoutParams nlp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT);
        nlp.gravity = Gravity.CENTER;
        coverBox.addView(note, nlp);
        Bitmap bmp = OnlineThumbLoader.peek(t);
        if (bmp != null) {
            cover.setImageBitmap(bmp);
            note.setVisibility(View.GONE);
        } else {
            OnlineThumbLoader.request(this, t);
        }
        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(dp(56), dp(56));
        coverLp.rightMargin = dp(10);
        row.addView(coverBox, coverLp);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        row.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout titleLine = new LinearLayout(this);
        titleLine.setOrientation(LinearLayout.HORIZONTAL);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(t.displayName());
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(ThemeKit.text(this));
        titleLine.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView quality = new TextView(this);
        quality.setText(t.qualitySummary());
        quality.setTextSize(11);
        quality.setTextColor(ThemeKit.accent(this));
        quality.setPadding(dp(6), 0, 0, 0);
        titleLine.addView(quality, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        right.addView(titleLine);

        StringBuilder meta = new StringBuilder(t.artistText());
        if (t.album != null && t.album.length() > 0) {
            meta.append(" · 《").append(t.album).append("》");
        }
        String dur = t.durationText();
        if (dur.length() > 0) {
            meta.append(" · ").append(dur);
        }
        TextView metaView = new TextView(this);
        metaView.setText(meta.toString());
        metaView.setTextSize(12);
        metaView.setTextColor(ThemeKit.sub(this));
        metaView.setPadding(0, dp(3), 0, 0);
        right.addView(metaView);

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        bottom.setPadding(0, dp(4), 0, 0);
        TextView source = new TextView(this);
        String sd = t.sourceDetail == null ? "" : t.sourceDetail;
        source.setText(t.sourceLabel + (sd.length() > 0 ? " · " + sd : ""));
        source.setTextSize(11);
        source.setTextColor(ThemeKit.dim(this));
        bottom.addView(source, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // 试听走主播放器 + PlayerActivity：和正常播放一样有进度条、歌词页、后台/锁屏控制，不写曲库。
        final String previewSongId = onlineTrackSongId(t);
        final boolean previewCurrent = previewSongId.equals(PlayerService.currentSongId())
                && (PlayerService.playing() || PlayerService.hasPrepared() || PlayerService.isPreparing());
        final Button preview = new Button(this);
        preview.setAllCaps(false);
        preview.setTextSize(12);
        preview.setPadding(dp(4), 0, dp(4), 0);
        preview.setMinWidth(0);
        preview.setMinimumWidth(0);
        preview.setTextColor(ThemeKit.text(this));
        preview.setBackground(Glass.pill(this, false));
        if (previewCurrent) {
            preview.setText(PlayerService.isPreparing() ? "加载中"
                    : (PlayerService.playing() ? "播放中" : "已暂停"));
            preview.setOnClickListener(v -> openPlayer());
        } else {
            preview.setText("试听");
            preview.setOnClickListener(v -> requestOnlinePlayback(t));
        }
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(dp(66), dp(34));
        plp.leftMargin = dp(6);
        bottom.addView(preview, plp);

        final Button upload = new Button(this);
        boolean active = OnlineUploader.isActive(t.key);
        boolean done = onlineRowOk.contains(t.key);
        Integer pct = onlineRowPct.get(t.key);
        upload.setAllCaps(false);
        upload.setTextSize(12);
        upload.setPadding(dp(8), 0, dp(8), 0);
        upload.setMinWidth(0);
        upload.setMinimumWidth(0);
        if (done) {
            upload.setText("已上传");
            upload.setTextColor(ThemeKit.sub(this));
            upload.setBackground(Glass.pill(this, false));
            upload.setEnabled(false);
        } else if (active) {
            upload.setText((pct == null ? 0 : pct) + "%");
            upload.setTextColor(ThemeKit.onAccent(this));
            upload.setBackground(Glass.pill(this, true));
            upload.setEnabled(false);
        } else {
            upload.setText(onlineRowState.containsKey(t.key) ? "重试" : "上传");
            upload.setTextColor(ThemeKit.onAccent(this));
            upload.setBackground(Glass.pill(this, true));
            upload.setOnClickListener(v -> checkOnlineUploadSameTitle(t));
        }
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(dp(70), dp(34));
        ulp.leftMargin = dp(6);
        bottom.addView(upload, ulp);
        right.addView(bottom);

        if (previewCurrent) {
            TextView pt = new TextView(this);
            pt.setText("在线试听中 · 进入播放页看歌词 / 进度");
            pt.setTextSize(11);
            pt.setTextColor(ThemeKit.sub(this));
            pt.setPadding(0, dp(3), 0, 0);
            right.addView(pt);
        }

        String state = onlineRowState.get(t.key);
        if (state != null && state.length() > 0) {
            TextView st = new TextView(this);
            String s = state;
            if (active && pct != null) {
                s = s + "  " + pct + "%";
            }
            st.setText(s);
            st.setTextSize(11);
            st.setTextColor(ThemeKit.sub(this));
            st.setPadding(0, dp(3), 0, 0);
            right.addView(st);
        }
        return row;
    }

    // ------------------------------------------------------------------
    // 第四「本地音乐」标签：云盘已下载 + 本机导入（设备级）
    // ------------------------------------------------------------------

    private android.widget.BaseAdapter createDeviceAdapter() {
        return new android.widget.BaseAdapter() {
            @Override
            public int getCount() {
                return deviceSongs.size();
            }

            @Override
            public Object getItem(int position) {
                return deviceSongs.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                if (position < 0 || position >= deviceSongs.size()) {
                    return new TextView(MainActivity.this);
                }
                return buildDeviceRow(deviceSongs.get(position));
            }
        };
    }

    private void reloadDeviceSongs() {
        ArrayList<Song> list = new ArrayList<Song>();
        try {
            list.addAll(DeviceStore.downloads(this));
        } catch (Throwable ignored) {
        }
        try {
            list.addAll(DeviceStore.localSongs(this));
        } catch (Throwable ignored) {
        }
        deviceTotalCount = list.size();
        String q = currentQuery();
        if (q.length() > 0) {
            ArrayList<Song> filtered = new ArrayList<Song>();
            for (Song s : list) {
                if (s == null) continue;
                String hay = (s.name == null ? "" : s.name) + " " + displayName(s) + " " + artistOf(s);
                if (PinyinSearch.matches(hay, q)) filtered.add(s);
            }
            list = filtered;
        }
        deviceSongs.clear();
        deviceSongs.addAll(list);
        if (tabIndex == 3) {
            shown = deviceSongs;
        }
    }

    private String deviceEmptyText() {
        if (currentQuery().length() > 0) {
            return "没有匹配的本地音乐。\n搜索框里还有筛选词「" + currentQueryRaw() + "」，清空后显示全部 "
                    + deviceTotalCount + " 首本地音乐（下载 / 本机导入）。";
        }
        return "还没有本地音乐。\n在云盘歌曲点「下载」后会出现在这里；也可以点上方「导入音频」把手机里的歌复制进来。\n\n下载与导入都是设备级数据：退出登录或切换账号仍保留。";
    }

    private void refreshDeviceLabels() {
        if (pager == null) return;
        View page = findPageForIndex(3);
        if (page == null) return;
        View empty = page.findViewWithTag(TAG_DEVICE_EMPTY);
        if (empty instanceof TextView) ((TextView) empty).setText(deviceEmptyText());
    }

    private void refreshDeviceViews() {
        reloadDeviceSongs();
        capturePlaybackBaseQueue();
        refreshDeviceLabels();
        if (deviceAdapter != null) deviceAdapter.notifyDataSetChanged();
        if (tabIndex == 3) updateLibraryStatus();
    }

    private View buildDevicePage() {
        reloadDeviceSongs();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(4), dp(4), dp(4), dp(6));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        Button importBtn = new Button(this);
        importBtn.setText("导入音频");
        importBtn.setAllCaps(false);
        importBtn.setTextSize(12);
        importBtn.setTextColor(ThemeKit.onAccent(this));
        importBtn.setBackground(Glass.pill(this, true));
        importBtn.setPadding(dp(8), 0, dp(8), 0);
        importBtn.setMinWidth(0);
        importBtn.setMinimumWidth(0);
        importBtn.setOnClickListener(v -> startLocalImport());
        btnRow.addView(importBtn, new LinearLayout.LayoutParams(0, dp(34), 1f));

        Button scanBtn = new Button(this);
        scanBtn.setText("扫描本地音乐");
        scanBtn.setAllCaps(false);
        scanBtn.setTextSize(12);
        scanBtn.setTextColor(ThemeKit.text(this));
        scanBtn.setBackground(Glass.pill(this, false));
        scanBtn.setPadding(dp(4), 0, dp(4), 0);
        scanBtn.setMinWidth(0);
        scanBtn.setMinimumWidth(0);
        scanBtn.setOnClickListener(v -> scanLocalDownloadsAndRefresh());
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(34), 1.35f);
        slp.leftMargin = dp(5);
        btnRow.addView(scanBtn, slp);

        Button manage = new Button(this);
        manage.setText("已下载");
        manage.setAllCaps(false);
        manage.setTextSize(12);
        manage.setTextColor(ThemeKit.text(this));
        manage.setBackground(Glass.pill(this, false));
        manage.setPadding(dp(6), 0, dp(6), 0);
        manage.setMinWidth(0);
        manage.setMinimumWidth(0);
        manage.setOnClickListener(v -> {
            startActivity(new Intent(MainActivity.this, DownloadedSongsActivity.class));
            overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left);
        });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(0, dp(34), 0.85f);
        mlp.leftMargin = dp(5);
        btnRow.addView(manage, mlp);
        head.addView(btnRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        page.addView(head, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
        ListView list = new ListView(this);
        list.setDivider(new ColorDrawable(0x00000000));
        list.setDividerHeight(dp(8));
        list.setCacheColorHint(ThemeKit.bg(this));
        list.setVerticalScrollBarEnabled(false);
        list.setHorizontalScrollBarEnabled(false);
        list.setScrollbarFadingEnabled(false);
        list.setPadding(0, dp(2), 0, dp(104));
        list.setClipToPadding(false);
        list.setFocusable(false);
        list.setFocusableInTouchMode(false);
        list.setAdapter(deviceAdapter);

        TextView empty = new TextView(this);
        empty.setTag(TAG_DEVICE_EMPTY);
        empty.setText(deviceEmptyText());
        empty.setTextColor(ThemeKit.sub(this));
        empty.setTextSize(14);
        empty.setLineSpacing(dp(4), 1f);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(30), dp(24), dp(24));
        list.setEmptyView(empty);

        wrap.addView(list, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        wrap.addView(empty, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        page.addView(wrap, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private View buildDeviceRow(final Song song) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(Glass.row(this));
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        row.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                android.widget.AbsListView.LayoutParams.MATCH_PARENT,
                android.widget.AbsListView.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(v -> {
            Haptics.tap(this);
            shown = deviceSongs;
            playSong(song, false);
            openPlayer();
        });

        android.widget.FrameLayout coverBox = new android.widget.FrameLayout(this);
        coverBox.setBackground(Glass.pill(this, false));
        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        coverBox.addView(cover, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        TextView note = new TextView(this);
        note.setText("♪");
        note.setTextSize(20);
        note.setTextColor(ThemeKit.accent(this));
        android.widget.FrameLayout.LayoutParams nlp = new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT);
        nlp.gravity = Gravity.CENTER;
        coverBox.addView(note, nlp);
        Object artTag = cover.getTag();
        if (song.id == null || !song.id.equals(artTag)) {
            cover.setImageDrawable(null);
            cover.setTag(song.id);
        }
        CoverCache.load(this, song, new CoverCache.Callback() {
            @Override
            public void onCover(final String id, final Bitmap bitmap) {
                cover.post(new Runnable() {
                    @Override
                    public void run() {
                        if (id != null && id.equals(cover.getTag())) {
                            cover.setImageBitmap(bitmap);
                            note.setVisibility(View.GONE);
                        }
                    }
                });
            }
        });
        LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        coverLp.rightMargin = dp(10);
        row.addView(coverBox, coverLp);

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        row.addView(right, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView title = new TextView(this);
        title.setText(displayName(song));
        title.setTextSize(15);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(ThemeKit.text(this));
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        right.addView(title);
        boolean hasLyric = song.id != null && DeviceStore.hasLyric(this, song.id);
        String kind = DeviceStore.isLocalId(song) ? "本机导入" : "云盘下载";
        TextView sub = new TextView(this);
        sub.setText(artistOf(song) + " · " + SongAdapter.formatSize(song.size) + " · " + kind
                + " · " + (hasLyric ? "有歌词" : "未配歌词"));
        sub.setTextSize(11);
        sub.setTextColor(ThemeKit.sub(this));
        sub.setSingleLine(true);
        sub.setEllipsize(TextUtils.TruncateAt.END);
        sub.setPadding(0, dp(3), 0, 0);
        right.addView(sub);

        Button lyricBtn = new Button(this);
        lyricBtn.setText("歌词");
        lyricBtn.setAllCaps(false);
        lyricBtn.setTextSize(12);
        lyricBtn.setPadding(dp(4), 0, dp(4), 0);
        lyricBtn.setMinWidth(0);
        lyricBtn.setMinimumWidth(0);
        lyricBtn.setTextColor(ThemeKit.text(this));
        lyricBtn.setBackground(Glass.pill(this, false));
        lyricBtn.setOnClickListener(v -> {
            if (pendingSong == null || song.id == null || !song.id.equals(pendingSong.id)) {
                shown = deviceSongs;
                playSong(song, false);
            }
            startActivity(new Intent(MainActivity.this, LyricSearchActivity.class));
        });
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(58), dp(32));
        llp.leftMargin = dp(6);
        row.addView(lyricBtn, llp);
        return row;
    }

    /**
     * 本地音乐页「扫描本地音乐」：只扫 files/download 里已手动下载的音乐（自动滚动缓存 files/audio 不算），
     * 不请求云盘；发现没进 downloads.json 的已下载文件就补入设备级索引。
     */
    private void scanLocalDownloadsAndRefresh() {
        if (localCacheScanning) {
            Toast.makeText(this, "正在扫描已下载的音乐…", Toast.LENGTH_SHORT).show();
            return;
        }
        // 10.2.12：原来“扫描本地音乐”只检查 App 私有下载目录，手机公共目录里的歌永远扫不到。
        // Android 13+ 使用 READ_MEDIA_AUDIO 读取系统媒体库；旧系统使用 READ_EXTERNAL_STORAGE。
        final String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{perm}, REQ_SCAN_LOCAL_MEDIA);
            return;
        }
        localCacheScanning = true;
        Toast.makeText(this, "正在扫描已下载和手机里的音乐…", Toast.LENGTH_SHORT).show();
        final boolean hadSearchFilter = currentQuery().length() > 0;
        new Thread(() -> {
            final int[] found = scanLocalDownloads();
            final int phoneAdded = scanPhoneAudio();
            runOnUiThread(() -> {
                localCacheScanning = false;
                // 9.19.16：扫描按钮的预期是“看到本机已有的歌”。若搜索框还留着上个标签的词（例如在线页搜的歌手），
                // 本地列表会被过滤成 0 首，看起来像“找到了却没加进去”。扫描有结果时主动清掉旧筛选词。
                boolean clearedFilter = false;
                if (hadSearchFilter && (found[0] > 0 || phoneAdded > 0) && tabIndex == 3 && searchBox != null
                        && searchBox.getText() != null && searchBox.getText().length() > 0) {
                    hideSearchKeyboard();
                    searchBox.setText("");
                    clearedFilter = true;
                }
                refreshDeviceViews();
                String done = "扫描完成：已下载 " + found[0] + " 首"
                        + (found[1] > 0 ? "（新增 " + found[1] + " 首）" : "")
                        + "；手机媒体库新增 " + phoneAdded + " 首"
                        + (clearedFilter ? "，已清空旧搜索筛选" : "");
                Toast.makeText(MainActivity.this, done, Toast.LENGTH_LONG).show();
                Diag.log(MainActivity.this, "local download scan found=" + found[0] + " added=" + found[1]
                        + " phoneAdded=" + phoneAdded
                        + " hadFilter=" + hadSearchFilter + " cleared=" + clearedFilter
                        + " shown=" + deviceSongs.size() + " total=" + deviceTotalCount);
            });
        }, "local-download-scan").start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_SCAN_LOCAL_MEDIA) {
            if (grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                scanLocalDownloadsAndRefresh();
            } else {
                Toast.makeText(this, "需要“音乐和音频”权限才能扫描手机里的歌；可只授权音频，不授权照片/视频",
                        Toast.LENGTH_LONG).show();
            }
        }
    }

    /** 读取系统媒体库里的普通音频并复制到应用私有本地库（与“导入音频”相同，卸载会清除）。 */
    private int scanPhoneAudio() {
        final String perm = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO : Manifest.permission.READ_EXTERNAL_STORAGE;
        if (checkSelfPermission(perm) != PackageManager.PERMISSION_GRANTED) return 0;
        int added = 0;
        long addedBytes = 0L;
        final long maxTotalBytes = 4L * 1024L * 1024L * 1024L;
        final long reserveBytes = 256L * 1024L * 1024L;
        android.database.Cursor cur = null;
        try {
            String[] cols = {
                    android.provider.MediaStore.Audio.Media._ID,
                    android.provider.MediaStore.Audio.Media.DISPLAY_NAME,
                    android.provider.MediaStore.Audio.Media.SIZE,
                    android.provider.MediaStore.Audio.Media.DURATION
            };
            cur = getContentResolver().query(
                    android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols,
                    android.provider.MediaStore.Audio.Media.SIZE + ">0 AND ("
                            + android.provider.MediaStore.Audio.Media.IS_MUSIC + "!=0 OR "
                            + android.provider.MediaStore.Audio.Media.DURATION + ">=60000)",
                    null, android.provider.MediaStore.Audio.Media.DISPLAY_NAME + " ASC");
            if (cur == null) return 0;
            while (cur.moveToNext()) {
                long mid = cur.getLong(0);
                String display = cur.getString(1);
                long size = cur.getLong(2);
                if (display == null || display.trim().length() == 0 || size <= 0) continue;
                if (size > 1024L * 1024L * 1024L) continue;
                String lower = display.toLowerCase(java.util.Locale.ROOT);
                if (!(lower.endsWith(".mp3") || lower.endsWith(".flac") || lower.endsWith(".m4a")
                        || lower.endsWith(".aac") || lower.endsWith(".wav") || lower.endsWith(".ogg")
                        || lower.endsWith(".opus") || lower.endsWith(".ape") || lower.endsWith(".wma"))) continue;
                String sid = "local:ms_" + mid;
                Song probe = new Song(sid, display, size);
                File existing = DeviceStore.localAudioFile(this, probe);
                if (existing != null && existing.exists() && existing.length() > 0) continue;
                if (addedBytes + size > maxTotalBytes) {
                    Diag.log(this, "phone audio scan budget reached added=" + added + " bytes=" + addedBytes);
                    break;
                }
                if (getFilesDir().getUsableSpace() < size + reserveBytes) {
                    Diag.log(this, "phone audio scan stop low storage need=" + size);
                    break;
                }
                android.net.Uri uri = android.content.ContentUris.withAppendedId(
                        android.provider.MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mid);
                try {
                    Song s = importOneLocal(uri, sid, display);
                    if (s != null) { added++; addedBytes += s.size; }
                } catch (Throwable t) {
                    Diag.log(this, "phone audio import fail name=" + display + " err=" + OnlineSearch.shortMessage(t));
                }
            }
        } catch (Throwable t) {
            Diag.log(this, "phone audio scan fail " + OnlineSearch.shortMessage(t));
        } finally {
            if (cur != null) try { cur.close(); } catch (Throwable ignored) {}
        }
        return added;
    }

    private int[] scanLocalDownloads() {
        HashMap<String, Song> byFileName = new HashMap<>();
        for (Song s : all) {
            if (s == null || s.id == null) continue;
            File f = AudioCache.downloadFile(this, s);
            if (f != null) byFileName.put(f.getName(), s);
        }
        java.util.HashSet<String> knownNames = new java.util.HashSet<>();
        for (Song s : DeviceStore.downloads(this)) {
            File f = AudioCache.downloadFile(this, s);
            if (f != null) knownNames.add(f.getName());
        }
        File[] files = AudioCache.downloadDir(this).listFiles();
        int count = 0, added = 0;
        if (files == null) return new int[]{0, 0};
        java.util.Arrays.sort(files, (a, b) -> String.valueOf(a.getName()).compareTo(String.valueOf(b.getName())));
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            if (!name.endsWith(".audio") || f.length() <= 0) continue;
            count++;
            if (knownNames.contains(name)) continue;
            Song s = byFileName.get(name);
            if (s == null) {
                String id = name.substring(0, name.length() - 6);
                if (id.length() == 0) continue;
                s = new Song(id, "", f.length());
                String title = "", artist = "";
                android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
                try {
                    mmr.setDataSource(f.getAbsolutePath());
                    title = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE);
                    artist = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
                } catch (Throwable ignored) {
                } finally {
                    try { mmr.release(); } catch (Throwable ignored) {}
                }
                title = title == null ? "" : title.trim();
                artist = artist == null ? "" : artist.trim();
                if (title.length() > 0) s.title = title;
                if (artist.length() > 0) s.artist = artist;
                s.name = (artist.length() > 0 ? artist + " - " : "")
                        + (title.length() > 0 ? title : id) + ".flac";
            }
            s.size = f.length();
            DeviceStore.addDownload(this, s);
            knownNames.add(name);
            added++;
        }
        return new int[]{count, added};
    }

    private void startLocalImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("audio/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_IMPORT_LOCAL);
        } catch (Throwable e) {
            Toast.makeText(this, "没有可用的文件选择器：" + OnlineSearch.shortMessage(e), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_IMPORT_LOCAL && resultCode == RESULT_OK && data != null) {
            final ArrayList<android.net.Uri> uris = new ArrayList<android.net.Uri>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    android.net.Uri u = data.getClipData().getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (!uris.isEmpty()) {
                Toast.makeText(this, "正在导入 " + uris.size() + " 首…", Toast.LENGTH_SHORT).show();
                new Thread(() -> {
                    int ok = 0;
                    for (android.net.Uri u : uris) {
                        try {
                            Song s = importOneLocal(u);
                            if (s != null) ok++;
                        } catch (Throwable ignored) {
                        }
                    }
                    final int done = ok;
                    runOnUiThread(() -> {
                        refreshDeviceViews();
                        Toast.makeText(this, done > 0 ? "已导入 " + done + " 首本机音乐" : "导入失败，请重试",
                                Toast.LENGTH_LONG).show();
                    });
                }).start();
            }
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    private Song importOneLocal(android.net.Uri uri) throws Exception {
        return importOneLocal(uri, null, null);
    }

    private Song importOneLocal(android.net.Uri uri, String fixedId, String fixedDisplay) throws Exception {
        String display = fixedDisplay;
        try {
            if (display == null) {
                android.database.Cursor cur = getContentResolver().query(uri, null, null, null, null);
                if (cur != null) {
                    try {
                        if (cur.moveToFirst()) {
                            int idx = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                            if (idx >= 0) display = cur.getString(idx);
                        }
                    } finally {
                        cur.close();
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (display == null || display.trim().length() == 0) {
            display = "本地音乐 " + System.currentTimeMillis();
        }
        String id = fixedId != null ? fixedId
                : ("local:" + System.currentTimeMillis() + "_" + (int) (Math.random() * 100000));
        Song song = new Song(id, display, 0L);
        android.media.MediaMetadataRetriever mmr = new android.media.MediaMetadataRetriever();
        try {
            mmr.setDataSource(this, uri);
            String t = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_TITLE);
            String a = mmr.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_ARTIST);
            if (t != null && t.trim().length() > 0) song.title = t.trim();
            if (a != null && a.trim().length() > 0) song.artist = a.trim();
        } catch (Throwable ignored) {
        } finally {
            try { mmr.release(); } catch (Throwable ignored) {}
        }
        File dst = DeviceStore.localAudioFile(this, song);
        if (dst == null) return null;
        if (!dst.getParentFile().isDirectory() && !dst.getParentFile().mkdirs()) return null;
        File tmp = new File(dst.getParentFile(), dst.getName() + ".import.tmp");
        InputStream in = getContentResolver().openInputStream(uri);
        if (in == null) return null;
        FileOutputStream out = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.getFD().sync();
        } catch (Throwable t) {
            try { out.close(); } catch (Throwable ignored) {}
            try { in.close(); } catch (Throwable ignored) {}
            tmp.delete();
            throw t;
        } finally {
            try { out.close(); } catch (Throwable ignored) {}
            try { in.close(); } catch (Throwable ignored) {}
        }
        if (tmp.length() <= 0 || !tmp.renameTo(dst)) {
            tmp.delete();
            return null;
        }
        song.size = dst.length();
        DeviceStore.addLocalSong(this, song);
        DeviceLyrics.prefetchAsync(this, song);
        Diag.log(this, "local import ok id=" + id + " size=" + song.size);
        return song;
    }

    private String onlineTrackSongId(OnlineSearch.Track t) {
        return "local:online:" + (t == null || t.key == null ? "" : t.key);
    }

    /** 在线试听使用独立的 local:online: 歌曲，不应清空主页曲库的 shown 导航列表。 */
    private boolean isOnlineSong(Song s) {
        return s != null && s.id != null && s.id.startsWith("local:online:");
    }

    /**
     * 10.2.8：修复在线试听一次后主页上一首/下一首全部失效。
     * 旧代码在试听成功时执行 shown = new ArrayList<>()；PlayerActivity 和后台上/下一首都依赖它，
     * 结果列表被清空后按钮只记日志不切歌。现在保留原标签列表，在线试听按在线结果列表切歌。
     */
    private void restoreShownIfNeeded() {
        if (shown == null || shown.isEmpty()) {
            shown = tabIndex == 1 ? shownFav : (tabIndex == 3 ? deviceSongs : shownLocal);
        }
    }

    private boolean navigateOnline(int step) {
        if (onlineTracks.isEmpty()) return false;
        int idx = -1;
        if (pendingSong != null && pendingSong.id != null) {
            for (int i = 0; i < onlineTracks.size(); i++) {
                if (pendingSong.id.equals(onlineTrackSongId(onlineTracks.get(i)))) {
                    idx = i;
                    break;
                }
            }
        }
        if (onlineTracks.size() <= 1 && idx >= 0) return false;
        int next = idx < 0 ? 0 : ((idx + step) % onlineTracks.size() + onlineTracks.size()) % onlineTracks.size();
        Diag.log(this, "online nav step=" + step + " from=" + idx + " to=" + next);
        requestOnlinePlayback(onlineTracks.get(next));
        return true;
    }

    private Song onlineTrackSong(OnlineSearch.Track t) {
        Song s = new Song(onlineTrackSongId(t), "", 0L);
        String a = t.artist == null ? "" : t.artist.trim();
        String ti = t.name == null ? "" : t.name.trim();
        if (a.length() > 0) s.artist = a;
        if (ti.length() > 0) s.title = ti;
        s.name = (a.length() > 0 ? a + " - " : "") + (ti.length() > 0 ? ti : "在线歌曲") + ".flac";
        return s;
    }

    /**
     * 在线试听改走主播放器 + PlayerActivity：有正常进度条、歌词页、后台/锁屏控制；
     * 不写曲库/不上传。用 local:online: 前缀让歌词存设备层（不污染云盘共享歌词）。
     */
    private void requestOnlinePlayback(final OnlineSearch.Track t) {
        if (t == null) return;
        final Song s = onlineTrackSong(t);
        final int seq = ++onlinePlaySeq;
        OnlinePreview.stop();
        statusView.setText("正在准备试听：" + t.displayName());
        Toast.makeText(this, "正在准备试听…", Toast.LENGTH_SHORT).show();
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    final OnlineSearch.Resolved r = OnlineSearch.resolve(getApplicationContext(), t);
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != onlinePlaySeq || isFinishing()) return;
                            if (r == null || r.url == null || r.url.length() == 0) {
                                statusView.setText("试听失败：没有可用直链");
                                Toast.makeText(MainActivity.this, "试听失败：没有可用直链", Toast.LENGTH_LONG).show();
                                return;
                            }
                            if (r.sizeBytes > 0) s.size = r.sizeBytes;
                            onlinePlayingTrack = t;
                            playToken++;
                            nativePlaybackToken = -1;
                            pausePrefetchForPreview();
                            Song previous = pendingSong;
                            pendingSong = s;
                            LyricLive.clear();
                            LyricLive.offset = 0;
                            LyricLive.ensureFromCache(MainActivity.this, s);
                            bindBar(s);
                            statusView.setText("在线试听：" + t.displayName());
                            PlayerService.startPlay(MainActivity.this, r.url, s.name, s.id);
                            if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
                            Diag.log(MainActivity.this, "online preview -> main player seq=" + seq
                                    + " id=" + s.id);
                            openPlayer();
                        }
                    });
                } catch (final Throwable e) {
                    main.post(new Runnable() {
                        @Override
                        public void run() {
                            if (seq != onlinePlaySeq) return;
                            String msg = OnlineSearch.shortMessage(e);
                            Diag.log(MainActivity.this, "online preview fail " + msg);
                            statusView.setText("试听失败：" + msg);
                            Toast.makeText(MainActivity.this, "试听失败：" + msg, Toast.LENGTH_LONG).show();
                        }
                    });
                }
            }
        }, "online-preview").start();
    }

    private void pausePrefetchForPreview() {
        prefetchBusy = false;
        prefetchQueue.clear();
        prefetchSongId = null;
        mainDlPending = false;
    }

    /** 底栏立刻显示缓存歌词；没缓存时后台抓一份，好了一起刷新（不再必须进播放页）。 */
    private void ensureBackgroundLyric(Song song) {
        if (song == null || song.id == null || song.id.length() == 0) return;
        try {
            boolean device = DeviceStore.isDeviceSong(this, song);
            android.content.SharedPreferences sp = device ? DeviceStore.chosenPrefs(this)
                    : AccountScope.chosenPrefs(this);
            if (sp.contains("i:" + song.id)) return;
            File f = LyricCache.lrcFile(this, song.id);
            if (f.exists() && f.length() > 0) return;
            DeviceLyrics.prefetchAsync(this, song);
        } catch (Throwable ignored) {
        }
    }

    private void runOnlineSearchFromBox() {
        if (searchBox == null) return;
        final String q = searchBox.getText().toString().trim();
        if (q.length() == 0) {
            android.widget.Toast.makeText(this, "请输入歌名或歌手", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        long now = android.os.SystemClock.uptimeMillis();
        if (q.equals(onlineLastTriggerQuery) && now - onlineLastTriggerAt < 900L) {
            return;
        }
        onlineLastTriggerQuery = q;
        onlineLastTriggerAt = now;
        if (!OnlineSearch.enabled(this)) {
            android.widget.Toast.makeText(this, "在线搜索未开启：到 设置 → 在线搜索 打开", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (!OnlineSearch.anySourceEnabled(this)) {
            android.widget.Toast.makeText(this, "还没有启用的在线连接：到 设置 → 在线搜索 → 管理连接 添加", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        if (onlineSearching && q.equals(onlineQuery)) {
            return;
        }
        final int seq = ++onlineSearchSeq;
        onlineSearching = true;
        onlineHasResult = false;
        onlineQuery = q;
        onlineErrors = "";
        onlineTracks.clear();
        if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
        refreshOnlineLabels();
        updateLibraryStatus();
        Diag.log(this, "online search start seq=" + seq + " qlen=" + q.length());
        OnlineSearch.searchAsync(this, q, new OnlineSearch.Callback() {
            @Override
            public void onDone(final OnlineSearch.SearchResult result) {
                main.post(new Runnable() {
                    @Override
                    public void run() {
                        if (seq != onlineSearchSeq) return;
                        onlineSearching = false;
                        onlineHasResult = true;
                        onlineTracks.clear();
                        if (result != null) {
                            onlineTracks.addAll(result.tracks);
                            StringBuilder eb = new StringBuilder();
                            for (String e : result.errors) {
                                if (eb.length() > 0) eb.append("；");
                                eb.append(e);
                            }
                            onlineErrors = eb.toString();
                        }
                        refreshOnlineViews();
                        updateLibraryStatus();
                        Diag.log(MainActivity.this, "online search done n=" + onlineTracks.size()
                                + " errors=" + (onlineErrors.length() > 0 ? "yes" : "no"));
                        if (onlineErrors.length() > 0) {
                            String msg = onlineErrors;
                            if (msg.length() > 220) msg = msg.substring(0, 220) + "…";
                            Diag.log(MainActivity.this, "online search error detail " + msg);
                            // 有结果时只是部分音源超时/失败：状态栏已标注“部分源失败”，不再弹一大串红色错误吓人；
                            // 只有一条都没搜到才 Toast 具体原因。
                            if (onlineTracks.isEmpty()) {
                                android.widget.Toast.makeText(MainActivity.this, "搜索暂未成功（部分音源不可用）：" + msg,
                                        android.widget.Toast.LENGTH_LONG).show();
                            } else {
                                android.widget.Toast.makeText(MainActivity.this,
                                        "已找到 " + onlineTracks.size() + " 条；部分音源暂不可用已忽略",
                                        android.widget.Toast.LENGTH_SHORT).show();
                            }
                        }
                    }
                });
            }
        });
    }

    private void requestOnlineUpload(final OnlineSearch.Track t) {
        if (t == null || onlineRowOk.contains(t.key)) return;
        if (!OnlineSearch.enabled(this)) {
            android.widget.Toast.makeText(this, "在线搜索未开启", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (scanning) {
            android.widget.Toast.makeText(this, "正在扫描曲库，请稍后再上传", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (OnlineUploader.isActive(t.key)) {
            android.widget.Toast.makeText(this, "正在上传中…", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        String cookie = CloudAccounts.isMcloud(this) ? "" : CloudDrive.cloudCookie();
        if (CloudAccounts.isMcloud(this) ? !McloudClient.hasAuth(this) : (cookie == null || cookie.length() == 0)) {
            android.widget.Toast.makeText(this, "请先登录云盘账号", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        onlineRowState.put(t.key, "准备上传…");
        onlineRowPct.put(t.key, 0);
        if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
        final int uploadOwner = uploadLifecycle;
        boolean queued = OnlineUploader.enqueue(this, t, new OnlineUploader.Listener() {
            @Override
            public void onProgress(int percent, String stage) {
                if (uploadOwner != UPLOAD_LIFECYCLE.get() || isFinishing() || isDestroyed()) return;
                onlineRowPct.put(t.key, percent);
                if (stage != null && stage.length() > 0) {
                    onlineRowState.put(t.key, stage);
                }
                if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
            }

            @Override
            public void onDone(boolean ok, String message, Song song) {
                // 上传任务可继续在后台完成，但旧Activity不能再写旧all快照或操作已销毁视图。
                if (uploadOwner != UPLOAD_LIFECYCLE.get() || isFinishing() || isDestroyed()) return;
                onlineRowPct.put(t.key, 100);
                onlineRowState.put(t.key, message);
                if (ok && song != null) {
                    onlineRowOk.add(t.key);
                    addUploadedSong(song);
                }
                if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
                updateLibraryStatus();
                android.widget.Toast.makeText(MainActivity.this, message, android.widget.Toast.LENGTH_LONG).show();
            }
        });
        if (!queued) {
            onlineRowState.remove(t.key);
            if (onlineAdapter != null) onlineAdapter.notifyDataSetChanged();
            android.widget.Toast.makeText(this, "这首歌正在上传中…", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private String onlineTrackTitleKey(OnlineSearch.Track t) {
        String title = t == null || t.name == null ? "" : t.name;
        String norm = SongName.norm(SongName.versionBase(title));
        return norm.length() > 0 ? norm : SongName.key(title);
    }

    /**
     * 上传前检查同名：上传会另存 (2) 不覆盖旧文件；但默认「合并同名歌曲」会合并成一行。
     * 先把利弊/代表规则说清楚，用户可选择继续，或先去设置关掉合并再传。
     */
    private void checkOnlineUploadSameTitle(final OnlineSearch.Track t) {
        if (t == null || onlineRowOk.contains(t.key) || scanning || OnlineUploader.isActive(t.key)) {
            requestOnlineUpload(t);
            return;
        }
        boolean logged = CloudAccounts.isMcloud(this) ? McloudClient.hasAuth(this)
                : (CloudDrive.cloudCookie() != null && CloudDrive.cloudCookie().length() > 0);
        if (!logged || !OnlineSearch.enabled(this)) {
            requestOnlineUpload(t);
            return;
        }
        if (!Organize.mergeDuplicates(this)) {
            requestOnlineUpload(t);
            return;
        }
        String tk = onlineTrackTitleKey(t);
        if (tk.length() == 0) {
            requestOnlineUpload(t);
            return;
        }
        java.util.ArrayList<Song> same = new java.util.ArrayList<Song>();
        for (int i = 0; i < all.size() && same.size() < 4; i++) {
            Song s = all.get(i);
            if (s != null && tk.equals(songTitleKey(s))) same.add(s);
        }
        if (same.isEmpty()) {
            requestOnlineUpload(t);
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("曲库里已有同名歌曲：\n");
        for (int i = 0; i < same.size(); i++) {
            Song s = same.get(i);
            sb.append("• ").append(s.name).append(" · ").append(OnlineSearch.prettyBytes(s.size)).append("\n");
        }
        sb.append("\n本次上传：").append(t.displayName());
        String ar = t.artistText();
        if (ar != null && ar.length() > 0) sb.append(" · ").append(ar);
        sb.append("\n\n不会覆盖旧文件：重名会自动另存为「(2)」。\n\n"
                + "但当前开启了「合并同名歌曲」，同名版本在本地列表只显示一个代表：\n"
                + "• 组内有收藏 → 显示收藏的那个版本（多个取体积最大）\n"
                + "• 组内没有收藏 → 显示体积最大的版本\n\n"
                + "若旧版已在「我喜欢的」，合并后可能仍显示旧版；新版文件仍在云盘，可关掉合并后查看。\n"
                + "想同时显示两版：先到 设置 → 自动整理曲库 → 关闭「合并同名歌曲」，再回来上传。");
        ThemeKit.dialog(this)
                .setTitle("上传后可能与旧版合并")
                .setMessage(sb.toString())
                .setPositiveButton("继续上传", (d, w) -> requestOnlineUpload(t))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 上传成功后不重扫：直接按云端返回的 fileId 增量加入曲库并落盘。 */
    private void addUploadedSong(Song song) {
        if (song == null || song.id == null || song.id.length() == 0) return;
        NameFix.apply(song);
        for (int i = all.size() - 1; i >= 0; i--) {
            if (song.id.equals(all.get(i).id)) {
                all.remove(i);
            }
        }
        all.add(song);
        allIds.add(song.id);
        rememberScanOrder();
        java.util.Comparator<Song> cmp = sortComparator();
        if (cmp != null) {
            java.util.Collections.sort(all, cmp);
        }
        Favorite.migrateLegacy(this, all);
        invalidateGroupTokens();
        saveLibrary();
        uploadedRevealId = song.id;
        applyFilter();
        refreshDownloadStates();
        updateLibraryStatus();
        Diag.log(this, "online upload added library songs=" + all.size());
    }

    /** 两页固定 ViewPager2：页里是 ListView，横向手势留给行自己的左滑。 */
    private class PagesAdapter extends RecyclerView.Adapter<PagesAdapter.Holder> {

        class Holder extends RecyclerView.ViewHolder {
            final android.widget.FrameLayout host;

            Holder(android.widget.FrameLayout host) {
                super(host);
                this.host = host;
            }
        }

        @Override
        public Holder onCreateViewHolder(android.view.ViewGroup parent, int viewType) {
            android.widget.FrameLayout host = new android.widget.FrameLayout(MainActivity.this);
            host.setLayoutParams(new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.MATCH_PARENT));
            return new Holder(host);
        }

        @Override
        public void onBindViewHolder(Holder holder, int position) {
            int index = ((position % TAB_COUNT) + TAB_COUNT) % TAB_COUNT;
            View page = index == 2 ? buildOnlinePage() : (index == 3 ? buildDevicePage() : buildPage(index));
            if (page == null) {
                return;
            }
            if (page.getParent() instanceof android.view.ViewGroup) {
                ((android.view.ViewGroup) page.getParent()).removeView(page);
            }
            holder.host.removeAllViews();
            holder.host.addView(page, new android.widget.FrameLayout.LayoutParams(
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                    android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        }

        @Override
        public int getItemCount() {
            return PAGE_COUNT;
        }
    }

    private boolean isSongCurrentlyPlaying(Song song) {
        if (song == null || song.id == null) {
            return false;
        }
        // 当前歌不只在 playing() 时算：暂停、缓冲、仅 prepared 的服务里当前歌曲
        // 删歌时也必须先停掉/切下一首，否则会删掉正在使用的本地缓存或复播已删歌曲。
        String playingId = PlayerService.currentSongId();
        if (playingId != null && playingId.length() > 0) {
            return playingId.equals(song.id);
        }
        return pendingSong != null && song.id.equals(pendingSong.id)
                && (PlayerService.playing() || PlayerService.hasPrepared());
    }

    /** 当前播放源是不是手机本地文件（删除下载缓存时只有本地源会受影响） */
    private boolean isCurrentPlaybackLocal(Song song) {
        if (song == null || song.id == null) {
            return false;
        }
        String url = PlayerService.currentUrlFor(song.id);
        return url != null && (url.startsWith("/") || url.startsWith("file://"));
    }

    /** 删当前歌时，按当前标签页和播放模式找下一首；没有就返回 null */
    private Song nextSongAfterDeleting(Song target) {
        if (target == null || target.id == null || shown.isEmpty()) {
            return null;
        }
        int index = -1;
        for (int i = 0; i < shown.size(); i++) {
            Song s = shown.get(i);
            if (s != null && target.id.equals(s.id)) {
                index = i;
                break;
            }
        }
        if (index < 0 || shown.size() <= 1) {
            return null;
        }
        if (playMode() == 1) {
            int pick = (int) (Math.random() * (shown.size() - 1));
            if (pick >= index) {
                pick++;
            }
            return shown.get(pick);
        }
        return shown.get((index + 1) % shown.size());
    }

    private void clearNowPlayingAfterDelete() {
        prefetchBusy = false;
        prefetchQueue.clear();
        prefetchSongId = null;
        mainDlPending = false;
        try {
            Intent stop = new Intent(this, PlayerService.class);
            stop.setAction(PlayerService.ACTION_STOP);
            startService(stop);
        } catch (Throwable ignored) {
        }
        pendingSong = null;
        if (barTitle != null) {
            barTitle.setText("未在播放");
        }
        if (barSub != null) {
            barSub.setText("");
        }
        if (barCover != null) {
            barCover.setBitmap(null);
            barCover.setTag(null);
        }
        applyPlaying(false);
    }

    /** 长按删除：从曲库移除并记住（可在设置里恢复），同时删除这首歌的手机缓存。 */
    private void deleteFromLibrary(Song song) {
        if (song == null) {
            return;
        }
        boolean wasPlaying = isSongCurrentlyPlaying(song);
        Song next = wasPlaying ? nextSongAfterDeleting(song) : null;
        if (wasPlaying) {
            // 先把正在出声的这首停掉，避免删文件后还在继续播
            PlayerService.stopNow();
        }
        all.remove(song);
        invalidateGroupTokens();
        found.remove(song.id);
        allIds.remove(song.id);
        Deleted.add(this, song.id, song.name, song.size);
        // 9.9.8：删除记录也随共享名单云同步（700ms 防抖自动上传删除墓碑）
        DeletedSync.markDirty(this);
        // 下载worker取消/等待及文件删除全部异步，主线程立即更新曲库；旧worker退出后才清理本地音频。
        final Song deletedSong = song;
        Downloads.cancelAsync(song, () -> {
            AudioCache.cancelAutomatic();
            AudioCache.clearLocal(MainActivity.this, deletedSong);
            main.post(() -> { if (!isFinishing() && !isDestroyed()) refreshDownloadStates(); });
        });
        saveLibrary();
        applyFilter();
        refreshDownloadStates();
        android.util.Log.i("CloudMusic", "deletedFromLibrary " + song.name + " remain=" + all.size());
        statusView.setText(libraryCountLabel() + " · 已移除《" + displayName(song) + "》（下载/缓存正在清理）");
        if (wasPlaying) {
            if (next != null) {
                Diag.log(this, "delete current -> next " + next.name);
                playSong(next);
            } else {
                Diag.log(this, "delete current -> no next");
                clearNowPlayingAfterDelete();
                statusView.setText("已删除当前歌曲，没有下一首");
            }
        }
    }

    /** 毛玻璃单曲删除框：长按列表行弹出，可选择删手机缓存（保留曲库）或从曲库移除。 */
    private void showDeleteDialog(final Song target) {
        if (target == null) {
            return;
        }
        java.io.File partFile = AudioCache.downloadPartFile(this, target);
        Downloads.Info dlInfo = Downloads.info(target);
        final boolean local = AudioCache.localFile(this, target) != null
                || (partFile != null && partFile.exists() && partFile.length() > 0)
                || dlInfo.state == Downloads.STATE_DOWNLOADING
                || dlInfo.state == Downloads.STATE_PAUSED;
        final android.app.Dialog dialog = new android.app.Dialog(this, ThemeKit.dialogTheme(this));
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(false);

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(22), dp(20), dp(22), dp(16));
        panel.setBackground(Glass.dialogPanel(this));

        TextView heading = new TextView(this);
        heading.setText("单曲删除");
        heading.setTextSize(17);
        heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        heading.setTextColor(ThemeKit.text(this));
        panel.addView(heading);

        TextView body = new TextView(this);
        body.setText(displayName(target) + "\n" + artistOf(target) + " · "
                + SongAdapter.formatSize(target.size) + "\n\n"
                + (local
                ? "「从曲库删除」会从曲库移除，并删除手机上的缓存，下次扫描不再出现。\n"
                + "「删除下载缓存」只删除手机上的文件，歌曲仍在曲库。\n"
                + "误删可在 设置 → 已从曲库删除的歌曲 里恢复。"
                : "会从曲库移除并删除手机上的缓存，下次扫描不再出现。\n"
                + "误删可在 设置 → 已从曲库删除的歌曲 里恢复。"));
        body.setTextSize(13);
        body.setTextColor(ThemeKit.sub(this));
        body.setLineSpacing(dp(2), 1f);
        body.setPadding(0, dp(10), 0, dp(18));
        panel.addView(body);

        if (local) {
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            TextView deleteLibrary = dialogButton("从曲库删除", true);
            TextView deleteCache = dialogButton("删除下载缓存", false);
            LinearLayout.LayoutParams libLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            libLp.rightMargin = dp(6);
            LinearLayout.LayoutParams cacheLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            cacheLp.leftMargin = dp(6);
            actions.addView(deleteLibrary, libLp);
            actions.addView(deleteCache, cacheLp);
            panel.addView(actions);

            // 取消放在最下面、整行按钮：误触时大概率点到取消
            TextView cancel = dialogButton("取消", false);
            LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, dp(42));
            cancelLp.topMargin = dp(12);
            panel.addView(cancel, cancelLp);
            cancel.setOnClickListener(v -> dialog.dismiss());

            deleteLibrary.setOnClickListener(v -> {
                Haptics.tap(this);
                dialog.dismiss();
                deleteFromLibrary(target);
            });
            deleteCache.setOnClickListener(v -> {
                Haptics.tap(this);
                dialog.dismiss();
                boolean switching = isSongCurrentlyPlaying(target) && isCurrentPlaybackLocal(target);
                Song next = switching ? nextSongAfterDeleting(target) : null;
                if (switching) {
                    PlayerService.stopNow();
                }
                statusView.setText("正在清理下载缓存：" + displayName(target) + "…");
                Downloads.cancelAsync(target, () -> {
                    AudioCache.cancelAutomatic();
                    boolean deleted = AudioCache.clearLocal(getApplicationContext(), target);
                    if (isFinishing() || isDestroyed()) return;
                    Diag.log(MainActivity.this, "deleteLocal " + target.name + " deleted=" + deleted);
                    refreshDownloadStates();
                    statusView.setText(deleted ? "已删除下载缓存：" + displayName(target) : "没有找到下载缓存");
                    if (switching) {
                        if (next != null) {
                            Diag.log(MainActivity.this, "delete local -> next " + next.name);
                            playSong(next);
                        } else {
                            clearNowPlayingAfterDelete();
                            statusView.setText("已删除下载缓存，没有下一首");
                        }
                    }
                });
            });
        } else {
            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            TextView cancel = dialogButton("取消", false);
            TextView deleteLibrary = dialogButton("从曲库删除", true);
            LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            cancelLp.rightMargin = dp(6);
            LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
            okLp.leftMargin = dp(6);
            actions.addView(cancel, cancelLp);
            actions.addView(deleteLibrary, okLp);
            panel.addView(actions);
            cancel.setOnClickListener(v -> dialog.dismiss());
            deleteLibrary.setOnClickListener(v -> {
                Haptics.tap(this);
                dialog.dismiss();
                deleteFromLibrary(target);
            });
        }
        dialog.setContentView(panel);

        android.view.Window window = dialog.getWindow();
        if (window != null) {
            window.setBackgroundDrawable(new ColorDrawable(0x00000000));
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams lp = window.getAttributes();
            lp.dimAmount = 0.55f;
            lp.width = (int) (getResources().getDisplayMetrics().widthPixels * 0.86f);
            window.setAttributes(lp);
        }
        dialog.show();
    }

    private TextView dialogButton(String text, boolean danger) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(21));
        if (danger) {
            bg.setColor(ThemeKit.danger(this));
            tv.setTextColor(ThemeKit.onAccent(this));
        } else {
            bg.setColor(ThemeKit.isDark(this) ? 0x2BFFFFFF : 0x14000000);
            tv.setTextColor(ThemeKit.text(this));
        }
        tv.setBackground(bg);
        return tv;
    }

    /** 边扫边出：把新找到的歌立刻并进列表（250ms 节流，避免频繁刷新） */
    private long lastStreamRefreshAt;
    private long scanStartMs;
    private boolean resumed;
    private boolean filterPending;
    private int scanPages;
    private String lastStampLocal = "";
    private String lastStampFav = "";

    /** 内容签名：覆盖条数、顺序和每行显示字段；只比首尾 id 会在排序/改名/换代表后漏 notify，导致点 A 播 B。 */
    private static String stampOf(java.util.List<Song> list) {
        if (list == null || list.isEmpty()) {
            return "0";
        }
        StringBuilder sb = new StringBuilder(list.size() * 48);
        sb.append(list.size()).append(':');
        for (Song s : list) {
            if (s == null) {
                sb.append("null;");
                continue;
            }
            sb.append(s.id).append('|').append(s.name).append('|')
                    .append(s.artist).append('|').append(s.title).append('|')
                    .append(s.size).append(';');
        }
        return sb.toString();
    }

    private void scheduleStream() {
        long now = System.currentTimeMillis();
        if (now - lastStreamAt < 250) {
            return;
        }
        lastStreamAt = now;
        main.post(this::streamNewSongs);
    }

    private void streamNewSongs() {
        boolean changed = false;
        for (Song song : found.values()) {
            if (allIds.add(song.id)) {
                all.add(song);
                scanOrder.put(song.id, all.size() - 1);
                changed = true;
            }
        }
        if (changed) {
            long now2 = System.currentTimeMillis();
            // 扫描时每 250ms 就把整库重算两页 + 重绑一次太费，900ms 一次肉眼同样是“边扫边出”
            if (now2 - lastStreamRefreshAt >= 900) {
                lastStreamRefreshAt = now2;
                Favorite.migrateLegacy(this, all);
                applyFilter();
            }
            updateScanStatus();
        }
    }

    /** 0=顺序 1=随机 2=单曲循环 */
    public static int playMode() {
        MainActivity host = current;
        if (host == null) {
            return 0;
        }
        return host.getSharedPreferences("playback", MODE_PRIVATE).getInt("mode", 0);
    }

    private String shuffleStampFor(List<Song> list) {
        StringBuilder sb = new StringBuilder();
        if (list != null) {
            for (Song s : list) {
                if (s != null) {
                    sb.append(s.id).append('|');
                }
            }
        }
        return sb.toString();
    }

    private void rebuildShuffleOrder(Song current) {
        String curId = current == null ? null : current.id;
        boolean currentInList = false;
        ArrayList<String> rest = new ArrayList<>();
        for (Song s : shown) {
            if (s == null || s.id == null) {
                continue;
            }
            if (curId != null && curId.equals(s.id)) {
                currentInList = true;
                continue;
            }
            rest.add(s.id);
        }
        java.util.Collections.shuffle(rest, new java.util.Random());
        shuffleOrder.clear();
        if (currentInList) {
            shuffleOrder.add(curId);
            shufflePos = 0;
        } else {
            shufflePos = -1;
        }
        shuffleOrder.addAll(rest);
        shuffleListStamp = shuffleStampFor(shown);
    }

    private void ensureShuffleOrder(Song current) {
        if (playMode() != 1) {
            shuffleOrder.clear();
            shufflePos = -1;
            shuffleListStamp = "";
            return;
        }
        String stamp = shuffleStampFor(shown);
        if (shuffleOrder.isEmpty() || !stamp.equals(shuffleListStamp)) {
            rebuildShuffleOrder(current);
            return;
        }
        if (current != null && current.id != null) {
            int at = shuffleOrder.indexOf(current.id);
            if (at >= 0) {
                shufflePos = at;
            } else {
                rebuildShuffleOrder(current);
            }
        }
    }

    private Song songById(String id) {
        if (id == null) {
            return null;
        }
        for (Song s : shown) {
            if (s != null && id.equals(s.id)) {
                return s;
            }
        }
        for (Song s : all) {
            if (s != null && id.equals(s.id)) {
                return s;
            }
        }
        return null;
    }

    /**
     * 随机下一首。advance=false 用于预取/缓存（只查看下一首，不推进队列），
     * advance=true 用于真正切歌；两边必须返回同一首歌，才能保证“缓存的就是下一首”。
     */
    private Song shuffleNextSong(Song current, boolean advance) {
        if (playMode() != 1) {
            return null;
        }
        ensureShuffleOrder(current);
        if (shuffleOrder.isEmpty()) {
            return null;
        }
        int curPos = current == null || current.id == null ? -1 : shuffleOrder.indexOf(current.id);
        if (curPos < 0) {
            int nextPos = 0;
            if (advance) {
                shufflePos = nextPos;
            }
            return songById(shuffleOrder.get(nextPos));
        }
        int nextPos = curPos + 1;
        if (nextPos >= shuffleOrder.size()) {
            if (shuffleOrder.size() <= 1) {
                return current;
            }
            // 一轮随机放完：保留当前歌在队首，其余重新洗牌，避免刚放完又立刻重复
            rebuildShuffleOrder(current);
            nextPos = 1;
            if (advance) {
                shufflePos = nextPos;
            }
            return songById(shuffleOrder.get(nextPos));
        }
        if (advance) {
            shufflePos = nextPos;
        }
        return songById(shuffleOrder.get(nextPos));
    }

    private Song shufflePrevSong(Song current) {
        if (playMode() != 1) {
            return null;
        }
        ensureShuffleOrder(current);
        if (shuffleOrder.isEmpty()) {
            return null;
        }
        int curPos = current == null || current.id == null ? -1 : shuffleOrder.indexOf(current.id);
        if (curPos < 0) {
            int prevPos = shuffleOrder.size() - 1;
            shufflePos = prevPos;
            return songById(shuffleOrder.get(prevPos));
        }
        int prevPos = curPos - 1;
        if (prevPos < 0) {
            prevPos = shuffleOrder.size() - 1;
        }
        shufflePos = prevPos;
        return songById(shuffleOrder.get(prevPos));
    }

    /** 当前模式下的“下一首”，用于提前取链/缓存；单曲循环没有下一首。 */
    private Song nextSongForMode(Song current) {
        int mode = playMode();
        if (mode == 2) {
            return null;
        }
        if (mode == 1) {
            return shuffleNextSong(current, false);
        }
        if (shown.isEmpty()) {
            return null;
        }
        int index = current == null ? -1 : indexOfVisible(shown, current.id);
        if (index < 0) {
            return shown.get(0);
        }
        return shown.get((index + 1) % shown.size());
    }

    /** 预加载开着时，把已经拿到直链的“下一首”提前写进歌曲滚动缓存。 */
    private void cacheNextAudio(Song song, String url) {
        if (song == null || song.id == null || url == null || url.length() == 0) {
            return;
        }
        if (!preloadEnabled()) {
            return;
        }
        if (preloadNextId == null || !preloadNextId.equals(song.id)) {
            return;
        }
        if (AudioCache.localFile(this, song) != null) {
            return;
        }
        Diag.log(this, "preload next cache id=" + song.id);
        AudioCache.download(getApplicationContext(), song, url);
    }

    /** 供播放服务在后台播完时回调 */
    public void playNextFromService() {
        // 自动下一首：不自动滚动主页列表（用户可能正在滑动/看歌）。
        main.post(() -> playNext(false));
    }

    /**
     * 临近播完时再补一次「下一首直链」预取：防止起播时那次预取失败、或歌太长直链过了 10 分钟 TTL。
     * 此时还在播（active audio），小米不会冻 App；等服务在播完那一刻再取就来不及了。
     */
    public void prefetchNextForAuto() {
        preloadNextId = null;
        if (pendingSong == null || shown.isEmpty()) {
            return;
        }
        Song next = nextSongForMode(pendingSong);
        if (next == null || next.id == null || next.id.equals(pendingSong.id)) {
            return;
        }
        if (AudioCache.localFile(this, next) != null) {
            return;
        }
        boolean preload = preloadEnabled();
        preloadNextId = preload ? next.id : null;
        Long when = urlCacheTime.get(next.id);
        if (fastUrlIds.contains(next.id) && urlCache.containsKey(next.id) && when != null
                && System.currentTimeMillis() - when < AUTO_REFRESH_MS) {
            if (preload) {
                cacheNextAudio(next, urlCache.get(next.id));
            }
            return;
        }
        // 息屏后 WebView 的 fetch 会被 Chromium 挂起，等不到结果；优先走原生 HTTP 取链
        nativePrefetchNext(next);
        if (CloudAccounts.isMcloud(this)) return; // 移动云盘没有天翼 WebView 预取队列
        if (prefetchBusy) {
            return;
        }
        // 旧直链不急着丢：万一这次刷新失败，快播完的下一首还能在 TTL 内先顶上
        if (prefetchQueue.contains(next.id)) {
            return;
        }
        prefetchQueue.add(next.id);
        pumpPrefetch();
    }

    /** 原生预取：拿到最终 CDN 直链后写入 urlCache；与 WebView 预取并行，谁先成功谁生效。 */
    private void nativePrefetchNext(final Song next) {
        if (next == null || next.id == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (nativeFetchBusy) {
            return;
        }
        if (next.id.equals(nativeFetchSongId) && now - nativeFetchAt < 6000L) {
            return;
        }
        nativeFetchBusy = true;
        nativeFetchSongId = next.id;
        nativeFetchAt = now;
        Diag.log(this, "prefetch native start id=" + next.id);
        nativeResolve(next, new NativeCallback() {
            @Override
            public void onResult(String url, String error) {
                nativeFetchBusy = false;
                if (url == null || url.length() == 0) {
                    Diag.log(MainActivity.this, "prefetch native fail id=" + next.id + " " + error);
                    return;
                }
                fastUrlIds.add(next.id);
                urlCache.put(next.id, url);
                urlCacheTime.put(next.id, System.currentTimeMillis());
                Diag.log(MainActivity.this, "prefetch native ok id=" + next.id + " host=" + hostOf(url));
                cacheNextAudio(next, url);
                if (next.id.equals(prefetchSongId) && prefetchBusy) {
                    prefetchBusy = false;
                    prefetchSongId = null;
                }
                pumpPrefetch();
            }
        });
    }

    private void refreshTabStyle(TextView local, TextView fav) {
        if (local == null || fav == null) {
            return;
        }
        styleTab(local, tabIndex == 0);
        styleTab(fav, tabIndex == 1);
        styleTab(tabOnlineView, tabIndex == 2);
        styleTab(tabDeviceView, tabIndex == 3);
    }

    private void styleTab(TextView tab, boolean on) {
        if (tab == null) {
            return;
        }
        tab.setTextColor(on ? ThemeKit.text(this) : ThemeKit.sub(this));
        tab.setBackground(on ? Glass.segmentThumb(this) : null);
    }

    @Override
    public void onBackPressed() {
        super.onBackPressed();
    }

}
