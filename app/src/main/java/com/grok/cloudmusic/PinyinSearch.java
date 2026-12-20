/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.util.LruCache;

import java.lang.reflect.Method;
import java.text.Normalizer;
import java.util.Locale;

/**
 * 列表搜索的拼音模糊匹配：
 *  - 全拼：天后 -> tianhou / tian hou
 *  - 首字母：th
 *  - 混合：tianh、thou、cshian（音节可以只取前几个字母）
 *  - 拼音+汉字混合：tian后 / 天hou -> tianhou（汉字先由 ICU 转拼音再整体匹配）
 *  - 常见模糊音：zh/z、ch/c、sh/s、ang/an、eng/en、ing/in、n/l、v/u
 *  - 英文/数字原样保留，方便 "G.E.M." 这类中英混合文件名
 *
 * <p>汉字转拼音使用 Android 自带的 ICU Transliterator（Han-Latin），通过反射调用，
 * 在 API 29 以下或 ICU 不可用时自动退化为仅按原文匹配，不会崩。
 * 结果按原始文件名缓存；第一次拼音搜索时批量建索引，之后命中缓存。
 * 匹配时先走 O(n) 的 contains，再走按音节的动态规划（处理混合/部分拼音）。
 */
public final class PinyinSearch {

    public static final class Index {
        /** 连续小写字母/数字：tianhou */
        public final String full;
        /** 音节用空格分隔：tian hou */
        public final String spaced;
        /** 每个音节首字母：th */
        public final String initials;
        final String[] syllables;
        final String[] fuzzySyllables;

        Index(String[] syllables, String full, String spaced, String initials, String[] fuzzySyllables) {
            this.syllables = syllables;
            this.fuzzySyllables = fuzzySyllables;
            this.full = full == null ? "" : full;
            this.spaced = spaced == null ? "" : spaced;
            this.initials = initials == null ? "" : initials;
        }
    }

    private static final LruCache<String, Index> CACHE = new LruCache<>(4096);
    private static final LruCache<String, String> QUERY_ASCII_CACHE = new LruCache<>(512);
    private static Object transliterator;
    private static Method transliterateMethod;
    private static boolean transliteratorTried;

    private PinyinSearch() {
    }

