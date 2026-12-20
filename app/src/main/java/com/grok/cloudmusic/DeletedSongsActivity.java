/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.app.Activity;
import android.graphics.Typeface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.List;

/** 设置 → 已从曲库删除的歌曲：查看名单并把歌曲恢复回曲库。 */
public class DeletedSongsActivity extends Activity {
    private TextView summary;
    private TextView emptyView;
    private LinearLayout listContainer;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        ThemeKit.applyWindow(this);
        super.onCreate(savedInstanceState);
        ThemeKit.applyWindow(this);
        Deleted.load(this);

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
        title.setText("已从曲库删除的歌曲");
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
        emptyView.setText("没有已从曲库删除的歌曲");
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
        List<Deleted.Record> records = Deleted.list();
        listContainer.removeAllViews();
        summary.setText(records.isEmpty()
                ? "共 0 首"
                : "共 " + records.size() + " 首 · 点右侧「恢复」重新加入曲库");
        emptyView.setVisibility(records.isEmpty() ? View.VISIBLE : View.GONE);
        listContainer.setVisibility(records.isEmpty() ? View.GONE : View.VISIBLE);
        for (final Deleted.Record record : records) {
            final LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            row.setBackground(Glass.row(this));

            LinearLayout textCol = new LinearLayout(this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            TextView titleView = new TextView(this);
            titleView.setText(titleOf(record));
            titleView.setTextSize(15);
            titleView.setTextColor(ThemeKit.text(this));
            titleView.setSingleLine(true);
            titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
            TextView subView = new TextView(this);
            subView.setText(artistOf(record) + " · " + SongAdapter.formatSize(record.size));
            subView.setTextSize(12);
            subView.setTextColor(ThemeKit.sub(this));
            subView.setSingleLine(true);
            textCol.addView(titleView);
            textCol.addView(subView);
            LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            textLp.rightMargin = dp(12);
            row.addView(textCol, textLp);

            TextView restore = new TextView(this);
            restore.setText("恢复");
            restore.setTextSize(14);
            restore.setTextColor(ThemeKit.accent(this));
            restore.setGravity(Gravity.CENTER);
            restore.setPadding(dp(14), dp(8), dp(14), dp(8));
            restore.setBackground(Glass.pill(this, false));
            restore.setOnClickListener(v -> {
                Haptics.tap(this);
                if (restoreDeletedRecord(record)) {
                    render();
                }
            });
            row.addView(restore, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.bottomMargin = dp(8);
            listContainer.addView(row, rowLp);
        }
    }

    private String titleOf(Deleted.Record record) {
        if (record == null) {
            return "未知歌曲";
        }
        Song song = new Song(record.id, record.name, record.size);
        String[] pair = SongName.of(song, Organize.enabled(this));
        String title = pair[1].length() == 0 ? record.name : pair[1];
        return title == null || title.length() == 0 ? "未知歌曲" : title;
    }

    private String artistOf(Deleted.Record record) {
        if (record == null) {
            return "未知歌手";
        }
        Song song = new Song(record.id, record.name, record.size);
        String[] pair = SongName.of(song, Organize.enabled(this));
        return pair[0].length() == 0 ? "未知歌手" : pair[0];
    }

    private boolean restoreDeletedRecord(Deleted.Record record) {
        synchronized (Favorite.STATE_LOCK) {
            return restoreDeletedRecordLocked(record);
        }
    }

    private boolean restoreDeletedRecordLocked(Deleted.Record record) {
        if (record == null) {
            return false;
        }
        // 先保证曲库写入成功，再清删除记录；失败时保留墓碑，可重试
        if (!addRecordToLibraryFile(record)) {
            Toast.makeText(this, "恢复到曲库失败，请确认曲库文件可写后重试", Toast.LENGTH_LONG).show();
            return false;
        }
        Deleted.restore(this, record);
        // 9.9.8：恢复动作也要云同步（写 restoredAt 墓碑，其它设备恢复显示）
        DeletedSync.markDirty(this);
        MainActivity.libraryNeedsReload = true;
        Diag.log(this, "restore deleted " + record.name);
        Toast.makeText(this, "已恢复到曲库：" + titleOf(record), Toast.LENGTH_SHORT).show();
        return true;
    }

    /** 恢复的歌曲直接并回 files/library.json；回主页时 MainActivity 会重读。 */
    private boolean addRecordToLibraryFile(Deleted.Record record) {
        synchronized (Favorite.STATE_LOCK) {
            return addRecordToLibraryFileLocked(record);
        }
    }

    private boolean addRecordToLibraryFileLocked(Deleted.Record record) {
        if (record == null || record.id.length() == 0 || record.name.length() == 0) {
            return false;
        }
        File file = new File(getFilesDir(), "library.json");
        File tmp = new File(getFilesDir(), "library.json.restore.tmp");
        try {
            JSONArray array;
            if (file.exists() && file.length() > 0) {
                byte[] buf = new byte[(int) file.length()];
                try (FileInputStream in = new FileInputStream(file)) {
                    int offset = 0;
                    int read;
                    while (offset < buf.length
                            && (read = in.read(buf, offset, buf.length - offset)) > 0) {
                        offset += read;
                    }
                }
                array = new JSONArray(new String(buf, "UTF-8"));
            } else {
                array = new JSONArray();
            }
            for (int i = 0; i < array.length(); i++) {
                JSONObject item = array.optJSONObject(i);
                if (item != null && record.id.equals(item.optString("id", ""))) {
                    return true;
                }
            }
            JSONObject item = new JSONObject();
            item.put("id", record.id);
            item.put("name", record.name);
            item.put("size", record.size);
            array.put(item);
            byte[] bytes = array.toString().getBytes("UTF-8");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                Diag.log(this, "restore library rename fail");
                tmp.delete();
                return false;
            }
            Diag.log(this, "restore library add " + record.name);
            return true;
        } catch (Exception e) {
            try {
                tmp.delete();
            } catch (Throwable ignored) {
            }
            Diag.log(this, "restore library fail " + e.getClass().getSimpleName());
            return false;
        }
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
