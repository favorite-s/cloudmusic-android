/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * LX Music 音源脚本的本地文本存储（9.19.15）。
 *
 * 有些音源脚本是 .txt 文本，或用户手里只有源码文本、没有可访问的 .js 网址。
 * 这类脚本按 LX 连接保存为应用私有文件 files/lx_scripts/&lt;id&gt;.js，
 * OnlineSearch.Source.baseUrl 只保存一个很短的本地引用：
 *     lxtext://local/&lt;id&gt;?v=&lt;内容摘要&gt;
 * 其中 v 随文本内容变化，LxRuntime 的脚本缓存键（id + baseUrl）因此会自动失效重载。
 * 不改在线连接 JSON 字段，也不影响网址型 LX 连接 / GD / flac 连接。
 */
public final class LxScriptStore {
    private LxScriptStore() {
    }

    public static final String LOCAL_PREFIX = "lxtext://local/";
    /** 与 LxRuntime 的脚本大小上限保持一致。 */
    public static final long MAX_BYTES = 4L * 1024L * 1024L;

    public static boolean isLocalRef(String url) {
        return url != null && url.trim().startsWith(LOCAL_PREFIX);
    }

    private static File dir(Context c) {
        return new File(c.getFilesDir(), "lx_scripts");
    }

    /** 由音源 id 得到安全的文件名（只允许字母数字、- 和 _）。 */
    static String tokenOf(String sourceId) {
        String id = sourceId == null ? "" : sourceId;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < id.length(); i++) {
            char ch = id.charAt(i);
            if ((ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z') || (ch >= '0' && ch <= '9')
                    || ch == '-' || ch == '_') {
                sb.append(ch);
            } else {
                sb.append('_');
            }
        }
        if (sb.length() == 0) {
            sb.append("src");
        }
        if (sb.length() > 80) {
            sb.setLength(80);
        }
        return sb.toString();
    }

    private static String tokenFromRef(String ref) throws IOException {
        if (!isLocalRef(ref)) {
            throw new IOException("不是本地脚本文本");
        }
        String rest = ref.trim().substring(LOCAL_PREFIX.length());
        int cut = rest.length();
        int q = rest.indexOf('?');
        if (q >= 0 && q < cut) cut = q;
        int h = rest.indexOf('#');
        if (h >= 0 && h < cut) cut = h;
        String token = rest.substring(0, cut);
        if (!token.matches("[A-Za-z0-9_-]{1,80}")) {
            throw new IOException("本地脚本引用无效");
        }
        return token;
    }

