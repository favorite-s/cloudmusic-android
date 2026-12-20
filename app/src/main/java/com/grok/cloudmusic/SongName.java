/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import java.util.Locale;

/**
 * 文件名规整：
 * - 天翼云盘会在同名文件后面加 [mqms2] 之类后缀，展示和去重前先去掉；
 * - 统一提供「歌手 / 歌名」拆分和去重 key；
 * - 「01歌名-歌手」这种顺序放反的名字，按前导序号识别并换回来。
 */
public class SongName {

    /** 去掉 [mqms2]、结尾 (1) 这类下载器后缀，保留扩展名；顺手压掉多余空格。 */
    public static String clean(String raw) {
        if (raw == null) {
            return "";
        }
        String name = raw.replaceAll("(?i)\\s*\\[mqms\\d*\\]\\s*", " ");
        name = name.replaceAll("\\s*\\(\\d+\\)\\s*(\\.[A-Za-z0-9]{2,5})?$", "$1");
        name = name.replaceAll("\\s+", " ").trim();
        name = name.replaceAll("\\s+(\\.[A-Za-z0-9]{2,5})$", "$1");
        return name.trim();
    }

    public static String base(String raw) {
        String name = clean(raw);
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    /** 按分隔符切出左右两段，不做顺序判断。 */
    public static String[] parts(String raw) {
        String name = base(raw);
        int at = name.indexOf(" - ");
        if (at > 0) {
            return new String[]{name.substring(0, at).trim(), name.substring(at + 3).trim()};
        }
        at = name.indexOf('-');
        if (at > 0) {
            return new String[]{name.substring(0, at).trim(), name.substring(at + 1).trim()};
        }
        return new String[]{"", name.trim()};
    }

    /** 返回 {歌手, 歌名}；顺序明显放反（左侧带 01/02 这类序号）时自动换回来。 */
    public static String[] split(String raw) {
        String[] pair = parts(raw);
        if (pair[0].length() == 0) {
            return pair;
        }
        if (trackNo(pair[0]) > 0 && trackNo(pair[1]) == 0) {
            return new String[]{pair[1], stripTrackNo(pair[0])};
        }
        return pair;
    }

    public static String[] of(Song song) {
        return of(song, true);
    }

    /** organize=false 时完全不整理：按原始文件名按第一个分隔符拆。 */
    public static String[] of(Song song, boolean organize) {
        if (song == null) {
            return new String[]{"", ""};
        }
        if (!organize) {
            return splitRaw(song.name);
        }
        if (song.artist != null && song.title != null) {
            return new String[]{song.artist, song.title};
        }
        return split(song.name);
    }

    /** 不清理后缀、不做顺序纠正的原始拆分。 */
    public static String[] splitRaw(String raw) {
        String name = raw == null ? "" : raw;
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        int at = name.indexOf(" - ");
        if (at > 0) {
            return new String[]{name.substring(0, at).trim(), name.substring(at + 3).trim()};
        }
        at = name.indexOf('-');
        if (at > 0) {
            return new String[]{name.substring(0, at).trim(), name.substring(at + 1).trim()};
        }
        return new String[]{"", name.trim()};
    }

    public static String titleOf(String raw) {
        return split(raw)[1];
    }

    public static String artistOf(String raw) {
        String artist = split(raw)[0];
        return artist.length() == 0 ? "未知歌手" : artist;
    }

    private static final java.util.regex.Pattern BRACKET_SUFFIX =
            java.util.regex.Pattern.compile("\\s*[（(\\[【][^（()）\\[\\]【】]*[）)\\]】]\\s*$");
    private static final java.util.regex.Pattern VERSION_SUFFIX =
            java.util.regex.Pattern.compile("(?i)(?:\\s+|\\s*[-－—]\\s*)(live|现场版?|演唱会版?|伴奏|纯音乐|dj版?|remix|混音|铃声版?|完整版|正式版|电视版|电影版|acoustic|instrumental|karaoke|翻唱|女声版|男声版|粤语版|国语版)\\s*$");

    /**
     * 合并同名歌曲时用的“基础歌名”：
     * 去掉末尾括号里的版本说明（如「(2013第17届…颁奖典礼现场)」「(Live)」「(DJ版)」）
     * 和末尾的 Live/现场版/伴奏/DJ版 等版本词；例如
     * 「小丑面具 (2013第17届华语音乐榜中榜颁奖典礼现场)」→「小丑面具」。
     * 如果去掉后为空，则保留原标题。
     */
    public static String versionBase(String title) {
        String s = title == null ? "" : title.trim();
        String original = s;
        String prev;
        do {
            prev = s;
            s = BRACKET_SUFFIX.matcher(s).replaceFirst("").trim();
            s = VERSION_SUFFIX.matcher(s).replaceFirst("").trim();
        } while (s.length() > 0 && !s.equals(prev));
        if (s.length() == 0) {
            return original;
        }
        return s;
    }

    /** 去重 key：去掉后缀和扩展名、忽略大小写和空格；同一 key 只保留体积最大的文件。 */
    public static String key(String raw) {
        return base(raw).replaceAll("\\s+", "").trim().toLowerCase(Locale.ROOT);
    }

    /** 用归一化字符串比较歌手/歌名（忽略空格和常见标点）。 */
    public static String norm(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("[\\s.。，,·、'\"·]", "").toLowerCase(Locale.ROOT);
    }

    /** 返回前导曲目序号（01/02/3. 之类），没有返回 0。 */
    public static int trackNo(String value) {
        if (value == null) {
            return 0;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^(\\d{1,2})(?=\\D)").matcher(value);
        if (!m.find()) {
            return 0;
        }
        String digits = m.group(1);
        String rest = value.substring(m.end());
        boolean leadingZero = digits.length() == 2 && digits.charAt(0) == '0';
        boolean separated = rest.length() > 0 && (rest.charAt(0) == '.' || rest.charAt(0) == ' '
                || rest.charAt(0) == '、' || rest.charAt(0) == '-' || rest.charAt(0) == '_'
                || rest.charAt(0) == ')' || rest.charAt(0) == ']');
        if (leadingZero || separated) {
            return Integer.parseInt(digits);
        }
        return 0;
    }

    private static String stripTrackNo(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceFirst("^\\d{1,2}\\s*[.、\\-_)]?\\s*", "").trim();
    }
}
