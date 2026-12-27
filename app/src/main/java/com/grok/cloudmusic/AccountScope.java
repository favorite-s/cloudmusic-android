/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;

/**
 * 账号级缓存目录（2026-12-19，9.14.0）。
 *
 * <p>歌词缓存（.lrc/.chosen/.off）、封面缓存（.img/.miss）和自定义歌词 prefs 都按登录账号分开：
 * `files/accounts/<accountKey>/meta`、`files/accounts/<accountKey>/cover`、
 * `chosen_lyric_<accountKey>`。换账号只是切目录，原账号缓存保留，切回时不用重新下载。
 *
 * <p>accountKey 来自云盘接口 `getUserBriefInfo.action` 的 `encryptAccount`（账号稳定标识，
 * 与设备无关、同一账号多台设备相同）。旧版未分账号的 `files/meta`、`files/cover`、
 * `chosen_lyric` 在首次得知 key 时迁移进当前账号目录；退出登录只清当前账号指针，不删缓存。
 */
public final class AccountScope {

    private static final String PREF = "account_scope";
    private static final String KEY = "key";
    private static final String LABEL = "label";
    private static final Object LOCK = new Object();

    /** null = 还未从 SharedPreferences 读；空串 = 当前没有已知账号（未登录/已退出）。 */
    private static volatile String sKey = null;
    private static volatile String sLabel = "";
    private static volatile boolean discovering;
    /** 9.19.26：登录态代次；clearCurrent 自增并断开在途发现请求，旧响应不能复活已退出账号。 */
    private static long sessionEpoch;
    private static volatile HttpURLConnection discoveringConn;

    private AccountScope() {
    }

    public static void ensureLoaded(Context context) {
        if (context == null || sKey != null) {
            return;
        }
        synchronized (LOCK) {
            if (sKey != null) {
                return;
            }
            try {
                SharedPreferences sp = context.getApplicationContext()
                        .getSharedPreferences(PREF, Context.MODE_PRIVATE);
                sKey = sp.getString(KEY, "");
                sLabel = sp.getString(LABEL, "");
            } catch (Throwable t) {
                sKey = "";
                sLabel = "";
            }
        }
    }

    public static String currentKey(Context context) {
        // 9.19.19：云盘账号二选一后，账号级曲库/歌词/封面缓存按 provider+手机号独立命名空间。
        // 移动云盘不依赖天翼的 encryptAccount/cookie 发现，直接由已保存的授权推导稳定 key。
        if (context != null && CloudAccounts.isMcloud(context.getApplicationContext())) {
            String phone = McloudClient.phoneFromAuth(McloudClient.storedAuth(context.getApplicationContext()));
            String digits = phone == null ? "" : phone.replaceAll("[^0-9A-Za-z]", "");
            return "mcloud_" + (digits.length() == 0 ? "default" : digits);
        }
        ensureLoaded(context);
        String k = sKey;
        return k == null ? "" : k;
    }

    public static String currentLabel(Context context) {
        if (context != null && CloudAccounts.isMcloud(context.getApplicationContext())) {
            return McloudClient.maskPhone(McloudClient.phoneFromAuth(McloudClient.storedAuth(context.getApplicationContext())));
        }
        ensureLoaded(context);
        return sLabel == null ? "" : sLabel;
    }

    public static boolean hasAccount(Context context) {
        return currentKey(context).length() > 0;
    }

    /** `files/accounts/<key>`；没有 key 时返回 `files` 本身（旧路径 fallback）。 */
    public static File accountDir(Context context) {
        ensureLoaded(context);
        String k = currentKey(context);
        if (k.length() == 0) {
            return context.getFilesDir();
        }
        return new File(new File(context.getFilesDir(), "accounts"), k);
    }

    /**
     * 云盘扫描曲库（library.json）跟账号走：accounts/&lt;key&gt;/library.json。
     * 没有账号时才退回旧的 files/library.json（登录页/旧版兼容）；旧全局库在首次得知
     * 账号 key 时由 migrateLegacyLibrary 迁到当前账号，避免换号看到上一账号的曲库。
     */
    public static File libraryFile(Context context) {
        ensureLoaded(context);
        String k = currentKey(context);
        if (k.length() == 0) {
            return new File(context.getFilesDir(), "library.json");
        }
        File dir = accountDir(context);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return new File(dir, "library.json");
    }

