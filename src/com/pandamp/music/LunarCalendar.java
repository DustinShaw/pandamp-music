package com.pandamp.music;

import java.util.Calendar;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TimeZone;

/**
 * 公历转农历（1900-2100），零依赖、纯本地计算。
 * 数据表 lunarInfo 为经典位编码：bit0-3 闰月月份(0=无闰)，bit16 闰月天数(0=29/1=30)，
 * bit15..bit4 正月到腊月大小月(1=30/0=29)。
 * 显示格式：丙午马年 · 冬月十二；另提供公历固定节假日、农历节日与二十四节气，
 * 以及下一个公历节假日 / 农历节日或节气的天数倒计时。
 */
final class LunarCalendar {
    private static final int[] LUNAR_INFO = {
            0x04bd8,0x04ae0,0x0a570,0x054d5,0x0d260,0x0d950,0x16554,0x056a0,0x09ad0,0x055d2,
            0x04ae0,0x0a5b6,0x0a4d0,0x0d250,0x1d255,0x0b540,0x0d6a0,0x0ada2,0x095b0,0x14977,
            0x04970,0x0a4b0,0x0b4b5,0x06a50,0x06d40,0x1ab54,0x02b60,0x09570,0x052f2,0x04970,
            0x06566,0x0d4a0,0x0ea50,0x06e95,0x05ad0,0x02b60,0x186e3,0x092e0,0x1c8d7,0x0c950,
            0x0d4a0,0x1d8a6,0x0b550,0x056a0,0x1a5b4,0x025d0,0x092d0,0x0d2b2,0x0a950,0x0b557,
            0x06ca0,0x0b550,0x15355,0x04da0,0x0a5d0,0x14573,0x052d0,0x0a9a8,0x0e950,0x06aa0,
            0x0aea6,0x0ab50,0x04b60,0x0aae4,0x0a570,0x05260,0x0f263,0x0d950,0x05b57,0x056a0,
            0x096d0,0x04dd5,0x04ad0,0x0a4d0,0x0d4d4,0x0d250,0x0d558,0x0b540,0x0b5a0,0x195a6,
            0x095b0,0x049b0,0x0a974,0x0a4b0,0x0b27a,0x06a50,0x06d40,0x0af46,0x0ab60,0x09570,
            0x04af5,0x04970,0x064b0,0x074a3,0x0ea50,0x06b58,0x05ac0,0x0ab60,0x096d5,0x092e0,
            0x0c960,0x0d954,0x0d4a0,0x0da50,0x07552,0x056a0,0x0abb7,0x025d0,0x092d0,0x0cab5,
            0x0a950,0x0b4a0,0x0baa4,0x0ad50,0x055d9,0x04ba0,0x0a5b0,0x15176,0x052b0,0x0a930,
            0x07954,0x06aa0,0x0ad50,0x05b52,0x04b60,0x0a6e6,0x0a4e0,0x0d260,0x0ea65,0x0d530,
            0x05aa0,0x076a3,0x096d0,0x04bd7,0x04ad0,0x0a4d0,0x1d0b6,0x0d250,0x0d520,0x0dd45,
            0x0b5a0,0x056d0,0x055b2,0x049b0,0x0a577,0x0a4b0,0x0aa50,0x1b255,0x06d20,0x0ada0,
            0x14b63,0x09370,0x049f8,0x04970,0x064b0,0x168a6,0x0ea50,0x06b20,0x1a6c4,0x0aae0,
            0x0a2e0,0x0d2e3,0x0c960,0x0d557,0x0d4a0,0x0da50,0x05d55,0x056a0,0x0a6d0,0x055d4,
            0x052d0,0x0a9b8,0x0a950,0x0b4a0,0x0b6a6,0x0ad50,0x055a0,0x0aba4,0x0a5b0,0x052b0,
            0x0b273,0x06930,0x07337,0x06aa0,0x0ad50,0x14b55,0x04b60,0x0a570,0x054e4,0x0d160,
            0x0e968,0x0d520,0x0daa0,0x16aa6,0x056d0,0x04ae0,0x0a9d4,0x0a2d0,0x0d150,0x0f252,
            0x0d520
    };
    private static final String[] MONTHS = {"", "正", "二", "三", "四", "五", "六", "七", "八", "九", "十", "冬", "腊"};
    private static final String[] TENS = {"初", "十", "廿", "三"};
    private static final String[] DIGITS = {"", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
    private static final String[] GAN = {"甲", "乙", "丙", "丁", "戊", "己", "庚", "辛", "壬", "癸"};
    private static final String[] ZHI = {"子", "丑", "寅", "卯", "辰", "巳", "午", "未", "申", "酉", "戌", "亥"};
    private static final String[] ZODIAC = {"鼠", "牛", "虎", "兔", "龙", "蛇", "马", "羊", "猴", "鸡", "狗", "猪"};

    private static final String[] SOLAR_TERMS = {
            "小寒", "大寒", "立春", "雨水", "惊蛰", "春分", "清明", "谷雨",
            "立夏", "小满", "芒种", "夏至", "小暑", "大暑", "立秋", "处暑",
            "白露", "秋分", "寒露", "霜降", "立冬", "小雪", "大雪", "冬至"
    };
    // 1900-01-06 02:05 UTC 起，各节气相对分钟偏移（经典 24 节气近似表，1900-2100）。
    private static final int[] SOLAR_TERM_MINUTES = {
            0, 21208, 42467, 63836, 85337, 107014, 128867, 150921,
            173149, 195551, 218072, 240693, 263343, 285988, 308563, 331033,
            353350, 375494, 397447, 419210, 440795, 462224, 483532, 504758
    };
    private static final double TROPICAL_YEAR_MS = 31556925974.7d;

    private static final class LunarDate {
        int year;
        int month;
        int day;
        boolean leap;
    }

    private LunarCalendar() {}

    private static int daysFromCivil(int y, int m, int d) {
        y -= (m <= 2) ? 1 : 0;
        int era = y / 400;
        int yoe = y - era * 400;
        int doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    /** 返回「丙午马年 · 冬月十二」；超出 1900-2100 返回空串 */
    static String format(Calendar cal) {
        LunarDate d = fromSolar(cal);
        if (d == null) return "";
        int gan = (d.year - 4) % 10;
        int zhi = (d.year - 4) % 12;
        return GAN[gan] + ZHI[zhi] + ZODIAC[zhi] + "年 · "
                + (d.leap ? "闰" : "") + MONTHS[d.month] + "月" + dayName(d.day);
    }

    /** 公历固定节假日：元旦、劳动节、国庆节。 */
    static String publicHoliday(Calendar cal) {
        int month = cal.get(Calendar.MONTH) + 1;
        int day = cal.get(Calendar.DAY_OF_MONTH);
        if (month == 1 && day == 1) return "元旦";
        if (month == 5 && day == 1) return "劳动节";
        if (month == 10 && day == 1) return "国庆节";
        return "";
    }

    /** 农历节日在前、节气在后；同名只保留一个。 */
    static String lunarExtras(Calendar cal) {
        LunarDate d = fromSolar(cal);
        if (d == null) return "";
        Set<String> items = new LinkedHashSet<>();
        String festival = lunarFestival(d);
        if (!festival.isEmpty()) items.add(festival);
        String term = solarTerm(cal);
        // 冬至、清明兼具传统节日与节气属性，先按节日加入，后面节气自动去重。
        if ("冬至".equals(term) || "清明".equals(term)) items.add(term);
        if (!term.isEmpty()) items.add(term);
        return join(items);
    }

    /** 下一个公历节假日（严格晚于 cal 当天），天数写入 outDays[0]；无则空串 */
    static String nextPublicHoliday(Calendar cal, int[] outDays) {
        int y = cal.get(Calendar.YEAR);
        int m = cal.get(Calendar.MONTH) + 1;
        int d = cal.get(Calendar.DAY_OF_MONTH);
        long today = daysFromCivil(y, m, d);
        long best = Long.MAX_VALUE;
        String name = "";
        for (int yy = y; yy <= y + 1; yy++) {
            for (int i = 0; i < PUBLIC_HOLIDAY_DAYS.length; i++) {
                int[] md = PUBLIC_HOLIDAY_DAYS[i];
                long at = daysFromCivil(yy, md[0], md[1]);
                if (at > today && at < best) {
                    best = at;
                    name = PUBLIC_HOLIDAY_NAMES[i];
                }
            }
        }
        if (name.isEmpty()) return "";
        outDays[0] = (int) (best - today);
        return name;
    }

    /** 下一个农历节日/节气（严格晚于 cal 当天），天数写入 outDays[0]；无则空串 */
    static String nextLunarExtra(Calendar cal, int[] outDays) {
        int y = cal.get(Calendar.YEAR);
        int m = cal.get(Calendar.MONTH) + 1;
        int d = cal.get(Calendar.DAY_OF_MONTH);
        Calendar t = dayAt(y, m, d);
        for (int i = 1; i <= 400; i++) {
            t.add(Calendar.DAY_OF_MONTH, 1);
            String extras = lunarExtras(t);
            if (!extras.isEmpty()) {
                outDays[0] = i;
                return extras;
            }
        }
        return "";
    }

    private static Calendar dayAt(int y, int m, int d) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(y, m - 1, d);
        return c;
    }

    private static final int[][] PUBLIC_HOLIDAY_DAYS = {{1, 1}, {5, 1}, {10, 1}};
    private static final String[] PUBLIC_HOLIDAY_NAMES = {"元旦", "劳动节", "国庆节"};

    private static String lunarFestival(LunarDate d) {
        if (d.leap) return "";
        int key = d.month * 100 + d.day;
        switch (key) {
            case 101: return "春节";
            case 115: return "元宵节";
            case 202: return "龙抬头";
            case 505: return "端午节";
            case 707: return "七夕节";
            case 715: return "中元节";
            case 815: return "中秋节";
            case 909: return "重阳节";
            case 1010: return "寒衣节";
            case 1015: return "下元节";
            case 1208: return "腊八节";
            case 1223: return "小年";
            default:
                if (d.month == 12 && d.day == monthDays(d.year, 12)) return "除夕";
                return "";
        }
    }

    /** 返回当天节气名；不是节气日返回空串。 */
    static String solarTerm(Calendar cal) {
        int year = cal.get(Calendar.YEAR);
        if (year < 1900 || year > 2100) return "";
        Calendar base = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        base.clear();
        base.set(1900, Calendar.JANUARY, 6, 2, 5, 0);
        long baseMs = base.getTimeInMillis();
        int month = cal.get(Calendar.MONTH);
        int day = cal.get(Calendar.DAY_OF_MONTH);
        for (int i = 0; i < SOLAR_TERMS.length; i++) {
            long at = baseMs + (long) (TROPICAL_YEAR_MS * (year - 1900))
                    + SOLAR_TERM_MINUTES[i] * 60000L;
            Calendar term = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
            term.setTimeInMillis(at);
            if (term.get(Calendar.YEAR) == year
                    && term.get(Calendar.MONTH) == month
                    && term.get(Calendar.DAY_OF_MONTH) == day) {
                return SOLAR_TERMS[i];
            }
        }
        return "";
    }

    private static String join(Set<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(item);
        }
        return sb.toString();
    }

