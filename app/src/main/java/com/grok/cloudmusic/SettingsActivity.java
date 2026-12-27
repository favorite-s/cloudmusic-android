/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;

public class SettingsActivity extends Activity {
    private TextView stats;
    private TextView deletedDesc;
    private TextView downloadedDesc;
    private TextView onlineSummary;
    private TextView cloudOrganizeDesc;
    private TextView cloudOrganizeToggle;
    private boolean migrating;
    private boolean skipFinishAnim;
    private static final int REQ_LX_SCRIPT_FILE = 5401;
    /** LX 脚本文本导入：系统文件选择器返回后，把解码出的文本交给发起导入时的编辑框。 */
    private interface ScriptTextReceiver {
        void onScriptText(String text, String fileName);
    }
    private ScriptTextReceiver pendingScriptImport;
    private AlertDialog onlineEditorDialog;
    /** 设置页的说明文字（由第一项“显示设置提示”开关控制；默认显示） */
    private final java.util.ArrayList<View> hintViews = new java.util.ArrayList<>();
    private boolean hintsShown = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.applyWindow(this);
        super.onCreate(savedInstanceState);
        ThemeKit.applyWindow(this);
        Deleted.load(this);
        android.widget.ScrollView page = new android.widget.ScrollView(this);
        page.setFillViewport(true);
        page.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ThemeKit.pageBackground(this));
        root.setPadding(dp(20), dp(8), dp(20), dp(16));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        ImageView back = new ImageView(this);
        back.setImageResource(R.drawable.ic_chevron_left);
        back.setColorFilter(ThemeKit.text(this));
        back.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        back.setBackground(Glass.circle(this, ThemeKit.isDark(this) ? 0x1FFFFFFF : 0xF2FFFFFF));
        back.setPadding(dp(9), dp(9), dp(9), dp(9));
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView backLabel = new TextView(this);
        backLabel.setText("返回");
        backLabel.setTextSize(15);
        backLabel.setTextColor(ThemeKit.text(this));
        backLabel.setPadding(dp(10), 0, 0, 0);
        backLabel.setOnClickListener(v -> finish());
        top.addView(backLabel);
        root.addView(top);

        TextView title = new TextView(this);
        title.setText("设置");
        title.setTextColor(ThemeKit.text(this));
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(16), 0, dp(4));
        root.addView(title);

        TextView version = new TextView(this);
        version.setTextColor(ThemeKit.sub(this));
        version.setTextSize(13);
        version.setText(versionText());
        version.setPadding(0, 0, 0, dp(10));
        root.addView(version);

        // 原创作者署名（不打扰的一行，位于版本号下方）
        TextView author = new TextView(this);
        author.setText(R.string.app_author_line);
        author.setTextColor(ThemeKit.sub(this));
        author.setTextSize(12);
        author.setPadding(0, 0, 0, dp(10));
root.addView(author);