    /** 9.18.0 → 9.19：把旧的全局 files/library.json 移到当前账号目录（只做一次）。 */
    public static void migrateLegacyLibrary(Context context) {
        try {
            File legacy = new File(context.getFilesDir(), "library.json");
            File dst = libraryFile(context);
            if (dst.equals(legacy) || dst.exists() || !legacy.exists() || legacy.length() <= 0) {
                return;
            }
            File parent = dst.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(dst.getParentFile(), "library.json.migrate.tmp");
            FileInputStream in = new FileInputStream(legacy);
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                byte[] buf = new byte[32 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.getFD().sync();
            } finally {
                try { out.close(); } catch (Throwable ignored) {}
                try { in.close(); } catch (Throwable ignored) {}
            }
            if (!tmp.renameTo(dst)) {
                tmp.delete();
                return;
            }
            legacy.delete();
        } catch (Throwable ignored) {
        }
    }

    /** 歌词/偏移缓存目录：有账号用 `accounts/<key>/meta`，否则沿用旧的 `files/meta`。 */
    public static File metaDir(Context context) {
        File dir = accountDir(context);
        if (dir.equals(context.getFilesDir())) {
            dir = new File(dir, "meta");
        } else {
            dir = new File(dir, "meta");
        }
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** 封面缓存目录：有账号用 `accounts/<key>/cover`，否则沿用旧的 `files/cover`。 */
    public static File coverDir(Context context) {
        File dir = accountDir(context);
        dir = new File(dir, "cover");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    /** 自定义歌词 prefs：按账号分文件名（`chosen_lyric_<key>`）；无账号时用旧的 `chosen_lyric`。 */
    public static SharedPreferences chosenPrefs(Context context) {
        String k = currentKey(context);
        String name = k.length() == 0 ? "chosen_lyric" : "chosen_lyric_" + k;
        return context.getSharedPreferences(name, Context.MODE_PRIVATE);
    }

    /** 把未分账号的旧缓存迁移到当前账号目录（只在旧 key 为空、首次拿到账号 key 时调用）。 */
    private static void migrateLegacy(Context context, File tMeta, File tCover, String newKey) {
        try {
            File files = context.getFilesDir();
            File oldMeta = new File(files, "meta");
            File oldCover = new File(files, "cover");
            if (oldMeta.isDirectory()) {
                moveChildren(oldMeta, tMeta);
                oldMeta.delete();
            }
            if (oldCover.isDirectory()) {
                moveChildren(oldCover, tCover);
                oldCover.delete();
            }
        } catch (Throwable t) {
            Diag.log(context, "account migrate files fail " + t.getClass().getSimpleName());
        }
        try {
            SharedPreferences oldSp = context.getSharedPreferences("chosen_lyric", Context.MODE_PRIVATE);
            Map<String, ?> all = oldSp.getAll();
            if (all != null && !all.isEmpty()) {
                SharedPreferences target = context.getSharedPreferences("chosen_lyric_" + newKey,
                        Context.MODE_PRIVATE);
                SharedPreferences.Editor e = target.edit();
                for (Map.Entry<String, ?> en : all.entrySet()) {
                    Object v = en.getValue();
                    if (v instanceof String) {
                        e.putString(en.getKey(), (String) v);
                    }
                }
                e.apply();
                oldSp.edit().clear().apply();
                Diag.log(context, "account migrate chosen_lyric keys=" + all.size());
            }
        } catch (Throwable t) {
            Diag.log(context, "account migrate prefs fail " + t.getClass().getSimpleName());
        }
    }

    private static void moveChildren(File src, File dst) {
        File[] kids = src.listFiles();
        if (kids == null) {
            return;
        }
        if (!dst.exists()) {
            dst.mkdirs();
        }
        for (File f : kids) {
            if (f == null) {
                continue;
            }
            File to = new File(dst, f.getName());
            if (to.exists()) {
                if (f.isDirectory() && to.isDirectory()) {
                    moveChildren(f, to);
                }
                continue;
            }
            if (!f.renameTo(to)) {
                // 同文件系统 rename 失败时退回复制（极小概率）
                try {
                    copyTree(f, to);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void copyTree(File src, File dst) throws Exception {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File k : kids) {
                    copyTree(k, new File(dst, k.getName()));
                }
            }
            return;
        }
        FileInputStream in = new FileInputStream(src);
        FileOutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[32 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
        } finally {
            try {
                in.close();
            } catch (Exception ignored) {
            }
            try {
                out.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 把发现到的账号设为当前账号；若之前没有账号（升级首次），迁移旧全局缓存。 */
    public static void activate(Context context, String newKey, String newLabel) {
        if (context == null || newKey == null) {
            return;
        }
        String clean = newKey.replaceAll("[^A-Za-z0-9_-]", "").toLowerCase();
        if (clean.length() == 0) {
            return;
        }
        synchronized (LOCK) {
            ensureLoaded(context);
            String old = currentKey(context);
            File base = new File(new File(context.getFilesDir(), "accounts"), clean);
            File tMeta = new File(base, "meta");
            File tCover = new File(base, "cover");
            tMeta.mkdirs();
            tCover.mkdirs();
            if (old.length() == 0) {
                migrateLegacy(context, tMeta, tCover, clean);
            }
            try {
                context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                        .putString(KEY, clean)
                        .putString(LABEL, newLabel == null ? "" : newLabel)
                        .putLong("updatedAt", System.currentTimeMillis())
                        .apply();
            } catch (Throwable ignored) {
            }
            sKey = clean;
            sLabel = newLabel == null ? "" : newLabel;
        }
        Diag.log(context, "account scope active key=" + (clean.length() > 16 ? clean.substring(0, 12) + "…" : clean)
                + " label=" + newLabel);
    }

    /** 退出登录/换号：只清当前账号指针（缓存目录与 per-account prefs 保留，下次同账号登录可复用）。 */
    public static void clearCurrent(Context context) {
        if (context == null) {
            return;
        }
        synchronized (LOCK) {
            sessionEpoch++;
            HttpURLConnection discovering = discoveringConn;
            discoveringConn = null;
            AccountScope.discovering = false;
            if (discovering != null) {
                try { discovering.disconnect(); } catch (Throwable ignored) { }
            }
            ensureLoaded(context);
            sKey = "";
            sLabel = "";
            try {
                context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                        .remove(KEY).remove(LABEL).apply();
            } catch (Throwable ignored) {
            }
        }
        Diag.log(context, "account scope cleared (caches kept)");
    }

    /** 读取云盘用户信息，拿到 encryptAccount 并激活账号缓存目录；失败静默（下次再试）。 */
    private static void fetchAndActivate(Context app, String cookies) {
        final long epoch;
        synchronized (LOCK) {
            if (cookies == null || cookies.length() == 0) {
                return;
            }
            discovering = true;
            epoch = sessionEpoch;
        }
        HttpURLConnection conn = null;
        InputStream in = null;
        try {
            conn = (HttpURLConnection) new URL(
                    "https://cloud.189.cn/api/portal/v2/getUserBriefInfo.action").openConnection();
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(6000);
            conn.setRequestProperty("User-Agent", LoginActivity.DESKTOP_UA);
            conn.setRequestProperty("Accept", "application/json;charset=UTF-8");
            conn.setRequestProperty("Referer", "https://cloud.189.cn/");
            conn.setRequestProperty("Cookie", cookies);
            discoveringConn = conn;
            int code = conn.getResponseCode();
            if (code != 200) {
                return;
            }
            in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 128 * 1024) {
                    break;
                }
            }
            JSONObject o = new JSONObject(new String(out.toByteArray(), "UTF-8"));
            if (o.optInt("res_code", -1) != 0) {
                return;
            }
            String enc = o.optString("encryptAccount", "");
            if (enc.length() == 0) {
                return;
            }
            synchronized (LOCK) {
                if (epoch != sessionEpoch) {
                    Diag.log(app, "account discover stale epoch dropped");
                    return;
                }
                String latestCookies = null;
                try { latestCookies = CookieManager.getInstance().getCookie("https://cloud.189.cn"); } catch (Throwable ignored) { }
                if (latestCookies == null || !cookies.equals(latestCookies)) {
                    Diag.log(app, "account discover stale cookie dropped");
                    return;
                }
                activate(app, enc, o.optString("userAccount", ""));
            }
        } catch (Throwable t) {
            Diag.log(app, "account discover fail " + t.getClass().getSimpleName());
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
            synchronized (LOCK) {
                if (discoveringConn == conn) {
                    discoveringConn = null;
                    discovering = false;
                }
            }
        }
    }

    /**
     * 启动/登录时调用：若还不知道当前账号，最多等 timeoutMs 获取一次账号信息。
     * 正常启动（已存 key）立即返回；只有升级后首次、刚登录、或上次获取失败时才会等网络。
     */
    public static void discoverBlocking(Context context, long timeoutMs) {
        if (context == null) {
            return;
        }
        ensureLoaded(context);
        if (currentKey(context).length() > 0) {
            return;
        }
        final Context app = context.getApplicationContext();
        final String cookies;
        try {
            cookies = CookieManager.getInstance().getCookie("https://cloud.189.cn");
        } catch (Throwable t) {
            return;
        }
        if (cookies == null || cookies.length() == 0) {
            return;
        }
        final Object done = new Object();
        final boolean[] finished = new boolean[]{false};
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    fetchAndActivate(app, cookies);
                } finally {
                    synchronized (done) {
                        finished[0] = true;
                        done.notifyAll();
                    }
                }
            }
        }, "account-discover");
        t.setDaemon(true);
        t.start();
        long end = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        synchronized (done) {
            while (!finished[0]) {
                long left = end - System.currentTimeMillis();
                if (left <= 0) {
                    break;
                }
                try {
                    done.wait(left);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
    }
}
