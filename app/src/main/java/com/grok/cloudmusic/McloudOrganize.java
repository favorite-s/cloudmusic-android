/*
 * 云盘音乐 · Android 版 — 原创作品
 * 作者：栖叶 · Copyright (c) 2026 栖叶
 */
package com.grok.cloudmusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 移动云盘“云盘整理”：把当前移动账号曲库（mc:<id>）里的歌曲同盘 MOVE 到根目录 /云盘音乐。
 * 不删除任何文件、不覆盖同名文件；重名时先用 /file/update 改名再加 (2)/(3)…，全部核对在目标目录后才算完成。
 * 曲库 id 是稳定 fileId，移动/改名后不变；最后只更新本机曲库对应的显示名。
 */
public final class McloudOrganize {
    private McloudOrganize() {
    }

    private static String fold(String s) {
        return s == null ? "" : s.trim().toLowerCase(Locale.ROOT);
    }

    private static String uniqueName(String original, Set<String> taken) {
        String name = original == null ? "" : original.trim();
        if (!taken.contains(fold(name))) return name;
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        for (int n = 2; n < 10000; n++) {
            String cand = base + " (" + n + ")" + ext;
            if (!taken.contains(fold(cand))) return cand;
        }
        return base + " (" + System.currentTimeMillis() + ")" + ext;
    }

    private static void stage(CloudDrive.Progress p, String msg, int pct) {
        if (p != null) try { p.onStage(msg, pct); } catch (Throwable ignored) { }
    }

    public static CloudDrive.MigrationResult migrateAll(Context c, CloudDrive.Progress p) throws Exception {
        String auth = McloudClient.storedAuth(c);
        if (auth.length() < 20) throw new IOException("移动云盘未登录，请重新登录");
        stage(p, "正在定位移动云盘 /云盘音乐 …", 1);
        String targetId = McloudClient.ensureFolder(auth, "/", CloudDrive.MUSIC_FOLDER_NAME);
        ArrayList<McloudClient.Item> target = McloudClient.listAllItems(auth, targetId);
        HashMap<String, McloudClient.Item> targetById = new HashMap<>();
        ArrayList<String> taken = new ArrayList<>();
        for (McloudClient.Item e : target) {
            if (e == null || e.folder) continue;
            targetById.put(e.id, e);
            taken.add(fold(e.name));
        }
        File libFile = AccountScope.libraryFile(c);
        if (libFile == null || !libFile.isFile()) throw new IOException("本机曲库为空：请先回主页扫描一次");
        String raw;
        FileInputStream lin = new FileInputStream(libFile);
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = lin.read(buf)) > 0) bo.write(buf, 0, n);
            raw = new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            try { lin.close(); } catch (Throwable ignored) { }
        }
        JSONArray lib = new JSONArray(raw);
        CloudDrive.MigrationResult res = new CloudDrive.MigrationResult();
        res.targetId = targetId;
        res.targetName = CloudDrive.MUSIC_FOLDER_NAME;
        res.total = lib.length();
        ArrayList<JSONObject> pending = new ArrayList<>();
        for (int i = 0; i < lib.length(); i++) {
            JSONObject o = lib.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "");
            if (!CloudResolver.isMcloudSongId(id)) continue;
            String fid = id.substring(CloudResolver.MCLOUD_ID_PREFIX.length());
            if (targetById.containsKey(fid)) res.already++;
            else pending.add(o);
        }
        if (pending.isEmpty()) {
            stage(p, "曲库歌曲均已在 /云盘音乐", 100);
            return res;
        }
        boolean namesChanged = false;
        int doneCount = 0;
        for (JSONObject o : pending) {
            String id = o.optString("id", "");
            String fid = id.substring(CloudResolver.MCLOUD_ID_PREFIX.length());
            String original = o.optString("name", "");
            if (original.length() == 0) original = fid + ".audio";
            int pct = 5 + (int) (88L * doneCount / Math.max(1, pending.size()));
            stage(p, "移动 " + original + " …", pct);
            String desired = original;
            if (taken.contains(fold(desired))) desired = uniqueName(original, new HashSet<>(taken));
            if (!desired.equals(original)) {
                McloudClient.renameFile(auth, fid, desired);
                res.renamed++;
                o.put("name", desired);
                namesChanged = true;
                Diag.log(c, "mcloud organize renamed -> " + desired);
            }
            McloudClient.moveFiles(auth, java.util.Collections.singletonList(fid), targetId);
            Diag.log(c, "mcloud organize moved fidLen=" + fid.length() + " toTarget=" + targetId.length());
            taken.add(fold(desired));
            res.moved++;
            doneCount++;
        }
        stage(p, "正在核对 /云盘音乐 内文件…", 95);
        Set<String> now = new HashSet<>();
        // 9.19.40：移动云盘 batchMove 后目录索引可能短暂延迟（真实账号第一次整理时前两首已移动，最后一首核对时暂未出现在列表）。
        // 核对改为退避重列最多 8 次（总约 10 秒）；全部出现才成功，仍缺失才报错。
        for (int verifyTry = 0; verifyTry < 8; verifyTry++) {
            now.clear();
            for (McloudClient.Item e : McloudClient.listAllItems(auth, targetId)) {
                if (e != null && !e.folder) now.add(e.id);
            }
            boolean allHere = true;
            for (JSONObject o : pending) {
                String fid = o.optString("id", "").substring(CloudResolver.MCLOUD_ID_PREFIX.length());
                if (!now.contains(fid)) { allHere = false; break; }
            }
            if (allHere) break;
            Diag.log(c, "mcloud organize verify pending try=" + verifyTry + " targetCount=" + now.size());
            try { Thread.sleep(500L + verifyTry * 300L); } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("整理核对被中断");
            }
        }
        for (JSONObject o : pending) {
            String id = o.optString("id", "");
            String fid = id.substring(CloudResolver.MCLOUD_ID_PREFIX.length());
            if (!now.contains(fid)) {
                throw new IOException("整理核对失败：云盘里未在 /云盘音乐 找到文件 " + o.optString("name", fid));
            }
        }
        if (namesChanged) {
            // 只有确实发生过重名改名才更新本机显示名；先写临时文件并 fsync，再原子替换。
            File tmp = new File(libFile.getParentFile(), "library.json.mcloud-organize.tmp");
            FileOutputStream out = new FileOutputStream(tmp, false);
            try {
                out.write(lib.toString().getBytes(StandardCharsets.UTF_8));
                out.flush();
                out.getFD().sync();
            } finally {
                try { out.close(); } catch (Throwable ignored) { }
            }
            if (!tmp.renameTo(libFile)) {
                //noinspection ResultOfMethodCallIgnored
                libFile.delete();
                if (!tmp.renameTo(libFile)) throw new IOException("云盘已整理完成，但本机曲库文件名更新失败；请回主页重新扫描");
            }
        }
        stage(p, "移动云盘整理完成", 100);
        Diag.log(c, "mcloud organize done total=" + res.total + " moved=" + res.moved
                + " already=" + res.already + " renamed=" + res.renamed);
        return res;
    }
}
