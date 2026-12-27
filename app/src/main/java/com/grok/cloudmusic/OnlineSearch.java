/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 第二版：在线搜索的两个免登录公开源（flac.music.hi.cn 的酷我聚合、GD音乐台公开 API）。
 *
 * <p>只使用站点公开页面自己发出的请求格式，不绕登录/验证码/付费墙。两个源都是第三方聚合，
 * 链接与可用性随时可能变化，所以失败时保留可读错误、重试由用户触发。GD 文档限速
 * 5 次/10 秒、10 次/60 秒，本类用一个进程内滑动窗口串行等待，避免超额。
 */
public class OnlineSearch {
    public static final String PREFS = "online_search";
    public static final String DEF_FLAC = "https://flac.music.hi.cn";
    /** GD 官网 2026-12 起改用同域带时间签名的 api.php；旧 music-api 域名会被 Cloudflare 521。
     *  国内直连走 music.gdstudio.org（手机不开代理也可访问）；国际版 xyz 留给有代理的 PC。 */
    public static final String DEF_GD = "https://music.gdstudio.org/api.php";
    public static final String OLD_GD = "https://music-api.gdstudio.xyz/api.php";
    public static final String OLD_GD_XYZ = "https://music.gdstudio.xyz/api.php";
    public static final int QUALITY_LOSSLESS = 0;
    public static final int QUALITY_MP3 = 1;
    public static final int QUALITY_SMALL = 2;

    private static final String UA = "Mozilla/5.0 (Linux; Android 17; Pixel 7) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36";

    public static class Option {
        public String format;
        public int bitrate;
        public long size;
        public String sizeText;
        public String level;
    }

    /** 一条在线搜索结果。sourceKind=flac 时带 time/sign/options；gd 时在取链时按音质顺序询问。 */
    public static class Track {
        public String key;
        public String sourceKind;
        public String sourceLabel;
        public String sourceDetail;
        public String id;
        public String name = "";
        public String artist = "";
        public String album = "";
        public String picUrl = "";
        public String picId = "";
        /** 懒加载缓存：GD 的封面要先走 types=pic；flac 源 search 已带 pic_url。 */
        public String coverUrl = "";
        public long durationMs;
        public String keyword = "";
        public long time;
        public String sign = "";
        public String apiBase = "";
        public String apiToken = "";
        public String gdSource = "";
        // LX Music 自定义音源：平台（wy/tx/kw/kg/mg/qs…）、来源脚本 id、musicInfo 原始 JSON、音质摘要。
        public String lxPlatform = "";
        public String lxSearchSourceId = "";
        public String lxMusicInfo = "";
        public String qualityText = "";
        public final ArrayList<Option> options = new ArrayList<Option>();

        public String displayName() {
            return name == null ? "" : name;
        }

        public String artistText() {
            return artist == null || artist.length() == 0 ? "未知歌手" : artist;
        }

        public String durationText() {
            if (durationMs <= 0) {
                return "";
            }
            long sec = durationMs / 1000L;
            return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
        }

        public String qualitySummary() {
            if (qualityText != null && qualityText.length() > 0) {
                return qualityText;
            }
            if (options.isEmpty()) {
                return "无损优先 · 取链确认";
            }
            Option best = null;
            for (Option o : options) {
                if (best == null || rankFor(o, QUALITY_LOSSLESS) < rankFor(best, QUALITY_LOSSLESS)) {
                    best = o;
                }
            }
            if (best == null) {
                return "";
            }
            String f = best.format == null ? "" : best.format.toUpperCase(Locale.US);
            String s = f + (best.bitrate > 0 ? " " + best.bitrate + "k" : "");
            if (best.size > 0) {
                s += " · " + prettyBytes(best.size);
            }
            return s;
        }
    }

    public static class Resolved {
        public String url;
        public String format = "";
        public int bitrate;
        public long sizeBytes;
        public String qualityLabel = "";
        /** LX 取链返回的 referer（上传/下载时使用；为空不发送）。 */
        public String referer = "";
    }

    public static class SearchResult {
        public final ArrayList<Track> tracks = new ArrayList<Track>();
        public final ArrayList<String> errors = new ArrayList<String>();
    }

    public interface Callback {
        void onDone(SearchResult result);
    }

    private static final ExecutorService SEARCH_POOL = Executors.newCachedThreadPool();
    /** 各在线源并行搜索，整体最多等 7 秒；某个源慢/限速不再拖住其他源。 */
    private static final ExecutorService SOURCE_POOL = Executors.newCachedThreadPool();
    private static final long SOURCE_TIMEOUT_MS = 10000L;
    /** 一旦有一个源成功返回，其余慢源最多再等这么久就跳过（快源结果不被慢源拖到 10 秒）。 */
    private static final long FIRST_RESULT_GRACE_MS = 1200L;
    /** LX 脚本首次要下载/初始化 17 个脚本并跑多个搜索平台，单独放宽总等待。 */
    private static final long LX_SEARCH_TIMEOUT_MS = 60000L;
    /** 搜索遇到 GD 限速时最多等 2.5 秒，超过就跳过该源（不再干等 49 秒）。 */
    private static final long GD_SEARCH_MAX_WAIT_MS = 2500L;

    private static class SourceTaskResult {
        ArrayList<Track> tracks = new ArrayList<Track>();
        String error = "";
        long ms;
    }

    /** 相同关键词 + 相同源配置 90 秒内复用结果；重复搜索/误触不再重新等网络。 */
    private static class CachedSearch {
        SearchResult result;
        long at;
    }
    private static final LinkedHashMap<String, CachedSearch> SEARCH_CACHE = new LinkedHashMap<String, CachedSearch>();
    private static final long SEARCH_CACHE_TTL_MS = 90000L;
    private static volatile long SOURCE_REVISION = 1L;

    // ------------------------------------------------------------------
    // 设置（online_search SharedPreferences）
    // ------------------------------------------------------------------

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean enabled(Context c) {
        return sp(c).getBoolean("enabled", false);
    }

    public static void setEnabled(Context c, boolean v) {
        sp(c).edit().putBoolean("enabled", v).apply();
        invalidateSearchCache();
    }

    private static void invalidateSearchCache() {
        SOURCE_REVISION++;
        synchronized (SEARCH_CACHE) {
            SEARCH_CACHE.clear();
        }
    }

