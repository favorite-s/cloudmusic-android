/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * “我喜欢的”云盘同步。
 *
 * <p>在用户云盘根目录（folderId=-11）维护一个名单文件：
 * {@code 云盘音乐收藏名单-时间.json}（旧版 {@code 云音乐收藏名单-时间.json} 会自动迁移）。
 * 名单按歌曲文件名/ID 记录收藏，外加收藏时间。
 * 收藏变化后自动上传；登录/启动/扫描后再自动下载恢复。换手机、重装 App 后
 * 只要登录同一个天翼云盘账号，就会把收藏恢复回来。
 *
 * <p>云盘网页上传接口没有覆盖写：同名上传会自动生成带时间戳的新文件。
 * 所以每次同步先上传新文件，确认成功后删除旧版本，云盘里最终只留最新的一份。
 * 上传走网页版 person 接口（AES-ECB 加密 params + RSA 包密钥 + HMAC-SHA1 签名），
 * 依赖网页登录 Cookie，不需要账号密码，也不新增任何权限。
 */
public final class FavoritesSync {

    private static final String PREF = "favorites_sync";
    private static final String FILE_PREFIX = "云盘音乐收藏名单";
    /** 9.9.5 之前的名单前缀；仍能识别并自动迁移成新前缀。 */
    private static final String OLD_FILE_PREFIX = "云音乐收藏名单";
    private static final String FILE_SUFFIX = ".json";
    /** 严格匹配本应用生成的时间戳文件名，避免把用户自己的“名单-手工备份.json”当名单误删。 */
    private static final java.util.regex.Pattern FILE_NAME_PATTERN =
            java.util.regex.Pattern.compile("^(?:" + java.util.regex.Pattern.quote(FILE_PREFIX)
                    + "|" + java.util.regex.Pattern.quote(OLD_FILE_PREFIX)
                    + ")-\\d{8}-\\d{6}-\\d{3}\\.json$");
    private static final String ROOT_FOLDER = "-11";
    private static final String UA = LoginActivity.DESKTOP_UA;
    private static final String CLOUD = "https://cloud.189.cn";
    private static final String UPLOAD_BASE = "https://upload.cloud.189.cn/person/";
    private static final int SLICE_SIZE = 10 * 1024 * 1024;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Object LOCK = new Object();

    private static boolean running;
    private static boolean again;
    private static Context pendingContext;
    private static boolean pendingUserAction;
    private static boolean againUserAction;
    private static String pendingSyncLabel = "收藏";
    private static String againSyncLabel = "收藏";
    private static volatile long lastAttemptAt;
    private static volatile long lastSuccessAt;
    private static volatile String lastMessage = "";
    /** 退出登录/换号时递增；在途同步发现代次变了就不能再写本机/云端。 */
    private static volatile int generation;

    private static final Runnable SCHEDULED = new Runnable() {
        @Override
        public void run() {
            Context c = pendingContext;
            boolean userAction = pendingUserAction;
            String label = pendingSyncLabel;
            pendingContext = null;
            pendingUserAction = false;
            pendingSyncLabel = "收藏";
            if (c != null) {
                requestSync(c, false, null, userAction, label);
            }
        }
    };

    public interface Callback {
        void onDone(boolean ok, String message);
    }

    private static final class SyncResult {
        final boolean ok;
        final String message;

