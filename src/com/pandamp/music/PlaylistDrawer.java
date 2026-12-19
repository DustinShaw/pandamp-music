package com.pandamp.music;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import java.util.HashMap;
import java.util.List;

/**
 * 左侧播放列表抽屉（流行样式）：
 * - 标题区含「正在播放」眉标 + 大标题 + 共N首 + 分隔线
 * - 每行：圆角封面缩略图 + 歌名/歌手两行 + 时长；当前项半透明蓝底 + 左侧蓝竖条 + 蓝色均衡器波形
 */
public class PlaylistDrawer extends View {
    private Paint headerPaint, eyebrowPaint, countPaint, titlePaint, artistPaint, durPaint,
            barPaint, bgPaint, pressPaint, dividerPaint, imgPaint, tagTextPaint, compactPaint;
    private List<MainActivity.Song> songs;
    private int current = -1;
    private OnSongClick callback;
    private boolean playing = false;
    private final Runnable waveTick = new Runnable() {
        @Override public void run() {
            if (!playing) return;
            invalidate();
            postOnAnimation(this);
        }
    };
    private float density;
    private float scrollY = 0f, maxScroll = 0f;
    private float touchStartY = 0f, touchStartScroll = 0f;
    private boolean dragging = false;
    private int pressedIdx = -1;

    private final float HEADER_H = 116f;       // dp 展开态标题高度
    private final float HEADER_COMPACT = 52f;  // dp 滚动收缩后的细条高度
    private final float SHRINK_DIST = 44f;     // dp 滚动多少距离后完全收缩
    private final float ITEM_H = 88f;     // dp（≥72dp 车机行高，容纳两行+封面）
    private final float COVER = 56f;      // dp 封面边长
    private int drawerBg = 0xEE141414;   // 播放列表底色：默认深灰，切歌由 setPalette 按封面主色派生

    private final HashMap<String, Bitmap> coverCache = new HashMap<String, Bitmap>();
    private Bitmap defaultCover;

    public interface OnSongClick { void onSong(int index); }

    public PlaylistDrawer(Context c) { super(c); init(c); }
    public PlaylistDrawer(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        headerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        headerPaint.setTextSize(30f * density);
        headerPaint.setColor(Color.WHITE);
        headerPaint.setTypeface(Typeface.DEFAULT_BOLD);
        eyebrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        eyebrowPaint.setTextSize(13f * density);
        eyebrowPaint.setColor(MainActivity.BLUE);
        eyebrowPaint.setTypeface(Typeface.DEFAULT_BOLD);
        tagTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        tagTextPaint.setTextSize(11f * density);
        tagTextPaint.setColor(Color.WHITE);
        tagTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
        countPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        countPaint.setTextSize(15f * density);
        countPaint.setColor(0xFF9E9E9E);
        titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        titlePaint.setTextSize(21f * density);
        titlePaint.setColor(0xFFE0E0E0);
        artistPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        artistPaint.setTextSize(15f * density);
        artistPaint.setColor(0xFF9E9E9E);
        durPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        durPaint.setTextSize(14f * density);
        durPaint.setColor(0xFF9E9E9E);
        barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        barPaint.setColor(MainActivity.BLUE);
        bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        bgPaint.setColor(MainActivity.withAlpha(MainActivity.BLUE, 0x33)); // 约 20% 半透明强调色
        pressPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        pressPaint.setColor(MainActivity.withAlpha(MainActivity.BLUE, 0x55)); // 点击瞬间更亮
        dividerPaint = new Paint();
        dividerPaint.setColor(0x33FFFFFF);
        imgPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        compactPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        compactPaint.setTextSize(16f * density);
        compactPaint.setColor(0xFFE0E0E0);
        compactPaint.setTypeface(Typeface.DEFAULT_BOLD);
    }

    /** 收缩进度 0..1：scrollY 越大标题区越薄，滚动达 SHRINK_DIST 后完全收缩为细条 */
    private float shrink() {
        return Math.max(0f, Math.min(1f, scrollY / (SHRINK_DIST * density)));
    }

