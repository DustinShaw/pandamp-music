package com.pandamp.music;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.net.Uri;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 逐行歌词：当前行白色高亮，上下行渐暗；垂直平滑滚动。
 * 视频原版 LyricView 左对齐，当前行在可视区偏上位置。
 */
public class LyricView extends View {
    static class Line {
        long time;      // 行起始时刻
        long end;       // 行结束时刻（下一行起点，卡拉OK均分用）
        String text;
        Line(long t, String s){ time=t; text=s; end=t + 4000L; }
    }

    private final List<Line> lines = new ArrayList<>();
    private boolean loaded = false;
    private boolean loading = false;    // 切歌等待歌词结果：留白态，不画旧歌词
    private int current = -1;
    private long curMs;             // 当前播放进度，供卡拉OK逐字高亮
    private Paint paint;
    private Paint karaokePaint;     // 唱过的字：暖白高亮
    private Paint clockPaint;       // 无歌词时的日期时间（左对齐标题栏）
    private float lineHeight, baseTextSize, scrollY, targetScroll, density;

    // 时钟只在整分跳变时重绘一次，不随播放帧空转。
    // v1.9.157：公历行格式为「2026-12-22 · Week 52 · 星期二」，节假日增补在行末尾
    private static final String[] WEEKDAYS_FULL = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
    private long clockNextMs = 0L;
    // v1.9.153 A 方案翻页钟：整分跳变时只翻变化位，动画 400ms 后即停，不空转
    private static final long FLIP_DURATION_MS = 400L;
    private String clockPrevTime = null;   // 上次显示的时间，检测跳变
    private long flipStartMs = 0L;         // 0=无动画
    private int flipIdx = -1;              // 变化字符索引
    private char flipFrom = '0', flipTo = '0';
    private Paint flipSlitPaint;           // 中缝细线
    private final Runnable flipTick = new Runnable() {
        @Override public void run() {
            if (flipStartMs == 0L) return;
            long e = System.currentTimeMillis() - flipStartMs;
            if (e >= FLIP_DURATION_MS) { flipStartMs = 0L; invalidate(); }
            else { invalidate(); postOnAnimation(this); }
        }
    };
    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            clockNextMs = 0L;
            invalidate();
        }
    };

    private static final Pattern LRC_TIME = Pattern.compile("\\[(\\d{1,2}):(\\d{2}(?:\\.\\d{1,3})?)\\]");
    // 占位歌词：纯音乐/无歌词类 LRC 只有一两行提示，等同无歌词 → 交给时钟。
    private static final Pattern PLACEHOLDER_LRC = Pattern.compile(
            "纯音乐|请欣赏|请您欣赏|instrumental|无歌词|暂无歌词|歌词.*未提供",
            Pattern.CASE_INSENSITIVE);

    public LyricView(Context c) { super(c); init(c); }
    public LyricView(Context c, AttributeSet a) { super(c, a); init(c); }

    private void init(Context c) {
        density = c.getResources().getDisplayMetrics().density;
        paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setTextAlign(Paint.Align.LEFT);
        baseTextSize = 26f * density; // 歌词整体加大（原 22f）
        karaokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        karaokePaint.setTextAlign(Paint.Align.LEFT);
        clockPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        clockPaint.setTextAlign(Paint.Align.LEFT);
        // v1.9.148：截图风格——超粗无衬线；sans-serif-black 不可用时回退 DEFAULT_BOLD
        android.graphics.Typeface heavy = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.NORMAL);
        clockPaint.setTypeface(heavy != null ? heavy : android.graphics.Typeface.DEFAULT_BOLD);
        flipSlitPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        flipSlitPaint.setColor(0x55000000); // 半透明黑中缝，强化翻页识别
        flipSlitPaint.setStrokeWidth(1.2f * density);
        // 独立软件层：让 onDraw 的 CLEAR 只清本 View 画布，露出下层模糊背景；
        // 否则硬件加速下 CLEAR 会清到窗口 canvas，把下层背景一起抹成黑块。
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        setNoLyrics();
    }

    public void setNoLyrics() {
        lines.clear();
        current = -1;
        loaded = false;
        loading = false;
        scrollY = targetScroll = 0f;
        refitTextSize(); // 恢复基准字号，不沿用上一首的缩小值
    }

    /** 切歌等待歌词结果：清掉旧歌词但进入留白态，不画旧歌词 */
    public void clearLyricsOnly() {
        lines.clear();
        current = -1;
        loaded = false;
        loading = true;
        scrollY = targetScroll = 0f;
        refitTextSize();
        invalidate();
    }

    public boolean hasLyrics() { return loaded; }

    public void setLyrics(String[] texts) {
        lines.clear();
        long t = 0;
        for (String s : texts) { Line ln = new Line(t, s); ln.end = t + 4000L; lines.add(ln); t += 4000; }
        current = -1;
        refitTextSize();
    }

    /**
     * 读取 LRC 源（本地路径或 content:// URI）并解码为文本（UTF-8 / GBK）。
     * 纯 I/O + 解码，不触碰 View 状态，可安全在后台线程调用：
     * 切歌时把 findLrc + 读文件都放到后台，避免阻塞 UI 线程造成顿感。
     */
    public static String readLrcSource(Context c, String source) {
        if (source == null || source.length() == 0) return null;
        InputStream in = null;
        try {
            if (source.startsWith("content://")) in = c.getContentResolver().openInputStream(Uri.parse(source));
            else in = new FileInputStream(source);
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return decode(bos.toByteArray());
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) { }
        }
    }

    /** 读取本地路径或 content:// URI 的 LRC 文件（自动识别 UTF-8 / GBK） */
    public boolean loadLrc(Context c, String source) {
        return loadLrcText(readLrcSource(c, source));
    }

    /** UTF-8 BOM → 严格 UTF-8 → GB18030（兼容 GBK），避免中文歌词乱码或解析失败 */
    private static String decode(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xEF && (b[1] & 0xFF) == 0xBB && (b[2] & 0xFF) == 0xBF)
            return new String(b, 3, b.length - 3, java.nio.charset.Charset.forName("UTF-8"));
        try {
            CharsetDecoder dec = java.nio.charset.Charset.forName("UTF-8").newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return dec.decode(ByteBuffer.wrap(b)).toString();
        } catch (Throwable t) {
            try { return new String(b, "GB18030"); }
            catch (Throwable t2) { return new String(b); }
        }
    }

    /**
     * 占位式短歌词判定：行数 <= 3 且字数 <= 20；或关键词命中且行数 <= 3 且字数 <= 64。
     * 必须在 loadLrcText 解析完成后、写入 lines 之前调用；判为占位时返回 false，
     * 让 MainActivity 的「外部 LRC → 内嵌 LRC → setNoLyrics()」链路自然落到时钟。
     */
    private static boolean isPlaceholderLyrics(List<Line> parsed) {
        int n = parsed.size();
        if (n == 0 || n > 3) return false;
        int chars = 0;
        boolean keyword = false;
        for (Line ln : parsed) {
            String s = ln.text.replaceAll("\\s+", "");
            chars += s.length();
            if (PLACEHOLDER_LRC.matcher(s).find()) keyword = true;
        }
        return (chars <= 20) || (keyword && chars <= 64);
    }

    /** 解析 LRC 文本，支持 [mm:ss.xx] / [mm:ss] / [mm:ss:xx] 与多时间戳行 */
    public boolean loadLrcText(String text) {
        if (text == null || text.length() == 0) return false;
        // 兼容 [00:12:34] 百分秒格式与中文冒号
        String norm = text.replaceAll("\\[(\\d{1,2}):(\\d{2}):(\\d{1,2})\\]", "[$1:$2.$3]")
                .replace('：', ':');
        List<Line> parsed = new ArrayList<>();
        String[] rows = norm.split("\\r?\\n");
        for (String line : rows) {
            Matcher m = LRC_TIME.matcher(line);
            while (m.find()) {
                long min = Long.parseLong(m.group(1));
                double sec = Double.parseDouble(m.group(2));
                long ms = min * 60000L + (long)(sec * 1000);
                String body = line.substring(m.end()).trim();
                String lyric = LRC_TIME.matcher(body).replaceAll("").trim();
                // 去掉常见前缀符号，保留空行之外的正文
                while (lyric.startsWith(":")) lyric = lyric.substring(1).trim();
                if (!TextUtils.isEmpty(lyric)) parsed.add(new Line(ms, lyric));
                if (lyric.length() == 0) break; // 该行所有时间戳都已处理
            }
        }
        if (parsed.isEmpty()) return false;
        if (isPlaceholderLyrics(parsed)) return false; // 纯音乐占位歌词等同无歌词
        Collections.sort(parsed, new Comparator<Line>() {
            @Override public int compare(Line a, Line b) { return Long.compare(a.time, b.time); }
        });
        lines.clear(); lines.addAll(parsed); current = -1;
        // 每行结束时刻 = 下一行起点；末行兜底 4s。供卡拉OK按行时长均分逐字时刻
        for (int i = 0; i < lines.size() - 1; i++) lines.get(i).end = lines.get(i + 1).time;
        Line last = lines.get(lines.size() - 1);
        if (last.end <= last.time) last.end = last.time + 4000L;
        loaded = true; loading = false; scrollY = targetScroll = 0f;
        refitTextSize();
        return true;
    }

    public void updateTime(long ms) {
        curMs = ms;
        int idx = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).time <= ms) idx = i; else break;
        }
        if (idx != current) {
            current = idx;
            targetScroll = current >= 0 ? current * lineHeight : 0f;
        }
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        lineHeight = Math.max(56f * density, h / 5f); // 行高随字号加大，防行间拥挤
        refitTextSize();
    }

    /** 布局就绪后确定基准字号；每行是否缩小在绘制时按自身宽度逐行判断 */
    private void refitTextSize() {
        int w = getWidth();
        if (w <= 0) return; // 布局未就绪时由 onSizeChanged 兜底重算
        // 基准字号受行高约束（每次从固定值重算，避免旋转屏幕时累积缩小）
        baseTextSize = Math.min(26f * density, lineHeight * 0.66f);
        invalidate();
    }

    /**
     * 逐行字号：标题长则缩字号的思路应用到歌词，每行按自身文字宽度与可用宽度比较，
     * 超出才按比例缩，短行保持基准大字。当前行额外 ×1.12 且加粗，故按其最大字号测量。
     */
    private float sizeForLine(String text, boolean isCurrent) {
        // 所有行统一字号：避免切行时字号突变造成"向上抖动"
        float base = baseTextSize;
        float usable = getWidth() * 0.96f; // 留 4% 余量，防末尾贴边
        if (usable <= 0) return base;
        paint.setTextSize(base);
        float lw = paint.measureText(text);
        if (lw > usable) return Math.max(5f * density, base * usable / lw); // 下限极低，保证超长行也能完整放下
        return base;
    }

    /**
     * 无歌词时的日期时间：左缘与标题栏共用 x=0，垂直中心承袭信息卡位置。
     * 只在整分跳变时重绘一次，不随播放帧空转。
     */
    private void drawClock(Canvas canvas, int w, int h) {
        long now = System.currentTimeMillis();
        if (clockNextMs == 0L || now >= clockNextMs) {
            long delay = 60000L - (now % 60000L);
            clockNextMs = now + delay;
            removeCallbacks(clockTick);
            postDelayed(clockTick, delay);
        }

        Calendar cal = Calendar.getInstance();
        // ISO 周：周一为首、首周至少 4 天 → 2026-12-20 得第 51 周（与用户示例一致）
        cal.setFirstDayOfWeek(Calendar.MONDAY);
        cal.setMinimalDaysInFirstWeek(4);
        String week = WEEKDAYS_FULL[cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY];
        String date = cal.get(Calendar.YEAR) + "-" + (cal.get(Calendar.MONTH) + 1) + "-"
                + cal.get(Calendar.DAY_OF_MONTH) + " · Week " + cal.get(Calendar.WEEK_OF_YEAR)
                + " · " + week;
        String time = String.format(Locale.ROOT, "%02d:%02d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE));
        // v1.9.155：公历节假日直接增补在公历行末尾。
        // v1.9.158：当天无节假日时，改为追加「N天后X」。
        // v1.9.160：1 天后改为「明天X」；当天无且昨天有则优先显示「昨天X」。
        String publicHoliday = LunarCalendar.publicHoliday(cal);
        if (!publicHoliday.isEmpty()) {
            date += " · " + publicHoliday;
        } else {
            Calendar tomorrow = (Calendar) cal.clone();
            tomorrow.add(Calendar.DAY_OF_MONTH, 1);
            String tomorrowHoliday = LunarCalendar.publicHoliday(tomorrow);
            Calendar yesterday = (Calendar) cal.clone();
            yesterday.add(Calendar.DAY_OF_MONTH, -1);
            String yesterdayHoliday = LunarCalendar.publicHoliday(yesterday);
            if (!tomorrowHoliday.isEmpty()) {
                date += " · 明天" + tomorrowHoliday;
            } else if (!yesterdayHoliday.isEmpty()) {
                date += " · 昨天" + yesterdayHoliday;
            } else {
                int[] days = new int[1];
                String next = LunarCalendar.nextPublicHoliday(cal, days);
                if (!next.isEmpty()) date += " · " + days[0] + "天后" + next;
            }
        }
        // v1.9.155：农历行改为「丙午马年 · 冬月十二」，末尾增补农历节日与节气，同名去重。
        // v1.9.158：当天无农历节日/节气时，改为追加「N天后X」。
        // v1.9.160：1 天后改为「明天X」；当天无且昨天有则优先显示「昨天X」。
        String lunar = LunarCalendar.format(cal);
        String lunarExtras = LunarCalendar.lunarExtras(cal);
        if (!lunarExtras.isEmpty()) {
            lunar += " · " + lunarExtras;
        } else {
            Calendar tomorrow = (Calendar) cal.clone();
            tomorrow.add(Calendar.DAY_OF_MONTH, 1);
            String tomorrowExtras = LunarCalendar.lunarExtras(tomorrow);
            Calendar yesterday = (Calendar) cal.clone();
            yesterday.add(Calendar.DAY_OF_MONTH, -1);
            String yesterdayExtras = LunarCalendar.lunarExtras(yesterday);
            if (!tomorrowExtras.isEmpty()) {
                lunar += " · 明天" + tomorrowExtras;
            } else if (!yesterdayExtras.isEmpty()) {
                lunar += " · 昨天" + yesterdayExtras;
            } else {
                int[] days = new int[1];
                String next = LunarCalendar.nextLunarExtra(cal, days);
                if (!next.isEmpty()) lunar += " · " + days[0] + "天后" + next;
            }
        }

        // v1.9.147：车机观看距离远，放大时钟两行字号（时间 40→48，日期 12→17）
        // v1.9.149：时间加一档 48→56；v1.9.150：再加三档 56→80，日期 17 不变
        float timeSize = 80f * density;
        float dateSize = 17f * density;
        float gap = timeSize * 1.32f;   // 仅作块居中基准，保持时间 y1 不变
        float blockH = gap + dateSize;
        float centerY = h * 0.42f;
        float y1 = centerY - blockH * 0.5f + timeSize;
        // v1.9.151：日期紧贴时间，空一行（一个日期行高）后显示
        // v1.9.152：间距再调大，空一行半（dateSize * 3.0）
        float y2 = y1 + dateSize * 3.0f;

        // v1.9.148：字体在 init 里一次性设为超粗体，此处不再重置
        clockPaint.setColor(0xE6FFFFFF);
        clockPaint.setTextSize(timeSize);

        // v1.9.153：检测整分跳变，只翻变化的那一位
        if (clockPrevTime == null) {
            clockPrevTime = time; // 首次显示：不翻页
        } else if (!time.equals(clockPrevTime) && flipStartMs == 0L) {
            int idx = -1;
            for (int i = 0; i < Math.min(time.length(), clockPrevTime.length()); i++) {
                if (time.charAt(i) != clockPrevTime.charAt(i)) { idx = i; break; }
            }
            if (idx >= 0) {
                flipIdx = idx;
                flipFrom = clockPrevTime.charAt(idx);
                flipTo = time.charAt(idx);
                clockPrevTime = time;
                flipStartMs = now;
                postOnAnimation(flipTick);
            }
        }

        float p = 0f;
        if (flipStartMs > 0L) {
            long e = now - flipStartMs;
            if (e >= FLIP_DURATION_MS) { flipStartMs = 0L; }
            else { p = (float) e / (float) FLIP_DURATION_MS; }
        }
        drawTime(canvas, time, y1, timeSize, p);

        float usable = w * 0.94f;
        clockPaint.setColor(0x99FFFFFF);
        clockPaint.setTextSize(dateSize);
        float dateW = clockPaint.measureText(date);
        if (dateW > usable) clockPaint.setTextSize(dateSize * usable / dateW); // 长日期防溢出
        canvas.drawText(date, 0f, y2, clockPaint);

        // v1.9.154：农历行，15f，比日期行更淡；紧贴日期下方一行
        if (!lunar.isEmpty()) {
            float lunarSize = 15f * density;
            float y3 = y2 + lunarSize * 1.8f;
            clockPaint.setColor(0x80FFFFFF);
            clockPaint.setTextSize(lunarSize);
            float lunarW = clockPaint.measureText(lunar);
            if (lunarW > usable) clockPaint.setTextSize(lunarSize * usable / lunarW);
            canvas.drawText(lunar, 0f, y3, clockPaint);
        }
    }

    /**
     * v1.9.153 翻页钟绘制：逐字符绘制，变化位按 p 做「上半收缩 + 下半展开」伪翻页。
     * 静态位直接画；翻页位上下半各裁一半，中缝画细线。
     */
    private void drawTime(Canvas canvas, String time, float baseline, float size, float p) {
        float x = 0f;
        float mid = baseline - size * 0.36f;   // 字符垂直中线（基线以上 0.36 字号）
        float top = baseline - size * 0.80f;
        float bottom = baseline + size * 0.20f;
        for (int i = 0; i < time.length(); i++) {
            char ch = time.charAt(i);
            float cw = clockPaint.measureText(String.valueOf(ch));
            if (i == flipIdx && flipStartMs > 0L && p > 0f && p < 1f) {
                drawFlipChar(canvas, String.valueOf(flipFrom), String.valueOf(flipTo),
                        x, cw, baseline, top, mid, bottom, p);
            } else {
                canvas.drawText(String.valueOf(ch), x, baseline, clockPaint);
            }
            x += cw;
        }
    }

    /** 单字符伪翻页：前半程旧字上半收缩，后半程新字下半展开；中缝线常驻。 */
    private void drawFlipChar(Canvas canvas, String from, String to, float x, float cw,
                              float baseline, float top, float mid, float bottom, float p) {
        float right = x + cw;
        if (p < 0.5f) {
            float sy = 1f - 2f * p; // 上半 1→0 收缩
            canvas.save();
            canvas.clipRect(x, top - 2f, right, mid);
            canvas.translate(0f, mid);
            canvas.scale(1f, sy);
            canvas.translate(0f, -mid);
            canvas.drawText(from, x, baseline, clockPaint);
            canvas.restore();
            canvas.save();
            canvas.clipRect(x, mid, right, bottom + 2f);
            canvas.drawText(from, x, baseline, clockPaint);
            canvas.restore();
        } else {
            float sy = (p - 0.5f) * 2f; // 下半 0→1 展开
            canvas.save();
            canvas.clipRect(x, top - 2f, right, mid);
            canvas.drawText(to, x, baseline, clockPaint);
            canvas.restore();
            canvas.save();
            canvas.clipRect(x, mid, right, bottom + 2f);
            canvas.translate(0f, mid);
            canvas.scale(1f, sy);
            canvas.translate(0f, -mid);
            canvas.drawText(to, x, baseline, clockPaint);
            canvas.restore();
        }
        canvas.drawLine(x, mid, right, mid, flipSlitPaint);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;

        // 先清屏：本 View 透明且叠在模糊背景上，歌词↔时钟切换若不清除，上一帧像素会残留成"同时出现"。
        // 用 CLEAR 只抹本 View 画布内容，露出下层模糊背景，不留黑块。
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR);

        // 切歌等待歌词结果：留白，不画旧歌词也不画时钟
        if (loading) return;

        float anchorY = h * 0.30f; // 当前行锚点（可视区偏上，还原视频位置）

        // v1.9.146 E 方案：无歌词时显示日期时间，左缘与标题栏对齐；有歌词时照常绘制歌词。
        if (!loaded || lines.isEmpty()) {
            drawClock(canvas, w, h);
            return;
        }

        scrollY += (targetScroll - scrollY) * 0.15f;
        if (Math.abs(targetScroll - scrollY) < 0.5f) scrollY = targetScroll;

        for (int i = 0; i < lines.size(); i++) {
            float y = anchorY + (i * lineHeight) - scrollY;
            if (y < -lineHeight || y > h + lineHeight) continue;
            int dist = Math.abs(i - current);
            int alpha;
            switch (dist) {
                case 0: alpha = 200; break; // 当前行未唱部分较亮，已唱部分由 drawKaraoke 暖白叠亮
                case 1: alpha = 165; break;
                case 2: alpha = 105; break;
                default: alpha = 60; break;
            }
            paint.setColor(Color.argb(alpha, 255, 255, 255));
            boolean isCur = (dist == 0);
            // 当前行用真 BOLD 字重（比伪加粗更粗），其余行常规；字号仍统一，不引入切行字号跳动
            paint.setTypeface(isCur ? android.graphics.Typeface.DEFAULT_BOLD : android.graphics.Typeface.DEFAULT);
            paint.setFakeBoldText(isCur);
            float size = sizeForLine(lines.get(i).text, isCur);
            paint.setTextSize(size);
            String text = lines.get(i).text;
            canvas.drawText(text, 0, y, paint);
            if (isCur) drawKaraoke(canvas, lines.get(i), text, y, size);
        }
    }

    /**
     * 卡拉OK（方案B：行内均分）：当前行按播放进度从左到右逐字点亮。
     * 行时长 = end - time，字数 n，第 k 字在 (k+1)/n 处点亮；用 clipRect 只重绘已唱部分，
     * 字宽按单字 measureText 累加，保证加粗/字号与底层文字完全一致、不产生横向错位。
     */
    private void drawKaraoke(Canvas canvas, Line ln, String text, float y, float size) {
        int n = text.length();
        if (n == 0) return;
        long dur = ln.end - ln.time;
        if (dur <= 0) return;
        float progress = (float)(curMs - ln.time) / (float) dur;
        if (progress <= 0f) return;
        if (progress >= 1f) progress = 1f;

        // 逐字累加宽度，找到已唱部分的右边界 x
        float x = 0f, bound = 0f;
        for (int k = 0; k < n; k++) {
            float cw = paint.measureText(text, k, k + 1);
            float charStart = x;
            x += cw;
            // 该字开始点亮的进度阈值；字内按线性比例推进，得到平滑前沿
            float startRatio = (float) k / n;
            float endRatio = (float) (k + 1) / n;
            if (progress >= endRatio) {
                bound = x;
            } else if (progress > startRatio) {
                bound = charStart + cw * (progress - startRatio) / (endRatio - startRatio);
                break;
            } else {
                break;
            }
        }
        if (bound <= 0f) return;

        // 复制底层文字的画笔属性，只改颜色为亮白，clip 出已唱区间叠画
        karaokePaint.setTextSize(size);
        karaokePaint.setTypeface(paint.getTypeface()); // 与主文字字重一致（当前行 BOLD）
        karaokePaint.setFakeBoldText(paint.isFakeBoldText());
        karaokePaint.setColor(0xFFFFFFFF); // 正在唱的字：亮白纯白（未唱部分仍为 alpha 200 白）
        canvas.save();
        canvas.clipRect(0f, y - size * 1.25f, bound, y + size * 0.4f);
        canvas.drawText(text, 0, y, karaokePaint);
        canvas.restore();
    }
}
