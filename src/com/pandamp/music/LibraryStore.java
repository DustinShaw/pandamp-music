package com.pandamp.music;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 媒体库轻量持久化：收藏、播放次数、最近播放、排序/视图偏好。
 * 只存本地 SharedPreferences，不写回媒体文件（避免权限与文件损坏风险）。
 *
 * 冷启动优化：额外缓存「上次扫描结果」和 SAF 文件的元数据。
 * 启动时先读缓存把界面填起来，真正的 MediaStore / SAF 扫描放到后台线程。
 */
class LibraryStore {
    private static final String PREF = "pandamp_library";
    private static final String SONG_CACHE = "song_cache_v1";
    private static final String TREE_META = "tree_meta_v1";
    private static final String LAST_SCAN = "last_scan_ms";
    /** 缓存结构版本：v3 曲库只来自 SAF 授权目录 + 封面兜底，旧的 MediaStore 全量缓存必须失效 */
    private static final String CACHE_SCHEMA = "cache_schema";
    private static final int CURRENT_CACHE_SCHEMA = 3;

    private final SharedPreferences p;
    private JSONObject treeMetaRoot;
    private boolean treeMetaDirty = false;

    /** SAF 目录扫描结果缓存，按文档 URI + modified 命中 */
    static class TreeMeta {
        long modified;
        String title = "", artist = "", album = "", art = "";
        long duration = 0;
        int year = 0;

        static TreeMeta from(MainActivity.Song s, long modified) {
            TreeMeta m = new TreeMeta();
            m.modified = modified; // 原始毫秒值，不能用 dateAdded*1000 反推
            m.title = nz(s.title);
            m.artist = nz(s.artist);
            m.album = nz(s.album);
            m.art = s.albumArt == null ? "" : s.albumArt;
            m.duration = s.duration;
            m.year = s.year;
            return m;
        }

        private static String nz(String v) {
            return v == null ? "" : v;
        }
    }

    LibraryStore(Context c) {
        p = c.getSharedPreferences(PREF, Context.MODE_PRIVATE);
        // 一次性丢弃旧的歌曲/元数据缓存（其中 art 全为空），保留收藏、最近播放、目录授权等偏好
        if (p.getInt(CACHE_SCHEMA, 1) < CURRENT_CACHE_SCHEMA) {
            p.edit().remove(SONG_CACHE).remove(TREE_META).remove(LAST_SCAN)
                    .putInt(CACHE_SCHEMA, CURRENT_CACHE_SCHEMA).apply();
            treeMetaRoot = null;
            treeMetaDirty = false;
        }
    }

    static String key(MainActivity.Song s) {
        return Long.toString(s.id);
    }

    boolean isFavorite(String key) { return p.getBoolean("fav_" + key, false); }
    /** 喜欢/不喜欢互斥：置为喜欢时清除不喜欢（所有入口统一，媒体库点星星也生效） */
    void setFavorite(String key, boolean on) {
        android.content.SharedPreferences.Editor e = p.edit().putBoolean("fav_" + key, on);
        if (on) e.putBoolean("dis_" + key, false);
        e.apply();
    }

    boolean isDisliked(String key) { return p.getBoolean("dis_" + key, false); }
    /** 喜欢/不喜欢互斥：置为不喜欢时清除喜欢 */
    void setDisliked(String key, boolean on) {
        android.content.SharedPreferences.Editor e = p.edit().putBoolean("dis_" + key, on);
        if (on) e.putBoolean("fav_" + key, false);
        e.apply();
    }

    int playCount(String key) { return p.getInt("cnt_" + key, 0); }
    void bumpPlay(String key) { p.edit().putInt("cnt_" + key, playCount(key) + 1).apply(); }

    List<String> recent() {
        String s = p.getString("recent", "");
        if (s == null || s.length() == 0) return new ArrayList<String>();
        return new ArrayList<String>(Arrays.asList(s.split("\\|")));
    }
    void addRecent(String key) {
        List<String> r = recent();
        r.remove(key);
        r.add(0, key);
        if (r.size() > 60) r = r.subList(0, 60);
        StringBuilder sb = new StringBuilder();
        for (String k : r) { if (sb.length() > 0) sb.append('|'); sb.append(k); }
        p.edit().putString("recent", sb.toString()).apply();
    }

