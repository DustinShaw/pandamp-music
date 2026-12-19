package com.pandamp.music;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Process;
import android.provider.DocumentsContract;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * SAF 目录扫描：对用户通过 ACTION_OPEN_DOCUMENT_TREE 授权的目录递归枚举音频文件，
 * 生成 MainActivity.Song 并合并进播放队列。URI 权限由系统持久化，重启后可继续读取。
 */
class TreeSongScanner {
    private static final String TAG = "TreeScan";

    /** 扫描进度回调（在后台线程调用，实现方负责切回 UI 线程） */
    interface ScanCallback {
        /** 正式扫描前先给出音频文件总数，供确定型进度条设置总量 */
        void onTotal(int total);
        void onProgress(int filesDone, int songsFound, String folder);
    }

    /** 只数音频文件数量，不读元数据，开销远小于正式扫描 */
    static int countAudio(Context c, String uriStr) {
        if (uriStr == null || uriStr.length() == 0 || !permitted(c, uriStr)) return 0;
        Uri tree;
        try { tree = Uri.parse(uriStr); } catch (Throwable t) { return 0; }
        String rootId;
        try { rootId = DocumentsContract.getTreeDocumentId(tree); }
        catch (Throwable t) { return 0; }
        return countWalk(c, tree, rootId, 0);
    }