    private static String revision(byte[] bytes) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(bytes);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 6; i++) {
                sb.append(String.format(Locale.US, "%02x", d[i] & 0xFF));
            }
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(new String(bytes, StandardCharsets.UTF_8).hashCode());
        }
    }

    /**
     * 把脚本文本写入应用私有目录，返回可存进 Source.baseUrl 的本地引用。
     * 只校验非空与大小；脚本语法由 LxRuntime 加载时报错。
     */
    public static String save(Context c, String sourceId, String text) throws IOException {
        if (text == null) {
            throw new IOException("脚本文本为空");
        }
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        if (text.trim().length() == 0) {
            throw new IOException("脚本文本为空");
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IOException("脚本文本过大（上限 4MB）");
        }
        File d = dir(c);
        if (!d.isDirectory() && !d.mkdirs()) {
            throw new IOException("无法创建本地脚本目录");
        }
        String token = tokenOf(sourceId);
        File dst = new File(d, token + ".js");
        File tmp = new File(d, token + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.getFD().sync();
        } catch (IOException e) {
            tmp.delete();
            throw e;
        }
        if (!tmp.renameTo(dst)) {
            if (!dst.delete() || !tmp.renameTo(dst)) {
                tmp.delete();
                throw new IOException("写入本地脚本失败");
            }
        }
        return LOCAL_PREFIX + token + "?v=" + revision(bytes);
    }

    public static String read(Context c, String ref) throws IOException {
        String token = tokenFromRef(ref);
        File f = new File(dir(c), token + ".js");
        if (!f.isFile()) {
            throw new IOException("本地脚本文件不存在，请重新导入文本");
        }
        if (f.length() > MAX_BYTES) {
            throw new IOException("脚本文本过大（上限 4MB）");
        }
        try (InputStream in = new FileInputStream(f)) {
            return readText(in);
        }
    }

    public static void delete(Context c, String sourceId) {
        try {
            File d = dir(c);
            String token = tokenOf(sourceId);
            new File(d, token + ".js").delete();
            new File(d, token + ".tmp").delete();
        } catch (Throwable ignored) {
        }
    }

    // ------------------------------------------------------------------
    // 9.19.16：网址型 LX 脚本的本地只读缓存（网络不通时兜底，免得搜索完全不可用）
    // ------------------------------------------------------------------

    private static File cacheDir(Context c) {
        return new File(c.getFilesDir(), "lx_cache");
    }

    private static String hashHex(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((s == null ? "" : s).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            return sb.toString();
        } catch (Throwable t) {
            return Integer.toHexString(String.valueOf(s).hashCode());
        }
    }

    /** 成功下载的网址脚本按 URL 摘要缓存到私有目录；失败忽略，不影响正常流程。 */
    public static void cacheRemote(Context c, String url, String text) {
        try {
            if (c == null || url == null || url.length() == 0 || text == null) return;
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            if (bytes.length == 0 || bytes.length > MAX_BYTES) return;
            File d = cacheDir(c);
            if (!d.isDirectory() && !d.mkdirs()) return;
            String key = hashHex(url);
            File dst = new File(d, key + ".js");
            File tmp = new File(d, key + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.getFD().sync();
            }
            if (!tmp.renameTo(dst)) {
                if (!dst.delete() || !tmp.renameTo(dst)) {
                    tmp.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 读取网址脚本的本地缓存；没有/损坏返回 null。 */
    public static String readRemoteCache(Context c, String url) {
        try {
            if (c == null || url == null || url.length() == 0) return null;
            File f = new File(cacheDir(c), hashHex(url) + ".js");
            if (!f.isFile() || f.length() <= 0 || f.length() > MAX_BYTES) return null;
            try (InputStream in = new FileInputStream(f)) {
                String text = readText(in);
                return text == null || text.trim().length() == 0 ? null : text;
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 读取一个文本流并解码；超过 4MB 直接拒绝。调用方负责关闭流。 */
    public static String readText(InputStream in) throws IOException {
        if (in == null) {
            throw new IOException("无法打开文本");
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) != -1) {
            total += n;
            if (total > MAX_BYTES) {
                throw new IOException("脚本文本过大（上限 4MB）");
            }
            bos.write(buf, 0, n);
        }
        return decodeText(bos.toByteArray());
    }

    /**
     * 文本解码：UTF-8 优先（带 BOM 自动去掉），不是合法 UTF-8 时按 GB18030 兜底，
     * 兼容 Windows 记事本另存的 UTF-16 / 中文编码 txt。
     */
    public static String decodeText(byte[] data) throws IOException {
        if (data == null || data.length == 0) {
            throw new IOException("文件为空");
        }
        if (data.length > MAX_BYTES) {
            throw new IOException("脚本文本过大（上限 4MB）");
        }
        int off = 0;
        Charset fixed = null;
        if (data.length >= 3 && (data[0] & 0xFF) == 0xEF && (data[1] & 0xFF) == 0xBB
                && (data[2] & 0xFF) == 0xBF) {
            off = 3;
            fixed = StandardCharsets.UTF_8;
        } else if (data.length >= 2 && (data[0] & 0xFF) == 0xFF && (data[1] & 0xFF) == 0xFE) {
            off = 2;
            fixed = StandardCharsets.UTF_16LE;
        } else if (data.length >= 2 && (data[0] & 0xFF) == 0xFE && (data[1] & 0xFF) == 0xFF) {
            off = 2;
            fixed = StandardCharsets.UTF_16BE;
        }
        String text;
        if (fixed != null) {
            text = new String(data, off, data.length - off, fixed);
        } else {
            try {
                text = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(data, off, data.length - off)).toString();
            } catch (CharacterCodingException e) {
                text = new String(data, off, data.length - off, Charset.forName("GB18030"));
            }
        }
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        return text;
    }
}