    /** 当前标题区实际高度(dp)：从 HEADER_H 平滑收缩到 HEADER_COMPACT */
    private float headerH(float t) {
        return HEADER_H + (HEADER_COMPACT - HEADER_H) * t;
    }

    public void setOnSongClick(OnSongClick cb) { callback = cb; }

    /**
     * 按当前封面主色派生播放列表底色：保留约 16% 色相、各通道下限 14，
     * 得到深同色系而非死黑；alpha 固定 0xEE，仍保留底层模糊封面的淡淡透出。
     */
    public void setPalette(int base) {
        int r = Color.red(base), g = Color.green(base), b = Color.blue(base);
        r = Math.max(14, Math.round(r * 0.16f));
        g = Math.max(14, Math.round(g * 0.16f));
        b = Math.max(14, Math.round(b * 0.16f));
        drawerBg = Color.argb(0xEE, r, g, b);
        refreshAccent();
    }

    /** 强调色随当前 MainActivity.BLUE 刷新（眉标/竖条/波形/选中底/点击反馈） */
    public void refreshAccent() {
        int c = MainActivity.BLUE;
        eyebrowPaint.setColor(c);
        barPaint.setColor(c);
        bgPaint.setColor(MainActivity.withAlpha(c, 0x33));
        pressPaint.setColor(MainActivity.withAlpha(c, 0x55));
        invalidate();
    }

    /** 播放状态变化时驱动波形动画：播放中持续跳动，暂停则静止在当前帧 */
    public void setPlaying(boolean on) {
        if (playing == on) return;
        playing = on;
        if (on) postOnAnimation(waveTick);
        else invalidate();
    }

    public void setData(List<MainActivity.Song> list, int cur) {
        boolean sameList = sameSongs(songs, list);
        songs = list;
        current = cur;
        // 当前曲目在显示序里固定为第一条，因此每次切歌都回到顶部。
        scrollY = 0f;
        // 关键优化：切歌只是换选中项，列表内容没变时保留全部已解码缩略图，
        // 且封面改为绘制时按需解码（onDraw -> loadCover），不再每次切歌同步解码整首歌单。
        if (!sameList) {
            java.util.HashSet<String> keep = new java.util.HashSet<String>();
            if (list != null) {
                for (MainActivity.Song s : list) keep.add(coverKey(s));
            }
            coverCache.keySet().retainAll(keep); // 只淘汰已不在歌单里的缓存项
        }
        updateMaxScroll();
        invalidate();
    }

    /** 显示位置 → 真实队列索引：从当前曲目开始轮转，保证当前曲目永远是第一行。 */
    private int realIndex(int displayIdx) {
        int n = songs == null ? 0 : songs.size();
        if (n == 0) return displayIdx;
        int c = (current >= 0 && current < n) ? current : 0;
        return (c + displayIdx) % n;
    }

    private static String coverKey(MainActivity.Song s) {
        return (s != null && s.albumArt != null && !s.albumArt.isEmpty()) ? s.albumArt : "__default";
    }