// 关于区声明：免费工具，无广告、无会员，不接受商业合作
TextView freeTag = new TextView(this);
freeTag.setText("免费工具 · 无广告 / 无会员 · 不接受商业合作");
freeTag.setTextColor(ThemeKit.sub(this));
freeTag.setTextSize(12);
freeTag.setLineSpacing(dp(2), 1f);
freeTag.setPadding(0, 0, 0, dp(10));
root.addView(freeTag);

        // 第一项：显示设置提示（默认开启）。关闭后隐藏本页所有灰色说明文字，更清爽；
        // 偏好保存在 ui.settingsHints，下次打开设置仍然生效。
        hintsShown = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("settingsHints", true);
        // 9.19.17：云盘账号切换放在设置页最前面（标题/版本信息之后、所有设置项之前），两个按钮并排保持原样。
        addCloudAccountSwitch(root);
        final int accent = ThemeKit.accent(this);
        android.widget.Switch showHints = new android.widget.Switch(this);
        showHints.setText("显示设置提示");
        showHints.setTextSize(16);
        showHints.setTextColor(ThemeKit.text(this));
        showHints.setChecked(hintsShown);
        showHints.setPadding(dp(4), dp(6), dp(4), dp(6));
        showHints.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        showHints.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        showHints.setOnCheckedChangeListener((buttonView, isChecked) -> {
            hintsShown = isChecked;
            getSharedPreferences("ui", MODE_PRIVATE).edit()
                    .putBoolean("settingsHints", isChecked).apply();
            applyHintsVisibility();
        });
        root.addView(showHints);

        android.widget.Switch organize = new android.widget.Switch(this);
        organize.setText("自动整理曲库");
        organize.setTextSize(16);
        organize.setTextColor(ThemeKit.text(this));
        organize.setChecked(Organize.enabled(this));
        organize.setPadding(dp(4), dp(6), dp(4), dp(6));
        organize.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        organize.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        organize.setOnCheckedChangeListener((buttonView, isChecked) -> Organize.set(this, isChecked));
        root.addView(organize);

        TextView organizeHint = new TextView(this);
        organizeHint.setText("去掉 [mqms2]、(1) 等后缀，末尾上传时间戳 _YYYYMMDD_HHMMSS / _YYYYMMDD（仅合法日期时间）及纯数字歌名末尾 _N 重复序号，纠正歌名/歌手顺序，屏蔽非音乐。同名统一按基础歌名（忽略 Live/现场版/括号版本说明和歌手写法）；同名且体积差 <0.5MB 的重复版本自动合并（保留最大；组内有已收藏版本时按下面规则保留收藏）；不同大小的同名版本由下面「合并同名歌曲」决定。关掉后按原始文件名显示，不整理/过滤/自动合并；下面「合并同名歌曲」仍独立生效。");
        organizeHint.setTextColor(ThemeKit.sub(this));
        organizeHint.setTextSize(12);
        organizeHint.setLineSpacing(dp(3), 1f);
        organizeHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(organizeHint);
        root.addView(organizeHint);

        android.widget.Switch sameName = new android.widget.Switch(this);
        sameName.setText("合并同名歌曲");
        sameName.setTextSize(16);
        sameName.setTextColor(ThemeKit.text(this));
        sameName.setChecked(Organize.mergeDuplicates(this));
        sameName.setPadding(dp(4), dp(6), dp(4), dp(6));
        sameName.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        sameName.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        sameName.setOnCheckedChangeListener((buttonView, isChecked) ->
                Organize.setMergeDuplicates(this, isChecked));
        root.addView(sameName);

        TextView sameNameHint = new TextView(this);
        sameNameHint.setText("打开：同名歌曲不论大小都合并；关闭：不同大小的同名版本分别保留（自动整理仍会把 <0.5MB 的同名版本自动合并）。合并时如果组内有已加入「我喜欢的」的版本，最终保留收藏的那个（多个收藏版本取最大的收藏版本）；取消收藏后恢复保留最大，从曲库删除照常。");
        sameNameHint.setTextColor(ThemeKit.sub(this));
        sameNameHint.setTextSize(12);
        sameNameHint.setLineSpacing(dp(3), 1f);
        sameNameHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(sameNameHint);
        root.addView(sameNameHint);

        LinearLayout deletedEntry = new LinearLayout(this);
        deletedEntry.setOrientation(LinearLayout.HORIZONTAL);
        deletedEntry.setGravity(Gravity.CENTER_VERTICAL);
        deletedEntry.setMinimumHeight(dp(48));
        deletedEntry.setPadding(dp(4), dp(8), dp(4), dp(8));
        LinearLayout deletedText = new LinearLayout(this);
        deletedText.setOrientation(LinearLayout.VERTICAL);
        TextView deletedTitle = new TextView(this);
        deletedTitle.setText("已从曲库删除的歌曲");
        deletedTitle.setTextSize(16);
        deletedTitle.setTypeface(Typeface.DEFAULT_BOLD);
        deletedTitle.setTextColor(ThemeKit.text(this));
        deletedDesc = new TextView(this);
        deletedDesc.setTextSize(12);
        deletedDesc.setTextColor(ThemeKit.sub(this));
        deletedDesc.setLineSpacing(dp(3), 1f);
        deletedDesc.setPadding(0, dp(4), 0, 0);
        deletedText.addView(deletedTitle);
        rememberHint(deletedDesc);
        deletedText.addView(deletedDesc);
        deletedEntry.addView(deletedText, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageView deletedArrow = new ImageView(this);
        deletedArrow.setImageResource(R.drawable.ic_chevron_right);
        deletedArrow.setColorFilter(ThemeKit.sub(this));
        deletedArrow.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        deletedEntry.addView(deletedArrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        deletedEntry.setOnClickListener(v -> {
            startActivity(new Intent(this, DeletedSongsActivity.class));
            overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left);
        });
        root.addView(deletedEntry);
        updateDeletedDesc();

        LinearLayout downloadedEntry = new LinearLayout(this);
        downloadedEntry.setOrientation(LinearLayout.HORIZONTAL);
        downloadedEntry.setGravity(Gravity.CENTER_VERTICAL);
        downloadedEntry.setMinimumHeight(dp(48));
        downloadedEntry.setPadding(dp(4), dp(8), dp(4), dp(8));
        LinearLayout downloadedText = new LinearLayout(this);
        downloadedText.setOrientation(LinearLayout.VERTICAL);
        TextView downloadedTitle = new TextView(this);
        downloadedTitle.setText("已从曲库下载的歌曲");
        downloadedTitle.setTextSize(16);
        downloadedTitle.setTypeface(Typeface.DEFAULT_BOLD);
        downloadedTitle.setTextColor(ThemeKit.text(this));
        downloadedDesc = new TextView(this);
        downloadedDesc.setTextSize(12);
        downloadedDesc.setTextColor(ThemeKit.sub(this));
        downloadedDesc.setLineSpacing(dp(3), 1f);
        downloadedDesc.setPadding(0, dp(4), 0, 0);
        downloadedText.addView(downloadedTitle);
        rememberHint(downloadedDesc);
        downloadedText.addView(downloadedDesc);
        downloadedEntry.addView(downloadedText, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageView downloadedArrow = new ImageView(this);
        downloadedArrow.setImageResource(R.drawable.ic_chevron_right);
        downloadedArrow.setColorFilter(ThemeKit.sub(this));
        downloadedArrow.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        downloadedEntry.addView(downloadedArrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        downloadedEntry.setOnClickListener(v -> {
            startActivity(new Intent(this, DownloadedSongsActivity.class));
            overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left);
        });
        root.addView(downloadedEntry);
        updateDownloadedDesc();

        android.widget.Switch preload = new android.widget.Switch(this);
        preload.setText("预加载歌曲（滚动缓存）");
        preload.setTextSize(16);
        preload.setTextColor(ThemeKit.text(this));
        preload.setChecked(getSharedPreferences("ui", MODE_PRIVATE).getBoolean("preload", true));
        preload.setPadding(dp(4), dp(6), dp(4), dp(6));
        preload.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        preload.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        preload.setOnCheckedChangeListener((buttonView, isChecked) ->
                getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("preload", isChecked).apply());
        root.addView(preload);

        TextView preloadHint = new TextView(this);
        preloadHint.setText("播放时后台把当前歌曲缓存到本地；随机播放时会提前把洗牌队列里的下一首也取好直链并缓存，当前歌放完直接播缓存好的下一首，切歌更顺。歌曲缓存上限 " + AudioCache.limitMb(this)
                + "MB（默认 150MB，可点下面按钮自定义 10–4096MB，确定后自动重启生效），按 files/audio 目录的实际占用（含当前播放与 .part 残片）自动淘汰最旧的；手动下载的歌曲单独存放在下载缓存里（files/download），不参与滚动淘汰。关掉后不再新增自动缓存/预下载（已有的缓存和手动下载仍可直接播放；下一首直链仍会提前解析好，以免息屏切歌卡住）。");
        preloadHint.setTextColor(ThemeKit.sub(this));
        preloadHint.setTextSize(12);
        preloadHint.setLineSpacing(dp(3), 1f);
        preloadHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(preloadHint);
        root.addView(preloadHint);
        root.addView(glassButton("设置歌曲缓存上限（当前 " + AudioCache.limitMb(this) + " MB）",
                false, v -> showCacheLimitDialog()));

        android.widget.Switch diag = new android.widget.Switch(this);
        diag.setText("诊断日志");
        diag.setTextSize(16);
        diag.setTextColor(ThemeKit.text(this));
        // 与 Diag.log 的实际默认一致（release 默认关、debug 默认开），避免开关显示开着但日志不写。
        diag.setChecked(getSharedPreferences("ui", MODE_PRIVATE).getBoolean("diag", BuildConfig.DEBUG));
        diag.setPadding(dp(4), dp(6), dp(4), dp(6));
        diag.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        diag.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        diag.setOnCheckedChangeListener((buttonView, isChecked) -> {
            getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("diag", isChecked).apply();
            refresh();
        });
        root.addView(diag);

        TextView diagHint = new TextView(this);
        diagHint.setText("记录播放、直链解析、焦点变化等关键事件，便于排查问题；只写在本机，不上传。关掉后不再新增记录，已记录的可以单独清理。");
        diagHint.setTextColor(ThemeKit.sub(this));
        diagHint.setTextSize(12);
        diagHint.setLineSpacing(dp(3), 1f);
        diagHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(diagHint);
        root.addView(diagHint);

        android.widget.Switch verbose = new android.widget.Switch(this);
        verbose.setText("详细日志（扫描/列表逐步记录）");
        verbose.setTextSize(16);
        verbose.setTextColor(ThemeKit.text(this));
        verbose.setChecked(Diag.verbose(this));
        verbose.setPadding(dp(4), dp(6), dp(4), dp(6));
        verbose.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        verbose.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        verbose.setOnCheckedChangeListener((buttonView, isChecked) ->
                getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("diagVerbose", isChecked).apply());
        root.addView(verbose);

        TextView verboseHint = new TextView(this);
        verboseHint.setText("记录每一页扫描的耗时、新增歌曲数、列表刷新开销（超过 25ms 会标 SLOW）。排查扫描卡顿时打开它；日志过大可在下面单独清理。");
        verboseHint.setTextColor(ThemeKit.sub(this));
        verboseHint.setTextSize(12);
        verboseHint.setLineSpacing(dp(3), 1f);
        verboseHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(verboseHint);
        root.addView(verboseHint);

        android.widget.Switch engine = new android.widget.Switch(this);
        engine.setText("新版播放引擎（试用）");
        engine.setTextSize(16);
        engine.setTextColor(ThemeKit.text(this));
        engine.setChecked(ExoEngine.enabled(this));
        engine.setPadding(dp(4), dp(6), dp(4), dp(6));
        engine.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        engine.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        engine.setOnCheckedChangeListener((buttonView, isChecked) -> {
            ExoEngine.setEnabled(this, isChecked);
            Diag.log(this, "engine exo=" + isChecked);
        });
        root.addView(engine);

        TextView engineHint = new TextView(this);
        engineHint.setText("改用 Media3 / ExoPlayer 播放：缓冲和断流重连更准一些。默认关闭，切换后下一次起播生效（正在放的这首不会中途换引擎）。如果出现起播卡住、没声音、切歌不顺畅，关掉这里回到旧引擎即可。");
        engineHint.setTextColor(ThemeKit.sub(this));
        engineHint.setTextSize(12);
        engineHint.setLineSpacing(dp(3), 1f);
        engineHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(engineHint);
        root.addView(engineHint);

        // ---------- 第二版：在线搜索（主页第三标签）与云盘整理 ----------
        android.widget.Switch onlineEnabled = new android.widget.Switch(this);
        onlineEnabled.setText("在线搜索（主页「在线」标签）");
        onlineEnabled.setTextSize(16);
        onlineEnabled.setTextColor(ThemeKit.text(this));
        onlineEnabled.setChecked(OnlineSearch.enabled(this));
        onlineEnabled.setPadding(dp(4), dp(6), dp(4), dp(6));
        onlineEnabled.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        onlineEnabled.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        onlineEnabled.setOnCheckedChangeListener((buttonView, isChecked) -> OnlineSearch.setEnabled(this, isChecked));
        root.addView(onlineEnabled);

        TextView onlineHint = new TextView(this);
        onlineHint.setText("打开后主页出现第三个「在线」标签，输入歌名/歌手后按键盘的搜索/回车键。"
                + "在线源是用户可配置的“连接”：可以自行添加、编辑、停用、删除连接；类型支持 GD / flac 兼容接口与 LX Music 自定义音源脚本（.js 地址）。"
                + "连接由用户自行添加，默认不内置任何音源。"
                + "第三方来源的版权/授权请自行确认；GD音乐台公开 API 有频率限制并要求注明出处（GD音乐台 music.gdstudio.org）。");
        onlineHint.setTextColor(ThemeKit.sub(this));
        onlineHint.setTextSize(12);
        onlineHint.setLineSpacing(dp(3), 1f);
        onlineHint.setPadding(dp(4), 0, dp(4), dp(8));
        rememberHint(onlineHint);
        root.addView(onlineHint);

        onlineSummary = new TextView(this);
        onlineSummary.setTextColor(ThemeKit.text(this));
        onlineSummary.setTextSize(12);
        onlineSummary.setLineSpacing(dp(3), 1f);
        onlineSummary.setPadding(dp(4), dp(2), dp(4), dp(2));
        root.addView(onlineSummary);
        root.addView(glassButton("管理在线音乐源（添加 / 编辑 / 启停）", false, v -> showOnlineSourcesDialog()));
        root.addView(glassButton("在线搜索连接测试", false, v -> runOnlineConnectionTest()));
        root.addView(glassButton("默认在线音质：无损优先（点此修改）", false, v -> showOnlineQualityDialog()));
        cloudOrganizeDesc = new TextView(this);
        cloudOrganizeDesc.setTextColor(ThemeKit.text(this));
        cloudOrganizeDesc.setTextSize(12);
        cloudOrganizeDesc.setLineSpacing(dp(3), 1f);
        cloudOrganizeDesc.setPadding(dp(4), dp(14), dp(4), dp(2));
        root.addView(cloudOrganizeDesc);
        cloudOrganizeToggle = glassButton("", false, v -> onCloudOrganizeToggle());
        root.addView(cloudOrganizeToggle);
        TextView organizeCloudHint = new TextView(this);
        organizeCloudHint.setText("整理：只把本机 library.json 里的歌曲同盘 MOVE 到根目录 /云盘音乐；"
                + "同名同大小直接替换目标里的旧同名文件（不再堆 (2)、(3) 后缀）；同名但大小不同才保留两版、自动加 (2)、(3)…；"
                + "不删除旧目录，不移动根目录的共享收藏名单。全部核对通过才把扫描范围切到 /云盘音乐。"
                + "中途失败不会切换扫描根，可再点整理继续（幂等）。这个按钮会随扫描范围在「云盘整理」与「恢复全盘扫描」之间来回切换。");
        organizeCloudHint.setTextColor(ThemeKit.sub(this));
        organizeCloudHint.setTextSize(12);
        organizeCloudHint.setLineSpacing(dp(3), 1f);
        organizeCloudHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(organizeCloudHint);
        root.addView(organizeCloudHint);
        // 公开版不再主动弹整理提示；云盘整理仍可在上方按钮手动执行。
        updateOnlineSummary();
        updateCloudOrganizeDesc();

        stats = new TextView(this);
        stats.setTextColor(ThemeKit.text(this));
        stats.setTextSize(13);
        stats.setLineSpacing(dp(4), 1f);
        stats.setBackground(Glass.panel(this));
        stats.setPadding(dp(16), dp(14), dp(16), dp(14));
        root.addView(stats);

        root.addView(glassButton("清理网页缓存", false, v -> confirm("清理网页缓存？", () -> {
            CacheClean.clearWeb(this);
            refresh();
        })));
        root.addView(glassButton("清空歌词缓存（只删歌词）", false, v -> confirm("只删除歌词文件？封面和曲库列表都会保留。", () -> {
            deleteByExt(AccountScope.metaDir(this), ".lrc");
            refresh();
        })));
        root.addView(glassButton("清空封面缓存（只删封面）", false, v -> confirm("只删除封面图片？歌词和曲库列表都会保留。", () -> {
            deleteByExt(AccountScope.metaDir(this), ".img");
            CacheClean.deleteChildren(AccountScope.coverDir(this));
            refresh();
        })));
        File cacheDir = new File(getFilesDir(), "audio");
        if (cacheDir.exists()) {
            root.addView(glassButton("清空歌曲缓存（只删自动缓存）", false, v -> confirm("只删除歌曲缓存（播放时自动缓存的音频）？手动下载的歌曲、歌词、封面和曲库列表都会保留。", () -> {
                if (PlayerService.isCurrentLocal()) {
                    PlayerService.stopNow();
                }
                // 先让在途缓存任务失效并断开连接，再删目录，避免刚清空又被旧 worker 写回。
                AudioCache.cancelAutomatic();
                CacheClean.deleteChildren(cacheDir);
                refresh();
            })));
        }
        File downloadDir = new File(getFilesDir(), "download");
        if (downloadDir.exists()) {
            root.addView(glassButton("清空下载缓存（只删手动下载）", false, v -> confirm("只删除你自己手动下载的歌曲？歌曲缓存、歌词、封面和曲库列表都会保留。", () -> {
                if (PlayerService.isCurrentLocal()) {
                    PlayerService.stopNow();
                }
                // 取消/等待旧worker在后台线程完成；主线程不阻塞，等真正退出后再删目录，避免旧worker写回。
                Downloads.cancelAllAsync(() -> {
                    CacheClean.deleteChildren(downloadDir);
                    DeviceStore.clearDownloads(this);
                    if (!isFinishing() && !isDestroyed()) refresh();
                });
            })));
        }
        root.addView(glassButton("清空诊断日志（只删日志）", false, v -> confirm("只删除诊断日志？其它数据和缓存都不动。", () -> {
            new File(getFilesDir(), "diag.log").delete();
            new File(getFilesDir(), "diag.log.1").delete();
            refresh();
        })));
        root.addView(glassButton("导出诊断日志到手机", false, v -> exportDiagnostics()));

        TextView exportHint = new TextView(this);
        exportHint.setText("保存到 手机存储/Download/云盘音乐日志/（文件管理器里通常显示为“下载/云盘音乐日志”）。"
                + "导出后会弹窗显示完整路径，可直接分享到微信 / QQ / 邮箱；日志最多保留 4MB（当前 2MB + 上一份 2MB 滚动）。"
                + "日志里会附上机型、系统版本、App 版本和播放引擎，不包含账号密码或 Cookie。");
        exportHint.setTextColor(ThemeKit.sub(this));
        exportHint.setTextSize(12);
        exportHint.setLineSpacing(dp(3), 1f);
        exportHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(exportHint);
        root.addView(exportHint);
        root.addView(glassButton("立即同步云端数据（收藏 / 歌词 / 时间 / 删除）", false, v -> syncFavoritesNow()));

        TextView syncHint = new TextView(this);
        String sharedFile = getSharedPreferences("favorites_sync", MODE_PRIVATE)
                .getString("lastFile", "");
        syncHint.setText("收藏、自定义歌词、歌词时间偏移、已从曲库删除的歌曲（含恢复记录）都在云盘根目录的同一份共享名单里（手机/电脑共用，云盘只保留最新一份，旧文件自动删除）："
                + (sharedFile.length() > 0 ? sharedFile : "云盘音乐收藏名单-时间.json")
                + "。收藏、取消收藏、改歌词、调歌词时间、从曲库删除或恢复歌曲都会自动实时同步，完成后提示成功/失败；只有自动同步失败或想强制核对/拉取时，才需要点这里手动同步。名单按歌曲文件名/ID 匹配，换设备或重装 App 后登录同一个天翼云盘账号会自动恢复，可在电脑端天翼云盘根目录查看。");
        syncHint.setTextColor(ThemeKit.sub(this));
        syncHint.setTextSize(12);
        syncHint.setLineSpacing(dp(3), 1f);
        syncHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(syncHint);
        root.addView(syncHint);

        android.widget.Switch syncToast = new android.widget.Switch(this);
        syncToast.setText("自动同步完成提示");
        syncToast.setTextSize(16);
        syncToast.setTextColor(ThemeKit.text(this));
        syncToast.setChecked(getSharedPreferences("ui", MODE_PRIVATE).getBoolean("syncToast", true));
        syncToast.setPadding(dp(4), dp(6), dp(4), dp(6));
        syncToast.setTrackTintList(new android.content.res.ColorStateList(
                new int[][]{{android.R.attr.state_checked}, {}},
                new int[]{accent, 0x33606070}));
        syncToast.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
        syncToast.setOnCheckedChangeListener((buttonView, isChecked) ->
                getSharedPreferences("ui", MODE_PRIVATE).edit().putBoolean("syncToast", isChecked).apply());
        root.addView(syncToast);
        TextView syncToastHint = new TextView(this);
        syncToastHint.setText("默认开启：收藏/取消收藏、改歌词、调歌词时间、从曲库删除/恢复歌曲的自动同步成功或失败时，显示 Toast 提示；关闭后不再弹这些提示（自动同步仍正常运行）。手动点“立即同步”仍会弹窗显示结果。");
        syncToastHint.setTextColor(ThemeKit.sub(this));
        syncToastHint.setTextSize(12);
        syncToastHint.setLineSpacing(dp(3), 1f);
        syncToastHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(syncToastHint);
        root.addView(syncToastHint);

root.addView(glassButton("退出登录", true, v -> confirm(
                "退出登录？会清除云盘登录状态和本机“我喜欢的”/同步状态（收藏仍保存在云盘，重新登录后可恢复），并停止当前播放。"
                        + "按账号保存的云盘曲库与封面/歌词缓存会留在本机，已下载歌曲和本地导入音乐不受影响。", () -> {
            final boolean wasMcloud = CloudAccounts.isMcloud(this);
            try {
                PlayerService.stopNow();
                // 换号隔离：清掉本机收藏/同步状态；云盘曲库已按账号分目录保存，不再删除
                FavoritesSync.resetForLogout(this);
                Favorite.clear(this);
                // 清空“已从曲库删除”名单 + 9.9.8 的恢复墓碑（换号隔离，云盘名单保留）
                Deleted.clearAll(this);
                // 换号隔离：清掉本机自定义歌词/歌词偏移（否则账号 B 会看到或把 A 的歌词同步上云）
                LyricSync.onLogout(this);
                if (wasMcloud) {
                    // 移动云盘退出必须清移动授权；之前这里无条件跳天翼 LoginActivity，导致 active 仍为 mcloud
                    // 却显示“天翼云盘（当前）”的错位页面（用户截图反馈）。
                    McloudClient.clearAuth(this);
                }
                android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
                if (wasMcloud) {
                    // 只退出移动云盘：清掉的是已保存的 Mcloud 授权；不再 removeAllCookies 顺手清掉已保存的
                    // 天翼登录 Cookie（两账号可同时保留登录态，切回天翼无需重新扫码）。
                    CloudAccounts.openMcloudFresh(SettingsActivity.this);
                    return;
                }
                getSharedPreferences("playback", MODE_PRIVATE).edit()
                        .putString("title", "").putInt("pos", 0).putLong("ts", 0L).apply();
                // 等 Cookie 真正删完再跳登录页，避免旧 Cookie 与新登录写 Cookie 竞争
                cm.removeAllCookies(new android.webkit.ValueCallback<Boolean>() {
                    @Override
                    public void onReceiveValue(Boolean value) {
                        runOnUiThread(() -> {
                            try {
                                cm.flush();
                            } catch (Throwable ignored) {
                            }
                            if (wasMcloud) {
                                CloudAccounts.openMcloudFresh(SettingsActivity.this);
                                return;
                            }
                            finishAffinity();
                            android.content.Intent intent = new android.content.Intent(
                                    SettingsActivity.this, LoginActivity.class);
                            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
                            startActivity(intent);
                            overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
                        });
                    }
                });
            } catch (Exception ignored) {
                // 极端失败也至少回登录页
                if (wasMcloud) {
                    CloudAccounts.openMcloudFresh(SettingsActivity.this);
                    return;
                }
                finishAffinity();
                android.content.Intent intent = new android.content.Intent(SettingsActivity.this, LoginActivity.class);
                intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                        | android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK);
                startActivity(intent);
                overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
            }
        })));
        // 设置项会越加越多，必须能滚动，否则底部的清理按钮和退出登录点不到
        page.addView(root, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        setContentView(page);
        refresh();
        if (getIntent().getBooleanExtra("autoOrganize", false)) {
            page.postDelayed(this::confirmCloudOrganize, 350);
        }
    }

    private static long sizeByExt(File dir, String ext) {
        long total = 0L;
        File[] kids = dir.listFiles();
        if (kids == null) {
            return 0L;
        }
        for (File kid : kids) {
            if (kid.isFile() && kid.getName().endsWith(ext)) {
                total += kid.length();
            }
        }
        return total;
    }

    private static int countByExt(File dir, String ext) {
        int n = 0;
        File[] kids = dir.listFiles();
        if (kids == null) {
            return 0;
        }
        for (File kid : kids) {
            if (kid.isFile() && kid.getName().endsWith(ext)) {
                n++;
            }
        }
        return n;
    }

    private static void deleteByExt(File dir, String ext) {
        File[] kids = dir.listFiles();
        if (kids == null) {
            return;
        }
        for (File kid : kids) {
            if (kid.isFile() && kid.getName().endsWith(ext)) {
                kid.delete();
            }
        }
    }

    private void updateDeletedDesc() {
        if (deletedDesc == null) {
            return;
        }
        int count = Deleted.list().size();
        deletedDesc.setText(count == 0
                ? "没有已从曲库删除的歌曲"
                : "已删除 " + count + " 首 · 点击查看名单，可恢复到曲库");
    }

    private void updateDownloadedDesc() {
        if (downloadedDesc == null) {
            return;
        }
        java.util.List<Song> songs = AudioCache.downloadedSongs(this);
        long bytes = 0L;
        for (int i = 0; i < songs.size(); i++) {
            File f = AudioCache.downloadFile(this, songs.get(i));
            if (f != null) {
                bytes += f.length();
            }
        }
        downloadedDesc.setText(songs.isEmpty()
                ? "没有已从曲库下载的歌曲"
                : "已下载 " + songs.size() + " 首 · " + CacheClean.human(bytes) + " · 点击查看列表");
    }

    @Override
    protected void onResume() {
        super.onResume();
        Deleted.load(this);
        updateDeletedDesc();
        updateDownloadedDesc();
        updateOnlineSummary();
        updateCloudOrganizeDesc();
    }

    @Override
    public void finish() {
        super.finish();
        if (!skipFinishAnim) {
            overridePendingTransition(R.anim.page_in_left, R.anim.page_out_right);
        }
        skipFinishAnim = false;
    }
    private void refresh() {
        File files = getFilesDir();
        // 歌词/封面按账号分目录，统计当前账号；其它缓存全局
        File meta = AccountScope.metaDir(this);
        File cover = AccountScope.coverDir(this);
        long web = CacheClean.dirSize(getCacheDir()) + CacheClean.dirSize(getCodeCacheDir());
        long lyric = sizeByExt(meta, ".lrc");
        int lyricCount = countByExt(meta, ".lrc");
        long covers = sizeByExt(meta, ".img") + CacheClean.dirSize(cover);
        int coverCount = countByExt(meta, ".img") + CacheClean.fileCount(cover);
        File audioDir = new File(files, "audio");
        long audio = CacheClean.dirSize(audioDir);
        int audioCount = CacheClean.fileCount(audioDir);
        File downloadDir = new File(files, "download");
        long download = CacheClean.dirSize(downloadDir);
        int downloadCount = CacheClean.fileCount(downloadDir);
        stats.setText("网页缓存（WebView）" + CacheClean.human(web)
                + "\n\n歌词缓存  " + lyricCount + " 个文件  " + CacheClean.human(lyric)
                + "\n封面缓存  " + coverCount + " 个文件  " + CacheClean.human(covers)
                + "\n歌曲缓存（上限 " + AudioCache.limitMb(this) + "MB，自动淘汰最旧）  " + audioCount + " 个文件  " + CacheClean.human(audio)
                + "\n下载缓存（手动下载，不自动清理）  " + downloadCount + " 个文件  " + CacheClean.human(download)
                + "\n诊断日志（4MB）  " + CacheClean.human(
                        new File(files, "diag.log").length() + new File(files, "diag.log.1").length())
                + "\n\n合计  " + CacheClean.human(web + lyric + covers + audio + download));
    }

    private void syncFavoritesNow() {
        android.widget.Toast.makeText(this, "正在同步云端数据…", android.widget.Toast.LENGTH_SHORT).show();
        FavoritesSync.requestManual(this, new FavoritesSync.Callback() {
            @Override
            public void onDone(boolean ok, String message) {
                if (isFinishing() || isDestroyed()) {
                    return;
                }
                ThemeKit.dialog(SettingsActivity.this)
                        .setTitle(ok ? "云端同步完成" : "云端同步未完成")
                        .setMessage(message)
                        .setPositiveButton("知道了", null)
                        .show();
            }
        });
    }

    private void exportDiagnostics() {
        android.widget.Toast.makeText(this, "正在导出日志…", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final LogExport.Result result = LogExport.export(this);
            runOnUiThread(() -> showExportResult(result));
        }, "diag-export").start();
    }

