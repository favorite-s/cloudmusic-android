/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.webkit.CookieManager;

/**
 * 9.19.16：云盘账号二选一（天翼云盘 / 中国移动云盘）。
 *
 * 两者完全独立、同一时间只保留一个登录态：
 *  - 当前 provider 存 cloud_accounts.active = tianyi | mcloud（默认 tianyi，保持老用户升级后不变）；
 *  - 切到移动云盘：退出本机天翼云盘登录态（与设置页“退出登录”同口径：停播、清收藏/同步/墓碑/歌词偏移与 Cookie；
 *    云盘上的收藏名单和按账号保存的曲库/封面/歌词缓存保留，重新登录天翼可恢复；已下载/本机导入不动）；
 *  - 切回天翼云盘：清本机移动云盘 Authorization 及其网页 Cookie，再走天翼官方登录；
 *  - 两个 provider 的曲库/账号/授权互不混用：移动云盘只读曲库由 McloudActivity 独立维护，不写入天翼 library.json。
 */
public final class CloudAccounts {
    private CloudAccounts() {
    }

    public static final String PREFS = "cloud_accounts";
    public static final String KEY_ACTIVE = "active";
    public static final String TIANYI = "tianyi";
    public static final String MCLOUD = "mcloud";

    public static String active(Context c) {
        if (c == null) return TIANYI;
        String v = c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_ACTIVE, TIANYI);
        return MCLOUD.equals(v) ? MCLOUD : TIANYI;
    }

    public static boolean isMcloud(Context c) {
        return MCLOUD.equals(active(c));
    }

    public static boolean isTianyi(Context c) {
        return !isMcloud(c);
    }

    public static void setActive(Context c, String provider) {
        if (c == null) return;
        String p = MCLOUD.equals(provider) ? MCLOUD : TIANYI;
        c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_ACTIVE, p).commit();
        try {
            Diag.log(c.getApplicationContext(), "cloud account active=" + p);
        } catch (Throwable ignored) {
        }
    }

    /** 天翼云盘是否已有登录 Cookie（与 LoginActivity.hasLoginCookie 同口径）。 */
    public static boolean hasTianyiLogin() {
        try {
            String cookies = CookieManager.getInstance().getCookie("https://cloud.189.cn");
            if (cookies == null) return false;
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

    public static boolean hasActiveLogin(Context c) {
        if (isMcloud(c)) return McloudClient.hasAuth(c);
        return hasTianyiLogin();
    }

    /** 与设置页“退出登录”相同的本机天翼账号清理（不含 Cookie 删除，Cookie 在下面异步删）。 */
    private static void clearTianyiLocalState(Context app) {
        try {
            PlayerService.stopNow();
        } catch (Throwable ignored) {
        }
        try {
            FavoritesSync.resetForLogout(app);
        } catch (Throwable ignored) {
        }
        try {
            Favorite.clear(app);
        } catch (Throwable ignored) {
        }
        try {
            Deleted.clearAll(app);
        } catch (Throwable ignored) {
        }
        // 切换 provider 不清 AccountScope 的已保存 owner 指针（离线切回天翼仍能读回原账号曲库缓存）；
        // 只清当前内存歌词轴。真正退出登录仍由设置页调用 LyricSync.onLogout。
        try { LyricBus.pendingLyric = null; LyricLive.clear(); LyricLive.offset = 0; } catch (Throwable ignored) {}
        try {
            app.getSharedPreferences("playback", Context.MODE_PRIVATE).edit()
                    .putString("title", "").putInt("pos", 0).putLong("ts", 0L).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void removeAllCookiesThen(final Runnable after) {
        final Handler main = new Handler(Looper.getMainLooper());
        try {
            CookieManager cm = CookieManager.getInstance();
            cm.removeAllCookies(value -> {
                try {
                    cm.flush();
                } catch (Throwable ignored) {
                }
                main.post(after);
            });
        } catch (Throwable t) {
            main.post(after);
        }
    }

    /**
     * 9.19.33：切换账号只切换 active provider 与当前工作状态，不再清除天翼 Cookie / 移动授权 →
     * 两个账号可同时保留登录态，来回切换无需重新扫码。真正退出登录仍走设置页“退出登录”。
     */
    public static void switchToMcloud(final Context context, final Runnable afterSwitch) {
        final Context app = context.getApplicationContext();
        clearTianyiLocalState(app);
        setActive(app, MCLOUD);
        if (afterSwitch != null) afterSwitch.run();
    }

    /** 切回天翼：同样保留移动云盘加密授权，仅清当前共享工作状态并切 active。 */
    public static void switchToTianyi(final Context context, final Runnable afterSwitch) {
        final Context app = context.getApplicationContext();
        // 9.19.18：移动云盘账号退出同样清共享的本机收藏/墓碑/歌词偏移/设备播放态，
        // 否则切回天翼后会把移动云盘期间的收藏/墓碑混进天翼账号（两边必须独立）。
        clearTianyiLocalState(app);
        try {
            PlayerService.stopNow();
        } catch (Throwable ignored) {
        }
        setActive(app, TIANYI);
        if (afterSwitch != null) afterSwitch.run();
    }

    /** 移动授权失效或确认换成另一手机号：清掉共享工作态与旧 owner 指针，绝不把旧账号数据交给新账号。 */
    public static void onMcloudAccountLostOrChanged(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        clearTianyiLocalState(app);
        try { AccountScope.clearCurrent(app); } catch (Throwable ignored) {}
    }

    public static void openMcloudFresh(Context c) {
        Intent i = new Intent(c, McloudActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        c.startActivity(i);
    }

    public static void openMainFresh(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        c.startActivity(i);
    }

    public static void openTianyiLoginFresh(Context c) {
        Intent i = new Intent(c, LoginActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        c.startActivity(i);
    }
}
