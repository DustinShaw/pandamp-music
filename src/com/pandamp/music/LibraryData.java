package com.pandamp.music;

import android.content.Context;
import android.database.Cursor;
import android.provider.MediaStore;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 媒体库聚合与排序：维度分组、年份/文件夹、流派映射、喜欢/不喜欢/最近播放。 */
class LibraryData {
    static final String[] DIMS = {"歌曲", "专辑", "歌手", "流派", "文件夹", "年份", "喜欢", "不喜欢", "最近"};
    static final String[] SORTS = {"标题", "歌手", "专辑", "时长", "添加时间", "播放次数", "年份"};

    static class Group {
        String name, subtitle, art;
        final List<MainActivity.Song> items = new ArrayList<MainActivity.Song>();
        Group(String n, String sub, String a) { name = n; subtitle = sub; art = a; }
        int count() { return items.size(); }
    }

    private static final Collator CN = Collator.getInstance(Locale.CHINA);
    private static String nz(String s) {
        if (s == null || s.length() == 0 || "<unknown>".equals(s)) return "";
        return s;
    }
    private static String title(MainActivity.Song s) { return nz(s.title); }
    private static String artist(MainActivity.Song s) { return nz(s.artist); }
    private static String album(MainActivity.Song s) { return nz(s.album); }

    /**
     * 文件唯一地址：SAF 用「provider + documentId」，同一文件即使通过父目录/子目录
     * 两个授权树扫描，documentId 仍相同，URI 中的 tree 段则不同，不能用完整 URI 去重。
     * 非 SAF 用真实路径；都没有时才退回文件名+时长（仅作最后兜底）。
     */
    static String fileAddress(MainActivity.Song s) {
        if (s == null) return "";
        if (s.uri != null) {
            String path = s.uri.getPath();
            if (path != null) {
                int i = path.lastIndexOf("/document/");
                if (i >= 0) {
                    String doc = path.substring(i + "/document/".length());
                    if (doc.length() > 0)
                        return "saf|" + nz(s.uri.getAuthority()) + "|" + doc;
                }
            }
        }
        if (s.path != null && s.path.length() > 0) return "path|" + s.path;
        if (s.uri != null && s.uri.toString().length() > 0) return "uri|" + s.uri.toString();
        return "meta|" + nz(s.fileName).toLowerCase(Locale.US) + "|" + (s.duration / 1000L);
    }

    /** 按文件地址去重，保留首次出现的对象与顺序（供所有列表/分类共用） */
    static List<MainActivity.Song> dedup(List<MainActivity.Song> src) {
        List<MainActivity.Song> out = new ArrayList<MainActivity.Song>();
        Set<String> seen = new HashSet<String>();
        if (src == null) return out;
        for (MainActivity.Song s : src) {
            if (s == null) continue;
            String k = fileAddress(s);
            if (k.length() == 0) k = "obj|" + System.identityHashCode(s);
            if (seen.add(k)) out.add(s);
        }
        return out;
    }

    /** 列表里是否已有同一文件（地址相同即视为同一首） */
    static boolean containsFile(List<MainActivity.Song> list, MainActivity.Song s) {
        String k = fileAddress(s);
        if (k.length() == 0) return false;
        for (MainActivity.Song x : list) if (k.equals(fileAddress(x))) return true;
        return false;
    }

    /** 排序：返回新列表，不改动原始 songs（主播放队列顺序保持稳定）。 */
    static List<MainActivity.Song> sorted(List<MainActivity.Song> src, int mode, final LibraryStore st) {
        // 分类/排序前统一去重：同一文件地址在任意维度都只出现一次
        List<MainActivity.Song> out = dedup(src);
        final int m = mode;
        Collections.sort(out, new Comparator<MainActivity.Song>() {
            @Override public int compare(MainActivity.Song a, MainActivity.Song b) {
                switch (m) {
                    case 1: return cmp(artist(a), artist(b));
                    case 2: return cmp(album(a), album(b));
                    case 3: return Long.compare(b.duration, a.duration);
                    case 4: return Long.compare(b.dateAdded, a.dateAdded);
                    case 5: return Integer.compare(st.playCount(LibraryStore.key(b)), st.playCount(LibraryStore.key(a)));
                    case 6: return Integer.compare(b.year, a.year);
                    default: return cmp(title(a), title(b));
                }
            }
        });
        return out;
    }
    private static int cmp(String a, String b) {
        if (a.length() == 0) return b.length() == 0 ? 0 : 1;
        if (b.length() == 0) return -1;
        return CN.compare(a, b);
    }