        SyncResult(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    /** 上传前重读发现其它设备写了更新名单：放弃本轮上传，重新下载合并（不丢任何一端）。 */
    private static final class UploadRetryException extends Exception {
        UploadRetryException(String message) {
            super(message);
        }
    }

    private FavoritesSync() {
    }

    /** 收藏变更后延迟合并上传（多次连续点击只传一份）。 */
    public static void scheduleSync(Context context) {
        scheduleSync(context, false);
    }

    /**
     * @param userAction true 表示用户在界面点收藏/取消收藏：完成后 Toast 提示成功/失败；
     *                   启动/扫描等后台同步为 false，失败只记日志，不打扰。
     */
    public static void scheduleSync(Context context, boolean userAction) {
        scheduleSync(context, userAction, "收藏");
    }

    /**
     * @param label 同步内容标签："收藏" 或 "歌词"（决定自动同步 Toast 文案）。
     */
    public static void scheduleSync(Context context, boolean userAction, String label) {
        if (context == null) {
            return;
        }
        pendingContext = context.getApplicationContext();
        pendingUserAction |= userAction;
        pendingSyncLabel = label == null || label.length() == 0 ? "收藏" : label;
        MAIN.removeCallbacks(SCHEDULED);
        MAIN.postDelayed(SCHEDULED, 700L);
    }

    /** 启动/扫描/登录后主动同步一次（会下载云盘名单恢复收藏）。 */
    public static void requestSync(Context context) {
        if (context == null) {
            return;
        }
        requestSync(context.getApplicationContext(), false, null, false, "收藏");
    }

    /** 设置页“立即同步”，在主线程回调结果。 */
    public static void requestManual(Context context, Callback callback) {
        if (context == null) {
            if (callback != null) {
                callback.onDone(false, "无法同步");
            }
            return;
        }
        requestSync(context.getApplicationContext(), true, callback, false, "收藏");
    }

    /** 退出登录/换号：取消排队同步并清空同步状态，避免把账号 A 的收藏上传到账号 B。 */
    public static void resetForLogout(Context context) {
        // P0 修复：generation 自增/清状态必须与所有本地收藏/歌词写点同锁，
        // 这样在途 worker 要么在此之前写完旧账号目录，要么之后看到新代次立即放弃，不会在切号后继续写。
        synchronized (Favorite.STATE_LOCK) {
            generation++;
            if (context != null) {
                try {
                    context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().clear().commit();
                } catch (Throwable ignored) {
                }
                FavTombstone.clear(context);
            }
        }
        MAIN.removeCallbacks(SCHEDULED);
        pendingContext = null;
        pendingUserAction = false;
        synchronized (LOCK) {
            again = false;
            againUserAction = false;
            pendingSyncLabel = "收藏";
            againSyncLabel = "收藏";
            lastMessage = "";
        }
    }

    private static void requestSync(final Context app, final boolean manual, final Callback callback,
                                    final boolean userAction, final String label) {
        final int genAtStart = generation;
        synchronized (LOCK) {
            if (running) {
                again = true;
                if (userAction) {
                    againUserAction = true;
                }
                if (label != null && label.length() > 0) {
                    againSyncLabel = label;
                }
                if (callback != null) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onDone(false, "正在同步，请稍候再试");
                        }
                    });
                }
                return;
            }
            running = true;
        }
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                SyncResult result;
                try {
                    int mergeAttempt = 0;
                    while (true) {
                        try {
                            result = syncInternal(app, manual, genAtStart);
                            break;
                        } catch (UploadRetryException retry) {
                            mergeAttempt++;
                            if (mergeAttempt > 2) {
                                throw new IOException("云端名单在同步期间连续更新，请稍后再同步");
                            }
                            Diag.log(app, "fav sync baseline changed before upload, retry merge attempt=" + mergeAttempt);
                        }
                    }
                } catch (Throwable t) {
                    String msg = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
                    Diag.log(app, "fav sync error " + msg);
                    result = new SyncResult(false, "收藏同步失败：" + msg);
                }
                if (genAtStart != generation) {
                    result = new SyncResult(false, "已退出登录，收藏同步已取消");
                }
                synchronized (LOCK) {
                    lastAttemptAt = System.currentTimeMillis();
                    if (result.ok) {
                        lastSuccessAt = lastAttemptAt;
                    }
                    lastMessage = result.message;
                    running = false;
                }
                final SyncResult out = result;
                if (!manual && userAction) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            // 自动同步提示可在设置里关闭（默认开启）；手动同步仍用弹窗显示结果
                            boolean enabled = app.getApplicationContext()
                                    .getSharedPreferences("ui", Context.MODE_PRIVATE)
                                    .getBoolean("syncToast", true);
                            if (!enabled) {
                                return;
                            }
                            boolean lyric = "歌词".equals(label);
                            boolean deleted = "删除".equals(label);
                            showSyncToast(app.getApplicationContext(),
                                    out.ok
                                            ? (lyric ? "歌词设置已同步到云盘"
                                                    : deleted ? "删除记录已同步到云盘" : "收藏已同步到云盘")
                                            : (lyric ? "歌词设置自动同步失败，可在设置里手动同步"
                                                    : deleted ? "删除记录自动同步失败，可在设置里手动同步"
                                                            : "收藏自动同步失败，可在设置里手动同步"),
                                    !out.ok);
                        }
                    });
                }
                if (callback != null) {
                    MAIN.post(new Runnable() {
                        @Override
                        public void run() {
                            callback.onDone(out.ok, out.message);
                        }
                    });
                }
                boolean more;
                boolean moreUserAction;
                String moreLabel;
                synchronized (LOCK) {
                    more = again;
                    moreUserAction = againUserAction;
                    moreLabel = againSyncLabel;
                    again = false;
                    againUserAction = false;
                    againSyncLabel = "收藏";
                }
                if (more) {
                    MAIN.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            requestSync(app, false, null, moreUserAction, moreLabel);
                        }
                    }, 1500L);
                }
            }
        }, "fav-sync");
        thread.setDaemon(true);
        thread.start();
    }

    public static long lastSuccessAt() {
        return lastSuccessAt;
    }

    /** 最近一次同步尝试时间（成功/失败都会更新）；仅供前台自动同步节流与状态显示。 */
    public static long lastAttemptAt() {
        return lastAttemptAt;
    }

    /** 是否有同步正在进行（含手动同步）；仅供 UI 状态显示。 */
    public static boolean isRunning() {
        synchronized (LOCK) {
            return running;
        }
    }

    public static String lastMessage() {
        return lastMessage;
    }

    /**
     * 自绘 Toast：系统文本 Toast 在 Android 12+/HyperOS 会自动带 App 图标，
     * 用户要求同步提示不显示图标，所以用自定义 View（纯文字深色圆角胶囊）。
     * 前台场景下自定义 Toast 可正常显示；仅当系统拒绝自定义 View 时回退到系统 Toast。
     */
    private static void showSyncToast(Context context, String message, boolean longDuration) {
        if (context == null) {
            return;
        }
        try {
            int dp = Math.round(context.getResources().getDisplayMetrics().density);
            int padH = 18 * dp;
            int padV = 10 * dp;
            android.widget.TextView text = new android.widget.TextView(context);
            text.setText(message);
            text.setTextColor(0xFFFFFFFF);
            text.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f);
            text.setGravity(android.view.Gravity.CENTER);
            text.setPadding(padH, padV, padH, padV);
            android.graphics.drawable.GradientDrawable bg =
                    new android.graphics.drawable.GradientDrawable();
            bg.setColor(0xE6222226);
            bg.setCornerRadius(20 * dp);
            text.setBackground(bg);
            android.widget.Toast toast = new android.widget.Toast(context);
            toast.setView(text);
            toast.setDuration(longDuration ? android.widget.Toast.LENGTH_LONG
                    : android.widget.Toast.LENGTH_SHORT);
            toast.setGravity(android.view.Gravity.BOTTOM, 0, 96 * dp);
            toast.show();
            return;
        } catch (Throwable ignored) {
        }
        try {
            android.widget.Toast.makeText(context, message,
                    longDuration ? android.widget.Toast.LENGTH_LONG
                            : android.widget.Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

    private static SyncResult fail(String message) {
        return new SyncResult(false, message);
    }

    // ------------------------------------------------------------------
    // 同步标准 v2（2026-12-19）：先下载合并，再决定是否上传；收藏取消用墓碑表示
    // ------------------------------------------------------------------

    private static final class MergedFavorites {
        final ArrayList<Favorite.Item> items = new ArrayList<Favorite.Item>();
        final ArrayList<FavTombstone> removed = new ArrayList<FavTombstone>();
    }

    private static void addNewerFavorite(LinkedHashMap<String, Favorite.Item> map, Favorite.Item item) {
        if (item == null) {
            return;
        }
        String key = itemKey(item);
        if (key == null) {
            return;
        }
        Favorite.Item old = map.get(key);
        if (old == null || item.addedAt >= old.addedAt) {
            map.put(key, item);
        }
    }

    private static void addNewerTombstone(LinkedHashMap<String, FavTombstone> map, FavTombstone t) {
        if (t == null) {
            return;
        }
        String key = t.key != null && t.key.length() > 0 ? t.key : FavTombstone.keyFor(t.id, t.name);
        if (key == null) {
            return;
        }
        t.key = key;
        FavTombstone old = map.get(key);
        if (old == null || t.removedAt > old.removedAt) {
            map.put(key, t);
        }
    }

    /**
     * 收藏/取消收藏按事件时间合并：addedAt 对 removedAt，较新者胜；时间相同删除优先。
     * 这是与电脑版统一的规则（SYNC-STANDARD-v2 / SHARED-SYNC）。
     */
    private static MergedFavorites mergeFavorites(List<Favorite.Item> remote, List<FavTombstone> remoteRemoved,
                                                  List<Favorite.Item> local, List<FavTombstone> localRemoved) {
        LinkedHashMap<String, Favorite.Item> adds = new LinkedHashMap<String, Favorite.Item>();
        if (remote != null) {
            for (Favorite.Item it : remote) {
                addNewerFavorite(adds, it);
            }
        }
        if (local != null) {
            for (Favorite.Item it : local) {
                addNewerFavorite(adds, it);
            }
        }
        LinkedHashMap<String, FavTombstone> rems = new LinkedHashMap<String, FavTombstone>();
        if (remoteRemoved != null) {
            for (FavTombstone t : remoteRemoved) {
                addNewerTombstone(rems, t);
            }
        }
        if (localRemoved != null) {
            for (FavTombstone t : localRemoved) {
                addNewerTombstone(rems, t);
            }
        }
        MergedFavorites out = new MergedFavorites();
        LinkedHashSet<String> keys = new LinkedHashSet<String>();
        keys.addAll(adds.keySet());
        keys.addAll(rems.keySet());
        for (String key : keys) {
            Favorite.Item it = adds.get(key);
            FavTombstone t = rems.get(key);
            if (t != null && (it == null || t.removedAt >= it.addedAt)) {
                out.removed.add(t);
            } else if (it != null) {
                out.items.add(it);
            }
        }
        return out;
    }

    private static ArrayList<FavTombstone> parseRemoved(String text) {
        try {
            if (text == null || text.length() == 0) {
                return new ArrayList<FavTombstone>();
            }
            JSONObject root = new JSONObject(text);
            return FavTombstone.parse(root.optJSONArray("favoriteRemoved"));
        } catch (Throwable ignored) {
            return new ArrayList<FavTombstone>();
        }
    }

    private static LinkedHashMap<String, String> favoriteSig(List<Favorite.Item> list) {
        LinkedHashMap<String, String> out = new LinkedHashMap<String, String>();
        if (list != null) {
            for (Favorite.Item item : list) {
                String key = itemKey(item);
                if (key != null) {
                    out.put(key, (item.id == null ? "" : item.id) + "|" + (item.name == null ? "" : item.name)
                            + "|" + item.size + "|" + item.addedAt);
                }
            }
        }
        return out;
    }

    private static LinkedHashMap<String, Long> tombstoneSig(List<FavTombstone> list) {
        LinkedHashMap<String, Long> out = new LinkedHashMap<String, Long>();
        if (list != null) {
            for (FavTombstone t : list) {
                if (t == null) {
                    continue;
                }
                String key = t.key != null && t.key.length() > 0 ? t.key : FavTombstone.keyFor(t.id, t.name);
                if (key != null) {
                    out.put(key, t.removedAt);
                }
            }
        }
        return out;
    }

    private static boolean sameFavorites(List<Favorite.Item> a, List<Favorite.Item> b) {
        return favoriteSig(a).equals(favoriteSig(b));
    }

    private static boolean sameRemoved(List<FavTombstone> a, List<FavTombstone> b) {
        return tombstoneSig(a).equals(tombstoneSig(b));
    }

    private static SyncResult syncInternal(Context app, boolean manual, int genAtStart) throws Exception {
        // 用排队时记下的代次：退出登录/换号若在线程真正开始前发生，这里所有写点都会失效
        final int gen = genAtStart;
        if (CloudAccounts.isMcloud(app.getApplicationContext())) {
            return syncInternalMcloud(app, manual, gen);
        }
        String cookies = CookieManager.getInstance().getCookie(CLOUD);
        if (cookies == null || cookies.length() == 0) {
            Diag.log(app, "fav sync skip no-cookie manual=" + manual);
            return fail("未登录云盘，请先登录再同步收藏");
        }
        SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        boolean dirty;
        boolean syncedOnce;
        final long changeStamp;
        synchronized (Favorite.STATE_LOCK) {
            dirty = sp.getBoolean("dirty", false);
            syncedOnce = sp.getBoolean("syncedOnce", false);
            changeStamp = sp.getLong("changedAt", 0L);
        }
        List<Song> library = readLibrary(app);
        boolean libraryLoaded = !library.isEmpty();
        ArrayList<Favorite.Item> local = Favorite.exportItems(app, library);
        boolean localPrefsAny = Favorite.hasAny(app);
        ArrayList<FavTombstone> localRemoved = FavTombstone.load(app);
        if (dirty && local.isEmpty() && localRemoved.isEmpty() && !libraryLoaded) {
            // 库还没加载好时不要把“空”当成用户删光收藏，否则会把云盘名单清空
            return fail("曲库还没加载好，稍后再同步收藏");
        }

        CloudList cloud = listCloudFiles(app, cookies, manual);
        CloudFile latest = cloud.latest;
        boolean firstBaseline = !syncedOnce && latest != null;
        ArrayList<Favorite.Item> remote = null;
        LyricSync.Snapshot remoteLyrics = null;
        ArrayList<DeletedSync.Event> remoteDeleted = null;
        ArrayList<FavTombstone> remoteRemoved = new ArrayList<FavTombstone>();
        if (latest != null) {
            String text = downloadText(app, cookies, latest.id);
            remote = parseItems(text);
            if (remote == null) {
                Diag.log(app, "fav sync remote parse failed file=" + latest.name);
                return fail("云盘收藏名单读取失败，暂不改动本机收藏");
            }
            remoteRemoved = parseRemoved(text);
            remoteLyrics = LyricSync.parseRemote(text);
            remoteDeleted = DeletedSync.parseRemote(text);
        }
        if (gen != generation) {
            return fail("已退出登录，收藏同步已取消");
        }
        Diag.log(app, "fav sync start local=" + local.size() + " remote="
                + (remote == null ? -1 : remote.size()) + " cloud=" + cloud.files.size()
                + " dirty=" + dirty + " synced=" + syncedOnce + " manual=" + manual
                + " favRemovedLocal=" + localRemoved.size() + " favRemovedRemote=" + remoteRemoved.size()
                + " deletedRemote=" + (remoteDeleted == null ? -1 : remoteDeleted.size())
                + " baseline=" + firstBaseline);

        // 无论云端是否已有名单，本地在同步期间有新收藏/取消都必须重来，不能拿旧快照覆盖。
        if (sp.getLong("changedAt", 0L) != changeStamp) {
            Diag.log(app, "fav sync local changed before merge, retry");
            return fail("收藏在同步期间有改动，正在重试");
        }

        // 1) 收藏/删除/歌词的所有本机写点必须与 resetForLogout 同锁，并在锁内再次确认登录代次和本地变更戳；
        // 否则网络返回后恰好切号，仍可能把账号 A 的远端歌词/删除事件写进当前账号目录（P0 二次审查补洞）。
        final MergedFavorites merged;
        final DeletedSync.MergeResult dm;
        final boolean lyricUpload;
        synchronized (Favorite.STATE_LOCK) {
            if (gen != generation) return fail("已退出登录，收藏同步已取消");
            if (sp.getLong("changedAt", 0L) != changeStamp) {
                Diag.log(app, "fav sync local changed before merge, retry");
                return fail("收藏在同步期间有改动，正在重试");
            }
            // 1) 收藏：按 addedAt / removedAt 事件时间合并（不再 dirty 就直接覆盖云端）
            merged = mergeFavorites(remote, remoteRemoved, local, localRemoved);
            // 2) 歌词/偏移：远端较新写回；本机有更新/独有则保留并补传
            dm = DeletedSync.mergeRemote(app, remoteDeleted);
            LyricSync.applyRemoteNewer(app, remoteLyrics);
            lyricUpload = LyricSync.needsUpload(app, remoteLyrics);
        }
        Diag.log(app, "deleted sync merge changed=" + dm.localChanged
                + " libraryChanged=" + dm.libraryChanged
                + " appliedDel=" + dm.appliedDeleted
                + " appliedRest=" + dm.appliedRestored
                + " upload=" + dm.needsUpload);
        boolean deletedUpload = dm.needsUpload;

        boolean favChanged = remote == null || !sameFavorites(merged.items, remote);
        boolean removedChanged = remote == null ? !merged.removed.isEmpty() : !sameRemoved(merged.removed, remoteRemoved);
        boolean needUpload = latest == null
                ? (!merged.items.isEmpty() || !merged.removed.isEmpty() || lyricUpload || deletedUpload)
                : (latest.legacy || favChanged || removedChanged || lyricUpload || deletedUpload);
        Diag.log(app, "fav sync needUpload=" + needUpload + " latest=" + (latest != null)
                + " legacy=" + (latest != null && latest.legacy)
                + " favChanged=" + favChanged + " removedChanged=" + removedChanged
                + " lyricUpload=" + lyricUpload + " deletedUpload=" + deletedUpload);

        synchronized (Favorite.STATE_LOCK) {
            if (gen != generation) {
                return fail("已退出登录，收藏同步已取消");
            }
            if (sp.getLong("changedAt", 0L) != changeStamp) {
                Diag.log(app, "fav sync local changed before apply, retry");
                return fail("收藏在同步期间有改动，正在重试");
            }
            Favorite.replaceAll(app, merged.items);
            FavTombstone.save(app, merged.removed);
            if (needUpload) {
                sp.edit().putBoolean("dirty", true).apply();
            }
        }

        String uploaded = null;
        if (needUpload) {
            uploaded = uploadItems(app, cookies, merged.items, cloud, gen);
            if (uploaded == null) {
                Diag.log(app, "fav sync merge upload failed");
                return fail("已合并本机与云盘数据，但上传云盘失败，稍后自动重试");
            }
            if (gen != generation) {
                return fail("已退出登录，收藏同步已取消");
            }
            deleteFiles(app, cookies, cloud.files, null);
        } else {
            deleteFiles(app, cookies, cloud.files, latest == null ? null : latest.id);
        }
        if (gen != generation) {
            return fail("已退出登录，收藏同步已取消");
        }
        String activeName = uploaded != null ? uploaded : (latest == null ? "" : latest.name);
        persistUploaded(sp, changeStamp, activeName);
        String msg;
        if (uploaded != null) {
            msg = "已合并并上传 " + merged.items.size() + " 首收藏（含歌词/时间/删除设置）：" + uploaded;
        } else if (latest == null) {
            msg = "云盘暂无收藏名单，本机也暂无收藏";
        } else {
            msg = "已从云盘同步 " + merged.items.size() + " 首收藏（" + latest.name + "）";
        }
        Diag.log(app, "fav sync ok " + msg);
        return new SyncResult(true, msg);
    }

    // ------------------------------------------------------------------
    // 移动云盘同步：与天翼完全相同的合并/墓碑/歌词规则，只替换云端文件 IO 为 McloudClient
    // ------------------------------------------------------------------

    private static CloudList listMcloudFavorites(Context app, String auth) throws Exception {
        CloudList out = new CloudList();
        String cursor = "";
        java.util.HashSet<String> seenCursors = new java.util.HashSet<>();
        int guard = 0;
        do {
            McloudClient.ListPage pg = McloudClient.listFiles(auth, "/", cursor);
            for (McloudClient.Item it : pg.items) {
                if (it == null || it.folder) continue;
                if (!isFavoritesFile(it.name)) continue;
                CloudFile f = new CloudFile();
                f.id = it.id;
                f.name = it.name;
                f.size = it.size;
                f.lastOpTime = "";
                f.legacy = it.name.startsWith(OLD_FILE_PREFIX);
                if (f.id != null && f.id.length() > 0) out.files.add(f);
            }
            String next = pg.nextCursor == null ? "" : pg.nextCursor;
            if (next.length() == 0 || !seenCursors.add(next)) break;
            cursor = next;
            guard++;
        } while (guard < 100);
        for (CloudFile f : out.files) {
            if (out.latest == null || compareCloudFile(f, out.latest) > 0) out.latest = f;
        }
        Diag.log(app, "mcloud fav sync list cloudFiles=" + out.files.size()
                + " latest=" + (out.latest == null ? "none" : out.latest.name));
        return out;
    }

    private static String downloadMcloudText(Context app, String auth, String fileId) throws Exception {
        String url = CloudResolver.resolveMcloud(app, fileId);
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new java.net.URL(url).openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", PlayerService.DESKTOP_UA);
            conn.setRequestProperty("Referer", "https://yun.139.com/");
            conn.setInstanceFollowRedirects(true);
            int code = conn.getResponseCode();
            if (code != 200) throw new IOException("mcloud fav download http=" + code);
            in = conn.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0 && bo.size() < 2 * 1024 * 1024) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignored) { }
            if (conn != null) conn.disconnect();
        }
    }

    private static void deleteMcloudFiles(Context app, String auth, List<CloudFile> files, String keepId) {
        if (files == null || files.isEmpty()) return;
        ArrayList<String> ids = new ArrayList<>();
        for (CloudFile f : files) {
            if (f == null || f.id == null || f.id.length() == 0) continue;
            if (keepId != null && keepId.equals(f.id)) continue;
            ids.add(f.id);
        }
        if (ids.isEmpty()) return;
        try {
            McloudClient.deleteFiles(auth, ids);
            Diag.log(app, "mcloud fav sync deleted old files=" + ids.size());
        } catch (Throwable t) {
            Diag.log(app, "mcloud fav sync delete old fail " + t.getClass().getSimpleName());
        }
    }

    private static String uploadMcloudItems(Context app, String auth, List<Favorite.Item> items,
                                            CloudList cloud, int gen) throws Exception {
        CloudList fresh = listMcloudFavorites(app, auth);
        String priorId = cloud.latest == null ? "" : cloud.latest.id;
        String freshId = fresh.latest == null ? "" : fresh.latest.id;
        if (!priorId.equals(freshId)) throw new UploadRetryException("云端名单在同步期间已有更新，正在重新合并");
        cloud.files.clear();
        cloud.files.addAll(fresh.files);
        cloud.latest = fresh.latest;
        String baseRemoteJson = null;
        if (cloud.latest != null) {
            String oldText = downloadMcloudText(app, auth, cloud.latest.id);
            baseRemoteJson = oldText;
            JSONObject root;
            try {
                root = new JSONObject(oldText == null ? "" : oldText);
            } catch (Throwable t) {
                throw new IOException("移动云盘最新名单不是有效 JSON，暂不上传");
            }
            if (!(root.opt("favorites") instanceof JSONArray)) {
                throw new IOException("移动云盘最新名单缺少 favorites 数组，暂不上传");
            }
            for (String key : new String[]{"lyrics", "lyricOffsets", "deleted", "favoriteRemoved"}) {
                if (root.has(key) && !(root.opt(key) instanceof JSONArray)) {
                    throw new IOException("移动云盘名单 " + key + " 字段损坏，暂不上传");
                }
            }
            LyricSync.Snapshot freshRemote = LyricSync.parseRemote(oldText);
            synchronized (Favorite.STATE_LOCK) {
                if (gen != generation) throw new IOException("已退出登录/切换账号，收藏同步已取消");
                LyricSync.applyRemoteNewer(app, freshRemote);
            }
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(new Date());
        String name = FILE_PREFIX + "-" + stamp + FILE_SUFFIX;
        final byte[] data;
        synchronized (Favorite.STATE_LOCK) {
            if (gen != generation) throw new IOException("已退出登录/切换账号，收藏同步已取消");
            data = buildJson(app, items, baseRemoteJson).getBytes(StandardCharsets.UTF_8);
        }
        if (data.length > SLICE_SIZE) throw new IOException("favorites file too large");
        try {
            McloudClient.uploadFile(auth, "/", name, data);
        } catch (Throwable t) {
            Diag.log(app, "mcloud fav upload fail " + t.getClass().getSimpleName());
            return null;
        }
        CloudList after = listMcloudFavorites(app, auth);
        for (CloudFile f : after.files) {
            if (name.equals(f.name)) return name;
        }
        Diag.log(app, "mcloud fav upload not visible after complete name=" + name);
        return null;
    }

    /** 移动云盘收藏同步：复用天翼的 mergeFavorites / LyricSync / DeletedSync / FavTombstone / buildJson。 */
    private static SyncResult syncInternalMcloud(Context app, boolean manual, int gen) throws Exception {
        String auth = McloudClient.storedAuth(app);
        if (auth.length() < 20) return fail("移动云盘未登录，请先登录再同步收藏");
        SharedPreferences sp = app.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        boolean dirty, syncedOnce;
        final long changeStamp;
        synchronized (Favorite.STATE_LOCK) {
            dirty = sp.getBoolean("dirty", false);
            syncedOnce = sp.getBoolean("syncedOnce", false);
            changeStamp = sp.getLong("changedAt", 0L);
        }
        List<Song> library = readLibrary(app);
        boolean libraryLoaded = !library.isEmpty();
        ArrayList<Favorite.Item> local = Favorite.exportItems(app, library);
        ArrayList<FavTombstone> localRemoved = FavTombstone.load(app);
        if (dirty && local.isEmpty() && localRemoved.isEmpty() && !libraryLoaded) {
            return fail("曲库还没加载好，稍后再同步收藏");
        }
        CloudList cloud = listMcloudFavorites(app, auth);
        CloudFile latest = cloud.latest;
        boolean firstBaseline = !syncedOnce && latest != null;
        ArrayList<Favorite.Item> remote = null;
        LyricSync.Snapshot remoteLyrics = null;
        ArrayList<DeletedSync.Event> remoteDeleted = null;
        ArrayList<FavTombstone> remoteRemoved = new ArrayList<FavTombstone>();
        if (latest != null) {
            String text = downloadMcloudText(app, auth, latest.id);
            remote = parseItems(text);
            if (remote == null) return fail("移动云盘收藏名单读取失败，暂不改动本机收藏");
            remoteRemoved = parseRemoved(text);
            remoteLyrics = LyricSync.parseRemote(text);
            remoteDeleted = DeletedSync.parseRemote(text);
        }
        if (gen != generation) return fail("已退出登录，收藏同步已取消");
        Diag.log(app, "mcloud fav sync start local=" + local.size() + " remote="
                + (remote == null ? -1 : remote.size()) + " cloud=" + cloud.files.size()
                + " dirty=" + dirty + " synced=" + syncedOnce + " manual=" + manual
                + " favRemovedLocal=" + localRemoved.size() + " favRemovedRemote=" + remoteRemoved.size()
                + " deletedRemote=" + (remoteDeleted == null ? -1 : remoteDeleted.size())
                + " baseline=" + firstBaseline);
        if (sp.getLong("changedAt", 0L) != changeStamp) return fail("收藏在同步期间有改动，正在重试");
        // 与天翼分支同一 P0 补洞：本地删除/歌词写入不再在锁外裸跑，切号与写点原子化。
        final MergedFavorites merged;
        final DeletedSync.MergeResult dm;
        final boolean lyricUpload;
        synchronized (Favorite.STATE_LOCK) {
            if (gen != generation) return fail("已退出登录，收藏同步已取消");
            if (sp.getLong("changedAt", 0L) != changeStamp) return fail("收藏在同步期间有改动，正在重试");
            merged = mergeFavorites(remote, remoteRemoved, local, localRemoved);
            dm = DeletedSync.mergeRemote(app, remoteDeleted);
            LyricSync.applyRemoteNewer(app, remoteLyrics);
            lyricUpload = LyricSync.needsUpload(app, remoteLyrics);
        }
        Diag.log(app, "mcloud deleted sync merge changed=" + dm.localChanged
                + " appliedDel=" + dm.appliedDeleted + " appliedRest=" + dm.appliedRestored
                + " upload=" + dm.needsUpload);
        boolean deletedUpload = dm.needsUpload;
        boolean favChanged = remote == null || !sameFavorites(merged.items, remote);
        boolean removedChanged = remote == null ? !merged.removed.isEmpty() : !sameRemoved(merged.removed, remoteRemoved);
        boolean needUpload = latest == null
                ? (!merged.items.isEmpty() || !merged.removed.isEmpty() || lyricUpload || deletedUpload)
                : (latest.legacy || favChanged || removedChanged || lyricUpload || deletedUpload);
        Diag.log(app, "mcloud fav sync needUpload=" + needUpload + " latest=" + (latest != null)
                + " legacy=" + (latest != null && latest.legacy)
                + " favChanged=" + favChanged + " removedChanged=" + removedChanged
                + " lyricUpload=" + lyricUpload + " deletedUpload=" + deletedUpload);
        synchronized (Favorite.STATE_LOCK) {
            if (gen != generation) return fail("已退出登录，收藏同步已取消");
            if (sp.getLong("changedAt", 0L) != changeStamp) return fail("收藏在同步期间有改动，正在重试");
            Favorite.replaceAll(app, merged.items);
            FavTombstone.save(app, merged.removed);
            if (needUpload) sp.edit().putBoolean("dirty", true).apply();
        }
        String uploaded = null;
        if (needUpload) {
            uploaded = uploadMcloudItems(app, auth, merged.items, cloud, gen);
            if (uploaded == null) return fail("已合并本机与移动云盘数据，但上传失败，稍后自动重试");
            if (gen != generation) return fail("已退出登录，收藏同步已取消");
            deleteMcloudFiles(app, auth, cloud.files, null);
        } else {
            deleteMcloudFiles(app, auth, cloud.files, latest == null ? null : latest.id);
        }
        if (gen != generation) return fail("已退出登录，收藏同步已取消");
        String activeName = uploaded != null ? uploaded : (latest == null ? "" : latest.name);
        persistUploaded(sp, changeStamp, activeName);
        String msg;
        if (uploaded != null) msg = "已合并并上传 " + merged.items.size() + " 首收藏到移动云盘：" + uploaded;
        else if (latest == null) msg = "移动云盘暂无收藏名单，本机也暂无收藏";
        else msg = "已从移动云盘同步 " + merged.items.size() + " 首收藏（" + latest.name + "）";
        Diag.log(app, "mcloud fav sync ok " + msg);
        return new SyncResult(true, msg);
    }

    /** 上传/恢复成功后写状态；若同步期间用户又收藏/取消收藏，dirty 必须保持 true 等下一次上传。 */
    private static void persistUploaded(SharedPreferences sp, long changeStamp, String fileName) {
        synchronized (Favorite.STATE_LOCK) {
            boolean changed = sp.getLong("changedAt", 0L) != changeStamp;
            sp.edit().putBoolean("dirty", changed).putBoolean("syncedOnce", true)
                    .putLong("lastSyncAt", System.currentTimeMillis())
                    .putString("lastFile", fileName).remove("lastError").apply();
        }
    }

    private static ArrayList<Favorite.Item> mergeItems(List<Favorite.Item> remote,
                                                      List<Favorite.Item> local) {
        LinkedHashMap<String, Favorite.Item> map = new LinkedHashMap<>();
        addAll(map, remote);
        addAll(map, local);
        return new ArrayList<>(map.values());
    }

    private static void addAll(LinkedHashMap<String, Favorite.Item> map, List<Favorite.Item> items) {
        if (items == null) {
            return;
        }
        for (Favorite.Item item : items) {
            if (item == null) {
                continue;
            }
            String key = itemKey(item);
            if (key == null) {
                continue;
            }
            Favorite.Item old = map.get(key);
            if (old == null || item.addedAt > old.addedAt) {
                map.put(key, item);
            }
        }
    }

    private static String itemKey(Favorite.Item item) {
        if (item == null) {
            return null;
        }
        if (item.id != null && item.id.length() > 0) {
            return "i:" + item.id;
        }
        if (item.name != null && item.name.length() > 0) {
            return "n:" + item.name;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 云盘名单文件列表 / 下载 / 删除
    // ------------------------------------------------------------------

    private static final class CloudFile {
        String id;
        String name;
        long size;
        String lastOpTime;
        boolean legacy;
    }

    private static final class CloudList {
        final ArrayList<CloudFile> files = new ArrayList<>();
        CloudFile latest;
    }

    private static CloudList listCloudFiles(Context app, String cookies, boolean manual) throws Exception {
        CloudList out = new CloudList();
        int page = 1;
        int fetched = 0;
        int total = -1;
        // 20 页 × 60 = 1200 项封顶会让大根目录（文件名排序靠后的中文名单）永远找不到；
        // 翻到接口给的 count 为止，上限 200 页（12000 项）兜底。
        while (page <= 200) {
            String url = CLOUD + "/api/open/file/listFiles.action?pageSize=60&pageNum=" + page
                    + "&mediaType=0&folderId=" + ROOT_FOLDER + "&iconOption=5&orderBy=name&descending=false";
            HttpResult r = request("GET", url, cloudHeaders(cookies), null, true);
            if (r.code != 200) {
                throw new IOException("list http=" + r.code);
            }
            JSONObject root = new JSONObject(r.text);
            JSONObject ao = root.optJSONObject("fileListAO");
            if (ao == null) {
                break;
            }
            if (total < 0) {
                total = ao.optInt("count", -1);
            }
            JSONArray arr = ao.optJSONArray("fileList");
            if (arr == null || arr.length() == 0) {
                break;
            }
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                String name = item.optString("name", "");
                if (name.length() == 0) {
                    name = item.optString("fileName", "");
                }
                if (!isFavoritesFile(name)) {
                    continue;
                }
                CloudFile f = new CloudFile();
                f.id = item.optString("id", "");
                if (f.id.length() == 0) {
                    long n = item.optLong("id", 0L);
                    if (n != 0L) {
                        f.id = Long.toString(n);
                    }
                }
                f.name = name;
                f.legacy = name.startsWith(OLD_FILE_PREFIX);
                f.size = item.optLong("size", 0L);
                f.lastOpTime = item.optString("lastOpTime", "");
                if (f.id.length() > 0) {
                    out.files.add(f);
                }
            }
            fetched += arr.length();
            if (total >= 0 && fetched >= total) {
                break;
            }
            if (total < 0 && arr.length() < 60) {
                break;
            }
            page++;
        }
        for (CloudFile f : out.files) {
            if (out.latest == null || compareCloudFile(f, out.latest) > 0) {
                out.latest = f;
            }
        }
        Diag.log(app, "fav sync list cloudFiles=" + out.files.size()
                + " latest=" + (out.latest == null ? "none" : out.latest.name));
        return out;
    }

    private static int compareCloudFile(CloudFile a, CloudFile b) {
        int c = String.valueOf(a.lastOpTime).compareTo(String.valueOf(b.lastOpTime));
        if (c != 0) {
            return c;
        }
        if (a.legacy != b.legacy) {
            return a.legacy ? -1 : 1;
        }
        return String.valueOf(a.name).compareTo(String.valueOf(b.name));
    }

    private static boolean isFavoritesFile(String name) {
        return name != null && FILE_NAME_PATTERN.matcher(name).matches();
    }

    private static String downloadText(Context app, String cookies, String fileId) throws Exception {
        Exception last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                String url = CloudUrlResolver.resolve(app, fileId);
                Map<String, String> headers = new LinkedHashMap<>();
                // 签名 CDN URL 不是 cloud.189.cn；绝不把云盘会话 Cookie 发给 CDN。
                headers.put("Referer", CLOUD + "/");
                if (attempt > 0) {
                    headers.put("Cache-Control", "no-cache");
                }
                HttpResult r = request("GET", url, headers, null, true);
                if (r.code >= 200 && r.code < 300) {
                    return new String(r.bytes, StandardCharsets.UTF_8);
                }
                last = new IOException("download http=" + r.code);
                Diag.log(app, "fav sync download attempt=" + (attempt + 1) + " http=" + r.code);
            } catch (Throwable t) {
                last = t instanceof Exception ? (Exception) t : new IOException(t);
                Diag.log(app, "fav sync download attempt=" + (attempt + 1) + " err=" + t.getClass().getSimpleName());
            }
            try {
                Thread.sleep(350L * (attempt + 1));
            } catch (InterruptedException ignored) {
            }
        }
        throw last == null ? new IOException("download failed") : last;
    }

    /** 删除旧名单；keepId 不为空时至少保留这一份（下载恢复时保留刚用的文件）。 */
    private static void deleteFiles(Context app, String cookies, List<CloudFile> files, String keepId) {
        if (files == null || files.isEmpty()) {
            return;
        }
        for (CloudFile f : files) {
            if (f == null || f.id == null || f.id.length() == 0) {
                continue;
            }
            if (keepId != null && keepId.equals(f.id)) {
                continue;
            }
            try {
                String url = CLOUD + "/api/open/file/deleteFile.action?fileId=" + f.id;
                HttpResult r = request("POST", url, cloudHeaders(cookies), null, false);
                boolean ok = false;
                try {
                    JSONObject j = new JSONObject(r.text);
                    ok = j.optInt("res_code", -1) == 0;
                } catch (Throwable ignored) {
                }
                Diag.log(app, "fav sync delete old " + f.name + " http=" + r.code + " ok=" + ok);
            } catch (Throwable t) {
                Diag.log(app, "fav sync delete old fail " + f.name + " " + t.getClass().getSimpleName());
            }
        }
    }

    private static String uploadItems(Context app, String cookies, List<Favorite.Item> items,
                                      CloudList cloud, int gen) throws Exception {
        // 与 PC #uploadItems 一致：真正上传前重新列云盘 + 下载最新名单。
        // 若其它设备在本次同步期间写了新名单，放弃本轮上传，按最新名单重新合并（绝不覆盖另一端的改动）。
        CloudList fresh;
        try {
            fresh = listCloudFiles(app, cookies, false);
        } catch (Exception e) {
            Diag.log(app, "fav sync pre-upload list fail " + e.getClass().getSimpleName());
            throw new IOException("上传前无法确认云端最新名单，暂不上传以免覆盖其它设备，稍后重试");
        }
        String priorId = cloud.latest == null ? "" : cloud.latest.id;
        String freshId = fresh.latest == null ? "" : fresh.latest.id;
        if (!priorId.equals(freshId)) {
            Diag.log(app, "fav sync baseline changed before upload " + priorId + " -> " + freshId);
            throw new UploadRetryException("云端名单在同步期间已有更新，正在重新合并");
        }
        cloud.files.clear();
        cloud.files.addAll(fresh.files);
        cloud.latest = fresh.latest;
        String baseRemoteJson = null;
        if (cloud.latest != null) {
            // 总是用上传前刚下载的共享字段，不能拿第一次下载的旧 extras 覆盖手机端刚写的歌词/偏移。
            String oldText;
            try {
                oldText = downloadText(app, cookies, cloud.latest.id);
                baseRemoteJson = oldText;
            } catch (Exception e) {
                Diag.log(app, "fav sync pre-upload read fail " + e.getClass().getSimpleName());
                throw new IOException("未能读取云端共享歌词/偏移，暂不上传以免丢失，稍后重试");
            }
            JSONObject root;
            try {
                root = new JSONObject(oldText == null ? "" : oldText);
            } catch (Throwable t) {
                throw new IOException("云盘最新名单不是有效 JSON，暂不上传以免丢失共享歌词/偏移");
            }
            if (!(root.opt("favorites") instanceof JSONArray)) {
                throw new IOException("云盘最新名单缺少 favorites 数组，暂不上传以免丢失共享歌词/偏移");
            }
            for (String key : new String[]{"lyrics", "lyricOffsets", "deleted", "favoriteRemoved"}) {
                if (root.has(key) && !(root.opt(key) instanceof JSONArray)) {
                    throw new IOException("云盘最新名单的 " + key + " 字段损坏，暂不上传以免丢失共享数据");
                }
            }
            LyricSync.Snapshot freshRemote = LyricSync.parseRemote(oldText);
            // P0 修复：这里已跨过多次网络请求。只有仍属同一登录代次时，才能把远端歌词写进当前账号目录；
            // 与 resetForLogout/切换账号同锁复核，旧账号的同步线程切号后绝不落盘。
            synchronized (Favorite.STATE_LOCK) {
                if (gen != generation) {
                    throw new IOException("已退出登录/切换账号，收藏同步已取消");
                }
                // 重新按 id 合并本机与最新远端；只写账号层并广播刷新当前播放（设备层 canonical 不动）。
                LyricSync.applyRemoteNewer(app, freshRemote);
            }
            Diag.log(app, "fav sync pre-upload reread lyrics=" + freshRemote.lyrics.size()
                    + " offsets=" + freshRemote.offsets.size());
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(new Date());
        String name = FILE_PREFIX + "-" + stamp + FILE_SUFFIX;
        final byte[] data;
        synchronized (Favorite.STATE_LOCK) {
            if (gen != generation) {
                throw new IOException("已退出登录/切换账号，收藏同步已取消");
            }
            // buildJson 会读取墓碑/歌词/删除事件；与切换账号同锁，避免把新账号的本机状态拼进旧账号上传。
            data = buildJson(app, items, baseRemoteJson).getBytes(StandardCharsets.UTF_8);
        }
        if (data.length > SLICE_SIZE) {
            throw new IOException("favorites file too large");
        }
        WebUploader uploader = new WebUploader(app, cookies);
        if (!uploader.upload(name, data)) {
            Diag.log(app, "fav sync upload failed name=" + name);
            return null;
        }
        // 提交接口有时返回空 body；以“云盘里确实出现这个文件”为成功判据
        CloudList after = listCloudFiles(app, cookies, false);
        boolean found = false;
        for (CloudFile f : after.files) {
            if (name.equals(f.name)) {
                found = true;
                break;
            }
        }
        if (!found) {
            Diag.log(app, "fav sync upload verify failed name=" + name);
            return null;
        }
        return name;
    }

    private static String buildJson(Context app, List<Favorite.Item> items, String previousRemoteJson) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "云盘音乐");
        root.put("format", 1);
        root.put("updatedAt", System.currentTimeMillis());
        root.put("note", "由云盘音乐 App 自动维护的收藏名单，按歌曲文件名/ID 匹配；请勿手动删除此文件。");
        JSONArray arr = new JSONArray();
        if (items != null) {
            for (Favorite.Item item : items) {
                if (item == null || item.name == null || item.name.length() == 0) {
                    continue;
                }
                JSONObject o = new JSONObject();
                if (item.id != null && item.id.length() > 0) {
                    o.put("id", item.id);
                }
                o.put("name", item.name);
                o.put("size", item.size);
                o.put("addedAt", item.addedAt);
                arr.put(o);
            }
        }
        root.put("favorites", arr);
        // 同步标准 v2：取消收藏墓碑（addedAt 对 removedAt，时间较新者胜、相同时间删除优先）
        root.put("favoriteRemoved", FavTombstone.toJson(app));
        // 自定义歌词 + 歌词时间偏移随收藏名单一起云同步（旧版本会忽略这两个字段）
        LyricSync.appendToJson(app, root, previousRemoteJson);
        // 已从曲库删除/恢复的墓碑事件（9.9.8）
        DeletedSync.appendToJson(app, root);
        return root.toString(2);
    }

    private static ArrayList<Favorite.Item> parseItems(String text) {
        try {
            JSONObject root = new JSONObject(text);
            JSONArray arr = root.optJSONArray("favorites");
            if (arr == null) {
                arr = root.optJSONArray("list");
            }
            if (arr == null) {
                return null;
            }
            ArrayList<Favorite.Item> out = new ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String name = o.optString("name", "");
                if (name.length() == 0) {
                    name = o.optString("fileName", "");
                }
                String id = o.optString("id", "");
                if (name.length() == 0 && id.length() == 0) {
                    continue;
                }
                out.add(new Favorite.Item(id, name, o.optLong("size", 0L), o.optLong("addedAt", 0L)));
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static List<Song> readLibrary(Context app) {
        ArrayList<Song> out = new ArrayList<>();
        File file = AccountScope.libraryFile(app);
        if (!file.exists() || file.length() <= 0) {
            return out;
        }
        try {
            byte[] data = readAll(new FileInputStream(file));
            JSONArray arr = new JSONArray(new String(data, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String id = o.optString("id", "");
                String name = o.optString("name", "");
                if (id.length() == 0 || name.length() == 0) {
                    continue;
                }
                out.add(new Song(id, name, o.optLong("size", 0L)));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 网页版上传接口（person/initMultiUpload → getMultiUploadUrls → PUT → commit）
    // ------------------------------------------------------------------

    private static final class WebUploader {
        final Context app;
        final String cookies;
        final String sessionKey;
        final String pkId;
        final PublicKey publicKey;

        WebUploader(Context app, String cookies) throws Exception {
            this.app = app;
            this.cookies = cookies;
            HttpResult ub = request("GET", CLOUD + "/api/portal/v2/getUserBriefInfo.action",
                    cloudHeaders(cookies), null, false);
            if (ub.code != 200) {
                throw new IOException("session http=" + ub.code);
            }
            JSONObject u = new JSONObject(ub.text);
            if (u.optInt("res_code", -1) != 0) {
                throw new IOException("session res_code=" + u.optInt("res_code", -1));
            }
            sessionKey = u.optString("sessionKey", "");
            if (sessionKey.length() == 0) {
                throw new IOException("missing sessionKey");
            }
            HttpResult rsa = request("GET", CLOUD + "/api/security/generateRsaKey.action",
                    cloudHeaders(cookies), null, false);
            if (rsa.code != 200) {
                throw new IOException("rsa http=" + rsa.code);
            }
            JSONObject r = new JSONObject(rsa.text);
            pkId = r.optString("pkId", "");
            String pub = r.optString("pubKey", "");
            if (pub.length() == 0 || pkId.length() == 0) {
                throw new IOException("missing rsa key");
            }
            if (!pub.contains("BEGIN")) {
                pub = "-----BEGIN PUBLIC KEY-----\n" + pub + "\n-----END PUBLIC KEY-----";
            }
            String b64 = pub.replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s+", "");
            byte[] der = Base64.decode(b64, Base64.DEFAULT);
            publicKey = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(der));
        }

        boolean upload(String fileName, byte[] data) throws Exception {
            String md5Hex = md5Hex(data);
            String md5B64 = Base64.encodeToString(MessageDigest.getInstance("MD5").digest(data), Base64.NO_WRAP);
            TreeMap<String, String> init = new TreeMap<>();
            init.put("parentFolderId", ROOT_FOLDER);
            init.put("fileName", URLEncoder.encode(fileName, "UTF-8"));
            init.put("fileSize", String.valueOf(data.length));
            init.put("sliceSize", String.valueOf(SLICE_SIZE));
            init.put("lazyCheck", "1");
            HttpResult initRes = call("initMultiUpload", init);
            if (initRes.code != 200) {
                Diag.log(app, "fav upload init http=" + initRes.code);
                return false;
            }
            JSONObject initJson = new JSONObject(initRes.text);
            if (!"SUCCESS".equals(initJson.optString("code", ""))) {
                Diag.log(app, "fav upload init code=" + initJson.optString("code", "?"));
                return false;
            }
            JSONObject initData = initJson.optJSONObject("data");
            String uploadId = initData == null ? "" : initData.optString("uploadFileId", "");
            if (uploadId.length() == 0) {
                return false;
            }

            TreeMap<String, String> urlParams = new TreeMap<>();
            urlParams.put("uploadFileId", uploadId);
            urlParams.put("partInfo", "1-" + md5B64);
            HttpResult urlRes = call("getMultiUploadUrls", urlParams);
            if (urlRes.code != 200) {
                return false;
            }
            JSONObject urlJson = new JSONObject(urlRes.text);
            if (!"SUCCESS".equals(urlJson.optString("code", ""))) {
                return false;
            }
            JSONObject uploadUrls = urlJson.optJSONObject("uploadUrls");
            JSONObject part = uploadUrls == null ? null : uploadUrls.optJSONObject("partNumber_1");
            String requestURL = part == null ? "" : part.optString("requestURL", "");
            String requestHeader = part == null ? "" : part.optString("requestHeader", "");
            if (requestURL.length() == 0) {
                return false;
            }
            Map<String, String> putHeaders = new LinkedHashMap<>();
            for (String item : percentDecode(requestHeader).split("&")) {
                int eq = item.indexOf('=');
                if (eq > 0) {
                    putHeaders.put(item.substring(0, eq), item.substring(eq + 1));
                }
            }
            HttpResult put = request("PUT", requestURL, putHeaders, data, false);
            if (put.code < 200 || put.code >= 300) {
                Diag.log(app, "fav upload put http=" + put.code);
                return false;
            }
            String etag = put.etag == null ? "" : put.etag.replace("\"", "").trim().toUpperCase(Locale.US);
            if (!md5Hex.equals(etag)) {
                Diag.log(app, "fav upload etag mismatch");
                return false;
            }

            TreeMap<String, String> commit = new TreeMap<>();
            commit.put("uploadFileId", uploadId);
            commit.put("fileMd5", md5Hex);
            // 单分片（fileSize <= 10MB）时服务端要求 sliceMd5 == fileMd5
            commit.put("sliceMd5", md5Hex);
            commit.put("lazyCheck", "1");
            commit.put("isLog", "0");
            commit.put("opertype", "1");
            HttpResult commitRes = call("commitMultiUploadFile", commit);
            if (commitRes.code != 200) {
                Diag.log(app, "fav upload commit http=" + commitRes.code);
                return false;
            }
            if (commitRes.text != null && commitRes.text.trim().length() > 0) {
                try {
                    JSONObject c = new JSONObject(commitRes.text);
                    if (c.has("code") && !"SUCCESS".equals(c.optString("code", ""))) {
                        Diag.log(app, "fav upload commit code=" + c.optString("code", "?"));
                        return false;
                    }
                } catch (Throwable ignored) {
                }
            }
            return true;
        }

        private HttpResult call(String endpoint, TreeMap<String, String> params) throws Exception {
            String secret = UUID.randomUUID().toString().replace("-", "").substring(0, 24);
            StringBuilder plain = new StringBuilder();
            for (Map.Entry<String, String> e : params.entrySet()) {
                if (plain.length() > 0) {
                    plain.append('&');
                }
                plain.append(e.getKey()).append('=').append(e.getValue());
            }
            Cipher aes = Cipher.getInstance("AES/ECB/PKCS5Padding");
            aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(secret.substring(0, 16).getBytes(StandardCharsets.UTF_8), "AES"));
            String cipher = hex(aes.doFinal(plain.toString().getBytes(StandardCharsets.UTF_8)));
            long now = System.currentTimeMillis();
            String date = Long.toString(now);
            String path = "/person/" + endpoint;
            String signText = "SessionKey=" + sessionKey + "&Operate=GET&RequestURI=" + path
                    + "&Date=" + date + "&params=" + cipher;
            String sig = hmacSha1(secret, signText);
            Cipher rsa = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            rsa.init(Cipher.ENCRYPT_MODE, publicKey);
            String enc = Base64.encodeToString(rsa.doFinal(secret.getBytes(StandardCharsets.UTF_8)), Base64.NO_WRAP);
            Map<String, String> headers = new LinkedHashMap<>();
            headers.put("Accept", "application/json;charset=UTF-8");
            headers.put("Referer", CLOUD + "/");
            headers.put("Cookie", cookies);
            headers.put("SessionKey", sessionKey);
            headers.put("Signature", sig);
            headers.put("X-Request-Date", date);
            headers.put("X-Request-ID", UUID.randomUUID().toString());
            headers.put("EncryptionText", enc);
            headers.put("PkId", pkId);
            return request("GET", UPLOAD_BASE + endpoint + "?params=" + cipher, headers, null, false);
        }

        private String hmacSha1(String key, String text) throws Exception {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
            return hex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        }
    }

    // ------------------------------------------------------------------
    // HTTP / 加密工具
    // ------------------------------------------------------------------

    private static final class HttpResult {
        final int code;
        final String text;
        final byte[] bytes;
        final String etag;

        HttpResult(int code, String text, byte[] bytes, String etag) {
            this.code = code;
            this.text = text;
            this.bytes = bytes;
            this.etag = etag;
        }
    }

    private static Map<String, String> cloudHeaders(String cookies) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Accept", "application/json;charset=UTF-8");
        h.put("Referer", CLOUD + "/");
        h.put("Cookie", cookies);
        return h;
    }

    private static HttpResult request(String method, String url, Map<String, String> headers,
                                      byte[] body, boolean follow) throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setInstanceFollowRedirects(follow);
            conn.setRequestProperty("User-Agent", UA);
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        conn.setRequestProperty(e.getKey(), e.getValue());
                    }
                }
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(body.length);
                OutputStream out = conn.getOutputStream();
                try {
                    out.write(body);
                } finally {
                    out.close();
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            byte[] bytes = in == null ? new byte[0] : readAll(in);
            String text = new String(bytes, StandardCharsets.UTF_8);
            String etag = conn.getHeaderField("ETag");
            return new HttpResult(code, text, bytes, etag);
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String percentDecode(String s) {
        if (s == null || s.indexOf('%') < 0) {
            return s == null ? "" : s;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%' && i + 2 < s.length()) {
                try {
                    out.write(Integer.parseInt(s.substring(i + 1, i + 3), 16));
                    i += 2;
                    continue;
                } catch (Throwable ignored) {
                }
            }
            byte[] b = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
            out.write(b, 0, b.length);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String md5Hex(byte[] data) throws Exception {
        MessageDigest md = MessageDigest.getInstance("MD5");
        return hex(md.digest(data)).toUpperCase(Locale.US);
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }
}
