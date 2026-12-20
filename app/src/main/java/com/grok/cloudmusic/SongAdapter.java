/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.util.List;
import java.util.Locale;

/** 列表行：点行播放，点右侧下载/对号，点红心收藏；删除走长按弹窗。 */
public class SongAdapter extends BaseAdapter {

    public interface OnFavChanged {
        void onChanged();
    }

    public interface OnDownloadClicked {
        void onDownloadClicked(Song song);
    }

    private OnFavChanged favChanged;
    private OnDownloadClicked downloadClicked;
    private String highlightId;

    /** 搜索定位时给匹配行加一层淡蓝高亮；传 null 清除。 */
    public void setHighlight(String id) {
        if (id == null ? highlightId == null : id.equals(highlightId)) {
            return;
        }
        highlightId = id;
        notifyDataSetChanged();
    }
    private final List<Song> data;

    public SongAdapter(Context context, List<Song> data) {
        this.data = data;
    }

    public void setOnFavChanged(OnFavChanged listener) {
        this.favChanged = listener;
    }

    public void setOnDownloadClicked(OnDownloadClicked listener) {
        this.downloadClicked = listener;
    }

    @Override
    public int getCount() {
        return data.size();
    }

    @Override
    public Object getItem(int position) {
        return data.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        Row row;
        if (convertView == null) {
            row = new Row(parent.getContext());
            convertView = row.root;
            convertView.setTag(row);
        } else {
            row = (Row) convertView.getTag();
        }
        final Context context = parent.getContext();
        row.root.setLayoutParams(new android.widget.AbsListView.LayoutParams(
                android.widget.AbsListView.LayoutParams.MATCH_PARENT, Glass.dp(context, 72)));
        final Song song = data.get(position);
        String[] pair = SongName.of(song, Organize.enabled(context));
        row.seq.setText(String.valueOf(position + 1));
        if (highlightId != null && highlightId.equals(song.id)) {
            android.graphics.drawable.GradientDrawable hl = new android.graphics.drawable.GradientDrawable();
            hl.setColor(0x330A84FF);
            hl.setCornerRadius(Glass.dp(context, 16));
            row.root.setForeground(hl);
        } else {
            row.root.setForeground(null);
        }
        row.title.setSingleLine(true);
        row.title.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        row.title.setMarqueeRepeatLimit(-1);
        row.title.setSelected(true);
        row.title.setText(pair[1].length() == 0 ? song.name : pair[1]);
        String artist = pair[0].length() == 0 ? "未知歌手" : pair[0];
        row.sub.setText(artist + " · " + formatSize(song.size));
        row.song = song;
        bindDownloadState(row, song, context);
        // 只有换歌才清空封面。扫描时列表每 250ms 刷新一遍、所有可见行都会重绑，
        // 如果每次都先 setImageDrawable(null)，就会“闪一下再回来”——即首页左侧封面一闪一闪。
        Object artTag = row.art.getTag();
        if (song.id == null || !song.id.equals(artTag)) {
            row.art.setImageDrawable(null);
            row.art.setTag(song.id);
        }

        final Song boundSong = song;
        boolean fav = Favorite.isFav(context, boundSong);
        row.heart.setImageResource(fav ? R.drawable.ic_heart_filled : R.drawable.ic_heart);
        row.heart.setColorFilter(fav ? ThemeKit.danger(context) : ThemeKit.sub(context));
        row.heart.setOnClickListener(v -> {
            Haptics.tap(context);
            boolean now = Favorite.toggle(context, boundSong);
            Diag.log(context, "fav " + (now ? "+" : "-") + " " + boundSong.name);
            row.heart.setImageResource(now ? R.drawable.ic_heart_filled : R.drawable.ic_heart);
            row.heart.setColorFilter(now ? ThemeKit.danger(context) : ThemeKit.sub(context));
            if (favChanged != null) {
                favChanged.onChanged();
            }
            // 小心心动态反馈：收藏放大回弹，取消收藏缩小回弹
            Anim.heartPop(row.heart, now);
        });

        CoverCache.load(context, song, new CoverCache.Callback() {
            @Override
            public void onCover(final String id, final Bitmap bitmap) {
                // 内存/磁盘缓存命中时回调就在主线程（getView 内）：直接 setImageBitmap，不要再 post 到下一帧。
                // 否则点小心心触发 notifyDataSetChanged 重绑时，先清空的封面会让占位色块露出 1 帧 = 闪烁。
                if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
                    if (id.equals(row.art.getTag())) {
                        row.art.setImageBitmap(bitmap);
                    }
                    return;
                }
                row.art.post(new Runnable() {
                    @Override
                    public void run() {
                        if (id.equals(row.art.getTag())) {
                            row.art.setImageBitmap(bitmap);
                        }
                    }
                });
            }
        });
        return row.root;
    }

    /** 只刷新当前可见行的下载按钮/进度，不重绑整行，避免下载过程中列表标题闪动。 */
    public void updateVisibleDownload(ListView list) {
        if (list == null) {
            return;
        }
        Context context = list.getContext();
        for (int i = 0; i < list.getChildCount(); i++) {
            View child = list.getChildAt(i);
            Object tag = child.getTag();
            if (tag instanceof Row) {
                Row row = (Row) tag;
                if (row.song != null) {
                    bindDownloadState(row, row.song, context);
                }
            }
        }
    }

    /**
     * 下载状态：
     *  - 下载中显示暂停键 + 进度条；
     *  - 暂停/断点（含进程被杀后留下的 .part）显示继续键 + 进度条；
     *  - 手机本地已有（自动缓存或手动下载）显示对号；
     *  - 其余显示下载键。
     */
    private void bindDownloadState(final Row row, final Song song, final Context context) {
        Downloads.Info info = Downloads.info(song);
        boolean running = info.state == Downloads.STATE_DOWNLOADING;
        boolean pausedJob = info.state == Downloads.STATE_PAUSED;
        boolean downloaded = AudioCache.hasDownloaded(context, song);
        File partFile = AudioCache.downloadPartFile(context, song);
        long partLength = partFile != null && partFile.exists() ? partFile.length() : 0L;
        boolean hasPart = partLength > 0L;
        boolean showProgress = running || pausedJob || (!downloaded && hasPart);
        View.OnClickListener click = new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Haptics.tap(context);
                if (downloadClicked != null) {
                    downloadClicked.onDownloadClicked(song);
                }
            }
        };
        if (showProgress) {
            boolean downloading = running;
            row.download.setImageResource(downloading ? R.drawable.ic_pause : R.drawable.ic_play);
            row.download.setColorFilter(ThemeKit.accent(context));
            row.download.setContentDescription(downloading ? "暂停下载" : "继续下载");
            row.download.setClickable(true);
            row.download.setOnClickListener(click);
            long total = info.total > 0 ? info.total : song.size;
            long bytes = (running || pausedJob) ? info.bytes : partLength;
            row.progressRow.setVisibility(View.VISIBLE);
            row.progress.setProgress(bytes, total);
            if (total > 0) {
                int pct = (int) Math.min(100L, Math.max(0L, Math.round(bytes * 100.0 / total)));
                row.percent.setText(String.format(Locale.US, "%d%%", pct));
            } else {
                row.percent.setText(formatSize(bytes));
            }
            return;
        }
        row.progressRow.setVisibility(View.INVISIBLE);
        row.percent.setText("");
        boolean local = downloaded || AudioCache.has(context, song);
        if (local) {
            row.download.setImageResource(R.drawable.ic_check);
            row.download.setColorFilter(ThemeKit.accent(context));
            row.download.setContentDescription("已下载");
            row.download.setOnClickListener(null);
            row.download.setClickable(false);
        } else {
            row.download.setImageResource(R.drawable.ic_download);
            row.download.setColorFilter(ThemeKit.sub(context));
            row.download.setContentDescription("下载");
            row.download.setClickable(true);
            row.download.setOnClickListener(click);
        }
    }

    static String formatSize(long size) {
        if (size < 1024) {
            return size + " B";
        }
        if (size < 1024L * 1024L) {
            return (size / 1024L) + " KB";
        }
        return String.format(java.util.Locale.US, "%.1f MB", size / 1024.0 / 1024.0);
    }

    private static class Row {
        final LinearLayout root;
        final TextView seq;
        final ImageView art;
        final TextView title;
        final ImageView download;
        final ImageView heart;
        final TextView sub;
        final LinearLayout progressRow;
        final ProgressLineView progress;
        final TextView percent;
        Song song;

        Row(Context context) {
            int rowHeight = Glass.dp(context, 72);
            int cover = Glass.dp(context, 46);

            root = new LinearLayout(context);
            root.setOrientation(LinearLayout.HORIZONTAL);
            root.setGravity(Gravity.CENTER_VERTICAL);
            root.setPadding(0, Glass.dp(context, 8), Glass.dp(context, 16), Glass.dp(context, 8));
            root.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rowHeight));
            root.setMinimumHeight(rowHeight);
            root.setBackground(null);

            seq = new TextView(context);
            seq.setTextSize(12);
            seq.setTextColor(ThemeKit.sub(context));
            seq.setGravity(Gravity.CENTER);
            seq.setSingleLine(true);
            seq.setIncludeFontPadding(false);
            LinearLayout.LayoutParams seqLp = new LinearLayout.LayoutParams(
                    Glass.dp(context, 28), LinearLayout.LayoutParams.WRAP_CONTENT);
            seqLp.rightMargin = Glass.dp(context, 4);
            root.addView(seq, seqLp);

            art = new ImageView(context);
            art.setScaleType(ImageView.ScaleType.CENTER_CROP);
            GradientDrawable coverBg = new GradientDrawable();
            coverBg.setColors(new int[]{0xFF2D6CDF, 0xFF1DB954});
            coverBg.setOrientation(GradientDrawable.Orientation.TL_BR);
            coverBg.setCornerRadius(Glass.dp(context, 8));
            art.setBackground(coverBg);
            art.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
            art.setClipToOutline(true);
            LinearLayout.LayoutParams coverLp = new LinearLayout.LayoutParams(cover, cover);
            coverLp.rightMargin = Glass.dp(context, 14);
            root.addView(art, coverLp);

            LinearLayout text = new LinearLayout(context);
            text.setOrientation(LinearLayout.VERTICAL);
            text.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout titleRow = new LinearLayout(context);
            titleRow.setOrientation(LinearLayout.HORIZONTAL);
            titleRow.setGravity(Gravity.CENTER_VERTICAL);
            title = new TextView(context);
            title.setTextSize(16);
            title.setTextColor(ThemeKit.text(context));
            title.setSingleLine(true);
            title.setIncludeFontPadding(false);
            titleRow.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            sub = new TextView(context);
            sub.setTextSize(12);
            sub.setTextColor(ThemeKit.sub(context));
            sub.setSingleLine(true);
            sub.setIncludeFontPadding(false);
            sub.setPadding(0, Glass.dp(context, 2), 0, 0);
            text.addView(titleRow);
            text.addView(sub);
            progressRow = new LinearLayout(context);
            progressRow.setOrientation(LinearLayout.HORIZONTAL);
            progressRow.setGravity(Gravity.CENTER_VERTICAL);
            progressRow.setPadding(0, Glass.dp(context, 4), 0, 0);
            progressRow.setVisibility(View.INVISIBLE);
            progress = new ProgressLineView(context);
            LinearLayout.LayoutParams progressLp = new LinearLayout.LayoutParams(
                    0, Glass.dp(context, 4), 1f);
            progressRow.addView(progress, progressLp);
            percent = new TextView(context);
            percent.setTextSize(10);
            percent.setTextColor(ThemeKit.sub(context));
            percent.setSingleLine(true);
            percent.setIncludeFontPadding(false);
            percent.setGravity(Gravity.CENTER);
            percent.setMinWidth(Glass.dp(context, 38));
            percent.setPadding(Glass.dp(context, 6), 0, 0, 0);
            progressRow.addView(percent, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            text.addView(progressRow);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            textLp.rightMargin = Glass.dp(context, 12);
            root.addView(text, textLp);

            download = new ImageView(context);
            download.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            download.setImageResource(R.drawable.ic_download);
            download.setColorFilter(ThemeKit.sub(context));
            LinearLayout.LayoutParams downloadLp = new LinearLayout.LayoutParams(
                    Glass.dp(context, 32), Glass.dp(context, 32));
            downloadLp.rightMargin = Glass.dp(context, 4);
            root.addView(download, downloadLp);

            heart = new ImageView(context);
            heart.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            heart.setImageResource(R.drawable.ic_heart);
            heart.setColorFilter(ThemeKit.sub(context));
            root.addView(heart, new LinearLayout.LayoutParams(Glass.dp(context, 32), Glass.dp(context, 32)));
        }
    }
}