    /** 一条用户可添加/编辑/启停的在线音乐「连接」。 */
    public static class Source {
        public String id = "";
        public String name = "";
        public String type = "gd";       // flac（flac.music.hi.cn 兼容）、gd（GD音乐台/兼容 API）或 lx（LX Music 自定义音源脚本）
        public String baseUrl = "";
        public String token = "";
        public String gdSource = "netease"; // gd 类型用：netease / joox / 自定义 API 的 source 值
        public boolean enabled = true;

        public boolean isFlac() {
            return "flac".equals(type);
        }

        public boolean isLx() {
            return "lx".equals(type);
        }

        /** LX 连接使用的是设置页直接粘贴/导入的本地脚本文本（baseUrl 存的是 lxtext://local/… 引用）。 */
        public boolean isLocalLx() {
            return isLx() && LxScriptStore.isLocalRef(baseUrl);
        }

        public String title() {
            String n = name == null ? "" : name.trim();
            if (n.length() == 0) {
                n = "未命名连接";
            }
            return n;
        }
    }

    private static final Object SOURCE_LOCK = new Object();

    public static ArrayList<Source> loadSources(Context c) {
        synchronized (SOURCE_LOCK) {
            String raw = sp(c).getString("sources", null);
            if (raw == null) {
                ArrayList<Source> defs = defaultSources();
                saveSources(c, defs);
                return defs;
            }
            ArrayList<Source> out = new ArrayList<Source>();
            boolean migrated = false;
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) {
                        continue;
                    }
                    Source s = new Source();
                    s.id = o.optString("id", "");
                    s.name = o.optString("name", "");
                    String typeRaw = o.optString("type", "gd");
                    s.type = "flac".equals(typeRaw) ? "flac" : ("lx".equals(typeRaw) ? "lx" : "gd");
                    s.baseUrl = o.optString("baseUrl", "");
                    s.token = o.optString("token", "");
                    s.gdSource = o.optString("gdSource", "netease");
                    s.enabled = o.optBoolean("enabled", true);
                    // 自动刷新已保存的旧 GD 地址到官网带签名的新接口（旧 music-api 域名已 521）。
                    if (!s.isFlac() && !s.isLx()) {
                        String gdNorm = normalizeGdBase(s.baseUrl);
                        if (OLD_GD.equalsIgnoreCase(gdNorm) || OLD_GD_XYZ.equalsIgnoreCase(gdNorm)) {
                            s.baseUrl = DEF_GD;
                            migrated = true;
                        }
                    }
                    if (s.id.length() == 0) {
                        s.id = newSourceId();
                    }
                    out.add(s);
                }
            } catch (Throwable ignored) {
            }
            if (migrated) {
                // 只改地址，不动 token / source / enabled；reentrant SOURCE_LOCK。
                saveSources(c, out);
            }
            return out;
        }
    }

    public static void saveSources(Context c, List<Source> list) {
        synchronized (SOURCE_LOCK) {
            JSONArray arr = new JSONArray();
            if (list != null) {
                for (Source s : list) {
                    if (s == null) {
                        continue;
                    }
                    try {
                        JSONObject o = new JSONObject();
                        o.put("id", s.id);
                        o.put("name", s.name == null ? "" : s.name);
                        o.put("type", s.isFlac() ? "flac" : (s.isLx() ? "lx" : "gd"));
                        o.put("baseUrl", s.baseUrl == null ? "" : s.baseUrl.trim());
                        o.put("token", s.token == null ? "" : s.token.trim());
                        o.put("gdSource", s.gdSource == null ? "" : s.gdSource.trim());
                        o.put("enabled", s.enabled);
                        arr.put(o);
                    } catch (Throwable ignored) {
                    }
                }
            }
            sp(c).edit().putString("sources", arr.toString()).apply();
            invalidateSearchCache();
        }
    }

    public static String newSourceId() {
        return "src-" + java.util.UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    private static Source source(String id, String name, String type, String url, String gdSource) {
        Source s = new Source();
        s.id = id;
        s.name = name;
        s.type = type;
        s.baseUrl = url;
        s.gdSource = gdSource == null ? "" : gdSource;
        s.enabled = true;
        return s;
    }

    /** 公开正式版不提供任何预置在线源/脚本；所有来源必须由用户自行添加配置。 */
    public static ArrayList<Source> defaultSources() {
        return new ArrayList<Source>();
    }

    public static Source sourceById(Context c, String id) {
        if (id == null) {
            return null;
        }
        for (Source s : loadSources(c)) {
            if (id.equals(s.id)) {
                return s;
            }
        }
        return null;
    }

    public static int qualityMode(Context c) {
        int m = sp(c).getInt("quality", QUALITY_LOSSLESS);
        if (m < 0 || m > 2) {
            m = QUALITY_LOSSLESS;
        }
        return m;
    }

    public static void setQualityMode(Context c, int m) {
        sp(c).edit().putInt("quality", m).apply();
    }

    private static String normalizeFlacBase(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 0) {
            return "";
        }
        if (!s.matches("(?i)^https?://.*")) {
            s = "https://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        return s;
    }

    private static String normalizeGdBase(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() == 0) {
            return "";
        }
        if (!s.matches("(?i)^https?://.*")) {
            s = "https://" + s;
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length() - 1);
        }
        String low = s.toLowerCase(Locale.US);
        if (!low.contains("/api.php") && !s.contains("?")) {
            s += "/api.php";
        }
        return s;
    }

    public static boolean isOfficialGd(String base) {
        return DEF_GD.equals(normalizeGdBase(base));
    }

    /** 2026-12 起官网同域 api.php 需要 s=签名；只对这个官方域启用签名的 GET。 */
    private static boolean isSignedGdUrl(String url) {
        try {
            URL u = new URL(url);
            return "music.gdstudio.org".equalsIgnoreCase(u.getHost())
                    && (u.getPath() == null || u.getPath().endsWith("/api.php"));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean anySourceEnabled(Context c) {
        for (Source s : loadSources(c)) {
            if (s.enabled && s.baseUrl != null && s.baseUrl.trim().length() > 0) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 异步入口
    // ------------------------------------------------------------------

    public static void searchAsync(final Context context, final String keyword, final Callback cb) {
        final Context app = context.getApplicationContext();
        LxRuntime.wake();
        SEARCH_POOL.execute(new Runnable() {
            @Override
            public void run() {
                SearchResult r;
                try {
                    r = searchAll(app, keyword);
                } catch (Throwable t) {
                    r = new SearchResult();
                    r.errors.add("搜索失败：" + shortMessage(t));
                }
                cb.onDone(r);
            }
        });
    }

    public static SearchResult searchAll(Context ctx, String keyword) {
        SearchResult out = new SearchResult();
        final String kw = keyword == null ? "" : keyword.trim();
        if (kw.length() == 0) {
            out.errors.add("请输入歌名或歌手");
            return out;
        }
        if (!enabled(ctx)) {
            out.errors.add("在线搜索未开启：到「设置 → 在线搜索」打开");
            return out;
        }
        if (!anySourceEnabled(ctx)) {
            out.errors.add("没有启用任何在线连接：请到「设置 → 在线搜索 → 管理连接」添加或启用");
            return out;
        }
        final String cacheKey = kw.toLowerCase(Locale.ROOT) + "|" + SOURCE_REVISION;
        synchronized (SEARCH_CACHE) {
            CachedSearch cs = SEARCH_CACHE.get(cacheKey);
            if (cs != null && System.currentTimeMillis() - cs.at < SEARCH_CACHE_TTL_MS) {
                SearchResult copy = new SearchResult();
                copy.tracks.addAll(cs.result.tracks);
                copy.errors.addAll(cs.result.errors);
                Diag.log(ctx, "online search cache hit qlen=" + kw.length());
                return copy;
            }
        }
        ArrayList<Source> sources = loadSources(ctx);
        ArrayList<Source> active = new ArrayList<Source>();
        ArrayList<Source> lxSources = new ArrayList<Source>();
        ArrayList<Future<SourceTaskResult>> futures = new ArrayList<Future<SourceTaskResult>>();
        for (Source s : sources) {
            if (!s.enabled) {
                continue;
            }
            if (s.isLx()) {
                if (s.baseUrl == null || s.baseUrl.trim().length() == 0) {
                    out.errors.add(s.title() + "：脚本地址为空");
                } else {
                    lxSources.add(s);
                }
                continue;
            }
            String base = s.isFlac() ? normalizeFlacBase(s.baseUrl) : normalizeGdBase(s.baseUrl);
            if (base.length() == 0) {
                out.errors.add(s.title() + "：接口地址为空");
                continue;
            }
            if (!s.isFlac() && (s.gdSource == null || s.gdSource.trim().length() == 0)) {
                out.errors.add(s.title() + "：子源 source 为空");
                continue;
            }
            final Source src = s;
            final String finalBase = base;
            active.add(s);
            futures.add(SOURCE_POOL.submit(new java.util.concurrent.Callable<SourceTaskResult>() {
                @Override
                public SourceTaskResult call() {
                    SourceTaskResult tr = new SourceTaskResult();
                    long t0 = System.currentTimeMillis();
                    try {
                        ArrayList<Track> list;
                        if (src.isFlac()) {
                            list = searchFlac(finalBase, kw);
                        } else {
                            list = searchGd(finalBase, src.token, src.gdSource.trim(),
                                    isOfficialGd(finalBase), kw, 20);
                        }
                        decorate(list, src);
                        tr.tracks = list;
                    } catch (Throwable t) {
                        tr.error = shortMessage(t);
                    }
                    tr.ms = System.currentTimeMillis() - t0;
                    return tr;
                }
            }));
        }
        final Future<SearchResult> lxFuture;
        final long lxStartAt = System.currentTimeMillis();
        if (!lxSources.isEmpty()) {
            lxFuture = SOURCE_POOL.submit(new java.util.concurrent.Callable<SearchResult>() {
                @Override
                public SearchResult call() {
                    long t0 = System.currentTimeMillis();
                    try {
                        SearchResult r = LxRuntime.search(ctx, kw);
                        Diag.log(ctx, "lx search aggregate ms=" + (System.currentTimeMillis() - t0)
                                + " n=" + r.tracks.size() + " errors=" + r.errors.size());
                        return r;
                    } catch (Throwable t) {
                        SearchResult r = new SearchResult();
                        r.errors.add("LX 音源：" + shortMessage(t));
                        return r;
                    }
                }
            });
        } else {
            lxFuture = null;
        }
        long deadline = System.currentTimeMillis() + SOURCE_TIMEOUT_MS;
        final SourceTaskResult[] results = new SourceTaskResult[active.size()];
        final boolean[] finished = new boolean[active.size()];
        int remaining = active.size();
        long firstSuccessAt = 0L;
        while (remaining > 0) {
            long now = System.currentTimeMillis();
            long until = deadline;
            if (firstSuccessAt > 0L) {
                until = Math.min(until, firstSuccessAt + FIRST_RESULT_GRACE_MS);
            }
            for (int i = 0; i < active.size(); i++) {
                if (finished[i] || !futures.get(i).isDone()) {
                    continue;
                }
                finished[i] = true;
                remaining--;
                try {
                    SourceTaskResult tr = futures.get(i).get();
                    results[i] = tr;
                    if (tr != null && tr.error.length() == 0 && !tr.tracks.isEmpty()
                            && firstSuccessAt == 0L) {
                        firstSuccessAt = System.currentTimeMillis();
                    }
                } catch (Throwable t) {
                    SourceTaskResult tr = new SourceTaskResult();
                    tr.error = shortMessage(t);
                    results[i] = tr;
                }
            }
            if (remaining <= 0) {
                break;
            }
            now = System.currentTimeMillis();
            until = deadline;
            if (firstSuccessAt > 0L) {
                until = Math.min(until, firstSuccessAt + FIRST_RESULT_GRACE_MS);
            }
            if (now >= until) {
                break;
            }
            try {
                Thread.sleep(Math.min(80L, until - now));
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        for (int i = 0; i < active.size(); i++) {
            Source s = active.get(i);
            if (!finished[i]) {
                futures.get(i).cancel(true);
                Diag.log(ctx, "online source " + s.title() + " timeout");
                SourceTaskResult tr = new SourceTaskResult();
                tr.error = "超时（已跳过）";
                results[i] = tr;
            }
            SourceTaskResult tr = results[i];
            if (tr == null) {
                continue;
            }
            Diag.log(ctx, "online source " + s.title() + " ms=" + tr.ms
                    + (tr.error.length() > 0 ? " err=" + tr.error : " n=" + tr.tracks.size()));
            if (tr.error.length() > 0) {
                out.errors.add(s.title() + "：" + tr.error);
            } else {
                out.tracks.addAll(tr.tracks);
            }
        }
        if (lxFuture != null) {
            long lxDeadline = lxStartAt + LX_SEARCH_TIMEOUT_MS;
            long remain = lxDeadline - System.currentTimeMillis();
            try {
                if (remain <= 0) {
                    lxFuture.cancel(true);
                    out.errors.add("LX 音源搜索超时（已跳过）");
                } else {
                    SearchResult lr = lxFuture.get(remain, TimeUnit.MILLISECONDS);
                    if (lr != null) {
                        out.tracks.addAll(lr.tracks);
                        out.errors.addAll(lr.errors);
                    }
                }
            } catch (java.util.concurrent.TimeoutException te) {
                lxFuture.cancel(true);
                out.errors.add("LX 音源搜索超时（已跳过）");
            } catch (Throwable t) {
                out.errors.add("LX 音源：" + shortMessage(t));
            }
        }
        // 9.19.37：过滤“下载/安装客户端”类推广音频（酷我聚合/LX 的 kw 等都可能返回）。只按明确的品牌+推广词组合判断，
        // 不按歌名含“下载”单词过滤，避免误杀正常歌曲。
        int promoBefore = out.tracks.size();
        Iterator<Track> promoIt = out.tracks.iterator();
        while (promoIt.hasNext()) {
            Track t = promoIt.next();
            if (isPromotionalTrack(t)) {
                Diag.log(ctx, "online search filtered promo source=" + t.sourceLabel + " name=" + t.name);
                promoIt.remove();
            }
        }
        if (promoBefore != out.tracks.size()) {
            Diag.log(ctx, "online search filtered promo count=" + (promoBefore - out.tracks.size()));
        }
        if (!out.tracks.isEmpty()) {
            synchronized (SEARCH_CACHE) {
                if (SEARCH_CACHE.size() >= 12 && !SEARCH_CACHE.containsKey(cacheKey)) {
                    Iterator<String> it = SEARCH_CACHE.keySet().iterator();
                    if (it.hasNext()) {
                        it.next();
                        it.remove();
                    }
                }
                CachedSearch cs = new CachedSearch();
                cs.result = out;
                cs.at = System.currentTimeMillis();
                SEARCH_CACHE.put(cacheKey, cs);
            }
        }
        return out;
    }

    private static void decorate(List<Track> list, Source s) {
        for (Track t : list) {
            t.sourceLabel = s.title();
            t.sourceDetail = (s.isFlac() ? "" : (s.gdSource + " · ")) + hostOf(s.baseUrl);
            t.key = s.id + "|" + t.key;
        }
    }

    /** 纯函数：识别酷我/其它音乐 App 的下载安装推广音频（供最终结果过滤与单测）。 */
    public static boolean isPromotionalAudio(String name, String artist, String album) {
        String n = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        String a = artist == null ? "" : artist.trim().toLowerCase(Locale.ROOT);
        String al = album == null ? "" : album.trim().toLowerCase(Locale.ROOT);
        String all = n + " " + a + " " + al;
        boolean kuwo = all.contains("酷我") || all.contains("kuwo") || all.contains("kwmusic");
        boolean install = all.contains("下载") || all.contains("安装") || all.contains("客户端")
                || all.contains("app") || all.contains("音乐盒") || all.contains("扫码")
                || all.contains("官网") || all.contains("正版") || all.contains("听歌神器");
        if (kuwo && install) return true;
        if (kuwo && (n.equals("酷我音乐") || n.equals("酷我") || n.equals("kuwo")
                || n.equals("kuwo music") || n.equals("酷我音乐盒"))) return true;
        if (n.startsWith("请下载") || n.contains("下载客户端") || n.contains("下载app")
                || n.contains("扫码下载") || n.contains("点击下载安装")) return true;
        boolean otherBrand = all.contains("酷狗") || all.contains("qq音乐") || all.contains("网易云音乐")
                || all.contains("汽水音乐") || all.contains("咪咕音乐");
        return otherBrand && (all.contains("下载") || all.contains("安装") || all.contains("客户端")
                || all.contains("音乐盒") || all.contains("app"));
    }

    public static boolean isPromotionalTrack(Track t) {
        if (t == null) return false;
        if (isPromotionalAudio(t.name, t.artist, t.album)) return true;
        // 酷我品牌的极短“提示音/广告”片段（明确品牌且 <45 秒）；时长未知(0)不按这条武断过滤。
        String all = (t.name == null ? "" : t.name) + " " + (t.artist == null ? "" : t.artist);
        boolean kuwo = all.contains("酷我") || all.toLowerCase(Locale.ROOT).contains("kuwo");
        return kuwo && t.durationMs > 0 && t.durationMs < 45000L;
    }

    /** 设置页「连接测试」：只做最轻量的一次真实查询，返回多行结果。 */
    public static String testConnections(Context ctx) {
        LxRuntime.wake();
        StringBuilder sb = new StringBuilder();
        ArrayList<Source> sources = loadSources(ctx);
        boolean any = false;
        boolean hasLx = false;
        for (Source s : sources) {
            if (!s.enabled) {
                continue;
            }
            any = true;
            if (s.isLx()) {
                if (s.baseUrl == null || s.baseUrl.trim().length() == 0) {
                    sb.append(s.title()).append("：失败（脚本地址为空）\n");
                } else {
                    hasLx = true;
                }
                continue;
            }
            String base = s.isFlac() ? normalizeFlacBase(s.baseUrl) : normalizeGdBase(s.baseUrl);
            if (base.length() == 0) {
                sb.append(s.title()).append("：失败（接口地址为空）\n");
                continue;
            }
            try {
                List<Track> ts;
                if (s.isFlac()) {
                    ts = searchFlac(base, "晴天");
                } else {
                    if (s.gdSource == null || s.gdSource.trim().length() == 0) {
                        throw new IOException("子源 source 为空");
                    }
                    ts = searchGd(base, s.token, s.gdSource.trim(), isOfficialGd(base), "晴天", 1);
                }
                sb.append(s.title()).append("：可用（返回 ").append(ts.size()).append(" 条）\n");
            } catch (Throwable t) {
                sb.append(s.title()).append("：失败（").append(shortMessage(t)).append("）\n");
            }
        }
        if (hasLx) {
            String lx = LxRuntime.testAll(ctx);
            if (lx != null && lx.length() > 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(lx);
            }
        }
        if (!any) {
            return "没有启用的在线连接。";
        }
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------
    // flac.music.hi.cn（酷我聚合）
    // ------------------------------------------------------------------

    private static final Object FLAC_LOCK = new Object();
    private static final Map<String, String> FLAC_COOKIE = new HashMap<String, String>();
    private static long flacLastAt;

    private static String flacCookieHeader(String base) throws IOException {
        if (FLAC_COOKIE.containsKey(base)) {
            return FLAC_COOKIE.get(base);
        }
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
        HttpResp r = http("GET", base + "/", h, null, 15000);
        if (r.code < 200 || r.code >= 400) {
            throw new IOException("首页 HTTP " + r.code);
        }
        String cookie = cookieFromHeaders(r.setCookies);
        FLAC_COOKIE.put(base, cookie);
        return cookie;
    }

    private static String cookieFromHeaders(List<String> headers) {
        StringBuilder sb = new StringBuilder();
        if (headers == null) {
            return "";
        }
        for (String s : headers) {
            if (s == null) {
                continue;
            }
            int semi = s.indexOf(';');
            String pair = (semi >= 0 ? s.substring(0, semi) : s).trim();
            if (pair.length() == 0 || pair.indexOf('=') <= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(pair);
        }
        return sb.toString();
    }

    private static JSONObject flacCall(String base, String act, Map<String, String> params) throws Exception {
        synchronized (FLAC_LOCK) {
            Exception last = null;
            for (int attempt = 0; attempt < 3; attempt++) {
                long now = System.currentTimeMillis();
                long wait = 750L - (now - flacLastAt);
                if (wait > 0) {
                    Thread.sleep(wait);
                }
                flacLastAt = System.currentTimeMillis();
                try {
                    String cookie = flacCookieHeader(base);
                    StringBuilder form = new StringBuilder();
                    for (Map.Entry<String, String> e : params.entrySet()) {
                        if (form.length() > 0) {
                            form.append('&');
                        }
                        form.append(URLEncoder.encode(e.getKey(), "UTF-8"))
                                .append('=').append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
                    }
                    Map<String, String> h = new LinkedHashMap<String, String>();
                    h.put("Accept", "application/json, text/plain, */*");
                    h.put("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
                    h.put("Referer", base + "/");
                    h.put("Origin", base);
                    h.put("X-Requested-With", "XMLHttpRequest");
                    if (cookie.length() > 0) {
                        h.put("Cookie", cookie);
                    }
                    HttpResp r = http("POST", base + "/ajax.php?act=" + act, h, form.toString().getBytes("UTF-8"), 20000);
                    if (r.code != 200) {
                        throw new IOException("HTTP " + r.code);
                    }
                    JSONObject j = new JSONObject(r.text);
                    int code = j.optInt("code", -1);
                    if (code == 0) {
                        return j;
                    }
                    String msg = j.optString("msg", "");
                    last = new IOException(msg.length() > 0 ? msg : "接口返回 " + code);
                    if (code != -1 && code != 500) {
                        break;
                    }
                } catch (Throwable t) {
                    last = t instanceof Exception ? (Exception) t : new IOException(t.getMessage());
                }
                if (attempt < 2) {
                    Thread.sleep(1000L * (attempt + 1));
                    flacLastAt = System.currentTimeMillis();
                }
            }
            if (last != null) {
                throw last;
            }
            throw new IOException("搜索失败");
        }
    }

    public static ArrayList<Track> searchFlac(String base, String keyword) throws Exception {
        Map<String, String> p = new LinkedHashMap<String, String>();
        p.put("platform", "kuwo");
        p.put("keyword", keyword);
        p.put("page", "1");
        p.put("size", "20");
        JSONObject j = flacCall(base, "search", p);
        JSONObject data = j.optJSONObject("data");
        JSONArray list = data == null ? null : data.optJSONArray("list");
        ArrayList<Track> out = new ArrayList<Track>();
        if (list == null) {
            return out;
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject o = list.optJSONObject(i);
            if (o == null) {
                continue;
            }
            Track t = new Track();
            t.sourceKind = "flac";
            t.sourceLabel = "酷我聚合";
            t.sourceDetail = "flac.music.hi.cn";
            t.id = stringOf(o.opt("id"));
            if (t.id.length() == 0) {
                continue;
            }
            t.key = "flac:" + t.id + ":" + base.hashCode();
            t.name = o.optString("name", "");
            t.artist = o.optString("artist", "");
            t.album = o.optString("album_name", "");
            t.picUrl = o.optString("pic_url", "");
            t.picId = o.optString("pic_id", "");
            t.durationMs = parseLong(o.optString("duration", "0")) * 1000L;
            t.keyword = keyword;
            t.time = o.optLong("time", 0L);
            t.sign = o.optString("sign", "");
            t.apiBase = base;
            JSONArray mi = o.optJSONArray("minfo");
            if (mi != null) {
                for (int k = 0; k < mi.length(); k++) {
                    JSONObject m = mi.optJSONObject(k);
                    if (m == null) {
                        continue;
                    }
                    Option op = new Option();
                    op.format = m.optString("format", "").toLowerCase(Locale.US);
                    op.bitrate = (int) parseLong(m.optString("bitrate", "0"));
                    op.sizeText = m.optString("size", "");
                    op.size = parseSizeText(op.sizeText);
                    op.level = m.optString("level", "");
                    t.options.add(op);
                }
            }
            out.add(t);
        }
        return out;
    }

    private static Resolved resolveFlac(Track t, int qualityMode, boolean allowRefresh) throws Exception {
        ArrayList<Option> opts = new ArrayList<Option>(t.options);
        Collections.sort(opts, new Comparator<Option>() {
            @Override
            public int compare(Option a, Option b) {
                int ra = rankFor(a, qualityMode);
                int rb = rankFor(b, qualityMode);
                if (ra != rb) {
                    return ra - rb;
                }
                return b.bitrate - a.bitrate;
            }
        });
        Exception last = null;
        for (Option op : opts) {
            try {
                Map<String, String> p = new LinkedHashMap<String, String>();
                p.put("platform", "kuwo");
                p.put("songid", t.id);
                p.put("format", op.format);
                p.put("bitrate", String.valueOf(op.bitrate));
                p.put("time", String.valueOf(t.time));
                p.put("sign", t.sign);
                JSONObject j = flacCall(t.apiBase, "getUrl", p);
                JSONObject d = j.optJSONObject("data");
                String url = d == null ? "" : d.optString("url", "");
                if (url.length() == 0) {
                    throw new IOException("没有取到播放地址");
                }
                Resolved r = new Resolved();
                r.url = url;
                r.format = d.optString("format", op.format);
                r.bitrate = d.optInt("bitrate", op.bitrate);
                r.sizeBytes = op.size;
                r.qualityLabel = (r.format.length() > 0 ? r.format.toUpperCase(Locale.US) : "音频")
                        + (r.bitrate > 0 ? " " + r.bitrate + "kbps" : "");
                return r;
            } catch (Throwable e) {
                last = e instanceof Exception ? (Exception) e : new IOException(e.getMessage());
            }
        }
        if (allowRefresh && t.keyword != null && t.keyword.length() > 0) {
            try {
                ArrayList<Track> fresh = searchFlac(t.apiBase, t.keyword);
                for (Track n : fresh) {
                    if (t.id.equals(n.id)) {
                        return resolveFlac(n, qualityMode, false);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        throw last == null ? new IOException("没有可用音质") : last;
    }

    // ------------------------------------------------------------------
    // GD音乐台（网易云 / JOOX）
    // ------------------------------------------------------------------

    private static final Object GD_RATE_LOCK = new Object();
    private static final ArrayDeque<Long> GD_RECENT = new ArrayDeque<Long>();

    /** 按 GD 文档限速：60 秒内最多 10 次、任意 10 秒内最多 5 次。只影响 GD 请求，不阻塞其他源。 */
    private static void gdAcquire(long maxWaitMs) throws Exception {
        synchronized (GD_RATE_LOCK) {
            while (true) {
                long now = System.currentTimeMillis();
                while (!GD_RECENT.isEmpty() && now - GD_RECENT.peekFirst() >= 60000L) {
                    GD_RECENT.removeFirst();
                }
                long wait = 0L;
                if (GD_RECENT.size() >= 10) {
                    wait = Math.max(wait, GD_RECENT.peekFirst() + 60000L - now + 200L);
                }
                if (GD_RECENT.size() >= 5) {
                    Iterator<Long> it = GD_RECENT.iterator();
                    int skip = GD_RECENT.size() - 5;
                    long target = now;
                    for (int i = 0; i <= skip && it.hasNext(); i++) {
                        target = it.next();
                    }
                    wait = Math.max(wait, target + 10000L - now + 200L);
                }
                if (wait <= 0) {
                    GD_RECENT.addLast(now);
                    return;
                }
                if (maxWaitMs >= 0 && wait > maxWaitMs) {
                    long sec = Math.max(1L, (wait + 999L) / 1000L);
                    throw new IOException("GD 正在限速，约 " + sec + " 秒后再试");
                }
                long cap = 1000L;
                if (maxWaitMs >= 0) cap = Math.min(cap, maxWaitMs);
                GD_RATE_LOCK.wait(Math.min(wait, cap));
            }
        }
    }

    private static HttpResp gdGet(String url, String token) throws Exception {
        return gdGet(url, token, -1L, null);
    }

    private static HttpResp gdGet(String url, String token, long maxWaitMs) throws Exception {
        return gdGet(url, token, maxWaitMs, null);
    }

    private static String gdSignedUrl(String url, String signText) throws Exception {
        if (signText == null || !isSignedGdUrl(url)) {
            return url;
        }
        return url + (url.contains("?") ? "&" : "?") + "s=" + GdSigner.sign(signText);
    }

    private static HttpResp gdGet(String url, String token, long maxWaitMs, String signText) throws Exception {
        gdAcquire(maxWaitMs);
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("Accept", "application/json, text/plain, */*");
        String gdOrigin = url != null && url.contains("music.gdstudio.org")
                ? "https://music.gdstudio.org" : "https://music.gdstudio.xyz";
        h.put("Referer", gdOrigin + "/");
        h.put("Origin", gdOrigin);
        h.put("X-Requested-With", "XMLHttpRequest");
        if (token != null && token.length() > 0) {
            h.put("Authorization", "Bearer " + token);
        }
        HttpResp r = http("GET", gdSignedUrl(url, signText), h, null, 25000);
        if (r.code == 401 && signText != null && isSignedGdUrl(url)) {
            // 签名按 10 秒窗口轮换；刚好跨窗/页面刚刷新时用新签名再试一次
            r = http("GET", gdSignedUrl(url, signText), h, null, 25000);
        }
        if (r.code == 429) {
            throw new IOException("GD音乐台限速（HTTP 429），请稍后再试");
        }
        if (r.code == 503) {
            throw new IOException("GD音乐台繁忙（HTTP 503），请稍后再试");
        }
        if (r.code != 200) {
            String msg = "";
            try {
                JSONObject e = new JSONObject(r.text);
                msg = e.optString("detail", e.optString("message", ""));
            } catch (Throwable ignored) {
            }
            throw new IOException("HTTP " + r.code + (msg.length() > 0 ? "：" + msg : ""));
        }
        return r;
    }

    public static ArrayList<Track> searchGd(String base, String token, String source,
                                           boolean official, String keyword, int count) throws Exception {
        StringBuilder u = new StringBuilder(base);
        u.append(base.contains("?") ? "&" : "?");
        u.append("types=search&source=").append(enc(source))
                .append("&name=").append(enc(keyword))
                .append("&count=").append(count).append("&pages=1");
        HttpResp r = gdGet(u.toString(), token, GD_SEARCH_MAX_WAIT_MS, keyword);
        String text = r.text == null ? "" : r.text.trim();
        if (!text.startsWith("[")) {
            String msg = "";
            try {
                JSONObject o = new JSONObject(text);
                msg = o.optString("detail", o.optString("message", ""));
            } catch (Throwable ignored) {
            }
            throw new IOException(msg.length() > 0 ? msg : "接口返回不是列表");
        }
        JSONArray arr = new JSONArray(text);
        ArrayList<Track> out = new ArrayList<Track>();
        String label = (official ? "GD·" : "自定义·") + ("joox".equals(source) ? "JOOX" : "网易云");
        String detail = official ? "GD音乐台(music.gdstudio.org)" : hostOf(base);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) {
                continue;
            }
            Track t = new Track();
            t.sourceKind = "gd";
            t.gdSource = source;
            t.sourceLabel = label;
            t.sourceDetail = detail;
            t.id = stringOf(o.opt("id"));
            if (t.id.length() == 0) {
                continue;
            }
            t.key = "gd:" + source + ":" + t.id + ":" + base.hashCode();
            t.name = o.optString("name", "");
            t.album = o.optString("album", "");
            t.artist = joinArtists(o.opt("artist"));
            t.picUrl = o.optString("pic_url", "");
            t.picId = o.optString("pic_id", "");
            t.apiBase = base;
            t.apiToken = token == null ? "" : token;
            t.keyword = keyword;
            out.add(t);
        }
        return out;
    }

    private static Resolved resolveGd(Track t, int qualityMode) throws Exception {
        int[] brs;
        if (qualityMode == QUALITY_MP3) {
            brs = new int[]{320, 128, 999, 740};
        } else if (qualityMode == QUALITY_SMALL) {
            brs = new int[]{128, 320, 999, 740};
        } else {
            brs = new int[]{999, 740, 320, 128};
        }
        Exception last = null;
        for (int br : brs) {
            try {
                StringBuilder u = new StringBuilder(t.apiBase);
                u.append(t.apiBase.contains("?") ? "&" : "?");
                u.append("types=url&source=").append(enc(t.gdSource))
                        .append("&id=").append(enc(t.id)).append("&br=").append(br);
                HttpResp r = gdGet(u.toString(), t.apiToken, -1L, t.id);
                JSONObject o = new JSONObject(r.text);
                String url = o.optString("url", "");
                if (url.length() == 0) {
                    throw new IOException("没有可用音质");
                }
                if (url.startsWith("//")) {
                    url = "https:" + url;
                } else if (url.startsWith("/")) {
                    URL b = new URL(t.apiBase);
                    url = b.getProtocol() + "://" + b.getHost() + (b.getPort() > 0 ? ":" + b.getPort() : "") + url;
                }
                Resolved res = new Resolved();
                res.url = url;
                res.bitrate = o.optInt("br", br);
                res.sizeBytes = o.optLong("size", 0L);
                String low = url.toLowerCase(Locale.US);
                if (low.contains(".flac") || res.bitrate > 320) {
                    res.format = "flac";
                } else if (low.contains(".m4a") || low.contains(".aac")) {
                    res.format = "m4a";
                } else {
                    res.format = "mp3";
                }
                res.qualityLabel = res.format.toUpperCase(Locale.US)
                        + (res.bitrate > 0 ? " " + res.bitrate + "kbps" : "");
                return res;
            } catch (Throwable e) {
                last = e instanceof Exception ? (Exception) e : new IOException(e.getMessage());
            }
        }
        throw last == null ? new IOException("没有可用音质") : last;
    }

    public static Resolved resolve(Context ctx, Track t) throws Exception {
        if (t == null) {
            throw new IOException("没有歌曲");
        }
        if (!"lx".equals(t.sourceKind)) return resolveOne(ctx, t);
        try {
            return resolveOne(ctx, t);
        } catch (Throwable first) {
            Diag.log(ctx, "lx direct resolve failed -> automatic fallback: " + shortMessage(first));
            String kw = ((t.name == null ? "" : t.name) + " " + (t.artist == null ? "" : t.artist)).trim();
            if (kw.length() == 0) throw new IOException("当前音源无法播放：" + shortMessage(first));
            SearchResult alt = searchAll(ctx, kw);
            int tried = 0;
            long started = System.currentTimeMillis();
            for (Track c : alt.tracks) {
                if (c == null || c.key == null || c.key.equals(t.key)) continue;
                if (tried >= 3 || System.currentTimeMillis() - started > 30000L) break;
                // 同一脚本对同一歌曲的取链通常同样失败，优先换脚本/平台；非LX结果直接尝试。
                if ("lx".equals(c.sourceKind) && t.lxSearchSourceId != null && t.lxSearchSourceId.equals(c.lxSearchSourceId)
                        && t.lxPlatform != null && t.lxPlatform.equals(c.lxPlatform)) continue;
                tried++;
                try {
                    Resolved ok = resolveOne(ctx, c);
                    Diag.log(ctx, "auto fallback played source=" + ok.qualityLabel + " track=" + c.name);
                    return ok;
                } catch (Throwable ignoredAlternative) {
                    Diag.log(ctx, "auto fallback candidate failed " + shortMessage(ignoredAlternative));
                }
            }
            throw new IOException("当前音源无法播放：" + shortMessage(first) + "（已自动尝试其它结果）");
        }
    }

    private static Resolved resolveOne(Context ctx, Track t) throws Exception {
        if ("flac".equals(t.sourceKind)) {
            return resolveFlac(t, qualityMode(ctx), true);
        }
        if ("lx".equals(t.sourceKind)) {
            LxRuntime.wake();
            return LxRuntime.resolve(ctx, t, qualityMode(ctx));
        }
        return resolveGd(t, qualityMode(ctx));
    }

    /** 在线结果封面 URL：flac 源 search 自带；GD 源需要一次 types=pic（受同一个 GD 限速器约束）。 */
    public static String coverUrl(Context ctx, Track t) throws Exception {
        if (t == null) return "";
        if ("lx".equals(t.sourceKind)) return t.coverUrl == null ? "" : t.coverUrl;
        if (t.coverUrl != null && t.coverUrl.length() > 0) return t.coverUrl;
        if (t.picUrl != null && t.picUrl.length() > 0) {
            t.coverUrl = t.picUrl;
            return t.coverUrl;
        }
        if (t.picId == null || t.picId.length() == 0) return "";
        // JOOX 封面地址可由 pic_id 直接构造，不用再占 GD 的 10 次/分钟额度。
        if ("joox".equals(t.gdSource) && t.picId.matches("[0-9A-Za-z]+")) {
            t.coverUrl = "https://image.joox.com/JOOXcover/0/" + t.picId + "/300";
            return t.coverUrl;
        }
        // 网易云：用一次云搜索把整组结果的封面都查出来（id 与 GD 的网易云 id 相同），
        // 避免对 GD 的 types=pic 逐个占 10 次/分钟限速额度；失败再退回 GD 的 pic 接口。
        if ("netease".equals(t.gdSource) && t.keyword != null && t.keyword.length() > 0) {
            try {
                String u = neteasePicFromSearch(t.keyword, t.id);
                if (u.length() > 0) {
                    t.coverUrl = u;
                    return u;
                }
            } catch (Throwable ignored) {
            }
        }
        String base = normalizeGdBase(t.apiBase);
        if (base.length() == 0) return "";
        StringBuilder u = new StringBuilder(base);
        u.append(base.contains("?") ? "&" : "?");
        u.append("types=pic&source=").append(enc(t.gdSource))
                .append("&id=").append(enc(t.picId)).append("&size=300");
        HttpResp r = gdGet(u.toString(), t.apiToken, -1L, t.picId);
        JSONObject o = new JSONObject(r.text);
        String url = o.optString("url", "");
        if (url.length() > 0) t.coverUrl = url;
        return url;
    }

    private static final HashMap<String, HashMap<String, String>> NET_PIC_CACHE =
            new HashMap<String, HashMap<String, String>>();

    private static String neteasePicFromSearch(String keyword, String songId) {
        HashMap<String, String> map;
        synchronized (NET_PIC_CACHE) {
            map = NET_PIC_CACHE.get(keyword);
        }
        if (map == null) {
            map = new HashMap<String, String>();
            try {
                String u = "https://music.163.com/api/cloudsearch/pc?s=" + enc(keyword)
                        + "&type=1&limit=30&offset=0";
                Map<String, String> h = new LinkedHashMap<String, String>();
                h.put("Referer", "https://music.163.com/");
                h.put("Accept", "application/json, text/plain, */*");
                HttpResp r = http("GET", u, h, null, 15000);
                if (r.code == 200) {
                    JSONObject root = new JSONObject(r.text);
                    JSONObject result = root.optJSONObject("result");
                    JSONArray songs = result == null ? null : result.optJSONArray("songs");
                    for (int i = 0; songs != null && i < songs.length(); i++) {
                        JSONObject s = songs.optJSONObject(i);
                        if (s == null) continue;
                        JSONObject al = s.optJSONObject("al");
                        String pic = al == null ? "" : al.optString("picUrl", "");
                        if (pic.length() > 0) {
                            if (pic.startsWith("http://")) pic = "https://" + pic.substring(7);
                            pic = pic + (pic.indexOf('?') >= 0 ? "&param=300y300" : "?param=300y300");
                            map.put(stringOf(s.opt("id")), pic);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            synchronized (NET_PIC_CACHE) {
                HashMap<String, String> old = NET_PIC_CACHE.get(keyword);
                if (old == null) NET_PIC_CACHE.put(keyword, map);
                else map = old;
            }
        }
        String p = map.get(songId);
        return p == null ? "" : p;
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private static int rankFor(Option o, int mode) {
        boolean lossless = o.format != null && (o.format.contains("flac") || o.format.contains("wav")
                || o.format.contains("ape") || o.format.contains("alac") || o.format.contains("aiff"));
        if (mode == QUALITY_MP3) {
            if (!lossless && o.bitrate >= 320) return 0;
            if (lossless) return 1;
            return 2;
        }
        if (mode == QUALITY_SMALL) {
            if (o.bitrate <= 128 && !lossless) return 0;
            if (o.bitrate <= 192) return 1;
            return lossless ? 3 : 2;
        }
        if (lossless) return 0;
        if (o.bitrate >= 320) return 1;
        return 2;
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
    }

    private static String stringOf(Object o) {
        if (o == null || o == JSONObject.NULL) {
            return "";
        }
        String s = String.valueOf(o);
        return "null".equals(s) ? "" : s;
    }

    private static String joinArtists(Object artist) {
        if (artist == null) {
            return "";
        }
        if (artist instanceof JSONArray) {
            JSONArray a = (JSONArray) artist;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                String s = a.optString(i, "");
                if (s.length() == 0) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append(" / ");
                }
                sb.append(s);
            }
            return sb.toString();
        }
        return String.valueOf(artist);
    }

    private static long parseLong(String s) {
        if (s == null) {
            return 0L;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static long parseSizeText(String s) {
        if (s == null) {
            return 0L;
        }
        String t = s.trim().toLowerCase(Locale.US).replace(" ", "");
        double mult = 1d;
        String num = t;
        if (t.endsWith("kb")) {
            mult = 1024d; num = t.substring(0, t.length() - 2);
        } else if (t.endsWith("mb")) {
            mult = 1024d * 1024d; num = t.substring(0, t.length() - 2);
        } else if (t.endsWith("gb")) {
            mult = 1024d * 1024d * 1024d; num = t.substring(0, t.length() - 2);
        } else if (t.endsWith("b")) {
            num = t.substring(0, t.length() - 1);
        }
        try {
            return (long) (Double.parseDouble(num) * mult);
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    public static String prettyBytes(long n) {
        if (n <= 0) {
            return "大小未知";
        }
        if (n >= 1024L * 1024L * 1024L) {
            return String.format(Locale.US, "%.2f GB", n / 1024d / 1024d / 1024d);
        }
        if (n >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1f MB", n / 1024d / 1024d);
        }
        return String.format(Locale.US, "%.0f KB", n / 1024d);
    }

    public static String shortMessage(Throwable t) {
        if (t == null) {
            return "未知错误";
        }
        String m = t.getMessage();
        if (m == null || m.length() == 0) {
            m = t.getClass().getSimpleName();
        }
        return m.length() > 160 ? m.substring(0, 160) : m;
    }

    public static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Throwable ignored) {
            return url == null ? "" : url;
        }
    }

    private static final class HttpResp {
        int code;
        String text = "";
        List<String> setCookies = new ArrayList<String>();
    }

    private static HttpResp http(String method, String url, Map<String, String> headers, byte[] body, int readTimeout)
            throws IOException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(readTimeout);
            conn.setUseCaches(false);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod(method);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.6");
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
                OutputStream os = conn.getOutputStream();
                try {
                    os.write(body);
                } finally {
                    os.close();
                }
            }
            int code = conn.getResponseCode();
            InputStream in = code >= 200 && code < 400 ? conn.getInputStream() : conn.getErrorStream();
            byte[] b = in == null ? new byte[0] : readBytes(in);
            HttpResp r = new HttpResp();
            r.code = code;
            r.text = new String(b, "UTF-8");
            Map<String, List<String>> hf = conn.getHeaderFields();
            if (hf != null) {
                for (Map.Entry<String, List<String>> e : hf.entrySet()) {
                    if (e.getKey() != null && "Set-Cookie".equalsIgnoreCase(e.getKey()) && e.getValue() != null) {
                        r.setCookies.addAll(e.getValue());
                    }
                }
            }
            return r;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static byte[] readBytes(InputStream in) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[16 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > 6 * 1024 * 1024) {
                    break;
                }
            }
            return out.toByteArray();
        } finally {
            try {
                in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