    /** 判断歌单内容是否实质相同（按封面键逐项比较），避免切歌误判为换列表 */
    private static boolean sameSongs(List<MainActivity.Song> a, List<MainActivity.Song> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (!coverKey(a.get(i)).equals(coverKey(b.get(i)))) return false;
        }
        return true;
    }

    private Bitmap loadCover(MainActivity.Song s) {
        String key = coverKey(s);
        Bitmap b = coverCache.get(key);
        if (b != null) return b;
        int sz = Math.round(COVER * density);
        Bitmap src = null;
        if (!"__default".equals(key)) {
            try { src = BitmapFactory.decodeFile(key); } catch (Throwable t) { }
        }
        if (src == null) {
            if (defaultCover == null) {
                try {
                    defaultCover = BitmapFactory.decodeResource(getContext().getResources(), R.drawable.demo_album);
                } catch (Throwable t) { }
            }
            src = defaultCover;
        }
        if (src != null) {
            try {
                b = (src.getWidth() == sz && src.getHeight() == sz)
                        ? src : Bitmap.createScaledBitmap(src, sz, sz, true);
                coverCache.put(key, b);
            } catch (Throwable t) { }
        }
        return b;
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateMaxScroll();
    }

    private void updateMaxScroll() {
        if (songs == null) { maxScroll = 0f; return; }
        float contentH = HEADER_H * density + songs.size() * ITEM_H * density;
        maxScroll = Math.max(0f, contentH - getHeight());
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (songs == null || songs.isEmpty()) return true;
        float y = e.getY();
        switch (e.getAction()) {
            case MotionEvent.ACTION_DOWN:
                touchStartY = y; touchStartScroll = scrollY; dragging = false;
                pressedIdx = idxAt(y);
                invalidate();
                return true;
            case MotionEvent.ACTION_MOVE:
                float dy = y - touchStartY;
                if (Math.abs(dy) > 6f * density) { dragging = true; pressedIdx = -1; }
                scrollY = Math.max(0f, Math.min(touchStartScroll - dy, maxScroll));
                invalidate();
                return true;
            case MotionEvent.ACTION_UP:
                if (!dragging) {
                    int idx = idxAt(y);
                    if (idx >= 0 && idx < songs.size() && callback != null) {
                        callback.onSong(realIndex(idx));
                    }
                }
                pressedIdx = -1;
                invalidate();
                performClick();
                return true;
            case MotionEvent.ACTION_CANCEL:
                pressedIdx = -1;
                invalidate();
                return true;
        }
        return true;
    }

    private int idxAt(float y) {
        float contentY = y + scrollY - HEADER_H * density;
        return (int)(contentY / (ITEM_H * density));
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 播放列表底色：由当前封面主色派生的深同色系（alpha 0xEE），底层模糊封面淡淡透出
        canvas.drawColor(drawerBg);

        float hp = 20f * density;
        float t = shrink();
        float hh = headerH(t) * density;   // 当前标题区实际高度(px)

        // ---- 列表内容：裁剪到标题区下方，滚动项不会盖住标题 ----
        if (songs != null) {
            canvas.save();
            canvas.clipRect(0f, hh, w, h);
            float top = HEADER_H * density - scrollY;
            float itemH = ITEM_H * density;
            float coverS = COVER * density;
            long now = android.os.SystemClock.uptimeMillis();

            for (int i = 0; i < songs.size(); i++) {
            float y = top + i * itemH;
            if (y > h || y + itemH < hh) continue;
            int real = realIndex(i);
            MainActivity.Song s = songs.get(real);
            boolean isCur = (real == current);

            // 当前项半透明蓝底（圆角）+ 左侧蓝竖条
            if (isCur) {
                canvas.drawRoundRect(4f * density, y + 4f * density,
                        w - 4f * density, y + itemH - 4f * density,
                        10f * density, 10f * density, bgPaint);
                canvas.drawRect(0, y + 10f * density, 3f * density,
                        y + itemH - 10f * density, barPaint);
            }
            // 点击瞬间蓝色反馈
            if (i == pressedIdx) {
                canvas.drawRoundRect(4f * density, y + 4f * density,
                        w - 4f * density, y + itemH - 4f * density,
                        10f * density, 10f * density, pressPaint);
            }

            // 封面缩略图（圆角裁剪）
            float cx = hp, cy = y + (itemH - coverS) / 2f;
            Bitmap cover = loadCover(s);
            if (cover != null) {
                Path path = new Path();
                RectF rf = new RectF(cx, cy, cx + coverS, cy + coverS);
                path.addRoundRect(rf, 8f * density, 8f * density, Path.Direction.CW);
                canvas.save();
                canvas.clipPath(path);
                canvas.drawBitmap(cover, null, rf, imgPaint);
                canvas.restore();
            }

            // 歌名 / 歌手 两行
            float tx = hp + coverS + 12f * density;
            float maxW = w - tx - 92f * density;
            String title = s.title != null ? s.title : "未知歌曲";
            titlePaint.setColor(isCur ? Color.WHITE : 0xFFE0E0E0);
            titlePaint.setFakeBoldText(isCur);
            canvas.drawText(ellipsize(title, titlePaint, maxW), tx, y + 36f * density, titlePaint);

            String artist = (s.artist != null && !s.artist.isEmpty() && !"<unknown>".equals(s.artist))
                    ? s.artist : (s.album != null && !s.album.isEmpty() && !"<unknown>".equals(s.album) ? s.album : "");
            artistPaint.setColor(isCur ? 0xBBFFFFFF : 0xFF9E9E9E);
            canvas.drawText(ellipsize(artist, artistPaint, maxW), tx, y + 62f * density, artistPaint);

            // 右侧信息列统一右边界：普通行显示时长，当前项用波形取代时长（同一列，避免挤压/错位）
            String dur = MainActivity.fmt(s.duration);
            float durW = durPaint.measureText(dur);
            float colCenter = w - hp - durW / 2f; // 与普通行右对齐时长的文本中心完全一致
            if (!isCur) {
                durPaint.setColor(0xFF9E9E9E);
                canvas.drawText(dur, w - hp - durW, y + 62f * density, durPaint);
            }

            // 当前项右侧均衡器波形（蓝色，播放中跳动，暂停静止）：行内垂直居中，横向对齐时长列中心
            if (isCur) {
                float by = y + itemH / 2f;
                int bars = 5;
                float bw = 2.6f * density;
                float gap = 4.2f * density;
                float startX = colCenter - (bars * bw + (bars - 1) * gap) / 2f;
                for (int k = 0; k < bars; k++) {
                    float half = barHalf(k, now);
                    float x = startX + k * (bw + gap);
                    canvas.drawRoundRect(x, by - half * density, x + bw, by + half * density,
                            bw / 2f, bw / 2f, barPaint);
                }
            }
            }
            canvas.restore();
        }

        // ---- 标题区：常驻最上层，随滚动收缩为细条 ----
        int n = songs == null ? 0 : songs.size();
        if (t < 1f) {
            // 展开态：大标题 + 计数，随收缩淡出（眉标「正在播放」已去掉）
            int a = (int)(255 * (1f - t));
            headerPaint.setAlpha(a); countPaint.setAlpha(a);
            canvas.drawText("播放列表", hp, hp + 44f * density, headerPaint);
            canvas.drawText("共 " + n + " 首", hp + headerPaint.measureText("播放列表") + 16f * density,
                    hp + 44f * density, countPaint);
            headerPaint.setAlpha(255); countPaint.setAlpha(255);
        }
        if (t > 0f) {
            // 收缩细条：单行"播放列表 · 共N首"，随滚动淡入，垂直居中在细条内
            int a = (int)(255 * t);
            compactPaint.setAlpha(a);
            String compact = "播放列表 · 共 " + n + " 首";
            float cy = hh / 2f + 6f * density;
            canvas.drawText(compact, hp, cy, compactPaint);
            compactPaint.setAlpha(255);
        }
        // 分隔线贴在标题区底缘，随收缩上移
        float divY = hh - 6f * density;
        canvas.drawLine(hp, divY, w - hp, divY, dividerPaint);
    }

    /** 第 k 根柱子的半高(dp)：播放时按时间做双正弦叠加跳动，暂停时固定为静止波形 */
    private float barHalf(int k, long t) {
        if (!playing) return 4f + (k % 3) * 1.5f;
        double sec = t / 1000.0;
        double v = Math.sin(sec * 6.0 + k * 1.1) * 0.6
                + Math.sin(sec * 9.7 + k * 2.3) * 0.4;
        return 3f + (float)((v + 1.0) / 2.0) * 11f;
    }

    private String ellipsize(String s, Paint p, float maxW) {
        if (s == null) return "";
        if (maxW < 4f) return "";
        if (p.measureText(s) <= maxW) return s;
        int len = s.length();
        while (len > 1 && p.measureText(s.substring(0, len) + "…") > maxW) len--;
        return s.substring(0, len) + "…";
    }
}