    int sortMode() { return p.getInt("sort", 0); }
    void setSortMode(int v) { p.edit().putInt("sort", v).apply(); }
    /** 播放模式：0=全部循环 1=单曲循环 2=随机播放，跨重启保持 */
    int loopMode() { int v = p.getInt("loopmode", 0); return v >= 0 && v <= 2 ? v : 0; }
    void setLoopMode(int v) { p.edit().putInt("loopmode", v).apply(); }
    /** 首次启动标志：全新安装后第一次进入返回 true 并落盘，之后按用户选择保持 */
    boolean firstLaunch() {
        if (p.getBoolean("first_launch_done", false)) return false;
        p.edit().putBoolean("first_launch_done", true).apply();
        return true;
    }
    boolean gridView() { return p.getBoolean("grid", false); }
    void setGridView(boolean v) { p.edit().putBoolean("grid", v).apply(); }

    // ============ 播放状态（退出后恢复上一首） ============
    /** 记住上次播放曲目的稳定标识：优先 content:// URI，SAF/本地也可用 uri 串；path 作兜底匹配 */
    void saveLastPlayed(String uri, String path, int positionMs) {
        p.edit().putString("last_uri", nz(uri))
                .putString("last_path", nz(path))
                .putInt("last_pos", Math.max(0, positionMs))
                .apply();
    }
    String lastPlayedUri() { return nz(p.getString("last_uri", "")); }
    String lastPlayedPath() { return nz(p.getString("last_path", "")); }
    int lastPlayedPos() { return Math.max(0, p.getInt("last_pos", 0)); }
    boolean hasLastPlayed() {
        String u = lastPlayedUri();
        return u.length() > 0 || lastPlayedPath().length() > 0;
    }