    private static int countWalk(Context c, Uri tree, String parentId, int depth) {
        if (depth > 12) return 0;
        int n = 0;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(children, CHILD_PROJ, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                do {
                    String id = cur.getString(0);
                    String name = cur.getString(1);
                    String mime = cur.getString(2);
                    if (id == null || name == null) continue;
                    if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                        n += countWalk(c, tree, id, depth + 1);
                    } else if (isAudio(mime, name)) {
                        n++;
                    }
                } while (cur.moveToNext());
            }
        } catch (Throwable ignored) {
        } finally { if (cur != null) cur.close(); }
        return n;
    }

    private static int cacheHits = 0, cacheMisses = 0;
    private static final String[] CHILD_PROJ = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
    };

    /** 校验某目录 URI 的持久化读权限是否仍然有效 */
    static boolean permitted(Context c, String uriStr) {
        try {
            Uri u = Uri.parse(uriStr);
            int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
            if (Build.VERSION.SDK_INT >= 23)
                return c.checkUriPermission(u, Process.myPid(), Process.myUid(), flags)
                        == PackageManager.PERMISSION_GRANTED;
            return true;
        } catch (Throwable t) { return false; }
    }

    /** 扫描单个授权目录，返回发现的歌曲（不去重，由调用方按 URI 合并） */
    static List<MainActivity.Song> scan(Context c, String uriStr, LibraryStore store) {
        return scan(c, uriStr, store, null);
    }

    /** 带进度回调的扫描；cb 可为 null */
    static List<MainActivity.Song> scan(Context c, String uriStr, LibraryStore store,
                                        ScanCallback cb) {
        List<MainActivity.Song> out = new ArrayList<MainActivity.Song>();
        if (uriStr == null || uriStr.length() == 0 || !permitted(c, uriStr)) return out;
        Uri tree;
        try { tree = Uri.parse(uriStr); } catch (Throwable t) { return out; }
        String rootId;
        try { rootId = DocumentsContract.getTreeDocumentId(tree); }
        catch (Throwable t) { return out; }
        String label = labelOf(tree);
        long t0 = System.currentTimeMillis();
        cacheHits = 0;
        cacheMisses = 0;
        final int[] progress = new int[]{0, 0}; // [0]=已检查文件数 [1]=发现歌曲数
        walk(c, tree, rootId, label, out, 0, store, cb, progress);
        if (store != null) store.flushTreeMeta();
        Log.d(TAG, "scan=" + (System.currentTimeMillis() - t0) + "ms count=" + out.size()
                + " cacheHit=" + cacheHits + " cacheMiss=" + cacheMisses);
        return out;
    }

    static String baseName(String name) {
        if (name == null) return "";
        String n = name;
        int dot = n.lastIndexOf('.');
        if (dot > 0) n = n.substring(0, dot);
        return n.trim();
    }

    private static String labelOf(Uri tree) {
        String s = tree.getLastPathSegment();
        if (s == null) return "媒体目录";
        int i = s.indexOf(':');
        return i >= 0 ? s.substring(i + 1) : s;
    }

    private static void walk(Context c, Uri tree, String parentId, String folder,
                             List<MainActivity.Song> out, int depth, LibraryStore store,
                             ScanCallback cb, int[] progress) {
        if (depth > 12) return;
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentId);
        List<String[]> entries = new ArrayList<String[]>();
        Cursor cur = null;
        try {
            cur = c.getContentResolver().query(children, CHILD_PROJ, null, null, null);
            if (cur != null && cur.moveToFirst()) {
                do {
                    String id = cur.getString(0);
                    String name = cur.getString(1);
                    String mime = cur.getString(2);
                    long modified = 0;
                    try { modified = cur.getLong(3); } catch (Throwable ignored) { }
                    if (id != null && name != null)
                        entries.add(new String[]{id, name, mime == null ? "" : mime,
                                String.valueOf(modified)});
                } while (cur.moveToNext());
            }
        } catch (Throwable ignored) {
        } finally { if (cur != null) cur.close(); }

        // 先收集本目录所有 lrc，再处理音频——歌词文件可能排在音频后面
        Map<String, String> lrcByBase = new HashMap<String, String>();
        for (String[] e : entries) {
            String n = e[1].toLowerCase(Locale.US);
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(e[2]) || !n.endsWith(".lrc")) continue;
            String base = n.substring(0, n.length() - 4).trim();
            if (!lrcByBase.containsKey(base))
                lrcByBase.put(base, DocumentsContract.buildDocumentUriUsingTree(tree, e[0]).toString());
        }

        for (String[] e : entries) {
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(e[2])) {
                walk(c, tree, e[0], folder + "/" + e[1], out, depth + 1, store, cb, progress);
                continue;
            }
            if (!isAudio(e[2], e[1])) continue;
            progress[0]++; // 已检查的音频文件数
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, e[0]);
            long modified = 0;
            try { modified = Long.parseLong(e[3]); } catch (Throwable ignored) { }
            MainActivity.Song s = build(c, doc, e[1], folder, modified, store);
            if (s == null) continue;
            String base = baseName(e[1]);
            s.fileName = base;
            String lrc = lrcByBase.get(base.toLowerCase(Locale.US));
            if (lrc == null && s.title != null)
                lrc = lrcByBase.get(s.title.toLowerCase(Locale.US));
            if (lrc != null) s.lrcUri = lrc;
            out.add(s);
            progress[1] = out.size();
            if (cb != null) cb.onProgress(progress[0], progress[1], folder);
        }
    }

    private static boolean isAudio(String mime, String name) {
        if (mime != null && mime.toLowerCase(Locale.US).startsWith("audio/")) return true;
        String n = name.toLowerCase(Locale.US);
        String[] ext = {".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".wma"};
        for (String e : ext) if (n.endsWith(e)) return true;
        return false;
    }

    private static MainActivity.Song build(Context c, Uri doc, String name, String folder,
                                           long modified, LibraryStore store) {
        MainActivity.Song s = new MainActivity.Song(doc, cleanName(name), "", folder, null, 0);
        s.id = stableId(doc.toString());
        s.folder = folder;
        s.dateAdded = modified > 0 ? modified / 1000L : 0L;
        s.saf = true;

        // 元数据缓存命中：跳过 MediaMetadataRetriever（冷启动扫描最大的耗时点）
        LibraryStore.TreeMeta cached = store == null ? null : store.treeMeta(doc.toString(), modified);
        if (cached != null) {
            cacheHits++;
            if (cached.title.length() > 0) s.title = cached.title;
            s.artist = cached.artist;
            s.album = cached.album;
            s.duration = cached.duration;
            s.year = cached.year;
            s.albumArt = cached.art.length() > 0 ? cached.art : null;
            return s;
        }
        cacheMisses++;

        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(c, doc);
            String v = meta(mmr, MediaMetadataRetriever.METADATA_KEY_TITLE);
            if (v != null && v.length() > 0) s.title = v;
            s.artist = nz(meta(mmr, MediaMetadataRetriever.METADATA_KEY_ARTIST));
            s.album = nz(meta(mmr, MediaMetadataRetriever.METADATA_KEY_ALBUM));
            v = meta(mmr, MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (v != null) { try { s.duration = Long.parseLong(v); } catch (Throwable ignored) { } }
            v = meta(mmr, MediaMetadataRetriever.METADATA_KEY_YEAR);
            if (v != null) { try { s.year = Integer.parseInt(v); } catch (Throwable ignored) { } }
            byte[] pic = mmr.getEmbeddedPicture();
            if (pic != null && pic.length > 0) {
                String art = cacheArt(c, s.id, pic);
                if (art != null) s.albumArt = art;
            }
        } catch (Throwable ignored) {
        } finally {
            try { mmr.release(); } catch (Throwable ignored) { }
        }
        // 必须保存原始 modified（毫秒），不能用 dateAdded*1000 反推，否则秒级截断导致永远缓存未命中
        if (store != null) store.putTreeMeta(doc.toString(), LibraryStore.TreeMeta.from(s, modified));
        return s;
    }

    private static String meta(MediaMetadataRetriever mmr, int key) {
        try { return mmr.extractMetadata(key); } catch (Throwable t) { return null; }
    }
    private static String nz(String v) {
        return (v == null || v.length() == 0 || "<unknown>".equals(v)) ? "" : v;
    }
    private static String cleanName(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    /** 稳定的正数 ID，避免与 MediaStore 的 audio id 冲突（高位区分 SAF） */
    private static long stableId(String uri) {
        long h = 0x9E3779B97F4A7C15L;
        for (int i = 0; i < uri.length(); i++) {
            h ^= uri.charAt(i);
            h *= 1099511628211L;
        }
        h &= 0x7FFFFFFFFFFFFFFFL;
        if (h == 0) h = 1;
        return h;
    }

    private static String cacheArt(Context c, long id, byte[] data) {
        File f = new File(c.getCacheDir(), "saf_art_" + id + ".jpg");
        try {
            Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
            if (bmp == null) return null;
            FileOutputStream os = new FileOutputStream(f);
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, os);
            os.close();
            bmp.recycle();
            return f.getAbsolutePath();
        } catch (Throwable t) { return null; }
    }
}
