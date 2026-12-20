package com.pandamp.music;

import java.util.Calendar;

/**
 * 公历转农历（1900-2100），零依赖、纯本地计算。
 * 数据表 lunarInfo 为经典位编码：bit0-3 闰月月份(0=无闰)，bit16 闰月天数(0=29/1=30)，
 * bit15..bit4 正月到腊月大小月(1=30/0=29)。
 * 输出格式：农历冬月十二 · 丙午马年（月名用「冬月/腊月」，年用干支+生肖）。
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

    private LunarCalendar() {}

    private static int daysFromCivil(int y, int m, int d) {
        y -= (m <= 2) ? 1 : 0;
        int era = y / 400;
        int yoe = y - era * 400;
        int doy = (153 * (m + (m > 2 ? -3 : 9)) + 2) / 5 + d - 1;
        int doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
        return era * 146097 + doe - 719468;
    }

    /** 返回「农历冬月十二 · 丙午马年」；超出 1900-2100 返回空串 */
    static String format(Calendar cal) {
        int sy = cal.get(Calendar.YEAR);
        if (sy < 1900 || sy > 2100) return "";
        long days = daysFromCivil(sy, cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))
                - daysFromCivil(1900, 1, 31);

        int y = 1900;
        for (; y <= 2100; y++) {
            int yd = yearDays(y);
            if (days < yd) break;
            days -= yd;
        }
        if (y > 2100) return "";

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

        int gan = (y - 4) % 10;
        int zhi = (y - 4) % 12;
        return "农历" + (isLeap ? "闰" : "") + MONTHS[month] + "月" + dayName(lunarDay)
                + " · " + GAN[gan] + ZHI[zhi] + ZODIAC[zhi] + "年";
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