    /** SAF 已授权目录（持久化 URI 权限），用 | 拼接避免 Set 序列化差异 */
    List<String> treeUris() {
        String s = p.getString("trees", "");
        if (s == null || s.length() == 0) return new ArrayList<String>();
        return new ArrayList<String>(Arrays.asList(s.split("\\|")));
    }
    void addTreeUri(String uri) {
        if (uri == null || uri.length() == 0) return;
        List<String> l = treeUris();
        if (l.contains(uri)) return;
        l.add(uri);
        saveTrees(l);
    }
    void removeTreeUri(String uri) {
        List<String> l = treeUris();
        l.remove(uri);
        saveTrees(l);
    }
    private void saveTrees(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String u : l) { if (sb.length() > 0) sb.append('|'); sb.append(u); }
        p.edit().putString("trees", sb.toString()).apply();
    }

    /** 清空媒体库显示内容：歌曲缓存、SAF 元数据、扫描时间、全部授权目录；保留收藏/最近/播放次数等偏好 */
    void clearLibrary() {
        p.edit().remove(SONG_CACHE).remove(TREE_META).remove(LAST_SCAN).remove("trees").apply();
        treeMetaRoot = null;
        treeMetaDirty = false;
    }

    /**
     * 删除单曲的本地记录：收藏/不喜欢/播放次数/最近播放、SAF 元数据、歌曲缓存。
     * key=LibraryStore.key(s)，docUri=该曲 document URI，fileAddress=去重地址。
     */
    void removeSongRecord(String key, String docUri, String fileAddress) {
        List<String> r = recent();
        r.remove(key);
        StringBuilder sb = new StringBuilder();
        for (String k : r) { if (sb.length() > 0) sb.append('|'); sb.append(k); }
        p.edit().remove("fav_" + key).remove("dis_" + key).remove("cnt_" + key)
                .putString("recent", sb.toString()).apply();
        synchronized (this) {
            if (treeMetaRoot != null && docUri != null) {
                treeMetaRoot.remove(docUri);
                treeMetaDirty = true;
                flushTreeMeta();
            }
        }
        // 从歌曲缓存移除该地址的全部条目（多树扫描可能同一文件不同 URI）
        List<MainActivity.Song> cache = loadSongCache();
        List<MainActivity.Song> next = new ArrayList<MainActivity.Song>();
        for (MainActivity.Song s : cache) {
            if (!fileAddress.equals(LibraryData.fileAddress(s))) next.add(s);
        }
        if (next.size() != cache.size()) saveSongCache(next);
    }

    // ============ 冷启动缓存 ============

    long lastScanTime() { return p.getLong(LAST_SCAN, 0L); }

    /** 读取上次扫描的歌曲列表，供启动瞬间填充界面；返回空列表表示尚无缓存 */
    List<MainActivity.Song> loadSongCache() {
        List<MainActivity.Song> out = new ArrayList<MainActivity.Song>();
        String raw = p.getString(SONG_CACHE, "");
        if (raw == null || raw.length() == 0) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String uri = o.optString("uri", "");
                if (uri.length() == 0) continue;
                MainActivity.Song s = new MainActivity.Song(
                        Uri.parse(uri),
                        o.optString("title", ""),
                        o.optString("artist", ""),
                        o.optString("album", ""),
                        emptyToNull(o.optString("art", "")),
                        o.optLong("duration", 0L));
                s.id = o.optLong("id", 0L);
                s.albumId = o.optLong("albumId", 0L);
                s.year = o.optInt("year", 0);
                s.dateAdded = o.optLong("dateAdded", 0L);
                s.folder = o.optString("folder", "");
                s.genre = o.optString("genre", "");
                s.saf = o.optBoolean("saf", false);
                s.path = o.optString("path", "");
                s.fileName = o.optString("fileName", "");
                s.lrcUri = o.optString("lrcUri", "");
                out.add(s);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** 后台扫描完成后写回缓存，下次冷启动可立即显示完整列表 */
    void saveSongCache(List<MainActivity.Song> list) {
        try {
            JSONArray arr = new JSONArray();
            for (MainActivity.Song s : list) {
                JSONObject o = new JSONObject();
                o.put("uri", s.uri == null ? "" : s.uri.toString());
                o.put("title", nz(s.title));
                o.put("artist", nz(s.artist));
                o.put("album", nz(s.album));
                o.put("art", s.albumArt == null ? "" : s.albumArt);
                o.put("duration", s.duration);
                o.put("id", s.id);
                o.put("albumId", s.albumId);
                o.put("year", s.year);
                o.put("dateAdded", s.dateAdded);
                o.put("folder", nz(s.folder));
                o.put("genre", nz(s.genre));
                o.put("saf", s.saf);
                o.put("path", nz(s.path));
                o.put("fileName", nz(s.fileName));
                o.put("lrcUri", nz(s.lrcUri));
                arr.put(o);
            }
            p.edit().putString(SONG_CACHE, arr.toString())
                    .putLong(LAST_SCAN, System.currentTimeMillis()).apply();
        } catch (Throwable ignored) { }
    }

    synchronized TreeMeta treeMeta(String key, long modified) {
        if (treeMetaRoot == null) loadTreeMeta();
        JSONObject o = treeMetaRoot.optJSONObject(key);
        if (o == null || o.optLong("m", -1L) != modified) return null;
        TreeMeta m = new TreeMeta();
        m.modified = modified;
        m.title = o.optString("t", "");
        m.artist = o.optString("a", "");
        m.album = o.optString("al", "");
        m.art = o.optString("p", "");
        m.duration = o.optLong("d", 0L);
        m.year = o.optInt("y", 0);
        return m;
    }

    synchronized void putTreeMeta(String key, TreeMeta m) {
        if (treeMetaRoot == null) loadTreeMeta();
        try {
            JSONObject o = new JSONObject();
            o.put("m", m.modified);
            o.put("t", m.title);
            o.put("a", m.artist);
            o.put("al", m.album);
            o.put("p", m.art);
            o.put("d", m.duration);
            o.put("y", m.year);
            treeMetaRoot.put(key, o);
            treeMetaDirty = true;
        } catch (Throwable ignored) { }
    }

    synchronized void flushTreeMeta() {
        if (!treeMetaDirty || treeMetaRoot == null) return;
        p.edit().putString(TREE_META, treeMetaRoot.toString()).apply();
        treeMetaDirty = false;
    }

    private void loadTreeMeta() {
        treeMetaRoot = new JSONObject();
        String raw = p.getString(TREE_META, "");
        if (raw == null || raw.length() == 0) return;
        try { treeMetaRoot = new JSONObject(raw); } catch (JSONException ignored) { }
    }

    private static String nz(String s) { return s == null ? "" : s; }
    private static String emptyToNull(String s) { return s == null || s.length() == 0 ? null : s; }
}
