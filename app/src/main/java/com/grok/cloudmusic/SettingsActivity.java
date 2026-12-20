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
    private boolean skipFinishAnim;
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

        // 第一项：显示设置提示（默认开启）。关闭后隐藏本页所有灰色说明文字，更清爽；
        // 偏好保存在 ui.settingsHints，下次打开设置仍然生效。
        hintsShown = getSharedPreferences("ui", MODE_PRIVATE).getBoolean("settingsHints", true);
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
        organizeHint.setText("去掉 [mqms2]、(1) 等后缀，纠正歌名/歌手顺序，屏蔽非音乐。同名统一按基础歌名（忽略 Live/现场版/括号版本说明和歌手写法）；同名且体积差 <0.5MB 的重复版本自动合并（保留最大；组内有已收藏版本时按下面规则保留收藏）；不同大小的同名版本由下面「合并同名歌曲」决定。关掉后按原始文件名显示，不整理/过滤/自动合并；下面「合并同名歌曲」仍独立生效。");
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
        diag.setChecked(getSharedPreferences("ui", MODE_PRIVATE).getBoolean("diag", true));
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
                Downloads.cancelAll();
                CacheClean.deleteChildren(downloadDir);
                refresh();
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

        // 自愿支持（打赏 / 为爱发电）：纯自愿，不影响任何功能；二维码放本地 drawable，不联网加载
        root.addView(glassButton("打赏作者 · 为爱发电（支付宝扫码）", false, v -> showSupportDialog()));
        TextView supportHint = new TextView(this);
        supportHint.setText("云盘音乐是个人出于兴趣做的免费工具：不收费、无广告、无会员功能。"
                + "如果它帮到了你，欢迎自愿打赏作者、为爱发电；不打赏也完全不影响任何功能。");
        supportHint.setTextColor(ThemeKit.sub(this));
        supportHint.setTextSize(12);
        supportHint.setLineSpacing(dp(3), 1f);
        supportHint.setPadding(dp(4), 0, dp(4), dp(10));
        rememberHint(supportHint);
        root.addView(supportHint);

        root.addView(glassButton("退出登录", true, v -> confirm(
                "退出登录？会清除云盘登录状态、本机收藏与曲库（收藏仍保存在云盘，重新登录后可恢复），并停止当前播放。", () -> {
            try {
                PlayerService.stopNow();
                // 换号隔离：清掉本机收藏/同步状态/曲库，避免账号 A 的数据上传到账号 B
                FavoritesSync.resetForLogout(this);
                Favorite.clear(this);
                try {
                    new File(getFilesDir(), "library.json").delete();
                } catch (Throwable ignored) {
                }
                // 清空“已从曲库删除”名单 + 9.9.8 的恢复墓碑（换号隔离，云盘名单保留）
                Deleted.clearAll(this);
                // 换号隔离：清掉本机自定义歌词/歌词偏移（否则账号 B 会看到或把 A 的歌词同步上云）
                LyricSync.onLogout(this);
                android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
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
                new AlertDialog.Builder(SettingsActivity.this)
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
    /** 打赏作者 / 为爱发电：展示本地支付宝收款码与说明（完全自愿、不影响功能）。 */
    private void showSupportDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), dp(4));

        TextView intro = new TextView(this);
        intro.setText("云盘音乐是个人出于兴趣做的免费工具：不收费、无广告、无会员功能。\n"
                + "如果它帮到了你，欢迎自愿打赏作者、为爱发电；不打赏也完全不影响任何功能。");
        intro.setTextColor(ThemeKit.text(this));
        intro.setTextSize(14);
        intro.setLineSpacing(dp(3), 1f);
        box.addView(intro);

        ImageView qr = new ImageView(this);
        qr.setImageResource(R.drawable.support_qr);
        qr.setAdjustViewBounds(true);
        qr.setScaleType(ImageView.ScaleType.FIT_CENTER);
        qr.setContentDescription("支付宝收款码（一家小店）");
        LinearLayout.LayoutParams qrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(370));
        qrLp.topMargin = dp(12);
        box.addView(qr, qrLp);

        TextView caption = new TextView(this);
        caption.setText("支付宝扫码 · 支持信用卡 / 花呗\n收款方：一家小店\n\n感谢你的支持！请确认收款方名称，谨防受骗。");
        caption.setTextColor(ThemeKit.sub(this));
        caption.setTextSize(12);
        caption.setLineSpacing(dp(3), 1f);
        caption.setGravity(Gravity.CENTER_HORIZONTAL);
        caption.setPadding(0, dp(8), 0, 0);
        box.addView(caption);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("打赏作者 · 为爱发电")
                .setView(scroll)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void showCacheLimitDialog() {
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setSingleLine(true);
        input.setText(String.valueOf(AudioCache.limitMb(this)));
        input.setSelectAllOnFocus(true);
        input.setHint("默认 150");
        input.setTextSize(18);
        input.setPadding(dp(22), dp(12), dp(22), dp(12));
        final AlertDialog dialog = new AlertDialog.Builder(this)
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
            new AlertDialog.Builder(this)
                    .setTitle("导出失败")
                    .setMessage(result == null || result.error == null ? "未知错误" : result.error)
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        Diag.log(this, "log export " + result.fileName + " " + result.bytes + "B");
        new AlertDialog.Builder(this)
                .setTitle("诊断日志已导出")
                .setMessage("保存位置：\n" + result.path
                        + "\n\n文件：" + result.fileName + "（" + CacheClean.human(result.bytes) + "）"
                        + "\n\n点“分享”可直接发到微信 / QQ / 邮箱，也可以到文件管理器按上面的路径找到文件发送。")
                .setPositiveButton("分享", (d, w) -> LogExport.share(this, result))
                .setNeutralButton("复制路径", (d, w) -> copyToClipboard(result.path))
                .setNegativeButton("关闭", null)
                .show();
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
        new AlertDialog.Builder(this)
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