    /** 查询词里是否含拉丁字母或数字；纯中文搜索不用走拼音。 */
    public static boolean needsPinyin(String query) {
        if (query == null || query.length() == 0) {
            return false;
        }
        for (int i = 0; i < query.length(); i++) {
            char c = query.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                return true;
            }
        }
        return false;
    }

    /**
     * 原文包含 query，或拼音（全拼/首字母/混合/模糊音）命中 query。
     * query 需已 trim；大小写不限；空格分隔的多个词按 AND 匹配。
     */
    public static boolean matches(String text, String query) {
        if (query == null || query.length() == 0) {
            return true;
        }
        String q = query.trim().toLowerCase(Locale.US);
        if (q.length() == 0) {
            return true;
        }
        String lower = text == null ? "" : text.toLowerCase(Locale.US);
        if (lower.contains(q)) {
            return true;
        }
        Index index = index(text);
        if (index == null) {
            return false;
        }
        String[] tokens = q.split("\\s+");
        for (String token : tokens) {
            if (token.length() == 0) {
                continue;
            }
            if (lower.contains(token)) {
                continue;
            }
            if (!needsPinyin(token)) {
                return false;
            }
            String ascii = queryAscii(token);
            if (ascii.length() == 0) {
                return false;
            }
            if (!matchPinyin(ascii, index)) {
                return false;
            }
        }
        return true;
    }

    public static Index index(String text) {
        if (text == null || text.length() == 0) {
            return null;
        }
        Index cached = CACHE.get(text);
        if (cached != null) {
            return cached;
        }
        Index built = buildIndex(transliterate(text));
        CACHE.put(text, built);
        return built;
    }

    private static boolean matchPinyin(String token, Index index) {
        if (index.full.contains(token)
                || index.spaced.contains(token)
                || index.initials.contains(token)) {
            return true;
        }
        // 混合拼音：tianh = tian + h；thou = t + hou；每个音节可只取前缀
        if (matchSyllables(token, index.syllables)) {
            return true;
        }
        // 模糊音要双向：索引里的 shi/zhang 会生成 si/zang；输入 si 也要能匹配 shi
        if (matchSyllables(token, index.fuzzySyllables)) {
            return true;
        }
        String fuzzy = fuzzy(token);
        return !fuzzy.equals(token) && matchSyllables(fuzzy, index.fuzzySyllables);
    }

    private static boolean matchSyllables(String token, String[] syllables) {
        if (token.length() == 0 || syllables == null || syllables.length == 0) {
            return false;
        }
        for (int start = 0; start < syllables.length; start++) {
            if (matchFrom(token, 0, syllables, start)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchFrom(String token, int pos, String[] syllables, int index) {
        if (pos == token.length()) {
            return true;
        }
        if (index >= syllables.length) {
            return false;
        }
        String syllable = syllables[index];
        if (syllable.length() == 0) {
            return matchFrom(token, pos, syllables, index + 1);
        }
        int max = Math.min(syllable.length(), token.length() - pos);
        for (int len = 1; len <= max; len++) {
            if (token.regionMatches(pos, syllable, 0, len)) {
                if (matchFrom(token, pos + len, syllables, index + 1)) {
                    return true;
                }
            } else {
                break;
            }
        }
        return false;
    }

    private static Index buildIndex(String roman) {
        String normalized = stripTones(roman == null ? "" : roman);
        java.util.ArrayList<String> tokens = new java.util.ArrayList<>();
        StringBuilder token = new StringBuilder();
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            boolean alnum = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9');
            if (alnum) {
                token.append(Character.toLowerCase(c));
            } else if (token.length() > 0) {
                tokens.add(token.toString());
                token.setLength(0);
            }
        }
        if (token.length() > 0) {
            tokens.add(token.toString());
        }
        String[] syllables = tokens.toArray(new String[0]);
        String[] fuzzySyllables = new String[syllables.length];
        StringBuilder full = new StringBuilder();
        StringBuilder spaced = new StringBuilder();
        StringBuilder initials = new StringBuilder();
        for (int i = 0; i < syllables.length; i++) {
            String syllable = syllables[i];
            fuzzySyllables[i] = fuzzy(syllable);
            if (spaced.length() > 0) {
                spaced.append(' ');
            }
            spaced.append(syllable);
            full.append(syllable);
            if (syllable.length() > 0) {
                initials.append(syllable.charAt(0));
            }
        }
        return new Index(syllables, full.toString(), spaced.toString(), initials.toString(), fuzzySyllables);
    }

    /**
     * 常见模糊音归一化。只在精确匹配失败时作为兜底，
     * 避免把本身能精确命中的结果搞乱。
     */
    private static String fuzzy(String token) {
        String s = token;
        s = s.replace("zh", "z").replace("ch", "c").replace("sh", "s");
        s = s.replace("ang", "an").replace("eng", "en").replace("ing", "in");
        s = s.replace('l', 'n').replace('v', 'u');
        return s;
    }

    private static String asciiToken(String token) {
        StringBuilder out = new StringBuilder(token.length());
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= 'a' && c <= 'z') {
                out.append(c);
            } else if (c >= 'A' && c <= 'Z') {
                out.append(Character.toLowerCase(c));
            } else if (c >= '0' && c <= '9') {
                out.append(c);
            }
        }
        return out.toString();
    }

    /**
     * 查询词转 ASCII：先把 token 里的汉字用 ICU 转成拼音，再只保留字母/数字。
     * 关键：不能直接 asciiToken 把汉字丢掉，否则 "tian后" 会只剩 "tian"，
     * 误匹配所有带 tian 的歌。tian后 → "tian hòu" → "tianhou"，才能命中天后。
     * 查询词会在很多歌曲上重复匹配，结果按 token 缓存，避免每首歌都调一次 ICU。
     */
    private static String queryAscii(String token) {
        String cached = QUERY_ASCII_CACHE.get(token);
        if (cached != null) {
            return cached;
        }
        String ascii = asciiToken(stripTones(transliterate(token)));
        QUERY_ASCII_CACHE.put(token, ascii);
        return ascii;
    }

    private static String stripTones(String s) {
        String normalized = Normalizer.normalize(s, Normalizer.Form.NFD);
        StringBuilder out = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            if (Character.getType(c) != Character.NON_SPACING_MARK) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static String transliterate(String text) {
        Object t = transliterator();
        Method method = transliterateMethod;
        if (t == null || method == null) {
            return text;
        }
        try {
            Object result = method.invoke(t, text);
            return result instanceof String ? (String) result : text;
        } catch (Throwable ignored) {
            return text;
        }
    }

    private static synchronized Object transliterator() {
        if (transliteratorTried) {
            return transliterator;
        }
        transliteratorTried = true;
        try {
            Class<?> clazz = Class.forName("android.icu.text.Transliterator");
            Object instance = clazz.getMethod("getInstance", String.class)
                    .invoke(null, "Han-Latin");
            transliterateMethod = clazz.getMethod("transliterate", String.class);
            transliterator = instance;
        } catch (Throwable ignored) {
            transliterator = null;
            transliterateMethod = null;
        }
        return transliterator;
    }
}
