package com.pandamp.music;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.PorterDuff;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Poweramp 风格媒体库（P1）：
 * 维度浏览 歌曲/专辑/歌手/流派/文件夹/年份/喜欢/不喜欢/最近 + 搜索 + 排序 + 封面墙/列表 + 快速滚动 + 喜欢/不喜欢/播放次数。
 * 独立于主界面，不改动原版 1:1 复刻的播放页。
 */
class MediaLibraryView extends LinearLayout {
    private static final int MP = android.view.ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WC = android.view.ViewGroup.LayoutParams.WRAP_CONTENT;

    // 维度图标：与主界面同风格的 Material 矢量图（白色，按状态染色）
    private static final int[] DIM_ICONS = {
            R.drawable.ic_lib_song, R.drawable.ic_lib_album, R.drawable.ic_lib_artist,
            R.drawable.ic_lib_genre, R.drawable.ic_lib_folder, R.drawable.ic_lib_year,
            R.drawable.ic_thumb_up_nomal, R.drawable.ic_lib_dislike, R.drawable.ic_lib_recent
    };

    interface Callbacks {
        void playFromLibrary(List<MainActivity.Song> queue, int index);
        void closeLibrary();
        boolean isCurrent(MainActivity.Song s);
        void pickFolder();
        List<String> treeUris();
        void removeTree(String uri);
        void rescanAll();
        void clearLibrary();
        void deleteSong(MainActivity.Song s);
    }

    private final MainActivity activity;
    private final Callbacks cb;
    private final LibraryStore store;
    private final float dp;

    private List<MainActivity.Song> all = new ArrayList<MainActivity.Song>();
    private List<MainActivity.Song> shown = new ArrayList<MainActivity.Song>();
    /** 未置顶的原始歌曲列表（用于播放队列），与 shown 一一对应的显示→真实索引映射 */
    private List<MainActivity.Song> shownBase = new ArrayList<MainActivity.Song>();
    private int[] displayMap = new int[0];
    private List<LibraryData.Group> groups = new ArrayList<LibraryData.Group>();
    private int dim = 0, sortMode;
    private boolean grid;
    private String query = "";
    private LibraryData.Group drill = null;
    private boolean grouped = false;

    private static final float WIDE_HEADER_DP = 1024f;
    private static final int TAB_TEXT_ON = Color.WHITE;
    private static final int TAB_TEXT_OFF = 0xFF9A9A9A;

    /** 媒体库底色：默认深灰，切歌由 setPalette 按封面主色派生为深同色系（与播放列表抽屉同款） */
    private int libraryBg = 0xFF121212;
    private int headerBg = 0xFF171717;

    private TextView[] tabs;
    private EditText search;
    private TextView sortBtn, viewBtn, backBtn, folderBtn;
    private LinearLayout topBar, topActions, ctrl, tabRow;
    private boolean headerWide;
    private float tabTextBasePx;
    private ContentView content;

    MediaLibraryView(MainActivity a, Callbacks cb, LibraryStore st) {
        super(a);
        this.activity = a;
        this.cb = cb;
        this.store = st;
        this.dp = a.getResources().getDisplayMetrics().density;
        this.sortMode = st.sortMode();
        this.grid = st.gridView();

        setOrientation(LinearLayout.VERTICAL);
        setBackgroundColor(libraryBg);
        buildHeader();
        content = new ContentView(a);
        addView(content, new LinearLayout.LayoutParams(MP, 0, 1f));
        refresh();

        // 先按屏幕宽度定一次；onSizeChanged 会按实际视图宽度再校正
        int screenDp = Math.round(a.getResources().getDisplayMetrics().widthPixels / dp);
        applyHeaderLayout(screenDp >= WIDE_HEADER_DP);
        layoutHeaderGeometry(activity.getResources().getDisplayMetrics().widthPixels);
    }

