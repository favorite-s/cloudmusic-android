/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;

/** 设置 → 已从曲库下载的歌曲：查看手动下载完成的歌曲，可删除单首下载文件。 */
public class DownloadedSongsActivity extends Activity {
    private TextView summary;
    private TextView emptyView;
    private LinearLayout listContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.applyWindow(this);
        super.onCreate(savedInstanceState);
        ThemeKit.applyWindow(this);

        ScrollView page = new ScrollView(this);
        page.setFillViewport(true);
        page.setVerticalScrollBarEnabled(false);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(ThemeKit.pageBackground(this));
        root.setPadding(dp(20), dp(8), dp(20), dp(20));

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
        title.setText("已从曲库下载的歌曲");
        title.setTextColor(ThemeKit.text(this));
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(0, dp(16), 0, dp(4));
        root.addView(title);

        summary = new TextView(this);
        summary.setTextColor(ThemeKit.sub(this));
        summary.setTextSize(13);
        summary.setPadding(0, 0, 0, dp(14));
        root.addView(summary);

        emptyView = new TextView(this);
        emptyView.setText("还没有从曲库下载的歌曲\n在歌曲行或播放页点「下载」后，会出现在这里");
        emptyView.setTextColor(ThemeKit.sub(this));
        emptyView.setTextSize(14);
        emptyView.setGravity(Gravity.CENTER);
        emptyView.setPadding(dp(24), dp(48), dp(24), dp(24));
        root.addView(emptyView);

        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        root.addView(listContainer);

        page.addView(root, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        setContentView(page);
        render();
    }

    private void render() {
        final List<Song> songs = AudioCache.downloadedSongs(this);
        listContainer.removeAllViews();
        long bytes = 0L;
        for (int i = 0; i < songs.size(); i++) {
            File f = AudioCache.downloadFile(this, songs.get(i));
            if (f != null && f.exists()) {
                bytes += f.length();
            }
        }
        summary.setText(songs.isEmpty()
                ? "共 0 首"
                : "共 " + songs.size() + " 首 · 占用 " + CacheClean.human(bytes)
                + " · 点右侧「删除」移除已下载文件");
        emptyView.setVisibility(songs.isEmpty() ? View.VISIBLE : View.GONE);
        listContainer.setVisibility(songs.isEmpty() ? View.GONE : View.VISIBLE);
        for (int i = 0; i < songs.size(); i++) {
            final Song song = songs.get(i);
            final LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            row.setBackground(Glass.row(this));

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView titleView = new TextView(this);
            titleView.setText(titleOf(song));
            titleView.setTextSize(15);
            titleView.setTextColor(ThemeKit.text(this));
            titleView.setSingleLine(true);
            titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView subView = new TextView(this);
            subView.setText(artistOf(song) + " · " + SongAdapter.formatSize(song.size));
            subView.setTextSize(12);
            subView.setTextColor(ThemeKit.sub(this));
            subView.setSingleLine(true);
            textCol.addView(titleView);
            textCol.addView(subView);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            textLp.rightMargin = dp(12);
            row.addView(textCol, textLp);

            TextView play = new TextView(this);
            play.setText("播放");
            play.setTextSize(14);
            play.setTextColor(ThemeKit.accent(this));
            play.setGravity(Gravity.CENTER);
            play.setPadding(dp(8), dp(8), dp(8), dp(8));
            play.setBackground(Glass.pill(this, false));
            play.setOnClickListener(v -> {
                MainActivity m = MainActivity.current;
                if (m != null) m.playDeviceSongPublic(song, false);
                else Toast.makeText(this, "请从主页「本地音乐」打开", Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams playLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            playLp.rightMargin = dp(6);
            row.addView(play, playLp);

            TextView lyric = new TextView(this);
            lyric.setText("歌词");
            lyric.setTextSize(14);
            lyric.setTextColor(ThemeKit.text(this));
            lyric.setGravity(Gravity.CENTER);
            lyric.setPadding(dp(8), dp(8), dp(8), dp(8));
            lyric.setBackground(Glass.pill(this, false));
            lyric.setOnClickListener(v -> {
                MainActivity m = MainActivity.current;
                if (m != null) m.playDeviceSongPublic(song, true);
                else Toast.makeText(this, "请从主页「本地音乐」打开", Toast.LENGTH_SHORT).show();
            });
            LinearLayout.LayoutParams lyricLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lyricLp.rightMargin = dp(6);
            row.addView(lyric, lyricLp);

            TextView delete = new TextView(this);
            delete.setText("删除");
            delete.setTextSize(14);
            delete.setTextColor(ThemeKit.danger(this));
            delete.setGravity(Gravity.CENTER);
            delete.setPadding(dp(14), dp(8), dp(14), dp(8));
            delete.setBackground(Glass.pill(this, false));
            delete.setOnClickListener(v -> {
                Haptics.tap(this);
                confirmDelete(song);
            });
            row.addView(delete, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(8);
            listContainer.addView(row, rowLp);
        }
        Diag.log(this, "download list render count=" + songs.size());
    }

    private String titleOf(Song song) {
        if (song == null) {
            return "未知歌曲";
        }
        String[] pair = SongName.of(song, Organize.enabled(this));
        String title = pair[1].length() == 0 ? song.name : pair[1];
        return title == null || title.length() == 0 ? "未知歌曲" : title;
    }

    private String artistOf(Song song) {
        if (song == null) {
            return "未知歌手";
        }
        String[] pair = SongName.of(song, Organize.enabled(this));
        return pair[0].length() == 0 ? "未知歌手" : pair[0];
    }

    private void confirmDelete(final Song song) {
        ThemeKit.dialog(this)
                .setTitle("删除下载")
                .setMessage("只删除本机已下载的音频文件，曲库和收藏不受影响。\n\n" + titleOf(song))
                .setNegativeButton("取消", null)
                .setPositiveButton("删除", (dialog, which) -> deleteDownload(song))
                .show();
    }

    private void deleteDownload(Song song) {
        // 正在播放这个本地文件时先停掉，否则删完再重试/重开会读到不存在的文件
        if (song != null && song.id != null && song.id.equals(PlayerService.currentSongId())
                && PlayerService.isCurrentLocal()) {
            PlayerService.stopNow();
        }
        Toast.makeText(this, "正在取消并删除下载…", Toast.LENGTH_SHORT).show();
        Downloads.cancelAsync(song, () -> {
            boolean ok = false;
            File f = AudioCache.downloadFile(this, song);
            if (f != null && f.exists()) {
                ok = f.delete();
            }
            File part = AudioCache.downloadPartFile(this, song);
            if (part != null && part.exists()) {
                part.delete();
            }
            DeviceStore.removeDownload(getApplicationContext(), song == null ? null : song.id);
            if (isFinishing() || isDestroyed()) return;
            Diag.log(this, "download list delete " + (song == null ? "null" : song.name) + " ok=" + ok);
            Toast.makeText(this, ok ? "已删除下载：" + titleOf(song) : "删除失败，请重试",
                    Toast.LENGTH_SHORT).show();
            render();
        });
    }

    @Override
    public void finish() {
        super.finish();
        overridePendingTransition(R.anim.page_in_left, R.anim.page_out_right);
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