/** 自定义歌曲缓存上限（MB）；确定后保存并自动重启 App 生效。 */

private void showCacheLimitDialog() {
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setText(String.valueOf(AudioCache.limitMb(this)));
        input.setSelectAllOnFocus(true);
        input.setHint("默认 150");
        input.setTextSize(18);
        input.setPadding(dp(22), dp(12), dp(22), dp(12));
        final AlertDialog dialog = ThemeKit.dialog(this)
                .setTitle("歌曲缓存上限（MB）")
                .setMessage("请输入 " + AudioCache.MIN_LIMIT_MB + "–" + AudioCache.MAX_LIMIT_MB
                        + " MB；点击“确定”后保存并自动重启 App 生效。\n\n"
                        + "留空=默认 150MB。只打开“预加载歌曲”开关、不设置时，默认上限 150MB。上限按 files/audio 实际占用计（含当前播放和 .part）；手动下载的歌曲单独存放，不参与这个滚动上限。")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", null)
                .create();
        dialog.setOnShowListener(dlg -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String raw = input.getText() == null ? "" : input.getText().toString().trim();
                    int mb;
                    if (raw.length() == 0) {
                        mb = AudioCache.DEFAULT_LIMIT_MB;
                    } else {
                        try {
                            mb = Integer.parseInt(raw);
                        } catch (Exception e) {
                            mb = -1;
                        }
                    }
                    if (mb < AudioCache.MIN_LIMIT_MB || mb > AudioCache.MAX_LIMIT_MB) {
                        // 保留弹窗和输入，不丢上下文
                        input.setError("请输入 " + AudioCache.MIN_LIMIT_MB + "–"
                                + AudioCache.MAX_LIMIT_MB + " 之间的数字（MB）");
                        input.requestFocus();
                        return;
                    }
                    AudioCache.setLimitMb(this, mb);
                    try {
                        PlayerService.stopNow(); // 先停播，再按新上限清理；避免 trim 删正在播放的缓存
                        AudioCache.trim(this);
                    } catch (Throwable ignored) {
                    }
                    Diag.log(this, "cache limit set " + mb + "MB, restart app");
                    android.widget.Toast.makeText(this, "已保存：" + mb + " MB，正在重启 App…",
                            android.widget.Toast.LENGTH_SHORT).show();
                    dialog.dismiss();
                    restartAppForCacheLimit();
                }));
        dialog.show();
    }

    /** 保存新上限后自动重启 App：清空任务栈并重新打开主页（新上限从启动即生效）。 */
    private void restartAppForCacheLimit() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                startActivity(launch);
                overridePendingTransition(R.anim.fade_fast_in, R.anim.fade_fast_out);
            }
        } catch (Throwable ignored) {
        }
        skipFinishAnim = true;
        finish();
    }

    private void showExportResult(final LogExport.Result result) {
        if (isFinishing() || isDestroyed()) {
            return;
        }
        if (result == null || !result.ok) {
            ThemeKit.dialog(this)
                    .setTitle("导出失败")
                    .setMessage(result == null || result.error == null ? "未知错误" : result.error)
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        Diag.log(this, "log export " + result.fileName + " " + result.bytes + "B");
        ThemeKit.dialog(this)
                .setTitle("诊断日志已导出")
                .setMessage("保存位置：\n" + result.path
                        + "\n\n文件：" + result.fileName + "（" + CacheClean.human(result.bytes) + "）"
                        + "\n\n点“分享”可直接发到微信 / QQ / 邮箱，也可以到文件管理器按上面的路径找到文件发送。")
                .setPositiveButton("分享", (d, w) -> LogExport.share(this, result))
                .setNeutralButton("复制路径", (d, w) -> copyToClipboard(result.path))
                .setNegativeButton("关闭", null)
                .show();
    }

    // ------------------------------------------------------------------
    // 第二版：在线音乐源（连接）管理、在线音质、连接测试
    // ------------------------------------------------------------------

    /** 9.19.17：设置页最前面的「云盘账号」区：天翼云盘 / 移动云盘两个按钮并排、二选一、互相独立。 */
    private void addCloudAccountSwitch(LinearLayout root) {
        // 9.19.16：云盘账号二选一（天翼云盘 / 中国移动云盘），两个入口并排放在一起，彼此独立。
        final boolean mcloudActive = CloudAccounts.isMcloud(this);
        TextView accountTitle = new TextView(this);
        accountTitle.setText("云盘账号（二选一 · 互相独立）");
        accountTitle.setTextColor(ThemeKit.sub(this));
        accountTitle.setTextSize(12);
        accountTitle.setPadding(dp(4), dp(6), dp(4), dp(2));
        root.addView(accountTitle);
        LinearLayout accountRow = new LinearLayout(this);
        accountRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView tianyiAccBtn = glassButton(mcloudActive ? "天翼云盘" : "天翼云盘（当前）", false, v -> {
            if (!CloudAccounts.isMcloud(SettingsActivity.this)) {
                android.widget.Toast.makeText(SettingsActivity.this, "当前使用天翼云盘", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            ThemeKit.dialog(SettingsActivity.this).setTitle("切换到天翼云盘？")
                    .setMessage("两个云盘账号互相独立，同一时间只使用一个：\n• 切换只改变当前使用的账号，不再清除移动云盘授权或天翼网页登录态，来回切换无需重新登录。\n• 曲库、收藏/歌词同步和本机工作状态仍按当前账号隔离；不会混用或删除云盘文件。\n• 如需真正退出某个账号，请用设置页的「退出登录」。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("切换到天翼云盘", (d, w) -> CloudAccounts.switchToTianyi(SettingsActivity.this, () -> {
                        if (CloudAccounts.hasTianyiLogin()) CloudAccounts.openMainFresh(SettingsActivity.this);
                        else CloudAccounts.openTianyiLoginFresh(SettingsActivity.this);
                    })).show();
        });
        TextView mcloudAccBtn = glassButton(mcloudActive ? "移动云盘（当前）" : "移动云盘", false, v -> {
            if (CloudAccounts.isMcloud(SettingsActivity.this)) {
                startActivity(new Intent(SettingsActivity.this, McloudActivity.class));
                overridePendingTransition(R.anim.page_in_right, R.anim.page_out_left);
                return;
            }
            ThemeKit.dialog(SettingsActivity.this).setTitle("切换到移动云盘？")
                    .setMessage("两个云盘账号互相独立，同一时间只使用一个：\n• 切换只改变当前使用的账号，不再退出天翼云盘登录或清除移动云盘授权，来回切换无需重新登录。\n• 曲库、收藏/歌词同步和本机工作状态仍按当前账号隔离；不会混入对方的收藏/曲库，也不会删除云盘文件。\n• 如需真正退出某个账号，请用设置页的「退出登录」。")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("切换到移动云盘", (d, w) -> CloudAccounts.switchToMcloud(SettingsActivity.this, () -> {
                        if (McloudClient.hasAuth(SettingsActivity.this)) CloudAccounts.openMainFresh(SettingsActivity.this);
                        else CloudAccounts.openMcloudFresh(SettingsActivity.this);
                    })).show();
        });
        LinearLayout.LayoutParams alp1 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        alp1.topMargin = dp(4);
        accountRow.addView(tianyiAccBtn, alp1);
        LinearLayout.LayoutParams alp2 = new LinearLayout.LayoutParams(0, dp(44), 1f);
        alp2.leftMargin = dp(8);
        alp2.topMargin = dp(4);
        accountRow.addView(mcloudAccBtn, alp2);
        root.addView(accountRow);
        TextView mcloudHint = new TextView(this);
        mcloudHint.setText("两个云盘同一时间只能登录一个，切换时需确认并退出另一个；两边的登录态、曲库、收藏与缓存完全独立。天翼云盘沿用现有曲库/收藏同步；移动云盘用官方网页登录（手机号+验证码由官方页面处理）。");
        mcloudHint.setTextColor(ThemeKit.sub(this));
        mcloudHint.setTextSize(12);
        mcloudHint.setLineSpacing(dp(3), 1f);
        mcloudHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(mcloudHint);
        root.addView(mcloudHint);
    }

    private void updateOnlineSummary() {
        if (onlineSummary == null) {
            return;
        }
        java.util.ArrayList<OnlineSearch.Source> list = OnlineSearch.loadSources(this);
        if (list.isEmpty()) {
            onlineSummary.setText("在线连接：还没有添加。点下面「管理在线音乐源」添加。");
            return;
        }
        int on = 0;
        StringBuilder names = new StringBuilder();
        for (OnlineSearch.Source s : list) {
            if (!s.enabled) continue;
            on++;
            if (names.length() < 75) {
                if (names.length() > 0) names.append("、");
                names.append(s.title());
            }
        }
        String text = "在线连接：" + on + " / " + list.size() + " 已启用";
        if (on > 0) {
            text += "：" + names + (names.length() >= 75 ? "…" : "");
        } else {
            text += "（全部停用；到「管理在线音乐源」里启用）";
        }
        onlineSummary.setText(text);
    }

    private android.widget.EditText onlineField(String hint, String value) {
        android.widget.EditText e = new android.widget.EditText(this);
        e.setHint(hint);
        e.setSingleLine(true);
        e.setTextSize(14);
        e.setTextColor(ThemeKit.text(this));
        e.setHintTextColor(ThemeKit.sub(this));
        if (value != null) e.setText(value);
        return e;
    }

    private void showOnlineSourcesDialog() {
        final java.util.ArrayList<OnlineSearch.Source> list = OnlineSearch.loadSources(this);
        final boolean[] allOn = new boolean[]{true};
        for (OnlineSearch.Source s : list) if (!s.enabled) allOn[0] = false;
        final android.widget.BaseAdapter adapter = new android.widget.BaseAdapter() {
            @Override
            public int getCount() {
                return list.size() + 1;
            }

            @Override
            public Object getItem(int position) {
                return position >= 0 && position < list.size() ? list.get(position) : null;
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, android.view.ViewGroup parent) {
                TextView tv;
                if (convertView instanceof TextView) {
                    tv = (TextView) convertView;
                } else {
                    tv = new TextView(SettingsActivity.this);
                    tv.setTextSize(16);
                    tv.setTextColor(ThemeKit.text(SettingsActivity.this));
                    tv.setPadding(dp(24), dp(12), dp(20), dp(12));
                    tv.setLineSpacing(dp(2), 1f);
                }
                if (position >= list.size()) {
                    tv.setText("＋ 添加在线连接…");
                } else {
                    OnlineSearch.Source s = list.get(position);
                    String tail = s.isFlac() ? "flac 聚合"
                            : (s.isLx() ? (s.isLocalLx() ? "LX 音源 · 本地文本" : "LX Music 自定义音源脚本")
                            : ("GD API · " + (s.gdSource == null ? "" : s.gdSource)));
                    tv.setText((s.enabled ? "● " : "○ ") + s.title() + " · " + tail);
                }
                return tv;
            }
        };
        final AlertDialog dialog = ThemeKit.dialog(this)
                .setTitle("在线音乐源（点击一项即可编辑）")
                .setAdapter(adapter, null)
                .setNegativeButton(allOn[0] ? "全不选" : "全选", null)
                .setPositiveButton("确认", (d, w) -> {
                    // 只有点“确认”才落盘；全选/全不选只切换当前列表的勾选状态，可反复来回切换。
                    OnlineSearch.saveSources(SettingsActivity.this, list);
                    updateOnlineSummary();
                })
                .create();
        dialog.setOnShowListener(d -> {
            final android.widget.Button toggle = dialog.getButton(android.content.DialogInterface.BUTTON_NEGATIVE);
            toggle.setOnClickListener(v -> {
                boolean target = !allOn[0];
                for (OnlineSearch.Source s : list) s.enabled = target;
                allOn[0] = target;
                adapter.notifyDataSetChanged();
                // 同播放/暂停切换：全选后按钮变“全不选”，再点变回“全选”，不关闭对话框。
                toggle.setText(target ? "全不选" : "全选");
            });
            dialog.getListView().setOnItemClickListener((parent, view, position, id) -> {
                dialog.dismiss();
                if (position == list.size()) showOnlineSourceEditor(null);
                else showOnlineSourceEditor(list.get(position));
            });
        });
        dialog.show();
    }

    private void showOnlineSourceEditor(final OnlineSearch.Source editing) {
        final boolean isNew = editing == null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        TextView typeLabel = new TextView(this);
        typeLabel.setText("类型");
        typeLabel.setTextColor(ThemeKit.sub(this));
        typeLabel.setTextSize(12);
        box.addView(typeLabel);

        final android.widget.RadioGroup rg = new android.widget.RadioGroup(this);
        rg.setOrientation(android.widget.RadioGroup.VERTICAL);
        final android.widget.RadioButton rbGd = new android.widget.RadioButton(this);
        rbGd.setId(View.generateViewId());
        rbGd.setText("GD音乐台 / 兼容 API（需填 source）");
        rbGd.setTextColor(ThemeKit.text(this));
        final android.widget.RadioButton rbFlac = new android.widget.RadioButton(this);
        rbFlac.setId(View.generateViewId());
        rbFlac.setText("酷我聚合 / flac.music.hi.cn 兼容接口");
        rbFlac.setTextColor(ThemeKit.text(this));
        final android.widget.RadioButton rbLx = new android.widget.RadioButton(this);
        rbLx.setId(View.generateViewId());
        rbLx.setText("LX Music 自定义音源脚本（.js 网址，或直接导入文本）");
        rbLx.setTextColor(ThemeKit.text(this));
        rg.addView(rbGd);
        rg.addView(rbFlac);
        rg.addView(rbLx);
        if (!isNew && editing.isLx()) {
            rbLx.setChecked(true);
        } else if (isNew || !editing.isFlac()) {
            rbGd.setChecked(true);
        } else {
            rbFlac.setChecked(true);
        }
        box.addView(rg);

        final android.widget.EditText name = onlineField("名称（显示在结果来源）", isNew ? "" : editing.name);
        final android.widget.EditText base = onlineField("接口地址（完整 URL）",
                isNew ? "" : (editing.isLocalLx() ? "" : editing.baseUrl));
        final android.widget.EditText source = onlineField("GD 子源 source（如 netease / joox）",
                isNew ? "netease" : editing.gdSource);
        final android.widget.EditText token = onlineField("可选 Token（Authorization: Bearer）",
                isNew ? "" : editing.token);
        final android.widget.CheckBox enabled = new android.widget.CheckBox(this);
        enabled.setText("启用这个连接");
        enabled.setTextColor(ThemeKit.text(this));
        enabled.setChecked(isNew || editing.enabled);

        // 9.19.15：LX 音源支持直接粘贴/导入脚本文本（txt/js 均可），不再强制要求 .js 网址。
        final LinearLayout lxBox = new LinearLayout(this);
        lxBox.setOrientation(LinearLayout.VERTICAL);
        lxBox.setPadding(0, dp(2), 0, dp(2));
        TextView lxLabel = new TextView(this);
        lxLabel.setText("LX 脚本文本（可直接粘贴源码，或导入 .txt / .js 文本文件）");
        lxLabel.setTextColor(ThemeKit.sub(this));
        lxLabel.setTextSize(12);
        lxBox.addView(lxLabel);
        final android.widget.EditText script = new android.widget.EditText(this);
        script.setHint("在这里粘贴 LX Music 音源脚本文本…");
        script.setSingleLine(false);
        script.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        script.setGravity(Gravity.TOP | Gravity.START);
        script.setHorizontallyScrolling(false);
        script.setTextSize(12);
        script.setMinLines(4);
        script.setMaxLines(10);
        script.setVerticalScrollBarEnabled(true);
        script.setTextColor(ThemeKit.text(this));
        script.setHintTextColor(ThemeKit.sub(this));
        script.setPadding(dp(8), dp(6), dp(8), dp(6));
        lxBox.addView(script);
        final TextView lxInfo = new TextView(this);
        lxInfo.setTextColor(ThemeKit.sub(this));
        lxInfo.setTextSize(12);
        lxInfo.setLineSpacing(dp(2), 1f);
        lxInfo.setPadding(dp(2), dp(4), dp(2), 0);
        boolean hasLocalText = false;
        if (!isNew && editing.isLocalLx()) {
            try {
                String savedText = LxScriptStore.read(this, editing.baseUrl);
                script.setText(savedText);
                hasLocalText = true;
                lxInfo.setText("当前：本地文本（" + savedText.length() + " 字符）。修改后点「保存」生效；"
                        + "清空文本并填写上面的 .js 网址可改回网址方式。");
            } catch (Exception e) {
                lxInfo.setText("当前本地文本读取失败：" + OnlineSearch.shortMessage(e) + "；请重新导入或粘贴文本。");
            }
        }
        if (!hasLocalText && (isNew || !editing.isLocalLx())) {
            lxInfo.setText("文本只保存在本机，不需要网址；脚本文本与「接口地址」二选一，填了文本时优先用文本。");
        }
        lxBox.addView(lxInfo);
        TextView lxPick = glassButton("从文件导入文本（.txt / .js）", false,
                v -> importLxScriptFile(script, lxInfo, name));
        lxBox.addView(lxPick);
        TextView lxPaste = glassButton("从剪贴板粘贴文本", false,
                v -> pasteLxScriptFromClipboard(script, lxInfo));
        lxBox.addView(lxPaste);
        TextView lxClear = glassButton("清空文本", false, v -> {
            script.setText("");
            lxInfo.setText("已清空本地文本；保存时将改用上面的脚本网址。");
        });
        lxBox.addView(lxClear);
        lxBox.setVisibility(rbLx.isChecked() ? View.VISIBLE : View.GONE);

        source.setVisibility(rbGd.isChecked() ? View.VISIBLE : View.GONE);
        token.setVisibility(rbLx.isChecked() ? View.GONE : View.VISIBLE);
        rg.setOnCheckedChangeListener((group, checkedId) ->
        {
            source.setVisibility(checkedId == rbGd.getId() ? View.VISIBLE : View.GONE);
            token.setVisibility(checkedId == rbLx.getId() ? View.GONE : View.VISIBLE);
            lxBox.setVisibility(checkedId == rbLx.getId() ? View.VISIBLE : View.GONE);
        });

        box.addView(name);
        box.addView(base);
        box.addView(lxBox);
        box.addView(source);
        box.addView(token);
        box.addView(enabled);
        TextView tip = new TextView(this);
        tip.setText("接口地址可填任意同协议实现的镜像/自建地址。Token 仅作为 Authorization: Bearer 发送；不需要就留空。"
                + "GD 连接可添加多个（例如同一地址分别配 netease、joox），也可以只启用其中一个。"
                + "LX 连接可填 .js 脚本网址；若脚本是 .txt 文本或手里只有源码，直接在「LX 脚本文本」里粘贴或导入 .txt / .js 文件即可。"
                + "脚本由你自行选择添加，默认不内置。");
        tip.setTextColor(ThemeKit.sub(this));
        tip.setTextSize(12);
        tip.setLineSpacing(dp(2), 1f);
        tip.setPadding(0, dp(4), 0, 0);
        box.addView(tip);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);

        AlertDialog.Builder b = ThemeKit.dialog(this)
                .setTitle(isNew ? "添加在线连接" : "编辑在线连接")
                .setView(scroll)
                .setNegativeButton("取消", null)
                .setPositiveButton("保存", null);
        if (!isNew) b.setNeutralButton("删除", null);
        final AlertDialog dlg = b.create();
        onlineEditorDialog = dlg;
        dlg.setOnShowListener(x -> {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String url = base.getText() == null ? "" : base.getText().toString().trim();
                boolean isGd = rbGd.isChecked();
                boolean isLx = rbLx.isChecked();
                String gdSource = source.getText() == null ? "" : source.getText().toString().trim();
                if (isGd && gdSource.length() == 0) {
                    source.setError("GD API 需要 source（如 netease / joox）");
                    source.requestFocus();
                    return;
                }
                String scriptRaw = script.getText() == null ? "" : script.getText().toString();
                boolean useLocalText = isLx && scriptRaw.trim().length() > 0;
                if (!useLocalText) {
                    if (url.length() == 0) {
                        base.setError(isLx ? "请填写脚本 .js 网址，或在上方粘贴 / 导入脚本文本" : "请填写接口地址");
                        base.requestFocus();
                        return;
                    }
                    if (isLx && LxScriptStore.isLocalRef(url)) {
                        base.setError("请填写 http(s) 脚本网址，或在上方导入脚本文本");
                        base.requestFocus();
                        return;
                    }
                    if (!url.matches("(?i)^https?://.*")) {
                        url = "https://" + url;
                    }
                }
                String nsId = isNew ? OnlineSearch.newSourceId() : editing.id;
                String localRef = null;
                if (useLocalText) {
                    try {
                        localRef = LxScriptStore.save(SettingsActivity.this, nsId, scriptRaw);
                    } catch (Exception ex) {
                        String msg = OnlineSearch.shortMessage(ex);
                        lxInfo.setText("保存本地文本失败：" + msg);
                        script.setError(msg);
                        script.requestFocus();
                        return;
                    }
                }
                OnlineSearch.Source ns = new OnlineSearch.Source();
                ns.id = nsId;
                String nm = name.getText() == null ? "" : name.getText().toString().trim();
                ns.name = nm.length() > 0 ? nm : (isGd ? "GD音乐台" : (isLx ? "LX 音源" : "酷我聚合"));
                ns.type = isGd ? "gd" : (isLx ? "lx" : "flac");
                ns.baseUrl = useLocalText ? localRef : url;
                ns.gdSource = isGd ? (gdSource.length() > 0 ? gdSource : "netease") : "";
                ns.token = (isLx || token.getText() == null) ? "" : token.getText().toString().trim();
                ns.enabled = enabled.isChecked();
                java.util.ArrayList<OnlineSearch.Source> all = OnlineSearch.loadSources(SettingsActivity.this);
                int replace = -1;
                if (!isNew) {
                    for (int i = 0; i < all.size(); i++) {
                        if (editing.id.equals(all.get(i).id)) {
                            replace = i;
                            break;
                        }
                    }
                }
                if (replace >= 0) all.set(replace, ns); else all.add(ns);
                OnlineSearch.saveSources(SettingsActivity.this, all);
                // 原本地文本源改成网址或其它类型后，清掉不再被引用的私有脚本文件。
                if (!isNew && editing.isLocalLx() && !ns.isLocalLx()) {
                    LxScriptStore.delete(SettingsActivity.this, editing.id);
                }
                updateOnlineSummary();
                dlg.dismiss();
                showOnlineSourcesDialog();
            });
            if (!isNew) {
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v ->
                        ThemeKit.dialog(SettingsActivity.this)
                                .setTitle("删除在线连接")
                                .setMessage("删除「" + editing.title() + "」？")
                                .setNegativeButton("取消", null)
                                .setPositiveButton("删除", (dd, ww) -> {
                                    java.util.ArrayList<OnlineSearch.Source> all =
                                            OnlineSearch.loadSources(SettingsActivity.this);
                                    for (int i = all.size() - 1; i >= 0; i--) {
                                        if (editing.id.equals(all.get(i).id)) all.remove(i);
                                    }
                                    OnlineSearch.saveSources(SettingsActivity.this, all);
                                    if (editing.isLocalLx()) {
                                        LxScriptStore.delete(SettingsActivity.this, editing.id);
                                    }
                                    updateOnlineSummary();
                                    dlg.dismiss();
                                    showOnlineSourcesDialog();
                                }).show());
            }
        });
        dlg.show();
    }

    /** 打开系统文件选择器，把选中的 .txt / .js 文本读进当前 LX 编辑框（不立即保存）。 */
    private void importLxScriptFile(final android.widget.EditText target, final TextView info,
                                    final android.widget.EditText nameField) {
        pendingScriptImport = (text, fileName) -> {
            target.setText(text);
            try {
                target.setSelection(0);
            } catch (Throwable ignored) {
            }
            String shown = fileName == null ? "" : fileName.trim();
            info.setText("已读取" + (shown.length() == 0 ? "文本" : "「" + shown + "」") + "："
                    + text.length() + " 字符，点「保存」生效。");
            try {
                if (nameField != null && (nameField.getText() == null
                        || nameField.getText().toString().trim().length() == 0)) {
                    String nm = shown;
                    int dot = nm.lastIndexOf('.');
                    if (dot > 0) nm = nm.substring(0, dot);
                    nm = nm.trim();
                    if (nm.length() > 0 && nm.length() <= 40) nameField.setText(nm);
                }
            } catch (Throwable ignored) {
            }
        };
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "text/plain", "text/javascript", "application/javascript", "application/x-javascript",
                "text/x-javascript", "application/octet-stream"});
        try {
            startActivityForResult(i, REQ_LX_SCRIPT_FILE);
        } catch (Throwable e) {
            pendingScriptImport = null;
            android.widget.Toast.makeText(this, "没有可用的文件选择器：" + OnlineSearch.shortMessage(e),
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == REQ_LX_SCRIPT_FILE) {
            final ScriptTextReceiver receiver = pendingScriptImport;
            pendingScriptImport = null;
            if (resultCode != RESULT_OK || data == null || data.getData() == null) {
                return;
            }
            if (receiver == null) {
                android.widget.Toast.makeText(this, "页面已刷新，请重新点「从文件导入文本」",
                        android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            final android.net.Uri uri = data.getData();
            final String[] fileName = new String[]{""};
            try {
                android.database.Cursor cur = getContentResolver().query(uri, null, null, null, null);
                if (cur != null) {
                    try {
                        if (cur.moveToFirst()) {
                            int idx = cur.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                            if (idx >= 0) {
                                String v = cur.getString(idx);
                                if (v != null) fileName[0] = v;
                            }
                        }
                    } finally {
                        cur.close();
                    }
                }
            } catch (Throwable ignored) {
            }
            new Thread(() -> {
                String text = null;
                String err = null;
                try (java.io.InputStream in = getContentResolver().openInputStream(uri)) {
                    text = LxScriptStore.readText(in);
                } catch (Throwable t) {
                    err = OnlineSearch.shortMessage(t);
                }
                final String fText = text;
                final String fErr = err;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (fText == null) {
                        android.widget.Toast.makeText(SettingsActivity.this,
                                "读取文本失败：" + (fErr == null ? "文件为空" : fErr),
                                android.widget.Toast.LENGTH_LONG).show();
                        return;
                    }
                    // 10.2.13：若导入的是“音源名称 + 链接”目录，不再当 JS 脚本塞进文本框；自动解析成多个 LX 连接。
                    java.util.ArrayList<OnlineSearch.Source> catalog = LxSourceCatalog.parse(fText);
                    if (!catalog.isEmpty()) {
                        java.util.ArrayList<OnlineSearch.Source> all = OnlineSearch.loadSources(SettingsActivity.this);
                        int before = all.size();
                        int added = LxSourceCatalog.mergeInto(all, catalog);
                        if (added > 0) OnlineSearch.saveSources(SettingsActivity.this, all);
                        if (onlineEditorDialog != null && onlineEditorDialog.isShowing()) onlineEditorDialog.dismiss();
                        updateOnlineSummary();
                        int on = 0;
                        StringBuilder names = new StringBuilder();
                        for (OnlineSearch.Source s : all) if (s.enabled) {
                            on++;
                            if (names.length() > 0) names.append("、");
                            names.append(s.name);
                        }
                        android.widget.Toast.makeText(SettingsActivity.this,
                                "识别为音源链接目录：新增 " + added + " 个（原有 " + before + " 个）；当前已启用 " + on
                                        + " 个：" + names + "。其余已保存但默认停用，可在管理在线源里开启。",
                                android.widget.Toast.LENGTH_LONG).show();
                        showOnlineSourcesDialog();
                        Diag.log(SettingsActivity.this, "lx source catalog imported entries=" + catalog.size()
                                + " added=" + added + " enabled=" + on);
                    } else {
                        receiver.onScriptText(fText, fileName[0]);
                        // 只记录字符数，不把脚本内容写进诊断日志。
                        Diag.log(SettingsActivity.this, "lx script text file loaded chars=" + fText.length());
                    }
                });
            }, "lx-script-import").start();
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    /** 从系统剪贴板取纯文本放进 LX 编辑框（只在点按钮时读取一次）。 */
    private void pasteLxScriptFromClipboard(final android.widget.EditText target, final TextView info) {
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) {
                android.widget.Toast.makeText(this, "剪贴板里没有文本", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            android.content.ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) {
                android.widget.Toast.makeText(this, "剪贴板里没有文本", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            String text = cs == null ? "" : cs.toString();
            if (text.length() > 0 && text.charAt(0) == '\uFEFF') {
                text = text.substring(1);
            }
            if (text.trim().length() == 0) {
                android.widget.Toast.makeText(this, "剪贴板里没有文本", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if ((long) text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > LxScriptStore.MAX_BYTES) {
                android.widget.Toast.makeText(this, "剪贴板文本过大（上限 4MB）", android.widget.Toast.LENGTH_LONG).show();
                return;
            }
            target.setText(text);
            try {
                target.setSelection(0);
            } catch (Throwable ignored) {
            }
            info.setText("已粘贴剪贴板文本：" + text.length() + " 字符，点「保存」生效。");
        } catch (Throwable t) {
            android.widget.Toast.makeText(this, "读取剪贴板失败：" + OnlineSearch.shortMessage(t),
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void showOnlineQualityDialog() {
        String[] labels = {
                "无损优先：FLAC → 320K → 128K",
                "320K MP3 优先",
                "最小体积：128K 优先"
        };
        int cur = OnlineSearch.qualityMode(this);
        if (cur < 0 || cur >= labels.length) cur = 0;
        ThemeKit.dialog(this)
                .setTitle("在线歌曲默认音质")
                .setSingleChoiceItems(labels, cur, (d, which) -> {
                    OnlineSearch.setQualityMode(SettingsActivity.this, which);
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void runOnlineConnectionTest() {
        android.widget.Toast.makeText(this, "正在测试已启用的在线连接…", android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final String msg = OnlineSearch.testConnections(getApplicationContext());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                ThemeKit.dialog(SettingsActivity.this)
                        .setTitle("在线连接测试")
                        .setMessage(msg == null || msg.length() == 0 ? "没有启用的连接。" : msg)
                        .setPositiveButton("知道了", null)
                        .show();
            });
        }, "online-conn-test").start();
    }

    // ------------------------------------------------------------------
    // 第二版：云盘整理（同盘 MOVE → 保 fileId → 切单目录扫描）
    // ------------------------------------------------------------------

    private void updateCloudOrganizeDesc() {
        if (cloudOrganizeDesc == null) return;
        long[] st = CloudDrive.librarySummary(this);
        boolean mc = CloudAccounts.isMcloud(this);
        String count = st[0] > 0 ? st[0] + " 首 · " + OnlineSearch.prettyBytes(st[1]) : "还没有曲库（先回主页扫描）";
        if (mc) {
            cloudOrganizeDesc.setText("当前账号：移动云盘（扫描根目录及子目录）\n本机曲库：" + count);
            if (cloudOrganizeToggle != null) {
                cloudOrganizeToggle.setText("云盘整理：移动到 /云盘音乐（不删除文件）");
            }
            return;
        }
        String rootId = CloudDrive.scanRootId(this);
        String rootName = CloudDrive.scanRootName(this);
        String scope = "-11".equals(rootId)
                ? "云盘根目录（全盘）"
                : "/" + (rootName.startsWith("/") ? rootName.substring(1) : rootName);
        cloudOrganizeDesc.setText("当前扫描范围：" + scope + "\n本机曲库：" + count);
        if (cloudOrganizeToggle != null) {
            cloudOrganizeToggle.setText("-11".equals(rootId)
                    ? "云盘整理：收拢到 /云盘音乐（同盘移动）"
                    : "恢复全盘扫描（只改扫描范围，不移动文件）");
        }
    }

    /** 同一个按钮随扫描范围来回切换：全盘 → 云盘整理；/云盘音乐 → 恢复全盘扫描。 */
    private void onCloudOrganizeToggle() {
        if (migrating) {
            android.widget.Toast.makeText(this, "正在整理中，请稍候…", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        if (CloudAccounts.isMcloud(this)) {
            confirmCloudOrganize();
            return;
        }
        if ("-11".equals(CloudDrive.scanRootId(this))) {
            confirmCloudOrganize();
        } else {
            confirmRestoreFullScan();
        }
    }

    private void confirmRestoreFullScan() {
        ThemeKit.dialog(this)
                .setTitle("恢复全盘扫描")
                .setMessage("将扫描范围切回云盘根目录（全盘），不移动或删除任何文件。\n\n"
                        + "返回主页后会按全盘范围重新扫描一次；想再收拢到 /云盘音乐，到时再点同一个按钮即可。")
                .setNegativeButton("取消", null)
                .setPositiveButton("恢复全盘扫描", (d, w) -> {
                    CloudDrive.setScanRoot(this, "-11", "");
                    MainActivity.libraryNeedsReload = true;
                    MainActivity.rescanAfterResume = true;
                    updateCloudOrganizeDesc();
                    android.widget.Toast.makeText(this, "已切回全盘扫描，返回主页将重新扫描…",
                            android.widget.Toast.LENGTH_LONG).show();
                })
                .show();
    }

    private void confirmCloudOrganize() {
        if (migrating) {
            android.widget.Toast.makeText(this, "正在整理中，请稍候…", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean mcloud = CloudAccounts.isMcloud(this);
        String cookie = mcloud ? "" : CloudDrive.cloudCookie();
        if (mcloud ? !McloudClient.hasAuth(this) : (cookie == null || cookie.length() == 0)) {
            android.widget.Toast.makeText(this, mcloud ? "请先登录移动云盘" : "请先登录天翼云盘", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        long[] st = CloudDrive.librarySummary(this);
        if (st[0] <= 0) {
            android.widget.Toast.makeText(this, "本机曲库为空：请先回主页扫描一次", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        String msg = "将把本机曲库 " + st[0] + " 首（约 " + OnlineSearch.prettyBytes(st[1])
                + "）同盘 MOVE 到根目录 /云盘音乐。\n\n"
                + "• 同名同大小 → 直接替换目标里的旧同名文件（不再产生 (2)、(3) 后缀）；\n"
                + "• 同名但大小不同 → 保留两版，自动加 (2)、(3)…；\n"
                + "• 其余文件不删除，旧目录保留；\n"
                + "• 根目录的共享收藏名单不移动；\n"
                + "• 只有全部核对通过才把扫描范围切到 /云盘音乐；\n"
                + "• 中途失败不会切换扫描范围，可以回来再点整理继续（幂等）。\n\n"
                + (mcloud ? "当前账号：移动云盘（只移动/重名改名，不删除任何云端文件）"
                : "当前扫描范围：" + CloudDrive.scanRootName(this));
        ThemeKit.dialog(this)
                .setTitle("云盘整理")
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("开始整理", (d, w) -> startCloudOrganize())
                .show();
    }

    private void startCloudOrganize() {
        if (migrating) return;
        migrating = true;
        try {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } catch (Throwable ignored) {
        }
        final android.app.ProgressDialog pd = new android.app.ProgressDialog(this, ThemeKit.dialogTheme(this));
        pd.setTitle("正在整理云盘");
        pd.setMessage("准备…");
        pd.setProgressStyle(android.app.ProgressDialog.STYLE_HORIZONTAL);
        pd.setMax(100);
        pd.setProgress(0);
        pd.setCancelable(false);
        pd.setCanceledOnTouchOutside(false);
        pd.show();
        new Thread(() -> {
            try {
                final boolean mcMode = CloudAccounts.isMcloud(getApplicationContext());
                final CloudDrive.Progress prog = new CloudDrive.Progress() {
                            @Override
                            public void onStage(final String message, final int percent) {
                                runOnUiThread(() -> {
                                    if (isFinishing() || isDestroyed()) return;
                                    pd.setMessage(message == null ? "" : message);
                                    pd.setProgress(Math.max(0, Math.min(100, percent)));
                                });
                            }
                        };
                final CloudDrive.MigrationResult r = mcMode
                        ? McloudOrganize.migrateAll(getApplicationContext(), prog)
                        : CloudDrive.migrateAll(getApplicationContext(), prog);
                runOnUiThread(() -> {
                    migrating = false;
                    try { getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); } catch (Throwable ignored) {}
                    if (!isFinishing() && !isDestroyed()) {
                        try { pd.dismiss(); } catch (Throwable ignored) {}
                        MainActivity.libraryNeedsReload = true;
                        MainActivity.rescanAfterResume = true;
                        updateCloudOrganizeDesc();
                        boolean mcNow = CloudAccounts.isMcloud(SettingsActivity.this);
                        String m = mcNow
                                ? ("共 " + r.total + " 首。\n已移动 " + r.moved + " 首；此前已在 /云盘音乐 "
                                + r.already + " 首；重名改名 " + r.renamed + " 首。\n\n"
                                + "移动云盘歌曲已整理到 /云盘音乐，未删除任何文件；返回主页后会重新扫描确认。")
                                : ("共 " + r.total + " 首。\n已移动 " + r.moved + " 首；此前已在目标目录 "
                                + r.already + " 首；同名同大小替换 " + r.replaced + " 首；重名不同大小改名 "
                                + r.renamed + " 首；同名同大小去重 " + r.skipped + " 首。\n\n"
                                + "扫描范围已切到 /云盘音乐；旧目录保留，共享收藏名单仍在根目录。\n"
                                + "返回主页后会自动按新范围重新扫描一次。");
                        ThemeKit.dialog(SettingsActivity.this)
                                .setTitle("云盘整理完成")
                                .setMessage(m)
                                .setCancelable(false)
                                .setPositiveButton("返回主页", (d, w) -> finish())
                                .show();
                    }
                });
            } catch (final Throwable t) {
                runOnUiThread(() -> {
                    migrating = false;
                    try { getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON); } catch (Throwable ignored) {}
                    if (!isFinishing() && !isDestroyed()) {
                        try { pd.dismiss(); } catch (Throwable ignored) {}
                        ThemeKit.dialog(SettingsActivity.this)
                                .setTitle("云盘整理未完成")
                                .setMessage(OnlineSearch.shortMessage(t)
                                        + "\n\n扫描范围没有切换；已移动/已改名的内容仍在云盘，不会丢歌。返回后再点一次整理可继续（幂等）。")
                                .setPositiveButton("知道了", null)
                                .show();
                        updateCloudOrganizeDesc();
                    }
                });
            }
        }, "cloud-organize").start();
    }

    private void copyToClipboard(String text) {
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("诊断日志路径", text));
                android.widget.Toast.makeText(this, "路径已复制", android.widget.Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable ignored) {
        }
    }

    private String versionText() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return "版本 " + info.versionName + "  (" + info.versionCode + ")";
        } catch (Exception e) {
            return "版本未知";
        }
    }

    private void confirm(String message, Runnable ok) {
        ThemeKit.dialog(this)
                .setMessage(message)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定", (d, w) -> ok.run())
                .show();
    }

    /** 说明文字受“显示设置提示”开关控制：记录到 hintViews 并立即应用当前可见性。 */
    private void rememberHint(View view) {
        if (view == null) {
            return;
        }
        view.setVisibility(hintsShown ? View.VISIBLE : View.GONE);
        hintViews.add(view);
    }

    private void applyHintsVisibility() {
        for (int i = 0; i < hintViews.size(); i++) {
            View view = hintViews.get(i);
            if (view != null) {
                view.setVisibility(hintsShown ? View.VISIBLE : View.GONE);
            }
        }
    }

    /** 玻璃胶囊按钮；danger=true 时文字用收藏红。 */
    private TextView glassButton(String label, boolean danger, View.OnClickListener click) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(15);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(danger ? ThemeKit.danger(this) : ThemeKit.text(this));
        tv.setBackground(Glass.pill(this, false));
        tv.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = dp(10);
        tv.setLayoutParams(lp);
        return tv;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