    private int px(float d) { return Math.round(d * dp); }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0) {
            applyHeaderLayout(w / dp >= WIDE_HEADER_DP);
            layoutHeaderGeometry(w);
        }
    }

    /** 宽屏把「排序 / 网格」移到 tab 行右侧固定区；窄屏退回第二行 */
    private void applyHeaderLayout(boolean wide) {
        if (headerWide == wide) return;
        headerWide = wide;

        int gap = px(8);

        if (wide) {
            if (sortBtn.getParent() != topActions) {
                ctrl.removeView(sortBtn);
                topActions.addView(sortBtn, ctrlLp(sortBtn, gap));
            }
            if (viewBtn.getParent() != topActions) {
                ctrl.removeView(viewBtn);
                topActions.addView(viewBtn, ctrlLp(viewBtn, gap));
            }
            topActions.setVisibility(View.VISIBLE);
        } else {
            topActions.setVisibility(View.GONE);
            // 保持第二行顺序：搜索 / 目录 / 排序 / 网格 / 返回
            if (sortBtn.getParent() != ctrl) {
                topActions.removeView(sortBtn);
                ctrl.addView(sortBtn, 2, ctrlLp(sortBtn, gap));
            }
            if (viewBtn.getParent() != ctrl) {
                topActions.removeView(viewBtn);
                ctrl.addView(viewBtn, 3, ctrlLp(viewBtn, gap));
            }
        }
        updateButtons();
    }

    /** 按钮宽度至少 84dp；文字或图标更长时自动加宽，避免高密度屏裁切 */
    private int buttonWidth(TextView b) {
        int textW;
        if (b == sortBtn) {
            // 按最长排序名固定宽度，切换排序时按钮不变宽
            textW = 0;
            for (String s : LibraryData.SORTS) {
                textW = Math.max(textW, (int) Math.ceil(b.getPaint().measureText(s)));
            }
        } else if (b == backBtn) {
            textW = Math.max(
                    (int) Math.ceil(b.getPaint().measureText("返回分组")),
                    (int) Math.ceil(b.getPaint().measureText("返回")));
        } else {
            textW = (int) Math.ceil(b.getPaint().measureText(b.getText().toString()));
        }
        int iconW = px(20);
        return Math.max(px(84), Math.max(textW, iconW) + px(4) * 2);
    }

    private LinearLayout.LayoutParams ctrlLp(TextView b, int gap) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(buttonWidth(b), MP);
        lp.leftMargin = gap;
        return lp;
    }

    private void applyButtonWidth(TextView b) {
        if (b == null || b.getLayoutParams() == null) return;
        int w = buttonWidth(b);
        if (b.getLayoutParams().width != w) {
            b.getLayoutParams().width = w;
            b.requestLayout();
        }
    }

    /** tab 区宽度 = 搜索框宽度；左/右边界绝对对齐，9 个 tab 等分 */
    private void layoutHeaderGeometry(int w) {
        if (w <= 0) w = activity.getResources().getDisplayMetrics().widthPixels;
        int leftPad = px(12);
        int rightPad = px(12);
        int gap = px(8);

        int buttonZone = 0;
        TextView[] bs = { folderBtn, sortBtn, viewBtn, backBtn };
        for (TextView b : bs) {
            if (b != null && b.getParent() == ctrl) buttonZone += gap + buttonWidth(b);
        }
        int searchW = w - leftPad - rightPad - buttonZone;
        if (searchW < px(120)) searchW = px(120);

        LinearLayout.LayoutParams trlp = (LinearLayout.LayoutParams) tabRow.getLayoutParams();
        if (trlp.width != searchW) {
            trlp.width = searchW;
            trlp.weight = 0;
            tabRow.requestLayout();
        }
        // 极窄等高密度屏按格子宽度收敛字号，避免 tab 文字被裁成单字
        float tabPx = Math.min(tabTextBasePx, Math.max(px(8), searchW / 9f / 3f));
        for (TextView t : tabs) {
            if (Math.abs(t.getTextSize() - tabPx) > 0.5f) {
                t.setTextSize(TypedValue.COMPLEX_UNIT_PX, tabPx);
            }
        }
        LinearLayout.LayoutParams alp = (LinearLayout.LayoutParams) topActions.getLayoutParams();
        int actionW = Math.max(0, w - leftPad - searchW);
        if (alp.width != actionW) {
            alp.width = actionW;
            alp.weight = 0;
            topActions.requestLayout();
        }
    }

    private void buildHeader() {
        // 维度 Tab 行：左侧等分 tab 区 + 右侧固定操作区（宽屏时放排序/网格）
        topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(headerBg);
        topBar.setPadding(px(12), px(10), 0, 0); // 上留 10dp 安全边距（全屏无状态栏）；左边界与搜索框绝对对齐
        addView(topBar, new LinearLayout.LayoutParams(MP, px(72))); // 62 + 上部 10dp 留白

        tabRow = new LinearLayout(activity);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setBackgroundColor(headerBg);
        topBar.addView(tabRow, new LinearLayout.LayoutParams(WC, MP));

        topActions = new LinearLayout(activity);
        topActions.setOrientation(LinearLayout.HORIZONTAL);
        topActions.setGravity(Gravity.CENTER_VERTICAL);
        topActions.setBackgroundColor(headerBg);
        topActions.setPadding(0, 0, px(12), 0);
        topActions.setVisibility(View.GONE);
        topBar.addView(topActions, new LinearLayout.LayoutParams(WC, MP));
        tabs = new TextView[LibraryData.DIMS.length];
        for (int i = 0; i < LibraryData.DIMS.length; i++) {
            final int idx = i;
            TextView t = new TextView(activity);
            t.setText(LibraryData.DIMS[i]);
            t.setTextSize(12f * dp);
            t.setGravity(Gravity.CENTER);
            t.setCompoundDrawablePadding(px(3));
            t.setPadding(px(2), px(8), px(2), px(6));
            t.setClickable(true);
            t.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View v) { selectDim(idx); }
            });
            tabRow.addView(t, new LinearLayout.LayoutParams(0, MP, 1f));
            tabs[i] = t;
        }
        updateTabs();
        tabTextBasePx = tabs[0].getTextSize();

        // 搜索 / 目录 / 排序 / 视图 / 返回 —— 与 tab 行同底色同高度，连成一整块头部
        ctrl = new LinearLayout(activity);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setGravity(Gravity.CENTER_VERTICAL);
        ctrl.setBackgroundColor(headerBg);
        ctrl.setPadding(px(12), px(6), px(12), px(6));
        addView(ctrl, new LinearLayout.LayoutParams(MP, px(64)));

        search = new EditText(activity);
        search.setHint("搜索歌曲 / 歌手 / 专辑 / 年份");
        search.setTextSize(12f * dp);
        search.setTextColor(Color.WHITE);
        search.setHintTextColor(0xFF808080);
        search.setSingleLine(true);
        Drawable mag = tinted(R.drawable.ic_lib_search, 0xFF9E9E9E, px(15));
        search.setCompoundDrawables(mag, null, null, null);
        search.setCompoundDrawablePadding(px(8));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setShape(GradientDrawable.RECTANGLE);
        sbg.setColor(0x14FFFFFF); // 与四个按钮同款：6% 白半透明底
        sbg.setStroke(px(1), 0x33FFFFFF);
        sbg.setCornerRadius(px(12));
        search.setBackgroundDrawable(sbg);
        search.setPadding(px(12), px(8), px(8), px(8));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void afterTextChanged(android.text.Editable s) {
                query = s.toString().trim();
                refresh();
            }
        });
        ctrl.addView(search, new LinearLayout.LayoutParams(0, MP, 1f));

        folderBtn = ctrlButton(R.drawable.ic_lib_folder_add, new OnClickListener() {
            @Override public void onClick(View v) { showFolderDialog(); }
        });
        sortBtn = ctrlButton(R.drawable.ic_lib_sort, new OnClickListener() {
            @Override public void onClick(View v) {
                sortMode = (sortMode + 1) % LibraryData.SORTS.length;
                store.setSortMode(sortMode);
                updateButtons();
                refresh();
            }
        });
        viewBtn = ctrlButton(R.drawable.ic_lib_grid, new OnClickListener() {
            @Override public void onClick(View v) {
                grid = !grid;
                store.setGridView(grid);
                updateButtons();
                refresh();
            }
        });
        backBtn = ctrlButton(R.drawable.ic_lib_back, new OnClickListener() {
            @Override public void onClick(View v) {
                if (canGoBack()) goBack(); else cb.closeLibrary();
            }
        });
        int gap = px(8);
        updateButtons(); // 先写文字，再按实际文字宽度定按钮宽度
        ctrl.addView(folderBtn, ctrlLp(folderBtn, gap));
        ctrl.addView(sortBtn, ctrlLp(sortBtn, gap));
        ctrl.addView(viewBtn, ctrlLp(viewBtn, gap));
        ctrl.addView(backBtn, ctrlLp(backBtn, gap));
    }

    /**
     * 按当前封面主色派生媒体库底色：用 HSV 保留色相、固定低明度，得到深同色系而非死黑。
     * 媒体库全屏不透明，透不出底层模糊封面，故不能像抽屉那样靠 alpha 透色，
     * 必须让底色本身带色相。近灰封面退回中性冷深色，避免伪色相突兀。
     * 头部比内容区略亮，保持原有层级差。
     */
    public void setPalette(int base) {
        int cr, cg, cb;
        float[] hsv = new float[3];
        Color.colorToHSV(base, hsv);
        if (hsv[1] < 0.12f) {
            cr = 0x18; cg = 0x1A; cb = 0x1F; // 近灰封面：中性冷深色
        } else {
            hsv[1] = Math.max(hsv[1], 0.38f); // 保证底色有可见色相
            hsv[2] = 0.16f;                   // 内容区固定低明度深同色系
            int c = Color.HSVToColor(hsv);
            cr = Color.red(c); cg = Color.green(c); cb = Color.blue(c);
        }
        libraryBg = Color.rgb(cr, cg, cb);
        headerBg = Color.rgb(Math.min(255, cr + 8), Math.min(255, cg + 8), Math.min(255, cb + 8));
        setBackgroundColor(libraryBg);
        if (topBar != null) topBar.setBackgroundColor(headerBg);
        if (tabRow != null) tabRow.setBackgroundColor(headerBg);
        if (topActions != null) topActions.setBackgroundColor(headerBg);
        if (ctrl != null) ctrl.setBackgroundColor(headerBg);
        if (content != null) {
            content.refreshThumbTint();  // 实心/空心两套派生色随底色重新派生
            content.invalidate();
        }
    }

    /** 强调色随当前封面主色刷新：tab 图标/底色重绘，列表当前项下次绘制自动取新色 */
    public void refreshAccent() {
        updateTabs();
        if (content != null) content.invalidate();
    }

    /** 控制按钮文字：默认同标签灰，按下变选中标签白，松开自动恢复 */
    private ColorStateList ctrlTextColors() {
        return new ColorStateList(
                new int[][] { new int[] { android.R.attr.state_pressed }, new int[] {} },
                new int[] { TAB_TEXT_ON, TAB_TEXT_OFF });
    }

    /** 圆底图标 + 下方小字标签的按钮，风格同主界面下箭头（5% 白圆底 + 白线图标） */
    private TextView ctrlButton(int iconRes, OnClickListener listener) {
        TextView t = new TextView(activity);
        t.setTextSize(11f * dp);
        t.setTextColor(ctrlTextColors());
        t.setGravity(Gravity.CENTER);
        t.setCompoundDrawablePadding(px(2));
        t.setPadding(px(4), px(4), px(4), px(2));
        t.setClickable(true);
        t.setTag(iconRes);
        t.setOnClickListener(listener);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(0x14FFFFFF);
        bg.setStroke(px(1), 0x33FFFFFF);
        bg.setCornerRadius(px(12));
        t.setBackgroundDrawable(bg);
        t.setCompoundDrawables(null, tinted(iconRes, Color.WHITE, px(20)), null, null);
        return t;
    }

    private Drawable tinted(int res, int color, int size) {
        Drawable d = activity.getResources().getDrawable(res).mutate();
        d.setBounds(0, 0, size, size);
        d.setColorFilter(color, PorterDuff.Mode.SRC_IN);
        return d;
    }

    /** 空心拇指描边色：按当前底色派生中明度同色系（不填充态），深底上清晰可见 */
    private int deriveThumbOff(int bg) {
        float[] hsv = new float[3];
        Color.colorToHSV(bg, hsv);
        if (hsv[1] < 0.12f) return Color.rgb(0x9A, 0xA6, 0xB2); // 近灰底：中性冷浅灰
        hsv[1] = Math.max(hsv[1] * 0.55f, 0.20f);                // 降饱和，空心态不抢眼
        hsv[2] = 0.60f;                                          // 中明度：深底可见
        return Color.HSVToColor(hsv);
    }

    /** 实心拇指填充色：按当前底色派生高明度同色系（激活填充态），明显亮于空心描边色 */
    private int deriveThumbOn(int bg) {
        float[] hsv = new float[3];
        Color.colorToHSV(bg, hsv);
        if (hsv[1] < 0.12f) return Color.rgb(0xC8, 0xD2, 0xDC); // 近灰底：中性冷亮灰
        hsv[1] = Math.max(hsv[1] * 0.62f, 0.24f);                // 略高于空心，填充更饱满
        hsv[2] = 0.80f;                                          // 高明度：与空心派生色拉开层次
        return Color.HSVToColor(hsv);
    }

    /** tab 两套 drawable 缓存（选中/未选中），仅强调色变化时重建，避免每次切 tab 都 new 9 组 drawable。
     *  每个 tab 独立实例，避免多个 View 共享同一 Drawable 导致 callback 被覆盖。 */
    private Drawable[][] tabIconCache = null;
    private GradientDrawable[][] tabBgCache = null;
    private int tabCacheAccent = 0;

    private void rebuildTabDrawables() {
        int n = DIM_ICONS.length;
        tabIconCache = new Drawable[2][n];
        tabBgCache = new GradientDrawable[2][n];
        for (int s = 0; s < 2; s++) {
            boolean on = (s == 1);
            for (int i = 0; i < n; i++) {
                tabIconCache[s][i] = tinted(DIM_ICONS[i], on ? tabCacheAccent : 0xFF9A9A9A, px(20));
                GradientDrawable bg = new GradientDrawable();
                bg.setShape(GradientDrawable.RECTANGLE);
                bg.setColor(on ? MainActivity.withAlpha(tabCacheAccent, 0x33) : 0x00000000);
                bg.setCornerRadius(px(10));
                tabBgCache[s][i] = bg;
            }
        }
    }

    private void updateTabs() {
        if (tabIconCache == null || tabCacheAccent != MainActivity.BLUE) {
            tabCacheAccent = MainActivity.BLUE;
            rebuildTabDrawables();
        }
        for (int i = 0; i < tabs.length; i++) {
            int s = (i == dim) ? 1 : 0;
            tabs[i].setTextColor(s == 1 ? TAB_TEXT_ON : TAB_TEXT_OFF);
            tabs[i].setTypeface(null, s == 1 ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            tabs[i].setCompoundDrawables(null, tabIconCache[s][i], null, null);
            tabs[i].setBackgroundDrawable(tabBgCache[s][i]);
        }
    }

    /** 目录管理弹窗：添加目录 / 重新扫描 / 移除已授权目录 / 清空媒体库 */
    private void showFolderDialog() {
        final List<String> uris = cb.treeUris();
        int n = uris.size();
        String[] items = new String[n + 3];
        items[0] = "＋ 添加媒体目录（U盘 / 文件夹）";
        items[1] = "↻ 重新扫描全部目录";
        items[n + 2] = "✕ 清空媒体库（不删除文件）";
        for (int i = 0; i < n; i++) items[i + 2] = "－ 移除：" + folderName(uris.get(i));
        new AlertDialog.Builder(activity)
                .setTitle("媒体目录")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which == 0) cb.pickFolder();
                        else if (which == 1) cb.rescanAll();
                        else if (which == uris.size() + 2) confirmClearLibrary();
                        else cb.removeTree(uris.get(which - 2));
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 二次确认：只清应用内显示，不删除 U 盘/存储卡文件；目录授权一并移除 */
    private void confirmClearLibrary() {
        new AlertDialog.Builder(activity)
                .setTitle("清空媒体库")
                .setMessage("仅清空本应用显示的曲目，并移除已添加的媒体目录；不会删除 U 盘或存储卡上的任何文件。重新添加目录后可再次导入。")
                .setPositiveButton("确认清空", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) { cb.clearLibrary(); }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private String folderName(String uri) {
        try {
            String s = android.net.Uri.parse(uri).getLastPathSegment();
            if (s == null) return "目录";
            int i = s.indexOf(':');
            return i >= 0 ? s.substring(i + 1) : s;
        } catch (Throwable t) { return "目录"; }
    }

    private void updateButtons() {
        folderBtn.setText("目录(" + cb.treeUris().size() + ")");
        folderBtn.setTextColor(ctrlTextColors()); // 保持按下态色，不被 int 覆盖
        folderBtn.setCompoundDrawables(null,
                tinted(R.drawable.ic_lib_folder_add, Color.WHITE, px(20)), null, null);
        sortBtn.setText(LibraryData.SORTS[sortMode]);
        viewBtn.setText(grid ? "列表" : "网格");
        viewBtn.setCompoundDrawables(null,
                tinted(grid ? R.drawable.ic_lib_list : R.drawable.ic_lib_grid, Color.WHITE, px(20)), null, null);
        backBtn.setText(canGoBack() ? "返回分组" : "返回");

        applyButtonWidth(folderBtn);
        applyButtonWidth(sortBtn);
        applyButtonWidth(viewBtn);
        applyButtonWidth(backBtn);
        layoutHeaderGeometry(getWidth());
    }

    void setSongs(List<MainActivity.Song> src) {
        // 所有分类都从 all 派生，先按文件地址去重，保证任意 tab 都不会出现同文件两次
        all = LibraryData.dedup(new ArrayList<MainActivity.Song>(src));
        drill = null;
        refresh();
        updateButtons();
    }

    /** 生成显示列表：pinCurrent=true 时把当前曲目移到第一条；否则保持原顺序。播放队列始终用 shownBase。 */
    private void setShown(List<MainActivity.Song> src, boolean pinCurrent) {
        // 播放队列也去重：即便外部传入重复列表，点击播放后下一曲不会撞到同一文件
        List<MainActivity.Song> unique = LibraryData.dedup(src);
        shownBase = unique;
        int n = unique.size();
        displayMap = new int[n];
        int curPos = -1;
        if (pinCurrent) {
            for (int i = 0; i < n; i++) {
                if (cb.isCurrent(unique.get(i))) { curPos = i; break; }
            }
        }
        if (pinCurrent && curPos > 0) {
            shown = new ArrayList<MainActivity.Song>();
            shown.add(unique.get(curPos));
            displayMap[0] = curPos;
            int k = 1;
            for (int i = 0; i < n; i++) {
                if (i == curPos) continue;
                shown.add(unique.get(i));
                displayMap[k++] = i;
            }
        } else {
            shown = unique;
            for (int i = 0; i < n; i++) displayMap[i] = i;
        }
    }

    /** 只有「歌曲」维度切歌才置顶并回顶；其它分类维度保持原顺序与滚动位置。 */
    void onCurrentChanged() {
        if (dim != 0) return;
        setShown(shownBase, true);
        content.resetScroll();
        content.invalidate();
    }

    /** 切换顶层维度并回到该维度根部（供 tab 点击与 MainActivity 长按大拇指直达共用） */
    void selectDim(int idx) {
        if (idx < 0 || idx >= LibraryData.DIMS.length) return;
        dim = idx;
        drill = null;
        refresh();
        updateTabs();
    }

    boolean canGoBack() { return drill != null; }
    void goBack() { drill = null; refresh(); updateButtons(); }

    private boolean showingGroups() { return grouped && drill == null; }

    private void refresh() {
        if (dim >= 1 && dim <= 5) {
            grouped = true;
            List<LibraryData.Group> gs = LibraryData.groups(all, dim, activity);
            if (query.length() > 0) {
                List<LibraryData.Group> f = new ArrayList<LibraryData.Group>();
                for (LibraryData.Group g : gs) {
                    if (contains(g.name) || contains(g.subtitle)) f.add(g);
                }
                gs = f;
            }
            groups = gs;
            setShown((drill != null) ? filterSongs(LibraryData.sorted(drill.items, sortMode, store))
                    : new ArrayList<MainActivity.Song>(), false);
        } else {
            grouped = false;
            groups = new ArrayList<LibraryData.Group>();
            List<MainActivity.Song> base;
            if (dim == 6) {
                base = new ArrayList<MainActivity.Song>();
                for (MainActivity.Song s : all) if (store.isFavorite(LibraryStore.key(s))) base.add(s);
            } else if (dim == 7) {
                base = new ArrayList<MainActivity.Song>();
                for (MainActivity.Song s : all) if (store.isDisliked(LibraryStore.key(s))) base.add(s);
            } else if (dim == 8) {
                // 最近播放按真实播放先后（store.recent 已倒序），不被排序偏好打乱
                base = LibraryData.recentSongs(all, store.recent());
                setShown(filterSongs(base), false);
                content.resetScroll();
                content.invalidate();
                updateButtons();
                return;
            } else {
                base = all;
            }
            setShown(filterSongs(LibraryData.sorted(base, sortMode, store)), dim == 0);
        }
        content.resetScroll();
        content.invalidate();
        updateButtons();
    }

    private boolean contains(String v) {
        return v != null && v.toLowerCase(Locale.CHINA).contains(query.toLowerCase(Locale.CHINA));
    }
    private boolean match(MainActivity.Song s) {
        return contains(s.title) || contains(s.artist) || contains(s.album)
                || contains(s.folder) || (s.year > 0 && contains(Integer.toString(s.year)));
    }
    private List<MainActivity.Song> filterSongs(List<MainActivity.Song> src) {
        if (query.length() == 0) return src;
        List<MainActivity.Song> out = new ArrayList<MainActivity.Song>();
        for (MainActivity.Song s : src) if (match(s)) out.add(s);
        return out;
    }

    // ==================== 内容区自绘 ====================
    private class ContentView extends View {
        private final Paint titleP, subP, smallP, countP, bgP, trackP, thumbP, imgP;
        private final Drawable likeOn, likeOff, dislikeOn, dislikeOff;
        private final Map<String, Bitmap> coverCache = new HashMap<String, Bitmap>();
        private float scrollY = 0f, maxScroll = 0f;
        private int cols = 1;
        private float touchStartY = 0f, startScroll = 0f;
        private boolean dragging = false, barDrag = false;
        private int pressed = -1;
        // 长按删除：单击仍播放；长按歌曲条目弹删除确认框
        private final android.os.Handler longPressHandler = new android.os.Handler();
        private Runnable longPressRunnable = null;
        private boolean longPressFired = false;
        private static final long LONG_PRESS_MS = 550L;
        private final float PAD = 14f, GAP = 6f, ROW_H = 76f, GRID_GAP = 10f;

        ContentView(Context c) {
            super(c);
            titleP = paint(15f, Color.WHITE);
            subP = paint(12.5f, 0xFF9E9E9E);
            smallP = paint(11.5f, 0xFF777777);
            countP = paint(13f, 0xFFBBBBBB);
            // 三态靠形态+派生色表达：实心=激活(高明度派生)、空心=不填充(中明度派生)
            // 中性=两个空心；喜欢=👍实心+👎空心；不喜欢=👍空心+👎实心
            likeOn = tinted(R.drawable.ic_thumb_up_focus, deriveThumbOn(libraryBg), px(20));
            likeOff = tinted(R.drawable.ic_thumb_up_nomal, deriveThumbOff(libraryBg), px(20));
            dislikeOn = tinted(R.drawable.ic_thumb_down_focus, deriveThumbOn(libraryBg), px(20));
            dislikeOff = tinted(R.drawable.ic_thumb_down_nomal, deriveThumbOff(libraryBg), px(20));
            bgP = new Paint(Paint.ANTI_ALIAS_FLAG);
            bgP.setColor(0x14FFFFFF);
            trackP = new Paint(Paint.ANTI_ALIAS_FLAG);
            trackP.setColor(0x44FFFFFF);
            thumbP = new Paint(Paint.ANTI_ALIAS_FLAG);
            thumbP.setColor(0x993B99FC); // 占位：onDraw 中按当前强调色动态设置
            imgP = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        }

        /** 底色变化后，重设四个拇指的派生填色（实心/空心两套色，图形不变只换 filter） */
        void refreshThumbTint() {
            int on = deriveThumbOn(libraryBg), off = deriveThumbOff(libraryBg);
            likeOn.setColorFilter(on, PorterDuff.Mode.SRC_IN);
            dislikeOn.setColorFilter(on, PorterDuff.Mode.SRC_IN);
            likeOff.setColorFilter(off, PorterDuff.Mode.SRC_IN);
            dislikeOff.setColorFilter(off, PorterDuff.Mode.SRC_IN);
        }

        private Paint paint(float sp, int color) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setTextSize(sp * dp);
            p.setColor(color);
            return p;
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            computeCols();
            updateMax();
        }

        private void computeCols() {
            int w = getWidth();
            cols = grid ? Math.max(2, Math.round(w / (px(132)))) : 1;
        }

        private float cellW() {
            return (getWidth() - px(PAD) * 2 - px(GRID_GAP) * (cols - 1)) / cols;
        }
        private float cellH() { return cellW() + px(44); }
        private int rows() {
            int n = showingGroups() ? groups.size() : shown.size();
            return grid ? (int)Math.ceil((double)n / cols) : n;
        }
        private float step() { return grid ? cellH() + px(GRID_GAP) : px(ROW_H) + px(GAP); }

        void updateMax() {
            float total = px(PAD) + rows() * step() + px(PAD);
            maxScroll = Math.max(0f, total - getHeight());
            if (scrollY > maxScroll) scrollY = maxScroll;
        }
        void resetScroll() { scrollY = 0f; computeCols(); updateMax(); }

        private Bitmap cover(String path) {
            String key = (path == null || path.length() == 0) ? "__default" : path;
            Bitmap b = coverCache.get(key);
            if (b != null) return b;
            int size = px(96);
            Bitmap src = null;
            if (!"__default".equals(key)) { try { src = BitmapFactory.decodeFile(key); } catch (Throwable t) { } }
            if (src == null) src = BitmapFactory.decodeResource(getResources(), R.drawable.demo_album);
            if (src != null) {
                try { b = Bitmap.createScaledBitmap(src, size, size, true); } catch (Throwable t) { }
            }
            if (b == null) return null;
            coverCache.put(key, b);
            return b;
        }

        private void drawCover(Canvas c, Bitmap b, float x, float y, float s, boolean rounded) {
            if (b == null) return;
            RectF rf = new RectF(x, y, x + s, y + s);
            if (!rounded) { c.drawBitmap(b, null, rf, imgP); return; }
            Path p = new Path();
            p.addRoundRect(rf, px(7), px(7), Path.Direction.CW);
            c.save();
            c.clipPath(p);
            c.drawBitmap(b, null, rf, imgP);
            c.restore();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            canvas.drawColor(libraryBg);
            thumbP.setColor(MainActivity.withAlpha(MainActivity.BLUE, 0x99)); // 滚动条随强调色
            canvas.save();
            canvas.clipRect(0, 0, w - px(12), h);
            if (showingGroups()) drawGroupItems(canvas); else drawSongItems(canvas);
            canvas.restore();
            drawScrollbar(canvas, w, h);
        }

        private void drawGroupItems(Canvas c) {
            float pad = px(PAD), gap = px(GAP), rh = px(ROW_H);
            for (int i = 0; i < groups.size(); i++) {
                float y = grid ? pad + (i / cols) * (cellH() + px(GRID_GAP)) - scrollY
                        : pad + i * (rh + gap) - scrollY;
                float bottom = grid ? cellH() : rh;
                if (y > getHeight() || y + bottom < 0) continue;
                LibraryData.Group g = groups.get(i);
                MainActivity.Song first = g.items.isEmpty() ? null : g.items.get(0);
                Bitmap art = first == null ? null : cover(first.albumArt);
                if (grid) {
                    float cw = cellW();
                    float x = pad + (i % cols) * (cw + px(GRID_GAP));
                    drawCover(c, art, x, y, cw, true);
                    c.drawText(g.name, x + px(2), y + cw + px(20), titleP);
                    String sub = g.count() + " 首";
                    c.drawText(sub, x + px(2), y + cw + px(40), subP);
                } else {
                    c.drawRoundRect(pad, y, getWidth() - pad, y + rh, px(8), px(8), bgP);
                    float s = px(60);
                    drawCover(c, art, pad + px(8), y + (rh - s) / 2, s, true);
                    float tx = pad + px(8) + s + px(12);
                    c.drawText(g.name, tx, y + px(32), titleP);
                    c.drawText(g.subtitle, tx, y + px(56), subP);
                    String cnt = g.count() + " 首";
                    c.drawText(cnt, getWidth() - pad - px(10) - countP.measureText(cnt), y + px(48), countP);
                }
            }
        }

        private void drawSongItems(Canvas c) {
            float pad = px(PAD), gap = px(GAP), rh = px(ROW_H);
            for (int i = 0; i < shown.size(); i++) {
                MainActivity.Song s = shown.get(i);
                float y = grid ? pad + (i / cols) * (cellH() + px(GRID_GAP)) - scrollY
                        : pad + i * (rh + gap) - scrollY;
                float bottom = grid ? cellH() : rh;
                if (y > getHeight() || y + bottom < 0) continue;
                boolean cur = cb.isCurrent(s);
                boolean fav = store.isFavorite(LibraryStore.key(s));
                Bitmap art = cover(s.albumArt);
                if (grid) {
                    float cw = cellW();
                    float x = pad + (i % cols) * (cw + px(GRID_GAP));
                    drawCover(c, art, x, y, cw, true);
                    if (cur) {
                        Paint bp = new Paint(Paint.ANTI_ALIAS_FLAG);
                        bp.setStyle(Paint.Style.STROKE);
                        bp.setStrokeWidth(px(2));
                        bp.setColor(MainActivity.BLUE);
                        c.drawRoundRect(x, y, x + cw, y + cw, px(7), px(7), bp);
                    }
                    c.drawText(s.title == null ? "未知歌曲" : s.title, x + px(2), y + cw + px(20), titleP);
                    c.drawText(s.artist == null ? "未知艺术家" : s.artist, x + px(2), y + cw + px(40), subP);
                } else {
                    if (cur) {
                        Paint hp = new Paint(Paint.ANTI_ALIAS_FLAG);
                        hp.setColor(MainActivity.withAlpha(MainActivity.BLUE, 0x33));
                        c.drawRoundRect(pad, y, getWidth() - pad, y + rh, px(8), px(8), hp);
                    } else if (i == pressed) {
                        c.drawRoundRect(pad, y, getWidth() - pad, y + rh, px(8), px(8), bgP);
                    }
                    float sz = px(60);
                    drawCover(c, art, pad + px(8), y + (rh - sz) / 2, sz, true);
                    float tx = pad + px(8) + sz + px(12);
                    float likeX = getWidth() - pad - px(60);       // 喜欢拇指中心
                    float disX = getWidth() - pad - px(20);        // 不喜欢拇指中心
                    float maxW = likeX - px(16) - tx;              // 文字区到拇指左侧留白
                    c.drawText(ellipsize(s.title == null ? "未知歌曲" : s.title, titleP, maxW), tx, y + px(32), titleP);
                    String artist = s.artist == null || s.artist.length() == 0 ? "未知艺术家" : s.artist;
                    String sub = artist + (s.year > 0 ? "  ·  " + s.year : "")
                            + (store.playCount(LibraryStore.key(s)) > 0
                            ? "  ·  已播 " + store.playCount(LibraryStore.key(s)) + " 次" : "")
                            + "  ·  " + MainActivity.fmt(s.duration); // 时长并入副标题，右侧让位给成对拇指
                    c.drawText(ellipsize(sub, subP, maxW), tx, y + px(56), subP);
                    // 成对拇指按钮：实心(激活/高明度派生)=填充，空心(不填充/中明度派生)=未激活
                    boolean dis = store.isDisliked(LibraryStore.key(s));
                    Drawable ld = fav ? likeOn : likeOff;
                    ld.setBounds((int)(likeX - px(10)), (int)(y + px(28)), (int)(likeX + px(10)), (int)(y + px(48)));
                    ld.draw(c);
                    Drawable dd = dis ? dislikeOn : dislikeOff;
                    dd.setBounds((int)(disX - px(10)), (int)(y + px(28)), (int)(disX + px(10)), (int)(y + px(48)));
                    dd.draw(c);
                }
            }
        }

        private void drawScrollbar(Canvas c, int w, int h) {
            float tx = w - px(5);
            float top = px(8), th = h - px(16);
            RectF r = new RectF(tx, top, tx + px(2), top + th);
            c.drawRoundRect(r, px(1), px(1), trackP);
            if (maxScroll <= 0) return;
            float vh = Math.max(px(36), th * h / (h + maxScroll));
            float yy = top + (th - vh) * (scrollY / maxScroll);
            RectF t = new RectF(tx - px(2), yy, tx + px(4), yy + vh);
            c.drawRoundRect(t, px(3), px(3), thumbP);
            if (barDrag) {
                String pct = Math.round(scrollY / maxScroll * 100) + "%";
                float bw = smallP.measureText(pct) + px(16);
                c.drawRoundRect(tx - bw - px(6), yy, tx - px(6), yy + px(28), px(6), px(6), thumbP);
                c.drawText(pct, tx - bw - px(6) + px(8), yy + px(20), titleP);
            }
        }

        private String ellipsize(String s, Paint p, float maxW) {
            if (maxW < px(20)) return "";
            if (p.measureText(s) <= maxW) return s;
            int n = s.length();
            while (n > 1 && p.measureText(s.substring(0, n) + "…") > maxW) n--;
            return s.substring(0, n) + "…";
        }

        private int idxAt(float x, float y) {
            int n = showingGroups() ? groups.size() : shown.size();
            if (n == 0) return -1;
            float pad = px(PAD);
            if (grid) {
                float cw = cellW(), sh = cellH() + px(GRID_GAP);
                int row = (int)((y + scrollY - pad) / sh);
                int col = (int)((x - pad) / (cw + px(GRID_GAP)));
                if (row < 0 || col < 0 || col >= cols) return -1;
                int idx = row * cols + col;
                return idx >= 0 && idx < n ? idx : -1;
            }
            int idx = (int)((y + scrollY - pad) / (px(ROW_H) + px(GAP)));
            return idx >= 0 && idx < n ? idx : -1;
        }

        private void setScrollFromY(float y) {
            float top = px(8), th = getHeight() - px(16);
            float ratio = (y - top) / th;
            if (ratio < 0) ratio = 0;
            if (ratio > 1) ratio = 1;
            scrollY = ratio * maxScroll;
            invalidate();
        }

        private void cancelDelLongPress() {
            if (longPressRunnable != null) {
                longPressHandler.removeCallbacks(longPressRunnable);
                longPressRunnable = null;
            }
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            float x = e.getX(), y = e.getY();
            switch (e.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    longPressFired = false;
                    if (x > getWidth() - px(24) && maxScroll > 0) {
                        barDrag = true;
                        setScrollFromY(y);
                    } else {
                        touchStartY = y; startScroll = scrollY; dragging = false;
                        pressed = idxAt(x, y);
                        // 仅歌曲条目（非分组、非拇指热区、列表/网格均可）支持长按删除
                        final int idx = pressed;
                        if (idx >= 0 && !showingGroups() && !onThumbZone(x, idx)) {
                            longPressRunnable = new Runnable() {
                                @Override public void run() {
                                    if (!dragging && !longPressFired && pressed == idx
                                            && idx < shown.size() && !showingGroups()) {
                                        longPressFired = true;
                                        pressed = -1;
                                        confirmDelete(shown.get(idx));
                                    }
                                }
                            };
                            longPressHandler.postDelayed(longPressRunnable, LONG_PRESS_MS);
                        }
                    }
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (barDrag) {
                        setScrollFromY(y);
                    } else {
                        float dy = y - touchStartY;
                        if (Math.abs(dy) > px(6)) { dragging = true; cancelDelLongPress(); }
                        scrollY = Math.max(0, Math.min(startScroll - dy, maxScroll));
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    cancelDelLongPress();
                    if (barDrag) {
                        barDrag = false;
                    } else if (!dragging && !longPressFired && pressed >= 0) {
                        int idx = idxAt(x, y);
                        if (idx == pressed) handleClick(x, idx);
                    }
                    pressed = -1;
                    performClick();
                    invalidate();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    cancelDelLongPress();
                    barDrag = false; pressed = -1; invalidate();
                    return true;
            }
            return true;
        }
        @Override public boolean performClick() { return super.performClick(); }

        /** 列表模式下 x 是否落在成对拇指热区（长按不在热区触发，避免与收藏冲突） */
        private boolean onThumbZone(float x, int idx) {
            if (grid || showingGroups()) return false;
            float pad = px(PAD);
            float likeX = getWidth() - pad - px(60);
            float disX = getWidth() - pad - px(20);
            return (x > likeX - px(20) && x < likeX + px(20))
                    || (x > disX - px(20) && x < disX + px(20));
        }

        /** 长按歌曲条目：确认后真正删除文件（音频/歌词/封面）并移出曲库 */
        private void confirmDelete(final MainActivity.Song s) {
            String name = (s.title != null && s.title.length() > 0) ? s.title
                    : (s.fileName != null && s.fileName.length() > 0 ? s.fileName : "未知歌曲");
            new AlertDialog.Builder(activity)
                    .setTitle("删除歌曲")
                    .setMessage("确定删除「" + name + "」？\n将同时删除音频文件、同名歌词与封面缓存，删除后不可恢复。")
                    .setPositiveButton("删除", new DialogInterface.OnClickListener() {
                        @Override public void onClick(DialogInterface d, int which) { cb.deleteSong(s); }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        }

        private void handleClick(float x, int idx) {
            if (showingGroups()) {
                if (idx >= 0 && idx < groups.size()) {
                    drill = groups.get(idx);
                    refresh();
                    updateButtons();
                }
                return;
            }
            if (idx < 0 || idx >= shown.size()) return;
            // 列表模式成对拇指热区：喜欢/不喜欢切换（互斥由 store 保证）；网格模式整格播放
            if (!grid) {
                float pad = px(PAD);
                float likeX = getWidth() - pad - px(60);
                float disX = getWidth() - pad - px(20);
                if (x > likeX - px(20) && x < likeX + px(20)) {
                    MainActivity.Song s = shown.get(idx);
                    String k = LibraryStore.key(s);
                    store.setFavorite(k, !store.isFavorite(k));
                    refresh();
                    return;
                }
                if (x > disX - px(20) && x < disX + px(20)) {
                    MainActivity.Song s = shown.get(idx);
                    String k = LibraryStore.key(s);
                    store.setDisliked(k, !store.isDisliked(k));
                    refresh();
                    return;
                }
            }
            // shown 已置顶当前曲目；播放队列仍用未置顶顺序，避免下一曲/历史错位。
            cb.playFromLibrary(shownBase, displayMap[idx]);
        }
    }
}
