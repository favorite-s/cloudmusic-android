/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 歌词缓存读取（供播放服务做状态栏/通知栏歌词）。
 * 路径与播放页一致：files/meta/<songId>.lrc 与 <songId>.off。
 */
public final class LyricCache {

    public static final class Parsed {
        public final int[] times;
        public final String[] texts;

        Parsed(int[] times, String[] texts) {
            this.times = times;
            this.texts = texts;
        }
    }

    private static final class Timed {
        final int ms;
        final String text;

        Timed(int ms, String text) {
            this.ms = ms;
            this.text = text;
        }
    }

    private LyricCache() {
    }

    public static File lrcFile(Context context, String songId) {
        File device = DeviceStore.lrcFile(context, songId);
        // 设备层歌曲（下载/本机导入/在线试听）只走设备层；即使还没缓存也不回落到账号层。
        if (DeviceStore.isDeviceSongId(context, songId)) {
            return device;
        }
        return new File(AccountScope.metaDir(context), safe(songId) + ".lrc");
    }

    public static File offsetFile(Context context, String songId) {
        File device = DeviceStore.offsetFile(context, songId);
        if (DeviceStore.isDeviceSongId(context, songId)) {
            return device;
        }
        return new File(AccountScope.metaDir(context), safe(songId) + ".off");
    }

    private static String safe(String id) {
        return id == null ? "unknown" : id.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    public static String readText(File file) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] buf = new byte[(int) file.length()];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) {
                off += n;
            }
            return new String(buf, 0, off, "UTF-8");
        } catch (Exception e) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
        }
    }

    public static int readOffset(Context context, String songId) {
        try {
            File file = offsetFile(context, songId);
            if (!file.exists() || file.length() == 0 || file.length() > 64) {
                return 0;
            }
            return Integer.parseInt(readText(file).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    public static Parsed parse(String lrc) {
        List<Timed> out = new ArrayList<Timed>();
        if (lrc == null || lrc.length() == 0) {
            return new Parsed(new int[0], new String[0]);
        }
        int offset = 0;
        String[] rows = lrc.split("\\r?\\n");
        for (String row : rows) {
            String text = row.trim();
            if (text.startsWith("[offset:")) {
                try {
                    offset = Integer.parseInt(text.substring(8, text.length() - 1).trim());
                } catch (Exception ignored) {
                }
                continue;
            }
            int end = 0;
            List<Integer> times = new ArrayList<Integer>();
            while (true) {
                int open = text.indexOf('[', end);
                int close = open < 0 ? -1 : text.indexOf(']', open);
                if (open < 0 || close < 0) {
                    break;
                }
                String tag = text.substring(open + 1, close);
                if (tag.indexOf(':') > 0) {
                    String[] parts = tag.split(":");
                    try {
                        int min = Integer.parseInt(parts[0]);
                        String secPart = parts[1];
                        int sec;
                        int frac = 0;
                        int dot = secPart.indexOf('.');
                        if (dot >= 0) {
                            sec = Integer.parseInt(secPart.substring(0, dot));
                            String fracStr = secPart.substring(dot + 1);
                            frac = Integer.parseInt(fracStr.length() > 3 ? fracStr.substring(0, 3) : fracStr);
                            if (fracStr.length() == 2) {
                                frac *= 10;
                            } else if (fracStr.length() == 1) {
                                frac *= 100;
                            }
                        } else {
                            sec = Integer.parseInt(secPart.trim());
                        }
                        times.add((min * 60 + sec) * 1000 + frac + offset);
                    } catch (Exception ignored) {
                    }
                }
                end = close + 1;
            }
            if (times.isEmpty()) {
                continue;
            }
            String content = text.substring(end).trim();
            if (content.length() == 0) {
                continue;
            }
            for (Integer ms : times) {
                out.add(new Timed(ms, content));
            }
        }
        Collections.sort(out, new Comparator<Timed>() {
            @Override
            public int compare(Timed a, Timed b) {
                return a.ms - b.ms;
            }
        });
        int[] ts = new int[out.size()];
        String[] xs = new String[out.size()];
        for (int i = 0; i < out.size(); i++) {
            ts[i] = out.get(i).ms;
            xs[i] = out.get(i).text;
        }
        return new Parsed(ts, xs);
    }
}