    private static LunarDate fromSolar(Calendar cal) {
        int sy = cal.get(Calendar.YEAR);
        if (sy < 1900 || sy > 2100) return null;
        long days = daysFromCivil(sy, cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
                - daysFromCivil(1900, 1, 31);

        int y = 1900;
        for (; y <= 2100; y++) {
            int yd = yearDays(y);
            if (days < yd) break;
            days -= yd;
        }
        if (y > 2100) return null;

        int leap = leapMonth(y);
        int month = 1;
        boolean isLeap = false;
        while (month <= 12) {
            if (leap > 0 && month == leap + 1) {
                int ld = leapDays(y);
                if (days < ld) { isLeap = true; break; }
                days -= ld;
            }
            int md = monthDays(y, month);
            if (days < md) break;
            days -= md;
            month++;
        }
        int lunarDay = (int) days + 1;
        if (month > 12) { month = 12; lunarDay = 30; }

        LunarDate d = new LunarDate();
        d.year = y;
        d.month = month;
        d.day = lunarDay;
        d.leap = isLeap;
        return d;
    }

    private static String dayName(int d) {
        if (d == 10) return "初十";
        if (d == 20) return "二十";
        if (d == 30) return "三十";
        return TENS[d / 10] + DIGITS[d % 10];
    }

    private static int leapMonth(int y) { return LUNAR_INFO[y - 1900] & 0xf; }

    private static int leapDays(int y) {
        if (leapMonth(y) == 0) return 0;
        return (LUNAR_INFO[y - 1900] & 0x10000) != 0 ? 30 : 29;
    }

    private static int monthDays(int y, int m) {
        return (LUNAR_INFO[y - 1900] & (0x10000 >> m)) != 0 ? 30 : 29;
    }

    private static int yearDays(int y) {
        int sum = 348; // 12 * 29
        for (int bit = 0x8000; bit > 0x8; bit >>= 1) {
            if ((LUNAR_INFO[y - 1900] & bit) != 0) sum++;
        }
        return sum + leapDays(y);
    }
}