    /** 流派查询结果缓存：MediaStore 流派是嵌套 Cursor 查询，车机 300+ 曲目时切「流派」会卡顿。
     *  曲库内容不变时复用上次结果；曲目增删（id 集合变化）即失效重查。 */
    private static String genreSig = null;
    private static Map<String, String> genreCache = null;

    private static Map<String, String> genresCached(List<MainActivity.Song> src, Context ctx) {
        StringBuilder sb = new StringBuilder();
        for (MainActivity.Song s : dedup(src)) sb.append(s.id).append(',');
        String sig = sb.toString();
        if (genreCache != null && sig.equals(genreSig)) return genreCache;
        genreCache = queryGenres(ctx);
        genreSig = sig;
        return genreCache;
    }

    /** 按维度聚合分组；dim: 1专辑 2歌手 3流派 4文件夹 5年份 */
    static List<Group> groups(List<MainActivity.Song> src, int dim, Context ctx) {
        Map<String, String> genreOf = (dim == 3) ? genresCached(src, ctx) : new HashMap<String, String>();
        LinkedHashMap<String, Group> map = new LinkedHashMap<String, Group>();
        for (MainActivity.Song s : dedup(src)) {
            String k;
            String sub;
            String art = s.albumArt;
            switch (dim) {
                case 1:
                    k = album(s).length() > 0 ? album(s) : "未知专辑";
                    sub = artist(s).length() > 0 ? artist(s) : "未知艺术家";
                    break;
                case 2:
                    k = artist(s).length() > 0 ? artist(s) : "未知艺术家";
                    sub = album(s).length() > 0 ? album(s) : "未知专辑";
                    break;
                case 3:
                    String g = genreOf.get(Long.toString(s.id));
                    k = (g != null && g.length() > 0) ? g : "未知流派";
                    sub = artist(s).length() > 0 ? artist(s) : "未知艺术家";
                    break;
                case 4:
                    k = (s.folder != null && s.folder.length() > 0) ? s.folder : "未分类文件夹";
                    int slash = k.lastIndexOf('/');
                    sub = slash >= 0 ? k.substring(slash + 1) : k;
                    break;
                case 5:
                    k = s.year > 0 ? s.year + " 年" : "未知年份";
                    sub = artist(s).length() > 0 ? artist(s) : "未知艺术家";
                    break;
                default:
                    k = "全部";
                    sub = "";
            }
            Group g = map.get(k);
            if (g == null) { g = new Group(k, sub, art); map.put(k, g); }
            g.items.add(s);
        }
        List<Group> out = new ArrayList<Group>(map.values());
        Collections.sort(out, new Comparator<Group>() {
            @Override public int compare(Group a, Group b) {
                if (dim == 5) return b.name.compareTo(a.name); // 年份倒序
                return cmp(a.name, b.name);
            }
        });
        return out;
    }

    /** MediaStore 流派 → audioId 映射；失败时返回空表，分组落到"未知流派"。 */
    private static Map<String, String> queryGenres(Context ctx) {
        Map<String, String> out = new HashMap<String, String>();
        Cursor gc = null;
        try {
            gc = ctx.getContentResolver().query(MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
                    new String[]{"_id", "name"}, null, null, null);
            if (gc != null && gc.moveToFirst()) {
                do {
                    long gid = gc.getLong(0);
                    String name = gc.getString(1);
                    if (name == null || name.length() == 0) continue;
                    Cursor mc = null;
                    try {
                        mc = ctx.getContentResolver().query(
                                MediaStore.Audio.Genres.Members.getContentUri("external", gid),
                                new String[]{"audio_id"}, null, null, null);
                        if (mc != null && mc.moveToFirst()) {
                            do { out.put(Long.toString(mc.getLong(0)), name); } while (mc.moveToNext());
                        }
                    } catch (Exception ignored) { } finally { if (mc != null) mc.close(); }
                } while (gc.moveToNext());
            }
        } catch (Exception ignored) { } finally { if (gc != null) gc.close(); }
        return out;
    }

    /** 最近播放：把持久化的 id 顺序映射回当前曲库，过滤已删除条目。 */
    static List<MainActivity.Song> recentSongs(List<MainActivity.Song> all, List<String> ids) {
        Map<String, MainActivity.Song> byId = new HashMap<String, MainActivity.Song>();
        for (MainActivity.Song s : all) byId.put(Long.toString(s.id), s);
        List<MainActivity.Song> out = new ArrayList<MainActivity.Song>();
        Set<String> seenFile = new HashSet<String>();
        for (String id : ids) {
            MainActivity.Song s = byId.get(id);
            if (s == null) continue;
            // 同一文件通过不同授权树扫描时 id 不同，这里再按文件地址兜底去重
            if (seenFile.add(fileAddress(s))) out.add(s);
        }
        return out;
    }
}
