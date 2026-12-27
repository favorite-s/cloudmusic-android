package com.grok.cloudmusic;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 识别用户从文件导入的“LX 音源链接目录”。
 * 常见格式：标题说明 + 每首歌/源一行名称，下面跟原始网址和加速网址。
 * 这不是可执行 LX 脚本；以前被误塞进脚本文本框，初始化必然超时。
 * 这里把它解析成多个真正可保存的 LX 连接，每源取第一个（原始）网址，忽略后续加速镜像。
 */
public final class LxSourceCatalog {
    private LxSourceCatalog() {}

    private static final String[] PREFERRED_SEARCH = {"飞长道", "素音", "溯音"};

    public static boolean isPreferredSearchName(String name) {
        if (name == null) return false;
        String n = name.trim();
        for (String p : PREFERRED_SEARCH) if (n.equals(p)) return true;
        return false;
    }

    /** 返回空表示不像链接目录，应按普通 LX 脚本处理。 */
    public static ArrayList<OnlineSearch.Source> parse(String text) {
        ArrayList<OnlineSearch.Source> out = new ArrayList<>();
        if (text == null || text.length() == 0 || text.length() > 512 * 1024) return out;
        // 正常脚本含这些执行特征；目录说明不会包含。
        String lower = text.toLowerCase(Locale.ROOT);
        if (lower.contains("lx.on(") || lower.contains("lx.send(") || lower.contains("globalthis.lx")
                || lower.contains("module.exports") || lower.contains("musicurl")) {
            return out;
        }
        String pendingName = null;
        boolean headerSeen = false;
        Set<String> urls = new HashSet<>();
        for (String raw : text.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("\uFEFF")) line = line.substring(1).trim();
            if (line.length() == 0) continue;
            if ((line.startsWith("每种音源") && (line.contains("链接") || line.contains("网址")))
                    || line.contains("原始链接") && line.contains("加速链接")) {
                headerSeen = true;
                pendingName = null;
                continue;
            }
            String url = null;
            String inlineName = null;
            int http = line.indexOf("http://");
            int https = line.indexOf("https://");
            int at = http < 0 ? https : (https < 0 ? http : Math.min(http, https));
            if (at >= 0) {
                url = line.substring(at).trim();
                int end = url.length();
                for (int i = 0; i < url.length(); i++) {
                    char ch = url.charAt(i);
                    if (Character.isWhitespace(ch) || ch == ')' || ch == ']' || ch == '`' || ch == '\''
                            || ch == '"' || ch == '>' || ch == '<' || ch == '，' || ch == '。' || ch == '；') {
                        end = i;
                        break;
                    }
                }
                url = url.substring(0, end);
                while (url.length() > 0 && (url.endsWith(".") || url.endsWith(",") || url.endsWith(";"))) {
                    url = url.substring(0, url.length() - 1);
                }
                if (at > 0) inlineName = line.substring(0, at).trim();
            }
            if (url != null) {
                if (!(url.startsWith("https://") || url.startsWith("http://"))) {
                    pendingName = null;
                    continue;
                }
                String name = inlineName != null && inlineName.length() > 0 ? inlineName : pendingName;
                if (name != null && name.length() > 0 && urls.add(url)) {
                    OnlineSearch.Source s = new OnlineSearch.Source();
                    s.name = cleanName(name);
                    s.type = "lx";
                    s.baseUrl = url;
                    s.enabled = true;
                    out.add(s);
                }
                // 同一源的第二个链接（加速镜像）忽略，直到出现下一个名称行。
                pendingName = null;
                continue;
            }
            if (!line.startsWith("#") && !line.startsWith("//") && line.matches(".*[\\p{L}\\p{N}].*")) {
                pendingName = line;
            }
        }
        if (!headerSeen && out.size() < 2) return new ArrayList<>();
        return out;
    }

    private static String cleanName(String raw) {
        String s = raw.trim().replace("`", "").replaceAll("^[#>*\\-•\\s\\[]+", "").replaceAll("^\\d+[.、)]\\s*", "");
        s = s.replaceAll("\\]\\($", "").replaceAll("`+$", "").replaceAll("[：:]\\s*$", "").trim();
        if (s.length() > 40) s = s.substring(0, 40).trim();
        return s.length() == 0 ? "LX音源" : s;
    }

    /** 合并新解析出的源：按 URL 去重、补齐 id；默认只启用已验证搜索能力较好的两三个，其余保存为停用可手动开。 */
    public static int mergeInto(List<OnlineSearch.Source> all, List<OnlineSearch.Source> found) {
        Set<String> existing = new HashSet<>();
        for (OnlineSearch.Source s : all) if (s != null && s.baseUrl != null) existing.add(s.baseUrl);
        boolean hasPreferred = false;
        for (OnlineSearch.Source s : found) if (isPreferredSearchName(s.name)) hasPreferred = true;
        int added = 0;
        for (OnlineSearch.Source s : found) {
            if (s.baseUrl == null || existing.contains(s.baseUrl)) continue;
            s.id = OnlineSearch.newSourceId();
            s.enabled = hasPreferred ? isPreferredSearchName(s.name) : true;
            all.add(s);
            existing.add(s.baseUrl);
            added++;
        }
        return added;
    }
}
